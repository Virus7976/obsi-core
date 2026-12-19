package app.obsi.core.movie

import app.obsi.core.data.Cue
import app.obsi.core.data.Highlight
import app.obsi.core.data.MusicCues

/** The rules of the live words page, kept apart from the screen so they can be tested. */
object LiveWords {
    /** The subtitle line a word at movie time [t] belongs to, as an index into [cues]. Null before the first line. */
    fun cueAt(cues: List<Cue>, t: Double, shiftSec: Double): Int? =
        cues.indexOfLast { it.start + shiftSec <= t + 0.01 }.takeIf { it >= 0 }

    /** The saved quote over movie time [t]: the shortest, when quotes sit inside each other. */
    fun quoteAt(quotes: List<Highlight>, t: Double): Highlight? =
        quotes.filter { !it.picture && t >= it.startSec - 0.01 && t < it.endSec - 0.01 }.minByOrNull { it.endSec - it.startSec }

    /** A line of a film, ready to save: one line, no song marks. */
    fun cleanLine(text: String): String =
        text.filterNot(MusicCues::isNote).replace(Regex("\\s+"), " ").trim().removePrefix("-").trim()

    /** One line of the preview: its text, whether it is being said now, and whether it is sung. */
    data class Line(val text: String, val now: Boolean, val sung: Boolean)

    /**
     * The few lines around movie time [pos], for a glance at the words without opening them: [before] lines
     * before the current one and [after] after it. Empty when the place is not known or no line is near.
     */
    fun around(cues: List<Cue>, pos: Double, shiftSec: Double, before: Int = 1, after: Int = 1): List<Line> {
        if (pos < 0 || cues.isEmpty()) return emptyList()
        val i = cues.indexOfLast { it.start + shiftSec <= pos }
        if (i < 0) return cues.take(after + 1).map { Line(cleanLine(it.text), false, MusicCues.hasNote(it.text)) }.filter { it.text.isNotEmpty() }
        val end = cues[i].start + shiftSec + cues[i].dur
        // A long silence: show what was said last, but nothing is lit.
        if (pos - end > QuoteFinder.GAP * 6) return emptyList()
        val saying = pos <= end + 0.5
        return ((i - before).coerceAtLeast(0)..(i + after).coerceAtMost(cues.lastIndex)).map { k ->
            Line(cleanLine(cues[k].text), k == i && saying, MusicCues.hasNote(cues[k].text))
        }.filter { it.text.isNotEmpty() }
    }

    /** What stops the page following the movie, worst first. */
    enum class Problem { NO_ACCESS, PLAYER_GONE, NOT_LINED_UP, NONE }

    /**
     * Why the page cannot follow the movie right now. [phone]: it follows another app's player, which
     * needs Notification access and the player still open. Otherwise it runs its own clock.
     */
    fun problem(phone: Boolean, access: Boolean, playerKnown: Boolean, playerAlive: Boolean, clockKnown: Boolean): Problem = when {
        phone && !access -> Problem.NO_ACCESS
        phone && playerKnown && !playerAlive -> Problem.PLAYER_GONE
        !clockKnown -> Problem.NOT_LINED_UP
        else -> Problem.NONE
    }
}

/**
 * When the page follows the movie and when it stays where you put it. Scrolling by hand pauses following;
 * Back to now shows while the line being said is out of sight; following comes back by itself once that
 * line is in easy view again and you have let go of the page for a moment.
 */
object LiveFollow {
    /** How long the page must be left alone before following comes back by itself. */
    const val SETTLE_MS = 4000L

    /** Back to now is offered: following paused, there is a line now, it is out of sight, and you are not marking words. */
    fun offerBackToNow(away: Boolean, hasNow: Boolean, nowInSight: Boolean, busy: Boolean): Boolean =
        away && hasNow && !nowInSight && !busy

    /** Following comes back by itself: the line now sits in easy view and the page was left alone long enough. */
    fun resumes(away: Boolean, nowComfortable: Boolean, sinceTouchMs: Long, busy: Boolean): Boolean =
        away && nowComfortable && !busy && sinceTouchMs >= SETTLE_MS
}
