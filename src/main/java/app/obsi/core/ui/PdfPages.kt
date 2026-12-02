package app.obsi.core.ui

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * A PDF as it really looks, full screen: every page under the other, as wide as the screen. One finger
 * scrolls; two fingers zoom; double tap zooms in and out. The sun or moon at the top shows the pages
 * light or dark. The page you were on is kept for next time.
 *
 * @param dark the pages are shown dark.
 * @param onDark the sun or moon was tapped.
 */
@OptIn(FlowPreview::class)
@Composable
fun PdfPagesScreen(file: File, title: String, dark: Boolean, onDark: (Boolean) -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    BackHandler(onBack = onClose)
    val opened = remember(file) {
        runCatching {
            val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            fd to PdfRenderer(fd)
        }
    }
    DisposableEffect(opened) { onDispose { opened.getOrNull()?.let { (fd, r) -> runCatching { r.close(); fd.close() } } } }
    val bg = if (dark) Color(0xFF0E0E0E) else Color(0xFF3A3A3A)
    Surface(Modifier.fillMaxSize(), color = bg) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = Color.White) }
                Text(title, color = Color.White, style = MaterialTheme.typography.titleSmall, maxLines = 1, modifier = Modifier.weight(1f))
                IconButton(onClick = { onDark(!dark) }) {
                    Icon(if (dark) Icons.Rounded.LightMode else Icons.Rounded.DarkMode, if (dark) "Show the pages light" else "Show the pages dark", tint = Color.White)
                }
            }
            val pdf = opened.getOrNull()
            if (pdf == null) {
                Text("This PDF could not be opened. It may be damaged, or locked with a password.", Modifier.padding(24.dp), color = Color.White)
            } else {
                PdfPageList(pdf.second, file, dark, Modifier.weight(1f))
            }
        }
    }
}

@OptIn(FlowPreview::class)
@Composable
private fun PdfPageList(renderer: PdfRenderer, file: File, dark: Boolean, modifier: Modifier) {
    val ctx = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val filter = remember(dark) { if (dark) ColorFilter.colorMatrix(pdfDarkMatrix()) else null }
    // The renderer draws one page at a time.
    val lock = remember(renderer) { Mutex() }
    val sizes = remember(renderer) { (0 until renderer.pageCount).map { i -> renderer.openPage(i).use { it.width to it.height } } }
    // About 48 MB of drawn pages: plenty to scroll back and forth without drawing again.
    val cache = remember(renderer) { object : android.util.LruCache<Int, Bitmap>(48 * 1024 * 1024) { override fun sizeOf(key: Int, value: Bitmap) = value.byteCount } }
    var scale by remember { mutableFloatStateOf(1f) }
    var offsetX by remember { mutableFloatStateOf(0f) }
    val start = remember(file) { PdfPlaces.get(ctx, file).coerceIn(0, (sizes.size - 1).coerceAtLeast(0)) }
    val state = rememberLazyListState(initialFirstVisibleItemIndex = start)
    LaunchedEffect(file) {
        snapshotFlow { state.firstVisibleItemIndex }.drop(1).debounce(600).collect { PdfPlaces.set(ctx, file, it) }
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
                                val zoom = e.calculateZoom()
                                val pan = e.calculatePan()
                                scale = (scale * zoom).coerceIn(1f, 4f)
                                val max = (scale - 1f) * widthPx / 2f
                                offsetX = if (scale == 1f) 0f else (offsetX + pan.x).coerceIn(-max, max)
                                e.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                        } while (e.changes.any { it.pressed })
                    }
                }
                .pointerInput(widthPx) {
                    detectTapGestures(onDoubleTap = { if (scale > 1.05f) { scale = 1f; offsetX = 0f } else scale = 2f })
                }
                .graphicsLayer { scaleX = scale; scaleY = scale; translationX = offsetX },
        ) {
            items(sizes.size, key = { it }) { i ->
                val (w, h) = sizes[i]
                val bmp by produceState(cache.get(i), i, widthPx) {
                    if (value != null) return@produceState
                    value = withContext(Dispatchers.IO) {
                        lock.withLock {
                            cache.get(i) ?: runCatching {
                                // One and a half times the screen, so text stays sharp at a light zoom.
                                val outW = (widthPx * 3 / 2).coerceAtMost(2000)
                                val outH = (outW.toFloat() * h / w).toInt().coerceAtLeast(1)
                                renderer.openPage(i).use { p ->
                                    Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888).also {
                                        it.eraseColor(android.graphics.Color.WHITE)
                                        p.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                    }
                                }
                            }.getOrNull()?.also { cache.put(i, it) }
                        }
                    }
                }
                Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp).aspectRatio(w.toFloat() / h).clip(RoundedCornerShape(4.dp)).background(if (dark) Color(0xFF1A1A1A) else Color.White)) {
                    bmp?.let { Image(it.asImageBitmap(), "Page ${i + 1}", Modifier.fillMaxSize(), colorFilter = filter) }
                }
            }
        }
        Text(
            "${state.firstVisibleItemIndex + 1} / ${sizes.size}",
            Modifier.align(Alignment.BottomCenter).padding(12.dp).clip(RoundedCornerShape(12.dp))
                .background(scheme.surfaceContainerHigh.copy(alpha = 0.9f)).padding(horizontal = 12.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelMedium,
        )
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
