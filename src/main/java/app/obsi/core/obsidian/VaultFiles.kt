package app.obsi.core.obsidian

import android.content.Context
import android.net.Uri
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
     * can show them without the vault. Pictures not in the vault show their name.
     */
    fun noteHtml(context: Context, s: AppSettings?, src: String, dir: File): String {
        val names = ObsidianHtml.embeds(src)
        val local = HashMap<String, String>()
        // Already copied before, as when a note is read again.
        for (n in names) File(dir, "vault-" + safe(n)).takeIf { it.length() > 0 }?.let { local[n.substringAfterLast('/').lowercase()] = Uri.fromFile(it).toString() }
        val missing = names.filter { it.substringAfterLast('/').lowercase() !in local }
        if (s != null && missing.isNotEmpty()) {
            for ((name, uri) in find(context, s, missing)) {
                copy(context, uri, dir, "vault-" + safe(name))?.let { local[name] = Uri.fromFile(it).toString() }
            }
        }
        return ObsidianHtml.render(src) { local[it.lowercase()] }
    }

    private fun safe(name: String) = name.substringAfterLast('/').lowercase().replace(Regex("[^a-z0-9._-]"), "_")
}
