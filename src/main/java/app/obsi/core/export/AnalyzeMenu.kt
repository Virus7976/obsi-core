package app.obsi.core.export

import android.content.Context
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Highlight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import app.obsi.core.ai.Ai
import app.obsi.core.ai.Analysis
import app.obsi.core.ai.AnalysisJournal
import app.obsi.core.ai.OnPhone
import app.obsi.core.ui.AnalysisUi
import app.obsi.core.ui.ListRow
import app.obsi.core.ui.MenuItem
import app.obsi.core.ui.ReaderMenuOrigin
import app.obsi.core.ui.SheetOrigin

/**
 * Deep analysis where you look for it: its own "Analyze…" row in the reader's ⋮ menu, a small sheet with just the
 * Analyze rows ([analyzeOptions]), and a row in each app's search for "analyze", "deep" or "AI".
 *
 * With no AI set up nothing here shows in ⋮ (AI stays out of sight until you want it); Save and share keeps its
 * "Set up AI" row. In each app's reader (3 parts):
 * ```
 * val analyze = rememberAnalyzeState(itemKey, title, available = hasTextOrHighlights)
 * ReaderHeader(…, menuRing = analyze == AnalyzeState.Ready)    // the ring on ⋮
 * if (analyze != null) AnalyzeMenuItem(analyze, itemKey) { menu = false; analyzing = true }
 * if (analyzing) AnalyzeSheet(title, rows, onDismiss = { analyzing = false })
 * ```
 */
enum class AnalyzeState { Idle, Running, Ready }

/** The group [analyzeOptions] puts its rows in. */
const val ANALYZE_GROUP = "Analyze"

/** An analysis waiting for review this long or less still rings ⋮; an older one waits quietly in Analyses. */
private const val READY_FOR_MS = 7L * 24 * 60 * 60 * 1000

/**
 * Where [itemKey]'s analysis is: running now, ready to review, or neither. Null when AI is not set up or the item
 * has nothing to read ([available] false): then ⋮ shows nothing about analysis. [title] is the title the sheets are
 * opened with, since a running row is known by it.
 */
@Composable
fun rememberAnalyzeState(itemKey: String, title: String, available: Boolean = true): AnalyzeState? {
    val ctx = LocalContext.current
    val config by remember { Ai.store(ctx) }.state.collectAsState()
    val phone by OnPhone.state.collectAsState()
    val book by remember { AnalysisJournal.store(ctx) }.state.collectAsState()
    val runs by ExportJobs.runs.collectAsState()
    val setUp = remember(config, phone) { Analysis.setUp(ctx) }
    if (!available || !setUp) return null
    // The same key the Save and share sheet gives a row: "<title>|<row id>".
    val running = runs.values.any { r ->
        r.state == ExportJobs.State.Running && (r.key == "$title|analyze-deep" || r.key == "$title|analyze-highlights")
    }
    return when {
        running -> AnalyzeState.Running
        readyRun(book, itemKey) != null -> AnalyzeState.Ready
        else -> AnalyzeState.Idle
    }
}

/** The newest analysis of [itemKey] that is made but not reviewed yet, and not too old to ring ⋮. */
private fun readyRun(book: AnalysisJournal.Book, itemKey: String?): AnalysisJournal.Run? {
    val now = System.currentTimeMillis()
    return book.runs.firstOrNull { r ->
        (itemKey == null || r.itemKey == itemKey) && r.state == AnalysisJournal.PLANNED && now - r.at < READY_FOR_MS
    }
}

/**
 * The "Analyze…" row of the reader's ⋮ menu. Its name says where the analysis is: "Analyzing…" while it runs,
 * "Analysis ready to review" when it is done (a tap opens the review), else "Analyze…" ([onOpen] opens the sheet).
 */
@Composable
fun AnalyzeMenuItem(state: AnalyzeState, itemKey: String, onOpen: () -> Unit) {
    val ctx = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    MenuItem(
        text = {
            Text(
                when (state) {
                    AnalyzeState.Idle -> "Analyze…"
                    AnalyzeState.Running -> "Analyzing…"
                    AnalyzeState.Ready -> "Analysis ready to review"
                },
                color = if (state == AnalyzeState.Ready) scheme.primary else scheme.onSurface,
            )
        },
        leadingIcon = { Icon(Icons.Rounded.AutoAwesome, null, tint = if (state == AnalyzeState.Ready) scheme.primary else scheme.onSurfaceVariant) },
        onClick = {
            val ready = if (state == AnalyzeState.Ready) readyRun(AnalysisJournal.store(ctx).value, itemKey) else null
            if (ready != null) AnalysisUi.openReview(ctx, ready.id) else onOpen()
        },
    )
}

/**
 * The Analyze sheet: only the Analyze rows of [options] (analyze my highlights, deep analysis, past analyses),
 * grown from the reader's ⋮ and going back into it. Give it the same [title] as Save and share, so a running row
 * shows its ring in both.
 */
@Composable
fun AnalyzeSheet(title: String, options: List<ExportOption>, onDismiss: () -> Unit, origin: SheetOrigin? = ReaderMenuOrigin) {
    // The sheet is called Analyze, so its one group has no header saying "Analyze" again.
    ExportSheet(title, analyzeRows(options), onDismiss, heading = "Analyze", origin = origin, groupHeaders = false)
}

/**
 * The rows of the Analyze sheet. With no highlights yet, "Analyze my highlights" still shows and says how to make
 * one, so it is clear why only Deep analysis can run (a word lit up while it plays is not a highlight).
 */
internal fun analyzeRows(options: List<ExportOption>): List<ExportOption> {
    val rows = options.filter { it.group == ANALYZE_GROUP }
    if (rows.none { it.id == "analyze-deep" } || rows.any { it.id == "analyze-highlights" }) return rows
    val hint = ExportOption.action(
        "${INFO_ROW}analyze-highlights", "Analyze my highlights", "No highlights yet. Hold a word to highlight it, then come back here",
        Icons.Rounded.Highlight, ANALYZE_GROUP,
    ) { null }
    return listOf(hint) + rows
}

/**
 * "Analyze…" in an item's hold menu (a library row held), named like the reader's ⋮ row: "Analyzing…" while it
 * runs, "Analysis ready to review" when done (a tap opens the review), else "Analyze…" ([onOpen] opens the
 * [AnalyzePanel] step). Get [state] from [rememberAnalyzeState]; show nothing when it is null.
 */
@Composable
fun AnalyzeListRow(state: AnalyzeState, itemKey: String, onOpen: () -> Unit) {
    val ctx = LocalContext.current
    val ready = state == AnalyzeState.Ready
    ListRow(
        when (state) {
            AnalyzeState.Idle -> "Analyze…"
            AnalyzeState.Running -> "Analyzing…"
            AnalyzeState.Ready -> "Analysis ready to review"
        },
        subtitle = if (state == AnalyzeState.Idle) "Your highlights, a deep analysis or past ones" else null,
        icon = Icons.Rounded.AutoAwesome,
        titleColor = if (ready) MaterialTheme.colorScheme.primary else Color.Unspecified,
        onClick = {
            val run = if (ready) readyRun(AnalysisJournal.store(ctx).value, itemKey) else null
            if (run != null) AnalysisUi.openReview(ctx, run.id) else onOpen()
        },
    )
}

/** The Analyze sheet's rows as a step inside another sheet (a hold menu), with [onBack] as its back arrow. */
@Composable
fun AnalyzePanel(title: String, options: List<ExportOption>, onBack: () -> Unit) {
    ExportPanel(title, analyzeRows(options), heading = "Analyze", onBack = onBack, groupHeaders = false)
}

/** The words that find analysis in an app's search. */
object AnalyzeSearch {
    private val words = listOf("analyze", "analyse", "analysis", "analyses", "analyzing", "deep analysis", "deep")

    /** True when [query] asks for analysis: "ai" alone, or the start (3 letters or more) of one of [words]. */
    fun matches(query: String): Boolean {
        val q = query.trim().lowercase()
        if (q == "ai" || q == "a.i." || q == "ai analysis") return true
        if (q.length < 3) return false
        return words.any { it.startsWith(q) || q.startsWith(it) }
    }
}

/**
 * One row in an app's search when [query] asks for analysis ([AnalyzeSearch]): the analysis waiting for review,
 * else every analysis kept, else how to set up AI. Put it where the search's own rows start.
 */
fun LazyListScope.analyzeResult(query: String) {
    if (!AnalyzeSearch.matches(query)) return
    item(key = "analyze-result") { AnalyzeResult() }
}

@Composable
private fun AnalyzeResult() {
    val ctx = LocalContext.current
    val book by remember { AnalysisJournal.store(ctx) }.state.collectAsState()
    val config by remember { Ai.store(ctx) }.state.collectAsState()
    val setUp = remember(config) { Analysis.setUp(ctx) }
    val ready = readyRun(book, null)
    val n = book.runs.size
    when {
        !setUp -> ListRow(
            "Analyze with AI", "Set up AI in Settings, then open an item and tap ⋮ › Analyze", Icons.Rounded.AutoAwesome,
            onClick = { openSetup(ctx) },
        )
        ready != null -> ListRow(
            "Analysis ready to review", ready.itemTitle, Icons.Rounded.AutoAwesome, titleColor = MaterialTheme.colorScheme.primary,
            onClick = { AnalysisUi.openReview(ctx, ready.id) },
        )
        else -> ListRow(
            if (n == 0) "Analyses" else "Analyses ($n)",
            if (n == 0) "For a deep analysis, open an item and tap ⋮ › Analyze" else "Open, undo or redo. For a new one, open an item and tap ⋮ › Analyze",
            Icons.Rounded.AccountTree,
            onClick = { AnalysisUi.open(ctx) },
        )
    }
}

private fun openSetup(ctx: Context) = AnalysisUi.openSetup(ctx)

/**
 * "Analyses" for the More list on Home, beside Highlights, so what AI made is never more than a tap away. Shows only
 * once there is one; the line under it says when one waits for review.
 */
@Composable
fun AnalysesHomeRow() {
    val ctx = LocalContext.current
    val book by remember { AnalysisJournal.store(ctx) }.state.collectAsState()
    if (book.runs.isEmpty()) return
    val waiting = book.runs.count { it.state == AnalysisJournal.PLANNED }
    ListRow(
        "Analyses",
        subtitle = when (waiting) { 0 -> null; 1 -> "1 ready to review"; else -> "$waiting ready to review" },
        icon = Icons.Rounded.AccountTree,
        value = book.runs.size.toString(),
        onClick = { AnalysisUi.open(ctx) },
    )
}
