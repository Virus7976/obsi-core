@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.obsi.core.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.EventAvailable
import androidx.compose.material.icons.rounded.FormatQuote
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayCircleOutline
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.material.icons.rounded.Image
import kotlinx.coroutines.launch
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
import app.obsi.core.movie.ReelReview
import app.obsi.core.obsidian.Sender
import app.obsi.core.obsidian.VaultNotes

internal fun isoDay(ms: Long): String = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(ms))

/** The grey line under a film: year, your stars, Liked, times watched, quotes. */
internal fun shelfLine(i: MovieShelf.Item): String = listOfNotNull(
    i.year.takeIf { it > 0 }?.toString(),
    starText(i.rating).ifBlank { null },
    if (i.liked) "♥" else null,
    if (i.watchCount > 1) "${i.watchCount}×" else null,
    if (i.quotes > 0) (if (i.quotes == 1) "1 quote" else "${i.quotes} quotes") else null,
).joinToString(" · ")

/** The view, sort and layout of the Movies screen, kept between visits. */
private class ShelfPrefs(context: Context) {
    private val p = context.getSharedPreferences("obsi-movie-shelf", Context.MODE_PRIVATE)
    var view: String get() = p.getString("view", "watched")!!; set(v) { p.edit().putString("view", v).apply() }
    var sort: String get() = p.getString("sort", "watched")!!; set(v) { p.edit().putString("sort", v).apply() }
    var down: Boolean get() = p.getBoolean("down", true); set(v) { p.edit().putBoolean("down", v).apply() }
    var layout: String get() = p.getString("layout", "posters")!!; set(v) { p.edit().putString("layout", v).apply() }
}

/**
 * Every film and series: Reel's library and the movies marked here, as one list. It works like the
 * Library: search at the top, then one chip for what to show, one for the order (tap again to turn it
 * round) and one for the layout.
 */
@Composable
fun MoviesScreen(onBack: () -> Unit, onOpen: (String) -> Unit, onStart: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = remember { ShelfPrefs(ctx) }
    val movies by Movies.store(ctx).movies.collectAsState()
    val reel by ReelLibrary.titles.collectAsState()
    val wants by Movies.store(ctx).wants.collectAsState()
    val dropped by Movies.store(ctx).dropped.collectAsState()
    val settings by Movies.store(ctx).settings.collectAsState()
    val tmdbKey = remember(settings.tmdbKey) { app.obsi.core.movie.SubtitleSources.tmdbKey(ctx) }
    val hasKey = tmdbKey.isNotBlank()
    val busy by ReelLibrary.busy.collectAsState()
    LaunchedEffect(Unit) { ReelLibrary.load(ctx); ReelLibrary.refresh(ctx) }  // load reads the kept list; refresh reads changed notes
    val shelf = remember(reel, movies, wants, dropped) { MovieShelf.build(reel, movies, wants, dropped) }
    var view by rememberSaveable { mutableStateOf(prefs.view) }
    var sort by rememberSaveable { mutableStateOf(prefs.sort) }
    var down by rememberSaveable { mutableStateOf(prefs.down) }
    var layout by rememberSaveable { mutableStateOf(prefs.layout) }
    var query by rememberSaveable { mutableStateOf("") }
    var openKey by rememberSaveable { mutableStateOf<String?>(null) }
    var keyDialog by remember { mutableStateOf(false) }
    // Films opened from Discover, search or "More like this", newest on top. Back goes down one.
    // A film already on your shelf opens as its shelf item.
    var stack by remember { mutableStateOf<List<FilmInfo>>(emptyList()) }
    var holding by remember { mutableStateOf<MovieShelf.Item?>(null) }
    fun itemOf(f: FilmInfo) = shelf.firstOrNull { it.tmdbId == f.tmdbId && f.tmdbId > 0 && it.isTv == f.tv } ?: MovieShelf.found(f)

    val open = stack.lastOrNull()?.let(::itemOf) ?: openKey?.let { k -> shelf.firstOrNull { it.key == k } }
    if (open != null) {
        val back = { if (stack.isNotEmpty()) stack = stack.dropLast(1) else openKey = null }
        BackHandler { back() }
        androidx.compose.runtime.key(open.key) {
            FilmPage(open, shelf, onBack = back, onOpenMovie = onOpen, onOpenFilm = { stack = stack + it })
        }
        return
    }
    val tab = MovieShelf.Tab.entries.firstOrNull { it.name.lowercase() == view } ?: MovieShelf.Tab.WATCHED
    val discover = tab == MovieShelf.Tab.DISCOVER
    val diary = view == "diary"
    val stats = view == "stats"
    val q = query.trim()
    val shown = remember(shelf, tab, sort, down, q) {
        if (q.isNotEmpty()) shelf.mapNotNull { i -> Omni.fuzzy(i.title, q)?.let { i to it.score } }.sortedByDescending { it.second }.map { it.first }
        else MovieShelf.sort(shelf.filter { it.on(tab) }, MovieShelf.Sort.of(sort), down)
    }
    // Films not on your shelf yet, from TMDB, as you type.
    var online by remember { mutableStateOf<List<app.obsi.core.movie.Tmdb.Film>>(emptyList()) }
    LaunchedEffect(q, hasKey) {
        online = emptyList()
        if (q.length < 2 || !hasKey) return@LaunchedEffect
        kotlinx.coroutines.delay(400)
        val have = shelf.map { it.tmdbId }.toSet()
        online = runCatching { app.obsi.core.movie.Tmdb(tmdbKey).search(q) }.getOrDefault(emptyList()).filter { it.id !in have }.take(12)
    }
    var rows by remember { mutableStateOf<List<app.obsi.core.movie.MovieDiscover.Row>?>(null) }
    LaunchedEffect(discover && q.isEmpty(), hasKey) {
        if (discover && hasKey) rows = app.obsi.core.movie.MovieDiscover.rows(ctx, shelf)
    }
    val watching = movies.firstOrNull { it.active }
    val posters = layout == "posters" || discover

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        val films = shelf.count { it.on(MovieShelf.Tab.WATCHED) }
        SheetHeader(
            "Movies", glanceCount(films)?.let { "$it watched" }, onBack = onBack, modifier = Modifier.padding(end = Space.xs),
            trailing = { IconButton(onClick = onStart) { Icon(Icons.Rounded.FormatQuote, "Mark quotes in a movie") } },
        )
        SearchField(query, { query = it }, "Find a film", Modifier.padding(horizontal = Space.gutter, vertical = Space.xs))
        if (q.isEmpty()) LazyRow(
            Modifier.padding(top = Space.s, bottom = Space.xs), contentPadding = PaddingValues(horizontal = Space.gutter),
            horizontalArrangement = Arrangement.spacedBy(Space.s),
        ) {
            item("view") {
                MenuChip(
                    MovieShelf.Tab.entries.mapNotNull { t ->
                        val n = shelf.count { it.on(t) }
                        when {
                            t == MovieShelf.Tab.DISCOVER -> MenuChoice("discover", "Discover")
                            n > 0 || t == MovieShelf.Tab.WATCHED || t == tab -> MenuChoice(t.name.lowercase(), t.label, n)
                            else -> null
                        }
                    } + listOfNotNull(
                        MenuChoice("diary", "Diary").takeIf { shelf.any { it.viewings.isNotEmpty() } || diary },
                        MenuChoice("stats", "Stats").takeIf { shelf.any { it.viewings.isNotEmpty() } || stats },
                    ),
                    view, { view = it; prefs.view = it },
                )
            }
            if (!discover && !diary && !stats) {
                item("sort") {
                    SortChip(
                        MovieShelf.Sort.entries.map { SortChoice(it.id, it.label, it.firstDown) }, sort, down,
                        { s, d -> sort = s; down = d; prefs.sort = s; prefs.down = d },
                    )
                }
                item("layout") {
                    MenuChip(listOf(MenuChoice("posters", "Posters"), MenuChoice("rows", "Rows")), layout, { layout = it; prefs.layout = it })
                }
            }
        }
        if (busy && shelf.isEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = Space.gutter))

        @Composable fun Top() {
            // The movie on now, one tap from its quotes.
            if (watching != null && q.isEmpty()) GroupCard(Modifier.padding(vertical = Space.s)) {
                ListRow(
                    watching.title, "Watching now", Icons.Rounded.Movie, onClick = { onOpen(watching.id) },
                    trailing = { RowAction("Mark quote", { MovieMarker.mark(ctx) }) },
                )
            }
        }
        @Composable fun Empty() {
            when {
                q.isNotEmpty() && online.isEmpty() -> EmptyState(Icons.Rounded.Search, "Nothing called that", if (hasKey) "Try another name." else "Add a free TMDB key to search every film.")
                q.isEmpty() && busy -> EmptyState(Icons.Rounded.Movie, "Reading your Reel library", "This takes a few seconds the first time.")
                q.isEmpty() && tab == MovieShelf.Tab.WATCHLIST -> EmptyState(Icons.Rounded.BookmarkBorder, "Nothing to watch yet", "Add films from Discover or search.")
                q.isEmpty() -> EmptyState(Icons.Rounded.Movie, "No films yet", "Mark quotes in a movie, or add films with Reel in Obsidian.", action = "Mark quotes in a movie", onAction = onStart)
            }
        }
        @Composable fun Discover() {
            when {
                !hasKey -> EmptyState(Icons.Rounded.Search, "Films for you", "Discover comes from TMDB. It needs a free key.", action = "Add a TMDB key", onAction = { keyDialog = true })
                rows == null -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = Space.l))
                rows!!.isEmpty() -> EmptyState(Icons.Rounded.Search, "Nothing to show", "Check the internet.")
                else -> Column(verticalArrangement = Arrangement.spacedBy(Space.l)) {
                    rows!!.forEach { r ->
                        Column {
                            GroupLabel(r.title)
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                                items(r.films, key = { it.id }) { f ->
                                    Box(Modifier.width(104.dp)) { PosterCell(itemOf(filmOf(f)), onHold = { holding = itemOf(filmOf(f)) }) { stack = listOf(filmOf(f)) } }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (q.isEmpty() && (diary || stats)) LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = Space.gutter, end = Space.gutter, top = Space.xs, bottom = Space.xxl)) {
            if (diary) item("diary") {
                val entries = remember(shelf) { app.obsi.core.movie.MovieStats.diary(shelf) }
                if (entries.isEmpty()) EmptyState(Icons.Rounded.EventAvailable, "No viewings yet", "Log a watch on any film, or mark quotes in one.")
                else DiaryList(entries, onOpen = { openKey = it.key }, onHold = { holding = it })
            }
            if (stats) item("stats") { StatsPanel(shelf) }
        } else if (posters) LazyVerticalGrid(
            GridCells.Adaptive(104.dp), Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = Space.gutter, end = Space.gutter, top = Space.xs, bottom = Space.xxl),
            horizontalArrangement = Arrangement.spacedBy(Space.m), verticalArrangement = Arrangement.spacedBy(Space.l),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) { Top() }
            if (q.isEmpty() && discover) item(span = { GridItemSpan(maxLineSpan) }) { Discover() }
            else {
                if (shown.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { Empty() }
                items(shown.size, key = { shown[it].key }) { n -> PosterCell(shown[n], onHold = { holding = shown[n] }) { openKey = shown[n].key } }
            }
            if (q.isNotEmpty() && online.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) { GroupLabel("On TMDB", Modifier.padding(top = Space.s)) }
                items(online.size, key = { "o" + online[it].id }) { n -> PosterCell(itemOf(filmOf(online[n])), onHold = { holding = itemOf(filmOf(online[n])) }) { stack = listOf(filmOf(online[n])) } }
            }
        } else LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = Space.gutter, end = Space.gutter, top = Space.xs, bottom = Space.xxl)) {
            item("top") { Top() }
            if (shown.isEmpty()) item("empty") { Empty() }
            items(shown, key = { it.key }) { i -> FilmRow(i, onHold = { holding = i }) { openKey = i.key } }
            if (q.isNotEmpty() && online.isNotEmpty()) {
                item("online") { GroupLabel("On TMDB", Modifier.padding(top = Space.s)) }
                items(online, key = { "o" + it.id }) { f -> FilmRow(itemOf(filmOf(f)), onHold = { holding = itemOf(filmOf(f)) }) { stack = listOf(filmOf(f)) } }
            }
        }
    }
    if (keyDialog) KeyDialog(MovieKey.TMDB, onDismiss = { keyDialog = false })
    holding?.let { h ->
        FilmActionsSheet(
            h, onDismiss = { holding = null },
            onOpen = { if (h.found != null) stack = listOf(h.found) else openKey = h.key },
            onOpenMovie = onOpen,
        )
    }
}

private fun filmOf(f: app.obsi.core.movie.Tmdb.Film) = FilmInfo(tmdbId = f.id, title = f.title, year = f.year, poster = f.poster, tv = f.tv)

@Composable
internal fun PosterCell(i: MovieShelf.Item, onHold: (() -> Unit)? = null, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().holdable(onHold, onClick), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f)) {
            Poster(i.poster, Modifier.fillMaxSize())
            if (i.poster.isBlank()) Icon(Icons.Rounded.Movie, null, Modifier.align(Alignment.Center).size(32.dp), tint = scheme.onSurfaceVariant)
            if (i.active) StatusDot(true, Modifier.align(Alignment.TopEnd).padding(Space.s))
        }
        Text(i.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        val line = listOfNotNull(starText(i.rating).ifBlank { null }, if (i.liked) "♥" else null, if (i.quotes > 0) "“${i.quotes}”" else null).joinToString("  ")
        if (line.isNotBlank()) Text(line, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
    }
}

/** A plain row: a small poster, the name, and one grey line. No card, like the Library. */
@Composable
internal fun FilmRow(i: MovieShelf.Item, onHold: (() -> Unit)? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 72.dp).holdable(onHold, onClick).padding(vertical = Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Poster(i.poster, Modifier.width(40.dp).height(60.dp))
        Spacer(Modifier.width(Space.l))
        Column(Modifier.weight(1f)) {
            Text(i.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val line = (if (i.active) "Watching now · " else "") + shelfLine(i)
            if (line.isNotBlank()) Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
    }
}

/**
 * The movie that holds your verdict for this film, made when needed. It is dated the last day you watched
 * it, so Reel puts the stars on that viewing and adds no new one; never watched, it is today.
 */
internal fun verdictMovie(ctx: Context, i: MovieShelf.Item, f: FilmInfo?): Movie {
    val ended = i.movies.filter { !it.active }
    ended.firstOrNull { i.last.isBlank() || isoDay(it.startedAt) == i.last }?.let { return it }
    val at = i.last.takeIf { it.isNotBlank() }?.let {
        runCatching { java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse(it)!!.time + 12 * 3600_000L }.getOrNull()
    } ?: System.currentTimeMillis()
    val m = Movie(
        id = Movies.newId(), title = i.title, year = i.year, startedAt = at, endedAt = at + 1, mode = Movies.CLOCK,
        tmdbId = i.tmdbId, film = f, rating = i.rating, liked = i.liked,
    )
    Movies.store(ctx).add(m)
    return m
}

internal fun openLink(ctx: Context, url: String) {
    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

/**
 * One film or series, like Reel's page but calm: the film, your entry, the parents guide, when you
 * watched it and what you wrote, its quotes, and the details. Links and the note sit in the ⋮ menu.
 */
@Composable
private fun FilmPage(
    i: MovieShelf.Item, shelf: List<MovieShelf.Item>, onBack: () -> Unit, onOpenMovie: (String) -> Unit, onOpenFilm: (FilmInfo) -> Unit,
) {
    val ctx = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val dark = scheme.surface.luminance() < 0.5f
    var film by remember(i.key) { mutableStateOf(FullFilms.now(i)) }
    LaunchedEffect(i.key) {
        // A film from Discover or the watchlist knows little yet, and an old one has no cast: ask TMDB for the rest.
        val f = FullFilms.get(ctx, i) ?: return@LaunchedEffect
        film = f
        if (f.guide.isNotEmpty() || f.imdbId.isBlank()) return@LaunchedEffect
        film = f.copy(guide = ReelLibrary.guide(ctx, f.imdbId), guideAt = System.currentTimeMillis())
    }
    val r = i.reel
    var reviews by remember(r?.path) { mutableStateOf<List<ReelReview>>(emptyList()) }
    LaunchedEffect(r?.path, r?.modified) { if (r != null) reviews = ReelLibrary.readNote(ctx, r.path)?.let(ReelLibrary::reviews).orEmpty() }

    var menu by remember { mutableStateOf(false) }
    var logging by remember { mutableStateOf(false) }
    var writing by remember { mutableStateOf(false) }
    var guide by remember { mutableStateOf(false) }
    var starting by remember { mutableStateOf(false) }
    // A series: the episode the start sheet opens on. 0 lets it pick the next one.
    var startAt by remember { mutableStateOf(0 to 0) }
    var reading by remember { mutableStateOf<ReelReview?>(null) }
    val verdict = i.movies.firstOrNull { !it.active && (i.last.isBlank() || isoDay(it.startedAt) == i.last) }
    fun change(c: (Movie) -> Movie) { val m = verdictMovie(ctx, i, film); MovieMarker.rate(ctx, m.id, c) }
    val owned = i.found == null && (i.reel != null || i.movies.isNotEmpty() || i.want != null)
    val watched = i.last.isNotBlank() || i.viewings.isNotEmpty()
    val vault = (ctx.applicationContext as app.obsi.core.ObsiHost).settings.value

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        SheetHeader(
            i.title, if (i.isTv) "Series" else null, onBack = onBack, modifier = Modifier.padding(end = Space.xs),
            trailing = {
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "More") }
                    DrawerMenu(menu, { menu = false }) {
                        if (!i.isTv) MenuItem({ Text("Log a watch") }, { menu = false; logging = true }, leadingIcon = { Icon(Icons.Rounded.EventAvailable, null) })
                        if (!i.isTv) MenuItem({ Text("Mark quotes") }, { menu = false; starting = true }, leadingIcon = { Icon(Icons.Rounded.FormatQuote, null) })
                        if (r != null && VaultNotes.hasVault(vault)) MenuItem({ Text("Open note") }, { menu = false; Sender.openNote(ctx, VaultNotes.vaultName(vault), r.path) },
                            leadingIcon = { Icon(Icons.AutoMirrored.Rounded.OpenInNew, null) })
                        if (i.isTv) MenuItem({ Text("Watch an episode") }, { menu = false; startAt = 0 to 0; starting = true }, leadingIcon = { Icon(Icons.Rounded.FormatQuote, null) })
                        val trailer = film?.trailer?.ifBlank { null } ?: r?.trailer.orEmpty()
                        if (trailer.isNotBlank()) MenuItem({ Text("Trailer") }, { menu = false; playTrailer(ctx, trailer) }, leadingIcon = { Icon(Icons.Rounded.PlayCircleOutline, null) })
                        bestQuote(i)?.let { (m, q) ->
                            MenuItem({ Text("Share a quote") }, { menu = false; scope.launch { shareQuoteCard(ctx, q, i, m, dark) } }, leadingIcon = { Icon(Icons.Rounded.Image, null) })
                        }
                        MenuDivider()
                        MenuLabel("Look it up")
                        val imdb = film?.imdbId?.ifBlank { null } ?: r?.imdbId?.ifBlank { null }
                        if (imdb != null) MenuItem({ Text("IMDb") }, { menu = false; openLink(ctx, "https://www.imdb.com/title/$imdb/") })
                        if (i.tmdbId > 0 && !i.isTv) MenuItem({ Text("Letterboxd") }, { menu = false; openLink(ctx, "https://letterboxd.com/tmdb/${i.tmdbId}/") })
                        if (i.tmdbId > 0) MenuItem({ Text("TMDB") }, { menu = false; openLink(ctx, "https://www.themoviedb.org/${if (i.isTv) "tv" else "movie"}/${i.tmdbId}") })
                        MenuItem({ Text("Where to watch") }, { menu = false; openLink(ctx, "https://www.justwatch.com/us/search?q=" + Uri.encode(i.title)) })
                    }
                }
            },
        )
        androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = Space.xxl)) {
            item("film") {
                val f = film
                val people = r?.director.orEmpty().take(2).joinToString(", ").let { if (it.isBlank()) "" else (if (i.isTv) "Created by " else "Directed by ") + it }
                FilmHeader(
                    i.year, r?.runtime ?: f?.runtime ?: 0, r?.cert?.ifBlank { null } ?: f?.cert.orEmpty(),
                    i.poster.ifBlank { f?.poster.orEmpty() }, r?.overview?.ifBlank { null } ?: f?.overview.orEmpty(),
                    people = people, genres = r?.genres?.ifEmpty { null } ?: f?.genres.orEmpty(),
                )
            }

            film?.cast?.takeIf { it.isNotEmpty() }?.let { c -> item("cast") { CastRow(c) } }

            // Your entry: the one place you act.
            item("you") {
                Section(
                    when {
                        i.active -> "Watching now"
                        i.watchCount > 1 -> "Watched ${i.watchCount} times"
                        watched -> "Watched"
                        i.onWatchlist -> "On your watchlist"
                        else -> "Not watched yet"
                    },
                ) {
                    if (!i.isTv) VerdictRows(
                        i.rating, i.liked, verdict?.review.orEmpty(),
                        onRate = { v -> change { it.copy(rating = v) } },
                        onLike = { val l = !i.liked; change { it.copy(liked = l, unliked = !l) } },
                        onReview = { writing = true },
                    )
                    if (!i.isTv) ListRow(
                        if (watched) "Log another watch" else "Log a watch", null, Icons.Rounded.EventAvailable,
                        onClick = { logging = true }, value = i.last.takeIf { it.isNotBlank() }?.let { "Last " + prettyDay(it) },
                    )
                    if (!i.isTv && !watched && i.tmdbId > 0) ListRow(
                        "Watchlist", null, Icons.Rounded.BookmarkBorder, onClick = { toggleWant(ctx, i, film) },
                        trailing = { Switch(i.onWatchlist, { toggleWant(ctx, i, film) }) },
                    )
                    if (i.active) i.movies.firstOrNull { it.active }?.let { m -> ListRow("Mark quotes", "Watching now", Icons.Rounded.FormatQuote, onClick = { onOpenMovie(m.id) }) }
                    if (i.isTv && r != null) ListRow(
                        r.status.replaceFirstChar { it.uppercase() }.ifBlank { "Series" }, r.lastEpisode.ifBlank { null }?.let { "Last seen $it" },
                        Icons.Rounded.Movie, value = if (r.progress > 0) "${r.progress}%" else null,
                    )
                }
            }

            film?.let { f -> if (f.guide.isNotEmpty() || f.cert.isNotBlank() || f.imdbId.isNotBlank()) item("guide") {
                Column(Modifier.padding(horizontal = Space.gutter, vertical = Space.s)) { GroupCard { GuideRow(f) { guide = true } } }
            } }

            // Seasons of a series, at a glance.
            if (i.isTv && r != null && r.seasons.isNotEmpty()) item("seasons") {
                Section("Seasons") {
                    r.seasons.forEach { s ->
                        val left = (s.total - s.seen).coerceAtLeast(0)
                        ListRow(
                            "Season ${s.n}", if (s.total > 0) "${s.seen} of ${s.total} seen" else null,
                            value = starText(s.rating).ifBlank { null },
                            trailing = if (s.total > 0) ({ ValueRing(if (left == 0) "✓" else "$left", s.seen.toFloat() / s.total, Modifier.padding(start = Space.s)) }) else null,
                        )
                    }
                }
            }

            if (i.isTv) item("episodes") {
                EpisodesSection(i, film?.imdbId?.ifBlank { null } ?: r?.imdbId.orEmpty()) { s, e -> startAt = s to e; starting = true }
            }

            // When you watched it, with what you wrote that day.
            val byDay = reviews.groupBy { it.date }
            if (i.viewings.isNotEmpty()) item("history") {
                Section("History") {
                    i.viewings.forEach { v ->
                        val rv = byDay[v.date]?.firstOrNull { it.episode.isBlank() }
                        ListRow(
                            prettyDay(v.date),
                            listOfNotNull(if (v.rewatch) "Rewatch" else null, rv?.text?.ifBlank { null }).joinToString(" · ").ifBlank { null },
                            value = starText(v.rating).ifBlank { null },
                            onClick = if (rv != null && rv.text.isNotBlank()) ({ reading = rv }) else null,
                        )
                    }
                }
            }
            // Reviews of a series, or of days not in the history.
            val loose = reviews.filter { rv -> rv.text.isNotBlank() && (rv.episode.isNotBlank() || i.viewings.none { it.date == rv.date }) }
            if (loose.isNotEmpty()) item("reviews") {
                Section("Reviews") {
                    loose.forEach { rv ->
                        ListRow(listOf(rv.episode, prettyDay(rv.date)).filter { it.isNotBlank() }.joinToString(" · "), rv.text, value = starText(rv.rating).ifBlank { null }, onClick = { reading = rv })
                    }
                }
            }

            // Quotes: a few lines, and each movie they came from.
            val withQuotes = i.movies.filter { it.quotes.isNotEmpty() || it.active }
            if (withQuotes.isNotEmpty()) item("quotes") {
                val first = withQuotes.flatMap { it.quotes }.sortedBy { app.obsi.core.movie.quoteOrder(it.startSec) }.take(3)
                Section("Quotes") {
                    first.forEach { h ->
                        val from = withQuotes.firstOrNull { m -> h in m.quotes }
                        Text(
                            "“${h.text}”",
                            Modifier.fillMaxWidth().groupGap()
                                .holdable({ scope.launch { shareQuoteCard(ctx, h.text, i, from, dark) } }) { from?.let { onOpenMovie(it.id) } }
                                .padding(horizontal = Space.l, vertical = Space.m),
                            style = MaterialTheme.typography.bodyLarge, maxLines = 4, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    withQuotes.forEach { m ->
                        ListRow(
                            if (m.active) "Watching now" else prettyDay(isoDay(m.startedAt)), null, Icons.Rounded.FormatQuote,
                            onClick = { onOpenMovie(m.id) }, value = glanceCount(m.quotes.size),
                        )
                    }
                }
            }

            // Details, from Reel's note.
            if (r != null) item("details") {
                val rows = buildList {
                    if (r.director.isNotEmpty()) add((if (i.isTv) "Created by" else "Directed by") to r.director.joinToString(", "))
                    if (r.cast.isNotEmpty()) add("Cast" to r.cast.take(5).mapIndexed { n, c -> r.characters.getOrNull(n)?.ifBlank { null }?.let { "$c as $it" } ?: c }.joinToString(", "))
                    if (r.providers.isNotEmpty()) add("Streaming" to r.providers.joinToString(", "))
                    val scores = listOfNotNull(
                        r.imdbRating.takeIf { it > 0 }?.let { "IMDb $it" }, r.tomatoes.takeIf { it > 0 }?.let { "Tomatoes $it%" },
                        r.metacritic.takeIf { it > 0 }?.let { "Metacritic $it" }, r.tmdbRating.takeIf { it > 0 }?.let { "TMDB $it" },
                    )
                    if (scores.isNotEmpty()) add("Scores" to scores.joinToString(" · "))
                    if (r.releaseDate.isNotBlank()) add("Released" to prettyDay(r.releaseDate))
                    if (r.collection.isNotBlank()) add("Part of" to r.collection)
                    if (r.studios.isNotEmpty()) add("Studio" to r.studios.take(3).joinToString(", "))
                    if (r.lists.isNotEmpty()) add("Lists" to r.lists.joinToString(", "))
                    if (r.topics.isNotEmpty()) add("Viewers note" to r.topics.take(6).joinToString(", "))
                }
                if (rows.isNotEmpty()) Section("Details") { rows.forEach { (k, v) -> ListRow(k, v) } }
            }
            if (i.tmdbId > 0) item("like") { MoreLikeThis(i, shelf, onOpenFilm) }
            if (!owned && i.tmdbId > 0 && !i.isTv) item("add") {
                Column(Modifier.padding(horizontal = Space.gutter, vertical = Space.l)) {
                    PillButton("Add to watchlist", onClick = { toggleWant(ctx, i, film) })
                    Caption("Reel adds it the next time it opens.")
                }
            }
        }
    }
    if (logging) WatchSheet(
        "Log a watch", if (i.viewings.isEmpty()) "First viewing" else "Rewatch · seen ${i.viewings.size} ${if (i.viewings.size == 1) "time" else "times"}",
        pickDay = true, start = WatchLog(System.currentTimeMillis(), 0.0, i.liked, ""),
        onDismiss = { logging = false },
        onSave = { w -> logging = false; logWatch(ctx, i, film, w) },
    )
    if (writing) TextDialog(
        "Review", verdict?.review.orEmpty(), onDone = { t -> change { it.copy(review = t.trim()) } },
        onDismiss = { writing = false }, help = "What did you think?", lines = 5,
    )
    if (guide) film?.let { GuideSheet(it) { guide = false } }
    reading?.let { rv -> ReviewSheet(listOf(rv.episode, prettyDay(rv.date), starText(rv.rating)).filter { it.isNotBlank() }.joinToString(" · "), rv.text, onDismiss = { reading = null }) }
    // Started from here, Back after the movie comes back to this page.
    if (starting) MovieStartSheet(
        onDismiss = { starting = false },
        onStarted = { id -> starting = false; onOpenMovie(id) },
        preset = film ?: i.film(), presetTv = i.isTv, presetSeason = startAt.first, presetEpisode = startAt.second,
    )
}

internal fun toggleWant(ctx: Context, i: MovieShelf.Item, f: FilmInfo?) {
    if (i.onWatchlist) MovieMarker.drop(ctx, i.tmdbId, inReel = i.reel != null)
    else MovieMarker.want(ctx, app.obsi.core.movie.Want(i.tmdbId, i.title, i.year, (f?.poster ?: i.poster).takeIf { it.startsWith("/") }.orEmpty()))
}
