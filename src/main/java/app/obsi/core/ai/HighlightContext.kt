package app.obsi.core.ai

import app.obsi.core.Jobs
import app.obsi.core.R

import android.content.Context
import app.obsi.core.data.Highlight
import app.obsi.core.search.MeaningIndex
import app.obsi.core.data.HighlightColors
import app.obsi.core.data.HighlightLink
import app.obsi.core.data.Highlights
import app.obsi.core.data.SpeakerNames
import app.obsi.core.data.TranscriptDoc
import app.obsi.core.data.TranscriptTurns
import app.obsi.core.obsidian.NoteMerge
import app.obsi.core.share.ReviewShare
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import app.obsi.core.WhenOpened
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/**
 * The book web: once you are done with a book, video or lesson, AI looks at all your highlights in it at once.
 * Each highlight gets its context (what is going on and why it matters in the whole work), links to the other
 * highlights it clearly connects to, and tags when it has none. The item gets a short "How these fit together".
 *
 * Nothing runs while you read: you have the context then. It is for later, when you look back.
 * It runs by itself an hour after you finish, or when you have not opened the item for [IDLE_DAYS] days, or when
 * you ask from the item's menu ([makeNow]). After that, only [IDLE_DAYS] days of rest makes it again. A long book is summed up once, part by part, and the summary is kept.
 */
object HighlightContext {
    /** A book, article, video or lesson, with its highlights. [kind] is said to AI. */
    class Item(
        val id: String, val title: String, val author: String, val kind: String, val highlights: List<Highlight>,
        /** You finished it. */
        val done: Boolean = false,
        /** The last time you opened it, in milliseconds. 0 when not known. */
        val opened: Long = 0L,
    )

    /** What AI made for one highlight. [tags] is empty when the highlight had tags already. */
    class Made(val about: String, val links: List<HighlightLink>, val tags: List<String>, val headline: String = "", val colour: Int = -1)

    /** What the app gives: its items, the text of one, your tags, and where the web goes. */
    interface Host {
        fun items(): List<Item>
        fun doc(itemId: String): TranscriptDoc?
        /** Puts what AI made into the item's highlights, by highlight id, in one change. */
        fun saveWeb(itemId: String, made: Map<String, Made>)
        /** The tags you use, so AI picks from them first. */
        fun knownTags(): List<String> = emptyList()
        /** Sets highlight colours, by highlight id, and clears their colour idea and undo. */
        fun recolour(itemId: String, colours: Map<String, Int>) {}
    }

    /**
     * What AI made, put into a highlight. Its colour, by [mode]: "suggest" keeps an idea to take, "fix" changes
     * the colour and keeps the old one for Undo, "off" leaves it. A colour the same as now changes nothing.
     */
    fun apply(h: Highlight, m: Made, mode: String): Highlight {
        val base = h.copy(about = m.about, headline = m.headline, links = m.links, tags = if (h.tags.isEmpty()) m.tags else h.tags)
        val c = m.colour
        if (c !in HighlightColors.indices || c == h.color || mode == "off") return base.copy(colourIdea = -1)
        return if (mode == "fix") base.copy(color = c, colourWas = h.color, colourIdea = -1) else base.copy(colourIdea = c)
    }

    /** The colour setting, for [apply]. */
    fun colourMode(context: Context): String = Ai.store(context).value.colourFix

    @Volatile var host: Host? = null

    /** The "How these fit together" of each item, and what it was made from. */
    @Serializable
    data class Web(val overview: String = "", val sig: Int = 0, val madeAt: Long = 0L)

    /** Every item's web, by item id. Kept on the phone; the vault note has it too. */
    val webs = MutableStateFlow<Map<String, Web>>(emptyMap())
    /** Items being linked right now, so a menu can say so. */
    val working = MutableStateFlow<Set<String>>(emptySet())

    internal const val PART = 16_000
    /** A text this long or shorter is sent whole. Longer ones are summed up and sent in windows. */
    internal const val WHOLE = 3 * PART
    /** Highlights per question. */
    internal const val GROUP = 10
    const val IDLE_DAYS = 14
    /** After you finish an item, this long with it closed before its first context, so the last highlights are in. */
    internal const val FINISHED_WAIT = 3_600_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    /** One sweep at a time: the hourly look and a change can come together. */
    private val sweeping = Mutex()
    private var started = false
    private var appContext: Context? = null
    private fun prefs(c: Context) = c.getSharedPreferences("obsi_highlight_web1", Context.MODE_PRIVATE)
    private fun webFile(c: Context) = File(c.filesDir, "highlight-web.json")
    private val websSerializer = MapSerializer(String.serializer(), Web.serializer())

    /** Watches [changes] and links an item once it is done or left alone. Called once by the app. */
    @OptIn(FlowPreview::class)
    fun start(context: Context, changes: Flow<*>) {
        if (started) return
        started = true
        val app = context.applicationContext
        MeaningIndex.start(context.applicationContext)
        appContext = app
        scope.launch {
            // Read off the main thread: with many highlights this is a big file. One made meanwhile stays.
            val read = runCatching { Json.decodeFromString(websSerializer, webFile(app).readText()) }.getOrDefault(emptyMap())
            webs.update { read + it }
            val p = prefs(app)
            if (p.getLong("since", 0L) == 0L) p.edit().putLong("since", System.currentTimeMillis()).apply()
            // Only a change to the highlights counts. The playing place, saved every 45 seconds, changes the
            // library too, and each one used to start a look through every highlight.
            changes.map { changeSig() }.distinctUntilChanged().drop(1).debounce(10_000).collect { sweeping.withLock { runCatching { sweep(app) } } }
        }
        // Items come due with time too (finished an hour ago, or left for two weeks). That is looked at when the
        // app is opened, every few hours at most, not by a loop that woke the phone each hour in the background.
        WhenOpened.every(app, "highlight-context", SWEEP_GAP) { sweeping.withLock { runCatching { sweep(app) } } }
    }

    /** The least time between two looks that come from time passing, not from a change. */
    private const val SWEEP_GAP = 6 * 3_600_000L

    /** What a look depends on: each item's highlights, notes and done. The same while only the place moves. */
    private fun changeSig(): Int = host?.items()?.map { (it.id.hashCode() * 31 + sig(it)) * 2 + if (it.done) 1 else 0 }?.hashCode() ?: 0

    /** True when AI may run: this feature is on, and a service (not the phone's small model) answers. */
    fun allowed(context: Context): Boolean {
        val c = Ai.store(context).state.value
        return AiAuto.context(c) && Ai.usable.value && c.route(AiJob.Big) != null
    }

    /** What the web of [item] is made from: its highlights and your notes on them. A change means it is out of date. */
    internal fun sig(item: Item): Int = item.highlights.filter { it.text.isNotBlank() }.sortedBy { it.id }.map { it.id + "\u0000" + it.note.trim() }.hashCode()

    /** The item has highlights and no web, or a web made from other highlights or notes. */
    fun needs(item: Item): Boolean = item.highlights.any { it.text.isNotBlank() } && webs.value[item.id]?.sig != sig(item)

    /**
     * You are done with it. Not opened for [IDLE_DAYS] days, or finished and left for an hour the first time.
     * A finished item that has context already waits [IDLE_DAYS] days like any other, so reading it again
     * never makes context after each new highlight.
     */
    internal fun due(item: Item, now: Long = System.currentTimeMillis(), made: Boolean = webs.value.containsKey(item.id)): Boolean {
        if (item.opened > 0 && now - item.opened > IDLE_DAYS * 86_400_000L) return true
        return item.done && !made && (item.opened <= 0 || now - item.opened > FINISHED_WAIT)
    }

    /** Links the items that are due, a few at a time. Only items with highlights made since this feature came. */
    private suspend fun sweep(context: Context) {
        val h = host ?: return
        if (!allowed(context)) return
        val p = prefs(context)
        val since = p.getLong("since", Long.MAX_VALUE)
        val now = System.currentTimeMillis()
        val todo = h.items().filter { item ->
            needs(item) && due(item, now) &&
                (webs.value.containsKey(item.id) || item.highlights.any { it.createdAt >= since }) &&
                // A failed try waits a day before the next one.
                p.getString("tried:${item.id}", "") != "${sig(item)}:${now / 86_400_000L}"
        }.take(3)
        for (item in todo) {
            p.edit().putString("tried:${item.id}", "${sig(item)}:${now / 86_400_000L}").apply()
            runOne(context, item, byYou = false)
        }
    }

    /** Links one item now, from its menu, whether or not it is done. */
    fun makeNow(context: Context, itemId: String) {
        val app = context.applicationContext
        val item = host?.items()?.firstOrNull { it.id == itemId } ?: return
        if (item.id in working.value) return
        // Shows at once, before the wait for another item's turn.
        val job = Jobs.start(app, tag(item), title(item), if (lock.isLocked) "Waiting for the item before it…" else "Starting…", icon = R.drawable.obsi_ic_model, open = item.id)
        if (!allowed(app)) { job.failed("AI is not set up for big jobs. See Settings, AI service."); return }
        scope.launch { runOne(app, item, byYou = true, job = job) }
    }

    private fun tag(item: Item) = "web:${item.id}"
    private fun title(item: Item) = "Context for ${item.title.ifBlank { "this ${what(item.kind)}" }.take(60)}"

    /** Links one item as its own job: a notification and a card that show each step, then what it made. */
    private suspend fun runOne(context: Context, item: Item, byYou: Boolean, job: Jobs.Tracker? = null): Boolean {
        val j = job ?: Jobs.start(context, tag(item), title(item), byYou = byYou, icon = R.drawable.obsi_ic_model, open = item.id)
        val meter = meterOf(item)
        return runCatching { withContext(meter) { link(context, item) { step, done, total -> j.step(step, done, total) } } }
            .onSuccess { j.done(it.said()); AiLedger.made(context, meter, it.said()) }
            .onFailure { j.failed(it.message ?: "It did not work.") }
            .isSuccess
    }

    /** What one run made, to say when it ends. */
    data class Summary(val highlights: Int, val links: Int, val tags: Int, val missed: Int) {
        fun said(): String = buildString {
            append(if (highlights == 1) "1 highlight got context" else "$highlights highlights got context")
            append(if (links == 1) ", 1 link" else ", $links links")
            if (tags > 0) append(if (tags == 1) " and tags on 1" else " and tags on $tags")
            append(".")
            if (missed > 0) append(if (missed == 1) " 1 was not found in the text." else " $missed were not found in the text.")
        }
    }

    // ---------- what a menu says ----------

    enum class Status { Missing, Made, Changed, Working }

    /**
     * Where [itemId]'s context stands, for its menus: not made yet, made and up to date, made but its highlights
     * or notes changed since, or being made now.
     */
    fun status(itemId: String): Status {
        if (itemId in working.value) return Status.Working
        val web = webs.value[itemId] ?: return Status.Missing
        val item = host?.items()?.firstOrNull { it.id == itemId } ?: return Status.Made
        return if (web.sig == sig(item)) Status.Made else Status.Changed
    }

    /** When [itemId]'s context was made, or 0. */
    fun madeAt(itemId: String): Long = webs.value[itemId]?.madeAt ?: 0L

    // ---------- past items, from Settings ----------

    data class Progress(val done: Int, val total: Int, val failed: Int = 0)
    val past = MutableStateFlow<Progress?>(null)
    val pastResult = MutableStateFlow("")

    /** Items with highlights and no up-to-date web. */
    fun missing(): List<Item> = host?.items().orEmpty().filter { needs(it) }

    /** Links every item that needs it, one by one, in the background. Settings shows [past]. */
    fun addPast(context: Context) {
        val app = context.applicationContext
        if (past.value != null || !allowed(app)) return
        val todo = missing()
        if (todo.isEmpty()) return
        past.value = Progress(0, todo.size)
        pastResult.value = ""
        val job = Jobs.start(app, "web:past", "Linking past items", "${todo.size} to do", icon = R.drawable.obsi_ic_model)
        scope.launch {
            var done = 0
            var failed = 0
            for ((n, item) in todo.withIndex()) {
                if (!allowed(app)) break
                val name = item.title.take(40)
                val meter = meterOf(item)
                val ok = runCatching {
                    withContext(meter) { link(app, item) { step, d, t -> job.step("${n + 1} of ${todo.size}: $name · $step", n * 100 + (if (t > 0) d * 100 / t else 0), todo.size * 100) } }
                }.onSuccess { AiLedger.made(app, meter, it.said()) }.isSuccess
                if (ok) done++ else failed++
                past.value = Progress(done, todo.size, failed)
            }
            pastResult.value = if (failed == 0) "Linked ${items(done)}." else "Linked ${items(done)}. ${items(failed).replaceFirstChar { it.uppercase() }} could not be done: the text was not found, or AI did not answer."
            if (done == 0 && failed > 0) job.failed(pastResult.value) else job.done(pastResult.value)
            past.value = null
        }
    }

    private fun items(n: Int) = if (n == 1) "1 item" else "$n items"

    /** The ledger's job for one item's context. */
    private fun meterOf(item: Item) = AiMeter("context", Knowledge.keyOf(item.id), item.title)

    // ---------- making the web ----------

    /**
     * Makes and saves the web of [item], and says each step to [report]: what it is doing, and how far it is.
     * Throws with a plain reason when nothing was made.
     */
    private suspend fun link(context: Context, item: Item, report: (String, Int, Int) -> Unit = { _, _, _ -> }): Summary = lock.withLock {
        val h = host ?: error("The app is still starting. Try again.")
        if (!allowed(context)) error("AI is not set up for big jobs. See Settings, AI service.")
        working.value = working.value + item.id
        try {
            // What people write about the work (its Wikipedia page). When there is one, it stands in for the
            // whole text: only the words around each highlight are sent, which costs far less.
            val lore = if (item.kind in WebLore.KINDS) {
                report("Reading what others write about it", 0, 0)
                WebLore.about(context, item.title, item.author, item.kind)
            } else ""
            report("Reading the ${what(item.kind)}", 0, 0)
            val doc = h.doc(item.id)
            if (doc == null && lore.isBlank()) error("The text of this ${what(item.kind)} is not on the phone. Open it once, then try again.")
            val text = doc?.text.orEmpty()
            // What AI reads of the whole text: each turn starting with who speaks it. Places stay in [text].
            val said = doc?.let { TranscriptTurns.labelled(it, SpeakerNames.get(context).of(item.id)) }?.ifBlank { null } ?: text
            val all = item.highlights.filter { it.text.isNotBlank() }
            // A film with no subtitles: its quotes in time order, read with the page alone.
            val placed = if (doc == null) all.sortedBy { it.startSec }.map { it to IntRange.EMPTY } else all
                .mapNotNull { x -> Highlights.charRange(doc, x)?.let { x to it } }
                .sortedBy { it.second.first }
            if (placed.isEmpty()) error("The highlights were not found in the text.")
            val label = placed.mapIndexed { i, (x, _) -> x.id to "H${i + 1}" }.toMap()
            val byLabel = label.entries.associate { (k, v) -> v to k }
            val lean = lore.isNotBlank()
            // Who plays whom: subtitles never name the speaker, so without this AI guesses who says a line.
            val cast = if (item.kind == "film" || item.kind == "show") runCatching { app.obsi.core.movie.MovieNotes.contextCast(context, item.id) }.getOrDefault("") else ""
            val screen = item.kind == "film" || item.kind == "show"
            val whole = !lean && said.length <= WHOLE
            val parts = if (whole || lean) 0 else (text.length + PART - 1) / PART
            // A highlight a deep analysis already explained keeps that take: AI is not asked about it again.
            val record = runCatching { Knowledge.read(context, Knowledge.keyOf(item.id)) }.getOrNull()
            val copied = HashMap<String, Made>()
            placed.forEach { (x, _) ->
                val t = record?.hl?.get(blockId(x))
                if (t != null && t.context.isBlank() && t.take.length >= 80) copied[x.id] = Made(t.take, emptyList(), emptyList())
            }
            val groups = placed.filter { it.first.id !in copied }.chunked(GROUP)
            // Steps: each part summed up, each group of highlights, then the overview.
            val steps = parts + groups.size + 1
            val story = if (whole || lean) "" else storySoFar(context, item, text, parts) { i -> report("Summing up part ${i + 1} of $parts", i, steps) }
            val colours = colourMode(context) != "off"
            val list = listing(placed.map { it.first }, label, text.length, placed.map { it.second.first }, colours)
            val known = h.knownTags().distinct().take(150)
            val got = HashMap<String, Made>(copied)
            var lastError: Throwable? = null
            for ((g, group) in groups.withIndex()) {
                val from = g * GROUP + 1
                report(
                    if (placed.size == 1) "Reading the highlight" else if (placed.size <= GROUP) "Linking ${placed.size} highlights" else "Linking highlights $from to ${from + group.size - 1} of ${placed.size}",
                    parts + g, steps,
                )
                val windows = if (whole || doc == null) emptyList() else group.map { (x, r) -> label.getValue(x.id) to window(text, r, if (screen) 1_500 else 600) }
                val reply = runCatching {
                    Ai.ask(
                        context, webSystem(item.kind, colours, lean), webAsk(item, if (whole) said else "", story, list, group.map { label.getValue(it.first.id) }, windows, known, lore, cast),
                        jsonOut = true, maxTokens = 750 * group.size + 400, big = true,
                    )
                }.onFailure { lastError = it }.getOrNull() ?: continue
                parse(reply, byLabel).forEach { (id, m) ->
                    val had = item.highlights.firstOrNull { it.id == id }
                    got[id] = Made(m.about, m.links.filter { it.id != id }, if (had?.tags.isNullOrEmpty()) m.tags else emptyList(), m.headline, m.colour)
                }
            }
            if (got.isEmpty()) error(lastError?.message?.let { "AI did not answer: $it" } ?: "AI gave no usable answer. Try again, or pick a stronger model for big jobs.")
            val linked = symmetric(got)
            report("Writing how they fit together", steps - 1, steps)
            // The overview reads what was just written, so it costs little.
            val overview = runCatching {
                tidyLines(Ai.ask(context, overviewSystem(item.kind, lean), overviewAsk(item, story, placed.map { it.first }, label, linked, lore), maxTokens = 1_200, big = true))
            }.getOrDefault("")
            h.saveWeb(item.id, linked)
            // The takes and links join the item's knowledge file, so Ask and Clips know them too.
            runCatching { Knowledge.fromContext(context, item, linked) }
            val tokens = byLabel.entries.fold(overview) { acc, (lab, id) -> acc.replace(Regex("""\b$lab\b"""), "{{$id}}") }
            webs.value = webs.value + (item.id to Web(tokens, sig(item), System.currentTimeMillis()))
            runCatching { webFile(context).writeText(Json.encodeToString(websSerializer, webs.value)) }
            ReviewShare.refresh(context)
            report("Saving to your notes", steps, steps)
            Summary(linked.size, linked.values.sumOf { it.links.size } / 2, linked.values.count { it.tags.isNotEmpty() }, all.size - placed.size)
        } finally {
            working.value = working.value - item.id
        }
    }

    /** A link one way is a link both ways, with the same reason. At most 3 per highlight. */
    internal fun symmetric(made: Map<String, Made>): Map<String, Made> {
        val links = made.mapValues { it.value.links.toMutableList() }.toMutableMap()
        for ((from, m) in made) for (l in m.links) {
            val back = links.getOrPut(l.id) { mutableListOf() }
            if (back.none { it.id == from }) back += HighlightLink(from, l.why)
        }
        return made.mapValues { (id, m) -> Made(m.about, links[id].orEmpty().distinctBy { it.id }.take(3), m.tags, m.headline, m.colour) }
    }

    /** "Red", "Peril" or "red (Peril)" is 1. Anything else, like "None", is -1. */
    internal fun colourOf(word: String): Int {
        val w = word.trim().split(Regex("""[^\p{L}]+""")).firstOrNull { it.isNotBlank() } ?: return -1
        return HighlightColors.indexOfFirst { it.name.equals(w, true) }.takeIf { it >= 0 }
            ?: ColourCoach.jobs.indexOfFirst { it.word.equals(w, true) }
    }

    /** AI's JSON answer, by highlight id. Links to highlights that are not in the list are dropped. */
    internal fun parse(reply: String, byLabel: Map<String, String>): Map<String, Made> {
        val root = runCatching { Ai.json.parseToJsonElement(reply).jsonObject }.getOrNull() ?: return emptyMap()
        val arr = runCatching { root["highlights"]!!.jsonArray }.getOrNull() ?: return emptyMap()
        val out = HashMap<String, Made>()
        for (e in arr) {
            val o = e as? JsonObject ?: continue
            val id = byLabel[o.str("h")] ?: continue
            val points = runCatching { o["points"]!!.jsonArray }.getOrDefault(emptyList())
                .mapNotNull { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }
                .map { unlabel(tidy(it)).removePrefix("-").removePrefix("•").trim() }.filter { it.isNotBlank() }.take(6)
            val about = unlabel(tidy(o.str("context"))).let { c -> if (c.isBlank() || points.isEmpty()) c else c + points.joinToString("") { "\n- $it" } }
            val links = runCatching { o["links"]!!.jsonArray }.getOrDefault(emptyList()).mapNotNull { l ->
                val lo = l as? JsonObject ?: return@mapNotNull null
                val to = byLabel[lo.str("to")] ?: return@mapNotNull null
                val why = unlabel(tidy(lo.str("why")))
                if (to == id || why.isBlank()) null else HighlightLink(to, why.take(240))
            }.distinctBy { it.id }.take(3)
            val tags = runCatching { o["tags"]!!.jsonArray }.getOrDefault(emptyList()).mapNotNull { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }
                .map { it.trim().removePrefix("#").lowercase().replace(Regex("""[^\p{L}\p{N}/_-]+"""), "-").trim('-') }.filter { it.isNotEmpty() }.distinct().take(3)
            if (about.isNotBlank()) out[id] = Made(about, links, tags, headline(o.str("title")), colourOf(o.str("colour")))
        }
        return out
    }

    /** The few words that head a highlight's context: one line, no full stop, short. */
    internal fun headline(raw: String): String {
        val one = unlabel(tidy(raw)).replace(Regex("""\s+"""), " ").trim().trim('"', '\u201C', '\u201D').trimEnd('.', ' ')
        val words = one.split(' ').filter { it.isNotEmpty() }
        return if (words.size > 10) words.take(10).joinToString(" ") + "…" else one
    }

    /** Takes out the H1, H2 labels the AI saw, which mean nothing in a note: "(H2)" goes, a bare H2 becomes "another highlight". */
    internal fun unlabel(text: String): String = text
        .replace(Regex("""\s*\((?:H\d+(?:\s*(?:,|and|&)\s*)?)+\)"""), "")
        .replace(Regex("""\b(?:highlight\s+)?H\d+\b"""), "another highlight")
        .replace(Regex("""\s{2,}"""), " ").trim()

    private fun JsonObject.str(k: String) = runCatching { this[k]!!.jsonPrimitive.contentOrNull.orEmpty() }.getOrDefault("")

    /**
     * Where an item's summaries are kept: a SHA-1 of its id, so two ids never share a file (hashCode() could). A file
     * kept under the old hashCode name is moved to the new name the first time.
     */
    internal fun storyFile(context: Context, itemId: String): File = keyedFile(File(context.filesDir, "highlight-context"), itemId, ".json")

    /** [name]'s file in [dir] under its SHA-1, moved there from its old hashCode() name when that is all there is. */
    internal fun keyedFile(dir: File, name: String, ext: String, prefix: String = ""): File {
        dir.mkdirs()
        val f = File(dir, prefix + Knowledge.sha1(name).take(24) + ext)
        if (!f.exists()) {
            val old = File(dir, prefix + name.hashCode().toString(16) + ext)
            if (old.isFile && !old.renameTo(f)) runCatching { old.copyTo(f); old.delete() }
        }
        return f
    }

    /** A summary of the first [parts] parts of the text, each made once and kept on the phone. */
    private suspend fun storySoFar(context: Context, item: Item, text: String, parts: Int, onPart: (Int) -> Unit = {}): String {
        val file = storyFile(context, item.id)
        val kept = runCatching { Json.decodeFromString(MapSerializer(String.serializer(), String.serializer()), file.readText()) }.getOrDefault(emptyMap()).toMutableMap()
        var prev = ""
        for (i in 0 until parts) {
            val part = text.substring(i * PART, minOf(text.length, (i + 1) * PART))
            val k = "$i:${part.hashCode()}"
            val have = kept[k]
            if (have != null) { prev = have; continue }
            onPart(i)
            val next = tidy(Ai.ask(context, summarySystem(item.kind), summaryAsk(item, prev, part, i), maxTokens = 700))
            if (next.isBlank()) break
            prev = next
            kept[k] = next
            runCatching { file.writeText(Json.encodeToString(MapSerializer(String.serializer(), String.serializer()), kept)) }
        }
        return prev
    }

    // ---------- what AI is sent ----------

    private fun what(kind: String) = when (kind) {
        "video" -> "video"
        "article" -> "article"
        "lesson" -> "lesson"
        // A movie's quotes: its text is the subtitles.
        "film" -> "film"
        "show" -> "TV episode"
        else -> "book"
    }

    internal fun summarySystem(kind: String) =
        "You keep a running summary of a ${what(kind)} for a reader. You get the summary so far and the next part of the text. " +
            "Write the new summary so far: who the main people are and how they relate, where things happen, the main events or ideas in order, " +
            "and where things stand at the end of this part. Keep what a reader needs to understand a quote from it later. " +
            "Only what the text says. Plain English. At most 350 words. The summary only: no heading, no preamble."

    internal fun summaryAsk(item: Item, prev: String, part: String, i: Int) =
        "Title: ${item.title}" + (if (item.author.isNotBlank()) "\nBy: ${item.author}" else "") +
            "\n\nThe summary so far:\n" + prev.ifBlank { "(This is the start.)" } +
            "\n\nPart ${i + 1} of the text:\n" + part

    /** Every highlight, numbered, with where it is and the reader's note, so links can reach any of them. */
    internal fun listing(hs: List<Highlight>, label: Map<String, String>, length: Int, at: List<Int>, colours: Boolean = false): String =
        hs.mapIndexed { i, x ->
            val pct = if (length > 0) (100L * at[i] / length).toInt() else 0
            // Words, not a bare "% in" that the AI copies into the note, where it means nothing to a reader.
            // A video or film line has its time (a book's is 0): the time, else a word for where it is.
            val where = if (x.startSec > 0) app.obsi.core.movie.movieTime(x.startSec)
                else if (length > 0) (if (pct < 20) "near the start" else if (pct > 80) "near the end" else "about $pct% in")
                else if (x.startSec >= 0) app.obsi.core.movie.movieTime(x.startSec) else "place not known"
            label.getValue(x.id) + " ($where" + (if (colours) ", " + (HighlightColors.getOrNull(x.color)?.name ?: "Yellow") else "") + "): \"" +
                x.text.trim().replace(Regex("""\s+"""), " ").take(300) + "\"" +
                (if (x.note.isNotBlank()) "\n   Reader's note: " + x.note.trim().replace(Regex("""\s+"""), " ").take(300) else "")
        }.joinToString("\n")

    /** The text around a highlight: what led to it and a little after. */
    internal fun window(text: String, r: IntRange, after: Int = 600): String {
        val a = maxOf(0, r.first - 3000)
        val b = minOf(text.length, r.last + 1 + after)
        return text.substring(a, b)
    }

    /** The colour jobs, for the colour check while context is made. Short: it is sent with every group. */
    private val COLOUR_RULES =
        "- colour: the highlight colour that fits the job these words do. The reader's colour is in the list; give it back when it fits. " +
            "Yellow = the core idea taught. Red = a warning, limit, exception or mistake. Green = an example, study, story or numbers. " +
            "Blue = a term and its meaning, or a difference between two ideas. Purple = cause and effect, a comparison or a link to another idea. " +
            "Orange = the reader's own question or doubt (keep Orange when they wrote a note). Check the others before Yellow. " +
            "Change it only when another colour clearly fits better.\n"

    /** What a highlight's context is about, by kind of work: no one template fits a film line, a claim and a lyric. */
    internal fun focus(kind: String): String = when (kind) {
        "film", "show" -> "the scene: who says the line and to whom (take names from the cast list; subtitles never name the speaker), " +
            "what just happened, and what the line means in that moment"
        "video", "lesson" -> "the point being made: what claim or idea the words carry, what leads up to it, and what backs it up"
        "article" -> "where it sits in the argument: the claim it makes or supports, and against what"
        else -> "where it sits: who speaks or whose idea it is, what is happening or being argued, and what the passage means there"
    }

    internal fun webSystem(kind: String, colours: Boolean = false, lore: Boolean = false) =
        "A reader highlighted passages in a ${what(kind)}. Much later they will look at a highlight without the ${what(kind)} in front of them, " +
            "and need the critical information to understand that exact passage, nothing more. For each highlight you are asked about, give:\n" +
            "- title: 3 to 7 words that say what happens or what the idea is, like a heading a person scans: \"Winston breaks up with Julia\". " +
            "Name the people or the idea. No full stop.\n" +
            "- context: ${focus(kind)}. Lead with the single most important fact. As short as the passage needs: one sentence when that is enough, " +
            "at most two sentences, about 45 words. First: who says it and to whom, and the one thing that happened just before. Then, only when the passage " +
            "does not already show it: what makes this line worth keeping (an irony, a payoff, what a term means). Name a person in full once, then use " +
            "he, she or they. Do not repeat the passage. If the reader wrote a note, answer or test it with what the work shows (agree, disagree, or add " +
            "the fact they would want); never describe the note or the reader. Never end with why it \"matters\", \"shows\" or \"highlights\" something. " +
            "No percentages: give the time, or say near the start, middle or end. Never write the H1, H2 labels in a title, context or point; " +
            "name another highlight by what it says.\n" +
            "- points: 0 to 2 short lines, each with critical information about THIS passage that the context does not already give: what a name, " +
            "term or reference in it means, what it answers or sets up elsewhere in the work, or a fact others write about this exact line. " +
            "An empty list is right when there is nothing more. Never add a point to fill space, never a general theme of the whole work, and never " +
            "a review score, award, box office, cast trivia or how the work was received.\n" +
            "- links: other highlights from the list that this one clearly connects to. Link only when the text shows the connection: " +
            "one answers, repeats, contradicts, develops, causes or results from the other, or both name the same event, person or idea in a specific way. " +
            "A shared general theme is not enough. If you are not sure, do not link. Most highlights have no link or one; never more than 3. " +
            "\"why\" is one short sentence that names the connection.\n" +
            "- tags: 0 to 3 short tags for the topic of the highlight, the way a person files ideas (habits, leadership), not words from the passage. " +
            "Use the reader's own tags when one fits; make a new one only when none does.\n" +
            (if (colours) COLOUR_RULES else "") +
            "Never guess. Every sentence must come from the text, the text around the highlight, the cast list" +
            (if (lore) ", what others write about it, or what is widely known about this exact line" else "") + ". " +
            "When you cannot tell who speaks or what is going on, say so in a few words (\"The subtitles around it do not show who says it.\") " +
            "and give no more. Never make up a critic, a quote, a making-of fact or a later scene" +
            (if (lore) "; when what others write speaks to this line, say so plainly (\"Critics read this as…\")" else "") + ". " +
            "Plain English. Answer with JSON only, like this: " +
            "{\"highlights\":[{\"h\":\"H1\",\"title\":\"...\",\"context\":\"...\",\"points\":[],\"links\":[{\"to\":\"H4\",\"why\":\"...\"}],\"tags\":[\"...\"]" +
            (if (colours) ",\"colour\":\"Red\"" else "") + "}]}"

    internal fun webAsk(item: Item, full: String, story: String, list: String, want: List<String>, windows: List<Pair<String, String>>, known: List<String>, lore: String = "", cast: String = ""): String =
        "Title: ${item.title}" + (if (item.author.isNotBlank()) "\nBy: ${item.author}" else "") +
            (if (cast.isNotBlank()) "\n\nCast (actor as character):\n$cast" else "") +
            (if (full.isNotBlank()) "\n\nThe whole text:\n$full" else if (story.isNotBlank()) "\n\nA summary of the whole ${what(item.kind)}:\n$story" else "") +
            (if (lore.isNotBlank()) "\n\nWhat others write about it (Wikipedia):\n$lore" else "") +
            "\n\nAll the reader's highlights, in order:\n$list" +
            windows.joinToString("") { (lab, w) -> "\n\nThe text around $lab:\n$w" } +
            (if (known.isNotEmpty()) "\n\nThe reader's tags: " + known.joinToString(", ") else "") +
            "\n\nWrite the title, context, points, links and tags for: " + want.joinToString(", ")

    internal fun overviewSystem(kind: String, lore: Boolean = false) =
        "A reader finished a ${what(kind)}. You get their highlights, each with its context and its links" +
            (if (lore) ", and what others write about the ${what(kind)}" else "") + ". " +
            "Write \"How these fit together\" in two parts. First, 2 to 5 plain sentences on the main ideas their highlights trace through the ${what(kind)}, " +
            "and how they connect. Name a highlight as H1, H2 and so on where it helps. " +
            "Then up to 5 lines, each starting with \"- \", only for something the first part did not say and the highlights show: the big ideas of the ${what(kind)} and " +
            (if (lore) "how people read it (critics, its makers, the debate around it), " else "what the reader could take from it, ") +
            "each one short sentence. No lines is fine. " +
            "Never guess, and never make up a critic, a quote or a fact. No heading, no preamble."

    internal fun overviewAsk(item: Item, story: String, hs: List<Highlight>, label: Map<String, String>, made: Map<String, Made>, lore: String = ""): String =
        "Title: ${item.title}" + (if (item.author.isNotBlank()) "\nBy: ${item.author}" else "") +
            (if (story.isNotBlank()) "\n\nA summary of the whole ${what(item.kind)}:\n$story" else "") +
            (if (lore.isNotBlank()) "\n\nWhat others write about it (Wikipedia):\n" + lore.take(8_000) else "") +
            "\n\nThe highlights:\n" + hs.joinToString("\n\n") { x ->
                val m = made[x.id]
                label.getValue(x.id) + ": \"" + x.text.trim().take(300) + "\"" +
                    (if (m != null) "\n   Context: " + m.about.take(600) else "") +
                    (if (m != null && m.links.isNotEmpty()) "\n   Links: " + m.links.joinToString("; ") { (label[it.id] ?: "?") + " (" + it.why + ")" } else "")
            }

    // ---------- in the note ----------

    /** The block id a highlight's context carries in the note, so other highlights can link to it. */
    fun blockId(h: Highlight): String = "hl-" + h.id.lowercase().filter { it.isLetterOrDigit() }.take(16)

    private fun short(h: Highlight?): String {
        val words = h?.text?.trim()?.split(Regex("""\s+""")).orEmpty()
        return if (words.isEmpty()) "a highlight" else words.take(6).joinToString(" ") + if (words.size > 6) "…" else ""
    }

    private fun linkLine(h: Highlight, all: List<Highlight>): String =
        h.links.joinToString("; ") { l ->
            val to = all.firstOrNull { it.id == l.id }
            (if (to != null) "[[#^${blockId(to)}|${short(to).replace("|", "/").replace("]", "")}]]" else short(null)) + ": " + l.why
        }

    /**
     * A highlight's context and links as they go into the note, after the quote and the person's own note.
     * Box style is a `[!context]` callout: its own type, so Clips and Obsidian search can tell it from the
     * person's words. Empty when it has none.
     */
    fun markdown(h: Highlight, all: List<Highlight>, style: String = "box"): String {
        // Who first said it (see app.obsi.core.source.SourceFinder): a fact, so it is written even with context off.
        val src = app.obsi.core.source.SourceNotes.inContext(h).let { s ->
            // A film's or show's line: the lines around it follow, so the note holds the moment.
            val around = app.obsi.core.source.SourceNotes.aroundLines(h)
            if (s.isEmpty() || around.isEmpty()) s else "$s · Around it: $around"
        }
        // The full video a clip was cut from (see app.obsi.core.source.SourceMapper), and the clip it was heard in.
        val full = app.obsi.core.source.SourceNotes.fullVideo(h)
        val via = app.obsi.core.source.SourceNotes.via(h)
        val fullLabel = if (src.isEmpty()) "Source" else "Full video"
        val fullItems = if (full.isEmpty()) emptyList() else listOfNotNull("$fullLabel: $full", via.takeIf { it.isNotEmpty() }?.let { "Via: $it" })
        val fullBox = fullItems.joinToString("") { "\n> - $it" }
        val fullLine = fullItems.joinToString(" · ")
        if (h.about.isBlank() || style == "off") {
            if (src.isEmpty() && full.isEmpty()) return ""
            if (full.isEmpty()) return if (style == "box") "> [!context] Source\n> $src\n\n^${blockId(h)}" else "$SOURCE_LINE$src ^${blockId(h)}"
            return if (style == "box") "> [!context] Source" + (if (src.isNotEmpty()) "\n> $src" else "") + fullBox + "\n\n^${blockId(h)}"
            // One line that starts like a source line, so a note with context off keeps it (see NoteMerge).
            else if (src.isEmpty()) "**Context:** $fullLine ^${blockId(h)}" else "$SOURCE_LINE$src · $fullLine ^${blockId(h)}"
        }
        val (one, points) = splitPoints(h.about)
        val links = linkLine(h, all)
        val head = h.headline.replace(Regex("""\s+"""), " ").trim()
        return if (style == "text") {
            // One line, so a later update finds and replaces it whole: the points join it.
            "**Context:** " + (if (head.isNotEmpty()) "**$head.** " else "") + one + points.joinToString("") { " · $it" } + (if (src.isNotEmpty()) " Source: $src" else "") +
                (if (fullLine.isNotEmpty()) " $fullLine" else "") + " ^${blockId(h)}" +
                (if (links.isNotBlank()) "\n\n**Linked:** $links" else "")
        } else {
            "> [!context] ${head.ifEmpty { "Context" }}\n> $one" +
                (if (points.isNotEmpty()) "\n>\n" + points.joinToString("\n") { "> - $it" } else "") +
                (if (src.isNotEmpty()) "\n>\n> Source: $src" else "") +
                (if (fullBox.isNotEmpty()) "\n>$fullBox" else "") +
                (if (links.isNotBlank()) "\n>\n> **Linked:** $links" else "") + "\n\n^${blockId(h)}"
        }
    }

    /** Context words and their bullet points ("- " lines), each on one line. */
    internal fun splitPoints(about: String): Pair<String, List<String>> {
        val lines = about.trim().split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        val points = lines.filter { it.startsWith("- ") || it.startsWith("• ") }.map { it.drop(2).trim() }.filter { it.isNotEmpty() }
        val words = lines.filterNot { it.startsWith("- ") || it.startsWith("• ") }.joinToString(" ")
        return words to points
    }

    /** How a highlight's source starts when it has no context: a context line, so Clips reads it as context, not as your note. */
    const val SOURCE_LINE = "**Context:** Source: "

    /** "How these fit together" for the top of the note. Empty when there is none. */
    fun overviewMarkdown(itemId: String, all: List<Highlight>, style: String = "box"): String {
        if (style == "off") return ""
        val o = webs.value[itemId]?.overview.orEmpty().trim()
        if (o.isBlank()) return ""
        val linked = Regex("""\{\{([^}]+)\}\}""").replace(o) { m ->
            val to = all.firstOrNull { it.id == m.groupValues[1] }
            if (to == null) "a highlight" else "[[#^${blockId(to)}|${short(to).replace("|", "/").replace("]", "")}]]"
        }
        val (words, points) = splitPoints(linked)
        return "> [!abstract] How these fit together\n> $words" + (if (points.isNotEmpty()) "\n>\n" + points.joinToString("\n") { "> - $it" } else "")
    }

    /** The overview as plain words, for the app's own screens. */
    fun overviewText(itemId: String, all: List<Highlight>): String =
        Regex("""\{\{([^}]+)\}\}""").replace(webs.value[itemId]?.overview.orEmpty()) { m -> "“" + short(all.firstOrNull { it.id == m.groupValues[1] }) + "”" }

    /** A line that starts a context callout: today's `[!context]`, or the `[!info] Context` of older versions. */
    fun isContextStart(l: String): Boolean = calloutStart(l)

    private fun calloutStart(l: String): Boolean {
        val t = l.trim()
        return t.startsWith("> [!context]") || t.startsWith("> [!info] Context")
    }

    /** A line that is part of a context block, in any style or version. */
    private val ownLine = Regex("""^\s*(\*\*Context:\*\*|\*\*Linked:\*\*|\^hl-[a-z0-9]+\s*$)""")

    /** A line that holds a highlight's block id. */
    private val idInLine = Regex("""\^hl-[a-z0-9]+""")

    /** A line where a new part of the note starts: a heading, a rule or a code fence. */
    private val partStart = Regex("""^(#{1,6}\s|---\s*$|\s*```)""")

    /**
     * [body] with each highlight's context and links after its quote and the person's note, put in, brought up
     * to date, or moved there from where older versions put it (right under the quote). The "How these fit
     * together" goes before the first quote. Also how many places changed.
     */
    fun mergeInto(body: String, itemId: String, all: List<Highlight>, style: String = "box"): Pair<String, Int> {
        // Context off: only the source lines are kept up to date. Any context written before stays as it is.
        val off = style == "off"
        if (off && all.none { it.source != null } && !body.contains(SOURCE_LINE)) return body to 0
        val lines = body.split("\n").toMutableList()
        var changed = 0
        // A quote is found by its block id first, then by a line that is exactly its words. Never by a part of
        // its words: a short highlight inside a longer quote must not take that quote's context.
        fun quoteAt(h: Highlight): Int {
            val id = "^" + blockId(h)
            val e = lines.indexOfFirst { it.trim() == id || (it.trimStart().startsWith("**Context:**") && it.trimEnd().endsWith(" $id")) }
            if (e >= 0) {
                var k = e - 1
                var near = -1
                while (k >= 0 && !partStart.containsMatchIn(lines[k]) && !(idInLine.containsMatchIn(lines[k]) && !lines[k].contains("[[#^"))) {
                    if (near < 0 && NoteMerge.isQuoteOf(lines[k], h.text)) near = k
                    k--
                }
                if (near >= 0) {
                    // The first line of that quote.
                    while (near > 0 && lines[near].trimStart().startsWith(">") && lines[near - 1].trimStart().startsWith(">") && !calloutStart(lines[near - 1])) near--
                    return near
                }
            }
            return lines.indexOfFirst { NoteMerge.isQuoteOf(it, h.text) }
        }
        val shown = all.filter { it.text.isNotBlank() }
        var firstQuote = Int.MAX_VALUE
        // Last quote first, so the places of the ones above do not move.
        val placed = shown.map { it to quoteAt(it) }.filter { it.second >= 0 }.distinctBy { it.second }.sortedByDescending { it.second }
        for ((h, i) in placed) {
            firstQuote = minOf(firstQuote, i)
            var want = markdown(h, all, style)
            // No context: the block keeps its id, so the note still finds it.
            if (want.isBlank() && !off) want = "^" + blockId(h)
            // The quote's own lines: a > quote runs on; a one-line layout is just that line.
            var end = i
            if (lines[i].trimStart().startsWith(">")) while (end + 1 < lines.size && lines[end + 1].trimStart().startsWith(">") && !calloutStart(lines[end + 1])) end++
            // This highlight's part of the note: up to the next quote, heading or rule.
            val starts = placed.map { it.second }.filter { it > i }
            var stop = (starts.minOrNull() ?: lines.size)
            for (k in end + 1 until stop) if (partStart.containsMatchIn(lines[k])) { stop = k; break }
            // Take out any context block in that part, wherever it is.
            val before = lines.subList(end + 1, stop).joinToString("\n")
            val stop0 = stop
            val size0 = lines.size
            var k = end + 1
            var removed = false
            while (k < stop) {
                val l = lines[k]
                when {
                    // Context off: only the app's own source line is taken out, never a context block.
                    off -> if (l.startsWith(SOURCE_LINE)) { lines.removeAt(k); stop--; removed = true } else k++
                    calloutStart(l) -> {
                        var e = k
                        while (e + 1 < stop && lines[e + 1].trimStart().startsWith(">")) e++
                        for (r in e downTo k) lines.removeAt(r)
                        stop -= e - k + 1; removed = true
                    }
                    ownLine.containsMatchIn(l) -> { lines.removeAt(k); stop--; removed = true }
                    else -> k++
                }
            }
            if (removed) {
                // Two blank lines left where a block was become one.
                var r = end + 1
                while (r < stop) {
                    if (lines[r].isBlank() && r + 1 < stop && lines[r + 1].isBlank()) { lines.removeAt(r); stop-- } else r++
                }
            }
            // Context off: a block id left from context made before stays the only one.
            if (off && want.isNotBlank() && (end + 1 until stop).any { idInLine.containsMatchIn(lines[it]) }) want = want.replace(Regex(""" \^hl-[a-z0-9]+$"""), "")
            if (want.isNotBlank()) {
                // After the last line of the person's note and tags.
                var last = stop - 1
                while (last > end && lines[last].isBlank()) last--
                val block = (listOf("") + want.split("\n")).toMutableList()
                if (last + 1 < lines.size && lines[last + 1].isNotBlank()) block += ""
                lines.addAll(last + 1, block)
            }
            val after = lines.subList(end + 1, stop0 + (lines.size - size0)).joinToString("\n")
            if (before.trimEnd() != after.trimEnd()) changed++
        }
        // The overview: brought up to date where it is, else put before the first quote.
        // Recount: lines above the first quote did not move.
        val q = if (firstQuote == Int.MAX_VALUE) -1 else all.filter { it.text.isNotBlank() }.map { quoteAt(it) }.filter { it >= 0 }.minOrNull() ?: firstQuote
        val (out, n) = mergeOverview(lines.joinToString("\n"), itemId, all, style, q)
        return out to changed + n
    }

    /**
     * [body] with the "How these fit together" brought up to date where it is, or put in before line [before]
     * (the first quote) when it is not there yet. Nothing is put in when [before] is -1. Also how many places
     * changed: 0 or 1.
     */
    fun mergeOverview(body: String, itemId: String, all: List<Highlight>, style: String = "box", before: Int = -1): Pair<String, Int> {
        val over = overviewMarkdown(itemId, all, style)
        if (over.isBlank()) return body to 0
        val lines = body.split("\n").toMutableList()
        val at = lines.indexOfFirst { it.trim().startsWith("> [!abstract] How these fit together") }
        if (at >= 0) {
            var end = at
            while (end + 1 < lines.size && lines[end + 1].trimStart().startsWith(">")) end++
            if (lines.subList(at, end + 1).joinToString("\n").trim() == over.trim()) return body to 0
            for (k in end downTo at) lines.removeAt(k)
            lines.addAll(at, over.split("\n"))
            return lines.joinToString("\n") to 1
        }
        if (before < 0 || before > lines.size) return body to 0
        lines.addAll(before, over.split("\n") + "")
        return lines.joinToString("\n") to 1
    }

    /** AI's words, tidy like [tidy], but "- " bullet lines stay on their own lines. */
    internal fun tidyLines(s: String): String {
        val lines = s.trim().split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        val bullet = Regex("""^[-*•]\s+""")
        val points = lines.filter { bullet.containsMatchIn(it) }.map { "- " + tidy(it.replace(bullet, "")) }
        val words = tidy(lines.filterNot { bullet.containsMatchIn(it) }.joinToString(" "))
        return (listOf(words).filter { it.isNotBlank() } + points).joinToString("\n").take(4000)
    }

    /** AI's words, tidy: no heading, no quotes around it, one paragraph. */
    internal fun tidy(s: String): String = s.trim()
        .replace(Regex("""^(#+\s*)?(context|summary|how these fit together)\s*:?\s*""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""\s*\n\s*"""), " ").replace(Regex("""\s{2,}"""), " ")
        .trim().trim('"').trim().take(2000)
}
