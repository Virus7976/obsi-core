package app.obsi.core.player

/**
 * The player's battery decisions, as plain functions, so they can be tested without a phone.
 *
 * The rule behind all of them: nothing wakes the phone on a clock. Work that belongs to a place in the
 * video (save the place, find the next one, count it watched, loop a part) is handed to the player as a
 * message at that place, so the player wakes the app only then. The on-screen time ticks only while a
 * screen that shows it is on.
 */
object PowerRules {
    /** Something the player does when playback reaches a place. */
    enum class Mark { SAVE, AHEAD, WATCHED, READ, LOOP_END }

    /** The on-screen time ticks this often for a page that follows the spoken word. */
    const val FINE_TICK_MS = 250L

    /** The on-screen time ticks this often for everything else, like a time label or a widget. */
    const val COARSE_TICK_MS = 1_000L

    /** Paused this long with no screen of the app open: the player lets go of the decoder and the notification. */
    const val IDLE_STOP_MS = 10L * 60 * 1000

    /** The share of the length where it counts as watched, so a playlist can drop it. */
    const val WATCHED_AT = 0.95

    /** The share of the length where one read-through is counted. Matches ReadCounter. */
    const val READ_AT = 0.97

    /** Only things longer than this are counted as watched near their end. */
    const val WATCHED_MIN_MS = 60_000L

    /**
     * Where in the video each job runs, in ms of the video, from [posMs]. A place at or before [posMs] means
     * "now". [durMs] at 0 or below means the length is not known yet: only the save is planned.
     * [watched] true: it was already counted as watched, so that job is left out.
     */
    fun marks(
        posMs: Long,
        durMs: Long,
        loop: LoopRange?,
        saveEveryMs: Long,
        aheadMs: Long,
        watched: Boolean,
    ): List<Pair<Mark, Long>> {
        val out = ArrayList<Pair<Mark, Long>>(5)
        val save = posMs.coerceAtLeast(0) + saveEveryMs
        // Past the end the player saves anyway: it ends, pauses or moves on, and each of those saves.
        if (durMs <= 0 || save < durMs) out += Mark.SAVE to save
        if (durMs > 0) {
            out += Mark.AHEAD to (durMs - aheadMs).coerceAtLeast(0)
            out += Mark.READ to (durMs * READ_AT).toLong()
            if (durMs > WATCHED_MIN_MS && !watched) out += Mark.WATCHED to (durMs * WATCHED_AT).toLong()
        }
        if (loop != null) out += Mark.LOOP_END to (loop.end * 1000).toLong()
        return out
    }

    /** True when a planned place is already reached, so the job runs now instead of waiting for the player. */
    fun dueNow(atMs: Long, posMs: Long): Boolean = atMs <= posMs

    /**
     * How often the on-screen time ticks, in ms, or 0 for not at all. It never ticks with the screen off or
     * while nothing moves. [fine] is true while a page follows the spoken word.
     */
    fun tickMs(screenOn: Boolean, playing: Boolean, fine: Boolean): Long = when {
        !screenOn || !playing -> 0L
        fine -> FINE_TICK_MS
        else -> COARSE_TICK_MS
    }

    /**
     * True when the idle timer should run: paused (not just waiting to play), no screen of the app open,
     * something loaded and the player still holding it.
     */
    fun idleStopArmed(playWhenReady: Boolean, seen: Boolean, loaded: Boolean, alreadyStopped: Boolean): Boolean =
        !playWhenReady && !seen && loaded && !alreadyStopped

    /**
     * True when the lock screen player should open: the screen just came on, the phone is locked, sound
     * plays and the lock screen is turned on. Never while the screen is off: opening it then is what made
     * the screen light up again and again.
     */
    fun shouldShowLockScreen(screenOn: Boolean, locked: Boolean, playing: Boolean, enabled: Boolean): Boolean =
        screenOn && locked && playing && enabled

    /**
     * True when the lock button belongs on the media notification: only on a locked phone, and only when the
     * lock screen player is off. With it on, touch protection lives in the lock screen player, so the
     * notification is never drawn again as it locks and unlocks.
     */
    fun notificationLockButton(phoneLocked: Boolean, lockScreenOn: Boolean): Boolean = phoneLocked && !lockScreenOn

    /**
     * True for a copy on the phone. It needs no Wi-Fi, so the player keeps only the processor awake for it,
     * not the Wi-Fi radio as well.
     */
    fun localSource(via: String, url: String?): Boolean =
        via == "saved" || url == null || url.startsWith("file:") || url.startsWith("content:") || url.startsWith("/")
}
