package app.obsi.core.obsidian

import android.content.Context
import app.obsi.core.data.AppSettings
import app.obsi.core.data.ClipMemo
import app.obsi.core.data.ClipTemplate
import app.obsi.core.data.Highlight
import app.obsi.core.data.NoteName
import app.obsi.core.data.NoteRef
import app.obsi.core.data.ObsidianText
import app.obsi.core.data.VaultStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * "Save by itself" and "Keep clipped notes up to date", the same in every Obsi app.
 * It uses the same template, folder and tags as your last clip of the item.
 * If the item already has a note, it adds only what is missing. Nothing opens, nothing is asked:
 * a new note is saved even when some fields are empty, and you fill them in Obsidian when you want.
 */
object AutoSave {
    /** One item to save: what the app knows about it, and how it builds and merges its note. */
    interface Item {
        val highlights: List<Highlight>
        val lastClip: ClipMemo?
        /** Where its note was saved last, or blank. */
        val notePath: String
        val noteVault: String
        /** Its address, which finds its note in the vault. Blank when it has none. */
        val url: String
        val title: String
        /** The item's id in the app, which an obsi_id property in its note names. Blank when unknown. */
        val itemId: String get() = ""
        /**
         * The item's own way of writing its note, for things whose note is not made from your templates (a movie, which
         * Reel reads). Its note then has the name and folder [build] gives it. Null: your templates, as for a video.
         */
        val ownTemplate: ClipTemplate? get() = null
        /** True when the note is worth writing with no highlights yet (a movie you rated or logged, for Reel). */
        val noteWithoutHighlights: Boolean get() = false
        /**
         * True when [text], a note already at this item's name, is this item's although it names no obsi_id or source
         * of it: a movie note an older version wrote for the same film. Then it is added to, never copied to "Title 1".
         */
        fun owns(text: String): Boolean = false
        fun build(template: ClipTemplate, overrides: Map<String, String> = emptyMap(), name: String? = null, folder: String? = null, vault: String? = null): BuiltNote
        fun merge(old: String, note: BuiltNote): NoteMerge.Merged
        /** Its note is up to date now: set its clipped time. */
        fun touched()
        /** Its note was saved: remember where and how, for next time. */
        fun saved(vault: String, notePath: String, memo: ClipMemo)
    }

    /** The start of every message that means the note was not written, so it should be tried again later. */
    const val NOT_SAVED = "Not saved to Obsidian: "

    /** What [run] gives back when the note to keep up to date is not in the vault any more (moved, renamed, removed). */
    const val NOT_FOUND = NOT_SAVED + "note not found."

    /** False when [run] gave back a skip or a failure, so it should be tried again later. */
    fun worked(message: String?): Boolean = message == null ||
        !(message.startsWith(NOT_SAVED) || message.startsWith("Auto-save skipped") || message.startsWith("Auto-save failed"))

    /** True when [message] says the item's note is gone: trying again will not help, saving a new one will. */
    fun notFound(message: String?): Boolean = message == NOT_FOUND

    /** The reason in a few words, for "3 notes waiting: vault access lost". */
    fun reason(message: String): String {
        val m = message.lowercase()
        return when {
            "vault folder" in m || "pick it again" in m || "write access" in m || "could not read your vault" in m || "cannot open the vault" in m -> "vault access lost"
            "template" in m -> "no template"
            "not found" in m -> "note not found"
            else -> message.removePrefix(NOT_SAVED).removePrefix("Auto-save skipped: ").removePrefix("Auto-save failed. ")
                .removePrefix("Auto-save failed: ").trim().trimEnd('.').replaceFirstChar { it.lowercase() }
        }
    }

    /**
     * True when [value] (an obsi_id property) names the item [itemId] of this app: "obsitube:abc" or "abc".
     * Another app's item with the same id (a video in ObsiTube and in ObsiLearn) is not this one.
     */
    internal fun ownsId(value: String, itemId: String): Boolean {
        if (itemId.isBlank()) return false
        val v = value.trim().trim('"', '\'')
        if (v == itemId) return true
        return v.endsWith(":$itemId") && v.substringBeforeLast(":$itemId").contains(app.obsi.core.Brand.app.name, ignoreCase = true)
    }

    /** True when the note [text] is this item's: its source is the item's address, or its obsi_id is the item's. */
    internal fun sameItem(text: String, url: String, itemId: String): Boolean {
        val p = app.obsi.core.data.ObsidianText.parse(text)
        if (url.isNotBlank() && p.source.isNotBlank() && app.obsi.core.link.Sources.same(p.source, url)) return true
        return VaultTemplate.values(p.frontmatter)["obsi_id"].orEmpty().any { ownsId(it, itemId) }
    }

    /**
     * The item's note in [index]: first by its obsi_id (a note moved or renamed in Obsidian keeps that), then
     * where it was saved, then by its address, then by an older obsi_id written without the app's name.
     */
    internal fun findInIndex(index: app.obsi.core.data.VaultIndex, notePath: String, url: String, itemId: String): NoteRef? =
        itemId.takeIf { it.isNotBlank() }?.let { index.noteForId(NoteKit.obsiId(it)) }
            ?: notePath.takeIf { it.isNotBlank() }?.let { index.noteAt(it) }
            // A blank address would match some other note with no source.
            ?: url.takeIf { it.isNotBlank() }?.let { index.noteForSource(it) }
            ?: itemId.takeIf { it.isNotBlank() }?.let { id -> index.notes.firstOrNull { n -> n.props["obsi_id"].orEmpty().any { ownsId(it, id) } } }

    /**
     * The file at [path] in the vault, looked up on the storage itself and not in the index, which can be a
     * minute old (or older, on a second phone, right after Obsidian Sync brought the note). Case does not count.
     * Gives its index entry, read from the file, or null when there is no such file.
     */
    private fun fileAt(context: Context, treeUri: String, path: String): Pair<NoteRef, String>? = runCatching { fileAtOrNull(context, treeUri, path) }.getOrNull()

    private fun fileAtOrNull(context: Context, treeUri: String, path: String): Pair<NoteRef, String>? {
        val parts = path.trim('/').removeSuffix(".md").split('/').filter { it.isNotBlank() }
        if (parts.isEmpty()) return null
        var dir = androidx.documentfile.provider.DocumentFile.fromTreeUri(context, android.net.Uri.parse(treeUri)) ?: return null
        val real = ArrayList<String>()
        for (p in parts.dropLast(1)) {
            dir = dir.listFiles().firstOrNull { it.isDirectory && it.name.equals(p, ignoreCase = true) } ?: return null
            real += dir.name ?: p
        }
        val f = dir.listFiles().firstOrNull { it.isFile && it.name.equals(parts.last() + ".md", ignoreCase = true) } ?: return null
        real += (f.name ?: (parts.last() + ".md")).removeSuffix(".md").removeSuffix(".MD")
        val text = Sender.readText(context, f.uri.toString()) ?: return null
        return app.obsi.core.data.VaultScanner.refOf(real.joinToString("/") + ".md", f.uri.toString(), f.lastModified(), text) to text
    }

    /**
     * A short sentence to show, or null when there was nothing to do.
     * [onlyExisting]: keep a clipped note up to date. It adds to the note the item was clipped into, in the
     * vault it was clipped to, and never makes a new one; [NOT_FOUND] when that note is not there any more.
     */
    suspend fun run(context: Context, s: AppSettings, vaults: VaultStore, item: Item, onlyExisting: Boolean = false): String? = withContext(Dispatchers.IO) {
        // Nothing highlighted, nothing to lose.
        if (item.highlights.isEmpty() && !item.noteWithoutHighlights) return@withContext null
        val own = item.ownTemplate
        val template = own
            ?: s.templates.firstOrNull { it.id == item.lastClip?.templateId }
            ?: s.templates.firstOrNull { it.id == s.selectedTemplateId }
            ?: s.templates.firstOrNull()
            ?: return@withContext NOT_SAVED + "add a template in Settings."
        // An item with its own way of writing keeps its own name and folder: nothing from a template's last clip.
        val memo = if (own != null) null else item.lastClip?.takeIf { it.templateId == template.id }
        val base = item.build(template)

        // An update goes to the vault the note is in, even when the template changed since.
        val vault = item.noteVault.takeIf { onlyExisting && it in s.vaults } ?: memo?.vault?.takeIf { it in s.vaults } ?: base.vault
        val key = s.linkedVault(vault) ?: return@withContext NOT_SAVED + "pick your vault folder in Settings."
        val folderUri = s.vaultFolders[key] ?: s.vaultFolderUri
        if (folderUri.isBlank()) return@withContext NOT_SAVED + "pick your vault folder in Settings."

        // Know what is already in the vault, so a second run adds to the note and never makes a copy.
        vaults.refresh(key)
        var waited = 0
        while (vaults.indexes.value[key] == null && waited < 40) { delay(500); waited++ }
        while (vaults.busy.value.containsKey(key) && waited < 60) { delay(500); waited++ }
        // Without the index there is no way to tell, and a copy is worse than a late save.
        val index = vaults.indexes.value[key] ?: return@withContext NOT_SAVED + "could not read your vault."
        var existing: NoteRef? = findInIndex(index, item.notePath, item.url, item.itemId)
        // The index can be behind: the note it was saved to may be there all the same.
        if (existing == null && item.notePath.isNotBlank()) fileAt(context, folderUri, item.notePath)?.let { (ref, _) -> existing = ref }

        val tagsProp = base.properties.firstOrNull { it.type == "multitext" && it.property.name.equals("tags", true) }
        val tags = memo?.tags?.takeIf { it.isNotEmpty() }
            ?: tagsProp?.let { NoteKit.splitList(it.value).map { t -> t.removePrefix("#").trim('"') } }.orEmpty()
        val overrides = (memo?.values.orEmpty()) + (tagsProp?.let { mapOf(it.property.id to tags.joinToString(",")) } ?: emptyMap())
        val folder = memo?.folder?.takeIf { it.isNotBlank() } ?: base.folder
        val name = if (onlyExisting || own != null) memo?.name?.ifBlank { null } ?: base.name else if (s.nameSchema) {
            val today = java.time.LocalDate.now()
            val subject = s.nameSubject.ifBlank { "clipping" }
            val prefix = NoteName.prefix(today, subject, item.title)
            val dir = folder.trim('/')
            val v = NoteName.nextVersion(index.notes.filter { it.path.substringBeforeLast('/', "") == dir }.map { it.name }, prefix)
            NoteName.build(today, subject, item.title, v)
        } else memo?.name?.ifBlank { null } ?: base.name
        val note = item.build(template, overrides, name, folder, vault)

        // Before making a note, look at the storage itself: a note of this item already at that name (made
        // a moment ago, or brought by sync after the index was read) is added to, never copied to "Title 1".
        if (existing == null && !onlyExisting) fileAt(context, folderUri, note.path)?.let { (ref, text) ->
            if (sameItem(text, item.url, item.itemId) || item.owns(text)) existing = ref
        }
        if (onlyExisting && existing == null) return@withContext NOT_FOUND

        val notePath: String
        val message: String
        val found = existing
        if (found != null) {
            val dirOf = found.path.substringBeforeLast('/', "")
            var wrote: String? = null
            val result = Sender.lockFor(found.path).withLock {
                // Read under the lock, so a save from the Save sheet cannot land between the read and the write.
                val old = Sender.readText(context, found.uri) ?: return@withLock "read"
                val merged = merge(item, old, note)
                if (!merged.changed) return@withLock "same"
                val text = Sender.withVaultPictures(context, folderUri, dirOf, ObsidianText.lineEnds(merged.text, old))
                // Read once more just before writing: Obsidian or sync may have changed the note while it merged.
                val now = Sender.readText(context, found.uri) ?: return@withLock "read"
                val out = if (now == old) text else Sender.withVaultPictures(context, folderUri, dirOf, ObsidianText.lineEnds(merge(item, now, note).text, now))
                if (out == now) return@withLock "same"
                if (!Sender.writeText(context, found.uri, out)) return@withLock "write"
                wrote = out
                "ok"
            }
            when (result) {
                "read" -> return@withContext NOT_SAVED + "could not read ${found.name}."
                "write" -> return@withContext NOT_SAVED + "could not write ${found.name}."
                "same" -> {
                    // Nothing new: the note is up to date, so it is not looked at again until something changes.
                    if (onlyExisting) item.touched()
                    return@withContext null
                }
            }
            wrote?.let { vaults.patch(key, app.obsi.core.data.VaultScanner.refOf(found.path, found.uri, System.currentTimeMillis(), it)) }
            notePath = found.path
            message = "Saved to ${found.name}."
        } else {
            val r = Sender.lockFor(note.path).withLock { Sender.saveFile(context, note, folderUri) }
            if (!r.ok) return@withContext NOT_SAVED + r.message.replaceFirstChar { it.lowercase() }
            notePath = r.path.ifBlank { note.path }
            if (r.uri.isNotBlank()) vaults.patch(key, app.obsi.core.data.VaultScanner.refOf("$notePath.md", r.uri, System.currentTimeMillis(), note.markdown))
            message = "Saved ${notePath.substringAfterLast('/')} to Obsidian."
        }
        if (onlyExisting) item.touched() else item.saved(vault, notePath, ClipMemo(template.id, name, folder, vault, overrides, tags))
        // The one Bases table of every Obsi note, put in once per vault (never written over).
        ObsiBase.ensure(context, s)
        message
    }

    /** The merge, on text with plain line ends: a Windows note ("\r\n") merges the same as any other. */
    private fun merge(item: Item, old: String, note: BuiltNote): NoteMerge.Merged =
        item.merge(if (ObsidianText.crlf(old)) old.replace("\r\n", "\n") else old, note)

    /**
     * Keeps "Save by itself" from saving the same highlights twice. A save marks them done only when it
     * worked, so a failed one runs again at the next chance. Only one save of an item runs at a time, since
     * two at once could both make a new note; a call that comes in meanwhile is kept and runs after it.
     */
    class Guard {
        private val done = ConcurrentHashMap<String, List<Highlight>>()
        private val running = ConcurrentHashMap<String, List<Highlight>>()
        private val again = ConcurrentHashMap.newKeySet<String>()

        /** True when a save of [highlights] should start now. */
        fun begin(id: String, highlights: List<Highlight>): Boolean {
            if (done[id] == highlights) return false
            // putIfAbsent: two callers at once, only one gets to save.
            val was = running.putIfAbsent(id, highlights) ?: return true
            if (was != highlights) again += id
            return false
        }

        /**
         * The save of [highlights] ended; [ok] when it worked. True when a call came in while it ran with
         * other highlights, so the caller should save again now.
         */
        fun end(id: String, highlights: List<Highlight>, ok: Boolean): Boolean {
            if (ok) done[id] = highlights
            running.remove(id)
            return again.remove(id)
        }
    }
}
