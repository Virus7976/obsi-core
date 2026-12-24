package app.obsi.core.ask

import android.content.Context
import app.obsi.core.Brand
import app.obsi.core.ObsiApp
import app.obsi.core.ai.Ai
import app.obsi.core.ai.AiLedger
import app.obsi.core.ai.AiMeter
import app.obsi.core.ai.Analysis
import app.obsi.core.ai.Knowledge
import app.obsi.core.ai.SafVault
import app.obsi.core.link.Links
import app.obsi.core.share.SharedHit
import app.obsi.core.share.SharedSearch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Ask: a question about what you read and watched, answered from what the apps already know ([AskIndex] over the
 * knowledge records, your highlights, and the other Obsi apps' records), never by reading an item again.
 *
 * A who, where or which-item question with a clear hit costs nothing; anything else sends the best few snippets to
 * the everyday model and keeps the answer ([Answer]) so asking again is free until a record it read changes. Every
 * answer cites its sources, each a link to its place in the item; "Save as note" puts it in `Obsi/<App>/Asks`.
 */
object Ask {
    /** One numbered source of an answer: the app it is in, the item, where, and the words. */
    @Serializable
    data class Source(val n: Int, val app: String, val itemId: String, val title: String, val where: String, val text: String, val at: String = "")

    /** An answer. [aiFree]: found with no AI; [cached]: kept from before; [usd] -1 when unknown. */
    @Serializable
    data class Answer(
        val question: String, val text: String, val sources: List<Source>, val aiFree: Boolean = false, val cached: Boolean = false,
        val model: String = "", val tokens: Int = 0, val usd: Double = -1.0, val at: Long = 0L,
    )

    // ------------------------------------------------------------------ the index, read once per change

    @Volatile private var built: Pair<Long, AskIndex.Index>? = null
    @Volatile private var recs: List<Knowledge.Record> = emptyList()

    /** The index of this app's records, made again only when a record changed. */
    fun index(context: Context): AskIndex.Index {
        val stamp = Knowledge.changed.value
        // Kept until a record is saved (the stamp is 0 until the first save after start, and that is a stamp too:
        // reading every record again on each search letter was the cost).
        built?.takeIf { it.first == stamp }?.let { return it.second }
        val all = Knowledge.all(context)
        recs = all
        return AskIndex.index(all).also { built = stamp to it }
    }

    /** This app's records, as last read by [index]. */
    fun records(context: Context): List<Knowledge.Record> { index(context); return recs }

    /** The app word of a shared hit's app. */
    private fun word(a: ObsiApp) = AiLedger.appWord(a)

    /** A hit from a search (this app's own, or another app's) as a doc Ask can cite. */
    internal fun docOf(h: SharedHit): AskIndex.Doc = AskIndex.Doc(
        id = "shared:${h.app.name}:${h.kind}:${h.itemId}:${h.at}:${h.snippet.hashCode()}", app = word(h.app), itemKey = word(h.app) + ":" + h.itemId,
        itemTitle = h.title, kind = h.kind, text = h.snippet.ifBlank { h.title }, where = h.subtitle, at = h.at,
    )

    // ------------------------------------------------------------------ kept answers

    private val cacheSer = MapSerializer(String.serializer(), Answer.serializer())
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private fun cacheFile(c: Context) = File(c.filesDir, "ask-answers.json")
    private val lock = Any()

    private fun kept(c: Context): Map<String, Answer> = runCatching { json.decodeFromString(cacheSer, cacheFile(c).readText()) }.getOrDefault(emptyMap())

    private fun keep(c: Context, key: String, a: Answer) = synchronized(lock) {
        val all = LinkedHashMap(kept(c)); all.remove(key); all[key] = a
        val trimmed = all.entries.toList().takeLast(200).associate { it.key to it.value }
        runCatching { cacheFile(c).writeText(json.encodeToString(cacheSer, trimmed)) }
    }

    /** Answers kept, newest first: for search ("ask" hits) and What AI did. */
    fun answers(context: Context): List<Answer> = kept(context).values.sortedByDescending { it.at }

    // ------------------------------------------------------------------ asking

    /**
     * Answers [question]. Throws [app.obsi.core.ai.AiException] with a plain message when AI is needed and cannot
     * answer. Off the main thread.
     */
    suspend fun answer(context: Context, question: String): Answer = withContext(Dispatchers.Default) {
        val q = question.trim()
        val idx = index(context)
        // 1. Who, where or which: the records alone.
        AskIndex.lookup(q, recs)?.let { l -> return@withContext Answer(q, l.text, sources(l.sources), aiFree = true, at = System.currentTimeMillis()) }
        // 2. The best snippets: this app's records, its own search (items never analysed), the other apps.
        val own = runCatching { SharedSearch.own(q) }.getOrDefault(emptyList()).filter { it.kind != "ai" && it.kind != "ask" }.take(8).map { docOf(it) }
        val others = runCatching { SharedSearch.fromOthers(context, q) }.getOrDefault(emptyList()).filter { it.kind != "ask" }.take(12).map { docOf(it) }
        val hits = idx.search(q, 30) + AskIndex.Index(own + others).search(q, 12).map { it.copy(score = it.score * 0.8) }
        val docs = AskIndex.snippets(hits.sortedByDescending { it.score })
        if (docs.isEmpty()) return@withContext Answer(q, "Nothing you have read or watched speaks to that yet.", emptyList(), aiFree = true, at = System.currentTimeMillis())
        val key = AskIndex.cacheKey(q, docs)
        kept(context)[key]?.let { return@withContext it.copy(cached = true) }
        // 3. The everyday model, with only those snippets.
        val (system, user) = AskIndex.prompt(q, docs)
        val single = docs.map { it.itemKey }.distinct().singleOrNull().orEmpty()
        // With only a Big-jobs service set up, ask it (without thinking) rather than fail.
        val big = Analysis.bigOnly(context)
        val got = withContext(AiMeter("ask", single, q.take(80))) {
            Ai.askFull(context, system, user, fast = true, maxTokens = 500, big = big, think = if (big) false else null)
        }
        val service = got.model.substringBefore(' ')
        val (usd, _) = AiLedger.costOf(service, got.model.substringAfter(' ', ""), got.usage)
        val a = Answer(q, got.text.trim(), sources(docs), model = got.model, tokens = got.usage.input + got.usage.output, usd = usd, at = System.currentTimeMillis())
        keep(context, key, a)
        a
    }

    private fun sources(docs: List<AskIndex.Doc>) = docs.mapIndexed { i, d ->
        Source(i + 1, d.app, Knowledge.idOf(d.itemKey), d.itemTitle, d.where, d.text, d.at)
    }

    /** The app a source opens in. */
    fun appOf(s: Source): ObsiApp = ObsiApp.entries.firstOrNull { AiLedger.appWord(it) == s.app } ?: Brand.app

    // ------------------------------------------------------------------ saving

    /** The note for [a]: the question, the answer, its sources linked. Tagged as made by AI. */
    fun noteText(a: Answer, date: Long = System.currentTimeMillis()): String = buildString {
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(date))
        append("---\n")
        append("question: ").append(yaml(a.question)).append('\n')
        append("asked: ").append(day).append('\n')
        if (a.model.isNotBlank()) append("model: ").append(yaml(a.model)).append('\n')
        append("made-by: \"AI (").append(if (a.aiFree) "no AI, from your notes" else a.model.substringBefore(' ').ifBlank { "AI" }).append(")\"\n")
        append("tags:\n  - ai-made\n  - ask\n")
        append("---\n\n")
        append("# ").append(a.question.replace(Regex("\\s+"), " ").trim()).append("\n\n")
        append(a.text.trim()).append("\n\n")
        if (a.sources.isNotEmpty()) {
            append("## Sources\n\n")
            a.sources.forEach { s ->
                append(s.n).append(". ")
                val link = linkOf(s)
                append(if (link.isNotBlank()) "[${s.title.replace("]", "")}]($link)" else s.title)
                if (s.where.isNotBlank()) append(" · ").append(s.where)
                append(": ").append(s.text.replace(Regex("\\s+"), " ").take(300)).append('\n')
            }
        }
    }

    /** [s] as a double-quoted YAML value on one line: a backslash or a line break would break the note's properties. */
    internal fun yaml(s: String): String = "\"" + s.replace(Regex("\\s+"), " ").trim().replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    /** The app's own link to a source's place (the same links its notes use). */
    fun linkOf(s: Source): String {
        val at = s.at.toDoubleOrNull() ?: -1.0
        return when (s.app) {
            "tube" -> Links.watchLink(s.itemId, at)
            "read" -> Links.readLink(s.itemId, at)
            "learn" -> Links.learnLink(s.itemId, at)
            else -> ""
        }
    }

    /** A note name from the question: letters, digits and spaces, at most 80 characters. */
    fun noteName(q: String): String = q.replace(Regex("[\\\\/:*?\"<>|#^\\[\\]]+"), " ").replace(Regex("\\s+"), " ").trim().take(80).trim().ifBlank { "Question" }

    /** Saves [a] as `Obsi/<App>/Asks/<question>.md`. Returns the path, or null when there is no vault or it failed. */
    suspend fun save(context: Context, a: Answer): String? {
        val v = SafVault.of(context) ?: return null
        val base = v.appFolder + "/Asks/" + noteName(a.question)
        val text = noteText(a)
        for (n in 0..20) {
            val path = if (n == 0) "$base.md" else "$base $n.md"
            val there = v.read(path)
            if (there == null) return if (v.create(path, text)) path else null
            if (there.trim() == text.trim()) return path
        }
        return null
    }
}
