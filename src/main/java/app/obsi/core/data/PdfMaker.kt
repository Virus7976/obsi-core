package app.obsi.core.data

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import java.io.OutputStream

/** How a PDF looks. Each choice is one chip in the export sheet. */
data class PdfStyle(
    val page: Page = Page.A4,
    val font: Font = Font.Serif,
    val size: Size = Size.Medium,
    /** A coloured bar beside each highlight, in its colour. Off: grey, for a black and white printer. */
    val colours: Boolean = true,
    /** A number at the foot of each page. */
    val pageNumbers: Boolean = true,
) {
    /** Sizes in points (1/72 inch). */
    enum class Page(val label: String, val w: Int, val h: Int, val margin: Float) {
        A4("A4", 595, 842, 56f), Letter("Letter", 612, 792, 56f), A5("A5", 420, 595, 38f), Phone("Phone", 360, 640, 26f),
    }
    enum class Font(val label: String) { Serif("Serif"), Sans("Sans") }
    enum class Size(val label: String, val pt: Float) { Small("Small", 9.5f), Medium("Medium", 11f), Large("Large", 13.5f) }
}

/** Draws [Export.Block]s onto PDF pages, with page numbers. Android only: it uses the phone's PDF maker. */
object PdfMaker {
    fun write(blocks: List<Export.Block>, style: PdfStyle, out: OutputStream) {
        val doc = PdfDocument()
        try {
            Pages(doc, style).apply { blocks.forEach(::draw); finish() }
            doc.writeTo(out)
        } finally {
            doc.close()
        }
    }

    private class Pages(val doc: PdfDocument, val st: PdfStyle) {
        val pg = st.page
        val base = st.size.pt
        val face: Typeface = if (st.font == PdfStyle.Font.Serif) Typeface.SERIF else Typeface.SANS_SERIF
        val left = pg.margin
        val width = pg.w - pg.margin * 2
        val bottom = pg.h - pg.margin - base * 1.6f
        var number = 0
        var page: PdfDocument.Page? = null
        var y = 0f

        val ink = Color.rgb(0x22, 0x22, 0x22)
        val grey = Color.rgb(0x77, 0x77, 0x77)
        val rule = Color.rgb(0xDD, 0xDD, 0xDD)

        fun paint(size: Float, color: Int = ink, style: Int = Typeface.NORMAL) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size
            this.color = color
            typeface = Typeface.create(face, style)
        }

        val canvas: Canvas get() = page?.canvas ?: newPage()

        fun newPage(): Canvas {
            page?.let { footer(it.canvas); doc.finishPage(it) }
            number++
            val p = doc.startPage(PdfDocument.PageInfo.Builder(pg.w, pg.h, number).create())
            page = p
            y = pg.margin
            return p.canvas
        }

        fun footer(c: Canvas) {
            if (!st.pageNumbers) return
            val p = paint(base * 0.8f, grey)
            val t = number.toString()
            c.drawText(t, (pg.w - p.measureText(t)) / 2f, pg.h - pg.margin / 2f, p)
        }

        fun finish() {
            if (page == null) newPage()
            page?.let { footer(it.canvas); doc.finishPage(it) }
            page = null
        }

        /** Lays out [text] and draws it line by line, starting a new page when a line will not fit. */
        fun text(text: String, p: TextPaint, indent: Float = 0f, gapAfter: Float = 0f, keep: Float = 0f, bar: Int? = null) {
            if (text.isBlank()) return
            val w = (width - indent).toInt().coerceAtLeast(40)
            val layout = StaticLayout.Builder.obtain(text, 0, text.length, p, w)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(0f, 1.18f).setIncludePad(false).build()
            // A heading is kept with the start of what follows it.
            if (page == null || y + minOf(layout.height.toFloat(), base * 3) + keep > bottom) newPage()
            for (i in 0 until layout.lineCount) {
                val h = (layout.getLineBottom(i) - layout.getLineTop(i)).toFloat()
                if (y + h > bottom) newPage()
                val c = canvas
                if (bar != null) {
                    val bp = Paint().apply { color = bar }
                    c.drawRect(left, y, left + 3f, y + h, bp)
                }
                val start = layout.getLineStart(i)
                val end = layout.getLineEnd(i).let { e -> if (e > start && text[e - 1] == '\n') e - 1 else e }
                c.drawText(text, start, end, left + indent, y + (layout.getLineBaseline(i) - layout.getLineTop(i)), p)
                y += h
            }
            y += gapAfter
        }

        fun draw(b: Export.Block) {
            when (b) {
                is Export.Block.Title -> text(b.text, paint(base * 2f, ink, Typeface.BOLD), gapAfter = base * 0.3f)
                is Export.Block.Heading -> {
                    y += base * 1.2f
                    text(b.text, paint(base * 1.35f, ink, Typeface.BOLD), gapAfter = base * 0.2f, keep = base * 4)
                    canvas.drawRect(left, y, left + width, y + 0.6f, Paint().apply { color = rule })
                    y += base * 0.5f
                }
                is Export.Block.Meta -> text(b.text, paint(base * 0.8f, grey), indent = if (b.under) 12f else 0f, gapAfter = base * 0.7f)
                is Export.Block.Quote -> {
                    y += base * 0.3f
                    val color = if (st.colours) (b.color and 0xFFFFFFFF).toInt() else rule
                    text(b.text, paint(base), indent = 12f, gapAfter = base * 0.35f, bar = color)
                }
                is Export.Block.Note -> text(b.text, paint(base * 0.95f, ink, Typeface.ITALIC), indent = 12f, gapAfter = base * 0.3f)
                is Export.Block.Item -> {
                    val mark = when (b.done) { true -> "☑  "; false -> "☐  "; null -> "•  " }
                    text(mark + b.text, paint(base), gapAfter = if (b.detail.isBlank()) base * 0.5f else 1f)
                    if (b.detail.isNotBlank()) text(b.detail, paint(base * 0.8f, grey), indent = paint(base).measureText(mark), gapAfter = base * 0.5f)
                }
            }
        }
    }
}
