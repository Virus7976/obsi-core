package app.obsi.core.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.LayoutDirection

/**
 * A wide tonal button that shows its own work: while [working], the part done fills it from the start edge
 * and a second tap does nothing. The pill form of [StateRing], for a button with a label. [progress] 0..1, or
 * null when the amount is not known yet (a faint whole fill). [workingSaid] is what a screen reader hears
 * while it works, like "Saving audio"; the percent is added to it.
 */
@Composable
fun FillButton(
    onClick: () -> Unit,
    working: Boolean,
    progress: Float?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    workingSaid: String = "Working",
    content: @Composable RowScope.() -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val done by animateFloatAsState(if (working) (progress ?: 1f).coerceIn(0f, 1f) else 0f, tween(400), label = "fill")
    val base = if (enabled || working) scheme.secondaryContainer else scheme.onSurface.copy(alpha = 0.12f)
    val fill = scheme.primary.copy(alpha = if (progress == null) 0.14f else 0.3f)
    FilledTonalButton(
        onClick = onClick,
        enabled = enabled && !working,
        shape = CircleShape,
        // The button's own colour is drawn below, so the fill can sit between it and the label.
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = Color.Transparent,
            disabledContainerColor = Color.Transparent,
            disabledContentColor = if (working) scheme.onSecondaryContainer else scheme.onSurface.copy(alpha = 0.38f),
        ),
        modifier = modifier
            .clip(CircleShape)
            .drawBehind {
                drawRect(base)
                if (working && done > 0f) {
                    val w = size.width * done
                    val x = if (layoutDirection == LayoutDirection.Rtl) size.width - w else 0f
                    drawRect(fill, Offset(x, 0f), Size(w, size.height))
                }
            }
            .semantics {
                if (working) stateDescription = if (progress == null) workingSaid else "$workingSaid, ${(progress * 100).toInt()}%"
            },
        content = content,
    )
}
