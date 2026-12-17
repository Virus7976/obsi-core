package app.obsi.core.obsidian

import android.content.Context
import app.obsi.core.data.AppSettings
import app.obsi.core.data.ClipMemo
import app.obsi.core.data.ClipTemplate
import app.obsi.core.data.Highlight
import app.obsi.core.data.NoteName
import app.obsi.core.data.VaultStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
        fun build(template: ClipTemplate, overrides: Map<String, String> = emptyMap(), name: String? = null, folder: String? = null, vault: String? = null): BuiltNote
        fun merge(old: String, note: BuiltNote): NoteMerge.Merged
        /** Its note is up to date now: set its clipped time. */
        fun touched()
        /** Its note was saved: remember where and how, for next time. */
        fun saved(vault: String, notePath: String, memo: ClipMemo)
    }

    /** False when [run] gave back a skip or a failure, so it should be tried again later. */
    fun worked(message: String?): Boolean = message == null || !(message.startsWith("Auto-save skipped") || message.startsWith("Auto-save failed"))

    /**
     * A short sentence to show, or null when there was nothing to do.
     * [onlyExisting]: keep a clipped note up to date. It adds to the note the item was clipped into, in the
     * vault it was clipped to, and never makes a new one; it does nothing when that note is not found.
     */
    suspend fun run(context: Context, s: AppSettings, vaults: VaultStore, item: Item, onlyExisting: Boolean = false): String? = withContext(Dispatchers.IO) {
        // Nothing highlighted, nothing to lose.
        if (item.highlights.isEmpty()) return@withContext null
        val template = s.templates.firstOrNull { it.id == item.lastClip?.templateId }
            ?: s.templates.firstOrNull { it.id == s.selectedTemplateId }
            ?: s.templates.firstOrNull()
            ?: return@withContext "Auto-save skipped: add a template in Settings."
        val memo = item.lastClip?.takeIf { it.templateId == template.id }
        val base = item.build(template)

        // An update goes to the vault the note is in, even when the template changed since.
        val vault = item.noteVault.takeIf { onlyExisting && it in s.vaults } ?: memo?.vault?.takeIf { it in s.vaults } ?: base.vault
        val key = s.linkedVault(vault) ?: return@withContext "Auto-save skipped: pick your vault folder in Settings."
        val folderUri = s.vaultFolders[key] ?: s.vaultFolderUri
        if (folderUri.isBlank()) return@withContext "Auto-save skipped: pick your vault folder in Settings."

        // Know what is already in the vault, so a second run adds to the note and never makes a copy.
        vaults.refresh(key)
        var waited = 0
        while (vaults.indexes.value[key] == null && waited < 40) { delay(500); waited++ }
        while (vaults.busy.value.containsKey(key) && waited < 60) { delay(500); waited++ }
        val index = vaults.indexes.value[key]
        // A blank address would match some other note with no source.
        val existing = item.notePath.takeIf { it.isNotBlank() }?.let { p -> index?.noteAt(p) }
            ?: item.url.takeIf { it.isNotBlank() }?.let { index?.noteForSource(it) }
        if (onlyExisting && existing == null) return@withContext null
        // Without the index there is no way to tell, and a copy is worse than a late save.
        if (index == null) return@withContext "Auto-save skipped: could not read your vault."

        val tagsProp = base.properties.firstOrNull { it.type == "multitext" && it.property.name.equals("tags", true) }
        val tags = memo?.tags?.takeIf { it.isNotEmpty() }
            ?: tagsProp?.let { NoteKit.splitList(it.value).map { t -> t.removePrefix("#").trim('"') } }.orEmpty()
        val overrides = (memo?.values.orEmpty()) + (tagsProp?.let { mapOf(it.property.id to tags.joinToString(",")) } ?: emptyMap())
        val folder = memo?.folder?.takeIf { it.isNotBlank() } ?: base.folder
        val name = if (onlyExisting) memo?.name?.ifBlank { null } ?: base.name else if (s.nameSchema) {
            val today = java.time.LocalDate.now()
            val subject = s.nameSubject.ifBlank { "clipping" }
            val prefix = NoteName.prefix(today, subject, item.title)
            val dir = folder.trim('/')
            val v = NoteName.nextVersion(index.notes.filter { it.path.substringBeforeLast('/', "") == dir }.map { it.name }, prefix)
            NoteName.build(today, subject, item.title, v)
        } else memo?.name?.ifBlank { null } ?: base.name
        val note = item.build(template, overrides, name, folder, vault)

        val notePath: String
        val message: String
        if (existing != null) {
            val old = Sender.readText(context, existing.uri) ?: return@withContext "Auto-save skipped: could not read ${existing.name}."
            val merged = item.merge(old, note)
            if (!merged.changed) {
                // Nothing new: the note is up to date, so it is not looked at again until something changes.
                if (onlyExisting) item.touched()
                return@withContext null
            }
            if (!Sender.writeText(context, existing.uri, Sender.withVaultPictures(context, folderUri, existing.path.substringBeforeLast('/', ""), merged.text))) return@withContext "Auto-save failed: could not write ${existing.name}."
            notePath = existing.path
            message = "Saved to ${existing.name}."
        } else {
            val r = Sender.saveFile(context, note, folderUri)
            if (!r.ok) return@withContext "Auto-save failed. " + r.message
            notePath = note.path
            message = "Saved ${note.name} to Obsidian."
        }
        vaults.refresh(key, force = true)
        if (onlyExisting) item.touched() else item.saved(vault, notePath, ClipMemo(template.id, name, folder, vault, overrides, tags))
        message
    }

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
