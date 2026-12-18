package app.obsi.core.player

/** The player's small decisions, as plain functions, so they can be tested without a phone. */
object PlayerRules {
    /** Sleep timer value for "at the end of this one". */
    const val SLEEP_AT_END = -1

    /** A part shorter than this cannot be looped. */
    const val MIN_LOOP_SEC = 1.0

    /** When the sleep timer pauses, in ms: a time, [SLEEP_AT_END] for the end, or 0 for off. */
    fun sleepDeadline(minutes: Int, nowMs: Long): Long = when {
        minutes == SLEEP_AT_END -> SLEEP_AT_END.toLong()
        minutes > 0 -> nowMs + minutes * 60_000L
        else -> 0L
    }

    /** "12:30 left", [endLabel] for the end of this one, or "Off". */
    fun sleepText(at: Long, nowMs: Long, endLabel: String = "End of video"): String = when {
        at == SLEEP_AT_END.toLong() -> endLabel
        at > nowMs -> ((at - nowMs) / 1000).let { "%d:%02d left".format(it / 60, it % 60) }
        else -> "Off"
    }

    /** "1.5x", "2x". */
    fun speedText(s: Float): String = "${s}x".replace(".0x", "x")

    /** A loop from [a] to [b] seconds, or null when it is too short to play. The order you set them in does not matter. */
    fun loopRange(a: Double, b: Double): LoopRange? {
        val lo = minOf(a, b).coerceAtLeast(0.0)
        val hi = maxOf(a, b)
        return if (hi - lo >= MIN_LOOP_SEC) LoopRange(lo, hi) else null
    }

    /** Where to jump while a part loops: back to its start once [pos] reaches its end. Null means play on. */
    fun loopJump(pos: Double, range: LoopRange?): Double? =
        if (range != null && pos >= range.end) range.start else null

    /** True when the next one may wait in the player's list: nothing loops and the timer does not stop at the end. */
    fun mayQueueAhead(looping: Boolean, sleepAt: Long): Boolean = !looping && sleepAt != SLEEP_AT_END.toLong()

    /**
     * The speed a tap on the speed button goes to: the next one in [cycle]. A speed that is not in it,
     * like 2.5x picked in the sheet, goes to the next larger one, and past the largest back to the first.
     */
    fun nextSpeed(now: Float, cycle: List<Float>): Float {
        if (cycle.isEmpty()) return now
        val i = cycle.indexOfFirst { kotlin.math.abs(it - now) < 0.001f }
        if (i >= 0) return cycle[(i + 1) % cycle.size]
        return cycle.filter { it > now }.minOrNull() ?: cycle.first()
    }

    /** True when the place is due to be written again while playing. */
    fun saveDue(nowMs: Long, lastMs: Long, everyMs: Long): Boolean = nowMs - lastMs >= everyMs

    /**
     * True when the link playing now is too old to trust. Network links stop working after a few hours, so a
     * video paused for a long time fails when play is pressed. A file on the phone never goes old.
     */
    fun linkOld(nowMs: Long, linkAtMs: Long, via: String, oldAfterMs: Long): Boolean =
        via != "saved" && linkAtMs > 0 && nowMs - linkAtMs >= oldAfterMs
}

/** A part that plays again and again, in seconds. */
data class LoopRange(val start: Double, val end: Double)
