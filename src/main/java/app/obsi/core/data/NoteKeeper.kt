package app.obsi.core.data

import app.obsi.core.obsidian.AutoSave
import app.obsi.core.share.DeviceSync
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Keeps Obsidian notes in step with your highlights, the same in every Obsi app:
 * - "Save by itself" on: the first highlight of a book, article, video or lesson makes its note a few seconds later.
 * - "Keep clipped notes up to date" on: a clipped item's new highlights and notes go into its note a few seconds later.
 *
 * Every item with a change still to write is kept in a small file ([Waiting]) until its note is written, so a
 * change is never lost: not to a closed app, a phone restart, or a vault the app cannot reach for a while.
 * Waiting notes are tried again when the app starts, when the vault folder is picked again, when you tap
 * Try again, and after any note is written. Never on a timer, so it costs no battery while nothing changes.
 * Only changes made on this phone count: highlights another device sent through sync are written by that device.
 */
object NoteKeeper {
    /** How long a note edit waits before the Obsidian note is updated. */
    const val NOTE_WAIT = 20_000L

    /** What the keeper needs to know about one item. */
    class Item(val id: String, val highlights: List<Highlight>, val clippedAt: Long)

    /**
     * Items whose note still has to be written, by id, with why the last try failed ("" when it has not been
     * tried yet). Kept in [file], written only when it changes.
     */
    class Waiting(private val file: File?) {
        private val map = MapSerializer(String.serializer(), String.serializer())

        /** True when the file was there at start: false the first time this version runs. */
        val existed: Boolean = file?.exists() == true
        private val _ids = MutableStateFlow(read())
        val ids: StateFlow<Map<String, String>> = _ids.asStateFlow()

        private fun read(): Map<String, String> =
            runCatching { file?.takeIf { it.exists() }?.let { storeJson.decodeFromString(map, it.readText()) } }.getOrNull().orEmpty()

        private fun change(f: (Map<String, String>) -> Map<String, String>) {
            var before: Map<String, String> = emptyMap()
            var after: Map<String, String> = emptyMap()
            _ids.update { now -> before = now; f(now).also { after = it } }
            val file = file ?: return
            if (after == before) return
            synchronized(this) {
                runCatching {
                    // A new file first, then put in place: a kill while writing never leaves half a file.
                    val tmp = File(file.parentFile, file.name + ".tmp")
                    tmp.writeText(storeJson.encodeToString(map, _ids.value))
                    if (!tmp.renameTo(file)) { file.writeText(tmp.readText()); tmp.delete() }
                }
            }
        }

        /** [id] has a change to write. Keeps the reason of an earlier failure. */
        fun add(id: String) = change { if (id in it) it else it + (id to "") }

        fun failed(id: String, why: String) = change { it + (id to why) }

        /** [id]'s note is written: it waits no more. */
        fun done(id: String) = change { it - id }

        fun has(id: String) = id in _ids.value
    }

    @Volatile private var waitingStore: Waiting = Waiting(null)
    private val waitingFlow = MutableStateFlow<StateFlow<Map<String, String>>>(waitingStore.ids)

    /** Notes still to write: item id to why the last try failed ("" when not tried yet). */
    val waiting: StateFlow<Map<String, String>> get() = waitingFlow.value

    private val _missing = MutableStateFlow<Set<String>>(emptySet())

    /** Items whose note was not found in the vault (moved, renamed or removed): "Note not found. Save again?" */
    val missing: StateFlow<Set<String>> = _missing.asStateFlow()

    private val _offer = MutableStateFlow(0)

    /** Items with highlights but no note, offered once a vault is linked: "Save 12 items with highlights but no note". */
    val offer: StateFlow<Int> = _offer.asStateFlow()

    /** The one line for the Obsidian settings: "3 notes waiting: vault access lost". Null when none wait. */
    fun summary(waiting: Map<String, String>): String? {
        if (waiting.isEmpty()) return null
        val n = waiting.size
        val why = waiting.values.filter { it.isNotBlank() }.map { AutoSave.reason(it) }
            .groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
        return "$n note${if (n == 1) "" else "s"} waiting" + (why?.let { ": $it" } ?: "")
    }

    /** True when the waiting notes wait for the vault folder, so "Pick again" is the way out. */
    fun needsVault(waiting: Map<String, String>): Boolean = waiting.values.any { it.isNotBlank() && AutoSave.reason(it) == "vault access lost" }

    // ---------- the watch ----------

    private class Session(
        val scope: CoroutineScope,
        val settings: () -> AppSettings,
        val update: suspend (String) -> String?,
        val first: (String) -> Unit,
    ) {
        @Volatile var latest: Map<String, Item> = emptyMap()
        val pending = ConcurrentHashMap<String, Job>()
        @Volatile var retrying: Job? = null
        @Volatile var lastRetryAll = 0L
    }

    @Volatile private var session: Session? = null

    /**
     * Watches [items] and writes their notes. [update] adds what is missing to an item's note, never making a
     * new one, and gives back AutoSave's message. [first] makes an item's first note, as "Save by itself" does,
     * whatever the setting (the keeper checks it first), and gives its result to [report].
     * [caughtUp]: a file that says the one-time catch-up is done; null for no catch-up.
     * [waitingFile]: where the notes still to write are kept; null keeps them in memory only.
     */
    fun watch(
        scope: CoroutineScope,
        items: Flow<List<Item>>,
        settings: () -> AppSettings,
        update: suspend (String) -> String?,
        first: (String) -> Unit,
        caughtUp: File? = null,
        waitingFile: File? = null,
    ) {
        val store = open(waitingFile)
        val ses = Session(scope, settings, update, first)
        session = ses
        // Leaving the app: what waits its few seconds is written now, before the phone may stop the app.
        runCatching {
            androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
                override fun onStop(owner: androidx.lifecycle.LifecycleOwner) { flush() }
            })
        }
        scope.launch {
            val seen = HashMap<String, Int>()
            val seenShape = HashMap<String, Int>()
            var catchUp = caughtUp != null && !caughtUp.exists()
            // The first run of this version has no list yet: an edit made before the restart is found the old way, once.
            var legacy = !store.existed
            var started = false
            items.collect { list ->
                ses.latest = list.associateBy { it.id }
                var queued = 0
                val s = settings()
                for (a in list) {
                    val sig = a.highlights.map { listOf(it.id, it.text, it.note, it.tags.joinToString(","), it.about, it.links.hashCode(), it.color, it.source, it.origin) }.hashCode()
                    val before = seen.put(a.id, sig)
                    // The same highlights, only a note typed: wait longer, so a note is written once it is finished.
                    val shape = a.highlights.map { listOf(it.id, it.text, it.tags.joinToString(","), it.about, it.links.hashCode(), it.color, it.source, it.origin) }.hashCode()
                    val noteOnly = seenShape.put(a.id, shape) == shape && before != null && before != sig
                    when (plan(before, sig, a, s, catchUp, legacy) { DeviceSync.cameFromSync(it) }) {
                        Plan.Update -> {
                            store.add(a.id)
                            val wait = (if (noteOnly) NOTE_WAIT else 6_000L) + (if (before == null) 2_000L * queued++ else 0L)
                            schedule(ses, a.id, wait)
                        }
                        // The first highlight of an item that has no note yet: make its note.
                        Plan.First -> { store.add(a.id); schedule(ses, a.id, 6_000L) }
                        Plan.None -> {}
                    }
                }
                if (catchUp && list.isNotEmpty()) { catchUp = false; runCatching { caughtUp?.writeText("1") } }
                if (legacy && list.isNotEmpty()) legacy = false
                // At start: what still waited when the app last closed is tried again, a little later.
                if (!started) { started = true; retryAll(ses, after = 8_000L, now = true) }
            }
        }
    }

    /** Reads the waiting list from [waitingFile] and uses it. Called by [watch]; tests call it alone. */
    internal fun open(waitingFile: File?): Waiting {
        val store = Waiting(waitingFile)
        // Made at once, so the next start knows this version ran (see legacy in watch).
        if (waitingFile != null && !store.existed) runCatching { waitingFile.writeText("{}") }
        waitingStore = store
        waitingFlow.value = store.ids
        return store
    }

    internal enum class Plan { None, Update, First }

    /**
     * What one item's new state asks for. [before] is its highlights' fingerprint as last seen (null: first
     * seen, at start), [sig] the one now. [fromSync] tells whether the change came from another device; it is
     * asked only for a real change, since it answers once.
     */
    internal fun plan(before: Int?, sig: Int, a: Item, s: AppSettings, catchUp: Boolean, legacy: Boolean, fromSync: (String) -> Boolean): Plan {
        val changedHere = before != null && before != sig
        // Highlights another device made: that device writes the note.
        if (changedHere && fromSync(a.id)) return Plan.None
        return if (a.clippedAt > 0) {
            val due = if (before == null) catchUp && a.highlights.isNotEmpty() || legacy && a.highlights.any { it.createdAt > a.clippedAt } else changedHere
            if (due && s.keepNotesUpdated) Plan.Update else Plan.None
        } else if (s.autoClip && changedHere && a.highlights.isNotEmpty()) Plan.First else Plan.None
    }

    private fun schedule(ses: Session, id: String, wait: Long) {
        ses.pending.remove(id)?.cancel()
        ses.pending[id] = ses.scope.launch {
            delay(wait)
            ses.pending.remove(id)
            attempt(ses, id)
        }
    }

    /** Writes [id]'s note now. Its result goes to [report]. */
    private suspend fun attempt(ses: Session, id: String) {
        val a = ses.latest[id]
        // Gone from the list (removed, or made private): nothing more is written to its note.
        if (a == null || a.highlights.isEmpty() && a.clippedAt <= 0L) { waitingStore.done(id); return }
        if (a.clippedAt > 0) {
            if (!ses.settings().keepNotesUpdated) { waitingStore.done(id); return }
            val message = runCatching { ses.update(id) }.getOrElse { e -> AutoSave.NOT_SAVED + (e.message ?: "something went wrong.") }
            report(id, message)
        } else {
            // Its result comes back through report().
            ses.first(id)
        }
    }

    /**
     * What a save of [id] gave back (AutoSave's message). A save that worked takes it off the list and gives the
     * others that failed a new try, since the vault answers again; a failure stays on the list with its reason.
     */
    fun report(id: String, message: String?) {
        val store = waitingStore
        when {
            AutoSave.notFound(message) -> { store.done(id); _missing.update { it + id } }
            AutoSave.worked(message) -> {
                store.done(id)
                _missing.update { it - id }
                val ses = session
                if (ses != null && store.ids.value.values.any { it.isNotBlank() }) retryAll(ses, after = 2_000L)
            }
            else -> store.failed(id, message.orEmpty())
        }
    }

    /** Every waiting note, one after another, a moment apart. One round at a time; by itself not twice in a minute. */
    private fun retryAll(ses: Session, after: Long, now: Boolean = false) {
        if (ses.retrying?.isActive == true) return
        val t = System.currentTimeMillis()
        if (!now && t - ses.lastRetryAll < 60_000) return
        ses.lastRetryAll = t
        ses.retrying = ses.scope.launch {
            delay(after)
            for (id in waitingStore.ids.value.keys.toList()) {
                if (ses.pending.containsKey(id)) continue
                runCatching { attempt(ses, id) }
                delay(1_500L)
            }
        }
    }

    /** Try again: every waiting note, now. */
    fun retryNow() { session?.let { retryAll(it, after = 0L, now = true) } }

    /** Leaving the app: the saves that wait their few seconds run now. */
    fun flush() {
        val ses = session ?: return
        val ids = ses.pending.keys.toList()
        if (ids.isEmpty()) return
        ses.scope.launch {
            for (id in ids) {
                ses.pending.remove(id)?.cancel() ?: continue
                runCatching { attempt(ses, id) }
            }
        }
    }

    /**
     * The vault folder was picked (the first time or again): waiting notes go now, and items with highlights
     * but no note are offered.
     */
    fun vaultPicked() {
        val ses = session ?: return
        retryAll(ses, after = 3_000L, now = true)
        _offer.value = ses.latest.values.count { it.clippedAt <= 0L && it.highlights.isNotEmpty() }
    }

    /** "Save N items with highlights but no note": each gets its note, through the waiting list. */
    fun saveUnclipped() {
        val ses = session ?: return
        _offer.value = 0
        ses.latest.values.filter { it.clippedAt <= 0L && it.highlights.isNotEmpty() }.forEach { waitingStore.add(it.id) }
        retryAll(ses, after = 0L, now = true)
    }

    fun dismissOffer() { _offer.value = 0 }

    /** "Note not found. Save again?": a new note for each. */
    fun saveMissingAgain() {
        val ses = session ?: return
        val ids = _missing.value
        _missing.value = emptySet()
        ses.scope.launch {
            for (id in ids) { runCatching { ses.first(id) }; delay(1_500L) }
        }
    }

    fun dismissMissing() { _missing.value = emptySet() }

    /**
     * [after] with "Save by itself" on when [before] had no vault folder and [after] has one: someone who links a
     * vault gets their highlights in Obsidian without looking for a switch. Left as it is once set by hand.
     */
    fun firstLink(before: AppSettings, after: AppSettings): AppSettings =
        if (before.vaultFolders.isEmpty() && after.vaultFolders.isNotEmpty() && !before.autoClipTouched && !after.autoClip) after.copy(autoClip = true) else after

    @Volatile private var toldVault = false

    /**
     * What a save's [message] should say on screen, or null for nothing. A save you see work says so (unless
     * [quiet]: a retry or a catch-up). A failure is never shown each time: it waits in Settings, and only "vault
     * access lost" is said, once per session, since nothing saves until the folder is picked again.
     */
    fun toShow(message: String?, quiet: Boolean): String? = when {
        message == null -> null
        AutoSave.worked(message) -> message.takeIf { !quiet }
        AutoSave.reason(message) == "vault access lost" && !toldVault -> {
            toldVault = true
            "Notes are waiting: pick your vault folder again in Settings."
        }
        else -> null
    }
}
