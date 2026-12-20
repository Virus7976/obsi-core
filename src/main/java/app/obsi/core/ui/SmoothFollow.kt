package app.obsi.core.ui

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * How a page that follows the voice or the movie moves: like a teleprompter. The line being said eases
 * into a fixed reading place, about a third of the way down, in one smooth motion. A new line while it
 * still moves bends the same motion towards the new place, it never starts again from a stop, so the page
 * glides instead of jumping line by line.
 *
 * Plain maths, no Android, so it is unit tested. [TranscriptView] runs it once per screen frame.
 */
object SmoothFollow {
    /** Where the line being said sits: this share of the way down the page. */
    const val READ_AT = 0.33f

    /** How quick the page is, in 1/s. At 5.5 a move of a line or two settles in about a second. */
    const val OMEGA = 5.5

    /** A place more than this many screens away is a jump (a seek far off): it is shown at once, not glided to. */
    const val FAR_SCREENS = 2.0f

    /** Where the page should be scrolled so a line whose top is [lineTop] sits at [readAt]. Kept inside the page. */
    fun target(lineTop: Int, viewHeight: Int, maxScroll: Int, readAt: Float = READ_AT): Int =
        (lineTop - viewHeight * readAt).roundToInt().coerceIn(0, maxScroll.coerceAtLeast(0))

    /** True when the page is so far from [target] that gliding there would race past pages of text. */
    fun far(current: Int, target: Int, viewHeight: Int): Boolean =
        viewHeight > 0 && abs(target - current) > viewHeight * FAR_SCREENS

    /** Where the page is, in pixels, and how fast it moves, in pixels a second. */
    data class Motion(val pos: Double, val vel: Double = 0.0)

    /**
     * The page [dtSec] later, pulled towards [target] by a critically damped spring: the quickest smooth
     * way there that never overshoots from rest. Worked out exactly, so it is the same at 60 or 120 frames a
     * second, and a long frame never makes it jump past. The speed carries over when the target moves.
     */
    fun step(m: Motion, target: Double, dtSec: Double, omega: Double = OMEGA): Motion {
        val dt = dtSec.coerceIn(0.0, 0.25)
        if (dt == 0.0) return m
        val d = m.pos - target
        val k = m.vel + omega * d
        val e = exp(-omega * dt)
        return Motion(target + (d + k * dt) * e, (m.vel - omega * k * dt) * e)
    }

    /** Close enough to stop: under half a pixel away and barely moving. */
    fun settled(m: Motion, target: Double): Boolean = abs(m.pos - target) < 0.5 && abs(m.vel) < 4.0
}
