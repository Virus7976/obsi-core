package app.obsi.core.ui

import android.provider.Settings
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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.obsi.core.time.TimeClient
import app.obsi.core.time.TimeNow
import app.obsi.core.time.TimePeekRules
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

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
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { TimeClient.refresh(context) }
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

/** True when the phone's "Remove animations" is on: the pill fades instead of sliding. */
@Composable
private fun reduceMotion(): Boolean {
    val context = LocalContext.current
    return remember {
        runCatching { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }.getOrDefault(false)
    }
}

/**
 * A ⋮ button (or the top-right control of a bar) with the peek growing out of it to the left: "● School · 19m".
 * While out it takes room from the title beside it, then gives it back. A tap on it: Stop, Switch, Open ObsiTime
 * (or, for an offer, starts tracking it), and "Always track this as…" when the screen said what it shows.
 * [onPicture] draws it dark, for over a video. [active] false hides it here, for the twin of a screen's two ⋮
 * buttons that is out of sight.
 */
@Composable
fun TimePeekAnchor(state: TimePeekState, modifier: Modifier = Modifier, onPicture: Boolean = false, active: Boolean = true, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val still = reduceMotion()
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        AnimatedVisibility(
            visible = active && state.out,
            enter = if (still) fadeIn() else expandHorizontally(expandFrom = Alignment.End) + fadeIn(),
            exit = if (still) fadeOut() else shrinkHorizontally(shrinkTowards = Alignment.End) + fadeOut(),
        ) {
            Box {
                val dot = state.colour.takeIf { it.isNotBlank() }?.let { runCatching { Color(android.graphics.Color.parseColor(it)) }.getOrNull() }
                    ?: if (state.running) scheme.primary else scheme.outline
                Surface(
                    onClick = {
                        val o = state.offer
                        if (o != null) { TimeClient.start(context, o); state.out = false } else state.menu = true
                    },
                    shape = CircleShape,
                    color = if (onPicture) Color(0x99000000) else scheme.surfaceContainerHighest,
                    contentColor = if (onPicture) Color.White else scheme.onSurface,
                    modifier = Modifier.padding(start = 4.dp).height(36.dp).widthIn(max = 220.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                ) {
                    Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        PathDot(dot, size = 8)
                        Spacer(Modifier.width(8.dp))
                        Text(state.text, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                // Closing the menu sends the pill back too.
                fun close() { state.menu = false; state.out = false }
                DropdownMenu(expanded = state.menu, onDismissRequest = ::close) {
                    if (state.running) DropdownMenuItem(text = { Text("Stop") }, onClick = { close(); TimeClient.stop(context) })
                    DropdownMenuItem(text = { Text("Switch…") }, onClick = { close(); TimeClient.openPicker(context) })
                    DropdownMenuItem(text = { Text("Open ObsiTime") }, onClick = { close(); TimeClient.open(context) })
                    state.track?.let { t ->
                        DropdownMenuItem(text = { Text("Always track this as…") }, onClick = { close(); TimeClient.trackAs(context, t) })
                    }
                }
            }
        }
        content()
    }
}
