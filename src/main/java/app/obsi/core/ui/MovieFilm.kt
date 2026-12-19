@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.obsi.core.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.StarHalf
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarOutline
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.obsi.core.movie.FilmInfo
import app.obsi.core.movie.ParentsGuide
import app.obsi.core.movie.Tmdb

/** "★ 4½", or "" when not rated. */
fun starText(r: Double): String = if (r <= 0) "" else "★ " + r.toInt().let { if (it > 0) it.toString() else "" } + if (r % 1.0 != 0.0) "½" else ""

/** "2024 · 2 h 7 min · PG-13" */
fun filmFacts(year: Int, runtime: Int, cert: String): String = listOfNotNull(
    year.takeIf { it > 0 }?.toString(),
    runtime.takeIf { it > 0 }?.let { if (it >= 60) "${it / 60} h ${it % 60} min" else "$it min" },
    cert.ifBlank { null },
).joinToString(" · ")

/** "6 Dec 2026" from "2026-12-06". */
fun prettyDay(iso: String): String = runCatching {
    val d = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse(iso)!!
    java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.getDefault()).format(d)
}.getOrDefault(iso)

/**
 * The film itself, at the top of a page: the poster, one grey line of facts, who made it, and the story.
 * The story shows four lines; tap it for the rest. Nothing here is a button but the story.
 */
@Composable
fun FilmHeader(
    year: Int, runtime: Int, cert: String, poster: String, overview: String,
    modifier: Modifier = Modifier, people: String = "", genres: List<String> = emptyList(),
    imdb: app.obsi.core.movie.ImdbRatings.Rating? = null,
    /** "Directed by" or "Created by", said before [makers]. */
    madeBy: String = "",
    /** Who made it, each name with what a tap on it does (their page). Shown in place of [people]. */
    makers: List<Pair<String, () -> Unit>> = emptyList(),
) {
    var more by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth().padding(horizontal = Space.gutter, vertical = Space.s), verticalArrangement = Arrangement.spacedBy(Space.l)) {
        val facts0 = filmFacts(year, runtime, cert)
        // Nothing known yet but the name: no empty box.
        if (poster.isNotBlank() || facts0.isNotBlank() || people.isNotBlank() || makers.isNotEmpty() || genres.isNotEmpty() || imdb != null) Row(horizontalArrangement = Arrangement.spacedBy(Space.l), verticalAlignment = Alignment.CenterVertically) {
            if (poster.isNotBlank()) Poster(poster, Modifier.width(96.dp).height(144.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                val facts = filmFacts(year, runtime, cert)
                if (imdb != null) ImdbLine(imdb)
                if (facts.isNotBlank()) Text(facts, style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = Tabular))
                if (makers.isNotEmpty()) {
                    // Each name is a link to that person's page; the words around it are not.
                    val linkStyle = androidx.compose.ui.text.TextLinkStyles(
                        androidx.compose.ui.text.SpanStyle(color = scheme.onSurface, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium),
                    )
                    val line = androidx.compose.ui.text.buildAnnotatedString {
                        if (madeBy.isNotBlank()) append("$madeBy ")
                        makers.forEachIndexed { n, (name, open) ->
                            if (n > 0) append(", ")
                            pushLink(androidx.compose.ui.text.LinkAnnotation.Clickable("maker$n", linkStyle) { open() })
                            append(name)
                            pop()
                        }
                    }
                    Text(line, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                } else if (people.isNotBlank()) Text(people, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (genres.isNotEmpty()) Text(genres.take(3).joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
            }
        }
        if (overview.isNotBlank()) Text(
            overview, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant,
            maxLines = if (more) Int.MAX_VALUE else 4, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.animateContentSize().clip(RoundedCornerShape(Radius.thumb)).clickable { more = !more },
        )
    }
}

@Composable
fun FilmHeader(film: FilmInfo, modifier: Modifier = Modifier) =
    FilmHeader(film.year, film.runtime, film.cert, film.poster, film.overview, modifier, genres = film.genres)

@Composable
fun Poster(path: String, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Box(modifier.clip(RoundedCornerShape(Radius.thumb))) {
        Surface(color = scheme.surfaceContainerHigh, modifier = Modifier.matchParentSize()) {}
        if (path.isNotBlank()) coil3.compose.AsyncImage(
            model = if (path.startsWith("/")) Tmdb.poster(path) else path, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize(),
        )
    }
}

/**
 * The parents guide in one line you read at a glance: the strong parts first ("Violence, language:
 * moderate"), or a calm "Mild at most". Null while it is not known.
 */
fun guideLine(film: FilmInfo): String? {
    val rated = film.guide.filter { it.rank >= 0 }
    if (rated.isEmpty()) return when {
        film.imdbId.isBlank() -> ParentsGuide.certNote(film.cert).ifBlank { null }
        film.guideAt == 0L -> "Getting the guide…"
        else -> "IMDb has no guide for this movie yet"
    }
    val parts = rated.filter { it.rank >= 2 }.groupBy { it.level }.entries.sortedByDescending { e -> e.value.first().rank }
        .map { (level, ts) -> ts.joinToString(", ") { it.short.lowercase() }.replaceFirstChar { it.uppercase() } + ": " + level.lowercase() }
    return parts.joinToString(" · ").ifBlank { if (rated.all { it.rank == 0 }) "Nothing to note" else "Mild at most" }
}

/** One row for the parents guide: the rating at the right, the strong parts under the name. Tap it for the whole guide. */
@Composable
fun GuideRow(film: FilmInfo, onOpen: () -> Unit) {
    val severe = film.guide.any { it.rank >= 3 }
    ListRow(
        "Parents guide", guideLine(film), Icons.Rounded.Shield, onClick = onOpen, value = film.cert.ifBlank { null },
        subtitleColor = if (severe) MaterialTheme.colorScheme.error else androidx.compose.ui.graphics.Color.Unspecified,
    )
}

/** The whole guide: one group per topic with how strong it is at the right, and what viewers wrote under it. */
@Composable
fun GuideSheet(film: FilmInfo, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    SmoothSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(Modifier.navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = Space.gutter).padding(bottom = Space.xl)) {
            SheetHeader("Parents guide", listOfNotNull(film.title.ifBlank { null }, film.cert.ifBlank { null }).joinToString(" · "))
            val note = ParentsGuide.certNote(film.cert)
            if (note.isNotBlank()) Caption("${film.cert}: $note", Modifier.padding(bottom = Space.m))
            if (film.guide.isEmpty()) Caption("IMDb has no guide for this movie, or it could not be read.")
            film.guide.forEach { t ->
                CapsLabel(t.title)
                GroupCard {
                    ListRow(
                        t.level.ifBlank { "Not rated" }, null,
                        titleColor = if (t.rank >= 3) scheme.error else androidx.compose.ui.graphics.Color.Unspecified,
                    )
                    if (t.notes.isNotEmpty()) Column(
                        Modifier.fillMaxWidth().groupGap().padding(horizontal = Space.l, vertical = Space.m),
                        verticalArrangement = Arrangement.spacedBy(Space.s),
                    ) { t.notes.forEach { n -> Text(n, style = MaterialTheme.typography.bodyMedium) } }
                }
            }
            if (film.imdbId.isNotBlank()) {
                Spacer(Modifier.height(Space.xl))
                PillButton("See it on IMDb", onClick = {
                    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(ParentsGuide.page(film.imdbId))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }, tone = PillTone.Quiet)
                Caption("Written by IMDb viewers.")
            }
        }
    }
}

/**
 * Five stars in halves, like Reel: tap the left half of a star for a half, the right half for a whole
 * star, and the stars you have for none.
 */
@Composable
fun Stars(rating: Double, onRate: (Double) -> Unit, size: Dp = 28.dp, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Row(modifier.semantics { contentDescription = if (rating > 0) "$rating stars" else "Not rated" }) {
        for (i in 1..5) {
            val icon = when {
                rating >= i -> Icons.Rounded.Star
                rating >= i - 0.5 -> Icons.AutoMirrored.Rounded.StarHalf
                else -> Icons.Rounded.StarOutline
            }
            Box(
                Modifier.size(size + 8.dp).pointerInput(rating) {
                    detectTapGestures { o ->
                        val v = if (o.x < this.size.width / 2) i - 0.5 else i.toDouble()
                        onRate(if (v == rating) 0.0 else v)
                    }
                },
                contentAlignment = Alignment.Center,
            ) { Icon(icon, null, Modifier.size(size), tint = if (rating >= i - 0.5) scheme.primary else scheme.outline) }
        }
    }
}

/**
 * Your verdict as rows of a group: the stars, Liked, and your review. Each change saves at once.
 * The caller puts them in a [GroupCard] with any rows of its own.
 */
@Composable
fun ColumnScope.VerdictRows(rating: Double, liked: Boolean, review: String, onRate: (Double) -> Unit, onLike: () -> Unit, onReview: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().groupGap().heightIn(min = 56.dp).padding(start = Space.l, end = Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(if (rating > 0) "Your rating" else "Rate it", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Stars(rating, onRate, size = 26.dp)
    }
    ListRow(
        if (liked) "Liked" else "Like", null, if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
        titleColor = if (liked) scheme.primary else androidx.compose.ui.graphics.Color.Unspecified, onClick = onLike,
    )
    ListRow(if (review.isBlank()) "Write a review" else "Your review", review.ifBlank { null }, Icons.Rounded.EditNote, onClick = onReview)
}

/** What [WatchSheet] gives back. [day] is the time of day picked, in ms. */
data class WatchLog(val day: Long, val rating: Double, val liked: Boolean, val review: String, val rewatch: Boolean = false)

/**
 * One sheet for "Log a watch" and "How was it?": the day (only when [pickDay]), your stars, Liked, and
 * your review, then Save. Goes to Reel through the movie's note.
 */
@Composable
fun WatchSheet(
    title: String,
    subtitle: String?,
    pickDay: Boolean,
    start: WatchLog,
    onDismiss: () -> Unit,
    onSave: (WatchLog) -> Unit,
    saveLabel: String = "Save",
    /** Shows a Rewatch switch, starting at [WatchLog.rewatch]. Off for a new log. */
    showRewatch: Boolean = false,
    /** Shows Delete at the bottom, for a viewing that is already logged. */
    onDelete: (() -> Unit)? = null,
) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scheme = MaterialTheme.colorScheme
    val today = remember { System.currentTimeMillis() }
    val dayMs = 24 * 3600_000L
    var day by remember { mutableLongStateOf(start.day) }
    var rating by remember { mutableStateOf(start.rating) }
    var liked by remember { mutableStateOf(start.liked) }
    var review by remember { mutableStateOf(start.review) }
    var rewatch by remember { mutableStateOf(start.rewatch) }
    var picking by remember { mutableStateOf(false) }
    fun same(a: Long, b: Long) = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).let { it.format(java.util.Date(a)) == it.format(java.util.Date(b)) }
    SmoothSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(Modifier.imePadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = Space.gutter).padding(bottom = Space.l)) {
            SheetHeader(title, subtitle)
            // The same rows as the film page: one group for when, one for your verdict.
            if (pickDay || showRewatch) {
                CapsLabel("When")
                GroupCard {
                    if (pickDay) {
                        val dayText = when {
                            same(day, today) -> "Today"
                            same(day, today - dayMs) -> "Yesterday"
                            else -> java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.getDefault()).format(java.util.Date(day))
                        }
                        ListRow("Day", null, Icons.Rounded.CalendarMonth, value = dayText, onClick = { picking = true })
                    }
                    if (showRewatch) ListRow("Rewatch", if (rewatch) "You had seen it before" else null, Icons.Rounded.Replay, onClick = { rewatch = !rewatch }) {
                        androidx.compose.material3.Switch(rewatch, { rewatch = it })
                    }
                }
            }
            CapsLabel("Your verdict")
            GroupCard {
                Row(
                    Modifier.fillMaxWidth().groupGap().heightIn(min = 56.dp).padding(start = Space.l, end = Space.s),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(if (rating > 0) "Your rating" else "Rate it", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                    Stars(rating, { rating = it }, size = 26.dp)
                }
                ListRow(
                    if (liked) "Liked" else "Like", null, if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    titleColor = if (liked) scheme.primary else androidx.compose.ui.graphics.Color.Unspecified, onClick = { liked = !liked },
                )
                BasicTextField(
                    review, { review = it },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = scheme.onSurface),
                    cursorBrush = SolidColor(scheme.primary),
                    modifier = Modifier.fillMaxWidth().groupGap().heightIn(min = 96.dp).padding(horizontal = Space.l, vertical = Space.m),
                    decorationBox = { inner ->
                        Box { if (review.isEmpty()) Text("Write a review", style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant); inner() }
                    },
                )
            }
            Spacer(Modifier.height(Space.xl))
            PillButton(saveLabel, onClick = { onSave(WatchLog(day, rating, liked, review.trim(), rewatch)) })
            if (onDelete != null) {
                Spacer(Modifier.height(Space.l))
                GroupCard { ListRow(Icons.Rounded.Delete, "Delete this watch", tint = scheme.error, subtitle = "A deleted watch stays in Reel: delete it there too.", onClick = onDelete) }
            } else Caption("Goes to Reel too.")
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

/** A pick as a soft pill: tinted in the accent when picked, never an outline. */
@Composable
fun SoftPick(label: String, selected: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    FilterChip(
        selected = selected, onClick = onClick, label = { Text(label) }, shape = CircleShape, border = null,
        colors = FilterChipDefaults.filterChipColors(
            containerColor = scheme.surfaceContainerHighest, labelColor = scheme.onSurface,
            selectedContainerColor = scheme.primary.copy(alpha = SelectedTint), selectedLabelColor = scheme.primary,
        ),
    )
}

/** A whole review, to read. */
@Composable
fun ReviewSheet(title: String, text: String, onDismiss: () -> Unit, onEdit: (() -> Unit)? = null) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    SmoothSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(Modifier.navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = Space.gutter).padding(bottom = Space.l)) {
            SheetHeader(title)
            Text(text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(horizontal = Space.xs, vertical = Space.s))
            if (onEdit != null) {
                Spacer(Modifier.height(Space.l))
                PillButton("Edit", onClick = onEdit, tone = PillTone.Quiet)
            }
        }
    }
}
