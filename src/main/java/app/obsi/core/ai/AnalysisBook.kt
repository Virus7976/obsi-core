package app.obsi.core.ai

import app.obsi.core.export.ExportDoc
import app.obsi.core.export.ExportEpub
import app.obsi.core.export.ExportNames
import kotlinx.serialization.Serializable
import java.io.File
import java.io.OutputStream
import java.util.zip.ZipFile

/**
 * An analysis as a book for ObsiRead Books: a title page, then chapters in the analysis note's order (Summary; one
 * chapter per topic, with its gist, labelled points and examples; the extra sections; Claims and support, Numbers and
 * dates, Names, Questions). Every point keeps its links back: a time opens the app there, a text place opens the
 * reader there. Sections with nothing are left out.
 *
 * [from] runs when the plan is made, so the book is kept with the analysis ([AnalysisPlan.Plan.book]) and can be
 * made again at any time with no AI. [toDoc] and [write] make the EPUB; re-adding the same item's analysis gives a
 * book with the same identifier ([identifier]), so a reader replaces the earlier one.
 */
object AnalysisBook {
    /** The names chapter lists at most this many: a long talk names eighty, and a list that long is skipped. */
    const val MAX_NAMES = 20
    @Serializable
    data class Link(val label: String, val url: String)

    /** One piece of a chapter: [kind] "h" (a heading), "p" (a paragraph) or "li" (a list line, with its [links]). */
    @Serializable
    data class Bit(val kind: String, val text: String, val links: List<Link> = emptyList())

    @Serializable
    data class Chapter(val title: String, val bits: List<Bit> = emptyList())

    /** What the book needs, kept with the analysis. [cover] is a picture file on the phone, or "". */
    @Serializable
    data class Book(
        val itemKey: String = "", val title: String = "", val author: String = "", val site: String = "", val url: String = "",
        val date: Long = 0L, val kind: String = "", val app: String = "", val cover: String = "", val chapters: List<Chapter> = emptyList(),
    ) {
        val isEmpty: Boolean get() = chapters.isEmpty()
    }

    /** The book's title in a library: "<work> (analysis)". */
    fun titleOf(work: String): String = "${work.trim().ifBlank { "Untitled" }} (analysis)"

    /** The book's identifier: the same for every analysis of one item, so a new one replaces the old in a reader. */
    fun identifier(itemKey: String): String = ExportEpub.uuid("obsi-analysis|$itemKey")

    /** The book of an analysis of [doc]. Pure: no files, no AI. */
    fun from(doc: ExportDoc, r: Analysis.Result, itemKey: String, compiled: AnalysisPlan.Compiled = AnalysisPlan.compile(doc, r)): Book {
        val placesOf = AnalysisPlan.placer(doc, r)
        // The app's own link first (a tap opens the app at that time or place), else the web page at that second.
        fun links(places: List<AnalysisPlan.Place>): List<Link> =
            places.mapNotNull { p -> p.open.ifBlank { p.url }.takeIf { it.isNotBlank() }?.let { Link(p.label.ifBlank { "Open" }, it) } }
        // A place with no link is quoted, to find it by; more places than are shown are counted.
        fun tail(places: List<AnalysisPlan.Place>, more: Int) = places.filter { it.open.isBlank() && it.url.isBlank() && it.quote.isNotBlank() }
            .joinToString("") { " \u201c${it.quote.trim()}\u201d" } + if (more > 0) " (+$more more)" else ""
        fun at(t: Double?): List<Link> {
            t ?: return emptyList()
            val url = doc.openAt?.invoke(t)?.ifBlank { null } ?: doc.timeLink?.invoke(t)?.ifBlank { null } ?: return emptyList()
            return listOf(Link(ExportNames.clock(t), url))
        }
        fun line(l: AnalysisPlan.Line): Bit {
            val lead = l.lead.trim().takeIf { it.isNotEmpty() }?.let { sentence(it) + " " }.orEmpty()
            val text = if (l.example && l.lesson.isNotBlank()) "${l.text.trim().trimEnd('.', ':')}: used to show ${sentence(AnalysisPlan.lessonOf(l.lesson))}" else sentence(l.text)
            return Bit("li", lead + text + tail(l.places, l.more), links(l.places))
        }

        val specs = listOfNotNull(Analysis.spec(r.shape), r.shape2.takeIf { it.isNotBlank() }?.let { Analysis.spec(it) })
        val spec = specs.first()
        val chapters = ArrayList<Chapter>()

        val summary = buildList {
            if (r.summary.isNotBlank()) add(Bit("p", r.summary.trim()))
            if (r.sponsors.isNotEmpty()) add(Bit("li", "Sponsor segments (skip): " + r.sponsors.joinToString(", ") { it.name.trim() }, r.sponsors.flatMap { at(it.at) }))
        }
        if (summary.isNotEmpty()) chapters += Chapter("Summary", summary)

        val book = compiled.sections.any { sec -> sec.topics.any { it.chapter } }
        if (book) {
            // Laid out like a book, to read or hear: each chapter's opening, its numbered sections as paragraphs with
            // their places on a line of their own, then the three short lists.
            val all = compiled.sections.filter { !it.extra }.flatMap { it.topics }
            val wheres = ArrayList<Bit>()
            val watches = ArrayList<String>()
            if (all.size > 1) chapters += Chapter("What this covers", all.mapIndexed { i, t -> Bit("li", "${i + 1}. ${t.topic.replace(Regex("\\s+"), " ").trim()}") })
            var n = 0
            compiled.sections.forEach { sec ->
                if (sec.extra) {
                    val bits = sec.topics.flatMap { it.lines }.map { line(it) }
                    if (bits.isNotEmpty()) chapters += Chapter(sec.title, bits)
                    return@forEach
                }
                sec.topics.forEach { t ->
                    n++
                    val bits = ArrayList<Bit>()
                    if (t.gist.isNotBlank()) bits += Bit("p", t.gist.trim())
                    // The places go to the last chapter, one line per chapter, so nothing is read out between the paragraphs.
                    if (t.chapter) links(AnalysisPlan.firstPlaces(t)).takeIf { it.isNotEmpty() }?.let { wheres += Bit("li", t.topic.replace(Regex("\\s+"), " ").trim(), it) }
                    if (!t.chapter) t.lines.forEach { bits += line(it) }
                    else t.lines.forEachIndexed { j, l ->
                        val num = "$n.${j + 1}"
                        if (l.lead.isNotBlank()) bits += Bit("h", "$num ${l.lead.trim().trimEnd('.')}")
                        l.text.split(Regex("\n\\s*\n")).map { it.trim() }.filter { it.isNotEmpty() }.forEach { bits += Bit("p", sentence(it)) }
                        if (l.quote.isNotBlank()) bits += Bit("p", "\u201c" + l.quote.trim().trim('"', '\u201c', '\u201d') + "\u201d")
                        l.items.forEach { bits += Bit("li", sentence(it)) }
                        // A table read as lines: each row's cells named by their column.
                        l.table?.let { tb -> tb.rows.forEach { r -> bits += Bit("li", tb.columns.zip(r).filter { it.second.isNotBlank() }.joinToString("; ") { (c, v) -> "$c: $v" }) } }
                    }
                    if (t.todo.isNotEmpty()) {
                        bits += Bit("h", "Things to do")
                        t.todo.forEach { bits += Bit("li", sentence(it)) }
                    }
                    watches += t.watch
                    chapters += Chapter("$n. ${t.topic.replace(Regex("\\s+"), " ").trim()}", bits)
                }
            }
            val w = watches.map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }.take(AnalysisPlan.MAX_WATCH)
            if (w.isNotEmpty()) chapters += Chapter("Things to watch out for", w.map { Bit("li", sentence(it)) })
            if (wheres.isNotEmpty()) chapters += Chapter("Where it is said", wheres)
        } else if (compiled.sections.isNotEmpty()) {
            compiled.sections.forEach { sec ->
                if (sec.extra) {
                    val bits = sec.topics.flatMap { it.lines }.map { line(it) }
                    if (bits.isNotEmpty()) chapters += Chapter(sec.title, bits)
                    return@forEach
                }
                sec.topics.forEachIndexed { i, t ->
                    val bits = ArrayList<Bit>()
                    if (t.gist.isNotBlank()) bits += Bit("p", t.gist.trim())
                    val (examples, said) = t.lines.partition { it.example }
                    said.forEach { bits += line(it) }
                    if (examples.isNotEmpty()) { bits += Bit("h", "Examples"); examples.forEach { bits += line(it) } }
                    chapters += Chapter("${i + 1}. ${t.topic.replace(Regex("\\s+"), " ").trim()}", bits)
                }
            }
        } else if (r.keyIdeas.isNotEmpty()) chapters += Chapter("Key ideas", r.keyIdeas.map { Bit("li", sentence(it)) })

        if (r.claims.isNotEmpty() && (specs.any { it.claims } || compiled.sections.isEmpty())) {
            chapters += Chapter("Claims and support", r.claims.map { c ->
                val (shown, more) = placesOf(c.refs)
                val support = when (c.support) { "strong" -> "Strong"; "moderate" -> "Moderate"; "weak" -> "Weak"; "none" -> "None"; else -> "" }
                val text = sentence(c.claim) + (if (c.evidence.isNotBlank()) " Evidence: ${sentence(c.evidence)}" else "") +
                    (if (c.counterpoints.isNotBlank()) " Missing: ${sentence(c.counterpoints)}" else "") + (if (support.isNotEmpty()) " Support: $support." else "")
                Bit("li", text + tail(shown, more), links(shown))
            })
        }
        if (r.numbers.isNotEmpty() || r.dates.isNotEmpty()) {
            chapters += Chapter("Numbers and dates",
                r.numbers.map { f -> Bit("li", f.value.trim() + if (f.meaning.isNotBlank()) ": ${sentence(f.meaning)}" else "", at(f.at)) } +
                    r.dates.map { d -> Bit("li", d.date.trim() + if (d.event.isNotBlank()) ": ${sentence(d.event)}" else "") })
        }
        // The people and things that matter, not every name said once: the most quoted first few, in their own order.
        val named = r.entities.filter { it.name.isNotBlank() }.let { all ->
            if (all.size <= MAX_NAMES) all else { val keep = all.sortedByDescending { it.quotes.size }.take(MAX_NAMES).toSet(); all.filter { it in keep } }
        }
        if (named.isNotEmpty()) {
            chapters += Chapter(spec.names, named.map { e ->
                val times = e.quotes.mapNotNull { it.at }.distinct().sorted()
                val shown = times.take(AnalysisPlan.MAX_PLACES).flatMap { at(it) }
                val more = if (times.size > AnalysisPlan.MAX_PLACES && shown.isNotEmpty()) " (+${times.size - AnalysisPlan.MAX_PLACES} more)" else ""
                Bit("li", e.name.trim() + (if (e.about.isNotBlank()) ": ${sentence(e.about)}" else "") + more, shown)
            })
        }
        if (r.definitions.isNotEmpty()) chapters += Chapter(spec.terms, r.definitions.map { d -> Bit("li", d.term.trim() + if (d.meaning.isNotBlank()) ": ${d.meaning.trim()}" else "") })
        if (r.quotes.isNotEmpty()) chapters += Chapter("Quotes", r.quotes.map { q -> Bit("li", "\u201c${q.text.trim()}\u201d" + if (q.why.isNotBlank()) " ${sentence(q.why)}" else "", at(q.at)) })
        if (r.questions.isNotEmpty()) chapters += Chapter(spec.ask, r.questions.map { Bit("li", it.trim()) })

        return Book(
            itemKey = itemKey, title = doc.shownTitle, author = doc.author, site = doc.site, url = doc.url, date = doc.date,
            kind = doc.kind, app = doc.app, chapters = chapters,
        )
    }

    /** The book as a doc for [ExportEpub]: one chapter per [Chapter], every link kept. */
    fun toDoc(b: Book, cover: ExportDoc.Picture? = null): ExportDoc {
        val blocks = ArrayList<ExportDoc.Block>()
        b.chapters.forEach { ch ->
            blocks += ExportDoc.Block.Heading(ch.title, 1)
            ch.bits.forEach { bit ->
                blocks += when (bit.kind) {
                    "h" -> ExportDoc.Block.Heading(bit.text, 2)
                    "li" -> ExportDoc.Block.Bullet(bit.text, links = bit.links.filter { it.url.isNotBlank() }.map { it.label to it.url })
                    else -> ExportDoc.Block.Para(bit.text)
                }
            }
        }
        // The e-book splits at a heading level used twice or more; a book of one chapter is still one chapter.
        return ExportDoc(
            titleOf(b.title), author = b.author, url = b.url, site = if (b.site.isBlank()) "Analysis" else "Analysis \u00b7 ${b.site}",
            date = b.date, kind = "book", app = b.app, cover = cover, blocks = blocks, tags = listOf("analysis"),
            properties = mapOf(ExportEpub.ID_SEED to "obsi-analysis|${b.itemKey}", ExportEpub.ANALYSIS to b.itemKey),
        )
    }

    /** Writes the book as an EPUB. */
    fun write(b: Book, out: OutputStream, cover: ExportDoc.Picture? = null) = ExportEpub.write(toDoc(b, cover), out)

    /** The file name the book is sent as. */
    fun fileName(b: Book): String = ExportNames.fileName(titleOf(b.title), "epub")

    /** The item key an analysis book was made for, read from its OPF (`obsi:analysis`); null for any other book. */
    fun keyIn(file: File): String? = runCatching {
        ZipFile(file).use { z ->
            val opf = z.entries().asSequence().firstOrNull { it.name.endsWith(".opf", true) } ?: return@use null
            val text = z.getInputStream(opf).use { it.readBytes().toString(Charsets.UTF_8) }
            Regex("<meta\\s+name=\"obsi:analysis\"\\s+content=\"([^\"]*)\"").find(text)?.groupValues?.get(1)
                ?.replace("&quot;", "\"")?.replace("&lt;", "<")?.replace("&gt;", ">")?.replace("&amp;", "&")?.ifBlank { null }
        }
    }.getOrNull()

    private fun sentence(s: String): String = s.trim().let { if (it.isEmpty() || it.last() in ".!?\u2026\u201d\"") it else "$it." }
}
