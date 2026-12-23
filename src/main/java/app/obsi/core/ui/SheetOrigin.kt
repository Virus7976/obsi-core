package app.obsi.core.ui

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned

/**
 * Where a sheet comes from: the button that opened it. Put [sheetOrigin] on the button and pass this to
 * [SmoothSheet], and the sheet grows out of that button and goes back into it.
 */
@Stable
class SheetOrigin {
    /** The button's bounds in window pixels. Null until it has been laid out. */
    var bounds by mutableStateOf<Rect?>(null)
}

@Composable
fun rememberSheetOrigin(): SheetOrigin = remember { SheetOrigin() }

/** Remembers where this button is, so a sheet it opens can grow out of it. */
fun Modifier.sheetOrigin(origin: SheetOrigin): Modifier = this.onGloballyPositioned { origin.bounds = it.boundsInWindow() }

/**
 * The origin for a [SmoothSheet] opened inside this, for sheets whose own code takes no origin. A sheet uses it
 * for itself only: the sheets it opens in turn start plain again.
 */
val LocalSheetOrigin = compositionLocalOf<SheetOrigin?> { null }

/** The update sheet opens by itself, so it grows out of the Settings button on Home, where the update dot shows. */
val UpdateSheetOrigin = SheetOrigin()

/**
 * The reader's ⋮ button that was tapped last ([app.obsi.core.player.ReaderHeader] sets it). A sheet opened from the
 * reader's menu, like Save and share, grows out of it and goes back into it, without the app passing anything.
 */
val ReaderMenuOrigin = SheetOrigin()

/**
 * The sheet's content grows in from [origin] (scale from 0.85 and a fade), pivoted on the button's centre across
 * the sheet's top edge, and shrinks back the same way as the sheet closes. It changes only how it is drawn, so
 * swiping and the keyboard work as before.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Modifier.growFrom(origin: SheetOrigin, sheetState: SheetState): Modifier {
    val open = sheetState.targetValue != SheetValue.Hidden
    val t by animateFloatAsState(
        if (open) 1f else 0f,
        spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow),
        label = "grow",
    )
    var left by remember { mutableFloatStateOf(0f) }
    var width by remember { mutableFloatStateOf(0f) }
    return this
        .onGloballyPositioned { val b = it.boundsInWindow(); left = b.left; width = b.width }
        .graphicsLayer {
            val s = 0.85f + 0.15f * t
            scaleX = s
            scaleY = s
            alpha = t.coerceIn(0f, 1f)
            val cx = origin.bounds?.center?.x
            val px = if (cx == null || width <= 0f) 0.5f else ((cx - left) / width).coerceIn(0f, 1f)
            transformOrigin = TransformOrigin(px, 0f)
        }
}
