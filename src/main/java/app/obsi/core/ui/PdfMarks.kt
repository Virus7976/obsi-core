package app.obsi.core.ui

import android.graphics.Point
import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import app.obsi.core.data.ArticleDoc
import app.obsi.core.data.Highlight
import app.obsi.core.data.HighlightColors
import app.obsi.core.doc.PdfTextDoc
import app.obsi.core.doc.PdfWords
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** Highlighting on a PDF's pages, on every phone that can read where a PDF's text is ([PdfTextDoc]). */
object PdfMarks {
    /** Where each word of the text view is on the pages. Reads every page's text once. */
    fun words(text: PdfTextDoc, built: ArticleDoc.Built): PdfWords {
        val d = built.doc
        return PdfWords.match(d.words.map { d.text.substring(it.charStart, it.charEnd) }, text.allText())
    }

    /** The whole words between two points on [page]. */
    fun wordsBetween(p: PdfTextDoc.Page, page: Int, words: PdfWords, a: Point, b: Point): IntRange? {
        val x = p.letterAt(a) ?: return null
        val y = p.letterAt(b) ?: return null
        return words.words(page, minOf(x, y) - 1, maxOf(x, y))
    }

    /** The boxes around whole words [w] on [page]. */
    fun wordBoxes(p: PdfTextDoc.Page, page: Int, words: PdfWords, w: IntRange): List<RectF> {
        val l = words.letters(page, w.first, w.last) ?: return emptyList()
        return p.boxes(l.first, l.last + 1)
    }
}

/** A PDF's text reader and where the text view's words are on its pages: all a page needs to be highlighted. */
class PdfMarksData(val text: PdfTextDoc, val words: PdfWords)

/**
 * Opens [file]'s text and finds the words of [built] on its pages, off the main thread. Null until
 * that is done, and on a phone that cannot read where a PDF's text is. [lock] is the one the pages are
 * drawn under: the PDF reader does one thing at a time.
 */
@Composable
fun rememberPdfMarks(file: File, built: ArticleDoc.Built?, lock: Mutex): PdfMarksData? {
    val text by produceState<PdfTextDoc?>(null, file) {
        val d = withContext(Dispatchers.IO) { runCatching { PdfTextDoc.open(file) }.getOrNull() }
        value = d
        awaitDispose { d?.close() }
    }
    val marks by produceState<PdfMarksData?>(null, text, built) {
        val td = text
        if (built == null || td == null || built.doc.words.isEmpty()) { value = null; return@produceState }
        value = withContext(Dispatchers.IO) {
            // One page at a time under the lock, so the pages are drawn in between: a long PDF takes a while.
            runCatching {
                val texts = (0 until td.pageCount).map { i -> lock.withLock { td.page(i) { it.text } } }
                val d = built.doc
                PdfMarksData(td, PdfWords.match(d.words.map { d.text.substring(it.charStart, it.charEnd) }, texts))
            }.getOrNull()
        }
    }
    return marks
}

/**
 * Highlights drawn over one page, and the touch to make them: hold a word, then drag to the last word.
 * A tap on a highlight picks it ([onEdit]); a tap elsewhere lets it go. The words are numbered as in the
 * text view, so a highlight shows in both.
 *
 * @param pageW the page's width in points; [pageH] its height.
 * @param color the colour a new highlight gets, an index into [HighlightColors].
 * @param onPick words [first..last] were picked: save them as a highlight.
 */
@Composable
fun PdfPageMarks(
    marks: PdfMarksData, lock: Mutex, page: Int, pageW: Int, pageH: Int,
    highlights: List<Highlight>, color: Int, editingId: String?,
    onEdit: (String?) -> Unit, onPick: (IntRange) -> Unit, onDoubleTap: () -> Unit,
) {
    val text = marks.text
    val words = marks.words
    // The touch handlers live on between pages drawn again; they call the latest of these.
    val pick by rememberUpdatedState(onPick)
    val edit by rememberUpdatedState(onEdit)
    val doubleTap by rememberUpdatedState(onDoubleTap)
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val mine = remember(highlights, words, page) { highlights.filter { it.w0 >= 0 && page in words.pages(it.w0, it.w1) } }
    val boxes by produceState(emptyList<Pair<Highlight, List<RectF>>>(), mine) {
        value = withContext(Dispatchers.IO) {
            lock.withLock {
                runCatching {
                    text.page(page) { p ->
                        mine.mapNotNull { h ->
                            val l = words.letters(page, h.w0, h.w1) ?: return@mapNotNull null
                            p.boxes(l.first, l.last + 1).takeIf { it.isNotEmpty() }?.let { h to it }
                        }
                    }
                }.getOrDefault(emptyList())
            }
        }
    }
    // The selection while a finger drags: its two ends, in page points, and the whole words between them.
    var drag by remember { mutableStateOf<Pair<Point, Point>?>(null) }
    var picked by remember { mutableStateOf<IntRange?>(null) }
    var live by remember { mutableStateOf<List<RectF>>(emptyList()) }
    LaunchedEffect(drag) {
        val d = drag ?: run { live = emptyList(); return@LaunchedEffect }
        val (w, rs) = withContext(Dispatchers.IO) {
            lock.withLock {
                runCatching {
                    text.page(page) { p ->
                        val w = PdfMarks.wordsBetween(p, page, words, d.first, d.second)
                        w to (w?.let { PdfMarks.wordBoxes(p, page, words, it) }.orEmpty())
                    }
                }.getOrDefault(null to emptyList())
            }
        }
        picked = w
        live = rs
    }

    Box(
        Modifier.fillMaxSize()
            .pointerInput(page, words) {
                fun pt(o: Offset) = Point((o.x * pageW / size.width).toInt(), (o.y * pageH / size.height).toInt())
                detectDragGesturesAfterLongPress(
                    onDragStart = { o -> haptic.performHapticFeedback(HapticFeedbackType.LongPress); val p = pt(o); picked = null; drag = p to p },
                    onDrag = { change, _ -> change.consume(); drag = drag?.let { it.first to pt(change.position) } },
                    onDragEnd = {
                        val d = drag
                        drag = null
                        // The words the finger let go on. Work them out once more if the last move is not in yet.
                        if (d != null) scope.launch {
                            val w = withContext(Dispatchers.IO) {
                                lock.withLock { runCatching { text.page(page) { p -> PdfMarks.wordsBetween(p, page, words, d.first, d.second) } }.getOrNull() }
                            } ?: picked
                            picked = null
                            if (w != null) pick(w)
                        }
                    },
                    onDragCancel = { drag = null; picked = null },
                )
            }
            .pointerInput(page, boxes) {
                detectTapGestures(
                    onDoubleTap = { doubleTap() },
                    onTap = { o ->
                        val x = o.x * pageW / size.width
                        val y = o.y * pageH / size.height
                        // A little slack around each box, so a tap near a thin line still finds it.
                        val hit = boxes.firstOrNull { (_, rs) -> rs.any { RectF(it).apply { inset(-6f, -6f) }.contains(x, y) } }
                        edit(hit?.first?.id)
                    },
                )
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val sx = size.width / pageW
            val sy = size.height / pageH
            fun box(r: RectF, c: Color) = drawRoundRect(
                c, topLeft = Offset(r.left * sx - 1.5f, r.top * sy - 1f), size = Size(r.width() * sx + 3f, r.height() * sy + 2f),
                cornerRadius = CornerRadius(3f, 3f),
            )
            for ((h, rs) in boxes) {
                val c = Color(HighlightColors.getOrNull(h.color)?.ui ?: HighlightColors[0].ui)
                // The one being edited stands out a little more.
                rs.forEach { box(it, c.copy(alpha = if (h.id == editingId) 0.55f else 0.38f)) }
            }
            val c = Color(HighlightColors.getOrNull(color)?.ui ?: HighlightColors[0].ui)
            live.forEach { box(it, c.copy(alpha = 0.45f)) }
        }
    }
}
