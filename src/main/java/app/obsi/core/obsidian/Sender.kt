package app.obsi.core.obsidian

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.sync.withLock

data class SendResult(val ok: Boolean, val message: String, val path: String = "", val uri: String = "")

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

    /**
     * Writes [text] over the file, in one go, and reads it back to check. A copy waits in the app's own storage
     * while it writes: when the write is cut short (the app killed, a provider error) or reads back wrong, the
     * old text goes back in. The note is never renamed or removed while it is written, so a sync app watching
     * the vault never sees it gone. False when the file could not be written as asked.
     */
    fun writeText(context: Context, uri: String, text: String): Boolean {
        val u = Uri.parse(uri)
        val resolver = context.contentResolver
        val old = runCatching { resolver.openInputStream(u)?.use { it.readBytes() } }.getOrNull()
        val spare = old?.let { b ->
            runCatching {
                val dir = java.io.File(context.filesDir, "note-spare").apply { mkdirs() }
                java.io.File(dir, uri.hashCode().toUInt().toString() + ".md").apply { writeBytes(b) }
            }.getOrNull()
        }
        val bytes = text.toByteArray(Charsets.UTF_8)
        fun put(b: ByteArray): Boolean = runCatching {
            resolver.openOutputStream(u, "wt")!!.use { it.write(b); it.flush() }
            resolver.openInputStream(u)?.use { it.readBytes() }?.contentEquals(b) == true
        }.getOrDefault(false)
        val ok = put(bytes) || put(bytes)
        if (!ok && old != null) put(old)
        if (ok || old == null) spare?.delete()
        if (ok) GitSync.wrote(context)
        return ok
    }

    private val locks = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.sync.Mutex>()

    /**
     * One lock per note, held by everything that reads a note, merges into it and writes it back: a save from
     * the Save sheet and a save by itself never write the same note at once. [path] is the note's place in
     * the vault, with or without ".md"; case does not count, as on the phone's storage.
     */
    fun lockFor(path: String): kotlinx.coroutines.sync.Mutex =
        locks.getOrPut(path.trim('/').removeSuffix(".md").lowercase()) { kotlinx.coroutines.sync.Mutex() }

    /**
     * Writes a merged note, unless it changed since it was read. [read] is the text the merge started from and
     * [text] the merged text. Holding the note's lock, it reads the file again: when someone changed it
     * meanwhile (Obsidian, sync, another save), [again] merges into the new text instead, so their change is
     * kept. Nothing is written when the merge adds nothing. False only when the write failed.
     */
    suspend fun update(context: Context, path: String, uri: String, read: String, text: String, again: (String) -> String): Boolean {
        // After a long gap with no sync, GitSync pulls first: a note changed on the computer comes in, and [again] merges into it.
        GitSync.beforeWrite(context)
        return lockFor(path).withLock {
            val now = readText(context, uri) ?: return@withLock false
            // A Windows note keeps its "\r\n" line ends.
            val out = app.obsi.core.data.ObsidianText.lineEnds(if (now == read) text else again(now), now)
            out == now || writeText(context, uri, out)
        }
    }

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
            // The phone's storage does not tell "obsi" from "Obsi": never make a second folder that only differs in case.
            dir = dir.listFiles().firstOrNull { it.isDirectory && it.name.equals(part, ignoreCase = true) } ?: dir.createDirectory(part)
                ?: return SendResult(false, "Could not create the folder \"$part\".")
        }
        // The folder is listed once: each findFile lists it again, which is slow in a big folder.
        val files = dir.listFiles().filter { it.isFile }
        val taken = files.mapNotNull { it.name?.lowercase() }.toHashSet()
        val existing = files.firstOrNull { it.name.equals("${note.name}.md", ignoreCase = true) }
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
                while ("${note.name} $n.md".lowercase() in taken) n++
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
            if (!writeText(context, target.uri.toString(), withPictures)) return SendResult(false, "Could not write the file.")
            val where = note.folder.split("/").filter { it.isNotBlank() } + target.name.orEmpty().removeSuffix(".md")
            SendResult(true, "Saved ${target.name}.", where.joinToString("/"), target.uri.toString())
        }.getOrElse { SendResult(false, "Could not write the file.") }
    }
}
