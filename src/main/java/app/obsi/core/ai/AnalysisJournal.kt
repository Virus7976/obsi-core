package app.obsi.core.ai

import android.content.Context
import app.obsi.core.data.JsonFileStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/**
 * Every analysis is kept in the app: when, which item, which model, the plan (every note, word for word), and exactly
 * what was written. So:
 * - [write] does what you ticked and records each file made and each section added;
 * - [undo] takes back exactly that: a note it made is deleted when it is unchanged (moved to Obsidian's trash when you
 *   edited it since), a section it added is taken out when it is still there word for word; what could not be taken
 *   back is said;
 * - after Undo the run stays, marked undone, and can be written again from its saved plan without paying for AI again;
 * - only Delete takes it out of the app (the notes in the vault stay as they are).
 */
object AnalysisJournal {
    const val PLANNED = "planned"
    const val WRITTEN = "written"
    const val UNDONE = "undone"

    /** One thing written: a note made ([AnalysisPlan.CREATE], [text] the whole note) or a section added ([AnalysisPlan.APPEND]). */
    @Serializable
    data class Done(val path: String, val action: String, val text: String)

    /** One analysis. [state]: [PLANNED] (waiting for review), [WRITTEN] or [UNDONE]. */
    @Serializable
    data class Run(
        val id: String,
        val at: Long,
        val app: String,
        /** The app's id for the item, so its sheet can show its own analyses. */
        val itemKey: String,
        val itemTitle: String,
        val itemNote: String? = null,
        val mode: String,
        val model: String,
        val vault: String = "",
        val state: String = PLANNED,
        val plan: AnalysisPlan.Plan,
        val done: List<Done> = emptyList(),
        val problems: List<String> = emptyList(),
        val writtenAt: Long = 0L,
        val undoneAt: Long = 0L,
        /** What AI cost for this run, in tokens (cached ones counted apart). Zero for runs made before this was kept. */
        val usage: Ai.Usage = Ai.Usage(),
        /** Parts of the text whose answers came from an earlier run of the same item, at no cost. */
        val reused: Int = 0,
    ) {
        val stateWord: String get() = when (state) { PLANNED -> "Ready to review"; WRITTEN -> "Written"; else -> "Undone" }
    }

    /** Everything kept: the runs, newest first, and the answer per kind to "Make a template?" (its path, or "no"). */
    @Serializable
    data class Book(val runs: List<Run> = emptyList(), val templates: Map<String, String> = emptyMap())

    internal val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

    fun encode(b: Book): String = json.encodeToString(Book.serializer(), b)
    fun decode(s: String): Book = json.decodeFromString(Book.serializer(), s)

    fun newId(): String = UUID.randomUUID().toString().take(12)

    // ------------------------------------------------------------------ writing and taking back (pure, over AnalysisVault)

    /** What [write] or [undo] did: the files written and anything that went wrong, in plain words. */
    class Outcome(val done: List<Done>, val problems: List<String>)

    /**
     * Writes the ticked items of [plan]: new notes are made (never over a note that exists: that is said), sections are
     * added at the end of their notes. [templates] are template asks you said yes to; they are saved too (not undone).
     *
     * Safe to run again after it was stopped half way: a note that is already there word for word, or a section already
     * in its note word for word, is not written twice; it is counted as done. [onDone] hears each thing as soon as it is
     * written (or found already written), so the caller can keep it at once.
     */
    suspend fun write(
        vault: AnalysisVault,
        plan: AnalysisPlan.Plan,
        templates: List<AnalysisPlan.TemplateAsk> = emptyList(),
        onDone: suspend (Done) -> Unit = {},
    ): Outcome {
        val done = ArrayList<Done>()
        val problems = ArrayList<String>()
        suspend fun record(d: Done) { done += d; onDone(d) }
        templates.forEach { t -> if (!vault.create(t.path, t.text) && vault.read(t.path) == null) { problems += "Could not save the template ${t.path}." } }
        val mapOn = plan.chosen().any { it.role == "map" }
        val mapName = plan.mapPath.substringAfterLast('/').removeSuffix(".md")
        // Notes planned but not written: the analysis does not link to them.
        val missing = plan.items.filter { it.action == AnalysisPlan.CREATE && !it.on }.map { it.title }
        plan.chosen().map { item ->
            if (item.role != "analysis") item
            else item.copy(text = AnalysisPlan.unlinkMissing(if (mapOn) item.text else AnalysisPlan.withoutMap(item.text, mapName), missing))
        }.forEach { item ->
            when (item.action) {
                AnalysisPlan.CREATE -> {
                    if (vault.create(item.path, item.text)) record(Done(item.path, AnalysisPlan.CREATE, item.text))
                    else {
                        val there = vault.read(item.path)
                        when {
                            there != null && same(there, item.text) -> record(Done(item.path, AnalysisPlan.CREATE, item.text)) // Written by an earlier try.
                            there != null -> problems += "${item.title} is already there, so it was left as it is."
                            else -> problems += "Could not make ${item.title}."
                        }
                    }
                }
                AnalysisPlan.APPEND -> {
                    val now = vault.read(item.path)
                    if (now == null) { problems += "${item.title} could not be read, so nothing was added."; return@forEach }
                    if (holds(now, item.text)) { record(Done(item.path, AnalysisPlan.APPEND, item.text)); return@forEach } // Added by an earlier try.
                    val next = appended(now, item.text)
                    if (vault.replace(item.path, next)) record(Done(item.path, AnalysisPlan.APPEND, item.text))
                    else problems += "Could not add to ${item.title}."
                }
            }
        }
        return Outcome(done, problems)
    }

    /** True when [note] already has [section] in it word for word (line endings aside). */
    fun holds(note: String, section: String): Boolean {
        val s = section.replace("\r\n", "\n").trim()
        return s.isNotEmpty() && note.replace("\r\n", "\n").contains(s)
    }

    /** [note] with [section] added at its end. */
    fun appended(note: String, section: String): String = note.trimEnd('\n', '\r', ' ') + section

    /**
     * [note] with [section] taken out again: its last place, word for word. Null when it is not there unchanged (you
     * edited it), so nothing is taken.
     */
    fun unappend(note: String, section: String): String? {
        val i = note.lastIndexOf(section)
        if (i < 0) {
            // Line endings may have been changed by another app.
            val n = note.replace("\r\n", "\n"); val s = section.replace("\r\n", "\n")
            val j = n.lastIndexOf(s)
            if (j < 0) return null
            return (n.substring(0, j) + n.substring(j + s.length)).trimEnd() + "\n"
        }
        return (note.substring(0, i) + note.substring(i + section.length)).trimEnd() + "\n"
    }

    /**
     * Takes back exactly [done], in reverse order. Returns what is left (could not be taken back) and why.
     * [onTaken] hears each one as soon as it is taken back (or found gone), so the caller can keep that at once.
     */
    suspend fun undo(vault: AnalysisVault, done: List<Done>, onTaken: suspend (Done) -> Unit = {}): Outcome {
        val left = ArrayList<Done>()
        val problems = ArrayList<String>()
        done.asReversed().forEach { d ->
            val name = d.path.substringAfterLast('/').removeSuffix(".md")
            val now = vault.read(d.path)
            val taken = when {
                now == null -> true // Gone already: nothing to take back.
                d.action == AnalysisPlan.CREATE && same(now, d.text) -> if (vault.delete(d.path)) true else { problems += "Could not remove $name."; false }
                d.action == AnalysisPlan.CREATE -> {
                    if (vault.trash(d.path)) { problems += "$name was changed since, so it went to Obsidian's trash instead."; true }
                    else { problems += "$name was changed since and could not be moved to the trash."; false }
                }
                else -> {
                    val back = unappend(now, d.text)
                    if (back == null) { problems += "The section in $name was changed, so it was left."; false }
                    else if (!vault.replace(d.path, back)) { problems += "Could not take the section out of $name."; false }
                    else true
                }
            }
            if (taken) onTaken(d) else left += d
        }
        return Outcome(left.asReversed(), problems)
    }

    /** [list] with [d] added, once (a retry finds the same thing again). */
    internal fun plus(list: List<Done>, d: Done): List<Done> = if (d in list) list else list + d

    /** [list] without one [d]. */
    internal fun minus(list: List<Done>, d: Done): List<Done> {
        val i = list.indexOf(d)
        return if (i < 0) list else list.subList(0, i) + list.subList(i + 1, list.size)
    }

    private fun same(a: String, b: String) = a.replace("\r\n", "\n").trimEnd() == b.replace("\r\n", "\n").trimEnd()

    // ------------------------------------------------------------------ the store

    @Volatile private var store: Store? = null

    fun store(context: Context): Store = store ?: synchronized(this) {
        store ?: Store(context.applicationContext).also { store = it }
    }

    /** The analyses kept on this phone, for this app. */
    class Store(context: Context) : JsonFileStore<Book>(File(context.filesDir, "analyses.json")) {
        private val _state = MutableStateFlow(readOrNull() ?: Book())
        val state: StateFlow<Book> = _state.asStateFlow()
        val value: Book get() = _state.value

        override fun encode(value: Book) = AnalysisJournal.encode(value)
        override fun decode(text: String) = AnalysisJournal.decode(text)

        fun update(block: (Book) -> Book) { _state.update(block); persist(_state.value) }

        fun run(id: String): Run? = value.runs.firstOrNull { it.id == id }
        fun add(run: Run) = update { b -> b.copy(runs = listOf(run) + b.runs.filter { it.id != run.id }) }
        fun change(id: String, block: (Run) -> Run) = update { b -> b.copy(runs = b.runs.map { if (it.id == id) block(it) else it }) }
        fun delete(id: String) = update { b -> b.copy(runs = b.runs.filter { it.id != id }) }
        fun forItem(itemKey: String): List<Run> = value.runs.filter { it.itemKey == itemKey }
        fun answer(kind: String, value: String) = update { b -> b.copy(templates = b.templates + (kind to value)) }
    }

    // ------------------------------------------------------------------ the steps, for the screens

    /**
     * Where writing and taking back run: not the screen's, so Back, turning the phone or closing the window never stops
     * one half way. Each note is kept in the store as it is written, so even a killed app knows what it made.
     */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _working = MutableStateFlow<Set<String>>(emptySet())

    /** The runs being written or taken back right now, by id. The screens hold Back while theirs is here. */
    val working: StateFlow<Set<String>> = _working.asStateFlow()

    /** Runs [block] for run [id] where the screen cannot stop it. False (and nothing run) when that run is busy already. */
    fun work(id: String, block: suspend () -> Unit): Boolean {
        var took = false
        _working.update { now -> if (id in now) now else { took = true; now + id } }
        if (!took) return false
        scope.launch {
            try { runCatching { block() } } finally { _working.update { it - id } }
        }
        return true
    }

    /** Writes [run]'s plan (as ticked now) and records it. [templates]: asks you said yes to; [declined]: asks you said no to. */
    suspend fun apply(context: Context, vault: AnalysisVault, run: Run, templates: List<AnalysisPlan.TemplateAsk>, declined: List<String>): Outcome {
        val st = store(context)
        val out = write(vault, run.plan, templates) { d -> st.change(run.id) { it.copy(done = plus(it.done, d)) } }
        templates.forEach { st.answer(it.kind, it.path) }
        declined.forEach { st.answer(it, "no") }
        st.change(run.id) { r ->
            r.copy(state = WRITTEN, done = out.done.fold(r.done) { acc, d -> plus(acc, d) }, problems = out.problems, writtenAt = System.currentTimeMillis(), plan = r.plan.copy(asks = emptyList()))
        }
        // The item's knowledge file goes into the vault with the notes, so Clips and later questions read it.
        runCatching { Knowledge.runState(context, run.itemKey, run.id, WRITTEN)?.let { Knowledge.publish(context, it, vault) } }
        return out
    }

    /** Takes back what [run] wrote. It stays in the app, marked undone. */
    suspend fun undo(context: Context, vault: AnalysisVault, run: Run): Outcome {
        val st = store(context)
        val out = undo(vault, st.run(run.id)?.done ?: run.done) { d -> st.change(run.id) { it.copy(done = minus(it.done, d)) } }
        st.change(run.id) { it.copy(state = if (it.done.isEmpty()) UNDONE else WRITTEN, problems = out.problems, undoneAt = System.currentTimeMillis()) }
        // What was found stays known (no AI to pay again); the record says the notes were taken back.
        if (st.run(run.id)?.state == UNDONE) AiLedger.undone(context, "run:${run.id}")
        if (st.run(run.id)?.state == UNDONE) runCatching { Knowledge.runState(context, run.itemKey, run.id, UNDONE)?.let { Knowledge.publish(context, it, vault) } }
        return out
    }
}
