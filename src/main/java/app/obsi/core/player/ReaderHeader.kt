package app.obsi.core.player

import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.VideocamOff
import androidx.compose.ui.semantics.contentDescription
import app.obsi.core.ui.DrawerMenu
import app.obsi.core.ui.MorphingPlayButton
import app.obsi.core.data.Transcripts
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.min
import androidx.compose.ui.viewinterop.AndroidView
import app.obsi.core.data.Chapter
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.Popup
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Surface
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.Canvas
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay

private val TopRow = 56.dp
private val SmallRow = 64.dp
private val Controls = 80.dp
private val Speeds = listOf(1f, 1.25f, 1.5f, 1.75f, 2f, 0.75f)

/** True while a source is loading or the player is catching up, and there is no error to show instead. */
private val PlayerState.waiting get() = error == null && (loading || (buffering && !playing))

private fun nextSpeed(now: Float) = PlayerRules.nextSpeed(now, Speeds)
private fun speedLabel(s: Float) = PlayerRules.speedText(s)

/**
 * The top of the reader, in three shapes.
 *  - Watching: only the picture. Its buttons sit on it, appear when you tap it, and leave by themselves.
 *  - Listening: a slim top row and the controls.
 *  - Reading: one row with a small picture, the title, the time and play.
 * The same video view moves between them, so playback never restarts. Shared by every Obsi app with a player.
 */
@OptIn(UnstableApi::class)
@Composable
fun ReaderHeader(
    title: String,
    author: String,
    /** The picture shown while it is folded and the video is off. */
    thumb: String?,
    ps: State<PlayerState>,
    host: PlayerHost,
    collapsed: Boolean,
    onExpand: () -> Unit,
    onBack: () -> Unit,
    searching: Boolean,
    onFind: () -> Unit,
    pinned: Boolean,
    onPin: () -> Unit,
    chapters: List<Chapter>,
    onJump: (Double) -> Unit,
    full: Boolean,
    onFull: () -> Unit,
    menuOpen: Boolean,
    onMenu: (Boolean) -> Unit,
    /** In full screen: the line being said now, shown over the bottom of the picture. Null shows nothing. */
    caption: (() -> String?)? = null,
    /** Only the picture, with no buttons, line or captions: the app is a small window (picture in picture). */
    bare: Boolean = false,
    /** Offered once by the ObsiTime peek when nothing is tracked, like "Watching/<channel>". Null offers nothing. */
    timeSuggest: String? = null,
    /** True while the screen has something open over it (a sheet, find): the peek waits. */
    peekBusy: Boolean = false,
    /** What plays, for Auto track: adds "Track this as…" to ⋮ (with ObsiTime on the phone). Null adds nothing. */
    trackThis: app.obsi.core.time.Seen? = null,
    /**
     * Set while the text is away from what plays ("Back to now"), or just after a far jump ("Back to 0:42"):
     * a small badge on the play button's corner does it, and play keeps its own tap. With the picture's buttons
     * hidden, the badge sits on the picture's corner instead. Null: no badge.
     */
    backTo: app.obsi.core.ui.BackTo? = null,
    menuItems: @Composable ColumnScope.() -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val picture by remember { derivedStateOf { ps.value.videoOn } }
    val playing by remember { derivedStateOf { ps.value.playing } }
    val waiting by remember { derivedStateOf { ps.value.error == null && (ps.value.loading || (ps.value.buffering && !ps.value.playing)) } }
    // Listening has one small bar: the folded one, with the thumbnail. It never unfolds into a second small bar.
    val folded = collapsed || !picture
    val t by animateFloatAsState(if (folded) 1f else 0f, spring(1f, 500f), label = "fold")

    // Over the picture the buttons come and go: a tap shows them, and they leave after a few seconds.
    // A paused video keeps them, because there is nothing to watch.
    var shown by remember { mutableStateOf(true) }
    var pokes by remember { mutableIntStateOf(0) }
    LaunchedEffect(collapsed) { if (!collapsed) shown = true }
    LaunchedEffect(shown, pokes, playing, menuOpen) { if (shown && playing && !menuOpen) { delay(3500); shown = false } }
    // Double tap a side of the picture to skip, with a short sign of which way it went.
    var skipWay by remember { mutableIntStateOf(1) }
    var skips by remember { mutableIntStateOf(0) }
    var skipSign by remember { mutableStateOf(false) }
    LaunchedEffect(skips) { if (skips > 0) { skipSign = true; delay(500); skipSign = false } }
    // Listening, the bar is one small row. A tap on the title opens the seek bar and skip buttons,
    // and they close by themselves when you leave them alone.
    var listenOpen by remember { mutableStateOf(false) }
    var listenPokes by remember { mutableIntStateOf(0) }
    LaunchedEffect(collapsed, picture) { if (collapsed || picture) listenOpen = false }
    LaunchedEffect(listenOpen, listenPokes, menuOpen) { if (listenOpen && !menuOpen) { delay(5000); listenOpen = false } }
    val controlsOpen = !picture && listenOpen
    // The ObsiTime peek slides out of ⋮ now and then. Never while a menu or the controls are in use.
    val peek = app.obsi.core.ui.rememberTimePeek(
        timeSuggest,
        busy = peekBusy || menuOpen || controlsOpen || (picture && !collapsed && shown && playing),
        trackThis = trackThis,
    )
    // The app's own items, then "Track this as…" at the end.
    val items: @Composable ColumnScope.() -> Unit = {
        menuItems()
        if (trackThis != null) app.obsi.core.ui.TrackThisMenuItem(trackThis, onDone = { onMenu(false) })
    }
    // One tap on the small bar does the one thing it can: show the picture's player, or open the listening controls.
    fun tapBar() {
        if (picture) onExpand()
        else { listenOpen = !listenOpen; if (listenOpen && collapsed) onExpand() }
    }

    BoxWithConstraints(Modifier.fillMaxWidth().background(if (full) Color.Black else scheme.background).clipToBounds()) {
        val width = maxWidth
        val room = maxHeight
        val screen = LocalConfiguration.current.screenHeightDp.dp
        // In landscape a full width picture would fill the screen, so it stops at 40 percent.
        val fullHeight = if (full) room else min(width * 9f / 16f, screen * 0.4f)
        val videoHeight by animateDpAsState(if (picture) fullHeight else 0.dp, spring(1f, 450f), label = "picture")
        val openTop = 0.dp
        // The 3dp under the picture is the thin progress line, so you can see how much is left with the buttons hidden.
        val openTarget = if (full) room else if (picture) fullHeight + 3.dp else SmallRow
        val open by animateDpAsState(openTarget, spring(1f, 450f), label = "open")
        val extra by animateDpAsState(if (controlsOpen) Controls else 0.dp, spring(1f, 450f), label = "controls")
        val tap = remember { MutableInteractionSource() }

        Box(Modifier.fillMaxWidth().height(lerp(open, SmallRow, t) + extra)) {
            val rowAlpha by animateFloatAsState(if (!picture) 1f else t, tween(220), label = "rowAlpha")
            if (rowAlpha > 0f) Row(
                Modifier.fillMaxWidth().height(lerp(TopRow, SmallRow, t)).graphicsLayer { alpha = rowAlpha }.padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                Spacer(Modifier.width(lerp(0.dp, 84.dp, t)))
                Column(
                    Modifier.weight(1f).fillMaxHeight().padding(end = 8.dp).clickable(
                        tap, null, enabled = folded,
                        onClickLabel = if (picture) "Show the player" else if (listenOpen) "Hide the controls" else "Show the controls",
                        onClick = ::tapBar,
                    ),
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    // With the controls open, the row under has the times, so the channel goes here. Otherwise the time does.
                    if (controlsOpen) {
                        if (author.isNotBlank()) Text(
                            author, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant,
                        )
                    } else SmallTime(ps, Modifier)
                }
                // One play button at a time: with the controls open, the big one below has the job.
                // The badge sits on the left corner: the right one would sit under ⋮'s touch area.
                if (folded && !controlsOpen) app.obsi.core.ui.CornerBadge(backTo, corner = Alignment.TopStart) {
                    MorphingPlayButton(playing = playing, onClick = { host.toggle() }, size = 40.dp)
                }
                // Over the picture its own ⋮ has the peek; this one only while the bar is what you see.
                app.obsi.core.ui.TimePeekAnchor(peek, active = !picture || t >= 0.5f) {
                    Box {
                        // A long job (making context) shows as a ring round ⋮; the menu says what it is.
                        app.obsi.core.ui.JobsRing { IconButton(onClick = { onMenu(true) }) { Icon(Icons.Rounded.MoreVert, "More") } }
                        ReaderMenu(menuOpen, onMenu, items)
                    }
                }
            }

            // Open, it fills the width at the top. Folded, it sits after the back arrow.
            Box(
                Modifier.offset(lerp(0.dp, 56.dp, t), lerp(openTop, 11.dp, t))
                    .size(lerp(width, 74.dp, t), lerp(videoHeight, 42.dp, t))
                    .background(Color.Black).clipToBounds(),
                contentAlignment = Alignment.Center,
            ) {
                if (picture || videoHeight > 1.dp) AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { c ->
                        // A TextureView, so the picture slides and fades with the screen instead of lagging behind it.
                        (android.view.LayoutInflater.from(c).inflate(app.obsi.core.R.layout.obsi_player_texture, null) as PlayerView).apply {
                            useController = false
                            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                            player = host.exo
                        }
                    },
                    onRelease = { it.player = null },
                ) else if (t > 0f) AsyncImage(thumb, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                if (picture && waiting) LoadingIndicator()
                Box(
                    Modifier.fillMaxSize()
                        .pointerInput(folded, picture, collapsed) {
                            detectTapGestures(
                                onTap = { if (folded) tapBar() else shown = !shown },
                                // Folded, a tap must answer at once, so there is no wait for a second tap.
                                onDoubleTap = if (folded) null else { o ->
                                    skipWay = if (o.x < size.width / 2f) -1 else 1
                                    host.skip(skipWay * 10.0)
                                    skips++
                                    pokes++
                                },
                            )
                        }
                        .semantics { onClick(if (folded) "Show the player" else "Show the buttons") { if (folded) tapBar() else shown = !shown; true } },
                )
                // The buttons need the whole picture. While it grows or folds they stay away, or they pile up in a thin strip.
                val grown = if (fullHeight > 0.dp) (videoHeight / fullHeight) else 0f
                if (picture && t < 0.5f && grown > 0.7f && !bare) {
                    val on = shown || !playing
                    Box(Modifier.fillMaxSize().graphicsLayer { alpha = (1f - t * 2f) * ((grown - 0.7f) / 0.3f).coerceIn(0f, 1f) }) {
                        AnimatedVisibility(visible = on, enter = fadeIn(tween(200)), exit = fadeOut(tween(300))) {
                            Box(Modifier.fillMaxSize().background(Color(0x55000000)))
                        }
                        PictureTopButtons(ps, host, onBack, on, full, pinned, onPin, menuOpen, onMenu, items, peek, onPoke = { pokes++ })
                        AnimatedVisibility(visible = on, enter = fadeIn(tween(200)), exit = fadeOut(tween(300)), modifier = Modifier.fillMaxSize()) {
                            PictureCentre(ps, host, chapters, onJump, full, onFull, onPoke = { pokes++ }, backTo = backTo)
                        }
                        // Buttons hidden: the way back stays on the picture's corner, so it never needs a tap to find.
                        app.obsi.core.ui.CornerBadge(
                            backTo.takeIf { !on && !full }, Modifier.align(Alignment.BottomEnd).padding(end = 6.dp, bottom = 8.dp),
                            corner = Alignment.BottomEnd, out = (-18).dp,
                        ) {}
                        if (full && caption != null) FullCaption(caption, lifted = on)
                        AnimatedVisibility(
                            visible = skipSign, enter = fadeIn(tween(80)), exit = fadeOut(tween(250)),
                            modifier = Modifier.align(if (skipWay < 0) Alignment.CenterStart else Alignment.CenterEnd).padding(horizontal = 40.dp),
                        ) {
                            Box(Modifier.size(64.dp).clip(CircleShape).background(Color(0x66000000)), contentAlignment = Alignment.Center) {
                                Icon(if (skipWay < 0) Icons.Rounded.Replay10 else Icons.Rounded.Forward10, null, Modifier.size(34.dp), tint = Color.White)
                            }
                        }
                    }
                }
            }

            val ctlAlpha by animateFloatAsState(if (controlsOpen) 1f else 0f, tween(220), label = "ctlAlpha")
            if (ctlAlpha > 0f && !picture) Column(
                Modifier.offset(y = SmallRow).height(Controls).graphicsLayer { alpha = ctlAlpha }.padding(horizontal = 12.dp),
            ) { PlayerControls(ps, host, chapters, onJump, onPoke = { listenPokes++ }, backTo = backTo) }
        }
        // One bar at a time: the open controls and the buttons on the picture have their own seek bar, so this line waits.
        if (!bare && !controlsOpen && (t > 0f || (picture && !(shown || !playing)))) SmallProgress(ps, chapters, Modifier.align(Alignment.BottomStart), if (collapsed) 2.dp else 3.dp)
    }
}

/**
 * Along the top of the picture. Back and More never leave: they are how you get out, and an open menu must not
 * vanish under your finger. The small choices come and go with the other buttons, so a playing video stays clean.
 */
@Composable
private fun PictureTopButtons(
    ps: State<PlayerState>,
    host: PlayerHost,
    onBack: () -> Unit,
    on: Boolean,
    full: Boolean,
    pinned: Boolean,
    onPin: () -> Unit,
    menuOpen: Boolean,
    onMenu: (Boolean) -> Unit,
    menuItems: @Composable ColumnScope.() -> Unit,
    peek: app.obsi.core.ui.TimePeekState,
    onPoke: () -> Unit,
) {
    val speed by remember { derivedStateOf { ps.value.speed } }
    val canWatch by remember { derivedStateOf { ps.value.canWatch } }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        OverlayButton(if (full) "Leave full screen" else "Back", onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, null, Modifier.size(22.dp), tint = Color.White) }
        Spacer(Modifier.weight(1f))
        AnimatedVisibility(visible = on, enter = fadeIn(tween(200)), exit = fadeOut(tween(300))) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OverlayButton("Speed", { host.setSpeed(nextSpeed(speed)); onPoke() }) {
                    Text(speedLabel(speed), style = MaterialTheme.typography.labelLarge, color = Color.White)
                }
                if (!full) OverlayButton(if (pinned) "Let the video fold when you scroll" else "Keep the video big when you scroll", { onPin(); onPoke() }) {
                    Icon(if (pinned) Icons.Rounded.PushPin else Icons.Outlined.PushPin, null, Modifier.size(22.dp), tint = if (pinned) MaterialTheme.colorScheme.primary else Color.White)
                }
                if (!full && canWatch) OverlayButton("Hide the video", { host.setVideo(false) }) {
                    Icon(Icons.Rounded.Headphones, null, Modifier.size(22.dp), tint = Color.White)
                }
            }
        }
        if (!full) app.obsi.core.ui.TimePeekAnchor(peek, onPicture = true) {
            Box {
                app.obsi.core.ui.JobsRing { OverlayButton("More", { onMenu(true) }) { Icon(Icons.Rounded.MoreVert, null, Modifier.size(22.dp), tint = Color.White) } }
                ReaderMenu(menuOpen, onMenu, menuItems)
            }
        }
    }
}

/** Play, skip and the seek bar. They fade out by themselves while the video plays. */
@Composable
private fun PictureCentre(ps: State<PlayerState>, host: PlayerHost, chapters: List<Chapter>, onJump: (Double) -> Unit, full: Boolean, onFull: () -> Unit, onPoke: () -> Unit, backTo: app.obsi.core.ui.BackTo? = null) {
    Box(Modifier.fillMaxSize()) {
        Row(Modifier.align(Alignment.Center), horizontalArrangement = Arrangement.spacedBy(28.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { host.skip(-10.0); onPoke() }) { Icon(Icons.Rounded.Replay10, "Back 10 seconds", Modifier.size(32.dp), tint = Color.White) }
            app.obsi.core.ui.CornerBadge(backTo.takeIf { !full }) {
                MorphingPlayButton(playing = ps.value.playing, onClick = { host.toggle(); onPoke() }, size = 56.dp)
            }
            IconButton(onClick = { host.skip(10.0); onPoke() }) { Icon(Icons.Rounded.Forward10, "Forward 10 seconds", Modifier.size(32.dp), tint = Color.White) }
        }
        Row(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(Transcripts.formatTime(ps.value.positionSec), style = MaterialTheme.typography.labelMedium, color = Color.White)
            SlimSeekBar(
                ps.value.positionSec, ps.value.durationSec,
                onSeek = { onJump(it); onPoke() }, modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                loading = ps.value.waiting, onLight = true, chapters = chapters, onTouch = onPoke,
                skips = host.skips.collectAsState().value,
            )
            Text(Transcripts.formatTime(ps.value.durationSec), style = MaterialTheme.typography.labelMedium, color = Color.White)
            IconButton(onClick = onFull, Modifier.size(36.dp)) {
                Icon(if (full) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen, if (full) "Leave full screen" else "Watch full screen", Modifier.size(22.dp), tint = Color.White)
            }
        }
    }
}

/**
 * The line being said, over the bottom of the picture in full screen. It moves up while the seek bar shows.
 * Only this small box redraws as the words change.
 */
@Composable
private fun BoxScope.FullCaption(caption: () -> String?, lifted: Boolean) {
    val text by remember(caption) { derivedStateOf { caption()?.trim().orEmpty() } }
    val lift by animateDpAsState(if (lifted) 48.dp else 20.dp, spring(1f, 500f), label = "captionLift")
    if (text.isBlank()) return
    Text(
        text,
        Modifier.align(Alignment.BottomCenter).padding(start = 48.dp, end = 48.dp, bottom = lift)
            .clip(RoundedCornerShape(8.dp)).background(Color(0x99000000)).padding(horizontal = 10.dp, vertical = 4.dp),
        color = Color.White, style = MaterialTheme.typography.titleMedium, maxLines = 3,
        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
    )
}

/** A round button on the picture. The dark disc keeps it readable on any frame. */
@Composable
private fun OverlayButton(description: String, onClick: () -> Unit, content: @Composable BoxScope.() -> Unit) {
    Box(
        Modifier.size(40.dp).clip(CircleShape).background(Color(0x66000000)).clickable(onClickLabel = description, onClick = onClick),
        contentAlignment = Alignment.Center, content = content,
    )
}

/** The reader's menu: rounded and in the page's own colours, so it looks like part of the bar it opens from. */
@Composable
private fun ReaderMenu(open: Boolean, onMenu: (Boolean) -> Unit, items: @Composable ColumnScope.() -> Unit) {
    DrawerMenu(
        expanded = open, onDismissRequest = { onMenu(false) },
        shape = RoundedCornerShape(24.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        content = items,
    )
}

/**
 * Listening, opened by a tap on the title: the seek bar, then one row. The times sit at the two ends of the
 * row, so they line up with the ends of the bar above. Skip and play are in the middle. Speed rides with
 * the time left. Video is in the ⋮ menu, not here.
 */
@Composable
private fun PlayerControls(ps: State<PlayerState>, host: PlayerHost, chapters: List<Chapter>, onJump: (Double) -> Unit, onPoke: () -> Unit, backTo: app.obsi.core.ui.BackTo? = null) {
    val scheme = MaterialTheme.colorScheme
    var showLeft by rememberSaveable { mutableStateOf(false) }
    SlimSeekBar(
        ps.value.positionSec, ps.value.durationSec, onSeek = { onJump(it); onPoke() },
        modifier = Modifier.padding(horizontal = 4.dp), loading = ps.value.waiting, chapters = chapters, onTouch = onPoke,
        skips = host.skips.collectAsState().value,
    )
    Box(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 4.dp)) {
        Text(
            Transcripts.formatTime(ps.value.positionSec), Modifier.align(Alignment.CenterStart),
            style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant,
        )
        Row(Modifier.align(Alignment.Center), horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { host.skip(-10.0); onPoke() }) { Icon(Icons.Rounded.Replay10, "Back 10 seconds") }
            app.obsi.core.ui.CornerBadge(backTo) {
                MorphingPlayButton(playing = ps.value.playing, onClick = { host.toggle(); onPoke() }, size = 48.dp)
            }
            IconButton(onClick = { host.skip(10.0); onPoke() }) { Icon(Icons.Rounded.Forward10, "Forward 10 seconds") }
        }
        Row(Modifier.align(Alignment.CenterEnd), verticalAlignment = Alignment.CenterVertically) {
            Text(
                speedLabel(ps.value.speed),
                Modifier.clip(CircleShape).clickable(onClickLabel = "Speed") { host.setSpeed(nextSpeed(ps.value.speed)); onPoke() }
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                style = MaterialTheme.typography.labelLarge, color = scheme.primary,
            )
            // Tap the time to see what is left.
            Text(
                if (showLeft) "-" + Transcripts.formatTime((ps.value.durationSec - ps.value.positionSec).coerceAtLeast(0.0)) else Transcripts.formatTime(ps.value.durationSec),
                Modifier.clickable(onClickLabel = "Switch between length and time left") { showLeft = !showLeft; onPoke() },
                style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SmallTime(ps: State<PlayerState>, modifier: Modifier) {
    Text(
        "${Transcripts.formatTime(ps.value.positionSec)} / ${Transcripts.formatTime(ps.value.durationSec)}", modifier,
        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** A thin line along the bottom edge of the player: how far along the video is, with a small gap at each chapter. */
@Composable
private fun SmallProgress(ps: State<PlayerState>, chapters: List<Chapter>, modifier: Modifier, thick: androidx.compose.ui.unit.Dp = 2.dp) {
    val s = ps.value
    val frac = if (s.durationSec > 0) (s.positionSec / s.durationSec).toFloat().coerceIn(0f, 1f) else 0f
    val track = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
    val fill = MaterialTheme.colorScheme.primary
    Canvas(modifier.fillMaxWidth().height(thick)) {
        drawChapterTrack(chapterCuts(chapters, s.durationSec), frac, thick.toPx(), 0f, track, fill)
    }
}

/** Where each chapter starts, as a share of the video. The first is always 0. */
private fun chapterCuts(chapters: List<Chapter>, durationSec: Double): List<Float> {
    if (durationSec <= 0) return listOf(0f)
    val cuts = chapters.map { (it.start / durationSec).toFloat() }.filter { it > 0.002f && it < 0.998f }.distinct().sorted()
    return listOf(0f) + cuts
}

/** One bar cut into chapters with a small gap between them. Played part is filled. */
private fun DrawScope.drawChapterTrack(cuts: List<Float>, frac: Float, thick: Float, centreY: Float, track: Color, fill: Color) {
    val w = size.width
    val y = if (centreY > 0f) centreY - thick / 2f else 0f
    val gap = if (cuts.size > 1) 2.dp.toPx() else 0f
    val round = androidx.compose.ui.geometry.CornerRadius(thick / 2f)
    cuts.forEachIndexed { i, a ->
        val b = cuts.getOrNull(i + 1) ?: 1f
        val x0 = a * w + if (i > 0) gap / 2f else 0f
        val x1 = b * w - if (i < cuts.lastIndex) gap / 2f else 0f
        if (x1 <= x0) return@forEachIndexed
        drawRoundRect(track, Offset(x0, y), Size(x1 - x0, thick), round)
        val end = (frac * w).coerceIn(x0, x1)
        if (end > x0) drawRoundRect(fill, Offset(x0, y), Size(end - x0, thick), round)
    }
}

/** The chapter that holds this time. Before the first chapter it is the first. */
private fun chapterAt(chapters: List<Chapter>, sec: Double): Chapter? =
    chapters.lastOrNull { it.start <= sec } ?: chapters.firstOrNull()

/**
 * One slim seek bar. It is cut into chapters with a small gap between them, like YouTube.
 * Tap or drag to move. While you drag, a small card above the bar names the chapter and the time.
 * Parts that Skip sponsors jumps over ([skips]) show as a short line in another colour, and the card names them.
 */
@Composable
fun SlimSeekBar(
    positionSec: Double,
    durationSec: Double,
    onSeek: (Double) -> Unit,
    modifier: Modifier = Modifier,
    loading: Boolean = false,
    onLight: Boolean = false,
    chapters: List<Chapter> = emptyList(),
    onTouch: () -> Unit = {},
    skips: List<SkipPart> = emptyList(),
) {
    var width by remember { mutableIntStateOf(1) }
    var dragging by remember { mutableStateOf<Float?>(null) }
    val frac = if (durationSec > 0) (positionSec / durationSec).toFloat().coerceIn(0f, 1f) else 0f
    val shown = dragging ?: frac
    val scheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    // The pulse runs only while it loads. A forever animation kept the screen at its fastest refresh rate.
    val pulse = if (loading) waitPulse() else null
    val thick by animateDpAsState(if (dragging != null) 6.dp else 3.dp, spring(1f, 600f), label = "thick")
    val cuts = remember(chapters, durationSec) { chapterCuts(chapters, durationSec) }
    val track = if (onLight) Color.White.copy(alpha = 0.3f) else scheme.outlineVariant.copy(alpha = 0.6f)
    val fill = scheme.primary
    // Not the played colour, so a skipped part reads as "not this" on top of the bar.
    val skipColour = Color(0xFFE0B341)
    // A small tick each time the finger crosses into another chapter.
    LaunchedEffect(dragging != null) {
        if (dragging == null) return@LaunchedEffect
        var last = -1
        androidx.compose.runtime.snapshotFlow { cuts.count { c -> c <= (dragging ?: 0f) } }.collect { n ->
            if (last != -1 && n != last) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            last = n
        }
    }
    Box(
        modifier.fillMaxWidth().height(32.dp)
            .onSizeChanged { width = it.width.coerceAtLeast(1) }
            .pointerInput(durationSec) { detectTapGestures { o -> onTouch(); if (durationSec > 0) onSeek(o.x / width * durationSec) } }
            .pointerInput(durationSec) {
                detectHorizontalDragGestures(
                    onDragStart = { o -> onTouch(); dragging = (o.x / width).coerceIn(0f, 1f) },
                    onDragEnd = { dragging?.let { if (durationSec > 0) onSeek(it * durationSec) }; dragging = null },
                    onDragCancel = { dragging = null },
                    onHorizontalDrag = { change, _ -> onTouch(); dragging = (change.position.x / width).coerceIn(0f, 1f) },
                )
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        Canvas(Modifier.fillMaxWidth().height(32.dp).graphicsLayer { alpha = pulse?.value ?: 1f }) {
            drawChapterTrack(cuts, shown, thick.toPx(), size.height / 2f, track, fill)
            if (durationSec > 0) skips.forEach { p ->
                val x0 = (p.start / durationSec).toFloat().coerceIn(0f, 1f) * size.width
                val x1 = (p.end / durationSec).toFloat().coerceIn(0f, 1f) * size.width
                val t = thick.toPx()
                if (x1 > x0) drawRect(skipColour, Offset(x0, size.height / 2f - t / 2f), Size(maxOf(x1 - x0, 2.dp.toPx()), t))
            }
            if (dragging != null) drawCircle(fill, 7.dp.toPx(), Offset(shown * size.width, size.height / 2f))
        }
        dragging?.let { d ->
            val sec = d * durationSec
            val chapter = chapterAt(chapters, sec)
            val skip = skips.firstOrNull { sec >= it.start && sec < it.end }
            Popup(popupPositionProvider = remember(d) { SeekCardPosition(d) }) {
                Surface(shape = RoundedCornerShape(14.dp), color = scheme.surfaceContainerHighest, tonalElevation = 6.dp, shadowElevation = 6.dp) {
                    Column(Modifier.widthIn(max = 240.dp).padding(horizontal = 14.dp, vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        if (chapter != null) Text(
                            chapter.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelLarge, color = scheme.onSurface,
                        )
                        if (skip != null) Text(SponsorSkip.label(skip.kind), style = MaterialTheme.typography.labelMedium, color = skipColour)
                        Text(Transcripts.formatTime(sec), style = MaterialTheme.typography.labelMedium, color = scheme.primary)
                    }
                }
            }
        }
    }
}

/** Puts the seek card above the finger, kept inside the bar's own width. */
private class SeekCardPosition(private val frac: Float) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        val x = anchorBounds.left + (frac * anchorBounds.width).toInt() - popupContentSize.width / 2
        val clamped = x.coerceIn(anchorBounds.left, (anchorBounds.right - popupContentSize.width).coerceAtLeast(anchorBounds.left))
        return IntOffset(clamped, (anchorBounds.top - popupContentSize.height - 12).coerceAtLeast(0))
    }
}

/** The fade of a seek bar that waits for the video. Called only while it waits, so it stops with it. */
@Composable
private fun waitPulse(): androidx.compose.runtime.State<Float> = rememberInfiniteTransition(label = "wait").animateFloat(
    0.35f, 1f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "waitAlpha",
)
