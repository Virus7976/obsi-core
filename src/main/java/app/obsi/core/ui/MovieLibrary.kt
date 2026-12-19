@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.obsi.core.ui

import app.obsi.core.lock.PrivateMarks
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.navigationBarsPadding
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
import androidx.compose.material.icons.rounded.Close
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
    val allShelf = remember(reel, movies, wants, dropped, settings.viewingEdits) { MovieShelf.build(reel, movies, wants, dropped, settings.viewingEdits) }
    // Private films show only in Settings › Private. Lookups use the whole shelf, so one opened from there still opens.
    val hiddenMarks by PrivateMarks.hidden.collectAsState()
    val shelf = remember(allShelf, hiddenMarks) { PrivateMovies.shown(allShelf, hiddenMarks) }
    var view by rememberSaveable { mutableStateOf(prefs.view) }
    var sort by rememberSaveable { mutableStateOf(prefs.sort) }
    var down by rememberSaveable { mutableStateOf(prefs.down) }
    var layout by rememberSaveable { mutableStateOf(prefs.layout) }
    var query by rememberSaveable { mutableStateOf("") }
    var openKey by rememberSaveable { mutableStateOf<String?>(null) }
    var keyDialog by remember { mutableStateOf(false) }
    // Films opened from Discover, search or "More like this", newest on top. Back goes down one. Kept
    // across a trip to the quotes screen and back, so you land on the film you left.
    var stack by rememberSaveable(stateSaver = FilmStackSaver) { mutableStateOf<List<FilmInfo>>(emptyList()) }
    var holding by remember { mutableStateOf<MovieShelf.Item?>(null) }
    fun itemOf(f: FilmInfo) = allShelf.firstOrNull {
        it.isTv == f.tv && ((f.tmdbId > 0 && it.tmdbId == f.tmdbId) ||
            (f.tmdbId <= 0 && f.imdbId.isNotBlank() && (it.reel?.imdbId == f.imdbId || it.film()?.imdbId == f.imdbId)))
    } ?: MovieShelf.found(f)

    val open = stack.lastOrNull()?.let(::itemOf) ?: openKey?.let { k -> allShelf.firstOrNull { it.key == k } }
    // A film tapped in Settings › Private.
    val privateAsk by PrivateMovies.openFilm.collectAsState()
    LaunchedEffect(privateAsk, allShelf) {
        val id = privateAsk ?: return@LaunchedEffect
        val mine = allShelf.firstOrNull { PrivateMovies.idOf(it) == id }
        val tmdb = id.drop(1).toIntOrNull()
        when {
            mine != null -> { stack = emptyList(); openKey = mine.key }
            tmdb != null && (id.startsWith("m") || id.startsWith("t")) -> stack = listOf(FilmInfo(tmdbId = tmdb, tv = id.startsWith("t")))
            allShelf.isEmpty() -> return@LaunchedEffect  // the shelf is still loading
        }
        PrivateMovies.openFilm.value = null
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
    // Films not on your shelf yet, as you type: from TMDB with a key, from IMDb without one.
    var onlineAll by remember { mutableStateOf<List<app.obsi.core.movie.Tmdb.Film>>(emptyList()) }
    val online = remember(onlineAll, hiddenMarks) { PrivateMovies.shownFilms(onlineAll, hiddenMarks) }
    LaunchedEffect(q, hasKey) {
        if (q.length < 2) { onlineAll = emptyList(); return@LaunchedEffect }
        kotlinx.coroutines.delay(400)
        if (hasKey) {
            val have = allShelf.map { it.tmdbId }.toSet()
            onlineAll = runCatching { app.obsi.core.movie.Tmdb(tmdbKey).searchAll(q) }.getOrDefault(emptyList()).filter { it.id !in have }.take(12)
        } else {
            val have = allShelf.mapNotNull { (it.reel?.imdbId ?: it.film()?.imdbId)?.ifBlank { null } }.toSet()
            onlineAll = runCatching { app.obsi.core.movie.OpenCatalog.search(q) }.getOrDefault(emptyList())
                .filter { it.imdbId !in have }.take(12)
                .map { app.obsi.core.movie.Tmdb.Film(0, it.title, it.year, poster = app.obsi.core.movie.ImdbLists.smaller(it.poster), tv = it.tv, imdb = it.imdbId) }
        }
    }
    val watching = movies.firstOrNull { it.active }
    val posters = layout == "posters"
    // Each view keeps its own scroll place, so switching Watched → Discover → Watched lands where you were.
    val places = androidx.compose.runtime.saveable.rememberSaveableStateHolder()

    Box(Modifier.fillMaxSize()) {
        // The list stays put under an open film, so Back finds it exactly as you left it: same scroll,
        // same Discover rows, nothing fetched again.
        Column(
            Modifier.fillMaxSize().statusBarsPadding()
                .then(if (open != null) Modifier.clearAndSetSemantics { } else Modifier),
        ) {
            val films = shelf.count { it.on(MovieShelf.Tab.WATCHED) }
            SheetHeader(
                "Movies", glanceCount(films)?.let { "$it watched" }, onBack = onBack, modifier = Modifier.padding(end = Space.xs),
                trailing = {
                    Row {
                        if (discover && q.isEmpty()) IconButton(onClick = { app.obsi.core.movie.MovieDiscover.refresh(ctx, allShelf) }) {
                            Icon(Icons.Rounded.Refresh, "New picks")
                        }
                        IconButton(onClick = onStart) { Icon(Icons.Rounded.FormatQuote, "Mark quotes in a movie") }
                    }
                },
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
                    q.isNotEmpty() && online.isEmpty() -> EmptyState(Icons.Rounded.Search, "Nothing called that", "Try another name.")
                    q.isEmpty() && busy -> EmptyState(Icons.Rounded.Movie, "Reading your Reel library", "This takes a few seconds the first time.")
                    q.isEmpty() && tab == MovieShelf.Tab.WATCHLIST -> EmptyState(Icons.Rounded.BookmarkBorder, "Nothing to watch yet", "Add films from Discover or search.")
                    q.isEmpty() -> EmptyState(Icons.Rounded.Movie, "No films yet", "Mark quotes in a movie, or add films with Reel in Obsidian.", action = "Mark quotes in a movie", onAction = onStart)
                }
            }

            val place = if (q.isNotEmpty()) "search" else if (discover) "discover" else "$view-$layout"
            places.SaveableStateProvider(place) {
                when {
                    q.isEmpty() && discover -> DiscoverFeed(
                        allShelf, hasKey, ::itemOf,
                        onOpen = { stack = listOf(it) }, onHold = { holding = it }, onKey = { keyDialog = true },
                        top = { Column(Modifier.padding(horizontal = Space.gutter)) { Top() } },
                    )
                    q.isEmpty() && (diary || stats) -> LazyColumn(
                        Modifier.fillMaxSize(), state = androidx.compose.foundation.lazy.rememberLazyListState(),
                        contentPadding = PaddingValues(start = Space.gutter, end = Space.gutter, top = Space.xs, bottom = Space.xxl),
                    ) {
                        if (diary) item("diary") {
                            val entries = remember(shelf) { app.obsi.core.movie.MovieStats.diary(shelf) }
                            if (entries.isEmpty()) EmptyState(Icons.Rounded.EventAvailable, "No viewings yet", "Log a watch on any film, or mark quotes in one.")
                            else DiaryList(entries, onOpen = { openKey = it.key }, onHold = { holding = it })
                        }
                        if (stats) item("stats") { StatsPanel(shelf) }
                    }
                    posters -> LazyVerticalGrid(
                        GridCells.Adaptive(104.dp), Modifier.fillMaxSize(), state = androidx.compose.foundation.lazy.grid.rememberLazyGridState(),
                        contentPadding = PaddingValues(start = Space.gutter, end = Space.gutter, top = Space.xs, bottom = Space.xxl),
                        horizontalArrangement = Arrangement.spacedBy(Space.m), verticalArrangement = Arrangement.spacedBy(Space.l),
                    ) {
                        item(span = { GridItemSpan(maxLineSpan) }) { Top() }
                        if (shown.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { Empty() }
                        items(shown.size, key = { shown[it].key }) { n -> PosterCell(shown[n], onHold = { holding = shown[n] }) { openKey = shown[n].key } }
                        if (q.isNotEmpty() && online.isNotEmpty()) {
                            item(span = { GridItemSpan(maxLineSpan) }) { GroupLabel("On TMDB", Modifier.padding(top = Space.s)) }
                            items(online.size, key = { "o" + app.obsi.core.movie.MovieDiscover.keyOf(online[it]) }) { n -> PosterCell(itemOf(filmOf(online[n])), onHold = { holding = itemOf(filmOf(online[n])) }) { stack = listOf(filmOf(online[n])) } }
                        }
                    }
                    else -> LazyColumn(
                        Modifier.fillMaxSize(), state = androidx.compose.foundation.lazy.rememberLazyListState(),
                        contentPadding = PaddingValues(start = Space.gutter, end = Space.gutter, top = Space.xs, bottom = Space.xxl),
                    ) {
                        item("top") { Top() }
                        if (shown.isEmpty()) item("empty") { Empty() }
                        items(shown, key = { it.key }) { i -> FilmRow(i, onHold = { holding = i }) { openKey = i.key } }
                        if (q.isNotEmpty() && online.isNotEmpty()) {
                            item("online") { GroupLabel("On TMDB", Modifier.padding(top = Space.s)) }
                            items(online, key = { "o" + app.obsi.core.movie.MovieDiscover.keyOf(it) }) { f -> FilmRow(itemOf(filmOf(f)), onHold = { holding = itemOf(filmOf(f)) }) { stack = listOf(filmOf(f)) } }
                        }
                    }
                }
            }
        }

        // An open film slides in over the list, and slides away again on Back.
        if (open != null) BackHandler { if (stack.isNotEmpty()) stack = stack.dropLast(1) else openKey = null }
        androidx.compose.animation.AnimatedContent(
            targetState = open,
            contentKey = { it?.key },
            transitionSpec = {
                val move = androidx.compose.animation.core.tween<androidx.compose.ui.unit.IntOffset>(340, easing = androidx.compose.animation.core.CubicBezierEasing(0.2f, 0.9f, 0.1f, 1f))
                val fade = androidx.compose.animation.core.tween<Float>(200)
                when {
                    initialState == null -> (androidx.compose.animation.slideInHorizontally(move) { it } togetherWith androidx.compose.animation.fadeOut(fade))
                    targetState == null -> (androidx.compose.animation.fadeIn(fade) togetherWith androidx.compose.animation.slideOutHorizontally(move) { it })
                    else -> (androidx.compose.animation.slideInHorizontally(move) { it } togetherWith androidx.compose.animation.slideOutHorizontally(move) { -it / 4 })
                }.apply { targetContentZIndex = if (targetState == null) -1f else 1f }
            },
            label = "film",
        ) { film ->
            if (film != null) Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                FilmPage(
                    film, allShelf,
                    onBack = { if (stack.isNotEmpty()) stack = stack.dropLast(1) else openKey = null },
                    onOpenMovie = onOpen, onOpenFilm = { stack = stack + it },
                )
            }
        }
    }
    if (keyDialog) KeyDialog(MovieKey.TMDB, onDismiss = { keyDialog = false })
    holding?.let { h ->
        FilmActionsSheet(
            h, onDismiss = { holding = null },
            onOpen = { if (h.found != null) stack = listOf(h.found) else openKey = h.key },
            onOpenMovie = onOpen,
            onNotInterested = if (h.found != null) ({ app.obsi.core.movie.MovieDiscover.dismiss(ctx, h.found) }) else null,
        )
    }
}

/** The stack of open films, kept as text so it lives through a trip to another screen. */
private val FilmStackSaver = androidx.compose.runtime.saveable.Saver<List<FilmInfo>, String>(
    save = { Movies.json.encodeToString(kotlinx.serialization.builtins.ListSerializer(FilmInfo.serializer()), it.takeLast(8)) },
    restore = { runCatching { Movies.json.decodeFromString(kotlinx.serialization.builtins.ListSerializer(FilmInfo.serializer()), it) }.getOrDefault(emptyList()) },
)

/**
 * Discover: rows of films, each scrolling sideways, that never end. Scrolling down adds rows; scrolling a
 * row adds films. The feed itself lives in [app.obsi.core.movie.MovieDiscover], so it outlasts this screen.
 */
@Composable
private fun DiscoverFeed(
    shelf: List<MovieShelf.Item>, hasKey: Boolean, itemOf: (FilmInfo) -> MovieShelf.Item,
    onOpen: (FilmInfo) -> Unit, onHold: (MovieShelf.Item) -> Unit, onKey: () -> Unit, top: @Composable () -> Unit,
) {
    val ctx = LocalContext.current
    val feed by app.obsi.core.movie.MovieDiscover.feed.collectAsState()
    LaunchedEffect(shelf, hasKey) { app.obsi.core.movie.MovieDiscover.start(ctx, shelf) }
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    val nearEnd by remember {
        androidx.compose.runtime.derivedStateOf {
            val info = list.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            info.totalItemsCount > 0 && last >= info.totalItemsCount - 3
        }
    }
    LaunchedEffect(nearEnd, feed.rows.size, feed.loading) {
        if (nearEnd && feed.rows.isNotEmpty() && !feed.loading) app.obsi.core.movie.MovieDiscover.more(ctx)
    }
    LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(top = Space.xs, bottom = Space.xxl)) {
        item("top") { top() }
        when {
            feed.problem == "key" -> item("key") {
                EmptyState(Icons.Rounded.Search, "Films for you", "Discover comes from TMDB. It needs a free key.", action = "Add a TMDB key", onAction = onKey)
            }
            feed.rows.isEmpty() && feed.problem == "offline" -> item("offline") {
                EmptyState(Icons.Rounded.Search, "Could not reach TMDB", "Check the internet.", action = "Try again",
                    onAction = { app.obsi.core.movie.MovieDiscover.refresh(ctx, shelf) })
            }
            feed.rows.isEmpty() && feed.problem == "empty" -> item("empty") {
                EmptyState(Icons.Rounded.Search, "Nothing new to show", "You have seen it all. Try New picks.", action = "New picks",
                    onAction = { app.obsi.core.movie.MovieDiscover.refresh(ctx, shelf) })
            }
            else -> {
                items(feed.rows, key = { it.id }) { row -> DiscoverRowView(row, itemOf, onOpen, onHold) }
                if (feed.loading) items(if (feed.rows.isEmpty()) 3 else 1, key = { "wait$it" }) { DiscoverRowWaiting() }
            }
        }
    }
}

@Composable
private fun DiscoverRowView(
    row: app.obsi.core.movie.MovieDiscover.Row, itemOf: (FilmInfo) -> MovieShelf.Item,
    onOpen: (FilmInfo) -> Unit, onHold: (MovieShelf.Item) -> Unit,
) {
    val ctx = LocalContext.current
    val state = androidx.compose.foundation.lazy.rememberLazyListState()
    val nearEnd by remember(row.films.size) {
        androidx.compose.runtime.derivedStateOf { (state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= row.films.size - 6 }
    }
    LaunchedEffect(nearEnd, row.films.size) { if (nearEnd && !row.done) app.obsi.core.movie.MovieDiscover.next(ctx, row.id) }
    val hiddenMarks by PrivateMarks.hidden.collectAsState()
    val films = remember(row.films, hiddenMarks) { PrivateMovies.shownFilms(row.films, hiddenMarks) }
    Column(Modifier.padding(bottom = Space.l)) {
        GroupLabel(row.title, Modifier.padding(horizontal = Space.gutter))
        if (row.source.reason.isNotBlank()) Text(
            row.source.reason, Modifier.padding(horizontal = Space.gutter + Space.xs).padding(bottom = Space.xs),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        LazyRow(
            state = state, contentPadding = PaddingValues(horizontal = Space.gutter),
            horizontalArrangement = Arrangement.spacedBy(Space.m),
        ) {
            items(films, key = { app.obsi.core.movie.MovieDiscover.keyOf(it) }) { f ->
                val info = filmOf(f)
                Box(Modifier.width(112.dp)) { PosterCell(itemOf(info), onHold = { onHold(itemOf(info)) }) { onOpen(info) } }
            }
            if (row.loading) item("more") { Box(Modifier.width(112.dp)) { PosterWaiting() } }
        }
    }
}

/** A row still on its way: grey posters where the films will be, so nothing jumps when they come. */
@Composable
private fun DiscoverRowWaiting() {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.padding(bottom = Space.l)) {
        Box(
            Modifier.padding(horizontal = Space.gutter + Space.xs, vertical = Space.m).width(140.dp).height(12.dp)
                .clip(RoundedCornerShape(6.dp)).background(scheme.surfaceContainerHigh),
        )
        Row(Modifier.padding(horizontal = Space.gutter), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
            repeat(4) { Box(Modifier.width(112.dp)) { PosterWaiting() } }
        }
    }
}

@Composable
private fun PosterWaiting() {
    val scheme = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(Radius.thumb)).background(scheme.surfaceContainerHigh))
        Box(Modifier.fillMaxWidth(0.8f).height(12.dp).clip(RoundedCornerShape(6.dp)).background(scheme.surfaceContainerHigh))
    }
}

private fun filmOf(f: app.obsi.core.movie.Tmdb.Film) = FilmInfo(tmdbId = f.id, imdbId = f.imdb, title = f.title, year = f.year, poster = f.poster, tv = f.tv)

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
        // Not rated by you yet (Discover, search, the watchlist): IMDb's rating helps you choose.
        val imdb = if (i.rating <= 0.0) imdbFor(i) else null
        if (line.isNotBlank() || imdb != null || i.found != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            if (imdb != null) ImdbChip(imdb)
            if (line.isNotBlank()) Text(line, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            else if (i.year > 0 && i.found != null) Text(i.year.toString(), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        }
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
            val imdb = if (i.rating <= 0.0) imdbFor(i) else null
            if (line.isNotBlank() || imdb != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                if (imdb != null) ImdbChip(imdb)
                if (line.isNotBlank()) Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/**
 * The movie that holds your verdict for this film, made when needed. It is dated the last day you watched
 * it, so Reel puts the stars on that viewing and adds no new one; never watched, it is today.
 */
internal fun verdictMovie(ctx: Context, i: MovieShelf.Item, f: FilmInfo?): Movie {
    // Only a real viewing holds the verdict: a movie left a few minutes in gives Reel no day.
    val ended = i.movies.filter { !it.active && it.counted }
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

/** Noon on day [iso] (YYYY-MM-DD), so a time zone never moves it to the day before. Now when it is not a day. */
internal fun dayMs(iso: String): Long =
    runCatching { java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse(iso)!!.time + 12 * 3600_000L }.getOrDefault(System.currentTimeMillis())

/**
 * Saves a viewing changed in the history. Stars, Liked and review go to Reel the way a new log does: through
 * the note of a movie dated that day (the one watched here, or one made for it). The day and Rewatch are
 * kept here as an edit of that viewing, so it changes in place and is never shown twice.
 */
internal fun saveViewing(ctx: Context, i: MovieShelf.Item, film: FilmInfo?, v: app.obsi.core.movie.Viewing, w: WatchLog, oldReview: String) {
    val st = Movies.store(ctx)
    val newDate = isoDay(w.day)
    val here = i.movies.firstOrNull { !it.active && it.counted && isoDay(it.startedAt) == v.date }
    val verdictChanged = w.rating != v.rating || w.liked != i.liked || w.review != oldReview
    if (here != null) {
        MovieMarker.rate(ctx, here.id) {
            it.copy(
                startedAt = if (newDate != v.date) w.day else it.startedAt, endedAt = if (newDate != v.date) w.day + 1 else it.endedAt,
                rating = w.rating, liked = w.liked, unliked = !w.liked && i.liked, review = w.review,
            )
        }
    } else if (verdictChanged) {
        val m = Movie(
            id = Movies.newId(), title = i.title, year = i.year, startedAt = dayMs(newDate), endedAt = dayMs(newDate) + 1, mode = Movies.CLOCK,
            tmdbId = i.tmdbId, film = film, rating = w.rating, liked = w.liked, unliked = !w.liked && i.liked, review = w.review,
        )
        st.add(m)
        MovieMarker.rate(ctx, m.id) { it }
    }
    st.setSettings { s ->
        var e = s.viewingEdits
        // The viewing as Reel or this app lists it moves to the new day, with its Rewatch.
        e = e + (MovieShelf.editKey(i.filmKey, v.date) to app.obsi.core.movie.ViewingEdit(newDate, w.rewatch, removed = false))
        // Watched here and moved: the new day is its place now; keep its Rewatch there too.
        if (newDate != v.date) e = e + (MovieShelf.editKey(i.filmKey, newDate) to app.obsi.core.movie.ViewingEdit(newDate, w.rewatch, removed = false))
        s.copy(viewingEdits = e)
    }
}

/** Takes a viewing out of the history: a movie watched here stops counting (its quotes stay). Returns the undo. */
internal fun deleteViewing(ctx: Context, i: MovieShelf.Item, v: app.obsi.core.movie.Viewing): () -> Unit {
    val st = Movies.store(ctx)
    val key = MovieShelf.editKey(i.filmKey, v.date)
    val before = st.settings.value.viewingEdits[key]
    val here = i.movies.filter { !it.active && it.counted && isoDay(it.startedAt) == v.date }
    here.forEach { MovieMarker.setCounted(ctx, it.id, false) }
    st.setSettings { s -> s.copy(viewingEdits = s.viewingEdits + (key to app.obsi.core.movie.ViewingEdit(v.date, v.rewatch, removed = true))) }
    return {
        here.forEach { MovieMarker.setCounted(ctx, it.id, true) }
        st.setSettings { s -> s.copy(viewingEdits = if (before == null) s.viewingEdits - key else s.viewingEdits + (key to before)) }
    }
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
    val verdict = i.movies.firstOrNull { !it.active && it.counted && (i.last.isBlank() || isoDay(it.startedAt) == i.last) }
    // A viewing in the history being changed, and what a partly watched movie can do.
    var editingViewing by remember { mutableStateOf<app.obsi.core.movie.Viewing?>(null) }
    var partialMenu by remember { mutableStateOf(false) }
    val snack = remember { androidx.compose.material3.SnackbarHostState() }
    fun change(c: (Movie) -> Movie) { val m = verdictMovie(ctx, i, film); MovieMarker.rate(ctx, m.id, c) }
    val owned = i.found == null && (i.reel != null || i.movies.isNotEmpty() || i.want != null)
    val watched = i.last.isNotBlank() || i.viewings.isNotEmpty()
    val vault = (ctx.applicationContext as app.obsi.core.ObsiHost).settings.value

    Box(Modifier.fillMaxSize()) {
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
                val people = r?.director.orEmpty().ifEmpty { f?.directors.orEmpty() }.take(2).joinToString(", ").let { if (it.isBlank()) "" else (if (i.isTv) "Created by " else "Directed by ") + it }
                val imdb = imdbFor(f?.imdbId?.ifBlank { null } ?: r?.imdbId.orEmpty(), i.tmdbId, i.isTv, r?.imdbRating ?: 0.0, i.title, i.year)
                FilmHeader(
                    i.year, r?.runtime ?: f?.runtime ?: 0, r?.cert?.ifBlank { null } ?: f?.cert.orEmpty(),
                    i.poster.ifBlank { f?.poster.orEmpty() }, r?.overview?.ifBlank { null } ?: f?.overview.orEmpty(),
                    people = people, genres = r?.genres?.ifEmpty { null } ?: f?.genres.orEmpty(), imdb = imdb,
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
                    // Watched a bit, not to the end: it says so, and Continue picks it up. Never a viewing.
                    i.partial?.takeIf { !i.active && !i.isTv }?.let { p ->
                        Box(Modifier.holdable({ partialMenu = true }) { starting = true }) {
                            ListRow(
                                "Watched ${app.obsi.core.movie.WatchRule.progress(p)}", "Not finished · " + prettyDay(isoDay(p.startedAt)),
                                Icons.Rounded.PlayCircleOutline, trailing = { RowAction("Continue", { starting = true }) },
                            )
                        }
                    }
                    // The last day goes under the name, so the name is never cut short.
                    if (!i.isTv) ListRow(
                        "Log a watch", i.last.takeIf { it.isNotBlank() }?.let { "Last " + prettyDay(it) }, Icons.Rounded.EventAvailable,
                        onClick = { logging = true },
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
                        // Tap or hold a viewing to change its day, Rewatch, stars, Liked or review, or to delete it.
                        Box(Modifier.holdable({ editingViewing = v }) { editingViewing = v }) {
                            ListRow(
                                prettyDay(v.date),
                                listOfNotNull(if (v.rewatch) "Rewatch" else null, rv?.text?.ifBlank { null }).joinToString(" · ").ifBlank { null },
                                value = starText(v.rating).ifBlank { null },
                            )
                        }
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
                    // IMDb is in the header, fresh; the rest are as Reel wrote them.
                    val scores = listOfNotNull(
                        r.tomatoes.takeIf { it > 0 }?.let { "Tomatoes $it%" },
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
            if (i.tmdbId > 0 || film?.imdbId?.startsWith("tt") == true || i.reel?.imdbId?.startsWith("tt") == true) item("like") { MoreLikeThis(i.copy(found = i.found ?: film), shelf, onOpenFilm) }
            if (!owned && i.tmdbId > 0 && !i.isTv) item("add") {
                Column(Modifier.padding(horizontal = Space.gutter, vertical = Space.l)) {
                    PillButton("Add to watchlist", onClick = { toggleWant(ctx, i, film) })
                    Caption("Reel adds it the next time it opens.")
                }
            }
        }
    }
    androidx.compose.material3.SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
    }
    editingViewing?.let { v ->
        val here = i.movies.firstOrNull { !it.active && it.counted && isoDay(it.startedAt) == v.date }
        val review = here?.review?.ifBlank { null } ?: reviews.firstOrNull { it.date == v.date && it.episode.isBlank() }?.text.orEmpty()
        WatchSheet(
            "Edit this watch", prettyDay(v.date), pickDay = true,
            start = WatchLog(dayMs(v.date), v.rating, i.liked, review, v.rewatch),
            onDismiss = { editingViewing = null },
            onSave = { w -> editingViewing = null; saveViewing(ctx, i, film, v, w, review) },
            showRewatch = true,
            onDelete = {
                editingViewing = null
                val undo = deleteViewing(ctx, i, v)
                scope.launch {
                    snack.currentSnackbarData?.dismiss()
                    val res = snack.showSnackbar("Watch deleted", actionLabel = "Undo", duration = androidx.compose.material3.SnackbarDuration.Short)
                    if (res == androidx.compose.material3.SnackbarResult.ActionPerformed) undo()
                }
            },
        )
    }
    if (partialMenu) i.partial?.let { p ->
        SmoothSheet(onDismissRequest = { partialMenu = false }, sheetState = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(Modifier.navigationBarsPadding().padding(horizontal = Space.gutter).padding(bottom = Space.l)) {
                SheetHeader("Watched ${app.obsi.core.movie.WatchRule.progress(p)}", "Not finished · " + prettyDay(isoDay(p.startedAt)))
                GroupCard {
                    ListRow(Icons.Rounded.PlayCircleOutline, "Continue watching") { partialMenu = false; starting = true }
                    ListRow(Icons.Rounded.EventAvailable, "Log as watched", subtitle = "Adds it to the history and Reel") {
                        partialMenu = false; MovieMarker.setCounted(ctx, p.id, true)
                    }
                    ListRow(Icons.Rounded.Close, "Forget it", subtitle = "Its quotes stay") {
                        partialMenu = false; Movies.store(ctx).edit(p.id) { it.copy(playedMs = 0L) }
                    }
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
