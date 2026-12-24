package app.obsi.core.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified

/**
 * A time or progress readout that turns into its own way back. With [back] null it is just [normal] (the
 * readout as it always looks). With a [BackTo] the readout itself becomes an accent "⌖ Back to now": the
 * BackTo's icon at text size and its label, and a tap on it does the jump. It changes out of the readout and
 * back into it with a quick fade and a slight grow from [alignment], never a bounce, so nothing overshoots.
 *
 * Nothing floats over another control: the way back takes the place of the text that already says where you are.
 * TalkBack reads it as a button named by [BackTo.label]. [minTouch] makes it that tall where the layout has the
 * room; 0 keeps the readout's own height (the phone still widens the touch area of a small target).
 * [padding] sits inside the tap area, so a readout that had padding keeps its size and gets it as touch area.
 */
@Composable
fun BackToReadout(
    back: BackTo?,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    color: Color = MaterialTheme.colorScheme.primary,
    alignment: Alignment = Alignment.CenterStart,
    minTouch: Dp = 48.dp,
    padding: PaddingValues = PaddingValues(0.dp),
    normal: @Composable () -> Unit,
) {
    val origin = when (alignment) {
        Alignment.CenterEnd, Alignment.TopEnd, Alignment.BottomEnd -> TransformOrigin(1f, 0.5f)
        Alignment.Center, Alignment.TopCenter, Alignment.BottomCenter -> TransformOrigin(0.5f, 0.5f)
        else -> TransformOrigin(0f, 0.5f)
    }
    AnimatedContent(
        targetState = back,
        modifier = modifier,
        transitionSpec = {
            (fadeIn(tween(160, delayMillis = 40)) + scaleIn(tween(200), initialScale = 0.92f, transformOrigin = origin))
                .togetherWith(fadeOut(tween(100)) + scaleOut(tween(140), targetScale = 0.92f, transformOrigin = origin))
                .using(SizeTransform(clip = false) { _, _ -> tween(200) })
        },
        contentAlignment = alignment,
        // A BackTo is made new on every pass; only a new label is a real change.
        contentKey = { it?.label },
        label = "backToReadout",
    ) { b ->
        if (b == null) {
            normal()
            return@AnimatedContent
        }
        val iconSize = with(LocalDensity.current) { if (style.fontSize.isSpecified) (style.fontSize * 1.15f).toDp() else 16.dp }
        Row(
            Modifier.clip(RoundedCornerShape(50))
                .clickable(role = Role.Button, onClickLabel = b.label) { b.go() }
                .heightIn(min = minTouch)
                .padding(padding),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(b.icon, null, Modifier.size(iconSize), tint = color)
            Spacer(Modifier.width(4.dp))
            Text(b.label, style = style, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
