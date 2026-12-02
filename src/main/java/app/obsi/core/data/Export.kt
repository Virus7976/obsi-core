package app.obsi.core.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Highlights and lists written out as files other apps can open: Markdown, plain text, CSV (for a
 * spreadsheet), JSON, HTML (for a browser or to print), OPML (feeds, for another reader app) and PDF.
 * What goes in is picked with [Field]s. Kept apart from the screen so every format is easy to test.
 */
object Export {
    enum class Format(val label: String, val ext: String, val mime: String) {
        Markdown("Markdown", "md", "text/markdown"),
        Text("Plain text", "txt", "text/plain"),
        Csv("CSV (spreadsheet)", "csv", "text/csv"),
        Json("JSON", "json", "application/json"),
        Html("Web page", "html", "text/html"),
        Opml("OPML (feeds)", "opml", "text/x-opml"),
        Pdf("PDF", "pdf", "application/pdf"),
    }

    /** The formats that fit highlights and lists of items. */
    val Formats = listOf(Format.Markdown, Format.Text, Format.Csv, Format.Json, Format.Html)

    /** A part of the file that can be left out. Each is in a [Group], shown as one nested list. */
    enum class Field(val label: String) {
        Title("Title"), Summary("How many, and today's date"),
        Author("Author"), Link("Web address"),
        Note("Your note"), Colour("Colour"), Page("Page number"), Place("Where it is"), Tags("Tags"), Made("Date made"),
        Site("Site"), Kind("Kind"), Added("Date added"), State("Done or how far"), Lists("Lists"), Count("Number of highlights"),
        PageNumbers("Page numbers at the bottom"),
    }

    /** A group of fields. A group turns all its fields on or off at once. */
    class Group(val label: String, val fields: List<Field>, val formats: Set<Format>? = null)

    private val withTop = setOf(Format.Markdown, Format.Text, Format.Html, Format.Pdf)

    /** What can go in a highlights file, by part. */
    val HighlightGroups = listOf(
        Group("Top of the file", listOf(Field.Title, Field.Summary), withTop),
        Group("Each article or book", listOf(Field.Author, Field.Link)),
        Group("Each highlight", listOf(Field.Note, Field.Colour, Field.Page, Field.Place, Field.Tags, Field.Made)),
        Group("Each page", listOf(Field.PageNumbers), setOf(Format.Pdf)),
    )

    /** What can go in a list file, by part. */
    val RowGroups = listOf(
        Group("Top of the file", listOf(Field.Title, Field.Summary), withTop),
        Group("Each item", listOf(Field.Author, Field.Link, Field.Site, Field.Kind, Field.Added, Field.State, Field.Tags, Field.Lists, Field.Count)),
        Group("Each page", listOf(Field.PageNumbers), setOf(Format.Pdf)),
    )

    /** Everything on. */
    val All: Set<Field> = Field.entries.toSet()

    /**
     * One piece of a page, for a PDF. The text formats are written straight out; a PDF is drawn from these,
     * so the same content can take any page size, font and text size.
     */
    sealed class Block {
        data class Title(val text: String) : Block()
        data class Heading(val text: String) : Block()
        /** A small grey line, like who wrote it or when. [under] puts it in line with the quote above. */
        data class Meta(val text: String, val under: Boolean = false) : Block()
        /** Highlighted words, with their colour (0xAARRGGBB). */
        data class Quote(val text: String, val color: Long) : Block()
        data class Note(val text: String) : Block()
        /** One line of a list, with an optional done mark. */
        data class Item(val text: String, val detail: String = "", val done: Boolean? = null) : Block()
    }

    /**
     * A book, article or video and its highlights. [place] says where a highlight is, for people.
     * [page] is the page a highlight is on, or null when there are no pages (a video).
     */
    class Source(
        val title: String,
        val author: String = "",
        val url: String = "",
        val highlights: List<Highlight>,
        val place: (Highlight) -> String = { "" },
        val page: (Highlight) -> Int? = { null },
    )

    /** One item in a list export: an article, book or video, and what is known about it. */
    data class Row(
        val title: String,
        val author: String = "",
        val url: String = "",
        val site: String = "",
        val kind: String = "",
        val added: Long = 0,
        val done: Boolean = false,
        /** How far you are, 0 to 100. */
        val progress: Int = 0,
        val tags: List<String> = emptyList(),
        val lists: List<String> = emptyList(),
        val highlights: Int = 0,
    )

    private fun date(ms: Long): String = if (ms <= 0) "" else SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(ms))

    private fun colorName(h: Highlight) = HighlightColors.getOrNull(h.color)?.name.orEmpty()

    private fun colorUi(h: Highlight) = "#%06X".format((HighlightColors.getOrNull(h.color)?.ui ?: 0xFFF2C14E) and 0xFFFFFF)

    /** A file name with no characters a phone or computer would refuse. */
    fun fileName(title: String, format: Format): String =
        title.replace(Regex("[\\\\/:*?\"<>|\\n\\r\\t]+"), " ").trim().take(80).ifBlank { "export" } + "." + format.ext

    private fun today() = date(System.currentTimeMillis()).take(10)

    private fun plural(n: Int, one: String, many: String = one + "s") = "$n ${if (n == 1) one else many}"

    /** What a highlights file says under its title. */
    private fun hlSummary(list: List<Source>) =
        "${plural(list.sumOf { it.highlights.size }, "highlight")} from ${plural(list.size, "source")} · ${today()}"

    // ---------- highlights ----------

    private fun by(s: Source, f: Set<Field>) = listOf(s.author.takeIf { Field.Author in f }, s.url.takeIf { Field.Link in f }).filterNot { it.isNullOrBlank() }.map { it!! }

    private fun meta(s: Source, h: Highlight, f: Set<Field>, withColour: Boolean, longDate: Boolean = false) = listOfNotNull(
        colorName(h).takeIf { withColour && Field.Colour in f },
        s.page(h)?.let { "p. $it" }.takeIf { Field.Page in f },
        s.place(h).takeIf { Field.Place in f },
        h.tags.joinToString(" ") { "#$it" }.takeIf { Field.Tags in f },
        date(h.createdAt).let { if (longDate) it else it.take(10) }.takeIf { Field.Made in f },
    ).filter { it.isNotBlank() }

    /** The highlights of [sources] in [format], with only the [fields] picked. Sources with no highlights are left out. */
    fun highlights(sources: List<Source>, format: Format, title: String = "Highlights", fields: Set<Field> = All): String {
        val f = fields
        val list = sources.filter { it.highlights.isNotEmpty() }
        return when (format) {
            Format.Markdown -> buildString {
                if (Field.Title in f) append("# ").append(title).append("\n")
                if (Field.Summary in f) append("\n*").append(hlSummary(list)).append("*\n")
                for (s in list) {
                    append("\n## ").append(s.title).append("\n")
                    by(s, f).takeIf { it.isNotEmpty() }?.let { append(it.joinToString(" · ")).append("\n") }
                    for (h in s.highlights) {
                        append("\n")
                        if (h.text.isNotBlank()) h.text.trim().lines().forEach { append("> ").append(it).append("\n") }
                        if (Field.Note in f && h.note.isNotBlank()) append("\n").append(h.note.trim()).append("\n")
                        meta(s, h, f, withColour = true, longDate = true).takeIf { it.isNotEmpty() }?.let { append("\n*").append(it.joinToString(" · ")).append("*\n") }
                    }
                }
            }.trimStart('\n')
            Format.Text, Format.Opml, Format.Pdf -> buildString {
                if (Field.Title in f) append(title).append("\n")
                if (Field.Summary in f) append(hlSummary(list)).append("\n")
                for (s in list) {
                    append("\n").append(s.title.uppercase()).append("\n")
                    by(s, f).takeIf { it.isNotEmpty() }?.let { append(it.joinToString(" · ")).append("\n") }
                    for (h in s.highlights) {
                        append("\n")
                        if (h.text.isNotBlank()) append("“").append(h.text.trim()).append("”\n")
                        if (Field.Note in f && h.note.isNotBlank()) append("Note: ").append(h.note.trim()).append("\n")
                        meta(s, h, f, withColour = true).takeIf { it.isNotEmpty() }?.let { append(it.joinToString(" · ")).append("\n") }
                    }
                }
            }.trimStart('\n')
            Format.Csv -> {
                val cols = listOfNotNull(
                    ("Source" to { s: Source, _: Highlight -> s.title }),
                    ("Author" to { s: Source, _: Highlight -> s.author }).takeIf { Field.Author in f },
                    ("Address" to { s: Source, _: Highlight -> s.url }).takeIf { Field.Link in f },
                    ("Highlight" to { _: Source, h: Highlight -> h.text }),
                    ("Note" to { _: Source, h: Highlight -> h.note }).takeIf { Field.Note in f },
                    ("Colour" to { _: Source, h: Highlight -> colorName(h) }).takeIf { Field.Colour in f },
                    ("Page" to { s: Source, h: Highlight -> s.page(h)?.toString().orEmpty() }).takeIf { Field.Page in f },
                    ("Place" to { s: Source, h: Highlight -> s.place(h) }).takeIf { Field.Place in f },
                    ("Tags" to { _: Source, h: Highlight -> h.tags.joinToString(" ") }).takeIf { Field.Tags in f },
                    ("Made" to { _: Source, h: Highlight -> date(h.createdAt) }).takeIf { Field.Made in f },
                )
                csv(cols.map { it.first }, list.flatMap { s -> s.highlights.map { h -> cols.map { it.second(s, h) } } })
            }
            Format.Json -> JsonArray(list.map { s ->
                JsonObject(buildMap<String, JsonElement> {
                    put("title", JsonPrimitive(s.title))
                    if (Field.Author in f) put("author", JsonPrimitive(s.author))
                    if (Field.Link in f) put("url", JsonPrimitive(s.url))
                    put("highlights", JsonArray(s.highlights.map { h ->
                        JsonObject(buildMap<String, JsonElement> {
                            put("text", JsonPrimitive(h.text))
                            if (Field.Note in f) put("note", JsonPrimitive(h.note))
                            if (Field.Colour in f) put("color", JsonPrimitive(colorName(h)))
                            if (Field.Page in f) s.page(h)?.let { put("page", JsonPrimitive(it)) }
                            if (Field.Place in f) put("place", JsonPrimitive(s.place(h)))
                            if (Field.Tags in f) put("tags", JsonArray(h.tags.map { JsonPrimitive(it) }))
                            if (Field.Made in f) put("created", JsonPrimitive(date(h.createdAt)))
                        })
                    }))
                })
            }).toString()
            Format.Html -> page(title, Field.Title in f, buildString {
                if (Field.Summary in f) append("<p class=by>").append(esc(hlSummary(list))).append("</p>")
                for (s in list) {
                    append("<h2>").append(esc(s.title)).append("</h2>")
                    by(s, f).takeIf { it.isNotEmpty() }?.let { append("<p class=by>").append(it.joinToString(" · ") { x -> esc(x) }).append("</p>") }
                    for (h in s.highlights) {
                        val bar = if (Field.Colour in f) colorUi(h) else "#bbbbbb"
                        append("<div class=h style=\"border-color:").append(bar).append("\">")
                        if (h.text.isNotBlank()) append("<blockquote>").append(esc(h.text.trim())).append("</blockquote>")
                        if (Field.Note in f && h.note.isNotBlank()) append("<p class=note>").append(esc(h.note.trim())).append("</p>")
                        meta(s, h, f, withColour = false, longDate = true).takeIf { it.isNotEmpty() }?.let { append("<p class=meta>").append(esc(it.joinToString(" · "))).append("</p>") }
                        append("</div>")
                    }
                }
            })
        }
    }

    /** The highlights of [sources] as page pieces, for a PDF. */
    fun highlightBlocks(sources: List<Source>, title: String = "Highlights", fields: Set<Field> = All): List<Block> = buildList {
        val f = fields
        val list = sources.filter { it.highlights.isNotEmpty() }
        if (Field.Title in f) add(Block.Title(title))
        if (Field.Summary in f) add(Block.Meta(hlSummary(list)))
        for (s in list) {
            add(Block.Heading(s.title))
            by(s, f).takeIf { it.isNotEmpty() }?.let { add(Block.Meta(it.joinToString(" · "))) }
            for (h in s.highlights) {
                if (h.text.isNotBlank()) add(Block.Quote(h.text.trim(), if (Field.Colour in f) HighlightColors.getOrNull(h.color)?.ui ?: 0xFFF2C14E else 0xFFDDDDDD))
                if (Field.Note in f && h.note.isNotBlank()) add(Block.Note(h.note.trim()))
                meta(s, h, f, withColour = false).takeIf { it.isNotEmpty() }?.let { add(Block.Meta(it.joinToString(" · "), under = true)) }
            }
        }
    }

    // ---------- lists ----------

    private fun rowMeta(r: Row, f: Set<Field>) = listOfNotNull(
        r.author.takeIf { Field.Author in f },
        r.site.takeIf { Field.Site in f },
        r.kind.takeIf { Field.Kind in f },
        date(r.added).take(10).takeIf { Field.Added in f },
        (if (r.done) "done" else if (r.progress > 0) "${r.progress}%" else "").takeIf { Field.State in f },
        r.tags.joinToString(" ") { "#$it" }.takeIf { Field.Tags in f },
        r.lists.joinToString("; ").takeIf { Field.Lists in f },
        (if (r.highlights > 0) plural(r.highlights, "highlight") else "").takeIf { Field.Count in f },
    ).filter { it.isNotBlank() }

    private fun rowSummary(rows: List<Row>) = "${plural(rows.size, "item")} · ${today()}"

    /** A list of items in [format], with only the [fields] picked. */
    fun table(rows: List<Row>, format: Format, title: String = "Library", fields: Set<Field> = All): String {
        val f = fields
        return when (format) {
            Format.Markdown -> buildString {
                if (Field.Title in f) append("# ").append(title).append("\n\n")
                if (Field.Summary in f) append("*").append(rowSummary(rows)).append("*\n\n")
                for (r in rows) {
                    if (Field.State in f) append("- [").append(if (r.done) "x" else " ").append("] ") else append("- ")
                    append(if (Field.Link in f && r.url.isNotBlank()) "[${r.title.replace("]", ")")}](${r.url})" else r.title)
                    val meta = rowMeta(r, f - Field.State + (if (!r.done) setOf(Field.State).intersect(f) else emptySet()))
                    if (meta.isNotEmpty()) append(" · ").append(meta.joinToString(" · "))
                    append("\n")
                }
            }
            Format.Text, Format.Opml, Format.Pdf -> buildString {
                if (Field.Title in f) append(title).append("\n")
                if (Field.Summary in f) append(rowSummary(rows)).append("\n")
                if (Field.Title in f || Field.Summary in f) append("\n")
                for (r in rows) {
                    append(r.title)
                    rowMeta(r, f).takeIf { it.isNotEmpty() }?.let { append(" · ").append(it.joinToString(" · ")) }
                    append("\n")
                    if (Field.Link in f && r.url.isNotBlank()) append(r.url).append("\n")
                }
            }
            Format.Csv -> {
                val cols = listOfNotNull(
                    ("Title" to { r: Row -> r.title }),
                    ("Author" to { r: Row -> r.author }).takeIf { Field.Author in f },
                    ("Address" to { r: Row -> r.url }).takeIf { Field.Link in f },
                    ("Site" to { r: Row -> r.site }).takeIf { Field.Site in f },
                    ("Kind" to { r: Row -> r.kind }).takeIf { Field.Kind in f },
                    ("Added" to { r: Row -> date(r.added) }).takeIf { Field.Added in f },
                    ("Done" to { r: Row -> if (r.done) "yes" else "no" }).takeIf { Field.State in f },
                    ("Progress" to { r: Row -> "${r.progress}" }).takeIf { Field.State in f },
                    ("Tags" to { r: Row -> r.tags.joinToString(" ") }).takeIf { Field.Tags in f },
                    ("Lists" to { r: Row -> r.lists.joinToString("; ") }).takeIf { Field.Lists in f },
                    ("Highlights" to { r: Row -> "${r.highlights}" }).takeIf { Field.Count in f },
                )
                csv(cols.map { it.first }, rows.map { r -> cols.map { it.second(r) } })
            }
            Format.Json -> JsonArray(rows.map { r ->
                JsonObject(buildMap<String, JsonElement> {
                    put("title", JsonPrimitive(r.title))
                    if (Field.Author in f) put("author", JsonPrimitive(r.author))
                    if (Field.Link in f) put("url", JsonPrimitive(r.url))
                    if (Field.Site in f) put("site", JsonPrimitive(r.site))
                    if (Field.Kind in f) put("kind", JsonPrimitive(r.kind))
                    if (Field.Added in f) put("added", JsonPrimitive(date(r.added)))
                    if (Field.State in f) { put("done", JsonPrimitive(r.done)); put("progress", JsonPrimitive(r.progress)) }
                    if (Field.Tags in f) put("tags", JsonArray(r.tags.map { JsonPrimitive(it) }))
                    if (Field.Lists in f) put("lists", JsonArray(r.lists.map { JsonPrimitive(it) }))
                    if (Field.Count in f) put("highlights", JsonPrimitive(r.highlights))
                })
            }).toString()
            Format.Html -> page(title, Field.Title in f, buildString {
                if (Field.Summary in f) append("<p class=by>").append(esc(rowSummary(rows))).append("</p>")
                val cols = listOfNotNull(
                    ("Author" to { r: Row -> esc(r.author) }).takeIf { Field.Author in f },
                    ("Site" to { r: Row -> esc(r.site) }).takeIf { Field.Site in f },
                    ("Kind" to { r: Row -> esc(r.kind) }).takeIf { Field.Kind in f },
                    ("Added" to { r: Row -> date(r.added).take(10) }).takeIf { Field.Added in f },
                    ("State" to { r: Row -> if (r.done) "Done" else if (r.progress > 0) "${r.progress}%" else "" }).takeIf { Field.State in f },
                    ("Tags" to { r: Row -> esc(r.tags.joinToString(" ") { "#$it" }) }).takeIf { Field.Tags in f },
                    ("Lists" to { r: Row -> esc(r.lists.joinToString("; ")) }).takeIf { Field.Lists in f },
                    ("Highlights" to { r: Row -> if (r.highlights > 0) "${r.highlights}" else "" }).takeIf { Field.Count in f },
                )
                append("<table><tr><th>Title</th>")
                cols.forEach { append("<th>").append(it.first).append("</th>") }
                append("</tr>")
                for (r in rows) {
                    append("<tr><td>")
                    append(if (Field.Link in f && r.url.isNotBlank()) "<a href=\"${esc(r.url)}\">${esc(r.title)}</a>" else esc(r.title))
                    append("</td>")
                    cols.forEach { append("<td>").append(it.second(r)).append("</td>") }
                    append("</tr>")
                }
                append("</table>")
            })
        }
    }

    /** A list of items as page pieces, for a PDF. */
    fun tableBlocks(rows: List<Row>, title: String = "Library", fields: Set<Field> = All): List<Block> = buildList {
        val f = fields
        if (Field.Title in f) add(Block.Title(title))
        if (Field.Summary in f) add(Block.Meta(rowSummary(rows)))
        for (r in rows) {
            val detail = (rowMeta(r, f - Field.State) + listOfNotNull(if (!r.done && r.progress > 0 && Field.State in f) "${r.progress}%" else null) +
                listOfNotNull(r.url.takeIf { Field.Link in f && it.isNotBlank() })).joinToString(" · ")
            add(Block.Item(r.title, detail, if (Field.State in f) r.done else null))
        }
    }

    /** Feeds you follow, as OPML: every feed reader can take this in. */
    fun opml(feeds: List<Pair<String, String>>, title: String = "Feeds"): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<opml version=\"2.0\">\n<head><title>").append(esc(title)).append("</title></head>\n<body>\n")
        for ((name, url) in feeds) {
            append("<outline type=\"rss\" text=\"").append(esc(name)).append("\" title=\"").append(esc(name))
                .append("\" xmlUrl=\"").append(esc(url)).append("\"/>\n")
        }
        append("</body>\n</opml>\n")
    }

    /** Rows as CSV that spreadsheets read: every value in quotes, quotes doubled, a mark at the start for Excel. */
    fun csv(head: List<String>, rows: List<List<String>>): String = buildString {
        append('﻿')
        (listOf(head) + rows).forEach { r -> append(r.joinToString(",") { "\"" + it.replace("\"", "\"\"") + "\"" }).append("\r\n") }
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun page(title: String, showTitle: Boolean, body: String) = "<!doctype html><html><head><meta charset=utf-8>" +
        "<meta name=viewport content=\"width=device-width,initial-scale=1\"><title>${esc(title)}</title><style>" +
        "body{font:16px/1.55 Georgia,serif;max-width:720px;margin:2em auto;padding:0 16px;color:#222;background:#fbf8f3}" +
        "h1{font-size:1.8em}h2{margin-top:1.6em;border-bottom:1px solid #ddd;padding-bottom:.2em}.by,.meta{color:#777;font-size:.85em}" +
        ".h{border-left:4px solid;padding:.1em 0 .1em 14px;margin:1.1em 0}blockquote{margin:0}.note{font-style:italic}" +
        "table{border-collapse:collapse;width:100%;font-size:.9em}td,th{border-bottom:1px solid #ddd;padding:6px 8px;text-align:left}" +
        "@media(prefers-color-scheme:dark){body{background:#181715;color:#e8e4dc}h2,td,th{border-color:#333}a{color:#9cf}}" +
        "</style></head><body>" + (if (showTitle) "<h1>${esc(title)}</h1>" else "") + "$body</body></html>"
}
