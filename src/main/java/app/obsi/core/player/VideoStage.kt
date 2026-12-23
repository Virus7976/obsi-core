package app.obsi.core.player

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.OrientationEventListener
import android.view.WindowManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The maths of the video's full screen, kept apart so it can be tested. Upright, the video sits on top and the
 * transcript fills the rest; the line between them snaps to one of three heights. Sideways, the picture fills the
 * screen and the transcript is a panel over the right third.
 */
object StageRules {
    const val SMALL = 0
    const val NATURAL = 1
    const val VIDEO_ONLY = 2

    /**
     * The video's height in px at each snap: small, its own shape, and the whole screen. [aspect] is the video's
     * width over its height (a Short is under 1). A tall video never takes more than about 60 percent upright,
     * so there is always room to read; [least] is the smallest a video may get.
     */
    fun heights(room: Float, width: Float, aspect: Float, least: Float): FloatArray {
        val a = if (aspect.isFinite() && aspect > 0f) aspect.coerceIn(0.4f, 3f) else 16f / 9f
        val cap = room * 0.62f
        val floor = least.coerceAtMost(cap)
        val natural = (width / a).coerceAtMost(cap).coerceAtLeast(floor)
        val small = minOf(natural * 0.7f, room * 0.3f).coerceAtLeast(floor.coerceAtMost(natural))
        return floatArrayOf(small, natural, room)
    }

    /** The snap nearest to a video height of [at] px. On a tie the smaller video wins. */
    fun nearest(at: Float, heights: FloatArray): Int {
        var best = NATURAL
        var gap = Float.MAX_VALUE
        heights.forEachIndexed { i, h -> val g = abs(h - at); if (g < gap - 0.5f) { gap = g; best = i } }
        return best
    }

    /**
     * Where the line settles when let go at [at] px. A flick ([velocity] px a second past [fling]; down is a
     * bigger video) goes on to the next snap that way; a slow let go goes to the nearest.
     */
    fun settle(at: Float, velocity: Float, heights: FloatArray, fling: Float): Int = when {
        velocity > fling -> heights.indices.firstOrNull { heights[it] > at + 1f } ?: heights.lastIndex
        velocity < -fling -> heights.indices.lastOrNull { heights[it] < at - 1f } ?: 0
        else -> nearest(at, heights)
    }

    /** The side panel's width sideways: a third of the screen, at least [least], at most half. */
    fun panelWidth(width: Float, least: Float): Float = maxOf(width / 3f, least).coerceAtMost(width * 0.5f)

    /** How open the side panel is (0 shut, 1 open) after the finger moved [dx] px; left opens it. */
    fun panelShare(now: Float, dx: Float, panel: Float): Float = (now - dx / panel.coerceAtLeast(1f)).coerceIn(0f, 1f)

    /** Whether the side panel stays open when let go. A flick ([velocity] px a second, left negative) wins. */
    fun panelStays(share: Float, velocity: Float, fling: Float): Boolean = when {
        velocity < -fling -> true
        velocity > fling -> false
        else -> share > 0.5f
    }
}

/**
 * Where the video is on screen: in the reader, or full screen. One per reader screen ([rememberVideoStage]); the
 * reader's layout ([ReaderStage]), its header ([ReaderHeader]) and the app all read and move the same one.
 *  - Upright full screen: the video on top, the live transcript under it. [snap] is the line between them.
 *  - Sideways full screen: only the picture; the transcript slides in as a side panel ([panelOpen]).
 * Turning the phone moves between the two and keeps each one's place.
 */
@Stable
class VideoStage internal constructor() {
    /** Full screen. */
    var full by mutableStateOf(false)
        private set
    /** The phone is sideways. Set by [ReaderStage] from the screen. */
    var landscape by mutableStateOf(false)
        internal set
    /** The phone's own Auto-rotate is on. While it is off, full screen offers a rotate button. */
    var autoRotate by mutableStateOf(true)
        internal set
    /** Auto-rotate off: the rotate button has turned the video sideways. */
    var turned by mutableStateOf(false)
        private set
    /** Upright full screen: which height the video has ([StageRules.SMALL], NATURAL or VIDEO_ONLY). */
    var snap by mutableIntStateOf(StageRules.NATURAL)
        private set
    /** Sideways full screen: the transcript panel is out. */
    var panelOpen by mutableStateOf(false)
        private set
    /** The side panel's width, for the picture's buttons to keep clear of it. */
    var panelDp by mutableStateOf(0.dp)
        internal set

    internal var panelDrag by mutableStateOf<Float?>(null)
    internal var panelPx = 1f
    internal var lastTextSnap = StageRules.NATURAL
    /** Full screen came from turning the phone in the reader, so turning it back goes back to the reader. */
    internal var byTurn = false
    /** Left full screen while sideways: stay upright until the phone is held upright, then follow it again. */
    internal var holdUpright by mutableStateOf(false)

    /** The transcript shows under the video (upright full screen). */
    val textBelow: Boolean get() = full && !landscape && snap != StageRules.VIDEO_ONLY
    /** The transcript shows beside the picture (sideways, panel out). */
    val textBeside: Boolean get() = full && landscape && panelOpen
    /** Full screen with the transcript in sight. */
    val showsText: Boolean get() = textBelow || textBeside
    /** Full screen with only the picture. */
    val pictureOnly: Boolean get() = full && !showsText
    /** Full screen and Auto-rotate off: offer a button that turns the video. */
    val offerRotate: Boolean get() = full && !autoRotate

    // Entering full screen ends any wait to be held upright: a stale hold would pin the screen upright in full screen.
    fun enter() { full = true; byTurn = false; holdUpright = false }

    /** Leave full screen for the reader. Sideways, the screen turns upright and waits for the phone to follow. */
    fun leave() {
        if (full && landscape && autoRotate) holdUpright = true
        full = false; turned = false; panelOpen = false; panelDrag = null; byTurn = false
    }

    fun toggle() { if (full) leave() else enter() }

    /** Back, one step: the side panel first, then full screen. True when it did something. */
    fun back(): Boolean = when {
        textBeside -> { panelOpen = false; true }
        full -> { leave(); true }
        else -> false
    }

    /** Show the transcript: the side panel sideways, the last split upright. */
    fun showText() {
        if (landscape) panelOpen = true
        else snapTo(lastTextSnap.takeIf { it != StageRules.VIDEO_ONLY } ?: StageRules.NATURAL)
    }

    /** Only the picture: the panel away sideways, the video taking the screen upright. */
    fun videoOnly() { if (landscape) panelOpen = false else snapTo(StageRules.VIDEO_ONLY) }

    fun setPanel(open: Boolean) { panelOpen = open; panelDrag = null }

    /** The rotate button (Auto-rotate off): sideways, then upright again. */
    fun rotate() { turned = !turned }

    fun snapTo(i: Int) {
        val s = i.coerceIn(StageRules.SMALL, StageRules.VIDEO_ONLY)
        if (snap != StageRules.VIDEO_ONLY) lastTextSnap = snap
        snap = s
    }

    /** A finger moving the side panel by [dx] px. */
    fun dragPanel(dx: Float) {
        val now = panelDrag ?: if (panelOpen) 1f else 0f
        panelDrag = StageRules.panelShare(now, dx, panelPx)
    }

    /** The finger let go of the side panel. */
    fun releasePanel(velocity: Float = 0f, fling: Float = Float.MAX_VALUE) {
        val s = panelDrag ?: return
        panelOpen = StageRules.panelStays(s, velocity, fling)
        panelDrag = null
    }

    /** While a finger moves the panel: true if letting go now leaves it open. */
    internal val panelWouldOpen: Boolean get() = (panelDrag ?: if (panelOpen) 1f else 0f) > 0.5f

    internal fun turnIn() { byTurn = true; full = true }
}

/** One stage per reader screen. A new [key] (another video) starts in the reader. */
@Composable
fun rememberVideoStage(key: Any?): VideoStage = remember(key) { VideoStage() }

/**
 * The colours under the stage: the app's own in the reader, and a calm dark set in full screen when the app's
 * theme is light, so the transcript reads well beside a picture. A dark theme is kept as it is.
 */
@Composable
fun rememberStageScheme(stage: VideoStage): ColorScheme {
    val base = MaterialTheme.colorScheme
    val dark = stage.full && base.background.luminance() > 0.4f
    return remember(base, dark) { if (dark) stageDark(base) else base }
}

/** Puts [rememberStageScheme] round a reader screen. Always the same shape, so nothing inside is made again. */
@Composable
fun StageTheme(stage: VideoStage, content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = rememberStageScheme(stage),
        typography = MaterialTheme.typography,
        shapes = MaterialTheme.shapes,
        content = content,
    )
}

private fun stageDark(base: ColorScheme): ColorScheme {
    val text = Color(0xFFECEAF0)
    val muted = Color(0xFFB6B2BE)
    val bg = Color(0xFF0F0F12)
    fun lift(c: Color) = lerp(c, Color.White, 0.32f)
    return base.copy(
        primary = lift(base.primary), onPrimary = Color(0xFF16141A),
        secondary = lift(base.secondary), onSecondary = Color(0xFF16141A),
        tertiary = lift(base.tertiary), onTertiary = Color(0xFF16141A),
        background = bg, onBackground = text,
        surface = bg, onSurface = text,
        surfaceVariant = Color(0xFF26242B), onSurfaceVariant = muted,
        surfaceTint = lift(base.primary),
        inverseSurface = text, inverseOnSurface = Color(0xFF1A191E),
        outline = Color(0xFF6E6A76), outlineVariant = Color(0xFF3A3840),
        surfaceBright = Color(0xFF35343B), surfaceDim = bg,
        surfaceContainerLowest = Color(0xFF0A0A0C), surfaceContainerLow = Color(0xFF141418),
        surfaceContainer = Color(0xFF1A191E), surfaceContainerHigh = Color(0xFF222127),
        surfaceContainerHighest = Color(0xFF2B2A31),
    )
}

private fun Context.findActivity(): Activity? {
    var c: Context = this
    while (c is ContextWrapper && c !is Activity) c = c.baseContext
    return c as? Activity
}

/**
 * The reader's layout: [top] (the header with the video) and [body] (find, the transcript, the note bar).
 *  - In the reader: one over the other, as before.
 *  - Upright full screen: the video on top at its own shape, the transcript under it on a dark surface, with a
 *    grab line between them. Drag the line to give one more room; it snaps to video small, video natural and
 *    video only. Double tap the line to switch between small and natural.
 *  - Sideways full screen: the picture edge to edge, and the transcript as a see-through panel over the right
 *    third. Swipe in from the right of the picture (or the transcript button) to open it, swipe it back out or
 *    tap its X to close it.
 * The body is always the same one, only moved, so the transcript keeps its place, highlights and scroll.
 * It also turns the screen: full screen follows the phone's Auto-rotate; with Auto-rotate off the rotate button
 * turns it. Turning the phone sideways while the video shows goes full screen, and back upright goes back.
 * [pictureOnly] (picture in picture) shows only the top. [turnToFull] false (text only reading, say) keeps a
 * turned phone in the reader.
 */
@Composable
fun ReaderStage(
    stage: VideoStage,
    host: PlayerHost,
    modifier: Modifier = Modifier,
    pictureOnly: Boolean = false,
    turnToFull: Boolean = true,
    top: @Composable ColumnScope.() -> Unit,
    body: @Composable ColumnScope.() -> Unit,
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val land = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    SideEffect { stage.landscape = land }
    StageTurning(stage, host, activity, land, pictureOnly, turnToFull)

    val density = LocalDensity.current
    val still = app.obsi.core.ui.reduceMotion()
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    // The video's own shape, so a vertical Short gets more of the screen than a wide video.
    var aspect by remember { mutableFloatStateOf(16f / 9f) }
    DisposableEffect(host) {
        val exo = host.exo
        fun read(v: VideoSize) { if (v.width > 0 && v.height > 0) aspect = v.width * v.pixelWidthHeightRatio / v.height }
        read(exo.videoSize)
        val l = object : Player.Listener { override fun onVideoSizeChanged(videoSize: VideoSize) { read(videoSize) } }
        exo.addListener(l)
        onDispose { exo.removeListener(l) }
    }

    val portraitFull = stage.full && !land && !pictureOnly
    val landFull = stage.full && land && !pictureOnly

    BoxWithConstraints(modifier.clipToBounds()) {
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        val least = with(density) { 120.dp.toPx() }
        val heights = remember(w, h, aspect) { StageRules.heights(h, w, aspect, least) }
        val fling = with(density) { 900.dp.toPx() }
        val panelPx = StageRules.panelWidth(w, with(density) { 300.dp.toPx() })
        val panelDp = with(density) { panelPx.toDp() }
        SideEffect { stage.panelPx = panelPx; stage.panelDp = panelDp }

        // The header's height in the reader, so full screen grows out of it with no jump.
        val readerTop = remember { IntArray(1) }
        // Upright: the video's height. Starts where the header was, then springs to the snap.
        val split = remember { Animatable(0f) }
        var dragTop by remember { mutableStateOf<Float?>(null) }
        val dragging by remember { derivedStateOf { dragTop != null } }
        var dragNear by remember { mutableIntStateOf(-1) }
        val mem = remember { BooleanArray(1) } // [0]: was sideways full screen, so upright comes back at its place
        LaunchedEffect(land, stage.full) { if (!stage.full) mem[0] = false else if (land) mem[0] = true }
        val target = heights[stage.snap.coerceIn(0, 2)]
        LaunchedEffect(portraitFull, target, still) {
            if (!portraitFull) { split.snapTo(0f); return@LaunchedEffect }
            if (split.value <= 0f) {
                val start = readerTop[0].toFloat()
                if (mem[0] || start <= 0f) { mem[0] = false; split.snapTo(target); return@LaunchedEffect }
                split.snapTo(start)
            }
            if (still) split.snapTo(target) else split.animateTo(target, spring(0.86f, 380f))
        }

        // Sideways: how open the panel is, following the finger and springing when let go.
        val panel = remember { Animatable(0f) }
        LaunchedEffect(Unit) {
            snapshotFlow { Triple(stage.panelDrag, stage.full && stage.landscape && stage.panelOpen, app.obsi.core.ui.MotionSetting.still) }
                .collectLatest { (d, open, noMotion) ->
                    if (d != null) panel.snapTo(d)
                    else {
                        val t = if (open) 1f else 0f
                        if (noMotion) panel.snapTo(t) else panel.animateTo(t, spring(0.9f, 420f))
                    }
                }
        }

        val bodyLook = when {
            landFull -> Modifier.background(Color(0xFF0E0E11).copy(alpha = 0.86f))
                .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.End))
            portraitFull -> Modifier.background(MaterialTheme.colorScheme.background)
            else -> Modifier
        }

        Layout(
            content = {
                Column(Modifier.fillMaxWidth(), content = top)
                Box(bodyLook) {
                    Column(Modifier.fillMaxSize()) {
                        if (portraitFull) SplitHandle(
                            dragging = dragging,
                            state = rememberDraggableState { d ->
                                val now = (dragTop ?: split.value) + d
                                val at = now.coerceIn(heights[0] * 0.8f, h)
                                dragTop = at
                                val n = StageRules.nearest(at, heights)
                                if (n != dragNear) { if (dragNear != -1) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); dragNear = n }
                            },
                            onStart = {
                                dragTop = split.value
                                dragNear = StageRules.nearest(split.value, heights)
                                scope.launch { split.stop() }
                            },
                            onStop = { v ->
                                val at = dragTop ?: split.value
                                val i = StageRules.settle(at, v, heights, fling)
                                dragNear = -1
                                stage.snapTo(i)
                                scope.launch {
                                    split.snapTo(at)
                                    dragTop = null
                                    if (still) split.snapTo(heights[i]) else split.animateTo(heights[i], spring(0.86f, 380f), initialVelocity = v)
                                }
                            },
                            onBigger = { stage.snapTo((stage.snap + 1).coerceAtMost(StageRules.VIDEO_ONLY)) },
                            onSmaller = { stage.snapTo((stage.snap - 1).coerceAtLeast(StageRules.SMALL)) },
                            onFlip = { stage.snapTo(if (stage.snap == StageRules.SMALL) StageRules.NATURAL else StageRules.SMALL) },
                            onVideoOnly = { stage.videoOnly() },
                        )
                        if (landFull) PanelTop(stage, fling)
                        body()
                    }
                    // The panel's left edge is a grab line too: swipe it right to put the panel away.
                    if (landFull) PanelEdge(stage, fling, Modifier.align(Alignment.CenterStart))
                }
            },
        ) { ms, c ->
            val cw = c.maxWidth
            val ch = c.maxHeight
            when {
                pictureOnly -> {
                    val t = ms[0].measure(Constraints.fixed(cw, ch))
                    val bodyH = (ch - heights[StageRules.NATURAL].roundToInt()).coerceAtLeast(0)
                    val b = ms[1].measure(Constraints.fixed(cw, bodyH))
                    layout(cw, ch) { t.place(0, 0); b.place(0, ch) }
                }
                landFull -> {
                    val pw = panelPx.roundToInt().coerceIn(0, cw)
                    val t = ms[0].measure(Constraints.fixed(cw, ch))
                    val b = ms[1].measure(Constraints.fixed(pw, ch))
                    val share = panel.value
                    val x = if (share <= 0.001f) cw else (cw - pw * share).roundToInt()
                    layout(cw, ch) { t.place(0, 0); b.place(x, 0) }
                }
                portraitFull -> {
                    val s = dragTop ?: split.value
                    val topH = (if (s <= 0f) readerTop[0].toFloat() else s).roundToInt().coerceIn(0, ch)
                    val t = ms[0].measure(Constraints.fixed(cw, topH))
                    // The transcript slides down under the edge instead of being squashed as the video grows.
                    val bodyH = maxOf(ch - topH, ch - heights[StageRules.NATURAL].roundToInt()).coerceIn(0, ch)
                    val b = ms[1].measure(Constraints.fixed(cw, bodyH))
                    layout(cw, ch) { t.place(0, 0); b.place(0, topH) }
                }
                else -> {
                    val t = ms[0].measure(Constraints(minWidth = cw, maxWidth = cw, minHeight = 0, maxHeight = ch))
                    readerTop[0] = t.height
                    val b = ms[1].measure(Constraints.fixed(cw, (ch - t.height).coerceAtLeast(0)))
                    layout(cw, ch) { t.place(0, 0); b.place(0, t.height) }
                }
            }
        }
    }
}

/** The grab line between the video and the transcript, upright. A short pill that widens while held. */
@Composable
private fun SplitHandle(
    dragging: Boolean,
    state: androidx.compose.foundation.gestures.DraggableState,
    onStart: () -> Unit,
    onStop: (Float) -> Unit,
    onBigger: () -> Unit,
    onSmaller: () -> Unit,
    onFlip: () -> Unit,
    onVideoOnly: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val wide by animateDpAsState(if (dragging) 52.dp else 36.dp, spring(0.7f, 600f), label = "handleWide")
    Box(
        Modifier.fillMaxWidth().height(22.dp)
            .draggable(state, Orientation.Vertical, onDragStarted = { onStart() }, onDragStopped = { v -> onStop(v) })
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { onFlip() }) }
            .semantics {
                contentDescription = "Line between the video and the transcript"
                onClick("Switch video size") { onFlip(); true }
                customActions = listOf(
                    CustomAccessibilityAction("Bigger video") { onBigger(); true },
                    CustomAccessibilityAction("Smaller video") { onSmaller(); true },
                    CustomAccessibilityAction("Video only") { onVideoOnly(); true },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.width(wide).height(4.dp).clip(CircleShape)
                .background(scheme.onSurfaceVariant.copy(alpha = if (dragging) 0.8f else 0.4f)),
        )
    }
}

/** The top of the side panel: its name and X. Swipe it right to put the panel away. */
@Composable
private fun PanelTop(stage: VideoStage, fling: Float) {
    val haptic = LocalHapticFeedback.current
    var was by remember { mutableStateOf(true) }
    Row(
        Modifier.fillMaxWidth().height(44.dp).padding(start = 18.dp, end = 4.dp)
            .draggable(
                rememberDraggableState { d ->
                    stage.dragPanel(d)
                    val now = stage.panelWouldOpen
                    if (now != was) { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); was = now }
                },
                Orientation.Horizontal,
                onDragStarted = { was = stage.panelWouldOpen },
                onDragStopped = { v -> stage.releasePanel(v, fling) },
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Transcript", style = MaterialTheme.typography.labelLarge, color = Color.White.copy(alpha = 0.75f))
        Spacer(Modifier.weight(1f))
        IconButton(onClick = { stage.setPanel(false) }) { Icon(Icons.Rounded.Close, "Hide the transcript", tint = Color.White.copy(alpha = 0.8f)) }
    }
}

/** The panel's left edge: a slim pill to grab and swipe right. Kept clear of the phone's Back swipe. */
@Composable
private fun PanelEdge(stage: VideoStage, fling: Float, modifier: Modifier) {
    val haptic = LocalHapticFeedback.current
    var was by remember { mutableStateOf(true) }
    Box(
        modifier.width(18.dp).fillMaxHeight(0.5f)
            .systemGestureExclusion()
            .draggable(
                rememberDraggableState { d ->
                    stage.dragPanel(d)
                    val now = stage.panelWouldOpen
                    if (now != was) { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); was = now }
                },
                Orientation.Horizontal,
                onDragStarted = { was = stage.panelWouldOpen },
                onDragStopped = { v -> stage.releasePanel(v, fling) },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(width = 4.dp, height = 36.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.35f)))
    }
}

/**
 * Turns the screen for the stage, the way the phone's own video players do.
 *  - Auto-rotate on: the screen follows the phone. Turning it sideways while the video shows goes full screen;
 *    turning it back goes back to where you were. Leaving full screen while sideways turns the screen upright and
 *    waits until the phone is held upright before following it again, so it does not flip straight back.
 *  - Auto-rotate off: the screen stays as the phone has it; the rotate button ([VideoStage.rotate]) turns it.
 * Picture in picture is left alone. Full screen lets the picture run into a camera cutout at the short edges.
 */
@Composable
private fun StageTurning(stage: VideoStage, host: PlayerHost, activity: Activity?, land: Boolean, pip: Boolean, turnToFull: Boolean) {
    val context = LocalContext.current
    DisposableEffect(context) {
        val r = context.contentResolver
        fun read() = runCatching { Settings.System.getInt(r, Settings.System.ACCELEROMETER_ROTATION, 1) == 1 }.getOrDefault(true)
        stage.autoRotate = read()
        val obs = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { stage.autoRotate = read() }
        }
        runCatching { r.registerContentObserver(Settings.System.getUriFor(Settings.System.ACCELEROMETER_ROTATION), false, obs) }
        onDispose { runCatching { r.unregisterContentObserver(obs) } }
    }

    val ps = host.state.collectAsState()
    val pictureOn by remember { derivedStateOf { ps.value.videoOn } }
    LaunchedEffect(land, pictureOn, pip, turnToFull) {
        if (pip || activity?.isInPictureInPictureMode == true) return@LaunchedEffect
        if (land) {
            if (turnToFull && !stage.full && pictureOn && !stage.holdUpright && stage.autoRotate) stage.turnIn()
        } else if (stage.byTurn) {
            stage.leave()
        }
    }

    // Held upright after leaving full screen sideways: let go once the phone itself is upright.
    DisposableEffect(stage.holdUpright, context) {
        if (!stage.holdUpright) return@DisposableEffect onDispose {}
        val l = object : OrientationEventListener(context) {
            override fun onOrientationChanged(o: Int) {
                if (o == ORIENTATION_UNKNOWN) return
                if (o <= 20 || o >= 340 || o in 160..200) stage.holdUpright = false
            }
        }
        if (l.canDetectOrientation()) l.enable() else stage.holdUpright = false
        onDispose { l.disable() }
    }

    val want = when {
        pip -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        stage.holdUpright -> ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT
        stage.full && stage.turned && !stage.autoRotate -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }
    SideEffect { activity?.let { if (it.requestedOrientation != want) it.requestedOrientation = want } }
    DisposableEffect(activity) { onDispose { activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED } }

    DisposableEffect(stage.full, activity) {
        val win = activity?.window
        if (!stage.full || win == null || Build.VERSION.SDK_INT < 28) return@DisposableEffect onDispose {}
        val lp = win.attributes
        val before = lp.layoutInDisplayCutoutMode
        lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        win.attributes = lp
        onDispose {
            val back = win.attributes
            back.layoutInDisplayCutoutMode = before
            win.attributes = back
        }
    }
}

/** The side panel's width for the picture's buttons, while it is out. */
internal fun VideoStage.panelInset(): Dp = if (textBeside) panelDp else 0.dp
