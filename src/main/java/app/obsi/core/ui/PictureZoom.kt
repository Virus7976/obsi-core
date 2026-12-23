package app.obsi.core.ui

import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/** Pure sums for [PictureZoom], kept apart so they can be tested. */
object ZoomMath {
    const val MAX = 6f
    const val DOUBLE_TAP = 2.5f

    /**
     * The largest a picture of [w] x [h] can be inside [boxW] x [boxH] with its shape kept: its width and height.
     */
    fun fit(w: Float, h: Float, boxW: Float, boxH: Float): Pair<Float, Float> {
        if (w <= 0f || h <= 0f || boxW <= 0f || boxH <= 0f) return boxW to boxH
        val k = minOf(boxW / w, boxH / h)
        return w * k to h * k
    }

    /**
     * How far a picture shown [shown] wide at [scale] can move one way from the middle of a box [box] wide, so
     * its edge never comes in past the box's edge. 0 when it fits.
     */
    fun reach(shown: Float, scale: Float, box: Float): Float = ((shown * scale - box) / 2f).coerceAtLeast(0f)

    /**
     * The move after zooming by [k] about [focus] (both from the middle of the box): the point under the
     * fingers stays under them.
     */
    fun zoomAbout(offset: Float, focus: Float, k: Float): Float = (offset - focus) * k + focus

    /** True when a drag down of [dy] pixels, let go at [velocity] pixels a second, should close the picture. */
    fun dismisses(dy: Float, velocity: Float, threshold: Float): Boolean =
        abs(dy) > threshold || (abs(velocity) > threshold * 8f && abs(dy) > threshold / 4f && (dy > 0) == (velocity > 0))
}

/**
 * One picture full screen, opened out of where it sits on the page ([from], window pixels) and closed back
 * into it. Pinch to zoom and move, double tap to zoom in on a spot and back, swipe down (or up) to close, tap
 * to close when not zoomed. [url] fetches a sharper copy than the one on the page while you look.
 * With Remove animations on, it opens and closes at once.
 */
@Composable
fun PictureZoom(bitmap: Bitmap, url: String? = null, from: android.graphics.RectF? = null, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val still = reduceMotion()
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    var sharp by remember(url) { mutableStateOf<ImageBitmap?>(null) }
    val shown = sharp ?: remember(bitmap) { bitmap.asImageBitmap() }
    LaunchedEffect(url) {
        if (url.isNullOrBlank()) return@LaunchedEffect
        val got = withContext(Dispatchers.IO) {
            runCatching {
                val req = coil3.request.ImageRequest.Builder(ctx).data(url).size(2048).allowHardware(false).build()
                (coil3.SingletonImageLoader.get(ctx).execute(req) as? coil3.request.SuccessResult)?.image?.toBitmap()
            }.getOrNull()
        }
        if (got != null && got.width > bitmap.width) sharp = got.asImageBitmap()
    }
    // 0: on the page, 1: full screen. Drives the open and the close.
    val open = remember { Animatable(if (still || from == null) 1f else 0f) }
    var closing by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (open.value < 1f) open.animateTo(1f, spring(dampingRatio = 0.86f, stiffness = Spring.StiffnessMediumLow)) }
    var scale by remember { mutableFloatStateOf(1f) }
    var dx by remember { mutableFloatStateOf(0f) }
    var dy by remember { mutableFloatStateOf(0f) }
    // The swipe to close, apart from the zoomed move.
    var drag by remember { mutableFloatStateOf(0f) }
    fun close() {
        if (closing) return
        closing = true
        if (still || from == null) { onClose(); return }
        scope.launch {
            // Back to its place on the page: unzoomed first, then into the box it came from.
            scale = 1f; dx = 0f; dy = 0f
            open.animateTo(0f, spring(dampingRatio = 1f, stiffness = Spring.StiffnessMedium))
            onClose()
        }
    }
    Dialog(onDismissRequest = { close() }, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val boxW = constraints.maxWidth.toFloat()
            val boxH = constraints.maxHeight.toFloat()
            val (fitW, fitH) = ZoomMath.fit(shown.width.toFloat(), shown.height.toFloat(), boxW, boxH)
            val threshold = with(density) { 96.dp.toPx() }
            val t = open.value
            val dragFade = (1f - abs(drag) / (threshold * 3f)).coerceIn(0.2f, 1f)
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = t.coerceIn(0f, 1f) * dragFade }.background(Color.Black))
            // Where it starts: the page's box, as a scale and a move of the fitted picture.
            val startScale = if (from != null && fitW > 0f) from.width() / fitW else 1f
            val startX = if (from != null) from.centerX() - boxW / 2f else 0f
            val startY = if (from != null) from.centerY() - boxH / 2f else 0f
            fun clamp() {
                val rx = ZoomMath.reach(fitW, scale, boxW)
                val ry = ZoomMath.reach(fitH, scale, boxH)
                dx = dx.coerceIn(-rx, rx)
                dy = dy.coerceIn(-ry, ry)
            }
            fun zoomTo(target: Float, focus: Offset) {
                val s0 = scale; val x0 = dx; val y0 = dy
                val fx = focus.x - boxW / 2f; val fy = focus.y - boxH / 2f
                val x1 = if (target <= 1f) 0f else ZoomMath.zoomAbout(x0, fx, target / s0)
                val y1 = if (target <= 1f) 0f else ZoomMath.zoomAbout(y0, fy, target / s0)
                if (still) { scale = target; dx = x1; dy = y1; clamp(); return }
                scope.launch {
                    animate(0f, 1f, animationSpec = spring(dampingRatio = 0.9f, stiffness = Spring.StiffnessMediumLow)) { f, _ ->
                        scale = s0 + (target - s0) * f; dx = x0 + (x1 - x0) * f; dy = y0 + (y1 - y0) * f
                    }
                    clamp()
                }
            }
            Image(
                bitmap = shown,
                contentDescription = "The picture",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
                    .pointerInput(boxW, boxH, fitW, fitH) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            val tracker = VelocityTracker()
                            var swiping = false
                            do {
                                val event = awaitPointerEvent()
                                val fingers = event.changes.count { it.pressed }
                                if (fingers >= 2 || scale > 1.01f) {
                                    val k = event.calculateZoom()
                                    val pan = event.calculatePan()
                                    val c = event.calculateCentroid()
                                    val next = (scale * k).coerceIn(1f, ZoomMath.MAX)
                                    if (c.isSpecified && next != scale) {
                                        val ratio = next / scale
                                        dx = ZoomMath.zoomAbout(dx, c.x - boxW / 2f, ratio)
                                        dy = ZoomMath.zoomAbout(dy, c.y - boxH / 2f, ratio)
                                        scale = next
                                    }
                                    dx += pan.x; dy += pan.y
                                    if (scale <= 1.01f) { scale = 1f; dx = 0f; dy = 0f } else clamp()
                                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                                } else if (fingers == 1) {
                                    val ch = event.changes.first { it.pressed }
                                    tracker.addPosition(ch.uptimeMillis, ch.position)
                                    val moved = ch.position.y - ch.previousPosition.y
                                    if (swiping || abs(drag + moved) > viewConfiguration.touchSlop) {
                                        swiping = true
                                        drag += moved
                                        ch.consume()
                                    } else drag += moved
                                }
                            } while (event.changes.any { it.pressed })
                            if (swiping) {
                                val v = tracker.calculateVelocity().y
                                if (ZoomMath.dismisses(drag, v, threshold)) {
                                    if (still || from == null) onClose()
                                    else scope.launch {
                                        // It goes back into the page from where the finger left it.
                                        val d0 = drag
                                        closing = true
                                        launch { animate(d0, 0f, animationSpec = spring(dampingRatio = 1f, stiffness = Spring.StiffnessMedium)) { x, _ -> drag = x } }
                                        open.animateTo(0f, spring(dampingRatio = 1f, stiffness = Spring.StiffnessMedium))
                                        onClose()
                                    }
                                } else if (still) drag = 0f
                                else scope.launch { animate(drag, 0f, animationSpec = spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMedium)) { x, _ -> drag = x } }
                            } else if (scale <= 1.01f) drag = 0f
                        }
                    }
                    .pointerInput(boxW, boxH) {
                        detectTapGestures(
                            onDoubleTap = { p -> zoomTo(if (scale > 1.2f) 1f else ZoomMath.DOUBLE_TAP, p) },
                            onTap = { if (scale <= 1.01f) close() },
                        )
                    }
                    .graphicsLayer {
                        val s = startScale + (1f - startScale) * t
                        scaleX = s * scale
                        scaleY = s * scale
                        translationX = startX * (1f - t) + dx
                        translationY = startY * (1f - t) + dy + drag
                        transformOrigin = TransformOrigin.Center
                    },
            )
            IconButton(
                onClick = { close() },
                modifier = Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(8.dp).graphicsLayer { alpha = t.coerceIn(0f, 1f) * dragFade },
            ) { Icon(Icons.Rounded.Close, "Close", tint = Color.White) }
        }
    }
}
