package app.obsi.core.export

import app.obsi.core.data.HighlightColors
import java.io.OutputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Writes an [ExportDoc] as a real EPUB 3 e-book: a cover page when the doc has a cover, a title page, one chapter per
 * top heading, a Highlights chapter at the end, a table of contents (the EPUB 3 nav page and the older `toc.ncx`,
 * so old readers list it too), the pictures inside the book, and one calm style sheet. Opens in Apple Books, Google
 * Play Books, KOReader, Moon+ Reader, Calibre and ObsiRead. Pure Kotlin, tested on the computer.
 *
 * ```
 * ExportOption.epub(doc)   // the sheet row; or by hand:
 * ExportEpub.write(doc, out)
 * ```
 */
object ExportEpub {
    /** A chapter: its title for the table of contents, and its blocks. */
    private class Part(val title: String, val blocks: List<ExportDoc.Block>)

    /**
     * Writes [doc] to [out] as an EPUB. [out] is left open (close it yourself). [progress] goes from 0 to 1 as the
     * chapters are written. Pictures with no bytes (web pictures not fetched with [ExportDoc.withPictures]) are left
     * out, with their caption kept.
     */
    /** A doc property that seeds the book's identifier in place of its address and author. */
    const val ID_SEED = "epub-id"

    /** A doc property marking the book as an analysis of one item (its key), written to the OPF as `obsi:analysis`. */
    const val ANALYSIS = "obsi-analysis"

    fun write(doc: ExportDoc, out: OutputStream, progress: (Float) -> Unit = {}) {
        val zip = ZipOutputStream(out)
        // The first entry must be "mimetype", stored, not compressed, so readers know what the file is.
        val mt = "application/epub+zip".toByteArray(Charsets.US_ASCII)
        zip.putNextEntry(ZipEntry("mimetype").apply {
            method = ZipEntry.STORED; size = mt.size.toLong(); compressedSize = mt.size.toLong()
            crc = CRC32().apply { update(mt) }.value
        })
        zip.write(mt)
        zip.closeEntry()
        fun put(name: String, text: String) { zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray(Charsets.UTF_8)); zip.closeEntry() }
        fun putBytes(name: String, b: ByteArray) {
            // Pictures are compressed already: stored, so the zip does not waste time on them.
            zip.putNextEntry(ZipEntry(name).apply {
                method = ZipEntry.STORED; size = b.size.toLong(); compressedSize = b.size.toLong(); crc = CRC32().apply { update(b) }.value
            })
            zip.write(b); zip.closeEntry()
        }

        put("META-INF/container.xml", """<?xml version="1.0" encoding="UTF-8"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
<rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
</container>
""")

        // Pictures: each one with bytes gets a file and a name in the manifest.
        val pictures = LinkedHashMap<ExportDoc.Block.Image, String>()
        doc.blocks.filterIsInstance<ExportDoc.Block.Image>().filter { it.picture != null }.forEachIndexed { i, img ->
            pictures[img] = "images/p${i + 1}.${img.picture!!.ext}"
        }
        val coverName = doc.cover?.let { "images/cover.${it.ext}" }

        val parts = split(doc)
        val lang = doc.language.ifBlank { "en" }
        val title = doc.shownTitle
        val files = ArrayList<Pair<String, String>>() // file name to title, in reading order

        if (coverName != null) {
            put("OEBPS/cover.xhtml", page(lang, title, "<div class=\"cover\"><img src=\"$coverName\" alt=\"${x(title)}\"/></div>", "cover"))
        }
        put("OEBPS/title.xhtml", page(lang, title, titlePage(doc), "title"))
        files += "title.xhtml" to title
        parts.forEachIndexed { i, p ->
            val name = "c${i + 1}.xhtml"
            put("OEBPS/$name", page(lang, p.title, body(doc, p, pictures)))
            files += name to p.title
            progress((i + 1f) / (parts.size + 2))
        }
        if (doc.highlights.isNotEmpty()) {
            put("OEBPS/highlights.xhtml", page(lang, "Highlights", highlightsPage(doc)))
            files += "highlights.xhtml" to "Highlights"
        }

        put("OEBPS/style.css", css())
        put("OEBPS/nav.xhtml", nav(lang, title, files, coverName != null))
        put("OEBPS/toc.ncx", ncx(id(doc), title, files))
        doc.cover?.let { putBytes("OEBPS/$coverName", it.bytes) }
        pictures.forEach { (img, name) -> putBytes("OEBPS/$name", img.picture!!.bytes) }
        put("OEBPS/content.opf", opf(doc, files, coverName, pictures.values.toList()))
        zip.finish()
        progress(1f)
    }

    /** The doc split into chapters at its top headings. Words before the first heading are the first chapter. */
    private fun split(doc: ExportDoc): List<Part> {
        if (doc.blocks.isEmpty()) return emptyList()
        val heads = doc.blocks.filterIsInstance<ExportDoc.Block.Heading>()
        // Split at the biggest heading the doc uses, if it uses it more than once; one chapter otherwise.
        val top = heads.minOfOrNull { it.level }
        val splitAt = top?.takeIf { lvl -> heads.count { it.level == lvl } >= 2 }
        if (splitAt == null) return listOf(Part(doc.shownTitle, doc.blocks))
        val out = ArrayList<Part>()
        var name = doc.shownTitle
        var cur = ArrayList<ExportDoc.Block>()
        doc.blocks.forEach { b ->
            if (b is ExportDoc.Block.Heading && b.level == splitAt) {
                if (cur.isNotEmpty()) out += Part(name, cur)
                name = b.text.trim().ifEmpty { "Chapter ${out.size + 1}" }
                cur = arrayListOf(b)
            } else cur += b
        }
        if (cur.isNotEmpty()) out += Part(name, cur)
        return out
    }

    private fun titlePage(doc: ExportDoc) = buildString {
        append("<section class=\"titlepage\" epub:type=\"titlepage\">")
        append("<h1>").append(x(doc.shownTitle)).append("</h1>")
        if (doc.author.isNotBlank()) append("<p class=\"author\">").append(x(doc.author)).append("</p>")
        val by = listOf(doc.site, if (doc.date > 0) ExportDoc.day(doc.date) else "").filter { it.isNotBlank() }
        if (by.isNotEmpty()) append("<p class=\"by\">").append(by.joinToString(" · ") { x(it) }).append("</p>")
        if (doc.url.isNotBlank()) append("<p class=\"by\"><a href=\"").append(xa(doc.url)).append("\">").append(x(doc.url.take(80))).append("</a></p>")
        if (doc.summary.isNotBlank()) append("<p class=\"summary\">").append(xBr(doc.summary)).append("</p>")
        val tags = ExportDoc.cleanTags(doc.tags)
        if (tags.isNotEmpty()) append("<p class=\"by\">").append(tags.joinToString(" ") { "#" + x(it) }).append("</p>")
        append("<p class=\"made\">").append(x(if (doc.app.isNotBlank()) "Made with ${doc.app}" else "Made with Obsi")).append("</p>")
        append("</section>")
    }

    private fun body(doc: ExportDoc, p: Part, pictures: Map<ExportDoc.Block.Image, String>) = buildString {
        var list: String? = null
        fun close() { list?.let { append("</").append(it).append(">") }; list = null }
        p.blocks.forEach { b ->
            if (b !is ExportDoc.Block.Bullet) close()
            when (b) {
                is ExportDoc.Block.Heading -> { val l = b.level.coerceIn(1, 6); append("<h$l>").append(x(b.text)).append("</h$l>") }
                is ExportDoc.Block.Para -> {
                    append("<p>")
                    b.at?.let { t ->
                        val href = doc.timeLink?.invoke(t).orEmpty()
                        if (href.isNotBlank()) append("<a class=\"t\" href=\"").append(xa(href)).append("\">").append(ExportNames.clock(t)).append("</a> ")
                        else append("<span class=\"t\">").append(ExportNames.clock(t)).append("</span> ")
                    }
                    if (b.who != null && b.named) append("<b>").append(x(b.who)).append(":</b> ")
                    append(spans(b.text, b.spans)).append("</p>")
                }
                is ExportDoc.Block.Quote -> append("<blockquote><p>").append(xBr(b.text)).append("</p></blockquote>")
                is ExportDoc.Block.Bullet -> {
                    val want = if (b.number != null) "ol" else "ul"
                    if (list != want) { close(); append("<$want>"); list = want }
                    append("<li>").append(xBr(b.text))
                    b.links.forEach { (label, href) -> append(" <a class=\"t\" href=\"").append(xa(href)).append("\">").append(x(label)).append("</a>") }
                    append("</li>")
                }
                is ExportDoc.Block.Image -> {
                    val name = pictures[b]
                    if (name != null) {
                        append("<figure><img src=\"").append(name).append("\" alt=\"").append(xa(b.alt)).append("\"/>")
                        if (b.caption.isNotBlank()) append("<figcaption>").append(x(b.caption)).append("</figcaption>")
                        append("</figure>")
                    } else if (b.caption.isNotBlank()) append("<p class=\"caption\">").append(x(b.caption)).append("</p>")
                }
                is ExportDoc.Block.Code -> append("<pre>").append(x(b.text)).append("</pre>")
                ExportDoc.Block.Rule -> append("<hr/>")
            }
            append('\n')
        }
        close()
    }

    private fun spans(text: String, spans: List<ExportDoc.Span>): String {
        val clean = ExportDoc.fitSpans(text, spans)
        if (clean.isEmpty()) return xBr(text)
        val sb = StringBuilder()
        var at = 0
        clean.forEach { s ->
            sb.append(xBr(text.substring(at, s.start)))
            sb.append("<mark class=\"c").append(s.color.coerceIn(0, HighlightColors.lastIndex)).append("\">")
                .append(xBr(text.substring(s.start, s.end))).append("</mark>")
            at = s.end
        }
        sb.append(xBr(text.substring(at)))
        return sb.toString()
    }

    private fun highlightsPage(doc: ExportDoc) = buildString {
        append("<h1>Highlights</h1>\n")
        doc.highlights.forEach { m ->
            append("<blockquote class=\"hl b").append(m.color.coerceIn(0, HighlightColors.lastIndex)).append("\"")
            ExportDoc.blockId(m.id)?.let { append(" id=\"").append(it).append("\"") }
            append("><p>").append(xBr(m.text)).append("</p>")
            if (m.note.isNotBlank()) append("<p class=\"note\">").append(xBr(m.note)).append("</p>")
            val foot = listOfNotNull(
                HighlightColors.getOrNull(m.color)?.name,
                m.at?.let { ExportNames.clock(it) } ?: m.place.takeIf { it.isNotBlank() },
                ExportDoc.cleanTags(m.tags).takeIf { it.isNotEmpty() }?.joinToString(" ") { "#$it" },
            )
            if (foot.isNotEmpty()) append("<p class=\"foot\">").append(x(foot.joinToString(" · "))).append("</p>")
            append("</blockquote>\n")
        }
    }

    private fun page(lang: String, title: String, body: String, type: String = "") = """<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE html>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="${xa(lang)}" lang="${xa(lang)}">
<head><meta charset="UTF-8"/><title>${x(title)}</title><link rel="stylesheet" type="text/css" href="style.css"/></head>
<body${if (type.isNotEmpty()) " epub:type=\"$type\"" else ""}>
$body
</body>
</html>
"""

    private fun nav(lang: String, title: String, files: List<Pair<String, String>>, cover: Boolean) = page(
        lang, title,
        buildString {
            append("<nav epub:type=\"toc\" id=\"toc\"><h1>Contents</h1><ol>")
            files.forEach { (f, t) -> append("<li><a href=\"").append(f).append("\">").append(x(t)).append("</a></li>") }
            append("</ol></nav>\n<nav epub:type=\"landmarks\" hidden=\"hidden\"><ol>")
            if (cover) append("<li><a epub:type=\"cover\" href=\"cover.xhtml\">Cover</a></li>")
            append("<li><a epub:type=\"titlepage\" href=\"title.xhtml\">Title page</a></li>")
            files.getOrNull(1)?.let { append("<li><a epub:type=\"bodymatter\" href=\"").append(it.first).append("\">Start</a></li>") }
            append("</ol></nav>")
        },
    )

    private fun ncx(uid: String, title: String, files: List<Pair<String, String>>) = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<ncx xmlns=\"http://www.daisy.org/z3986/2005/ncx/\" version=\"2005-1\">\n")
        append("<head><meta name=\"dtb:uid\" content=\"").append(xa(uid)).append("\"/><meta name=\"dtb:depth\" content=\"1\"/>")
        append("<meta name=\"dtb:totalPageCount\" content=\"0\"/><meta name=\"dtb:maxPageNumber\" content=\"0\"/></head>\n")
        append("<docTitle><text>").append(x(title)).append("</text></docTitle>\n<navMap>\n")
        files.forEachIndexed { i, (f, t) ->
            append("<navPoint id=\"n").append(i + 1).append("\" playOrder=\"").append(i + 1).append("\"><navLabel><text>")
                .append(x(t)).append("</text></navLabel><content src=\"").append(f).append("\"/></navPoint>\n")
        }
        append("</navMap>\n</ncx>\n")
    }

    private fun opf(doc: ExportDoc, files: List<Pair<String, String>>, cover: String?, pictures: List<String>) = buildString {
        val modified = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date())
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        append("<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\" unique-identifier=\"uid\" xml:lang=\"").append(xa(doc.language.ifBlank { "en" })).append("\">\n")
        append("<metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\">\n")
        append("<dc:identifier id=\"uid\">").append(x(id(doc))).append("</dc:identifier>\n")
        append("<dc:title>").append(x(doc.shownTitle)).append("</dc:title>\n")
        if (doc.author.isNotBlank()) append("<dc:creator>").append(x(doc.author)).append("</dc:creator>\n")
        append("<dc:language>").append(x(doc.language.ifBlank { "en" })).append("</dc:language>\n")
        if (doc.site.isNotBlank()) append("<dc:publisher>").append(x(doc.site)).append("</dc:publisher>\n")
        if (doc.date > 0) append("<dc:date>").append(ExportDoc.day(doc.date)).append("</dc:date>\n")
        if (doc.url.isNotBlank()) append("<dc:source>").append(x(doc.url)).append("</dc:source>\n")
        if (doc.summary.isNotBlank()) append("<dc:description>").append(x(doc.summary)).append("</dc:description>\n")
        ExportDoc.cleanTags(doc.tags).forEach { append("<dc:subject>").append(x(it)).append("</dc:subject>\n") }
        append("<meta property=\"dcterms:modified\">").append(modified).append("</meta>\n")
        if (cover != null) append("<meta name=\"cover\" content=\"cover-image\"/>\n")
        doc.properties[ANALYSIS]?.let { append("<meta name=\"obsi:analysis\" content=\"").append(xa(it)).append("\"/>\n") }
        append("</metadata>\n<manifest>\n")
        append("<item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>\n")
        append("<item id=\"ncx\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/>\n")
        append("<item id=\"css\" href=\"style.css\" media-type=\"text/css\"/>\n")
        if (cover != null) {
            append("<item id=\"cover-image\" href=\"").append(cover).append("\" media-type=\"").append(ExportNames.mime(cover.substringAfterLast('.'))).append("\" properties=\"cover-image\"/>\n")
            append("<item id=\"cover\" href=\"cover.xhtml\" media-type=\"application/xhtml+xml\"/>\n")
        }
        files.forEachIndexed { i, (f, _) -> append("<item id=\"f").append(i).append("\" href=\"").append(f).append("\" media-type=\"application/xhtml+xml\"/>\n") }
        pictures.forEachIndexed { i, p -> append("<item id=\"img").append(i + 1).append("\" href=\"").append(p).append("\" media-type=\"").append(ExportNames.mime(p.substringAfterLast('.'))).append("\"/>\n") }
        append("</manifest>\n<spine toc=\"ncx\">\n")
        if (cover != null) append("<itemref idref=\"cover\" linear=\"yes\"/>\n")
        files.indices.forEach { i -> append("<itemref idref=\"f").append(i).append("\"/>\n") }
        append("</spine>\n</package>\n")
    }

    /** A stable id for the book, so a second export of the same thing is the same book to a reader app. */
    private fun id(doc: ExportDoc): String {
        // A doc may name its own seed (an analysis book, by its item), so a new edition replaces the old one in a reader.
        val seed = doc.properties[ID_SEED]?.ifBlank { null } ?: (doc.url.ifBlank { doc.shownTitle } + "|" + doc.author)
        return uuid(seed)
    }

    /** The `urn:uuid:` a book made from [seed] gets: the same seed, the same id. */
    fun uuid(seed: String): String {
        val h = MessageDigest.getInstance("SHA-1").digest(seed.toByteArray())
        val hex = h.joinToString("") { "%02x".format(it) }
        return "urn:uuid:${hex.substring(0, 8)}-${hex.substring(8, 12)}-5${hex.substring(13, 16)}-a${hex.substring(17, 20)}-${hex.substring(20, 32)}"
    }

    private fun css() = buildString {
        append(
            """body{font-family:serif;line-height:1.55;margin:0 4%;text-align:left}
h1,h2,h3,h4,h5,h6{font-family:sans-serif;line-height:1.25;margin:1.6em 0 .5em;page-break-after:avoid}
h1{font-size:1.6em}h2{font-size:1.3em}h3{font-size:1.1em}
p{margin:0 0 .9em}
blockquote{margin:1em 0 1em .4em;padding-left:1em;border-left:3px solid #bbb}
figure{margin:1.2em 0;text-align:center;page-break-inside:avoid}
img{max-width:100%;height:auto}
figcaption,.caption{font-size:.85em;color:#666;font-family:sans-serif}
pre{white-space:pre-wrap;font-family:monospace;font-size:.85em;background:#f3f1ec;padding:.6em;border-radius:4px}
hr{border:0;border-top:1px solid #ccc;margin:2em 20%}
.t{font-family:sans-serif;font-size:.75em;color:#888;text-decoration:none}
.cover{text-align:center;margin:0;padding:0}
.cover img{max-height:95vh}
.titlepage{text-align:center;margin-top:20%}
.titlepage h1{font-size:2em;margin-bottom:.3em}
.author{font-size:1.2em;font-style:italic}
.by{font-family:sans-serif;font-size:.85em;color:#666}
.summary{text-align:left;margin-top:2em}
.made{font-family:sans-serif;font-size:.75em;color:#999;margin-top:3em}
blockquote.hl{border-left-width:4px;border-left-style:solid;padding:.2em 0 .2em .9em;margin:1.2em 0;page-break-inside:avoid}
blockquote.hl p{margin:0 0 .4em}
.note{font-style:italic;color:#555}
.foot{font-family:sans-serif;font-size:.75em;color:#888}
"""
        )
        HighlightColors.forEachIndexed { i, c ->
            val r = (c.ui shr 16) and 0xFF; val g = (c.ui shr 8) and 0xFF; val b = c.ui and 0xFF
            append("mark.c$i{background-color:rgba($r,$g,$b,0.4);color:inherit}\n")
            append("blockquote.b$i{border-left-color:rgb($r,$g,$b)}\n")
        }
    }

    // ---- XML: escaped, and with the characters XML 1.0 forbids taken out (a stray control mark breaks a book) ----

    private val forbidden = Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F\\uFFFE\\uFFFF]")
    private fun x(s: String) = ExportDoc.esc(s.replace(forbidden, ""))
    private fun xa(s: String) = x(s).replace("\"", "&quot;")
    private fun xBr(s: String) = x(s.trim()).replace("\n", "<br/>")
}
