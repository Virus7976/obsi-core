package app.obsi.core.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PriorityHigh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * The parts for picking and confirming, in the one design (docs/design-system.md):
 * a pick is a tinted shape in the accent colour, never a bold outline; a sheet's one action is a
 * full-width pill; a warning is a soft tinted card, not a red dialog.
 */

/** Corner of a floating menu card. */
val MenuRadius = 28.dp

/** Corner of a choice card or a notice card. */
val CardRadius = 16.dp

/** How strong the accent tint is behind something picked: a menu row, a choice card. */
const val SelectedTint = 0.14f

/** The accent tint for a picked thing, laid over what is behind it so it never looks see-through. */
@Composable
fun selectedFill(): Color =
    MaterialTheme.colorScheme.primary.copy(alpha = SelectedTint).compositeOver(behindColor())

/**
 * A small upper-case name over a group of choices in a sheet, like "WHO CAN SEE IT". Quieter than a
 * title, louder than a caption. Use [GroupLabel] for lists; this one is for a sheet's question.
 */
@Composable
fun CapsLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        // The same quiet label as a Section's title, so sheets and pages read alike. Never in capitals.
        text, modifier.fillMaxWidth().padding(start = Space.xs, top = Space.l, bottom = Space.s),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/**
 * One answer of a pick-one question, as a card: icon, name, a line under it when needed, a radio at
 * the end. The picked one is tinted in the accent colour, its icon and name too; the others are
 * plain cards one step up from the sheet.
 */
@Composable
fun ChoiceCard(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    subtitle: String? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val tone = if (selected) scheme.primary else scheme.onSurface
    Row(
        modifier.fillMaxWidth().heightIn(min = 60.dp).clip(RoundedCornerShape(CardRadius))
            .background(if (selected) selectedFill() else scheme.surfaceContainerHigh)
            .selectable(selected, onClick = onClick, role = Role.RadioButton)
            .padding(start = Space.l, end = Space.s, top = Space.m, bottom = Space.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(24.dp), tint = if (selected) scheme.primary else scheme.onSurfaceVariant)
            Spacer(Modifier.width(Space.l))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = tone)
            if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
        }
        RadioButton(
            selected = selected, onClick = null,
            colors = RadioButtonDefaults.colors(selectedColor = scheme.primary, unselectedColor = scheme.outline),
            modifier = Modifier.padding(horizontal = Space.s),
        )
    }
}

/** A pick-one question as a column of [ChoiceCard]s with a small gap. */
@Composable
fun <T> ChoiceCards(
    choices: List<T>,
    picked: T,
    label: (T) -> String,
    onPick: (T) -> Unit,
    modifier: Modifier = Modifier,
    icon: (T) -> ImageVector? = { null },
    subtitle: (T) -> String? = { null },
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Space.s)) {
        choices.forEach { c -> ChoiceCard(label(c), c == picked, { onPick(c) }, icon = icon(c), subtitle = subtitle(c)) }
    }
}

enum class NoticeTone { Warning, Info }

/** A soft card that says one thing to watch out for. A filled round mark, then one or two lines. */
@Composable
fun NoticeCard(text: String, modifier: Modifier = Modifier, tone: NoticeTone = NoticeTone.Warning) {
    val scheme = MaterialTheme.colorScheme
    val mark = if (tone == NoticeTone.Warning) scheme.error else scheme.primary
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(CardRadius))
            .background(mark.copy(alpha = 0.12f).compositeOver(behindColor()))
            .padding(horizontal = Space.l, vertical = Space.l),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(24.dp).clip(CircleShape).background(mark.copy(alpha = 0.85f)), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.PriorityHigh, null, Modifier.size(16.dp), tint = scheme.surface)
        }
        Spacer(Modifier.width(Space.m))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface)
    }
}

enum class PillTone { Main, Quiet, Danger }

/**
 * The one action of a sheet: full width, 52dp, fully round. [PillTone.Main] is inverse (light on a
 * dark theme, dark on a light one), the calmest way to be the loudest thing on the sheet.
 * [PillTone.Quiet] is for a second answer; [PillTone.Danger] for an action that cannot be undone.
 */
@Composable
fun PillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tone: PillTone = PillTone.Main,
) {
    val scheme = MaterialTheme.colorScheme
    val (bg, fg) = when (tone) {
        PillTone.Main -> scheme.onSurface to scheme.surface
        PillTone.Quiet -> scheme.surfaceContainerHighest to scheme.onSurface
        PillTone.Danger -> scheme.error to scheme.onError
    }
    Surface(
        onClick = onClick, enabled = enabled, shape = CircleShape,
        color = if (enabled) bg else scheme.onSurface.copy(alpha = 0.12f),
        contentColor = if (enabled) fg else scheme.onSurface.copy(alpha = 0.38f),
        modifier = modifier.fillMaxWidth().heightIn(min = 52.dp),
    ) {
        Box(Modifier.padding(horizontal = Space.xl, vertical = Space.m), contentAlignment = Alignment.Center) {
            Text(text, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium))
        }
    }
}

/** One quiet centred line under a sheet's button: what happens next, or why. */
@Composable
fun Caption(text: String, modifier: Modifier = Modifier) {
    Text(
        text, modifier.fillMaxWidth().padding(top = Space.m, start = Space.l, end = Space.l),
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
}

/**
 * A ring with a number in a top-bar button, like a usage meter: the same size as [RoundIconButton],
 * so it sits beside ⋮ and search. Tapping it opens what the number counts.
 */
@Composable
fun RingButton(text: String, progress: Float?, description: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        onClick = onClick, shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier.size(48.dp).semantics { contentDescription = description },
    ) {
        Box(contentAlignment = Alignment.Center) { ValueRing(text, progress, size = 34.dp) }
    }
}

/** A thin border for a card that sits on the same colour as its page, like a menu. */
@Composable
internal fun hairline(): BorderStroke = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
