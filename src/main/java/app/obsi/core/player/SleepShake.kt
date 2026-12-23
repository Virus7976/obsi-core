package app.obsi.core.player

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * The sleep timer of the video and sound player, made kind to someone falling asleep:
 * - the sound fades out over the last [FADE_MS] instead of stopping dead;
 * - a firm shake while it runs starts the same time again, with two short buzzes to say so;
 * - for a few minutes after it stopped, a shake plays again with the same time.
 * The shake sensor is on only while a timer runs or just after, so it costs nothing the rest of the time.
 */
object SleepShake {
    const val FADE_MS = 20_000L
    /** How long after the timer stopped a shake still plays again. */
    const val AFTER_STOP_MS = 5 * 60_000L

    /** The player's volume [leftMs] before the timer stops: 1 until the fade starts, then down to 0. */
    fun fadeVolume(leftMs: Long): Float = when {
        leftMs >= FADE_MS -> 1f
        leftMs <= 0L -> 0f
        else -> (leftMs.toFloat() / FADE_MS).let { it * it }.coerceIn(0f, 1f)
    }

    /** True when the timer went to 0 because its time ran out, not because you turned it off. */
    fun ranOut(deadline: Long, nowMs: Long): Boolean = deadline > 0L && nowMs >= deadline - 1_500L

    private var started = false

    /** Call once from the Application, after the player exists. */
    fun watch(context: Context, player: PlayerHost, scope: CoroutineScope) {
        if (started) return
        started = true
        val app = context.applicationContext
        var lastMinutes = 0
        var lastDeadline = 0L
        var stoppedAt = 0L
        var fade: Job? = null
        var offLater: Job? = null

        fun restoreVolume() { if (player.exo.volume != 1f) player.exo.volume = 1f }

        val sensor = ShakeSensor(app) {
            scope.launch(Dispatchers.Main) {
                val now = System.currentTimeMillis()
                val running = player.sleepAt.value > 0L
                when {
                    running && lastMinutes > 0 -> { player.setSleep(lastMinutes); restoreVolume() }
                    !running && lastMinutes > 0 && stoppedAt > 0L && now - stoppedAt < AFTER_STOP_MS -> {
                        restoreVolume()
                        player.setSleep(lastMinutes)
                        player.play()
                    }
                    else -> return@launch
                }
                buzz(app)
            }
        }

        scope.launch(Dispatchers.Main) {
            combine(player.sleepAt, player.sleepMinutes) { at, m -> at to m }.distinctUntilChanged().collect { (at, minutes) ->
                fade?.cancel(); fade = null
                val now = System.currentTimeMillis()
                if (at > 0L && minutes > 0) {
                    // A timer in minutes: watch for shakes and fade out at the end.
                    offLater?.cancel(); offLater = null
                    lastMinutes = minutes; lastDeadline = at; stoppedAt = 0L
                    restoreVolume()
                    sensor.start()
                    fade = launch {
                        delay((at - FADE_MS - System.currentTimeMillis()).coerceAtLeast(0L))
                        while (isActive) {
                            val left = at - System.currentTimeMillis()
                            player.exo.volume = fadeVolume(left)
                            if (left <= 0L) break
                            delay(250)
                        }
                    }
                } else if (lastDeadline > 0L) {
                    // Only the change from a running timer counts: the player clears the time and the minutes
                    // one after the other, and the second must not undo what the first decided.
                    val ran = at == 0L && ranOut(lastDeadline, now)
                    lastDeadline = 0L
                    // The player is paused now: put the volume back, so the next play is not silent.
                    delay(300)
                    restoreVolume()
                    if (ran && lastMinutes > 0) {
                        stoppedAt = now
                        offLater?.cancel()
                        offLater = launch { delay(AFTER_STOP_MS); sensor.stop(); stoppedAt = 0L }
                    } else {
                        stoppedAt = 0L
                        if (at == 0L) lastMinutes = 0
                        sensor.stop()
                    }
                }
            }
        }
        // Played again by hand while it faded or after it stopped: full volume.
        scope.launch(Dispatchers.Main) {
            player.state.collect { s -> if (s.playing && player.sleepAt.value <= 0L && player.exo.volume != 1f) restoreVolume() }
        }
    }

    private fun buzz(context: Context) = runCatching {
        val vib = if (android.os.Build.VERSION.SDK_INT >= 31)
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as android.os.VibratorManager).defaultVibrator
        else @Suppress("DEPRECATION") (context.getSystemService(Context.VIBRATOR_SERVICE) as android.os.Vibrator)
        vib.vibrate(android.os.VibrationEffect.createWaveform(longArrayOf(0, 60, 120, 60), -1))
    }
}

/**
 * A firm shake: two strong moves within a second. One bump, like turning over in bed, is not enough.
 * Start it only while it is needed.
 */
class ShakeSensor(context: Context, private val onShake: () -> Unit) : android.hardware.SensorEventListener {
    private val sm = context.getSystemService(Context.SENSOR_SERVICE) as android.hardware.SensorManager
    private var on = false
    private var lastPeak = 0L
    private var lastShake = 0L
    private var settled = true

    fun start() {
        if (on) return
        val acc = sm.getDefaultSensor(android.hardware.Sensor.TYPE_ACCELEROMETER) ?: return
        // Handed over in batches, so the main processor can sleep between them. The moves are timed by the
        // sensor's own clock, since a batch arrives all at once.
        on = sm.registerListener(this, acc, 40_000, 400_000)
    }

    fun stop() {
        if (!on) return
        sm.unregisterListener(this)
        on = false
    }

    override fun onSensorChanged(e: android.hardware.SensorEvent) {
        val (x, y, z) = Triple(e.values[0], e.values[1], e.values[2])
        val g = kotlin.math.sqrt(x * x + y * y + z * z) / android.hardware.SensorManager.GRAVITY_EARTH
        if (g < 1.6f) { settled = true; return }
        if (g < 2.4f || !settled) return
        settled = false
        val now = e.timestamp / 1_000_000
        if (now - lastShake < 2_500) return
        if (now - lastPeak in 100..1_000) { lastShake = now; lastPeak = 0; onShake() }
        else lastPeak = now
    }

    override fun onAccuracyChanged(s: android.hardware.Sensor?, accuracy: Int) {}
}
