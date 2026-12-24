package app.obsi.core.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * A way back to a place: "Back to now", "Back to 0:42", "Back to where you were, 34%". [icon] is drawn in the
 * readout; [go] does the jump. Shown by [BackToReadout] on the time or progress text that owns the place,
 * never as its own pill. ([CornerBadge] is kept only for ObsiTime's own copy of core; the apps no longer use it.)
 */
class BackTo(val label: String, val icon: ImageVector, val go: () -> Unit)

/**
 * A small accent disc with an icon, sitting on [corner] of a control that already exists (play, a progress
 * button), for one action that belongs to that control. It grows out of the corner and shrinks back into it, so
 * it reads as part of the control, not as one more thing on the page. Its own tap does [back]'s jump; the
 * control under it keeps its own tap. The touch area is 36dp, larger than the 22dp disc you see.
 * [back] null: just [content]. TalkBack reads the badge as a button named by [BackTo.label].
 */
@Composable
fun CornerBadge(
    back: BackTo?,
    modifier: Modifier = Modifier,
    corner: Alignment = Alignment.TopEnd,
    /** How far the disc's centre sits out past the corner of [content]. 0 centres it on the corner; below 0 moves it in. */
    out: Dp = 0.dp,
    content: @Composable () -> Unit,
) {
    // The last one stays through the exit animation, so the badge does not empty as it shrinks.
    var last by remember { mutableStateOf(back) }
    if (back != null) last = back
    val (dx, dy, origin) = when (corner) {
        Alignment.TopStart -> Triple(-1, -1, TransformOrigin(0f, 0f))
        Alignment.BottomStart -> Triple(-1, 1, TransformOrigin(0f, 1f))
        Alignment.BottomEnd -> Triple(1, 1, TransformOrigin(1f, 1f))
        else -> Triple(1, -1, TransformOrigin(1f, 0f))
    }
    // Aligned to the corner, the 36dp touch box's centre is 18dp inside it; this moves the centre to [out] past it.
    val shift = 18.dp + out
    Box(modifier) {
        content()
        AnimatedVisibility(
            visible = back != null,
            modifier = Modifier.align(corner).offset(x = shift * dx, y = shift * dy),
            enter = fadeIn() + scaleIn(spring(0.7f, 600f), initialScale = 0.3f, transformOrigin = origin),
            exit = fadeOut() + scaleOut(targetScale = 0.3f, transformOrigin = origin),
        ) {
            val b = last ?: return@AnimatedVisibility
            val scheme = MaterialTheme.colorScheme
            Box(
                Modifier.size(36.dp)
                    .clickable(role = Role.Button, onClickLabel = b.label) { b.go() }
                    .semantics { contentDescription = b.label },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.size(22.dp).clip(CircleShape).background(scheme.primary),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(b.icon, null, Modifier.size(14.dp), tint = scheme.onPrimary)
                }
            }
        }
    }
}
