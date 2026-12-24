package app.obsi.core.search

import app.obsi.core.ai.metered
import android.content.Context
import app.obsi.core.ai.Ai
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/*
 * Search deeper with AI, a copy of the Clips plugin (src/ai.ts findClips and src/deep.ts), so it finds the same
 * highlights. AI never writes text: it only reads short pieces of your highlights and says which fit.
 * 1. Skim: AI reads a short piece of every highlight, 80 at a time, and keeps the ones that may fit.
 * 2. Rank: AI reads those in full, 40 at a time, scores each 0 to 5, and the ones at 3 and up are kept, best first.
 * About 35 tokens a highlight. Answers are kept, so the same search costs nothing again.
 */
object DeepSearch {
    const val DEEP_MAX = 60
    const val DEEP_ALL = 2000

    private const val SKIM_BATCH = 80
    private const val SKIM_CUT = 110
    private const val RANK_BATCH = 40
    private const val RANK_CUT = 300
    private const val KEEP = 3
    private const val WORDS = 14
    private const val WORDS_TOKENS = 110

    internal const val WORDS_PROMPT =
        "You help a person search their own saved quotes from books. First find the topic behind the search. " +
            "Then give the plain words that quotes on that topic use, for it or against it: the people, roles and " +
            "actions in them. Example: for 'is money the root of evil' give greed, wealth, rich, poor, gold, love, sin, coin. When the search hints at who said it, add the likely names of people or books. " +
            "The person may remember it wrong. Single words only, lowercase. " +
            "Answer with JSON only: {\"words\": [\"...\"]} with 8 to 14 words."
    internal const val SKIM_PROMPT =
        "A person searches their own saved quotes for a topic. Pick every numbered quote that may be about that topic, " +
            "even in other words, for it or against it, or showing it in a story. Leave out quotes plainly about something " +
            "else. When unsure, pick it: a second step looks closer. " +
            "Answer with JSON only: {\"ids\": [numbers]}."
    internal const val RANK_PROMPT =
        "A person searches their own saved quotes. Write the topic they mean in a few words. Then score each numbered quote: " +
            "5 = exactly what they look for; 4 = clearly about that topic, even in other words; 3 = partly about it; " +
            "2 = same wider field only; 1 = only shares a word; 0 = about something else. A quote that agrees, disagrees, or shows the topic in a story is about it. They may " +
            "remember it wrong or only in part: match the idea, the context and who said it (the source is in brackets, and " +
            "their own note on a quote after it). " +
            "Answer with JSON only: {\"topic\": \"...\", \"scores\": [one number for each quote, in order]}."

    /** The last thing that went wrong, said under the results. */
    @Volatile var lastError = ""
        private set

    private fun prefs(c: Context) = c.getSharedPreferences("obsi-search-memo", Context.MODE_PRIVATE)
    private fun remember(c: Context, key: String, list: List<String>) {
        val p = prefs(c)
        if (p.all.size > 400) p.edit().apply { p.all.keys.take(100).forEach { remove(it) } }.apply()
        p.edit().putString(key, list.joinToString("\u001f")).apply()
    }
    private fun recall(c: Context, key: String): List<String>? = prefs(c).getString(key, null)?.let { s -> if (s.isEmpty()) emptyList() else s.split("\u001f") }

    private suspend fun askJson(c: Context, system: String, user: String, maxTokens: Int): JsonObject? = runCatching {
        val reply = metered("search") { Ai.ask(c, system, user, fast = true, jsonOut = true, maxTokens = maxTokens) }
        val t = reply.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val start = t.indexOf('{'); val end = t.lastIndexOf('}')
        Ai.json.parseToJsonElement(if (start >= 0 && end > start) t.substring(start, end + 1) else t) as? JsonObject
    }.onFailure { lastError = it.message ?: "" }.getOrNull()

    /** The other words AI gave for this search before, if any. Asks nothing. */
    fun knownWords(c: Context, query: String): List<String> = recall(c, "w3|" + query.trim().lowercase().take(200)) ?: emptyList()

    /**
     * Other words for what a search means, so a search for "fear" also finds "courage": the words a quote on
     * that topic would use, for it or against it, and who might have said it.
     */
    suspend fun meaningWords(c: Context, query: String): List<String> {
        val q = query.trim().lowercase().take(200)
        if (q.isEmpty() || !Ai.readyNow) return emptyList()
        recall(c, "w3|$q")?.let { return it }
        val out = askJson(c, WORDS_PROMPT, q, WORDS_TOKENS) ?: return emptyList()
        val words = (out["words"] as? JsonArray).orEmpty().mapNotNull { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }
            .map { it.lowercase().trim() }.filter { it.isNotEmpty() && ' ' !in it }.take(WORDS)
        if (words.isNotEmpty()) remember(c, "w3|$q", words)
        return words
    }

    private fun flat(t: String) = t.replace(Regex("\\s+"), " ").trim()

    /** "1. words (source) [note: …]", one a line. A long one shows the piece with one of [words] in it. */
    internal fun numbered(list: List<SearchItem>, textCut: Int, noteCut: Int, words: List<String>): String =
        list.mapIndexed { i, x ->
            "${i + 1}. ${Words.clipAround(flat(x.text), textCut, words)} (${Words.clip(x.source, 40)})" +
                (if (x.note.isNotBlank()) " [note: " + Words.clipAround(flat(x.note), noteCut, words) + "]" else "") +
                (if (x.context.isNotBlank()) " [context: " + Words.clipAround(flat(x.context), noteCut, words) + "]" else "")
        }.joinToString("\n")

    /** Cuts a list into even parts of at most n: 90 goes as 45 and 45, not 80 and 10. */
    internal fun <T> evenParts(list: List<T>, n: Int): List<List<T>> {
        if (list.isEmpty()) return emptyList()
        val parts = (list.size + n - 1) / n
        val size = (list.size + parts - 1) / parts
        return list.chunked(size)
    }

    private fun nums(v: Any?): List<Int> = (v as? JsonArray).orEmpty().map { e -> runCatching { e.jsonPrimitive.contentOrNull?.trim()?.toDouble()?.toInt() }.getOrNull() ?: -1 }

    private suspend fun skim(c: Context, q: String, list: List<SearchItem>, words: List<String>): List<String>? {
        val out = askJson(c, SKIM_PROMPT, "I am looking for: $q\n\nMy saved quotes:\n" + numbered(list, SKIM_CUT, 60, words), 240) ?: return null
        if (out["ids"] !is JsonArray) return null
        return nums(out["ids"]).filter { it in 1..list.size }.distinct().map { list[it - 1].id }
    }

    private suspend fun rank(c: Context, q: String, list: List<SearchItem>, words: List<String>): List<Pair<String, Int>>? {
        val out = askJson(c, RANK_PROMPT, "I am looking for: $q\n\nMy saved quotes:\n" + numbered(list, RANK_CUT, 120, words), 60 + list.size * 3) ?: return null
        if (out["scores"] !is JsonArray) return null
        val s = nums(out["scores"])
        return list.mapIndexedNotNull { i, x -> s.getOrNull(i)?.takeIf { it >= KEEP }?.let { x.id to it } }
    }

    /** AI finds the items about the topic of a search, best first. Null when AI did not answer. */
    suspend fun findClips(c: Context, query: String, items: List<SearchItem>): List<String>? = coroutineScope {
        val q = flat(query).take(200)
        if (q.isEmpty() || items.isEmpty()) return@coroutineScope emptyList()
        if (!Ai.readyNow) return@coroutineScope null
        lastError = ""
        val list = items.take(DEEP_ALL)
        val key = "f4|" + q.lowercase() + "|" + Words.hashId(list.joinToString(",") { it.id })
        recall(c, key)?.let { return@coroutineScope it }
        val words = runCatching { meaningWords(c, q) }.getOrDefault(emptyList())
        var short = list
        var whole = true
        if (list.size > RANK_BATCH) {
            val got = evenParts(list, SKIM_BATCH).map { part -> async { skim(c, q, part, words) } }.awaitAll()
            if (got.all { it == null }) return@coroutineScope null
            if (got.any { it == null }) whole = false
            val keep = got.flatMap { it.orEmpty() }.toSet()
            short = list.filter { it.id in keep }
        }
        if (short.isEmpty()) return@coroutineScope emptyList()
        val got = evenParts(short, RANK_BATCH).map { part -> async { rank(c, q, part, words) } }.awaitAll()
        if (got.all { it == null }) return@coroutineScope null
        if (got.any { it == null }) whole = false
        val ids = got.flatMap { it.orEmpty() }.sortedByDescending { it.second }.map { it.first }.distinct()
        if (whole && ids.isNotEmpty()) remember(c, key, ids)
        ids
    }

    /**
     * Search deeper with AI. When few items are left, AI reads them all. Else it first gathers likely ones on the
     * phone: close in meaning to the search and to AI's other words, and ones with those words. Null: AI did not answer.
     */
    suspend fun deepFind(c: Context, query: String, pool: List<SearchItem>, skip: Set<String>, max: Int = if (SearchSettings.get(c).depth == "likely") DEEP_MAX else DEEP_ALL): List<SearchItem>? {
        val left = pool.filter { it.id !in skip }
        val cands = if (left.size <= max) onceEach(listOf(left), max) else gather(c, query, left, max)
        val ids = findClips(c, query, cands) ?: return null
        val byId = cands.associateBy { it.id }
        return ids.mapNotNull { byId[it] }
    }

    private suspend fun gather(c: Context, query: String, pool: List<SearchItem>, max: Int): List<SearchItem> {
        val each = (max + 1) / 2
        val words = meaningWords(c, query)
        val lists = ArrayList<List<SearchItem>>()
        if (MeaningIndex.ready) {
            lists.add(MeaningIndex.near(c, query, pool, emptySet(), each, 2048, 0.25f).map { it.item })
            if (words.isNotEmpty()) lists.add(MeaningIndex.near(c, query + " " + words.joinToString(" "), pool, emptySet(), each, 2048, 0.25f).map { it.item })
        }
        if (words.isNotEmpty()) {
            val scored = pool.mapNotNull { x ->
                val hay = x.text + " " + x.tags.joinToString(" ") + " " + x.source
                var best = 0
                for (w in words) { val m = Words.fuzzyMatch(w, hay); if (m != null && m.score >= 5) best += m.score }
                if (best > 0) x to best else null
            }
            lists.add(scored.sortedByDescending { it.second }.take(each).map { it.first })
        }
        return onceEach(lists, max)
    }

    /** Takes from each list in turn, up to max. The same item, or the same words, once only. */
    internal fun onceEach(lists: List<List<SearchItem>>, max: Int): List<SearchItem> {
        val seen = HashSet<String>(); val texts = HashSet<String>(); val out = ArrayList<SearchItem>()
        var i = 0
        while (out.size < max && lists.any { i < it.size }) {
            for (l in lists) {
                val x = l.getOrNull(i) ?: continue
                if (x.id in seen || out.size >= max) continue
                seen.add(x.id)
                val t = x.text.replace(Regex("\\s+"), " ").trim().lowercase()
                if (t in texts) continue
                texts.add(t)
                out.add(x)
            }
            i++
        }
        return out
    }
}
