package app.obsi.core.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Highlights and lists written out as files other apps can open: Markdown, plain text, CSV (for a
 * spreadsheet), JSON, HTML (for a browser or to print) and OPML (feeds, for another reader app).
 * Kept apart from the screen so every format is easy to test.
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

    /**
     * One piece of a page, for a PDF. The text formats are written straight out; a PDF is drawn from these,
     * so the same content can take any page size, font and text size.
     */
    sealed class Block {
        data class Title(val text: String) : Block()
        data class Heading(val text: String) : Block()
        /** A small grey line, like who wrote it or when. */
        data class Meta(val text: String) : Block()
        /** Highlighted words, with their colour (0xAARRGGBB). */
        data class Quote(val text: String, val color: Long) : Block()
        data class Note(val text: String) : Block()
        /** One line of a list, with an optional done mark. */
        data class Item(val text: String, val detail: String = "", val done: Boolean? = null) : Block()
    }

    /** The formats that fit highlights and lists of items. */
    val Formats = listOf(Format.Markdown, Format.Text, Format.Csv, Format.Json, Format.Html)

    /** A book, article or video and its highlights. [place] says where a highlight is, for people. */
    class Source(
        val title: String,
        val author: String = "",
        val url: String = "",
        val highlights: List<Highlight>,
        val place: (Highlight) -> String = { "" },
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

    /** The highlights of [sources] in [format]. Sources with no highlights are left out. */
    fun highlights(sources: List<Source>, format: Format, title: String = "Highlights"): String {
        val list = sources.filter { it.highlights.isNotEmpty() }
        return when (format) {
            Format.Markdown -> buildString {
                append("# ").append(title).append("\n")
                for (s in list) {
                    append("\n## ").append(s.title).append("\n")
                    val by = listOf(s.author, s.url).filter { it.isNotBlank() }
                    if (by.isNotEmpty()) append(by.joinToString(" · ")).append("\n")
                    for (h in s.highlights) {
                        append("\n")
                        if (h.text.isNotBlank()) h.text.trim().lines().forEach { append("> ").append(it).append("\n") }
                        if (h.note.isNotBlank()) append("\n").append(h.note.trim()).append("\n")
                        val meta = listOf(colorName(h), s.place(h), h.tags.joinToString(" ") { "#$it" }, date(h.createdAt)).filter { it.isNotBlank() }
                        if (meta.isNotEmpty()) append("\n*").append(meta.joinToString(" · ")).append("*\n")
                    }
                }
            }
            Format.Text, Format.Opml, Format.Pdf -> buildString {
                append(title).append("\n")
                for (s in list) {
                    append("\n").append(s.title.uppercase()).append("\n")
                    val by = listOf(s.author, s.url).filter { it.isNotBlank() }
                    if (by.isNotEmpty()) append(by.joinToString(" · ")).append("\n")
                    for (h in s.highlights) {
                        append("\n")
                        if (h.text.isNotBlank()) append("“").append(h.text.trim()).append("”\n")
                        if (h.note.isNotBlank()) append("Note: ").append(h.note.trim()).append("\n")
                        val meta = listOf(s.place(h), h.tags.joinToString(" ") { "#$it" }).filter { it.isNotBlank() }
                        if (meta.isNotEmpty()) append(meta.joinToString(" · ")).append("\n")
                    }
                }
            }
            Format.Csv -> csv(
                listOf("Source", "Author", "Address", "Highlight", "Note", "Colour", "Place", "Tags", "Made"),
                list.flatMap { s -> s.highlights.map { h -> listOf(s.title, s.author, s.url, h.text, h.note, colorName(h), s.place(h), h.tags.joinToString(" "), date(h.createdAt)) } },
            )
            Format.Json -> JsonArray(list.map { s ->
                JsonObject(mapOf(
                    "title" to JsonPrimitive(s.title),
                    "author" to JsonPrimitive(s.author),
                    "url" to JsonPrimitive(s.url),
                    "highlights" to JsonArray(s.highlights.map { h ->
                        JsonObject(mapOf(
                            "text" to JsonPrimitive(h.text),
                            "note" to JsonPrimitive(h.note),
                            "color" to JsonPrimitive(colorName(h)),
                            "place" to JsonPrimitive(s.place(h)),
                            "tags" to JsonArray(h.tags.map { JsonPrimitive(it) }),
                            "created" to JsonPrimitive(date(h.createdAt)),
                        ))
                    }),
                ))
            }).toString()
            Format.Html -> page(title, buildString {
                for (s in list) {
                    append("<h2>").append(esc(s.title)).append("</h2>")
                    val by = listOf(s.author, s.url).filter { it.isNotBlank() }
                    if (by.isNotEmpty()) append("<p class=by>").append(by.joinToString(" · ") { esc(it) }).append("</p>")
                    for (h in s.highlights) {
                        append("<div class=h style=\"border-color:").append(colorUi(h)).append("\">")
                        if (h.text.isNotBlank()) append("<blockquote>").append(esc(h.text.trim())).append("</blockquote>")
                        if (h.note.isNotBlank()) append("<p class=note>").append(esc(h.note.trim())).append("</p>")
                        val meta = listOf(s.place(h), h.tags.joinToString(" ") { "#$it" }, date(h.createdAt)).filter { it.isNotBlank() }
                        if (meta.isNotEmpty()) append("<p class=meta>").append(esc(meta.joinToString(" · "))).append("</p>")
                        append("</div>")
                    }
                }
            })
        }
    }

    /** The highlights of [sources] as page pieces, for a PDF. */
    fun highlightBlocks(sources: List<Source>, title: String = "Highlights"): List<Block> = buildList {
        add(Block.Title(title))
        val list = sources.filter { it.highlights.isNotEmpty() }
        add(Block.Meta("${list.sumOf { it.highlights.size }} highlights from ${list.size} ${if (list.size == 1) "source" else "sources"} · ${date(System.currentTimeMillis()).take(10)}"))
        for (s in list) {
            add(Block.Heading(s.title))
            val by = listOf(s.author, s.url).filter { it.isNotBlank() }
            if (by.isNotEmpty()) add(Block.Meta(by.joinToString(" · ")))
            for (h in s.highlights) {
                if (h.text.isNotBlank()) add(Block.Quote(h.text.trim(), HighlightColors.getOrNull(h.color)?.ui ?: 0xFFF2C14E))
                if (h.note.isNotBlank()) add(Block.Note(h.note.trim()))
                val meta = listOf(s.place(h), h.tags.joinToString(" ") { "#$it" }, date(h.createdAt).take(10)).filter { it.isNotBlank() }
                if (meta.isNotEmpty()) add(Block.Meta(meta.joinToString(" · ")))
            }
        }
    }

    /** A list of items as page pieces, for a PDF. */
    fun tableBlocks(rows: List<Row>, title: String = "Library"): List<Block> = buildList {
        add(Block.Title(title))
        add(Block.Meta("${rows.size} ${if (rows.size == 1) "item" else "items"} · ${date(System.currentTimeMillis()).take(10)}"))
        for (r in rows) {
            val detail = listOf(r.author, r.site, if (!r.done && r.progress > 0) "${r.progress}%" else "", r.tags.joinToString(" ") { "#$it" })
                .filter { it.isNotBlank() }.joinToString(" · ")
            add(Block.Item(r.title, detail, r.done))
        }
    }

    /** A list of items in [format]. */
    fun table(rows: List<Row>, format: Format, title: String = "Library"): String = when (format) {
        Format.Markdown -> buildString {
            append("# ").append(title).append("\n\n")
            for (r in rows) {
                append("- [").append(if (r.done) "x" else " ").append("] ")
                append(if (r.url.isNotBlank()) "[${r.title.replace("]", ")")}](${r.url})" else r.title)
                val meta = listOf(r.author, r.site, if (!r.done && r.progress > 0) "${r.progress}%" else "", r.tags.joinToString(" ") { "#$it" }).filter { it.isNotBlank() }
                if (meta.isNotEmpty()) append(" · ").append(meta.joinToString(" · "))
                append("\n")
            }
        }
        Format.Text, Format.Opml, Format.Pdf -> buildString {
            append(title).append("\n\n")
            for (r in rows) {
                append(r.title)
                if (r.author.isNotBlank()) append(" · ").append(r.author)
                if (r.done) append(" · done") else if (r.progress > 0) append(" · ").append(r.progress).append("%")
                append("\n")
                if (r.url.isNotBlank()) append(r.url).append("\n")
            }
        }
        Format.Csv -> csv(
            listOf("Title", "Author", "Address", "Site", "Kind", "Added", "Done", "Progress", "Tags", "Lists", "Highlights"),
            rows.map { r -> listOf(r.title, r.author, r.url, r.site, r.kind, date(r.added), if (r.done) "yes" else "no", "${r.progress}", r.tags.joinToString(" "), r.lists.joinToString("; "), "${r.highlights}") },
        )
        Format.Json -> JsonArray(rows.map { r ->
            JsonObject(mapOf(
                "title" to JsonPrimitive(r.title), "author" to JsonPrimitive(r.author), "url" to JsonPrimitive(r.url),
                "site" to JsonPrimitive(r.site), "kind" to JsonPrimitive(r.kind), "added" to JsonPrimitive(date(r.added)),
                "done" to JsonPrimitive(r.done), "progress" to JsonPrimitive(r.progress),
                "tags" to JsonArray(r.tags.map { JsonPrimitive(it) }), "lists" to JsonArray(r.lists.map { JsonPrimitive(it) }),
                "highlights" to JsonPrimitive(r.highlights),
            ))
        }).toString()
        Format.Html -> page(title, buildString {
            append("<table><tr><th>Title</th><th>Author</th><th>Site</th><th>Added</th><th>State</th><th>Tags</th></tr>")
            for (r in rows) {
                append("<tr><td>")
                append(if (r.url.isNotBlank()) "<a href=\"${esc(r.url)}\">${esc(r.title)}</a>" else esc(r.title))
                append("</td><td>").append(esc(r.author)).append("</td><td>").append(esc(r.site))
                append("</td><td>").append(date(r.added).take(10)).append("</td><td>")
                append(if (r.done) "Done" else if (r.progress > 0) "${r.progress}%" else "")
                append("</td><td>").append(esc(r.tags.joinToString(" ") { "#$it" })).append("</td></tr>")
            }
            append("</table>")
        })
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

    private fun page(title: String, body: String) = "<!doctype html><html><head><meta charset=utf-8>" +
        "<meta name=viewport content=\"width=device-width,initial-scale=1\"><title>${esc(title)}</title><style>" +
        "body{font:16px/1.55 Georgia,serif;max-width:720px;margin:2em auto;padding:0 16px;color:#222;background:#fbf8f3}" +
        "h1{font-size:1.8em}h2{margin-top:1.6em;border-bottom:1px solid #ddd;padding-bottom:.2em}.by,.meta{color:#777;font-size:.85em}" +
        ".h{border-left:4px solid;padding:.1em 0 .1em 14px;margin:1.1em 0}blockquote{margin:0}.note{font-style:italic}" +
        "table{border-collapse:collapse;width:100%;font-size:.9em}td,th{border-bottom:1px solid #ddd;padding:6px 8px;text-align:left}" +
        "@media(prefers-color-scheme:dark){body{background:#181715;color:#e8e4dc}h2,td,th{border-color:#333}a{color:#9cf}}" +
        "</style></head><body><h1>${esc(title)}</h1>$body</body></html>"
}
