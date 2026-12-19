@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.obsi.core.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.FormatQuote
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.obsi.core.ObsiHost
import app.obsi.core.data.Cue
import app.obsi.core.data.Highlight
import app.obsi.core.data.Highlights
import app.obsi.core.data.TranscriptDoc
import app.obsi.core.movie.LiveFollow
import app.obsi.core.movie.LiveWords
import app.obsi.core.movie.MediaNow
import app.obsi.core.movie.Movie
import app.obsi.core.movie.MovieClock
import app.obsi.core.movie.MovieLineUp
import app.obsi.core.movie.MovieMarker
import app.obsi.core.movie.Movies
import app.obsi.core.movie.QuoteFinder
import app.obsi.core.movie.movieTime
import app.obsi.core.obsidian.Sender
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The movie's words as it plays, like a video's transcript: the line being said is lit and the page
 * follows it. Scroll away and the page stays put, with Back to now to return; leave it near the line
 * being said and it follows again by itself. Swipe over words to save them; tap a line to save it or to
 * line the words up with it; tap a saved quote for its note and tags.
 */
@Composable
fun MovieLive(m: Movie, cues: List<Cue>, onList: () -> Unit) {
    // Movies are watched in the dark: a light page turns dark here, so it does not light up the room.
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.4f
    ReaderTheme(if (dark) "" else "night") { MovieLivePage(m, cues, onList) }
}

@Composable
private fun MovieLivePage(m: Movie, cues: List<Cue>, onList: () -> Unit) {
    val ctx = LocalContext.current
    val host = ctx.applicationContext as ObsiHost
    val s by host.settings.state.collectAsState()
    val st = Movies.store(ctx)
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val snack = remember { SnackbarHostState() }
    fun say(t: String) { scope.launch { snack.currentSnackbarData?.dismiss(); snack.showSnackbar(t) } }
    val phone = m.mode == Movies.PHONE

    // What is open on top of the words. Kept through a turn of the phone.
    var lining by rememberSaveable { mutableStateOf(false) }
    var reading by rememberSaveable { mutableStateOf(false) }
    var tappedLine by rememberSaveable(m.id) { mutableIntStateOf(-1) }
    var editingId by rememberSaveable(m.id) { mutableStateOf<String?>(null) }
    var justMade by remember(m.id) { mutableStateOf<String?>(null) }
    var away by rememberSaveable(m.id) { mutableStateOf(false) }
    BackHandler(enabled = editingId != null) { editingId = null }
    BackHandler(enabled = editingId == null, onBack = onList)

    // The subtitles, moved by the movie's line-up, so every word's time is a movie time. Songs are set apart.
    val doc by produceState<TranscriptDoc?>(null, cues, m.shiftSec, s.lineLength, s.showTimestamps) {
        value = withContext(Dispatchers.Default) {
            TranscriptDoc.build(cues.map { it.copy(start = it.start + m.shiftSec) }, emptyList(), s.lineLength, s.showTimestamps, musicApart = true)
        }
    }
    var tick by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(400); tick = System.currentTimeMillis() } }
    val pos = if (m.clockKnown) MovieClock.now(m, tick) else -1.0
    val running = m.clockSince > 0
    val activeWord = doc?.takeIf { pos >= 0 }?.wordAtTime(pos) ?: -1
    // The whole paragraph is lit, not one word: the clock is never exact, so the line is somewhere in there.
    val activePara = doc?.takeIf { activeWord >= 0 }?.paras?.indexOfFirst { activeWord <= it.lastWord } ?: -1
    val nowWord = doc?.paras?.getOrNull(activePara)?.firstWord ?: activeWord
    // The button saves the line just said; when nothing was said just now, it makes a mark to finish later.
    val saves = m.mode != Movies.LISTEN && pos >= 0 && QuoteFinder.lineAt(cues, pos, m.shiftSec) != null
    val colors = remember(doc, m.quotes) { doc?.let { Highlights.colorByWord(it.words, m.quotes) } }
    val noted = remember(doc, m.quotes) { doc?.let { Highlights.notedRuns(it.words, m.quotes) } }

    // Is anything stopping it from following the movie? Read again on coming back from the phone's settings.
    val resumed = rememberResumeTick()
    val access = remember(resumed) { MediaNow.accessGranted(ctx) }
    var playerAlive by remember(m.player) { mutableStateOf(true) }
    LaunchedEffect(m.player, access, phone) {
        while (phone && access && m.player.isNotBlank()) {
            playerAlive = withContext(Dispatchers.IO) { MediaNow.alive(ctx, m.player) }
            delay(3000)
        }
    }
    val problem = LiveWords.problem(phone, access, m.player.isNotBlank(), playerAlive, m.clockKnown)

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
        paragraphMult = s.paragraphSpacing,
        letterEm = s.letterSpacing,
        justify = s.justify,
        hyphenate = s.hyphenate,
    )
    var tview by remember { mutableStateOf<TranscriptView?>(null) }
    val textTools = rememberTextTools()

    // Follow the line being said. Scrolling by hand pauses this (the view tells us through onAway).
    LaunchedEffect(activeWord, tview) { if (activeWord >= 0 && !away) tview?.follow(activeWord) }
    // Opening the page lands on now, not on the first line of the film.
    var landed by remember(m.id) { mutableStateOf(false) }
    LaunchedEffect(tview, doc != null, nowWord >= 0) {
        if (!landed && nowWord >= 0 && doc != null) { tview?.jumpToWord(nowWord); landed = true }
    }
    // Keep the screen on while the movie plays and the page follows it. Paused, the phone may sleep.
    DisposableEffect(tview, running, s.keepScreenOn) {
        tview?.keepScreenOn = s.keepScreenOn && (running || phone)
        onDispose { tview?.keepScreenOn = false }
    }
    // While following is paused: is the line now out of sight (offer Back to now), or back in easy view with
    // the page left alone (follow again by itself)?
    var nowOutOfSight by remember { mutableStateOf(false) }
    val busy = editingId != null
    LaunchedEffect(away, nowWord, busy) {
        while (away) {
            val tv = tview ?: break
            nowOutOfSight = nowWord >= 0 && !tv.isVisible(nowWord)
            if (LiveFollow.resumes(away, nowWord >= 0 && tv.isComfortable(nowWord), tv.sinceTouchMs, busy || tv.busy)) {
                tv.followAgain()
                away = false
            }
            delay(400)
        }
    }
    // Done with a quote's note and the line now is still in view: follow along again.
    LaunchedEffect(editingId) {
        if (editingId != null) tview?.pauseFollow()
        else tview?.let { tv -> if (nowWord >= 0 && tv.paused && tv.isComfortable(nowWord)) { tv.resync(nowWord); away = false } }
    }

    // Quotes are kept by time, not by word, so they stay right when the subtitles change.
    fun keep(change: (List<Highlight>) -> List<Highlight>) {
        st.edit(m.id) { x -> x.copy(quotes = change(x.quotes).map { if (it.w0 >= 0) it.copy(w0 = -1, w1 = -1) else it }) }
        scope.launch(Dispatchers.IO) { MovieMarker.writeNote(ctx, m.id) }
    }
    fun editQuote(id: String, change: (Highlight) -> Highlight) = keep { list -> list.map { if (it.id == id) change(it) else it } }
    fun mark() { MovieMarker.mark(ctx)?.let(::say) }
    fun lineText(i: Int) = LiveWords.cleanLine(QuoteFinder.lineText(cues, i))

    val share = rememberQuoteShare()
    if (lining) LineUpSheet(m.id, cues, onDismiss = { lining = false })
    if (reading) ReadingSheet(onDismiss = { reading = false }, behavior = false)
    TextToolsSheets(textTools, source = m.label, sourceId = m.id, lang = m.lang, onOpenUrl = { openInBrowser(ctx, it) })
    cues.getOrNull(tappedLine)?.let { cue ->
        val i = tappedLine
        val at = cue.start + m.shiftSec
        LineSheet(
            text = lineText(i),
            at = at,
            saved = m.quotes.any { kotlin.math.abs(it.startSec - at) < 0.01 },
            // Another app's player can only be lined up while its place is known.
            canLineUp = !phone || pos >= 0,
            onDismiss = { tappedLine = -1 },
            onSave = { tappedLine = -1; MovieMarker.saveCue(ctx, m, i)?.let(::say) },
            onLineUp = {
                tappedLine = -1
                val now = MovieMarker.posNow(ctx, m)
                st.edit(m.id) { MovieLineUp.seen(it, cue.start, now) }
                MovieMarker.show(ctx)
                away = false
                say("Lined up with this line.")
            },
            onCopy = { tappedLine = -1; Sender.copy(ctx, lineText(i)); say("Copied.") },
            onShare = {
                tappedLine = -1
                share.card(QuoteShares.ofLine(m, lineText(i), at))
            },
        )
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            LiveTopBar(
                title = m.label,
                subtitle = listOfNotNull(
                    if (pos >= 0 && phone) m.playerName.ifBlank { null } else null,
                    when {
                        pos < 0 -> null
                        running -> movieTime(pos)
                        else -> "Paused at " + movieTime(pos)
                    },
                    when (m.quotes.size) { 0 -> null; 1 -> "1 quote"; else -> "${m.quotes.size} quotes" },
                ).joinToString(" · ").ifBlank { null },
                onBack = onList,
                onLineUp = { lining = true },
                onReading = { reading = true },
            )
            AnimatedVisibility(
                visible = problem != LiveWords.Problem.NONE,
                enter = expandVertically(spring(1f, 500f), expandFrom = Alignment.Top) + fadeIn(),
                exit = shrinkVertically(spring(1f, 500f), shrinkTowards = Alignment.Top) + fadeOut(),
            ) {
                FollowProblemRow(problem, m, onLineUp = { lining = true })
            }
            Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
                val d = doc
                if (d == null) {
                    CircularProgressIndicator(Modifier.align(Alignment.Center).size(28.dp).semantics { contentDescription = "Loading the words" }, strokeWidth = 2.5.dp)
                } else AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { c -> TranscriptView(c).also { tview = it } },
                    update = { tv ->
                        tv.onAway = { away = it }
                        // A tap on a saved quote opens its note. A tap on any other line offers to save it, or to line the words up with it.
                        tv.onTapWord = { w ->
                            val word = d.words.getOrNull(w)
                            if (word == null) false else {
                                val q = LiveWords.quoteAt(m.quotes, word.start)
                                when {
                                    q != null -> editingId = q.id
                                    editingId != null -> editingId = null
                                    else -> LiveWords.cueAt(cues, word.start, m.shiftSec)?.let { tappedLine = it }
                                }
                                true
                            }
                        }
                        tv.onPaint = { a, b, color ->
                            val next = Highlights.apply(m.quotes, d.words, d::plainText, a, b, color, s.highlightStyle)
                            keep { next }
                            host.settings.update { x -> x.copy(highlightColor = color) }
                            // Open the note bar on the quote just made, like in a video.
                            val first = d.words.getOrNull(minOf(a, b))
                            val made = first?.let { f -> next.firstOrNull { kotlin.math.abs(it.startSec - f.start) < 0.01 } }
                            editingId = made?.id
                            justMade = made?.id
                        }
                        tv.onErase = { a, b -> keep { Highlights.erase(it, d.words, d::plainText, a, b) } }
                        tv.onNote = { a, b -> tv.onPaint(a, b, s.highlightColor) }
                        tv.onShareText = { t -> share.menu(QuoteShares.ofLine(m, t)) }
                        textTools.attach(tv)
                        tv.currentColor = s.highlightColor
                        tv.bind(d, style)
                        colors?.let { tv.applyHighlights(it) }
                        noted?.let { tv.applyNotes(it) }
                        val p = d.paras.getOrNull(activePara)
                        if (p != null) tv.setActiveRange(p.firstWord, p.lastWord) else tv.setActiveRange(-1, -1)
                    },
                )
                androidx.compose.animation.AnimatedVisibility(
                    visible = LiveFollow.offerBackToNow(away, nowWord >= 0, !nowOutOfSight, busy),
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = Space.m),
                    enter = fadeIn() + scaleIn(initialScale = 0.85f, transformOrigin = TransformOrigin(0.5f, 1f)),
                    exit = fadeOut() + scaleOut(targetScale = 0.85f, transformOrigin = TransformOrigin(0.5f, 1f)),
                ) {
                    NowPill { tview?.resync(nowWord); away = false }
                }
            }
            // A quote's note, tags and colour, the same bar as in a video. Otherwise the controls.
            val editing = m.quotes.firstOrNull { it.id == editingId }
            AnimatedVisibility(
                visible = editing != null,
                enter = expandVertically(spring(1f, 500f)) + fadeIn(),
                exit = shrinkVertically(spring(1f, 500f)) + fadeOut(),
            ) {
                var last by remember { mutableStateOf(editing) }
                if (editing != null) last = editing
                last?.let { h ->
                    val recent by host.recentTags.collectAsState()
                    HighlightNoteBar(
                        itemId = m.id,
                        h = h,
                        share = QuoteShares.ofMovie(m, h),
                        focusNow = s.noteAfterHighlight && h.id == justMade && h.note.isBlank(),
                        onNote = { text -> editQuote(h.id) { it.copy(note = text) } },
                        tags = h.tags,
                        onTags = { t -> editQuote(h.id) { it.copy(tags = t) } },
                        vault = s.linkedVault(s.vault) ?: s.vaultFolders.keys.firstOrNull(),
                        suggestTags = (recent + m.quotes.flatMap { it.tags }).distinct(),
                        onTyping = {},
                        onColor = { c -> editQuote(h.id) { it.copy(color = c) }; host.settings.update { it.copy(highlightColor = c) } },
                        onStyle = { v -> editQuote(h.id) { it.copy(style = v) }; host.settings.update { it.copy(highlightStyle = v) } },
                        onDelete = {
                            editingId = null
                            keep { list -> list.filterNot { it.id == h.id } }
                            scope.launch {
                                snack.currentSnackbarData?.dismiss()
                                val r = snack.showSnackbar("Quote deleted", actionLabel = "Undo", duration = SnackbarDuration.Short)
                                if (r == SnackbarResult.ActionPerformed) keep { list -> list + h }
                            }
                        },
                        onPlay = null,
                        onClose = { editingId = null },
                        reviews = null,
                        emptyLabel = "Note at ${movieTime(h.startSec)}",
                    )
                }
            }
            if (editing == null) Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = Space.gutter).padding(bottom = Space.m)) {
                Text(
                    "Swipe over words to save them. Tap a line for more.",
                    Modifier.fillMaxWidth().padding(vertical = Space.s), textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                    if (!phone) {
                        Surface(
                            onClick = { if (running) MovieMarker.pause(ctx, m.id) else MovieMarker.resume(ctx, m.id) },
                            shape = CircleShape, color = scheme.surfaceContainerHighest, modifier = Modifier.size(52.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(if (running) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (running) "Pause the clock" else "Start the clock")
                            }
                        }
                    }
                    PillButton(if (saves) "Save line" else "Mark quote", onClick = { mark() }, modifier = Modifier.weight(1f))
                }
            }
        }
        SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 96.dp))
    }
}

/**
 * The top of the live words page: back, the film's name and where it is, then text settings and line-up.
 * The name takes the room that is left, up to two lines, so it never runs under the buttons, at any text size.
 */
@Composable
private fun LiveTopBar(title: String, subtitle: String?, onBack: () -> Unit, onLineUp: () -> Unit, onReading: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = Space.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
        Column(Modifier.weight(1f).padding(horizontal = Space.xs, vertical = 6.dp)) {
            Text(
                title, Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) Text(
                subtitle, style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = Tabular),
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = onReading, modifier = Modifier.size(48.dp)) { Icon(Icons.Rounded.TextFields, "Text size and font") }
        IconButton(onClick = onLineUp, modifier = Modifier.size(48.dp)) { Icon(Icons.Rounded.Tune, "Line up the words") }
    }
}

/**
 * What stops the words from following the movie, and the one tap that fixes it. Shown on the live words
 * page and on the film's page while it plays. Nothing shows when all is well.
 */
@Composable
internal fun FollowProblemRow(
    problem: LiveWords.Problem, m: Movie, onLineUp: () -> Unit,
    modifier: Modifier = Modifier.padding(horizontal = Space.gutter, vertical = Space.xs),
) {
    val ctx = LocalContext.current
    val text: String
    val action: String
    val icon: androidx.compose.ui.graphics.vector.ImageVector
    when (problem) {
        LiveWords.Problem.NO_ACCESS -> { text = "To follow the movie, turn on Notification access."; action = "Turn on"; icon = Icons.Rounded.NotificationsActive }
        LiveWords.Problem.PLAYER_GONE -> { text = "${m.playerName.ifBlank { "The player" }} is closed."; action = "Open"; icon = Icons.Rounded.OpenInNew }
        LiveWords.Problem.NOT_LINED_UP -> { text = "Find a line you see to line up the words."; action = "Line up"; icon = Icons.Rounded.Tune }
        LiveWords.Problem.NONE -> return
    }
    val go: () -> Unit = {
        when (problem) {
            LiveWords.Problem.NO_ACCESS -> MediaNow.openAccessSettings(ctx)
            LiveWords.Problem.PLAYER_GONE -> {
                val i = ctx.packageManager.getLaunchIntentForPackage(m.player)
                if (i != null) runCatching { ctx.startActivity(i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
            else -> onLineUp()
        }
        Unit
    }
    val scheme = MaterialTheme.colorScheme
    Surface(
        onClick = go, color = scheme.secondaryContainer, shape = RoundedCornerShape(16.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(20.dp), tint = scheme.onSecondaryContainer)
            Spacer(Modifier.width(10.dp))
            Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = scheme.onSecondaryContainer)
            Spacer(Modifier.width(8.dp))
            Text(action, style = MaterialTheme.typography.labelLarge, color = scheme.primary)
        }
    }
}

/** Back to now: floats over the words while the line being said is out of sight. */
@Composable
private fun NowPill(onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(onClick = onClick, shape = CircleShape, color = scheme.surfaceContainerHighest, shadowElevation = 6.dp) {
        Row(Modifier.padding(start = 14.dp, end = 18.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.MyLocation, null, Modifier.size(18.dp), tint = scheme.primary)
            Spacer(Modifier.width(8.dp))
            Text("Back to now", style = MaterialTheme.typography.labelLarge, color = scheme.onSurface)
        }
    }
}

/** What a tapped line can do: save it, line the words up with it, copy it or share it as a card. */
@Composable
private fun LineSheet(
    text: String, at: Double, saved: Boolean, canLineUp: Boolean,
    onDismiss: () -> Unit, onSave: () -> Unit, onLineUp: () -> Unit, onCopy: () -> Unit, onShare: () -> Unit,
) {
    SmoothSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = Space.m)) {
            Text(
                movieTime(at.coerceAtLeast(0.0)), Modifier.padding(horizontal = Space.gutter),
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = Tabular), color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "\u201C$text\u201D", Modifier.fillMaxWidth().padding(horizontal = Space.gutter, vertical = Space.s),
                style = MaterialTheme.typography.titleMedium.copy(fontStyle = FontStyle.Italic), maxLines = 6, overflow = TextOverflow.Ellipsis,
            )
            Column(Modifier.padding(horizontal = Space.gutter, vertical = Space.s)) {
                GroupCard {
                    ListRow(if (saved) "Saved" else "Save line", null, Icons.Rounded.FormatQuote, onClick = if (saved) null else onSave)
                    if (canLineUp) ListRow(Icons.Rounded.MyLocation, "This line is on screen now", subtitle = "Lines the words up with the movie", onClick = onLineUp)
                    ListRow(Icons.Rounded.ContentCopy, "Copy", onClick = onCopy)
                    ListRow(Icons.Rounded.Share, "Share as a card", onClick = onShare)
                }
            }
        }
    }
}

/**
 * A glance at the words on the film's page while it plays: the line being said, with one before and one
 * after. Tapping it opens the live words at now.
 */
@Composable
internal fun LiveLinesPreview(m: Movie, cues: List<Cue>, onOpen: () -> Unit) {
    var tick by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(m.id) { while (true) { delay(500); tick = System.currentTimeMillis() } }
    val pos = if (m.clockKnown) MovieClock.now(m, tick) else -1.0
    val lines = remember(cues, m.shiftSec, (pos * 2).toLong()) { LiveWords.around(cues, pos, m.shiftSec) }
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(Radius.group), color = scheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.clickable(onClickLabel = "Follow the words", onClick = onOpen).padding(horizontal = Space.l, vertical = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (pos >= 0) "Words now · ${movieTime(pos)}" else "Words", Modifier.weight(1f),
                    style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = Tabular), color = scheme.primary,
                )
                Text("Follow", style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant)
            }
            Spacer(Modifier.size(6.dp))
            if (lines.isEmpty()) Text(
                if (pos < 0) "Line up the words to see them here." else "No one is speaking.",
                style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant,
            ) else lines.forEach { l ->
                Text(
                    (if (l.sung) "\u266A  " else "") + l.text,
                    Modifier.padding(vertical = 2.dp),
                    style = MaterialTheme.typography.bodyLarge.copy(
                        fontFamily = FontFamily.Serif,
                        fontStyle = if (l.sung) FontStyle.Italic else FontStyle.Normal,
                        fontWeight = if (l.now) FontWeight.SemiBold else FontWeight.Normal,
                    ),
                    color = if (l.now) scheme.onSurface else scheme.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
