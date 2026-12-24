package app.obsi.core.time

/**
 * When the running-timer peek slides out of a screen's ⋮ button (ui/TimePeek.kt), with no Android in it.
 *
 * It peeks when a screen opens with something running, when ObsiTime starts, switches or stops, and then every
 * [EVERY_MS] while it runs. It stays [SHOW_MS], then goes back. Never while the screen is [busy] (a menu or the
 * player's controls are open): the peek waits and comes once that ends. With nothing running it may offer a
 * suggestion once ("Track Watching/Veritasium?").
 */
object TimePeekRules {
    const val SHOW_MS = 3_000L
    const val EVERY_MS = 15 * 60_000L

    enum class Why { Open, Change, Stopped, Again, Offer }

    /** "path|start" of what runs, or "" for nothing. */
    fun key(now: TimeNow?): String = now?.let { it.path + "|" + it.startMs } ?: ""

    /**
     * Why to peek now, or null. [seen] is [key] at the last peek on this screen (null: none yet), [lastMs] when it
     * was. [offer] is the screen's suggestion now, [offered] the last one shown.
     */
    fun why(
        on: Boolean,
        now: TimeNow?,
        seen: String?,
        lastMs: Long,
        nowMs: Long,
        busy: Boolean,
        offer: String? = null,
        offered: String? = null,
    ): Why? {
        if (!on || busy) return null
        val k = key(now)
        return when {
            seen == null && now != null -> Why.Open
            seen != null && k != seen -> if (now == null) Why.Stopped else Why.Change
            now != null && nowMs - lastMs >= EVERY_MS -> Why.Again
            now == null && !offer.isNullOrBlank() && offer != offered -> Why.Offer
            else -> null
        }
    }

    /** How long to wait before asking [why] again when nothing changes: until the next 15 minutes are up. */
    fun waitMs(now: TimeNow?, lastMs: Long, nowMs: Long): Long =
        if (now == null) EVERY_MS else (EVERY_MS - (nowMs - lastMs)).coerceIn(1_000L, EVERY_MS)

    /** "19m", "1h 5m", "2h": the short running time for the pill. */
    fun shortText(min: Int): String {
        val m = maxOf(0, min)
        return when {
            m < 60 -> "${m}m"
            m % 60 == 0 -> "${m / 60}h"
            else -> "${m / 60}h ${m % 60}m"
        }
    }

    /** What the pill says: "School · 19m", "Stopped · School", "Track Veritasium?". */
    fun text(why: Why, now: TimeNow?, last: TimeNow?, offer: String?, nowMs: Long): String = when (why) {
        Why.Stopped -> "Stopped" + (last?.let { " · " + TimePaths.leafOf(it.path) } ?: "")
        Why.Offer -> "Track ${TimePaths.leafOf(offer.orEmpty())}?"
        else -> now?.let { TimePaths.leafOf(it.path) + " · " + shortText(((nowMs - it.startMs) / 60_000L).toInt()) }.orEmpty()
    }

    /**
     * True when the pill, [pill] wide, would leave the title beside it (now [titleRoom] wide) less than [minTitle]:
     * then the pill stays in and the ring round ⋮ shows the timer. Unknown room (NaN) is never tight.
     */
    fun tight(titleRoom: Float, pill: Float, minTitle: Float): Boolean = !titleRoom.isNaN() && titleRoom - pill < minTitle
}
