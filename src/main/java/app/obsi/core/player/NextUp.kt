package app.obsi.core.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PauseCircle
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.obsi.core.ui.reduceMotion

/**
 * "Next lesson in 5": the last seconds of what plays, counted down on a card, so the next one never starts
 * by surprise. A tap stops it: what plays now stops at its end (the sleep timer's "end of this one"), and the
 * card says so, with Go on to take that back. Nothing in the player changes: the next one still waits in the
 * player's own list, so with the app closed it goes on by itself as before.
 */
object NextUp {
    /** The countdown shows in the last this many seconds of real time. */
    const val WINDOW_SEC = 5

    /**
     * Seconds of real time left in what plays: at 2x, 10 seconds of lesson are 5 seconds. Null when the
     * length is not known yet.
     */
    fun secondsLeft(positionSec: Double, durationSec: Double, speed: Float): Int? {
        if (durationSec <= 0 || positionSec < 0) return null
        val left = (durationSec - positionSec).coerceAtLeast(0.0) / speed.coerceAtLeast(0.1f)
        return kotlin.math.ceil(left).toInt()
    }

    /**
     * True when the card should show: playing, near the end, and a short thing does not count (a lesson under
     * 20 seconds would show its countdown the whole time).
     */
    fun showing(playing: Boolean, left: Int?, durationSec: Double, window: Int = WINDOW_SEC): Boolean =
        playing && left != null && left in 1..window && durationSec >= 20

    /** The card's words: "Next lesson in 4", "Next episode in 1". */
    fun countWords(noun: String, left: Int): String = "Next $noun in ${left.coerceAtLeast(1)}"

    /** True when what plays now is set to stop at its end: the card's "stopped" look. */
    fun stopped(sleepAt: Long): Boolean = sleepAt == PlayerRules.SLEEP_AT_END.toLong()
}

/**
 * The countdown card. [left] is seconds to go, [title] what comes next, [noun] "lesson" or "episode".
 * [stopped]: what plays now will stop at its end; tapping again ([onGoOn]) lets it go on.
 * The ring round the play mark drains with the seconds; with Remove animations on it steps once a second.
 */
@Composable
fun NextUpCard(
    left: Int,
    title: String,
    noun: String,
    stopped: Boolean,
    onStop: () -> Unit,
    onGoOn: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val still = reduceMotion()
    val target = (left.coerceIn(0, NextUp.WINDOW_SEC) - 1).coerceAtLeast(0) / NextUp.WINDOW_SEC.toFloat()
    // The ring heads for the next second's place over one second, so it drains smoothly rather than ticking.
    val ring by animateFloatAsState(if (stopped) 0f else target, if (still) tween(0) else tween(1000), label = "nextUpRing")
    Surface(
        onClick = { if (stopped) onGoOn() else onStop() },
        shape = RoundedCornerShape(20.dp),
        color = if (stopped) scheme.surfaceContainerHigh else scheme.primaryContainer,
        modifier = modifier.semantics {
            liveRegion = LiveRegionMode.Polite
            stateDescription = if (stopped) "Stops after this $noun. Tap to go on." else "${NextUp.countWords(noun, left)}. Tap to stop after this $noun."
        },
    ) {
        Row(Modifier.padding(start = 12.dp, end = 8.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            val fg = if (stopped) scheme.onSurfaceVariant else scheme.onPrimaryContainer
            Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                val track = fg.copy(alpha = 0.2f)
                Canvas(Modifier.size(36.dp)) {
                    val w = 3.dp.toPx()
                    val arc = Size(size.width - w, size.height - w)
                    drawArc(track, 0f, 360f, false, Offset(w / 2, w / 2), arc, style = Stroke(w))
                    if (ring > 0f) drawArc(fg, -90f, 360f * ring, false, Offset(w / 2, w / 2), arc, style = Stroke(w, cap = StrokeCap.Round))
                }
                Icon(if (stopped) Icons.Rounded.PauseCircle else Icons.Rounded.PlayArrow, null, Modifier.size(20.dp), tint = fg)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    if (stopped) "Stops after this $noun" else NextUp.countWords(noun, left),
                    style = MaterialTheme.typography.labelMedium, color = fg.copy(alpha = 0.8f),
                )
                Text(title, style = MaterialTheme.typography.titleSmall, color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            TextButton(onClick = { if (stopped) onGoOn() else onStop() }) {
                Text(if (stopped) "Go on" else "Stop", color = fg)
            }
        }
    }
}
