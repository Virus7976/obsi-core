package app.obsi.core.ai

import android.content.Context
import app.obsi.core.time.PathRow
import app.obsi.core.time.TimePaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/** One change the person made to (or undid of) a suggestion: the note, the path it had, the path they wanted. */
@Serializable
data class TimeCorrection(val note: String, val from: String, val to: String, val at: Long = 0L)

/** What to do with an entry after its note is saved. */
data class TimeIdea(
    /** A better path, or null to keep the one it has. */
    val path: String?,
    /** #tags (without "#") to add to the note: only ones the person already uses. */
    val tags: List<String>,
    /** True: change the entry now (with Undo). False: show [path] as a faint one-tap chip. */
    val apply: Boolean,
)

/**
 * The path and tags for an entry, from its note (design §6): "Did homework for math" on School becomes
 * School/Math/Homework. Asked once, right after a note is saved; never on a timer.
 *
 * A move is made by itself only to a path that already exists, that the plain keyword match or the AI is
 * sure of, and that no past correction undid. Anything less sure is a chip. With AI off the keyword match
 * still works, a little weaker.
 */
object TimeTags {
    private val TAG = Regex("""(?:^|\s)#([\p{L}\p{N}_/-]+)""")
    private val WORD = Regex("""[\p{L}\p{N}]+""")

    /** The #tags written in a note, lower case, in order. */
    fun tagsIn(note: String): List<String> = TAG.findAll(note).map { it.groupValues[1].lowercase() }.distinct().toList()

    private fun words(s: String) = WORD.findAll(s.lowercase()).map { it.value }.toSet()

    /** A word of the note names this path's leaf, one of its keywords or one of its old names. */
    private fun names(note: Set<String>, path: String, row: PathRow?): Boolean {
        val leaf = TimePaths.leafOf(path).lowercase()
        val leafWords = words(leaf)
        if (leafWords.isNotEmpty() && leafWords.all { w -> note.any { it == w || (w.length >= 4 && it.startsWith(w)) || (it.length >= 4 && w.startsWith(it)) } }) return true
        if (row != null && row.keywords.any { it.lowercase() in note }) return true
        if (row != null && row.aliases.any { a -> words(TimePaths.leafOf(a)).let { it.isNotEmpty() && it.all { w -> w in note } } }) return true
        return false
    }

    /**
     * The plain keyword match, with no AI: the deepest known path under [current] whose name, keywords or old
     * names are in the note. Only one such path may match at its depth, or nothing is said.
     */
    fun plain(note: String, current: String, known: List<String>, rows: Map<String, PathRow>): String? {
        val w = words(note)
        if (w.isEmpty()) return null
        val under = known.filter { TimePaths.isUnder(it, current) && TimePaths.keyOf(it) != TimePaths.keyOf(current) }
        val hits = under.filter { p ->
            // Every level below the current one must be named, so "math" alone never jumps to Math/Homework.
            val extra = TimePaths.ancestors(p).drop(TimePaths.segments(current).size)
            extra.all { names(w, it, rows[TimePaths.keyOf(it)]) }
        }
        if (hits.isEmpty()) return null
        val deepest = hits.maxOf { TimePaths.segments(it).size }
        val top = hits.filter { TimePaths.segments(it).size == deepest }
        return top.singleOrNull()
    }

    /**
     * Whether an idea may be applied by itself: the path exists, it is not where the entry is now, and no
     * past correction moved a like entry away from it.
     */
    fun decide(current: String, idea: String?, sure: Boolean, known: List<String>, corrections: List<TimeCorrection>): TimeIdea? {
        val p = idea?.let { TimePaths.cleanPath(it) }?.takeIf { it.isNotEmpty() && TimePaths.keyOf(it) != TimePaths.keyOf(current) } ?: return null
        val exists = known.any { TimePaths.keyOf(it) == TimePaths.keyOf(p) }
        val undone = corrections.any { TimePaths.keyOf(it.from) == TimePaths.keyOf(p) && TimePaths.keyOf(it.to) == TimePaths.keyOf(current) }
        if (undone) return null
        return TimeIdea(p, emptyList(), apply = sure && exists)
    }

    /**
     * Asks once for the path and tags. [knownTags] are the person's own #tags; only those may be added.
     * Falls back to [plain] when AI is off or fails. Null when there is nothing to suggest.
     */
    suspend fun suggest(
        context: Context,
        note: String,
        current: String,
        known: List<String>,
        rows: Map<String, PathRow>,
        knownTags: List<String>,
        corrections: List<TimeCorrection>,
    ): TimeIdea? = withContext(Dispatchers.IO) {
        if (note.isBlank()) return@withContext null
        val plainPath = plain(note, current, known, rows)
        val fallback = decide(current, plainPath, sure = true, known, corrections)
        if (!Ai.readyNow) return@withContext fallback
        val have = tagsIn(note).toSet()
        val examples = corrections.takeLast(20).joinToString("\n") { "\"${it.note.take(80)}\" was on ${it.from}, belongs in ${it.to}" }
        val answer = runCatching {
            Ai.jsonObject(
                Ai.ask(
                    context,
                    "You file one entry of a person's time log. Each entry has a path like School/Math/Homework and their own note. " +
                        "Pick the path the note shows best: prefer one of their paths; you may add one new level under the current path " +
                        "only when the note clearly names it. Never move to an unrelated top level unless the note plainly says so. " +
                        "Also pick at most 2 of their own tags that fit; never invent a tag. " +
                        "Say sure: true only when the note leaves no doubt.\n" +
                        "Reply with JSON only: {\"path\": \"...\", \"tags\": [\"...\"], \"sure\": true}.",
                    buildString {
                        append("Their paths: ").append(known.take(120).joinToString(", ")).append('\n')
                        append("Their tags: ").append(knownTags.take(60).joinToString(", ").ifBlank { "(none)" }).append('\n')
                        if (examples.isNotBlank()) append("Their past corrections:\n").append(examples).append('\n')
                        append("Current path: ").append(current).append('\n')
                        append("Note: ").append(note.trim().take(400))
                    },
                    fast = true, jsonOut = true, maxTokens = 120,
                ),
            )
        }.getOrNull() ?: return@withContext fallback
        val path = answer["path"]?.jsonPrimitive?.contentOrNull
        val sure = answer["sure"]?.jsonPrimitive?.booleanOrNull == true
        val mine = knownTags.map { it.lowercase().removePrefix("#") }.toSet()
        val tags = runCatching { answer["tags"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull?.lowercase()?.removePrefix("#") } }.getOrNull().orEmpty()
            .filter { it in mine && it !in have }.distinct().take(2)
        val idea = decide(current, path, sure, known, corrections)
        when {
            idea != null -> idea.copy(tags = tags)
            tags.isNotEmpty() -> TimeIdea(null, tags, apply = true)
            else -> fallback
        }
    }
}

/** The last corrections, kept on the phone only (filesDir), never in the vault. The newest 50. */
class TimeCorrections(dir: File) {
    private val file = File(dir, "time-corrections.json")
    private val json = Json { ignoreUnknownKeys = true }
    private val list = ArrayList<TimeCorrection>()

    init {
        runCatching { list += json.decodeFromString(ListSerializer(TimeCorrection.serializer()), file.readText()) }
    }

    @Synchronized fun all(): List<TimeCorrection> = list.toList()

    @Synchronized fun add(c: TimeCorrection) {
        list += c
        while (list.size > 50) list.removeAt(0)
        runCatching { app.obsi.core.data.StoreFiles.writeAtomic(file, json.encodeToString(ListSerializer(TimeCorrection.serializer()), list)) }
    }
}
