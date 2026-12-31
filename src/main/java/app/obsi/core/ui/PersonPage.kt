package app.obsi.core.ui

import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.animation.animateContentSize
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.obsi.core.movie.Credit
import app.obsi.core.movie.FilmInfo
import app.obsi.core.movie.ImdbRatings
import app.obsi.core.movie.MovieShelf
import app.obsi.core.movie.People
import app.obsi.core.movie.Person
import app.obsi.core.movie.PersonRef
import app.obsi.core.movie.Tmdb
import kotlinx.coroutines.CancellationException

/** A person's photo address: a TMDB profile path at a size that stays sharp in the header, or IMDb's own. */
internal fun personPhoto(path: String, size: String = "h632"): String = if (path.startsWith("/")) Tmdb.poster(path, size) else path

/** "Born 12 Nov 1980", or "12 Nov 1940 – 3 Jan 2020". "" when not known. */
internal fun bornLine(p: Person): String {
    fun day(x: String) = if (x.length == 10) prettyDay(x) else x
    return when {
        p.born.isNotBlank() && p.died.isNotBlank() -> "${day(p.born)} – ${day(p.died)}"
        p.born.isNotBlank() -> "Born " + day(p.born)
        p.died.isNotBlank() -> "Died " + day(p.died)
        else -> ""
    }
}

/**
 * One person, inside the Movies screen like a film: photo, years, where they were born, what they are known
 * for, their story, then every film and series, newest first. A tap opens a title in the same stack, so Back
 * comes back here; a hold gives the same actions as any poster. The web is only in the ⋮ menu.
 */
@Composable
internal fun PersonPage(
    ref: PersonRef, onBack: () -> Unit, itemOf: (FilmInfo) -> MovieShelf.Item,
    onOpenFilm: (FilmInfo) -> Unit, onHold: (MovieShelf.Item) -> Unit,
) {
    val ctx = LocalContext.current
    var person by remember(ref.key) { mutableStateOf(People.now(ref)) }
    var problem by remember(ref.key) { mutableStateOf<String?>(null) }
    var tries by remember(ref.key) { mutableIntStateOf(0) }
    LaunchedEffect(ref.key, tries) {
        problem = null
        try {
            val p = People.get(ctx, ref)
            person = p
            // Every title's rating in one round now, so the rows below never ask one by one as you scroll.
            ImdbRatings.ask(ctx, p.credits.map { ImdbRatings.Ask(it.imdbId, it.tmdbId, it.tv, it.title, it.year) })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (person == null) problem = e.message?.ifBlank { null } ?: "Could not load this page."
        }
    }
    val p = person
    val groups = remember(p) { p?.let { People.filmography(it.credits) }.orEmpty() }
    var menu by remember { mutableStateOf(false) }
    // "Known for" (TMDB's or IMDb's pick) or their best on IMDb; the films sorted newest first or by IMDb rating.
    var topRated by rememberSaveable(ref.key) { mutableStateOf(false) }
    var byImdb by rememberSaveable { mutableStateOf(false) }
    var down by rememberSaveable { mutableStateOf(true) }
    remember { app.obsi.core.movie.MovieFilters.load(ctx) }
    val filter by app.obsi.core.movie.MovieFilters.current.collectAsState()
    @Suppress("UNUSED_VARIABLE") val guidesRead by app.obsi.core.movie.ReelLibrary.guidesRead.collectAsState()

    // Worked out in composition, not remembered: the films sort and filter again as ratings come in.
    val shown = groups.map { g ->
        val kept = if (filter.isEmpty) g.credits else g.credits.filter { c -> filter.keeps(filterFacts(ctx, c.imdbId, c.tmdbId, c.tv, c.title, c.year)) }
        g to if (byImdb) {
            val (rated, none) = kept.partition { c -> ratingNow(c.imdbId, c.tmdbId, c.tv, c.title, c.year) != null }
            rated.sortedBy { c -> ratingNow(c.imdbId, c.tmdbId, c.tv, c.title, c.year)?.score ?: 0.0 }.let { if (down) it.reversed() else it } + none
        } else if (down) kept else kept.reversed()
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        SheetHeader(
            p?.name ?: ref.name, null, onBack = onBack, modifier = Modifier.padding(end = Space.xs),
            trailing = {
                val imdb = p?.imdbId?.ifBlank { null } ?: ref.imdbId.takeIf { it.startsWith("nm") }
                val tmdb = p?.tmdbId?.takeIf { it > 0 } ?: ref.tmdbId.takeIf { it > 0 }
                if (imdb != null || tmdb != null) Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "More") }
                    DrawerMenu(menu, { menu = false }) {
                        MenuLabel("Look it up")
                        if (imdb != null) MenuItem({ Text("Open on IMDb") }, { menu = false; openLink(ctx, "https://www.imdb.com/name/$imdb/") })
                        if (tmdb != null) MenuItem({ Text("Open on TMDB") }, { menu = false; openLink(ctx, "https://www.themoviedb.org/person/$tmdb") })
                    }
                }
            },
        )
        LazyColumn(Modifier.fillMaxSize(), state = rememberLazyListState(), contentPadding = PaddingValues(bottom = Space.xxl)) {
            if (p == null) {
                if (problem != null) item("problem", contentType = "problem") {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = Space.gutter + Space.xs, vertical = Space.l),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(problem.orEmpty(), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        RowAction("Try again", { tries++ })
                    }
                } else {
                    item("head-wait", contentType = "head") { PersonHeaderWaiting() }
                    item("known-wait", contentType = "known") { DiscoverRowWaiting(96.dp) }
                    items(6, key = { "row-wait$it" }, contentType = { "credit" }) { n -> CreditRowWaiting(first = n == 0, last = n == 5) }
                }
                return@LazyColumn
            }
            item("head", contentType = "head") { PersonHeader(p) }
            if (p.knownFor.isNotEmpty()) item("known", contentType = "known") {
                // Their best on IMDb: enough votes that a tiny film rated by a few fans does not top it.
                val best = p.credits.distinctBy { it.key }
                    .mapNotNull { c -> ratingNow(c.imdbId, c.tmdbId, c.tv, c.title, c.year)?.takeIf { it.votes >= TOP_VOTES }?.let { c to it.score } }
                    .sortedByDescending { it.second }.take(15).map { it.first }
                val row = if (topRated && best.isNotEmpty()) best else p.knownFor
                Column(Modifier.padding(vertical = Space.s)) {
                    GroupLabel(
                        if (topRated && best.isNotEmpty()) "Top rated on IMDb" else "Known for", Modifier.padding(horizontal = Space.gutter),
                        trailing = if (best.isEmpty()) null else if (topRated) "Known for" else "Top rated",
                        onTrailing = if (best.isEmpty()) null else ({ topRated = !topRated }),
                    )
                    LazyRow(contentPadding = PaddingValues(horizontal = Space.gutter), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                        items(row, key = { it.key }, contentType = { "poster" }) { c ->
                            val item = remember(c, itemOf) { itemOf(c.film()) }
                            Box(Modifier.width(96.dp)) { PosterCell(item, onHold = { onHold(item) }) { onOpenFilm(c.film()) } }
                        }
                    }
                }
            }
            if (groups.isNotEmpty()) item("tools", contentType = "tools") {
                Row(Modifier.padding(horizontal = Space.gutter).padding(top = Space.m), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    SortChip(
                        listOf(SortChoice("year", "Newest", true), SortChoice("imdb", "IMDb rating", true)), if (byImdb) "imdb" else "year", down,
                        { s, d -> byImdb = s == "imdb"; down = d },
                    )
                    MovieFilterChip(FilterOptions(mine = false))
                }
            }
            shown.forEach { (g, ordered) ->
                if (ordered.isEmpty()) return@forEach
                item("g-${g.title}", contentType = "label") {
                    GroupLabel(g.title, Modifier.padding(horizontal = Space.gutter).padding(top = Space.m), trailing = if (ordered.size == g.credits.size) g.credits.size.toString() else "${ordered.size} of ${g.credits.size}")
                }
                itemsIndexed(ordered, key = { _, c -> "${g.title}:${c.key}" }, contentType = { _, _ -> "credit" }) { n, c ->
                    val item = remember(c, itemOf) { itemOf(c.film()) }
                    CreditRow(c, item, first = n == 0, last = n == ordered.lastIndex, onHold = { onHold(item) }) { onOpenFilm(c.film()) }
                }
            }
        }
    }
}

/** The person, like the film page's header: photo, then a few grey lines, then the story that opens on a tap. */
/** Votes a title needs to count as someone's top rated: a tiny film rated by a few fans does not top their best. */
private const val TOP_VOTES = 5_000

@Composable
private fun PersonHeader(p: Person) {
    var more by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(horizontal = Space.gutter, vertical = Space.s), verticalArrangement = Arrangement.spacedBy(Space.l)) {
        Row(horizontalArrangement = Arrangement.spacedBy(Space.l), verticalAlignment = Alignment.CenterVertically) {
            Poster(personPhoto(p.photo), Modifier.width(96.dp).height(144.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                val born = bornLine(p)
                if (born.isNotBlank()) Text(born, style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = Tabular))
                if (p.birthplace.isNotBlank()) Text(p.birthplace, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val known = p.knownFor.take(3).joinToString(", ") { it.title }
                if (known.isNotBlank()) Text("Known for $known", style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
        if (p.bio.isNotBlank()) Text(
            p.bio, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant,
            maxLines = if (more) Int.MAX_VALUE else 4, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.animateContentSize().clip(RoundedCornerShape(Radius.thumb)).clickable { more = !more },
        )
    }
}

@Composable
private fun PersonHeaderWaiting() {
    val grey = MaterialTheme.colorScheme.surfaceContainerHigh
    Row(
        Modifier.fillMaxWidth().padding(horizontal = Space.gutter, vertical = Space.s),
        horizontalArrangement = Arrangement.spacedBy(Space.l), verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(96.dp).height(144.dp).clip(RoundedCornerShape(Radius.thumb)).background(grey))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.s)) {
            Box(Modifier.fillMaxWidth(0.6f).height(14.dp).clip(RoundedCornerShape(7.dp)).background(grey))
            Box(Modifier.fillMaxWidth(0.8f).height(12.dp).clip(RoundedCornerShape(6.dp)).background(grey))
            Box(Modifier.fillMaxWidth(0.7f).height(12.dp).clip(RoundedCornerShape(6.dp)).background(grey))
        }
    }
}

/** The card shape of one row in a list of rows, so separate list items still read as one rounded card. */
private fun sliceShape(first: Boolean, last: Boolean) = RoundedCornerShape(
    topStart = if (first) Radius.group else 0.dp, topEnd = if (first) Radius.group else 0.dp,
    bottomStart = if (last) Radius.group else 0.dp, bottomEnd = if (last) Radius.group else 0.dp,
)

/**
 * One title of a filmography: poster, name, then IMDb's rating, the year and the role. A tick when you have
 * watched it, a bookmark when it is on your watchlist. Each row is its own list item, so a long career
 * scrolls smoothly; together they look like one card, the same as the film page's groups.
 */
@Composable
private fun CreditRow(c: Credit, item: MovieShelf.Item, first: Boolean, last: Boolean, onHold: () -> Unit, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = sliceShape(first, last), color = scheme.surfaceContainer,
        modifier = Modifier.padding(horizontal = Space.gutter).padding(top = if (first) 0.dp else RowGap).fillMaxWidth(),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 76.dp).holdable(onHold, onClick).padding(horizontal = Space.l, vertical = Space.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Poster(c.poster, Modifier.width(40.dp).height(60.dp))
            Spacer(Modifier.width(Space.l))
            Column(Modifier.weight(1f)) {
                Text(c.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(Modifier.height(20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    ImdbSlot(imdbFor(item))
                    val line = listOfNotNull(c.year.takeIf { it > 0 }?.toString(), c.role.ifBlank { null }).joinToString(" · ")
                    if (line.isNotBlank()) Text(line, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            val watched = item.last.isNotBlank() || item.viewings.isNotEmpty()
            when {
                watched -> Icon(Icons.Rounded.CheckCircle, "Watched", Modifier.padding(start = Space.s).size(20.dp), tint = scheme.primary)
                item.onWatchlist -> Icon(Icons.Rounded.Bookmark, "On your watchlist", Modifier.padding(start = Space.s).size(20.dp), tint = scheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun CreditRowWaiting(first: Boolean, last: Boolean) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = sliceShape(first, last), color = scheme.surfaceContainer,
        modifier = Modifier.padding(horizontal = Space.gutter).padding(top = if (first) 0.dp else RowGap).fillMaxWidth(),
    ) {
        Row(Modifier.fillMaxWidth().heightIn(min = 76.dp).padding(horizontal = Space.l, vertical = Space.s), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(40.dp).height(60.dp).clip(RoundedCornerShape(Radius.thumb)).background(scheme.surfaceContainerHigh))
            Spacer(Modifier.width(Space.l))
            Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
                Box(Modifier.width(160.dp).height(14.dp).clip(RoundedCornerShape(7.dp)).background(scheme.surfaceContainerHigh))
                Box(Modifier.width(100.dp).height(12.dp).clip(RoundedCornerShape(6.dp)).background(scheme.surfaceContainerHigh))
            }
        }
    }
}
