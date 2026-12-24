package app.obsi.core.share

import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import app.obsi.core.Brand
import app.obsi.core.ObsiApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/** What one search found in an Obsi app, in a form every Obsi app can read and open. */
data class SharedHit(
    val app: ObsiApp,
    /**
     * "item" (a video, article, lesson or chapter), "highlight", "text" (words inside an item), "ai" (something AI
     * found in an item: a claim, a quote, who someone is) or "ask" (an answer you asked for before).
     */
    val kind: String,
    val title: String,
    val subtitle: String,
    /** The words that matched, for highlights and text. */
    val snippet: String,
    val itemId: String,
    /** Where in the item. The owning app reads it back, as with [SharedHighlight.at]. */
    val at: String,
    val score: Double,
    /** A highlight's colour, as 0xAARRGGBB. 0 for the rest. */
    val color: Long = 0,
)

/**
 * One search across the Obsi apps. Each app answers searches from the others through its share door.
 * An app that sets no [source] still answers, with its highlights.
 */
object SharedSearch {
    /** Searches this app. Set by the app in Application.onCreate. */
    @Volatile
    var source: ((String) -> List<SharedHit>)? = null

    private val columns = arrayOf("kind", "title", "subtitle", "snippet", "item_id", "at", "score", "color")

    /**
     * What AI already found in this app's items ("ai" hits) and answers asked before ("ask" hits), for [query]. Set
     * once at start (ObsiStart), so every app answers with its knowledge too.
     */
    @Volatile
    var knowledge: ((String) -> List<SharedHit>)? = null

    /** This app's answer: its own search (or its highlights when it has none), and what AI found in its items. */
    fun own(query: String): List<SharedHit> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val known = runCatching { knowledge?.invoke(q) }.getOrNull().orEmpty()
        source?.let { s -> return runCatching { s(q) }.getOrDefault(emptyList()) + known }
        return highlights(q, runCatching { SharedHighlights.source?.invoke() }.getOrNull().orEmpty().map { it.copy(app = Brand.app) }) + known
    }

    /**
     * Text the way search compares it: lower case, accents taken off ("café" is "cafe"), curly quotes plain,
     * and every run of other marks one space.
     */
    fun fold(s: String): String =
        java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .lowercase()
            .replace('’', '\'').replace('‘', '\'')
            .replace(Regex("[^\\p{L}\\p{N}#'/_-]+"), " ")
            .trim()

    /** True when [word] (folded) starts a word in [hay] (folded): "art" finds "Art of war", not "start". */
    internal fun startsAWord(hay: String, word: String): Boolean {
        if (word.isEmpty()) return true
        var i = hay.indexOf(word)
        while (i >= 0) {
            if (i == 0 || !hay[i - 1].isLetterOrDigit()) return true
            i = hay.indexOf(word, i + 1)
        }
        return false
    }

    /**
     * Highlights whose words, note, tags, place, item name (the video, book or source) or context have every word
     * of [query], each at the start of a word. Case and accents do not matter. A word with a # in front is a tag:
     * it matches only that tag, exactly. A match in the words or note ranks first.
     */
    fun highlights(query: String, all: List<SharedHighlight>, limit: Int = 30): List<SharedHit> {
        val raw = query.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        val tags = raw.filter { it.startsWith("#") && it.length > 1 }.map { fold(it.trimStart('#')).replace(" ", "-") }
        val words = raw.filter { !it.startsWith("#") }.map { fold(it) }.filter { it.isNotBlank() }
        if (words.isEmpty() && tags.isEmpty()) return emptyList()
        val phrase = words.joinToString(" ")
        return all.mapNotNull { h ->
            val have = h.tags.map { fold(it.trimStart('#')).replace(" ", "-") }
            if (!tags.all { it in have }) return@mapNotNull null
            val own = fold(h.text + " " + h.note + " " + h.tags.joinToString(" ") + " " + h.itemTitle + " " + h.place)
            val hay = own + " " + fold(h.headline + " " + h.about)
            if (!words.all { startsAWord(hay, it) }) return@mapNotNull null
            val text = fold(h.text)
            val score = 50.0 + (if (phrase.isNotEmpty() && startsAWord(text, phrase)) 30 else 0) -
                (if (words.all { startsAWord(own, it) }) 0 else 15) + (if (tags.isNotEmpty()) 10 else 0)
            SharedHit(h.app, "highlight", h.itemTitle, h.place, h.text.ifBlank { h.note }.take(200), h.itemId, h.at, score, h.color)
        }.sortedByDescending { it.score }.take(limit)
    }

    internal fun cursor(query: String): Cursor = MatrixCursor(columns).apply {
        own(query).take(60).forEach { addRow(arrayOf<Any>(it.kind, it.title, it.subtitle, it.snippet, it.itemId, it.at, it.score, it.color)) }
    }

    fun read(context: Context, from: ObsiApp, query: String): List<SharedHit> = runCatching {
        val uri = Uri.parse("content://${SharedHighlights.authority(from)}/search")
        context.contentResolver.query(uri, null, null, arrayOf(query), null)?.use { c ->
            val out = ArrayList<SharedHit>(c.count)
            fun s(n: String) = c.getString(c.getColumnIndexOrThrow(n)).orEmpty()
            while (c.moveToNext()) out += SharedHit(
                from, s("kind"), s("title"), s("subtitle"), s("snippet"), s("item_id"), s("at"),
                c.getDouble(c.getColumnIndexOrThrow("score")), c.getLong(c.getColumnIndexOrThrow("color")),
            )
            out
        }.orEmpty()
    }.getOrDefault(emptyList())

    /** What the other Obsi apps on this phone found, best first. The apps are asked at the same time. */
    suspend fun fromOthers(context: Context, query: String): List<SharedHit> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        coroutineScope {
            Brand.others.filter { it.installed(context) }.map { a -> async { read(context, a, query.trim()) } }.awaitAll().flatten()
        }.sortedByDescending { it.score }
    }
}
