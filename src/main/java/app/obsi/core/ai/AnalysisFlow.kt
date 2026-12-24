package app.obsi.core.ai

import android.content.Context
import app.obsi.core.export.ExportDoc
import kotlinx.coroutines.withContext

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
        // Every AI call of this run goes in the ledger under one job, about this item.
        val meter = AiMeter(mode.id, itemKey, doc.shownTitle)
        val found = withContext(meter) { Analysis.run(context, doc, mode, itemKey) { progress(it * 0.92f) } }
        val notes = v.notes()
        progress(0.95f)
        val templates = AnalysisPlan.findTemplates(v.templates())
        val st = AnalysisJournal.store(context)
        val model = Analysis.modelName(context, mode)
        val now = System.currentTimeMillis()
        // Where everything found is kept in the vault, for Clips and later questions (see Knowledge).
        // Where it already is when it has been written before (its name never moves), else named from the title.
        val knowledge = runCatching { Knowledge.mirrorOf(context, itemKey) }.getOrDefault("").ifBlank { Knowledge.mirrorPath(v.appFolder, doc.shownTitle, itemKey) }
        val plan = AnalysisPlan.build(
            AnalysisPlan.Input(
                doc = doc, result = found.result, mode = mode, model = model, date = now, appFolder = v.appFolder,
                notes = notes, templates = templates, templateFolder = v.templateFolder(), answered = st.value.templates.keys,
                itemNote = itemNote, parts = found.parts, missed = found.missed, knowledge = knowledge, itemKey = itemKey,
            ),
        ).let { p -> AnalysisBooks.keepCover(context, doc, itemKey)?.let { c -> p.copy(book = p.book.copy(cover = c)) } ?: p }
        val run = AnalysisJournal.Run(
            id = AnalysisJournal.newId(), at = now, app = doc.app, itemKey = itemKey, itemTitle = doc.shownTitle, itemNote = itemNote,
            mode = mode.id, model = model, vault = v.vaultName, plan = plan, usage = found.usage, reused = found.reused,
        )
        st.add(run)
        // Everything found is kept on the phone, so this item never has to be analysed again (see AnalysisMemory).
        if (mode == Analysis.Mode.Deep) runCatching {
            AnalysisMemory.book(context, itemKey).keepItem(
                AnalysisMemory.ItemRecord(
                    itemKey = itemKey, app = doc.app, title = doc.shownTitle, author = doc.author, kind = doc.kind, url = doc.url,
                    mode = mode.id, model = model, at = now, runId = run.id, words = found.records.sumOf { it.words }, parts = found.parts,
                    partKeys = found.records.map { it.key }, reused = found.reused, result = found.result, usage = found.usage,
                ),
            )
        }
        // The item's record: what it is (title, ISBN, channel...) and everything found, for Ask and search. The vault
        // copy waits for the review, like the notes.
        val notePath = itemNote?.let { n -> notes.firstOrNull { it.name.equals(Analysis.cleanName(n), true) }?.path }.orEmpty()
        runCatching { Knowledge.fromAnalysis(context, doc, itemKey, mode, found, run, plan, notePath, knowledge) }
        val n = plan.creates() + plan.appends()
        AiLedger.made(context, meter, "Planned $n ${if (n == 1) "note" else "notes"}" + if (found.reused > 0) ", ${found.reused} parts reused" else "", "run:${run.id}")
        progress(1f)
        return run
    }
}
