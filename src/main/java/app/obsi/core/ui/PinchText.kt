package app.obsi.core.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt

/** Text sizes a pinch can give: whole steps, inside the range the Text sheet allows. */
object PinchSize {
    const val MIN = 14f
    const val MAX = 30f

    /** A pinch must open or close this much before it counts, so a two-finger scroll is never a resize. */
    const val SLOP = 0.06f

    /** The size a pinch of [scale] makes from [base]: a whole number in [MIN]..[MAX]. */
    fun sizeFor(base: Float, scale: Float): Float {
        if (!scale.isFinite() || scale <= 0f) return base.coerceIn(MIN, MAX)
        return (base * scale).roundToInt().toFloat().coerceIn(MIN, MAX)
    }

    /** One step bigger or smaller, as the + and - keys do. */
    fun step(base: Float, bigger: Boolean): Float = (base.roundToInt() + if (bigger) 1 else -1).toFloat().coerceIn(MIN, MAX)
}

/**
 * Pinch the page to change the text size. While the fingers move, the page is scaled as a preview (cheap, even on a
 * whole book) and a small label says the size; the real layout happens once, when the fingers lift.
 */
@Stable
class PinchTextState {
    /** The size the fingers ask for now, or null while no pinch is on. Kept after the lift until the page is laid out again. */
    var preview by mutableStateOf<Float?>(null)
    /** Where between the fingers the preview grows from, as a fraction of the page. */
    var pivotX by mutableFloatStateOf(0.5f)
    var pivotY by mutableFloatStateOf(0.3f)
    /** True while fingers are down and pinching. */
    var active by mutableStateOf(false)
}

@Composable
fun rememberPinchText() = remember { PinchTextState() }

/**
 * Watches for two fingers on the page before the page sees them. Until they open or close by [PinchSize.SLOP] the
 * page scrolls as usual; after that the pinch takes the touch. [currentSize] is the size now; [onStep] runs each time the
 * size passes a whole step (a tick goes well there); [onCommit] gets the size once the fingers lift.
 */
// The gesture starts once and keeps its callbacks: they must read live state (as a `by` state does), not copies.
fun Modifier.pinchText(
    state: PinchTextState,
    enabled: Boolean,
    currentSize: () -> Float,
    onStep: (Float) -> Unit = {},
    onCommit: (Float) -> Unit,
): Modifier = if (!enabled) this else pointerInput(state) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val base = currentSize()
        var zoom = 1f
        var pinching = false
        var last = base
        var ended = false
        try {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val down = event.changes.count { it.pressed }
            if (down == 0) break
            if (down >= 2) {
                zoom *= event.calculateZoom()
                if (!pinching && abs(zoom - 1f) > PinchSize.SLOP) {
                    pinching = true
                    state.active = true
                }
                if (pinching) {
                    val c: Offset = event.calculateCentroid(useCurrent = true)
                    if (c != Offset.Unspecified && this.size.width > 0 && this.size.height > 0) {
                        state.pivotX = (c.x / this.size.width).coerceIn(0f, 1f)
                        state.pivotY = (c.y / this.size.height).coerceIn(0f, 1f)
                    }
                    val now = PinchSize.sizeFor(base, zoom)
                    if (now != last) { last = now; onStep(now) }
                    state.preview = now
                }
            }
            // Once it is a pinch, the page under it gets none of it (it is told to cancel).
            if (pinching) event.changes.forEach { it.consume() }
        }
        ended = true
        } finally {
            // Lifted, or the gesture was cut off (the page turned the pinch off): never leave it half on.
            if (state.active) state.active = false
            if (!ended && pinching) state.preview = null
        }
        if (pinching) {
            if (last == base) state.preview = null
            onCommit(last)
        }
    }
}

/**
 * Scales the page as the preview of a pinch. [laidOut] is the size the page was laid out at: the preview stays
 * until the page is laid out at the new size, so nothing jumps back and forth.
 */
fun Modifier.pinchPreview(state: PinchTextState, laidOut: Float): Modifier = graphicsLayer {
    val p = state.preview
    if (p != null && laidOut > 0f && p != laidOut) {
        val s = p / laidOut
        scaleX = s
        scaleY = s
        transformOrigin = TransformOrigin(state.pivotX, state.pivotY)
    }
}

/**
 * The small "Aa 20" over the page while the size changes. [sizeNow]: null hides it. A lambda, so each step redraws
 * this label only, not the screen around it.
 */
@Composable
fun PinchSizeLabel(sizeNow: () -> Float?, modifier: Modifier = Modifier) {
    val size = sizeNow()
    var last by remember { mutableFloatStateOf(size ?: 18f) }
    if (size != null) last = size
    val still = reduceMotion()
    AnimatedVisibility(
        visible = size != null,
        modifier = modifier,
        enter = if (still) fadeIn() else fadeIn() + scaleIn(initialScale = 0.9f),
        exit = if (still) fadeOut() else fadeOut() + scaleOut(targetScale = 0.9f),
    ) {
        Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.inverseSurface, contentColor = MaterialTheme.colorScheme.inverseOnSurface, shadowElevation = 4.dp) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Aa", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text("  ${last.roundToInt()}", style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}
