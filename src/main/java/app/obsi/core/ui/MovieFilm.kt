@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.obsi.core.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.StarHalf
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarOutline
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.obsi.core.movie.FilmInfo
import app.obsi.core.movie.GuideTopic
import app.obsi.core.movie.ParentsGuide
import app.obsi.core.movie.Tmdb

/**
 * The film itself, at the top of a movie: poster, year, length, rating, and the parents guide as one row
 * of chips you read at a glance. Tap the row for what viewers wrote. Shows nothing until TMDB is known.
 */
@Composable
fun FilmHeader(film: FilmInfo, modifier: Modifier = Modifier) {
    var guide by remember { mutableStateOf(false) }
    var more by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Poster(film.poster, Modifier.width(92.dp).height(138.dp))
            Column(Modifier.weight(1f).padding(top = 2.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(facts(film), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
                if (film.genres.isNotEmpty()) {
                    Text(film.genres.take(3).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
                if (film.overview.isNotBlank()) {
                    Text(
                        film.overview, style = MaterialTheme.typography.bodySmall, color = scheme.onSurface,
                        maxLines = if (more) Int.MAX_VALUE else 4, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.animateContentSize().clickable { more = !more },
                    )
                }
            }
        }
        GuideStrip(film) { guide = true }
    }
    if (guide) GuideSheet(film) { guide = false }
}

/** "2008 · 2 h 6 min · PG-13" */
private fun facts(f: FilmInfo): String = listOfNotNull(
    f.year.takeIf { it > 0 }?.toString(),
    f.runtime.takeIf { it > 0 }?.let { if (it >= 60) "${it / 60} h ${it % 60} min" else "$it min" },
    f.cert.ifBlank { null },
).joinToString(" · ")

@Composable
fun Poster(path: String, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Box(modifier.clip(RoundedCornerShape(14.dp))) {
        Surface(color = scheme.surfaceContainerHigh, modifier = Modifier.matchParentSize()) {}
        if (path.isNotBlank()) coil3.compose.AsyncImage(
            model = if (path.startsWith("/")) Tmdb.poster(path) else path, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize(),
        )
    }
}

/** How strong a guide level reads: red for severe, amber for moderate, quiet for mild and none. */
@Composable
private fun levelColor(rank: Int): Color {
    val scheme = MaterialTheme.colorScheme
    return when (rank) {
        3 -> scheme.error
        2 -> Color(0xFFD08A1E)
        1 -> scheme.primary
        0 -> scheme.outline
        else -> scheme.outlineVariant
    }
}

/**
 * The parents guide in one row: a chip per topic, coloured by how strong it is. Without the guide yet it
 * still shows the rating, so the row is never empty once the film is known.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GuideStrip(film: FilmInfo, onOpen: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(onClick = onOpen, shape = RoundedCornerShape(20.dp), color = scheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Parents guide", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                if (film.cert.isNotBlank()) Text(film.cert, style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant)
            }
            val rated = film.guide.filter { it.rank >= 0 }
            if (rated.isEmpty()) {
                Text(
                    when {
                        film.imdbId.isBlank() -> ParentsGuide.certNote(film.cert).ifBlank { "No guide for this movie." }
                        film.guideAt == 0L -> "Getting the guide…"
                        else -> "IMDb has no guide for this movie yet. Tap to look on IMDb."
                    },
                    style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
                )
            } else FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                rated.forEach { t -> LevelChip(t) }
            }
        }
    }
}

@Composable
private fun LevelChip(t: GuideTopic) {
    val c = levelColor(t.rank)
    Surface(shape = RoundedCornerShape(50), color = c.copy(alpha = 0.14f)) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(c))
            Spacer(Modifier.width(6.dp))
            Text("${t.short} · ${t.level}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface)
        }
    }
}

/** The whole guide: every topic open, with what viewers wrote. Nothing folded, so it reads in one scroll. */
@Composable
fun GuideSheet(film: FilmInfo, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    SmoothSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(
            Modifier.navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            SheetHeader("Parents guide", listOfNotNull(film.title.ifBlank { null }, film.cert.ifBlank { null }).joinToString(" · "))
            val note = ParentsGuide.certNote(film.cert)
            if (note.isNotBlank()) Text("${film.cert}: $note", style = MaterialTheme.typography.bodyMedium)
            if (film.guide.isEmpty()) Text(
                "IMDb has no guide for this movie, or it could not be read.",
                style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant,
            )
            film.guide.forEach { t ->
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(t.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        if (t.level.isNotBlank()) Text(t.level, style = MaterialTheme.typography.labelLarge, color = levelColor(t.rank))
                    }
                    if (t.notes.isEmpty()) Text("No notes.", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                    t.notes.forEach { n -> Text("• $n", style = MaterialTheme.typography.bodySmall) }
                }
            }
            if (film.imdbId.isNotBlank()) {
                Text("Written by IMDb viewers.", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                TextButton(onClick = {
                    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ParentsGuide.page(film.imdbId))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }) { Text("See it on IMDb") }
            }
        }
    }
}

/**
 * Your verdict, after the movie: stars in halves (tap a star; tap it again for a half), Liked, and a few
 * words. Everything saves at once and goes into the movie's note, where Reel reads it.
 */
@Composable
fun RatingCard(rating: Double, liked: Boolean, review: String, onRate: (Double) -> Unit, onLike: () -> Unit, onReview: (String) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    var writing by remember { mutableStateOf(false) }
    Surface(shape = RoundedCornerShape(22.dp), color = scheme.surfaceContainer, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (rating > 0) "Your rating" else "How was it?", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                if (rating > 0) TextButton(onClick = { onRate(0.0) }) { Text("Clear") }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                for (i in 1..5) {
                    val icon = when {
                        rating >= i -> Icons.Rounded.Star
                        rating >= i - 0.5 -> Icons.AutoMirrored.Rounded.StarHalf
                        else -> Icons.Rounded.StarOutline
                    }
                    androidx.compose.material3.IconButton(onClick = { onRate(if (rating == i.toDouble()) i - 0.5 else i.toDouble()) }) {
                        androidx.compose.material3.Icon(icon, "$i stars", tint = if (rating >= i - 0.5) scheme.primary else scheme.outline, modifier = Modifier.size(32.dp))
                    }
                }
                Spacer(Modifier.weight(1f))
                androidx.compose.material3.IconButton(onClick = onLike) {
                    androidx.compose.material3.Icon(
                        if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        if (liked) "Liked" else "Like", tint = if (liked) scheme.error else scheme.outline,
                    )
                }
            }
            if (review.isNotBlank()) Text(
                review, style = MaterialTheme.typography.bodyMedium, maxLines = 4, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.clickable { writing = true }.padding(vertical = 4.dp),
            ) else TextButton(onClick = { writing = true }, modifier = Modifier.padding(start = 0.dp)) { Text("Write a review") }
            Text("Goes to Reel too.", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        }
    }
    if (writing) TextDialog("Review", review, onDone = { onReview(it.trim()) }, onDismiss = { writing = false }, help = "What did you think?", lines = 5)
}
