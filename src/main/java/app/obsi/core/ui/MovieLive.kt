package app.obsi.core.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.FormatQuote
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.obsi.core.ObsiHost
import app.obsi.core.data.Cue
import app.obsi.core.data.Highlight
import app.obsi.core.data.Highlights
import app.obsi.core.data.TranscriptDoc
import app.obsi.core.movie.Movie
import app.obsi.core.movie.MovieClock
import app.obsi.core.movie.MovieMarker
import app.obsi.core.movie.Movies
import app.obsi.core.movie.movieTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The movie's words as it plays, like a video's transcript: the line being said is lit and the page
 * follows it. Swipe over words to make them a quote, the same way as in a video. Mark quote is still
 * there for a line you only catch after it went by.
 */
@Composable
fun MovieLive(m: Movie, cues: List<Cue>, onList: () -> Unit, onMark: () -> Unit) {
    // Movies are watched in the dark: a light page turns dark here, so it does not light up the room.
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.4f
    ReaderTheme(if (dark) "" else "night") { MovieLivePage(m, cues, onList, onMark) }
}

@Composable
private fun MovieLivePage(m: Movie, cues: List<Cue>, onList: () -> Unit, onMark: () -> Unit) {
    val ctx = LocalContext.current
    val host = ctx.applicationContext as ObsiHost
    val s by host.settings.state.collectAsState()
    val st = Movies.store(ctx)
    val density = LocalDensity.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    BackHandler(onBack = onList)

    // The subtitles, moved by the movie's line-up, so every word's time is a movie time.
    val doc by produceState<TranscriptDoc?>(null, cues, m.shiftSec, s.lineLength, s.showTimestamps) {
        value = withContext(Dispatchers.Default) {
            TranscriptDoc.build(cues.map { it.copy(start = it.start + m.shiftSec) }, emptyList(), s.lineLength, s.showTimestamps)
        }
    }
    var tick by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(400); tick = System.currentTimeMillis() } }
    val pos = if (m.clockKnown) MovieClock.now(m, tick) else -1.0
    val activeWord = doc?.takeIf { pos >= 0 }?.wordAtTime(pos) ?: -1
    // The whole paragraph is lit, not one word: the clock is never exact, so the line is somewhere in there.
    val activePara = doc?.takeIf { activeWord >= 0 }?.paras?.indexOfFirst { activeWord <= it.lastWord } ?: -1
    // The button saves the line just said; when nothing was said just now, it makes a mark to finish later.
    val saves = m.mode != Movies.LISTEN && pos >= 0 && app.obsi.core.movie.QuoteFinder.lineAt(cues, pos, m.shiftSec) != null
    val colors = remember(doc, m.quotes) { doc?.let { Highlights.colorByWord(it.words, m.quotes) } }

    val scheme = MaterialTheme.colorScheme
    val style = ReaderStyle(
        textColor = scheme.onSurface.toArgb(),
        mutedColor = scheme.onSurfaceVariant.toArgb(),
        accent = scheme.primary.toArgb(),
        sizeSp = s.readerFontSize,
        lineMult = s.lineHeight,
        typeface = readerTypeface(ctx, s),
        highlightAlpha = if (scheme.background.luminance() < 0.5f) 0.30f else 0.55f,
        holdSelects = s.holdSelects,
        maxWidthPx = with(density) { (s.maxWidth * s.readerFontSize).dp.roundToPx() },
        highlighterOn = true,
    )
    var tview by remember { mutableStateOf<TranscriptView?>(null) }
    var away by remember { mutableStateOf(false) }
    LaunchedEffect(activeWord) { if (activeWord >= 0 && !away) tview?.follow(activeWord) }

    // Quotes are kept by time, not by word, so they stay right when the subtitles change.
    fun keep(change: (List<Highlight>) -> List<Highlight>) {
        st.edit(m.id) { x -> x.copy(quotes = change(x.quotes).map { if (it.w0 >= 0) it.copy(w0 = -1, w1 = -1) else it }) }
        scope.launch(Dispatchers.IO) { MovieMarker.writeNote(ctx, m.id) }
    }

    var lining by remember { mutableStateOf(false) }
    if (lining) LineUpSheet(m.id, cues, onDismiss = { lining = false })
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        SheetHeader(
            m.label,
            when {
                pos < 0 -> "Mark a line you know to line up the words"
                m.mode == Movies.PHONE -> "${m.playerName.ifBlank { "Playing" }} · ${movieTime(pos)}"
                else -> listOfNotNull(m.playerName.ifBlank { null }, if (m.clockSince > 0) movieTime(pos) else "Paused at " + movieTime(pos)).joinToString(" · ")
            },
            onBack = onList,
            trailing = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { lining = true }) { Icon(Icons.Rounded.Tune, "Line up the words") }
                    RowAction(if (m.quotes.isEmpty()) "Marks" else "Quotes ${m.quotes.size}", onList)
                }
            },
        )
        Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
            val d = doc
            if (d != null) AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { c -> TranscriptView(c).also { it.keepScreenOn = true; tview = it } },
                update = { tv ->
                    // On a TV, tap the line you hear and the clock moves there. Another app's player cannot be moved.
                    tv.onTapWord = { w ->
                        if (m.mode != Movies.PHONE) d.words.getOrNull(w)?.let { MovieMarker.setClock(ctx, m.id, it.start); away = false }
                        true
                    }
                    tv.onAway = { away = it }
                    tv.onPaint = { a, b, color ->
                        keep { Highlights.apply(it, d.words, d::plainText, a, b, color) }
                        host.settings.update { x -> x.copy(highlightColor = color) }
                    }
                    tv.onErase = { a, b -> keep { Highlights.erase(it, d.words, d::plainText, a, b) } }
                    tv.currentColor = s.highlightColor
                    tv.bind(d, style)
                    colors?.let { tv.applyHighlights(it) }
                    val p = d.paras.getOrNull(activePara)
                    if (p != null) tv.setActiveRange(p.firstWord, p.lastWord) else tv.setActiveRange(-1, -1)
                },
            )
            androidx.compose.animation.AnimatedVisibility(away && activeWord >= 0, Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp), enter = fadeIn(), exit = fadeOut()) {
                Surface(onClick = { tview?.resync(activeWord); away = false }, shape = RoundedCornerShape(24.dp), color = scheme.inverseSurface) {
                    Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.MyLocation, null, Modifier.size(18.dp), tint = scheme.inversePrimary)
                        Spacer(Modifier.width(8.dp))
                        Text("Back to now", color = scheme.inverseOnSurface, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = Space.gutter).padding(bottom = Space.m)) {
            Text(
                if (m.mode == Movies.PHONE) "Swipe over words to save them." else "Tap the line you hear to line up.",
                Modifier.fillMaxWidth().padding(vertical = Space.s), textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(Space.m)) {
                if (m.mode != Movies.PHONE) {
                    val running = m.clockSince > 0
                    Surface(
                        onClick = { if (running) MovieMarker.pause(ctx, m.id) else MovieMarker.resume(ctx, m.id) },
                        shape = androidx.compose.foundation.shape.CircleShape, color = scheme.surfaceContainerHighest, modifier = Modifier.size(52.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(if (running) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (running) "Pause the clock" else "Start the clock")
                        }
                    }
                }
                PillButton(if (saves) "Save line" else "Mark quote", onClick = onMark, modifier = Modifier.weight(1f))
            }
        }
    }
}
