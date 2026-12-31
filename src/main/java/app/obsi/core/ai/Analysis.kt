package app.obsi.core.ai

import android.content.Context
import app.obsi.core.data.HighlightColors
import app.obsi.core.export.ExportDoc
import app.obsi.core.export.ExportNames
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.ceil

/**
 * One ask of [Analysis]: [system] and [user] are sent; [maxTokens] caps the answer; [big] uses the Big-jobs model;
 * [source] is the text quotes are checked against; [cache] marks the system prompt for the service's prompt cache
 * (the same one goes out for every part of a long text); [think] lets a thinking model think (null: as Settings say for
 * big jobs; false for the parts of a deep analysis, which only pick out what is there).
 */
internal class AnalysisAsk(
    val system: String, val user: String, val maxTokens: Int, val big: Boolean, val source: String?, val cache: Boolean = false,
    val think: Boolean? = null,
)

/** What came back: the checked [result], the model's own words ([reply], kept so a part is never paid for twice), its cost and who answered. */
internal class AnalysisGot(val result: Analysis.Result, val reply: String = "", val usage: Ai.Usage = Ai.Usage(), val model: String = "")

/** The asking step of [Analysis], swappable in tests. */
internal typealias AnalysisAsker = suspend (AnalysisAsk) -> AnalysisGot

/**
 * Analyze: AI reads an item (a transcript, an article, a book, a lesson) and finds everything that matters in it:
 * ideas, arguments, claims and how well they are backed, numbers, dates, quotes, definitions, and every person, place,
 * work, organisation and concept, plus what each of your highlights means.
 *
 * Two ways:
 * - [Mode.Highlights]: only your highlights, each with the words around it. Quick and cheap.
 * - [Mode.Deep]: the whole text plus your highlights, extremely thorough. A long text is split into [parts] of about
 *   [PART_WORDS] words; each part is read in full (map, a few at once); the parts are joined, entities merged across
 *   parts (reduce); and a last pass makes sure every highlight is explained (cover).
 *
 * Every step asks for JSON ([AnalysisPrompts]), checked here ([parse]); quotes are kept only when their words really
 * are in the text, and get their time from the nearest `[m:ss]` mark. The notes are written from the [Result] by
 * [AnalysisPlan] (nothing is written to the vault before you review the plan).
 *
 * Token care, all tested: caption repeats are dropped ([dropRepeats]); the system prompt goes first and is the same
 * for every part, so the service's prompt cache reads it cheaply; a part's highlights come without the words around
 * them (the part holds them); quotes come back short and are filled in from the text ([locate]); an answer cut off at
 * its limit keeps what came whole ([repairJson]); a part with nothing to read is not sent; and every part's answer is
 * saved ([AnalysisMemory]), so running it again pays only for the join.
 *
 * Everything but [run] is pure Kotlin and tested on the computer.
 */
object Analysis {
    enum class Mode(val id: String, val title: String) {
        Highlights("highlights", "Analysis of your highlights"),
        Deep("deep", "Deep analysis");

        companion object { fun of(id: String) = entries.firstOrNull { it.id == id } ?: Deep }
    }

    /** About this many words go to the model in one part. Long enough to keep a thread, short enough for any model. */
    const val PART_WORDS = 3000

    /** Parts asked at once. More is faster but meets rate limits. */
    const val AT_ONCE = 3

    /** Words of text kept on each side of a highlight. */
    const val AROUND_WORDS = 45

    /** At most this many part notes are joined in one call; more are joined in rounds. */
    const val JOIN_GROUP = 10

    // ------------------------------------------------------------------ what the model returns

    /**
     * Words copied from the text, with their time in seconds when the text has times. [start] and [end] (end left out)
     * are where the words sit in the text the model read (a part's text, see [AnalysisMemory.PartRecord]); -1 when not known.
     */
    @Serializable
    data class Quote(val text: String, val at: Double? = null, val why: String = "", val start: Int = -1, val end: Int = -1)

    /** One claim, how well it is backed ([support]: strong, moderate, weak, none), and the best objection. */
    @Serializable
    data class Claim(val claim: String, val evidence: String = "", val support: String = "", val counterpoints: String = "", val refs: List<String> = emptyList())

    /** An ad read: what it is for, and the time it starts. Left out of everything else and listed on one line. */
    @Serializable
    data class Sponsor(val name: String, val at: Double? = null)

    /** A line of reasoning: what is argued and how the work gets there. */
    @Serializable
    data class Argument(val point: String, val reasoning: String = "")

    @Serializable
    data class Figure(val value: String, val meaning: String = "", val at: Double? = null)
    @Serializable
    data class Dated(val date: String, val event: String = "")
    @Serializable
    data class Definition(val term: String, val meaning: String = "")

    /** A person, place, work, organisation or concept ([kind], one of [KINDS]). [mentions]: in how many parts. */
    @Serializable
    data class Entity(
        val name: String, val kind: String, val about: String = "", val aliases: List<String> = emptyList(),
        val quotes: List<Quote> = emptyList(), val mentions: Int = 1,
    )

    /** A part of the work: [at] its start in seconds when it has times. */
    @Serializable
    data class Section(val title: String, val at: Double? = null, val summary: String = "")

    /**
     * One piece of critical information as a part found it. The app sets [id] ("p12", numbered across the whole work
     * in reading order), [part] (which part, from 0), [pos] (where in the whole text, as [fullText] gives it) and [w]
     * (how many words come before it there: the word number ObsiRead opens at). [type] is one of [TYPES]; [lesson] what
     * an example or story teaches; [at] its time in seconds (a transcript); [anchor] the short quote AI gave for where it
     * is said (a text with no times); [start] where that is in the part's own text. -1 when not known.
     */
    @Serializable
    data class Point(
        val point: String, val topic: String = "", val type: String = "fact", val lesson: String = "", val at: Double? = null,
        val anchor: String = "", val start: Int = -1, val id: String = "", val part: Int = -1, val pos: Int = -1, val w: Int = -1,
    )

    /** One merged claim in a [Topic], with a short [lead] naming it ("Timing"), and the [refs] (point ids) of every place it is said. */
    @Serializable
    data class Said(
        val text: String, val refs: List<String> = emptyList(), val lead: String = "",
        /** The speaker's own best line on it, word for word. */
        val quote: String = "",
        /** Steps, costs, signs or options, when the content is a set of things. */
        val items: List<String> = emptyList(),
        /** Several things compared on the same points. */
        val table: Table? = null,
    )

    /** A small table in a chapter: [columns] heads and [rows] of cells. */
    @Serializable
    data class Table(val columns: List<String> = emptyList(), val rows: List<List<String>> = emptyList())

    /** An example or story in a [Topic]: what happens, the critical information it teaches, and where ([refs]). */
    @Serializable
    data class Example(val example: String, val lesson: String = "", val refs: List<String> = emptyList())

    /**
     * Everything the work says on one topic, from every place it comes up: [gist] compiled, [points] merged, [examples].
     *
     * A chapter (deep analyses since 12/2026, laid out like a book): [gist] is its opening paragraph, [sections] its
     * numbered sections (each a heading in [Said.lead] and a paragraph in [Said.text], examples woven in), then three
     * short lists: [remember], [watch] (weak support, contradictions, what is missing) and [todo] (what the work says to do).
     */
    @Serializable
    data class Topic(
        val topic: String, val gist: String = "", val points: List<Said> = emptyList(), val examples: List<Example> = emptyList(), val shape: String = "",
        val sections: List<Said> = emptyList(), val remember: List<String> = emptyList(), val watch: List<String> = emptyList(), val todo: List<String> = emptyList(),
        val chapter: Boolean = false,
    ) {
        val isChapter: Boolean get() = chapter || sections.isNotEmpty()
    }

    /** One extra section a shape has ([ShapeSpec.before], [ShapeSpec.after]): its name and its lines. */
    @Serializable
    data class Extra(val section: String, val items: List<Said> = emptyList())

    /**
     * Everything found. [takes]: highlight id as sent ("H3") to what AI makes of it. [points]: every piece of critical
     * information, numbered; [topics]: those points compiled by topic, in the order that suits the work's [shape] (one
     * of [SHAPES]).
     */
    @Serializable
    data class Result(
        val summary: String = "",
        val keyIdeas: List<String> = emptyList(),
        val arguments: List<Argument> = emptyList(),
        val claims: List<Claim> = emptyList(),
        val numbers: List<Figure> = emptyList(),
        val dates: List<Dated> = emptyList(),
        val quotes: List<Quote> = emptyList(),
        val definitions: List<Definition> = emptyList(),
        val entities: List<Entity> = emptyList(),
        val sections: List<Section> = emptyList(),
        val takes: Map<String, String> = emptyMap(),
        val questions: List<String> = emptyList(),
        val tags: List<String> = emptyList(),
        val points: List<Point> = emptyList(),
        val shape: String = "",
        val topics: List<Topic> = emptyList(),
        val sponsors: List<Sponsor> = emptyList(),
        val shape2: String = "",
        val extras: List<Extra> = emptyList(),
    ) {
        val isEmpty: Boolean get() = summary.isBlank() && keyIdeas.isEmpty() && claims.isEmpty() && entities.isEmpty() && takes.isEmpty() && quotes.isEmpty() &&
            points.isEmpty() && topics.isEmpty()
    }

    /** The kinds of entity, in the order notes list them. */
    val KINDS = listOf("person", "place", "work", "organisation", "concept")
    private val SUPPORT = listOf("strong", "moderate", "weak", "none")

    /** The kinds of [Point]. */
    val TYPES = listOf("fact", "principle", "step", "example", "warning", "definition", "number", "story")

    /**
     * One form a work can take, and how its note is laid out: [title] heads its topics; [before] and [after] are the
     * extra sections AI may fill for it (Ingredients before a recipe's Method, Common mistakes after a how-to's Steps);
     * [claims] shows the claims table; [ask], [names] and [terms] head the questions, the people named and the
     * definitions. Every note shares one style: summary callout, skipped ads, numbered topics, links to every place.
     */
    class ShapeSpec(
        val id: String, val title: String, val before: List<String> = emptyList(), val after: List<String> = emptyList(), val claims: Boolean = false,
        val ask: String = "Questions to think about", val names: String = "People, works and organisations named", val terms: String = "Definitions",
    )

    /** Every shape, with its sections. The model picks the shape (and a second one for a mixed work); the app the sections. */
    val CATALOG = listOf(
        ShapeSpec("talk", "Claims by topic", claims = true, ask = "Questions worth checking"),
        ShapeSpec("how-to", "Steps", after = listOf("Tools and materials", "Common mistakes")),
        ShapeSpec("recipe", "Method", before = listOf("Ingredients"), after = listOf("Tips")),
        ShapeSpec("lecture", "Concepts", ask = "Check yourself", terms = "Key terms"),
        ShapeSpec("argument", "The argument", claims = true, ask = "Questions worth checking"),
        ShapeSpec("debate", "The debate", claims = true, ask = "Questions worth checking"),
        ShapeSpec("story", "The story", after = listOf("Key lines"), names = "Characters"),
        ShapeSpec("news", "What happened", after = listOf("What is disputed"), claims = true, ask = "Questions worth checking", names = "Who is involved"),
        ShapeSpec("review", "Verdict", after = listOf("Pros and cons", "Compared with"), claims = true, ask = "Questions worth checking"),
        ShapeSpec("lessons", "Lessons"),
        ShapeSpec("short", "Themes", after = listOf("Notable lines")),
        ShapeSpec("reference", "Terms"),
    )

    /** The forms a work can take ([CATALOG]). */
    val SHAPES = CATALOG.map { it.id }

    /** The layout of [shape]; a plain one ("What it covers") for none. */
    fun spec(shape: String): ShapeSpec = CATALOG.firstOrNull { it.id == shape } ?: ShapeSpec("", "What it covers")

    /** A point's type as the model wrote it, as one of [TYPES]. */
    internal fun typeOf(s: String): String = when (val t = s.trim().lowercase(Locale.ROOT)) {
        "rule", "tip", "advice", "lesson", "idea", "insight" -> "principle"
        "claim", "prediction", "opinion" -> "fact"
        "statistic", "figure", "stat", "amount" -> "number"
        "anecdote", "event", "case" -> "story"
        "caution", "risk", "danger", "mistake" -> "warning"
        "instruction", "how-to", "howto", "action" -> "step"
        "term", "meaning" -> "definition"
        else -> if (t in TYPES) t else "fact"
    }

    /** A shape as the model wrote it, as one of [SHAPES], or "" when it is none of them. */
    internal fun shapeOf(s: String): String = when (val t = s.trim().lowercase(Locale.ROOT)) {
        "howto", "how to", "tutorial", "guide", "steps", "walkthrough", "diy" -> "how-to"
        "cooking", "food" -> "recipe"
        "interview", "conversation", "podcast", "discussion", "speech", "panel" -> "talk"
        "explainer", "lesson", "course", "class", "science", "education" -> "lecture"
        "essay", "case", "opinion", "commentary" -> "argument"
        "debate", "versus" -> "debate"
        "story", "narrative", "fiction", "novel", "film", "movie", "drama", "episode", "tv", "show", "thriller", "screenplay" -> "story"
        "history", "biography", "memoir", "documentary", "report", "update" -> "news"
        "comparison", "unboxing", "versus review" -> "review"
        "advice", "teaching", "self-help", "motivational", "sermon" -> "lessons"
        "music", "song", "poem", "poetry", "sketch", "comedy", "entertainment", "trailer" -> "short"
        "glossary", "manual", "encyclopedia" -> "reference"
        else -> if (t in SHAPES) t else ""
    }

    /** The heading the topics go under in the notes, by [shape]: "Steps" for a how-to, "Claims by topic" for a talk. */
    fun shapeTitle(shape: String): String = spec(shape).title

    /** The shape to use when AI gave none, from what the item is. */
    internal fun shapeFor(kind: String): String = when (kind.lowercase(Locale.ROOT)) {
        "video", "transcript", "episode", "podcast" -> "talk"
        "lesson", "course" -> "lecture"
        "book" -> "lessons"
        "article" -> "argument"
        "film", "show", "movie" -> "story"
        else -> ""
    }

    // ------------------------------------------------------------------ the text, in parts

    /** One part of the text. [from] is the time of its first timed line, for a transcript. */
    data class Part(val index: Int, val text: String, val words: Int, val from: Double? = null)

    /**
     * The body as plain lines for the model: headings as `## `, times as `[m:ss] `, lists as `- `. Timed paragraphs (a
     * transcript) lose their rolling caption repeats ([dropRepeats]), so the model never pays to read a line twice.
     */
    fun lines(doc: ExportDoc): List<Pair<String, Double?>> {
        // Speaker turns: a paragraph with a "who" (ObsiTube and ObsiLearn set it from TranscriptTurns) reads as
        // "[m:ss] [Gary] ...". Every step reads the text from this one place ([fullText], [parts]), and [isTurn] cuts
        // parts at those labels.
        var lastTimed = ""
        return doc.blocks.mapNotNull { b -> line(b, lastTimed)?.also { if (b is ExportDoc.Block.Para && b.at != null) lastTimed = it.third } }
            .map { it.first to it.second }
    }

    /** One block as a line, its time, and its words after repeats are taken out (for the next timed paragraph). */
    private fun line(b: ExportDoc.Block, lastTimed: String): Triple<String, Double?, String>? = when (b) {
        is ExportDoc.Block.Para -> {
            val t = b.text.trim().let { if (b.at != null) dropRepeats(it, lastTimed) else it }
            // Who starts speaking here ("[Gary]", "[Speaker 2]"), right after the time, so AI can say who said it.
            t.takeIf { it.isNotEmpty() }?.let { Triple(b.at?.let { at -> "[${ExportNames.clock(at)}] " }.orEmpty() + b.who?.let { w -> "[$w] " }.orEmpty() + it, b.at, it) }
        }
        else -> plainLine(b)?.let { Triple(it.first, it.second, "") }
    }

    private fun plainLine(b: ExportDoc.Block): Pair<String, Double?>? =
        when (b) {
            is ExportDoc.Block.Heading -> b.text.trim().takeIf { it.isNotEmpty() }?.let { "## $it" to null }
            is ExportDoc.Block.Para -> b.text.trim().takeIf { it.isNotEmpty() }?.let { t -> (b.at?.let { "[${ExportNames.clock(it)}] " }.orEmpty() + b.who?.let { w -> "[$w] " }.orEmpty() + t) to b.at }
            is ExportDoc.Block.Quote -> b.text.trim().takeIf { it.isNotEmpty() }?.let { "> $it" to null }
            is ExportDoc.Block.Bullet -> b.text.trim().takeIf { it.isNotEmpty() }?.let { "- $it" to null }
            is ExportDoc.Block.Code -> b.text.trim().takeIf { it.isNotEmpty() }?.let { it to null }
            is ExportDoc.Block.Image -> b.caption.ifBlank { b.alt }.trim().takeIf { it.isNotEmpty() }?.let { "[Picture: $it]" to null }
            ExportDoc.Block.Rule -> null
        }

    /** The whole body as one text. */
    fun fullText(doc: ExportDoc): String = lines(doc).joinToString("\n\n") { it.first }

    /** A stretch of at least this many words said twice in a row is read once ([dropRepeats]). */
    internal const val REPEAT_MIN = 4
    private const val REPEAT_MAX = 40

    /**
     * [text] with rolling caption repeats taken out. YouTube's automatic captions often say a stretch twice ("I've
     * recreated every single set - I've recreated every single set"): a run of [REPEAT_MIN] to [REPEAT_MAX] words that
     * comes again straight after itself (case, marks and a dash between them aside) is kept once, the first time.
     * [before] is the paragraph before: the start of [text] is also dropped when it only says the end of [before]
     * again. A word said over and over ("no no no no") and runs of fewer than [REPEAT_MIN] words are left alone.
     */
    internal fun dropRepeats(text: String, before: String = ""): String {
        val words = text.split(WS).filter { it.isNotEmpty() }
        if (words.size < REPEAT_MIN) return text.trim()
        val norms = words.map { norm(it) }
        // The words already kept, as compared (marks out), the paragraph before's last ones first.
        val seen = ArrayList<String>(before.split(WS).filter { it.isNotEmpty() }.takeLast(REPEAT_MAX).map { norm(it) }.filter { it.isNotEmpty() })
        val out = ArrayList<String>(words.size)
        var i = 0
        while (i < words.size) {
            // A dash, or other marks with no word in them, between a stretch and its repeat goes with the repeat.
            var j = i
            while (j < words.size && norms[j].isEmpty()) j++
            val k = if (j < words.size) repeatAt(norms, j, seen) else 0
            if (k > 0) {
                var n = 0; var x = j
                while (n < k) { if (norms[x].isNotEmpty()) n++; x++ }
                i = x
                continue
            }
            out += words[i]
            if (norms[i].isNotEmpty()) seen += norms[i]
            i++
        }
        return out.joinToString(" ")
    }

    /** How many words from [at] in [norms] say the last words of [seen] again (0 when they do not). Marks-only words are skipped. */
    private fun repeatAt(norms: List<String>, at: Int, seen: List<String>): Int {
        val most = minOf(REPEAT_MAX, seen.size)
        for (k in most downTo REPEAT_MIN) {
            if (norms[at] != seen[seen.size - k]) continue
            var x = at; var n = 0; var ok = true
            val distinct = HashSet<String>()
            var letters = 0
            while (n < k) {
                if (x >= norms.size) { ok = false; break }
                val w = norms[x++]
                if (w.isEmpty()) continue
                if (w != seen[seen.size - k + n]) { ok = false; break }
                distinct += w; letters += w.length; n++
            }
            if (ok && distinct.size >= 2 && letters >= 12) return k
        }
        return 0
    }

    private fun norm(w: String) = w.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }

    fun words(s: String): Int = s.split(WS).count { it.isNotEmpty() }

    /**
     * The body in parts of about [maxWords] words, split between paragraphs. A paragraph longer than a part is split
     * between sentences (between words when it has no sentence ends). No part is empty; all the text is there, in order.
     */
    fun parts(doc: ExportDoc, maxWords: Int = PART_WORDS): List<Part> {
        val pieces = ArrayList<Pair<String, Double?>>()
        lines(doc).forEach { (t, at) ->
            if (words(t) <= maxWords) pieces += t to at
            else split(t, maxWords).forEachIndexed { i, s -> pieces += s to if (i == 0) at else null }
        }
        val out = ArrayList<Part>()
        var cur = ArrayList<Pair<String, Double?>>()
        val counts = ArrayList<Int>()
        fun emit(list: List<Pair<String, Double?>>, ws: List<Int>) {
            val text = list.joinToString("\n\n") { it.first }.trim()
            if (text.isNotBlank()) out += Part(out.size, text, ws.sum(), list.firstNotNullOfOrNull { it.second })
        }
        pieces.forEach { (t, at) ->
            val w = words(t)
            if (counts.isNotEmpty() && counts.sum() + w > maxWords) {
                // A conversation is cut where a speaker starts, so no answer is split from its question.
                val cut = turnCut(cur, counts, maxWords)
                emit(cur.subList(0, cut), counts.subList(0, cut))
                cur = ArrayList(cur.subList(cut, cur.size))
                val rest = counts.subList(cut, counts.size).toList()
                counts.clear(); counts.addAll(rest)
                if (counts.isNotEmpty() && counts.sum() + w > maxWords) { emit(cur, counts); cur = ArrayList(); counts.clear() }
            }
            cur += t to at; counts += w
        }
        emit(cur, counts)
        return out
    }

    /** True when [line] starts a new speaker's turn: `>>` as captions mark it, after its time mark. */
    internal fun isTurn(line: String): Boolean {
        val t = line.replace(LEAD_MARK, "").trimStart()
        if (t.startsWith(">>")) return true
        // A speaker label at the start ("[Gary]", "[Speaker 2]"), as labelled transcripts have; never "[Music]" and the like.
        val label = SPEAKER.find(t)?.groupValues?.get(1) ?: return false
        return label.lowercase(Locale.ROOT) !in NOT_SPEAKERS
    }

    private val LEAD_MARK = Regex("^\\[\\d{1,3}(?::\\d{2}){1,2}\\]\\s*")
    private val SPEAKER = Regex("^\\[((?:Speaker \\d{1,2})|(?:\\p{Lu}[\\p{L} .'-]{0,38}))\\]\\s")
    private val NOT_SPEAKERS = setOf("music", "applause", "laughter", "laughs", "cheering", "silence", "inaudible", "noise", "picture")

    /**
     * Where to end a full part: at the last speaker turn ([isTurn]) in its final [TURN_SHARE] of words, so the turn
     * starts the next part; at its end when there is none.
     */
    private fun turnCut(cur: List<Pair<String, Double?>>, counts: List<Int>, maxWords: Int): Int {
        var tail = 0
        for (i in cur.indices.reversed()) {
            tail += counts[i]
            if (tail > maxWords * TURN_SHARE) break
            if (i > 0 && isTurn(cur[i].first)) return i
        }
        return cur.size
    }

    private const val TURN_SHARE = 0.3

    /** A paragraph too long for one part, cut between sentences, or between words when it must. */
    internal fun split(text: String, maxWords: Int): List<String> {
        val sentences = text.split(Regex("(?<=[.!?])\\s+")).filter { it.isNotBlank() }
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var n = 0
        fun flush() { if (cur.isNotBlank()) out += cur.toString().trim(); cur.setLength(0); n = 0 }
        sentences.forEach { s ->
            val ws = s.split(WS).filter { it.isNotEmpty() }
            if (ws.size > maxWords) {
                flush()
                ws.chunked(maxWords).forEach { out += it.joinToString(" ") }
                return@forEach
            }
            if (n > 0 && n + ws.size > maxWords) flush()
            if (cur.isNotEmpty()) cur.append(' ')
            cur.append(s.trim()); n += ws.size
        }
        flush()
        return out
    }

    // ------------------------------------------------------------------ the estimate shown before it runs

    /** What a run will be: [words] read, [parts] read one by one, [calls] to AI in all, about [seconds] long. */
    data class Estimate(val words: Int, val parts: Int, val calls: Int, val seconds: Int) {
        /** "About 40k words · 9 parts · about 2 min". */
        fun said(): String = listOfNotNull(
            "About ${count(words)} words",
            if (parts > 1) "$parts parts" else null,
            "about ${time(seconds)}",
        ).joinToString(" · ")
    }

    /** How big a run of [mode] on [doc] is, and roughly how long it takes. */
    fun estimate(doc: ExportDoc, mode: Mode): Estimate = when (mode) {
        Mode.Highlights -> {
            // Cheap enough for the main thread: no searching the text, just counting.
            val w = doc.highlights.sumOf { words(it.text) + words(it.note) + 2 * AROUND_WORDS + 8 }
            val batches = ceil(w / PART_WORDS.toDouble()).toInt().coerceAtLeast(1)
            val calls = batches + if (batches > 1) 1 else 0
            Estimate(w, batches, calls, 15 + 20 * calls)
        }
        Mode.Deep -> {
            val ps = parts(doc)
            val w = ps.sumOf { it.words }
            val n = ps.size.coerceAtLeast(1)
            val joins = if (n <= 1) 0 else joinCalls(n)
            // A thorough part takes about 40 s; a few go at once. A join thinks longer; the last check is short.
            Estimate(w, n, n + joins + 1, 40 * ceil(n / AT_ONCE.toDouble()).toInt() + 60 * joins + 15)
        }
    }

    /** The deep estimate from a word count alone, for a text not loaded yet. */
    fun estimateWords(words: Int): Estimate {
        val n = ceil(words / PART_WORDS.toDouble()).toInt().coerceAtLeast(1)
        val joins = if (n <= 1) 0 else joinCalls(n)
        return Estimate(words, n, n + joins + 1, 40 * ceil(n / AT_ONCE.toDouble()).toInt() + 60 * joins + 15)
    }

    internal fun joinCalls(n: Int): Int {
        var left = n; var calls = 0
        while (left > 1) { val groups = ceil(left / JOIN_GROUP.toDouble()).toInt(); calls += groups; left = groups }
        return calls
    }

    internal fun count(n: Int): String = when {
        n >= 10_000 -> "${(n + 500) / 1000}k"
        n >= 1_000 -> String.format(Locale.US, "%.1fk", n / 1000.0).replace(".0k", "k")
        else -> n.toString()
    }

    internal fun time(s: Int): String = when {
        s < 60 -> "${((s + 9) / 10) * 10} s"
        s < 3600 -> "${(s + 30) / 60} min"
        else -> String.format(Locale.US, "%.1f h", s / 3600.0).replace(".0 h", " h")
    }

    // ------------------------------------------------------------------ highlights for the model

    /** Each highlight's id for the model: "H1", "H2", in reading order. */
    fun label(doc: ExportDoc): Map<Int, String> = doc.highlights.indices.associateWith { "H${it + 1}" }

    /** A highlight's words with [n] words on each side from the body, the highlight in `[[ ]]`. Null when not found. */
    internal fun around(full: String, text: String, n: Int = AROUND_WORDS): String? {
        val r = findIn(full, text) ?: return null
        val before = full.substring(0, r.first).split(WS).filter { it.isNotEmpty() }.takeLast(n).joinToString(" ")
        val after = full.substring(r.last + 1).split(WS).filter { it.isNotEmpty() }.take(n).joinToString(" ")
        return "…$before [[${full.substring(r.first, r.last + 1).trim()}]] $after…"
    }

    /** One highlight as the model reads it: id, time or place, colour, words, the note, and the words around it. */
    internal fun highlightLine(m: ExportDoc.Mark, id: String, full: String): String = buildString {
        append(id)
        val at = m.at
        if (at != null) append(" [").append(ExportNames.clock(at)).append(']')
        else if (m.place.isNotBlank()) append(" (").append(m.place).append(')')
        HighlightColors.getOrNull(m.color)?.name?.let { append(" colour: ").append(it) }
        append("\n\"").append(m.text.trim().replace(WS, " ")).append('"')
        if (m.note.isNotBlank()) append("\nReader's note: ").append(m.note.trim().replace(WS, " "))
        if (full.isNotEmpty()) around(full, m.text)?.let { append("\nAround it: ").append(it) }
    }

    internal fun highlightListing(doc: ExportDoc, labels: Map<Int, String>, only: Collection<Int> = doc.highlights.indices.toList()): String {
        val full = fullText(doc)
        return only.joinToString("\n\n") { i -> highlightLine(doc.highlights[i], labels.getValue(i), full) }
    }

    /** Highlight indexes in batches that each fit one call. */
    internal fun highlightBatches(doc: ExportDoc, maxWords: Int = PART_WORDS): List<List<Int>> {
        val full = fullText(doc)
        val labels = label(doc)
        val out = ArrayList<List<Int>>()
        var cur = ArrayList<Int>()
        var n = 0
        doc.highlights.indices.forEach { i ->
            val w = words(highlightLine(doc.highlights[i], labels.getValue(i), full))
            if (cur.isNotEmpty() && n + w > maxWords) { out += cur; cur = ArrayList(); n = 0 }
            cur += i; n += w
        }
        if (cur.isNotEmpty()) out += cur
        return out
    }

    /**
     * Where a highlight's words are in [hay]: as they are; else with caption repeats taken out as the text was
     * ([dropRepeats]); else, for a highlight of 8 words or more that ran into a repeat, where its last or first half is.
     */
    internal fun findIn(hay: String, text: String): IntRange? {
        ExportDoc.find(hay, text)?.let { return it }
        dropRepeats(text).takeIf { it != text.trim() }?.let { d -> ExportDoc.find(hay, d)?.let { return it } }
        val ws = text.split(WS).filter { it.isNotEmpty() }
        if (ws.size < 8) return null
        val half = ws.size / 2
        return ExportDoc.find(hay, ws.takeLast(half).joinToString(" ")) ?: ExportDoc.find(hay, ws.take(half).joinToString(" "))
    }

    /** Which part each highlight is in (by its words), keyed by highlight index. Highlights not found are left out. */
    internal fun placeHighlights(doc: ExportDoc, parts: List<Part>): Map<Int, Int> {
        val out = HashMap<Int, Int>()
        doc.highlights.forEachIndexed { i, m ->
            val p = parts.indexOfFirst { findIn(it.text, m.text) != null }
            if (p >= 0) out[i] = p
        }
        return out
    }

    // ------------------------------------------------------------------ JSON in, checked

    /**
     * The model's answer as a [Result]. Null when it is not JSON or holds nothing useful. Unknown values are dropped.
     * An answer cut off at the token limit keeps every item that came whole ([repairJson]), so it is not paid for again.
     * With [source] (the text the model read), a quote is kept only when its words are in it ([locate]: whole, or as
     * "first words … last words", the middle filled in from the text), with where it sits and the time of the nearest
     * `[m:ss]` mark before it; a quote not found is dropped.
     */
    fun parse(reply: String, source: String? = null): Result? {
        val o = Ai.jsonObject(reply) ?: repairJson(reply)?.let { Ai.jsonObject(it) }
            ?: escapeStrayQuotes(reply).let { fixed -> Ai.jsonObject(fixed) ?: repairJson(fixed)?.let { Ai.jsonObject(it) } } ?: return null
        fun quote(text: String, at: String = "", why: String = ""): Quote? {
            val t = text.trim().trim('"', '“', '”').trim()
            if (t.isEmpty()) return null
            if (source == null) return Quote(t, seconds(at), why)
            val r = locate(source, t) ?: return null
            return Quote(source.substring(r.first, r.last + 1).replace(WS, " ").trim(), seconds(at) ?: timeBefore(source, r.first), why, r.first, r.last + 1)
        }
        val r = Result(
            summary = o.str("summary"),
            keyIdeas = o.strings("key_ideas"),
            arguments = o.objects("arguments").mapNotNull { a -> a.str("point").ifBlank { null }?.let { Argument(it, a.str("reasoning")) } },
            claims = o.objects("claims").mapNotNull { c ->
                val claim = c.str("claim").ifBlank { return@mapNotNull null }
                Claim(claim, c.str("evidence"), c.str("support").lowercase().takeIf { it in SUPPORT }.orEmpty(), c.str("counterpoints"), refs(c))
            },
            numbers = o.objects("numbers").mapNotNull { n -> n.str("value").ifBlank { null }?.let { Figure(it, n.str("meaning"), seconds(n.str("at"))) } },
            dates = o.objects("dates").mapNotNull { d -> d.str("date").ifBlank { null }?.let { Dated(it, d.str("event")) } },
            quotes = o.objects("quotes").mapNotNull { q -> quote(q.str("text"), q.str("at"), q.str("why")) },
            definitions = o.objects("definitions").mapNotNull { d -> d.str("term").ifBlank { null }?.let { Definition(it, d.str("meaning")) } },
            entities = o.objects("entities").mapNotNull { e ->
                val name = cleanName(e.str("name")).ifBlank { return@mapNotNull null }
                val kind = kindOf(e.str("kind"))
                val quotes = (e["quotes"] as? JsonArray).orEmpty().mapNotNull { q ->
                    when (q) {
                        is JsonPrimitive -> q.contentOrNull?.let { quote(it) }
                        is JsonObject -> quote(q.str("text"), q.str("at"))
                        else -> null
                    }
                }.take(3)
                val aliases = e.strings("aliases").map { cleanName(it) }.filter { it.isNotBlank() && !it.equals(name, true) }.distinctBy { it.lowercase() }
                Entity(name, kind, e.str("about"), aliases, quotes)
            },
            sections = o.objects("sections").mapNotNull { s ->
                val title = s.str("title").ifBlank { return@mapNotNull null }
                Section(title, seconds(s.str("at")), s.str("summary"))
            },
            takes = o.objects("highlights").mapNotNull { h ->
                val id = h.str("id").trim().uppercase().ifBlank { return@mapNotNull null }
                val take = h.str("take").ifBlank { return@mapNotNull null }
                id to take
            }.toMap(),
            questions = o.strings("questions"),
            tags = ExportDoc.cleanTags(o.strings("tags").map { it.lowercase() }),
            points = o.objects("points").mapNotNull { p -> point(p, source) },
            shape = shapeOf(o.str("shape")),
            topics = o.objects("topics").mapNotNull { t -> topic(t) },
            shape2 = shapeOf(o.str("shape2")),
            extras = o.objects("extras").mapNotNull { e -> e.str("section").ifBlank { null }?.let { Extra(it.take(60), saids(e["items"])) }?.takeIf { it.items.isNotEmpty() } },
            sponsors = o.objects("sponsors").mapNotNull { a ->
                val name = a.str("name").ifBlank { return@mapNotNull null }
                Sponsor(name.take(80), seconds(a.str("at"))?.let { t -> if (source != null) snapTime(source, t) else t })
            },
        )
        return r.takeUnless { it.isEmpty }
    }

    /**
     * One point as the model wrote it. With [source]: a time is kept only as one of the text's own marks (a time
     * between marks goes back to the mark before it); a text's anchor is found in it ([locate]), which gives the point
     * its place, and its time when the text has marks.
     */
    private fun point(p: JsonObject, source: String?): Point? {
        val text = p.str("point").ifBlank { return null }
        val anchor = p.str("anchor").trim('"', '“', '”').trim()
        val hit = if (source != null && anchor.isNotEmpty()) locate(source, anchor) else null
        val said = seconds(p.str("at"))
        val at = when {
            source == null -> said
            said != null -> snapTime(source, said)
            else -> null
        } ?: hit?.let { timeBefore(source!!, it.first) }
        val start = hit?.first ?: at?.let { t -> source?.indexOf("[${ExportNames.clock(t)}]")?.takeIf { it >= 0 } } ?: -1
        return Point(text, p.str("topic").take(80), typeOf(p.str("type")), p.str("lesson"), at, anchor.take(200), start)
    }

    /** One compiled topic as the model wrote it. Its refs are cleaned later, against the points that exist ([cleanTopics]). */
    private fun topic(t: JsonObject): Topic? {
        val name = t.str("topic").ifBlank { return null }
        val examples = t.objects("examples").mapNotNull { e -> e.str("example").ifBlank { null }?.let { Example(it, e.str("lesson"), refs(e)) } }
        val sections = t.objects("sections").mapNotNull { x ->
            x.str("text").ifBlank { null }?.let {
                Said(it, refs(x), x.str("heading").ifBlank { x.str("lead") }.take(120), x.str("quote").take(400), x.strings("items").take(12), table(x["table"]))
            }
        }
        return Topic(
            name, t.str("gist"), saids(t["points"]), examples, shapeOf(t.str("shape")),
            sections, t.strings("remember").take(6), t.strings("watch").take(6), t.strings("do").take(8),
            chapter = "sections" in t || "remember" in t || "watch" in t,
        ).takeIf { it.gist.isNotBlank() || it.points.isNotEmpty() || it.examples.isNotEmpty() || it.sections.isNotEmpty() }
    }

    /** A table as AI wrote it: {"columns": [...], "rows": [[...]]}; null when it has no columns or rows. */
    private fun table(e: JsonElement?): Table? {
        val o = e as? JsonObject ?: return null
        val cols = (o["columns"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }.filter { it.isNotEmpty() }.take(5)
        val rows = (o["rows"] as? JsonArray).orEmpty().mapNotNull { r -> (r as? JsonArray)?.map { (it as? JsonPrimitive)?.contentOrNull?.trim().orEmpty() }?.take(cols.size) }
            .filter { r -> r.any { it.isNotEmpty() } }.take(12)
        return if (cols.size >= 2 && rows.isNotEmpty()) Table(cols, rows.map { it + List(cols.size - it.size) { "" } }) else null
    }

    private fun refs(o: JsonObject): List<String> = (o["refs"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.let { r -> refId(r) } }

    /** Merged lines as the model wrote them: {"lead", "text", "refs"}, or plain strings. */
    private fun saids(e: JsonElement?): List<Said> = (e as? JsonArray).orEmpty().mapNotNull { x ->
        when (x) {
            is JsonObject -> x.str("text").ifBlank { x.str("point") }.ifBlank { null }?.let { Said(it, refs(x), x.str("lead").take(60)) }
            is JsonPrimitive -> x.contentOrNull?.trim()?.ifBlank { null }?.let { Said(it) }
            else -> null
        }
    }

    /** "p12", "P12", "12" or "[p12]" as "p12"; null for anything else. */
    internal fun refId(s: String): String? = Regex("^\\[?\\s*[pP]?(\\d{1,5})\\s*\\]?$").find(s.trim())?.let { "p" + it.groupValues[1].toInt() }

    /** [t] when it is one of the time marks in [source]; else the last mark before it (within two minutes); else null. */
    internal fun snapTime(source: String, t: Double): Double? {
        val marks = TIME_MARK.findAll(source).mapNotNull { seconds(it.groupValues[1]) }.toList()
        if (marks.isEmpty() || t in marks) return if (marks.isEmpty()) null else t
        return marks.filter { it <= t }.maxOrNull()?.takeIf { t - it <= 120 }
    }

    /** Most characters a "first words … last words" quote may cover. */
    private const val QUOTE_SPAN = 900

    /**
     * Where quote [q] is in [source]: its words as they are, else (written short as "first words … last words") from
     * where the first words are to the end of the last words, within [QUOTE_SPAN] characters. Null when not there.
     */
    internal fun locate(source: String, q: String): IntRange? {
        ExportDoc.find(source, q)?.let { return it }
        val ends = q.split(ELLIPSIS).map { it.trim() }.filter { it.isNotEmpty() }
        if (ends.size < 2) return null
        val head = ends.first(); val tail = ends.last()
        val hw = head.split(WS).filter { it.isNotEmpty() }
        if (hw.isEmpty()) return null
        val starts = Regex(hw.joinToString("\\s+") { Regex.escape(it) }, RegexOption.IGNORE_CASE).findAll(source).take(8)
        for (a in starts) {
            // First words longer than the span leave no room for the last ones (and a backwards substring would throw).
            val end = minOf(source.length, a.range.first + QUOTE_SPAN)
            if (end <= a.range.last + 1) continue
            val window = source.substring(a.range.last + 1, end)
            val b = ExportDoc.find(window, tail) ?: continue
            return a.range.first..(a.range.last + 1 + b.last)
        }
        return null
    }

    /**
     * Quote marks the model left bare inside a string (`the "daddy" t-shirt`) escaped, so the answer reads. A quote
     * inside a string ends it only when what follows is a comma, colon or closing bracket; any other is part of the text.
     * One such slip used to lose a whole part of a long talk.
     */
    internal fun escapeStrayQuotes(s: String): String {
        val out = StringBuilder(s.length + 16)
        var inString = false; var escaped = false
        for (i in s.indices) {
            val c = s[i]
            if (!inString) { out.append(c); if (c == '"') inString = true; continue }
            when {
                escaped -> { escaped = false; out.append(c) }
                c == '\\' -> { escaped = true; out.append(c) }
                c == '"' -> {
                    var j = i + 1
                    while (j < s.length && s[j].isWhitespace()) j++
                    if (j >= s.length || s[j] in ",:}]") { inString = false; out.append(c) } else out.append("\\\"")
                }
                else -> out.append(c)
            }
        }
        return out.toString()
    }

    /**
     * A JSON object cut off part way (the model hit its token limit) closed at the last item that came whole: the text
     * up to the last comma or closing bracket outside a string, with the brackets still open closed. Null when [s]
     * has no object in it. The caller still checks that the result reads.
     */
    internal fun repairJson(s: String): String? {
        val t = Ai.stripFence(s)
        val from = t.indexOf('{')
        if (from < 0) return null
        val stack = StringBuilder()
        // Places the text can be cut: just before a comma, or just after a closing bracket, with the brackets open there.
        val cuts = ArrayList<Pair<Int, String>>()
        var inString = false; var escaped = false
        for (i in from until t.length) {
            val c = t[i]
            if (inString) {
                when { escaped -> escaped = false; c == '\\' -> escaped = true; c == '"' -> inString = false }
                continue
            }
            when (c) {
                '"' -> inString = true
                '{', '[' -> stack.append(c)
                '}', ']' -> {
                    if (stack.isEmpty()) return null
                    stack.setLength(stack.length - 1)
                    if (stack.isEmpty()) return t.substring(from, i + 1) // Whole after all.
                    cuts += (i + 1) to stack.toString()
                }
                ',' -> cuts += i to stack.toString()
            }
        }
        for ((at, open) in cuts.asReversed().take(60)) {
            val closed = t.substring(from, at) + open.reversed().map { if (it == '{') '}' else ']' }.joinToString("")
            if (runCatching { Ai.json.parseToJsonElement(closed) }.isSuccess) return closed
        }
        return null
    }

    /** A kind as the model wrote it, as one of [KINDS] ("term", "idea" and unknown kinds are concepts). */
    internal fun kindOf(s: String): String = when (val k = s.trim().lowercase()) {
        "organization", "company", "group", "institution" -> "organisation"
        "book", "film", "paper", "study", "song", "law" -> "work"
        "city", "country", "location" -> "place"
        "people" -> "person"
        else -> if (k in KINDS) k else "concept"
    }

    /** "1:02:03" or "12:04" to seconds. Null for anything else. */
    fun seconds(s: String): Double? {
        val t = s.trim().trim('[', ']')
        if (!Regex("^\\d{1,3}(:\\d{2}){1,2}$").matches(t)) return null
        return t.split(':').fold(0.0) { acc, p -> acc * 60 + p.toInt() }
    }

    /** The time of the last `[m:ss]` mark at or before [pos] in [text]. Null when there is none. */
    internal fun timeBefore(text: String, pos: Int): Double? =
        TIME_MARK.findAll(text.substring(0, pos.coerceIn(0, text.length))).lastOrNull()?.let { seconds(it.groupValues[1]) }

    /** The [Result] as compact JSON, for the join step (only what it needs). */
    internal fun forJoin(r: Result, ideas: Boolean = true): String = buildJsonObject {
        put("summary", r.summary)
        // With the points sent as their own lines, the part's ideas would only say them again.
        if (ideas) put("key_ideas", buildJsonArray { r.keyIdeas.forEach { add(JsonPrimitive(it)) } })
        put("arguments", buildJsonArray { r.arguments.forEach { a -> add(buildJsonObject { put("point", a.point); put("reasoning", a.reasoning) }) } })
        put("claims", buildJsonArray {
            r.claims.forEach { c -> add(buildJsonObject { put("claim", c.claim); put("evidence", c.evidence); put("support", c.support); put("counterpoints", c.counterpoints) }) }
        })
        put("sections", buildJsonArray { r.sections.forEach { add(JsonPrimitive(it.title)) } })
    }.toString()

    /**
     * Joins results in Kotlin, without AI: the fallback when a join call fails, and how entities, sections, numbers,
     * dates, quotes, definitions and highlight takes are always joined (they are exact; AI is not asked to redo them).
     */
    fun merge(rs: List<Result>): Result = Result(
        summary = rs.map { it.summary.trim() }.filter { it.isNotEmpty() }.joinToString(" "),
        keyIdeas = rs.flatMap { it.keyIdeas }.distinctBy { key(it) },
        arguments = rs.flatMap { it.arguments }.distinctBy { key(it.point) },
        claims = rs.flatMap { it.claims }.distinctBy { key(it.claim) },
        numbers = rs.flatMap { it.numbers }.distinctBy { key(it.value + " " + it.meaning) },
        dates = rs.flatMap { it.dates }.distinctBy { key(it.date + " " + it.event) },
        quotes = rs.flatMap { it.quotes }.distinctBy { key(it.text) },
        definitions = rs.flatMap { it.definitions }.groupBy { key(it.term) }.values.map { same -> same.maxBy { it.meaning.length } },
        entities = mergeEntities(rs.flatMap { it.entities }),
        sections = rs.flatMap { it.sections },
        takes = rs.fold(emptyMap()) { acc, r -> acc + r.takes.filterKeys { it !in acc } },
        questions = rs.flatMap { it.questions }.distinctBy { key(it) },
        tags = rs.flatMap { it.tags }.distinct(),
        points = rs.flatMap { it.points },
        shape = rs.firstNotNullOfOrNull { it.shape.ifBlank { null } }.orEmpty(),
        topics = rs.flatMap { it.topics },
        sponsors = rs.flatMap { it.sponsors }.distinctBy { key(it.name) + "@" + (it.at?.toLong() ?: -1L) },
        shape2 = rs.firstNotNullOfOrNull { it.shape2.ifBlank { null } }.orEmpty(),
        extras = rs.flatMap { it.extras },
    )

    private fun key(s: String) = s.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    /**
     * One entry per thing, across parts: entries are the same when a name or alias of one is a name or alias of the
     * other (case and marks do not matter). The name used most wins (the longest on a tie); every other name becomes an
     * alias; the longest line about it is kept; quotes are joined (at most five); [Entity.mentions] adds up; the kind
     * named most often wins. Ordered by mentions, then name.
     */
    fun mergeEntities(es: List<Entity>): List<Entity> {
        // Union-find over the entries: two entries sharing any name or alias end up in one group.
        val parent = IntArray(es.size) { it }
        fun root(i: Int): Int { var x = i; while (parent[x] != x) { parent[x] = parent[parent[x]]; x = parent[x] }; return x }
        val owner = HashMap<String, Int>()
        es.forEachIndexed { i, e ->
            (listOf(e.name) + e.aliases).map { key(it) }.filter { it.isNotEmpty() }.forEach { k ->
                val o = owner[k]
                if (o == null) owner[k] = i else { val a = root(o); val b = root(i); if (a != b) parent[b] = a }
            }
        }
        val groups = es.indices.groupBy { root(it) }.values.map { idx -> idx.map { es[it] } }
        return groups.map { g ->
            val names = g.groupingBy { it.name }.eachCount()
            val name = names.entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenByDescending { it.key.length }).first().key
            val kind = g.groupingBy { it.kind }.eachCount().maxBy { it.value }.key
            Entity(
                name = name,
                kind = kind,
                about = g.maxBy { it.about.length }.about,
                aliases = (g.map { it.name } + g.flatMap { it.aliases }).filter { !it.equals(name, true) }.distinctBy { it.lowercase(Locale.ROOT) },
                quotes = g.flatMap { it.quotes }.distinctBy { key(it.text) }.take(5),
                mentions = g.sumOf { it.mentions },
            )
        }.sortedWith(compareByDescending<Entity> { it.mentions }.thenBy { it.name.lowercase(Locale.ROOT) })
    }

    /** A name safe as a note name and link: brackets, hash, caret, pipe, slashes, colon, star, question mark, quotes and angle brackets taken out. */
    fun cleanName(s: String): String = s.replace(Regex("(?<=\\p{L})''(?=\\p{L})"), "'").replace(Regex("[\\[\\]#^|\\u2502\\\\/:*?\"<>\\u0000-\\u001F]+"), " ").replace(WS, " ").trim().trim('.').trim()

    // ------------------------------------------------------------------ running it

    /** Who answered, for the notes: "DeepSeek deepseek-chat", or "On the phone". "" when not known. */
    fun modelName(context: Context, mode: Mode): String {
        val c = Ai.store(context).value
        val phone = c.onPhone != "off" && OnPhone.state.value.ready
        val (p, m) = c.route(if (mode == Mode.Deep || bigOnly(c, phone)) AiJob.Big else AiJob.Everyday)
            ?: return if (phone) "On the phone" else ""
        return "${p.title} $m"
    }

    /**
     * True when only a Big-jobs service is set up (DeepSeek for big jobs, say, and no everyday service or phone
     * model): then the small asks (Analyze my highlights, Ask) go to it too, without thinking, instead of failing
     * with "Set up AI" while [setUp] says AI is there.
     */
    fun bigOnly(c: AiConfig, phone: Boolean): Boolean = !phone && c.route(AiJob.Everyday) == null && c.route(AiJob.Big) != null

    /** [bigOnly] for this phone now. */
    fun bigOnly(context: Context): Boolean {
        val c = Ai.store(context).value
        return bigOnly(c, c.onPhone != "off" && OnPhone.state.value.ready)
    }

    /** True when some AI is set up (a service with what it needs, or the model on the phone), online or not. A Big-jobs service alone (DeepSeek, say) is enough for Deep analysis. */
    fun setUp(context: Context): Boolean {
        val c = Ai.store(context).value
        return c.ready || c.route(AiJob.Big) != null || (c.onPhone != "off" && OnPhone.state.value.ready)
    }

    /**
     * Most tokens one part's answer may take. A cap, not a cost: a full part answer is about 4–6k with its points;
     * DeepSeek allows 8192 without thinking, so this stays under it.
     */
    const val PART_TOKENS = 8000

    /**
     * What a run found: the [result], how many [parts] it read, how many it [missed] (AI failed twice), how many came
     * from answers saved by an earlier run ([reused], no AI paid), how many had nothing to read ([skipped]), and what
     * AI cost ([usage]). [records]: every part's saved record ([AnalysisMemory.PartRecord]), in order.
     */
    class Found(
        val result: Result, val parts: Int, val missed: Int, val reused: Int = 0, val skipped: Int = 0,
        val usage: Ai.Usage = Ai.Usage(), val records: List<AnalysisMemory.PartRecord> = emptyList(),
    )

    /**
     * Runs the analysis. [progress] gets 0 to 1. Throws [AiException] with a plain message when AI cannot answer.
     * Cancel the coroutine to stop between calls. Deep analysis runs wholly on the Big-jobs service and model (DeepSeek
     * direct, OpenRouter, any): the parts without thinking, the join with it. Each part's answer is saved in
     * [AnalysisMemory] under [itemKey], so the same part read again costs nothing.
     */
    suspend fun run(context: Context, doc: ExportDoc, mode: Mode, itemKey: String = "", progress: (Float) -> Unit = {}): Found {
        // Only a Big-jobs service: every ask goes there (a small one without thinking), so highlights work too.
        val up = bigOnly(context)
        val ask: AnalysisAsker = { a -> askAi(context, if (up && !a.big) AnalysisAsk(a.system, a.user, a.maxTokens, true, a.source, a.cache, a.think ?: false) else a) }
        return when (mode) {
            Mode.Highlights -> highlights(doc, ask, progress)
            Mode.Deep -> deep(doc, ask, AnalysisMemory.book(context, itemKey), modelName(context, Mode.Deep), itemKey, progress)
        }
    }

    private suspend fun askAi(context: Context, a: AnalysisAsk): AnalysisGot {
        var last: Exception? = null
        var spent = Ai.Usage()
        // Two tries at most. A reply cut off at its limit is mended in [parse], so only an unreadable one is asked again.
        repeat(2) {
            currentCoroutineContext().ensureActive()
            try {
                val got = Ai.askFull(context, a.system, a.user, jsonOut = true, maxTokens = a.maxTokens, big = a.big, cache = a.cache, think = a.think)
                spent += got.usage
                parse(got.text, a.source)?.let { return AnalysisGot(it, got.text, spent, got.model) }
                last = AiException("AI's answer could not be read. Try again.")
            } catch (e: AiFiltered) { throw e } catch (e: AiException) { last = e }
        }
        throw last ?: AiException("AI's answer could not be read. Try again.")
    }

    /**
     * One part read by AI. When the service's content filter stops the answer ([AiFiltered]), the part is read again
     * in halves, and a filtered half in halves again, so only the small piece the filter will not touch is left out,
     * not the whole part (a political interview lost a third of its parts to DeepSeek's filter). Points keep their
     * place in the part's own text.
     */
    internal suspend fun readPart(
        doc: ExportDoc, ask: AnalysisAsker, sys: String, index: Int, total: Int, text: String, hl: String, cache: Boolean, depth: Int = 0,
    ): AnalysisGot {
        try {
            return ask(AnalysisAsk(sys, AnalysisPrompts.partAsk(doc.shownTitle, doc.author, index + 1, total, text, hl), PART_TOKENS, true, text, cache = cache, think = false))
        } catch (e: AiFiltered) {
            val n = words(text)
            if (depth >= FILTER_SPLITS || n < 2 * FILTER_MIN_WORDS) return AnalysisGot(Result())
            var usage = Ai.Usage()
            var model = ""
            var from = 0
            val rs = split(text, n / 2 + 1).mapIndexed { k, piece ->
                val off = text.indexOf(piece.take(80), from).also { if (it >= 0) from = it + 1 }
                val got = readPart(doc, ask, sys, index, total, piece, if (k == 0) hl else "", cache, depth + 1)
                usage += got.usage
                model = got.model.ifBlank { model }
                got.result.copy(points = got.result.points.map { pt -> pt.copy(start = if (off >= 0 && pt.start >= 0) off + pt.start else -1) })
            }
            return AnalysisGot(merge(rs), "", usage, model)
        }
    }

    /** A filtered part is halved at most this many times; a piece shorter than [FILTER_MIN_WORDS] is not halved. */
    private const val FILTER_SPLITS = 2
    private const val FILTER_MIN_WORDS = 300

    /**
     * At most [MAX_CHAPTERS] chapters: AI sometimes gives a rambling talk one chapter per tangent (17 for a one-hour
     * speech). The chapters with the least in them go; the rest keep their order. Not a book of chapters: as it is.
     */
    internal fun capChapters(topics: List<Topic>): List<Topic> {
        val chapters = topics.filter { it.isChapter }
        if (chapters.size <= MAX_CHAPTERS) return topics
        fun weight(t: Topic) = t.sections.sumOf { it.refs.size } + t.sections.size + if (t.topic.equals("Views as stated", true)) 1000 else 0
        val keep = chapters.sortedByDescending { weight(it) }.take(MAX_CHAPTERS).toSet()
        return topics.filter { !it.isChapter || it in keep }
    }

    const val MAX_CHAPTERS = 10

    /** Adds up what each ask cost, from many asks at once. */
    internal class Spent {
        private var total = Ai.Usage()
        @Synchronized fun add(u: Ai.Usage) { total += u }
        val value: Ai.Usage @Synchronized get() = total
    }

    internal suspend fun highlights(doc: ExportDoc, ask: AnalysisAsker, progress: (Float) -> Unit): Found {
        if (doc.highlights.isEmpty()) throw AiException("Highlight something first.")
        val labels = label(doc)
        val batches = highlightBatches(doc)
        val full = fullText(doc)
        val sys = AnalysisPrompts.highlightsSystem(doc.kind)
        val spent = Spent()
        progress(0.05f)
        val done = AtomicInteger()
        val rs = coroutineScope {
            val gate = Semaphore(AT_ONCE)
            batches.map { b ->
                async {
                    gate.withPermit {
                        val listing = highlightListing(doc, labels, b)
                        ask(AnalysisAsk(sys, AnalysisPrompts.highlightsAsk(doc.shownTitle, doc.author, listing), 8000, false, full.ifEmpty { listing }, cache = batches.size > 1))
                            .also { spent.add(it.usage); progress(0.05f + 0.8f * done.incrementAndGet() / batches.size) }.result
                    }
                }
            }.awaitAll()
        }
        val joined = if (rs.size == 1) rs.first() else join(doc, ask, rs, emptyList(), labels, spent)
        progress(0.9f)
        return Found(cover(doc, ask, joined, labels, spent), rs.size, 0, usage = spent.value)
    }

    /** True when [text] has words worth reading: at least [SIGNAL_WORDS] once time marks and tags like [Music] are taken out. */
    internal fun hasSignal(text: String): Boolean = words(text.replace(TIME_MARK, " ").replace(TAG, " ")) >= SIGNAL_WORDS

    private const val SIGNAL_WORDS = 20

    /** Where each part starts in [full] (the text [fullText] gives), or -1 when it cannot be found. */
    internal fun partStarts(full: String, ps: List<Part>): List<Int> {
        var from = 0
        return ps.map { p ->
            val head = p.text.take(80)
            val at = full.indexOf(head, from)
            if (at >= 0) { from = at + 1; at } else -1
        }
    }

    /** One part's outcome inside [deep]. */
    private class PartOut(val result: Result?, val failed: Boolean = false, val reused: Boolean = false, val skipped: Boolean = false, val record: AnalysisMemory.PartRecord? = null)

    /**
     * Deep analysis. [book]: where part answers are saved and found again ([AnalysisMemory]); [model] the service and
     * model that answer, part of each answer's key, so another model reads again.
     */
    internal suspend fun deep(
        doc: ExportDoc, ask: AnalysisAsker, book: AnalysisMemory.Book? = null, model: String = "", itemKey: String = "", progress: (Float) -> Unit = {},
    ): Found {
        val ps = parts(doc)
        if (ps.isEmpty()) throw AiException("There is no text to analyse.")
        val labels = label(doc)
        val placed = placeHighlights(doc, ps)
        val full = fullText(doc)
        val starts = partStarts(full, ps)
        val sys = AnalysisPrompts.partSystem(doc.kind)
        val spent = Spent()
        progress(0.02f)
        val done = AtomicInteger()
        var firstError: Exception? = null
        val outs: List<PartOut> = coroutineScope {
            val gate = Semaphore(AT_ONCE)
            ps.map { p ->
                async {
                    gate.withPermit {
                        val mine = placed.filterValues { it == p.index }.keys.sorted()
                        val out = when {
                            // Only music, applause and time marks: nothing for AI to read.
                            ps.size > 1 && mine.isEmpty() && !hasSignal(p.text) -> PartOut(null, skipped = true)
                            else -> {
                                // The part's own text holds each highlight, so no words around it are sent again.
                                val hl = mine.joinToString("\n\n") { highlightLine(doc.highlights[it], labels.getValue(it), "") }
                                val user = AnalysisPrompts.partAsk(doc.shownTitle, doc.author, p.index + 1, ps.size, p.text, hl)
                                val key = AnalysisMemory.key(model, sys, user, PART_TOKENS)
                                val saved = book?.find(key)?.let { rec -> parse(rec.reply, p.text)?.let { rec.copy(result = it) } }
                                if (saved != null) PartOut(saved.result, reused = true, record = saved)
                                else try {
                                    val got = readPart(doc, ask, sys, p.index, ps.size, p.text, hl, ps.size > 1)
                                    spent.add(got.usage)
                                    val rec = AnalysisMemory.PartRecord(
                                        key = key, textHash = AnalysisMemory.hash(p.text), app = doc.app, itemKey = itemKey, title = doc.shownTitle,
                                        author = doc.author, kind = doc.kind, index = p.index, parts = ps.size, start = starts[p.index], from = p.from,
                                        words = p.words, highlights = mine.map { labels.getValue(it) }, model = got.model.ifBlank { model },
                                        at = System.currentTimeMillis(), digest = got.result.summary, text = p.text, result = got.result,
                                        reply = got.reply, usage = got.usage,
                                    )
                                    runCatching { book?.keep(rec) }
                                    PartOut(got.result, record = rec)
                                } catch (e: AiException) {
                                    if (firstError == null) firstError = e
                                    PartOut(null, failed = true)
                                }
                            }
                        }
                        progress(0.02f + 0.78f * done.incrementAndGet() / ps.size)
                        out
                    }
                }
            }.awaitAll()
        }
        val failed = outs.count { it.failed }
        // Every point numbered across the whole work and given its place there, so the join only cites ids.
        val points = number(ps.indices.mapNotNull { i -> outs[i].result?.let { i to it } }, starts, full)
        val ok = outs.mapNotNull { it.result }
        // More than half lost: the notes would mislead. Say why instead.
        if (ok.isEmpty() || failed * 2 > ps.size) throw firstError ?: AiException("AI could not read this text. Try again.")
        // One part with points is still joined: the join compiles them by topic and gives the shape, questions and tags.
        val joined = if (ok.size == 1 && points.isEmpty()) ok.first() else {
            val taken = ok.flatMap { it.takes.keys }.toSet()
            join(doc, ask, ok, doc.highlights.indices.filter { labels.getValue(it) !in taken }, labels, spent, big = true, points = points)
        }
        progress(0.9f)
        return Found(
            cover(doc, ask, joined, labels, spent, big = true), ps.size, failed, outs.count { it.reused }, outs.count { it.skipped }, spent.value,
            outs.mapNotNull { it.record },
        )
    }

    /**
     * Joins part results into one: summary, ideas, arguments, claims, questions and tags by AI (in rounds of
     * [JOIN_GROUP]); everything exact by [merge]. A failed join falls back to [merge]. Only what the parts found is
     * sent ([forJoin]), never their text again.
     */
    internal suspend fun join(
        doc: ExportDoc, ask: AnalysisAsker, rs: List<Result>, unplaced: List<Int>, labels: Map<Int, String>, spent: Spent? = null, big: Boolean = false,
        points: List<Point> = emptyList(),
    ): Result {
        val exact = merge(rs)
        var level = rs
        val sys = AnalysisPrompts.joinSystem(doc.kind)
        while (level.size > JOIN_GROUP) {
            level = level.chunked(JOIN_GROUP).map { g ->
                runCatching { ask(AnalysisAsk(sys, AnalysisPrompts.joinAsk(doc.shownTitle, doc.author, notes(g), ""), 8000, big, null, think = if (big) false else null)).also { spent?.add(it.usage) }.result }
                    .getOrElse { merge(g) }.copy(sections = g.flatMap { it.sections })
            }
        }
        val list = highlightListing(doc, labels, unplaced)
        val compiled = points.isNotEmpty()
        val (lines, dupes) = pointLines(points)
        val top = try {
            val s = if (compiled) AnalysisPrompts.joinSystem(doc.kind, points = true) else sys
            val u = AnalysisPrompts.joinAsk(doc.shownTitle, doc.author, notes(level, ideas = !compiled), list, lines)
            // No thinking: on a long work a thinking model spent its whole room (80,000 tokens) and sent nothing.
            try {
                ask(AnalysisAsk(s, u, 8000, true, null, think = false)).also { spent?.add(it.usage) }.result
            } catch (e: AiFiltered) {
                // The service's filter stopped the whole book, most often over politics. First the same notes as a
                // neutral record, which keeps every chapter (telling it to drop politics cut a 3-hour political
                // interview to 3 chapters); only if that is stopped too, without the touchy part.
                try {
                    ask(AnalysisAsk(s + "\n" + AnalysisPrompts.FILTERED_NEUTRAL, u, 8000, true, null, think = false)).also { spent?.add(it.usage) }.result
                } catch (e2: AiFiltered) {
                    ask(AnalysisAsk(s + "\n" + AnalysisPrompts.FILTERED_AGAIN, u, 8000, true, null, think = false)).also { spent?.add(it.usage) }.result
                }
            }
        } catch (e: AiException) { merge(level).copy(topics = emptyList(), shape = "") }
        val shape = if (compiled) top.shape.ifBlank { shapeFor(doc.kind) } else ""
        val shape2 = if (compiled) top.shape2.takeIf { it != shape }.orEmpty() else ""
        val extras = if (compiled) cleanExtras(top.extras, shape, shape2, points, dupes) else emptyList()
        val inExtras = extras.flatMap { e -> e.items.flatMap { it.refs } }.toSet()
        val topics = if (!compiled) emptyList() else capChapters(order(bookTopics(cleanTopics(top.topics, points, dupes, inExtras).ifEmpty { topicsFrom(points, dupes) }, doc.author), shape))
        return exact.copy(
            summary = top.summary.ifBlank { exact.summary },
            // The topics' gists are the work's ideas once there are topics (Ask and search read them as ideas).
            keyIdeas = top.keyIdeas.ifEmpty { topics.map { it.gist }.filter { it.isNotBlank() } }.ifEmpty { exact.keyIdeas }.take(if (compiled) 40 else 15),
            points = points,
            shape = shape,
            shape2 = shape2,
            extras = extras,
            topics = topics,
            arguments = top.arguments.ifEmpty { exact.arguments }.take(10),
            claims = top.claims.ifEmpty { exact.claims }.take(if (compiled) 15 else 12).let { cs ->
                if (!compiled) cs else { val ids = points.withIndex().associate { it.value.id to it.index }; cs.map { c -> c.copy(refs = expandRefs(c.refs, ids, dupes)) } }
            },
            takes = exact.takes + top.takes.filterKeys { it !in exact.takes },
            questions = top.questions.ifEmpty { exact.questions }.take(if (compiled) 12 else 6),
            tags = top.tags.ifEmpty { exact.tags },
        )
    }

    /**
     * The last pass: every highlight still without a take gets one. A failure here leaves the takes as they are. [big]:
     * on the Big-jobs service without thinking (Deep analysis, so it runs wholly on the service picked for big jobs).
     */
    internal suspend fun cover(doc: ExportDoc, ask: AnalysisAsker, r: Result, labels: Map<Int, String>, spent: Spent? = null, big: Boolean = false): Result {
        val missing = doc.highlights.indices.filter { labels.getValue(it) !in r.takes }
        if (missing.isEmpty()) return r
        val more = missing.chunked(40).mapNotNull { batch ->
            runCatching {
                ask(AnalysisAsk(AnalysisPrompts.coverSystem(doc.kind), AnalysisPrompts.coverAsk(doc.shownTitle, doc.author, r.summary, highlightListing(doc, labels, batch)), 6000, big, null, think = if (big) false else null))
                    .also { spent?.add(it.usage) }.result.takes
            }.getOrNull()
        }.fold(emptyMap<String, String>()) { a, b -> a + b }
        return r.copy(takes = r.takes + more.filterKeys { it !in r.takes })
    }

    private fun notes(rs: List<Result>, ideas: Boolean = true) = rs.mapIndexed { i, r -> "Part ${i + 1}: ${forJoin(r, ideas)}" }.joinToString("\n")

    // ------------------------------------------------------------------ points, compiled by topic

    /** At most this many point lines go to the join (about 25 tokens each); a bigger work keeps an even share per part. */
    const val POINT_LINES = 1200

    /**
     * Every part's points, numbered "p1", "p2" in reading order across the whole work, with their part, their place in
     * [full] ([Point.pos]: the part's start in [starts] plus the place in the part) and the word number there ([Point.w]).
     * [rs] pairs each part's index with its result; a part that failed is left out and its points with it.
     */
    internal fun number(rs: List<Pair<Int, Result>>, starts: List<Int>, full: String): List<Point> {
        var n = 0
        val ps = rs.flatMap { (i, r) ->
            val base = starts.getOrElse(i) { -1 }
            r.points.map { p -> p.copy(id = "p${++n}", part = i, pos = if (base >= 0 && p.start >= 0) base + p.start else -1) }
        }
        val ws = wordNumbers(full, ps.map { it.pos })
        return ps.mapIndexed { k, p -> if (ws[k] >= 0) p.copy(w = ws[k]) else p }
    }

    /** How many words come before each of [positions] in [full] (-1 for a position not known), in one pass. */
    internal fun wordNumbers(full: String, positions: List<Int>): List<Int> {
        val out = MutableList(positions.size) { -1 }
        var at = 0; var count = 0; var inWord = false
        positions.indices.filter { positions[it] >= 0 }.sortedBy { positions[it] }.forEach { i ->
            val target = positions[i].coerceAtMost(full.length)
            while (at < target) { val space = full[at].isWhitespace(); if (!space && !inWord) count++; inWord = !space; at++ }
            out[i] = count
        }
        return out
    }

    /**
     * The points as the join reads them, one line each: `p12 [topic] type: point | lesson`. A point said in the same
     * words as an earlier one is not sent again; [dupes] maps the earlier id to the ids it stands for, so a topic that
     * cites it links every place.
     */
    internal fun pointLines(points: List<Point>, cap: Int = POINT_LINES): Pair<String, Map<String, List<String>>> {
        val first = LinkedHashMap<String, Point>()
        val dupes = HashMap<String, MutableList<String>>()
        points.forEach { p ->
            val k = key(p.point)
            val was = first[k]
            if (was == null) first[k] = p else dupes.getOrPut(was.id) { ArrayList() } += p.id
        }
        var kept = first.values.toList()
        if (kept.size > cap) {
            val parts = kept.groupBy { it.part }
            val each = maxOf(1, cap / parts.size.coerceAtLeast(1))
            kept = parts.values.flatMap { it.take(each) }.take(cap)
        }
        val lines = kept.joinToString("\n") { p ->
            buildString {
                append(p.id).append(" [").append(p.topic.ifBlank { "general" }).append("] ").append(p.type).append(": ").append(p.point.replace(WS, " "))
                if (p.lesson.isNotBlank()) append(" | ").append(p.lesson.replace(WS, " "))
            }
        }
        return lines to dupes
    }

    /** [refs] with ids that do not exist dropped and each id's same-worded repeats ([dupes]) added, in reading order. */
    internal fun expandRefs(refs: List<String>, ids: Map<String, Int>, dupes: Map<String, List<String>>): List<String> =
        refs.filter { it in ids }.flatMap { listOf(it) + dupes[it].orEmpty() }.distinct().sortedBy { ids[it] ?: Int.MAX_VALUE }

    /** Most points kept in the last topic, "More points": points the join left out, so nothing found is lost. */
    private const val MORE_POINTS = 40

    /**
     * The join's topics made safe: refs only to points that exist (with their repeats), merged lines and examples with
     * nothing in them dropped. A point no topic cites goes under the topic with its own topic name, else into a last
     * "More points" topic (at most [MORE_POINTS]), so nothing a part found is lost.
     */
    internal fun cleanTopics(topics: List<Topic>, points: List<Point>, dupes: Map<String, List<String>>, alsoCited: Set<String> = emptySet()): List<Topic> {
        if (topics.isEmpty()) return emptyList()
        val ids = points.withIndex().associate { it.value.id to it.index }
        val out = topics.map { t ->
            t.copy(
                topic = t.topic.trim(),
                points = t.points.filter { it.text.isNotBlank() }.map { it.copy(refs = expandRefs(it.refs, ids, dupes)) },
                examples = t.examples.filter { it.example.isNotBlank() }.map { it.copy(refs = expandRefs(it.refs, ids, dupes)) },
                sections = t.sections.filter { it.text.isNotBlank() }.map { it.copy(refs = expandRefs(it.refs, ids, dupes)) },
            )
        }.filter { it.gist.isNotBlank() || it.points.isNotEmpty() || it.examples.isNotEmpty() || it.sections.isNotEmpty() }.toMutableList()
        val cited = (out.flatMap { t -> t.points.flatMap { it.refs } + t.examples.flatMap { it.refs } + t.sections.flatMap { it.refs } } + alsoCited).toHashSet()
        val dupeIds = dupes.values.flatten().toHashSet()
        val left = points.filter { it.id !in cited && it.id !in dupeIds }
        // A book of chapters is the edited version: what the chapters left out was left out on purpose, so it is not
        // tipped back in as a "More points" dump that retells the work.
        if (left.isEmpty() || out.any { it.isChapter }) return out
        val more = ArrayList<Said>()
        val moreEx = ArrayList<Example>()
        left.forEach { p ->
            val refs = expandRefs(listOf(p.id), ids, dupes)
            // A chapter is written as paragraphs: a point it did not use goes in the last topic, not as a stray bullet.
            val i = out.indexOfFirst { key(it.topic) == key(p.topic) && !it.isChapter }
            val story = p.type == "example" || p.type == "story"
            when {
                i >= 0 && story -> out[i] = out[i].copy(examples = out[i].examples + Example(p.point, p.lesson, refs))
                i >= 0 -> out[i] = out[i].copy(points = out[i].points + Said(p.point, refs))
                story -> if (moreEx.size + more.size < MORE_POINTS) moreEx += Example(p.point, p.lesson, refs)
                else -> if (moreEx.size + more.size < MORE_POINTS) more += Said(p.point, refs)
            }
        }
        if (more.isNotEmpty() || moreEx.isNotEmpty()) out += Topic("More points", "", more, moreEx)
        return out
    }

    /** [cleanTopics], then every gist and point written like a book ([bookVoice]): the claim, never "Gary says". */
    internal fun bookTopics(topics: List<Topic>, author: String = ""): List<Topic> {
        val all = topics.flatMap { t -> sentences(t.gist) + t.points.map { it.text } }
        val speakers = speakersIn(all) + author.split(',', '&').map { it.trim() }.filter { it.isNotEmpty() }
        return topics.map { t ->
            t.copy(
                gist = bookVoice(t.gist, speakers), points = t.points.map { it.copy(text = bookVoice(it.text, speakers)) },
                sections = t.sections.map { it.copy(text = bookVoice(it.text, speakers)) },
            )
        }
    }

    private const val SAYS_WORDS = "says|said|argues|claims|believes|thinks|states|admits|explains|notes|insists|maintains|adds|stresses|asserts|contends|points out|feels|warns|predicts|suggests"
    private val ATTRIBUTION = Regex(
        "^(?:According to ([A-Z][\\w'’.-]*(?:\\s+[A-Z][\\w'’.-]*){0,2}),\\s+(.+)|" +
            "([A-Z][\\w'’.-]*(?:\\s+[A-Z][\\w'’.-]*){0,2}|[Hh]e|[Ss]he|[Tt]hey|[Tt]he (?:speaker|host|guest|author|narrator|presenter))" +
            "\\s+(?:also\\s+|further\\s+|then\\s+)?($SAYS_WORDS)\\s+(that\\s+)?(.+))$",
        RegexOption.DOT_MATCHES_ALL,
    )
    private val NOT_A_CLAUSE = Regex("^(?:how|why|what|where|when|who|whether|to|his|her|their|him|them|about|it to|this to)\\b", RegexOption.IGNORE_CASE)
    private val PRONOUNS = setOf("he", "she", "they", "the speaker", "the host", "the guest", "the author", "the narrator", "the presenter")

    private fun sentences(text: String): List<String> = text.split(Regex("(?<=[.!?])\\s+")).filter { it.isNotBlank() }

    /** Names used as the subject of "says" three times or more: the speakers, not a study or a bank quoted once. */
    internal fun speakersIn(lines: List<String>): Set<String> {
        val n = HashMap<String, Int>()
        lines.forEach { l -> ATTRIBUTION.find(l.trim())?.let { m -> (m.groups[1] ?: m.groups[3])?.value?.let { who -> if (who.lowercase() !in PRONOUNS) n[who] = (n[who] ?: 0) + 1 } } }
        return n.filterValues { it >= 3 }.keys
    }

    /**
     * Writes [text] like a book on the subject: "Gary says the crash is near." becomes "The crash is near." Only a
     * speaker ([speakers]) or a pronoun is dropped, so "The Fed says rates will rise" keeps its source. "Warns" and
     * "predicts" go only before "that", and a sentence whose rest is not a clause ("explains how...") stays.
     */
    internal fun bookVoice(text: String, speakers: Collection<String>): String {
        if (text.isBlank()) return text
        val names = speakers.map { it.lowercase() }.toHashSet()
        return sentences(text.trim()).joinToString(" ") { s ->
            val m = ATTRIBUTION.find(s) ?: return@joinToString s
            val g = m.groups
            val who = (g[1] ?: g[3])?.value ?: return@joinToString s
            val key = who.lowercase()
            if (key !in PRONOUNS && key !in names && names.none { it.split(' ').first() == key }) return@joinToString s
            val rest = (g[2] ?: g[6])?.value ?: return@joinToString s
            val verb = g[4]?.value
            if (g[1] == null && (verb == "warns" || verb == "predicts" || verb == "suggests") && g[5] == null) return@joinToString s
            if (NOT_A_CLAUSE.containsMatchIn(rest)) return@joinToString s
            rest.replaceFirstChar { it.uppercase() }
        }
    }

    /**
     * Topics in the order a talk needs: the one the speaker comes back to most (most places cited) first. Other shapes
     * keep AI's order (steps, reasoning, time). "Views as stated" and "More points" always go last.
     */
    internal fun order(topics: List<Topic>, shape: String): List<Topic> {
        fun last(t: Topic) = key(t.topic).let { it == "more points" || it.startsWith("views as stated") }
        val (tail, head) = topics.partition { last(it) }
        // AI's own order stands: it weighs what matters most, which a count of points does not (a long list of
        // number meanings outweighed the crash a whole podcast was about).
        return head + tail.sortedBy { key(it.topic) == "more points" }
    }

    /**
     * The extra sections AI filled, kept only where the work's shapes have them ([ShapeSpec.before], [ShapeSpec.after]),
     * named as the catalog names them, one per name, with refs cleaned as in [cleanTopics]. Empty ones go.
     */
    internal fun cleanExtras(extras: List<Extra>, shape: String, shape2: String, points: List<Point>, dupes: Map<String, List<String>>): List<Extra> {
        val names = listOf(shape, shape2).filter { it.isNotBlank() }.flatMap { spec(it).before + spec(it).after }.associateBy { key(it) }
        val ids = points.withIndex().associate { it.value.id to it.index }
        return extras.mapNotNull { e -> names[key(e.section)]?.let { n -> n to e.items } }
            .groupBy({ it.first }, { it.second }).map { (n, lists) ->
                Extra(n, lists.flatten().filter { it.text.isNotBlank() }.map { it.copy(refs = expandRefs(it.refs, ids, dupes)) }.distinctBy { key(it.lead + " " + it.text) })
            }.filter { it.items.isNotEmpty() }
    }

    /** Topics without AI: the points grouped by the topic each part gave them, in reading order. When the join failed. */
    internal fun topicsFrom(points: List<Point>, dupes: Map<String, List<String>>): List<Topic> {
        val ids = points.withIndex().associate { it.value.id to it.index }
        val dupeIds = dupes.values.flatten().toHashSet()
        return points.filter { it.id !in dupeIds }.groupBy { key(it.topic).ifBlank { "other" } }.values.map { g ->
            val (stories, rest) = g.partition { it.type == "example" || it.type == "story" }
            Topic(
                g.first().topic.trim().ifBlank { "Other" }, "",
                rest.map { Said(it.point, expandRefs(listOf(it.id), ids, dupes)) },
                stories.map { Example(it.point, it.lesson, expandRefs(listOf(it.id), ids, dupes)) },
            )
        }
    }

    // ------------------------------------------------------------------ JSON helpers

    private val WS = Regex("\\s+")
    private val ELLIPSIS = Regex("\\s*(?:…|\\.\\.\\.)\\s*")
    private val TAG = Regex("\\[[^\\]\\n]{1,30}\\]")
    private val TIME_MARK = Regex("\\[(\\d{1,3}(?::\\d{2}){1,2})\\]")

    private fun JsonObject.str(k: String): String = (this[k] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()

    private fun JsonObject.strings(k: String): List<String> = (this[k] as? JsonArray).orEmpty().mapNotNull { e ->
        when (e) {
            is JsonPrimitive -> e.contentOrNull?.trim()
            is JsonObject -> (e["text"] as? JsonPrimitive)?.contentOrNull?.trim()
            else -> null
        }?.takeIf { it.isNotEmpty() }
    }

    private fun JsonObject.objects(k: String): List<JsonObject> = (this[k] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
}
