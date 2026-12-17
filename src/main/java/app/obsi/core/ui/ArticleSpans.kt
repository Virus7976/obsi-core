package app.obsi.core.ui

import app.obsi.core.*
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ShortText
import androidx.compose.material.icons.rounded.Subject
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.FormatColorReset
import app.obsi.core.data.*
import app.obsi.core.obsidian.*
import app.obsi.core.ui.*
import app.obsi.core.update.*
import app.obsi.core.link.*
import app.obsi.core.share.*
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.OvalShape
import android.os.SystemClock
import android.text.Selection
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.style.ForegroundColorSpan
import android.text.style.ReplacementSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.ActionMode
import android.view.GestureDetector
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.widget.ScrollView
import android.widget.TextView
import app.obsi.core.data.HighlightColors
import app.obsi.core.data.HighlightRun
import app.obsi.core.data.Highlights
import app.obsi.core.data.TranscriptDoc

// The spans that draw an article: spacing, quotes, comment threads, tables and pictures.
// They were at the end of TranscriptView.kt; they sit here so that file stays readable.

/**
 * Makes every line [total] pixels tall, with the spare room above the text instead of below it. The empty
 * line between two paragraphs is [blank] pixels tall, so the paragraph gap can be set apart from it.
 */
internal class SpaceAbove(private val total: Int, private val blank: Int = total) : android.text.style.LineHeightSpan {
    override fun chooseHeight(text: CharSequence, start: Int, end: Int, spanstartv: Int, lineHeight: Int, fm: android.graphics.Paint.FontMetricsInt) {
        // A line of a piece that is not shown yet has no height.
        if (text is Spanned && text.getSpans(start, minOf(end, start + 1), Waiting::class.java).any { text.getSpanStart(it) <= start && text.getSpanEnd(it) > start }) {
            fm.ascent = 0; fm.descent = 0; fm.top = 0; fm.bottom = 0
            return
        }
        if (end - start <= 1 && start < text.length && text[start] == '\n' && start > 0 && text[start - 1] == '\n') {
            fm.ascent = fm.descent - blank.coerceAtLeast(1)
            fm.top = fm.ascent
            fm.bottom = fm.descent
            return
        }
        val want = fm.descent - total
        if (want < fm.ascent) {
            fm.top -= fm.ascent - want
            fm.ascent = want
        }
    }
}

/**
 * Spans gathered for a new page, then handed to a SpannableStringBuilder in one go. Android's own Spannable
 * types look a span up by walking every span, so 100,000 spans (a whole Bible's verse numbers) took minutes.
 * Here a lookup is one step, and the builder copies them all and sorts once.
 */
internal class SpanBatch(private val text: String) : android.text.Spannable {
    private val spans = ArrayList<Any>()
    private val starts = ArrayList<Int>()
    private val ends = ArrayList<Int>()
    private val flags = ArrayList<Int>()
    private val index = java.util.IdentityHashMap<Any, Int>()

    override val length get() = text.length
    override fun get(index: Int) = text[index]
    override fun subSequence(startIndex: Int, endIndex: Int): CharSequence = text.subSequence(startIndex, endIndex)
    override fun toString() = text

    override fun setSpan(what: Any, start: Int, end: Int, flags: Int) {
        val at = index[what]
        if (at != null) { starts[at] = start; ends[at] = end; this.flags[at] = flags; return }
        index[what] = spans.size
        spans += what; starts += start; ends += end; this.flags += flags
    }

    override fun removeSpan(what: Any) {
        val at = index[what] ?: return
        starts[at] = -1; ends[at] = -1
    }

    @Suppress("UNCHECKED_CAST")
    override fun <T : Any?> getSpans(start: Int, end: Int, type: Class<T>?): Array<T> {
        val c = type ?: Any::class.java
        val out = ArrayList<Any>()
        for (i in spans.indices) {
            val s = starts[i]
            if (s < 0 || !c.isInstance(spans[i])) continue
            val e = ends[i]
            if (s <= end && e >= start) out += spans[i]
        }
        val arr = java.lang.reflect.Array.newInstance(c, out.size) as Array<T>
        out.forEachIndexed { i, o -> arr[i] = o as T }
        return arr
    }

    override fun getSpanStart(tag: Any) = index[tag]?.let { starts[it] } ?: -1
    override fun getSpanEnd(tag: Any) = index[tag]?.let { ends[it] } ?: -1
    override fun getSpanFlags(tag: Any) = index[tag]?.let { flags[it] } ?: 0
    override fun nextSpanTransition(start: Int, limit: Int, type: Class<*>?): Int {
        var next = limit
        for (i in spans.indices) {
            if (starts[i] < 0 || (type != null && !type.isInstance(spans[i]))) continue
            if (starts[i] in (start + 1) until next) next = starts[i]
            if (ends[i] in (start + 1) until next) next = ends[i]
        }
        return next
    }
}

/** The spans that make an article look like an article. */
internal object ArticleSpans {
    fun apply(
        sp: android.text.Spannable, styles: List<Styled>, images: Map<Int, android.graphics.Bitmap?>,
        imageWidth: Int, s: ReaderStyle, density: Float, urls: Map<Int, String> = emptyMap(),
    ) {
        val n = sp.length
        fun set(span: Any, a: Int, b: Int) { if (a in 0 until b && b <= n) sp.setSpan(span, a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        for (st in styles) {
            val a = st.range.first
            val b = st.range.last + 1
            when (st.kind) {
                "title" -> { set(StyleSpan(Typeface.BOLD), a, b); set(RelativeSizeSpan(1.55f), a, b) }
                "byline" -> { set(RelativeSizeSpan(0.78f), a, b); set(ForegroundColorSpan(s.mutedColor), a, b) }
                "heading" -> {
                    set(StyleSpan(Typeface.BOLD), a, b)
                    set(RelativeSizeSpan(when (st.level) { 1, 2 -> 1.32f; 3 -> 1.16f; else -> 1.04f }), a, b)
                }
                "em" -> set(StyleSpan(Typeface.ITALIC), a, b)
                "strong" -> set(StyleSpan(Typeface.BOLD), a, b)
                "code" -> { set(android.text.style.TypefaceSpan("monospace"), a, b); set(RelativeSizeSpan(0.86f), a, b) }
                "pre" -> {
                    set(android.text.style.TypefaceSpan("monospace"), a, b)
                    set(RelativeSizeSpan(0.82f), a, b)
                    set(QuoteBar(s.mutedColor, density, 0.35f), a, b)
                }
                // A quote: a thin quiet bar and softer text. No italics, no bright colour.
                "quote" -> { set(QuoteBar(s.mutedColor, density, 0.45f), a, b); set(ForegroundColorSpan(blend(s.textColor, s.mutedColor, 0.35f)), a, b) }
                // A comment: who and when, small and grey, with the name in its own colour.
                "cmeta" -> { set(RelativeSizeSpan(0.8f), a, b); set(ForegroundColorSpan(s.mutedColor), a, b) }
                "cauthor" -> { set(StyleSpan(Typeface.BOLD), a, b); set(ForegroundColorSpan(AuthorHues[st.level.mod(AuthorHues.size)]), a, b) }
                "thread" -> set(ThreadLines(st.level, s.mutedColor, density), a, b)
                "threadtop" -> set(ThreadTop(s.mutedColor, density), a, b)
                "bullet" -> set(ForegroundColorSpan(s.mutedColor), a, b)
                "caption" -> { set(RelativeSizeSpan(0.82f), a, b); set(ForegroundColorSpan(s.mutedColor), a, b) }
                "rule" -> { set(ForegroundColorSpan(s.mutedColor), a, b); set(android.text.style.AlignmentSpan.Standard(android.text.Layout.Alignment.ALIGN_CENTER), a, b) }
                "sup" -> { set(android.text.style.SuperscriptSpan(), a, b); set(RelativeSizeSpan(0.7f), a, b) }
                "sub" -> { set(android.text.style.SubscriptSpan(), a, b); set(RelativeSizeSpan(0.7f), a, b) }
                // A poem line set in: about 1.4 em for each step.
                "indent" -> set(android.text.style.LeadingMarginSpan.Standard((st.level.coerceIn(1, 3) * 24 * density).toInt()), a, b)
                // Big text inside a line, like a chapter number at the start of its first verse.
                "big" -> { set(StyleSpan(Typeface.BOLD), a, b); set(RelativeSizeSpan(1.6f), a, b) }
                "link" -> { set(ForegroundColorSpan(s.accent), a, b); set(android.text.style.UnderlineSpan(), a, b) }
            }
        }
        // Tables: the rows that follow each other make one grid, with the same columns.
        // A row with a line break or a picture in it cannot be one span, so that table stays as text.
        if (imageWidth > 0) {
            val rows = styles.filter { it.kind == "tablerow" && it.range.last < n }.sortedBy { it.range.first }
            var k = 0
            while (k < rows.size) {
                var e = k
                while (e + 1 < rows.size && rows[e + 1].range.first <= rows[e].range.last + 2) e++
                val group = rows.subList(k, e + 1)
                val plain = group.all { st -> (st.range.first..st.range.last).none { sp[it] == '\n' || sp[it] == Styled.IMAGE_CHAR } }
                if (plain) {
                    val grid = TableGrid(sp, group.map { it.range.first to it.range.last + 1 }, group.map { it.level and 1 != 0 }, imageWidth, s, density)
                    group.forEachIndexed { r, st -> set(TableRowSpan(grid, r), st.range.first, st.range.last + 1) }
                }
                k = e + 1
            }
        }
        // A picture place with no entry failed to load: it takes no room at all.
        var i = sp.indexOf(Styled.IMAGE_CHAR)
        while (i >= 0) {
            if (images.containsKey(i)) set(ImageBlock(images[i], imageWidth, density, urls[i]), i, i + 1)
            else set(HiddenSpan(), i, i + 1)
            i = sp.indexOf(Styled.IMAGE_CHAR, i + 1)
        }
    }
}

internal fun blend(a: Int, b: Int, t: Float): Int {
    fun ch(x: Int, sh: Int) = (x shr sh) and 0xFF
    fun mix(sh: Int) = (ch(a, sh) + (ch(b, sh) - ch(a, sh)) * t).toInt()
    return (0xFF shl 24) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
}

/** Soft colours for comment authors, so one person is easy to follow down a thread. */
internal val AuthorHues = intArrayOf(
    0xFFE0896A.toInt(), 0xFF7FB2E5.toInt(), 0xFF8CC79A.toInt(), 0xFFD7A65E.toInt(),
    0xFFB79AE0.toInt(), 0xFF6CC4C0.toInt(), 0xFFE08FB4.toInt(), 0xFFA9B76A.toInt(),
)

/** One colour per reply level, like most Reddit apps, so a level can be followed down the screen. */
internal val LevelHues = intArrayOf(
    0xFF7FB2E5.toInt(), 0xFF8CC79A.toInt(), 0xFFD7A65E.toInt(), 0xFFE0896A.toInt(),
    0xFFB79AE0.toInt(), 0xFF6CC4C0.toInt(),
)

/**
 * A reply sits in from its parent. Each level has a line in its own colour. The line of the comment's
 * own level is strong, so it is clear which column the reply hangs from; the lines of the levels above
 * are faint, so the eye can still follow them past it.
 */
internal class ThreadLines(level: Int, private val muted: Int, private val density: Float) : android.text.style.LeadingMarginSpan {
    // Past six levels the text would get too narrow to read, so the indent stops there.
    private val depth = level.coerceIn(0, 6)
    private val step get() = (14 * density).toInt()
    override fun getLeadingMargin(first: Boolean) = depth * step
    override fun drawLeadingMargin(c: Canvas, p: Paint, x: Int, dir: Int, top: Int, baseline: Int, bottom: Int, text: CharSequence, start: Int, end: Int, first: Boolean, layout: android.text.Layout) {
        if (depth <= 0) return
        val old = p.color
        val oldStyle = p.style
        p.style = Paint.Style.FILL
        for (d in 0 until depth) {
            val own = d == depth - 1
            val hue = blend(LevelHues[d % LevelHues.size], muted, if (own) 0.15f else 0.55f)
            p.color = (hue and 0x00FFFFFF) or ((if (own) 0xE6 else 0x66) shl 24)
            val lx = x + d * step + 3 * density
            c.drawRect(lx, top.toFloat(), lx + (if (own) 2.5f else 1.5f) * density, bottom.toFloat(), p)
        }
        p.color = old
        p.style = oldStyle
    }
}

/** A thin rule above a new top comment, so each conversation stands apart. */
internal class ThreadTop(private val muted: Int, private val density: Float) : android.text.style.LeadingMarginSpan {
    override fun getLeadingMargin(first: Boolean) = 0
    override fun drawLeadingMargin(c: Canvas, p: Paint, x: Int, dir: Int, top: Int, baseline: Int, bottom: Int, text: CharSequence, start: Int, end: Int, first: Boolean, layout: android.text.Layout) {
        val sp = text as? android.text.Spanned ?: return
        if (start > sp.getSpanStart(this) || !first) return
        val old = p.color
        val oldStyle = p.style
        p.style = Paint.Style.FILL
        p.color = (muted and 0x00FFFFFF) or (0x40 shl 24)
        val y = top + 2 * density
        c.drawRect(x.toFloat(), y, layout.width.toFloat(), y + 1 * density, p)
        p.color = old
        p.style = oldStyle
    }
}

/** A bar down the left of a quote or a block of code. */
internal class QuoteBar(private val color: Int, private val density: Float, private val alpha: Float) : android.text.style.LeadingMarginSpan {
    override fun getLeadingMargin(first: Boolean) = (18 * density).toInt()
    override fun drawLeadingMargin(c: Canvas, p: Paint, x: Int, dir: Int, top: Int, baseline: Int, bottom: Int, text: CharSequence, start: Int, end: Int, first: Boolean, layout: android.text.Layout) {
        val old = p.color
        val oldStyle = p.style
        p.style = Paint.Style.FILL
        p.color = (color and 0x00FFFFFF) or ((alpha * 255).toInt() shl 24)
        c.drawRect(x.toFloat(), top.toFloat(), x + 3 * density, bottom.toFloat(), p)
        p.color = old
        p.style = oldStyle
    }
}

/**
 * One table, drawn as a grid like Obsidian draws it. Each row of text stays in the page, so search, Listen and
 * the word count still read it, but [TableRowSpan] draws the row as cells with lines between them. Every row of
 * a table shares these columns, which are as wide as their words need, to fill the page.
 */
internal class TableGrid(
    private val text: Spanned,
    /** Where each row's text starts and ends in [text]. */
    private val rows: List<Pair<Int, Int>>,
    private val header: List<Boolean>,
    private val width: Int,
    private val s: ReaderStyle,
    private val density: Float,
) {
    private val pad = 8 * density
    private var builtFor = -1f
    private var layouts: List<List<android.text.StaticLayout>> = emptyList()
    var heights: IntArray = IntArray(0)
        private set
    var colX: FloatArray = FloatArray(1)
        private set

    /** The cells of one row, as text ranges, split at the "  |  " between them. */
    private fun cells(r: Int): List<Pair<Int, Int>> {
        val (a, b) = rows[r]
        val out = ArrayList<Pair<Int, Int>>()
        var at = a
        while (true) {
            val d = android.text.TextUtils.indexOf(text, "  |  ", at, b)
            if (d < 0) break
            out += at to d
            at = d + 5
        }
        out += at to b
        return out
    }

    /** A cell's text with the marks inside it (bold, italic, links), but none of the page's own spans. */
    private fun cellText(a: Int, b: Int, bold: Boolean): CharSequence {
        val sb = SpannableStringBuilder(text.subSequence(a, b))
        for (o in sb.getSpans(0, sb.length, Any::class.java)) {
            if (o is ReplacementSpan || o is android.text.style.ParagraphStyle || o is android.text.style.LineHeightSpan || o is RelativeSizeSpan) sb.removeSpan(o)
        }
        if (bold) sb.setSpan(StyleSpan(Typeface.BOLD), 0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return sb
    }

    /** Works out the columns and every cell's lines, once for each text size. */
    fun build(paint: Paint) {
        if (builtFor == paint.textSize && layouts.isNotEmpty()) return
        builtFor = paint.textSize
        val tp = TextPaint(paint).apply { textSize = paint.textSize * 0.88f; color = s.textColor }
        val all = rows.indices.map { cells(it) }
        val cols = all.maxOf { it.size }
        // How wide each column would like to be: its longest cell on one line, and at least its longest word.
        val want = FloatArray(cols)
        val least = FloatArray(cols)
        all.forEachIndexed { r, row ->
            row.forEachIndexed { c, (a, b) ->
                val t = cellText(a, b, header[r])
                val bp = if (header[r]) TextPaint(tp).apply { typeface = Typeface.create(typeface, Typeface.BOLD) } else tp
                want[c] = maxOf(want[c], android.text.Layout.getDesiredWidth(t, bp))
                least[c] = maxOf(least[c], t.toString().split(' ').maxOf { bp.measureText(it) })
            }
        }
        val inner = width - cols * 2 * pad
        val w = FloatArray(cols) { maxOf(least[it].coerceAtMost(inner / cols * 1.6f), 40 * density) }
        // Room left over goes to the columns that want more, by how much more they want.
        val spare = inner - w.sum()
        val more = FloatArray(cols) { (want[it] - w[it]).coerceAtLeast(0f) }
        val moreSum = more.sum()
        if (spare > 0 && moreSum > 0) for (c in 0 until cols) w[c] += minOf(more[c], spare * more[c] / moreSum)
        // Fill the page exactly: shrink or stretch every column by the same share.
        val scale = inner / w.sum()
        for (c in 0 until cols) w[c] *= scale
        colX = FloatArray(cols + 1)
        for (c in 0 until cols) colX[c + 1] = colX[c] + w[c] + 2 * pad
        layouts = all.mapIndexed { r, row ->
            (0 until cols).map { c ->
                val t: CharSequence = row.getOrNull(c)?.let { (a, b) -> cellText(a, b, header[r]) } ?: ""
                android.text.StaticLayout.Builder.obtain(t, 0, t.length, tp, w[c].toInt().coerceAtLeast(1))
                    .setIncludePad(false).setLineSpacing(0f, 1.1f).build()
            }
        }
        heights = IntArray(rows.size) { r -> (layouts[r].maxOf { it.height } + 2 * pad).toInt() }
    }

    /** Draws row [r] to fill its line, from [top] to [bottom], so the rows meet with no gap. */
    fun draw(canvas: Canvas, r: Int, x: Float, top: Float, bottom: Float, paint: Paint) {
        build(paint)
        val h = bottom - top
        val lift = ((h - heights[r]) / 2).coerceAtLeast(0f)
        val right = x + colX.last()
        if (header[r]) {
            val fill = Paint().apply { color = (s.mutedColor and 0x00FFFFFF) or 0x1F000000 }
            canvas.drawRect(x, top, right, top + h, fill)
        }
        // Lines: across the top of the first row, under every row, and between the columns.
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = (s.mutedColor and 0x00FFFFFF) or 0x73000000
            strokeWidth = maxOf(1f, density)
        }
        val half = line.strokeWidth / 2
        if (r == 0) canvas.drawLine(x, top + half, right, top + half, line)
        canvas.drawLine(x, top + h - half, right, top + h - half, line)
        for ((c, cx) in colX.withIndex()) {
            val lx = x + cx + if (c == 0) half else if (c == colX.lastIndex) -half else 0f
            canvas.drawLine(lx, top, lx, top + h, line)
        }
        layouts[r].forEachIndexed { c, l ->
            canvas.save()
            canvas.translate(x + colX[c] + pad, top + lift + pad)
            l.draw(canvas)
            canvas.restore()
        }
    }
}

/** One row of a [TableGrid]: as wide as the page and as tall as its tallest cell. */
internal class TableRowSpan(private val grid: TableGrid, private val row: Int) : ReplacementSpan() {
    override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        grid.build(paint)
        if (fm != null) {
            val h = grid.heights[row]
            fm.ascent = -h; fm.top = -h; fm.descent = 0; fm.bottom = 0
        }
        return grid.colX.last().toInt()
    }

    override fun draw(canvas: Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
        grid.draw(canvas, row, x, top.toFloat(), bottom.toFloat(), paint)
    }
}

/** A picture in the text, as wide as the page allows. A grey box holds its place while it loads. */
/** How long a picture takes to fade in when it is turned on or arrives. */
internal const val PICTURE_FADE_MS = 220L

internal class ImageBlock(
    private val bmp: android.graphics.Bitmap?,
    private val maxW: Int,
    private val density: Float,
    /** Where the picture came from, so it can be saved or shared by name. */
    val url: String? = null,
) : ReplacementSpan() {
    /** True once the picture has its pixels, so a hold on it opens the picture menu. */
    val loaded: Boolean get() = bmp != null

    /** When it started to fade in. 0: no fade, it was there from the start. */
    var fadeFrom = 0L

    private val w: Int get() = maxW.coerceAtLeast((120 * density).toInt())
    private val drawW: Int get() = if (bmp == null || bmp.width == 0) w else minOf(w, bmp.width * 3)
    private val h: Int get() = if (bmp == null || bmp.width == 0) (180 * density).toInt()
        else (bmp.height.toFloat() * drawW / bmp.width).toInt().coerceIn((24 * density).toInt(), (900 * density).toInt())

    override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        if (fm != null) {
            fm.ascent = -h - (12 * density).toInt()
            fm.top = fm.ascent
            fm.descent = (8 * density).toInt()
            fm.bottom = fm.descent
        }
        return w
    }

    /** Where the picture is drawn, for a picture that starts at [x] on a line with its baseline at [y]. */
    fun box(x: Float, y: Int): android.graphics.RectF {
        val left = x + (w - drawW) / 2f
        val t = (y - h).toFloat()
        return android.graphics.RectF(left, t, left + drawW, t + h)
    }

    override fun draw(canvas: Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
        val left = x + (w - drawW) / 2f
        val t = (y - h).toFloat()
        val rect = android.graphics.RectF(left, t, left + drawW, t + h)
        val r = 14 * density
        if (bmp == null) {
            val old = paint.color
            paint.color = 0x22888888
            canvas.drawRoundRect(rect, r, r, paint)
            paint.color = old
            return
        }
        canvas.save()
        val clip = android.graphics.Path().apply { addRoundRect(rect, r, r, android.graphics.Path.Direction.CW) }
        canvas.clipPath(clip)
        val shown = if (fadeFrom == 0L) 1f else ((SystemClock.uptimeMillis() - fadeFrom) / PICTURE_FADE_MS.toFloat()).coerceIn(0f, 1f)
        canvas.drawBitmap(bmp, null, rect, Paint(Paint.FILTER_BITMAP_FLAG).apply { alpha = (shown * 255).toInt() })
        canvas.restore()
    }
}
