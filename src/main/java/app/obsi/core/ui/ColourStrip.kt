package app.obsi.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.obsi.core.data.ColourNames
import app.obsi.core.data.HighlightColors

/**
 * The coloured bar down the side of a highlight card, which is also its colour button: a tap opens the colour
 * dots right on it (with the colour's meaning, in your words once you named it), a tap on a dot re-colours it.
 * The bar you see stays [bar] wide; the place you can tap is [touch] wide, so it is easy to hit.
 * Put it first in a Row with IntrinsicSize.Min height, like the bar it replaces.
 */
@Composable
fun ColourStrip(color: Int, onPick: (Int) -> Unit, bar: Dp = 5.dp, touch: Dp = 16.dp) {
    var open by remember { mutableStateOf(false) }
    val c = HighlightColors.getOrNull(color) ?: HighlightColors[0]
    val names = LocalSettings.current.colourNames
    Box(
        Modifier.width(touch).fillMaxHeight()
            .clickable(onClickLabel = "Change the colour") { open = true }
            .semantics { contentDescription = ColourNames.label(names, color) },
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(Modifier.width(bar).fillMaxHeight().background(Color(c.ui)))
        DrawerMenu(expanded = open, onDismissRequest = { open = false }) {
            ColorDots(color, Modifier.padding(horizontal = 8.dp)) { i -> open = false; if (i != color) onPick(i) }
            Text(
                ColourNames.label(names, color),
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            MenuItem(
                text = { Text(if (ColourNames.anyOwn(names)) "Colour names" else "Name the colours") },
                leadingIcon = { Icon(Icons.Rounded.Palette, null) },
                onClick = { open = false; ColourGuide.show() },
            )
        }
    }
}
