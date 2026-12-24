package app.obsi.core.ask

import app.obsi.core.ai.Knowledge
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.ln

/**
 * Finds what you already know: a search over the knowledge records ([Knowledge]) of every item AI looked at (digests,
 * claims, quotes, what each person or idea is, the takes on your highlights), plus the titles and highlights of items
 * never analysed, from the app's own search. Ranked with BM25, and an entity named in the question (by name or alias)
 * lifts everything about it.
 *
 * Ask uses it two ways: a who, where or which-item question with one clear hit is answered with no AI at all
 * ([lookup]); anything else sends only the best few snippets ([snippets], at most [MAX_WORDS] words) to the everyday
 * model ([prompt]), and the answer is kept under [cacheKey] so the same question is never paid for twice.
 * Pure Kotlin, tested on the computer.
 */
object AskIndex {
    const val MAX_WORDS = 1200
    const val MAX_SNIPPETS = 6

    /**
     * One thing that can be found: [kind] is summary, part, claim, quote, entity, take, section, def, idea, highlight or
     * item. [at] is where to open the item (seconds, or a word number in ObsiRead), "" for its start. [app] is the app
     * word ("tube"); [entity] the entity's name for an entity doc.
     */
    data class Doc(
        val id: String,
        val app: String,
        val itemKey: String,
        val itemTitle: String,
        val kind: String,
        val text: String,
        val where: String = "",
        val at: String = "",
        val entity: String = "",
        val updatedAt: Long = 0L,
    ) {
        internal val terms: List<String> by lazy { tokens("$text $itemTitle $where") }
    }

    data class Hit(val doc: Doc, val score: Double)

    /** Words too common to say anything. */
    private val STOP = setOf(
        "a", "an", "the", "and", "or", "but", "of", "to", "in", "on", "at", "for", "with", "by", "from", "as", "is", "are", "was", "were",
        "be", "been", "it", "its", "this", "that", "these", "those", "he", "she", "they", "them", "his", "her", "their", "we", "you", "i",
        "me", "my", "our", "your", "what", "who", "whom", "which", "where", "when", "why", "how", "do", "does", "did", "about", "tell",
        "say", "says", "said", "there", "here", "into", "than", "then", "so", "if", "not", "no", "can", "could", "would", "should", "will",
        "any", "all", "some", "more", "most", "very", "just", "also", "has", "have", "had", "mention", "mentions", "mentioned",
    )

    /** Lower-case words, marks and common words out, a plural "s" off. */
    fun tokens(s: String): List<String> = s.lowercase(Locale.ROOT).split(Regex("[^\\p{L}\\p{N}]+"))
        .filter { it.length >= 2 && it !in STOP }
        .map { if (it.length > 4 && it.endsWith("s") && !it.endsWith("ss")) it.dropLast(1) else it }

    private fun flat(s: String) = s.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    /** Where in the item, as the app opens it: a second, else ObsiRead's word number. */
    private fun atOf(a: Knowledge.At): String = a.sec?.let { it.toInt().toString() } ?: a.w?.toString().orEmpty()

    private fun whereOf(r: Knowledge.Record, a: Knowledge.At, part: Int = -1): String {
        a.sec?.let { s -> val t = s.toInt(); return if (t >= 3600) "%d:%02d:%02d".format(t / 3600, t / 60 % 60, t % 60) else "%d:%02d".format(t / 60, t % 60) }
        val head = r.parts.firstOrNull { it.i == part }?.heads?.firstOrNull()
        if (!head.isNullOrBlank()) return head.take(48)
        return a.ch?.let { "ch. ${it + 1}" }.orEmpty()
    }

    /** Everything findable in one record. */
    fun docsOf(r: Knowledge.Record): List<Doc> {
        val title = r.source.title.ifBlank { r.source.lesson.ifBlank { "Untitled" } }
        val out = ArrayList<Doc>()
        fun add(kind: String, n: Any, text: String, at: Knowledge.At = Knowledge.At(), part: Int = -1, entity: String = "") {
            if (text.isBlank()) return
            out += Doc("${r.id}:$kind:$n", r.app, r.itemKey, title, kind, text.trim(), whereOf(r, at, part), atOf(at), entity, r.updatedAt)
        }
        // What the item is, so "which book is by X" finds it.
        add("item", 0, listOf(title, r.source.author, r.source.channel, r.source.course, r.source.publisher, r.source.year).filter { it.isNotBlank() }.joinToString(" · "))
        add("summary", 0, r.summary)
        r.ideas.forEachIndexed { i, s -> add("idea", i, s) }
        // Each topic, and each thing said on it, with the first place it is said, so an answer cites and opens it.
        r.topics.forEachIndexed { i, t ->
            add("topic", i, if (t.gist.isBlank()) t.t else "${t.t}: ${t.gist}", t.pts.firstNotNullOfOrNull { it.at.firstOrNull() } ?: Knowledge.At())
            t.pts.forEachIndexed { j, p -> add("point", "$i.$j", if (p.l.isBlank()) "${t.t}: ${p.t}" else "${t.t}: ${p.t} (${p.l})", p.at.firstOrNull() ?: Knowledge.At()) }
        }
        r.parts.forEachIndexed { i, p -> add("part", i, p.digest, p.from, p.i) }
        r.claims.forEachIndexed { i, c -> add("claim", i, if (c.ev.isBlank()) c.c else "${c.c} (${c.ev})", c.at, c.part) }
        r.quotes.forEachIndexed { i, q -> add("quote", i, if (q.why.isBlank()) "\"${q.t}\"" else "\"${q.t}\" (${q.why})", q.at, q.part) }
        r.entities.forEachIndexed { i, e -> add("entity", i, if (e.about.isBlank()) e.n else "${e.n}: ${e.about}", Knowledge.At(), e.parts.firstOrNull() ?: -1, e.n) }
        r.sections.forEachIndexed { i, s -> add("section", i, if (s.t.isBlank()) s.sum else "${s.t}: ${s.sum}", s.at) }
        r.defs.forEachIndexed { i, d -> add("def", i, "${d.t}: ${d.m}") }
        r.hl.entries.forEachIndexed { i, (_, t) -> add("take", i, listOf(t.title, t.take).filter { it.isNotBlank() }.joinToString(". ")) }
        return out
    }

    /** A BM25 index over [docs]. Build once per change of the records; [search] is cheap. */
    class Index(val docs: List<Doc>, private val aliases: Map<String, Set<String>> = emptyMap()) {
        private val df = HashMap<String, Int>()
        private val avg: Double
        init {
            docs.forEach { d -> d.terms.toSet().forEach { df[it] = (df[it] ?: 0) + 1 } }
            avg = docs.map { it.terms.size }.average().takeIf { !it.isNaN() && it > 0 } ?: 1.0
        }

        private fun idf(t: String): Double { val n = df[t] ?: 0; return ln(1 + (docs.size - n + 0.5) / (n + 0.5)) }

        /**
         * The best [limit] docs for [query]. An entity named in the query (by any of its names) lifts its own doc and
         * every doc that names it, so "what does Paul want" finds Paul Atreides.
         */
        fun search(query: String, limit: Int = 20): List<Hit> {
            val q = tokens(query).distinct()
            if (q.isEmpty() || docs.isEmpty()) return emptyList()
            val named = named(query)
            val k1 = 1.4; val b = 0.75
            return docs.mapNotNull { d ->
                val tf = d.terms.groupingBy { it }.eachCount()
                var s = 0.0
                for (t in q) {
                    val f = tf[t] ?: continue
                    s += idf(t) * f * (k1 + 1) / (f + k1 * (1 - b + b * d.terms.size / avg))
                }
                if (named.isNotEmpty()) {
                    val text = " " + flat(d.text) + " "
                    if (d.entity.isNotBlank() && flat(d.entity) in named.keys) s += 6.0
                    else if (named.values.flatten().any { it.length >= 3 && text.contains(" $it ") }) s += 2.5
                }
                if (s <= 0) null else Hit(d, s + kindBoost(d.kind))
            }.sortedByDescending { it.score }.take(limit)
        }

        /** The entities the query names: name (flat) to every name it goes by. */
        fun named(query: String): Map<String, Set<String>> {
            val t = " " + flat(query) + " "
            return aliases.filter { (_, names) -> names.any { it.length >= 3 && t.contains(" $it ") } }
        }
    }

    /** A claim or summary answers more often than a heading. */
    private fun kindBoost(kind: String) = when (kind) {
        "summary", "claim", "entity", "take", "topic", "point" -> 0.3
        "part", "quote", "section" -> 0.15
        else -> 0.0
    }

    /** Every entity's names, flat, by its main name: for [Index] to know aliases. */
    fun aliasesOf(records: List<Knowledge.Record>): Map<String, Set<String>> {
        val out = HashMap<String, MutableSet<String>>()
        records.forEach { r -> r.entities.forEach { e -> out.getOrPut(flat(e.n)) { HashSet() }.addAll((listOf(e.n) + e.al).map { flat(it) }.filter { it.isNotEmpty() }) } }
        return out
    }

    fun index(records: List<Knowledge.Record>, extra: List<Doc> = emptyList()): Index = Index(records.flatMap { docsOf(it) } + extra, aliasesOf(records))

    // ------------------------------------------------------------------ is it a question

    private val ASK_START = Regex("^(who|whom|whose|what|where|when|why|how|which|is|are|was|were|did|does|do|can|could|should|would|has|have|explain|summari[sz]e|compare|tell me|list)\\b", RegexOption.IGNORE_CASE)

    /** True when [text] reads like a question: ends in "?", or starts like one and has three words or more. */
    fun isQuestion(text: String): Boolean {
        val t = text.trim()
        if (t.length < 6) return false
        val words = t.split(Regex("\\s+")).size
        if (t.endsWith("?") && words >= 2) return true
        return words >= 3 && ASK_START.containsMatchIn(t)
    }

    // ------------------------------------------------------------------ answers with no AI

    /** An answer found with no AI: its words and the docs it came from. */
    data class Lookup(val text: String, val sources: List<Doc>)

    private val WHO = Regex("^\\s*(?:who|what)\\s+(?:is|was|were|are)\\s+(.+?)\\??\\s*$", RegexOption.IGNORE_CASE)
    private val WHERE = Regex("^\\s*where\\s+(?:is|was|does|do|did|are)\\s+(.+?)(?:\\s+(?:mentioned|come up|appear|appears|talked about|said))?\\??\\s*$", RegexOption.IGNORE_CASE)
    private val WHICH = Regex("^\\s*(?:which|what)\\s+(?:book|books|video|videos|lesson|lessons|item|items|article|articles|film|films|movie|movies)\\s+(?:is|are|was|were|mention|mentions|talk about|talks about|cover|covers|has|have|by|about)?\\s*(.+?)\\??\\s*$", RegexOption.IGNORE_CASE)

    /**
     * A who, where or which-item question answered from the records alone, when one entity or item clearly fits:
     * "who is Paul Atreides?" gives what each item says about him; "where is Arrakis mentioned?" and "which book
     * mentions Arrakis?" give the items and places. Null when nothing fits clearly (then AI is asked).
     */
    fun lookup(question: String, records: List<Knowledge.Record>): Lookup? {
        val who = WHO.find(question)?.groupValues?.get(1)
        val where = WHERE.find(question)?.groupValues?.get(1)
        val which = WHICH.find(question)?.groupValues?.get(1)
        val name = flat((who ?: where ?: which ?: return null).removePrefix("the ").removePrefix("The "))
        if (name.length < 3) return null
        // Every item's entry for that entity, by name or alias.
        // The item that says most about it first, so the line quoted is the one [1] cites.
        val hits = records.mapNotNull { r ->
            val i = r.entities.indexOfFirst { e -> (listOf(e.n) + e.al).any { flat(it) == name } }
            if (i < 0) null else r to i
        }.sortedByDescending { (r, i) -> r.entities[i].about.length }
        if (hits.isNotEmpty()) {
            val docs = hits.map { (r, i) -> docsOf(r).first { it.kind == "entity" && it.id == "${r.id}:entity:$i" } }
            val first = hits.first().let { (r, i) -> r.entities[i] }
            val text = when {
                who != null -> {
                    val about = first.about.ifBlank { return null }
                    "${first.n}: $about [1]" + if (hits.size > 1) "\n\nAlso in " + hits.drop(1).mapIndexed { n, (r, _) -> "${r.source.title} [${n + 2}]" }.joinToString(", ") + "." else ""
                }
                else -> "${first.n} comes up in " + hits.mapIndexed { n, (r, i) ->
                    val e = r.entities[i]
                    val wheres = e.parts.mapNotNull { p -> r.parts.firstOrNull { it.i == p }?.let { whereOf(r, it.from, it.i) } }.filter { it.isNotBlank() }.distinct().take(4)
                    r.source.title + (if (wheres.isNotEmpty()) " (" + wheres.joinToString(", ") + ")" else "") + " [${n + 1}]"
                }.joinToString("; ") + "."
            }
            return Lookup(text, docs)
        }
        // "Which book is X": an item by its title, author or channel.
        if (which != null) {
            val items = records.filter { r -> listOf(r.source.title, r.source.author, r.source.channel, r.source.course).any { flat(it).contains(name) } }
            if (items.size in 1..5) {
                val docs = items.map { r -> docsOf(r).first { it.kind == "item" } }
                return Lookup(items.mapIndexed { n, r -> r.source.title + (if (r.source.author.isNotBlank()) " by ${r.source.author}" else "") + " [${n + 1}]" }.joinToString("; ") + ".", docs)
            }
        }
        return null
    }

    // ------------------------------------------------------------------ what AI is sent

    /** The best snippets, one per doc, at most [max] and [maxWords] words in all; a doc of the same item and kind twice is skipped. */
    fun snippets(hits: List<Hit>, max: Int = MAX_SNIPPETS, maxWords: Int = MAX_WORDS): List<Doc> {
        val out = ArrayList<Doc>()
        var words = 0
        val seen = HashSet<String>()
        for (h in hits) {
            if (out.size >= max) break
            val k = h.doc.itemKey + "|" + h.doc.text.take(60)
            if (!seen.add(k)) continue
            val w = h.doc.text.split(Regex("\\s+")).size
            if (words + w > maxWords) {
                if (out.isEmpty()) out += h.doc.copy(text = h.doc.text.split(Regex("\\s+")).take(maxWords).joinToString(" "))
                continue
            }
            out += h.doc; words += w
        }
        return out
    }

    /** The system prompt and the question with its numbered snippets. */
    fun prompt(question: String, docs: List<Doc>): Pair<String, String> {
        val system = "You answer a question about what a person has read and watched, only from the numbered notes given. " +
            "Cite each fact with its number in brackets, like [2]. If the notes do not answer it, say so in one sentence. " +
            "Plain English, short: at most 120 words. No preamble."
        val user = buildString {
            docs.forEachIndexed { i, d ->
                append('[').append(i + 1).append("] ").append(d.itemTitle)
                if (d.where.isNotBlank()) append(" · ").append(d.where)
                append(": ").append(d.text.replace(Regex("\\s+"), " ")).append('\n')
            }
            append("\nQuestion: ").append(question.trim())
        }
        return system to user
    }

    /** The numbers an answer cites, in order, each once. */
    fun cited(answer: String): List<Int> = Regex("\\[(\\d{1,2})]").findAll(answer).map { it.groupValues[1].toInt() }.distinct().toList()

    /**
     * The key a kept answer is found by: the question (case, marks and spacing aside) and the records it read, each
     * with its updatedAt. A record that changed since asks again.
     */
    fun cacheKey(question: String, docs: List<Doc>): String {
        val q = flat(question)
        val recs = docs.map { it.itemKey + "@" + it.updatedAt }.distinct().sorted()
        val s = q + "\u0000" + recs.joinToString(",") + "\u0000" + docs.map { it.id }.sorted().joinToString(",")
        return MessageDigest.getInstance("SHA-1").digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}
