package app.obsi.core.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FormatQuote
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.PlayCircleOutline
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.obsi.core.Brand
import app.obsi.core.ObsiApp
import app.obsi.core.data.Highlight
import app.obsi.core.data.QuoteSource
import app.obsi.core.link.Sources
import app.obsi.core.source.SourceFinder
import app.obsi.core.source.SourceMapper
import app.obsi.core.data.ClipOrigin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Who first said a highlight, under its words: "— The Simpsons · 1:23". A tap opens the original video at
 * that second, or the Wikiquote page. A guess reads "Maybe: …". Under it, the full video a clip was cut from
 * ("Full video: Title · 1:02:14"), which a tap plays at the same words. Nothing when the highlight has neither.
 */
@Composable
fun QuoteSourceLine(h: Highlight, modifier: Modifier = Modifier) {
    val src = h.source?.takeIf { it.name.isNotBlank() }
    val origin = h.origin?.takeIf { it.videoId.isNotBlank() && it.status != ClipOrigin.NONE }
    if (src == null && origin == null) return
    val ctx = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    Column(modifier) {
        if (src != null) {
            val canOpen = src.videoId.isNotBlank() || src.wikiquote.isNotBlank() || src.onScreen
            // A film or show gives its place in it ("Invincible · S4 E7 · 31:12"); a tap plays the scene, or opens Reel.
            val place = if (src.onScreen) src.screenPlace else if (src.videoId.isNotBlank() && src.at >= 0) Sources.time(src.at) else ""
            val label = (if (src.certain) "\u2014 " else "Maybe: ") + src.name + (if (place.isNotEmpty()) " · $place" else "")
            Text(
                label,
                Modifier.then(if (canOpen) Modifier.clickable(onClickLabel = "Open the source") { SourceFinder.open(ctx, src) } else Modifier)
                    .padding(vertical = 2.dp),
                style = MaterialTheme.typography.labelLarge,
                color = if (src.certain) scheme.primary else scheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        if (origin != null) {
            val label = "Full video" + (if (origin.confirmed) "" else " (close match)") +
                (if (origin.title.isNotBlank()) ": " + origin.title else "") + " · " + Sources.time(origin.t)
            Text(
                label,
                Modifier.clickable(onClickLabel = "Play the full video") { SourceMapper.openOrigin(ctx, origin, h.startSec) }.padding(vertical = 2.dp),
                style = MaterialTheme.typography.labelLarge,
                color = if (origin.confirmed) scheme.primary else scheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** What a found source is and how it was found, in one short line. */
internal fun sourceAbout(src: QuoteSource): String = listOfNotNull(
    when (src.kind) {
        "person" -> "Person"
        "show" -> "TV show"
        "film" -> "Film"
        "book" -> "Book"
        "song" -> "Song"
        "speech" -> "Speech"
        else -> null
    },
    when (src.from) {
        "wikiquote" -> "Found on Wikiquote"
        "youtube" -> "Heard in a video"
        "words" -> "Named in the words"
        "subtitles" -> "Found in its subtitles"
        "ai" -> "A guess"
        "you" -> "You picked it"
        else -> null
    },
    if (src.onScreen) listOf(
        if (src.season > 0) "Season ${src.season}, episode ${src.episode}" + (if (src.episodeName.isNotBlank()) " \u201C${src.episodeName}\u201D" else "") else null,
        if (src.sceneAt >= 0) "at " + Sources.time(src.sceneAt) else null,
    ).filterNotNull().joinToString(" ").ifBlank { null }
    else if (src.videoId.isNotBlank() && src.at >= 0) "Said at " + Sources.time(src.at) else null,
).joinToString(" · ")

/**
 * "Find the source" for one highlight: looks it up now, then shows what it found with Use this and Not right.
 * Not right is remembered, and the look goes on to the next possible source. A source the highlight
 * has already is shown first, with no new look.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun FindSourceSheet(itemId: String, h: Highlight, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    var round by remember(h.id) { mutableIntStateOf(0) }
    var looking by remember(h.id) { mutableStateOf(true) }
    var result by remember(h.id) { mutableStateOf<QuoteSource?>(null) }
    LaunchedEffect(h.id, round) {
        looking = true
        val have = h.source
        result = if (round == 0 && have != null) have else {
            val item = withContext(Dispatchers.IO) { runCatching { SourceFinder.host?.items()?.firstOrNull { it.id == itemId } }.getOrNull() }
                ?: SourceFinder.Item(itemId, "", "", "", listOf(h))
            SourceFinder.find(ctx, item, h, manual = true)
        }
        looking = false
    }
    val words = h.text.trim().split(Regex("""\s+""")).let { w -> w.take(10).joinToString(" ") + if (w.size > 10) "…" else "" }
    SmoothSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SheetHeader("Find the source", "\u201C$words\u201D")
            val r = result
            when {
                looking -> Row(Modifier.fillMaxWidth().padding(vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(12.dp))
                    Text(
                        if (Brand.app == ObsiApp.Tube) "Looking on Wikiquote, in films and shows, and on YouTube…" else "Looking on Wikiquote…",
                        style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant,
                    )
                }
                r == null -> {
                    Text(
                        if (round == 0) "No source found for these words." else "No other source found.",
                        Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant,
                    )
                    TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) { Text("Close") }
                }
                else -> {
                    val canOpen = r.videoId.isNotBlank() || r.wikiquote.isNotBlank() || r.onScreen
                    GroupCard {
                        ListRow(
                            title = (if (r.certain) "" else "Maybe: ") + r.name + (if (r.onScreen && r.year > 0) " (${r.year})" else ""),
                            subtitle = sourceAbout(r).ifBlank { null },
                            icon = when {
                                r.videoId.isNotBlank() -> Icons.Rounded.PlayCircleOutline
                                r.wikiquote.isNotBlank() || r.onScreen -> Icons.AutoMirrored.Rounded.OpenInNew
                                else -> Icons.Rounded.FormatQuote
                            },
                            onClick = if (canOpen) ({ SourceFinder.open(ctx, r) }) else null,
                        )
                        // A film or show: the scene on YouTube when one was found, and the film in Reel.
                        if (r.onScreen && r.videoId.isNotBlank()) ListRow(
                            title = "Watch the scene",
                            subtitle = r.videoTitle.ifBlank { null },
                            icon = Icons.Rounded.PlayCircleOutline,
                            onClick = { SourceFinder.open(ctx, r) },
                        )
                        if (r.onScreen) ListRow(
                            title = "Open in Reel",
                            subtitle = "Its quotes in Obsidian",
                            icon = Icons.AutoMirrored.Rounded.OpenInNew,
                            onClick = { SourceFinder.openInReel(ctx, r) },
                        )
                    }
                    // The lines around it, from the subtitles, so you know the moment.
                    if (r.around.isNotEmpty()) Text(
                        r.around.joinToString("\n"),
                        Modifier.padding(horizontal = 4.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(onClick = { SourceFinder.reject(ctx, itemId, h, r); round++ }, modifier = Modifier.weight(1f)) { Text("Not right") }
                        Button(onClick = { SourceFinder.use(ctx, itemId, h, r); onDismiss() }, modifier = Modifier.weight(1f)) { Text("Use this") }
                    }
                }
            }
        }
    }
}
