package app.obsi.core.doc

import java.io.File

/**
 * Turns a PDF into the HTML a text view shows, and plain text into paragraphs. ObsiRead and ObsiLearn
 * both build a PDF's text this way, so its words are numbered the same as [PdfWords] finds them on the
 * pages.
 */
object PdfHtml {
    /**
     * The PDF's text as HTML, one part per page, pictures where they sit on the page. Null when the phone
     * cannot read PDF text, or when the PDF has almost no text (a scan): then the pages are the only way
     * to show it. [pics] is the folder its pictures are kept in, or null for text only; [folder] names the
     * folder for this PDF inside it.
     *
     * With [clean], text printed on page after page ([PdfClean]) is left out. Without it, each page starts
     * with a "Page 2" heading.
     */
    fun article(pdf: File, pics: File?, clean: Boolean = true, folder: String = PdfPictures.folderFor(pdf)): String? {
        val pages = PdfTextDoc.lines(pdf) ?: return null
        val chars = pages.sumOf { p -> p.sumOf { it.length } }
        if (pages.isEmpty() || chars < 60 * pages.size) return null
        val found = pics?.let { runCatching { PdfPictures.find(pdf, it, folder) }.getOrNull() }.orEmpty()
        return build(pages, found, clean) { "<img src=\"" + android.net.Uri.fromFile(it.file) + "\">" }
    }

    /** The HTML for [pages] of lines, with [found] pictures drawn by [img]. */
    fun build(pages: List<List<String>>, found: List<PdfPictures.Picture>, clean: Boolean, img: (PdfPictures.Picture) -> String): String {
        val repeated = if (clean) PdfClean.repeated(pages) else emptySet()
        return buildString {
            val part = StringBuilder()
            fun flush() { append(paragraphs(part.toString(), joinLines = true)); part.setLength(0) }
            pages.forEachIndexed { i, lines ->
                if (pages.size > 1 && !clean) { flush(); append("<h6>Page ${i + 1}</h6>") }
                // Each picture goes in before the line under it, so it sits where it is on the page.
                val left = found.filter { it.page == i }.sortedBy { it.line }.toMutableList()
                var pageStart = true
                lines.forEachIndexed { n, text ->
                    while (left.isNotEmpty() && left.first().line <= n) { flush(); append(img(left.removeAt(0))) }
                    if (PdfClean.key(text) in repeated) return@forEachIndexed
                    // Over a page break, text is joined only when the new page goes on mid-sentence (a small letter).
                    if (pageStart && text.trim().firstOrNull()?.isLowerCase() != true) flush()
                    pageStart = false
                    part.append(text).append('\n')
                }
                if (left.isNotEmpty()) { flush(); left.forEach { append(img(it)) } }
            }
            flush()
        }
    }

    private val item = Regex("""^([•●▪◦‣\-–*]|\d{1,3}[.)])\s+""")

    /**
     * Plain text as paragraphs. A blank line starts a new one. With [joinLines] (PDF text), lines that run
     * on are joined, and a word broken with a hyphen at the end of a line is put back together.
     */
    fun paragraphs(text: String, joinLines: Boolean = false): String {
        val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n').map { it.trimEnd() }
        val out = StringBuilder()
        val para = StringBuilder()
        val longest = lines.map { it.trim().length }.sorted().let { if (it.isEmpty()) 0 else it[(it.size * 0.8).toInt().coerceAtMost(it.lastIndex)] }
        fun flush() {
            val t = para.toString().trim()
            if (t.isNotEmpty()) {
                val bullet = item.find(t)
                if (bullet != null) out.append("<ul><li>").append(DocHtml.esc(t.substring(bullet.range.last + 1))).append("</li></ul>")
                else out.append("<p>").append(DocHtml.esc(t)).append("</p>")
            }
            para.setLength(0)
        }
        for (raw in lines) {
            val line = raw.trim()
            if (line.isEmpty()) { flush(); continue }
            if (item.containsMatchIn(line)) flush()
            if (!joinLines) {
                if (para.isNotEmpty()) para.append(' ')
                para.append(line)
                continue
            }
            if (para.isEmpty()) para.append(line)
            else if (para.endsWith("-") && line.firstOrNull()?.isLowerCase() == true) { para.setLength(para.length - 1); para.append(line) }
            else { para.append(' ').append(line) }
            // A short line that ends a sentence ends the paragraph.
            if (line.length < longest * 0.7 && line.last() in ".!?:\"”") flush()
        }
        flush()
        return out.toString()
    }
}
