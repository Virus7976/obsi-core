package app.obsi.core.ui

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

/*
 * Second moves for any control, shared by every Obsi app: a plain tap keeps doing what it did, and a swipe, a
 * hold or a double tap does one more thing. Each move gives a tick you feel when it catches, follows the phone's
 * "Remove animations" (see reduceMotion in Motion.kt), and is also in the control's TalkBack actions menu under
 * a short plain name, so nothing needs the gesture.
 *
 * One rule for every step swipe: finger to the LEFT goes to the next one (forward), to the RIGHT goes back,
 * like turning a page. Mirrored in right-to-left layouts. The small player bar follows it too (PlayerRules.barSwipe).
 */

/** One step a sideways swipe on a control takes, with the plain name TalkBack offers for it. */
class StepAction(val label: String, val run: () -> Unit)

/**
 * Swipe a control sideways to step: left for [next], right for [back] (mirrored right to left). The control
 * leans after the finger and is held back past the line, a tick says the step is ready, and it springs back when
 * you let go; a new drag catches it mid-spring. Only how far you drag counts, never how fast, so a tap or a quick
 * flick does nothing and the control's own tap still works. A null side does not move. A drag that starts near
 * the screen's left edge is this swipe, not the phone's Back gesture. Both steps are in the actions menu.
 * Do not use it on something inside a sideways scroller.
 */
fun Modifier.swipeStep(back: StepAction?, next: StepAction?, enabled: Boolean = true): Modifier = composed {
    val haptic = LocalHapticFeedback.current
    val still = reduceMotion()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val scope = rememberCoroutineScope()
    val line = with(LocalDensity.current) { StepRules.LINE_DP.dp.toPx() }
    var pulled by remember { mutableFloatStateOf(0f) }
    var armed by remember { mutableIntStateOf(0) }
    var settle by remember { mutableStateOf<Job?>(null) }
    val backNow by rememberUpdatedState(back)
    val nextNow by rememberUpdatedState(next)
    val rtlNow by rememberUpdatedState(rtl)
    val state = rememberDraggableState { d ->
        val p = (pulled + d).coerceIn(-line * 3f, line * 3f)
        pulled = when (StepRules.way(p, rtlNow)) {
            1 -> if (nextNow == null) 0f else p
            -1 -> if (backNow == null) 0f else p
            else -> p
        }
        val s = StepRules.step(pulled, line, rtlNow)
        if (s != armed) {
            if (s != 0) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            armed = s
        }
    }
    val live = enabled && (back != null || next != null)
    val actions = if (!live) emptyList() else listOfNotNull(back, next).map { a -> CustomAccessibilityAction(a.label) { a.run(); true } }
    this
        .semantics { if (actions.isNotEmpty()) customActions = actions }
        .then(if (live) Modifier.systemGestureExclusion() else Modifier)
        .draggable(
            state = state,
            orientation = Orientation.Horizontal,
            enabled = live,
            onDragStarted = { settle?.cancel(); settle = null },
            onDragStopped = {
                when (StepRules.step(pulled, line, rtlNow)) {
                    1 -> nextNow?.run?.invoke()
                    -1 -> backNow?.run?.invoke()
                }
                armed = 0
                val from = pulled
                if (still) pulled = 0f
                else settle = scope.launch { animate(from, 0f, animationSpec = spring(dampingRatio = 0.55f, stiffness = 700f)) { v, _ -> pulled = v } }
            },
        )
        // Inside the drag, so leaning the control does not shrink the finger's own steps.
        .graphicsLayer { if (!still) translationX = StepRules.lean(pulled, line) }
}

/**
 * A second move for any button: hold it for [action]. A plain tap still does what the button does. Once the
 * hold catches there is one tick, and the rest of the touch is eaten so the button does not also take a tap.
 * A finger that moves (a scroll) is not a hold. TalkBack offers [label] in the button's actions menu. It works
 * over a Material button because it looks at the touch before the button does. For a button you build with
 * combinedClickable, use its own onLongClick instead (it already ticks).
 */
fun Modifier.onHold(label: String, enabled: Boolean = true, action: () -> Unit): Modifier =
    if (!enabled) this else composed {
        val haptic = LocalHapticFeedback.current
        val now by rememberUpdatedState(action)
        this
            .semantics { customActions = listOf(CustomAccessibilityAction(label) { now(); true }) }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    // Null when the time ran out with the finger still down and still: that is a hold.
                    val ended = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                        var end: Boolean? = null
                        while (end == null) {
                            val c = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id }
                            end = when {
                                c == null || !c.pressed || c.isConsumed -> true
                                (c.position - down.position).getDistance() > viewConfiguration.touchSlop -> true
                                else -> null
                            }
                        }
                        end
                    }
                    if (ended == null) {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        now()
                        do {
                            val e = awaitPointerEvent(PointerEventPass.Initial)
                            e.changes.forEach { it.consume() }
                        } while (e.changes.any { it.pressed })
                    }
                }
            }
    }

/**
 * A double tap on something that has no tap of its own, like a page title or a header: [action], with a tick.
 * TalkBack offers it as [label] in the actions menu. Pair it with [glideToTop] for "double tap the title to go
 * to the top".
 */
fun Modifier.doubleTapTo(label: String, enabled: Boolean = true, action: () -> Unit): Modifier =
    if (!enabled) this else composed {
        val haptic = LocalHapticFeedback.current
        val now by rememberUpdatedState(action)
        this
            .semantics { customActions = listOf(CustomAccessibilityAction(label) { now(); true }) }
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); now() })
            }
    }

/**
 * Scrolls a list back to its top: a glide when it is near, a jump most of the way first when it is far, so it
 * never takes long. With [reduceMotion] (pass reduceMotion()) it jumps straight there.
 */
suspend fun LazyListState.glideToTop(reduceMotion: Boolean) {
    if (reduceMotion) { scrollToItem(0); return }
    StepRules.glideJump(firstVisibleItemIndex)?.let { scrollToItem(it) }
    animateScrollToItem(0)
}

/** Like the list one, for a plain scrolling column: glides to the top, or jumps with [reduceMotion]. */
suspend fun ScrollState.glideToTop(reduceMotion: Boolean) {
    if (reduceMotion) scrollTo(0) else animateScrollTo(0)
}

/**
 * A sideways drag on a control that already taps (and maybe holds), for scrubbing a value: the drag waits for a
 * clear sideways move, so a tap, a hold and the list's own scrolling keep working. [onMove] gets how far it has
 * gone since the finger went down, [onEnd] the same when the finger lifts; [onCancel] when the drag was taken
 * away. Give the same change a plain way too (a menu row or a TalkBack action).
 */
fun Modifier.sideScrub(
    enabled: Boolean = true,
    onStart: () -> Unit = {},
    onMove: (dx: Float) -> Unit,
    onEnd: (dx: Float) -> Unit,
    onCancel: () -> Unit = {},
): Modifier = if (!enabled) this else composed {
    val start by rememberUpdatedState(onStart)
    val move by rememberUpdatedState(onMove)
    val end by rememberUpdatedState(onEnd)
    val cancel by rememberUpdatedState(onCancel)
    this.pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            var dx = 0f
            val first = awaitHorizontalTouchSlopOrCancellation(down.id) { c, over -> c.consume(); dx = over } ?: return@awaitEachGesture
            start()
            move(dx)
            var ok = false
            try {
                ok = horizontalDrag(first.id) { c -> dx += c.positionChange().x; c.consume(); move(dx) }
            } finally {
                if (ok) end(dx) else cancel()
            }
        }
    }
}

/**
 * Swipe a small card sideways to put it away, like a notification: it follows the finger and fades, and past a
 * third of its width it flies off and [onAway] runs; short of that it springs back (a new drag catches it).
 * With "Remove animations" on it goes at once. TalkBack offers [label] as an action. [onAway] must also have a
 * plain button on the card.
 */
fun Modifier.swipeAway(label: String, enabled: Boolean = true, onAway: () -> Unit): Modifier = if (!enabled) this else composed {
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val still = reduceMotion()
    val away by rememberUpdatedState(onAway)
    var width by remember { mutableIntStateOf(1) }
    var dx by remember { mutableFloatStateOf(0f) }
    var armed by remember { mutableIntStateOf(0) }
    var settle by remember { mutableStateOf<Job?>(null) }
    val state = rememberDraggableState { d ->
        dx += d
        val side = SwipeRules.side(dx, width * SwipeRules.LINE)
        if (side != armed) { if (side != 0) haptic.performHapticFeedback(HapticFeedbackType.LongPress); armed = side }
    }
    this
        .onSizeChanged { width = it.width.coerceAtLeast(1) }
        .semantics { customActions = listOf(CustomAccessibilityAction(label) { away(); true }) }
        .graphicsLayer {
            translationX = if (still) 0f else dx
            alpha = if (still) 1f else (1f - abs(dx) / width).coerceIn(0f, 1f)
        }
        .draggable(
            state = state,
            orientation = Orientation.Horizontal,
            onDragStarted = { settle?.cancel(); settle = null },
            onDragStopped = {
                val side = SwipeRules.side(dx, width * SwipeRules.LINE)
                armed = 0
                val from = dx
                if (side == 0) {
                    if (still) dx = 0f
                    else settle = scope.launch { animate(from, 0f, animationSpec = spring(dampingRatio = 0.8f, stiffness = 500f)) { v, _ -> dx = v } }
                } else if (still) {
                    dx = 0f
                    away()
                } else settle = scope.launch {
                    // It stays off to the side: the card leaves the screen with [onAway], so it never flashes back.
                    animate(from, side * width.toFloat(), animationSpec = tween(160)) { v, _ -> dx = v }
                    away()
                }
            },
        )
}

/** The numbers behind the step swipes and the glide to the top, kept apart so they can be tested. */
object StepRules {
    /** How far, in dp, a step swipe must go before the step is ready. */
    const val LINE_DP = 40f

    /** A far list jumps to this row first, then glides the rest. */
    const val GLIDE_ROWS = 8

    /**
     * Which step a drag of [pulled] px points at, however short: +1 next (finger to the left), -1 back (to the
     * right), 0 none. Mirrored when [rtl].
     */
    fun way(pulled: Float, rtl: Boolean): Int = when {
        pulled == 0f -> 0
        (pulled < 0f) != rtl -> 1
        else -> -1
    }

    /** The step a drag of [pulled] px takes when let go: like [way], but only once it is [line] px or more. */
    fun step(pulled: Float, line: Float, rtl: Boolean = false): Int =
        if (line <= 0f || abs(pulled) < line) 0 else way(pulled, rtl)

    /** How far the control leans: half the drag up to the line, then much less, so it feels held. Never past [line]. */
    fun lean(pulled: Float, line: Float): Float {
        if (line <= 0f) return 0f
        val a = abs(pulled)
        val shown = if (a <= line) a * 0.5f else (line * 0.5f + (a - line) * 0.12f).coerceAtMost(line)
        return if (pulled < 0) -shown else shown
    }

    /** Where a list at row [first] jumps before it glides to the top, or null when it is near enough to glide all the way. */
    fun glideJump(first: Int): Int? = if (first > GLIDE_ROWS) GLIDE_ROWS else null
}

/**
 * A hold that acts when the finger lifts, not while it is still down. Give the result to combinedClickable's
 * onLongClick, with the same [source]. A sheet or menu that opens under a finger still on the glass can lose the
 * next taps on some phones (Samsung), so this waits for the lift. A hold with no finger (TalkBack) acts at once.
 */
@androidx.compose.runtime.Composable
fun rememberHoldOnLift(source: androidx.compose.foundation.interaction.MutableInteractionSource, action: () -> Unit): () -> Unit {
    val now by rememberUpdatedState(action)
    val scope = rememberCoroutineScope()
    var pressed by remember { mutableStateOf(false) }
    var waiting by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(source) {
        source.interactions.collect { i ->
            when (i) {
                is androidx.compose.foundation.interaction.PressInteraction.Press -> pressed = true
                is androidx.compose.foundation.interaction.PressInteraction.Release,
                is androidx.compose.foundation.interaction.PressInteraction.Cancel -> {
                    pressed = false
                    if (waiting) { waiting = false; now() }
                }
            }
        }
    }
    return {
        if (!pressed) now()
        else {
            waiting = true
            // If the lift never comes (the row left the screen), act anyway.
            scope.launch { kotlinx.coroutines.delay(3000); if (waiting) { waiting = false; now() } }
        }
    }
}
