package app.obsi.core.ui

import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Style
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import app.obsi.core.Brand
import app.obsi.core.ObsiApp
import app.obsi.core.link.AppLive
import app.obsi.core.link.AppSwitch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * The bottom bar's way to the other Obsi apps. [enabled] only with another Obsi app on the phone: without one,
 * nothing here does anything, and the bar is the same as before.
 */
@Stable
class AppSwitchState {
    /** The Obsi apps on the phone, this one included. Read when the screen comes back to the front. */
    var installed by mutableStateOf<Set<ObsiApp>>(emptySet())
        internal set
    val others: List<ObsiApp> get() = AppSwitch.shown(Brand.app, installed)
    val enabled: Boolean get() = AppSwitch.enabled(Brand.app, installed)

    /** Where the switcher opens out of, on the screen: the finger's x, the top of the bar. Null when closed. */
    var openAt by mutableStateOf<Offset?>(null)
        internal set
    /** How far the bar follows a sideways drag, in px. */
    var drag by mutableFloatStateOf(0f)
        internal set
    /** Which way a drag would go if let go now: +1 next, -1 back, 0 nowhere yet. */
    var armed by mutableIntStateOf(0)
        internal set

    /** The bar's top-left on the screen, and its width, for opening from TalkBack. */
    internal var bar by mutableStateOf(Offset.Zero)
    internal var barWidth by mutableIntStateOf(0)

    fun open(at: Offset) { if (enabled) openAt = at }
    /** Opens out of the middle of the bar: for TalkBack's "Switch app", which has no finger. */
    fun openFromBar() = open(bar + Offset(barWidth / 2f, 0f))
    fun close() { openAt = null }

    /** The app a swipe [dir] goes to. */
    fun target(dir: Int): ObsiApp? = AppSwitch.step(Brand.app, installed, dir)
}

/** The switch state for one bar. Looks for the other apps each time the screen comes to the front. */
@Composable
fun rememberAppSwitch(): AppSwitchState {
    val context = LocalContext.current
    val state = remember { AppSwitchState() }
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val watch = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_RESUME -> state.installed = AppSwitch.installed(context)
                // Leaving the app closes the switcher, so it is not still open on the way back.
                Lifecycle.Event.ON_PAUSE -> { state.close(); state.drag = 0f; state.armed = 0 }
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(watch)
        onDispose { owner.lifecycle.removeObserver(watch) }
    }
    return state
}

/**
 * Hold and swipe on the bar, and the "Switch app" action for TalkBack. Does nothing at all while [state] is not
 * enabled. Only the bar itself listens, so lists and pages that scroll sideways are never touched. A drag that
 * starts at the screen's edge belongs to the phone's back gesture, which comes first.
 */
@Composable
fun Modifier.appSwitch(state: AppSwitchState): Modifier {
    if (!state.enabled) return this
    val context = LocalContext.current
    val view = LocalView.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    return this
        .onGloballyPositioned { state.bar = it.positionOnScreen(); state.barWidth = it.size.width }
        .switchAction(state)
        .pointerInput(state, rtl) {
            val slop = viewConfiguration.touchSlop
            val threshold = AppSwitch.SWIPE_DP.dp.toPx()
            val most = 24.dp.toPx()
            awaitEachGesture {
                // Watch first (Initial), take nothing until it is a hold or a sideways drag: a tap stays the tab's.
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val start = down.position
                // null: held past the long-press time. "drag": a sideways drag. "up" or "moved": not ours.
                val what: String? = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                    var seen: String? = null
                    while (seen == null) {
                        val ev = awaitPointerEvent(PointerEventPass.Initial)
                        val ch = ev.changes.firstOrNull { it.id == down.id }
                        val d = if (ch != null) ch.position - start else Offset.Zero
                        seen = when {
                            ch == null || !ch.pressed || ch.isConsumed -> "up"
                            AppSwitch.takesOver(d.x, d.y, slop) -> { ch?.consume(); "drag" }
                            d.getDistance() > slop -> "moved"
                            else -> null
                        }
                    }
                    seen
                }
                when (what) {
                    null -> {
                        // A hold: the switcher opens out of the finger.
                        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        state.open(state.bar + Offset(start.x, 0f))
                        // The rest of this touch is ours, so lifting the finger does not also pick the tab under it.
                        while (true) {
                            val ev = awaitPointerEvent(PointerEventPass.Initial)
                            ev.changes.forEach { it.consume() }
                            if (ev.changes.none { it.pressed }) break
                        }
                    }
                    "drag" -> {
                        var dx = 0f
                        var dy = 0f
                        try {
                            while (true) {
                                val ev = awaitPointerEvent(PointerEventPass.Initial)
                                val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                ch.consume()
                                dx = ch.position.x - start.x
                                dy = ch.position.y - start.y
                                if (!ch.pressed) break
                                state.drag = AppSwitch.nudge(dx, most)
                                val arm = AppSwitch.swipe(dx, dy, threshold, rtl)
                                if (arm != 0 && arm != state.armed) view.performHapticFeedback(tick())
                                state.armed = arm
                            }
                        } finally {
                            state.drag = 0f
                            state.armed = 0
                        }
                        val dir = AppSwitch.swipe(dx, dy, threshold, rtl)
                        state.target(dir)?.let { AppSwitch.open(context, it, dir = dir, source = view) }
                    }
                    else -> Unit
                }
            }
        }
}

/**
 * TalkBack's "Switch app" action, put on the bar and on each tab, so it is offered whichever one has focus.
 * Nothing while there is no other Obsi app.
 */
fun Modifier.switchAction(state: AppSwitchState): Modifier =
    if (!state.enabled) this
    else semantics { customActions = listOf(CustomAccessibilityAction("Switch app") { state.openFromBar(); true }) }

private fun tick(): Int =
    if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE else HapticFeedbackConstants.CLOCK_TICK

/**
 * While a swipe is past the line: the app it goes to, on the bar itself, at the side the finger goes, in the
 * bar's own colour. The tabs fade back under it (see [FloatingTabs]), so there is no second pill above the bar.
 * Put it inside the bar, over the tabs; it fills that space and draws nothing while no swipe is armed.
 */
@Composable
fun AppSwitchHint(state: AppSwitchState, modifier: Modifier = Modifier) {
    val dir = state.armed
    // The last app shown stays while it fades, so it does not jump sides or empty on the way out.
    var last by remember { mutableStateOf<Pair<Int, ObsiApp>?>(null) }
    if (dir != 0) state.target(dir)?.let { if (last != (dir to it)) last = dir to it }
    val to = last?.second
    // +1 is the next app, which comes in from the end side (right, or left in RTL).
    val atEnd = (last?.first ?: 0) > 0
    val side = if (atEnd) Alignment.End else Alignment.Start
    Box(modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = dir != 0 && to != null,
            enter = fadeIn() + expandHorizontally(spring(0.85f, 600f), expandFrom = side),
            exit = fadeOut() + shrinkHorizontally(shrinkTowards = side),
            modifier = Modifier.align(if (atEnd) Alignment.CenterEnd else Alignment.CenterStart).fillMaxHeight(),
        ) {
            val app = to ?: return@AnimatedVisibility
            val scheme = MaterialTheme.colorScheme
            Row(
                Modifier.fillMaxHeight().clip(RoundedCornerShape(25.dp)).background(scheme.surfaceContainerHigh).padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // The arrow points where the finger goes; mirrored icons turn it for RTL on their own.
                if (!atEnd) Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, null, Modifier.size(18.dp), tint = scheme.primary)
                Icon(app.icon, null, Modifier.size(20.dp), tint = scheme.primary)
                Spacer(Modifier.width(6.dp))
                Text(app.title, style = MaterialTheme.typography.labelLarge, color = scheme.primary, maxLines = 1)
                if (atEnd) Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, Modifier.size(18.dp), tint = scheme.primary)
            }
        }
    }
}

private object ScreenTopLeft : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize) = IntOffset.Zero
}

private val AppLive.Kind.icon: ImageVector
    get() = when (this) {
        AppLive.Kind.Playing -> Icons.Rounded.PlayArrow
        AppLive.Kind.Listening -> Icons.Rounded.Headphones
        AppLive.Kind.Tracking -> Icons.Rounded.Timer
        AppLive.Kind.Review -> Icons.Rounded.Style
    }

/**
 * The switcher: the other Obsi apps on the phone, each with what it is doing now. It grows out of where the bar
 * was held. Tap an app to open it, or its line to open that exact thing. What each app is doing is read once, as
 * it opens: nothing is asked again while it is open.
 */
@Composable
fun AppSwitcher(state: AppSwitchState) {
    // Kept through the closing animation, so it shrinks back where it came from.
    var anchor by remember { mutableStateOf<Offset?>(null) }
    val visible = remember { MutableTransitionState(false) }
    LaunchedEffect(state.openAt) {
        state.openAt?.let { anchor = it }
        visible.targetState = state.openAt != null
    }
    LaunchedEffect(visible.isIdle, visible.currentState) {
        if (visible.isIdle && !visible.currentState && !visible.targetState) anchor = null
    }
    val at = anchor ?: return
    val context = LocalContext.current
    val density = LocalDensity.current
    val apps = state.installed.let { AppSwitch.shown(Brand.app, it) }
    val live = remember(at) { mutableStateMapOf<ObsiApp, List<AppLive>>() }
    LaunchedEffect(at) {
        apps.forEach { app ->
            launch {
                val lines = withContext(Dispatchers.IO) { AppSwitch.readLive(context, app) }
                if (lines.isNotEmpty()) live[app] = lines
            }
        }
    }
    fun go(app: ObsiApp, line: AppLive?) {
        state.close()
        AppSwitch.open(context, app, line)
    }
    Popup(popupPositionProvider = ScreenTopLeft, onDismissRequest = { state.close() }, properties = PopupProperties(focusable = true)) {
        var origin by remember { mutableStateOf<Offset?>(null) }
        BoxWithConstraints(
            Modifier.fillMaxSize()
                .onGloballyPositioned { origin = it.positionOnScreen() }
                .pointerInput(Unit) { detectTapGestures { state.close() } },
        ) {
            val o = origin ?: return@BoxWithConstraints
            val margin = with(density) { 16.dp.toPx() }
            val gap = with(density) { 10.dp.toPx() }
            val cardWidth = minOf(maxWidth - 32.dp, 320.dp)
            // The touch, in the popup's own space, and where the card's side lands, so it grows out of the finger.
            val local = at - o
            val cardPx = with(density) { cardWidth.toPx() }
            val spaceW = with(density) { maxWidth.toPx() }
            val cardX = (local.x - cardPx / 2f).coerceIn(margin, (spaceW - cardPx - margin).coerceAtLeast(margin))
            val pivot = TransformOrigin(((local.x - cardX) / cardPx).coerceIn(0f, 1f), 1f)
            AnimatedVisibility(
                visibleState = visible,
                enter = fadeIn(spring(stiffness = 600f)) + scaleIn(spring(0.8f, 500f), initialScale = 0.6f, transformOrigin = pivot),
                exit = fadeOut(spring(stiffness = 800f)) + scaleOut(spring(stiffness = 800f), targetScale = 0.6f, transformOrigin = pivot),
                modifier = Modifier.layout { m, c ->
                    val p = m.measure(c.copy(minWidth = 0, minHeight = 0))
                    // Above the bar, its bottom a little over where it was held.
                    val y = (local.y - gap - p.height).coerceAtLeast(margin)
                    layout(c.maxWidth, c.maxHeight) { p.place(cardX.roundToInt(), y.roundToInt()) }
                },
            ) {
                SwitcherCard(apps, live, cardWidth, onOpen = ::go)
            }
        }
    }
}

@Composable
private fun SwitcherCard(apps: List<ObsiApp>, live: Map<ObsiApp, List<AppLive>>, width: androidx.compose.ui.unit.Dp, onOpen: (ObsiApp, AppLive?) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(26.dp),
        color = scheme.surfaceContainerHigh,
        shadowElevation = 12.dp,
        modifier = Modifier.width(width).semantics { paneTitle = "Switch app" }
            // A tap on the card's own padding is not a tap outside it.
            .pointerInput(Unit) { detectTapGestures { } },
    ) {
        Column(Modifier.padding(vertical = 8.dp).animateContentSize(spring(0.85f, 500f))) {
            Text(
                "Switch app", style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 4.dp),
            )
            apps.forEach { app -> AppRow(app, live[app].orEmpty(), onOpen) }
        }
    }
}

@Composable
private fun AppRow(app: ObsiApp, lines: List<AppLive>, onOpen: (ObsiApp, AppLive?) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
                .clickable(onClickLabel = "Open ${app.title}", role = Role.Button) { onOpen(app, null) }
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(color = scheme.primaryContainer, shape = CircleShape, modifier = Modifier.size(40.dp)) {
                Box(contentAlignment = Alignment.Center) { Icon(app.icon, null, tint = scheme.onPrimaryContainer) }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(app.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (lines.isEmpty()) Text(app.about, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        lines.forEach { line ->
            Row(
                Modifier.padding(start = 62.dp, end = 6.dp, bottom = 6.dp).fillMaxWidth().heightIn(min = 44.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .clickable(onClickLabel = "Open in ${app.title}", role = Role.Button) { onOpen(app, line) }
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(line.kind.icon, null, Modifier.size(16.dp), tint = scheme.primary)
                Spacer(Modifier.width(8.dp))
                Text(line.text, style = MaterialTheme.typography.labelLarge, color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
