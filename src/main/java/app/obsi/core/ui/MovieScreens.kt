@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.obsi.core.ui

import android.Manifest
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.drawable.Icon as AndroidIcon
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.Hearing
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Title
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.FormatQuote
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.Widgets
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.runtime.produceState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import app.obsi.core.data.Highlight
import app.obsi.core.data.HighlightColors
import app.obsi.core.data.Secrets
import app.obsi.core.movie.Hearing
import app.obsi.core.movie.MarkTile
import app.obsi.core.movie.MediaNow
import app.obsi.core.movie.Movie
import app.obsi.core.movie.MovieClock
import app.obsi.core.movie.MovieListenService
import app.obsi.core.movie.MovieMark
import app.obsi.core.movie.MovieMarker
import app.obsi.core.movie.MovieNote
import app.obsi.core.movie.MovieSync
import app.obsi.core.movie.MovieTitle
import app.obsi.core.movie.Movies
import app.obsi.core.movie.SceneSaver
import app.obsi.core.movie.OpenSubtitles
import app.obsi.core.movie.QuoteFinder
import app.obsi.core.movie.SubtitleSources
import app.obsi.core.movie.ReelLink
import app.obsi.core.movie.Tmdb
import app.obsi.core.movie.Wyzie
import app.obsi.core.movie.movieTime
import app.obsi.core.movie.parseMovieTime
import app.obsi.core.movie.quoteOrder
import app.obsi.core.obsidian.Sender
import app.obsi.core.obsidian.VaultNotes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** True while the screen is on top, so a status read from the phone (like Notification access) is fresh after coming back. */
@Composable
private fun rememberResumeCount(): Long {
    var n by remember { mutableLongStateOf(0L) }
    val owner = LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(owner) {
        val o = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) n++ }
        owner.lifecycle.addObserver(o)
        onDispose { owner.lifecycle.removeObserver(o) }
    }
    return n
}

private fun dayOf(ms: Long): String = java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.getDefault()).format(java.util.Date(ms))

/** One line under a movie: watching, stars, quotes, marks left, day. */
private fun movieLine(m: Movie): String {
    val parts = ArrayList<String>()
    if (m.active) parts += "Watching now"
    if (m.rating > 0) parts += "★ " + (if (m.rating % 1.0 == 0.0) m.rating.toInt().toString() else m.rating.toString())
    parts += when (m.quotes.size) { 0 -> "No quotes yet"; 1 -> "1 quote"; else -> "${m.quotes.size} quotes" }
    val open = m.open.size
    if (open > 0) parts += if (open == 1) "1 mark to finish" else "$open marks to finish"
    if (!m.active) parts += dayOf(m.startedAt)
    return parts.joinToString(" · ")
}

/** One movie: the Mark quote button while it is on, its subtitles, the marks to turn into quotes, and the quotes. */
@Composable
fun MovieScreen(id: String, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val st = Movies.store(ctx)
    val movies by st.movies.collectAsState()
    val m = movies.firstOrNull { it.id == id }
    val scope = rememberCoroutineScope()
    val snack = remember { androidx.compose.material3.SnackbarHostState() }
    fun say(t: String) { scope.launch { snack.showSnackbar(t) } }
    if (m == null) { LaunchedEffect(Unit) { onBack() }; return }
    // An older movie, or one picked without TMDB: fill in the film and its guide now.
    LaunchedEffect(m.id) { if (m.film == null || m.film.guide.isEmpty()) MovieMarker.learn(ctx, m.id) }

    var finding by remember { mutableStateOf(false) }
    var lining by remember { mutableStateOf(false) }
    var keyFor by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }
    var setTime by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    // End, then "How was it?" at once, while it is fresh.
    var verdict by remember { mutableStateOf(false) }
    var writing by remember { mutableStateOf(false) }
    val cues = remember(m.subs, m.id, movies.size, m.subRate) { MovieMarker.cues(ctx, m.id) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) scope.launch {
            val ok = withContext(Dispatchers.IO) {
                val text = MovieMarker.readUri(ctx, uri)
                val name = uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':').orEmpty().ifBlank { "Subtitle file" }
                text != null && MovieMarker.setSubs(ctx, m.id, text, name)
            }
            say(if (ok) "Subtitles added." else "That file has no subtitle lines.")
        }
    }
    val share = rememberQuoteShare()

    // While it plays and has words, the movie opens on its words, following along.
    var live by androidx.compose.runtime.saveable.rememberSaveable(m.id) { mutableStateOf(m.active && cues.isNotEmpty()) }
    var wasEmpty by remember(m.id) { mutableStateOf(cues.isEmpty()) }
    LaunchedEffect(cues.isNotEmpty()) { if (cues.isNotEmpty() && wasEmpty && m.active) live = true; wasEmpty = cues.isEmpty() }
    if (live && m.active && cues.isNotEmpty()) {
        Box(Modifier.fillMaxSize()) {
            MovieLive(m, cues, onList = { live = false })
        }
        return
    }
    // A scene saved from the notification or this page: said with Undo.
    SceneNews(m.id, snack)
    val canScene = rememberScenePossible(m)
    var holding by remember { mutableStateOf(false) }
    // Just this moment: its time alone, then the note box, to say why.
    var noteFor by remember { mutableStateOf<String?>(null) }
    if (holding) MarkHoldSheet(canScene, onDismiss = { holding = false }, onMoment = {
        val (said, id) = MovieMarker.markMoment(ctx)
        say(said)
        noteFor = id
    })
    noteFor?.let { qid ->
        TextDialog("Note", m.quotes.firstOrNull { it.id == qid }?.note.orEmpty(), onDone = { note ->
            st.edit(m.id) { x -> x.copy(quotes = x.quotes.map { if (it.id == qid) it.copy(note = note) else it }) }
        }, onDismiss = { noteFor = null }, help = "Why this moment?", lines = 3)
    }
    // Ending a movie only a few minutes in: ask, quietly, whether it counts. It does not, unless you say so.
    var askEnd by remember { mutableStateOf(false) }
    fun endMovie() {
        if (m.counted || app.obsi.core.movie.WatchRule.finished(m)) { MovieMarker.end(ctx, m.id, askRating = false); verdict = true }
        else askEnd = true
    }
    // What stops the words following the movie, read again on coming back from the phone's settings.
    val resumedHere = rememberResumeCount()
    val accessHere = remember(resumedHere) { MediaNow.accessGranted(ctx) }
    val playerAlive = remember(resumedHere, m.player, accessHere) { m.player.isBlank() || !accessHere || MediaNow.alive(ctx, m.player) }
    val problem = app.obsi.core.movie.LiveWords.problem(m.mode == Movies.PHONE, accessHere, m.player.isNotBlank(), playerAlive, m.clockKnown || m.mode == Movies.LISTEN)

    // The clock moves on screen while it runs.
    var tick by remember { mutableLongStateOf(System.currentTimeMillis()) }
    // Only while the page is on screen: in the background nobody sees it.
    val startedHere = rememberStarted()
    LaunchedEffect(m.clockSince, m.active, startedHere) { tick = System.currentTimeMillis(); while (startedHere && m.active && m.clockSince > 0) { delay(1000); tick = System.currentTimeMillis() } }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            SheetHeader(
                m.label, movieLine(m), onBack = onBack, modifier = Modifier.padding(end = 4.dp),
                trailing = { IconButton(onClick = { confirmRemove = true }) { Icon(Icons.Rounded.DeleteOutline, "Remove movie") } },
            )
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 40.dp)) {
                m.film?.let { f -> item("film") { FilmHeader(f) } }
                // While it plays: where it is, the one big button, and the rest as quiet rows.
                if (m.active) item("now") {
                    Column(Modifier.padding(horizontal = Space.gutter, vertical = Space.s)) {
                        Text(
                            when (m.mode) {
                                Movies.PHONE -> "Following ${m.playerName.ifBlank { "the player" }}"
                                Movies.LISTEN -> when {
                                    m.subs.isBlank() -> "Listening for the last 30 seconds"
                                    m.clockKnown -> "Synced by listening · ${movieTime(MovieClock.now(m, tick))}"
                                    else -> "Listening for a moment to find the place"
                                }
                                else -> (if (m.clockSince > 0) "Clock · " else "Clock paused · ") + movieTime(MovieClock.now(m, tick))
                            },
                            Modifier.fillMaxWidth().padding(bottom = Space.m), style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = Tabular),
                            color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                            // Held: Just this moment, and Quote and scene or Scene only while the real frame can be grabbed.
                            HoldPill("Mark quote", onClick = { MovieMarker.mark(ctx)?.let(::say) }, onHold = { holding = true }, modifier = Modifier.weight(1f))
                            if (canScene) SceneButton { SceneSaver.start(ctx, quote = false) }
                        }
                        if (problem != app.obsi.core.movie.LiveWords.Problem.NONE) {
                            Spacer(Modifier.height(Space.m))
                            FollowProblemRow(problem, m, onLineUp = { lining = true }, modifier = Modifier)
                        }
                        // The words, one glance away: the line being said now. Tap to follow them.
                        if (cues.isNotEmpty() && !MovieSync.usesEars(m)) {
                            Spacer(Modifier.height(Space.m))
                            LiveLinesPreview(m, cues) { live = true }
                        }
                        Spacer(Modifier.height(Space.l))
                        GroupCard {
                            if (m.mode == Movies.CLOCK) ListRow(
                                if (m.clockSince > 0) "Pause the clock" else "Start the clock", null,
                                if (m.clockSince > 0) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                onClick = { if (m.clockSince > 0) MovieMarker.pause(ctx, m.id) else MovieMarker.resume(ctx, m.id) },
                            )
                            if (m.mode != Movies.PHONE) ListRow(Icons.Rounded.Timer, "Set the time") { setTime = true }
                            if (cues.isNotEmpty() && MovieSync.usesEars(m)) ListRow(Icons.Rounded.Subtitles, "Follow the words") { live = true }
                            ListRow(Icons.Rounded.Stop, "End movie") { endMovie() }
                        }
                    }
                }
                // After the movie: your verdict, saved to the note for Reel.
                if (!m.active) item("rate") {
                    Section("Your verdict") {
                        VerdictRows(
                            m.rating, m.liked, m.review,
                            onRate = { r -> MovieMarker.rate(ctx, m.id) { it.copy(rating = r) } },
                            onLike = { MovieMarker.rate(ctx, m.id) { it.copy(liked = !it.liked, unliked = it.liked) } },
                            onReview = { writing = true },
                        )
                    }
                }

                item("subs") {
                    Section("Subtitles", footer = if (m.subs.isBlank()) "The words of each mark come from the subtitles." else null) {
                        if (m.subs.isBlank()) {
                            when (m.subsNote) {
                                Movies.SUBS_FINDING -> ListRow("Finding subtitles…", "This takes a few seconds.", trailing = {
                                    androidx.compose.material3.CircularProgressIndicator(Modifier.padding(end = Space.s).size(20.dp), strokeWidth = 2.dp)
                                })
                                Movies.SUBS_NONE -> ListRow("No subtitles found", "Try another name, pick a file, or let it listen.", Icons.Rounded.Subtitles)
                                Movies.SUBS_NOKEY -> ListRow("Subtitles need one free key", "It takes a minute.", Icons.Rounded.Key,
                                    onClick = { keyFor = true }, trailing = { RowAction("Set up", { keyFor = true }) })
                                else -> {}
                            }
                            ListRow(Icons.Rounded.Search, if (m.subsNote == Movies.SUBS_NONE) "Search another name" else "Find subtitles") { finding = true }
                            ListRow(Icons.Rounded.FolderOpen, "Pick a file") { pick.launch(arrayOf("*/*")) }
                            if (m.active && m.mode != Movies.LISTEN && m.subsNote == Movies.SUBS_NONE && app.obsi.core.movie.Hearing.ready(ctx)) {
                                ListRow(Icons.Rounded.Hearing, "Listen instead") { MovieMarker.listenInstead(ctx, m.id) }
                            }
                        } else {
                            ListRow(m.subs, "${cues.size} lines", Icons.Rounded.Description, onClick = { finding = true })
                            ListRow(
                                "Line up the words", if (m.shiftSec == 0.0) "Find a line you see, or nudge them" else "Words move ${"%+.1f".format(m.shiftSec)} s",
                                Icons.Rounded.Timer, onClick = { lining = true },
                            )
                            ListRow(Icons.Rounded.FolderOpen, "Pick another file") { pick.launch(arrayOf("*/*")) }
                        }
                    }
                }

                val open = m.marks.filter { !it.done }.sortedBy { if (it.placed) it.posSec else Double.MAX_VALUE }
                if (open.isNotEmpty()) item("marks-label") { GroupLabel("Marks", Modifier.padding(start = Space.gutter, end = Space.gutter, top = Space.m)) }
                items(open, key = { it.id }) { k ->
                    MarkCard(m, k, cues, onSave = { h, foundEnd ->
                        st.edit(m.id) { x -> x.copy(quotes = x.quotes + h, marks = x.marks.map { if (it.id == k.id) it.copy(done = true) else it }) }
                        if (foundEnd != null && MovieMarker.lineUp(ctx, m.id, k, foundEnd)) say("The clock moved to match the movie.")
                    }, onDrop = { st.editMark(m.id, k.id) { it.copy(done = true) } })
                }

                if (m.quotes.any { it.pictures.isNotEmpty() }) item("scenes") { SceneGrid(m, onSay = ::say) }
                // A scene with no line is in Scenes only.
                val lines = m.quotes.filterNot { it.picture }
                if (lines.isNotEmpty()) item("quotes-label") { GroupLabel("Quotes", Modifier.padding(start = Space.gutter, end = Space.gutter, top = Space.m), trailing = "Hold one to share it") }
                items(lines.sortedBy { quoteOrder(it.startSec) }, key = { "q" + it.id }) { h ->
                    QuoteRow(h, onNote = { note -> st.edit(m.id) { x -> x.copy(quotes = x.quotes.map { if (it.id == h.id) it.copy(note = note) else it }) } },
                        onShare = { share.card(QuoteShares.ofMovie(m, h)) }, onHold = { share.menu(QuoteShares.ofMovie(m, h), QuoteShares.movieActions(ctx, m.id, h)) }) {
                        st.edit(m.id) { x -> x.copy(quotes = x.quotes.filterNot { it.id == h.id }) }
                    }
                }
                if (m.quotes.isNotEmpty()) item("note") {
                    val s = (ctx.applicationContext as app.obsi.core.ObsiHost).settings.value
                    Column(Modifier.fillMaxWidth().padding(horizontal = Space.gutter, vertical = Space.m)) {
                        // Context for the quotes: what each one means, how people read it, and how they fit together.
                        if (app.obsi.core.ai.HighlightContext.allowed(ctx)) {
                            val filmId = remember(m.id) { app.obsi.core.movie.MovieNotes.filmItemId(ctx, m.id) }
                            val cr = contextRow(filmId)
                            PillButton(cr.label, enabled = cr.enabled, tone = PillTone.Quiet, onClick = { app.obsi.core.ai.HighlightContext.makeNow(ctx, filmId) })
                            Spacer(Modifier.height(Space.s))
                        }
                        if (VaultNotes.hasVault(s)) {
                            PillButton("Open note in Obsidian", tone = PillTone.Quiet, onClick = {
                                scope.launch {
                                    val err = withContext(Dispatchers.IO) { MovieMarker.writeNote(ctx, m.id) }
                                    if (err != null) say(err) else {
                                        // The film's one note, made on this watch or an earlier one.
                                        val path = app.obsi.core.movie.MovieNotes.notePath(ctx, m.id)
                                        if (!Sender.openNote(ctx, VaultNotes.vaultName(s), path)) say("Obsidian is not installed.")
                                    }
                                }
                            })
                        } else PillButton("Copy note", tone = PillTone.Quiet, onClick = {
                            // The film's one note: every watch of it, as it goes into the vault.
                            val film = MovieNote.combine(MovieNote.watchesOf(st.movies.value, m.id).ifEmpty { listOf(m) })
                            val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(film.startedAt))
                            Sender.copy(ctx, MovieNote.markdown(film, day, settings = s)); say("Copied the note.")
                        })
                    }
                }
                if (!m.active && m.marks.isEmpty() && m.quotes.isEmpty()) item("empty") {
                    EmptyState(Icons.Rounded.FormatQuote, "No quotes in this movie", "Marks you make while it plays show up here.")
                }
            }
        }
        androidx.compose.material3.SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
    }

    if (verdict) WatchSheet(
        "How was it?", m.label, pickDay = false, start = WatchLog(m.startedAt, m.rating, m.liked, m.review),
        onDismiss = { verdict = false },
        onSave = { w -> verdict = false; MovieMarker.rate(ctx, m.id) { it.copy(rating = w.rating, liked = w.liked, review = w.review) }; onBack() },
    )
    if (writing) TextDialog(
        "Review", m.review, onDone = { t -> MovieMarker.rate(ctx, m.id) { it.copy(review = t.trim()) } },
        onDismiss = { writing = false }, help = "What did you think?", lines = 5,
    )
    if (askEnd) SmoothSheet(onDismissRequest = { askEnd = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.navigationBarsPadding().padding(horizontal = Space.gutter).padding(bottom = Space.l)) {
            SheetHeader("End movie", "You watched ${app.obsi.core.movie.WatchRule.progress(app.obsi.core.movie.MovieClock.bank(m))}.")
            GroupCard {
                ListRow("Not finished", "Keeps your quotes and place. Not added to your history.", Icons.Rounded.Stop, onClick = {
                    askEnd = false
                    MovieMarker.end(ctx, m.id, askRating = false)
                    say("Ended. Not added to your history.")
                })
                ListRow("Log as watched", "Adds it to your history and Reel", Icons.Rounded.CheckCircle, onClick = {
                    askEnd = false
                    MovieMarker.end(ctx, m.id, askRating = false, logAnyway = true)
                    verdict = true
                })
            }
        }
    }
    if (finding) SubtitleSheet(m, onDismiss = { finding = false }, onDone = { say(it); finding = false })
    if (lining) LineUpSheet(m.id, cues, onDismiss = { lining = false })
    if (keyFor) KeySheet(MovieKey.WYZIE, onDismiss = {
        keyFor = false
        if (app.obsi.core.movie.SubtitleSources.any(ctx)) MovieMarker.fetchSubs(ctx, m.id)
    })
    if (setTime) TimeSheet(
        "Where is the movie now?", MovieClock.now(m),
        onDismiss = { setTime = false }, onSave = { MovieMarker.setClock(ctx, m.id, it) },
        caption = "Look at the player's time, then turn the wheels to match.",
    )
    if (rename) TextDialog("Name", m.title, onDone = { t -> if (t.isNotBlank()) st.edit(m.id) { it.copy(title = t.trim()) } }, onDismiss = { rename = false })
    if (confirmRemove) SmoothSheet(onDismissRequest = { confirmRemove = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        ConfirmStep(
            "Remove this movie?", "Its marks and quotes leave the app. Its note in your vault stays.", "Remove",
            onBack = { confirmRemove = false },
        ) { confirmRemove = false; if (m.active) MovieMarker.end(ctx, m.id, askRating = false); st.remove(m.id) }
    }
}

/**
 * One mark: the subtitle lines around it. Tap the first and last line of the quote, then Save. When the
 * mark landed in the wrong place, or nowhere, Find words looks through the whole movie.
 */
@Composable
private fun MarkCard(m: Movie, k: MovieMark, cues: List<app.obsi.core.data.Cue>, onSave: (Highlight, Double?) -> Unit, onDrop: () -> Unit) {
    // Where the card looks: the mark's place, or a line found by its words.
    var centre by remember(k.posSec, k.state) { mutableStateOf(if (k.placed) k.posSec else null) }
    var found by remember(k.posSec, k.state) { mutableStateOf(false) }
    var more by remember(centre) { mutableStateOf(0.0 to 0.0) }
    val lines = remember(centre, m.shiftSec, cues, more) { centre?.takeIf { cues.isNotEmpty() }?.let { QuoteFinder.around(cues, it, m.shiftSec, more) } ?: emptyList() }
    var sel by remember(centre, cues) { mutableStateOf<Pair<Int, Int>?>(null) }
    LaunchedEffect(lines, centre) {
        if (sel == null && lines.isNotEmpty()) centre?.let { c -> sel = (lines.indexOfLast { it.first <= c }.coerceAtLeast(0)).let { it to it } }
    }
    var color by remember { mutableStateOf(0) }
    var typed by remember(k.heard) { mutableStateOf(k.heard) }
    var searching by remember(k.state, cues.size) { mutableStateOf(cues.isNotEmpty() && !k.placed && k.state != MovieMark.HEARING) }
    var query by remember(k.heard) { mutableStateOf(k.heard.split(' ').takeLast(6).joinToString(" ")) }
    var writing by remember { mutableStateOf(false) }
    val hits = remember(query, cues) { if (query.isBlank()) emptyList() else QuoteFinder.search(query, cues).map { i -> cues[i] } }
    // Placed where the subtitles have no line: the clock is off, so look by words.
    val nothingNear = cues.isNotEmpty() && centre != null && lines.isEmpty() && k.state != MovieMark.HEARING
    LaunchedEffect(nothingNear) { if (nothingNear && !writing) searching = true }
    val scheme = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(Radius.group), color = scheme.surfaceContainer, modifier = Modifier.fillMaxWidth().padding(horizontal = Space.gutter, vertical = Space.xs)) {
        Column(Modifier.padding(vertical = 12.dp).animateContentSize()) {
            Row(Modifier.padding(start = 18.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when {
                        k.state == MovieMark.HEARING -> "Finding the words…"
                        centre != null -> movieTime(centre!!)
                        else -> "Marked " + java.text.SimpleDateFormat("h:mm a", java.util.Locale.getDefault()).format(java.util.Date(k.at))
                    },
                    Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = scheme.primary,
                )
                if (cues.isNotEmpty() && k.state != MovieMark.HEARING && !searching) {
                    RowAction("Find words", { searching = true })
                }
                IconButton(onClick = onDrop) { Icon(Icons.Rounded.Close, "Put away") }
            }
            if (searching) {
                if (nothingNear) Text("No line near this time. Type a few words you remember.", Modifier.padding(horizontal = 18.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                else if (!k.placed) Text("Type a few words you remember.", Modifier.padding(horizontal = 18.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SearchField(query, { query = it }, "A few words you remember", Modifier.weight(1f))
                    IconButton(onClick = { searching = false }) { Icon(Icons.Rounded.Close, "Close search") }
                }
                if (query.isNotBlank() && hits.isEmpty()) Text("No line has those words.", Modifier.padding(horizontal = 18.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                hits.forEach { c ->
                    val t = c.start + m.shiftSec
                    Row(
                        Modifier.fillMaxWidth().clickable {
                            centre = t + c.dur; found = true; searching = false; more = 0.0 to 0.0; sel = null; writing = false
                        }.padding(horizontal = 18.dp, vertical = 8.dp),
                    ) {
                        Text(movieTime(t), Modifier.width(64.dp), style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
                        Text(c.text.replace('\n', ' ').trim(), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
            when {
                k.state == MovieMark.HEARING -> Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { LoadingIndicator() }
                lines.isNotEmpty() && !writing -> {
                    Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Tap the first and last line of the quote.", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                        RowAction("Show earlier", { more = (more.first + 30) to more.second })
                    }
                    lines.forEachIndexed { i, (t, text) ->
                        val on = sel?.let { i in it.first..it.second } == true
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                val s = sel
                                sel = when {
                                    s == null -> i to i
                                    s.first == i && s.second == i -> null
                                    i < s.first -> i to s.second
                                    i > s.second -> s.first to i
                                    else -> i to i
                                }
                            }.background(if (on) Color(HighlightColors[color].ui).copy(alpha = 0.28f) else Color.Transparent)
                                .padding(horizontal = 18.dp, vertical = 8.dp),
                        ) {
                            Text(movieTime(t), Modifier.width(64.dp), style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
                            Text(text, style = MaterialTheme.typography.bodyLarge, fontWeight = if (on) FontWeight.Medium else FontWeight.Normal)
                        }
                    }
                    RowAction("Show later", { more = more.first to (more.second + 30) }, Modifier.padding(start = 8.dp, top = Space.xs))
                    AnimatedVisibility(sel != null, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 16.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            ColorDots(color, Modifier.weight(1f)) { color = it }
                            PillButton("Save quote", onClick = {
                                sel?.let { (a, b) ->
                                    val endAt = lines[b].first + (cues.firstOrNull { it.start + m.shiftSec == lines[b].first }?.dur ?: 0.0)
                                    onSave(MovieNote.quote(lines, a, b, color).let { q -> q.copy(endSec = maxOf(q.endSec, endAt)) }, if (found) endAt else null)
                                }
                            }, Modifier.width(160.dp))
                        }
                    }
                }
                cues.isNotEmpty() && !writing -> {
                    RowAction("Write it instead", { writing = true; searching = false }, Modifier.padding(start = 8.dp, top = Space.xs))
                }
                else -> {
                    Text(
                        if (k.heard.isNotBlank()) "Heard near this mark. Fix the words, then save." else if (cues.isEmpty()) "Add subtitles to see the words here, or write the quote." else "Write the quote.",
                        Modifier.padding(horizontal = 18.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
                    )
                    ObsiField(typed, { typed = it }, "The quote", Modifier.padding(horizontal = 16.dp, vertical = 6.dp), lines = 2)
                    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        ColorDots(color, Modifier.weight(1f)) { color = it }
                        PillButton("Save quote", onClick = {
                            val at = centre ?: -1.0 // -1: no known time
                            onSave(Highlight(id = Movies.newId(), startSec = at, endSec = at, text = typed.trim(), color = color, createdAt = System.currentTimeMillis()), null)
                        }, Modifier.width(160.dp), enabled = typed.isNotBlank())
                    }
                }
            }
        }
    }
}

@Composable
private fun QuoteRow(h: Highlight, onNote: (String) -> Unit, onShare: () -> Unit, onHold: () -> Unit = onShare, onRemove: () -> Unit) {
    var editing by remember { mutableStateOf(false) }
    Surface(shape = RoundedCornerShape(Radius.group), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth().padding(horizontal = Space.gutter, vertical = Space.xs)) {
        Row(Modifier.holdable(onHold) { editing = true }.padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 12.dp)) {
            Box(Modifier.padding(top = 6.dp).size(10.dp).clip(RoundedCornerShape(5.dp)).background(Color(HighlightColors.getOrElse(h.color) { HighlightColors[0] }.ui)))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                // A moment marked by time alone shows its time; tap it to say why.
                if (h.text.isBlank()) Text(if (h.startSec >= 0) movieTime(h.startSec) else "Moment", style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = Tabular))
                else Text(h.text, style = MaterialTheme.typography.bodyLarge)
                if (h.startSec >= 0 && h.text.isNotBlank()) Text(movieTime(h.startSec), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (h.text.isBlank() && h.note.isBlank()) Text("Tap to add a note", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (h.note.isNotBlank()) Text(h.note, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = onShare) { Icon(Icons.Rounded.IosShare, "Share as a card") }
            IconButton(onClick = onRemove) { Icon(Icons.Rounded.Close, "Remove quote") }
        }
    }
    if (editing) TextDialog("Note", h.note, onDone = onNote, onDismiss = { editing = false }, lines = 3)
}

/** Finds subtitles for the movie at every source you have a key for. */
@Composable
private fun SubtitleSheet(m: Movie, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    val ctx = LocalContext.current
    val st = Movies.store(ctx)
    val settings by st.settings.collectAsState()
    val have = remember(settings) { SubtitleSources.any(ctx) }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf(m.title) }
    var year by remember { mutableStateOf(if (m.year > 0) m.year.toString() else "") }
    var hits by remember { mutableStateOf<List<SubtitleSources.Hit>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var keyDialog by remember { mutableStateOf(false) }

    fun search() {
        if (!have) { keyDialog = true; return }
        busy = true; error = null
        scope.launch {
            try {
                val cur = st.get(m.id) ?: m
                hits = SubtitleSources.search(ctx, cur, query.trim(), year.toIntOrNull() ?: 0)
                if (hits.isNullOrEmpty()) error = "No subtitles found. Try the name without the year."
            } catch (e: OpenSubtitles.Problem) { error = e.message }
            busy = false
        }
    }
    LaunchedEffect(Unit) { if (have) search() }

    SmoothSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(Modifier.imePadding().navigationBarsPadding().padding(horizontal = 20.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SheetHeader("Find subtitles", if (have) "From " + SubtitleSources.names(ctx) else "Add a free key to search")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ObsiField(query, { query = it }, "Name", Modifier.weight(1f))
                ObsiField(year, { year = it.filter(Char::isDigit).take(4) }, "Year", Modifier.width(96.dp))
            }
            if (have) PillButton("Search", onClick = ::search, enabled = !busy && query.isNotBlank())
            else PillButton("Set up subtitles", onClick = { keyDialog = true })
            if (busy) Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { LoadingIndicator() }
            error?.let { Caption(it) }
            hits?.takeIf { it.isNotEmpty() }?.let { list ->
                LazyColumn(Modifier.fillMaxWidth().height(360.dp)) {
                    items(list, key = { it.source + it.ref }) { h ->
                        ListRow(
                            h.title.ifBlank { h.release } + if (h.year > 0) " (${h.year})" else "",
                            h.source + " · " + h.release.take(50) + if (h.downloads > 0) " · ${h.downloads} downloads" else "",
                            onClick = {
                                busy = true; error = null
                                scope.launch {
                                    try {
                                        val text = SubtitleSources.download(ctx, h)
                                        val ok = withContext(Dispatchers.IO) { MovieMarker.setSubs(ctx, m.id, text, h.label) }
                                        if (ok) {
                                            if (m.year == 0 && h.year > 0) st.edit(m.id) { it.copy(year = h.year) }
                                            onDone("Subtitles added.")
                                        } else error = "That file has no subtitle lines. Try another."
                                    } catch (e: OpenSubtitles.Problem) { error = e.message }
                                    busy = false
                                }
                            },
                        )
                    }
                }
            }
        }
    }
    if (keyDialog) KeyDialog(MovieKey.WYZIE, onDismiss = { keyDialog = false })
}

private fun openPage(ctx: android.content.Context, url: String) {
    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

/** Pick the apps whose playing counts as a movie. Type a few letters to find one. */
@Composable
private fun PlayersSheet(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val st = Movies.store(ctx)
    val s by st.settings.collectAsState()
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val apps by produceState(emptyList<Pair<String, String>>()) { value = withContext(Dispatchers.IO) { MediaNow.launchable(ctx) } }
    var query by remember { mutableStateOf("") }
    val picked = MediaNow.players(s)
    // What is picked now stays at the top while the sheet is open, so a switch does not jump away under your finger.
    val top = remember(apps) { picked }
    val shown = remember(apps, query) {
        if (query.isBlank()) apps.sortedBy { if (it.second in top) 0 else 1 }
        else apps.mapNotNull { a -> app.obsi.core.data.Omni.fuzzy(a.first, query.trim())?.let { a to it.score } }.sortedByDescending { it.second }.map { it.first }
    }
    fun flip(pkg: String) = st.setSettings { x -> val cur = MediaNow.players(x); x.copy(players = (if (pkg in cur) cur - pkg else cur + pkg).toList()) }
    SmoothSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(Modifier.imePadding().navigationBarsPadding().padding(horizontal = 20.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SheetHeader("Apps it watches", "When one of these plays, Mark quote shows up.")
            SearchField(query, { query = it }, "Find an app")
            ListRow("Any app with a long video", "Longer than 40 minutes, and not music", Icons.Rounded.Timer,
                onClick = { st.setSettings { it.copy(anyLong = !it.anyLong) } },
                trailing = { Switch(s.anyLong, { v -> st.setSettings { it.copy(anyLong = v) } }) })
            LazyColumn(Modifier.fillMaxWidth().height(420.dp)) {
                items(shown, key = { it.second }) { (name, pkg) ->
                    ListRow(name, null, onClick = { flip(pkg) }, trailing = { Switch(pkg in picked, { flip(pkg) }) })
                }
            }
        }
    }
}

/** Which key a [KeyDialog] sets. */
internal enum class MovieKey(val title: String, val help: String, val page: String) {
    TMDB("TMDB key", "Make a free key at themoviedb.org › Settings › API, then paste the API key or the read access token here.", Tmdb.KEY_PAGE),
    WYZIE("Wyzie Subs key", "Get a free key at sub.wyzie.io/redeem, then paste it here. It gives 1,000 a day.", Wyzie.KEY_PAGE),
    OPEN("OpenSubtitles key", "Make a free key at opensubtitles.com › API consumers, then paste it here.", OpenSubtitles.KEY_PAGE),
}

/** Sets one key. Kept as a name for the places that ask for a key; it opens the setup sheet. */
@Composable
internal fun KeyDialog(which: MovieKey = MovieKey.OPEN, onDismiss: () -> Unit) = KeySheet(which, onDismiss)

/** Starts a movie: its name, and where it plays, which says how marks find their place. */
@Composable
fun MovieStartSheet(
    onDismiss: () -> Unit, onStarted: (String) -> Unit, preset: app.obsi.core.movie.FilmInfo? = null, presetTv: Boolean = false,
    presetSeason: Int = 0, presetEpisode: Int = 0,
) {
    val ctx = LocalContext.current
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val resumed = rememberResumeCount()
    val access = remember(resumed) { MediaNow.accessGranted(ctx) }
    val playing = remember(resumed, access) { if (access) MediaNow.movie(ctx) else null }
    val canHear = remember(resumed) { Hearing.ready(ctx) }
    // A web player often shows the website's name. Then the box starts empty, ready for the movie's name.
    val site = playing != null && MovieTitle.isSite(playing.title, playing.appName)
    val guess = playing?.takeIf { !site }?.let { MovieTitle.clean(it.title) }
    // From the library: the film is already known.
    var title by remember(guess) { mutableStateOf(preset?.title ?: guess?.first.orEmpty()) }
    var year by remember(guess) { mutableStateOf((preset?.year ?: guess?.second)?.takeIf { it > 0 }?.toString().orEmpty()) }
    val settings by Movies.store(ctx).settings.collectAsState()
    val tmdbKey = remember(settings.tmdbKey) { app.obsi.core.movie.SubtitleSources.tmdbKey(ctx) }
    var film by remember { mutableStateOf<Tmdb.Film?>(preset?.takeIf { it.tmdbId > 0 }?.let { Tmdb.Film(it.tmdbId, it.title, it.year, poster = it.poster, tv = presetTv) }) }
    var films by remember { mutableStateOf<List<Tmdb.Film>>(emptyList()) }
    var tmdbProblem by remember { mutableStateOf<String?>(null) }
    var keyDialog by remember { mutableStateOf(false) }
    var autoPicked by remember { mutableStateOf(false) }
    // The picked film in full, with its parents guide: shown before you start, kept on the movie after.
    var info by remember { mutableStateOf<app.obsi.core.movie.FilmInfo?>(null) }
    var guideOpen by remember { mutableStateOf(false) }
    LaunchedEffect(film) {
        info = null
        val f = film ?: return@LaunchedEffect
        // Found without TMDB: what IMDb gave, and its parents guide.
        if (f.id <= 0 && f.imdb.isNotBlank()) {
            val base = app.obsi.core.movie.FilmInfo(tmdbId = 0, imdbId = f.imdb, title = f.title, year = f.year, poster = f.poster, tv = f.tv)
            info = base
            val guide = app.obsi.core.movie.ParentsGuide.fetch(f.imdb)
            if (film == f) info = base.copy(guide = guide, guideAt = System.currentTimeMillis())
            return@LaunchedEffect
        }
        val got = (if (preset?.tmdbId == f.id) preset else null)?.also { info = it }
            ?: runCatching { if (f.tv) Tmdb(tmdbKey).tvDetails(f.id) else Tmdb(tmdbKey).details(f.id) }.getOrNull() ?: return@LaunchedEffect
        if (got.guide.isNotEmpty()) { info = got; return@LaunchedEffect }
        info = got
        val guide = app.obsi.core.movie.ParentsGuide.fetch(got.imdbId)
        if (film?.id == f.id) info = got.copy(guide = guide, guideAt = System.currentTimeMillis())
    }
    // A series: which season and episode. It starts at the one after the last you watched here.
    var seasons by remember { mutableStateOf<List<Tmdb.Season>>(emptyList()) }
    var season by remember { mutableIntStateOf(1) }
    var episodes by remember { mutableStateOf<List<Tmdb.Episode>>(emptyList()) }
    var episode by remember { mutableIntStateOf(1) }
    // A series found without TMDB: its episodes from TVmaze, by season.
    var openEps by remember { mutableStateOf<Map<Int, List<Tmdb.Episode>>>(emptyMap()) }
    LaunchedEffect(film) {
        seasons = emptyList(); episodes = emptyList(); openEps = emptyMap()
        val f = film?.takeIf { it.tv } ?: return@LaunchedEffect
        val got = if (f.id > 0 && tmdbKey.isNotBlank()) runCatching { Tmdb(tmdbKey).seasons(f.id) }.getOrNull().orEmpty() else {
            val show = f.imdb.takeIf { it.isNotBlank() }?.let { runCatching { app.obsi.core.movie.OpenCatalog.show(it) }.getOrNull() }
            val eps = show?.let { runCatching { app.obsi.core.movie.OpenCatalog.episodes(it.tvmazeId) }.getOrDefault(emptyList()) }.orEmpty()
            openEps = eps.groupBy { it.season }.mapValues { (_, l) -> l.sortedBy { it.number }.map { Tmdb.Episode(it.number, it.name) } }
            openEps.keys.sorted().map { Tmdb.Season(it, "Season $it", openEps[it]!!.size) }
        }
        val last = Movies.store(ctx).movies.value.filter { it.show && (if (f.id > 0) it.tmdbId == f.id else it.imdbId == f.imdb) && it.season > 0 }.maxByOrNull { it.startedAt }
        val (s0, e0) = when {
            presetSeason > 0 -> presetSeason to presetEpisode.coerceAtLeast(1)
            last == null -> (got.firstOrNull { it.n > 0 }?.n ?: 1) to 1
            (got.firstOrNull { it.n == last.season }?.episodes ?: 0) > last.episode -> last.season to last.episode + 1
            got.any { it.n == last.season + 1 } -> last.season + 1 to 1
            else -> last.season to last.episode
        }
        seasons = got; season = s0; episode = e0
    }
    LaunchedEffect(film, season, seasons) {
        val f = film?.takeIf { it.tv } ?: return@LaunchedEffect
        if (seasons.isEmpty()) return@LaunchedEffect
        episodes = openEps[season] ?: runCatching { Tmdb(tmdbKey).episodes(f.id, season) }.getOrNull().orEmpty()
        val n = episodes.size.takeIf { it > 0 } ?: seasons.firstOrNull { it.n == season }?.episodes ?: 1
        if (episode > n) episode = n
    }
    // No key yet: use the one Reel has, so it is typed once.
    LaunchedEffect(Unit) { if (tmdbKey.isBlank()) withContext(Dispatchers.IO) { ReelLink.adoptKey(ctx) } }
    // Looks the name up as you type, after a short pause.
    LaunchedEffect(title, year, tmdbKey, film) {
        if (film != null || title.trim().length < 2) { films = emptyList(); return@LaunchedEffect }
        kotlinx.coroutines.delay(350)
        // No TMDB key: IMDb's own search finds films and shows, free and without a key.
        if (tmdbKey.isBlank()) {
            val y = year.toIntOrNull() ?: 0
            films = runCatching { app.obsi.core.movie.OpenCatalog.search(title) }.getOrDefault(emptyList())
                .filter { y == 0 || it.year == 0 || it.year == y }
                .map { Tmdb.Film(0, it.title, it.year, poster = it.poster, tv = it.tv, imdb = it.imdbId) }.take(6)
            tmdbProblem = null
            return@LaunchedEffect
        }
        try {
            val y = year.toIntOrNull() ?: 0
            // Movies and series together: Corner Gas and Monk are found the same way as a film.
            val all = Tmdb(tmdbKey).searchAll(title)
            val l = all.filter { y == 0 || it.year == 0 || it.year == y }.ifEmpty { all }
            tmdbProblem = null
            // The player's own name, when TMDB is sure of it, is picked for you; you only check it.
            val sure = if (!autoPicked && guess != null && title == guess.first) Tmdb.sure(l, title, y) else null
            autoPicked = true
            if (sure != null) { film = sure; title = sure.title; year = sure.year.takeIf { it > 0 }?.toString().orEmpty() } else films = l.take(5)
        } catch (e: OpenSubtitles.Problem) { tmdbProblem = e.message; films = emptyList() }
    }
    // The movie's time now, from the wheels. Null: not known.
    var atSec by remember { mutableStateOf<Double?>(null) }
    var timing by remember { mutableStateOf(false) }
    var mode by remember(playing, canHear) { mutableStateOf(if (playing != null) Movies.PHONE else if (canHear) Movies.LISTEN else Movies.CLOCK) }
    var waitMode by remember { mutableStateOf<String?>(null) }

    fun go(chosen: String) {
        val (t, y) = if (title.isBlank()) MovieTitle.clean(playing?.let { MovieTitle.name(it.title, it.appName) } ?: "Movie") else title.trim() to (year.toIntOrNull() ?: 0)
        val f = film
        val tv = f?.tv == true
        val at = atSec ?: if (chosen == Movies.CLOCK) 0.0 else null
        val m = MovieMarker.start(
            ctx, t, y, chosen, if (chosen == Movies.PHONE) playing else null, at, f?.id ?: 0, info, imdbId = f?.imdb.orEmpty(),
            show = tv, season = if (tv) season else 0, episode = if (tv) episode else 0,
            episodeName = if (tv) episodes.firstOrNull { it.n == episode }?.name.orEmpty() else "",
        )
        onStarted(m.id)
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { got ->
        val chosen = waitMode ?: return@rememberLauncherForActivityResult
        waitMode = null
        if (chosen == Movies.LISTEN && got[Manifest.permission.RECORD_AUDIO] == false && !MovieListenService.canListen(ctx)) {
            android.widget.Toast.makeText(ctx, "Listening needs the microphone. Using a clock instead.", android.widget.Toast.LENGTH_LONG).show()
            go(Movies.CLOCK)
        } else go(chosen)
    }
    fun start() {
        val need = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= 33) need += Manifest.permission.POST_NOTIFICATIONS
        if (mode == Movies.LISTEN && !MovieListenService.canListen(ctx)) need += Manifest.permission.RECORD_AUDIO
        val missing = need.filter { ctx.checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) go(mode) else { waitMode = mode; ask.launch(missing.toTypedArray()) }
    }

    SmoothSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(Modifier.imePadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = Space.gutter).padding(bottom = Space.l)) {
            SheetHeader("Mark quotes")
            SubtitlesSetupCard(Modifier.padding(bottom = Space.s))
            CapsLabel("What are you watching")
            val picked = film
            if (picked != null) {
                // Known: the film itself, with a quiet way to pick another.
                GroupCard {
                    Row(Modifier.fillMaxWidth().padding(Space.m), verticalAlignment = Alignment.CenterVertically) {
                        Poster(info?.poster?.ifBlank { null } ?: picked.poster, Modifier.width(44.dp).height(66.dp))
                        Spacer(Modifier.width(Space.l))
                        Column(Modifier.weight(1f)) {
                            Text(picked.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2)
                            val facts = (if (picked.tv) "Series · " else "") + (info?.let { filmFacts(it.year, it.runtime, it.cert) } ?: picked.year.takeIf { it > 0 }?.toString().orEmpty())
                            if (facts.isNotBlank()) Text(facts, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        RowAction("Change", { film = null; info = null; title = ""; year = "" })
                    }
                    info?.let { GuideRow(it) { guideOpen = true } }
                }
                if (picked.tv && seasons.isNotEmpty()) {
                    CapsLabel("Which episode")
                    Row(Modifier.fillMaxWidth().padding(bottom = Space.xs), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        Text("Season", Modifier.weight(1f), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("Episode", Modifier.weight(1f), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        val sIdx = seasons.indexOfFirst { it.n == season }.coerceAtLeast(0)
                        Wheel(seasons.size, sIdx, { i -> seasons.getOrNull(i)?.let { if (it.n != season) { season = it.n; episode = 1 } } }, Modifier.weight(1f)) { i ->
                            seasons[i].n.let { n -> if (n == 0) "Extra" else n.toString() }
                        }
                        val count = episodes.size.takeIf { it > 0 } ?: seasons.getOrNull(sIdx)?.episodes ?: 1
                        Wheel(count, (episode - 1).coerceIn(0, count - 1), { episode = it + 1 }, Modifier.weight(1f)) { (it + 1).toString() }
                    }
                    episodes.firstOrNull { it.n == episode }?.name?.takeIf { it.isNotBlank() }?.let { Caption(it) }
                }
            } else {
                SearchField(title, { title = it; film = null }, "A movie or a show")
                // Pick the right movie as you type.
                AnimatedVisibility(films.isNotEmpty(), enter = expandVertically(expandFrom = Alignment.Top) + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                    GroupCard(Modifier.padding(top = Space.s)) {
                        films.forEach { f ->
                            // The poster, so the right film is plain at a glance.
                            Row(
                                Modifier.fillMaxWidth().groupGap().clickable {
                                    film = f; title = f.title; year = f.year.takeIf { it > 0 }?.toString().orEmpty(); films = emptyList()
                                }.padding(horizontal = Space.m, vertical = Space.s),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Poster(f.poster, Modifier.width(40.dp).height(60.dp))
                                Spacer(Modifier.width(Space.l))
                                Column(Modifier.weight(1f)) {
                                    Text(f.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2)
                                    val sub = listOfNotNull("Series".takeIf { f.tv }, f.year.takeIf { it > 0 }?.toString()).joinToString(" · ")
                                    if (sub.isNotBlank()) Text(sub, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
                when {
                    tmdbProblem != null -> Caption(tmdbProblem!!)
                    tmdbKey.isBlank() && title.trim().length >= 2 && films.isEmpty() -> Caption("Nothing found yet. Keep typing, or start with this name.")
                }
            }
            CapsLabel("Where is it playing")
            ChoiceCards(
                listOf(Movies.PHONE, Movies.LISTEN, Movies.CLOCK), mode,
                label = { when (it) { Movies.PHONE -> "On this phone, or cast"; Movies.LISTEN -> "On a TV: listen"; else -> "On a TV: use a clock" } },
                onPick = { p ->
                    when {
                        p == Movies.PHONE && !access -> MediaNow.openAccessSettings(ctx)
                        p == Movies.PHONE && playing == null -> {}
                        p == Movies.LISTEN && !canHear -> {}
                        else -> mode = p
                    }
                },
                icon = { when (it) { Movies.PHONE -> Icons.Rounded.PhoneAndroid; Movies.LISTEN -> Icons.Rounded.Mic; else -> Icons.Rounded.Timer } },
                subtitle = {
                    when (it) {
                        Movies.PHONE -> when { !access -> "Tap to let the app see what plays"; site -> "Playing in ${playing!!.appName}"; playing != null -> "${playing.appName}: ${playing.title.ifBlank { "playing" }}"; else -> "Play the movie first, then come back" }
                        Movies.LISTEN -> if (canHear) "Listens a few seconds now and then to keep the words in time" else "Needs a transcript service in Settings › AI"
                        else -> "Start it with the movie. Pause it when you pause."
                    }
                },
            )
            // A player that tells no place (a site, a casting app) needs the time too.
            AnimatedVisibility(mode != Movies.PHONE || playing?.givesPlace == false, enter = expandVertically(expandFrom = Alignment.Top) + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                Column {
                    CapsLabel("Time in the movie now")
                    GroupCard {
                        ListRow(
                            Icons.Rounded.Timer,
                            atSec?.let { movieTime(it) } ?: if (mode == Movies.LISTEN) "Not known: found from what it hears" else "0:00, it starts now",
                        ) { timing = true }
                    }
                }
            }
            Spacer(Modifier.height(Space.xl))
            PillButton("Start", onClick = ::start, enabled = mode != Movies.PHONE || playing != null)
            Caption("Tap Mark quote when you hear a line you like.")
        }
    }
    if (keyDialog) KeyDialog(MovieKey.TMDB, onDismiss = { keyDialog = false })
    if (guideOpen) info?.let { GuideSheet(it) { guideOpen = false } }
    if (timing) TimeSheet("Time in the movie now", atSec ?: 0.0, onDismiss = { timing = false }, onSave = { atSec = it }, caption = "Look at the player's time, then turn the wheels to match.")
}

@Composable
private fun ModeRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, hint: String, picked: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    ListRow(
        title, hint, icon,
        titleColor = if (!enabled) scheme.onSurface.copy(alpha = 0.45f) else if (picked) scheme.primary else Color.Unspecified,
        onClick = if (enabled) onClick else null,
        trailing = { androidx.compose.material3.RadioButton(selected = picked, onClick = if (enabled) onClick else null, enabled = enabled) },
    )
}

/** Settings › Movie quotes: the Mark quote button, where notes go (yours and Reel's), and where films and subtitles come from. */
@Composable
fun MovieSettingsPage(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val st = Movies.store(ctx)
    val s by st.settings.collectAsState()
    val resumed = rememberResumeCount()
    val access = remember(resumed) { MediaNow.accessGranted(ctx) }
    LaunchedEffect(s.suggest, access) { if (s.suggest && access) MediaNow.wake(ctx) }
    var keySheet by remember { mutableStateOf<MovieKey?>(null) }
    var account by remember { mutableStateOf(false) }
    var players by remember { mutableStateOf(false) }
    var langDialog by remember { mutableStateOf(false) }
    var folderDialog by remember { mutableStateOf(false) }
    var nameDialog by remember { mutableStateOf(false) }
    var reelDialog by remember { mutableStateOf<Pair<String, String>?>(null) }
    var said by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { if (s.tmdbKey.isBlank()) withContext(Dispatchers.IO) { ReelLink.adoptKey(ctx) } }
    val host = ctx.applicationContext as app.obsi.core.ObsiHost
    val vault = host.settings.value
    val reel by produceState<app.obsi.core.movie.ReelLibrary.Folders?>(null, resumed, s.reelAsk) {
        value = withContext(Dispatchers.IO) { runCatching { app.obsi.core.movie.ReelLibrary.folders(ctx) }.getOrNull() }
    }
    val keys = remember(s, resumed) { SubtitleSources.keys(ctx) }
    fun keyState(mine: String, builtIn: String) = when {
        mine.isNotBlank() -> "Your key"
        SubtitleSources.hasBuiltIn(ctx, builtIn) -> "Built in"
        else -> "Not set"
    }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        BackRow("Movie quotes", onBack)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = Space.xxl)) {
            item {
                Section("Mark quote button", footer = "With access, Mark quote shows up by itself while another app plays a movie, and goes away when it stops.") {
                    ListRow(
                        "See what other apps play", if (access) "On" else "Off. Tap to turn on Notification access.", Icons.Rounded.NotificationsActive,
                        onClick = { MediaNow.openAccessSettings(ctx) },
                    )
                    ListRow("Offer Mark quote", "When another app plays a movie", Icons.Rounded.FormatQuote, onClick = { st.setSettings { it.copy(suggest = !it.suggest) } },
                        trailing = { Switch(s.suggest, { v -> st.setSettings { it.copy(suggest = v) } }) })
                    val picked = remember(s.players) { MediaNow.players(s) }
                    val names = remember(picked) { picked.mapNotNull { pkg -> runCatching { ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrNull() }.sorted() }
                    ListRow(
                        "Apps it watches",
                        when (names.size) { 0 -> if (s.players == null) "The usual video apps" else "None picked"; 1 -> names[0]; 2 -> names.joinToString(" and "); else -> "${names[0]}, ${names[1]} and ${names.size - 2} more" },
                        Icons.Rounded.PhoneAndroid, onClick = { players = true },
                    )
                    if (Build.VERSION.SDK_INT >= 33) ListRow(Icons.Rounded.Widgets, "Add to Quick Settings", subtitle = "Mark quote from the top of the screen") {
                        val sbm = ctx.getSystemService(StatusBarManager::class.java)
                        runCatching {
                            sbm.requestAddTileService(
                                ComponentName(ctx, MarkTile::class.java), "Mark quote",
                                AndroidIcon.createWithResource(ctx, app.obsi.core.R.drawable.obsi_ic_quote), ctx.mainExecutor,
                            ) {}
                        }
                    }
                }
            }
            item {
                val root = app.obsi.core.obsidian.ObsiFolder.of(vault)
                val sample = remember(s.noteName) {
                    app.obsi.core.movie.MovieNote.fileName(Movie(id = "", title = "The Fall Guy", year = 2024, startedAt = 0), s.noteName)
                }
                Section("Notes", footer = "Quote notes go in your Obsi folder. Reel's folders change in Reel too, the next time Obsidian opens.") {
                    ListRow("Quote notes folder", "$root/${s.noteFolder.ifBlank { "Movies" }}", Icons.Rounded.Folder, onClick = { folderDialog = true })
                    ListRow("Note name", "$sample.md", Icons.Rounded.Title, onClick = { nameDialog = true })
                    val r = reel
                    if (r != null) {
                        ListRow("Reel films folder", r.films, Icons.Rounded.Movie, onClick = { reelDialog = "filmFolder" to r.films })
                        ListRow("Reel series folder", r.series, Icons.Rounded.Tv, onClick = { reelDialog = "seriesFolder" to r.series })
                        ListRow("Reel posters folder", r.posters, Icons.Rounded.Image, onClick = { reelDialog = "posterFolder" to r.posters })
                    }
                    if (s.reelAsk.isNotEmpty()) ListRow("Waiting for Reel", "Open Obsidian to finish the change.", Icons.Rounded.Sync)
                }
            }
            item {
                Section(
                    "Films and subtitles",
                    footer = "Films are found without a key. Subtitles need one free key: Wyzie Subs is tried first, then OpenSubtitles. Without subtitles, the app listens instead.",
                ) {
                    ListRow("TMDB", "Posters, cast and search · " + keyState(Secrets.open(s.tmdbKey), "obsi_tmdb_key"), Icons.Rounded.Key, onClick = { keySheet = MovieKey.TMDB })
                    ListRow("Wyzie Subs", "1,000 a day · " + keyState(Secrets.open(s.wyzieKey), "obsi_wyzie_key"), Icons.Rounded.Key, onClick = { keySheet = MovieKey.WYZIE })
                    ListRow("OpenSubtitles", "5 a day, 20 signed in · " + keyState(Secrets.open(s.apiKey), "obsi_os_key"), Icons.Rounded.Key, onClick = { keySheet = MovieKey.OPEN })
                    if (keys.open.isNotBlank()) ListRow("OpenSubtitles account", if (s.osUser.isBlank()) "Not signed in" else s.osUser, Icons.Rounded.Person, onClick = { account = true })
                    ListRow("Subtitle language", s.lang, Icons.Rounded.Language, onClick = { langDialog = true })
                }
            }
            item {
                Caption(
                    "Film facts and pictures come from TMDB. This app uses the TMDB API but is not endorsed or certified by TMDB. Episode lists without a key come from TVmaze.",
                    Modifier.padding(horizontal = Space.gutter + Space.xs, vertical = Space.l),
                )
            }
        }
    }
    keySheet?.let { KeySheet(it, onDismiss = { keySheet = null }) }
    if (account) AccountSheet(onDismiss = { account = false })
    if (players) PlayersSheet(onDismiss = { players = false })
    if (langDialog) TextDialog(
        "Subtitle language", s.lang, onDone = { v -> v.trim().lowercase().takeIf { it.length in 2..7 }?.let { l -> st.setSettings { it.copy(lang = l) } } },
        onDismiss = { langDialog = false }, help = "A language code, like en, es or pt-br.",
    )
    if (folderDialog) TextDialog(
        "Quote notes folder", s.noteFolder, onDone = { v ->
            val clean = v.trim().trim('/').filter { it !in "\\:*?\"<>|" }.ifBlank { "Movies" }
            st.setSettings { it.copy(noteFolder = clean) }
        },
        onDismiss = { folderDialog = false }, help = "A folder inside ${app.obsi.core.obsidian.ObsiFolder.of(vault)}. New notes go there.",
    )
    if (nameDialog) TextDialog(
        "Note name", s.noteName, onDone = { v -> st.setSettings { it.copy(noteName = v.trim()) } },
        onDismiss = { nameDialog = false },
        help = "Use {title}, {year}, {season}, {episode} and {episode_title}. Leave it empty for \"Title (2024)\". New notes get this name; a note made already keeps its own, and you can rename it in Obsidian.",
    )
    reelDialog?.let { (k, now) ->
        TextDialog(
            when (k) { "filmFolder" -> "Reel films folder"; "seriesFolder" -> "Reel series folder"; else -> "Reel posters folder" }, now,
            onDone = { v ->
                val clean = v.trim().trim('/')
                if (clean.isNotBlank() && clean != now) said = MovieMarker.writeReelSettings(ctx, mapOf(k to clean)) ?: "Reel changes it the next time Obsidian opens."
            },
            onDismiss = { reelDialog = null }, help = "A folder in your vault. Reel uses it from the next time Obsidian opens.",
        )
    }
    said?.let { msg -> LaunchedEffect(msg) { android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_SHORT).show(); said = null } }
}
