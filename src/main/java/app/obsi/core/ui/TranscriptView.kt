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

data class ReaderStyle(
    val textColor: Int,
    val mutedColor: Int,
    val accent: Int,
    val sizeSp: Float,
    val lineMult: Float,
    val typeface: Typeface?,
    val highlightAlpha: Float,
    val holdSelects: String,
    val maxWidthPx: Int,
    val highlighterOn: Boolean,
    /** The gap between paragraphs, as a part of one line. */
    val paragraphMult: Float = 1f,
    /** Extra room between letters, in em. */
    val letterEm: Float = 0f,
    /** The least space at each side, in px. Below 0 means the normal 18 dp. */
    val sidePx: Int = -1,
    /** Space above the first line, in px, so floating bars do not cover it. Below 0 means 10 dp. */
    val topPx: Int = -1,
    val justify: Boolean = false,
    val hyphenate: Boolean = true,
)

/** Takes no room and draws nothing. Used to hide caption marks such as ">>" and "[music]". */
private class HiddenSpan : ReplacementSpan() {
    override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int = 0
    override fun draw(canvas: Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {}
}

/** A piece of a book that is not laid out yet: it takes no room, so it costs almost nothing. */
private class Waiting(val index: Int) : ReplacementSpan() {
    override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        fm?.apply { ascent = 0; descent = 0; top = 0; bottom = 0 }
        return 0
    }
    override fun draw(canvas: Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {}
}

/** A run of text with a colour behind it. Search matches and highlights are both these. [kind]: 0 fill, 1 underline, 2 wavy underline. */
private class Mark(val start: Int, val end: Int, val color: Int, val kind: Int = 0)

/**
 * The text of the transcript. Marks are drawn here and not with text spans, for two reasons. A span fills the
 * full line height, so a highlight touches the line above it. And a span changes the text, which costs a
 * redraw of the whole block several times a second for the spoken word.
 */
private class PageText(context: Context) : TextView(context) {
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)

    /** Called when the picked words change, for example while a handle is dragged. */
    var onPickChanged: (() -> Unit)? = null

    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        onPickChanged?.invoke()
    }

    /**
     * Android moves the page to show the cursor after each layout. With no text picked, the cursor is at the
     * very start, so a highlight or a new layout threw the page to the top and back. The page is moved by
     * this app only. While text is picked, Android may still move it, so a handle can be dragged past the edge.
     */
    override fun bringPointIntoView(offset: Int): Boolean = if (hasSelection()) super.bringPointIntoView(offset) else false

    override fun bringPointIntoView(offset: Int, requestRectWithoutFocus: Boolean): Boolean =
        if (hasSelection()) super.bringPointIntoView(offset, requestRectWithoutFocus) else false
    private val dp = resources.displayMetrics.density
    private var built: android.text.Layout? = null
    private var builtHeight = -1
    private var rects: List<Pair<android.graphics.RectF, Int>> = emptyList()
    private var lines: List<Triple<android.graphics.RectF, Int, Int>> = emptyList()
    private val wave = android.graphics.Path()
    private var ticks: List<Pair<android.graphics.RectF, Int>> = emptyList()

    /** The spoken word, moving from where it was to where it is. */
    private var spoken: android.graphics.RectF? = null
    private var spokenWas: android.graphics.RectF? = null
    private var spokenMove = 1f
    private var spokenColor = 0
    private var spokenChars: IntRange? = null
    private val mover = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 150
        interpolator = android.view.animation.DecelerateInterpolator()
        addUpdateListener { spokenMove = it.animatedValue as Float; invalidate() }
    }

    var highlights: List<Mark> = emptyList()
        set(v) { field = v; refresh() }
    var matches: List<Mark> = emptyList()
        set(v) { field = v; refresh() }

    /** Words with a note on them. A tick in the margin shows there is something to read. */
    var noted: List<Mark> = emptyList()
        set(v) { field = v; refresh() }

    /** Pictures inside a highlight, by their place in the text, with its colour. */
    var pictureMarks: List<Mark> = emptyList()
        set(v) { if (field != v) { field = v; refresh() } }
    private var pictureRects: List<Pair<android.graphics.RectF, Int>> = emptyList()

    /** The two ends of the highlight being changed, as character offsets. -1 when no highlight is open. */
    private var pinFrom = -1
    private var pinTo = -1
    private var pinColor = 0

    fun setPins(from: Int, to: Int, color: Int) {
        if (from == pinFrom && to == pinTo && color == pinColor) return
        pinFrom = from
        pinTo = to
        pinColor = color
        invalidate()
    }

    /**
     * Where the pull handles sit, in this view's own coordinates: for each end the x of its line, the top and
     * bottom of the text box on that line, and the centre of its knob. The start knob is above the text and
     * the end knob below, so neither covers a word and they never sit on the same spot.
     */
    class Pin(val x: Float, val top: Float, val bottom: Float, val knobY: Float)

    fun pins(): Pair<Pin, Pin>? {
        val l = layout ?: return null
        if (pinFrom < 0 || pinTo <= pinFrom) return null
        val size = textSize
        val left = totalPaddingLeft
        val top = totalPaddingTop
        val r = KNOB * dp
        val l0 = l.getLineForOffset(pinFrom)
        val b0 = l.getLineBaseline(l0).toFloat()
        val x0 = l.getPrimaryHorizontal(pinFrom) - 2 * dp + left
        val t0 = b0 - size * 0.84f + top
        val start = Pin(x0, t0, b0 + size * 0.3f + top, t0 - r)
        val l1 = l.getLineForOffset(pinTo - 1)
        val b1 = l.getLineBaseline(l1).toFloat()
        val x1 = (if (pinTo >= l.getLineVisibleEnd(l1)) l.getLineRight(l1) else l.getPrimaryHorizontal(pinTo)) + 2 * dp + left
        val e1 = b1 + size * 0.3f + top
        val end = Pin(x1, b1 - size * 0.84f + top, e1, e1 + r)
        return start to end
    }

    private fun drawPin(canvas: Canvas, p: Pin, knobAbove: Boolean) {
        val r = KNOB * dp
        // A dark ring keeps a light colour readable on the page, and the stem joins the knob to the text.
        ink.color = 0xCC000000.toInt()
        canvas.drawRect(p.x - 2f * dp, p.top, p.x + 2f * dp, p.bottom, ink)
        canvas.drawCircle(p.x, p.knobY, r + 1.5f * dp, ink)
        ink.color = pinColor
        canvas.drawRect(p.x - 1.25f * dp, if (knobAbove) p.knobY else p.top, p.x + 1.25f * dp, if (knobAbove) p.bottom else p.knobY, ink)
        canvas.drawCircle(p.x, p.knobY, r, ink)
    }

    fun refresh() {
        built = null
        invalidate()
    }

    fun setSpoken(chars: IntRange?, color: Int) {
        spokenColor = color
        spokenChars = chars
        val l = layout
        val next = if (chars == null || l == null) null else lineRects(l, chars.first, chars.last + 1).firstOrNull()
        val was = spoken
        spoken = next
        mover.cancel()
        // Along a line it glides. To a new line it jumps, because a slide would cross the text.
        if (next != null && was != null && was.top == next.top && was != next) {
            spokenWas = was
            spokenMove = 0f
            mover.start()
        } else {
            spokenWas = null
            spokenMove = 1f
            invalidate()
        }
    }

    /** The tight box around the letters on each line of a run, not the full line height. */
    private fun lineRects(l: android.text.Layout, start: Int, end: Int): List<android.graphics.RectF> {
        val out = ArrayList<android.graphics.RectF>()
        val size = textSize
        for (line in l.getLineForOffset(start)..l.getLineForOffset((end - 1).coerceAtLeast(start))) {
            val visibleEnd = l.getLineVisibleEnd(line)
            val a = maxOf(start, l.getLineStart(line))
            val b = minOf(end, visibleEnd)
            if (b <= a) continue
            // A table row is drawn as a picture of its cells, so its letters have no place on the line: mark the whole row.
            val sp = l.text as? Spanned
            if (sp != null && sp.getSpans(a, b, TableRowSpan::class.java).isNotEmpty()) {
                out += android.graphics.RectF(l.getLineLeft(line), l.getLineTop(line).toFloat(), l.getLineRight(line), l.getLineBottom(line).toFloat())
                continue
            }
            val x0 = l.getPrimaryHorizontal(a)
            val x1 = if (b >= visibleEnd) l.getLineRight(line) else l.getPrimaryHorizontal(b)
            if (x1 <= x0) continue
            val base = l.getLineBaseline(line).toFloat()
            out += android.graphics.RectF(x0 - 2 * dp, base - size * 0.84f, x1 + 2 * dp, base + size * 0.3f)
        }
        return out
    }

    private fun rebuild(l: android.text.Layout) {
        built = l
        builtHeight = l.height
        rects = (highlights + matches).filter { it.kind == 0 }.flatMap { m -> lineRects(l, m.start, m.end).map { it to m.color } }
        lines = highlights.filter { it.kind != 0 }.flatMap { m -> lineRects(l, m.start, m.end).map { Triple(it, m.color, m.kind) } }
        ticks = noted.mapNotNull { m ->
            val all = lineRects(l, m.start, m.end)
            if (all.isEmpty()) null else android.graphics.RectF(0f, all.first().top, 0f, all.last().bottom) to m.color
        }
        spokenChars?.let { c -> spoken = lineRects(l, c.first, c.last + 1).firstOrNull() }
        val sp = l.text as? Spanned
        pictureRects = if (sp == null) emptyList() else pictureMarks.mapNotNull { m ->
            val block = sp.getSpans(m.start, m.start + 1, ImageBlock::class.java).firstOrNull() ?: return@mapNotNull null
            val line = l.getLineForOffset(m.start)
            block.box(l.getPrimaryHorizontal(m.start), l.getLineBaseline(line)) to m.color
        }
    }

    /**
     * The part of a long text to draw, in this view's pixels. Android records the text of everything in the
     * clip, and in a ScrollView that is the whole book: a Bible was 100,000s of lines re-drawn each frame, so
     * scrolling stuttered. Drawing a few screens around the place keeps each frame as small as a short page.
     * [TranscriptView] moves the window as you scroll.
     */
    var drawTop = Int.MIN_VALUE
    var drawBottom = Int.MAX_VALUE

    override fun onDraw(canvas: Canvas) {
        val windowed = drawTop != Int.MIN_VALUE
        if (windowed) {
            canvas.save()
            canvas.clipRect(0, drawTop, width, drawBottom)
        }
        drawAll(canvas)
        if (windowed) canvas.restore()
    }

    private fun drawAll(canvas: Canvas) {
        val l = layout
        if (l != null) {
            if (l !== built || l.height != builtHeight) rebuild(l)
            val left = totalPaddingLeft.toFloat()
            val top = totalPaddingTop.toFloat()
            val r = 3.5f * dp
            ticks.forEach { (t, color) ->
                ink.color = color
                val x = width - paddingRight + 7 * dp
                canvas.drawRoundRect(x, t.top + top, x + 3 * dp, t.bottom + top, 1.5f * dp, 1.5f * dp, ink)
            }
            canvas.save()
            canvas.translate(left, top)
            rects.forEach { (rect, color) ->
                ink.color = color
                canvas.drawRoundRect(rect, r, r, ink)
            }
            // Underlines sit under the letters: a straight bar, or a wave.
            lines.forEach { (rect, color, kind) ->
                ink.color = color
                val x0 = rect.left + 2 * dp
                val x1 = rect.right - 2 * dp
                val y = rect.bottom - 1.5f * dp
                if (kind == 1) canvas.drawRect(x0, y - 1.2f * dp, x1, y + 1.2f * dp, ink)
                else {
                    wave.reset()
                    val step = 3f * dp
                    val amp = 1.6f * dp
                    wave.moveTo(x0, y)
                    var x = x0
                    var up = true
                    while (x < x1) {
                        val nx = minOf(x + step, x1)
                        wave.quadTo((x + nx) / 2f, if (up) y - amp * 2 else y + amp * 2, nx, y)
                        x = nx
                        up = !up
                    }
                    ink.style = Paint.Style.STROKE
                    ink.strokeWidth = 1.6f * dp
                    canvas.drawPath(wave, ink)
                    ink.style = Paint.Style.FILL
                }
            }
            spoken?.let { to ->
                val from = spokenWas
                ink.color = spokenColor
                if (from == null || spokenMove >= 1f) canvas.drawRoundRect(to, r, r, ink)
                else canvas.drawRoundRect(
                    from.left + (to.left - from.left) * spokenMove, to.top,
                    from.right + (to.right - from.right) * spokenMove, to.bottom, r, r, ink,
                )
            }
            canvas.restore()
        }
        super.onDraw(canvas)
        // A picture inside a highlight: its colour over it and round its edge. Drawn after the picture, or it hides it.
        if (l != null && pictureRects.isNotEmpty()) {
            canvas.save()
            canvas.translate(totalPaddingLeft.toFloat(), totalPaddingTop.toFloat())
            val r = 14 * dp
            pictureRects.forEach { (rect, color) ->
                ink.style = Paint.Style.FILL
                ink.color = (color and 0x00FFFFFF) or 0x38000000
                canvas.drawRoundRect(rect, r, r, ink)
                ink.style = Paint.Style.STROKE
                ink.strokeWidth = 3 * dp
                ink.color = color or 0xFF000000.toInt()
                canvas.drawRoundRect(rect, r, r, ink)
            }
            ink.style = Paint.Style.FILL
            canvas.restore()
        }
        // On top of the text, so the stem is never hidden by a letter.
        pins()?.let { (a, b) ->
            drawPin(canvas, a, knobAbove = true)
            drawPin(canvas, b, knobAbove = false)
        }
    }

    companion object {
        /** Radius of a pull handle's knob, in dp. */
        const val KNOB = 9f
    }
}

/**
 * The whole transcript in one selectable TextView, so the phone's own selection handles, magnifier
 * and floating toolbar work, and a selection can start and end on any word.
 */
@SuppressLint("ClickableViewAccessibility")
class TranscriptView(context: Context) : ScrollView(context) {
    private val tv = PageText(context)
    private var doc: TranscriptDoc? = null
    private var style: ReaderStyle? = null
    private var lastTouch = 0L
    private var colors: IntArray = IntArray(0)

    /** The colour the Highlight button uses. Changed in the note bar after a highlight. */
    var currentColor: Int = 0

    /** Scroll movement in pixels, positive when the text moves up. */
    var onScrollDelta: (Int) -> Unit = {}

    /** Seek to this many seconds. */
    var onSeek: (Double) -> Unit = {}

    /** The characters the last highlight was made from, so a picture at its edge goes with it. */
    var paintChars: IntRange = IntRange.EMPTY

    /** Paint words [first, last] in colour [color]. */
    var onPaint: (first: Int, last: Int, color: Int) -> Unit = { _, _, _ -> }

    /** Take highlights off words [first, last]. */
    var onErase: (first: Int, last: Int) -> Unit = { _, _ -> }

    /** The ends of highlight [id] were moved to words [first, last]. Called when a pull handle is let go. */
    var onResize: (id: String, first: Int, last: Int) -> Unit = { _, _, _ -> }

    // ---------- pull handles on an open highlight ----------
    // These are drawn by this view, not the phone's text selection. A selection can collapse to one point
    // when a tap lands, and saving that would shrink the highlight to nothing. A handle can only move its
    // own end, word by word, and the two ends can never pass each other.

    /** The open highlight, and the words it covers. Null when none is open. */
    private var pinned: String? = null
    private var pinWords: IntRange? = null

    /** 0 when no handle is held, -1 for the start one, 1 for the end one. */
    private var dragging = 0
    private var dragFrom: IntRange? = null
    private var grabDx = 0f
    private var grabDy = 0f
    private var fingerX = 0f
    private var fingerY = 0f
    private var magnifier: android.widget.Magnifier? = null

    /** Put pull handles on the ends of highlight [id]. */
    fun startResize(id: String, words: IntRange) {
        if (dragging != 0) endDrag()
        pinned = id
        pinWords = words
        if (!isVisible(words.first)) scrollToWord(words.first)
        drawRuns()
    }

    /** Take the handles off. A drag in progress is kept. */
    fun stopResize() {
        if (dragging != 0) endDrag()
        if (pinned == null) return
        pinned = null
        pinWords = null
        drawRuns()
        tv.setPins(-1, -1, 0)
    }

    private fun showPins() {
        val d = doc
        val r = pinWords
        val run = ownRuns?.firstOrNull { it.id == pinned }
        val a = r?.let { d?.words?.getOrNull(it.first) }
        val b = r?.let { d?.words?.getOrNull(it.last) }
        if (run == null || a == null || b == null) { tv.setPins(-1, -1, 0); return }
        tv.setPins(a.charStart, b.charEnd, HighlightColors[run.color.coerceIn(HighlightColors.indices)].ui.toInt())
    }

    /** Which handle is under the finger at ([x], [y]) on screen: -1 start, 1 end, 0 none. The nearer one wins. */
    private fun pinAt(x: Float, y: Float): Int {
        val (a, b) = tv.pins() ?: return 0
        val px = x + scrollX - tv.left
        val py = y + scrollY - tv.top
        val reach = dp(30).toFloat()
        fun dist(p: PageText.Pin): Float {
            // The knob, and the stem down to the text, are both something to grab.
            val dy = when {
                py < minOf(p.knobY, p.top) -> minOf(p.knobY, p.top) - py
                py > maxOf(p.knobY, p.bottom) -> py - maxOf(p.knobY, p.bottom)
                else -> 0f
            }
            return kotlin.math.hypot(px - p.x, dy)
        }
        val da = dist(a)
        val db = dist(b)
        return when {
            da > reach && db > reach -> 0
            da <= db -> -1
            else -> 1
        }
    }

    // ---------- pages ----------

    /** Pages mode: no free scrolling. A tap on the sides or a swipe turns a whole page. */
    var paged = false
        set(v) { field = v; if (!v) { tv.translationX = 0f; tv.alpha = 1f } }

    private var swipeX = 0f
    private var swipeY = 0f
    private var swiping = false

    private fun pagedIntercept(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { swipeX = ev.x; swipeY = ev.y; swiping = false }
            MotionEvent.ACTION_MOVE -> if (!tv.hasSelection() && dragging == 0 &&
                (kotlin.math.abs(ev.x - swipeX) > dp(24) || kotlin.math.abs(ev.y - swipeY) > dp(24))) swiping = true
        }
        return swiping
    }

    private fun pagedTouch(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_UP && swiping) {
            val dx = ev.x - swipeX
            val dy = ev.y - swipeY
            // Left or up goes on, like turning a page.
            page(if (kotlin.math.abs(dx) >= kotlin.math.abs(dy)) dx < 0 else dy < 0)
        }
        if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) swiping = false
        return true
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (paged && dragging == 0) {
            if (ev.actionMasked == MotionEvent.ACTION_DOWN && !tv.hasSelection() && pinAt(ev.x, ev.y) != 0) {
                beginDrag(pinAt(ev.x, ev.y), ev)
                return true
            }
            return pagedIntercept(ev)
        }
        if (ev.actionMasked == MotionEvent.ACTION_DOWN && !tv.hasSelection()) {
            val which = pinAt(ev.x, ev.y)
            if (which != 0) {
                beginDrag(which, ev)
                return true
            }
        }
        return dragging != 0 || super.onInterceptTouchEvent(ev)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (paged && dragging == 0) return pagedTouch(ev)
        if (dragging == 0) return super.onTouchEvent(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> { fingerX = ev.x; fingerY = ev.y; dragStep() }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> endDrag()
        }
        return true
    }

    private fun beginDrag(which: Int, ev: MotionEvent) {
        val (a, b) = tv.pins() ?: return
        val p = if (which < 0) a else b
        dragging = which
        dragFrom = pinWords
        fingerX = ev.x
        fingerY = ev.y
        // Remember where on the handle the finger landed, so the end does not jump to the finger.
        grabDx = p.x - (ev.x + scrollX - tv.left)
        grabDy = (p.top + p.bottom) / 2f - (ev.y + scrollY - tv.top)
        parent?.requestDisallowInterceptTouchEvent(true)
        setPaused(true)
        if (android.os.Build.VERSION.SDK_INT >= 28) magnifier = android.widget.Magnifier(tv)
        tv.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
    }

    /** Move the held end to the word under the finger. It stops at the other end, so at least one word stays. */
    private fun dragStep() {
        val d = doc ?: return
        val l = tv.layout ?: return
        val r = pinWords ?: return
        if (d.words.isEmpty()) return
        val tx = fingerX + scrollX - tv.left + grabDx
        val ty = fingerY + scrollY - tv.top + grabDy
        val line = l.getLineForVertical((ty - tv.totalPaddingTop).toInt().coerceIn(0, l.height - 1))
        val off = l.getOffsetForHorizontal(line, tx - tv.totalPaddingLeft)
        val next = Highlights.pull(d.words, r, dragging < 0, off)
        if (next != r) {
            pinWords = next
            tv.performHapticFeedback(
                if (android.os.Build.VERSION.SDK_INT >= 27) android.view.HapticFeedbackConstants.TEXT_HANDLE_MOVE
                else android.view.HapticFeedbackConstants.CLOCK_TICK,
            )
            drawRuns()
        }
        tv.pins()?.let { (a, b) ->
            val p = if (dragging < 0) a else b
            if (android.os.Build.VERSION.SDK_INT >= 28) magnifier?.show(p.x, (p.top + p.bottom) / 2f)
        }
        // Near the top or bottom edge, the page scrolls so a highlight can grow past what is on screen.
        val edge = dp(56)
        val speed = when {
            fingerY < edge -> -((edge - fingerY) / edge * dp(18)).toInt().coerceAtLeast(1)
            fingerY > height - edge -> ((fingerY - (height - edge)) / edge * dp(18)).toInt().coerceAtLeast(1)
            else -> 0
        }
        removeCallbacks(edgeScroll)
        if (speed != 0) {
            edgeSpeed = speed
            postOnAnimation(edgeScroll)
        }
    }

    private var edgeSpeed = 0
    private val edgeScroll = Runnable {
        if (dragging == 0) return@Runnable
        glidingUntil = SystemClock.uptimeMillis() + 300
        scrollBy(0, edgeSpeed)
        dragStep()
    }

    private fun endDrag() {
        val id = pinned
        val r = pinWords
        val was = dragFrom
        dragging = 0
        dragFrom = null
        removeCallbacks(edgeScroll)
        if (android.os.Build.VERSION.SDK_INT >= 28) magnifier?.dismiss()
        magnifier = null
        lastTouch = SystemClock.uptimeMillis()
        if (id != null && r != null && r != was) onResize(id, r.first, r.last)
    }

    init {
        isFillViewport = true
        overScrollMode = OVER_SCROLL_NEVER
        // Text fades out at the edges of the page, so no line is ever cut in half against a bar.
        isVerticalFadingEdgeEnabled = true
        setFadingEdgeLength(dp(26))
        tv.setTextIsSelectable(true)
        // Keep the page as it was built. The default copy is a plain SpannableString, which finds its styles by
        // reading every one of them: on a long page with thousands of links, laying it out froze the screen for
        // seconds. The builder looks them up in a tree.
        tv.setSpannableFactory(object : Spannable.Factory() {
            override fun newSpannable(source: CharSequence): Spannable = source as? SpannableStringBuilder ?: SpannableStringBuilder(source)
        })
        tv.customSelectionActionModeCallback = selectionCallback()
        // A handle is being dragged: like Android's own menu, ours fades, then comes back by the new pick.
        tv.onPickChanged = {
            val m = selMenu
            if (liveMode != null && m != null && m.showing) {
                m.hide()
                removeCallbacks(revealMenu)
                postDelayed(revealMenu, 300)
            }
        }
        tv.setPadding(dp(18), dp(10), dp(18), dp(160))
        tv.setOnTouchListener { _, ev ->
            lastTouch = SystemClock.uptimeMillis()
            when (ev.actionMasked) {
                // A finger on the page beats a glide that is still running.
                android.view.MotionEvent.ACTION_DOWN -> {
                    glide?.cancel()
                    startHold(ev.x, ev.y)
                }
                android.view.MotionEvent.ACTION_MOVE ->
                    if (holdAt >= 0 && (kotlin.math.abs(ev.x - holdX) > dp(14) || kotlin.math.abs(ev.y - holdY) > dp(14))) cancelHold()
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> cancelHold()
            }
            tapDetector.onTouchEvent(ev)
            false
        }
        addView(tv, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    // ---------- hold a picture ----------

    private var holdAt = -1
    private var holdUrl: String? = null
    private var holdX = 0f
    private var holdY = 0f

    private val holdTimer = Runnable {
        val at = holdAt
        val url = holdUrl
        holdAt = -1
        holdUrl = null
        if (at < 0) return@Runnable
        // The finger is on a picture, not on the words: nothing gets picked and no handles show.
        tv.cancelLongPress()
        (tv.text as? Spannable)?.let { Selection.removeSelection(it) }
        tv.clearFocus()
        tv.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        onImageLongPress?.invoke(at, url)
    }

    /** Starts the timer when the finger goes down on a picture that is on the page. */
    private fun startHold(x: Float, y: Float) {
        if (onImageLongPress == null) return
        val t = tv.text as? Spannable ?: return
        val off = tv.getOffsetForPosition(x, y)
        var at = -1
        var url: String? = null
        for (d in intArrayOf(0, -1, 1)) {
            val o = off + d
            if (o < 0 || o + 1 > t.length) continue
            val span = t.getSpans(o, o + 1, ImageBlock::class.java).firstOrNull { it.loaded } ?: continue
            at = t.getSpanStart(span)
            url = span.url
            break
        }
        if (at < 0) return
        holdAt = at
        holdUrl = url
        holdX = x
        holdY = y
        removeCallbacks(holdTimer)
        postDelayed(holdTimer, 380)
    }

    private fun cancelHold() {
        removeCallbacks(holdTimer)
        holdAt = -1
        holdUrl = null
    }

    /** True while the page is in a window. */
    @Volatile private var onScreen = false

    override fun onDetachedFromWindow() {
        onScreen = false
        cancelHold()
        stopAutoScroll()
        viewTreeObserver.removeOnScrollChangedListener(menuScroll)
        removeCallbacks(revealMenu)
        selMenu?.dismiss()
        super.onDetachedFromWindow()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    // ---------- content ----------

    private var lastStyles: List<Styled> = emptyList()
    private var lastImages: Map<Int, android.graphics.Bitmap?> = emptyMap()
    private var lastImageUrls: Map<Int, String> = emptyMap()

    /**
     * Shows [newDoc]. [styles] marks headings, links, quotes and the like. [images] holds a picture for each
     * picture place in the text, or null while it loads. [imageWidth] is how wide a picture may be.
     */
    fun bind(
        newDoc: TranscriptDoc, s: ReaderStyle,
        styles: List<Styled> = emptyList(),
        images: Map<Int, android.graphics.Bitmap?> = emptyMap(),
        imageWidth: Int = 0,
        imageUrls: Map<Int, String> = emptyMap(),
    ) {
        val docChanged = newDoc !== doc
        val onlyPictures = !docChanged && s == style && styles === lastStyles && images !== lastImages && imageWidth == lastImageWidth
        // New pictures arrived: put each one in its place. The page is laid out again only around it, not
        // from the top, which on a long article took over a second for every batch of pictures.
        if (onlyPictures) {
            // Pictures above the top line change the page's height. Keep that line where it was on screen.
            val keep = doc?.let { d -> firstVisibleWord().takeIf { scrollY > 0 && it in d.words.indices }?.let { w -> lineTopOf(d, w)?.let { y -> w to y - scrollY } } }
            if (updatePictures(images, imageUrls)) {
                lastImages = images
                lastImageUrls = imageUrls
                keep?.let { (w, gap) -> doc?.let { d -> lineTopOf(d, w)?.let { y -> scrollTo(0, (y - gap).coerceAtLeast(0)) } } }
                return
            }
        }
        val styleChanged = s != style || styles !== lastStyles || images !== lastImages || imageWidth != lastImageWidth || imageUrls != lastImageUrls
        lastImageWidth = imageWidth
        doc = newDoc
        style = s
        lastStyles = styles
        lastImages = images
        lastImageUrls = imageUrls
        if (docChanged || styleChanged) {
            // The text is built again from the pictures as they are now.
            waitingPictures.clear()
            picturesTotal = 0
            removeCallbacks(pictureStep)
            onPicturesLeft?.invoke(0, 0)
            val keepY = scrollY
            val keepWord = if (!docChanged && scrollY > 0) firstVisibleWord() else -1
            // Opening at a saved place: the text stays hidden until it is there, so the start never flashes by.
            val openWord = if (docChanged) openAt.also { openAt = -1 } else -1
            if (openWord >= 0) tv.alpha = 0f
            // The looks go on a plain SpannableString first, then all move over at once. Put on the builder one
            // by one, each new span re-checks every span before it: a whole Bible has 100,000+ and never opened.
            val base = SpanBatch(newDoc.text)
            if (styles.isNotEmpty()) ArticleSpans.apply(base, styles, images, imageWidth, s, resources.displayMetrics.density, imageUrls)
            else for (r in newDoc.headings) {
                base.setSpan(StyleSpan(Typeface.BOLD), r.first, r.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                base.setSpan(RelativeSizeSpan(1.18f), r.first, r.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                base.setSpan(ForegroundColorSpan(s.accent), r.first, r.first + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            for (r in newDoc.stamps) {
                base.setSpan(RelativeSizeSpan(0.68f), r.first, r.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                base.setSpan(ForegroundColorSpan(s.mutedColor), r.first, r.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            for (r in newDoc.hidden) {
                base.setSpan(HiddenSpan(), r.first, r.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            val sp = SpannableStringBuilder(base)
            // Line height goes above each line, so the selection handles and magnifier sit on the text.
            // The font is set first and the line height is put on the text before it is shown. Added after,
            // it was lost when the same view got new text (after Read the page again).
            tv.setTextColor(s.textColor)
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, s.sizeSp)
            tv.setLineSpacing(0f, 1f)
            tv.typeface = s.typeface ?: Typeface.DEFAULT
            // One fixed line height, with the spare room above the text. Absolute, so it never adds up.
            tv.letterSpacing = s.letterEm
            tv.justificationMode = if (s.justify) android.text.Layout.JUSTIFICATION_MODE_INTER_WORD else android.text.Layout.JUSTIFICATION_MODE_NONE
            // A whole book is laid out at once. Careful line breaks and hyphens cost seconds on that much text,
            // so a book gets the quick line breaker and no hyphens. An article keeps the careful ones.
            val huge = newDoc.text.length > HUGE_TEXT
            tv.breakStrategy = if (huge) android.text.Layout.BREAK_STRATEGY_SIMPLE else android.text.Layout.BREAK_STRATEGY_HIGH_QUALITY
            tv.hyphenationFrequency = if (s.hyphenate && !huge) android.text.Layout.HYPHENATION_FREQUENCY_NORMAL else android.text.Layout.HYPHENATION_FREQUENCY_NONE
            val m = tv.paint.fontMetricsInt
            val line = Math.round(s.lineMult * (m.descent - m.ascent))
            fun spacing() = SpaceAbove(line, Math.round(line * s.paragraphMult))
            // A whole book gets a spacing mark for each piece instead (see showInPieces).
            if (!huge) sp.setSpan(spacing(), 0, sp.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
            tv.highlightColor = (s.accent and 0x00FFFFFF) or 0x55000000
            tv.setLinkTextColor(s.accent)
            tv.matches = emptyList()
            matches = emptyList()
            current = -1
            applySidePadding(width)
            val token = ++textToken
            // Where to open: the saved place, or the word at the top before the looks changed.
            val anchor = when { openWord >= 0 -> openWord; keepWord >= 0 -> keepWord; else -> -1 }
            fun ready() {
                textReady = true
                tv.refresh()
                if (anchor < 0) post { scrollTo(0, keepY) }
                if (colors.isNotEmpty()) ownRuns?.let { applyHighlights(colors, it) } ?: applyHighlights(colors)
                val w = if (pendingWord >= 0) pendingWord else anchor
                if (w >= 0) post { pendingWord = -1; jumpToWord(w) }
                if (openWord >= 0 || anchor >= 0) post { tv.alpha = 1f; onMoved() }
            }
            if (huge && android.os.Build.VERSION.SDK_INT >= 28) {
                showInPieces(sp, token, if (anchor >= 0) newDoc.words.getOrNull(anchor)?.charStart ?: 0 else 0, ::spacing)
                ready()
            } else {
                pieceSource = null
                pieceTaken = null
                fillersLeft = 0
                tv.setText(sp, TextView.BufferType.SPANNABLE)
                ready()
            }
        }
    }

    /**
     * Shows a whole book at once, but only the pieces around [at] hold their real text. Every other piece
     * holds filler of the same length (zero-width spaces, which Android's line breaker passes quickest)
     * behind a [Waiting] mark, which takes no room and costs
     * almost nothing to lay out. (Hidden real text still cost something for each paragraph: minutes for a
     * Bible.) So a book opens at its saved place at once, and every place in the text stays where it is.
     * Then the real pieces go in one by one: each is measured on another thread first, so Android remembers
     * its words, and is then put in on the screen's thread, which is then quick. Pieces below come first.
     * A piece above the screen only goes in while the page is still, and the page is moved by the same
     * amount, so the words on the screen never jump.
     * Android's own "measured text" is not used: on Android 15 it puts every letter of a line in the same
     * place, so a hold picks the wrong word.
     */
    private fun showInPieces(sp: SpannableStringBuilder, token: Int, at: Int, spacing: () -> Any) {
        val bounds = ArrayList<Int>().apply { add(0) }
        var p = 0
        while (p < sp.length) {
            var end = minOf(sp.length, p + PIECE)
            val nl = android.text.TextUtils.indexOf(sp, '\n', end)
            if (nl in end until end + PIECE / 4) end = nl + 1
            bounds += end
            p = end
        }
        val n = bounds.size - 1
        val home = (1..n).firstOrNull { bounds[it] > at }?.minus(1) ?: (n - 1)
        val box = SpannableStringBuilder()
        val waits = arrayOfNulls<Waiting>(n)
        for (i in 0 until n) {
            val s0 = bounds[i]
            val e0 = bounds[i + 1]
            if (i in (home - 2)..(home + 2)) {
                box.append(realPiece(sp, s0, e0, spacing))
            } else {
                val filler = CharArray(e0 - s0) { '\u200B' }
                // A piece that ends a paragraph keeps its line break, so each filler is its own paragraph.
                if (sp[e0 - 1] == '\n') filler[filler.size - 1] = '\n'
                box.append(String(filler))
                waits[i] = Waiting(i).also { box.setSpan(it, s0, e0, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
            }
        }
        // Editable, not Spannable: Android's plain Spannable looks a span up by walking every span.
        tv.setText(box, TextView.BufferType.EDITABLE)
        pieceSource = sp
        pieceSpacing = spacing
        pieceBounds = bounds.toIntArray()
        herePiece = home
        fillersLeft = waits.count { it != null }
        shownChars = (0 until n).filter { waits[it] == null }.sumOf { bounds[it + 1] - bounds[it] }
        val taken = java.util.concurrent.atomic.AtomicIntegerArray(n).also { t -> for (i in 0 until n) if (waits[i] == null) t.set(i, 1) }
        pieceTaken = taken
        if (waits.all { it == null }) return
        val params = tv.textMetricsParams
        // Only the pieces near your place go in, a few ahead and a few behind, as you read. Not the whole
        // book: every change to the text costs time for each look already in it, so a book filled up in the
        // background made each later piece slower, and the page stuck while it went on for minutes.
        Thread {
            var last: java.util.concurrent.CountDownLatch? = null
            var away = 0
            while (token == textToken) {
                // The page was closed: stop after a while, so the book is not kept in memory.
                if (!onScreen) { if (++away > 50) return@Thread; Thread.sleep(200); continue }
                away = 0
                val h = herePiece.coerceIn(0, n - 1)
                var i = -1
                for (d in 0..AHEAD) {
                    if (h + d < n && taken.get(h + d) == 0) { i = h + d; break }
                    if (d in 1..BEHIND && h - d >= 0 && taken.get(h - d) == 0) { i = h - d; break }
                }
                if (i < 0) { Thread.sleep(200); continue }
                if (!taken.compareAndSet(i, 0, 1)) continue
                val w = waits[i] ?: continue
                val piece = realPiece(sp, bounds[i], bounds[i + 1], spacing)
                runCatching { android.text.PrecomputedText.create(piece, params) }
                // Only one piece waits at a time, so its words are still remembered when it goes in.
                while (last?.await(1, java.util.concurrent.TimeUnit.SECONDS) == false) if (token != textToken) return@Thread
                val shown = java.util.concurrent.CountDownLatch(1)
                // A short rest between pieces leaves the screen free to draw.
                Thread.sleep(12)
                post { reveal(w, token, piece) { shown.countDown() } }
                last = shown
            }
        }.apply { name = "obsi-measure"; isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }

    /** The whole book's text with its looks, while some of its pieces are still filler. */
    private var pieceSource: SpannableStringBuilder? = null
    private var pieceSpacing: (() -> Any)? = null

    /** How many pieces of the book are still filler. */
    private var fillersLeft = 0

    /** Where each piece starts, and the end of the last. */
    private var pieceBounds = IntArray(0)

    /** Pieces taken to go in (1), by the background thread or by a jump. */
    private var pieceTaken: java.util.concurrent.atomic.AtomicIntegerArray? = null

    /** The piece at the top of the screen. The background thread puts in the pieces around it. */
    @Volatile private var herePiece = 0

    /** How many letters of the book hold their real text, to guess the page count until all of it does. */
    private var shownChars = 0

    /** Notes which piece is at the top of the screen. */
    private fun trackPiece() {
        val b = pieceBounds
        if (fillersLeft <= 0 || b.size < 2) return
        val layout = tv.layout ?: return
        val c = layout.getLineStart(layout.getLineForVertical((scrollY - tv.paddingTop).coerceAtLeast(0)))
        var i = java.util.Arrays.binarySearch(b, c)
        if (i < 0) i = -i - 2
        herePiece = i.coerceIn(0, b.size - 2)
    }

    /** A piece of [sp] with its own line-height mark. A mark shared by pieces would be laid out again with each. */
    private fun realPiece(sp: Spanned, s0: Int, e0: Int, spacing: () -> Any): SpannableStringBuilder =
        SpannableStringBuilder(sp, s0, e0).apply { setSpan(spacing(), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }

    /** When the page last moved. A piece above the screen waits until the page is still. */
    private var lastScrollAt = 0L

    /** Puts [piece] in place of the filler behind [w], keeping the words on the screen where they are. */
    private fun reveal(w: Waiting, token: Int, piece: CharSequence, done: () -> Unit) {
        val box = tv.editableText
        val start = box?.getSpanStart(w) ?: -1
        if (token != textToken || box == null || start < 0) { done(); return }
        val layout = tv.layout
        val topChar = layout?.getLineStart(layout.getLineForVertical((scrollY - tv.paddingTop).coerceAtLeast(0))) ?: 0
        val above = layout != null && box.getSpanEnd(w) <= topChar && scrollY > 0
        // While the page moves, a piece waits, so the scroll stays smooth. A piece just below the screen
        // still goes in, or the reader would reach the end of the text.
        val moving = fingerDown || SystemClock.uptimeMillis() - lastScrollAt < 250
        val near = layout != null && !above && layout.getLineTop(layout.getLineForOffset(start)) < scrollY + height * 3
        if (moving && !near) {
            postDelayed({ reveal(w, token, piece, done) }, 150)
            return
        }
        val keep = if (above) doc?.let { d -> firstVisibleWord().takeIf { it in d.words.indices }?.let { k -> lineTopOf(d, k)?.let { y -> k to y - scrollY } } } else null
        putPiece(box, w, piece)
        if (keep != null) {
            // The page is taller now. Measure it at once, so the scroll can go past the old end in this frame.
            remeasure()
            doc?.let { d -> lineTopOf(d, keep.first)?.let { y -> scrollTo(0, (y - keep.second).coerceAtLeast(0)) } }
            moveDrawWindow()
        }
        done()
    }

    private fun remeasure() {
        if (tv.width == 0) return
        tv.measure(MeasureSpec.makeMeasureSpec(tv.width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        tv.layout(tv.left, tv.top, tv.right, tv.top + tv.measuredHeight)
    }

    /**
     * Swaps the filler behind [w] for [piece] and lays it out once. Done plainly, Android lays the text out
     * again for every span in the piece (each verse number in a Bible). And when a screen reader or any
     * other accessibility service is on (many Samsung phones), the TextView copies the WHOLE text before
     * each change: 10 MB a piece for a Bible, and the app ran out of memory. So both watchers are taken off
     * while the piece goes in, and then told about it one time.
     */
    private fun putPiece(box: android.text.Editable, w: Waiting, piece: CharSequence) {
        val s0 = box.getSpanStart(w)
        val e0 = box.getSpanEnd(w)
        if (s0 < 0) return
        // The watchers cover the whole text. Looking only at the first letter skips the book's other spans.
        // Each span taken off or put back makes Android rebuild its list of every span in the book (100,000+
        // in a Bible), so as few as possible: the TextView's watcher only when a service is on.
        val a11y = (context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? android.view.accessibility.AccessibilityManager)?.isEnabled == true
        val watchers = box.getSpans(0, 0, android.text.TextWatcher::class.java).filter { isLayoutWatcher(it) || (a11y && isViewWatcher(it)) }
        val flags = watchers.map { box.getSpanFlags(it) }
        watchers.forEach { box.removeSpan(it) }
        try {
            // The filler's mark comes off first. replace() keeps a mark that covers exactly the text it swaps,
            // so the new text stayed hidden and took no room, and the book seemed to end there.
            box.removeSpan(w)
            pieceTaken?.set(w.index, 1)
            box.replace(s0, e0, piece)
            fillersLeft--
            shownChars += e0 - s0
        } finally {
            watchers.forEachIndexed { i, x -> box.setSpan(x, 0, box.length, flags[i]) }
            // The layout first, so the TextView sees the new lines.
            watchers.sortedBy { if (isLayoutWatcher(it)) 0 else 1 }.forEach {
                it.onTextChanged(box, s0, e0 - s0, e0 - s0)
                if (!isLayoutWatcher(it)) it.afterTextChanged(box)
            }
            tv.requestLayout()
            tv.invalidate()
            // Pictures turned on or off while this piece was filler: the piece still has them as they were.
            if (waitingPictures.isNotEmpty()) {
                val inside = waitingPictures.subSet(s0, true, s0 + piece.length, false).toList()
                val density = resources.displayMetrics.density
                inside.forEach { waitingPictures.remove(it); setPicture(box, it, density, 0L) }
            }
            // A highlight's picture in this piece is a real picture now: mark it.
            if (ownRuns?.any { it.pictures.isNotEmpty() } == true) drawRuns()
        }
    }

    private fun isLayoutWatcher(x: Any) = x.javaClass.name.startsWith("android.text.DynamicLayout")
    private fun isViewWatcher(x: Any) = x.javaClass.name.startsWith("android.widget.TextView\$ChangeWatcher")

    /** A jump into a piece of a book that is still filler puts it in, and the next one, at once. */
    private fun showNear(c: Int) {
        val box = tv.editableText ?: return
        val sp = pieceSource ?: return
        val spacing = pieceSpacing ?: return
        val hidden = box.getSpans((c - PIECE).coerceAtLeast(0), (c + 2 * PIECE).coerceAtMost(box.length), Waiting::class.java)
        if (hidden.isEmpty()) return
        for (w in hidden) {
            val s0 = box.getSpanStart(w)
            val e0 = box.getSpanEnd(w)
            if (s0 >= 0) putPiece(box, w, realPiece(sp, s0, e0, spacing))
        }
        remeasure()
    }

    /** Which text is being shown, so a slow one that finishes late does not replace a newer one. */
    private var textToken = 0

    /** False while a long text is still being measured. Jumps wait for it. */
    var textReady = true
        private set(v) { if (field != v) { field = v; onReady(v) } }

    /** Called when a long text starts (false) and ends (true) being measured, to show a spinner. */
    var onReady: (Boolean) -> Unit = {}
    private var pendingWord = -1

    /** Set before the first [bind] of a document: it opens at this word, and the start never shows first. */
    var openAt = -1

    private var lastImageWidth = 0

    /** Swaps in the pictures that changed. False when the text is not ready for it, so it is built again. */
    private fun updatePictures(images: Map<Int, android.graphics.Bitmap?>, urls: Map<Int, String>): Boolean {
        val t = tv.text as? Spannable ?: return false
        val old = lastImages
        val changed = ArrayList<Int>()
        for (i in (old.keys + images.keys)) {
            if (old.containsKey(i) == images.containsKey(i) && old[i] === images[i]) continue
            if (i < 0 || i >= t.length) return false
            changed += i
        }
        lastImages = images
        lastImageUrls = urls
        // Each picture put in or taken out costs time for every look in the text, so a book with hundreds
        // of pictures froze the screen when they were turned on or off, and putting them in while the page
        // moved made scrolling jerky. Now they go in a few at a time, nearest first, only while the page is still.
        if (waitingPictures.isEmpty()) picturesTotal = 0
        waitingPictures.addAll(changed)
        picturesTotal += changed.size
        removeCallbacks(pictureStep)
        pictureStep.run()
        return true
    }

    /** Pictures still to go in, and how many there were: for a progress bar. Called with 0, 0 when all are in. */
    var onPicturesLeft: ((left: Int, total: Int) -> Unit)? = null
    private var picturesTotal = 0

    /** Picture changes not in the text yet, by their place. Far from your place, they wait until you come near. */
    private val waitingPictures = java.util.TreeSet<Int>()

    /** Until when a picture is still fading in. */
    private var fadeUntil = 0L
    private val fadeTick = object : Runnable {
        override fun run() { tv.invalidate(); if (SystemClock.uptimeMillis() < fadeUntil) postOnAnimation(this) }
    }

    /**
     * Puts in a few waiting picture changes, nearest your place first, then comes back on the next frame.
     * While the page moves or a finger is on it, it waits, so scrolling stays smooth. A picture above the
     * screen keeps the top line where it is. A picture still in a filler piece goes in with its piece.
     */
    private val pictureStep = object : Runnable {
        override fun run() {
            if (waitingPictures.isEmpty()) { reportPictures(); return }
            val now = SystemClock.uptimeMillis()
            if (fingerDown || now - maxOf(lastScrollAt, lastTouch) < 300) { postDelayed(this, 200); return }
            val t = tv.text as? Spannable
            val l = tv.layout
            if (t == null || l == null) { postDelayed(this, 200); return }
            val top = (scrollY - tv.paddingTop).coerceAtLeast(0)
            val first = l.getLineStart(l.getLineForVertical(top))
            val density = resources.displayMetrics.density
            val keep = doc?.let { d -> firstVisibleWord().takeIf { scrollY > 0 && it in d.words.indices }?.let { w -> lineTopOf(d, w)?.let { y -> w to y - scrollY } } }
            var any = false
            // Below the top of the screen first, then above it, each side nearest first.
            val order = waitingPictures.tailSet(first, true).iterator().asSequence() + waitingPictures.headSet(first, false).descendingIterator().asSequence()
            val picked = ArrayList<Int>()
            var skipped = 0
            for (i in order) {
                if (t.getSpans(i, i + 1, Waiting::class.java).isNotEmpty()) { skipped++; continue }
                picked += i
                if (picked.size >= 3) break
            }
            for (i in picked) {
                waitingPictures.remove(i)
                setPicture(t, i, density, now)
                any = true
                if (SystemClock.uptimeMillis() - now > 10) break
            }
            if (any) {
                keep?.let { (w, gap) -> doc?.let { d -> lineTopOf(d, w)?.let { y -> if (y - gap != scrollY) scrollTo(0, (y - gap).coerceAtLeast(0)) } } }
                fadeUntil = now + PICTURE_FADE_MS + 40
                removeCallbacks(fadeTick)
                postOnAnimation(fadeTick)
            }
            // Only pictures in filler pieces are left: they go in with their piece.
            val readyLeft = waitingPictures.size - (if (picked.isEmpty()) skipped else 0)
            if (!any || readyLeft <= 0) {
                if (ownRuns?.any { it.pictures.isNotEmpty() } == true) drawRuns()
                if (picked.isEmpty()) { picturesTotal = 0; onPicturesLeft?.invoke(0, 0); return }
            }
            reportPictures()
            postOnAnimation(this)
        }
    }

    /** When the count was last told, so the progress bar is told a few times a second, not every frame. */
    private var picturesToldAt = 0L

    private fun reportPictures() {
        val left = waitingPictures.size
        val now = SystemClock.uptimeMillis()
        if (left == 0) { picturesTotal = 0; if (ownRuns?.any { it.pictures.isNotEmpty() } == true) drawRuns() }
        else if (now - picturesToldAt < 150) return
        picturesToldAt = now
        onPicturesLeft?.invoke(left, maxOf(picturesTotal, left))
    }

    /** Shows or hides the picture at [i] the way [lastImages] says. A picture shown fades in from [fadeFrom]. */
    private fun setPicture(t: Spannable, i: Int, density: Float, fadeFrom: Long) {
        if (i >= t.length) return
        t.getSpans(i, i + 1, ImageBlock::class.java).forEach { t.removeSpan(it) }
        t.getSpans(i, i + 1, HiddenSpan::class.java).forEach { t.removeSpan(it) }
        if (lastImages.containsKey(i)) {
            val block = ImageBlock(lastImages[i], lastImageWidth, density, lastImageUrls[i]).also { it.fadeFrom = fadeFrom }
            t.setSpan(block, i, i + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        } else t.setSpan(HiddenSpan(), i, i + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    /** Moves the part of a long text that is drawn, so it always covers the screen with room to spare. */
    private fun moveDrawWindow() {
        val h = height
        if (h <= 0) return
        if (tv.height < h * 10) {
            if (tv.drawTop != Int.MIN_VALUE) { tv.drawTop = Int.MIN_VALUE; tv.drawBottom = Int.MAX_VALUE; tv.invalidate() }
            return
        }
        val t = scrollY - tv.top
        if (tv.drawTop != Int.MIN_VALUE && t - h >= tv.drawTop && t + 2 * h <= tv.drawBottom) return
        tv.drawTop = t - 3 * h
        tv.drawBottom = t + 4 * h
        tv.invalidate()
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        moveDrawWindow()
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        moveDrawWindow()
        trackPiece()
        lastScrollAt = SystemClock.uptimeMillis()
        onScrollDelta(t - oldt)
        // The reader dragged the text away from the spoken word: stop following and offer to sync.
        val now = SystemClock.uptimeMillis()
        if (now >= glidingUntil && now - lastTouch < 1500 && activeIdx >= 0) setPaused(true)
        if (now >= glidingUntil && now - lastTouch < 1500) onUserScroll(t - oldt, t == 0)
    }

    /** Called when a finger moved the text: by how much, and whether it is now at the very top. */
    var onUserScroll: (Int, Boolean) -> Unit = { _, _ -> }

    /** Our own scrolling (a glide back, or following along) is not the reader scrolling away. */
    private var glidingUntil = 0L

    /** Stops following, so the Sync button shows and the text stays where the reader put it. */
    fun pauseFollow() = setPaused(true)

    /** Follows the voice again from where it is now, with no glide. Used when listening starts on this page. */
    fun followAgain() = setPaused(false)

    /** True while follow-along is paused because the reader scrolled away. */
    var paused = false
        private set
    private var activeIdx = -1

    /** Called when follow-along pauses (true) or resumes (false). */
    var onAway: (Boolean) -> Unit = {}

    /** Set to offer "Listen from here" on picked words. Gets where the first picked word starts in the text. */
    var onListenFrom: ((Int) -> Unit)? = null

    /** The text follows a video. Holding a word offers Play here. */
    var playable = false

    /** A tap on a word plays from it. Off, only Play here in the hold menu does. */
    var tapPlays = true

    /** Called when a picture is held down. Gets where the picture sits in the text and its address. Return true
     * to say it was handled, so the words under the finger are not picked. */
    var onImageLongPress: ((at: Int, url: String?) -> Boolean)? = null

    /** Set to offer Note on picked words: highlight them and open the note. Gets the first and last word. */
    var onNote: ((Int, Int) -> Unit)? = null

    /** Set to offer Look up (a dictionary) on picked words. Gets the words and the sentence they are in. */
    var onLookUp: ((String, String) -> Unit)? = null

    /** Set to offer Search: find the picked words in the whole text. */
    var onFindText: ((String) -> Unit)? = null

    /** Set to offer Translate on picked words. */
    var onTranslate: ((String) -> Unit)? = null

    /**
     * Set to offer Which colour? on picked words: what highlight job they do, and why. Gets the first and
     * last word, their text and the paragraph around them. Shown only while the helper is on and AI works.
     */
    var onCoach: ((Int, Int, String, String) -> Unit)? = null

    /** Set to offer Edit on picked words, to fix a wrong word. Gets the first and last word and their text. */
    var onEditWords: ((Int, Int, String) -> Unit)? = null

    /** "Set reading place" in the menu for picked words: makes the first picked word your reading place. */
    var onSetPlace: ((Int) -> Unit)? = null

    /** Called when a word is tapped. Return true to say it was handled, so the view does not seek. */
    var onTapWord: (Int) -> Boolean = { false }

    /**
     * Paused because you picked words to highlight. Following then waits for Sync and never comes back by
     * itself, so the page stays on what you marked while the voice reads on.
     */
    private var held = false

    private fun setPaused(v: Boolean) {
        if (!v) held = false
        if (paused != v) { paused = v; onAway(v) }
    }

    /** Words were picked while the voice reads: stop following until Sync. */
    private fun hold() {
        if (activeIdx < 0) return
        held = true
        setPaused(true)
    }

    private fun yOfWord(word: Int): Int? {
        val d = doc ?: return null
        val layout = tv.layout ?: return null
        if (word !in d.words.indices) return null
        return layout.getLineTop(layout.getLineForOffset(d.words[word].charStart)) + tv.paddingTop
    }

    /** How much of the bottom of the view a bar covers, in pixels. A word behind it is out of sight. */
    var bottomCover = 0

    fun isVisible(word: Int): Boolean {
        val y = yOfWord(word) ?: return true
        // The whole line must be clear of the bar, not only its top edge.
        val line = tv.lineHeight
        return y >= scrollY - dp(20) && y + line <= scrollY + height - maxOf(dp(24), bottomCover)
    }

    /** True when the word sits in the upper part of the view, clear of whatever is docked under the text. */
    fun isComfortable(word: Int): Boolean {
        val y = yOfWord(word) ?: return true
        return y >= scrollY && y <= scrollY + height * 0.55f
    }

    /** Scroll back to the spoken word with an eased glide, and start following again. */
    fun resync(word: Int) {
        setPaused(false)
        val y = yOfWord(word) ?: return
        glideTo((y - height * 0.3f).toInt().coerceAtLeast(0))
    }

    // ---------- find in this video ----------

    private var matches: List<IntRange> = emptyList()
    private var current = -1

    /** While true, follow-along does not scroll, so it does not fight the search. */
    var searching = false

    private fun drawMatches() {
        tv.matches = matches.mapIndexed { i, r -> Mark(r.first, r.last + 1, if (i == current) MATCH_NOW else MATCH) }
    }

    /** Marks every match of [query] in this transcript. Returns how many there are and jumps to the first. */
    fun search(query: String): Int {
        clearSearch()
        val text = tv.text?.toString() ?: return 0
        val q = query.trim()
        if (q.length < 2) return 0
        val found = ArrayList<IntRange>()
        var i = text.indexOf(q, 0, ignoreCase = true)
        while (i >= 0 && found.size < 500) {
            found += i until i + q.length
            i = text.indexOf(q, i + q.length, ignoreCase = true)
        }
        matches = found
        if (found.isNotEmpty()) goToMatch(0)
        return found.size
    }

    /** Jumps to match [i], wrapping around. Returns the match number now shown, or -1 when there are none. */
    fun goToMatch(i: Int): Int {
        if (matches.isEmpty()) return -1
        val idx = ((i % matches.size) + matches.size) % matches.size
        current = idx
        drawMatches()
        val r = matches[idx]
        tv.layout?.let { l ->
            val y = l.getLineTop(l.getLineForOffset(r.first)) + tv.paddingTop
            glideTo((y - height * 0.3f).toInt().coerceAtLeast(0))
        }
        return idx
    }

    fun clearSearch() {
        matches = emptyList()
        current = -1
        tv.matches = emptyList()
    }

    private var glide: android.animation.ObjectAnimator? = null

    private fun glideTo(target: Int) {
        glidingUntil = SystemClock.uptimeMillis() + 700
        // Only one glide at a time. Two running together pull the page in two directions.
        glide?.cancel()
        glide = android.animation.ObjectAnimator.ofInt(this, "scrollY", scrollY, target).apply {
            duration = 480
            interpolator = android.view.animation.DecelerateInterpolator(1.7f)
            start()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        applySidePadding(w)
    }

    private fun applySidePadding(w: Int) {
        val st = style ?: return
        val max = st.maxWidthPx
        val base = if (st.sidePx >= 0) st.sidePx else dp(18)
        val top = if (st.topPx >= 0) st.topPx else dp(10)
        val side = if (w > max + base * 2) (w - max) / 2 else base
        if (tv.paddingLeft != side || tv.paddingTop != top) tv.setPadding(side, top, side, tv.paddingBottom)
    }

    // ---------- highlights and the active word ----------

    /**
     * [byWord] holds a colour index per word, or -1. [runs] is each highlight's words and colour, outer ones first.
     * Each is drawn on its own, so a highlight inside another one shows darker on top of it.
     */
    fun applyHighlights(byWord: IntArray, runs: List<HighlightRun>) {
        colors = byWord
        ownRuns = runs
        if (dragging == 0) {
            val open = runs.firstOrNull { it.id == pinned }
            if (pinned != null && open == null) stopResize() else if (open != null) pinWords = open.words
        }
        drawRuns()
    }

    private fun drawRuns() {
        val runs = ownRuns ?: return
        val d = doc ?: return
        val s = style ?: return
        val out = ArrayList<Mark>()
        val pics = ArrayList<Mark>()
        val text = tv.text as? Spanned
        for (run in runs) {
            val r = if (run.id == pinned) pinWords ?: run.words else run.words
            val c = run.color
            // Its pictures: between the word before it and the word after it, so a picture just past either end counts.
            if (run.pictures.isNotEmpty() && text != null && d.words.isNotEmpty()) {
                val from = d.words.getOrNull(r.first - 1)?.charEnd ?: 0
                val to = (d.words.getOrNull(r.last + 1)?.charStart ?: text.length).coerceAtMost(text.length)
                if (from < to) for (b in text.getSpans(from, to, ImageBlock::class.java)) {
                    if (b.url != null && b.url in run.pictures) {
                        val at = text.getSpanStart(b)
                        pics += Mark(at, at + 1, HighlightColors[c.coerceIn(HighlightColors.indices)].ui.toInt())
                    }
                }
            }
            if (run.pictureOnly) continue
            var i = r.first.coerceAtLeast(0)
            val last = r.last.coerceAtMost(d.words.lastIndex)
            while (i <= last) {
                var j = i
                // A run stops at the end of a paragraph, so the time stamp on the next one stays clean.
                while (j < last && !breakBetween(d, j)) j++
                out += if (run.style == 0) Mark(d.words[i].charStart, d.words[j].charEnd, tint(c, s))
                    else Mark(d.words[i].charStart, d.words[j].charEnd, HighlightColors[c.coerceIn(HighlightColors.indices)].ui.toInt(), run.style)
                i = j + 1
            }
        }
        tv.highlights = out
        tv.pictureMarks = pics
        showPins()
    }

    private var ownRuns: List<HighlightRun>? = null

    /** [byWord] holds a colour index per word, or -1. */
    fun applyHighlights(byWord: IntArray) {
        ownRuns = null
        colors = byWord
        val d = doc ?: return
        val s = style ?: return
        val runs = ArrayList<Mark>()
        var i = 0
        while (i < byWord.size && i < d.words.size) {
            val c = byWord[i]
            if (c < 0) {
                i++
                continue
            }
            var j = i
            // A run stops at the end of a paragraph, so the time stamp on the next one stays clean.
            while (j + 1 < byWord.size && j + 1 < d.words.size && byWord[j + 1] == c && !breakBetween(d, j)) j++
            runs += Mark(d.words[i].charStart, d.words[j].charEnd, tint(c, s))
            i = j + 1
        }
        tv.highlights = runs
    }

    private fun breakBetween(d: TranscriptDoc, word: Int): Boolean {
        val nl = d.text.indexOf('\n', d.words[word].charEnd)
        return nl in 0 until d.words[word + 1].charStart
    }

    private fun tint(index: Int, s: ReaderStyle): Int {
        val ui = HighlightColors[index.coerceIn(HighlightColors.indices)].ui.toInt()
        return (ui and 0x00FFFFFF) or ((s.highlightAlpha * 255).toInt() shl 24)
    }

    /** Each entry is a run of words with a note, and the colour of that highlight. */
    fun applyNotes(runs: List<Pair<IntRange, Int>>) {
        val d = doc ?: return
        tv.noted = runs.mapNotNull { (w, c) ->
            val a = d.words.getOrNull(w.first) ?: return@mapNotNull null
            val b = d.words.getOrNull(w.last) ?: return@mapNotNull null
            Mark(a.charStart, b.charEnd, HighlightColors[c.coerceIn(HighlightColors.indices)].ui.toInt())
        }
    }

    fun setActive(word: Int) {
        val d = doc ?: return
        val s = style ?: return
        activeIdx = word
        val w = d.words.getOrNull(word)
        tv.setSpoken(w?.let { it.charStart until it.charEnd }, (s.accent and 0x00FFFFFF) or 0x66000000)
    }

    /** Scroll to keep [word] in view. Backs off while the reader is touching or selecting. */
    fun follow(word: Int) {
        val d = doc ?: return
        if (word !in d.words.indices) return
        if (searching) return
        // Picked words, or an open highlight with its handles: the page stays put for you.
        if (tv.hasSelection() || pinned != null) { hold(); return }
        // You scrolled away: the page stays where you put it, even when the voice comes near again.
        // Only Sync (or starting to listen again) makes it follow.
        if (paused) return
        if (SystemClock.uptimeMillis() - lastTouch < 1500) return
        val layout = tv.layout ?: return
        val line = layout.getLineForOffset(d.words[word].charStart)
        val y = layout.getLineTop(line) + tv.paddingTop
        if (y < scrollY + height * 0.12f || y > scrollY + height * 0.62f) {
            glidingUntil = SystemClock.uptimeMillis() + 900
            smoothScrollTo(0, (y - height * 0.3f).toInt().coerceAtLeast(0))
        }
    }

    /** The first word at the top of the view: where the reader is. -1 before the text is laid out. */
    fun firstVisibleWord(): Int {
        val d = doc ?: return -1
        val l = tv.layout ?: return -1
        val line = l.getLineForVertical((scrollY - tv.paddingTop).coerceAtLeast(0))
        return d.wordAtChar(l.getLineStart(line))
    }

    /** The word on the line [fraction] of the way down the screen. */
    fun wordAtScreen(fraction: Float): Int {
        val d = doc ?: return -1
        val l = tv.layout ?: return -1
        val line = l.getLineForVertical((scrollY + (height * fraction).toInt() - tv.paddingTop).coerceAtLeast(0))
        return d.wordAtChar(l.getLineStart(line))
    }

    /** How far down the page is, from 0 to 1. */
    fun progress(): Float {
        // While a book's pieces still go in, the page's height is not its real height: count words instead.
        if (fillersLeft > 0) doc?.let { d -> return (firstVisibleWord().toFloat() / d.words.size.coerceAtLeast(1)).coerceIn(0f, 1f) }
        val range = (tv.height - height).coerceAtLeast(1)
        return (scrollY.toFloat() / range).coerceIn(0f, 1f)
    }

    /** Each paragraph as plain text, for Listen. */
    fun paragraphTexts(): List<String> {
        val d = doc ?: return emptyList()
        return d.paras.map { d.text.substring(it.charStart.coerceIn(0, d.text.length), it.charEnd.coerceIn(0, d.text.length)) }
    }

    /** The paragraph at the top of the view. */
    fun paraAtTop(): Int {
        val d = doc ?: return 0
        val w = firstVisibleWord()
        if (w < 0) return 0
        return d.paras.indexOfFirst { w <= it.lastWord }.coerceAtLeast(0)
    }

    /** Glides to paragraph [i], so the page follows the voice. */
    fun followPara(i: Int) {
        val p = doc?.paras?.getOrNull(i) ?: return
        if (p.firstWord >= 0) scrollToWord(p.firstWord)
    }

    /** Puts the line of [word] at the top of the view at once, with no glide. Used to open where you left off. */
    fun jumpToWord(word: Int) {
        val d = doc ?: return
        if (word !in d.words.indices) return
        if (!textReady) { pendingWord = word; return }
        showNear(d.words[word].charStart)
        val layout = tv.layout ?: return
        val y = layout.getLineTop(layout.getLineForOffset(d.words[word].charStart)) + tv.paddingTop
        scrollTo(0, (y - dp(12)).coerceAtLeast(0))
    }

    private fun lineTopOf(d: TranscriptDoc, word: Int): Int? {
        val layout = tv.layout ?: return null
        return layout.getLineTop(layout.getLineForOffset(d.words[word].charStart)) + tv.paddingTop
    }

    fun scrollToWord(word: Int) {
        val d = doc ?: return
        if (word !in d.words.indices) return
        if (!textReady) { pendingWord = word; return }
        showNear(d.words[word].charStart)
        val layout = tv.layout ?: return
        val y = layout.getLineTop(layout.getLineForOffset(d.words[word].charStart)) + tv.paddingTop
        setPaused(false)
        glideTo((y - height * 0.25f).toInt().coerceAtLeast(0))
    }

    // ---------- tap to seek ----------

    private val tapDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            if (tv.hasSelection()) return false
            val d = doc ?: return false
            val off = tv.getOffsetForPosition(e.x, e.y)
            val w = d.wordAtChar(off)
            // A tap near the left or right edge turns a page, like a book. A highlight there still opens.
            val onMark = w >= 0 && (colors.getOrNull(w) ?: -1) >= 0
            if ((tapEdges || paged) && !onMark && pinned == null && width > 0) {
                val edge = width * if (paged) 0.3f else 0.22f
                if (e.x < edge) { page(false); return false }
                if (e.x > width - edge) { page(true); return false }
            }
            if (w >= 0 && !onTapWord(w) && tapPlays) onSeek(d.words[w].start)
            return false
        }
    })

    // ---------- page turns, jumps and auto scroll ----------

    /** When true, a tap on the left or right edge moves back or on by one screen. */
    var tapEdges = false

    /** Called after a page turn or a jump, so the reader can save where you are. */
    var onMoved: () -> Unit = {}

    private fun maxScroll() = (tv.height - height).coerceAtLeast(0)

    /** Moves one screen on (or back), keeping two lines of the last screen so you do not lose your place. */
    fun page(forward: Boolean) {
        stopAutoScroll()
        if (paged) { turnPage(forward); return }
        val line = tv.lineHeight
        val step = (height - line * 2 - dp(24)).coerceAtLeast(line)
        val target = (scrollY + if (forward) step else -step).coerceIn(0, maxScroll())
        glidingUntil = SystemClock.uptimeMillis() + 500
        glide?.cancel()
        glide = android.animation.ObjectAnimator.ofInt(this, "scrollY", scrollY, target).apply {
            duration = 220
            interpolator = android.view.animation.DecelerateInterpolator(1.4f)
            addListener(object : android.animation.AnimatorListenerAdapter() { override fun onAnimationEnd(a: android.animation.Animator) { onMoved() } })
            start()
        }
    }

    /**
     * Where the next (or last) page starts: always at the top of a line, so no line is cut in half.
     * The next page starts at the first line that did not fit whole on this one.
     */
    private fun pageTarget(forward: Boolean): Int {
        val l = tv.layout ?: return scrollY
        val pad = tv.paddingTop
        // The page is the whole screen: the view can sit lower than the screen's top, with the text
        // showing above it. A page leaves room at the top for the chapter name and at the bottom for
        // the page number.
        val loc = IntArray(2).also { getLocationOnScreen(it) }
        val y0 = loc[1]
        val screen = rootView.height.takeIf { it > 0 } ?: (height + y0)
        val top = pageTop
        val bottom = pageBottom
        val room = (screen - top - bottom).coerceAtLeast(tv.lineHeight)
        fun topOf(line: Int) = l.getLineTop(line) + pad
        fun bottomOf(line: Int) = l.getLineBottom(line) + pad
        // Content y at the top of the page's room, and at its bottom.
        val start = scrollY - y0 + top
        val end = start + room
        return if (forward) {
            val last = l.getLineForVertical((end - pad).coerceAtLeast(0))
            // The line at the bottom was cut: it starts the next page.
            val next = if (bottomOf(last) <= end) last + 1 else last
            if (next >= l.lineCount) maxScroll() else (topOf(next) + y0 - top).coerceIn(0, maxScroll())
        } else {
            if (start - room <= pad) return 0
            // The page before ends just above where this one starts.
            var first = l.getLineForVertical((start - room - pad).coerceAtLeast(0))
            if (topOf(first) < start - room) first += 1
            (topOf(first.coerceAtMost(l.lineCount - 1)) + y0 - top).coerceIn(0, maxScroll())
        }
    }

    /** Room kept clear at the top and bottom of a page, in pixels. */
    var pageTop = dp(64)
    var pageBottom = dp(56)

    /** Called as a page turns, so the reader can hide its bars. */
    var onPageTurn: () -> Unit = {}

    private var turning: android.animation.Animator? = null

    /** One page on or back. The text slides out to the side it goes, and the new page slides in from the other. */
    private fun turnPage(forward: Boolean) {
        val target = pageTarget(forward)
        if (target == scrollY) return
        onPageTurn()
        turning?.cancel()
        glide?.cancel()
        val shift = dp(36).toFloat() * if (forward) -1 else 1
        glidingUntil = SystemClock.uptimeMillis() + 500
        val out = android.animation.ObjectAnimator.ofPropertyValuesHolder(
            tv,
            android.animation.PropertyValuesHolder.ofFloat("translationX", 0f, shift),
            android.animation.PropertyValuesHolder.ofFloat("alpha", 1f, 0f),
        ).apply { duration = 110; interpolator = android.view.animation.AccelerateInterpolator() }
        val back = android.animation.ObjectAnimator.ofPropertyValuesHolder(
            tv,
            android.animation.PropertyValuesHolder.ofFloat("translationX", -shift, 0f),
            android.animation.PropertyValuesHolder.ofFloat("alpha", 0f, 1f),
        ).apply { duration = 170; interpolator = android.view.animation.DecelerateInterpolator(1.4f) }
        out.addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(a: android.animation.Animator) { scrollTo(0, target) }
        })
        turning = android.animation.AnimatorSet().apply {
            playSequentially(out, back)
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) { tv.translationX = 0f; tv.alpha = 1f; onMoved() }
                override fun onAnimationCancel(a: android.animation.Animator) { tv.translationX = 0f; tv.alpha = 1f; scrollTo(0, target) }
            })
            start()
        }
    }

    /** Jumps to a place from 0 (the start) to 1 (the end), at once. */
    fun jumpToFraction(f: Float) {
        stopAutoScroll()
        glide?.cancel()
        glidingUntil = SystemClock.uptimeMillis() + 300
        if (fillersLeft > 0) doc?.let { d -> jumpToWord((d.words.size * f.coerceIn(0f, 1f)).toInt().coerceAtMost(d.words.size - 1)); onMoved(); return }
        scrollTo(0, (maxScroll() * f.coerceIn(0f, 1f)).toInt())
        onMoved()
    }

    /** The word at a place from 0 to 1, without moving. */
    fun wordAtFraction(f: Float): Int {
        val d = doc ?: return -1
        if (fillersLeft > 0) return (d.words.size * f.coerceIn(0f, 1f)).toInt().coerceAtMost(d.words.size - 1)
        val l = tv.layout ?: return -1
        val y = (maxScroll() * f.coerceIn(0f, 1f)).toInt()
        return d.wordAtChar(l.getLineStart(l.getLineForVertical((y - tv.paddingTop).coerceAtLeast(0))))
    }

    /** Pages, where one page is one screen. Zero before the text is laid out. */
    fun pageCount(): Int {
        if (height <= 0 || tv.height <= 0) return 0
        // Part of a book is still filler: guess from the part that is laid out.
        val lay = tv.layout
        if (fillersLeft > 0 && shownChars > 0 && lay != null) {
            val all = lay.height.toLong() * tv.length() / shownChars + tv.paddingTop + tv.paddingBottom
            return ((all + height - 1) / height).toInt().coerceAtLeast(1)
        }
        return ((tv.height + height - 1) / height).coerceAtLeast(1)
    }

    /** The page on screen now, from 1. */
    fun pageNow(): Int = when {
        height <= 0 -> 0
        fillersLeft > 0 -> pageAt(progress())
        else -> (scrollY / height + 1).coerceAtMost(pageCount().coerceAtLeast(1))
    }

    /** The page at a place from 0 to 1. */
    fun pageAt(f: Float): Int = when {
        height <= 0 -> 0
        fillersLeft > 0 -> ((pageCount() - 1) * f.coerceIn(0f, 1f)).toInt() + 1
        else -> ((maxScroll() * f.coerceIn(0f, 1f)).toInt() / height + 1).coerceAtMost(pageCount().coerceAtLeast(1))
    }

    /** Where [word] sits, from 0 to 1, or -1 before the text is laid out. */
    fun fractionOfWord(word: Int): Float {
        val y = yOfWord(word) ?: return -1f
        val max = maxScroll()
        return if (max <= 0) 0f else ((y - dp(12)).toFloat() / max).coerceIn(0f, 1f)
    }

    private var autoSpeed = 0f
    private var autoLast = 0L
    private var autoCarry = 0f

    /** True while the page moves by itself. */
    val autoScrolling: Boolean get() = autoSpeed > 0f

    /** Called when auto scroll stops by itself: at the end, or when a finger touches the page. */
    var onAutoScrollStop: () -> Unit = {}

    private val autoStep = object : Runnable {
        override fun run() {
            if (autoSpeed <= 0f) return
            val now = SystemClock.uptimeMillis()
            val dt = (now - autoLast).coerceIn(0, 100)
            autoLast = now
            autoCarry += autoSpeed * resources.displayMetrics.density * dt / 1000f
            val px = autoCarry.toInt()
            if (px > 0) {
                autoCarry -= px
                glidingUntil = now + 200
                scrollBy(0, px)
            }
            if (scrollY >= maxScroll()) { stopAutoScroll(); onAutoScrollStop(); onMoved(); return }
            postOnAnimation(this)
        }
    }

    /** Moves the page by itself at [dpPerSecond]. 0 stops it. */
    fun autoScroll(dpPerSecond: Float) {
        val was = autoSpeed > 0f
        autoSpeed = dpPerSecond.coerceAtLeast(0f)
        if (autoSpeed > 0f && !was) { autoLast = SystemClock.uptimeMillis(); autoCarry = 0f; postOnAnimation(autoStep) }
        if (autoSpeed <= 0f) removeCallbacks(autoStep)
    }

    fun stopAutoScroll() {
        if (autoSpeed <= 0f) return
        autoSpeed = 0f
        removeCallbacks(autoStep)
    }

    /** A finger is on the page. A scroll now is the reader's own, not a handle drag or follow-along. */
    private var fingerDown = false

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> fingerDown = true
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                fingerDown = false
                // The finger lifted after a scroll: the menu comes back once the page settles.
                if (liveMode != null) { removeCallbacks(revealMenu); postDelayed(revealMenu, 300) }
            }
        }
        if (ev.actionMasked == MotionEvent.ACTION_DOWN && autoSpeed > 0f) { stopAutoScroll(); onAutoScrollStop() }
        return super.dispatchTouchEvent(ev)
    }

    // ---------- selection ----------

    private fun dot(color: Long) = ShapeDrawable(OvalShape()).apply {
        intrinsicWidth = dp(26)
        intrinsicHeight = dp(26)
        paint.color = color.toInt()
    }

    /** The word under the finger when the pick started. */
    private var heldWord = -1

    /** The verse in the words picked now, if any. */
    private var verse: String? = null

    private var selMenu: SelectionMenu? = null
    private var liveMode: ActionMode? = null

    /** The menu comes back where the picked words are, once the page stops scrolling. */
    private val revealMenu = Runnable {
        if (liveMode == null) return@Runnable
        // Still scrolling with a finger: wait for it to lift.
        if (fingerDown) return@Runnable
        val r = selectionRect()
        // A pick scrolled off screen keeps its menu hidden until it is back in view.
        if (r.height() > 0) selMenu?.reveal(r)
    }

    /** Where the words were on screen at the last scroll check. */
    private val lastWordsAt = IntArray(2)

    /** Any scroll on the page moves the words away from the menu. */
    private val menuScroll = android.view.ViewTreeObserver.OnScrollChangedListener {
        // This hears every scroll in the window, the menu's own list too. Only a move of the words counts.
        val at = IntArray(2).also { tv.getLocationInWindow(it) }
        val moved = at[0] != lastWordsAt[0] || at[1] != lastWordsAt[1]
        lastWordsAt[0] = at[0]; lastWordsAt[1] = at[1]
        if (!moved) return@OnScrollChangedListener
        val m = selMenu ?: return@OnScrollChangedListener
        val mode = liveMode ?: return@OnScrollChangedListener
        if (!m.showing || mode !== liveMode) return@OnScrollChangedListener
        // Like Android's own menu: the words stay picked, the menu fades while the page moves, and it comes
        // back by the words once the page stops and the finger is off.
        m.hide()
        removeCallbacks(revealMenu)
        postDelayed(revealMenu, 300)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnScrollChangedListener(menuScroll)
        onScreen = true
    }


    /** The picked words, in window pixels, for placing the menu. */
    private fun selectionRect(): android.graphics.Rect {
        val l = tv.layout ?: return android.graphics.Rect()
        val a = minOf(tv.selectionStart, tv.selectionEnd).coerceAtLeast(0)
        val b = maxOf(tv.selectionStart, tv.selectionEnd).coerceAtLeast(0)
        val la = l.getLineForOffset(a)
        val lb = l.getLineForOffset(b)
        val loc = IntArray(2)
        tv.getLocationInWindow(loc)
        val ox = loc[0] + tv.totalPaddingLeft
        val oy = loc[1] + tv.totalPaddingTop
        val left = if (la == lb) l.getPrimaryHorizontal(a) else (la..lb).minOf { l.getLineLeft(it) }
        val right = if (la == lb) l.getPrimaryHorizontal(b) else (la..lb).maxOf { l.getLineRight(it) }
        // Only the part on screen counts, so a long pick still gets its menu in view.
        val view = IntArray(2).also { getLocationInWindow(it) }
        val top = (oy + l.getLineTop(la)).coerceAtLeast(view[1])
        val bottom = (oy + l.getLineBottom(lb)).coerceAtMost(view[1] + height)
        return android.graphics.Rect(ox + left.toInt(), top, ox + right.toInt(), bottom.coerceAtLeast(top))
    }

    private fun selectionItem(id: Int, label: String): SelectionItem {
        val i = androidx.compose.material.icons.Icons.Rounded
        return when {
            id >= ID_COLOR && id < ID_COLOR + HighlightColors.size ->
                SelectionItem(id, label, null, dot = androidx.compose.ui.graphics.Color((HighlightColors.getOrNull(id - ID_COLOR) ?: HighlightColors.first()).ui))
            else -> SelectionItem(id, label, when (id) {
                ID_PLAY -> i.PlayArrow
                ID_LISTEN -> i.Headphones
                ID_NOTE -> i.EditNote
                ID_LOOKUP -> i.TravelExplore
                ID_COPY -> i.ContentCopy
                ID_SENTENCE -> i.ShortText
                ID_PARAGRAPH -> i.Subject
                ID_PLACE -> i.BookmarkAdd
                ID_COACH -> i.Palette
                ID_FIND -> i.Search
                ID_TRANSLATE -> i.Translate
                ID_EDIT -> i.Edit
                ID_BIBLE -> i.MenuBook
                ID_ERASE -> i.FormatColorReset
                else -> null
            })
        }
    }

    private fun selectionCallback() = object : ActionMode.Callback2() {
        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
            if (style?.highlighterOn == false) return false
            hold()
            // The word the finger is on, before the pick grows to a sentence.
            heldWord = doc?.wordAtChar(tv.selectionStart.coerceAtLeast(0)) ?: -1
            expand(style?.holdSelects ?: "word")
            menu.clear()
            // One button to highlight. The colour is picked afterwards, in the note bar.
            menu.add(Menu.NONE, ID_COLOR + currentColor, 0, "Highlight")
                .setIcon(dot(HighlightColors.getOrNull(currentColor)?.ui ?: HighlightColors.first().ui))
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS or MenuItem.SHOW_AS_ACTION_WITH_TEXT)
            // First in the extra items, so it is never cut off at the bottom of the list.
            if (onCoach != null && app.obsi.core.ai.ColourCoach.shown(context)) menu.add(Menu.NONE, ID_COACH, 2, "Which colour?")
            menu.add(Menu.NONE, ID_SENTENCE, 2, "Sentence").setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
            menu.add(Menu.NONE, ID_PARAGRAPH, 3, "Paragraph").setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
            // Read aloud from the first picked word.
            if (onListenFrom != null) menu.add(Menu.NONE, ID_LISTEN, 1, "Listen").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
            if (playable) menu.add(Menu.NONE, ID_PLAY, 1, "Play here").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
            menu.add(Menu.NONE, ID_COPY, 4, "Copy")
            if (onNote != null) menu.add(Menu.NONE, ID_NOTE, 1, "Note").setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
            if (onLookUp != null) menu.add(Menu.NONE, ID_LOOKUP, 1, "Look up").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
            if (onFindText != null) menu.add(Menu.NONE, ID_FIND, 6, "Search")
            if (onTranslate != null) menu.add(Menu.NONE, ID_TRANSLATE, 6, "Translate")
            if (onEditWords != null) menu.add(Menu.NONE, ID_EDIT, 6, "Edit")
            if (onSetPlace != null) menu.add(Menu.NONE, ID_PLACE, 1, "Set reading place").setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
            // A Bible verse in the words opens in Obsi Bible.
            val picked = tv.text.subSequence(tv.selectionStart.coerceAtLeast(0), tv.selectionEnd.coerceAtLeast(0)).toString()
            verse = app.obsi.core.link.VerseRefs.find(picked)
            verse?.let { menu.add(Menu.NONE, ID_BIBLE, 5, "Open $it") }
            // Only when there is a highlight here to take off.
            val here = doc?.wordsInSelection(tv.selectionStart.coerceAtLeast(0), tv.selectionEnd.coerceAtLeast(0))
            if (here != null && here.any { colors.getOrElse(it) { -1 } >= 0 }) menu.add(Menu.NONE, ID_ERASE, 4, "Remove highlight")
            // The same buttons, drawn in the Obsi look instead of Android's grey bar.
            val picks = (0 until menu.size()).map { menu.getItem(it) }
                .sortedBy { MENU_ORDER.indexOf(if (it.itemId >= ID_COLOR && it.itemId < ID_COLOR + HighlightColors.size) ID_COLOR else it.itemId).let { i -> if (i < 0) 99 else i } }
                .map { selectionItem(it.itemId, it.title.toString()) }
            // The items stay in the menu here. Some phones (Samsung) drop a selection whose menu starts empty,
            // and then no handles show. They are taken out in onPrepareActionMode, so Android's bar stays empty.
            liveMode = mode
            val m = selMenu ?: SelectionMenu(this@TranscriptView) { id -> liveMode?.let { act(it, id) } }.also { selMenu = it }
            post { if (liveMode === mode) m.show(picks, selectionRect()) }
            return true
        }

        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
            // Android may add its own buttons here. Only the Obsi menu shows.
            menu.clear()
            return true
        }

        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean = act(mode, id)

        fun act(mode: ActionMode, id: Int): Boolean {
            val d = doc ?: return false
            val range = d.wordsInSelection(tv.selectionStart.coerceAtLeast(0), tv.selectionEnd.coerceAtLeast(0))
            when (id) {
                ID_SENTENCE -> { expand("sentence"); mode.invalidateContentRect(); return true }
                ID_PARAGRAPH -> { expand("paragraph"); mode.invalidateContentRect(); return true }
                ID_COPY -> {
                    if (range != null) {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("Transcript", d.plainText(range.first, range.last)))
                    }
                }
                ID_ERASE -> range?.let { onErase(it.first, it.last) }
                ID_PLAY -> range?.let { r -> d.words.getOrNull(heldWord.takeIf { it in r } ?: r.first)?.let { w -> onSeek(w.start) } }
                ID_LISTEN -> range?.let { r -> d.words.getOrNull(r.first)?.let { w -> onListenFrom?.invoke(w.charStart) } }
                ID_BIBLE -> verse?.let { app.obsi.core.link.VerseRefs.open(context, it) }
                ID_NOTE -> range?.let { onNote?.invoke(it.first, it.last) }
                ID_LOOKUP -> range?.let { r ->
                    // A dictionary wants a word. When a whole sentence is picked, the word under the finger is used.
                    val held = if (r.last - r.first > 2) heldWord.takeIf { it in r } else null
                    val words = if (held != null) d.plainText(held, held) else d.plainText(r.first, r.last)
                    onLookUp?.invoke(words.trim(), sentenceAt(tv.selectionStart.coerceAtLeast(0)))
                }
                ID_FIND -> range?.let { onFindText?.invoke(d.plainText(it.first, it.last).trim()) }
                ID_TRANSLATE -> range?.let { onTranslate?.invoke(d.plainText(it.first, it.last).trim()) }
                ID_COACH -> range?.let { r0 ->
                    // A colour is for a sentence or a part of one, not a lone word: one or two words grow to their sentence.
                    val r = if (r0.last - r0.first < 2) {
                        expand("sentence")
                        d.wordsInSelection(tv.selectionStart.coerceAtLeast(0), tv.selectionEnd.coerceAtLeast(0)) ?: r0
                    } else r0
                    paintChars = minOf(tv.selectionStart, tv.selectionEnd).coerceAtLeast(0) until maxOf(tv.selectionStart, tv.selectionEnd).coerceAtLeast(0)
                    onCoach?.invoke(r.first, r.last, d.plainText(r.first, r.last).trim(), paragraphAround(tv.selectionStart, tv.selectionEnd))
                }
                ID_EDIT -> range?.let { onEditWords?.invoke(it.first, it.last, d.plainText(it.first, it.last).trim()) }
                ID_PLACE -> range?.let { onSetPlace?.invoke(it.first) }
                else -> if (id >= ID_COLOR && id < ID_COLOR + HighlightColors.size && range != null) {
                    tv.performHapticFeedback(android.view.HapticFeedbackConstants.CONTEXT_CLICK)
                    paintChars = minOf(tv.selectionStart, tv.selectionEnd).coerceAtLeast(0) until maxOf(tv.selectionStart, tv.selectionEnd).coerceAtLeast(0)
                    onPaint(range.first, range.last, id - ID_COLOR)
                }
            }
            mode.finish()
            return true
        }

        override fun onDestroyActionMode(mode: ActionMode) {
            if (liveMode === mode) { liveMode = null; selMenu?.dismiss() }
            val t = tv.text
            if (t is Spannable) Selection.removeSelection(t)
        }

        override fun onGetContentRect(mode: ActionMode, view: View, outRect: android.graphics.Rect) {
            super.onGetContentRect(mode, view, outRect)
            // A handle was dragged or the pick grew: the menu follows the words.
            if (liveMode === mode) post { selMenu?.move(selectionRect()) }
        }
    }

    /** The sentence around character [at], so a word you keep is remembered in its place. */
    private fun sentenceAt(at: Int): String {
        val t = tv.text ?: return ""
        if (at !in 0..t.length) return ""
        val stops = ".!?\n"
        var a = at
        while (a > 0 && at - a < 300 && t[a - 1] !in stops) a--
        var b = at
        while (b < t.length && b - at < 300 && t[b] !in stops) b++
        return t.subSequence(a, (b + 1).coerceAtMost(t.length)).toString().trim()
    }

    /** The paragraph the picked words are in, cut to about 600 letters around them. */
    private fun paragraphAround(start: Int, end: Int): String {
        val t = tv.text ?: return ""
        val a0 = minOf(start, end).coerceIn(0, t.length)
        val b0 = maxOf(start, end).coerceIn(0, t.length)
        val a = t.lastIndexOf('\n', (a0 - 1).coerceAtLeast(0)).let { if (it < 0 || a0 == 0) 0 else it + 1 }.coerceAtLeast(a0 - 300)
        val b = t.indexOf('\n', b0).let { if (it < 0) t.length else it }.coerceAtMost(b0 + 300)
        return t.subSequence(a, b).toString().trim()
    }

    /** Grow the selection to a whole sentence or paragraph. */
    private fun expand(kind: String) {
        val t = tv.text as? Spannable ?: return
        var a = tv.selectionStart
        var b = tv.selectionEnd
        if (a < 0 || b < 0) return
        if (a > b) { val x = a; a = b; b = x }
        when (kind) {
            "paragraph" -> {
                a = t.lastIndexOf('\n', (a - 1).coerceAtLeast(0)).let { if (it < 0 || a == 0) 0 else it + 1 }
                b = t.indexOf('\n', b).let { if (it < 0) t.length else it }
            }
            "sentence" -> {
                var s = a
                while (s > 0) {
                    val c = t[s - 1]
                    if (c == '\n') break
                    if ((c == '.' || c == '?' || c == '!') && s < t.length && t[s].isWhitespace()) break
                    s--
                }
                while (s < t.length && t[s].isWhitespace()) s++
                var e = maxOf(b, a)
                while (e < t.length) {
                    val c = t[e]
                    if (c == '\n') break
                    e++
                    if (c == '.' || c == '?' || c == '!') break
                }
                a = s
                b = e
            }
            else -> return
        }
        if (b > a) Selection.setSelection(t, a, b)
    }

    private companion object {
        /** Text longer than this (about 40,000 words) is laid out the quick way. */
        const val HUGE_TEXT = 250_000

        /** How many letters of a whole book are added at a time. */
        const val PIECE = 8_000

        /** How many pieces after the one on screen hold their real text, and how many before. */
        const val AHEAD = 4
        const val BEHIND = 2
        const val ID_COLOR = 100
        const val ID_ERASE = 200
        const val ID_COPY = 201
        const val ID_SENTENCE = 202
        const val ID_PARAGRAPH = 203
        const val ID_BIBLE = 204
        const val ID_LISTEN = 205
        const val ID_NOTE = 206
        const val ID_LOOKUP = 207
        const val ID_FIND = 208
        const val ID_TRANSLATE = 209
        const val ID_EDIT = 210
        const val ID_PLACE = 211
        const val ID_COACH = 212
        const val ID_PLAY = 213

        /** The order in the Obsi menu. The first four are the big buttons. */
        val MENU_ORDER = listOf(ID_COLOR, ID_PLAY, ID_LISTEN, ID_NOTE, ID_LOOKUP, ID_COPY, ID_SENTENCE, ID_PARAGRAPH, ID_PLACE, ID_COACH, ID_FIND, ID_TRANSLATE, ID_EDIT, ID_BIBLE, ID_ERASE)
        const val MATCH = 0x66FFD54F
        const val MATCH_NOW = 0xCCFF9800.toInt()
    }
}

/**
 * Makes every line [total] pixels tall, with the spare room above the text instead of below it. The empty
 * line between two paragraphs is [blank] pixels tall, so the paragraph gap can be set apart from it.
 */
private class SpaceAbove(private val total: Int, private val blank: Int = total) : android.text.style.LineHeightSpan {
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
private object ArticleSpans {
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

private fun blend(a: Int, b: Int, t: Float): Int {
    fun ch(x: Int, sh: Int) = (x shr sh) and 0xFF
    fun mix(sh: Int) = (ch(a, sh) + (ch(b, sh) - ch(a, sh)) * t).toInt()
    return (0xFF shl 24) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
}

/** Soft colours for comment authors, so one person is easy to follow down a thread. */
private val AuthorHues = intArrayOf(
    0xFFE0896A.toInt(), 0xFF7FB2E5.toInt(), 0xFF8CC79A.toInt(), 0xFFD7A65E.toInt(),
    0xFFB79AE0.toInt(), 0xFF6CC4C0.toInt(), 0xFFE08FB4.toInt(), 0xFFA9B76A.toInt(),
)

/** One colour per reply level, like most Reddit apps, so a level can be followed down the screen. */
private val LevelHues = intArrayOf(
    0xFF7FB2E5.toInt(), 0xFF8CC79A.toInt(), 0xFFD7A65E.toInt(), 0xFFE0896A.toInt(),
    0xFFB79AE0.toInt(), 0xFF6CC4C0.toInt(),
)

/**
 * A reply sits in from its parent. Each level has a line in its own colour. The line of the comment's
 * own level is strong, so it is clear which column the reply hangs from; the lines of the levels above
 * are faint, so the eye can still follow them past it.
 */
private class ThreadLines(level: Int, private val muted: Int, private val density: Float) : android.text.style.LeadingMarginSpan {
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
private class ThreadTop(private val muted: Int, private val density: Float) : android.text.style.LeadingMarginSpan {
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
private class QuoteBar(private val color: Int, private val density: Float, private val alpha: Float) : android.text.style.LeadingMarginSpan {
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
private class TableGrid(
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
private class TableRowSpan(private val grid: TableGrid, private val row: Int) : ReplacementSpan() {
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
private const val PICTURE_FADE_MS = 220L

private class ImageBlock(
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
