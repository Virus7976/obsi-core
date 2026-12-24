package app.obsi.core.export

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Highlight
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.History
import app.obsi.core.ai.AiCost
import app.obsi.core.ai.AiLedger
import app.obsi.core.ai.jobs
import app.obsi.core.ai.Analysis
import app.obsi.core.ai.AnalysisFlow
import app.obsi.core.ai.AnalysisJournal
import app.obsi.core.ui.AnalysisUi
import kotlinx.coroutines.currentCoroutineContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * How far an [ExportOption.action] row is, for its ring and its "Working 40%" line. [ExportJobs] puts one in the
 * coroutine an action runs in; an action reports with [exportProgress].
 */
class ExportProgress(val report: (Float) -> Unit) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ExportProgress>
}

/** Reports 0 to 1 from inside an [ExportOption.action]. Does nothing outside one. */
suspend fun exportProgress(f: Float) {
    currentCoroutineContext()[ExportProgress]?.report?.invoke(f)
}

/**
 * The "Analyze" rows of the Save and share sheet, for any item with text or highlights:
 * - **Analyze my highlights**: your highlights, each with the words around it. Quick and cheap.
 * - **Deep analysis**: the whole text plus your highlights, extremely thorough. The line under it says how big it is
 *   before anything runs: "About 40k words · 9 parts · about 2 min · DeepSeek".
 * - **Analyses (N)**: every analysis of this item, to open, undo, redo or delete. Only when there is one.
 *
 * Tapping an analysis row runs AI in the background (ring on the row, the jobs ring, a notification with Cancel).
 * Nothing goes into the vault then: the review opens with every note it will make or add to, each with a tick box,
 * and only "Create N notes" writes them ([app.obsi.core.ui.AnalysisUi]). With no AI set up, one row says "Set up AI
 * in Settings to use this" and opens that setting. Nothing ever runs by itself.
 *
 * In each app, where the sheet's rows are built (2 lines):
 * ```
 * options += ExportOption.document(doc)
 * options += analyzeOptions(context, doc, itemKey = item.id, itemNote = noteNameOrNull)
 * ```
 * [itemKey] is the app's id for the item (it keys the item's analyses). [itemNote] is the name of the item's own note
 * in the vault (no `.md`), when the app made one: the notes link to it, and each highlight links to its `^hl-<id>`
 * block there. Pass null when there is none.
 */
fun analyzeOptions(
    context: Context, doc: ExportDoc, itemKey: String, itemNote: String? = null, group: String = "Analyze",
): List<ExportOption> = analyzeOptions(context, doc, itemKey, itemNote, group, words = null) { doc }

/**
 * The same rows for an app that loads the full text only when it is needed (a long book): [preview] is the cheap
 * document the sheet has now (title and highlights, maybe no text), [words] the length of the full text when known
 * (for the "About 40k words" line), and [full] makes the real document when a row is tapped.
 */
fun analyzeOptions(
    context: Context, preview: ExportDoc, itemKey: String, itemNote: String? = null, group: String = "Analyze",
    words: Int?, full: suspend () -> ExportDoc,
): List<ExportOption> {
    val doc = preview
    val out = ArrayList<ExportOption>()
    val count = runCatching { AnalysisJournal.store(context).forItem(itemKey) }.getOrDefault(emptyList())
    if (!Analysis.setUp(context)) {
        out += ExportOption.action("analyze-setup", "Analyze with AI", "Set up AI in Settings to use this", Icons.Rounded.AutoAwesome, group) { ctx ->
            AnalysisUi.openSetup(ctx)
            null
        }
    } else {
        // Who runs it and what it will cost, said before anything runs.
        val deepModel = Analysis.modelName(context, Analysis.Mode.Deep)
        val dayModel = Analysis.modelName(context, Analysis.Mode.Highlights)
        if (doc.highlights.isNotEmpty()) {
            val n = doc.highlights.size
            val est = Analysis.estimate(doc, Analysis.Mode.Highlights)
            val about = listOfNotNull(if (n == 1) "Your highlight, with the words around it" else "Your $n highlights, with the words around them", "about ${Analysis.time(est.seconds)}", AiCost.said(est, Analysis.Mode.Highlights, dayModel)).joinToString(" · ")
            out += row("analyze-highlights", "Analyze my highlights", about, Analysis.Mode.Highlights, full, itemKey, itemNote, group, Icons.Rounded.Highlight)
        }
        if (doc.blocks.isNotEmpty() || (words ?: 0) > 0) {
            val est = if (doc.blocks.isNotEmpty() || words == null) Analysis.estimate(doc, Analysis.Mode.Deep) else Analysis.estimateWords(words)
            val about = listOfNotNull(est.said(), AiCost.said(est, Analysis.Mode.Deep, deepModel)).joinToString(" · ")
            out += row("analyze-deep", "Deep analysis", about, Analysis.Mode.Deep, full, itemKey, itemNote, group, Icons.Rounded.AccountTree)
        }
    }
    if (count.isNotEmpty()) {
        val last = count.first()
        out += ExportOption.action("analyses", "Analyses (${count.size})", "Last one: ${last.stateWord.lowercase()}. Open, undo or redo", Icons.Rounded.History, group) { ctx ->
            AnalysisUi.open(ctx, itemKey)
            null
        }
    } else {
        // No analysis yet, but AI did other things for this item (context, tags, fields): see them from the item.
        val jobs = runCatching { AiLedger.jobs(AiLedger.store(context).forItem(itemKey)) }.getOrDefault(emptyList())
        if (jobs.isNotEmpty()) {
            val kinds = jobs.map { AiLedger.kindWord(it.kind) }.distinct().take(3).joinToString(", ")
            out += ExportOption.action("ai-did", "What AI did (${jobs.size})", "$kinds. See what it made, or undo it", Icons.Rounded.History, group) { ctx ->
                AnalysisUi.openAiDid(ctx, itemKey)
                null
            }
        }
    }
    return out
}

private fun row(
    id: String, label: String, about: String, mode: Analysis.Mode, full: suspend () -> ExportDoc, itemKey: String, itemNote: String?, group: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
) = ExportOption.action(id, label, about, icon, group) { ctx ->
    val report = currentCoroutineContext()[ExportProgress]?.report ?: { _: Float -> }
    val run = AnalysisFlow.plan(ctx, full(), mode, itemKey, itemNote) { report(it) }
    AnalysisUi.openReview(ctx, run.id)
    val n = run.plan.creates() + run.plan.appends()
    val spent = AiCost.after(run.usage, run.reused)
    "Ready to review: $n ${if (n == 1) "note" else "notes"}" + if (spent.isNotBlank()) " · $spent" else ""
}
