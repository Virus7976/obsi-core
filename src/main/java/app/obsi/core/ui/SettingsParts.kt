package app.obsi.core.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.foundation.layout.height
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/*
 * The parts every settings list is made of, so all of them look the same:
 * a small coloured title, one rounded card, and rows inside it. A row is a name with
 * its current value under it. A tap opens the one thing that changes it.
 */

/**
 * A titled group of rows: a quiet grey label, then the rows joined into one rounded block with a thin
 * gap between them. [action] sits at the right of the label, for things used rarely.
 */
@Composable
fun Section(
    title: String,
    modifier: Modifier = Modifier,
    footer: String? = null,
    action: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.fillMaxWidth().padding(horizontal = Space.gutter, vertical = Space.s)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 36.dp).padding(start = Space.xs), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            action?.invoke()
        }
        GroupCard(content = content)
        if (footer != null) Text(
            footer, Modifier.padding(start = Space.xs, end = Space.xs, top = Space.s),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * One row: an optional icon, the name, an optional line under it, the value now at the right
 * ([value], like "Paper"), and an optional control at the end. Inside a [GroupCard] it paints the
 * thin gap above it, unless it is the first row.
 */
@Composable
fun ListRow(
    title: String,
    subtitle: String? = null,
    icon: ImageVector? = null,
    titleColor: Color = Color.Unspecified,
    subtitleColor: Color = Color.Unspecified,
    mono: Boolean = false,
    onClick: (() -> Unit)? = null,
    value: String? = null,
    /** Holding the row, for a second choice. Needs [onClick]. */
    onLongClick: (() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().groupGap().heightIn(min = 56.dp)
            .then(
                if (onClick != null && onLongClick != null) Modifier.combinedClickable(onLongClick = onLongClick, onClick = onClick)
                else if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
            )
            .padding(start = Space.l, end = if (trailing != null) Space.s else Space.l, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(24.dp), tint = if (titleColor != Color.Unspecified) titleColor else scheme.onSurface)
            Spacer(Modifier.width(Space.l))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = titleColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!subtitle.isNullOrEmpty()) Text(
                subtitle, maxLines = 2, overflow = TextOverflow.Ellipsis,
                style = if (mono) MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace) else MaterialTheme.typography.bodyMedium,
                color = if (subtitleColor != Color.Unspecified) subtitleColor else scheme.onSurfaceVariant,
            )
        }
        if (value != null) RowValue(value, Modifier.padding(end = if (trailing != null) Space.s else 0.dp))
        trailing?.invoke(this)
    }
}

/**
 * Inside a [GroupCard], paints the gap above this row in the colour behind the group, so the rows read as
 * separate blocks joined into one, the calm grouped look. The first row of a group paints none.
 */
@Composable
fun Modifier.groupGap(): Modifier {
    if (!LocalInGroup.current) return this
    val behind = behindColor()
    var first by remember { mutableStateOf(true) }
    return this
        .onPlaced { first = it.positionInParent().y < 1f }
        .drawBehind { if (!first) drawRect(behind, size = androidx.compose.ui.geometry.Size(size.width, RowGap.toPx())) }
        .padding(top = if (first) 0.dp else RowGap)
}

/** A rounded group of [ListRow]s with no label, for the groups of actions in a sheet. */
@Composable
fun GroupCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(shape = RoundedCornerShape(Radius.group), color = MaterialTheme.colorScheme.surfaceContainer, modifier = modifier.fillMaxWidth()) {
        androidx.compose.runtime.CompositionLocalProvider(LocalInGroup provides true) {
            Column(content = content)
        }
    }
}

/** A [ListRow] that does one thing: its icon, then its name. [tint] colours both, for a row like Remove. */
@Composable
fun ListRow(icon: ImageVector, label: String, tint: Color = Color.Unspecified, subtitle: String? = null, onLongClick: (() -> Unit)? = null, onClick: () -> Unit) =
    ListRow(label, subtitle, icon, titleColor = tint, onClick = onClick, onLongClick = onLongClick)

/** The last row of a card that adds to it. */
@Composable
fun AddRow(label: String, onClick: () -> Unit) =
    ListRow(label, icon = Icons.Rounded.Add, titleColor = MaterialTheme.colorScheme.primary, onClick = onClick)

/**
 * A break between groups of rows inside one card. In a [GroupCard] the rows already have a gap between
 * them, so it is a wider gap; elsewhere a thin line.
 */
@Composable
fun RowDivider() {
    if (LocalInGroup.current) {
        val behind = behindColor()
        androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().height(6.dp).drawBehind { drawRect(behind) })
    } else HorizontalDivider(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
}

/**
 * Changes one bit of text, in a bottom sheet like the rest of the app: the name on top, the box, then Save.
 * The cursor starts at the end and the keyboard comes up once the sheet has stopped moving.
 */
@Composable
fun TextDialog(
    title: String,
    initial: String,
    onDone: (String) -> Unit,
    onDismiss: () -> Unit,
    help: String? = null,
    mono: Boolean = false,
    lines: Int = 1,
) {
    var field by androidx.compose.runtime.saveable.rememberSaveable(title, initial, stateSaver = androidx.compose.ui.text.input.TextFieldValue.Saver) {
        mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(initial, androidx.compose.ui.text.TextRange(initial.length)))
    }
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    val sheet = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true)
    androidx.compose.runtime.LaunchedEffect(Unit) { sheet.awaitOpen(); runCatching { focus.requestFocus() } }
    val changed = field.text != initial
    val save = { onDone(field.text); onDismiss() }
    SmoothSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(
            Modifier.fillMaxWidth().imePadding().navigationBarsPadding().padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SheetHeader(title)
            ObsiField(
                value = field,
                onValueChange = { field = it },
                label = title,
                modifier = Modifier.focusRequester(focus),
                singleLine = lines == 1,
                minLines = lines,
                maxLines = maxOf(lines, 8),
                textStyle = if (mono) MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace) else null,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                    imeAction = if (lines == 1) androidx.compose.ui.text.input.ImeAction.Done else androidx.compose.ui.text.input.ImeAction.Default,
                ),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { if (changed) save() else onDismiss() }),
            )
            if (help != null) Text(help, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            PillButton("Save", save, Modifier.fillMaxWidth(), enabled = changed)
        }
    }
}
