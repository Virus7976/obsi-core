package app.obsi.core.export

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.SpannableString
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.BackgroundColorSpan
import app.obsi.core.data.HighlightColors
import app.obsi.core.data.PdfStyle
import java.io.OutputStream

/**
 * Writes an [ExportDoc] as a PDF with the phone's own PDF maker: a cover page when there is a cover, the title and
 * byline, the body (paragraphs with their highlights in colour, headings that never sit alone at a page foot, quotes
 * with a bar, lists, pictures scaled to the page, code), then the highlights with a bar in each one's colour and the
 * note under it, and page numbers. The look comes from the same [PdfStyle] as the older highlight exports (page size,
 * serif or sans, text size). Android only.
 *
 * ```
 * ExportOption.pdf(doc)                     // the sheet row
 * ExportPdf.write(doc, out, PdfStyle(page = PdfStyle.Page.A5))
 * ```
 */
object ExportPdf {
    /**
     * Writes [doc] to [out]. [progress] goes from 0 to 1 by blocks drawn. [out] is left open. Throws only on a write
     * error; a picture that will not decode is skipped.
     */
    fun write(doc: ExportDoc, out: OutputStream, style: PdfStyle = PdfStyle(), progress: (Float) -> Unit = {}) {
        val pdf = PdfDocument()
        try {
            val p = Pages(pdf, style, doc)
            doc.cover?.let { p.coverPage(it) }
            p.titleBlock()
            val total = (doc.blocks.size + doc.highlights.size).coerceAtLeast(1)
            var done = 0
            doc.blocks.forEach { p.block(it); done++; if (done % 20 == 0) progress(done.toFloat() / total) }
            if (doc.highlights.isNotEmpty()) {
                p.heading(if (doc.blocks.isEmpty()) "" else "Highlights", 2)
                doc.highlights.forEach { p.mark(it); done++; if (done % 20 == 0) progress(done.toFloat() / total) }
            }
            p.finish()
            pdf.writeTo(out)
            progress(1f)
        } finally {
            pdf.close()
        }
    }

    private class Pages(val pdf: PdfDocument, val st: PdfStyle, val doc: ExportDoc) {
        val pg = st.page
        val base = st.size.pt
        val face: Typeface = if (st.font == PdfStyle.Font.Serif) Typeface.SERIF else Typeface.SANS_SERIF
        val sans: Typeface = Typeface.SANS_SERIF
        val left = pg.margin
        val width = pg.w - pg.margin * 2
        val top = pg.margin
        val bottom = pg.h - pg.margin - base * 1.8f
        var number = 0
        var page: PdfDocument.Page? = null
        var y = 0f

        val ink = Color.rgb(0x1D, 0x1B, 0x19)
        val grey = Color.rgb(0x6B, 0x66, 0x60)
        val rule = Color.rgb(0xDD, 0xD8, 0xD0)

        fun paint(size: Float, color: Int = ink, style: Int = Typeface.NORMAL, tf: Typeface = face) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size
            this.color = color
            typeface = Typeface.create(tf, style)
        }

        val canvas: Canvas get() = page?.canvas ?: newPage()

        fun newPage(): Canvas {
            page?.let { footer(it.canvas); pdf.finishPage(it) }
            number++
            val p = pdf.startPage(PdfDocument.PageInfo.Builder(pg.w, pg.h, number).create())
            page = p
            y = top
            return p.canvas
        }

        fun footer(c: Canvas) {
            if (!st.pageNumbers || number <= 0) return
            val p = paint(base * 0.75f, grey, tf = sans).apply { textAlign = Paint.Align.CENTER }
            c.drawText(number.toString(), pg.w / 2f, pg.h - pg.margin / 2f, p)
        }

        fun finish() {
            if (page == null) newPage()
            page?.let { footer(it.canvas); pdf.finishPage(it) }
            page = null
        }

        fun layout(text: CharSequence, p: TextPaint, w: Float): StaticLayout =
            StaticLayout.Builder.obtain(text, 0, text.length, p, w.toInt().coerceAtLeast(10))
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(0f, 1.18f)
                .setIncludePad(false)
                .build()

        /**
         * Draws [text] line by line, starting a new page where the next line does not fit. [keep] asks for that much
         * room below the first line (so a heading is never last on a page). [bar] paints a coloured bar beside it.
         */
        fun text(text: CharSequence, p: TextPaint, indent: Float = 0f, gapAfter: Float = 0f, keep: Float = 0f, bar: Int? = null) {
            if (text.isEmpty()) { y += gapAfter; return }
            val l = layout(text, p, width - indent)
            if (page == null) newPage()
            var c = canvas
            for (i in 0 until l.lineCount) {
                val h = (l.getLineBottom(i) - l.getLineTop(i)).toFloat()
                val need = if (i == 0) h + keep else h
                if (y + need > bottom && y > top + 1f) { c = newPage() }
                bar?.let { color -> c.drawRect(left, y, left + 3f, y + h, Paint().apply { this.color = color }) }
                c.save()
                c.translate(left + indent, y - l.getLineTop(i))
                // One line of the layout at a time, clipped to its own band, keeps the span backgrounds.
                c.clipRect(0f, l.getLineTop(i).toFloat(), width - indent, l.getLineBottom(i).toFloat())
                l.draw(c)
                c.restore()
                y += h
            }
            y += gapAfter
        }

        fun coverPage(pic: ExportDoc.Picture) {
            val bmp = decode(pic.bytes, pg.w * 2) ?: return
            val c = newPage()
            val room = RectF(left, top, left + width, pg.h - pg.margin)
            val scale = minOf(room.width() / bmp.width, room.height() / bmp.height)
            val w = bmp.width * scale
            val h = bmp.height * scale
            val dst = RectF(room.centerX() - w / 2, room.centerY() - h / 2, room.centerX() + w / 2, room.centerY() + h / 2)
            c.drawBitmap(bmp, null, dst, Paint(Paint.FILTER_BITMAP_FLAG))
            bmp.recycle()
            // The title starts on its own page.
            page?.let { pdf.finishPage(it) }
            page = null
        }

        fun titleBlock() {
            text(doc.shownTitle, paint(base * 2.1f, ink, Typeface.BOLD), gapAfter = base * 0.4f)
            val by = listOf(doc.author, doc.site, if (doc.date > 0) ExportDoc.day(doc.date) else "").filter { it.isNotBlank() }
            if (by.isNotEmpty()) text(by.joinToString(" · "), paint(base * 0.85f, grey, tf = sans), gapAfter = base * 0.2f)
            if (doc.url.isNotBlank()) text(doc.url, paint(base * 0.75f, grey, tf = sans), gapAfter = base * 0.2f)
            y += base * 0.6f
            canvas.drawRect(left, y, left + width, y + 0.7f, Paint().apply { color = rule })
            y += base * 1.2f
            if (doc.summary.isNotBlank()) text(doc.summary.trim(), paint(base * 1.02f, grey, Typeface.ITALIC), gapAfter = base * 1f)
        }

        fun heading(t: String, level: Int) {
            if (t.isBlank()) { y += base; return }
            val size = when (level.coerceIn(1, 6)) { 1 -> 1.6f; 2 -> 1.35f; 3 -> 1.15f; else -> 1.02f }
            y += base * 1.1f
            text(t.trim(), paint(base * size, ink, Typeface.BOLD, sans), gapAfter = base * 0.45f, keep = base * 4)
        }

        fun block(b: ExportDoc.Block) {
            when (b) {
                is ExportDoc.Block.Heading -> heading(b.text, b.level)
                is ExportDoc.Block.Para -> {
                    val stamp = b.at?.let { ExportNames.clock(it) + "  " }.orEmpty()
                    val words = stamp + b.text.trim()
                    val s = SpannableString(words)
                    ExportDoc.fitSpans(b.text.trim(), b.spans.map { it.copy(start = it.start - lead(b.text), end = it.end - lead(b.text)) }).forEach { sp ->
                        val c = ExportDoc.argb(sp.color).toInt()
                        s.setSpan(BackgroundColorSpan(Color.argb(110, Color.red(c), Color.green(c), Color.blue(c))), stamp.length + sp.start, stamp.length + sp.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    if (stamp.isNotEmpty()) s.setSpan(android.text.style.ForegroundColorSpan(grey), 0, stamp.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    text(s, paint(base), gapAfter = base * 0.75f)
                }
                is ExportDoc.Block.Quote -> {
                    y += base * 0.2f
                    text(b.text.trim(), paint(base, grey, Typeface.ITALIC), indent = 14f, gapAfter = base * 0.8f, bar = rule)
                }
                is ExportDoc.Block.Bullet -> {
                    val mark = if (b.number != null) "${b.number}.  " else "•  "
                    text(mark + b.text.trim(), paint(base), indent = 6f, gapAfter = base * 0.35f)
                }
                is ExportDoc.Block.Image -> image(b)
                is ExportDoc.Block.Code -> text(b.text, paint(base * 0.82f, ink, tf = Typeface.MONOSPACE), indent = 8f, gapAfter = base * 0.8f, bar = rule)
                ExportDoc.Block.Rule -> {
                    y += base * 0.8f
                    if (page == null) newPage()
                    canvas.drawRect(left + width * 0.35f, y, left + width * 0.65f, y + 0.7f, Paint().apply { color = rule })
                    y += base * 1.4f
                }
            }
        }

        /** How many spaces a paragraph starts with, so spans still line up once it is trimmed. */
        fun lead(s: String) = s.length - s.trimStart().length

        fun image(b: ExportDoc.Block.Image) {
            val pic = b.picture
            val bmp = pic?.let { decode(it.bytes, (width * 2).toInt()) }
            if (bmp == null) {
                if (b.caption.isNotBlank()) text(b.caption, paint(base * 0.8f, grey, tf = sans), gapAfter = base * 0.8f)
                return
            }
            if (page == null) newPage()
            val maxH = (bottom - top) * 0.6f
            val scale = minOf(width / bmp.width, maxH / bmp.height, 1.5f)
            val w = bmp.width * scale
            val h = bmp.height * scale
            if (y + h > bottom) newPage()
            val x = left + (width - w) / 2
            canvas.drawBitmap(bmp, Rect(0, 0, bmp.width, bmp.height), RectF(x, y, x + w, y + h), Paint(Paint.FILTER_BITMAP_FLAG))
            bmp.recycle()
            y += h + base * 0.4f
            if (b.caption.isNotBlank()) text(b.caption, paint(base * 0.78f, grey, tf = sans).apply { textAlign = Paint.Align.LEFT }, gapAfter = base * 0.6f)
            y += base * 0.4f
        }

        fun mark(m: ExportDoc.Mark) {
            y += base * 0.35f
            val color = if (st.colours) ExportDoc.argb(m.color).toInt() else rule
            text(m.text.trim(), paint(base), indent = 14f, gapAfter = base * 0.3f, bar = color, keep = base * 2)
            if (m.note.isNotBlank()) text(m.note.trim(), paint(base * 0.95f, ink, Typeface.ITALIC), indent = 14f, gapAfter = base * 0.3f)
            val foot = listOfNotNull(
                HighlightColors.getOrNull(m.color)?.name?.takeIf { st.colours },
                m.at?.let { ExportNames.clock(it) } ?: m.place.takeIf { it.isNotBlank() },
                ExportDoc.cleanTags(m.tags).takeIf { it.isNotEmpty() }?.joinToString(" ") { "#$it" },
            )
            if (foot.isNotEmpty()) text(foot.joinToString(" · "), paint(base * 0.75f, grey, tf = sans), indent = 14f, gapAfter = base * 0.6f)
            else y += base * 0.4f
        }

        /** A picture no wider than [maxW] pixels, read at a smaller size first so a huge one never runs out of memory. */
        fun decode(bytes: ByteArray, maxW: Int): Bitmap? = runCatching {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
            if (o.outWidth <= 0) return null
            var sample = 1
            while (o.outWidth / (sample * 2) >= maxW) sample *= 2
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        }.getOrNull()
    }
}
