package app.obsi.core.ui

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** One thing a swipe does: its word and icon show under the row while you pull. */
class SwipeAction(val label: String, val icon: ImageVector, val onAction: () -> Unit)

/**
 * A list row you pull sideways for one action each way: [start] when you pull it right, [end] when you pull
 * it left. The rules are the same everywhere, so a swipe never surprises:
 *  - A tap or a short, fast flick does nothing. Only how far you pull counts, never how fast.
 *  - Past a third of the row, the action is ready: a tick you feel, and its word fills in. Let go to do it.
 *  - Pull back before you let go, and nothing happens. Each side has one action, however far you pull.
 * The row always slides back to its place (at once with "Remove animations" on), and a new pull catches it
 * mid-way. Screen readers get both actions in the row's actions menu.
 *
 * For a row on a card or panel: [background] is the colour the row keeps while it slides (unset: the page's),
 * [hint] the colour of the hint under it before the line (unset: surfaceContainerHigh), [inset] how far that
 * hint stays in from the row's sides, and [shape] its shape.
 */
@Composable
fun SwipeRow(
    start: SwipeAction?,
    end: SwipeAction?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    background: Color = Color.Unspecified,
    hint: Color = Color.Unspecified,
    inset: Dp = 16.dp,
    shape: Shape = RoundedCornerShape(26.dp),
    content: @Composable () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val still = reduceMotion()
    var width by remember { mutableIntStateOf(1) }
    // How far the finger has pulled; the row moves less than this past the line, so it feels held.
    var pulled by remember { mutableFloatStateOf(0f) }
    var armed by remember { mutableIntStateOf(0) }
    // The slide back after a pull; a new pull stops it so the row stays under the finger.
    var settle by remember { mutableStateOf<Job?>(null) }
    val startNow by rememberUpdatedState(start)
    val endNow by rememberUpdatedState(end)
    val line = width * SwipeRules.LINE
    val shown = SwipeRules.resist(pulled, line)
    val state = rememberDraggableState { d ->
        val next = pulled + d
        pulled = when {
            next > 0 && startNow == null -> 0f
            next < 0 && endNow == null -> 0f
            else -> next.coerceIn(-width.toFloat(), width.toFloat())
        }
        val side = SwipeRules.side(pulled, line)
        if (side != armed) {
            if (side != 0) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            armed = side
        }
    }
    val live = enabled && (start != null || end != null)
    val actions = if (!live) emptyList() else listOfNotNull(start, end).distinctBy { it.label }.map { a -> CustomAccessibilityAction(a.label) { a.onAction(); true } }
    Box(modifier.onSizeChanged { width = it.width.coerceAtLeast(1) }.semantics { if (actions.isNotEmpty()) customActions = actions }) {
        if (shown != 0f) {
            val a = if (shown > 0) start else end
            if (a != null) {
                val ready = armed != 0
                Row(
                    Modifier.matchParentSize().padding(horizontal = inset, vertical = 6.dp).clip(shape)
                        .background(if (ready) scheme.primaryContainer else hint.takeOrElse { scheme.surfaceContainerHigh })
                        .padding(horizontal = 24.dp),
                    horizontalArrangement = if (shown > 0) Arrangement.Start else Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val tint = if (ready) scheme.onPrimaryContainer else scheme.onSurfaceVariant
                    // The icon grows to full size as you near the line, so you can see how far is enough.
                    val grow = (abs(shown) / line).coerceIn(0f, 1f)
                    Icon(a.icon, null, Modifier.graphicsLayer { scaleX = 0.6f + 0.4f * grow; scaleY = scaleX; alpha = 0.4f + 0.6f * grow }, tint = tint)
                    Spacer(Modifier.width(10.dp))
                    Text(a.label, style = MaterialTheme.typography.labelLarge, color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Box(
            Modifier.offset { IntOffset(shown.roundToInt(), 0) }
                .background(background.takeOrElse { scheme.background })
                .draggable(
                    state = state,
                    orientation = Orientation.Horizontal,
                    enabled = live,
                    onDragStarted = { settle?.cancel(); settle = null },
                    // Speed is ignored on purpose: a quick flick from a tap never does anything.
                    onDragStopped = {
                        val side = SwipeRules.side(pulled, line)
                        armed = 0
                        val from = pulled
                        if (still) pulled = 0f
                        else settle = scope.launch { animate(from, 0f, animationSpec = spring(dampingRatio = 0.8f, stiffness = 500f)) { v, _ -> pulled = v } }
                        if (side > 0) startNow?.onAction?.invoke()
                        if (side < 0) endNow?.onAction?.invoke()
                    },
                ),
        ) { content() }
    }
}

/**
 * The library row swipe every Obsi app uses: pull right for Done (or Not done when [done]), pull left for Pin
 * (or Unpin when [pinned]). A null [onPin] leaves the left side off. Both are in the row's actions menu too.
 */
@Composable
fun SwipeDone(
    done: Boolean,
    onToggle: () -> Unit,
    pinned: Boolean = false,
    onPin: (() -> Unit)? = null,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    background: Color = Color.Unspecified,
    hint: Color = Color.Unspecified,
    inset: Dp = 16.dp,
    shape: Shape = RoundedCornerShape(26.dp),
    content: @Composable () -> Unit,
) = SwipeRow(
    start = SwipeAction(if (done) "Not done" else "Done", if (done) Icons.Rounded.Close else Icons.Rounded.Check, onToggle),
    end = onPin?.let { SwipeAction(if (pinned) "Unpin" else "Pin", if (pinned) Icons.Outlined.PushPin else Icons.Rounded.PushPin, it) },
    modifier = modifier,
    enabled = enabled,
    background = background,
    hint = hint,
    inset = inset,
    shape = shape,
    content = content,
)

/** The numbers behind [SwipeRow], kept apart so they can be tested. */
object SwipeRules {
    /** How much of the row's width you must pull before the action is ready. */
    const val LINE = 0.35f

    /** 1 when pulled right past the line, -1 when pulled left past it, else 0. */
    fun side(pulled: Float, line: Float): Int = when {
        line <= 0f -> 0
        pulled >= line -> 1
        pulled <= -line -> -1
        else -> 0
    }

    /** The row follows the finger up to the line, then moves a third as much, so it feels caught. */
    fun resist(pulled: Float, line: Float): Float {
        val a = abs(pulled)
        if (a <= line) return pulled
        val past = line + (a - line) / 3f
        return if (pulled > 0) past else -past
    }
}
