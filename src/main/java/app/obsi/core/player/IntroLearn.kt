package app.obsi.core.player

import kotlinx.serialization.Serializable

/** You jumped past the start of [videoId] (by [channel]) to [toSec], at [at] (clock ms). */
@Serializable
data class IntroSeen(val channel: String, val videoId: String, val toSec: Double, val at: Long)

/** The first [sec] seconds of every video by [channel] are skipped. [undos]: times you played it anyway since. */
@Serializable
data class IntroRule(val channel: String, val sec: Double, val since: Long = 0L, val undos: Int = 0)

/** What was learned: the last jumps past a start, the rules you said yes to, and channels you said no to. */
@Serializable
data class IntroBook(
    val seen: List<IntroSeen> = emptyList(),
    val rules: List<IntroRule> = emptyList(),
    val declined: List<String> = emptyList(),
)

/**
 * Skip intros, learned. Nothing is set up by hand: when you jump past the start of two videos from the same
 * channel to about the same second, the app offers once to skip that much on that channel from now on. A skip
 * shows a notice with Undo (as Skip sponsors does). Undo twice and the rule goes away by itself, since the
 * channel's intros clearly changed.
 */
object IntroLearn {
    /** A jump counts only from this close to the start... */
    const val FROM_MAX_SEC = 6.0
    /** ...to somewhere in this window. Further than 3 minutes is not an intro. */
    const val TO_MIN_SEC = 8.0
    const val TO_MAX_SEC = 180.0
    /** And only within this long after the video started playing. */
    const val WINDOW_MS = 90_000L
    /** Two jumps this close count as the same intro. */
    const val NEAR_SEC = 8.0
    /** How many jumps are remembered, across all channels. */
    const val KEEP = 60
    /** Undo this many times and the rule is dropped. */
    const val UNDOS_TO_DROP = 2
    /** The kind skipped parts carry, so a notice can say "Skipped the intro". */
    const val KIND = "intro"

    /** True when a jump from [fromSec] to [toSec], [sinceStartMs] after the video started, looks like skipping an intro. */
    fun looksLikeIntroSkip(fromSec: Double, toSec: Double, sinceStartMs: Long): Boolean =
        fromSec in 0.0..FROM_MAX_SEC && toSec in TO_MIN_SEC..TO_MAX_SEC && toSec - fromSec >= 6.0 && sinceStartMs in 0..WINDOW_MS

    /** Remembers [s]. A second jump in the same video replaces the first, so one video never counts twice. */
    fun record(book: IntroBook, s: IntroSeen): IntroBook {
        if (s.channel.isBlank()) return book
        val seen = (book.seen.filterNot { it.videoId == s.videoId } + s).takeLast(KEEP)
        return book.copy(seen = seen)
    }

    fun ruleFor(book: IntroBook, channel: String): IntroRule? =
        if (channel.isBlank()) null else book.rules.firstOrNull { it.channel.equals(channel, ignoreCase = true) }

    /**
     * The seconds to offer to skip on [channel], or null. Two of its last three jumps (in different videos) must
     * land within [NEAR_SEC] of each other. The earlier of them is offered, so the skip never eats what you wanted.
     */
    fun suggestion(book: IntroBook, channel: String): Double? {
        if (channel.isBlank() || ruleFor(book, channel) != null) return null
        if (book.declined.any { it.equals(channel, ignoreCase = true) }) return null
        val last = book.seen.filter { it.channel.equals(channel, ignoreCase = true) }.takeLast(3)
        if (last.size < 2) return null
        var best: Double? = null
        for (i in last.indices) for (j in i + 1 until last.size) {
            val a = last[i]; val b = last[j]
            if (a.videoId == b.videoId || kotlin.math.abs(a.toSec - b.toSec) > NEAR_SEC) continue
            val m = minOf(a.toSec, b.toSec)
            best = best?.let { minOf(it, m) } ?: m
        }
        return best?.let { Math.round(it).toDouble() }
    }

    fun accept(book: IntroBook, channel: String, sec: Double, now: Long): IntroBook =
        book.copy(rules = book.rules.filterNot { it.channel.equals(channel, true) } + IntroRule(channel, sec, now))

    fun decline(book: IntroBook, channel: String): IntroBook =
        book.copy(declined = (book.declined.filterNot { it.equals(channel, true) } + channel).takeLast(KEEP))

    fun remove(book: IntroBook, channel: String): IntroBook =
        book.copy(rules = book.rules.filterNot { it.channel.equals(channel, true) }, seen = book.seen.filterNot { it.channel.equals(channel, true) })

    /** Puts [rule] back as it was, for Undo. */
    fun restore(book: IntroBook, rule: IntroRule): IntroBook =
        book.copy(rules = book.rules.filterNot { it.channel.equals(rule.channel, true) } + rule)

    /** You played the intro anyway. Gives the new book and true when that dropped the rule. */
    fun undone(book: IntroBook, channel: String): Pair<IntroBook, Boolean> {
        val r = ruleFor(book, channel) ?: return book to false
        if (r.undos + 1 >= UNDOS_TO_DROP) return remove(book, channel) to true
        return book.copy(rules = book.rules.map { if (it === r) it.copy(undos = it.undos + 1) else it }) to false
    }

    /** The part to skip for [rule]: from the very start to its second. Shorter than the video, always. */
    fun part(rule: IntroRule, durationSec: Double = 0.0): SkipPart? {
        val end = if (durationSec > 0) minOf(rule.sec, durationSec - 5) else rule.sec
        return if (end >= TO_MIN_SEC) SkipPart(0.0, end, KIND) else null
    }

    /** "0:32": a short time for the offer and the settings list. */
    fun time(sec: Double): String { val s = sec.toInt().coerceAtLeast(0); return "${s / 60}:${"%02d".format(s % 60)}" }
}
