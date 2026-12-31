package app.obsi.core.ai

import app.obsi.core.data.HighlightColors
import app.obsi.core.export.ExportDoc
import app.obsi.core.export.ExportNames
import kotlinx.serialization.Serializable
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * What an analysis will write, before anything is written: the [Plan] you review.
 *
 * One analysis makes a small web of notes, all `[[linked]]` together:
 * - the analysis note, `Obsi/<App>/Analysis/<Title>/<Title> (analysis).md`: summary, key ideas, arguments, claims and
 *   how well each is backed, numbers, dates, definitions, quotes, everyone and everything named, your highlights
 *   with what each means, questions, and the timeline;
 * - a map (Map of Content), `<Title> (map).md` beside it, that links everything from one place;
 * - a note per person, place, work, organisation and concept, in `Obsi/<App>/People`, `Places`, `Works`,
 *   `Organisations` and `Concepts`, shared by every analysis, so the next one links to the same note. Each is made from
 *   your vault's template for that kind when it has one (Templates or Templater folder), else from a plain default.
 * - a note that already exists (matched by its name or an alias) is never written over: a dated
 *   "Mentioned in [[X (analysis)]]" section is added at its end, and only when ticked. Notes outside the app's own
 *   folder start unticked: they are yours.
 *
 * Every note the app makes has the `ai-made` tag and `made-by: AI`. Pure Kotlin, tested on the computer.
 */
object AnalysisPlan {
    /** One note to make ([CREATE]) or a section to add to a note that exists ([APPEND]). [role]: "analysis", "map" or a kind. */
    @Serializable
    data class Item(
        val id: String,
        val action: String,
        val role: String,
        /** The vault path, with `.md`. */
        val path: String,
        val title: String,
        /** One line for the review: who or what it is. */
        val preview: String,
        /** The whole note ([CREATE]) or the section added ([APPEND]). */
        val text: String,
        /** Ticked in the review. */
        val on: Boolean = true,
        /** A note of yours, outside the app's own folder. */
        val yours: Boolean = false,
    )

    /** A kind with notes to make but no template in the vault: the review asks once whether to save [text] as one at [path]. */
    @Serializable
    data class TemplateAsk(val kind: String, val path: String, val text: String)

    @Serializable
    data class Plan(
        val title: String,
        /** The folder of the analysis and its map. */
        val folder: String,
        val analysisPath: String,
        val mapPath: String,
        val items: List<Item>,
        val asks: List<TemplateAsk> = emptyList(),
        /** What it found, by topic, with links to every place: shown in the app's review ([compile]). */
        val found: Compiled = Compiled(),
        /** The analysis as a book for ObsiRead Books ([AnalysisBook]); empty for plans made before books. */
        val book: AnalysisBook.Book = AnalysisBook.Book(),
    ) {
        fun chosen(): List<Item> = items.filter { it.on }
        fun creates(): Int = items.count { it.on && it.action == CREATE }
        fun appends(): Int = items.count { it.on && it.action == APPEND }
    }

    const val CREATE = "create"
    const val APPEND = "append"

    // ------------------------------------------------------------------ what it found, by topic, with its places

    /**
     * One place a point is said: [label] ("12:04", "40%"), [url] the link the vault note uses (a video's own page at
     * that second, or the app's link), [open] the app's own link, for a tap in the app. A text with no link has only
     * [quote]: the words where it is said, to find it by.
     */
    @Serializable
    data class Place(val label: String = "", val url: String = "", val open: String = "", val quote: String = "")

    /** One line under a topic: a merged point, or an example with its [lesson]; at most [MAX_PLACES] [places], then [more]. */
    @Serializable
    data class Line(
        val text: String, val lesson: String = "", val example: Boolean = false, val places: List<Place> = emptyList(), val more: Int = 0, val lead: String = "",
        val quote: String = "", val items: List<String> = emptyList(), val table: Analysis.Table? = null,
    )

    /**
     * One topic as shown. A [chapter] has its sections in [lines] (heading in [Line.lead], paragraph in [Line.text]) and
     * the three short lists after them.
     */
    @Serializable
    data class TopicView(
        val topic: String, val gist: String = "", val lines: List<Line> = emptyList(), val chapter: Boolean = false,
        val remember: List<String> = emptyList(), val watch: List<String> = emptyList(), val todo: List<String> = emptyList(),
    )

    /**
     * One section of the topic layout: a shape's topics, numbered ([extra] false), or an extra section (Ingredients,
     * Common mistakes) whose one unnamed topic holds its lines.
     */
    @Serializable
    data class SectionView(val title: String, val topics: List<TopicView> = emptyList(), val extra: Boolean = false)

    /**
     * The topics of a deep analysis as the note and the app show them: [title] and [topics] are the main shape's
     * ("Claims by topic", "Steps"); [sections] every section in the order written, extras and a second shape included.
     */
    @Serializable
    data class Compiled(val title: String = "", val shape: String = "", val topics: List<TopicView> = emptyList(), val sections: List<SectionView> = emptyList())

    /** Links shown per line; more places are counted ("+3"). */
    const val MAX_PLACES = 4

    /** The topics of [r] with every ref made a place in [doc]. Empty when the analysis made no topics. */
    fun compile(doc: ExportDoc, r: Analysis.Result): Compiled {
        if (r.topics.isEmpty()) return Compiled()
        val placesOf = placer(doc, r)
        fun line(text: String, lesson: String, example: Boolean, refs: List<String>, lead: String = ""): Line {
            val (shown, more) = placesOf(refs)
            return Line(text.trim(), lesson.trim(), example, shown, more, lead.trim())
        }
        fun view(t: Analysis.Topic) = if (t.isChapter)
            TopicView(t.topic, t.gist.trim(), t.sections.map { line(it.text, "", false, it.refs, it.lead).copy(quote = it.quote.trim(), items = it.items, table = it.table) }, true, t.remember, t.watch, t.todo)
        else TopicView(t.topic, t.gist.trim(), t.points.map { line(it.text, "", false, it.refs, it.lead) } + t.examples.map { line(it.example, it.lesson, true, it.refs) })
        val second = r.shape2.takeIf { it.isNotBlank() && it != r.shape }
        val main = r.topics.filter { second == null || it.shape != second }.map { view(it) }
        val more = if (second == null) emptyList() else r.topics.filter { it.shape == second }.map { view(it) }
        val specs = listOfNotNull(Analysis.spec(r.shape), second?.let { Analysis.spec(it) })
        fun extras(names: List<String>) = names.mapNotNull { n ->
            r.extras.firstOrNull { it.section.equals(n, true) }?.let { e -> SectionView(n, listOf(TopicView("", "", e.items.map { line(it.text, "", false, it.refs, it.lead) })), extra = true) }
        }
        val sections = extras(specs.flatMap { it.before }) +
            listOfNotNull(SectionView(Analysis.shapeTitle(r.shape), main).takeIf { main.isNotEmpty() }, second?.let { SectionView(Analysis.shapeTitle(it), more) }?.takeIf { more.isNotEmpty() }) +
            extras(specs.flatMap { it.after })
        return Compiled(Analysis.shapeTitle(r.shape), r.shape, main, sections)
    }

    /** Point ids to the places shown (at most [MAX_PLACES], one per time or place) and how many more there are. */
    internal fun placer(doc: ExportDoc, r: Analysis.Result): (List<String>) -> Pair<List<Place>, Int> {
        val byId = r.points.associateBy { it.id }
        val total by lazy { Analysis.words(Analysis.fullText(doc)) }
        fun place(p: Analysis.Point): Place? {
            val at = p.at
            return when {
                at != null -> {
                    val url = doc.timeLink?.invoke(at).orEmpty()
                    Place(ExportNames.clock(at), url, doc.openAt?.invoke(at).orEmpty().ifBlank { url })
                }
                p.w >= 0 && doc.openAt != null -> {
                    val link = doc.openAt.invoke(p.w.toDouble())
                    Place(if (total > 0) "${(p.w * 100L / total).coerceIn(0L, 100L)}%" else "Open", link, link)
                }
                p.anchor.isNotBlank() -> Place(quote = p.anchor)
                else -> null
            }
        }
        return { refs ->
            val all = refs.mapNotNull { byId[it] }.mapNotNull { place(it) }.distinctBy { it.label + "|" + it.quote }
            all.take(MAX_PLACES) to (all.size - MAX_PLACES).coerceAtLeast(0)
        }
    }

    /** One bullet: a short **bold label.**, the line, and its places. */
    private fun StringBuilder.bullet(l: Line, md: (String) -> String) {
        append("- ")
        if (l.lead.isNotBlank()) append("**").append(ExportDoc.mdInline(sentence(l.lead))).append("** ")
        append(md(l.text)).append(placesMd(l)).append('\n')
    }

    /** [s] ending in a full stop (or the mark it has). */
    // Side sections stay short: the topics hold the substance, these are for looking things up.
    internal const val MAX_NUMBERS = 30
    internal const val MAX_DATES = 20
    internal const val MAX_NAMES = 40
    internal const val MAX_TERMS = 20
    internal const val MAX_QUOTES = 12

    private fun sentence(s: String): String = s.trim().let { if (it.isEmpty() || it.last() in ".!?\u2026") it else "$it." }

    /** Places as Markdown after a line: " [12:04](...) [31:40](...) +2 more", or "" when there are none. */
    internal fun placesMd(places: List<Place>, more: Int): String {
        val each = places.map { p ->
            when {
                p.url.isNotBlank() -> "[${p.label}](${ExportDoc.mdUrl(p.url)})"
                p.label.isNotBlank() -> "**${p.label}**"
                else -> "\u201c" + ExportDoc.mdInline(p.quote) + "\u201d"
            }
        } + if (more > 0) listOf("+$more more") else emptyList()
        return if (each.isEmpty()) "" else " " + each.joinToString(" ")
    }

    internal fun placesMd(l: Line): String = placesMd(l.places, l.more)

    /** A note in the vault: its path (with `.md`) and its aliases, when they were read. */
    data class VaultNote(val path: String, val aliases: List<String> = emptyList()) {
        val name: String get() = path.replace('\\', '/').substringAfterLast('/').removeSuffix(".md")
    }

    /** Folder per kind, under the app's folder. */
    fun folderOf(kind: String): String = when (kind) {
        "person" -> "People"
        "place" -> "Places"
        "work" -> "Works"
        "organisation" -> "Organisations"
        else -> "Concepts"
    }

    /** The heading per kind in the notes. */
    fun headOf(kind: String): String = when (kind) {
        "person" -> "People"
        "place" -> "Places"
        "work" -> "Works"
        "organisation" -> "Organisations"
        else -> "Concepts"
    }

    /** Template names looked for per kind (case does not matter; "template" and marks around are ignored). */
    val TEMPLATE_NAMES = mapOf(
        "person" to listOf("person", "people", "contact", "character"),
        "place" to listOf("place", "places", "location", "city"),
        "work" to listOf("work", "book", "source", "media", "reference"),
        "organisation" to listOf("organisation", "organization", "company", "org"),
        "concept" to listOf("concept", "idea", "term", "topic"),
    )

    /** The vault's template for each kind, from template paths to their text. */
    fun findTemplates(templates: Map<String, String>): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        TEMPLATE_NAMES.forEach { (kind, names) ->
            val hit = templates.entries.firstOrNull { (path, _) ->
                val base = path.replace('\\', '/').substringAfterLast('/').removeSuffix(".md").lowercase(Locale.ROOT)
                    .replace("template", " ").replace(Regex("[^a-z]+"), " ").trim()
                base in names
            }
            if (hit != null) out[kind] = hit.value
        }
        return out
    }

    /** The plain template used for a kind with no template in the vault, and offered to be saved as one. Never tagged ai-made. */
    fun defaultTemplate(kind: String): String = buildString {
        append("---\naliases: []\ntags:\n  - ").append(kind).append("\n---\n# {{title}}\n")
        when (kind) {
            "person" -> append("\n## Who\n\n## Notes\n")
            "place" -> append("\n## Where\n\n## Notes\n")
            "work" -> append("\nAuthor:\nYear:\n\n## Notes\n")
            "organisation" -> append("\n## What it does\n\n## Notes\n")
            else -> append("\n## Meaning\n\n## Notes\n")
        }
    }

    /** What goes into a new note's frontmatter, on top of its template's: tags and aliases are added to, the rest set when missing. */
    class Front(val tags: List<String>, val aliases: List<String> = emptyList(), val props: List<Pair<String, String>> = emptyList())

    /**
     * A note made from [template]: `{{title}}`, `{{date}}`, `{{time}}`, `{{date:YYYY-MM-DD}}` and the common Templater
     * calls (`tp.file.title`, `tp.date.now(...)`, `tp.file.creation_date(...)`) filled in, any other Templater code
     * taken out, [front] merged into the frontmatter, and [body] added after the template's own body.
     */
    fun fillTemplate(template: String, title: String, date: Long, front: Front, body: String): String {
        var t = template.replace("\r\n", "\n")
        t = t.replace(Regex("\\{\\{\\s*title\\s*\\}\\}"), title)
            .replace(Regex("\\{\\{\\s*(date|time)\\s*:\\s*([^\\}]+?)\\s*\\}\\}")) { m -> format(date, m.groupValues[2]) }
            .replace(Regex("\\{\\{\\s*date\\s*\\}\\}"), format(date, "YYYY-MM-DD"))
            .replace(Regex("\\{\\{\\s*time\\s*\\}\\}"), format(date, "HH:mm"))
            .replace(Regex("<%[-_]?\\s*tp\\.file\\.title\\s*[-_]?%>"), title)
            .replace(Regex("<%[-_]?\\s*tp\\.(?:date\\.now|file\\.creation_date|file\\.last_modified_date)\\(\\s*(?:[\"']([^\"']*)[\"'])?[^)]*\\)\\s*[-_]?%>")) { m ->
                format(date, m.groupValues[1].ifBlank { "YYYY-MM-DD" })
            }
            .replace(Regex("<%[\\s\\S]*?%>"), "")
        val (fm, rest) = splitFront(t)
        val merged = mergeFront(fm, front)
        val own = rest.trim()
        return buildString {
            append("---\n").append(merged).append("---\n")
            if (own.isNotEmpty()) append(own).append("\n\n")
            append(body.trim()).append('\n')
        }
    }

    /** A note's frontmatter (without the `---` lines, ending in a line break, or "") and the rest. */
    fun splitFront(text: String): Pair<String, String> {
        val t = text.replace("\r\n", "\n")
        if (!t.startsWith("---\n")) return "" to t
        val end = Regex("\n---[ \t]*(\n|$)").find(t, 3) ?: return "" to t
        val fm = t.substring(4, end.range.first + 1)
        return fm to t.substring(end.range.last + 1)
    }

    /** The values of a list key in frontmatter: `[a, b]`, `a, b`, or `- a` lines. */
    fun listValues(fm: String, key: String): List<String> {
        val lines = fm.lines()
        val i = lines.indexOfFirst { it.substringBefore(':').trim() == key && it.contains(':') && !it.startsWith(" ") }
        if (i < 0) return emptyList()
        val inline = lines[i].substringAfter(':').trim()
        val raw = if (inline.isNotEmpty()) inline.trim('[', ']').split(',')
        else lines.drop(i + 1).takeWhile { it.startsWith(" ") || it.startsWith("-") || it.isBlank() }.filter { it.trim().startsWith("-") }.map { it.trim().removePrefix("-") }
        return raw.map { it.trim().trim('"', '\'').trim() }.filter { it.isNotEmpty() }
    }

    /** [fm] with [front] merged in: tags and aliases joined (as lists), each other key set only when missing or empty. */
    fun mergeFront(fm: String, front: Front): String {
        // Keys as blocks: a key line and the lines under it.
        val blocks = ArrayList<Pair<String, MutableList<String>>>()
        fm.lines().forEach { line ->
            if (line.isBlank()) return@forEach
            val isKey = !line.startsWith(" ") && !line.startsWith("-") && line.contains(':') && !line.trimStart().startsWith("#")
            if (isKey) blocks += line.substringBefore(':').trim() to mutableListOf(line)
            else if (blocks.isNotEmpty()) blocks.last().second += line
        }
        fun listBlock(key: String, values: List<String>): MutableList<String> =
            if (values.isEmpty()) mutableListOf("$key: []") else (listOf("$key:") + values.map { "  - " + ExportDoc.yamlString(it) }).toMutableList()
        val tags = ExportDoc.cleanTags(listValues(fm, "tags") + front.tags)
        val aliases = (listValues(fm, "aliases") + front.aliases).distinctBy { it.lowercase(Locale.ROOT) }
        fun put(key: String, block: MutableList<String>) {
            val i = blocks.indexOfFirst { it.first == key }
            if (i >= 0) blocks[i] = key to block else blocks += key to block
        }
        put("aliases", listBlock("aliases", aliases))
        put("tags", listBlock("tags", tags))
        front.props.forEach { (k, v) ->
            val have = blocks.firstOrNull { it.first == k }
            val empty = have == null || (have.second.size == 1 && have.second[0].substringAfter(':').trim().let { it.isEmpty() || it == "\"\"" || it == "[]" })
            if (empty) put(k, mutableListOf("$k: " + ExportDoc.yamlString(v)))
        }
        return blocks.joinToString("") { b -> b.second.joinToString("\n").trimEnd() + "\n" }
    }

    /** A date in a moment.js pattern as Obsidian uses ("YYYY-MM-DD", "dddd, MMMM Do"). */
    internal fun format(date: Long, moment: String): String {
        val java = moment.trim()
            .replace("YYYY", "yyyy").replace("YY", "yy")
            .replace("dddd", "EEEE").replace("ddd", "EEE")
            .replace("DD", "dd").replace("Do", "d").replace(Regex("(?<![dD])D(?![dD])"), "d")
            .replace("A", "a")
        return runCatching { SimpleDateFormat(java, Locale.US).apply { timeZone = TimeZone.getDefault() }.format(Date(date)) }
            .getOrDefault(ExportDoc.day(date))
    }

    // ------------------------------------------------------------------ links into the vault

    /**
     * Makes `[[links]]`: to the note of that name or alias when the vault has one (case does not matter; its exact
     * name is used), else a plain `[[Name]]`. [targets] maps a lowercase name or alias to the note's name.
     */
    class Linker(private val targets: Map<String, String>) {
        /** The note's name for [name], or null when there is no such note. */
        fun existing(name: String): String? = targets[Analysis.cleanName(name).lowercase(Locale.ROOT)] ?: targets[name.trim().lowercase(Locale.ROOT)]

        /** `[[Name]]`, or `[[Note name|Name as written]]` when they differ. */
        fun link(name: String, shown: String = name): String {
            val target = existing(name) ?: Analysis.cleanName(name).ifBlank { return ExportDoc.mdInline(shown) }
            val show = shown.trim().replace("|", "-").replace("]]", "] ]").replace("[[", "[ [")
            return if (show == target) "[[$target]]" else "[[$target|$show]]"
        }

        /** Every name and alias this linker knows, for [linkify]. */
        fun names(): Collection<String> = targets.keys
    }

    /**
     * [text] as Markdown with the first mention of each of [names] made a link (longest first, whole words, any case).
     * [used] holds names already linked in the note; names linked here are added, so each is linked once per note.
     */
    fun linkify(text: String, names: List<String>, linker: Linker, used: MutableSet<String>): String {
        if (text.isBlank()) return ""
        val hits = ArrayList<Triple<Int, Int, String>>()
        names.filter { it.length >= 3 && it.lowercase(Locale.ROOT) !in used }.sortedByDescending { it.length }.forEach { n ->
            val m = Regex("(?<![\\p{L}\\p{N}])${Regex.escape(n)}(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE).findAll(text)
                .firstOrNull { r -> hits.none { r.range.first < it.second && it.first < r.range.last + 1 } } ?: return@forEach
            hits += Triple(m.range.first, m.range.last + 1, n)
            used += n.lowercase(Locale.ROOT)
            linker.existing(n)?.let { used += it.lowercase(Locale.ROOT) }
        }
        if (hits.isEmpty()) return ExportDoc.mdInline(text)
        val sb = StringBuilder()
        var at = 0
        hits.sortedBy { it.first }.forEach { (a, b, n) ->
            sb.append(ExportDoc.mdInline(text.substring(at, a))).append(linker.link(n, text.substring(a, b)))
            at = b
        }
        sb.append(ExportDoc.mdInline(text.substring(at)))
        return sb.toString()
    }

    // ------------------------------------------------------------------ building the plan

    /** Everything a plan is built from. [notes]: every note in the vault. [templates]: template path to text. */
    class Input(
        val doc: ExportDoc,
        val result: Analysis.Result,
        val mode: Analysis.Mode,
        val model: String,
        val date: Long,
        /** The app's own vault folder, like "Obsi/ObsiTube". */
        val appFolder: String,
        val notes: List<VaultNote> = emptyList(),
        val templates: Map<String, String> = emptyMap(),
        /** Where templates go (Templates or Templater folder). Null: "Templates". */
        val templateFolder: String? = null,
        /** Kinds already asked about (yes or no): not asked again. */
        val answered: Set<String> = emptySet(),
        /** The item's own note name, whose highlights carry `^hl-<id>` block ids. Null: none. */
        val itemNote: String? = null,
        val parts: Int = 1,
        val missed: Int = 0,
        /** At most this many entity notes are planned (most mentioned first). */
        val maxEntities: Int = 150,
        /** The vault path of the item's knowledge file (see [Knowledge]), for the analysis note's frontmatter. Null: none. */
        val knowledge: String? = null,
        /** The app's key for the item, so its analysis book keeps one identifier ([AnalysisBook.identifier]). */
        val itemKey: String = "",
    )

    fun build(input: Input): Plan {
        val doc = input.doc
        val r = input.result
        val app = input.appFolder.trim('/')
        val title = Analysis.cleanName(doc.shownTitle).let { if (it.length > 80) it.take(80).substringBeforeLast(' ').ifBlank { it.take(80) } else it }.ifBlank { "Untitled" }
        val byName = HashMap<String, String>() // lowercase name or alias to path
        input.notes.forEach { n ->
            byName.putIfAbsent(n.name.lowercase(Locale.ROOT), n.path)
            n.aliases.forEach { a -> byName.putIfAbsent(Analysis.cleanName(a).lowercase(Locale.ROOT), n.path) }
        }
        val taken = input.notes.map { it.name.lowercase(Locale.ROOT) }.toHashSet()

        // The analysis and its map: names free in the whole vault, so their links never point at another note.
        var n = 1
        fun named(kind: String) = if (n == 1) "$title ($kind)" else "$title ($kind $n)"
        while (named("analysis").lowercase(Locale.ROOT) in taken || named("map").lowercase(Locale.ROOT) in taken) n++
        val analysisName = named("analysis")
        val mapName = named("map")
        val folder = "$app/Analysis/$title"

        // Entities: an existing note (by name or alias) gets a section; else a new note in the kind's folder.
        class Ent(val e: Analysis.Entity, val path: String, val exists: Boolean) { val name: String get() = path.substringAfterLast('/').removeSuffix(".md") }
        val ents = ArrayList<Ent>()
        val planned = HashSet<String>()
        r.entities.take(input.maxEntities).forEach { e ->
            val hit = (listOf(e.name) + e.aliases).firstNotNullOfOrNull { byName[Analysis.cleanName(it).lowercase(Locale.ROOT)] }
            val path = hit ?: "$app/${folderOf(e.kind)}/${ExportNames.fileName(e.name, "")}.md"
            if (!planned.add(path.lowercase(Locale.ROOT))) return@forEach
            ents += Ent(e, path, hit != null)
        }

        // Links: the vault's names, the new notes, and every entity name and alias to its note.
        val targets = HashMap<String, String>()
        input.notes.forEach { nn -> targets.putIfAbsent(nn.name.lowercase(Locale.ROOT), nn.name); nn.aliases.forEach { a -> targets.putIfAbsent(a.lowercase(Locale.ROOT), nn.name) } }
        ents.forEach { x -> (listOf(x.e.name) + x.e.aliases).forEach { a -> targets[a.lowercase(Locale.ROOT)] = x.name } }
        val linker = Linker(targets)
        // Only entity names (and their aliases) are linked inside sentences: vault-wide names would link everyday words.
        val linkNames = ents.flatMap { listOf(it.e.name) + it.e.aliases }.filter { linkable(it) }.distinctBy { it.lowercase(Locale.ROOT) }

        val itemLink = input.itemNote?.let { "[[${Analysis.cleanName(it)}]]" }
        val compiled = compile(doc, r)
        val items = ArrayList<Item>()
        items += Item(
            "analysis", CREATE, "analysis", "$folder/$analysisName.md", analysisName,
            preview = r.summary.take(160).ifBlank { "${r.keyIdeas.size} key ideas, ${r.claims.size} claims, ${ents.size} people, places and ideas" },
            text = analysisNote(input, analysisName, mapName, ents.map { it.e to it.name }, linker, linkNames, compiled),
        )
        items += Item(
            "map", CREATE, "map", "$folder/$mapName.md", mapName,
            preview = "One page that links the analysis, the item and all ${ents.size} notes",
            text = mapNote(input, analysisName, mapName, ents.map { it.e to it.name }, linker),
        )
        val top = ents.take(8)
        ents.forEach { x ->
            val others = top.filter { it !== x }.take(6).map { it.e to it.name }
            val section = mention(input, x.e, analysisName, itemLink, others, linker)
            if (x.exists) {
                val yours = !x.path.startsWith("$app/")
                items += Item("e:" + x.path, APPEND, x.e.kind, x.path, x.name, x.e.about.ifBlank { "Mentioned here" }, "\n\n" + section.trim() + "\n", on = !yours, yours = yours)
            } else {
                val template = input.templates[x.e.kind] ?: defaultTemplate(x.e.kind)
                val front = Front(
                    tags = listOf("ai-made", x.e.kind),
                    aliases = x.e.aliases.filter { !it.equals(x.name, true) },
                    props = listOf("type" to x.e.kind, "made-by" to "AI", "created" to ExportDoc.day(input.date)),
                )
                items += Item("e:" + x.path, CREATE, x.e.kind, x.path, x.name, x.e.about.ifBlank { x.e.kind.replaceFirstChar { it.uppercase() } }, fillTemplate(template, x.name, input.date, front, section))
            }
        }

        val tf = (input.templateFolder?.trim('/')?.ifBlank { null } ?: "Templates")
        val asks = ents.filter { !it.exists }.map { it.e.kind }.distinct()
            .filter { it !in input.templates && it !in input.answered }
            .map { kind -> TemplateAsk(kind, "$tf/${kind.replaceFirstChar { it.uppercase() }}.md", defaultTemplate(kind)) }
        val book = runCatching { AnalysisBook.from(doc, r, input.itemKey, compiled) }.getOrDefault(AnalysisBook.Book())
        return Plan(title, folder, "$folder/$analysisName.md", "$folder/$mapName.md", items, asks, compiled, book)
    }

    // ------------------------------------------------------------------ the notes

    private fun timeMd(doc: ExportDoc, t: Double, link: String = ""): String {
        val c = ExportNames.clock(t)
        val href = link.ifBlank { doc.timeLink?.invoke(t).orEmpty() }
        return if (href.isNotBlank()) "[$c](${ExportDoc.mdUrl(href)})" else "**$c**"
    }

    private fun StringBuilder.yaml(key: String, value: String) { append(key).append(": ").append(ExportDoc.yamlString(value)).append('\n') }

    private fun StringBuilder.tags(list: List<String>) { append("tags:\n"); ExportDoc.cleanTags(list).forEach { append("  - ").append(it).append('\n') } }

    private fun StringBuilder.common(input: Input, type: String, mapName: String?, analysisName: String?) {
        val doc = input.doc
        yaml("type", type)
        if (doc.kind.isNotBlank()) yaml("about", doc.kind)
        input.itemNote?.let { yaml("item", "[[${Analysis.cleanName(it)}]]") }
        analysisName?.let { yaml("analysis", "[[$it]]") }
        mapName?.let { yaml("map", "[[$it]]") }
        if (doc.author.isNotBlank()) yaml("author", doc.author)
        if (doc.url.isNotBlank()) yaml("source", doc.url)
        if (doc.link.isNotBlank()) yaml("obsi", doc.link)
        if (doc.app.isNotBlank()) yaml("app", doc.app)
        // What the item is, so a search in the vault finds the analysis by it.
        doc.properties["isbn"]?.takeIf { it.isNotBlank() }?.let { yaml("isbn", it) }
        doc.properties["video"]?.takeIf { it.isNotBlank() }?.let { yaml("video", it) }
        doc.properties["channel"]?.takeIf { it.isNotBlank() }?.let { yaml("channel", it) }
        input.knowledge?.takeIf { it.isNotBlank() }?.let { yaml("knowledge", it) }
        yaml("analysed", ExportDoc.day(input.date))
        yaml("mode", input.mode.id)
        if (input.model.isNotBlank()) yaml("model", input.model)
        yaml("made-by", "AI")
    }

    /** Where the item is, for a byline: the item note link, else its title, with the author. */
    private fun from(input: Input, linker: Linker? = null): String = buildList {
        val doc = input.doc
        add(input.itemNote?.let { "[[${Analysis.cleanName(it)}]]" } ?: "*${ExportDoc.mdInline(doc.shownTitle)}*")
        if (doc.author.isNotBlank()) add(if (linker != null && linker.existing(doc.author) != null) linker.link(doc.author) else ExportDoc.mdInline(doc.author))
        if (doc.url.isNotBlank()) add("[Source](${ExportDoc.mdUrl(doc.url)})")
        if (doc.link.isNotBlank()) add("[Open in ${ExportDoc.mdInline(doc.app.ifBlank { "the app" })}](${ExportDoc.mdUrl(doc.link)})")
    }.joinToString(" · ")

    /** The analysis note. [ents] pairs each entity with its note's name. */
    internal fun analysisNote(
        input: Input, analysisName: String, mapName: String, ents: List<Pair<Analysis.Entity, String>>, linker: Linker, linkNames: List<String>,
        compiled: Compiled = compile(input.doc, input.result),
    ): String = buildString {
        val doc = input.doc
        val r = input.result
        val used = HashSet<String>()
        fun md(s: String) = linkify(s, linkNames, linker, used)

        append("---\n")
        yaml("title", analysisName)
        common(input, "analysis", mapName, null)
        if (doc.highlights.isNotEmpty()) append("highlights: ").append(doc.highlights.size).append('\n')
        if (input.parts > 1) append("parts: ").append(input.parts).append('\n')
        tags(listOf("ai-made", "analysis") + r.tags.take(5))
        append("---\n\n")

        append("# ").append(ExportDoc.mdInline(analysisName)).append("\n\n")
        // One plain line: where it comes from. No "Deep analysis of" (the title says it) and no italics round a title that is italic itself.
        append("From ").append(from(input, linker)).append(" · Map: [[").append(mapName).append("]]\n\n")
        if (input.missed > 0) append("> [!warning] Not complete\n> ").append(input.missed).append(if (input.missed == 1) " part" else " parts")
            .append(" of the text could not be read by AI and are not covered here.\n\n")

        // A deep analysis compiled by topic has its own layout (see docs/deep-analysis-target.md).
        if (compiled.sections.isNotEmpty()) { shapedBody(input, compiled, ents, ::md); return@buildString }

        // Contents, so a long note is easy to move around in.
        val heads = buildList {
            if (r.summary.isNotBlank()) add("Summary")
            if (r.keyIdeas.isNotEmpty()) add("Key ideas")
            if (r.arguments.isNotEmpty()) add("Arguments")
            if (r.claims.isNotEmpty()) add("Critical claims and evidence")
            if (r.numbers.isNotEmpty()) add("Numbers")
            if (r.dates.isNotEmpty()) add("Dates")
            if (r.definitions.isNotEmpty()) add("Definitions")
            if (r.quotes.isNotEmpty()) add("Quotes")
            if (ents.isNotEmpty()) add("People, places, works and ideas")
            if (doc.highlights.isNotEmpty()) add("Your highlights")
            if (r.questions.isNotEmpty()) add("Questions to think about")
            if (r.sections.isNotEmpty()) add(if (r.sections.any { it.at != null }) "Timeline" else "Sections")
        }
        if (heads.size > 2) append(heads.joinToString(" · ") { "[[#$it]]" }).append("\n\n")

        if (r.summary.isNotBlank()) append("## Summary\n\n").append(md(r.summary)).append("\n\n")
        if (r.keyIdeas.isNotEmpty()) {
            append("## Key ideas\n\n")
            r.keyIdeas.forEach { append("- ").append(md(it)).append('\n') }
            append('\n')
        }

        if (r.arguments.isNotEmpty()) {
            append("## Arguments\n\n")
            r.arguments.forEachIndexed { i, a ->
                append(i + 1).append(". **").append(ExportDoc.mdInline(a.point.trim())).append("**")
                if (a.reasoning.isNotBlank()) append("\n   ").append(md(a.reasoning))
                append('\n')
            }
            append('\n')
        }

        if (r.claims.isNotEmpty()) {
            append("## Critical claims and evidence\n\n")
            r.claims.forEachIndexed { i, c ->
                val kind = when (c.support) { "strong" -> "success"; "moderate" -> "info"; "weak" -> "warning"; "none" -> "failure"; else -> "note" }
                val word = when (c.support) { "strong" -> "Well supported"; "moderate" -> "Partly supported"; "weak" -> "Weakly supported"; "none" -> "Not supported"; else -> "Claim" }
                append("> [!").append(kind).append("] ").append(i + 1).append(". ").append(word).append('\n')
                append(ExportDoc.quoteLines(md(c.claim))).append('\n')
                if (c.evidence.isNotBlank()) append(">\n").append(ExportDoc.quoteLines("**Evidence:** " + md(c.evidence))).append('\n')
                if (c.counterpoints.isNotBlank()) append(">\n").append(ExportDoc.quoteLines("**Counterpoint:** " + md(c.counterpoints))).append('\n')
                append('\n')
            }
        }

        if (r.numbers.isNotEmpty()) {
            append("## Numbers\n\n")
            r.numbers.forEach { f ->
                append("- **").append(ExportDoc.mdInline(f.value)).append("**")
                if (f.meaning.isNotBlank()) append(": ").append(md(f.meaning))
                f.at?.let { append(' ').append(timeMd(doc, it)) }
                append('\n')
            }
            append('\n')
        }

        if (r.dates.isNotEmpty()) {
            append("## Dates\n\n")
            r.dates.forEach { d -> append("- **").append(ExportDoc.mdInline(d.date)).append("**"); if (d.event.isNotBlank()) append(": ").append(md(d.event)); append('\n') }
            append('\n')
        }

        if (r.definitions.isNotEmpty()) {
            append("## Definitions\n\n")
            r.definitions.forEach { d ->
                append("- ").append(if (linker.existing(d.term) != null) linker.link(d.term) else "**${ExportDoc.mdInline(d.term)}**")
                if (d.meaning.isNotBlank()) append(": ").append(ExportDoc.mdInline(d.meaning))
                append('\n')
            }
            append('\n')
        }

        if (r.quotes.isNotEmpty()) {
            append("## Quotes\n\n")
            r.quotes.forEach { q ->
                append("> [!quote]").append(q.at?.let { " " + timeMd(doc, it) }.orEmpty()).append('\n')
                append(ExportDoc.quoteLines(ExportDoc.mdInline(q.text))).append('\n')
                if (q.why.isNotBlank()) append(">\n").append(ExportDoc.quoteLines("*" + ExportDoc.mdInline(q.why.trim()) + "*")).append('\n')
                append('\n')
            }
        }

        if (ents.isNotEmpty()) {
            append("## People, places, works and ideas\n\n")
            Analysis.KINDS.forEach { k ->
                val es = ents.filter { it.first.kind == k }
                if (es.isEmpty()) return@forEach
                append("### ").append(headOf(k)).append("\n\n")
                es.forEach { (e, note) ->
                    append("- ").append(if (note == e.name) "[[$note]]" else "[[$note|${e.name}]]")
                    if (e.about.isNotBlank()) append(": ").append(ExportDoc.mdInline(e.about))
                    append('\n')
                }
                append('\n')
            }
        }

        if (doc.highlights.isNotEmpty()) {
            append("## Your highlights\n\n")
            val labels = Analysis.label(doc)
            doc.highlights.forEachIndexed { i, m ->
                val at = m.at
                val head = listOfNotNull(
                    HighlightColors.getOrNull(m.color)?.emoji,
                    if (at != null) timeMd(doc, at, m.link) else m.place.takeIf { it.isNotBlank() }?.let { p ->
                        if (m.link.isNotBlank()) "[${ExportDoc.mdInline(p)}](${ExportDoc.mdUrl(m.link)})" else ExportDoc.mdInline(p)
                    },
                ).joinToString(" ")
                append("> [!quote]").append(if (head.isNotBlank()) " $head" else "").append('\n')
                append(ExportDoc.quoteLines("==" + ExportDoc.mdInline(m.text.trim()).replace("\n", "==\n==") + "==")).append('\n')
                if (m.note.isNotBlank()) append(">\n").append(ExportDoc.quoteLines("*Your note:* " + ExportDoc.mdInline(m.note.trim()))).append('\n')
                val back = input.itemNote?.let { n -> ExportDoc.blockId(m.id)?.let { "[[${Analysis.cleanName(n)}#^$it|In the note]]" } }
                if (back != null) append(">\n> ").append(back).append('\n')
                append('\n')
                r.takes[labels.getValue(i)]?.takeIf { it.isNotBlank() }?.let { append(md(it)).append("\n\n") }
            }
        }

        if (r.questions.isNotEmpty()) {
            append("## Questions to think about\n\n")
            r.questions.forEach { append("- ").append(md(it)).append('\n') }
            append('\n')
        }

        if (r.sections.isNotEmpty()) {
            append(if (r.sections.any { it.at != null }) "## Timeline\n\n" else "## Sections\n\n")
            r.sections.forEach { s ->
                append("- ")
                s.at?.let { append(timeMd(doc, it)).append(' ') }
                append("**").append(ExportDoc.mdInline(s.title.trim())).append("**")
                if (s.summary.isNotBlank()) append(": ").append(md(s.summary))
                append('\n')
            }
            append('\n')
        }
    }.trimEnd() + "\n"

    /**
     * [text] of the analysis note without its links to the map, for when the map is not written (the "one note for
     * each" switch is off): no `map:` property and no "Map:" in the byline, so no link leads to a note that is not there.
     */
    fun withoutMap(text: String, mapName: String): String {
        val end = if (text.startsWith("---\n")) text.indexOf("\n---\n", 4) else -1
        val head = if (end > 0) text.substring(0, end).lines().filterNot { it.startsWith("map: ") }.joinToString("\n") else null
        val body = (if (end > 0) text.substring(end) else text).replace(" \u00b7 Map: [[$mapName]]", "")
        return (head ?: "") + body
    }

    /** Words never linked inside a sentence, even when AI gives them as a name or alias: "you" and "him" are not notes. */
    private val NOT_LINKED = setOf(
        "you", "your", "i", "me", "my", "he", "him", "his", "she", "her", "they", "them", "their", "we", "us", "our", "it",
        "the speaker", "the host", "the guest", "the author", "the narrator", "the man", "the woman", "people", "everyone",
    )

    internal fun linkable(name: String): Boolean = name.trim().length >= 3 && name.trim().lowercase(Locale.ROOT) !in NOT_LINKED

    /**
     * [text] with every link to a note in [missing] (names, any case) made plain words: `[[A|b]]` becomes `b`, `[[A]]`
     * becomes `A`. For the notes that are planned but not written (the "one note for each" switch off), so the analysis
     * never links to a note that is not there.
     */
    fun unlinkMissing(text: String, missing: Collection<String>): String {
        if (missing.isEmpty()) return text
        val gone = missing.map { it.lowercase(Locale.ROOT) }.toSet()
        return Regex("""\[\[([^\]|#]+)(#[^\]|]*)?(?:\|([^\]]+))?]]""").replace(text) { m ->
            val target = m.groupValues[1].trim()
            if (target.lowercase(Locale.ROOT) in gone) m.groupValues[3].ifBlank { target } else m.value
        }
    }

    /** An example's lesson with a leading "used to show" taken off, so it never reads "used to show used to show". */
    internal fun lessonOf(s: String): String = s.trim().replace(Regex("^(it is |it's )?used to (show|prove|explain|argue)( that)?\\s*", RegexOption.IGNORE_CASE), "")

    /**
     * The chapters of a deep analysis, laid out like a book: "What this covers", then per chapter its opening
     * paragraph, numbered sections (a heading, a paragraph, its places), and Things to remember, Things to watch out
     * for and Things to do. Extra sections (Ingredients, Common mistakes) stay lists.
     */
    private fun StringBuilder.chapters(compiled: Compiled, md: (String) -> String, summary: String = "", short: Boolean = false) {
        val places = ArrayList<Pair<String, String>>()
        val watch = ArrayList<String>()
        chapterBody(compiled, md, places, watch, short, summary)
        // One short list for the whole book, not one in every chapter.
        val shownWatch = watch.map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }.take(MAX_WATCH)
        if (shownWatch.isNotEmpty()) {
            append("## Things to watch out for\n\n")
            shownWatch.forEach { append("- ").append(md(sentence(it))).append('\n') }
            append('\n')
        }
        // Every place each section draws on, at the end: the links are there without breaking the text.
        if (places.isNotEmpty() && !short) {
            append("## Where it is said\n\n")
            places.forEach { (head, links) -> append("- ").append(ExportDoc.mdInline(head)).append(": ").append(links).append('\n') }
            append('\n')
        }
    }

    /**
     * A work shorter than this (a short story, an essay) reads as a few plain paragraphs: no contents list, no
     * numbered sections, no list of places. A book's scaffolding on 900 words is longer than what it holds.
     */
    const val SHORT_WORDS = 2000
    const val SHORT_CHAPTERS = 3
    /** The end list gives each chapter a few places, not every one: it is a way back in, not an index. */
    const val PLACES_PER_LINE = 4

    /** A chapter's places for the end list: the first place of each section, then more of the first ones, at most [PLACES_PER_LINE]. */
    internal fun firstPlaces(t: TopicView): List<Place> {
        val firsts = t.lines.mapNotNull { it.places.firstOrNull() }
        val rest = t.lines.flatMap { it.places.drop(1) }
        return (firsts + rest).distinctBy { it.label + it.url + it.quote }.take(PLACES_PER_LINE).sortedBy { Analysis.seconds(it.label) ?: Double.MAX_VALUE }
    }

    private fun chapterPlaces(t: TopicView): String? = firstPlaces(t).takeIf { it.isNotEmpty() }?.let { placesMd(it, 0).trim() }?.takeIf { it.isNotEmpty() }

    private val SENTENCE_END = Regex("(?<=[.!?])\\s+(?=[A-Z\"\u201c(])")
    private fun sentences(s: String): List<String> = s.trim().split(SENTENCE_END).map { it.trim() }.filter { it.isNotEmpty() }

    /** The words that carry meaning: longer than three letters, lower case. */
    private fun contentWords(s: String): Set<String> = s.lowercase().split(Regex("[^a-z0-9]+")).filter { it.length > 3 }.toSet()

    /**
     * True when most of a sentence's meaning words were already said in one earlier sentence (or the text given):
     * AI says a line again in other words, so a match on the exact words misses it.
     */
    private fun repeats(w: Set<String>, said: List<Set<String>>): Boolean =
        w.size >= 4 && said.any { o -> w.count { it in o } >= REPEAT_SHARE * w.size }

    private const val REPEAT_SHARE = 0.7

    private fun paraKey(s: String) = s.lowercase().replace(Regex("[^a-z0-9]+"), " ").trim().take(120)

    /** At most this many lines in the book's one "Things to watch out for" list. */
    const val MAX_WATCH = 6

    private fun StringBuilder.table(tb: Analysis.Table, md: (String) -> String) {
        fun cell(s: String) = md(s).replace("|", "\\|").replace("\n", " ").trim()
        append("| ").append(tb.columns.joinToString(" | ") { cell(it) }).append(" |\n")
        append("|").append(tb.columns.joinToString("") { "---|" }).append('\n')
        tb.rows.forEach { r -> append("| ").append(r.joinToString(" | ") { cell(it) }).append(" |\n") }
        append('\n')
    }

    private fun StringBuilder.chapterBody(compiled: Compiled, md: (String) -> String, places: MutableList<Pair<String, String>>, watch: MutableList<String>, short: Boolean, summary: String) {
        // Never the same paragraph twice: AI sometimes writes one into two sections.
        val seen = HashSet<String>()
        // Nor the same sentence: one the summary already gave, or one an earlier section gave, is dropped.
        val said = ArrayList<Set<String>>().apply { sentences(summary).forEach { add(contentWords(it)) } }
        fun fresh(p: String): String = sentences(p).filter { sn -> val w = contentWords(sn); (!repeats(w, said)).also { if (it) said += w } }.joinToString(" ").replace(" \u2014 ", ", ").replace("\u2014", ", ")
        val all = compiled.sections.filter { !it.extra }.flatMap { it.topics }.let { if (short) it.take(SHORT_CHAPTERS) else it }
        fun title(t: TopicView) = ExportDoc.mdInline(t.topic.replace(Regex("\\s+"), " ").trim())
        if (all.size > 1 && !short) {
            append("## What this covers\n\n")
            all.forEachIndexed { i, t -> append(i + 1).append(". ").append(title(t)).append('\n') }
            append('\n')
        }
        var n = 0
        compiled.sections.forEach { sec ->
            if (sec.extra) {
                append("## ").append(sec.title).append("\n\n")
                sec.topics.flatMap { it.lines }.forEach { l -> bullet(l, md) }
                append('\n')
                return@forEach
            }
            sec.topics.forEach { t ->
                if (t !in all) return@forEach
                n++
                append("## ").append(n).append(". ").append(title(t)).append("\n\n")
                if (t.gist.isNotBlank() && seen.add(paraKey(t.gist))) fresh(t.gist).takeIf { it.isNotBlank() }?.let { append(md(it)).append("\n\n") }
                if (!t.chapter) { t.lines.forEach { l -> bullet(l, md) }; if (t.lines.isNotEmpty()) append('\n'); return@forEach }
                // One line per chapter in the end list: the first place of each section, a few in all. A line per section
                // ran to dozens of times on a long talk, a wall a reader skips.
                chapterPlaces(t)?.let { places += title(t) to it }
                t.lines.forEachIndexed { j, l ->
                    val num = "$n.${j + 1}"
                    if (l.lead.isNotBlank() && !short) append("### ").append(num).append(' ').append(ExportDoc.mdInline(l.lead.trim().trimEnd('.'))).append("\n\n")
                    // Short paragraphs, then the speaker's line, a list or a table when the idea is better shown that way.
                    // A short work shows only each chapter's opening and its quote: the sections only said it again.
                    if (!short || t.gist.isBlank()) l.text.split(Regex("\n\\s*\n")).map { it.trim() }.filter { it.isNotEmpty() && seen.add(paraKey(it)) }.map { fresh(it) }.filter { it.isNotBlank() }.forEach { append(md(sentence(it))).append("\n\n") }
                    if (l.quote.isNotBlank() && seen.add(paraKey(l.quote)) && !repeats(contentWords(l.quote), listOf(contentWords(l.text)))) append("> ").append(ExportDoc.mdInline(l.quote.trim().trim('"', '\u201c', '\u201d'))).append("\n\n")
                    if (l.items.isNotEmpty()) { l.items.forEach { append("- ").append(md(sentence(it))).append('\n') }; append('\n') }
                    l.table?.let { tb -> table(tb, md) }
                }
                if (t.todo.isNotEmpty()) {
                    append("#### Things to do\n\n")
                    t.todo.forEach { append("- ").append(md(sentence(it))).append('\n') }
                    append('\n')
                }
                watch += t.watch
            }
        }
    }

    /**
     * The analysis note of a deep analysis compiled by topic, in the locked layout (docs/deep-analysis-target.md):
     * the summary as a callout, the ad reads skipped on one line, the topics under the shape's heading, then claims
     * and their support, numbers and dates, who and what is named, quotes, your highlights, questions worth checking
     * and the timeline.
     */
    private fun StringBuilder.shapedBody(
        input: Input, compiled: Compiled, ents: List<Pair<Analysis.Entity, String>>, md: (String) -> String,
    ) {
        val doc = input.doc
        val r = input.result
        if (r.summary.isNotBlank()) append("> [!summary]\n").append(ExportDoc.quoteLines(md(r.summary))).append("\n\n")
        // Ad reads are left out of everything; listed once, so it is clear what was skipped.
        if (r.sponsors.isNotEmpty()) {
            append("Sponsor segments (skip): ")
            append(r.sponsors.joinToString(" · ") { a -> ExportDoc.mdInline(a.name) + (a.at?.let { " " + timeMd(doc, it) }.orEmpty()) })
            append("\n\n")
        }

        // Laid out like a book: what it covers, then a chapter per idea, numbered sections, and the three short lists.
        // The chapters already hold the claims, numbers, names and quotes that matter, so the reference sections that
        // would say them again (claims table, numbers, names, terms, quotes, questions, timeline) are left out.
        val asBook = compiled.sections.any { sec -> sec.topics.any { it.chapter } }
        if (asBook) chapters(compiled, md, r.summary, short = doc.blocks.sumOf { b -> if (b is ExportDoc.Block.Para) Analysis.words(b.text) else 0 } in 1 until SHORT_WORDS)
        // Everything said on each topic, from every place, with links back; extra sections as the shape has them.
        else compiled.sections.forEach { sec ->
            append("## ").append(sec.title).append("\n\n")
            if (sec.extra) {
                sec.topics.flatMap { it.lines }.forEach { l -> bullet(l, md) }
                append('\n')
                return@forEach
            }
            sec.topics.forEachIndexed { i, t ->
                append("### ").append(i + 1).append(". ").append(ExportDoc.mdInline(t.topic.replace(Regex("\\s+"), " ").trim())).append("\n\n")
                if (t.gist.isNotBlank()) append(md(t.gist)).append("\n\n")
                val (examples, said) = t.lines.partition { it.example }
                said.forEach { l -> bullet(l, md) }
                if (said.isNotEmpty()) append('\n')
                // Each example with the point it is used to prove.
                if (examples.isNotEmpty()) {
                    append("Examples:\n")
                    examples.forEach { l ->
                        append("- ")
                        if (l.lesson.isBlank()) append(md(sentence(l.text)))
                        else append(md(l.text.trim().trimEnd('.', ':'))).append(": used to show ").append(md(sentence(lessonOf(l.lesson))))
                        append(placesMd(l)).append('\n')
                    }
                    append('\n')
                }
            }
        }

        val specs = listOfNotNull(Analysis.spec(r.shape), r.shape2.takeIf { it.isNotBlank() }?.let { Analysis.spec(it) })
        val spec = specs.first()
        fun cell(s: String) = s.replace("|", "\\|").replace("\n", " ").trim()
        if (!asBook && r.claims.isNotEmpty() && specs.any { it.claims }) {
            // With topics, each claim links to where it is said, in one table, as the support it has in the work itself.
            val placesOf = placer(doc, r)
            append("## Claims and support\n\n")
            append("Support describes only what the work itself offers.\n\n")
            append("| Claim | What it offers as evidence | Support |\n|---|---|---|\n")
            r.claims.forEach { c ->
                val (shown, more) = placesOf(c.refs)
                val word = when (c.support) { "strong" -> "Strong"; "moderate" -> "Moderate"; "weak" -> "Weak"; "none" -> "None"; else -> "" }
                append("| ").append(cell(md(c.claim) + placesMd(shown, more))).append(" | ")
                append(cell(md(c.evidence.trim().trimEnd('.')) + if (c.counterpoints.isNotBlank()) ". Missing: " + md(c.counterpoints) else "")).append(" | ").append(word).append(" |\n")
            }
            append('\n')
        }

        if (!asBook && (r.numbers.isNotEmpty() || r.dates.isNotEmpty())) {
            append("## Numbers and dates\n\n| Number or date | What it means | Where |\n|---|---|---|\n")
            r.numbers.sortedBy { it.at ?: Double.MAX_VALUE }.take(MAX_NUMBERS).forEach { f -> append("| ").append(cell(ExportDoc.mdInline(f.value))).append(" | ").append(cell(md(f.meaning))).append(" | ").append(f.at?.let { timeMd(doc, it) }.orEmpty()).append(" |\n") }
            r.dates.take(MAX_DATES).forEach { d -> append("| ").append(cell(ExportDoc.mdInline(d.date))).append(" | ").append(cell(md(d.event))).append(" |  |\n") }
            append('\n')
        }

        if (!asBook && (ents.isNotEmpty())) {
            append("## ").append(spec.names).append("\n\n")
            ents.sortedByDescending { it.first.mentions }.take(MAX_NAMES).forEach { (e, note) ->
                append("- **").append(if (note == e.name) "[[$note]]" else "[[$note|${e.name}]]").append(":**")
                if (e.about.isNotBlank()) append(' ').append(ExportDoc.mdInline(sentence(e.about)))
                val times = e.quotes.mapNotNull { it.at }.distinct().sorted()
                times.take(MAX_PLACES).forEach { append(' ').append(timeMd(doc, it)) }
                if (times.size > MAX_PLACES) append(" +").append(times.size - MAX_PLACES).append(" more")
                append('\n')
            }
            append('\n')
        }

        if (!asBook && (r.definitions.isNotEmpty())) {
            append("## ").append(spec.terms).append("\n\n")
            r.definitions.take(MAX_TERMS).forEach { d ->
                append("- **").append(ExportDoc.mdInline(d.term)).append(":**")
                if (d.meaning.isNotBlank()) append(' ').append(ExportDoc.mdInline(d.meaning))
                append('\n')
            }
            append('\n')
        }

        if (!asBook && (r.quotes.isNotEmpty())) {
            append("## Quotes\n\n")
            // The points already carry what was said; keep only the lines worth reading word for word.
            r.quotes.sortedByDescending { it.why.isNotBlank() }.take(MAX_QUOTES).sortedBy { it.at ?: Double.MAX_VALUE }.forEach { q ->
                append("> [!quote]").append(q.at?.let { " " + timeMd(doc, it) }.orEmpty()).append('\n')
                append(ExportDoc.quoteLines(ExportDoc.mdInline(q.text))).append('\n')
                if (q.why.isNotBlank()) append(">\n").append(ExportDoc.quoteLines("*" + ExportDoc.mdInline(q.why.trim()) + "*")).append('\n')
                append('\n')
            }
        }

        if (doc.highlights.isNotEmpty()) {
            append("## Your highlights\n\n")
            val labels = Analysis.label(doc)
            doc.highlights.forEachIndexed { i, m ->
                val at = m.at
                val head = if (at != null) timeMd(doc, at, m.link) else m.place.takeIf { it.isNotBlank() }?.let { pl ->
                    if (m.link.isNotBlank()) "[${ExportDoc.mdInline(pl)}](${ExportDoc.mdUrl(m.link)})" else ExportDoc.mdInline(pl)
                }.orEmpty()
                append("> [!quote]").append(if (head.isNotBlank()) " $head" else "").append('\n')
                append(ExportDoc.quoteLines("==" + ExportDoc.mdInline(m.text.trim()).replace("\n", "==\n==") + "==")).append('\n')
                if (m.note.isNotBlank()) append(">\n").append(ExportDoc.quoteLines("*Your note:* " + ExportDoc.mdInline(m.note.trim()))).append('\n')
                val back = input.itemNote?.let { n -> ExportDoc.blockId(m.id)?.let { "[[${Analysis.cleanName(n)}#^$it|In the note]]" } }
                if (back != null) append(">\n> ").append(back).append('\n')
                append('\n')
                r.takes[labels.getValue(i)]?.takeIf { it.isNotBlank() }?.let { append(md(it)).append("\n\n") }
            }
        }

        if (!asBook && (r.questions.isNotEmpty())) {
            append("## ").append(spec.ask).append("\n\n")
            r.questions.forEach { append("- ").append(md(it)).append('\n') }
            append('\n')
        }

        if (!asBook && (r.sections.isNotEmpty())) {
            append(if (r.sections.any { it.at != null }) "## Timeline\n\n" else "## Sections\n\n")
            r.sections.forEach { sct ->
                append("- ")
                sct.at?.let { append(timeMd(doc, it)).append(' ') }
                append("**").append(ExportDoc.mdInline(sct.title.trim())).append("**")
                if (sct.summary.isNotBlank()) append(": ").append(md(sct.summary))
                append('\n')
            }
            append('\n')
        }
    }

    /** The map: one page that links everything the analysis made. */
    internal fun mapNote(input: Input, analysisName: String, mapName: String, ents: List<Pair<Analysis.Entity, String>>, linker: Linker): String = buildString {
        val r = input.result
        append("---\n")
        yaml("title", mapName)
        common(input, "analysis-map", null, analysisName)
        tags(listOf("ai-made", "analysis-map") + r.tags.take(5))
        append("---\n\n")
        append("# ").append(ExportDoc.mdInline(mapName)).append("\n\n")
        append("Everything from the analysis of ").append(from(input, linker)).append(", in one place.\n\n")
        append("## Notes\n\n")
        append("- [[").append(analysisName).append("]]: the full analysis\n")
        input.itemNote?.let { append("- [[").append(Analysis.cleanName(it)).append("]]: your note, with your highlights\n") }
        append('\n')
        // The headings the analysis note has: the topic layout's when it was compiled by topic.
        val specs = listOfNotNull(Analysis.spec(r.shape), r.shape2.takeIf { it.isNotBlank() }?.let { Analysis.spec(it) })
        val parts = if (r.topics.isNotEmpty()) compile(input.doc, r).sections.map { it.title } + listOf("Claims and support" to (r.claims.isNotEmpty() && specs.any { it.claims }),
            "Numbers and dates" to (r.numbers.isNotEmpty() || r.dates.isNotEmpty()), "Quotes" to r.quotes.isNotEmpty(),
            "Your highlights" to input.doc.highlights.isNotEmpty(), specs.first().ask to r.questions.isNotEmpty()).filter { it.second }.map { it.first }
        else listOf("Summary" to r.summary.isNotBlank(), "Key ideas" to r.keyIdeas.isNotEmpty(), "Arguments" to r.arguments.isNotEmpty(),
            "Critical claims and evidence" to r.claims.isNotEmpty(), "Numbers" to r.numbers.isNotEmpty(), "Dates" to r.dates.isNotEmpty(),
            "Definitions" to r.definitions.isNotEmpty(), "Quotes" to r.quotes.isNotEmpty(), "Your highlights" to input.doc.highlights.isNotEmpty(),
            "Questions to think about" to r.questions.isNotEmpty()).filter { it.second }.map { it.first }
        if (parts.isNotEmpty()) {
            append("## In the analysis\n\n")
            append(parts.joinToString(" · ") { "[[$analysisName#$it|$it]]" }).append("\n\n")
        }
        Analysis.KINDS.forEach { k ->
            val es = ents.filter { it.first.kind == k }
            if (es.isEmpty()) return@forEach
            append("## ").append(headOf(k)).append("\n\n")
            es.forEach { (e, note) ->
                append("- ").append(if (note == e.name) "[[$note]]" else "[[$note|${e.name}]]")
                if (e.about.isNotBlank()) append(": ").append(ExportDoc.mdInline(e.about))
                append('\n')
            }
            append('\n')
        }
        if (r.sections.isNotEmpty()) {
            append(if (r.sections.any { it.at != null }) "## Timeline\n\n" else "## Sections\n\n")
            r.sections.forEach { s ->
                append("- ")
                s.at?.let { append(timeMd(input.doc, it)).append(' ') }
                append(ExportDoc.mdInline(s.title.trim())).append('\n')
            }
            append('\n')
        }
    }.trimEnd() + "\n"

    /**
     * The section about one entity, the same in a new note and added to one that exists: a dated heading linking the
     * analysis, where it is from, who or what it is here, the quotes with their time links, and others named with it.
     */
    internal fun mention(input: Input, e: Analysis.Entity, analysisName: String, itemLink: String?, others: List<Pair<Analysis.Entity, String>>, linker: Linker): String = buildString {
        val doc = input.doc
        append("## Mentioned in [[").append(analysisName).append("]] (").append(ExportDoc.day(input.date)).append(")\n\n")
        append("*In ").append(itemLink ?: ExportDoc.mdInline(doc.shownTitle))
        if (doc.author.isNotBlank()) append(" by ").append(ExportDoc.mdInline(doc.author))
        append("*\n\n")
        if (e.about.isNotBlank()) append(ExportDoc.mdInline(e.about.trim())).append("\n\n")
        e.quotes.forEach { q ->
            append("> [!quote]").append(q.at?.let { " " + timeMd(doc, it) }.orEmpty()).append('\n')
            append(ExportDoc.quoteLines(ExportDoc.mdInline(q.text))).append("\n\n")
        }
        if (others.isNotEmpty()) append("Also here: ").append(others.joinToString(", ") { (o, note) -> if (note == o.name) "[[$note]]" else "[[$note|${o.name}]]" }).append('\n')
    }.trimEnd() + "\n"
}
