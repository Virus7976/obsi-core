package app.obsi.core.export

import app.obsi.core.Brand
import app.obsi.core.data.Highlight
import app.obsi.core.ui.HighlightSource

/**
 * Save and share for one highlight, as the Highlights page ([app.obsi.core.ui.HighlightsLibrary]) offers it from each
 * card: the highlight with its note, tags and source as Markdown (for Obsidian), PDF, a web page and plain text.
 * Each app adds its own rows in front through the page's `saveShare` (a clip of the moment in ObsiTube, a `.obsi`
 * file that opens at it).
 */
object HighlightExport {
    /** The sheet's title and the files' name: "Deep Work 12:04", "Deep Work p. 40". */
    fun title(source: String, place: String): String =
        listOf(source.trim().ifEmpty { "Highlight" }, place.trim()).filter { it.isNotEmpty() }.joinToString(" ")

    /** One highlight as a document of its own. */
    fun doc(source: HighlightSource, h: Highlight, place: String, app: String = Brand.app.title): ExportDoc = ExportDoc(
        title = source.title.trim().ifEmpty { "Highlight" },
        author = source.author,
        url = source.url,
        kind = "highlight",
        app = app,
        highlights = listOf(ExportDoc.Mark.of(h, place = place)),
        tags = h.tags,
    )

    /** The text rows for one highlight, in a group of their own. Ids start with "hl1-" so an app's rows never clash. */
    fun options(source: HighlightSource, h: Highlight, place: String, group: String = "Text"): List<ExportOption> {
        val d = doc(source, h, place)
        val name = title(source.title, place)
        return listOf(
            ExportOption.markdown(d, id = "hl1-md", about = "For Obsidian, with its note, tags and source", group = group),
            ExportOption.pdf(d, id = "hl1-pdf", about = "One page to print or send", group = group, pictures = null),
            ExportOption.html(d, id = "hl1-html", about = "Opens in any browser", group = group, pictures = null),
            ExportOption.plain(d, id = "hl1-txt", about = "Just the words and where they are from", group = group),
        ).map { named(it, name) }
    }

    /** [o] saved as [name] instead of its document's title. */
    fun named(o: ExportOption, name: String): ExportOption =
        ExportOption(o.id, o.label, o.about, o.icon, o.ext, o.mime, o.size, name, o.group, o.measure, o.action, o.measureLine, o.write)
}
