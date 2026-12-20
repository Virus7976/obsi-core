package app.obsi.core.obsidian

import android.content.Context
import app.obsi.core.data.AppSettings

/**
 * One Obsidian Bases file, `Obsi/Obsi.base`: a table of every note an Obsi app made (each has an `obsi_id`),
 * grouped by its type, newest change first. Written once. A file already there is never written over, so
 * you can change it in Obsidian and keep it.
 */
object ObsiBase {
    const val FILE = "Obsi.base"

    /** The file's text: Bases YAML (filters, views). */
    val text: String = """
        |filters:
        |  and:
        |    - file.hasProperty("obsi_id")
        |properties:
        |  file.name:
        |    displayName: Note
        |  note.type:
        |    displayName: Type
        |  note.app:
        |    displayName: App
        |  note.highlights:
        |    displayName: Highlights
        |  note.updated:
        |    displayName: Updated
        |views:
        |  - type: table
        |    name: Obsi notes
        |    groupBy:
        |      property: note.type
        |      direction: ASC
        |    order:
        |      - file.name
        |      - note.app
        |      - note.highlights
        |      - note.updated
        |      - note.source
        |    sort:
        |      - property: note.updated
        |        direction: DESC
        |""".trimMargin()

    /** Vaults already checked since the app started, so each save does not look again. */
    private val done = java.util.Collections.synchronizedSet(HashSet<String>())

    /**
     * Puts `Obsi.base` in the top Obsi folder of the linked vault when it is not there. Never writes over one.
     * Cheap to call after every save: it looks once per vault while the app runs. True when it wrote the file.
     */
    fun ensure(context: Context, s: AppSettings): Boolean = runCatching {
        val vault = s.linkedVault(s.vault) ?: return false
        if (vault in done) return false
        val dir = VaultNotes.folder(context, s, ObsiFolder.root(s), true) ?: return false
        if (dir.findFile(FILE) != null) { done += vault; return false }
        val file = dir.createFile("application/octet-stream", FILE) ?: return false
        context.contentResolver.openOutputStream(file.uri, "wt")!!.bufferedWriter().use { it.write(text) }
        GitSync.wrote(context)
        done += vault
        true
    }.getOrDefault(false)
}
