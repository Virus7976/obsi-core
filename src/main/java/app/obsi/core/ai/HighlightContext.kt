package app.obsi.core.ai

import app.obsi.core.share.ReviewShare
import android.content.Context
import app.obsi.core.data.Highlight
import app.obsi.core.data.Highlights
import app.obsi.core.data.TranscriptDoc
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Context for a highlight, written once by AI: who is speaking, what is going on, what led to it and why it
 * matters, so a quote still makes sense months later. It goes into the highlight ([Highlight.about]), the
 * vault note and the plugin's Review.
 *
 * AI only reads what comes before the highlight, so it never gives away what happens next. A long book is
 * read in parts: each part is summed up once, as "the story so far", and kept. A highlight then needs only
 * that summary and the text just before it. So a whole book costs a few cents, and each highlight very little.
 */
object HighlightContext {
    /** A book, article or video, with its highlights. [kind] is said to AI: "book", "article", "video". */
    class Item(val id: String, val title: String, val author: String, val kind: String, val highlights: List<Highlight>)

    /** What the app gives: its items, the text of one, and where a finished context goes. */
    interface Host {
        fun items(): List<Item>
        fun doc(itemId: String): TranscriptDoc?
        fun save(itemId: String, highlightId: String, about: String)
    }

    @Volatile var host: Host? = null

    /** Contexts made since the app started, by "item|highlight", so an open sheet shows one the moment it is made. */
    val made = kotlinx.coroutines.flow.MutableStateFlow<Map<String, String>>(emptyMap())
    fun keyOf(itemId: String, highlightId: String) = key(itemId, highlightId)

    /** The size of one part of a long text, in letters. About 4,000 tokens. */
    internal const val PART = 16_000

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private var started = false
    private val wanted = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private fun prefs(c: Context) = c.getSharedPreferences("obsi_highlight_context1", Context.MODE_PRIVATE)
    private fun key(item: String, h: String) = "$item|$h"

    /**
     * Makes the missing contexts when [changes] settles. Called once by the app. Only highlights made from now
     * on are done by themselves; an older one is done when you open it ([want]).
     */
    @OptIn(FlowPreview::class)
    fun start(context: Context, changes: Flow<*>) {
        if (started) return
        started = true
        val app = context.applicationContext
        val p = prefs(app)
        if (p.getLong("since", 0L) == 0L) p.edit().putLong("since", System.currentTimeMillis()).apply()
        scope.launch { changes.debounce(6000).collect { runCatching { run(app) } } }
    }

    /** Adding context to past highlights: how many are done, of how many. Null when it is not running. */
    data class Progress(val done: Int, val total: Int, val failed: Int = 0)
    val past = kotlinx.coroutines.flow.MutableStateFlow<Progress?>(null)
    /** What the last run on past highlights did, for Settings to say. Empty before the first. */
    val pastResult = kotlinx.coroutines.flow.MutableStateFlow("")

    /** The highlights with words and no context yet, by item, in reading order: each book's summaries are made once. */
    fun missing(): List<Pair<Item, Highlight>> = host?.items().orEmpty().flatMap { item ->
        item.highlights.filter { it.about.isBlank() && it.text.isNotBlank() }.sortedBy { it.startSec }.map { item to it }
    }

    /** Context for every past highlight that has none, one by one, in the background. Settings shows [past]. */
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
            for ((item, x) in todo) {
                if (!allowed(app)) break
                val ok = lock.withLock {
                    // It may have got one meanwhile, from the sheet or another device.
                    if (host?.items()?.firstOrNull { it.id == item.id }?.highlights?.firstOrNull { it.id == x.id }?.about?.isNotBlank() == true) return@withLock true
                    val about = runCatching { make(app, item, x) }.getOrNull()?.takeIf { it.isNotBlank() } ?: return@withLock false
                    made.value = made.value + (key(item.id, x.id) to about)
                    host?.save(item.id, x.id, about)
                    true
                }
                if (ok) done++ else failed++
                past.value = Progress(done, todo.size, failed)
            }
            ReviewShare.refresh(app)
            pastResult.value = when {
                failed == 0 -> "Added context to ${plural(done)}."
                else -> "Added context to ${plural(done)}. ${plural(failed).replaceFirstChar { it.uppercase() }} could not be done: their text was not found, or AI did not answer."
            }
            past.value = null
        }
    }

    private fun plural(n: Int) = if (n == 1) "1 highlight" else "$n highlights"

    /** You opened this highlight: make its context now if it has none. */
    fun want(context: Context, itemId: String, highlightId: String) {
        val app = context.applicationContext
        if (wanted.add(key(itemId, highlightId))) scope.launch { runCatching { run(app) } }
    }

    /** True when the app may ask AI now: it is set up, not turned off here, and a service (not the phone's small model) answers. */
    fun allowed(context: Context): Boolean {
        val c = Ai.store(context).state.value
        return c.highlightContext != "off" && Ai.usable.value && c.service != null && c.ready
    }

    private suspend fun run(context: Context) = lock.withLock {
        val h = host ?: return@withLock
        if (!allowed(context)) return@withLock
        val p = prefs(context)
        val since = p.getLong("since", Long.MAX_VALUE)
        val tried = p.getStringSet("tried", emptySet()).orEmpty()
        val todo = h.items().flatMap { item ->
            item.highlights.filter { x ->
                val k = key(item.id, x.id)
                x.about.isBlank() && x.text.isNotBlank() && (k in wanted || (x.createdAt >= since && k !in tried))
            }.map { item to it }
        }.sortedWith(compareByDescending<Pair<Item, Highlight>> { (i, x) -> key(i.id, x.id) in wanted }.thenByDescending { it.second.createdAt }).take(8)
        for ((item, x) in todo) {
            val k = key(item.id, x.id)
            wanted.remove(k)
            p.edit().putStringSet("tried", p.getStringSet("tried", emptySet()).orEmpty() + k).apply()
            val about = runCatching { make(context, item, x) }.getOrNull()?.takeIf { it.isNotBlank() } ?: continue
            made.value = made.value + (k to about)
            h.save(item.id, x.id, about)
        }
        if (todo.isNotEmpty()) ReviewShare.refresh(context)
    }

    /** The context for [h] in [item]. Null when its text or place is not found. */
    private suspend fun make(context: Context, item: Item, h: Highlight): String? {
        val doc = host?.doc(item.id) ?: return null
        val text = doc.text
        val at = Highlights.charRange(doc, h) ?: return null
        val parts = at.first / PART
        val story = if (parts > 0) storySoFar(context, item, text, parts) else ""
        val before = text.substring(parts * PART, at.first)
        val full = Ai.store(context).state.value.highlightContext != "short"
        val reply = Ai.ask(
            context, contextSystem(item.kind, full), ask(item, story, before, h.text, h.note),
            maxTokens = if (full) 400 else 150,
        )
        return tidy(reply)
    }

    /** "The story so far" after [parts] parts, each made once and kept on the phone. */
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

    internal fun contextSystem(kind: String, full: Boolean) =
        "A reader highlighted a passage in a ${what(kind)}. They will read it again later, maybe months later, without the ${what(kind)} in front of them. " +
            "Give the context they need to understand it. Use only what you are given: the story so far and the text just before the passage. " +
            "Never say what happens after the passage. Plain English. " +
            (if (full) "Write 3 to 6 sentences: who is speaking and to whom, where they are, what is happening, what led to it, and what the passage means or why it matters at this point."
            else "Write 1 or 2 sentences: who is speaking, and what it is about.") +
            " Do not repeat the passage. No heading, no preamble."

    internal fun ask(item: Item, story: String, before: String, passage: String, note: String): String {
        // The end of the text before: what matters most is right before the passage.
        val near = if (before.length > 2 * PART) before.takeLast(2 * PART) else before
        return "Title: ${item.title}" + (if (item.author.isNotBlank()) "\nBy: ${item.author}" else "") +
            (if (story.isNotBlank()) "\n\nThe story so far:\n$story" else "") +
            "\n\nThe text just before the passage:\n" + near.ifBlank { "(The passage is at the start.)" } +
            "\n\nThe passage:\n\"${passage.trim()}\"" +
            (if (note.isNotBlank()) "\n\nThe reader's own note on it: ${note.trim().take(400)}" else "")
    }

    /** The context as it goes into a vault note, under the quote. Empty when there is none. */
    fun markdown(about: String, style: String = "box"): String {
        if (about.isBlank() || style == "off") return ""
        val one = about.trim().replace(Regex("""\s*\n\s*"""), " ")
        return if (style == "text") "**Context:** $one" else "> [!info] Context\n> $one"
    }

    private fun squash(s: String) = s.lowercase().replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()

    /**
     * [body] with each quote's context put right under the quote, when the quote is in the note and its
     * context is not yet. [items] is each highlight's text and context. Also how many were added.
     * A note saved before the context was made gets it the next time it is updated.
     */
    fun mergeInto(body: String, items: List<Pair<String, String>>, style: String = "box"): Pair<String, Int> {
        if (style == "off") return body to 0
        val lines = body.split("\n").toMutableList()
        var added = 0
        for ((text, about) in items) {
            if (about.isBlank() || text.isBlank()) continue
            if (squash(lines.joinToString("\n")).contains(squash(about).take(80))) continue
            val probe = squash(text.trim().lineSequence().first()).take(40)
            if (probe.isEmpty()) continue
            val i = lines.indexOfFirst { it.trimStart().startsWith(">") && squash(it).contains(probe) }
                .takeIf { it >= 0 } ?: lines.indexOfFirst { squash(it).contains(probe) }
            if (i < 0) continue
            var end = i
            if (lines[i].trimStart().startsWith(">")) while (end + 1 < lines.size && lines[end + 1].trimStart().startsWith(">")) end++
            val block = (listOf("") + markdown(about, style).split("\n")).toMutableList()
            if (end + 1 < lines.size && lines[end + 1].isNotBlank()) block += ""
            lines.addAll(end + 1, block)
            added++
        }
        return lines.joinToString("\n") to added
    }

    /** AI's words, tidy: no heading, no quotes around it, one paragraph. */
    internal fun tidy(s: String): String = s.trim()
        .replace(Regex("""^(#+\s*)?(context|summary)\s*:?\s*""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""\s*\n\s*"""), " ").replace(Regex("""\s{2,}"""), " ")
        .trim().trim('"').trim().take(2000)
}
