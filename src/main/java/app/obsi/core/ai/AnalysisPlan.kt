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
    ) {
        fun chosen(): List<Item> = items.filter { it.on }
        fun creates(): Int = items.count { it.on && it.action == CREATE }
        fun appends(): Int = items.count { it.on && it.action == APPEND }
    }

    const val CREATE = "create"
    const val APPEND = "append"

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
        val linkNames = ents.flatMap { listOf(it.e.name) + it.e.aliases }.distinctBy { it.lowercase(Locale.ROOT) }

        val itemLink = input.itemNote?.let { "[[${Analysis.cleanName(it)}]]" }
        val items = ArrayList<Item>()
        items += Item(
            "analysis", CREATE, "analysis", "$folder/$analysisName.md", analysisName,
            preview = r.summary.take(160).ifBlank { "${r.keyIdeas.size} key ideas, ${r.claims.size} claims, ${ents.size} people, places and ideas" },
            text = analysisNote(input, analysisName, mapName, ents.map { it.e to it.name }, linker, linkNames),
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
        return Plan(title, folder, "$folder/$analysisName.md", "$folder/$mapName.md", items, asks)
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
        append('*').append(input.mode.title).append(" of ").append(from(input, linker)).append(" · Map: [[").append(mapName).append("]]*\n\n")
        if (input.missed > 0) append("> [!warning] Not complete\n> ").append(input.missed).append(if (input.missed == 1) " part" else " parts")
            .append(" of the text could not be read by AI and are not covered here.\n\n")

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

    /** The map: one page that links everything the analysis made. */
    internal fun mapNote(input: Input, analysisName: String, mapName: String, ents: List<Pair<Analysis.Entity, String>>, linker: Linker): String = buildString {
        val r = input.result
        append("---\n")
        yaml("title", mapName)
        common(input, "analysis-map", null, analysisName)
        tags(listOf("ai-made", "analysis-map") + r.tags.take(5))
        append("---\n\n")
        append("# ").append(ExportDoc.mdInline(mapName)).append("\n\n")
        append("*Everything from the analysis of ").append(from(input, linker)).append(", in one place.*\n\n")
        append("## Notes\n\n")
        append("- [[").append(analysisName).append("]]: the full analysis\n")
        input.itemNote?.let { append("- [[").append(Analysis.cleanName(it)).append("]]: your note, with your highlights\n") }
        append('\n')
        val parts = listOf("Summary" to r.summary.isNotBlank(), "Key ideas" to r.keyIdeas.isNotEmpty(), "Arguments" to r.arguments.isNotEmpty(),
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
