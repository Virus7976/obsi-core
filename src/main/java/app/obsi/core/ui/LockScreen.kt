package app.obsi.core.ui
import app.obsi.core.R as CoreR

import app.obsi.core.*
import app.obsi.core.data.*
import app.obsi.core.obsidian.*
import app.obsi.core.ui.*
import app.obsi.core.update.*
import app.obsi.core.link.*
import app.obsi.core.share.*

import android.graphics.Typeface
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import kotlinx.coroutines.withTimeout
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.BorderColor
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.UnfoldLess
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import app.obsi.core.player.PlayerHost
import app.obsi.core.player.TrackSteps
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.res.ResourcesCompat
import app.obsi.core.data.Highlights
import app.obsi.core.data.TranscriptDoc
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.delay
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.input.pointer.PointerEventPass
import coil3.request.ImageRequest

/** What the lock screen plays now. */
data class LockPlaying(
    val itemId: String? = null,
    val title: String = "",
    val author: String = "",
    val playing: Boolean = false,
    val positionSec: Double = 0.0,
    val durationSec: Double = 0.0,
)

/** The video or lesson that plays, as the lock screen shows it. */
class LockItem(
    val title: String,
    val author: String,
    val chapters: List<Chapter> = emptyList(),
    val highlights: List<Highlight> = emptyList(),
)

/**
 * What the shared lock screen needs from an app. Each app with a player gives one of these.
 * Settings > Lock screen is shared too, so every app's lock screen looks the same.
 */
interface LockScreenHost {
    val settings: SettingsStore
    val locked: kotlinx.coroutines.flow.StateFlow<Boolean>
    fun setLocked(on: Boolean)
    /** What plays now. It changes many times a second while it plays. */
    val playing: kotlinx.coroutines.flow.Flow<LockPlaying>
    val playingNow: LockPlaying
    fun skip(deltaSec: Double)
    fun seekTo(sec: Double)
    fun toggle()
    /** Anything that changes when the library does, so the screen reads [item] again. */
    val library: kotlinx.coroutines.flow.StateFlow<*>
    fun item(id: String): LockItem?
    /** The transcript, or null when there is none. */
    fun cues(id: String): List<Cue>?
    fun editHighlights(id: String, change: (List<Highlight>) -> List<Highlight>)
    /** A picture for the background and the cover layout, or null for none. */
    fun art(id: String): String?
    /** Highlights the sentence that is spoken now. Gives back what to say in a short message. */
    fun quickHighlight(): String
    fun formatTime(sec: Double): String = Transcripts.formatTime(sec)
    /** Changes whenever the transcript of [id] changes, so a laid-out copy can be kept. Below 0 means never keep one. */
    fun transcriptStamp(id: String): Long = -1L
    /** The player behind this screen, for Previous and Next between songs in a queue. Null (the default): none. */
    val queuePlayer: PlayerHost? get() = null
}

private fun argb(c: Color, alpha: Float = c.alpha): Int =
    android.graphics.Color.argb((alpha * 255).toInt(), (c.red * 255).toInt(), (c.green * 255).toInt(), (c.blue * 255).toInt())

/**
 * The player shown over the keyguard. Every part follows Settings > Lock screen:
 * the layout (page, cover or minimal), the background, text size, clock, accent colour and the controls.
 * The default is pure black, so an OLED screen lights almost nothing, with the transcript as a page you can highlight.
 */
@Composable
fun LockScreen(
    host: LockScreenHost,
    onUnlock: () -> Unit,
    onClose: () -> Unit,
    /** Asks the player for a quicker clock while the page follows the spoken word. Gives back how to stop asking. */
    followClosely: () -> (() -> Unit) = { {} },
) {
    val s by host.settings.state.collectAsState()
    val locked by host.locked.collectAsState()
    val view = LocalView.current
    // Only what the locked screen shows. The position changes many times a second, and reading it here
    // would draw everything again that often, so it is left out.
    val now by remember {
        host.playing.map { Triple(it.itemId, it.title to it.author, it.playing) }.distinctUntilChanged()
    }.collectAsState(host.playingNow.let { Triple(it.itemId, it.title to it.author, it.playing) })
    // Nothing loaded: there is nothing to show.
    LaunchedEffect(now.first) { if (now.first == null) onClose() }
    // The last touch on the open screen. A flow, not a state: a touch must not draw the screen again.
    val touches = remember { MutableStateFlow(android.os.SystemClock.uptimeMillis()) }
    // "Keep the screen on" holds for two minutes after the last touch, then the phone may time out as usual.
    // A pocket cannot keep it on: touches on the locked screen do not count.
    LaunchedEffect(s.lockKeepOn) {
        if (!s.lockKeepOn) { view.keepScreenOn = false; return@LaunchedEffect }
        touches.collectLatest {
            view.keepScreenOn = true
            delay(KEEP_ON_MS)
            view.keepScreenOn = false
        }
    }
    DisposableEffect(Unit) { onDispose { view.keepScreenOn = false } }
    Box(
        Modifier.fillMaxSize().pointerInput(locked) {
            // It only watches; the touch still does its job.
            awaitPointerEventScope {
                while (true) {
                    awaitPointerEvent(PointerEventPass.Initial)
                    // A finger that moves sends many events a second; one every half second is enough here.
                    val t = android.os.SystemClock.uptimeMillis()
                    if (!locked && t - touches.value >= 500) touches.value = t
                }
            }
        },
    ) {
        if (locked) LockedScreen(now.second.first, now.second.second, now.third) {
            touches.value = android.os.SystemClock.uptimeMillis()
            host.setLocked(false)
        }
        else OpenLockScreen(host, onUnlock, touches, followClosely)
    }
}

/** "Keep the screen on" lasts this long after the last touch. */
private const val KEEP_ON_MS = 2L * 60 * 1000

/** The open screen locks itself this long after the last touch. */
private const val AUTO_LOCK_MS = 10_000L

/**
 * The full lock screen: the page you can highlight, and the controls. It locks itself again ten seconds
 * after the last touch, so a phone put back in a pocket is safe without you doing anything.
 */
@Composable
private fun OpenLockScreen(host: LockScreenHost, onUnlock: () -> Unit, touches: StateFlow<Long>, followClosely: () -> (() -> Unit)) {
    val s by host.settings.state.collectAsState()
    // Everything but the position, which changes many times a second. Only the seek bar and the time read it,
    // each on its own, so the rest of the screen is not drawn again on every tick.
    val ps by remember { host.playing.map { it.copy(positionSec = 0.0) }.distinctUntilChanged() }
        .collectAsState(host.playingNow.copy(positionSec = 0.0))
    val lib by host.library.collectAsState()
    val ctx = LocalContext.current
    // Every touch, anywhere, starts the ten seconds again.
    LaunchedEffect(touches) { touches.collectLatest { delay(AUTO_LOCK_MS); host.setLocked(true) } }
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val accent = if (s.lockAccent == "white") Color.White else MaterialTheme.colorScheme.primary
    val id = ps.itemId
    val video = remember(lib, id) { id?.let { host.item(it) } }
    // A song in a queue: Previous and Next take the 10 second skips' places, the same as on the media card.
    val qp = host.queuePlayer
    val noSteps = remember { kotlinx.coroutines.flow.MutableStateFlow(PlayerHost.Steps()) }
    val steps by (qp?.steps ?: noSteps).collectAsState()
    val song = remember(id, qp) { id != null && qp != null && runCatching { qp.soundOnly?.invoke(id) == true }.getOrDefault(false) }
    val tracks = qp != null && TrackSteps.cardButtons(steps.queue, steps.previous, steps.next, song)
    // The layout can be flipped from the lock screen itself without changing the setting.
    var layout by remember(s.lockStyle) { mutableStateOf(s.lockStyle) }
    val showText = layout != "minimal"

    val doc by produceState<TranscriptDoc?>(null, id, showText, s.lineLength, s.showTimestamps, s.showSpeakers, video?.chapters) {
        value = if (!showText) null else withContext(Dispatchers.Default) {
            id?.let { host.cues(it) }?.let { cues ->
                TranscriptDoc.build(cues, video?.chapters.orEmpty(), s.lineLength, s.showTimestamps, speakers = s.showSpeakers)
            }
        }
    }
    val colors = remember(doc, video?.highlights) { doc?.let { d -> Highlights.colorByWord(d.words, video?.highlights.orEmpty()) } }
    // The spoken word, as a flow that changes only when the word does. It moves the mark on the page
    // without drawing the screen again.
    val words: Flow<Int> = remember(doc) {
        val d = doc
        if (d == null) flowOf(-1) else host.playing.map { d.wordAtTime(it.positionSec) }.distinctUntilChanged()
    }
    // A page that follows the voice asks the player for its quicker clock, only while it is on show.
    val following = doc != null && showText
    DisposableEffect(following) {
        val stop = if (following) followClosely() else null
        onDispose { stop?.invoke() }
    }

    val onBlack = s.lockBackground != "accent"
    val textColor = if (onBlack) Color(0xFFE6E6E6) else MaterialTheme.colorScheme.onPrimaryContainer
    val muted = textColor.copy(alpha = 0.6f)
    val typeface = remember(s.readerFont) { if (s.readerFont == "system") Typeface.DEFAULT else ResourcesCompat.getFont(ctx, CoreR.font.newsreader) }
    val maxWidthPx = with(density) { (s.maxWidth * s.lockTextSize).dp.roundToPx() }
    val style = remember(textColor, muted, accent, s.lockTextSize, s.lineHeight, typeface, s.holdSelects, maxWidthPx) {
        ReaderStyle(
            textColor = argb(textColor),
            mutedColor = argb(muted),
            accent = argb(accent),
            sizeSp = s.lockTextSize,
            lineMult = s.lineHeight,
            typeface = typeface,
            highlightAlpha = 0.42f,
            holdSelects = s.holdSelects,
            maxWidthPx = maxWidthPx,
            highlighterOn = true,
        )
    }

    var controls by remember { mutableStateOf(!s.lockHideControls) }
    var tview by remember { mutableStateOf<TranscriptView?>(null) }
    var away by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        // background
        when (s.lockBackground) {
            "art" -> {
                // A tiny copy of the picture, stretched: it looks blurred, and it costs nothing to draw again,
                // unlike a live blur over the whole screen.
                val art = id?.let { host.art(it) }
                val req = remember(art) { art?.let { ImageRequest.Builder(ctx).data(it).size(24).memoryCacheKey("$it#lock-blur").build() } }
                AsyncImage(req, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alpha = 0.55f, filterQuality = FilterQuality.High)
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0x66000000), Color(0xDD000000)))))
            }
            "accent" -> Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(MaterialTheme.colorScheme.primaryContainer, Color.Black))))
        }

        Column(Modifier.fillMaxSize().systemBarsPadding()) {
            // header
            if (layout == "minimal") {
                // Centred clock and date, with a button for the words in the corner.
                Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
                    if (s.lockClock) {
                        Column(Modifier.align(Alignment.TopCenter), horizontalAlignment = Alignment.CenterHorizontally) {
                            AndroidView(
                                factory = { c ->
                                    android.widget.TextClock(c).apply {
                                        format12Hour = "h:mm"; format24Hour = "H:mm"; textSize = 64f
                                        setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL))
                                    }
                                },
                                update = { it.setTextColor(argb(textColor)) },
                            )
                            AndroidView(
                                factory = { c -> android.widget.TextClock(c).apply { format12Hour = "MMM d, EEE"; format24Hour = "MMM d, EEE"; textSize = 15f } },
                                update = { it.setTextColor(argb(muted)) },
                            )
                        }
                    }
                    IconButton(onClick = { layout = "page" }, Modifier.align(Alignment.TopEnd)) { Icon(Icons.Rounded.Subtitles, "Show the words", tint = muted) }
                }
            } else if (s.lockClock || s.lockTitle) {
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (s.lockClock) {
                        val big = s.lockClockSize == "large"
                        Column {
                            AndroidView(
                                factory = { c ->
                                    android.widget.TextClock(c).apply {
                                        format12Hour = "h:mm"; format24Hour = "H:mm"
                                        setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL))
                                    }
                                },
                                update = { it.textSize = if (big) 64f else 26f; it.setTextColor(argb(textColor)) },
                            )
                            if (big) AndroidView(
                                factory = { c -> android.widget.TextClock(c).apply { format12Hour = "EEEE, MMM d"; format24Hour = "EEEE, MMM d"; textSize = 15f } },
                                update = { it.setTextColor(argb(muted)) },
                            )
                        }
                        Spacer(Modifier.width(14.dp))
                    }
                    if (s.lockTitle) {
                        Text(
                            video?.title ?: ps.title,
                            Modifier.weight(1f), color = muted, style = MaterialTheme.typography.labelLarge,
                            maxLines = if (s.lockClockSize == "large") 3 else 1, overflow = TextOverflow.Ellipsis,
                        )
                    } else Spacer(Modifier.weight(1f))
                    IconButton(onClick = { layout = "minimal" }) { Icon(Icons.Rounded.UnfoldLess, "Hide the words", tint = muted) }
                }
            }

            // cover layout: the artwork on top of the page
            if (layout == "cover") {
                AsyncImage(
                    id?.let { host.art(it) }, null,
                    Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp).height(150.dp).clip(RoundedCornerShape(22.dp)),
                    contentScale = ContentScale.Crop,
                )
            }

            if (layout == "minimal") {
                // Like a music app's lock screen: the title in the middle, with skip buttons on both sides.
                Column(Modifier.weight(1f).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Bottom) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (tracks) IconButton(onClick = { qp?.skipToPrevious() }) { Icon(Icons.Rounded.SkipPrevious, "Previous", Modifier.size(30.dp), tint = muted) }
                        else IconButton(onClick = { host.skip(-10.0) }) { Icon(Icons.Rounded.Replay10, "Back 10 seconds", Modifier.size(30.dp), tint = muted) }
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(video?.title ?: ps.title, color = textColor, fontSize = 22.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(6.dp))
                            Text(video?.author ?: ps.author, color = muted, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center)
                        }
                        if (tracks) IconButton(onClick = { qp?.skipToNext() }, enabled = steps.next) { Icon(Icons.Rounded.SkipNext, "Next", Modifier.size(30.dp), tint = if (steps.next) muted else muted.copy(alpha = 0.38f)) }
                        else IconButton(onClick = { host.skip(10.0) }) { Icon(Icons.Rounded.Forward10, "Forward 10 seconds", Modifier.size(30.dp), tint = muted) }
                    }
                    Spacer(Modifier.height(12.dp))
                }
            } else {
                // The page. This is the same text view as the reader, so you can select and highlight here.
                Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
                    val d = doc
                    if (d != null) {
                        // Nothing happens here on a tick: the text is laid out when the transcript, the looks or the
                        // highlights change, and the spoken word moves only when it changes.
                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { c -> TranscriptView(c).also { tview = it } },
                            update = {},
                        )
                        DisposableEffect(Unit) { onDispose { tview = null } }
                        val tv = tview
                        val follow = s.lockFollow
                        val paintColor = s.highlightColor
                        LaunchedEffect(tv, d, id, follow, paintColor) {
                            if (tv == null) return@LaunchedEffect
                            // A stray tap must not jump the audio on a locked phone.
                            tv.onTapWord = { true }
                            tv.onAway = { away = it && follow }
                            tv.onPaint = { a, b, color ->
                                if (id != null) {
                                    host.editHighlights(id) { Highlights.apply(it, d.words, d::plainText, a, b, color) }
                                    host.settings.update { st -> st.copy(highlightColor = color) }
                                }
                            }
                            tv.onErase = { a, b ->
                                if (id != null) {
                                    host.editHighlights(id) { Highlights.erase(it, d.words, d::plainText, a, b) }
                                }
                            }
                            tv.currentColor = paintColor
                        }
                        LaunchedEffect(tv, d, style, colors) {
                            if (tv == null) return@LaunchedEffect
                            tv.bind(d, style)
                            colors?.let { tv.applyHighlights(it) }
                        }
                        LaunchedEffect(tv, d, style, words, follow) {
                            if (tv == null) return@LaunchedEffect
                            words.collect { w ->
                                tv.setActive(w)
                                if (follow && w >= 0) tv.follow(w)
                            }
                        }
                    } else if (id != null && host.cues(id) == null) {
                        Text("No transcript for this video.", Modifier.align(Alignment.Center), color = muted)
                    }

                    // Shown only after you scrolled away from the spoken word.
                    androidx.compose.animation.AnimatedVisibility(
                        visible = away,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp),
                        enter = fadeIn(), exit = fadeOut(),
                    ) {
                        Surface(onClick = { tview?.resync(doc?.wordAtTime(host.playingNow.positionSec) ?: -1); away = false }, shape = RoundedCornerShape(24.dp), color = Color(0xFF1B1B1B)) {
                            Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Rounded.MyLocation, null, Modifier.size(18.dp), tint = accent)
                                Spacer(Modifier.width(8.dp))
                                Text("Sync", color = Color(0xFFE6E6E6), style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                }
            }

            // The handle: drag it down to hide the controls and read, drag it up to bring them back.
            var acc by remember { mutableFloatStateOf(0f) }
            Box(
                Modifier.fillMaxWidth().height(28.dp)
                    .pointerInput(Unit) {
                        detectVerticalDragGestures(
                            onDragStart = { acc = 0f },
                            onDragEnd = { if (acc > 24f) controls = false else if (acc < -24f) controls = true },
                            onVerticalDrag = { _, dy -> acc += dy },
                        )
                    }
                    .clickable { controls = !controls },
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.width(44.dp).height(4.dp).background(muted.copy(alpha = 0.5f), RoundedCornerShape(2.dp)))
            }

            AnimatedVisibility(visible = controls, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 10.dp)) {
                    if (s.lockSeekBar) LockSeekBar(host, ps.durationSec, accent, textColor, muted)
                    Row(
                        Modifier.fillMaxWidth().padding(top = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        IconButton(onClick = onUnlock, Modifier.size(48.dp)) { Icon(Icons.Rounded.LockOpen, "Unlock the phone", tint = muted) }
                        IconButton(onClick = {
                            haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                            host.setLocked(true)
                        }, Modifier.size(48.dp)) { Icon(Icons.Rounded.Lock, "Lock the controls", tint = muted) }
                        if (tracks) IconButton(onClick = { qp?.skipToPrevious() }, Modifier.size(48.dp)) { Icon(Icons.Rounded.SkipPrevious, "Previous", Modifier.size(32.dp), tint = textColor) }
                        else IconButton(onClick = { host.skip(-10.0) }, Modifier.size(48.dp)) { Icon(Icons.Rounded.Replay10, "Back 10 seconds", Modifier.size(32.dp), tint = textColor) }
                        MorphingPlayButton(playing = ps.playing, onClick = { host.toggle() }, size = 64.dp, container = accent, content = if (s.lockAccent == "white") Color.Black else MaterialTheme.colorScheme.onPrimary)
                        if (tracks) IconButton(onClick = { qp?.skipToNext() }, Modifier.size(48.dp), enabled = steps.next) { Icon(Icons.Rounded.SkipNext, "Next", Modifier.size(32.dp), tint = if (steps.next) textColor else textColor.copy(alpha = 0.38f)) }
                        else IconButton(onClick = { host.skip(10.0) }, Modifier.size(48.dp)) { Icon(Icons.Rounded.Forward10, "Forward 10 seconds", Modifier.size(32.dp), tint = textColor) }
                        if (s.lockHighlight) {
                            IconButton(onClick = {
                                haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                                Toast.makeText(ctx, host.quickHighlight(), Toast.LENGTH_SHORT).show()
                            }) { Icon(Icons.Rounded.BorderColor, "Highlight this sentence", tint = accent) }
                        } else Spacer(Modifier.size(48.dp))
                    }
                }
            }
        }
    }
}

/**
 * The seek bar and the time. The only part of the open lock screen that reads the position, so a tick
 * draws only this, not the page or the buttons.
 */
@Composable
private fun LockSeekBar(host: LockScreenHost, durationSec: Double, accent: Color, textColor: Color, muted: Color) {
    val pos by remember { host.playing.map { it.positionSec } }.collectAsState(host.playingNow.positionSec)
    var drag by remember { mutableFloatStateOf(-1f) }
    val dur = durationSec.toFloat().coerceAtLeast(1f)
    Slider(
        value = if (drag >= 0f) drag else pos.toFloat().coerceIn(0f, dur),
        onValueChange = { drag = it },
        onValueChangeFinished = { if (drag >= 0f) host.seekTo(drag.toDouble()); drag = -1f },
        valueRange = 0f..dur,
        colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent, inactiveTrackColor = textColor.copy(alpha = 0.18f)),
    )
    Row(Modifier.fillMaxWidth()) {
        // Whole seconds only, so the label is drawn again once a second, not on every tick.
        val shown by remember { derivedStateOf { kotlin.math.floor(if (drag >= 0f) drag.toDouble() else pos) } }
        Text(host.formatTime(shown), color = muted, style = MaterialTheme.typography.labelSmall)
        Spacer(Modifier.weight(1f))
        Text(host.formatTime(durationSec), color = muted, style = MaterialTheme.typography.labelSmall)
    }
}

/**
 * The locked screen. It is all that is drawn while locked: a clock, what is playing, and the way out. There
 * is no page, no picture and nothing that changes every moment, so it costs almost nothing to show. Every
 * touch is swallowed, so a phone in a pocket cannot skip, pause or highlight. A short hold on the pill gets
 * out: a pocket makes quick taps, but it rarely holds still on one spot.
 */
@Composable
private fun LockedScreen(title: String, author: String, playing: Boolean, onUnlock: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    val text = Color(0xFFE6E6E6)
    val muted = text.copy(alpha = 0.55f)
    var pill by remember { mutableStateOf(androidx.compose.ui.geometry.Rect.Zero) }
    var origin by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .onGloballyPositioned { origin = it.positionInRoot() }
            .pointerInput(Unit) {
                // One handler does it all, so no other layer can steal the touch.
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    var drain = true
                    if (pill.contains(down.position + origin)) {
                        val timedOut = try {
                            withTimeout(400) { waitForUpOrCancellation() }
                            false
                        } catch (_: PointerEventTimeoutCancellationException) { true }
                        if (timedOut) {
                            haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                            onUnlock()
                        } else drain = false
                    }
                    while (drain) {
                        val e = awaitPointerEvent()
                        e.changes.forEach { it.consume() }
                        if (e.changes.none { it.pressed }) break
                    }
                }
            }
            .systemBarsPadding(),
    ) {
        // The clock changes once a minute, by itself, with no work from the app.
        Column(Modifier.align(Alignment.TopCenter).padding(top = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            AndroidView(factory = { c ->
                android.widget.TextClock(c).apply {
                    format12Hour = "h:mm"; format24Hour = "H:mm"; textSize = 72f
                    typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
                    setTextColor(argb(text))
                }
            })
            AndroidView(factory = { c ->
                android.widget.TextClock(c).apply {
                    format12Hour = "EEEE, MMM d"; format24Hour = "EEEE, MMM d"; textSize = 16f
                    setTextColor(argb(muted))
                }
            })
        }
        Column(
            Modifier.align(Alignment.Center).fillMaxWidth().padding(horizontal = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(title, color = text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(6.dp))
            Text(
                if (playing) author else "Paused  ·  $author", color = muted,
                style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Surface(
            shape = RoundedCornerShape(28.dp), color = Color(0xFF1B1B1B),
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 48.dp).onGloballyPositioned { pill = it.boundsInRoot() },
        ) {
            Row(Modifier.padding(horizontal = 24.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Lock, null, Modifier.size(18.dp), tint = muted)
                Spacer(Modifier.width(10.dp))
                Text("Hold to unlock", color = text, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}
