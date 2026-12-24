package app.obsi.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.rounded.BorderColor
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.obsi.core.data.ArticleDoc

/** A heading in the text: its words, its level (1 is the biggest), and the first word under it. */
data class Heading(val text: String, val level: Int, val word: Int)

/** The headings of a page, in order. Only ones that start on a word are kept, so each one can be jumped to. */
fun headingsOf(built: ArticleDoc.Built?): List<Heading> {
    val d = built?.doc ?: return emptyList()
    return built.styles.filter { it.kind == "heading" }.map { h ->
        Heading(d.text.substring(h.range.first, h.range.last + 1).trim(), h.level, d.wordAtChar(h.range.first))
    }.filter { it.word >= 0 && it.text.isNotEmpty() }
}

/** How much is left to read, in a few words: "12 min read" at the top, "4 min left" on the way, "Finished" at the end. */
/** "12 min", or "11 h 42 min" for a long text such as a book. */
fun minutesLabel(minutes: Int): String {
    val m = minutes.coerceAtLeast(1)
    return if (m < 60) "$m min" else "${m / 60} h ${m % 60} min"
}

/** [wpm]: the reader's speed in words a minute, when the app knows it. */
fun timeLeftLabel(progress: Float, words: Int, wpm: Int = 230): String {
    val speed = wpm.coerceAtLeast(1)
    val minutes = (words + speed - 1) / speed
    val left = (((1f - progress) * words).toInt() + speed - 1) / speed
    return when {
        progress > 0.985f -> "Finished"
        progress < 0.01f -> "${minutesLabel(minutes)} read"
        else -> "${minutesLabel(left)} left"
    }
}

/**
 * The bar along the bottom of a page you read: highlights, how much is left (a tap opens the contents),
 * Listen, reading settings, and Clip. A thin line along its top shows how far through you are.
 * The Clip button is loud only when you marked something that is not in Obsidian yet.
 *
 * After a jump, [backTo] puts a small accent badge with a back arrow on the corner of the time left button (the
 * one that says where you are), and a dot on the progress line marks [backAt], the place you came from. A tap on
 * the badge goes back there; the button itself still opens the contents. There is no pill over the page.
 */
@Composable
fun ReadingBar(
    progress: Float,
    timeLeft: String,
    highlights: Int,
    onHighlights: () -> Unit,
    hasContents: Boolean,
    onContents: () -> Unit,
    hearing: Boolean,
    canListen: Boolean,
    onListen: () -> Unit,
    /** Opens the text settings. Null leaves the button out, when the ⋮ menu has it. */
    onReading: (() -> Unit)?,
    clipped: Boolean,
    unsaved: Int,
    onClip: () -> Unit,
    modifier: Modifier = Modifier,
    /** Opens a slider to jump anywhere. Set, the progress line on top of the bar is a tap target for it. */
    onJump: (() -> Unit)? = null,
    /** False hides the highlights button, when the screen has its own place for them. */
    showHighlights: Boolean = true,
    /** Offline audio saving for this page, 0..1, from [listenSaveProgress]: a ring round Listen. Null: none. */
    listenSaving: Float? = null,
    /** "Back to where you were, 34%" after a jump: the time left turns into it ([BackToReadout]). Null: none. */
    backTo: BackTo? = null,
    /** Where [backTo] goes, 0..1: a small dot on the progress line. Null: no dot. */
    backAt: Float? = null,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(modifier = modifier.fillMaxWidth(), color = scheme.surfaceContainer) {
        Column(Modifier.navigationBarsPadding()) {
            // The line of how far you are. With [onJump] it is a tap target (taller than it looks) that opens the slider.
            Box(
                Modifier.fillMaxWidth().height(if (onJump != null) 10.dp else 2.dp)
                    .then(if (onJump != null) Modifier.clickable(onClickLabel = "Go to a place") { onJump() } else Modifier),
                contentAlignment = Alignment.TopStart,
            ) {
                Box(Modifier.fillMaxWidth().height(if (onJump != null) 3.dp else 2.dp).background(scheme.outlineVariant.copy(alpha = 0.35f))) {
                    Box(Modifier.fillMaxWidth(progress.coerceIn(0f, 1f)).fillMaxHeight().background(scheme.primary))
                }
                // The place a jump came from, while there is a way back to it.
                if (backTo != null && backAt != null) BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val x = (maxWidth * backAt.coerceIn(0f, 1f) - 4.dp).coerceIn(0.dp, (maxWidth - 8.dp).coerceAtLeast(0.dp))
                    Box(
                        Modifier.offset(x = x, y = (-2.5).dp).size(8.dp).clip(CircleShape)
                            .background(scheme.surfaceContainer).padding(1.5.dp).clip(CircleShape).background(scheme.primary),
                    )
                }
            }
            Row(Modifier.padding(start = 4.dp, end = 12.dp, top = 0.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (showHighlights) TextButton(onClick = onHighlights) {
                    Icon(Icons.Rounded.BorderColor, "Highlights", Modifier.size(20.dp), tint = scheme.tertiary)
                    if (highlights > 0) {
                        Spacer(Modifier.width(6.dp))
                        Text("$highlights", style = MaterialTheme.typography.labelLarge, color = scheme.onSurface)
                    }
                }
                // With no highlights button the time sits on the left, so the bar has no empty gap.
                Box(Modifier.weight(1f), contentAlignment = if (showHighlights) Alignment.Center else Alignment.CenterStart) {
                    // The way back takes the time left's place; its own tap does the jump, the list icon still opens Contents.
                    if (hasContents) TextButton(onClick = onContents) {
                        Icon(Icons.AutoMirrored.Rounded.FormatListBulleted, "Contents", Modifier.size(18.dp), tint = scheme.onSurfaceVariant)
                        Spacer(Modifier.width(8.dp))
                        BackToReadout(backTo, style = MaterialTheme.typography.labelLarge, minTouch = 0.dp) {
                            Text(timeLeft, maxLines = 1, style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant)
                        }
                    } else BackToReadout(
                        backTo, style = MaterialTheme.typography.labelLarge, minTouch = 0.dp,
                        padding = PaddingValues(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
                    ) {
                        Text(timeLeft, Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 10.dp), maxLines = 1, style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant)
                    }
                }
                StateRing(
                    visible = listenSaving != null, progress = listenSaving, diameter = 36.dp,
                ) {
                    IconButton(
                        onClick = onListen, enabled = canListen,
                        modifier = Modifier.semantics {
                            if (listenSaving != null) stateDescription = "Saving audio, ${(listenSaving * 100).toInt()}%"
                        },
                    ) {
                        Icon(
                            Icons.Rounded.Headphones, if (hearing) "Read aloud controls" else "Listen", Modifier.size(22.dp),
                            tint = if (hearing) scheme.primary else scheme.onSurfaceVariant,
                        )
                    }
                }
                if (onReading != null) IconButton(onClick = onReading) {
                    Icon(Icons.Rounded.TextFields, "Reading settings", Modifier.size(22.dp), tint = scheme.onSurfaceVariant)
                }
                val label = when { !clipped -> "Clip"; unsaved > 0 -> "Clip $unsaved new"; else -> "Clipped" }
                val icon = if (clipped && unsaved == 0) Icons.Rounded.Check else Icons.Rounded.Upload
                if (unsaved > 0) Button(onClick = onClip, shapes = ButtonDefaults.shapes()) {
                    Icon(icon, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(label, maxLines = 1)
                } else FilledTonalButton(onClick = onClip, shapes = ButtonDefaults.shapes()) {
                    Icon(icon, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(label, maxLines = 1)
                }
            }
        }
    }
}

/**
 * The headings that match [query], best first. Each heading is searched with the name of the part it is in,
 * so "john 4" finds "Chapter 4" in John. A number must match a whole number: "4" does not find "14".
 */
internal fun contentsSearch(heads: List<Heading>, partOf: IntArray, top: Int, query: String): List<Int> {
    val words = query.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (words.isEmpty()) return emptyList()
    val out = ArrayList<Pair<Int, Double>>()
    for (i in heads.indices) {
        val own = heads[i].text
        val part = partOf.getOrElse(i) { -1 }.takeIf { it >= 0 && it != i }?.let { heads[it].text }.orEmpty()
        val all = "$part $own"
        val numbers = Regex("\\d+").findAll(all).map { it.value }.toSet()
        var score = 0.0
        var ok = true
        for (w in words) {
            if (w.all { it.isDigit() }) {
                if (w !in numbers) { ok = false; break }
                score += if (Regex("(?<!\\d)$w(?!\\d)").containsMatchIn(own)) 120.0 else 60.0
                continue
            }
            val f = app.obsi.core.data.Omni.fuzzy(own, w)?.let { it.score + 20 } ?: app.obsi.core.data.Omni.fuzzy(all, w)?.score
            if (f == null) { ok = false; break }
            score += f
        }
        if (ok) out += i to score + (if (heads[i].level <= top) 5.0 else 0.0)
    }
    return out.sortedByDescending { it.second }.take(100).map { it.first }
}

/** Over this many headings, a book made of parts shows only its parts until one is opened. */
private const val FOLD_OVER = 60

/**
 * The headings in a pull-up sheet. The one on the screen ([here]) is marked, and a tap jumps to a heading.
 * [place] is the heading your reading place is in, marked "Your place". [summary] is one line under the title,
 * like "42% read · 12 highlights", and [onGoPlace] puts a "Go to your place" button there.
 * [highlights] is how many highlights each heading has, in the same order as [heads].
 */
@Composable
fun ContentsSheet(
    heads: List<Heading>, here: Int, onDismiss: () -> Unit,
    place: Int = -1, summary: String = "", highlights: List<Int> = emptyList(), onGoPlace: (() -> Unit)? = null,
    onFindText: ((String) -> Unit)? = null,
    /** The hint in the search box over a long contents. */
    findHint: String = "Find a chapter",
    onJump: (Heading) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = false)
    SmoothSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Text("Contents", Modifier.padding(start = 24.dp, bottom = if (summary.isBlank()) 8.dp else 2.dp), style = MaterialTheme.typography.titleLarge)
        if (summary.isNotBlank()) Text(summary, Modifier.padding(start = 24.dp, end = 24.dp), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
        if (onGoPlace != null) TextButton(onClick = onGoPlace, modifier = Modifier.padding(start = 12.dp)) { Text("Go to your place") }
        else if (summary.isNotBlank()) Spacer(Modifier.height(8.dp))
        // The smallest level in this text sits at the left edge, whatever number it has.
        val top = heads.minOfOrNull { it.level } ?: 1
        // A long book made of parts, like a Bible, folds: only the parts show, and a tap on one opens its
        // chapters. The part you are in starts open.
        val fold = heads.size > FOLD_OVER && heads.any { it.level > top }
        val partOf = remember(heads) { IntArray(heads.size).also { a -> var p = -1; heads.forEachIndexed { i, h -> if (h.level <= top) p = i; a[i] = p } } }
        val next = remember(heads) { heads.filter { it.level > top }.minOfOrNull { it.level } ?: top }
        var open by rememberSaveable(heads) { mutableIntStateOf(if (here >= 0) partOf.getOrElse(here) { -1 } else -1) }
        val shown = remember(heads, fold, open) {
            if (!fold) heads.indices.toList()
            else heads.indices.filter { i -> heads[i].level <= top || (partOf[i] == open && heads[i].level == next) }
        }
        var query by rememberSaveable { mutableStateOf("") }
        val found = remember(heads, query) { contentsSearch(heads, partOf, top, query) }
        if (heads.size > 12 || onFindText != null) SearchField(query, { query = it }, findHint)
        val startAt = remember(heads) { shown.indexOfFirst { it >= here }.coerceAtLeast(0) }
        val list = rememberLazyListState(initialFirstVisibleItemIndex = (startAt - 2).coerceAtLeast(0))
        if (query.isNotBlank()) LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
            items(found, key = { it }) { i ->
                val h = heads[i]
                val part = partOf.getOrElse(i) { -1 }.takeIf { it >= 0 && it != i }?.let { heads[it].text }
                Column(
                    Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null).fillMaxWidth().padding(horizontal = 12.dp).clip(RoundedCornerShape(16.dp))
                        .clickable { onJump(h) }.heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    Text(h.text, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge, color = scheme.onSurface)
                    if (part != null) Text(part, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
            }
            if (onFindText != null) item(key = "find") {
                TextButton(onClick = { onFindText(query.trim()) }, modifier = Modifier.padding(start = 12.dp)) {
                    Text("Find \u201C${query.trim()}\u201D in the text")
                }
            }
        } else LazyColumn(state = list, contentPadding = PaddingValues(bottom = 24.dp)) {
            items(shown, key = { it }) { i ->
                val h = heads[i]
                val on = i == here || (fold && h.level <= top && i == partOf.getOrElse(here) { -1 } && open != i)
                val big = h.level <= top
                val opens = fold && big && i + 1 < heads.size && heads[i + 1].level > top
                Row(
                    Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null).fillMaxWidth().padding(horizontal = 12.dp).clip(RoundedCornerShape(16.dp))
                        .background(if (on) scheme.secondaryContainer else Color.Transparent)
                        .clickable { if (opens) open = if (open == i) -1 else i else onJump(h) }
                        .heightIn(min = 48.dp)
                        .padding(start = (12 + (h.level - top).coerceIn(0, 3) * 20).dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            h.text, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            style = if (big) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
                            color = if (on) scheme.onSecondaryContainer else if (big) scheme.onSurface else scheme.onSurfaceVariant,
                        )
                        val n = highlights.getOrElse(i) { 0 }
                        if (n > 0) Text(if (n == 1) "1 highlight" else "$n highlights", style = MaterialTheme.typography.bodySmall,
                            color = if (on) scheme.onSecondaryContainer else scheme.onSurfaceVariant)
                    }
                    if (opens) Icon(
                        if (open == i) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = if (open == i) "Close" else "Open",
                        tint = scheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                    val tag = when { opens -> null; i == place -> "Your place"; on -> "Here"; else -> null }
                    if (tag != null) Text(tag, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.labelMedium,
                        color = if (i == place) scheme.primary else scheme.onSecondaryContainer)
                }
            }
        }
    }
}
