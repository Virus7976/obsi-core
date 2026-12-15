package app.obsi.core.obsidian

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.documentfile.provider.DocumentFile

data class SendResult(val ok: Boolean, val message: String, val path: String = "")

/** The four ways the web clipper can finish a clip. */
object Sender {
    fun addToObsidian(context: Context, note: BuiltNote): SendResult {
        if (note.vault.isBlank()) return SendResult(false, "Pick a vault in Settings first.")
        val file = note.path
        val mode = when (note.behavior) {
            "overwrite" -> "&overwrite=true"
            "append-specific", "append-daily" -> "&append=true"
            "prepend-specific", "prepend-daily" -> "&prepend=true"
            else -> ""
        }
        val base = "obsidian://new?vault=${Uri.encode(note.vault)}&file=${Uri.encode(file)}$mode"
        val withContent = "$base&content=${Uri.encode(note.markdown)}"
        val uri: String
        if (withContent.length <= 40_000) {
            uri = withContent
        } else {
            // Long notes go through the clipboard, like the desktop clipper does.
            copy(context, note.markdown)
            uri = "$base&clipboard=true"
        }
        return try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            SendResult(true, "Sent to Obsidian.")
        } catch (e: ActivityNotFoundException) {
            copy(context, note.markdown)
            SendResult(false, "Obsidian is not installed. The note was copied instead.")
        }
    }

    fun copy(context: Context, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("${app.obsi.core.Brand.name} note", text))
    }

    fun copyToClipboard(context: Context, note: BuiltNote): SendResult {
        copy(context, note.markdown)
        return SendResult(true, "Copied the note.")
    }

    fun share(context: Context, note: BuiltNote): SendResult {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, note.name)
            putExtra(Intent.EXTRA_TEXT, note.markdown)
        }
        context.startActivity(Intent.createChooser(send, "Share note").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return SendResult(true, "Shared.")
    }

    fun readText(context: Context, uri: String): String? = runCatching {
        context.contentResolver.openInputStream(Uri.parse(uri))?.bufferedReader()?.use { it.readText() }
    }.getOrNull()

    fun writeText(context: Context, uri: String, text: String): Boolean = runCatching {
        context.contentResolver.openOutputStream(Uri.parse(uri), "wt")!!.bufferedWriter().use { it.write(text) }
        true
    }.getOrDefault(false)

    /** Pictures bigger than this stay out of the vault, which is often kept in git. */
    private const val MAX_PICTURE = 5L * 1024 * 1024

    /**
     * A note can show pictures that live only on this phone, like a book's pictures (file:// links). Obsidian
     * cannot see those, so each one is copied into "Attachments" next to the note, once, and the note points
     * at the copy. Pictures from the web stay links. [folder] is the note's folder in the vault.
     */
    fun withVaultPictures(context: Context, treeUri: String, folder: String, markdown: String): String {
        val found = Regex("!\\[([^\\]]*)]\\((file:[^)\\s]+)\\)").findAll(markdown).toList()
        if (found.isEmpty() || treeUri.isBlank()) return markdown
        val root = DocumentFile.fromTreeUri(context, Uri.parse(treeUri)) ?: return markdown
        val parts = folder.split("/").filter { it.isNotBlank() } + "Attachments"
        var dir: DocumentFile? = null
        var out = markdown
        for (m in found) {
            val src = java.io.File(Uri.parse(m.groupValues[2]).path ?: continue)
            if (!src.isFile || src.length() > MAX_PICTURE) continue
            // The same picture always gets the same name, so sending a note again makes no second copy.
            val name = src.parentFile?.name.orEmpty().takeLast(8).let { if (it.isEmpty()) "" else "$it-" } + src.name
            val d = dir ?: run {
                var at: DocumentFile = root
                for (p in parts) at = at.findFile(p)?.takeIf { it.isDirectory } ?: at.createDirectory(p) ?: return out
                at
            }.also { dir = it }
            val ok = d.findFile(name) != null || runCatching {
                val f = d.createFile("application/octet-stream", name) ?: return@runCatching false
                context.contentResolver.openOutputStream(f.uri, "w")!!.use { o -> src.inputStream().use { it.copyTo(o) } }
                true
            }.getOrDefault(false)
            if (ok) out = out.replace(m.value, "![[" + (parts + name).joinToString("/") + "]]")
        }
        return out
    }

    /** Opens a note in Obsidian. */
    fun openNote(context: Context, vault: String, path: String): Boolean = open(
        context, "obsidian://open?vault=${Uri.encode(vault)}&file=${Uri.encode(path.removeSuffix(".md"))}",
    )

    /**
     * Opens the vault only. Used right after the app writes a note: Obsidian has not seen the new
     * file yet, and opening it by name makes Obsidian create an empty note over it.
     */
    fun openVault(context: Context, vault: String): Boolean = open(context, "obsidian://open?vault=${Uri.encode(vault)}")

    /** Opens Obsidian's own search with a query filled in. */
    fun openSearch(context: Context, vault: String, query: String): Boolean = open(
        context, "obsidian://search?vault=${Uri.encode(vault)}&query=${Uri.encode(query)}",
    )

    private fun open(context: Context, uri: String): Boolean = try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: ActivityNotFoundException) {
        false
    }

    /** Writes the .md file straight into the vault folder the user picked. */
    fun saveFile(context: Context, note: BuiltNote, treeUri: String): SendResult {
        if (treeUri.isBlank()) return SendResult(false, "Pick your vault folder in Settings first.")
        val root = DocumentFile.fromTreeUri(context, Uri.parse(treeUri))
            ?: return SendResult(false, "Cannot open the vault folder. Pick it again.")
        if (!root.canWrite()) return SendResult(false, "No write access to the vault folder. Pick it again.")
        var dir: DocumentFile = root
        for (part in note.folder.split("/").filter { it.isNotBlank() }) {
            dir = dir.findFile(part)?.takeIf { it.isDirectory } ?: dir.createDirectory(part)
                ?: return SendResult(false, "Could not create the folder \"$part\".")
        }
        val existing = dir.findFile("${note.name}.md")
        val text: String
        val target: DocumentFile
        when {
            existing != null && note.behavior == "overwrite" -> { target = existing; text = note.markdown }
            existing != null && (note.behavior.startsWith("append") || note.behavior.startsWith("prepend")) -> {
                val old = context.contentResolver.openInputStream(existing.uri)?.bufferedReader()?.use { it.readText() }.orEmpty()
                target = existing
                text = if (note.behavior.startsWith("append")) old + "\n\n" + note.content else note.content + "\n\n" + old
            }
            existing != null -> {
                var n = 1
                while (dir.findFile("${note.name} $n.md") != null) n++
                target = dir.createFile("application/octet-stream", "${note.name} $n.md") ?: return SendResult(false, "Could not create the file.")
                text = note.markdown
            }
            else -> {
                target = dir.createFile("application/octet-stream", "${note.name}.md") ?: return SendResult(false, "Could not create the file.")
                text = note.markdown
            }
        }
        return runCatching {
            val withPictures = withVaultPictures(context, treeUri, note.folder, text)
            context.contentResolver.openOutputStream(target.uri, "wt")!!.bufferedWriter().use { it.write(withPictures) }
            val where = note.folder.split("/").filter { it.isNotBlank() } + target.name.orEmpty().removeSuffix(".md")
            SendResult(true, "Saved ${target.name}.", where.joinToString("/"))
        }.getOrElse { SendResult(false, "Could not write the file.") }
    }
}
