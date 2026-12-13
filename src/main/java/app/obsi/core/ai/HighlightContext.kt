package app.obsi.core.ai

import android.content.Context
import app.obsi.core.data.Highlight
import app.obsi.core.data.HighlightLink
import app.obsi.core.data.Highlights
import app.obsi.core.data.TranscriptDoc
import app.obsi.core.share.ReviewShare
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
 * It runs by itself when you finish, or when you have not opened the item for [IDLE_DAYS] days, or when you
 * ask from the item's menu ([makeNow]). A long book is summed up once, part by part, and the summary is kept.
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
    class Made(val about: String, val links: List<HighlightLink>, val tags: List<String>)

    /** What the app gives: its items, the text of one, your tags, and where the web goes. */
    interface Host {
        fun items(): List<Item>
        fun doc(itemId: String): TranscriptDoc?
        /** Puts what AI made into the item's highlights, by highlight id, in one change. */
        fun saveWeb(itemId: String, made: Map<String, Made>)
        /** The tags you use, so AI picks from them first. */
        fun knownTags(): List<String> = emptyList()
    }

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

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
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
        appContext = app
        webs.value = runCatching { Json.decodeFromString(websSerializer, webFile(app).readText()) }.getOrDefault(emptyMap())
        val p = prefs(app)
        if (p.getLong("since", 0L) == 0L) p.edit().putLong("since", System.currentTimeMillis()).apply()
        scope.launch { changes.debounce(10_000).collect { runCatching { sweep(app) } } }
    }

    /** True when AI may run: this feature is on, and a service (not the phone's small model) answers. */
    fun allowed(context: Context): Boolean {
        val c = Ai.store(context).state.value
        return c.highlightContext != "off" && Ai.usable.value && c.route(AiJob.Big) != null
    }

    /** What the web of [item] is made from: its highlights and your notes on them. A change means it is out of date. */
    internal fun sig(item: Item): Int = item.highlights.filter { it.text.isNotBlank() }.sortedBy { it.id }.map { it.id + "\u0000" + it.note.trim() }.hashCode()

    /** The item has highlights and no web, or a web made from other highlights or notes. */
    fun needs(item: Item): Boolean = item.highlights.any { it.text.isNotBlank() } && webs.value[item.id]?.sig != sig(item)

    /** You are done with it: finished, or not opened for [IDLE_DAYS] days. */
    internal fun due(item: Item, now: Long = System.currentTimeMillis()): Boolean =
        item.done || (item.opened > 0 && now - item.opened > IDLE_DAYS * 86_400_000L)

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
            runCatching { link(context, item) }
        }
    }

    /** Links one item now, from its menu, whether or not it is done. */
    fun makeNow(context: Context, itemId: String) {
        val app = context.applicationContext
        scope.launch {
            val item = host?.items()?.firstOrNull { it.id == itemId } ?: return@launch
            val ok = runCatching { link(app, item) }.getOrDefault(false)
            toast(app, if (ok) "Context is ready for ${item.title.take(40)}." else "Could not make the context. Check Settings, AI.")
        }
    }

    private fun toast(context: Context, text: String) {
        android.os.Handler(android.os.Looper.getMainLooper()).post { android.widget.Toast.makeText(context, text, android.widget.Toast.LENGTH_SHORT).show() }
    }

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
        scope.launch {
            var done = 0
            var failed = 0
            for (item in todo) {
                if (!allowed(app)) break
                if (runCatching { link(app, item) }.getOrDefault(false)) done++ else failed++
                past.value = Progress(done, todo.size, failed)
            }
            pastResult.value = if (failed == 0) "Linked ${items(done)}." else "Linked ${items(done)}. ${items(failed).replaceFirstChar { it.uppercase() }} could not be done: the text was not found, or AI did not answer."
            past.value = null
        }
    }

    private fun items(n: Int) = if (n == 1) "1 item" else "$n items"

    // ---------- making the web ----------

    /** Makes and saves the web of [item]. False when nothing was made. */
    private suspend fun link(context: Context, item: Item): Boolean = lock.withLock {
        val h = host ?: return@withLock false
        if (!allowed(context)) return@withLock false
        working.value = working.value + item.id
        try {
            val doc = h.doc(item.id) ?: return@withLock false
            val text = doc.text
            val placed = item.highlights.filter { it.text.isNotBlank() }
                .mapNotNull { x -> Highlights.charRange(doc, x)?.let { x to it } }
                .sortedBy { it.second.first }
            if (placed.isEmpty()) return@withLock false
            val label = placed.mapIndexed { i, (x, _) -> x.id to "H${i + 1}" }.toMap()
            val byLabel = label.entries.associate { (k, v) -> v to k }
            val whole = text.length <= WHOLE
            val story = if (whole) "" else storySoFar(context, item, text, (text.length + PART - 1) / PART)
            val list = listing(placed.map { it.first }, label, text.length, placed.map { it.second.first })
            val known = h.knownTags().distinct().take(150)
            val got = HashMap<String, Made>()
            for (group in placed.chunked(GROUP)) {
                val windows = if (whole) emptyList() else group.map { (x, r) -> label.getValue(x.id) to window(text, r) }
                val reply = runCatching {
                    Ai.ask(
                        context, webSystem(item.kind), webAsk(item, if (whole) text else "", story, list, group.map { label.getValue(it.first.id) }, windows, known),
                        jsonOut = true, maxTokens = 400 * group.size + 300, big = true,
                    )
                }.getOrNull() ?: continue
                parse(reply, byLabel).forEach { (id, m) ->
                    val had = item.highlights.firstOrNull { it.id == id }
                    got[id] = Made(m.about, m.links.filter { it.id != id }, if (had?.tags.isNullOrEmpty()) m.tags else emptyList())
                }
            }
            if (got.isEmpty()) return@withLock false
            val linked = symmetric(got)
            // The overview reads what was just written, so it costs little.
            val overview = runCatching {
                tidy(Ai.ask(context, overviewSystem(item.kind), overviewAsk(item, story, placed.map { it.first }, label, linked), maxTokens = 600, big = true))
            }.getOrDefault("")
            h.saveWeb(item.id, linked)
            val tokens = byLabel.entries.fold(overview) { acc, (lab, id) -> acc.replace(Regex("""\b$lab\b"""), "{{$id}}") }
            webs.value = webs.value + (item.id to Web(tokens, sig(item), System.currentTimeMillis()))
            runCatching { webFile(context).writeText(Json.encodeToString(websSerializer, webs.value)) }
            ReviewShare.refresh(context)
            true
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
        return made.mapValues { (id, m) -> Made(m.about, links[id].orEmpty().distinctBy { it.id }.take(3), m.tags) }
    }

    /** AI's JSON answer, by highlight id. Links to highlights that are not in the list are dropped. */
    internal fun parse(reply: String, byLabel: Map<String, String>): Map<String, Made> {
        val root = runCatching { Ai.json.parseToJsonElement(reply).jsonObject }.getOrNull() ?: return emptyMap()
        val arr = runCatching { root["highlights"]!!.jsonArray }.getOrNull() ?: return emptyMap()
        val out = HashMap<String, Made>()
        for (e in arr) {
            val o = e as? JsonObject ?: continue
            val id = byLabel[o.str("h")] ?: continue
            val about = unlabel(tidy(o.str("context")))
            val links = runCatching { o["links"]!!.jsonArray }.getOrDefault(emptyList()).mapNotNull { l ->
                val lo = l as? JsonObject ?: return@mapNotNull null
                val to = byLabel[lo.str("to")] ?: return@mapNotNull null
                val why = unlabel(tidy(lo.str("why")))
                if (to == id || why.isBlank()) null else HighlightLink(to, why.take(240))
            }.distinctBy { it.id }.take(3)
            val tags = runCatching { o["tags"]!!.jsonArray }.getOrDefault(emptyList()).mapNotNull { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }
                .map { it.trim().removePrefix("#").lowercase().replace(Regex("""[^\p{L}\p{N}/_-]+"""), "-").trim('-') }.filter { it.isNotEmpty() }.distinct().take(3)
            if (about.isNotBlank()) out[id] = Made(about, links, tags)
        }
        return out
    }

    /** Takes out the H1, H2 labels the AI saw, which mean nothing in a note: "(H2)" goes, a bare H2 becomes "another highlight". */
    internal fun unlabel(text: String): String = text
        .replace(Regex("""\s*\((?:H\d+(?:\s*(?:,|and|&)\s*)?)+\)"""), "")
        .replace(Regex("""\b(?:highlight\s+)?H\d+\b"""), "another highlight")
        .replace(Regex("""\s{2,}"""), " ").trim()

    private fun JsonObject.str(k: String) = runCatching { this[k]!!.jsonPrimitive.contentOrNull.orEmpty() }.getOrDefault("")

    /** A summary of the first [parts] parts of the text, each made once and kept on the phone. */
    private suspend fun storySoFar(context: Context, item: Item, text: String, parts: Int): String {
        val file = File(File(context.filesDir, "highlight-context").also { it.mkdirs() }, item.id.hashCode().toString(16) + ".json")
        val kept = runCatching { Json.decodeFromString(MapSerializer(String.serializer(), String.serializer()), file.readText()) }.getOrDefault(emptyMap()).toMutableMap()
        var prev = ""
        for (i in 0 until parts) {
            val part = text.substring(i * PART, minOf(text.length, (i + 1) * PART))
            val k = "$i:${part.hashCode()}"
            val have = kept[k]
            if (have != null) { prev = have; continue }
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
    internal fun listing(hs: List<Highlight>, label: Map<String, String>, length: Int, at: List<Int>): String =
        hs.mapIndexed { i, x ->
            val pct = if (length > 0) (100L * at[i] / length).toInt() else 0
            label.getValue(x.id) + " ($pct% in): \"" + x.text.trim().replace(Regex("""\s+"""), " ").take(300) + "\"" +
                (if (x.note.isNotBlank()) "\n   Reader's note: " + x.note.trim().replace(Regex("""\s+"""), " ").take(300) else "")
        }.joinToString("\n")

    /** The text around a highlight: what led to it and a little after. */
    internal fun window(text: String, r: IntRange): String {
        val a = maxOf(0, r.first - 3000)
        val b = minOf(text.length, r.last + 1 + 600)
        return text.substring(a, b)
    }

    internal fun webSystem(kind: String) =
        "A reader finished a ${what(kind)} and highlighted passages in it. Much later, maybe a year from now, they will look at a highlight " +
            "without the ${what(kind)} in front of them. They need to know what it was about and how it connects to their other highlights. " +
            "For each highlight you are asked about, give:\n" +
            "- context: 3 to 5 plain sentences. Where it is in the ${what(kind)}, who is speaking and to whom, what is going on, and why it matters in the whole ${what(kind)}. " +
            "If the reader wrote a note, keep their thought in mind, but do not repeat the note. Do not repeat the passage.\n" +
            "- links: other highlights from the list that this one clearly connects to. Link only when the text shows the connection: " +
            "one answers, repeats, contradicts, develops, causes or results from the other, or both name the same event, person or idea in a specific way. " +
            "A shared general theme is not enough. If you are not sure, do not link. Most highlights have no link or one; never more than 3. " +
            "\"why\" is one short sentence that names the connection.\n" +
            "- tags: 0 to 3 short tags for the idea of the highlight. Use the reader's own tags when one fits; make a new one only when none does.\n" +
            "Use only what you are given. Plain English. Answer with JSON only, like this: " +
            "{\"highlights\":[{\"h\":\"H1\",\"context\":\"...\",\"links\":[{\"to\":\"H4\",\"why\":\"...\"}],\"tags\":[\"...\"]}]}"

    internal fun webAsk(item: Item, full: String, story: String, list: String, want: List<String>, windows: List<Pair<String, String>>, known: List<String>): String =
        "Title: ${item.title}" + (if (item.author.isNotBlank()) "\nBy: ${item.author}" else "") +
            (if (full.isNotBlank()) "\n\nThe whole text:\n$full" else "\n\nA summary of the whole ${what(item.kind)}:\n$story") +
            "\n\nAll the reader's highlights, in order:\n$list" +
            windows.joinToString("") { (lab, w) -> "\n\nThe text around $lab:\n$w" } +
            (if (known.isNotEmpty()) "\n\nThe reader's tags: " + known.joinToString(", ") else "") +
            "\n\nWrite the context, links and tags for: " + want.joinToString(", ")

    internal fun overviewSystem(kind: String) =
        "A reader finished a ${what(kind)}. You get their highlights, each with its context and its links. " +
            "Write \"How these fit together\": 3 to 6 plain sentences on the main ideas their highlights trace through the ${what(kind)}, " +
            "and how they connect. Name a highlight as H1, H2 and so on where it helps. Only what you are given. No heading, no preamble."

    internal fun overviewAsk(item: Item, story: String, hs: List<Highlight>, label: Map<String, String>, made: Map<String, Made>): String =
        "Title: ${item.title}" + (if (item.author.isNotBlank()) "\nBy: ${item.author}" else "") +
            (if (story.isNotBlank()) "\n\nA summary of the whole ${what(item.kind)}:\n$story" else "") +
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

    /** A highlight's context and links as they go into the note, under the quote. Empty when it has none. */
    fun markdown(h: Highlight, all: List<Highlight>, style: String = "box"): String {
        if (h.about.isBlank() || style == "off") return ""
        val one = h.about.trim().replace(Regex("""\s*\n\s*"""), " ")
        val links = linkLine(h, all)
        return if (style == "text") {
            "**Context:** $one ^${blockId(h)}" + (if (links.isNotBlank()) "\n\n**Linked:** $links" else "")
        } else {
            "> [!info] Context\n> $one" + (if (links.isNotBlank()) "\n>\n> **Linked:** $links" else "") + "\n\n^${blockId(h)}"
        }
    }

    /** "How these fit together" for the top of the note. Empty when there is none. */
    fun overviewMarkdown(itemId: String, all: List<Highlight>, style: String = "box"): String {
        if (style == "off") return ""
        val o = webs.value[itemId]?.overview.orEmpty().trim()
        if (o.isBlank()) return ""
        val linked = Regex("""\{\{([^}]+)\}\}""").replace(o) { m ->
            val to = all.firstOrNull { it.id == m.groupValues[1] }
            if (to == null) "a highlight" else "[[#^${blockId(to)}|${short(to).replace("|", "/").replace("]", "")}]]"
        }.replace(Regex("""\s*\n\s*"""), " ")
        return "> [!abstract] How these fit together\n> $linked"
    }

    /** The overview as plain words, for the app's own screens. */
    fun overviewText(itemId: String, all: List<Highlight>): String =
        Regex("""\{\{([^}]+)\}\}""").replace(webs.value[itemId]?.overview.orEmpty()) { m -> "“" + short(all.firstOrNull { it.id == m.groupValues[1] }) + "”" }

    private fun squash(s: String) = s.lowercase().replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()

    /** Where a context block starts and ends right after line [after], skipping blank lines. Null when there is none. */
    private fun contextBlock(lines: List<String>, after: Int): IntRange? {
        var j = after + 1
        while (j < lines.size && lines[j].isBlank()) j++
        if (j >= lines.size) return null
        val first = lines[j].trim()
        var end: Int
        when {
            first.startsWith("> [!info] Context") -> {
                end = j
                while (end + 1 < lines.size && lines[end + 1].trimStart().startsWith(">")) end++
                // The block id line after it.
                var k = end + 1
                while (k < lines.size && lines[k].isBlank()) k++
                if (k < lines.size && lines[k].trim().matches(Regex("""\^hl-[a-z0-9]+"""))) end = k
            }
            first.startsWith("**Context:**") -> {
                end = j
                var k = end + 1
                while (k < lines.size && lines[k].isBlank()) k++
                if (k < lines.size && lines[k].trim().startsWith("**Linked:**")) end = k
            }
            else -> return null
        }
        return j..end
    }

    /**
     * [body] with each highlight's context and links under its quote, put in or brought up to date, and the
     * "How these fit together" before the first quote. Also how many places changed.
     */
    fun mergeInto(body: String, itemId: String, all: List<Highlight>, style: String = "box"): Pair<String, Int> {
        if (style == "off") return body to 0
        val lines = body.split("\n").toMutableList()
        var changed = 0
        var firstQuote = Int.MAX_VALUE
        fun quoteAt(text: String): Int {
            val probe = squash(text.trim().lineSequence().first()).take(40)
            if (probe.isEmpty()) return -1
            return lines.indexOfFirst { it.trimStart().startsWith(">") && !it.contains("[!") && squash(it).contains(probe) }
                .takeIf { it >= 0 } ?: lines.indexOfFirst { !it.trimStart().startsWith(">") && squash(it).contains(probe) && !it.startsWith("**") }
        }
        for (h in all) {
            if (h.text.isBlank()) continue
            val i = quoteAt(h.text)
            if (i < 0) continue
            firstQuote = minOf(firstQuote, i)
            val want = markdown(h, all, style)
            if (want.isBlank()) continue
            var end = i
            if (lines[i].trimStart().startsWith(">")) while (end + 1 < lines.size && lines[end + 1].trimStart().startsWith(">") && !lines[end + 1].contains("[!")) end++
            val old = contextBlock(lines, end)
            if (old != null) {
                val have = lines.subList(old.first, old.last + 1).joinToString("\n")
                if (have.trim() == want.trim()) continue
                for (k in old.last downTo old.first) lines.removeAt(k)
                lines.addAll(old.first, want.split("\n"))
            } else {
                val block = (listOf("") + want.split("\n")).toMutableList()
                if (end + 1 < lines.size && lines[end + 1].isNotBlank()) block += ""
                lines.addAll(end + 1, block)
            }
            changed++
        }
        // The overview: brought up to date where it is, else put before the first quote.
        val over = overviewMarkdown(itemId, all, style)
        if (over.isNotBlank()) {
            val at = lines.indexOfFirst { it.trim().startsWith("> [!abstract] How these fit together") }
            if (at >= 0) {
                var end = at
                while (end + 1 < lines.size && lines[end + 1].trimStart().startsWith(">")) end++
                if (lines.subList(at, end + 1).joinToString("\n").trim() != over.trim()) {
                    for (k in end downTo at) lines.removeAt(k)
                    lines.addAll(at, over.split("\n"))
                    changed++
                }
            } else if (firstQuote != Int.MAX_VALUE) {
                // Recount: lines above the first quote did not move.
                val q = all.filter { it.text.isNotBlank() }.map { quoteAt(it.text) }.filter { it >= 0 }.minOrNull() ?: firstQuote
                lines.addAll(q, over.split("\n") + "")
                changed++
            }
        }
        return lines.joinToString("\n") to changed
    }

    /** AI's words, tidy: no heading, no quotes around it, one paragraph. */
    internal fun tidy(s: String): String = s.trim()
        .replace(Regex("""^(#+\s*)?(context|summary|how these fit together)\s*:?\s*""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""\s*\n\s*"""), " ").replace(Regex("""\s{2,}"""), " ")
        .trim().trim('"').trim().take(2000)
}
