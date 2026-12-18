package app.obsi.core.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material.icons.rounded.Style
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * The Obsi design system in code. docs/design-system.md says why each value is what it is.
 * Every screen in every Obsi app builds from these, so the apps feel like one calm product.
 */

/** The spacing steps. Nothing on a screen sits at a value off this list. */
object Space {
    val xs = 4.dp
    val s = 8.dp
    val m = 12.dp
    val l = 16.dp
    val xl = 24.dp
    val xxl = 32.dp
    /** The side margin of every screen. */
    val gutter = 16.dp
    /** The space between two groups of rows. */
    val groupGap = 20.dp
}

/** The corner radius steps. */
object Radius {
    /** A group of rows, a card. */
    val group = 24.dp
    /** A picture: a thumbnail, a cover. */
    val thumb = 12.dp
    /** A small tile, an input. */
    val tile = 16.dp
}

/** The gap between two rows of one group. The page shows through it. */
val RowGap = 2.dp

/**
 * The colour behind a group of rows: the page, or the sheet. The gaps between rows are painted in it.
 * Unspecified means the page ([androidx.compose.material3.ColorScheme.surface]). [SmoothSheet] sets it.
 */
val LocalBehind = compositionLocalOf { Color.Unspecified }

/** True inside a [GroupCard]. Rows then paint the gap above them. */
internal val LocalInGroup = compositionLocalOf { false }

@Composable
fun behindColor(): Color = LocalBehind.current.takeOrElse { MaterialTheme.colorScheme.surface }

/** Numbers that line up in a column and do not jump when they change. */
const val Tabular = "tnum"

/**
 * The small label over a group, like "Pinned" or "Recent sessions": quiet grey, never coloured.
 * [trailing] is a value at the right, for example a count. [onTrailing] makes it a button, like "See all".
 */
@Composable
fun GroupLabel(text: String, modifier: Modifier = Modifier, trailing: String? = null, onTrailing: (() -> Unit)? = null) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 36.dp).padding(start = Space.xs, end = Space.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        if (trailing != null) Text(
            trailing,
            Modifier.clip(RoundedCornerShape(50)).then(if (onTrailing != null) Modifier.clickable(onClick = onTrailing) else Modifier)
                .padding(horizontal = Space.s, vertical = Space.xs),
            style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = Tabular),
            color = if (onTrailing != null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * The value at the right end of a row, like "Max" or "Paper": what the setting is now, so you need not
 * open it to know. Quiet grey; numbers line up.
 */
@Composable
fun RowValue(text: String, modifier: Modifier = Modifier) {
    Text(
        text, modifier.padding(start = Space.m),
        style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = Tabular),
        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
    )
}

/**
 * A small ring with a number in it, like the usage ring in Settings. [progress] 0..1 fills the ring
 * clockwise from the top; the number says the count. Null progress draws only the track.
 */
@Composable
fun ValueRing(
    text: String,
    progress: Float?,
    modifier: Modifier = Modifier,
    size: Dp = 32.dp,
    color: Color = MaterialTheme.colorScheme.primary,
    label: String? = null,
) {
    val track = MaterialTheme.colorScheme.outlineVariant
    val sweep by animateFloatAsState((progress ?: 0f).coerceIn(0f, 1f), LocalSpring.current.spec(), label = "ring")
    Box(
        modifier.size(size).then(if (label != null) Modifier.semantics { contentDescription = label } else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(size)) {
            val w = 2.5.dp.toPx()
            val inset = w / 2
            val arc = Size(this.size.width - w, this.size.height - w)
            drawArc(track, 0f, 360f, false, Offset(inset, inset), arc, style = Stroke(w))
            if (sweep > 0f) drawArc(color, -90f, 360f * sweep, false, Offset(inset, inset), arc, style = Stroke(w, cap = StrokeCap.Round))
        }
        Text(
            text,
            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = Tabular, fontWeight = FontWeight.SemiBold),
            fontSize = if (text.length >= 3) 10.sp else 12.sp,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            maxLines = 1,
        )
    }
}

/**
 * A count on an icon or a tab. Inverse colours, a ring the colour of what it sits on, so it reads
 * cleanly on any background. Over 99 shows 99+.
 */
@Composable
fun CountBadge(count: Int, modifier: Modifier = Modifier, ring: Color = MaterialTheme.colorScheme.surfaceContainerHigh) {
    if (count <= 0) return
    val text = if (count > 99) "99+" else count.toString()
    Box(
        modifier.border(2.dp, ring, CircleShape).padding(2.dp)
            .defaultMinSize(minWidth = 16.dp).height(16.dp)
            .clip(CircleShape).background(MaterialTheme.colorScheme.onSurface).padding(horizontal = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = Tabular, fontWeight = FontWeight.SemiBold),
            fontSize = 10.sp, lineHeight = 10.sp,
            color = MaterialTheme.colorScheme.surface, maxLines = 1,
        )
    }
}

/** A plain count pill at the end of a row: "12". Quieter than [CountBadge]; for lists, not icons. */
@Composable
fun CountPill(count: Int, modifier: Modifier = Modifier) {
    Text(
        count.toString(),
        modifier.padding(start = Space.m).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .padding(horizontal = 10.dp, vertical = 2.dp),
        style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = Tabular),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** A small dot that says on (accent) or off (outline), for a row whose value is just on or off. */
@Composable
fun StatusDot(on: Boolean, modifier: Modifier = Modifier) {
    Box(
        modifier.padding(start = Space.m).size(8.dp).clip(CircleShape)
            .background(if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
    )
}

/** Initials in a circle, for a vault, a channel or an author with no picture. */
@Composable
fun Monogram(name: String, modifier: Modifier = Modifier, size: Dp = 48.dp) {
    val letters = name.split(Regex("[\\s_-]+")).filter { it.isNotEmpty() }.take(2).joinToString("") { it.take(1).uppercase() }.ifEmpty { "?" }
    Box(
        modifier.size(size).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        Text(letters, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
    }
}

/**
 * The round button at the top of a screen: back, settings, add, search. A filled circle, so it is a
 * clear target, the same on every screen.
 */
@Composable
fun RoundIconButton(icon: ImageVector, description: String, onClick: () -> Unit, modifier: Modifier = Modifier, badge: Int = 0) {
    Box(modifier) {
        Surface(
            onClick = onClick, shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.size(48.dp).semantics { contentDescription = description },
        ) {
            Box(contentAlignment = Alignment.Center) { Icon(icon, null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.onSurface) }
        }
        if (badge > 0) CountBadge(badge, Modifier.align(Alignment.TopEnd), ring = behindColor())
    }
}

/**
 * The one empty state: a soft circle with an icon, a short title, one line that says what fills this
 * place, and at most one action.
 */
@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    text: String,
    modifier: Modifier = Modifier,
    action: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = Space.xxl, vertical = Space.xxl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Space.s),
    ) {
        Box(Modifier.size(64.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(Space.xs))
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        if (action != null && onAction != null) {
            Spacer(Modifier.height(Space.xs))
            Text(
                action,
                Modifier.clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh).clickable(onClick = onAction)
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
}

/** The big title at the top of a main screen, like "Settings" or "Library". */
@Composable
fun ScreenTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.padding(horizontal = Space.xs), style = MaterialTheme.typography.headlineLarge.copy(fontWeight = FontWeight.Bold), maxLines = 1)
}

/** The rule for a number shown at a glance: short, and never "0 things" where nothing would do. */
fun glanceCount(n: Int): String? = when {
    n <= 0 -> null
    n < 1000 -> n.toString()
    n < 10_000 -> "%.1fk".format(n / 1000f).replace(".0k", "k")
    else -> "${n / 1000}k"
}

/** Today's review: cards [left] to do and cards [done] already. The ring shows how far through you are. */
data class ReviewToday(val left: Int, val done: Int) {
    val progress: Float get() = if (left + done == 0) 1f else done / (left + done).toFloat()
}

/** Today's review, read off the main thread. Null until it is known. */
@Composable
fun rememberReviewToday(): ReviewToday? {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val v by androidx.compose.runtime.produceState<ReviewToday?>(null) {
        value = runCatching {
            val left = app.obsi.core.ReviewCount.today(ctx)
            val done = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                val deck = (ctx.applicationContext as? app.obsi.core.widget.WidgetSource)?.reviewDeck()
                app.obsi.core.ReviewCount.summary(deck?.cards?.cards?.value?.values.orEmpty(), System.currentTimeMillis()).studiedToday
            }
            ReviewToday(left, done)
        }.getOrNull()
    }
    return v
}

/**
 * The Review row: its name, and at the right a ring with the cards left today that fills as you go.
 * [left] overrides the count, so it matches the number on the Review tab. "Done for today" when none are left.
 */
@Composable
fun ReviewRow(onClick: () -> Unit, left: Int? = null, title: String = "Review", icon: ImageVector? = androidx.compose.material.icons.Icons.Rounded.Style) {
    val today = rememberReviewToday()
    val l = left ?: today?.left
    ListRow(
        title, subtitle = when {
            l == null -> null
            l == 0 -> "Done for today"
            else -> if (l == 1) "1 card left today" else "$l cards left today"
        },
        icon = icon, onClick = onClick,
        trailing = {
            if (l != null && l > 0) {
                val done = today?.done ?: 0
                ValueRing(l.toString(), done / (l + done).toFloat().coerceAtLeast(1f), Modifier.padding(start = Space.m, end = Space.s), label = "$l cards left today")
            }
        },
    )
}

/** A small round action at the end of a row, like "Mark quote": one tap, without opening the row. */
@Composable
fun RowAction(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier.padding(start = Space.m, end = Space.xs).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp),
        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface, maxLines = 1,
    )
}
