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
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.rounded.Hearing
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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.obsi.core.ObsiHost
import app.obsi.core.data.Cue
import app.obsi.core.data.Highlight
import app.obsi.core.data.Highlights
import app.obsi.core.data.SpeakerNames
import app.obsi.core.data.TranscriptDoc
import app.obsi.core.data.TranscriptTurns
import app.obsi.core.data.Para
import app.obsi.core.movie.LiveFollow
import app.obsi.core.movie.LiveWords
import app.obsi.core.movie.MediaNow
import app.obsi.core.movie.Movie
import app.obsi.core.movie.MovieClock
import app.obsi.core.movie.MovieMarker
import app.obsi.core.movie.MovieNote
import app.obsi.core.movie.MovieSync
import app.obsi.core.movie.Movies
import app.obsi.core.movie.QuoteFinder
import app.obsi.core.movie.SceneSaver
import app.obsi.core.movie.SyncListen
import app.obsi.core.movie.movieTime
import app.obsi.core.obsidian.Sender
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The movie's words as it plays, like a video's transcript: the line being said is lit and the page
 * follows it. Scroll away and the page stays put, with a Back to now badge on Sync the words; leave it near the line
 * being said and it follows again by itself. Swipe over words to save them; tap a line to save it or to
 * sync the words to it; tap a saved quote for its note and tags.
 *
 * Light on the battery: the clock ticks only while the movie plays and the page is on screen, and the page
 * is drawn again only when the lit paragraph or the shown second changes, not on every tick.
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
    val doc by produceState<TranscriptDoc?>(null, cues, m.shiftSec, s.lineLength, s.showTimestamps, s.showSpeakers) {
        value = withContext(Dispatchers.Default) {
            TranscriptDoc.build(cues.map { it.copy(start = it.start + m.shiftSec) }, emptyList(), s.lineLength, s.showTimestamps, musicApart = true, speakers = s.showSpeakers)
        }
    }
    // The names you gave the voices in this film ("- " dashes, "JOHN:"), and the speaker mark being named.
    val speakerId = MovieNote.itemId(m)
    val speakerStore = remember { SpeakerNames.get(ctx) }
    val allSpeakers by speakerStore.state.collectAsState()
    val speakers = allSpeakers[speakerId].orEmpty()
    var namingTurn by remember(m.id) { mutableIntStateOf(-1) }
    val started = rememberStarted()
    val running = m.clockSince > 0
    var tick by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(running, started, m.clockBase, m.clockSince, m.shiftSec) {
        tick = System.currentTimeMillis()
        while (running && started) { delay(250); tick = System.currentTimeMillis() }
    }
    // Worked out on every tick, but the page is only drawn again when the answer changes.
    val mNow by rememberUpdatedState(m)
    val docNow by rememberUpdatedState(doc)
    val cuesNow by rememberUpdatedState(cues)
    fun posAt(t: Long): Double = mNow.let { if (it.clockKnown) MovieClock.now(it, t) else -1.0 }
    val posSec by remember { derivedStateOf { posAt(tick).let { if (it < 0) -1L else it.toLong() } } }
    val activeWord by remember { derivedStateOf { val d = docNow; val p = posAt(tick); if (d == null || p < 0) -1 else d.wordAtTime(p) } }
    // The whole paragraph is lit, not one word: the clock is never exact, so the line is somewhere in there.
    val activePara by remember { derivedStateOf { val d = docNow; val w = activeWord; if (d == null || w < 0) -1 else paraOf(d.paras, w) } }
    val nowWord by remember { derivedStateOf { docNow?.paras?.getOrNull(activePara)?.firstWord ?: activeWord } }
    // The button saves the line just said; when nothing was said just now, it makes a mark to finish later.
    val saves by remember {
        derivedStateOf { val p = posAt(tick); !MovieSync.usesEars(mNow) && p >= 0 && QuoteFinder.lineAt(cuesNow, p, mNow.shiftSec) != null }
    }
    val colors = remember(doc, m.quotes) { doc?.let { Highlights.colorByWord(it.words, m.quotes) } }
    val noted = remember(doc, m.quotes) { doc?.let { Highlights.notedRuns(it.words, m.quotes) } }
    // Which words each quote covers, so an open quote can wear pull handles like a video highlight.
    val runs = remember(doc, m.quotes) { doc?.let { Highlights.runs(it.words, m.quotes) } }

    // Is anything stopping it from following the movie? Read again on coming back from the phone's settings.
    val resumed = rememberResumeTick()
    val access = remember(resumed) { MediaNow.accessGranted(ctx) }
    // Which players are open comes from the phone's own calls, not from asking every few seconds.
    val sessions by MediaNow.sessions.collectAsState()
    val playerAlive = remember(sessions, resumed, m.player, phone, access) {
        sessions?.contains(m.player) ?: (!phone || !access || m.player.isBlank() || MediaNow.alive(ctx, m.player))
    }
    val problem = LiveWords.problem(phone, access, m.player.isNotBlank(), playerAlive, m.clockKnown)
    // A player on this phone that tells its place: the words follow it exactly. Checked again now and then
    // while the page is open, which also keeps up with a player that plays faster or slower.
    val playerPlace = remember(resumed, sessions, m.player, phone, access) {
        phone && access && m.player.isNotBlank() && MediaNow.place(ctx, m.player)?.givesPlace == true
    }
    LaunchedEffect(phone, access, started, m.player) {
        while (phone && access && started && m.player.isNotBlank()) {
            val p = withContext(Dispatchers.IO) { MediaNow.place(ctx, m.player) }
            val cur = st.get(m.id)
            if (p != null && p.givesPlace && cur != null && cur.active &&
                (kotlin.math.abs(MovieClock.now(cur) - p.posSec) > 0.4 || (cur.clockSince > 0) != p.playing)
            ) {
                st.edit(m.id) { MovieMarker.follow(it, p) }
            }
            delay(20_000)
        }
    }
    val listening by SyncListen.busy.collectAsState()
    val syncNow = rememberSyncNow(m.id, ::say)

    val scheme = MaterialTheme.colorScheme
    // Kept while nothing it is made of changes: a new style each time made the page lay out all its text again.
    val style = remember(s, scheme, density) {
        ReaderStyle(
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
    }
    var tview by remember { mutableStateOf<TranscriptView?>(null) }
    val textTools = rememberTextTools()

    // Follow the line being said. Scrolling by hand pauses this (the view tells us through onAway).
    LaunchedEffect(tview) {
        val tv = tview ?: return@LaunchedEffect
        snapshotFlow { activeWord }.collect { w -> if (w >= 0 && !away) tv.follow(w) }
    }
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
        else tview?.stopResize()
        if (editingId == null) tview?.let { tv -> if (nowWord >= 0 && tv.paused && tv.isComfortable(nowWord)) { tv.resync(nowWord); away = false } }
    }

    // Quotes are kept by time, not by word, so they stay right when the subtitles change.
    fun keep(change: (List<Highlight>) -> List<Highlight>) {
        // NoteKeeper sees the change and brings the note up to date, as for any highlight.
        st.edit(m.id) { x -> x.copy(quotes = change(x.quotes).map { if (it.w0 >= 0) it.copy(w0 = -1, w1 = -1) else it }) }
    }
    fun editQuote(id: String, change: (Highlight) -> Highlight) = keep { list -> list.map { if (it.id == id) change(it) else it } }
    fun mark() { MovieMarker.mark(ctx)?.let(::say) }
    fun lineText(i: Int) = LiveWords.cleanLine(QuoteFinder.lineText(cues, i))
    // A scene saved from here, the notification or the movie page: said with Undo.
    SceneNews(m.id, snack)
    val canScene = rememberScenePossible(m)
    var holding by remember { mutableStateOf(false) }
    // Just this moment: its time alone, and the note bar opens on it so you can say why.
    if (holding) MarkHoldSheet(canScene, onDismiss = { holding = false }, onMoment = {
        val (said, id) = MovieMarker.markMoment(ctx)
        if (id != null) { editingId = id; justMade = id } else say(said)
    })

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
            // Another app's player can only be synced while its place is known.
            canLineUp = !phone || m.clockKnown,
            onDismiss = { tappedLine = -1 },
            onSave = { tappedLine = -1; MovieMarker.saveCue(ctx, m, i)?.let(::say) },
            onLineUp = {
                tappedLine = -1
                st.edit(m.id) { MovieSync.tapped(it, cue.start, System.currentTimeMillis()) }
                MovieMarker.show(ctx)
                away = false
                say("Synced to this line.")
            },
            onCopy = { tappedLine = -1; Sender.copy(ctx, lineText(i)); say("Copied.") },
            onShare = {
                tappedLine = -1
                share.card(QuoteShares.ofLine(m, lineText(i), at))
            },
        )
    }

    // Back to now rides on Sync the words in the top bar, as a small badge, not as a pill over the words.
    val backTo = if (LiveFollow.offerBackToNow(away, nowWord >= 0, !nowOutOfSight, busy)) {
        BackTo("Back to now", Icons.Rounded.MyLocation) { tview?.resync(nowWord); away = false }
    } else null

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            LiveTopBar(
                title = m.label,
                subtitle = {
                    val pos = posSec
                    listOfNotNull(
                        when {
                            pos < 0 -> null
                            running -> movieTime(pos.toDouble())
                            else -> "Paused at " + movieTime(pos.toDouble())
                        },
                        when (m.quotes.size) { 0 -> null; 1 -> "1 quote"; else -> "${m.quotes.size} quotes" },
                    ).joinToString(" · ").ifBlank { null }
                },
                onBack = onList,
                onLineUp = { lining = true },
                onReading = { reading = true },
                backTo = backTo,
            )
            AnimatedVisibility(
                visible = problem != LiveWords.Problem.NONE,
                enter = expandVertically(spring(1f, 500f), expandFrom = Alignment.Top) + fadeIn(),
                exit = shrinkVertically(spring(1f, 500f), shrinkTowards = Alignment.Top) + fadeOut(),
            ) {
                FollowProblemRow(problem, m, onLineUp = { lining = true })
            }
            if (problem == LiveWords.Problem.NONE) SyncLine(
                m, playerPlace, listening,
                onSync = syncNow?.takeIf { !(phone && playerPlace) },
                onOpen = { lining = true },
            )
            Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
                val d = doc
                if (d == null) {
                    CircularProgressIndicator(Modifier.align(Alignment.Center).size(28.dp).semantics { contentDescription = "Loading the words" }, strokeWidth = 2.5.dp)
                } else AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { c -> TranscriptView(c).also { tview = it } },
                    update = { tv ->
                        tv.onAway = { away = it }
                        // A tap on a saved quote opens it with handles on its ends, ready to drag, like a video highlight.
                        // A tap on any other line offers to save it, or to line the words up with it.
                        tv.onTapWord = { w ->
                            val word = d.words.getOrNull(w)
                            if (word == null) false else {
                                val q = LiveWords.quoteAt(m.quotes, word.start)
                                when {
                                    q != null -> {
                                        editingId = q.id
                                        justMade = null // an old quote: the keyboard stays down so the words stay in view
                                        runs?.firstOrNull { it.id == q.id }?.let { tv.startResize(q.id, it.words) }
                                    }
                                    editingId != null -> editingId = null
                                    else -> LiveWords.cueAt(cues, word.start, m.shiftSec)?.let { tappedLine = it }
                                }
                                true
                            }
                        }
                        tv.onPaint = { a, b, color ->
                            val next = Highlights.apply(m.quotes, d.words, { x, y -> TranscriptTurns.text(d, x, y, speakers) }, a, b, color, s.highlightStyle)
                            keep { next }
                            host.settings.update { x -> x.copy(highlightColor = color) }
                            // Open the note bar on the quote just made, like in a video.
                            val first = d.words.getOrNull(minOf(a, b))
                            val made = first?.let { f -> next.firstOrNull { kotlin.math.abs(it.startSec - f.start) < 0.01 } }
                            editingId = made?.id
                            justMade = made?.id
                            if (made != null) tv.post { tv.startResize(made.id, made.w0..made.w1) }
                        }
                        tv.onResize = { id, a, b -> keep { Highlights.resize(it, d.words, { x, y -> TranscriptTurns.text(d, x, y, speakers) }, id, a, b) } }
                        tv.onErase = { a, b -> keep { Highlights.erase(it, d.words, d::plainText, a, b) } }
                        tv.onNote = { a, b -> tv.onPaint(a, b, s.highlightColor) }
                        tv.onShareText = { t -> share.menu(QuoteShares.ofLine(m, t)) }
                        textTools.attach(tv)
                        tv.currentColor = s.highlightColor
                        tv.bind(d, style)
                        tv.onSpeakerHold = { t -> namingTurn = t }
                        tv.speakerNames = speakers
                        colors?.let { tv.applyHighlights(it, runs.orEmpty()) }
                        noted?.let { tv.applyNotes(it) }
                        val p = d.paras.getOrNull(activePara)
                        if (p != null) tv.setActiveRange(p.firstWord, p.lastWord) else tv.setActiveRange(-1, -1)
                    },
                )
            }
            // Hold a speaker mark: name that voice. The film's characters are offered first after the subtitles' own names.
            doc?.let { d ->
                if (namingTurn >= 0) SpeakerNamePick(
                    speakerId, d, namingTurn, "", "", m.title, "",
                    onDismiss = { namingTurn = -1 },
                    more = m.film?.cast.orEmpty().flatMap { c ->
                        val role = c.character.substringBefore('/').replace(Regex("\\(.*?\\)"), "").trim()
                            .takeIf { it.isNotBlank() && it.lowercase() !in setOf("self", "himself", "herself") }
                        listOfNotNull(role?.let { it to "Played by " + c.name }, c.name to "In the cast")
                    },
                )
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
                        reviews = app.obsi.core.movie.MovieReview.cards,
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
                    // Held: Just this moment, and Quote and scene or Scene only while the real frame can be grabbed.
                    HoldPill(if (saves) "Save line" else "Mark quote", onClick = { mark() }, onHold = { holding = true }, modifier = Modifier.weight(1f))
                    if (canScene) SceneButton { SceneSaver.start(ctx, quote = false) }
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
private fun LiveTopBar(title: String, subtitle: () -> String?, onBack: () -> Unit, onLineUp: () -> Unit, onReading: () -> Unit, backTo: BackTo? = null) {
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
            val sub = subtitle()
            // While the line being said is out of sight, where the film is turns into the way back to it.
            if (!sub.isNullOrBlank() || backTo != null) BackToReadout(backTo, style = MaterialTheme.typography.bodySmall, minTouch = 0.dp) {
                if (!sub.isNullOrBlank()) Text(
                    sub, style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = Tabular),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        IconButton(onClick = onReading, modifier = Modifier.size(48.dp)) { Icon(Icons.Rounded.TextFields, "Text size and font") }
        IconButton(onClick = onLineUp, modifier = Modifier.size(48.dp)) { Icon(Icons.Rounded.Tune, "Sync the words") }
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
        LiveWords.Problem.NOT_LINED_UP -> { text = "Not synced yet. Tap a line you just heard, or sync by listening."; action = "Sync"; icon = Icons.Rounded.Tune }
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
                    if (canLineUp) ListRow(Icons.Rounded.MyLocation, "I just heard this line", subtitle = "Syncs the words to it", onClick = onLineUp)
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
    // Ticks only while the movie plays and the page is on screen; drawn again only when the lines or the second change.
    val started = rememberStarted()
    val running = m.clockSince > 0
    var tick by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(running, started, m.clockBase, m.clockSince, m.shiftSec) {
        tick = System.currentTimeMillis()
        while (running && started) { delay(500); tick = System.currentTimeMillis() }
    }
    val mNow by rememberUpdatedState(m)
    val cuesNow by rememberUpdatedState(cues)
    val posSec by remember { derivedStateOf { if (mNow.clockKnown) MovieClock.now(mNow, tick).toLong() else -1L } }
    val lines by remember { derivedStateOf { LiveWords.around(cuesNow, if (mNow.clockKnown) MovieClock.now(mNow, tick) else -1.0, mNow.shiftSec) } }
    val pos = posSec.toDouble()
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
                if (pos < 0) "Sync the words to see them here." else "No one is speaking.",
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

/** The paragraph that holds word [w]: the first whose last word is at or after it. -1 when none does. */
internal fun paraOf(paras: List<Para>, w: Int): Int {
    var lo = 0
    var hi = paras.lastIndex
    var ans = -1
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        if (paras[mid].lastWord >= w) { ans = mid; hi = mid - 1 } else lo = mid + 1
    }
    return ans
}

/** True while the screen is started (on screen, not in the background), told by the screen's lifecycle. */
@Composable
internal fun rememberStarted(): Boolean {
    val owner = LocalLifecycleOwner.current
    var on by remember(owner) { mutableStateOf(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
    DisposableEffect(owner) {
        val o = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_START -> on = true
                Lifecycle.Event.ON_STOP -> on = false
                else -> {}
            }
        }
        owner.lifecycle.addObserver(o)
        onDispose { owner.lifecycle.removeObserver(o) }
    }
    return on
}

/**
 * The one small line that says whether the words are in time: "In sync with Netflix", "Synced by listening
 * 2 min ago", "Not synced. Tap a line you just heard." Tapping it opens Sync the words. [onSync] adds Sync
 * now, when listening can help.
 */
@Composable
private fun SyncLine(m: Movie, playerPlace: Boolean, listening: Boolean, onSync: (() -> Unit)?, onOpen: () -> Unit) {
    // "2 min ago" moves on by itself, once in a while, only while the page is on screen.
    val started = rememberStarted()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(started, m.syncedAt) {
        now = System.currentTimeMillis()
        while (started) { delay(30_000); now = System.currentTimeMillis() }
    }
    val scheme = MaterialTheme.colorScheme
    val synced = (m.mode == Movies.PHONE && playerPlace && m.clockKnown) || m.syncedAt > 0
    Row(
        Modifier.fillMaxWidth().clickable(onClickLabel = "Sync the words", onClick = onOpen)
            .padding(start = Space.gutter, end = Space.s).heightIn(min = 40.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).background(if (synced) scheme.primary else scheme.outline, CircleShape))
        Spacer(Modifier.width(10.dp))
        Text(
            if (listening) "Listening for a few seconds…" else MovieSync.status(m, playerPlace, now),
            Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        if (onSync != null) Row(
            Modifier.clickable(enabled = !listening, onClickLabel = "Sync now by listening", onClick = onSync)
                .padding(horizontal = Space.s, vertical = Space.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.Hearing, null, Modifier.size(16.dp), tint = if (listening) scheme.onSurfaceVariant else scheme.primary)
            Spacer(Modifier.width(4.dp))
            Text(if (listening) "Listening" else "Sync now", style = MaterialTheme.typography.labelLarge, color = if (listening) scheme.onSurfaceVariant else scheme.primary)
        }
    }
}
