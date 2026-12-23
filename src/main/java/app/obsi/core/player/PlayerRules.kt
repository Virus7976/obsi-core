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

    /** Within this many seconds of a chapter's start, "previous chapter" goes to the one before, not back to this start. */
    const val CHAPTER_GRACE_SEC = 3.0

    /** How far a held skip button jumps when there are no chapters. */
    const val LONG_SKIP_SEC = 30.0

    /**
     * Where holding a skip button goes, from [pos]. [dir] -1 is back, +1 forward. With chapters ([starts], in any
     * order): the next chapter, or this chapter's start (the one before, when [pos] is within a few seconds of it).
     * With none, or past the last chapter going forward: [LONG_SKIP_SEC] that way. Never before 0 or past [duration]
     * (when it is known).
     */
    fun chapterJump(pos: Double, starts: List<Double>, dir: Int, duration: Double = 0.0): Double {
        val s = starts.filter { it >= 0.0 }.distinct().sorted()
        val target = if (dir < 0) {
            s.lastOrNull { it < pos - CHAPTER_GRACE_SEC } ?: if (s.isEmpty()) pos - LONG_SKIP_SEC else 0.0
        } else {
            s.firstOrNull { it > pos + 0.5 } ?: (pos + LONG_SKIP_SEC)
        }
        val top = if (duration > 0.0) duration else Double.MAX_VALUE
        return target.coerceIn(0.0, top)
    }

    /** The speed while the picture is held down: 2x, or one step past it when it already plays at 2x or more. */
    fun holdSpeed(now: Float): Float = if (now < 2f) 2f else minOf(now + 1f, 4f)

    /**
     * How fast a drag on a seek bar moves the place, by how far the finger has slid away from the bar ([awayPx],
     * up or down) in steps of [stepPx]: full speed on the bar, then half, a quarter, an eighth. Like a phone's music
     * app: slide off the bar for a fine seek.
     */
    fun scrubRate(awayPx: Float, stepPx: Float): Float {
        if (stepPx <= 0f) return 1f
        val steps = (kotlin.math.abs(awayPx) / stepPx).toInt().coerceIn(0, 3)
        return 1f / (1 shl steps)
    }

    /**
     * Which way a drag on the small player bar goes once let go, past [line] px: +1 forward and -1 back (a drag to
     * the right goes forward, mirrored in right-to-left layouts), 2 pulled down (open the player), -2 pushed up
     * (close the controls), 0 nothing. The longer direction wins.
     */
    fun barSwipe(dx: Float, dy: Float, line: Float, rtl: Boolean = false): Int {
        if (line <= 0f) return 0
        val ax = kotlin.math.abs(dx)
        val ay = kotlin.math.abs(dy)
        return when {
            ax >= ay && ax >= line -> if ((dx > 0f) != rtl) 1 else -1
            ay > ax && ay >= line -> if (dy > 0f) 2 else -2
            else -> 0
        }
    }

    /** A short name for a fine seek rate, shown on the seek card; null at full speed. */
    fun scrubText(rate: Float): String? = when {
        rate >= 1f -> null
        rate >= 0.5f -> "Half speed seek"
        rate >= 0.25f -> "Quarter speed seek"
        else -> "Fine seek"
    }
}

/** A part that plays again and again, in seconds. */
data class LoopRange(val start: Double, val end: Double)
