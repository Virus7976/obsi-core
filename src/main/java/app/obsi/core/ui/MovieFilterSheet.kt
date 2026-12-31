package app.obsi.core.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.obsi.core.movie.FilmInfo
import app.obsi.core.movie.MovieFilter
import app.obsi.core.movie.MovieFilters
import app.obsi.core.movie.MovieShelf
import app.obsi.core.movie.ReelLibrary

/**
 * What the filter can offer for the films in view: the genres, services and lists they have. A section with
 * nothing to pick from is left out, so the sheet shows only filters that can change the list.
 */
data class FilterOptions(
    val genres: List<String> = emptyList(),
    val providers: List<String> = emptyList(),
    val lists: List<String> = emptyList(),
    val tv: Boolean = false,
    /** Your own rating, liked and status: only for films on your shelf. */
    val mine: Boolean = true,
    /** Watched, Watchlist… for Series, which mixes them. */
    val statuses: List<String> = emptyList(),
) {
    companion object {
        fun of(items: List<MovieShelf.Item>, tv: Boolean = false, mine: Boolean = true, statuses: Boolean = false): FilterOptions = FilterOptions(
            genres = items.flatMap { i -> i.reel?.genres?.takeIf { it.isNotEmpty() } ?: i.film()?.genres.orEmpty() }.common(),
            providers = items.flatMap { it.reel?.providers.orEmpty() }.common(),
            lists = items.flatMap { it.reel?.lists.orEmpty() }.common(),
            tv = tv, mine = mine,
            statuses = if (statuses) items.map { it.status }.filter { it.isNotBlank() }.common() else emptyList(),
        )

        /** Most common first, so the chips you would want lead. */
        private fun List<String>.common(): List<String> = map { it.trim() }.filter { it.isNotEmpty() }
            .groupingBy { it.lowercase() }.eachCount().entries.sortedByDescending { it.value }
            .mapNotNull { e -> firstOrNull { it.lowercase() == e.key } }
    }
}

/** A shelf film's facts for the filter: its IMDb score now and the parents guide already read. */
internal fun filterFacts(ctx: android.content.Context, i: MovieShelf.Item): MovieFilter.Facts =
    MovieFilter.factsOf(i, imdbScoreNow(i), ReelLibrary.guideKnown(ctx, imdbIdOf(i)))

/** A film that is not yours yet, from what a list knows of it. */
internal fun filterFacts(ctx: android.content.Context, imdbId: String, tmdbId: Int, tv: Boolean, title: String, year: Int, film: FilmInfo? = null): MovieFilter.Facts {
    val imdb = ratingNow(imdbId, tmdbId, tv, title, year)?.score ?: 0.0
    val guide = ReelLibrary.guideKnown(ctx, imdbId.ifBlank { film?.imdbId.orEmpty() })
    return film?.let { MovieFilter.factsOf(it, imdb, guide) } ?: MovieFilter.Facts(year = year, imdb = imdb, guide = guide)
}

/** The labels Reel writes for a status, said plainly. */
private fun statusLabel(s: String) = when (s.lowercase()) {
    "watched" -> "Watched"; "watchlist" -> "Watchlist"; "watching" -> "Watching"; "abandoned" -> "Stopped"
    else -> s.replaceFirstChar { it.uppercase() }
}

private val DECADES = listOf(
    "Any" to (0 to 0), "2020s" to (2020 to 0), "2010s" to (2010 to 2019), "2000s" to (2000 to 2009),
    "1990s" to (1990 to 1999), "Before 1990" to (0 to 1989),
)

/**
 * The Filter chip: "Filter" with how many are on. It opens the one filter sheet every film list shares; the
 * sheet grows out of the chip.
 */
@Composable
fun MovieFilterChip(options: FilterOptions, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    remember { MovieFilters.load(ctx) }
    val f by MovieFilters.current.collectAsState()
    var open by remember { mutableStateOf(false) }
    val origin = rememberSheetOrigin()
    Box(modifier.sheetOrigin(origin)) {
        FilterChip(
            selected = !f.isEmpty, onClick = { open = true },
            label = { Text(if (f.isEmpty) "Filter" else "Filter · ${f.count}") },
            leadingIcon = { Icon(Icons.Rounded.Tune, null, Modifier.size(16.dp)) },
        )
    }
    if (open) MovieFilterSheet(options, origin) { open = false }
}

@OptIn(ExperimentalLayoutApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun MovieFilterSheet(o: FilterOptions, origin: SheetOrigin, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val f by MovieFilters.current.collectAsState()
    fun set(n: MovieFilter) = MovieFilters.set(ctx, n)
    val state = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true)
    SmoothSheet(onDismissRequest = onClose, sheetState = state, origin = origin) {
        Row(Modifier.fillMaxWidth().padding(horizontal = Space.gutter), verticalAlignment = Alignment.CenterVertically) {
            Text("Filter", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            if (!f.isEmpty) TextButton(onClick = { set(MovieFilter()) }) { Text("Clear all") }
        }
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Space.gutter).padding(bottom = Space.xl).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(Space.l),
        ) {
            @Composable fun Section(title: String, content: @Composable () -> Unit) {
                Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                    Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s)) { content() }
                }
            }
            @Composable fun Pick(label: String, on: Boolean, click: () -> Unit) = FilterChip(selected = on, onClick = click, label = { Text(label) })
            fun Set<String>.flip(v: String) = if (any { it.equals(v, true) }) filterNot { it.equals(v, true) }.toSet() else this + v

            if (o.statuses.size > 1) Section("Status") {
                o.statuses.forEach { s -> Pick(statusLabel(s), f.statuses.any { it.equals(s, true) }) { set(f.copy(statuses = f.statuses.flip(s))) } }
            }
            if (o.genres.isNotEmpty()) Section("Genre") {
                o.genres.forEach { g -> Pick(g, f.genres.any { it.equals(g, true) }) { set(f.copy(genres = f.genres.flip(g))) } }
            }
            Section("Released") {
                DECADES.forEach { (label, r) ->
                    Pick(label, f.yearFrom == r.first && f.yearTo == r.second) { set(f.copy(yearFrom = r.first, yearTo = r.second)) }
                }
            }
            Section("IMDb rating at least") {
                MovieFilter.IMDB_STEPS.forEach { s -> Pick(if (s <= 0) "Any" else ImdbFloor.number(s), f.imdbMin == s) { set(f.copy(imdbMin = s)) } }
            }
            if (o.mine) Section("Your rating at least") {
                MovieFilter.MY_STEPS.forEach { s -> Pick(if (s <= 0) "Any" else ImdbFloor.number(s) + " ★", f.myMin == s) { set(f.copy(myMin = s)) } }
            }
            Section("Length") {
                MovieFilter.RUNTIME_STEPS.forEach { m ->
                    Pick(if (m == 0) "Any" else "Under ${m / 60} h" + (if (m % 60 > 0) " ${m % 60} min" else ""), f.maxRuntime == m) { set(f.copy(maxRuntime = m)) }
                }
            }
            Section("Rated") {
                (if (o.tv) MovieFilter.TV_CERTS else MovieFilter.FILM_CERTS).forEach { c -> Pick(c, f.certs.any { it.equals(c, true) }) { set(f.copy(certs = f.certs.flip(c))) } }
            }
            Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
                Text("Parents guide: at most", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                MovieFilter.GUIDE_TOPICS.forEach { t ->
                    Text(guideName(t), style = MaterialTheme.typography.bodyMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        Pick("Any", t !in f.guideMax) { set(f.copy(guideMax = f.guideMax - t)) }
                        MovieFilter.GUIDE_LEVELS.forEachIndexed { rank, label ->
                            Pick(label, f.guideMax[t] == rank) { set(f.copy(guideMax = f.guideMax + (t to rank))) }
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Only films with a guide", style = MaterialTheme.typography.bodyMedium)
                        Text("Off: a film whose guide is not read yet still shows.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(f.guideKnownOnly, { set(f.copy(guideKnownOnly = it)) })
                }
            }
            if (o.providers.isNotEmpty()) Section("Streaming on") {
                o.providers.forEach { p -> Pick(p, f.providers.any { it.equals(p, true) }) { set(f.copy(providers = f.providers.flip(p))) } }
            }
            if (o.lists.isNotEmpty()) Section("Lists") {
                o.lists.forEach { l -> Pick(l, f.lists.any { it.equals(l, true) }) { set(f.copy(lists = f.lists.flip(l))) } }
            }
            if (o.mine) Section("Liked") {
                Pick("Liked only", f.likedOnly) { set(f.copy(likedOnly = !f.likedOnly)) }
            }
        }
    }
}

private fun guideName(short: String) = when (short) {
    "Sex" -> "Sex and nudity"; "Violence" -> "Violence"; "Language" -> "Language"; "Drugs" -> "Drugs and alcohol"; "Scary" -> "Scary scenes"
    else -> short
}
