package app.obsi.core.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * A thin ring round a button that already exists (most often ⋮), so work going on shows on the control that owns
 * it, not as one more pill on the page. [progress] 0..1 fills the ring clockwise from the top; null draws it whole.
 * [visible] false: just [content]. The ring fades in and out; the fill moves smoothly between steps.
 */
@Composable
fun StateRing(
    visible: Boolean,
    progress: Float?,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
    diameter: Dp = 34.dp,
    content: @Composable () -> Unit,
) {
    val sweep by animateFloatAsState((progress ?: 1f).coerceIn(0f, 1f), tween(400), label = "ring")
    Box(modifier, contentAlignment = Alignment.Center) {
        content()
        AnimatedVisibility(visible, enter = fadeIn(), exit = fadeOut()) {
            Canvas(Modifier.size(diameter)) {
                val w = 2.dp.toPx()
                // A faint track so a ring that has just started still reads as a ring.
                drawArc(color.copy(alpha = 0.18f), 0f, 360f, false, style = Stroke(w))
                drawArc(color, -90f, 360f * sweep, false, style = Stroke(w, cap = StrokeCap.Round))
            }
        }
    }
}
