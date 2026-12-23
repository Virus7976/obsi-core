package app.obsi.core.ai

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import app.obsi.core.ObsiHost
import app.obsi.core.data.AppSettings
import app.obsi.core.obsidian.GitSync
import app.obsi.core.obsidian.ObsiFolder
import app.obsi.core.obsidian.VaultNotes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * What the Analyze feature needs from the vault. Paths are vault paths with `.md` ("Obsi/ObsiTube/People/Ada.md").
 * [SafVault] is the phone's linked vault; tests use a map.
 */
interface AnalysisVault {
    /** The app's own folder, like "Obsi/ObsiTube". The app writes only under it (and a template, when you say yes). */
    val appFolder: String

    /** The vault's name, for opening a note in Obsidian. */
    val vaultName: String

    /** Every note in the vault. Aliases are read for the notes in the app's own entity folders. */
    suspend fun notes(): List<AnalysisPlan.VaultNote>

    suspend fun read(path: String): String?

    /** Makes a new note. False when one is there already (never written over) or it fails. */
    suspend fun create(path: String, text: String): Boolean

    /** Writes over a note that exists (to add or take back a section). False when it fails. */
    suspend fun replace(path: String, text: String): Boolean

    suspend fun delete(path: String): Boolean

    /** Moves a note to the vault's .trash, where Obsidian can put it back. */
    suspend fun trash(path: String): Boolean

    /** The vault's templates folder (Templates core plugin, else Templater). Null when neither is set. */
    suspend fun templateFolder(): String?

    /** The vault's templates: path to text. */
    suspend fun templates(): Map<String, String>
}

/** The phone's linked vault, through the folder the person picked (Storage Access Framework). */
class SafVault(private val context: Context, private val s: AppSettings) : AnalysisVault {
    override val appFolder: String = ObsiFolder.of(s)
    override val vaultName: String = VaultNotes.vaultName(s)

    private val tree: Uri? = s.linkedVault(s.vault)?.let { s.vaultFolders[it] }?.let { runCatching { Uri.parse(it) }.getOrNull() }
    private val r get() = context.contentResolver

    private class Doc(val id: String, val name: String, val dir: Boolean)

    private fun kids(id: String): List<Doc> = runCatching {
        val t = tree ?: return emptyList()
        r.query(
            DocumentsContract.buildChildDocumentsUriUsingTree(t, id),
            arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE),
            null, null, null,
        )?.use { c ->
            val out = ArrayList<Doc>(c.count)
            while (c.moveToNext()) out += Doc(c.getString(0), c.getString(1).orEmpty(), c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR)
            out
        }.orEmpty()
    }.getOrDefault(emptyList())

    override suspend fun notes(): List<AnalysisPlan.VaultNote> = withContext(Dispatchers.IO) {
        val t = tree ?: return@withContext emptyList()
        val rootId = runCatching { DocumentsContract.getTreeDocumentId(t) }.getOrNull() ?: return@withContext emptyList()
        val out = ArrayList<AnalysisPlan.VaultNote>()
        val own = AnalysisPlan.run { listOf("person", "place", "work", "organisation", "concept").map { "$appFolder/${folderOf(it)}/" } }
        var read = 0
        // Breadth first, Obsidian's own and hidden folders left out; a very large vault stops at MAX_NOTES.
        val queue = ArrayDeque(listOf(rootId to ""))
        while (queue.isNotEmpty() && out.size < MAX_NOTES) {
            val (id, path) = queue.removeFirst()
            if (path.count { it == '/' } > 12) continue
            kids(id).forEach { d ->
                if (d.name.startsWith(".")) return@forEach
                val p = if (path.isEmpty()) d.name else "$path/${d.name}"
                if (d.dir) queue.addLast(d.id to p)
                else if (d.name.endsWith(".md", true)) {
                    val aliases = if (read < MAX_ALIAS_READS && own.any { p.startsWith(it) }) {
                        read++
                        head(DocumentsContract.buildDocumentUriUsingTree(t, d.id))?.let { AnalysisPlan.listValues(AnalysisPlan.splitFront(it).first, "aliases") }.orEmpty()
                    } else emptyList()
                    out += AnalysisPlan.VaultNote(p, aliases)
                }
            }
        }
        out
    }

    /** The first lines of a note, enough for its frontmatter. */
    private fun head(uri: Uri): String? = runCatching {
        r.openInputStream(uri)?.bufferedReader()?.use { rd -> buildString { repeat(40) { rd.readLine()?.let { append(it).append('\n') } ?: return@buildString } } }
    }.getOrNull()

    private fun file(path: String): DocumentFile? {
        val parent = path.substringBeforeLast('/', "")
        return VaultNotes.folder(context, s, parent, false)?.findFile(path.substringAfterLast('/'))?.takeIf { it.isFile }
    }

    override suspend fun read(path: String): String? = withContext(Dispatchers.IO) {
        val f = file(path) ?: return@withContext null
        runCatching { r.openInputStream(f.uri)?.bufferedReader()?.use { it.readText() } }.getOrNull()
    }

    override suspend fun create(path: String, text: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val dir = VaultNotes.folder(context, s, path.substringBeforeLast('/', ""), true) ?: return@runCatching false
            val name = path.substringAfterLast('/')
            if (dir.findFile(name) != null) return@runCatching false
            val f = dir.createFile("application/octet-stream", name) ?: return@runCatching false
            r.openOutputStream(f.uri, "w")!!.bufferedWriter().use { it.write(text) }
            GitSync.wrote(context)
            true
        }.getOrDefault(false)
    }

    override suspend fun replace(path: String, text: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val f = file(path) ?: return@runCatching false
            r.openOutputStream(f.uri, "wt")!!.bufferedWriter().use { it.write(text) }
            GitSync.wrote(context)
            true
        }.getOrDefault(false)
    }

    override suspend fun delete(path: String): Boolean = withContext(Dispatchers.IO) {
        runCatching { file(path)?.delete() == true }.getOrDefault(false).also { if (it) GitSync.wrote(context) }
    }

    override suspend fun trash(path: String): Boolean = withContext(Dispatchers.IO) {
        ObsiFolder.trash(context, s, path.substringBeforeLast('/', ""), path.substringAfterLast('/')).also { if (it) GitSync.wrote(context) }
    }

    private fun json(path: String): JsonObject? = file(path)?.let { f ->
        runCatching { r.openInputStream(f.uri)?.bufferedReader()?.use { it.readText() } }.getOrNull()
    }?.let { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() }

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull?.trim()?.trim('/').orEmpty()

    override suspend fun templateFolder(): String? = withContext(Dispatchers.IO) {
        json(".obsidian/templates.json")?.str("folder")?.ifBlank { null }
            ?: json(".obsidian/plugins/templater-obsidian/data.json")?.str("templates_folder")?.ifBlank { null }
    }

    override suspend fun templates(): Map<String, String> = withContext(Dispatchers.IO) {
        val folders = listOfNotNull(
            json(".obsidian/templates.json")?.str("folder")?.ifBlank { null },
            json(".obsidian/plugins/templater-obsidian/data.json")?.str("templates_folder")?.ifBlank { null },
        ).ifEmpty { listOf("Templates") }.distinct()
        val out = LinkedHashMap<String, String>()
        folders.forEach { folder ->
            fun walk(d: DocumentFile, p: String, depth: Int) {
                d.listFiles().forEach { c ->
                    val cp = "$p/${c.name}"
                    if (c.isDirectory && depth < 3) walk(c, cp, depth + 1)
                    else if (c.isFile && c.name.orEmpty().endsWith(".md") && out.size < 200) {
                        runCatching { r.openInputStream(c.uri)?.bufferedReader()?.use { it.readText() } }.getOrNull()?.let { out[cp] = it }
                    }
                }
            }
            VaultNotes.folder(context, s, folder, false)?.let { runCatching { walk(it, folder, 1) } }
        }
        out
    }

    companion object {
        const val MAX_NOTES = 40_000
        const val MAX_ALIAS_READS = 3_000

        /** The linked vault of this app, or null when no vault folder is picked. */
        fun of(context: Context): SafVault? {
            val s = (context.applicationContext as? ObsiHost)?.settings?.value ?: return null
            if (!VaultNotes.hasVault(s)) return null
            return SafVault(context.applicationContext, s)
        }
    }
}
