package app.obsi.core.ui

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import app.obsi.core.data.ArticleDoc
import app.obsi.core.data.Highlight
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * An open PDF for drawing its pages: the renderer, every page's size, and the lock it is used under.
 * [sizes] starts with the first page's size for every page, so a long PDF shows at once; each page's real
 * size comes in behind, and when a page is drawn.
 */
class PdfFile internal constructor(private val fd: ParcelFileDescriptor, val renderer: PdfRenderer, first: Pair<Int, Int>, count: Int) : java.io.Closeable {
    /** The renderer draws one page at a time. The page text reader uses this lock too. */
    val lock = Mutex()
    private val measured = androidx.compose.runtime.mutableStateListOf<Pair<Int, Int>>().apply { repeat(count) { add(first) } }
    /** Each page's width and height. A page not measured yet has the first page's size. */
    val sizes: List<Pair<Int, Int>> get() = measured
    @Volatile internal var closed = false
        private set
    /** Puts in a page's real size, read while the lock is held. */
    internal fun measuredSize(i: Int, size: Pair<Int, Int>) {
        if (i in measured.indices && measured[i] != size) measured[i] = size
    }
    override fun close() { closed = true; runCatching { renderer.close() }; runCatching { fd.close() } }
}

/**
 * Opens [file] off the main thread and reads its first page's size; the other pages are measured
 * behind, a page at a time, so a PDF with hundreds of pages opens at once. Null while it opens; a
 * failure when the PDF will not open. Closed when it leaves the screen.
 */
@Composable
fun rememberPdfFile(file: File): Result<PdfFile>? {
    val opened by produceState<Result<PdfFile>?>(null, file) {
        val r = withContext(Dispatchers.IO) {
            runCatching {
                val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                try {
                    val renderer = PdfRenderer(fd)
                    val count = renderer.pageCount
                    val first = if (count > 0) renderer.openPage(0).use { it.width to it.height } else 612 to 792
                    PdfFile(fd, renderer, first, count)
                } catch (e: Throwable) { runCatching { fd.close() }; throw e }
            }
        }
        value = r
        val pdf = r.getOrNull()
        // The real size of each page, behind: one page per turn of the lock, so drawing pages is never held up long.
        val measuring = pdf?.let { p ->
            launch(Dispatchers.IO) {
                for (i in 1 until p.sizes.size) {
                    p.lock.withLock {
                        if (p.closed) return@launch
                        runCatching { p.renderer.openPage(i).use { pg -> p.measuredSize(i, pg.width to pg.height) } }
                    }
                }
            }
        }
        awaitDispose {
            measuring?.cancel()
            pdf?.let { p -> CoroutineScope(Dispatchers.IO).launch { p.lock.withLock { p.close() } } }
        }
    }
    return opened
}

/**
 * What a page view needs to highlight on the pages. Words are numbered as in [built], the text view of
 * the same PDF, so a highlight made here shows there too.
 *
 * @param color the colour a new highlight gets.
 * @param onPick words were picked on a page: save them, and give the new highlight's id.
 * @param onDelete a highlight was deleted here; [onRestore] puts it back (Undo).
 * @param onNote open this highlight's note in the text view.
 */
class PdfPageHighlights(
    val built: ArticleDoc.Built?,
    val highlights: List<Highlight>,
    val color: Int,
    val onPick: (IntRange) -> String?,
    val onDelete: (Highlight) -> Unit,
    val onRestore: (Highlight) -> Unit,
    val onNote: (Highlight) -> Unit,
)

/**
 * A PDF as it really looks, full screen: every page under the other, as wide as the screen. One finger
 * scrolls; two fingers zoom; double tap zooms in and out. The sun or moon at the top shows the pages
 * light or dark. The page you were on is kept for next time.
 *
 * With [marks], hold a word and drag to highlight on the page. A tap on a highlight offers its note
 * and Delete.
 *
 * @param dark the pages are shown dark.
 * @param onDark the sun or moon was tapped.
 */
@OptIn(FlowPreview::class)
@Composable
fun PdfPagesScreen(
    file: File, title: String, dark: Boolean, onDark: (Boolean) -> Unit, onClose: () -> Unit, marks: PdfPageHighlights? = null,
    /** The page to open at, from 0, like the page of your reading place. Null: the page you left this view on. */
    startPage: Int? = null,
    /** The page you settled on, from 0, after scrolling. */
    onPage: ((Int) -> Unit)? = null,
) {
    val ctx = LocalContext.current
    var editingId by remember(file) { mutableStateOf<String?>(null) }
    BackHandler { if (editingId != null) editingId = null else onClose() }
    val opened = rememberPdfFile(file)
    val bg = if (dark) Color(0xFF0E0E0E) else Color(0xFF3A3A3A)
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    Surface(Modifier.fillMaxSize(), color = bg) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = Color.White) }
                Text(title, color = Color.White, style = MaterialTheme.typography.titleSmall, maxLines = 1, modifier = Modifier.weight(1f))
                IconButton(onClick = { onDark(!dark) }) {
                    Icon(if (dark) Icons.Rounded.LightMode else Icons.Rounded.DarkMode, if (dark) "Show the pages light" else "Show the pages dark", tint = Color.White)
                }
            }
            val r = opened
            val pdf = r?.getOrNull()
            when {
                r == null -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Color.White) }
                pdf == null -> Text("This PDF could not be opened. It may be damaged, or locked with a password.", Modifier.padding(24.dp), color = Color.White)
                else -> {
                    val start = remember(file) { (startPage ?: PdfPlaces.get(ctx, file)).coerceIn(0, (pdf.sizes.size - 1).coerceAtLeast(0)) }
                    val state = rememberLazyListState(initialFirstVisibleItemIndex = start)
                    LaunchedEffect(file) {
                        snapshotFlow { state.firstVisibleItemIndex }.drop(1).debounce(600).collect { PdfPlaces.set(ctx, file, it); onPage?.invoke(it) }
                    }
                    val data = if (marks != null) rememberPdfMarks(file, marks.built, pdf.lock) else null
                    if (marks != null && data != null && marks.highlights.none { it.w0 >= 0 }) {
                        Text("Hold a word, then drag, to highlight.", Modifier.padding(start = 16.dp, end = 16.dp, bottom = 6.dp), color = Color.White.copy(alpha = 0.75f), style = MaterialTheme.typography.bodySmall)
                    }
                    PdfPageList(pdf, state, dark, Modifier.weight(1f), canJump = true, overlay = if (marks == null || data == null) null else { i, w, h, zoom ->
                        PdfPageMarks(
                            data, pdf.lock, i, w, h, marks.highlights, marks.color, editingId,
                            onEdit = { editingId = it },
                            onPick = { range -> editingId = marks.onPick(range) },
                            onDoubleTap = zoom,
                        )
                    }) {
                        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
                    }
                    val editing = marks?.highlights?.firstOrNull { it.id == editingId }
                    if (marks != null && editing != null) PdfMarkBar(
                        onNote = { editingId = null; marks.onNote(editing) },
                        onDelete = {
                            editingId = null
                            marks.onDelete(editing)
                            scope.launch {
                                val res = snackbar.showSnackbar("Highlight deleted", actionLabel = "Undo", duration = SnackbarDuration.Short)
                                if (res == SnackbarResult.ActionPerformed) marks.onRestore(editing)
                            }
                        },
                        onClose = { editingId = null },
                    )
                }
            }
        }
    }
}

/** The bar under the pages for a picked highlight: its note, Delete, and close. */
@Composable
private fun PdfMarkBar(onNote: () -> Unit, onDelete: () -> Unit, onClose: () -> Unit) {
    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onNote) {
                Icon(Icons.Rounded.EditNote, null)
                Text("Note", Modifier.padding(start = 6.dp))
            }
            TextButton(onClick = onDelete) {
                Icon(Icons.Rounded.Delete, null)
                Text("Delete", Modifier.padding(start = 6.dp))
            }
            Box(Modifier.weight(1f))
            IconButton(onClick = onClose) { Icon(Icons.Rounded.Close, "Close") }
        }
    }
}

/**
 * Every page of [pdf], one under the other, as wide as the screen. One finger scrolls; two fingers zoom
 * and move; double tap zooms in and out. Drawn pages are kept, so scrolling back is instant.
 *
 * @param overlay drawn over each page, as big as the page: its index, its size in points, and a way to
 *   zoom in or out (for an overlay that takes the double tap itself).
 * @param content more on top of the pages, such as a snackbar.
 */
@OptIn(FlowPreview::class)
@Composable
fun PdfPageList(
    pdf: PdfFile, state: LazyListState, dark: Boolean, modifier: Modifier = Modifier,
    overlay: (@Composable (page: Int, w: Int, h: Int, zoom: () -> Unit) -> Unit)? = null,
    /** A tap on the page number opens a way to go to any page. */
    canJump: Boolean = false,
    content: @Composable BoxScope.() -> Unit = {},
) {
    val scheme = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    val filter = remember(dark) { if (dark) ColorFilter.colorMatrix(pdfDarkMatrix()) else null }
    val renderer = pdf.renderer
    val lock = pdf.lock
    val sizes = pdf.sizes
    // Drawn pages are kept, a share of what this phone lets an app use: a page as wide as the screen is
    // about 15 MB, so 48 MB held only three.
    val cache = remember(pdf) {
        val mb = (ctx.getSystemService(android.app.ActivityManager::class.java)?.memoryClass ?: 192) / 4
        object : android.util.LruCache<Int, Bitmap>(mb.coerceIn(48, 160) * 1024 * 1024) { override fun sizeOf(key: Int, value: Bitmap) = value.byteCount }
    }
    var scale by remember { mutableFloatStateOf(1f) }
    var offsetX by remember { mutableFloatStateOf(0f) }
    val zoom = { if (scale > 1.05f) { scale = 1f; offsetX = 0f } else scale = 2f }
    // Zoomed in and held still: the pages in sight are drawn again, sharper. 1 is the usual drawing.
    var sharp by remember { androidx.compose.runtime.mutableIntStateOf(1) }
    LaunchedEffect(Unit) {
        snapshotFlow { sharpLevel(scale) }.debounce(250).collect { sharp = it }
    }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val widthPx = with(LocalDensity.current) { maxWidth.toPx() }.toInt()
        LazyColumn(
            state = state,
            contentPadding = PaddingValues(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxSize()
                .pointerInput(widthPx) {
                    // Only two fingers zoom. One finger is left alone, so the list scrolls smoothly.
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        do {
                            val e = awaitPointerEvent()
                            if (e.changes.count { it.pressed } >= 2) {
                                val z = e.calculateZoom()
                                val pan = e.calculatePan()
                                scale = (scale * z).coerceIn(1f, 4f)
                                val max = (scale - 1f) * widthPx / 2f
                                offsetX = if (scale == 1f) 0f else (offsetX + pan.x).coerceIn(-max, max)
                                e.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                        } while (e.changes.any { it.pressed })
                    }
                }
                .pointerInput(widthPx) { detectTapGestures(onDoubleTap = { zoom() }) }
                .graphicsLayer { scaleX = scale; scaleY = scale; translationX = offsetX },
        ) {
            items(sizes.size, key = { it }) { i ->
                val (w, h) = sizes[i]
                val bmp by produceState(cache.get(i), i, widthPx) {
                    if (value != null) return@produceState
                    value = withContext(Dispatchers.IO) {
                        lock.withLock {
                            cache.get(i) ?: runCatching {
                                // One and a half times the screen, so text stays sharp at a light zoom. A very tall
                                // page (a receipt, a long strip) is drawn narrower, so one page never needs hundreds of MB.
                                if (pdf.closed) return@runCatching null
                                renderer.openPage(i).use { p ->
                                    // The page's own size, read now: [sizes] may still hold the first page's.
                                    pdf.measuredSize(i, p.width to p.height)
                                    val (outW, outH) = pdfPageSize(widthPx, p.width, p.height)
                                    Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888).also {
                                        it.eraseColor(android.graphics.Color.WHITE)
                                        p.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                    }
                                }
                            }.getOrNull()?.also { cache.put(i, it) }
                        }
                    }
                }
                // Not kept: only the pages in sight, while zoomed in.
                val fine by produceState<Bitmap?>(null, i, widthPx, sharp) {
                    if (sharp <= 1) { value = null; return@produceState }
                    value = withContext(Dispatchers.IO) {
                        lock.withLock {
                            if (pdf.closed) null else runCatching {
                                var outW = sharpWidth(widthPx, sharp)
                                var outH = (outW.toFloat() * h / w).toInt().coerceAtLeast(1)
                                // A very tall page stays under a size a phone can hold.
                                if (outH > 6144) { outW = (outW.toFloat() * 6144 / outH).toInt().coerceAtLeast(1); outH = 6144 }
                                renderer.openPage(i).use { p ->
                                    Bitmap.createBitmap(outW, outH, Bitmap.Config.RGB_565).also {
                                        it.eraseColor(android.graphics.Color.WHITE)
                                        p.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                    }
                                }
                            }.getOrNull()
                        }
                    }
                }
                Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp).aspectRatio(w.toFloat() / h).clip(RoundedCornerShape(4.dp)).background(if (dark) Color(0xFF1A1A1A) else Color.White)) {
                    (fine ?: bmp)?.let { Image(it.asImageBitmap(), "Page ${i + 1}", Modifier.fillMaxSize(), colorFilter = filter) }
                    overlay?.invoke(i, w, h, zoom)
                }
            }
        }
        var jumping by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        Box(Modifier.align(Alignment.BottomCenter).padding(12.dp)) {
            Text(
                "${state.firstVisibleItemIndex + 1} / ${sizes.size}",
                Modifier.clip(RoundedCornerShape(12.dp)).background(scheme.surfaceContainerHigh.copy(alpha = 0.9f))
                    .then(if (canJump && sizes.size > 1) Modifier.clickable { jumping = true } else Modifier)
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelMedium,
            )
            if (canJump) DrawerMenu(expanded = jumping, onDismissRequest = { jumping = false }) {
                PageJump(state.firstVisibleItemIndex, sizes.size) { p ->
                    jumping = false
                    scope.launch { state.scrollToItem(p) }
                }
            }
        }
        content()
    }
}

/**
 * How big to draw one page, in pixels: one and a half times [screenW] (at most 2000), with the height
 * kept under 4096 so a very tall page does not need a huge picture. [w] and [h] are the page's size.
 */
fun pdfPageSize(screenW: Int, w: Int, h: Int): Pair<Int, Int> {
    var outW = (screenW * 3 / 2).coerceIn(1, 2000)
    var outH = (outW.toFloat() * h / w.coerceAtLeast(1)).toInt().coerceAtLeast(1)
    if (outH > 4096) {
        outW = (outW.toFloat() * 4096 / outH).toInt().coerceAtLeast(1)
        outH = 4096
    }
    return outW to outH
}

/** How sharp to draw the pages at a zoom: 1 as usual, 2 or 3 times when zoomed in. */
internal fun sharpLevel(scale: Float): Int = if (scale >= 2.4f) 3 else if (scale >= 1.6f) 2 else 1

/** How wide to draw a page at sharpness [level], kept under a size a phone can hold. */
internal fun sharpWidth(screen: Int, level: Int): Int = (screen * level).coerceAtMost(2400).coerceAtLeast(screen * 3 / 2)

/** Go to a page: type its number, or slide. */
@Composable
private fun PageJump(at: Int, count: Int, onGo: (Int) -> Unit) {
    var typed by remember { mutableStateOf("") }
    var slid by remember { mutableFloatStateOf(at.toFloat()) }
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    fun go(n: Int) = onGo((n - 1).coerceIn(0, count - 1))
    Column(Modifier.width(260.dp).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text("Go to page", style = MaterialTheme.typography.titleSmall)
        androidx.compose.material3.OutlinedTextField(
            value = typed,
            onValueChange = { v -> typed = v.filter { it.isDigit() }.take(6) },
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp).focusRequester(focus),
            singleLine = true,
            placeholder = { Text("1 to $count") },
            shape = RoundedCornerShape(50),
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                keyboardType = androidx.compose.ui.text.input.KeyboardType.Number,
                imeAction = androidx.compose.ui.text.input.ImeAction.Go,
            ),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onGo = { typed.toIntOrNull()?.let { go(it) } }),
        )
        androidx.compose.material3.Slider(
            value = slid, onValueChange = { slid = it },
            valueRange = 0f..(count - 1).coerceAtLeast(1).toFloat(),
            onValueChangeFinished = { onGo(slid.toInt().coerceIn(0, count - 1)) },
            modifier = Modifier.padding(top = 4.dp),
        )
        Text("Page ${slid.toInt() + 1}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The page each PDF was left on, by file. */
private object PdfPlaces {
    fun prefs(ctx: android.content.Context) = ctx.getSharedPreferences("obsi_pdf_places", android.content.Context.MODE_PRIVATE)
    private fun key(f: File) = f.absolutePath.hashCode().toString()
    fun get(ctx: android.content.Context, f: File) = prefs(ctx).getInt(key(f), 0)
    fun set(ctx: android.content.Context, f: File, page: Int) = prefs(ctx).edit().putInt(key(f), page).apply()
}

/**
 * Dark PDF pages: flip light and dark, then turn the colours half way round so red stays red and blue
 * stays blue. White paper becomes a soft black, not pure black, so it is easy on the eyes.
 */
fun pdfDarkMatrix(): ColorMatrix {
    val invert = ColorMatrix(floatArrayOf(
        -1f, 0f, 0f, 0f, 255f,
        0f, -1f, 0f, 0f, 255f,
        0f, 0f, -1f, 0f, 255f,
        0f, 0f, 0f, 1f, 0f,
    ))
    val hue = ColorMatrix(floatArrayOf(
        -0.574f, 1.430f, 0.144f, 0f, 0f,
        0.426f, 0.430f, 0.144f, 0f, 0f,
        0.426f, 1.430f, -0.856f, 0f, 0f,
        0f, 0f, 0f, 1f, 0f,
    ))
    // Lift black a little and keep white text a little soft: 0..255 maps to 26..230.
    val soften = ColorMatrix(floatArrayOf(
        0.8f, 0f, 0f, 0f, 26f,
        0f, 0.8f, 0f, 0f, 26f,
        0f, 0f, 0.8f, 0f, 26f,
        0f, 0f, 0f, 1f, 0f,
    ))
    hue.timesAssign(invert)
    soften.timesAssign(hue)
    return soften
}
