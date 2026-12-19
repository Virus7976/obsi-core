@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.obsi.core.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FormatQuote
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.obsi.core.data.Omni
import app.obsi.core.movie.FilmInfo
import app.obsi.core.movie.Movie
import app.obsi.core.movie.MovieMarker
import app.obsi.core.movie.MovieShelf
import app.obsi.core.movie.Movies
import app.obsi.core.movie.ReelLibrary
import app.obsi.core.obsidian.Sender
import app.obsi.core.obsidian.VaultNotes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun stars(r: Double): String = if (r <= 0) "" else "★ " + if (r % 1.0 == 0.0) r.toInt().toString() else r.toString()

private fun prettyDay(iso: String): String = runCatching {
    val d = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse(iso)!!
    java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.getDefault()).format(d)
}.getOrDefault(iso)

/**
 * Every movie and series: Reel's library and the movies marked here, as one shelf of posters. Search
 * finds any of them; the tabs split what you watched, what you want to, series, and where you kept quotes.
 */
@Composable
fun MoviesScreen(onBack: () -> Unit, onOpen: (String) -> Unit, onStart: () -> Unit) {
    val ctx = LocalContext.current
    val movies by Movies.store(ctx).movies.collectAsState()
    val reel by ReelLibrary.titles.collectAsState()
    val wants by Movies.store(ctx).wants.collectAsState()
    val dropped by Movies.store(ctx).dropped.collectAsState()
    val settings by Movies.store(ctx).settings.collectAsState()
    val hasKey = settings.tmdbKey.isNotBlank()
    val busy by ReelLibrary.busy.collectAsState()
    LaunchedEffect(Unit) { ReelLibrary.load(ctx); ReelLibrary.refresh(ctx) }  // load reads the kept list; refresh reads changed notes
    val shelf = remember(reel, movies, wants, dropped) { MovieShelf.sort(MovieShelf.build(reel, movies, wants, dropped)) }
    var tab by rememberSaveable { mutableStateOf(MovieShelf.Tab.WATCHED) }
    var query by rememberSaveable { mutableStateOf("") }
    var openKey by rememberSaveable { mutableStateOf<String?>(null) }
    var startWith by remember { mutableStateOf<FilmInfo?>(null) }
    var starting by remember { mutableStateOf(false) }
    var keyDialog by remember { mutableStateOf(false) }
    // A film from Discover or search that is not on the shelf. Once added, its shelf item takes over.
    var found by remember { mutableStateOf<FilmInfo?>(null) }

    val open = openKey?.let { k -> shelf.firstOrNull { it.key == k } }
        ?: found?.let { f -> shelf.firstOrNull { it.tmdbId == f.tmdbId } ?: MovieShelf.found(f) }
    if (open != null) {
        BackHandler { openKey = null; found = null }
        ShelfPage(open, onBack = { openKey = null; found = null }, onOpenMovie = onOpen, onMarkQuotes = { startWith = it; starting = true })
    } else Column(Modifier.fillMaxSize().statusBarsPadding()) {
        val watched = shelf.count { it.on(MovieShelf.Tab.WATCHED) }
        BackRow("Movies", onBack, subtitle = if (shelf.isEmpty()) null else "$watched watched")
        OutlinedTextField(
            query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), singleLine = true,
            shape = RoundedCornerShape(16.dp), leadingIcon = { Icon(Icons.Rounded.Search, null) }, placeholder = { Text("Find a movie") },
        )
        val q = query.trim()
        val shown = if (q.isEmpty()) shelf.filter { it.on(tab) }
        else shelf.mapNotNull { i -> Omni.fuzzy(i.title, q)?.let { i to it.score } }.sortedByDescending { it.second }.map { it.first }
        // Films not on your shelf yet, from TMDB, as you type.
        var online by remember { mutableStateOf<List<app.obsi.core.movie.Tmdb.Film>>(emptyList()) }
        LaunchedEffect(q, hasKey) {
            online = emptyList()
            if (q.length < 2 || !hasKey) return@LaunchedEffect
            kotlinx.coroutines.delay(400)
            val have = shelf.map { it.tmdbId }.toSet()
            online = runCatching { app.obsi.core.movie.Tmdb(app.obsi.core.data.Secrets.open(settings.tmdbKey)).search(q) }.getOrDefault(emptyList()).filter { it.id !in have }.take(12)
        }
        // Discover: rows of films for you.
        var rows by remember { mutableStateOf<List<app.obsi.core.movie.MovieDiscover.Row>?>(null) }
        LaunchedEffect(tab == MovieShelf.Tab.DISCOVER && q.isEmpty(), hasKey) {
            if (tab == MovieShelf.Tab.DISCOVER && hasKey) rows = app.obsi.core.movie.MovieDiscover.rows(ctx, shelf)
        }
        if (q.isEmpty()) LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 6.dp)) {
            items(MovieShelf.Tab.entries.toList()) { t ->
                val n = shelf.count { it.on(t) }
                if (t == MovieShelf.Tab.DISCOVER) FilterChip(selected = tab == t, onClick = { tab = t }, label = { Text(t.label) })
                else if (n > 0 || t == MovieShelf.Tab.WATCHED) FilterChip(selected = tab == t, onClick = { tab = t }, label = { Text("${t.label} · $n") })
            }
        }
        if (busy && shelf.isEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
        LazyVerticalGrid(
            GridCells.Adaptive(108.dp), Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 32.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Surface(onClick = onStart, shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(horizontal = 18.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.FormatQuote, null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
                        Spacer(Modifier.width(12.dp))
                        Text("Mark quotes in a movie", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                }
            }
            if (q.isEmpty() && tab == MovieShelf.Tab.DISCOVER) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    when {
                        !hasKey -> Column(Modifier.padding(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Films for you come from TMDB. It needs a free key.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            FilledTonalButton(onClick = { keyDialog = true }) { Text("Add a TMDB key") }
                        }
                        rows == null -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 16.dp))
                        rows!!.isEmpty() -> Text("Nothing to show. Check the internet.", Modifier.padding(vertical = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        else -> Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
                            rows!!.forEach { r ->
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(r.title, style = MaterialTheme.typography.titleSmall)
                                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        items(r.films, key = { it.id }) { f ->
                                            Box(Modifier.width(104.dp)) { PosterCell(MovieShelf.found(filmOf(f))) { found = filmOf(f) } }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } else if (shown.isEmpty() && online.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                Text(
                    when {
                        q.isNotEmpty() -> "Nothing called that."
                        busy -> "Reading your Reel library…"
                        tab == MovieShelf.Tab.WATCHLIST -> "Nothing on your watchlist."
                        else -> "No movies yet. Mark quotes in one, or add films with Reel in Obsidian."
                    },
                    Modifier.padding(vertical = 24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (!(q.isEmpty() && tab == MovieShelf.Tab.DISCOVER)) items(shown, key = { it.key }) { i -> PosterCell(i) { openKey = i.key } }
            if (q.isNotEmpty() && online.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) { SectionLabel("On TMDB", Modifier.padding(top = 8.dp)) }
                items(online, key = { "o" + it.id }) { f -> PosterCell(MovieShelf.found(filmOf(f))) { found = filmOf(f) } }
            }
        }
    }
    if (keyDialog) KeyDialog(MovieKey.TMDB, onDismiss = { keyDialog = false })
    if (starting) MovieStartSheet(
        onDismiss = { starting = false; startWith = null },
        onStarted = { id -> starting = false; startWith = null; openKey = null; onOpen(id) },
        preset = startWith,
    )
}

private fun filmOf(f: app.obsi.core.movie.Tmdb.Film) = FilmInfo(tmdbId = f.id, title = f.title, year = f.year, poster = f.poster)

@Composable
private fun PosterCell(i: MovieShelf.Item, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Surface(onClick = onClick, shape = RoundedCornerShape(14.dp), color = scheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth().aspectRatio(2f / 3f)) {
            Box {
                if (i.poster.isNotBlank()) Poster(i.poster, Modifier.fillMaxSize())
                else Text(i.title, Modifier.padding(10.dp), style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant)
                if (i.active) Surface(shape = RoundedCornerShape(50), color = scheme.primary, modifier = Modifier.padding(6.dp).align(Alignment.TopStart)) {
                    Text("Now", Modifier.padding(horizontal = 8.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall, color = scheme.onPrimary)
                }
            }
        }
        Text(i.title, style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        val line = listOfNotNull(stars(i.rating).ifBlank { null }, if (i.liked) "♥" else null, if (i.quotes > 0) "${i.quotes} quotes" else null).joinToString("  ")
        if (line.isNotBlank()) Text(line, style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
    }
}

/** One film or series: what it is, its parents guide, your history with it, and its quotes. */
@Composable
private fun ShelfPage(i: MovieShelf.Item, onBack: () -> Unit, onOpenMovie: (String) -> Unit, onMarkQuotes: (FilmInfo?) -> Unit) {
    val ctx = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val base = remember(i) { i.film() }
    var guided by remember(base?.imdbId) { mutableStateOf(base) }
    LaunchedEffect(base?.tmdbId) {
        var f = base ?: return@LaunchedEffect
        // A film from Discover or the watchlist knows little yet: ask TMDB for the rest.
        if (f.imdbId.isBlank() && f.tmdbId > 0) {
            val key = app.obsi.core.data.Secrets.open(Movies.store(ctx).settings.value.tmdbKey)
            if (key.isNotBlank()) runCatching { app.obsi.core.movie.Tmdb(key).details(f.tmdbId) }.getOrNull()?.let { d ->
                f = d.copy(poster = d.poster.ifBlank { f.poster }); guided = f
            }
        }
        if (f.guide.isNotEmpty() || f.imdbId.isBlank()) return@LaunchedEffect
        val g = ReelLibrary.guide(ctx, f.imdbId)
        guided = f.copy(guide = g, guideAt = System.currentTimeMillis())
    }
    var logging by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        SheetHeader(i.title, if (i.isTv) "Series" else null, onBack = onBack, modifier = Modifier.padding(end = 4.dp))
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 40.dp)) {
            guided?.let { f -> item("film") { FilmHeader(f) } }
            item("you") {
                Surface(shape = RoundedCornerShape(22.dp), color = scheme.surfaceContainer, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                when {
                                    i.status == "watchlist" -> "On your watchlist"
                                    i.watchCount > 1 -> "Watched ${i.watchCount} times"
                                    i.last.isNotBlank() -> "Watched"
                                    i.status.isNotBlank() -> i.status.replaceFirstChar { it.uppercase() }
                                    else -> "Not watched yet"
                                },
                                style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f),
                            )
                            if (i.rating > 0) Text(stars(i.rating), style = MaterialTheme.typography.titleSmall, color = scheme.primary)
                            if (i.liked) Icon(Icons.Rounded.Favorite, "Liked", tint = scheme.error, modifier = Modifier.padding(start = 8.dp).size(18.dp))
                        }
                        if (i.last.isNotBlank()) Text("Last ${prettyDay(i.last)}", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                        if (!i.isTv) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            // Not yours yet: the watchlist first. Otherwise: log it.
                            if (i.status.isBlank() && i.movies.isEmpty() && i.tmdbId > 0) {
                                Button(onClick = { want(ctx, i, guided) }) { Text("Add to watchlist") }
                                FilledTonalButton(onClick = { logging = true }) { Text("Log a watch") }
                            } else {
                                Button(onClick = { logging = true }) { Text("Log a watch") }
                                FilledTonalButton(onClick = { onMarkQuotes(guided) }) { Text("Mark quotes") }
                            }
                        }
                        if (i.onWatchlist && i.tmdbId > 0) TextButton(onClick = { MovieMarker.drop(ctx, i.tmdbId, inReel = i.reel != null) }) { Text("Remove from watchlist") }
                    }
                }
            }
            val withQuotes = i.movies.filter { it.quotes.isNotEmpty() || it.active }
            if (withQuotes.isNotEmpty()) {
                item("q-label") { SectionLabel("Quotes", Modifier.padding(start = 28.dp, top = 12.dp, bottom = 4.dp)) }
                items(withQuotes, key = { it.id }) { m ->
                    GroupCard(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                        ListRow(
                            if (m.active) "Watching now" else prettyDay(java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(m.startedAt))),
                            if (m.quotes.size == 1) "1 quote" else "${m.quotes.size} quotes", Icons.Rounded.FormatQuote, onClick = { onOpenMovie(m.id) },
                        )
                    }
                }
                item("q-first") {
                    val first = withQuotes.flatMap { it.quotes }.sortedBy { app.obsi.core.movie.quoteOrder(it.startSec) }.take(3)
                    Column(Modifier.padding(horizontal = 28.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        first.forEach { h -> Text("“${h.text}”", style = MaterialTheme.typography.bodyMedium) }
                    }
                }
            }
            i.reel?.let { r ->
                item("reel") {
                    val s = (ctx.applicationContext as app.obsi.core.ObsiHost).settings.value
                    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("In Reel", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                        TextButton(onClick = { Sender.openNote(ctx, VaultNotes.vaultName(s), r.path) }) { Text("Open note") }
                    }
                }
            }
        }
    }
    if (logging) LogWatchSheet(i, guided) { logging = false }
}

private fun want(ctx: android.content.Context, i: MovieShelf.Item, f: FilmInfo?) =
    MovieMarker.want(ctx, app.obsi.core.movie.Want(i.tmdbId, i.title, i.year, (f?.poster ?: i.poster).takeIf { it.startsWith("/") }.orEmpty()))

/**
 * Log that you watched it: the day, your stars, Liked and a review. It is saved as this app's movie
 * note, which Reel reads and adds to the film's history.
 */
@Composable
private fun LogWatchSheet(i: MovieShelf.Item, film: FilmInfo?, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val today = remember { System.currentTimeMillis() }
    var day by remember { mutableStateOf(today) }
    var picking by remember { mutableStateOf(false) }
    var rating by remember { mutableStateOf(0.0) }
    var liked by remember { mutableStateOf(false) }
    var review by remember { mutableStateOf("") }
    val dayMs = 24 * 3600_000L
    fun same(a: Long, b: Long) = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).let { it.format(java.util.Date(a)) == it.format(java.util.Date(b)) }
    SmoothSheet(onDismissRequest = onDone, sheetState = sheet) {
        Column(Modifier.navigationBarsPadding().padding(horizontal = 20.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SheetHeader("Log a watch", i.title)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = same(day, today), onClick = { day = today }, label = { Text("Today") })
                FilterChip(selected = same(day, today - dayMs), onClick = { day = today - dayMs }, label = { Text("Yesterday") })
                FilterChip(
                    selected = !same(day, today) && !same(day, today - dayMs), onClick = { picking = true },
                    label = { Text(if (!same(day, today) && !same(day, today - dayMs)) java.text.SimpleDateFormat("d MMM", java.util.Locale.getDefault()).format(java.util.Date(day)) else "Other day") },
                )
            }
            RatingCard(rating, liked, review, onRate = { rating = it }, onLike = { liked = !liked }, onReview = { review = it })
            Button(onClick = {
                val m = Movie(
                    id = Movies.newId(), title = i.title, year = i.year, startedAt = day, endedAt = day + 1, mode = Movies.CLOCK,
                    tmdbId = i.tmdbId, film = film, rating = rating, liked = liked, review = review,
                )
                Movies.store(ctx).add(m)
                // Watched now, so it leaves the watchlist.
                if (i.want != null) MovieMarker.drop(ctx, i.tmdbId, inReel = false)
                scope.launch { withContext(Dispatchers.IO) { MovieMarker.writeNote(ctx, m.id) }; onDone() }
            }, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text("Save") }
        }
    }
    if (picking) {
        val state = rememberDatePickerState(initialSelectedDateMillis = day)
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = { TextButton(onClick = { state.selectedDateMillis?.let { day = it + 12 * 3600_000L }; picking = false }) { Text("Pick") } },
            dismissButton = { TextButton(onClick = { picking = false }) { Text("Cancel") } },
        ) { DatePicker(state) }
    }
}
