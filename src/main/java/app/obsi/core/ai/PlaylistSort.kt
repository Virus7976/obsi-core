package app.obsi.core.ai

import android.content.Context
import app.obsi.core.data.Playlist
import app.obsi.core.data.PlaylistTree
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Sorts playlists into folders. The AI sees each playlist's name and a few of its video titles, by number,
 * and answers with a folder tree that names playlists by those numbers. Nothing changes until the person
 * has seen the plan and taps Apply; [apply] then makes the folders and moves the playlists.
 *
 * Token use stays small: at most 80 playlists, 4 titles each, cut to 60 characters, and a tight reply.
 */
object PlaylistSort {
    data class Folder(val name: String, val items: List<Int>, val folders: List<Folder> = emptyList())
    data class Plan(val folders: List<Folder>) {
        val isEmpty get() = folders.isEmpty()
    }

    /** One line of the preview: how deep it sits, its name, and whether it is a folder. */
    data class Line(val depth: Int, val title: String, val folder: Boolean)

    const val MAX_LISTS = 80
    private const val MAX_DEPTH = 3

    private val system = """
        You sort someone's video playlists into folders, like folders on a computer.
        Group playlists by topic or purpose. Use short plain folder names (one to three words), in the person's language.
        Reuse an existing folder name when it fits. Nest a folder only when a group is large and splits clearly.
        Every folder must hold at least two playlists, counting the folders inside it. Leave a playlist out when it fits nowhere.
        Answer with JSON only: {"folders":[{"name":"Motivation","items":[1,4],"folders":[{"name":"Talks","items":[2,3]}]}]}
        The numbers are the playlist numbers given. Use each number once at most.
    """.trimIndent()

    /** The message for the AI: existing folders, then each playlist with a few of its videos. */
    fun prompt(lists: List<Playlist>, folders: List<String>, titleOf: (String) -> String?): String = buildString {
        if (folders.isNotEmpty()) appendLine("Existing folders: " + folders.joinToString(", "))
        appendLine("Playlists:")
        lists.take(MAX_LISTS).forEachIndexed { i, p ->
            val sample = p.videoIds.asSequence().mapNotNull(titleOf).filter { it.isNotBlank() }.take(4)
                .map { it.trim().take(60) }.toList()
            append(i + 1).append(". ").append(p.title.take(80))
            if (sample.isNotEmpty()) append(" — ").append(sample.joinToString(" | "))
            appendLine()
        }
    }

    /**
     * Reads the AI's answer. Numbers outside 1..[count] are dropped, each playlist goes in the first folder
     * that names it, names are tidied, and a folder left with nothing inside is dropped. Null when the answer
     * is not a folder tree at all.
     */
    fun parse(reply: String, count: Int): Plan? {
        val o = Ai.jsonObject(reply) ?: return null
        val raw = o["folders"] as? JsonArray ?: return null
        val used = HashSet<Int>()
        fun read(arr: JsonArray, depth: Int): List<Folder> {
            if (depth > MAX_DEPTH) return emptyList()
            val seenNames = HashSet<String>()
            return arr.mapNotNull { el ->
                val f = el as? JsonObject ?: return@mapNotNull null
                val name = cleanName(f["name"]?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }.orEmpty())
                if (name.isEmpty() || !seenNames.add(name.lowercase())) return@mapNotNull null
                val items = (f["items"] as? JsonArray).orEmpty().mapNotNull { runCatching { it.jsonPrimitive.intOrNull }.getOrNull() }
                    .filter { it in 1..count && used.add(it) }
                val inner = (f["folders"] as? JsonArray)?.let { read(it, depth + 1) }.orEmpty()
                if (items.isEmpty() && inner.isEmpty()) null else Folder(name, items, inner)
            }
        }
        return Plan(read(raw, 1))
    }

    /** A folder name as it will be shown: one line, no slashes or quotes at the ends, at most 40 characters. */
    fun cleanName(s: String): String = s.replace(Regex("""\s+"""), " ").trim().trim('"', '\'', '/', '.').trim().take(40).trim()

    /** The plan as lines to show before anything changes. [names] gives playlist N's name (1-based). */
    fun preview(plan: Plan, names: (Int) -> String): List<Line> {
        val out = ArrayList<Line>()
        fun walk(fs: List<Folder>, depth: Int) {
            for (f in fs) {
                out += Line(depth, f.name, true)
                walk(f.folders, depth + 1)
                f.items.forEach { out += Line(depth + 1, names(it), false) }
            }
        }
        walk(plan.folders, 0)
        return out
    }

    /** How many playlists the plan moves. */
    fun moved(plan: Plan): Int {
        fun n(fs: List<Folder>): Int = fs.sumOf { it.items.size + n(it.folders) }
        return n(plan.folders)
    }

    /**
     * The whole playlist list after the plan, inside [here] ("" for the top). [lists] are the playlists the
     * numbers point at, in the order they were sent. A folder that already sits at the same place with the
     * same name is used again rather than made twice. [newId] makes each new folder's id.
     */
    fun apply(all: List<Playlist>, here: String, plan: Plan, lists: List<Playlist>, newId: () -> String, now: Long = System.currentTimeMillis()): List<Playlist> {
        val out = all.toMutableList()
        fun folderIn(parent: String, name: String): String {
            out.firstOrNull { it.folder && PlaylistTree.parentOf(out, it) == parent && it.title.equals(name, ignoreCase = true) }?.let { return it.id }
            val f = Playlist(newId(), name, importedAt = now, folder = true, parent = parent)
            out += f
            return f.id
        }
        fun walk(fs: List<Folder>, parent: String) {
            for (f in fs) {
                val id = folderIn(parent, f.name)
                walk(f.folders, id)
                for (n in f.items) {
                    val p = lists.getOrNull(n - 1) ?: continue
                    val i = out.indexOfFirst { it.id == p.id }
                    if (i >= 0 && PlaylistTree.canMove(out, p.id, id)) out[i] = out[i].copy(parent = id)
                }
            }
        }
        walk(plan.folders, here)
        return out
    }

    /** Asks the AI for a plan for [lists], the playlists right inside one folder. Null when it could not. */
    suspend fun ask(context: Context, lists: List<Playlist>, folders: List<String>, titleOf: (String) -> String?): Plan? = withContext(Dispatchers.IO) {
        val sent = lists.take(MAX_LISTS)
        if (sent.size < 2) return@withContext null
        val reply = runCatching { metered("sort") { Ai.ask(context, system, prompt(sent, folders, titleOf), fast = true, jsonOut = true, maxTokens = 1500) } }.getOrNull()
            ?: return@withContext null
        parse(reply, sent.size)?.takeIf { !it.isEmpty }
    }
}
