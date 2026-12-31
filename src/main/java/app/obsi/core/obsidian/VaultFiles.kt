package app.obsi.core.obsidian

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import android.provider.DocumentsContract
import app.obsi.core.data.AppSettings
import java.io.File

/** Files in the linked vault found by their name, the way Obsidian finds the picture in ![[heart.png]]. */
object VaultFiles {
    /**
     * Looks through the vault for files with these [names] (any case), and stops when all are found.
     * Folders whose name starts with a dot, like .obsidian and .trash, are skipped. Name to file.
     */
    fun find(context: Context, s: AppSettings, names: Collection<String>): Map<String, Uri> = runCatching {
        val want = names.map { it.substringAfterLast('/').lowercase() }.toMutableSet()
        if (want.isEmpty()) return emptyMap()
        val vault = s.linkedVault(s.vault) ?: return emptyMap()
        val tree = Uri.parse(s.vaultFolders[vault] ?: return emptyMap())
        val found = HashMap<String, Uri>()
        val cols = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE)
        val queue = ArrayDeque<String>()
        queue += DocumentsContract.getTreeDocumentId(tree)
        // Folders with "attach", "asset", "image" or "media" in their name are looked in first: pictures are kept there most often.
        while (queue.isNotEmpty() && want.isNotEmpty()) {
            val id = queue.removeFirst()
            val sub = ArrayList<Pair<String, String>>()
            runCatching {
                context.contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id), cols, null, null, null)?.use { c ->
                    while (c.moveToNext()) {
                        val name = c.getString(1) ?: continue
                        if (name.startsWith(".")) continue
                        if (c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) sub += c.getString(0) to name.lowercase()
                        else if (name.lowercase() in want) {
                            found[name.lowercase()] = DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
                            want -= name.lowercase()
                        }
                    }
                }
            }
            val likely = Regex("attach|asset|image|img|media|picture|file")
            sub.sortedBy { if (likely.containsMatchIn(it.second)) 0 else 1 }.forEach { (d, n) -> if (likely.containsMatchIn(n)) queue.addFirst(d) else queue.addLast(d) }
        }
        found
    }.getOrDefault(emptyMap())

    /** Copies a vault file into [dir] as [name], when it is not there yet. The copy, or null when it cannot be read. */
    fun copy(context: Context, uri: Uri, dir: File, name: String, maxBytes: Long = 20_000_000): File? = runCatching {
        dir.mkdirs()
        val out = File(dir, name)
        if (out.length() > 0) return out
        context.contentResolver.openInputStream(uri)?.use { input ->
            out.outputStream().use { o ->
                val buf = ByteArray(64 * 1024); var total = 0L
                while (true) {
                    val n = input.read(buf); if (n < 0) break
                    total += n; if (total > maxBytes) { o.close(); out.delete(); return null }
                    o.write(buf, 0, n)
                }
            }
        }
        out.takeIf { it.length() > 0 }
    }.getOrNull()

    /**
     * An Obsidian note as reader HTML, with its pictures found in the vault and copied into [dir], so the reader
     * can show them without the vault. Pictures not in the vault show their name. An Excalidraw drawing
     * (![[Plan.excalidraw]]) is drawn as a picture, in a light and a dark version (see [darkTwin]).
     * Where each one came from is kept in [dir], so [changedSources] can tell when one is edited in the vault.
     */
    fun noteHtml(context: Context, s: AppSettings?, src: String, dir: File): String {
        val pictures = ObsidianHtml.embeds(src)
        val drawings = ObsidianHtml.drawings(src)
        val local = HashMap<String, String>()
        // Already copied before, as when a note is read again.
        for (n in pictures) File(dir, "vault-" + safe(n)).takeIf { it.length() > 0 }?.let { local[key(n)] = address(it) }
        for (n in drawings) drawingFile(dir, n).takeIf { it.length() > 0 }?.let { local[key(n)] = address(it) }
        val missing = pictures.filter { key(it) !in local }
        val missingDrawings = drawings.filter { key(it) !in local }
        if (s != null && (missing.isNotEmpty() || missingDrawings.isNotEmpty())) {
            // A drawing is a file named like the embed, with or without ".md".
            val drawingNames = missingDrawings.flatMap { n -> val b = drawingBase(n); listOf("$b.excalidraw.md", "$b.excalidraw") }
            val found = find(context, s, missing + drawingNames)
            val seen = ArrayList<Triple<String, Uri, Long>>()
            for (name in missing) {
                val uri = found[key(name)] ?: continue
                copy(context, uri, dir, "vault-" + safe(name))?.let { local[key(name)] = address(it); seen += Triple(key(name), uri, mtime(context, uri) ?: 0L) }
            }
            for (name in missingDrawings) {
                val b = drawingBase(name)
                val uri = found["$b.excalidraw.md".lowercase()] ?: found["$b.excalidraw".lowercase()] ?: continue
                val text = readText(context, uri) ?: continue
                // The pictures pasted into the drawing are vault files too: found once, put inside the drawing.
                val pics = Excalidraw.pictureNames(text).let { if (it.isEmpty()) emptyMap() else find(context, s, it) }
                val made = HashMap<String, String?>()
                val picture = { n: String -> made.getOrPut(key(n)) { pics[key(n)]?.let { dataAddress(context, it, n) } } }
                val light = Excalidraw.svgFor(text, dark = false, picture) ?: continue
                dir.mkdirs()
                val out = drawingFile(dir, name)
                runCatching {
                    out.writeText(light)
                    Excalidraw.svgFor(text, dark = true, picture)?.let { darkTwin(out).writeText(it) }
                }.onSuccess { local[key(name)] = address(out); seen += Triple(key(name), uri, mtime(context, uri) ?: 0L) }
            }
            if (seen.isNotEmpty()) writeSources(dir, readSources(dir) + seen.associate { it.first to (it.second.toString() to it.third) })
        }
        return ObsidianHtml.render(src) { local[it.lowercase()] }
    }

    /**
     * A copied picture's address, with when it was made, so a picture edited in the vault gets a new address and
     * shows at once (the picture loader keeps pictures by address).
     */
    private fun address(f: File): String = Uri.fromFile(f).buildUpon().appendQueryParameter("v", f.lastModified().toString()).build().toString()

    /** The dark version of a drawn picture, next to it: Plan.excalidraw.svg and Plan.excalidraw.dark.svg. */
    fun darkTwin(f: File): File = File(f.parentFile, f.name.removeSuffix(".svg") + ".dark.svg")

    /** For a picture address: the dark version when [dark] and there is one, else the address as it is. */
    fun themed(url: String, dark: Boolean): String {
        if (!dark || !url.startsWith("file:")) return url
        val f = runCatching { File(Uri.parse(url).path ?: return url) }.getOrNull() ?: return url
        if (!f.name.endsWith(".svg") || f.name.endsWith(".dark.svg")) return url
        return darkTwin(f).takeIf { it.length() > 0 }?.let { address(it) } ?: url
    }

    /**
     * The pictures and drawings of a note whose file in the vault changed (or went) since they were copied into
     * [dir]. One quick look per file, so it can run every few seconds.
     */
    fun changedSources(context: Context, dir: File): List<String> =
        readSources(dir).filter { (_, v) -> mtime(context, Uri.parse(v.first)) != v.second }.keys.toList()

    /** Deletes the copies of [names] in [dir], so the next [noteHtml] takes them from the vault again. */
    fun forget(dir: File, names: Collection<String>) {
        if (names.isEmpty()) return
        val keys = names.map { it.lowercase() }.toHashSet()
        for (k in keys) {
            File(dir, "vault-" + safe(k)).delete()
            drawingFile(dir, k).let { it.delete(); darkTwin(it).delete() }
        }
        writeSources(dir, readSources(dir).filterKeys { it !in keys })
    }

    /** When a vault file last changed, or null when it cannot be read (gone, or no access). */
    fun mtime(context: Context, uri: Uri): Long? = runCatching {
        context.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_LAST_MODIFIED), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
        }
    }.getOrNull()

    private fun readText(context: Context, uri: Uri, maxBytes: Int = 20_000_000): String? = runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val bytes = input.readBytes()
            if (bytes.size > maxBytes) null else String(bytes, Charsets.UTF_8)
        }
    }.getOrNull()

    /**
     * A vault picture as a `data:` address, to put inside a drawing. A big one (a phone photo) is made smaller
     * first, so a drawing with photos still opens fast and does not run the phone out of memory.
     */
    private fun dataAddress(context: Context, uri: Uri, name: String): String? = runCatching {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
        if (bytes.size > 30_000_000) return null
        val mime = when (name.substringAfterLast('.').lowercase()) {
            "png" -> "image/png"; "jpg", "jpeg" -> "image/jpeg"; "gif" -> "image/gif"; "webp" -> "image/webp"; else -> null
        }
        if (mime != null && bytes.size <= 600_000) return "data:$mime;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 1600) sample *= 2
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val out = java.io.ByteArrayOutputStream()
        // WebP keeps see-through parts, as a PNG does, at a photo's size.
        @Suppress("DEPRECATION")
        bmp.compress(Bitmap.CompressFormat.WEBP, 85, out)
        bmp.recycle()
        "data:image/webp;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }.getOrNull()

    private fun key(name: String) = name.substringAfterLast('/').lowercase()
    private fun drawingBase(name: String): String {
        val n = name.substringAfterLast('/').let { if (it.lowercase().endsWith(".md")) it.dropLast(3) else it }
        return if (n.lowercase().endsWith(".excalidraw")) n.dropLast(".excalidraw".length) else n
    }
    // ".p" since drawings carry their pictures: a drawing made before is drawn again.
    private fun drawingFile(dir: File, name: String) = File(dir, "vault-" + safe(drawingBase(name)) + ".p.excalidraw.svg")

    private const val SOURCES = "vault-sources.tsv"

    /** Picture name (lower case) to its vault address and when it last changed, as copied. */
    private fun readSources(dir: File): Map<String, Pair<String, Long>> = runCatching {
        File(dir, SOURCES).takeIf { it.exists() }?.readLines()?.mapNotNull { l ->
            val p = l.split('\t'); if (p.size < 3) null else p[0] to (p[1] to (p[2].toLongOrNull() ?: 0L))
        }?.toMap()
    }.getOrNull().orEmpty()

    private fun writeSources(dir: File, all: Map<String, Pair<String, Long>>) {
        runCatching {
            dir.mkdirs()
            val f = File(dir, SOURCES)
            if (all.isEmpty()) f.delete() else f.writeText(all.entries.joinToString("\n") { (k, v) -> "$k\t${v.first}\t${v.second}" })
        }
    }

    private fun safe(name: String) = name.substringAfterLast('/').lowercase().replace(Regex("[^a-z0-9._-]"), "_")
}
