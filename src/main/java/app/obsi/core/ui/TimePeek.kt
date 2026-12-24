package app.obsi.core.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Sell
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.obsi.core.time.TimeClient
import app.obsi.core.time.TimeNow
import app.obsi.core.time.TimePeekRules
import kotlinx.coroutines.delay
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.first

/** The least a title beside the peek keeps: below it, the pill stays in (see [TimePeekAnchor]). */
val PEEK_MIN_TITLE = 128.dp

/** The pill's width past its words: the gap, padding, dot and space. */
private val PEEK_PILL_EXTRA = 44.dp

/**
 * What the running-timer peek shows now. One per screen, made by [rememberTimePeek]; a screen with two ⋮ buttons
 * (the reader's folded bar and the one over the picture) shares it, so it peeks once, at the one in sight.
 */
@Stable
class TimePeekState {
    /** The pill is out. */
    var out by mutableStateOf(false)
        internal set
    var text by mutableStateOf("")
        internal set
    /** The path's colour as "#rrggbb", or "" for the accent. */
    internal var colour by mutableStateOf("")
    internal var running by mutableStateOf(false)
    /** ObsiTime is on the phone and the peek is on: hold ⋮ opens the menu, running or not. */
    internal var on by mutableStateOf(false)
    /** When the running timer started (ms), for the ring on ⋮; 0 when nothing runs. */
    internal var startMs by mutableStateOf(0L)
    internal var offer by mutableStateOf<String?>(null)
    internal var menu by mutableStateOf(false)
    /** What plays or is read here, for "Always track this as…" in the peek's menu. */
    internal var track by mutableStateOf<app.obsi.core.time.Seen?>(null)
}

/**
 * The running timer, now and then: when the screen opens with ObsiTime tracking, when it starts, switches or stops,
 * and every 15 minutes while it runs (rules in [TimePeekRules]). It waits while [busy] (a menu or the player's
 * controls are open). [suggest] ("Watching/<channel>") is offered once when nothing runs. Nothing at all without
 * ObsiTime on the phone, or with Settings › Look › "Show the running timer now and then" off.
 */
@Composable
fun rememberTimePeek(suggest: String? = null, busy: Boolean = false, trackThis: app.obsi.core.time.Seen? = null): TimePeekState {
    val state = remember { TimePeekState() }
    androidx.compose.runtime.SideEffect { state.track = trackThis }
    val context = LocalContext.current
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val now by TimeClient.now.collectAsState()
    val installed by TimeClient.installed.collectAsState()
    val on = LocalSettings.current.timePeek && installed
    // Per screen: what the last peek showed, when, and the last suggestion offered.
    var seen by remember { mutableStateOf<String?>(null) }
    var lastMs by remember { mutableLongStateOf(0L) }
    var offered by remember { mutableStateOf<String?>(null) }
    var last by remember { mutableStateOf<TimeNow?>(null) }
    val offer = suggest?.takeIf { it.isNotBlank() }
    LaunchedEffect(owner) {
        TimeClient.watch(context)
        // Asked again each minute while in sight: a timer started or stopped on another device and synced in
        // shows up here without opening ObsiTime (it reads the vault again when asked).
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { while (true) { TimeClient.refresh(context); delay(60_000) } }
    }
    // The ring on ⋮ shows the timer between peeks, so it follows the timer at once, peek or not.
    androidx.compose.runtime.SideEffect {
        state.on = on
        state.startMs = if (on) now?.startMs ?: 0L else 0L
        if (on && now != null && !state.out) { state.running = true; state.colour = now?.colour.orEmpty() }
        if (now == null && !state.out) state.running = false
    }
    LaunchedEffect(on, now, busy, offer) {
        // A screen opened with nothing running starts from "nothing", so the next start counts as a change.
        if (seen == null && now == null) seen = ""
        try {
            while (true) {
                val t = System.currentTimeMillis()
                val why = TimePeekRules.why(on, now, seen, lastMs, t, busy, offer, offered)
                if (why != null) {
                    state.text = TimePeekRules.text(why, now, last, offer, t)
                    state.colour = (if (why == TimePeekRules.Why.Stopped) null else now)?.colour.orEmpty()
                    state.running = now != null
                    state.offer = if (why == TimePeekRules.Why.Offer) offer else null
                    if (why == TimePeekRules.Why.Offer) offered = offer
                    seen = TimePeekRules.key(now)
                    last = now
                    lastMs = t
                    state.out = true
                    delay(TimePeekRules.SHOW_MS)
                    // An open menu keeps it out until the menu closes.
                    snapshotFlow { state.menu }.first { !it }
                    state.out = false
                }
                if (!on) return@LaunchedEffect
                delay(TimePeekRules.waitMs(now, lastMs, System.currentTimeMillis()))
            }
        } finally {
            // Busy again, or the timer changed mid-peek: it goes back now, and the next round decides.
            if (!state.menu) state.out = false
        }
    }
    return state
}

/**
 * A ⋮ button (or the top-right control of a bar) with the peek growing out of it to the left: "● School · 19m".
 * Pill and button are one shape while it is out, so it plainly comes out of ⋮ and goes back into it. Between
 * peeks a thin ring in the path's colour stays round ⋮ while a timer runs, filling once an hour; hold ⋮ to bring
 * the peek and its menu back. While out it takes room from the title beside it, then gives it back. A tap on it: Stop, Switch, Open ObsiTime
 * (or, for an offer, starts tracking it), and "Always track this as…" when the screen said what it shows.
 * [onPicture] draws it dark, for over a video. [active] false hides it here, for the twin of a screen's two ⋮
 * buttons that is out of sight. [titleRoom] is how wide the title beside it is with the pill in: when the pill
 * would leave the title less than [PEEK_MIN_TITLE], it stays in and the ring round ⋮ carries the timer alone.
 */
@Composable
fun TimePeekAnchor(
    state: TimePeekState, modifier: Modifier = Modifier, onPicture: Boolean = false, active: Boolean = true,
    titleRoom: Dp = Dp.Unspecified, content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    // "Remove animations" on: the pill fades instead of sliding (see Motion.kt).
    val still = reduceMotion()
    val dotColour = state.colour.takeIf { it.isNotBlank() }?.let { runCatching { Color(android.graphics.Color.parseColor(it)) }.getOrNull() }
        ?: if (state.running) scheme.primary else scheme.outline
    val pillColour = if (onPicture) Color(0x99000000) else scheme.surfaceContainerHighest
    // Too little room beside a title: the pill stays in and the ring alone shows the timer, so the title keeps its words.
    val measurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelLarge
    val density = LocalDensity.current
    val pillNeed = if (!titleRoom.isSpecified || state.text.isEmpty()) 0.dp else with(density) {
        measurer.measure(state.text, labelStyle, maxLines = 1).size.width.toDp()
    } + PEEK_PILL_EXTRA
    val tight = titleRoom.isSpecified && TimePeekRules.tight(titleRoom.value, minOf(pillNeed.value, 220f), PEEK_MIN_TITLE.value)
    val pillOut = active && state.out && !tight
    val joined by androidx.compose.animation.animateColorAsState(if (pillOut) pillColour else Color.Transparent, label = "join")
    // Turned inactive with the menu or pill out (the picture took over, a page closed): both go back, so neither
    // is stuck open, hidden, waiting for the next time this ⋮ is active. Only on the change, never on first show,
    // since another anchor may share this state.
    var wasActive by remember { mutableStateOf(active) }
    LaunchedEffect(active) {
        if (wasActive && !active) { state.menu = false; state.out = false }
        wasActive = active
    }
    // The ring's fill: minutes into the current hour, moved on once a minute.
    var nowMs by remember { androidx.compose.runtime.mutableLongStateOf(System.currentTimeMillis()) }
    val ringOn = active && !pillOut && state.running && state.startMs > 0L
    LaunchedEffect(ringOn) { while (ringOn) { nowMs = System.currentTimeMillis(); delay(60_000) } }
    val hourPart = if (state.startMs > 0L) (((nowMs - state.startMs) / 1000L) % 3600L) / 3600f else 0f
    // How wide the pill is right now (it grows and shrinks), so the one capsule starts where it does.
    var pillW by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    Box(modifier) {
    Row(
        // Pill and ⋮'s half are drawn here as ONE capsule in one colour: two shapes meeting edge to edge show a
        // faint seam on a real screen, and an overlap doubles a see-through colour (over a picture).
        Modifier.drawBehind {
            if (joined.alpha > 0f) {
                val h = 40.dp.toPx()
                val top = (size.height - h) / 2f
                val r = h / 2f
                // The pill keeps a 4dp gap on its outer side; with no pill the capsule starts at ⋮.
                val left = minOf(4.dp.toPx(), pillW.toFloat())
                val right = size.width - 4.dp.toPx()
                if (right > left) {
                    drawRoundRect(
                        joined,
                        androidx.compose.ui.geometry.Offset(left, top),
                        androidx.compose.ui.geometry.Size(right - left, h),
                        androidx.compose.ui.geometry.CornerRadius(r, r),
                    )
                }
            }
        },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AnimatedVisibility(
            visible = pillOut,
            modifier = Modifier.onSizeChanged { pillW = it.width },
            enter = if (still) fadeIn() else expandHorizontally(expandFrom = Alignment.End) + fadeIn(),
            exit = if (still) fadeOut() else shrinkHorizontally(shrinkTowards = Alignment.End) + fadeOut(),
        ) {
            Box {
                val dot = dotColour
                Surface(
                    onClick = {
                        val o = state.offer
                        if (o != null) { TimeClient.start(context, o); state.out = false } else state.menu = true
                    },
                    // Square on the right: it runs straight into the ⋮ button's half of the shape. The colour is
                    // drawn behind the whole Row (see above), so the pill itself is clear.
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(topStart = 20.dp, bottomStart = 20.dp),
                    color = Color.Transparent,
                    contentColor = if (onPicture) Color.White else scheme.onSurface,
                    modifier = Modifier.padding(start = 4.dp).height(40.dp).widthIn(max = 220.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                ) {
                    Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        PathDot(dot, size = 8)
                        Spacer(Modifier.width(8.dp))
                        Text(state.text, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        // ⋮ (its half of the capsule is drawn behind the Row); the ring between peeks; hold to bring the peek back.
        Box(
            Modifier
                .pointerInput(state) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        // Hold ⋮, or pull it down: the timer and its menu. A plain tap stays the button's own.
                        // A finger that slides any other way (a scroll, a swipe on the bar) is not a hold.
                        var pulled = false
                        val slop = viewConfiguration.touchSlop
                        val up = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                            while (true) {
                                val e = awaitPointerEvent(PointerEventPass.Initial)
                                val c = e.changes.firstOrNull { it.id == down.id } ?: return@withTimeoutOrNull e
                                if (!c.pressed) return@withTimeoutOrNull e
                                val d = c.position - down.position
                                if (d.y > slop * 1.5f && d.y >= kotlin.math.abs(d.x)) { pulled = true; return@withTimeoutOrNull null }
                                if (kotlin.math.abs(d.x) > slop || d.y < -slop) return@withTimeoutOrNull e
                            }
                            @Suppress("UNREACHABLE_CODE") null
                        }
                        if ((up == null || pulled) && active && state.on) {
                            if (!state.running) { state.text = "Not tracking"; state.colour = ""; state.offer = null }
                            state.out = true
                            state.menu = true
                            // The finger is still down: keep the button's own tap from firing too.
                            do {
                                val e = awaitPointerEvent(PointerEventPass.Initial)
                                e.changes.forEach { it.consume() }
                            } while (e.changes.any { it.pressed })
                        }
                    }
                },
        ) {
            StateRing(visible = ringOn, progress = hourPart, color = dotColour) { content() }
        }
    }
    // The Obsi menu, out of the whole capsule (its right edge lines up with ⋮). Closing it sends the pill back too.
    fun close() { state.menu = false; state.out = false }
    DrawerMenu(expanded = active && state.menu, onDismissRequest = ::close) {
        if (state.running) MenuItem(
            text = { Text("Stop") }, onClick = { close(); TimeClient.stop(context) },
            leadingIcon = { androidx.compose.material3.Icon(Icons.Rounded.Stop, null) },
        )
        MenuItem(
            text = { Text(if (state.running) "Switch…" else "Start…") }, onClick = { close(); TimeClient.openPicker(context) },
            leadingIcon = { androidx.compose.material3.Icon(if (state.running) Icons.Rounded.SwapHoriz else Icons.Rounded.PlayArrow, null) },
        )
        MenuItem(
            text = { Text("Open ObsiTime") }, onClick = { close(); TimeClient.open(context) },
            leadingIcon = { androidx.compose.material3.Icon(Icons.Rounded.Timer, null) },
        )
        state.track?.let { t ->
            MenuItem(
                text = { Text("Always track this as…") }, onClick = { close(); TimeClient.trackAs(context, t) },
                leadingIcon = { androidx.compose.material3.Icon(Icons.Rounded.Sell, null) },
            )
        }
    }
    }
}
