@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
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
import app.obsi.core.movie.MovieTitle
import app.obsi.core.movie.Movies
import app.obsi.core.movie.OpenSubtitles
import app.obsi.core.movie.QuoteFinder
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

/** Every movie you marked quotes in. */
@Composable
fun MoviesScreen(onBack: () -> Unit, onOpen: (String) -> Unit, onStart: () -> Unit) {
    val ctx = LocalContext.current
    val movies by Movies.store(ctx).movies.collectAsState()
    val list = movies.sortedByDescending { maxOf(it.startedAt, it.updatedAt) }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        BackRow("Movies", onBack, subtitle = if (list.isEmpty()) null else "${list.size} " + if (list.size == 1) "movie" else "movies")
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
            item {
                Section("Watch") {
                    AddRow("Mark quotes in a movie", onStart)
                }
            }
            if (list.isNotEmpty()) item { SectionLabel("Watched", Modifier.padding(start = 28.dp, top = 12.dp, bottom = 4.dp)) }
            items(list, key = { it.id }) { m ->
                Surface(
                    onClick = { onOpen(m.id) }, shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                ) {
                    Row(Modifier.padding(horizontal = 18.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Movie, null, tint = if (m.active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(m.label, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(movieLine(m), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

private fun movieLine(m: Movie): String {
    val parts = ArrayList<String>()
    if (m.active) parts += "Watching now"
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

    var finding by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }
    var setTime by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    val cues = remember(m.subs, m.id, movies.size) { MovieMarker.cues(ctx, m.id) }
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
    fun saveNote() = scope.launch(Dispatchers.IO) { MovieMarker.writeNote(ctx, m.id) }

    // While it plays and has words, the movie opens on its words, following along.
    var live by androidx.compose.runtime.saveable.rememberSaveable(m.id) { mutableStateOf(m.active && cues.isNotEmpty()) }
    var wasEmpty by remember(m.id) { mutableStateOf(cues.isEmpty()) }
    LaunchedEffect(cues.isNotEmpty()) { if (cues.isNotEmpty() && wasEmpty && m.active) live = true; wasEmpty = cues.isEmpty() }
    if (live && m.active && cues.isNotEmpty()) {
        Box(Modifier.fillMaxSize()) {
            MovieLive(m, cues, onList = { live = false }, onMark = { MovieMarker.mark(ctx)?.let(::say) })
            androidx.compose.material3.SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 72.dp))
        }
        return
    }

    // The clock moves on screen while it runs.
    var tick by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(m.clockSince, m.active) { while (m.active && m.clockSince > 0) { delay(1000); tick = System.currentTimeMillis() } }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            SheetHeader(
                m.label, movieLine(m), onBack = onBack, modifier = Modifier.padding(end = 4.dp),
                trailing = { IconButton(onClick = { confirmRemove = true }) { Icon(Icons.Rounded.DeleteOutline, "Remove movie") } },
            )
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 40.dp)) {
                if (m.active) item("now") {
                    Surface(shape = RoundedCornerShape(26.dp), color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(
                                when (m.mode) {
                                    Movies.PHONE -> "Following ${m.playerName.ifBlank { "the player" }}."
                                    Movies.LISTEN -> if (m.clockKnown) "Listening. At ${movieTime(MovieClock.now(m, tick))}." else "Listening for the last 30 seconds."
                                    else -> (if (m.clockSince > 0) "Clock at " else "Clock paused at ") + movieTime(MovieClock.now(m, tick))
                                },
                                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                            Button(onClick = { MovieMarker.mark(ctx)?.let(::say) }, modifier = Modifier.fillMaxWidth().height(56.dp)) {
                                Icon(Icons.Rounded.FormatQuote, null); Spacer(Modifier.width(8.dp)); Text("Mark quote")
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (m.mode == Movies.CLOCK) {
                                    FilledTonalButton(onClick = { if (m.clockSince > 0) MovieMarker.pause(ctx, m.id) else MovieMarker.resume(ctx, m.id) }) {
                                        Text(if (m.clockSince > 0) "Pause" else "Play")
                                    }
                                }
                                if (m.mode != Movies.PHONE) TextButton(onClick = { setTime = true }) { Text("Set time") }
                                if (cues.isNotEmpty()) TextButton(onClick = { live = true }) { Text("Follow the words") }
                                Spacer(Modifier.weight(1f))
                                TextButton(onClick = { MovieMarker.end(ctx, m.id) }) { Text("End") }
                            }
                        }
                    }
                }

                item("subs") {
                    Section("Subtitles", footer = if (m.subs.isBlank()) "The words of each mark come from the subtitles." else null) {
                        if (m.subs.isBlank()) {
                            ListRow(Icons.Rounded.Search, "Find subtitles") { finding = true }
                            ListRow(Icons.Rounded.FolderOpen, "Pick a file") { pick.launch(arrayOf("*/*")) }
                        } else {
                            ListRow(m.subs, "${cues.size} lines", Icons.Rounded.Description, onClick = { finding = true })
                            ListRow(
                                "Line up", if (m.shiftSec == 0.0) "Words match the movie" else "Words move ${"%+.1f".format(m.shiftSec)} s",
                                Icons.Rounded.Timer,
                                trailing = {
                                    TextButton(onClick = { st.edit(m.id) { it.copy(shiftSec = it.shiftSec - 1) } }) { Text("−1 s") }
                                    TextButton(onClick = { st.edit(m.id) { it.copy(shiftSec = it.shiftSec + 1) } }) { Text("+1 s") }
                                },
                            )
                            ListRow(Icons.Rounded.FolderOpen, "Pick another file") { pick.launch(arrayOf("*/*")) }
                        }
                    }
                }

                val open = m.marks.filter { !it.done }.sortedBy { if (it.placed) it.posSec else Double.MAX_VALUE }
                if (open.isNotEmpty()) item("marks-label") { SectionLabel("Marks", Modifier.padding(start = 28.dp, top = 12.dp, bottom = 4.dp)) }
                items(open, key = { it.id }) { k ->
                    MarkCard(m, k, cues, onSave = { h, foundEnd ->
                        st.edit(m.id) { x -> x.copy(quotes = x.quotes + h, marks = x.marks.map { if (it.id == k.id) it.copy(done = true) else it }) }
                        saveNote()
                        if (foundEnd != null && MovieMarker.lineUp(ctx, m.id, k, foundEnd)) say("The clock moved to match the movie.")
                    }, onDrop = { st.editMark(m.id, k.id) { it.copy(done = true) } })
                }

                if (m.quotes.isNotEmpty()) item("quotes-label") { SectionLabel("Quotes", Modifier.padding(start = 28.dp, top = 12.dp, bottom = 4.dp)) }
                items(m.quotes.sortedBy { quoteOrder(it.startSec) }, key = { "q" + it.id }) { h ->
                    QuoteRow(h, onNote = { note -> st.edit(m.id) { x -> x.copy(quotes = x.quotes.map { if (it.id == h.id) it.copy(note = note) else it }) }; saveNote() }) {
                        st.edit(m.id) { x -> x.copy(quotes = x.quotes.filterNot { it.id == h.id }) }
                        saveNote()
                    }
                }
                if (m.quotes.isNotEmpty()) item("note") {
                    val s = (ctx.applicationContext as app.obsi.core.ObsiHost).settings.value
                    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (VaultNotes.hasVault(s)) {
                            FilledTonalButton(onClick = {
                                scope.launch {
                                    val err = withContext(Dispatchers.IO) { MovieMarker.writeNote(ctx, m.id) }
                                    if (err != null) say(err) else {
                                        val path = st.get(m.id)?.notePath.orEmpty()
                                        if (!Sender.openNote(ctx, VaultNotes.vaultName(s), path)) say("Obsidian is not installed.")
                                    }
                                }
                            }) { Text("Open note in Obsidian") }
                        } else FilledTonalButton(onClick = {
                            val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(m.startedAt))
                            Sender.copy(ctx, MovieNote.markdown(m, day)); say("Copied the note.")
                        }) { Text("Copy note") }
                    }
                }
                if (!m.active && m.marks.isEmpty() && m.quotes.isEmpty()) item("empty") {
                    Text("No marks in this movie.", Modifier.padding(28.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        androidx.compose.material3.SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
    }

    if (finding) SubtitleSheet(m, onDismiss = { finding = false }, onDone = { say(it); finding = false })
    if (setTime) TextDialog(
        "Where is the movie now?", movieTime(MovieClock.now(m)),
        onDone = { t -> parseMovieTime(t)?.let { MovieMarker.setClock(ctx, m.id, it) } ?: say("Write it like 1:12:40.") },
        onDismiss = { setTime = false }, help = "Hours, minutes and seconds, like 1:12:40.",
    )
    if (rename) TextDialog("Name", m.title, onDone = { t -> if (t.isNotBlank()) st.edit(m.id) { it.copy(title = t.trim()) } }, onDismiss = { rename = false })
    if (confirmRemove) AlertDialog(
        onDismissRequest = { confirmRemove = false },
        title = { Text("Remove this movie?") },
        text = { Text("Its marks and quotes leave the app. Its note in your vault stays.") },
        confirmButton = { TextButton(onClick = { confirmRemove = false; if (m.active) MovieMarker.end(ctx, m.id); st.remove(m.id) }) { Text("Remove") } },
        dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Keep it") } },
    )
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
    Surface(shape = RoundedCornerShape(22.dp), color = scheme.surfaceContainer, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp)) {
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
                    TextButton(onClick = { searching = true }) { Icon(Icons.Rounded.Search, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Find words") }
                }
                IconButton(onClick = onDrop) { Icon(Icons.Rounded.Close, "Put away") }
            }
            if (searching) {
                if (nothingNear) Text("No line near this time. Type a few words you remember.", Modifier.padding(horizontal = 18.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                else if (!k.placed) Text("Type a few words you remember.", Modifier.padding(horizontal = 18.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                OutlinedTextField(
                    query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    singleLine = true, shape = RoundedCornerShape(16.dp),
                    placeholder = { Text("A few words you remember") },
                    leadingIcon = { Icon(Icons.Rounded.Search, null) },
                    trailingIcon = { IconButton(onClick = { searching = false }) { Icon(Icons.Rounded.Close, "Close search") } },
                )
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
                        TextButton(onClick = { more = (more.first + 30) to more.second }) { Text("Show earlier") }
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
                    TextButton(onClick = { more = more.first to (more.second + 30) }, modifier = Modifier.padding(start = 8.dp)) { Text("Show later") }
                    AnimatedVisibility(sel != null, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 16.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            ColorDots(color, Modifier.weight(1f)) { color = it }
                            Button(onClick = {
                                sel?.let { (a, b) ->
                                    val endAt = lines[b].first + (cues.firstOrNull { it.start + m.shiftSec == lines[b].first }?.dur ?: 0.0)
                                    onSave(MovieNote.quote(lines, a, b, color).let { q -> q.copy(endSec = maxOf(q.endSec, endAt)) }, if (found) endAt else null)
                                }
                            }) { Text("Save quote") }
                        }
                    }
                }
                cues.isNotEmpty() && !writing -> {
                    TextButton(onClick = { writing = true; searching = false }, modifier = Modifier.padding(start = 8.dp)) { Text("Write it instead") }
                }
                else -> {
                    Text(
                        if (k.heard.isNotBlank()) "Heard near this mark. Fix the words, then save." else if (cues.isEmpty()) "Add subtitles to see the words here, or write the quote." else "Write the quote.",
                        Modifier.padding(horizontal = 18.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        typed, { typed = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                        minLines = 2, shape = RoundedCornerShape(16.dp), placeholder = { Text("The quote") },
                    )
                    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        ColorDots(color, Modifier.weight(1f)) { color = it }
                        Button(enabled = typed.isNotBlank(), onClick = {
                            val at = centre ?: -1.0 // -1: no known time
                            onSave(Highlight(id = Movies.newId(), startSec = at, endSec = at, text = typed.trim(), color = color, createdAt = System.currentTimeMillis()), null)
                        }) { Text("Save quote") }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuoteRow(h: Highlight, onNote: (String) -> Unit, onRemove: () -> Unit) {
    var editing by remember { mutableStateOf(false) }
    Surface(onClick = { editing = true }, shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 12.dp)) {
            Box(Modifier.padding(top = 6.dp).size(10.dp).clip(RoundedCornerShape(5.dp)).background(Color(HighlightColors.getOrElse(h.color) { HighlightColors[0] }.ui)))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(h.text, style = MaterialTheme.typography.bodyLarge)
                if (h.startSec >= 0) Text(movieTime(h.startSec), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (h.note.isNotBlank()) Text(h.note, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = onRemove) { Icon(Icons.Rounded.Close, "Remove quote") }
        }
    }
    if (editing) TextDialog("Note", h.note, onDone = onNote, onDismiss = { editing = false }, lines = 3)
}

/** Finds subtitles on OpenSubtitles for the movie, by its name and year. */
@Composable
private fun SubtitleSheet(m: Movie, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    val ctx = LocalContext.current
    val st = Movies.store(ctx)
    val settings by st.settings.collectAsState()
    val key = Secrets.open(settings.apiKey)
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf(m.title) }
    var year by remember { mutableStateOf(if (m.year > 0) m.year.toString() else "") }
    var hits by remember { mutableStateOf<List<OpenSubtitles.Hit>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var keyDialog by remember { mutableStateOf(false) }

    fun search() {
        if (key.isBlank()) { keyDialog = true; return }
        busy = true; error = null
        scope.launch {
            try { hits = OpenSubtitles(key).search(query, year.toIntOrNull() ?: 0, settings.lang) ; if (hits.isNullOrEmpty()) error = "No subtitles found. Try the name without the year." }
            catch (e: OpenSubtitles.Problem) { error = e.message }
            busy = false
        }
    }
    LaunchedEffect(Unit) { if (key.isNotBlank()) search() }

    SmoothSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(Modifier.imePadding().navigationBarsPadding().padding(horizontal = 20.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SheetHeader("Find subtitles", "From OpenSubtitles")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(query, { query = it }, Modifier.weight(1f), singleLine = true, shape = RoundedCornerShape(16.dp), label = { Text("Name") })
                OutlinedTextField(year, { year = it.filter(Char::isDigit).take(4) }, Modifier.width(96.dp), singleLine = true, shape = RoundedCornerShape(16.dp), label = { Text("Year") })
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = ::search, enabled = !busy && query.isNotBlank()) { Text("Search") }
                if (key.isBlank()) TextButton(onClick = { keyDialog = true }) { Text("Add your key") }
            }
            if (busy) Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { LoadingIndicator() }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            hits?.takeIf { it.isNotEmpty() }?.let { list ->
                LazyColumn(Modifier.fillMaxWidth().height(360.dp)) {
                    items(list, key = { it.fileId }) { h ->
                        ListRow(
                            h.title.ifBlank { h.release } + if (h.year > 0) " (${h.year})" else "",
                            h.release + " · " + h.downloads + " downloads",
                            onClick = {
                                busy = true; error = null
                                scope.launch {
                                    try {
                                        val text = OpenSubtitles(key).download(h.fileId)
                                        val ok = withContext(Dispatchers.IO) { MovieMarker.setSubs(ctx, m.id, text, "OpenSubtitles · " + h.release.take(60)) }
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
    if (keyDialog) KeyDialog(onDismiss = { keyDialog = false })
}

@Composable
private fun KeyDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val st = Movies.store(ctx)
    TextDialog(
        "OpenSubtitles key", Secrets.open(st.settings.value.apiKey),
        onDone = { k -> st.setSettings { it.copy(apiKey = Secrets.seal(k.trim())) } },
        onDismiss = onDismiss, mono = true,
        help = "Make a free key at opensubtitles.com › API consumers, then paste it here.",
    )
}

/** Starts a movie: its name, and where it plays, which says how marks find their place. */
@Composable
fun MovieStartSheet(onDismiss: () -> Unit, onStarted: (String) -> Unit) {
    val ctx = LocalContext.current
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val resumed = rememberResumeCount()
    val access = remember(resumed) { MediaNow.accessGranted(ctx) }
    val playing = remember(resumed, access) { if (access) MediaNow.movie(ctx) else null }
    val canHear = remember(resumed) { Hearing.ready(ctx) }
    val guess = playing?.let { MovieTitle.clean(it.title.ifBlank { it.appName }) }
    var title by remember(guess) { mutableStateOf(guess?.first.orEmpty()) }
    var year by remember(guess) { mutableStateOf(guess?.second?.takeIf { it > 0 }?.toString().orEmpty()) }
    var at by remember { mutableStateOf("") }
    var mode by remember(playing, canHear) { mutableStateOf(if (playing != null) Movies.PHONE else if (canHear) Movies.LISTEN else Movies.CLOCK) }
    var waitMode by remember { mutableStateOf<String?>(null) }

    fun go(chosen: String) {
        val (t, y) = if (title.isBlank()) MovieTitle.clean(playing?.title.orEmpty().ifBlank { "Movie" }) else title.trim() to (year.toIntOrNull() ?: 0)
        val m = MovieMarker.start(ctx, t, y, chosen, if (chosen == Movies.PHONE) playing else null, parseMovieTime(at))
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
        Column(Modifier.imePadding().navigationBarsPadding().padding(horizontal = 20.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SheetHeader("Mark quotes in a movie", "Tap Mark quote when you hear a line you like.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(title, { title = it }, Modifier.weight(1f), singleLine = true, shape = RoundedCornerShape(16.dp), label = { Text("Movie") })
                OutlinedTextField(year, { year = it.filter(Char::isDigit).take(4) }, Modifier.width(96.dp), singleLine = true, shape = RoundedCornerShape(16.dp), label = { Text("Year") })
            }
            SectionLabel("Where is it playing?", Modifier.padding(top = 4.dp))
            GroupCard {
                ModeRow(
                    Icons.Rounded.PhoneAndroid, "On this phone, or cast from it",
                    when { !access -> "Tap to let the app see what plays"; playing != null -> "${playing.appName}: ${playing.title.ifBlank { "playing" }}"; else -> "Play the movie first, then come back" },
                    picked = mode == Movies.PHONE, enabled = true,
                ) { if (!access) MediaNow.openAccessSettings(ctx) else if (playing != null) mode = Movies.PHONE }
                RowDivider()
                ModeRow(
                    Icons.Rounded.Mic, "On a TV: listen for the line",
                    if (canHear) "Keeps the last 30 seconds of sound. It is sent only when you tap Mark quote." else "Needs a transcript service in Settings › AI",
                    picked = mode == Movies.LISTEN, enabled = canHear,
                ) { mode = Movies.LISTEN }
                RowDivider()
                ModeRow(Icons.Rounded.Timer, "On a TV: use a clock", "Start it with the movie. Pause it when you pause.", picked = mode == Movies.CLOCK, enabled = true) { mode = Movies.CLOCK }
            }
            AnimatedVisibility(mode != Movies.PHONE, enter = expandVertically(expandFrom = Alignment.Top) + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                OutlinedTextField(
                    at, { at = it.filter { c -> c.isDigit() || c == ':' }.take(8) }, Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(16.dp),
                    label = { Text("Movie time now") },
                    placeholder = { Text(if (mode == Movies.CLOCK) "0:00 (it starts now)" else "Leave empty if you do not know") },
                )
            }
            Button(onClick = ::start, enabled = mode != Movies.PHONE || playing != null, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text("Start") }
        }
    }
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

/** Settings › Movie quotes. */
@Composable
fun MovieSettingsPage(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val st = Movies.store(ctx)
    val s by st.settings.collectAsState()
    val resumed = rememberResumeCount()
    val access = remember(resumed) { MediaNow.accessGranted(ctx) }
    var keyDialog by remember { mutableStateOf(false) }
    var langDialog by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        BackRow("Movie quotes", onBack)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
            item {
                Section("Mark quote button", footer = "With access, Mark quote shows up by itself while another app plays a movie, and goes away when it stops.") {
                    ListRow(
                        "See what other apps play", if (access) "On" else "Off. Tap to turn on Notification access.", Icons.Rounded.NotificationsActive,
                        onClick = { MediaNow.openAccessSettings(ctx) },
                    )
                    ListRow("Offer Mark quote", "When another app plays a movie", Icons.Rounded.FormatQuote, onClick = { st.setSettings { it.copy(suggest = !it.suggest) } },
                        trailing = { Switch(s.suggest, { v -> st.setSettings { it.copy(suggest = v) } }) })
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
                Section("Subtitles") {
                    ListRow("OpenSubtitles key", if (s.apiKey.isBlank()) "Not set" else "Set", Icons.Rounded.Key, onClick = { keyDialog = true })
                    ListRow("Get a free key", "opensubtitles.com › API consumers", Icons.Rounded.Search, onClick = {
                        runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(OpenSubtitles.KEY_PAGE)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    })
                    ListRow("Language", s.lang, Icons.Rounded.Language, onClick = { langDialog = true })
                }
            }
        }
    }
    if (keyDialog) KeyDialog(onDismiss = { keyDialog = false })
    if (langDialog) TextDialog(
        "Subtitle language", s.lang, onDone = { v -> v.trim().lowercase().takeIf { it.length in 2..7 }?.let { l -> st.setSettings { it.copy(lang = l) } } },
        onDismiss = { langDialog = false }, help = "A language code, like en, es or pt-br.",
    )
}
