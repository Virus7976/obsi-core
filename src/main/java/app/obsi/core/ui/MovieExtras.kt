@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package app.obsi.core.ui

import app.obsi.core.lock.PrivateMarks
import app.obsi.core.lock.PrivateMark
import androidx.compose.material.icons.rounded.Lock
import android.content.Context
import android.content.Intent
import android.net.Uri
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.obsi.core.movie.CastMember
import app.obsi.core.movie.FilmInfo
import app.obsi.core.movie.Movie
import app.obsi.core.movie.MovieMarker
import app.obsi.core.movie.MovieShelf
import app.obsi.core.movie.MovieStats
import app.obsi.core.movie.Movies
import app.obsi.core.movie.OpenCatalog
import app.obsi.core.movie.SubtitleSources
import app.obsi.core.movie.Tmdb
import app.obsi.core.movie.Trailer
import app.obsi.core.obsidian.Sender
import app.obsi.core.obsidian.VaultNotes
import kotlinx.coroutines.launch

/** Tap, and hold for the actions. The hold buzzes once, like every list in the app. */
@Composable
internal fun Modifier.holdable(onHold: (() -> Unit)?, onClick: () -> Unit): Modifier {
    val haptic = LocalHapticFeedback.current
    val source = remember { MutableInteractionSource() }
    return this.combinedClickable(
        source, androidx.compose.material3.ripple(),
        onLongClick = onHold?.let { h -> { haptic.performHapticFeedback(HapticFeedbackType.LongPress); h() } },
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

    suspend fun get(ctx: Context, i: MovieShelf.Item): FilmInfo? {
        kept[i.key]?.let { return it }
        val f = i.film() ?: return null
        val thin = f.cast.isEmpty() || f.trailer.isBlank() || f.imdbId.isBlank()
        if (!thin || !asked.add(i.key)) return f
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
internal fun bestQuote(i: MovieShelf.Item): Pair<Movie, String>? =
    i.movies.firstOrNull { it.quotes.isNotEmpty() }?.let { m ->
        m.quotes.minByOrNull { app.obsi.core.movie.quoteOrder(it.startSec) }?.let { m to it.text }
    }

/** Shares one quote as a picture card, with the poster. */
internal suspend fun shareQuoteCard(ctx: Context, quote: String, i: MovieShelf.Item, m: Movie?, dark: Boolean) {
    val detail = listOfNotNull(
        i.year.takeIf { it > 0 }?.toString(),
        m?.takeIf { it.show && it.season > 0 }?.let { "S${it.season} E${it.episode}" },
    ).joinToString(" · ")
    val poster = i.poster.ifBlank { m?.film?.poster.orEmpty() }
    QuoteCard.share(ctx, quote, i.title, detail, if (poster.startsWith("/")) Tmdb.poster(poster, "w500") else poster, dark)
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
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.surface.luminance() < 0.5f
    var film by remember(i.key) { mutableStateOf(FullFilms.now(i)) }
    LaunchedEffect(i.key) { film = FullFilms.get(ctx, i) }
    var logging by remember { mutableStateOf(false) }
    var starting by remember { mutableStateOf(false) }
    val watched = i.last.isNotBlank() || i.viewings.isNotEmpty()
    val vault = (ctx.applicationContext as app.obsi.core.ObsiHost).settings.value
    val trailer = film?.trailer?.ifBlank { null } ?: i.reel?.trailer?.ifBlank { null }
    val quote = bestQuote(i)
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = false)

    if (!logging && !starting) SmoothSheet(onDismissRequest = onDismiss, sheetState = sheet) {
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
                if (quote != null) ListRow("Share a quote", "“${quote.second}”", Icons.Rounded.Image, onClick = {
                    scope.launch { shareQuoteCard(ctx, quote.second, i, quote.first, dark) }; onDismiss()
                })
                val r = i.reel
                if (r != null && VaultNotes.hasVault(vault)) ListRow("Open note", null, Icons.AutoMirrored.Rounded.OpenInNew, onClick = {
                    onDismiss(); Sender.openNote(ctx, VaultNotes.vaultName(vault), r.path)
                })
            }
            // Private: the film leaves every list, Discover and search, and opens only in Settings › Private.
            val hiddenMarks by PrivateMarks.hidden.collectAsState()
            if (PrivateMark.keyOf(PrivateMovies.KIND, PrivateMovies.idOf(i)) !in hiddenMarks) GroupCard(Modifier.padding(top = Space.m)) {
                ListRow("Make private", "Hide it here. Open it in Settings › Private.", Icons.Rounded.Lock, onClick = {
                    PrivateMovies.makePrivate(ctx, i) { onDismiss() }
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

/** The cast, with their photos, in one row you swipe. A tap looks the person up. */
@Composable
internal fun CastRow(cast: List<CastMember>) {
    val ctx = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.padding(vertical = Space.s)) {
        GroupLabel("Cast", Modifier.padding(horizontal = Space.gutter))
        LazyRow(contentPadding = PaddingValues(horizontal = Space.gutter), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
            items(cast, key = { it.name + it.character }) { c ->
                Column(
                    Modifier.width(76.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(Radius.thumb))
                        .holdable(null) { openLink(ctx, "https://www.themoviedb.org/search/person?query=" + Uri.encode(c.name)) },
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
                    Text(c.name, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                    if (c.character.isNotBlank()) Text(
                        c.character, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

/** Films like this one, from TMDB. Nothing shows when there is no key or no answer. */
@Composable
internal fun MoreLikeThis(i: MovieShelf.Item, shelf: List<MovieShelf.Item>, onPick: (FilmInfo) -> Unit) {
    val ctx = LocalContext.current
    var films by remember(i.key) { mutableStateOf<List<Tmdb.Film>>(emptyList()) }
    LaunchedEffect(i.key) {
        val key = SubtitleSources.tmdbKey(ctx)
        if (key.isNotBlank() && i.tmdbId > 0) {
            val path = (if (i.isTv) "tv/" else "movie/") + i.tmdbId + "/recommendations"
            films = runCatching { Tmdb(key).list(path) }.getOrDefault(emptyList()).filter { it.id != i.tmdbId }.take(12)
            return@LaunchedEffect
        }
        // No key: IMDb's own "more like this".
        val imdb = i.reel?.imdbId?.ifBlank { null } ?: i.film()?.imdbId.orEmpty()
        if (imdb.startsWith("tt")) films = runCatching { app.obsi.core.movie.ImdbLists.page(app.obsi.core.movie.ImdbLists.Query(like = imdb)).films }
            .getOrDefault(emptyList()).filter { it.imdb != imdb }.take(12)
    }
    if (films.isEmpty()) return
    Column(Modifier.padding(vertical = Space.s)) {
        GroupLabel("More like this", Modifier.padding(horizontal = Space.gutter))
        LazyRow(contentPadding = PaddingValues(horizontal = Space.gutter), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
            items(films, key = { app.obsi.core.movie.MovieDiscover.keyOf(it) }) { f ->
                val info = FilmInfo(tmdbId = f.id, imdbId = f.imdb, title = f.title, year = f.year, poster = f.poster, tv = if (f.id > 0) f.tv || i.isTv else f.tv)
                val item = shelf.firstOrNull { f.id > 0 && it.tmdbId == f.id && it.isTv == info.tv } ?: MovieShelf.found(info)
                Box(Modifier.width(96.dp)) { PosterCell(item) { onPick(info) } }
            }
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

/** Shares a quote from one movie as a picture card. */
internal suspend fun shareMovieQuote(ctx: Context, quote: String, m: Movie, dark: Boolean) {
    val detail = listOfNotNull(
        m.year.takeIf { it > 0 }?.toString(),
        m.takeIf { it.show && it.season > 0 }?.let { "S${it.season} E${it.episode}" + it.episodeName.ifBlank { null }?.let { n -> " · $n" }.orEmpty() },
    ).joinToString(" · ")
    val poster = m.film?.poster.orEmpty()
    QuoteCard.share(ctx, quote, m.title, detail, if (poster.startsWith("/")) Tmdb.poster(poster, "w500") else poster, dark)
}
