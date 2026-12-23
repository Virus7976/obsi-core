package app.obsi.core.player

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Picking up with context: coming back to a lesson or an episode after a while starts a few seconds
 * before where you stopped, so the sentence you were in makes sense again. Longer away, a little more.
 * Nothing changes for a short pause, or near the very start.
 */
object PickUp {
    private const val MIN = 60_000L
    private const val HOUR = 60 * MIN
    private const val DAY = 24 * HOUR

    /** How many seconds to go back after being away [awayMs]. 0 for a pause under ten minutes. */
    fun rewindSec(awayMs: Long): Double = when {
        awayMs < 10 * MIN -> 0.0
        awayMs < HOUR -> 3.0
        awayMs < DAY -> 8.0
        awayMs < 7 * DAY -> 15.0
        else -> 30.0
    }

    /**
     * Where to start a lesson saved at [positionSec], last heard at [lastAtMs] (0 when never). A place in
     * the first 20 seconds, or one never heard, stays as it is. Never before the start.
     */
    fun startSec(positionSec: Double, lastAtMs: Long, nowMs: Long): Double {
        if (positionSec < 20.0 || lastAtMs <= 0L || nowMs <= lastAtMs) return positionSec
        return (positionSec - rewindSec(nowMs - lastAtMs)).coerceAtLeast(0.0)
    }

    /**
     * The same for a lesson left loaded in the player: paused, then played again much later. Call once
     * from the Application. [enabled] is read each time, so a setting can turn it off.
     */
    fun watch(player: PlayerHost, scope: CoroutineScope, enabled: () -> Boolean = { true }) {
        var pausedId: String? = null
        var pausedAt = 0L
        scope.launch(Dispatchers.Main) {
            player.state.map { it.videoId to it.playing }.distinctUntilChanged().collect { (id, playing) ->
                val now = System.currentTimeMillis()
                if (!playing) {
                    if (id != null) { pausedId = id; pausedAt = now }
                    return@collect
                }
                val back = if (id != null && id == pausedId && pausedAt > 0L) rewindSec(now - pausedAt) else 0.0
                pausedId = null; pausedAt = 0L
                if (back > 0.0 && enabled()) {
                    val at = player.exo.currentPosition / 1000.0
                    if (at >= 20.0) player.seekTo((at - back).coerceAtLeast(0.0))
                }
            }
        }
    }
}
