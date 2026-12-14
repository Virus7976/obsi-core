package app.obsi.core.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.obsi.core.search.Hit
import app.obsi.core.search.MeaningIndex
import app.obsi.core.search.SearchView

/*
 * How a search shows its results, the same as the Clips plugin: close word matches first, then "Found by AI",
 * "Close in meaning" and "Loose matches", each under a quiet line, and "Search deeper with AI" under them.
 */

/** A quiet line over a part of the results. */
@Composable
fun SearchDivider(text: String) {
    Text(
        text, Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 4.dp, start = 4.dp),
        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold), color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** The results of [view], with [card] drawing each one. [strongDrawn]: the close matches are drawn by the caller. */
fun LazyListScope.searchSections(view: SearchView, card: @Composable (Hit) -> Unit, strongDrawn: Boolean = false) {
    if (!strongDrawn) items(view.strong, key = { "s" + it.item.id }) { card(it) }
    if (view.deep.isNotEmpty()) {
        item("div-ai") { SearchDivider("Found by AI") }
        items(view.deep, key = { "d" + it.item.id }) { card(it) }
    }
    if (view.near.isNotEmpty()) {
        item("div-near") { SearchDivider("Close in meaning") }
        items(view.near, key = { "n" + it.item.id }) { card(it) }
    }
    if (view.loose.isNotEmpty()) {
        item("div-loose") { SearchDivider("Loose matches") }
        items(view.loose, key = { "l" + it.item.id }) { card(it) }
    }
    item("search-foot") { SearchFoot(view) }
}

/** Under the results: AI can look deeper, when it is set up and has not looked already. */
@Composable
fun SearchFoot(view: SearchView) {
    val scheme = MaterialTheme.colorScheme
    when {
        view.looking -> Text("AI is looking…", Modifier.padding(horizontal = 4.dp, vertical = 14.dp), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
        view.canDeeper -> TextButton(onClick = view.deeper) { Text("Search deeper with AI") }
        view.deeperDone && view.deep.isEmpty() -> Text(
            if (view.error.isNotBlank()) "AI did not answer. " + view.error else "AI found nothing more.",
            Modifier.padding(horizontal = 4.dp, vertical = 14.dp), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant,
        )
    }
}

/** When a search finds nothing: what is going on, and the one thing to do next. */
@Composable
fun SearchEmpty(view: SearchView, onClear: () -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val (title, body, action, run) = when {
        view.looking -> Quad("AI is looking…", "For highlights that mean the same thing.", "", {})
        view.waking == "getting" -> Quad("Getting the meaning model…", "Then highlights that mean the same thing show here.", "", {})
        view.waking == "starting" -> Quad("Starting meaning search…", "Then highlights that mean the same thing show here.", "", {})
        view.deeperDone -> Quad("No highlights match", if (view.error.isNotBlank()) "AI did not answer. " + view.error else "AI found nothing either. Try other words.", "Clear search", onClear)
        view.canDeeper -> Quad("No highlights match", "Nothing close in meaning either. AI can look deeper.", "Search deeper with AI", view.deeper)
        view.canGetModel -> Quad("No highlights match", "Try other words. Or find highlights that mean the same thing. This gets a small model once (${MeaningIndex.GET_MB} MB).", "Find by meaning", view.getModel)
        else -> Quad("No highlights match", "Try other words.", "Clear search", onClear)
    }
    Column(modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 32.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(body, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
        if (action.isNotEmpty()) TextButton(onClick = run, modifier = Modifier.padding(top = 8.dp)) { Text(action) }
    }
}

private data class Quad(val a: String, val b: String, val c: String, val d: () -> Unit)

/** Settings for search, as in the Clips plugin: meaning search on the phone, how close, and how deep AI reads. */
@Composable
fun SearchSetup() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val cfg by app.obsi.core.search.SearchSettings.config.collectAsState()
    val c = cfg ?: androidx.compose.runtime.remember { app.obsi.core.search.SearchSettings.get(ctx) }
    val st by MeaningIndex.state.collectAsState()
    val aiOn by app.obsi.core.ai.Ai.usable.collectAsState()
    androidx.compose.runtime.LaunchedEffect(Unit) { MeaningIndex.start(ctx) }
    fun set(f: (app.obsi.core.search.SearchConfig) -> app.obsi.core.search.SearchConfig) = app.obsi.core.search.SearchSettings.update(ctx, f)
    Section("Search", footer = "Meaning search runs on this phone with a small model. No AI, no internet after the first download.") {
        SwitchListRow(
            "Find by meaning",
            when (st) {
                MeaningIndex.State.Ready, MeaningIndex.State.Idle -> "Finds highlights that mean the same thing, in other words. The model takes ${MeaningIndex.KEEP_MB} MB."
                MeaningIndex.State.Getting -> "Getting the model…"
                MeaningIndex.State.Loading -> "Starting…"
                MeaningIndex.State.Failed -> "Could not get the model. " + MeaningIndex.error
                else -> "Finds highlights that mean the same thing, in other words. Gets a small model once (${MeaningIndex.GET_MB} MB)."
            },
            c.meaning,
        ) { v -> set { it.copy(meaning = v) } }
        if (c.meaning) {
            RowDivider()
            ListRow("How close", "How near in meaning a highlight must be to show.") {
                MenuChip(listOf(MenuChoice("some", "Some"), MenuChoice("close", "Close"), MenuChoice("loose", "Loose")), c.near, { v -> set { it.copy(near = v) } })
            }
            if (st == MeaningIndex.State.Failed) {
                RowDivider()
                ListRow("Try again", null, onClick = { MeaningIndex.retry(ctx) })
            }
        }
        if (aiOn) {
            RowDivider()
            ListRow("Search deeper reads", if (c.depth == "likely") "AI reads the 60 likely highlights. Fewer tokens." else "AI reads every highlight, up to 2000. Finds the most.") {
                MenuChip(listOf(MenuChoice("all", "Every one"), MenuChoice("likely", "Likely ones")), c.depth, { v -> set { it.copy(depth = v) } })
            }
            if (!c.meaning) {
                RowDivider()
                SwitchListRow("Other words from AI", "While you type, AI gives other words for the search, to find more.", c.aiWords) { v -> set { it.copy(aiWords = v) } }
            }
        }
    }
}
