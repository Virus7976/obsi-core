package app.obsi.core.time

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.FileNotFoundException
import java.io.IOException

/**
 * [TimeIo] over the vault folder the person picked (Android's folder access, as every Obsi app writes to the
 * vault). Folder listings are kept for a short while, so finding today's note in a folder of a thousand notes
 * costs one listing, not one per read. Every write is read back, and a write that did not land is an error,
 * so a phone whose storage drops a write never loses an entry quietly.
 */
class SafTimeIo(private val context: Context, private val tree: () -> Uri?) : TimeIo {
    private val resolver get() = context.contentResolver

    private class Child(val id: String, val dir: Boolean, val modified: Long)
    private class Listing(val at: Long, val children: Map<String, Child>)

    private val listings = HashMap<String, Listing>()
    private val keepMs = 20_000L

    private fun root(): Pair<Uri, String>? {
        val t = tree() ?: return null
        return t to (runCatching { DocumentsContract.getTreeDocumentId(t) }.getOrNull() ?: return null)
    }

    /** The children of a folder document, by name. */
    private fun children(t: Uri, folderId: String, fresh: Boolean): Map<String, Child> {
        synchronized(listings) {
            val had = listings[folderId]
            val age = if (had == null) Long.MAX_VALUE else System.currentTimeMillis() - had.at
            // A fresh listing is asked for on a miss; one made in the last 3 seconds is fresh enough, so
            // reading a week of days that have no note costs one listing, not seven.
            if (had != null && (age < 3_000L || (!fresh && age < keepMs))) return had.children
        }
        val out = HashMap<String, Child>()
        val cols = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_LAST_MODIFIED)
        resolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(t, folderId), cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(1) ?: continue
                out[name] = Child(c.getString(0), c.getString(2) == Document.MIME_TYPE_DIR, if (c.isNull(3)) 0L else c.getLong(3))
            }
        } ?: throw IOException("The vault folder cannot be read.")
        synchronized(listings) { listings[folderId] = Listing(System.currentTimeMillis(), out) }
        return out
    }

    private fun forget(folderId: String) = synchronized(listings) { listings.remove(folderId) }

    /** The document id of a vault path, or null when it is not there. A miss lists once more, fresh. */
    private fun find(path: String): Pair<Uri, Child>? {
        val (t, rootId) = root() ?: throw IOException("No vault folder.")
        val parts = path.split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return t to Child(rootId, true, 0L)
        var id = rootId
        var hit: Child? = null
        for ((i, part) in parts.withIndex()) {
            hit = children(t, id, false)[part] ?: children(t, id, true)[part] ?: return null
            if (i < parts.size - 1) {
                if (!hit.dir) return null
                id = hit.id
            }
        }
        return t to hit!!
    }

    private fun uriOf(t: Uri, id: String) = DocumentsContract.buildDocumentUriUsingTree(t, id)

    override fun read(path: String): String? {
        val (t, c) = find(path) ?: return null
        if (c.dir) return null
        return try {
            resolver.openInputStream(uriOf(t, c.id))?.use { it.readBytes().toString(Charsets.UTF_8) } ?: throw IOException("Could not open $path")
        } catch (e: FileNotFoundException) {
            // Deleted since the listing: forget it and say it is not there.
            synchronized(listings) { listings.clear() }
            null
        }
    }

    private fun writeText(uri: Uri, text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val out = runCatching { resolver.openOutputStream(uri, "wt") }.getOrNull() ?: resolver.openOutputStream(uri, "rwt") ?: throw IOException("Could not write")
        out.use { it.write(bytes); it.flush() }
        val back = resolver.openInputStream(uri)?.use { it.readBytes() }
        if (back == null || !back.contentEquals(bytes)) throw IOException("The write did not land.")
    }

    override fun process(path: String, fn: (String) -> String) {
        val (t, c) = find(path) ?: throw FileNotFoundException(path)
        val uri = uriOf(t, c.id)
        val text = resolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: throw IOException("Could not open $path")
        val next = fn(text)
        if (next != text) writeText(uri, next)
    }

    override fun create(path: String, text: String) {
        val (t, rootId) = root() ?: throw IOException("No vault folder.")
        val parts = path.split('/').filter { it.isNotEmpty() }
        var id = rootId
        for (dir in parts.dropLast(1)) {
            val had = children(t, id, false)[dir] ?: children(t, id, true)[dir]
            id = if (had != null && had.dir) had.id else {
                val made = DocumentsContract.createDocument(resolver, uriOf(t, id), Document.MIME_TYPE_DIR, dir) ?: throw IOException("Could not make the folder $dir")
                forget(id)
                DocumentsContract.getDocumentId(made)
            }
        }
        val name = parts.last()
        if (children(t, id, true).containsKey(name)) throw IOException("$path is there already")
        val made = DocumentsContract.createDocument(resolver, uriOf(t, id), "application/octet-stream", name) ?: throw IOException("Could not make $path")
        forget(id)
        writeText(made, text)
    }

    override fun list(folder: String): List<String> {
        val start = find(folder) ?: return emptyList()
        val (t, c) = start
        if (!c.dir) return emptyList()
        val out = ArrayList<String>()
        fun walk(id: String, prefix: String, depth: Int) {
            if (depth > 6) return
            for ((name, ch) in runCatching { children(t, id, true) }.getOrDefault(emptyMap())) {
                if (name.startsWith(".")) continue
                val p = if (prefix.isEmpty()) name else "$prefix/$name"
                if (ch.dir) walk(ch.id, p, depth + 1) else if (name.endsWith(".md")) out += p
            }
        }
        walk(c.id, folder.trim('/'), 0)
        return out.sorted()
    }

    override fun mtime(path: String): Long {
        val (t, c) = find(path) ?: return 0L
        return runCatching {
            resolver.query(uriOf(t, c.id), arrayOf(Document.COLUMN_LAST_MODIFIED), null, null, null)?.use { q -> if (q.moveToFirst()) q.getLong(0) else 0L }
        }.getOrNull() ?: c.modified
    }

    override fun size(path: String): Long {
        val (t, c) = find(path) ?: return -1L
        if (c.dir) return -1L
        return runCatching {
            resolver.query(uriOf(t, c.id), arrayOf(Document.COLUMN_SIZE), null, null, null)?.use { q -> if (q.moveToFirst() && !q.isNull(0)) q.getLong(0) else -1L }
        }.getOrNull() ?: -1L
    }

    override fun delete(path: String): Boolean {
        val (t, c) = find(path) ?: return true
        if (c.dir) return false
        val ok = runCatching { DocumentsContract.deleteDocument(resolver, uriOf(t, c.id)) }.getOrDefault(false)
        synchronized(listings) { listings.clear() }
        return ok
    }

    /** Drops every kept listing, so the next read sees changes made by Obsidian or sync. */
    fun clear() = synchronized(listings) { listings.clear() }
}
