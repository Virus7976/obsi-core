package app.obsi.core.movie

import app.obsi.core.ai.HighlightContext
import app.obsi.core.data.Cue
import app.obsi.core.data.Highlight

/**
 * What the app shows under a film quote, kept apart from the screens so it can be tested:
 * - [body]: the quote's own note, its #tags, then its context in the `[!context]` callout, the same shape the
 *   film's note in the vault has (quote, own note and tags, then context), without the block ids Obsidian needs;
 * - [scene]: the subtitle lines around the quote, with the quote's own lines marked. Context that needs no AI;
 * - [stage]: where the film's context stands, from what HighlightContext and its job say, for one label and one
 *   state on the film's ⋮ button.
 */
object QuoteContext {
    /** One subtitle line near a quote: its movie time, its words, and whether it is part of the quote. */
    data class SceneLine(val atSec: Double, val text: String, val inQuote: Boolean, val endSec: Double = atSec)

    /** Where the context of a film stands. [OFF]: no AI set up, so nothing to make. */
    enum class Stage { OFF, NONE, WORKING, MADE, CHANGED, FAILED }

    private val BLOCK_LINE = Regex("""^\s*\^[A-Za-z0-9-]+\s*$""")
    private val BLOCK_END = Regex("""\s+\^[A-Za-z0-9-]+\s*$""")

    /** [md] without Obsidian's block ids (`^hl-…` lines and line ends), which mean nothing on a phone screen. */
    fun clean(md: String): String {
        val lines = md.replace("\r", "").split('\n')
            .filterNot { BLOCK_LINE.matches(it) }
            .map { it.replace(BLOCK_END, "") }
        return lines.joinToString("\n").trim()
    }

    /** The `[!context]` callout of [h] (or its one line in "text" style), cleaned. Empty when it has no context. */
    fun callout(h: Highlight, all: List<Highlight>, style: String = "box"): String =
        clean(HighlightContext.markdown(h, all, if (style == "off") "box" else style))

    /** "#one #two" for [tags], as they are written in the note. */
    fun tagLine(tags: List<String>): String =
        tags.map { it.trim().removePrefix("#").replace(Regex("""\s+"""), "-") }.filter { it.isNotEmpty() }.distinct().joinToString(" ") { "#$it" }

    /** Everything under the quote, as markdown: own note, tags, then the context. Empty when there is nothing. */
    fun body(h: Highlight, all: List<Highlight>, style: String = "box"): String = listOf(
        h.note.trim(),
        tagLine(h.tags),
        callout(h, all, style),
    ).filter { it.isNotEmpty() }.joinToString("\n\n")

    /** "How these fit together" for the whole film, cleaned. Empty when there is none. */
    fun overview(itemId: String, all: List<Highlight>): String = clean(HighlightContext.overviewMarkdown(itemId, all, "box"))

    /** The quote and what is under it, ready to paste anywhere: the words in quote marks, the film, then [body]. */
    fun shareText(h: Highlight, filmLine: String, all: List<Highlight>): String = buildString {
        if (h.text.isNotBlank()) append("\u201C").append(h.text.trim()).append("\u201D")
        if (filmLine.isNotBlank()) { if (isNotEmpty()) append("\n"); append(filmLine) }
        val rest = body(h, all)
        if (rest.isNotEmpty()) { if (isNotEmpty()) append("\n\n"); append(rest) }
    }

    /**
     * The lines around [h] in [cues] (movie time is a cue's start plus [shiftSec]): up to [before] lines before its
     * first line and [after] after its last, the quote's own lines marked. A quote with no known time, or with no
     * line near it, gives nothing.
     */
    fun scene(cues: List<Cue>, h: Highlight, shiftSec: Double = 0.0, before: Int = 3, after: Int = 3): List<SceneLine> {
        if (cues.isEmpty() || h.startSec < 0) return emptyList()
        val eps = 0.05
        val end = maxOf(h.endSec, h.startSec)
        fun at(i: Int) = cues[i].start + shiftSec
        // The quote's lines: those that start inside its time and whose words are in it. A quote's end is its last
        // line's end, or that line's start when its length was not known, so the words decide at the edge.
        val window = cues.indices.filter { at(it) >= h.startSec - eps && at(it) <= end + eps }
        val words = norm(h.text)
        val byWords = if (words.isEmpty()) emptyList() else window.filter { i -> norm(QuoteFinder.lineText(cues, i)).let { it.isNotEmpty() && words.contains(it) } }
        val inside = byWords.ifEmpty { window.filterIndexed { k, i -> k == 0 || at(i) < end - eps } }
        // A moment, or a quote written by hand at a time: the line said then, if any.
        val first: Int = inside.minOrNull() ?: QuoteFinder.lineAt(cues, h.startSec, shiftSec) ?: return emptyList()
        val l: Int = inside.maxOrNull() ?: first
        val from = (first - before).coerceAtLeast(0)
        val to = (l + after).coerceAtMost(cues.lastIndex)
        return (from..to).map { i ->
            SceneLine(at(i), QuoteFinder.lineText(cues, i), i in first..l, at(i) + cues[i].dur)
        }.filter { it.text.isNotEmpty() }
    }

    /**
     * [h] made one line longer or shorter from its [scene]: a tap on the line just before or after it takes that line
     * in (and any between), a tap on its first or last line lets that line go. The words come from the subtitles, as
     * when it was saved. Null when the tap changes nothing, when the quote has one line and that is tapped, or when
     * the quote's words are not the subtitles' (written by hand), so your own words are never replaced.
     */
    fun reshape(scene: List<SceneLine>, h: Highlight, tapped: Int): Highlight? {
        val inside = scene.indices.filter { scene[it].inQuote }
        if (inside.isEmpty() || tapped !in scene.indices) return null
        val now = norm(inside.joinToString(" ") { scene[it].text })
        if (norm(h.text) != now) return null
        var a = inside.first()
        var b = inside.last()
        when {
            tapped < a -> a = tapped
            tapped > b -> b = tapped
            tapped == a && a < b -> a += 1
            tapped == b && a < b -> b -= 1
            else -> return null
        }
        val pick = scene.subList(a, b + 1)
        val text = pick.joinToString(" ") { it.text.removePrefix("-").trim() }.replace(Regex("""\s+"""), " ").trim()
        return h.copy(text = text, startSec = pick.first().atSec, endSec = maxOf(pick.last().endSec, pick.last().atSec))
    }

    /** What a tap on a line of the scene does to the quote, said on the line for screen readers. Null: nothing. */
    fun reshapeLabel(scene: List<SceneLine>, tapped: Int): String? {
        val inside = scene.indices.filter { scene[it].inQuote }
        if (inside.isEmpty() || tapped !in scene.indices) return null
        return when {
            tapped < inside.first() || tapped > inside.last() -> "Add to the quote"
            inside.size > 1 && (tapped == inside.first() || tapped == inside.last()) -> "Take out of the quote"
            else -> null
        }
    }

    /**
     * The stage for one film: [allowed] says AI is set up; [status] is HighlightContext's; [failed] is true when
     * the last context job for it ended in an error.
     */
    fun stage(allowed: Boolean, status: HighlightContext.Status?, failed: Boolean): Stage = when {
        status == HighlightContext.Status.Working -> Stage.WORKING
        !allowed -> Stage.OFF
        failed && status != HighlightContext.Status.Made -> Stage.FAILED
        status == HighlightContext.Status.Made -> Stage.MADE
        status == HighlightContext.Status.Changed -> Stage.CHANGED
        else -> Stage.NONE
    }

    /** The menu label for [stage]: what a tap does. Null when there is nothing to do (no AI, or being made). */
    fun action(stage: Stage): String? = when (stage) {
        Stage.NONE -> "Make context"
        Stage.CHANGED -> "Update context"
        Stage.MADE -> "Make context again"
        Stage.FAILED -> "Try context again"
        Stage.WORKING, Stage.OFF -> null
    }

    /** How many quotes of [quotes] have context, and how many could. Moments and scenes with no words do not count. */
    fun counts(quotes: List<Highlight>): Pair<Int, Int> {
        val words = quotes.filter { it.text.isNotBlank() && !it.picture }
        return words.count { it.about.isNotBlank() } to words.size
    }

    /** One short line on a film's context, for under its name. Empty when there is nothing to say. */
    fun line(stage: Stage, quotes: List<Highlight>): String {
        val (made, all) = counts(quotes)
        return when (stage) {
            Stage.WORKING -> "Making context"
            Stage.FAILED -> "Context did not work"
            Stage.CHANGED -> "Context is out of date"
            else -> if (made == 0) "" else if (made == all) "Context on every quote" else "Context on $made of $all"
        }
    }

    private fun norm(s: String) = s.lowercase().replace('\u2019', '\'').replace(Regex("""[^\p{L}\p{N}'# ]+"""), " ").replace(Regex("""\s+"""), " ").trim()

    /**
     * How well [h] (from the film called [film]) matches [query]: every word must be somewhere in its words, note,
     * tags, context or the film's name. Words in the quote itself count most, then your note and tags, then the
     * context, then the film. Null when a word is missing. An empty query matches everything with 0.
     */
    fun match(query: String, h: Highlight, film: String): Double? {
        val words = norm(query).split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return 0.0
        val text = norm(h.text)
        val mine = norm(h.note + " " + h.tags.joinToString(" ") { "#" + it.removePrefix("#") })
        val about = norm(h.headline + " " + h.about)
        val name = norm(film)
        var score = 0.0
        for (w in words) {
            val bare = w.removePrefix("#")
            score += when {
                Regex("""(^| )${Regex.escape(w)}""").containsMatchIn(text) -> 10.0
                text.contains(w) -> 8.0
                mine.contains(w) || (w.startsWith("#") && mine.contains("#$bare")) -> 6.0
                about.contains(w) -> 3.0
                name.contains(w) -> 2.0
                else -> return null
            }
        }
        // The whole phrase in the quote, as typed, beats the same words apart.
        if (words.size > 1 && text.contains(words.joinToString(" "))) score += 12.0
        return score
    }

    /** [items] (film name, quote) that match [query], best first; for an empty query, all in their order. */
    fun <T> search(query: String, items: List<T>, film: (T) -> String, quote: (T) -> Highlight): List<T> {
        if (query.isBlank()) return items
        return items.mapNotNull { x -> match(query, quote(x), film(x))?.let { x to it } }.sortedByDescending { it.second }.map { it.first }
    }

    /** The next and previous quote ids in film order, for stepping through quotes on the quote page. */
    fun neighbours(quotes: List<Highlight>, id: String): Pair<String?, String?> {
        val order = quotes.filterNot { it.picture && it.text.isBlank() }.sortedBy { quoteOrder(it.startSec) }
        val i = order.indexOfFirst { it.id == id }
        if (i < 0) return null to null
        return order.getOrNull(i - 1)?.id to order.getOrNull(i + 1)?.id
    }
}
