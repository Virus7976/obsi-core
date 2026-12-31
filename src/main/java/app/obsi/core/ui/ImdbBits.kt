package app.obsi.core.ui

import androidx.compose.material3.FilterChip
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.setValue
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.obsi.core.movie.ImdbRatings
import app.obsi.core.movie.MovieShelf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** IMDb's gold, a touch softer so it sits calmly on light and dark. */
internal val ImdbGold = Color(0xFFE2B33C)

/**
 * The ratings as Compose state, collected once for the whole app, so a screen never runs a collector per
 * card. [imdbFor] reads it through derivedStateOf: when a page of ratings comes in, only the cards whose own
 * number changed draw again.
 */
internal object ImdbSnap {
    val ratings = mutableStateOf(ImdbRatings.ratings.value)
    val ids = mutableStateOf(ImdbRatings.ids.value)

    init {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope.launch { ImdbRatings.ratings.collect { ratings.value = it } }
        scope.launch { ImdbRatings.ids.collect { ids.value = it } }
    }
}

/**
 * The IMDb rating for a film. Null until it is known, or when IMDb has none. Reel's own copy shows at once.
 * Cards in a list pass [ask] = false: their page asked for every rating together when it was fetched
 * (see [ImdbRatings.ask]). A single film, like a film page, may ask for its own.
 */
@Composable
internal fun imdbFor(imdbId: String, tmdbId: Int, tv: Boolean, fallback: Double = 0.0, title: String = "", year: Int = 0, ask: Boolean = true): ImdbRatings.Rating? {
    if (ask) {
        val ctx = LocalContext.current
        LaunchedEffect(imdbId, tmdbId, tv, title) { ImdbRatings.want(ctx, imdbId, tmdbId, tv, title, year) }
    }
    val r by remember(imdbId, tmdbId, tv, title, year, fallback) {
        derivedStateOf {
            val ids = ImdbSnap.ids.value
            val id = imdbId.ifBlank { ids[ImdbRatings.tmdbKey(tmdbId, tv)]?.ifBlank { null } ?: if (title.isNotBlank()) ids[ImdbRatings.titleKey(title, year, tv)].orEmpty() else "" }
            (if (id.isBlank()) null else ImdbSnap.ratings.value[id]) ?: fallback.takeIf { it > 0.0 }?.let { ImdbRatings.Rating(it, 0) }
        }
    }
    return r
}

/** What to ask IMDb for, for a film on the shelf. */
internal fun askOf(i: MovieShelf.Item): ImdbRatings.Ask =
    ImdbRatings.Ask(imdbIdOf(i), i.tmdbId, i.isTv, i.title, i.year)

internal fun imdbIdOf(i: MovieShelf.Item): String =
    i.reel?.imdbId?.ifBlank { null } ?: i.movies.firstNotNullOfOrNull { it.film?.imdbId?.ifBlank { null } } ?: i.found?.imdbId.orEmpty()

/** A card's rating. It never asks on its own: the screen asked for the whole list at once. */
@Composable
internal fun imdbFor(i: MovieShelf.Item): ImdbRatings.Rating? =
    imdbFor(imdbIdOf(i), i.tmdbId, i.isTv, i.reel?.imdbRating ?: 0.0, i.title, i.year, ask = false)

/** "★ 7.8" in IMDb's gold, small enough for a poster card. */
@Composable
internal fun ImdbChip(r: ImdbRatings.Rating, modifier: Modifier = Modifier) {
    Row(
        modifier.semantics { contentDescription = "IMDb ${r.text} out of 10" },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Icon(Icons.Rounded.Star, null, Modifier.size(13.dp), tint = ImdbGold)
        Text(r.text, style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = Tabular), fontWeight = FontWeight.SemiBold)
    }
}

/**
 * The place for a card's rating. It keeps its width whether the number is known yet or not, so a rating
 * coming in never pushes the words beside it.
 */
@Composable
internal fun ImdbSlot(r: ImdbRatings.Rating?, modifier: Modifier = Modifier) {
    Box(modifier.widthIn(min = 40.dp), contentAlignment = Alignment.CenterStart) { if (r != null) ImdbChip(r) }
}

/** The film page's line: "★ 7.8 /10  IMDb · 412K votes". */
@Composable
internal fun ImdbLine(r: ImdbRatings.Rating, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier.semantics { contentDescription = "IMDb rating ${r.text} out of 10" + if (r.votes > 0) ", ${r.votesText} votes" else "" },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(Icons.Rounded.Star, null, Modifier.size(18.dp), tint = ImdbGold)
        Text(r.text, style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = Tabular), fontWeight = FontWeight.SemiBold)
        Text(
            "/10  IMDb" + if (r.votes > 0) " · ${r.votesText} votes" else "",
            style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
        )
    }
}


/** The IMDb rating of a title as known now, without asking. Read inside a composable, it draws again as ratings come. */
internal fun ratingNow(imdbId: String, tmdbId: Int, tv: Boolean, title: String = "", year: Int = 0): ImdbRatings.Rating? {
    val ids = ImdbSnap.ids.value
    val id = imdbId.ifBlank { ids[ImdbRatings.tmdbKey(tmdbId, tv)]?.ifBlank { null } ?: if (title.isNotBlank()) ids[ImdbRatings.titleKey(title, year, tv)].orEmpty() else "" }
    return if (id.isBlank()) null else ImdbSnap.ratings.value[id]
}

/** A shelf film's IMDb score now, Reel's copy when IMDb's is not in yet. 0 when none. */
internal fun imdbScoreNow(i: MovieShelf.Item): Double =
    ratingNow(imdbIdOf(i), i.tmdbId, i.isTv, i.title, i.year)?.score ?: (i.reel?.imdbRating ?: 0.0)

/**
 * The lowest IMDb rating shown in Discover, More like this and a person's films, one setting for all of them, kept
 * between visits. 0: any. A title whose rating is not known stays: only a known low rating hides it.
 */
internal object ImdbFloor {
    val min = mutableDoubleStateOf(-1.0)
    val steps = listOf(0.0, 6.0, 6.5, 7.0, 7.5, 8.0)
    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("imdb-floor", Context.MODE_PRIVATE)
    fun load(ctx: Context) { if (min.doubleValue < 0) min.doubleValue = prefs(ctx).getFloat("min", 0f).toDouble() }
    fun set(ctx: Context, v: Double) { min.doubleValue = v; prefs(ctx).edit().putFloat("min", v.toFloat()).apply() }
    fun number(v: Double): String = if (v % 1.0 == 0.0) v.toInt().toString() else v.toString()
    /** "IMDb 7+", or "Any rating". */
    fun label(v: Double): String = if (v <= 0) "Any rating" else "IMDb ${number(v)}+"
    fun keeps(r: ImdbRatings.Rating?): Boolean { val m = min.doubleValue; return m <= 0 || r == null || r.score >= m }
}

/** The IMDb floor as a chip: "IMDb 7+" opens Any, 6, 6.5, 7, 7.5 and 8 out of its own edge. */
@Composable
internal fun ImdbFloorChip(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    remember { ImdbFloor.load(ctx) }
    var open by remember { mutableStateOf(false) }
    val v = ImdbFloor.min.doubleValue.coerceAtLeast(0.0)
    Box(modifier) {
        FilterChip(
            selected = v > 0, onClick = { open = true },
            label = { Text(ImdbFloor.label(v)) },
            leadingIcon = { Icon(Icons.Rounded.Star, null, Modifier.size(16.dp), tint = ImdbGold) },
        )
        DrawerMenu(open, { open = false }) {
            MenuLabel("IMDb rating at least")
            ImdbFloor.steps.forEach { s ->
                MenuItem({ Text(if (s <= 0) "Any" else ImdbFloor.number(s)) }, { ImdbFloor.set(ctx, s); open = false }, selected = s == v)
            }
        }
    }
}
