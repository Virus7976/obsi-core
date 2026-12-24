package app.obsi.core.ui

import app.obsi.core.Brand
import app.obsi.core.data.readWhen
import app.obsi.core.widget.ContinueText

/**
 * The second line of a row, the same words in every Obsi app: how long, how much is left, how far through a list,
 * when you last opened it. Each returns null when there is nothing worth saying, so a row can list them and drop
 * the nulls.
 */
object RowLines {
    /** The one separator between the parts of a row's line, in every Obsi app. */
    const val SEP = " · "

    /**
     * A row's second line: the parts that are set, joined by [SEP]. Put the most useful first (how far, how long
     * left, then highlights), since a long line is cut at the end.
     */
    fun join(vararg parts: String?): String = join(parts.asList())

    fun join(parts: List<String?>): String = parts.filterNot { it.isNullOrBlank() }.joinToString(SEP)

    /** "Watched once", "Read 3 times"; null for none. [verb] is the app's word: Watched, Read, Played. */
    fun times(verb: String, n: Int): String? = when { n <= 0 -> null; n == 1 -> "$verb once"; else -> "$verb $n times" }

    /**
     * Where an item is filed, for the line under "Add to a playlist" or "Move to a folder": "In Talks",
     * "In 3 playlists", or [none]. The same words in every app, under the row rather than cut short beside it.
     */
    fun filedIn(names: List<String>, plural: String, none: String): String = when (names.size) {
        0 -> none
        1 -> "In " + names.first()
        else -> "In ${names.size} $plural"
    }

    /** "1 highlight", "4 highlights"; null for none. */
    fun highlights(n: Int): String? = when { n <= 0 -> null; n == 1 -> "1 highlight"; else -> "$n highlights" }

    /** "12 min", "1 h 5 min"; null when the length is unknown. */
    fun length(totalSec: Double): String? {
        if (totalSec < 30) return null
        return minutes(kotlin.math.ceil(totalSec / 60).toInt())
    }

    /** "12 min left" for something started and not finished; null otherwise. */
    fun left(atSec: Double, totalSec: Double): String? {
        if (totalSec < 30 || atSec < 5 || atSec > totalSec - 5) return null
        return minutes(kotlin.math.ceil((totalSec - atSec) / 60).toInt().coerceAtLeast(1)) + " left"
    }

    /** For text: "8 min read" before you start, "40% · 5 min left" on the way; null when the length is unknown. */
    fun reading(atWord: Double, words: Int): String? {
        if (words < 50) return null
        val wpm = ContinueText.WORDS_PER_MINUTE
        if (atWord < 20 || atWord >= words - 20) return minutes(kotlin.math.ceil(words.toDouble() / wpm).toInt().coerceAtLeast(1)) + " read"
        val p = (atWord / words * 100).toInt().coerceIn(1, 99)
        return "$p% · " + minutes(kotlin.math.ceil((words - atWord) / wpm).toInt().coerceAtLeast(1)) + " left"
    }

    /** "12 videos · 4 done", "12 videos · all done", "12 videos", or how to fill an empty one. */
    fun list(total: Int, done: Int, emptyHint: String = "Empty. Hold an item to add it"): String = when {
        total <= 0 -> emptyHint
        done >= total -> Brand.count(total) + " · all done"
        done > 0 -> Brand.count(total) + " · $done done"
        else -> Brand.count(total)
    }

    /** "Played today", "Opened 3 days ago"; null when never. [verb] is the app's word: Played, Opened, Read. */
    fun last(verb: String, ms: Long, now: Long = System.currentTimeMillis()): String? {
        val w = readWhen(ms, now)
        return if (w.isEmpty()) null else "$verb ${w.replaceFirstChar { it.lowercase() }}"
    }

    private fun minutes(m: Int): String = if (m >= 60) (if (m % 60 == 0) "${m / 60} h" else "${m / 60} h ${m % 60} min") else "$m min"
}
