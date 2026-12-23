package app.obsi.core.ai

import android.content.Context
import app.obsi.core.export.ExportDoc

/**
 * The steps of one analysis, joined up for the Save and share rows and the Analyses screen:
 * [plan] (AI reads, a plan is kept, nothing written), then the review, then [AnalysisJournal.apply].
 */
object AnalysisFlow {
    /**
     * Runs AI on [doc] and keeps the plan in the journal as [AnalysisJournal.PLANNED]. Nothing goes into the vault.
     * [itemKey] is the app's id for the item; [itemNote] its own note's name, when it has one. Throws [AiException]
     * with a plain message (no vault picked, AI not set up, AI failed).
     */
    suspend fun plan(
        context: Context, doc: ExportDoc, mode: Analysis.Mode, itemKey: String, itemNote: String? = null,
        vault: AnalysisVault? = SafVault.of(context), progress: (Float) -> Unit = {},
    ): AnalysisJournal.Run {
        // The vault first: no AI is paid for when there is nowhere to put the notes.
        val v = vault ?: throw AiException("Pick your Obsidian vault in Settings first.")
        if (!Analysis.setUp(context)) throw AiException("Set up AI in Settings first.")
        val found = Analysis.run(context, doc, mode) { progress(it * 0.92f) }
        val notes = v.notes()
        progress(0.95f)
        val templates = AnalysisPlan.findTemplates(v.templates())
        val st = AnalysisJournal.store(context)
        val model = Analysis.modelName(context, mode)
        val now = System.currentTimeMillis()
        val plan = AnalysisPlan.build(
            AnalysisPlan.Input(
                doc = doc, result = found.result, mode = mode, model = model, date = now, appFolder = v.appFolder,
                notes = notes, templates = templates, templateFolder = v.templateFolder(), answered = st.value.templates.keys,
                itemNote = itemNote, parts = found.parts, missed = found.missed,
            ),
        )
        val run = AnalysisJournal.Run(
            id = AnalysisJournal.newId(), at = now, app = doc.app, itemKey = itemKey, itemTitle = doc.shownTitle, itemNote = itemNote,
            mode = mode.id, model = model, vault = v.vaultName, plan = plan,
        )
        st.add(run)
        progress(1f)
        return run
    }
}
