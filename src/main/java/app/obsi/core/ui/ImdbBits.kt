package app.obsi.core.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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

/** IMDb's gold, a touch softer so it sits calmly on light and dark. */
internal val ImdbGold = Color(0xFFE2B33C)

/**
 * The IMDb rating for a film, asked for when this first shows. Null until it is known, or when IMDb
 * has none. Reel's own copy of the rating shows at once while the fresh one is fetched.
 */
@Composable
internal fun imdbFor(imdbId: String, tmdbId: Int, tv: Boolean, fallback: Double = 0.0, title: String = "", year: Int = 0): ImdbRatings.Rating? {
    val ctx = LocalContext.current
    val ratings by ImdbRatings.ratings.collectAsState()
    val ids by ImdbRatings.ids.collectAsState()
    LaunchedEffect(imdbId, tmdbId, tv, title) { ImdbRatings.want(ctx, imdbId, tmdbId, tv, title, year) }
    val id = imdbId.ifBlank { ids[ImdbRatings.tmdbKey(tmdbId, tv)]?.ifBlank { null } ?: if (title.isNotBlank()) ids[ImdbRatings.titleKey(title, year, tv)].orEmpty() else "" }
    return (if (id.isBlank()) null else ratings[id]) ?: fallback.takeIf { it > 0.0 }?.let { ImdbRatings.Rating(it, 0) }
}

@Composable
internal fun imdbFor(i: MovieShelf.Item): ImdbRatings.Rating? {
    val imdb = i.reel?.imdbId?.ifBlank { null } ?: i.movies.firstNotNullOfOrNull { it.film?.imdbId?.ifBlank { null } } ?: i.found?.imdbId.orEmpty()
    return imdbFor(imdb, i.tmdbId, i.isTv, i.reel?.imdbRating ?: 0.0, i.title, i.year)
}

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
