@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package app.obsi.core.ui

import app.obsi.core.lock.PrivateMarks
import app.obsi.core.lock.PrivateMark
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.EventAvailable
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.FormatQuote
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.PlayCircleOutline
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.obsi.core.data.Highlight
import app.obsi.core.movie.CastMember
import app.obsi.core.movie.FilmInfo
import app.obsi.core.movie.Movie
import app.obsi.core.movie.MoreLike
import app.obsi.core.movie.MovieMarker
import app.obsi.core.movie.MovieShelf
import app.obsi.core.movie.MovieStats
import app.obsi.core.movie.Movies
import app.obsi.core.movie.OpenCatalog
import app.obsi.core.movie.PersonRef
import app.obsi.core.movie.SubtitleSources
import app.obsi.core.movie.Tmdb
import app.obsi.core.movie.Trailer
import app.obsi.core.obsidian.Sender
import app.obsi.core.obsidian.VaultNotes
import kotlinx.coroutines.launch

/** Tap, and hold for the actions. The hold buzzes once, like every list in the app. */
@Composable
internal fun Modifier.holdable(onHold: (() -> Unit)?, onClick: () -> Unit): Modifier {
    val source = remember { MutableInteractionSource() }
    return this.combinedClickable(
        source, androidx.compose.material3.ripple(),
        // combinedClickable gives the hold its own tick: a second one would buzz twice.
        onLongClick = onHold,
        onClick = onClick,
    )
}

/** Plays the trailer in the app's own player when it has one; else on YouTube. */
fun playTrailer(ctx: Context, idOrLink: String) {
    val id = Trailer.id(idOrLink) ?: return
    val host = ctx.applicationContext as? app.obsi.core.ObsiHost
    if (host?.playVideo(ctx, id) == true) return
    runCatching {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=$id")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

/**
 * The film in full: cast and trailer too. A film learned before cast and trailers came along is asked
 * for again, once each time the app runs.
 */
internal object FullFilms {
    private val kept = java.util.concurrent.ConcurrentHashMap<String, FilmInfo>()
    private val asked = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())

    fun now(i: MovieShelf.Item): FilmInfo? = kept[i.key] ?: i.film()

    /** True while a film still lacks its cast, trailer or IMDb id, so [get] will ask for the rest. */
    fun thin(f: FilmInfo): Boolean = f.cast.isEmpty() || f.trailer.isBlank() || f.imdbId.isBlank()

    /** True when [get] will answer at once: the film is complete, or it was already asked for this run. */
    fun ready(i: MovieShelf.Item): Boolean = kept.containsKey(i.key) || i.key in asked || now(i)?.let { !thin(it) } == true

    suspend fun get(ctx: Context, i: MovieShelf.Item): FilmInfo? {
        kept[i.key]?.let { return it }
        val f = i.film() ?: return null
        if (!thin(f) || !asked.add(i.key)) return f
        val key = SubtitleSources.tmdbKey(ctx)
        val d = if (key.isNotBlank() && f.tmdbId > 0) runCatching { Tmdb(key).let { t -> if (i.isTv) t.tvDetails(f.tmdbId) else t.details(f.tmdbId) } }.getOrNull()
        // No key, or no TMDB number: IMDb has the story, length, genres and cast too.
        else f.imdbId.ifBlank { i.reel?.imdbId.orEmpty() }.takeIf { it.startsWith("tt") }?.let { app.obsi.core.movie.ImdbLists.details(it) }
            ?.let { m -> m.copy(tmdbId = f.tmdbId, title = f.title.ifBlank { m.title }, tv = f.tv || m.tv) }
        d ?: return f
        // No trailer from TMDB: ask YouTube for one, when this app can search it.
        val trailer = d.trailer.ifBlank {
            (ctx.applicationContext as? app.obsi.core.ObsiHost)?.let { h ->
                runCatching { h.findVideo(listOf(d.title.ifBlank { i.title }, if (d.year > 0) d.year.toString() else "", "official trailer").filter { it.isNotBlank() }.joinToString(" ")) }.getOrNull()
            }.orEmpty()
        }
        val full = d.copy(poster = d.poster.ifBlank { f.poster }, guide = f.guide.ifEmpty { d.guide }, guideAt = maxOf(f.guideAt, d.guideAt), trailer = trailer)
        kept[i.key] = full
        // Keep it on this app's movies of the film, so the next run has it without asking.
        i.movies.forEach { m -> Movies.store(ctx).edit(m.id) { it.copy(film = full.copy(guide = it.film?.guide?.ifEmpty { null } ?: full.guide)) } }
        return full
    }
}

/** Saves a watch logged by hand, then the note, so Reel gets it. */
internal fun logWatch(ctx: Context, i: MovieShelf.Item, film: FilmInfo?, w: WatchLog) {
    val m = Movie(
        id = Movies.newId(), title = i.title, year = i.year, startedAt = w.day, endedAt = w.day + 1, mode = Movies.CLOCK,
        tmdbId = i.tmdbId, film = film, rating = w.rating, liked = w.liked, unliked = !w.liked && i.liked, review = w.review,
    )
    Movies.store(ctx).add(m)
    // Watched now, so it leaves the watchlist.
    if (i.want != null) MovieMarker.drop(ctx, i.tmdbId, inReel = false)
    MovieMarker.rate(ctx, m.id) { it }
}

/** Liked on, or off. Off is written as "liked: false", so Reel takes it off too. */
internal fun toggleLiked(ctx: Context, i: MovieShelf.Item, film: FilmInfo?) {
    val m = verdictMovie(ctx, i, film)
    val l = !i.liked
    MovieMarker.rate(ctx, m.id) { it.copy(liked = l, unliked = !l) }
}

/** The quote to share for a film: the first in the film, from the newest movie with quotes. */
internal fun bestQuote(i: MovieShelf.Item): Pair<Movie, Highlight>? =
    i.movies.firstOrNull { it.quotes.isNotEmpty() }?.let { m ->
        m.quotes.minByOrNull { app.obsi.core.movie.quoteOrder(it.startSec) }?.let { m to it }
    }

/**
 * Hold a film anywhere on the Movies screen: everything you can do with it, in one sheet. The same
 * choices as the film page, so nothing is only in one place.
 */
@Composable
internal fun FilmActionsSheet(
    i: MovieShelf.Item, onDismiss: () -> Unit, onOpen: () -> Unit, onOpenMovie: (String) -> Unit,
    onNotInterested: (() -> Unit)? = null,
) {
    val ctx = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    var film by remember(i.key) { mutableStateOf(FullFilms.now(i)) }
    LaunchedEffect(i.key) { film = FullFilms.get(ctx, i) }
    var logging by remember { mutableStateOf(false) }
    var starting by remember { mutableStateOf(false) }
    val watched = i.last.isNotBlank() || i.viewings.isNotEmpty()
    val vault = (ctx.applicationContext as app.obsi.core.ObsiHost).settings.value
    val trailer = film?.trailer?.ifBlank { null } ?: i.reel?.trailer?.ifBlank { null }
    val quote = bestQuote(i)
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = false)
    // Share a quote opens the card editor in place of this sheet; closing the editor closes both.
    val share = rememberQuoteShare()
    var sharing by remember { mutableStateOf(false) }
    val shareClosed = sharing && share.open == null
    LaunchedEffect(shareClosed) { if (shareClosed) onDismiss() }

    if (!logging && !starting && !sharing) SmoothSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = Space.gutter).padding(bottom = Space.l)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = Space.m)) {
                Poster(i.poster.ifBlank { film?.poster.orEmpty() }, Modifier.width(48.dp).height(72.dp))
                Column(Modifier.weight(1f).padding(start = Space.l)) {
                    Text(i.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val line = listOfNotNull(i.year.takeIf { it > 0 }?.toString(), if (i.isTv) "Series" else null, shelfLine(i).ifBlank { null }).joinToString(" · ")
                    if (line.isNotBlank()) Text(line, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    imdbFor(film?.imdbId?.ifBlank { null } ?: i.reel?.imdbId.orEmpty(), i.tmdbId, i.isTv, i.reel?.imdbRating ?: 0.0, i.title, i.year)?.let { ImdbLine(it, Modifier.padding(top = Space.xs)) }
                }
            }
            GroupCard {
                ListRow("Open", null, Icons.Rounded.Movie, onClick = { onDismiss(); onOpen() })
                val active = i.movies.firstOrNull { it.active }
                if (active != null) ListRow("Mark quotes", "Watching now", Icons.Rounded.FormatQuote, onClick = { onDismiss(); onOpenMovie(active.id) })
                else ListRow(if (i.isTv) "Watch an episode" else "Mark quotes", null, Icons.Rounded.FormatQuote, onClick = { starting = true })
                if (trailer != null) ListRow("Trailer", null, Icons.Rounded.PlayCircleOutline, onClick = { onDismiss(); playTrailer(ctx, trailer) })
            }
            if (!i.isTv) GroupCard(Modifier.padding(top = Space.m)) {
                ListRow(if (watched) "Log another watch" else "Log a watch", null, Icons.Rounded.EventAvailable, onClick = { logging = true })
                if (watched || i.liked) ListRow(
                    if (i.liked) "Liked" else "Like", null, if (i.liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    onClick = { toggleLiked(ctx, i, film); onDismiss() },
                )
                if (!watched && i.tmdbId > 0) ListRow(
                    if (i.onWatchlist) "Take off the watchlist" else "Add to watchlist", null,
                    if (i.onWatchlist) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                    onClick = { toggleWant(ctx, i, film); onDismiss() },
                )
                if (onNotInterested != null) ListRow(
                    "Not interested", "Discover stops showing it", Icons.Rounded.VisibilityOff,
                    onClick = { onNotInterested(); onDismiss() },
                )
            }
            if (quote != null || (i.reel != null && VaultNotes.hasVault(vault))) GroupCard(Modifier.padding(top = Space.m)) {
                if (quote != null) ListRow("Share a quote", "“${quote.second.text}”", Icons.Rounded.Image, onClick = {
                    sharing = true
                    share.card(QuoteShares.ofFilm(i, quote.first, quote.second))
                })
                val r = i.reel
                if (r != null && VaultNotes.hasVault(vault)) ListRow("Open note", null, Icons.AutoMirrored.Rounded.OpenInNew, onClick = {
                    onDismiss(); Sender.openNote(ctx, VaultNotes.vaultName(vault), r.path)
                })
            }
            // Private: the film leaves every list, Discover and search, and opens only in Settings › Private.
            val hiddenMarks by PrivateMarks.hidden.collectAsState()
            val privateOpen by app.obsi.core.lock.PrivateLock.revealed.collectAsState()
            if (PrivateMark.keyOf(PrivateMovies.KIND, PrivateMovies.idOf(i)) !in hiddenMarks) GroupCard(Modifier.padding(top = Space.m)) {
                ListRow("Make private", "Hide it here. Open it in Settings › Private.", Icons.Rounded.Lock, onClick = {
                    PrivateMovies.makePrivate(ctx, i) { onDismiss() }
                })
            } else if (privateOpen) GroupCard(Modifier.padding(top = Space.m)) {
                // Seen while Private is open. Without the PIN nobody may undo it.
                ListRow("Make not private", "It stays in your lists when Private locks.", Icons.Rounded.LockOpen, onClick = {
                    makeNotPrivateNow(ctx, PrivateMovies.KIND, PrivateMovies.idOf(i)) { onDismiss() }
                })
            }
        }
    }
    if (logging) WatchSheet(
        "Log a watch", if (i.viewings.isEmpty()) "First viewing" else "Rewatch · seen ${i.viewings.size} ${if (i.viewings.size == 1) "time" else "times"}",
        pickDay = true, start = WatchLog(System.currentTimeMillis(), 0.0, i.liked, ""),
        onDismiss = { logging = false; onDismiss() },
        onSave = { w -> logWatch(ctx, i, film, w); logging = false; onDismiss() },
    )
    if (starting) MovieStartSheet(
        onDismiss = { starting = false; onDismiss() },
        onStarted = { id -> starting = false; onDismiss(); onOpenMovie(id) },
        preset = film ?: i.film(), presetTv = i.isTv,
    )
}

/** The cast, with their photos, in one row you swipe. A tap opens the person's page, here in the app. */
@Composable
internal fun CastRow(cast: List<CastMember>, onOpen: (PersonRef) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.padding(vertical = Space.s)) {
        GroupLabel("Cast", Modifier.padding(horizontal = Space.gutter))
        LazyRow(contentPadding = PaddingValues(horizontal = Space.gutter), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
            items(cast, key = { it.name + it.character }, contentType = { "person" }) { c ->
                Column(
                    Modifier.width(76.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(Radius.thumb))
                        .holdable(null) { onOpen(c.person) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(Modifier.size(64.dp).clip(CircleShape)) {
                        Surface(color = scheme.surfaceContainerHigh, modifier = Modifier.matchParentSize()) {}
                        if (c.photo.isNotBlank()) coil3.compose.AsyncImage(
                            model = if (c.photo.startsWith("/")) Tmdb.poster(c.photo, "w185") else c.photo,
                            contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize(),
                        ) else Text(
                            c.name.split(' ').mapNotNull { it.firstOrNull()?.uppercase() }.take(2).joinToString(""),
                            Modifier.align(Alignment.Center), style = MaterialTheme.typography.titleMedium, color = scheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.height(Space.xs))
                    // Two lines for the name and one for the role, always, so every cell is the same height.
                    Text(c.name, style = MaterialTheme.typography.bodySmall, minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                    Text(
                        c.character.ifBlank { " " }, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

/** The cast row before the cast is known: grey circles, the same height as the real row, so nothing jumps. */
@Composable
internal fun CastRowWaiting() {
    val grey = MaterialTheme.colorScheme.surfaceContainerHigh
    Column(Modifier.padding(vertical = Space.s)) {
        GroupLabel("Cast", Modifier.padding(horizontal = Space.gutter))
        Row(Modifier.padding(horizontal = Space.gutter), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
            repeat(5) {
                Column(Modifier.width(76.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(64.dp).clip(CircleShape).background(grey))
                    Spacer(Modifier.height(Space.xs))
                    Box(contentAlignment = Alignment.Center) {
                        Text(" ", style = MaterialTheme.typography.bodySmall, minLines = 2)
                        Box(Modifier.width(56.dp).height(10.dp).clip(CircleShape).background(grey))
                    }
                    Text(" ", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

/**
 * Films like this one, as a row that never ends (see [MoreLike]). The page starts it when it opens, so it is
 * there before you scroll down; until the first films come, grey posters hold its place. Hold a poster for
 * the same actions as anywhere else.
 */
@Composable
internal fun MoreLikeThis(
    like: MoreLike.Like, tv: Boolean, itemOf: (FilmInfo) -> MovieShelf.Item,
    onPick: (FilmInfo) -> Unit, onHold: (MovieShelf.Item) -> Unit, onNearEnd: () -> Unit,
) {
    if (like.done && like.films.isEmpty()) return
    val ctx = androidx.compose.ui.platform.LocalContext.current
    remember { app.obsi.core.movie.MovieFilters.load(ctx) }
    val filter by app.obsi.core.movie.MovieFilters.current.collectAsState()
    val guidesRead by app.obsi.core.movie.ReelLibrary.guidesRead.collectAsState()
    val ratings = ImdbSnap.ratings.value
    // The Movies filter, the same one the lists use.
    val films = remember(like.films, filter, ratings, guidesRead) {
        if (filter.isEmpty) like.films else like.films.filter { f -> filter.keeps(filterFacts(ctx, f.imdb, f.id, f.tv, f.title, f.year)) }
    }
    if (like.done && films.isEmpty()) return
    // The filter hid most of a page: ask for more until there is enough to scroll.
    LaunchedEffect(films.size, like.films.size, like.done) { if (films.size < FILL && !like.done && like.films.size < FILL_MAX) onNearEnd() }
    val state = androidx.compose.foundation.lazy.rememberLazyListState()
    val near by remember(films.size) {
        androidx.compose.runtime.derivedStateOf { films.isNotEmpty() && (state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= films.size - 6 }
    }
    LaunchedEffect(near, films.size) { if (near && !like.done) onNearEnd() }
    Column(Modifier.padding(vertical = Space.s)) {
        GroupLabel("More like this", Modifier.padding(horizontal = Space.gutter), trailing = if (!filter.isEmpty) "Filtered" else null)
        if (films.isEmpty()) Row(Modifier.padding(horizontal = Space.gutter), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
            repeat(4) { Box(Modifier.width(96.dp)) { PosterWaiting() } }
        } else LazyRow(state = state, contentPadding = PaddingValues(horizontal = Space.gutter), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
            items(films, key = { app.obsi.core.movie.MovieDiscover.keyOf(it) }, contentType = { "poster" }) { f ->
                val info = remember(f) { FilmInfo(tmdbId = f.id, imdbId = f.imdb, title = f.title, year = f.year, poster = f.poster, tv = if (f.id > 0) f.tv || tv else f.tv) }
                val item = remember(info, itemOf) { itemOf(info) }
                Box(Modifier.width(96.dp)) { PosterCell(item, onHold = { onHold(item) }) { onPick(info) } }
            }
            if (!like.done) item("more", contentType = "wait") { Box(Modifier.width(96.dp)) { PosterWaiting() } }
        }
    }
}

/**
 * A series' episodes, a season at a time, with the next one to watch on top. TMDB when there is a key;
 * TVmaze (free, no key) when there is not. A tap starts that episode.
 */
@Composable
internal fun EpisodesSection(i: MovieShelf.Item, imdbId: String, onWatch: (season: Int, episode: Int) -> Unit) {
    val ctx = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    // Season → its episodes' names. Filled from one source.
    var all by remember(i.key) { mutableStateOf<Map<Int, List<String>>?>(null) }
    var counts by remember(i.key) { mutableStateOf<Map<Int, Int>>(emptyMap()) }
    var season by remember(i.key) { mutableIntStateOf(0) }
    val key = remember { SubtitleSources.tmdbKey(ctx) }
    LaunchedEffect(i.key) {
        if (key.isNotBlank() && i.tmdbId > 0) {
            val s = runCatching { Tmdb(key).seasons(i.tmdbId) }.getOrDefault(emptyList()).filter { it.n > 0 }
            if (s.isNotEmpty()) { counts = s.associate { it.n to it.episodes }; all = emptyMap(); return@LaunchedEffect }
        }
        if (imdbId.isNotBlank()) {
            val show = runCatching { OpenCatalog.show(imdbId) }.getOrNull()
            val eps = show?.let { runCatching { OpenCatalog.episodes(it.tvmazeId) }.getOrDefault(emptyList()) }.orEmpty()
            val by = eps.filter { it.season > 0 }.groupBy { it.season }.mapValues { (_, l) -> l.sortedBy { it.number }.map { it.name } }
            counts = by.mapValues { it.value.size }; all = by
        } else all = emptyMap()
    }
    // What you watched here, by season and episode.
    val seen = remember(i.movies) { i.movies.filter { it.show && it.season > 0 }.map { it.season to it.episode }.toSet() }
    val last = remember(i.movies, i.reel) {
        i.movies.filter { it.show && it.season > 0 }.maxByOrNull { it.startedAt }?.let { it.season to it.episode }
            ?: i.reel?.lastEpisode?.let(MovieStats::parseEpisode)
    }
    val next = remember(last, counts) {
        if (counts.isEmpty()) null else last?.let { MovieStats.nextEpisode(it.first, it.second, counts) } ?: (counts.keys.minOrNull()?.let { it to 1 })
    }
    LaunchedEffect(counts, next) { if (season == 0 && counts.isNotEmpty()) season = next?.first ?: counts.keys.min() }
    // TMDB names come a season at a time.
    var names by remember(i.key, season) { mutableStateOf<List<String>>(all?.get(season).orEmpty()) }
    LaunchedEffect(i.key, season, all) {
        val have = all?.get(season)
        if (have != null) { names = have; return@LaunchedEffect }
        if (season > 0 && key.isNotBlank() && i.tmdbId > 0) names = runCatching { Tmdb(key).episodes(i.tmdbId, season) }.getOrDefault(emptyList()).sortedBy { it.n }.map { it.name }
    }

    if (all == null) {
        Section("Episodes") { LinearProgressIndicator(Modifier.fillMaxWidth().padding(Space.l)) }
        return
    }
    if (counts.isEmpty()) return
    if (next != null) Section("Up next") {
        val name = (if (next.first == season) names.getOrNull(next.second - 1) else all?.get(next.first)?.getOrNull(next.second - 1)).orEmpty()
        ListRow(
            "Season ${next.first}, episode ${next.second}", name.ifBlank { null }, Icons.Rounded.SkipNext,
            onClick = { onWatch(next.first, next.second) }, trailing = { RowAction("Watch", { onWatch(next.first, next.second) }) },
        )
    }
    Section(
        "Episodes",
        action = if (counts.size > 1) ({
            MenuChip(counts.keys.sorted().map { MenuChoice(it.toString(), "Season $it", counts[it]) }, season.toString(), { season = it.toInt() })
        }) else null,
    ) {
        val n = maxOf(names.size, counts[season] ?: 0)
        if (n == 0) ListRow("No episodes listed yet", null)
        (1..n).forEach { e ->
            val done = (season to e) in seen
            ListRow(
                "$e. " + names.getOrNull(e - 1).orEmpty().ifBlank { "Episode $e" }, null,
                onClick = { onWatch(season, e) },
                trailing = if (done) ({ Icon(Icons.Rounded.CheckCircle, "Watched", Modifier.padding(end = Space.s), tint = scheme.primary) }) else null,
            )
        }
    }
}

/** Every viewing, newest first, under its month. */
@Composable
internal fun DiaryList(entries: List<MovieStats.Entry>, onOpen: (MovieShelf.Item) -> Unit, onHold: (MovieShelf.Item) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val byMonth = remember(entries) { entries.groupBy { it.viewing.date.take(7) } }
    Column {
        byMonth.forEach { (month, list) ->
            GroupLabel(monthName(month), Modifier.padding(top = Space.m), trailing = list.size.toString())
            list.forEach { e ->
                Row(
                    Modifier.fillMaxWidth().holdable({ onHold(e.item) }) { onOpen(e.item) }.padding(vertical = Space.s),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        e.viewing.date.takeLast(2).trimStart('0'), Modifier.width(32.dp),
                        style = MaterialTheme.typography.titleMedium, color = scheme.onSurfaceVariant, textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.width(Space.m))
                    Poster(e.item.poster, Modifier.width(36.dp).height(54.dp))
                    Column(Modifier.weight(1f).padding(start = Space.l)) {
                        Text(e.item.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val line = listOfNotNull(
                            starText(e.viewing.rating.takeIf { it > 0 } ?: e.item.rating).ifBlank { null },
                            if (e.item.liked) "♥" else null, if (e.viewing.rewatch) "Rewatch" else null,
                        ).joinToString("  ")
                        if (line.isNotBlank()) Text(line, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

private fun monthName(ym: String): String = runCatching {
    val d = java.text.SimpleDateFormat("yyyy-MM", java.util.Locale.US).parse(ym)!!
    java.text.SimpleDateFormat("MMMM yyyy", java.util.Locale.getDefault()).format(d)
}.getOrDefault(ym)

/** Your year in films: a few big numbers, a month bar, and what you watched most. */
@Composable
internal fun StatsPanel(shelf: List<MovieShelf.Item>) {
    val scheme = MaterialTheme.colorScheme
    val years = remember(shelf) { MovieStats.years(shelf) }
    var year by remember(years) { mutableIntStateOf(years.firstOrNull() ?: 0) }
    val s = remember(shelf, year) { MovieStats.of(shelf, year) }
    Column(verticalArrangement = Arrangement.spacedBy(Space.m)) {
        if (years.size > 1) MenuChip(
            years.map { MenuChoice(it.toString(), it.toString()) } + MenuChoice("0", "All time"), year.toString(), { year = it.toInt() },
        )
        GroupCard {
            Row(Modifier.fillMaxWidth().padding(vertical = Space.l), horizontalArrangement = Arrangement.SpaceEvenly) {
                BigNumber(s.films.toString(), if (s.films == 1) "film" else "films")
                BigNumber(MovieStats.hours(s.minutes), "watching")
                BigNumber(if (s.average > 0) "%.1f".format(s.average) else "–", "average ★")
            }
        }
        if (s.viewings > 0) GroupCard {
            Column(Modifier.padding(Space.l)) {
                Text("By month", style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
                Spacer(Modifier.height(Space.m))
                val top = (s.months.maxOrNull() ?: 0).coerceAtLeast(1)
                Row(Modifier.fillMaxWidth().height(96.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Bottom) {
                    s.months.forEachIndexed { n, c ->
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(
                                Modifier.fillMaxWidth().height((72f * c / top).dp.coerceAtLeast(2.dp))
                                    .clip(androidx.compose.foundation.shape.RoundedCornerShape(4.dp)),
                            ) { Surface(color = if (c > 0) scheme.primary else scheme.surfaceContainerHighest, modifier = Modifier.matchParentSize()) {} }
                            Text("JFMAMJJASOND"[n].toString(), style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
        Group(if (year != 0) "$year in numbers" else "In numbers") {
            ListRow("Viewings", null, value = s.viewings.toString())
            ListRow("Liked", null, value = s.loved.toString())
            ListRow("Rated", null, value = s.rated.toString())
            ListRow("Quotes marked", null, value = s.quotes.toString())
        }
        if (s.genres.isNotEmpty()) Group("Most watched kinds") { s.genres.forEach { (g, n) -> ListRow(g, null, value = n.toString()) } }
        if (s.rewatched.isNotEmpty()) Group("Watched again") { s.rewatched.forEach { (t, n) -> ListRow(t, null, value = "$n times") } }
    }
}

/** A title and a card, for a list that already has its side margins. */
@Composable
private fun Group(title: String, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Column { GroupLabel(title); GroupCard(content = content) }
}

@Composable
private fun BigNumber(value: String, label: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = MaterialTheme.typography.headlineSmall)
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
