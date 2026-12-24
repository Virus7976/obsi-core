package app.obsi.core.ai

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Tags for library items without opening them: an article, book, video or lesson gets its tags when it is
 * saved, and the ones saved before get theirs in the background, one every [GAP_MS], while the app is open.
 *
 * It asks [TagIdeas] the same question the item's Edit sheet asks (its title, plus the start of its text as
 * [Host.about]), with your own tags first, so the library ends up with a few shared tags, not one per item.
 *
 * What happens follows Settings › AI service ([AiAuto]):
 * - Auto on: every item with no tags gets a few, newest first. Each item once: one that was tried is not
 *   asked again by itself (Settings has "Tag untagged items now" for that). Undo: in the item's Edit sheet,
 *   and in Settings for the last run.
 * - Auto off, "Suggest tags by themselves" on: an item saved from now on is asked once, and the ideas wait in
 *   its Edit sheet as chips to tap. Nothing is added.
 * - Both off, or no AI: nothing runs, nothing is sent.
 *
 * Private items (marked private, or in a private folder) are never sent: [Item.private]. An item that has
 * tags is never touched.
 */
object AutoTags {
    /** One library item, as the app gives it. */
    class Item(
        val id: String,
        val title: String,
        val tags: List<String>,
        /** When it was saved, in milliseconds. 0 when not known: it counts as saved before this came. */
        val added: Long = 0L,
        /** Private, or in a private folder: never sent to AI. */
        val private: Boolean = false,
        /** Not ready to ask about yet, like a link still waiting for the internet. */
        val waiting: Boolean = false,
    )

    /** What the app gives. Set once by the app, then [start]. */
    interface Host {
        /** Every item in the library. Mark private ones [Item.private]; they are skipped. */
        fun items(): List<Item>
        /** More about one item for AI: its description or the start of its text. Never asked for a private one. */
        fun about(id: String): String = ""
        /** The tags you use, most used first, from items that are not private. */
        fun knownTags(): List<String>
        /** Adds [tags] to the item, in one change. */
        fun addTags(id: String, tags: List<String>)
        /** Takes [tags] off the item, any case. */
        fun removeTags(id: String, tags: List<String>)
        /** What the items are called, for "Tagging your articles: 12 of 52". */
        val nouns: String
    }

    @Volatile var host: Host? = null

    /** Between two questions: a gentle pace, so a big library never floods the AI service. */
    const val GAP_MS = 10_000L
    /** Before the first question after the app opens, so starting stays quick. */
    const val FIRST_WAIT_MS = 15_000L
    /** At most this many questions a day by themselves. "Tag untagged items now" is not held to it. */
    const val PER_DAY = 100
    /** An item that failed this many times is not asked again by itself. */
    const val MAX_FAILS = 2

    // ---------- pure: which items, for the tests ----------

    /** Asked about only if it has no tags, is not private, is ready and has a title. */
    fun askable(i: Item): Boolean = i.tags.isEmpty() && !i.private && !i.waiting && i.title.isNotBlank()

    /** Items to tag with Auto on: untagged, not private, not tried before. Newest first. */
    fun backlog(items: List<Item>, tried: Set<String>): List<Item> =
        items.filter { askable(it) && it.id !in tried }.sortedByDescending { it.added }

    /** Items to ask ideas for with Auto off: saved since [since] (when this came), and not asked yet. */
    fun fresh(items: List<Item>, since: Long, asked: Set<String>): List<Item> =
        items.filter { askable(it) && it.added >= since && since > 0 && it.id !in asked }.sortedByDescending { it.added }

    /** Untagged items that may be sent at all, whether tried or not: what "Tag untagged items now" would do. */
    fun untagged(items: List<Item>): List<Item> = items.filter { askable(it) }

    /** True when another question may go out today. [used] is today's count. Asked by you: no cap. */
    fun underCap(used: Int, byYou: Boolean, cap: Int = PER_DAY): Boolean = byYou || used < cap

    /** The day number of [now], so the daily count starts again each day. */
    fun day(now: Long): Long = now / 86_400_000L

    /** The line while a run goes on, as Settings and the library show it. */
    fun progressLine(p: Progress, nouns: String): String = "Tagging your $nouns: ${p.done} of ${p.total}"

    /** The line after a run. */
    fun resultLine(tagged: Int, nouns: String, stopped: String): String {
        val one = nouns.removeSuffix("s")
        val what = if (tagged == 1) "1 $one" else "$tagged $nouns"
        return when {
            stopped.isNotBlank() && tagged == 0 -> "Stopped: $stopped The rest are tried next time you open the app."
            stopped.isNotBlank() -> "Tagged $what. Stopped: $stopped The rest are tried next time you open the app."
            tagged == 0 -> "No new tags fitted."
            else -> "Tagged $what."
        }
    }

    // ---------- state ----------

    data class Progress(val done: Int, val total: Int) {
        /** One or two new saves are tagged quietly; a real back-fill says so. */
        val worthShowing: Boolean get() = total >= 3
    }

    private val _progress = MutableStateFlow<Progress?>(null)
    /** The run going on now, or null. */
    val progress: StateFlow<Progress?> = _progress.asStateFlow()

    /** What the last run did, for Settings. Blank before any run since the app opened. */
    val result = MutableStateFlow("")

    /** The items and tags the last run added, so Settings can take them all back. Kept on the phone, so Undo still works after a restart. */
    val lastRun = MutableStateFlow<Map<String, List<String>>>(emptyMap())

    /** Keeps [run] as the last run, in memory and on the phone. */
    private fun keepLastRun(c: Context, run: Map<String, List<String>>) {
        lastRun.value = run
        prefs(c).edit().putString("lastRun", run.entries.joinToString("\n") { (id, tags) -> id + "\t" + tags.joinToString(",") }).apply()
    }

    /** The last run as kept on the phone. */
    internal fun readLastRun(text: String?): Map<String, List<String>> = text.orEmpty().split('\n').mapNotNull { line ->
        val id = line.substringBefore('\t', "").ifBlank { return@mapNotNull null }
        id to line.substringAfter('\t').split(',').filter { it.isNotBlank() }
    }.filter { it.second.isNotEmpty() }.toMap()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val kick = Channel<Boolean>(Channel.CONFLATED)
    private val front = MutableStateFlow(false)
    @Volatile private var started = false
    @Volatile private var byYou = false

    private fun prefs(c: Context) = c.getSharedPreferences("obsi_auto_tags1", Context.MODE_PRIVATE)
    private fun ids(c: Context, key: String): Set<String> = prefs(c).getStringSet(key, null).orEmpty()
    private fun addId(c: Context, key: String, id: String) = prefs(c).edit().putStringSet(key, ids(c, key) + id).apply()

    /**
     * Watches [changes] (the library) and asks about new and untagged items. Called once by the app, after
     * [host] is set. Nothing runs while the app is in the background, so a widget or the player that starts
     * the process sends nothing.
     */
    @OptIn(FlowPreview::class)
    fun start(context: Context, changes: Flow<*>) {
        if (started) return
        started = true
        val app = context.applicationContext
        val p = prefs(app)
        if (lastRun.value.isEmpty()) lastRun.value = readLastRun(p.getString("lastRun", null))
        if (p.getLong("since", 0L) == 0L) p.edit().putLong("since", System.currentTimeMillis()).apply()
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            val life = androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle
            front.value = life.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
            life.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
                override fun onStart(owner: androidx.lifecycle.LifecycleOwner) { front.value = true; kick.trySend(false) }
                override fun onStop(owner: androidx.lifecycle.LifecycleOwner) { front.value = false }
            })
        }
        // A save, the switches, or AI coming back: look again. Each look asks one item at a time.
        scope.launch { changes.debounce(3_000).collect { kick.trySend(false) } }
        scope.launch { Ai.usable.collect { if (it) kick.trySend(false) } }
        scope.launch {
            Ai.store(app).state.map { AiAuto.tagsBySelf(it) to AiAuto.tagsAdded(it) }.distinctUntilChanged().collect { kick.trySend(false) }
        }
        scope.launch {
            delay(FIRST_WAIT_MS)
            while (true) { kick.receive(); runCatching { sweep(app) }.onFailure { _progress.value = null } }
        }
    }

    /**
     * "Tag untagged items now", from Settings: tags every untagged item, also ones tried before, whether or
     * not Auto is on. Still one every [GAP_MS], and only while the app is open.
     */
    fun tagAllNow(context: Context) {
        val app = context.applicationContext
        val h = host ?: return
        if (!Ai.readyNow || _progress.value != null) return
        val again = untagged(h.items()).map { it.id }.toSet()
        prefs(app).edit().putStringSet("tried", ids(app, "tried") - again).apply()
        again.forEach { prefs(app).edit().remove("f:$it").apply() }
        byYou = true
        result.value = ""
        _progress.value = Progress(0, again.size)
        kick.trySend(true)
    }

    /** Items that have no tags and may be sent: what [tagAllNow] would do. */
    fun untaggedCount(): Int = host?.items()?.let { untagged(it).size } ?: 0

    /** Tags the background added to [id] and you have not taken back. Empty for none. */
    fun addedTo(context: Context, id: String): List<String> =
        prefs(context).getString("a:$id", null)?.split(',')?.filter { it.isNotBlank() }.orEmpty()

    /** True once the item's Edit sheet showed what was added, so it shows there only once. */
    fun shown(context: Context, id: String): Boolean = prefs(context).getBoolean("s:$id", false)
    fun markShown(context: Context, id: String) = prefs(context).edit().putBoolean("s:$id", true).apply()

    /** You took back what the background added to [id]: forget it. */
    fun forget(context: Context, id: String) = prefs(context).edit().remove("a:$id").remove("s:$id").apply()

    /** Takes back the tags the background added to one item ([addedTo]), from What AI did. Never added by themselves again. */
    fun undoItem(context: Context, id: String): Boolean {
        val app = context.applicationContext
        val h = host ?: return false
        val tags = addedTo(app, id)
        if (tags.isEmpty()) return false
        h.removeTags(id, tags)
        h.items().firstOrNull { it.id == id }?.let { TagIdeas.markUndone(app, it.title, tags) }
        forget(app, id)
        AiLedger.undone(app, "tags:$id")
        if (id in lastRun.value) keepLastRun(app, lastRun.value - id)
        return true
    }

    /** Takes back every tag the last run added (Settings › AI service › Undo). Never added by themselves again. */
    fun undoLastRun(context: Context) {
        val app = context.applicationContext
        val h = host ?: return
        val run = lastRun.value
        if (run.isEmpty()) return
        val titles = h.items().associate { it.id to it.title }
        run.forEach { (id, tags) ->
            h.removeTags(id, tags)
            titles[id]?.let { TagIdeas.markUndone(app, it, tags) }
            forget(app, id)
            AiLedger.undone(app, "tags:$id")
        }
        keepLastRun(app, emptyMap())
        result.value = "Took the tags back."
    }

    private suspend fun sweep(app: Context) {
        val h = host ?: return
        val mine = byYou
        var done = 0
        var tagged = 0
        var stopped = ""
        val addedNow = LinkedHashMap<String, List<String>>()
        try {
            while (true) {
                // Only while the app is open: in the background it waits, and goes on when you come back.
                front.first { it }
                val c = Ai.store(app).value
                if (!Ai.usable.value) break
                val adds = mine || AiAuto.tagsAdded(c)
                if (!adds && !AiAuto.tagsBySelf(c)) break
                val p = prefs(app)
                val today = day(System.currentTimeMillis())
                val used = if (p.getLong("day", -1L) == today) p.getInt("used", 0) else 0
                if (!underCap(used, mine)) break
                // Read again before each item: one made private or tagged meanwhile is left alone.
                val items = h.items()
                val todo = if (adds) backlog(items, ids(app, "tried")) else fresh(items, p.getLong("since", 0L), ids(app, "asked") + ids(app, "tried"))
                val next = todo.firstOrNull() ?: break
                // Only adding is shown: ideas kept for the Edit sheet are quiet.
                if (adds) _progress.value = Progress(done, done + todo.size)
                p.edit().putLong("day", today).putInt("used", used + 1).apply()
                val ok = runCatching { one(app, h, next, adds)?.let { addedNow[next.id] = it; if (it.isNotEmpty()) tagged++ } }
                if (ok.isFailure) {
                    // A failure stops the run: no internet, a used-up key. Twice for the same item and it is left out.
                    val fails = p.getInt("f:${next.id}", 0) + 1
                    p.edit().putInt("f:${next.id}", fails).apply()
                    if (fails >= MAX_FAILS) addId(app, if (adds) "tried" else "asked", next.id)
                    stopped = (ok.exceptionOrNull()?.message ?: "AI did not answer.").trim().let { if (it.endsWith('.')) it else "$it." }
                    break
                }
                done++
                delay(GAP_MS)
            }
        } finally {
            val report = _progress.value?.worthShowing == true || mine
            _progress.value = null
            byYou = false
            val added = addedNow.filterValues { it.isNotEmpty() }
            // Settings' Undo is for the run it reports: a quiet one (a new save) leaves it as it was.
            if (report && added.isNotEmpty()) keepLastRun(app, added)
            if (report && (done > 0 || stopped.isNotBlank())) result.value = resultLine(tagged, h.nouns, stopped)
        }
    }

    /**
     * Asks about one item. With [adds], puts the ideas on it and returns what was added; without, only keeps
     * the ideas for its Edit sheet and returns null. Throws when AI does not answer.
     */
    private suspend fun one(app: Context, h: Host, item: Item, adds: Boolean): List<String>? {
        val about = runCatching { h.about(item.id) }.getOrDefault("")
        val known = h.knownTags()
        val meter = AiMeter("tags", Knowledge.keyOf(item.id), item.title)
        val ideas = withContext(meter) { TagIdeas.suggest(app, item.title, known, about = about, itemId = item.id) }
        if (!adds) { addId(app, "asked", item.id); return null }
        addId(app, "tried", item.id)
        // Read again after the wait for AI: tags added by hand meanwhile win, and so does private.
        val now = h.items().firstOrNull { it.id == item.id } ?: return emptyList()
        if (!askable(now)) return emptyList()
        val list = AiAuto.toAdd(ideas, now.tags + TagIdeas.undone(app, item.title), known)
        // The Edit sheet would add the same ideas again: it is done for this title.
        TagIdeas.markAutoDone(app, item.title)
        if (list.isEmpty()) return emptyList()
        h.addTags(item.id, list)
        prefs(app).edit().putString("a:${item.id}", list.joinToString(",")).remove("s:${item.id}").apply()
        AiLedger.made(app, meter, "Added tags: " + list.joinToString(", "), "tags:${item.id}")
        return list
    }
}
