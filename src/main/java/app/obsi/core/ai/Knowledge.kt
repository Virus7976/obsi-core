package app.obsi.core.ai

import android.content.Context
import app.obsi.core.Brand
import app.obsi.core.data.Highlight
import app.obsi.core.export.ExportDoc
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import java.util.Calendar
import java.util.Locale

/**
 * What an app learned about one item (a book, article, video or lesson), kept once and read forever after: by the
 * app's Ask and search, by "What AI did", and on the computer by the Clips plugin. So a question about the item later
 * never needs AI to read it again.
 *
 * Two copies:
 * - the master, complete, in app storage: `files/knowledge/<id>.json`;
 * - a mirror in the vault, `Obsi/<App>/Knowledge/<slug>.json`, cut to [MIRROR_MAX] bytes ([mirror]): no full text,
 *   digests of at most [DIGEST_WORDS] words, at most [ENTITIES] entities, [QUOTES] quotes and [CLAIMS] claims. Clips
 *   reads it (obsi-clips `src/knowledge.ts`), so the field names here are that reader's: never rename one.
 *
 * Made from a deep or highlights analysis ([fromAnalysis], what [AnalysisMemory] kept for each part), from the
 * highlight context ([fromContext]), and every small AI job on the item adds a line to its runs ([noteRun]).
 * The mirror is written after you review an analysis ([publish]), through the vault's own write path (GitSync sees it).
 *
 * Schema v1, as in the design: `at.ch` counts chapters from 0, `itemKey` is "<app>:<id>", `source.kind` "movie" or
 * "episode" makes a film link, `source.note` and `entities[].note` are vault paths, `hl` keys are block ids "hl-…",
 * `updatedAt` is in ms. Everything but the store is pure Kotlin, tested on the computer.
 */
object Knowledge {
    const val VERSION = 1

    /** The vault copy is never bigger than this. Clips skips anything over 128 KB. */
    const val MIRROR_MAX = 48 * 1024
    const val DIGEST_WORDS = 80
    const val ENTITIES = 150
    const val QUOTES = 40
    const val CLAIMS = 60
    /** Runs kept in the master; the mirror keeps the newest [MIRROR_RUNS]. */
    const val RUNS = 300
    const val MIRROR_RUNS = 30

    /** Where in the item: chapter from 0 and character in a book, a second in a video, and the word number ObsiRead opens at. */
    @Serializable
    data class At(val ch: Int? = null, val off: Int? = null, val sec: Double? = null, val w: Int? = null)

    @Serializable
    data class Source(
        val kind: String = "",
        val title: String = "",
        val author: String = "",
        val isbn: String = "",
        val publisher: String = "",
        val year: String = "",
        val url: String = "",
        val videoId: String = "",
        val channel: String = "",
        val course: String = "",
        val lesson: String = "",
        /** The item's own note in the vault, a path with ".md". */
        val note: String = "",
        /** The app's own link to the item. */
        val link: String = "",
        val textHash: String = "",
        val words: Int = 0,
    )

    /** One AI job on the item: a deep analysis, its context, its tags. [usd] -1 when not known. */
    @Serializable
    data class Run(
        val id: String,
        val at: Long,
        val kind: String,
        val service: String = "",
        val model: String = "",
        @SerialName("in") val input: Int = 0,
        val out: Int = 0,
        val cached: Int = 0,
        val usd: Double = -1.0,
        val state: String = "written",
        val notes: List<String> = emptyList(),
    )

    @Serializable
    data class Part(val i: Int, val hash: String = "", val from: At = At(), val to: At = At(), val heads: List<String> = emptyList(), val digest: String = "")

    @Serializable
    data class Claim(val c: String, val ev: String = "", val sup: String = "", val part: Int = -1, val at: At = At())

    @Serializable
    data class Quote(val t: String, val why: String = "", val part: Int = -1, val at: At = At())

    @Serializable
    data class Entity(
        val n: String, val k: String = "concept", val al: List<String> = emptyList(), val about: String = "",
        val parts: List<Int> = emptyList(), val m: Int = 1, val note: String = "",
    )

    @Serializable
    data class Figure(val v: String, val m: String = "", val at: At = At())

    @Serializable
    data class Dated(val d: String, val e: String = "")

    @Serializable
    data class Def(val t: String, val m: String = "")

    @Serializable
    data class Section(val t: String, val at: At = At(), val sum: String = "")

    /**
     * One line of a [Topic]: a merged point ([t]), or an example ([ex]) with what it teaches ([l]), and every place it
     * is said ([at], reading order), so Ask can cite it and open the right place without analysing again.
     */
    @Serializable
    data class TopicPt(val t: String, val at: List<At> = emptyList(), val l: String = "", val ex: Boolean = false)

    /** Everything the item says on one topic: [gist] compiled from every place, then its lines. */
    @Serializable
    data class Topic(val t: String, val gist: String = "", val pts: List<TopicPt> = emptyList())

    /** What is known about one highlight: AI's take on it, the highlights it links to (block ids), who it names, its context. */
    @Serializable
    data class Take(val take: String = "", val links: List<String> = emptyList(), val ents: List<String> = emptyList(), val context: String = "", val title: String = "")

    /**
     * One item's record. [basis]: "deep" once a deep analysis made it (a later highlights analysis then only adds
     * takes); [mirror]: the vault path of its copy, kept once set (a later title change never makes a second copy,
     * and every analysis note's `knowledge:` link stays good). Both are kept in the master only.
     */
    @Serializable
    data class Record(
        val v: Int,
        val id: String,
        val app: String,
        val itemKey: String,
        val updatedAt: Long,
        val source: Source = Source(),
        val runs: List<Run> = emptyList(),
        val parts: List<Part> = emptyList(),
        val summary: String = "",
        val ideas: List<String> = emptyList(),
        val args: List<String> = emptyList(),
        val claims: List<Claim> = emptyList(),
        val quotes: List<Quote> = emptyList(),
        val entities: List<Entity> = emptyList(),
        val numbers: List<Figure> = emptyList(),
        val dates: List<Dated> = emptyList(),
        val defs: List<Def> = emptyList(),
        val sections: List<Section> = emptyList(),
        val hl: Map<String, Take> = emptyMap(),
        val questions: List<String> = emptyList(),
        val tags: List<String> = emptyList(),
        /** The work's shape ("talk", "how-to", see [Analysis.SHAPES]) and its [topics], from a deep analysis. */
        val shape: String = "",
        val topics: List<Topic> = emptyList(),
        val basis: String = "",
        val mirror: String = "",
    )

    /** Compact: empty fields are left out (the readers take a missing field as empty). */
    internal val json = Json { ignoreUnknownKeys = true; encodeDefaults = false; explicitNulls = false }

    fun encode(r: Record): String = json.encodeToString(Record.serializer(), r)
    fun decode(s: String): Record? = runCatching { json.decodeFromString(Record.serializer(), s) }.getOrNull()?.takeIf { it.v == VERSION && it.id.isNotBlank() }

    // ------------------------------------------------------------------ names

    fun sha1(s: String): String = MessageDigest.getInstance("SHA-1").digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    /** The app word of an item key ("read:abc" is "read"); this app's when the key has none. */
    fun appOf(itemKey: String): String = itemKey.substringBefore(':', "").ifBlank { AiLedger.appWord(Brand.app) }

    /** The id part of an item key: "read:abc" is "abc". */
    fun idOf(itemKey: String): String = if (':' in itemKey) itemKey.substringAfter(':') else itemKey

    /** "kr_" and 12 hex digits of SHA-1(app|itemKey): the same item always has the same record. */
    fun recordId(itemKey: String): String = "kr_" + sha1(appOf(itemKey) + "|" + itemKey).take(12)

    /** The item key an app gives its item [id]: "tube:abc". */
    fun keyOf(id: String): String = AiLedger.appWord(Brand.app) + ":" + id

    /** A highlight's block id in its note, as [HighlightContext.blockId] writes it. */
    fun blockOf(highlightId: String): String = "hl-" + highlightId.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }.take(16)

    /** A file name for the mirror: the title (letters, digits, spaces), and 6 characters of the id so two items never share one. */
    fun slug(title: String, itemKey: String): String {
        val t = title.replace(Regex("[^\\p{L}\\p{N} _-]+"), " ").replace(Regex("\\s+"), " ").trim().take(60).trim().ifBlank { "Item" }
        return t + " " + recordId(itemKey).removePrefix("kr_").take(6)
    }

    /** The mirror's vault path: "Obsi/ObsiRead/Knowledge/Dune 1a2b3c.json". */
    fun mirrorPath(appFolder: String, title: String, itemKey: String): String = appFolder.trim('/') + "/Knowledge/" + slug(title, itemKey) + ".json"

    // ------------------------------------------------------------------ building

    /**
     * What one build is made of. [result]: what an analysis found (null for a highlight-context update); [mode]:
     * "deep" or "highlights"; [parts]: every part's saved record (deep only); [labels]: "H3" to the highlight's id;
     * [highlights]: highlight id to its words, so a take can name who is in it; [context]: block id to the highlight
     * context's take; [entityNotes]: an entity's name (lower case) to its note's vault path; [run]: this job.
     */
    class Input(
        val itemKey: String,
        val source: Source,
        val now: Long,
        val result: Analysis.Result? = null,
        val mode: String = "",
        val parts: List<AnalysisMemory.PartRecord> = emptyList(),
        val labels: Map<String, String> = emptyMap(),
        val highlights: Map<String, String> = emptyMap(),
        val context: Map<String, Take> = emptyMap(),
        val entityNotes: Map<String, String> = emptyMap(),
        val run: Run? = null,
        val mirror: String = "",
    )

    /** The record for [input], on top of the [old] one: nothing known is lost, the newest wins. */
    fun build(input: Input, old: Record?): Record {
        val key = input.itemKey
        val r = input.result
        // A highlights analysis never takes the place of a deep one: it only adds its takes.
        val fresh = r != null && (input.mode == "deep" || old?.basis != "deep")
        val base = old ?: Record(VERSION, recordId(key), appOf(key), key, input.now)
        val found = if (fresh && r != null) fromResult(r, input) else null
        var hl = base.hl.toMutableMap()
        // Analysis takes ("H3" → the highlight's block id).
        r?.takes?.forEach { (label, take) ->
            val hid = input.labels[label] ?: return@forEach
            val b = blockOf(hid)
            hl[b] = (hl[b] ?: Take()).copy(take = take.trim())
        }
        // The highlight context: its links and words; its take only where analysis gave none.
        input.context.forEach { (b, c) ->
            val was = hl[b] ?: Take()
            hl[b] = was.copy(take = was.take.ifBlank { c.take }, links = c.links.ifEmpty { was.links }, context = c.context.ifBlank { was.context }, title = c.title.ifBlank { was.title })
        }
        val entities = found?.entities ?: base.entities
        // Who each highlight names: the entities whose name or alias is in its words or its take.
        hl = hl.mapValues { (b, t) ->
            val words = input.highlights.entries.firstOrNull { blockOf(it.key) == b }?.value.orEmpty()
            val ents = namedIn(entities, words + " " + t.take)
            if (ents.isEmpty()) t else t.copy(ents = (t.ents + ents).distinct().take(12))
        }.toMutableMap()
        val runs = (listOfNotNull(input.run) + base.runs.filter { it.id != input.run?.id }).sortedByDescending { it.at }.take(RUNS)
        val out = (found ?: base).copy(
            v = VERSION, id = base.id, app = base.app, itemKey = key, updatedAt = input.now,
            source = merge(base.source, input.source), runs = runs, hl = hl,
            basis = if (fresh && input.mode == "deep") "deep" else base.basis.ifBlank { if (fresh) input.mode else "" },
            // The vault copy keeps the name it was first given: an update named from another title (the highlight
            // context uses the app's own) used to move it, leaving a stale second file for Clips to find.
            mirror = base.mirror.ifBlank { input.mirror },
        )
        return out
    }

    /** [a] with every field [b] knows put in. */
    internal fun merge(a: Source, b: Source) = Source(
        kind = b.kind.ifBlank { a.kind }, title = b.title.ifBlank { a.title }, author = b.author.ifBlank { a.author },
        isbn = b.isbn.ifBlank { a.isbn }, publisher = b.publisher.ifBlank { a.publisher }, year = b.year.ifBlank { a.year },
        url = b.url.ifBlank { a.url }, videoId = b.videoId.ifBlank { a.videoId }, channel = b.channel.ifBlank { a.channel },
        course = b.course.ifBlank { a.course }, lesson = b.lesson.ifBlank { a.lesson }, note = b.note.ifBlank { a.note },
        link = b.link.ifBlank { a.link }, textHash = b.textHash.ifBlank { a.textHash }, words = if (b.words > 0) b.words else a.words,
    )

    /** Entity names (at most 12) named in [text] as whole words, by name or alias. */
    internal fun namedIn(entities: List<Entity>, text: String): List<String> {
        if (text.isBlank()) return emptyList()
        val t = " " + flat(text) + " "
        return entities.filter { e -> (listOf(e.n) + e.al).map { flat(it) }.any { it.length >= 3 && t.contains(" $it ") } }.map { it.n }.take(12)
    }

    internal fun flat(s: String) = s.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    /** Where things sit in the parts: what came before each one, for chapter, character and word numbers. */
    private class Layout(parts: List<AnalysisMemory.PartRecord>) {
        val ps = parts.groupBy { it.index }.map { (_, same) -> same.maxBy { it.at } }.sortedBy { it.index }
        val hasHeads = ps.any { p -> HEAD.containsMatchIn(p.text) }
        val headsBefore = IntArray(ps.size)
        val wordsBefore = IntArray(ps.size)
        init {
            var h = 0; var w = 0
            ps.forEachIndexed { n, p -> headsBefore[n] = h; wordsBefore[n] = w; h += HEAD.findAll(p.text).count(); w += Analysis.words(p.text) }
        }

        /** The place [off] characters into part number [n] (its place in [ps]). */
        fun at(n: Int, off: Int): At {
            val p = ps[n]
            val o = off.coerceIn(0, p.text.length)
            val before = p.text.substring(0, o)
            val ch = if (hasHeads) (headsBefore[n] + HEAD.findAll(before).count() - 1).coerceAtLeast(0) else null
            return At(
                ch = ch, off = if (p.start >= 0) p.start + o else null,
                sec = Analysis.timeBefore(p.text, o) ?: if (o == 0) p.from else null, w = wordsBefore[n] + Analysis.words(before),
            )
        }
    }

    private val HEAD = Regex("(?m)^## ")

    /** The analysis fields of a record, from what was found and where each part is. */
    private fun fromResult(r: Analysis.Result, input: Input): Record {
        val lay = Layout(input.parts)
        val ps = lay.ps
        fun key(s: String) = flat(s)
        // Which part said it: the part whose own result has it.
        fun partOfQuote(text: String): Pair<Int, Int>? {
            val k = key(text)
            ps.forEachIndexed { n, p -> p.result.quotes.firstOrNull { key(it.text) == k && it.start >= 0 }?.let { return n to it.start } }
            ps.forEachIndexed { n, p -> val i = p.text.indexOf(text); if (i >= 0) return n to i }
            return null
        }
        fun partOf(test: (Analysis.Result) -> Boolean): Int = ps.indexOfFirst { test(it.result) }
        val parts = ps.mapIndexed { n, p ->
            val heads = p.text.lines().filter { it.startsWith("## ") }.map { it.removePrefix("## ").trim() }.filter { it.isNotEmpty() }.take(3)
            val endSec = Regex("\\[(\\d{1,3}(?::\\d{2}){1,2})\\]").findAll(p.text).lastOrNull()?.let { Analysis.seconds(it.groupValues[1]) }
            val end = lay.at(n, p.text.length).copy(sec = endSec)
            Part(p.index, p.textHash.ifBlank { AnalysisMemory.hash(p.text) }.take(40), lay.at(n, 0), end, heads, p.digest.ifBlank { p.result.summary }.trim())
        }
        val quotes = r.quotes.map { q ->
            val hit = partOfQuote(q.text)
            if (hit != null) Quote(q.text, q.why, ps[hit.first].index, lay.at(hit.first, hit.second).let { if (q.at != null) it.copy(sec = q.at) else it })
            else Quote(q.text, q.why, -1, At(sec = q.at))
        }
        val claims = r.claims.map { c ->
            val n = partOf { pr -> pr.claims.any { key(it.claim) == key(c.claim) } }
            Claim(c.claim, c.evidence, c.support, if (n >= 0) ps[n].index else -1, if (n >= 0) parts[n].from else At())
        }
        val entities = r.entities.map { e ->
            val names = (listOf(e.name) + e.aliases).map { key(it) }.toSet()
            val inParts = ps.filter { p -> p.result.entities.any { pe -> (listOf(pe.name) + pe.aliases).any { key(it) in names } } }.map { it.index }
            Entity(e.name, e.kind, e.aliases, e.about, inParts, maxOf(e.mentions, inParts.size, 1), input.entityNotes[e.name.lowercase(Locale.ROOT)].orEmpty())
        }
        // A section heading that is a chapter heading gets that chapter.
        val allHeads = ps.flatMap { p -> p.text.lines().filter { it.startsWith("## ") }.map { key(it.removePrefix("## ")) } }
        val sections = r.sections.map { s ->
            val ch = allHeads.indexOf(key(s.title)).takeIf { it >= 0 && lay.hasHeads }
            Section(s.title, At(ch = ch, sec = s.at), s.summary)
        }
        // Every topic's lines with the places of the points they cite.
        val byId = r.points.associateBy { it.id }
        fun placeOf(p: Analysis.Point): At {
            val n = ps.indexOfFirst { it.index == p.part }
            if (n >= 0 && p.start >= 0) return lay.at(n, p.start).let { a -> if (p.at != null) a.copy(sec = p.at) else a }
            return At(off = p.pos.takeIf { it >= 0 }, sec = p.at, w = p.w.takeIf { it >= 0 })
        }
        fun places(refs: List<String>) = refs.mapNotNull { byId[it] }.map { placeOf(it) }.distinct()
        fun pt(x: Analysis.Said) = TopicPt(if (x.lead.isBlank()) x.text else "${x.lead.trimEnd('.')}: ${x.text}", places(x.refs))
        // The extra sections (Ingredients, Common mistakes) are kept as topics named for them.
        val topics = r.topics.map { t -> Topic(t.topic, t.gist, t.points.map { pt(it) } + t.examples.map { TopicPt(it.example, places(it.refs), it.lesson, ex = true) }) } +
            r.extras.map { e -> Topic(e.section, "", e.items.map { pt(it) }) }
        return Record(
            v = VERSION, id = recordId(input.itemKey), app = appOf(input.itemKey), itemKey = input.itemKey, updatedAt = input.now,
            shape = r.shape, topics = topics,
            // A claim the join cited gets the place it is first said.
            parts = parts, summary = r.summary, ideas = r.keyIdeas,
            args = r.arguments.map { a -> if (a.reasoning.isBlank()) a.point else "${a.point}: ${a.reasoning}" },
            claims = claims.mapIndexed { i, c -> r.claims[i].refs.firstNotNullOfOrNull { byId[it] }?.let { p -> c.copy(at = placeOf(p), part = p.part.takeIf { it >= 0 } ?: c.part) } ?: c },
            quotes = quotes, entities = entities,
            numbers = r.numbers.map { Figure(it.value, it.meaning, At(sec = it.at)) },
            dates = r.dates.map { Dated(it.date, it.event) }, defs = r.definitions.map { Def(it.term, it.meaning) },
            sections = sections, questions = r.questions, tags = r.tags,
        )
    }

    // ------------------------------------------------------------------ the vault copy

    /** [s] cut to [n] words, with "…" when cut. */
    internal fun words(s: String, n: Int): String {
        val ws = s.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        return if (ws.size <= n) ws.joinToString(" ") else ws.take(n).joinToString(" ") + "…"
    }

    private fun chars(s: String, n: Int) = if (s.length <= n) s else s.take(n).trimEnd() + "…"

    /** The record cut for the vault at [level] (0 is the most kept). Never more than the caps. */
    internal fun trimmed(r: Record, level: Int): Record {
        val f = listOf(1.0, 0.75, 0.5, 0.35, 0.25, 0.15, 0.08)[level.coerceIn(0, 6)]
        fun n(cap: Int) = (cap * f).toInt().coerceAtLeast(if (cap >= 10) 3 else 1)
        val digest = n(DIGEST_WORDS).coerceAtLeast(12)
        return r.copy(
            runs = r.runs.take(if (level >= 2) 10 else MIRROR_RUNS).map { if (level >= 3) it.copy(notes = emptyList()) else it },
            parts = r.parts.take(400).map { it.copy(digest = words(it.digest, digest), heads = it.heads.take(if (level >= 3) 1 else 3).map { h -> chars(h, 80) }) },
            summary = chars(r.summary, if (level >= 4) 500 else 900),
            ideas = r.ideas.take(n(20)).map { chars(it, 300) },
            args = emptyList(),
            claims = r.claims.take(n(CLAIMS)).map { it.copy(c = chars(it.c, 400), ev = if (level >= 1) "" else chars(it.ev, 300)) },
            quotes = r.quotes.take(n(QUOTES)).map { it.copy(t = chars(it.t, 600), why = chars(it.why, 200)) },
            entities = r.entities.take(n(ENTITIES)).map { it.copy(about = chars(it.about, (400 * f).toInt().coerceAtLeast(80)), al = it.al.take(8), parts = it.parts.take(40)) },
            numbers = r.numbers.take(n(60)).map { it.copy(v = chars(it.v, 80), m = chars(it.m, 200)) },
            dates = r.dates.take(n(60)).map { it.copy(d = chars(it.d, 60), e = chars(it.e, 200)) },
            defs = r.defs.take(n(60)).map { it.copy(m = chars(it.m, 300)) },
            sections = r.sections.take(n(200)).map { it.copy(sum = words(it.sum, digest)) },
            hl = r.hl.entries.take(400).associate { (k, t) ->
                k to t.copy(take = chars(t.take, (400 * f).toInt().coerceAtLeast(120)), context = if (level >= 1) "" else chars(t.context, 300), title = chars(t.title, 80), links = t.links.take(3))
            },
            questions = r.questions.take(10).map { chars(it, 300) },
            tags = r.tags.take(30).map { chars(it, 60) },
            topics = r.topics.take(n(40)).map { t ->
                t.copy(t = chars(t.t, 80), gist = chars(t.gist, if (level >= 3) 300 else 700), pts = t.pts.take(n(16)).map { p ->
                    p.copy(t = chars(p.t, if (level >= 2) 200 else 360), l = chars(p.l, 240), at = p.at.take(if (level >= 2) 2 else 4))
                })
            },
            source = r.source.let { s ->
                s.copy(title = chars(s.title, 300), author = chars(s.author, 200), url = chars(s.url, 600), link = chars(s.link, 600), note = chars(s.note, 400))
            },
            basis = "", mirror = "",
        )
    }

    /** The vault copy of [r] as text: cut a little more each time until it is at most [max] bytes. */
    fun mirror(r: Record, max: Int = MIRROR_MAX): String {
        for (level in 0..6) {
            val s = encode(trimmed(r, level))
            if (s.toByteArray(Charsets.UTF_8).size <= max) return s
        }
        // Still too big (thousands of highlights): only what search needs most, halved until it fits. Never over [max],
        // or Clips would skip the file.
        var last = trimmed(r, 6).copy(parts = emptyList(), runs = emptyList())
        var keep = 100
        while (true) {
            val cut = last.copy(hl = last.hl.entries.take(keep).associate { it.key to it.value })
            val s = encode(cut)
            if (s.toByteArray(Charsets.UTF_8).size <= max) return s
            if (keep == 0 && cut.entities.isEmpty() && cut.sections.isEmpty() && cut.claims.isEmpty() && cut.quotes.isEmpty() && cut.topics.isEmpty()) {
                return encode(cut.copy(summary = chars(cut.summary, 200), ideas = emptyList(), numbers = emptyList(), dates = emptyList(), defs = emptyList(), questions = emptyList(), tags = emptyList()))
            }
            if (keep > 0) keep /= 2
            else last = last.copy(
                entities = last.entities.take(last.entities.size / 2), sections = last.sections.take(last.sections.size / 2), claims = last.claims.take(last.claims.size / 2),
                quotes = last.quotes.take(last.quotes.size / 2), topics = last.topics.take(last.topics.size / 2),
            )
        }
    }

    // ------------------------------------------------------------------ where it comes from

    /** An item's source, from the document its app made for export (see each app's ExportDoc properties). */
    fun sourceOf(doc: ExportDoc, itemKey: String, note: String = "", fullText: String = ""): Source {
        val p = doc.properties
        val app = appOf(itemKey)
        val year = when {
            p["year"].orEmpty().isNotBlank() -> p["year"].orEmpty()
            doc.date > 0 -> Calendar.getInstance().apply { timeInMillis = doc.date }.get(Calendar.YEAR).toString()
            else -> Regex("\\b(1[5-9]|20)\\d{2}\\b").find(p["published"].orEmpty())?.value.orEmpty()
        }
        return Source(
            // A film or an episode is "movie" or "episode", so Clips links it as a film.
            kind = when (doc.kind) { "film", "movie" -> "movie"; "show", "episode" -> "episode"; else -> doc.kind }.ifBlank { if (app == "tube") "video" else if (app == "learn") "lesson" else "article" },
            title = doc.shownTitle, author = doc.author, isbn = p["isbn"].orEmpty(), publisher = p["publisher"].orEmpty(), year = year,
            url = doc.url, videoId = p["video"].orEmpty().ifBlank { if (app == "tube" && doc.kind == "video") idOf(itemKey) else "" },
            channel = p["channel"].orEmpty().ifBlank { if (app == "tube") doc.author else "" },
            course = p["course"].orEmpty(), lesson = p["lesson"].orEmpty().ifBlank { if (app == "learn") doc.shownTitle else "" },
            note = note.replace('\\', '/').let { if (it.isNotBlank() && !it.endsWith(".md")) "$it.md" else it },
            link = doc.link, textHash = if (fullText.isNotBlank()) sha1(fullText) else "", words = if (fullText.isNotBlank()) Analysis.words(fullText) else 0,
        )
    }

    /** What the highlight context made, as takes by block id. */
    fun takesOf(highlights: List<Highlight>, made: Map<String, HighlightContext.Made>): Map<String, Take> {
        val blocks = highlights.associate { it.id to blockOf(it.id) }
        return made.mapNotNull { (id, m) ->
            val b = blocks[id] ?: blockOf(id)
            val (words, _) = HighlightContext.splitPoints(m.about)
            if (words.isBlank()) null
            else b to Take(take = words, links = m.links.map { blocks[it.id] ?: blockOf(it.id) }, context = m.about, title = m.headline)
        }.toMap()
    }

    // ------------------------------------------------------------------ the store (app storage)

    private val lock = Any()

    private fun dir(c: Context) = File(c.filesDir, "knowledge")
    private fun file(c: Context, id: String) = File(dir(c), "$id.json")

    /** The vault path the copy of [itemKey] has, or "" when it has none yet: an analysis links its notes to it. */
    fun mirrorOf(context: Context, itemKey: String): String = read(context, itemKey)?.mirror.orEmpty()

    /** The master record of [itemKey], or null. */
    fun read(context: Context, itemKey: String): Record? = runCatching { decode(file(context, recordId(itemKey)).readText(Charsets.UTF_8)) }.getOrNull()

    /** Every record kept in this app, newest first. */
    fun all(context: Context): List<Record> =
        dir(context).listFiles { f -> f.name.endsWith(".json") }.orEmpty().mapNotNull { runCatching { decode(it.readText(Charsets.UTF_8)) }.getOrNull() }
            .sortedByDescending { it.updatedAt }

    /** Saves [r] whole or not at all. */
    fun save(context: Context, r: Record) {
        val d = dir(context).also { it.mkdirs() }
        val f = file(context, r.id)
        val tmp = File(d, f.name + ".tmp-" + System.nanoTime())
        tmp.writeText(encode(r), Charsets.UTF_8)
        if (!tmp.renameTo(f)) { f.delete(); if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true); tmp.delete() } }
        _changed.value = System.currentTimeMillis()
    }

    private val _changed = MutableStateFlow(0L)

    /** Changes when any record is saved, so search and Ask read them again. */
    val changed: StateFlow<Long> = _changed.asStateFlow()

    /** Builds and saves: [input] on top of what is kept. */
    fun update(context: Context, input: Input): Record = synchronized(lock) {
        build(input, read(context, input.itemKey)).also { save(context, it) }
    }

    /**
     * After an analysis (in [AnalysisFlow.plan]): the record is made from everything it found and every part's saved
     * record. Only the master: the vault copy is written once you review ([publish]).
     */
    fun fromAnalysis(
        context: Context, doc: ExportDoc, itemKey: String, mode: Analysis.Mode, found: Analysis.Found, run: AnalysisJournal.Run,
        plan: AnalysisPlan.Plan, itemNotePath: String, mirror: String,
    ): Record {
        val full = if (mode == Analysis.Mode.Deep) Analysis.fullText(doc) else ""
        val labels = Analysis.label(doc).mapNotNull { (i, lab) -> doc.highlights[i].id.takeIf { it.isNotBlank() }?.let { lab to it } }.toMap()
        val entityNotes = plan.items.filter { it.role in Analysis.KINDS }.associate { it.title.lowercase(Locale.ROOT) to it.path }
        val service = run.model.substringBefore(' ')
        val model = run.model.substringAfter(' ', "")
        val (usd, _) = AiLedger.costOf(service, model, run.usage)
        val r = Run(
            id = run.id, at = run.at, kind = mode.id, service = service, model = model, input = run.usage.input, out = run.usage.output,
            cached = run.usage.cached, usd = usd, state = run.state,
            notes = listOfNotNull(if (found.parts > 1) "${found.parts} parts" else null, if (found.reused > 0) "${found.reused} reused" else null, if (found.missed > 0) "${found.missed} missed" else null),
        )
        return update(
            context,
            Input(
                itemKey = itemKey, source = sourceOf(doc, itemKey, itemNotePath, full), now = System.currentTimeMillis(), result = found.result,
                mode = mode.id, parts = found.records, labels = labels, highlights = doc.highlights.associate { it.id to it.text }, entityNotes = entityNotes,
                run = r, mirror = mirror,
            ),
        )
    }

    /** After the highlight context of an item is made: its takes and links join the record, and the vault copy is brought up to date. */
    suspend fun fromContext(context: Context, item: HighlightContext.Item, made: Map<String, HighlightContext.Made>) {
        val key = keyOf(item.id)
        val vault = SafVault.of(context)
        val src = Source(kind = when (item.kind) { "film" -> "movie"; "show" -> "episode"; else -> item.kind }, title = item.title, author = item.author)
        val r = update(
            context,
            Input(
                itemKey = key, source = src, now = System.currentTimeMillis(), context = takesOf(item.highlights, made),
                highlights = item.highlights.associate { it.id to it.text },
                mirror = vault?.let { mirrorPath(it.appFolder, item.title, key) }.orEmpty(),
            ),
        )
        if (vault != null) publish(context, r, vault)
    }

    /** A small AI job on an item adds to its runs (one line per job), when the item has a record. */
    fun noteRun(context: Context, meter: AiMeter, e: AiLedger.Entry) {
        if (meter.kind == "deep" || meter.kind == "highlights") return // Their own line comes from the analysis.
        synchronized(lock) {
            val old = read(context, meter.itemKey) ?: return
            val was = old.runs.firstOrNull { it.id == meter.id }
            val run = Run(
                id = meter.id, at = was?.at ?: e.at, kind = meter.kind, service = e.service, model = e.model,
                input = (was?.input ?: 0) + e.input, out = (was?.out ?: 0) + e.output, cached = (was?.cached ?: 0) + e.cached,
                usd = if (e.usd < 0) was?.usd ?: -1.0 else (was?.usd?.coerceAtLeast(0.0) ?: 0.0) + e.usd,
            )
            save(context, old.copy(runs = (listOf(run) + old.runs.filter { it.id != meter.id }).take(RUNS), updatedAt = System.currentTimeMillis()))
        }
    }

    /** Marks the run [runId] of [itemKey] written or undone, as the journal says. */
    fun runState(context: Context, itemKey: String, runId: String, state: String) = synchronized(lock) {
        val old = read(context, itemKey) ?: return@synchronized null
        old.copy(runs = old.runs.map { if (it.id == runId) it.copy(state = state) else it }, updatedAt = System.currentTimeMillis()).also { save(context, it) }
    }

    /**
     * Writes the vault copy of [r] at [Record.mirror] (named from its title the first time): made when it is not
     * there, written over when it changed, left when it is the same. Returns its path, or null when it failed.
     */
    suspend fun publish(context: Context, r: Record, vault: AnalysisVault): String? {
        val path = r.mirror.ifBlank { mirrorPath(vault.appFolder, r.source.title, r.itemKey) }
        val text = mirror(r)
        val there = vault.read(path)
        if (there != text) {
            val ok = if (there == null) vault.create(path, text) else vault.replace(path, text)
            if (!ok) return null
        }
        if (r.mirror != path) synchronized(lock) { read(context, r.itemKey)?.let { if (it.mirror.isBlank()) save(context, it.copy(mirror = path)) } }
        return path
    }

    /** Writes the vault copy of [itemKey]'s record, when there is one and a vault. */
    suspend fun publish(context: Context, itemKey: String) {
        val r = read(context, itemKey) ?: return
        val v = SafVault.of(context) ?: return
        runCatching { publish(context, r, v) }
    }
}
