package app.obsi.core.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties

/*
 * How things open in every Obsi app. Nothing pops up out of nowhere:
 * - a menu unrolls out of the button you tapped, like a drawer, from its edge ([DrawerMenu]);
 * - a sheet slides up from the bottom, and a deeper step slides in from the side inside the same sheet
 *   ([SheetPages]), never a second sheet on top;
 * - every row in a menu, a sheet or a settings card has the same shape: icon, name, one line under it
 *   ([ListRow], [MenuItem]); every sheet starts with the same header ([SheetHeader]).
 */

/**
 * Where a [DrawerMenu] sits: under its button, its edge lined up with the button's edge on the same side.
 * [onPlaced] gets whether it went above, and where the button's middle falls across the menu (0 left, 1 right).
 */
private class DrawerPosition(private val gap: Int, private val shift: IntOffset, val onPlaced: (above: Boolean, pivotX: Float) -> Unit) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        // A button on the right half opens to the left, so the menu lines up with the right edge, and the other way.
        // A button in the middle (like a page number) opens centred under it.
        val middle = kotlin.math.abs(anchorBounds.center.x - windowSize.width / 2) < windowSize.width / 10
        val rightSide = anchorBounds.center.x > windowSize.width / 2
        val x = (if (middle) anchorBounds.center.x - popupContentSize.width / 2 + shift.x
            else if (rightSide) anchorBounds.right - popupContentSize.width + shift.x else anchorBounds.left + shift.x)
            .coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0))
        val below = anchorBounds.bottom + gap + shift.y
        val above = popupContentSize.height + below > windowSize.height && anchorBounds.top - gap - popupContentSize.height >= 0
        val pivotX = if (popupContentSize.width > 0) ((anchorBounds.center.x - x).toFloat() / popupContentSize.width).coerceIn(0f, 1f) else 1f
        onPlaced(above, pivotX)
        val y = if (above) anchorBounds.top - gap - popupContentSize.height - shift.y else below
        return IntOffset(x, y.coerceIn(0, (windowSize.height - popupContentSize.height).coerceAtLeast(0)))
    }
}

/**
 * A menu that unrolls out of the button it belongs to, like a drawer: it grows down from the button's
 * bottom edge (or up from its top edge when there is no room below) and rolls back in when it closes.
 * It also grows out of the button's corner, so it plainly comes from ⋮ and goes back into it.
 * Use it where a Material DropdownMenu would go: put it in the same Box as the button.
 * [shape] and [containerColor] are kept so old calls still compile; every menu uses the same look.
 */
@Suppress("UNUSED_PARAMETER")
@Composable
fun DrawerMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    offset: DpOffset = DpOffset(0.dp, 0.dp),
    shape: Shape = RoundedCornerShape(20.dp),
    containerColor: Color = Color.Unspecified,
    /** True keeps the focus where it is, so an open keyboard stays up while the menu shows (a menu over a note box). */
    keepFocus: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val state = remember { MutableTransitionState(false) }
    state.targetState = expanded
    if (!state.currentState && !state.targetState && state.isIdle) return
    val density = androidx.compose.ui.platform.LocalDensity.current
    var above by remember { mutableStateOf(false) }
    // The point the menu grows from: the button's middle on the menu's near edge. Most menus open from a ⋮ top right.
    var pivotX by remember { mutableStateOf(1f) }
    val provider = remember(offset, density) {
        with(density) { DrawerPosition(4.dp.roundToPx(), IntOffset(offset.x.roundToPx(), offset.y.roundToPx())) { a, x -> above = a; pivotX = x } }
    }
    // Starts small at each open (this is remembered afresh after a full close) and goes back small as it closes.
    val grow = remember { androidx.compose.animation.core.Animatable(0.8f) }
    androidx.compose.runtime.LaunchedEffect(expanded) {
        grow.animateTo(if (expanded) 1f else 0.8f, androidx.compose.animation.core.spring(dampingRatio = 0.85f, stiffness = 600f))
    }
    val maxH = (LocalConfiguration.current.screenHeightDp * 0.6f).dp
    Popup(popupPositionProvider = provider, onDismissRequest = onDismissRequest, properties = PopupProperties(focusable = !keepFocus)) {
        val from = if (above) Alignment.Bottom else Alignment.Top
        AnimatedVisibility(
            visibleState = state,
            enter = expandVertically(LocalSpring.current.spec(), expandFrom = from) + fadeIn(),
            exit = shrinkVertically(shrinkTowards = from) + fadeOut(),
        ) {
            // One calm look for every menu: a floating card with big round corners, one step lighter than the
            // page, a hairline edge and almost no shadow. Rows sit inside it with a small margin (see MenuItem).
            Surface(
                shape = RoundedCornerShape(MenuRadius),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shadowElevation = 2.dp,
                border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                modifier = modifier
                    .graphicsLayer {
                        // Read when drawn, so the corner is right even on the first frame after the menu is placed.
                        scaleX = grow.value
                        scaleY = grow.value
                        transformOrigin = TransformOrigin(pivotX, if (above) 1f else 0f)
                    }
                    .widthIn(min = 232.dp, max = 296.dp),
            ) {
                Column(Modifier.heightIn(max = maxH).verticalScroll(rememberScrollState()).padding(vertical = Space.s), content = content)
            }
        }
    }
}

/**
 * One row of a [DrawerMenu]: icon, name, and what sits at the end. Same shape as [ListRow], so a menu and a
 * sheet look like one thing. The parameters match Material's DropdownMenuItem, so it drops in.
 */
@Composable
fun MenuItem(
    text: @Composable () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(start = 16.dp, end = 16.dp),
    /** The current pick of a pick-one menu (a sort, a mode): a tinted pill, accent text and a check at the end. */
    selected: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    val tone = if (selected) scheme.primary else scheme.onSurface
    // A menu row: 48dp tall, inset from the card's edge so the press and the pick are pills, a quiet icon,
    // the name in plain type, a value or check at the end.
    Row(
        modifier.fillMaxWidth().padding(horizontal = Space.s).heightIn(min = 48.dp)
            .clip(androidx.compose.foundation.shape.CircleShape)
            .then(if (selected) Modifier.background(scheme.primary.copy(alpha = SelectedTint)) else Modifier)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(contentPadding).padding(vertical = 6.dp).alpha(if (enabled) 1f else 0.38f),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leadingIcon != null) {
            CompositionLocalProvider(LocalContentColor provides if (selected) scheme.primary else scheme.onSurfaceVariant) {
                androidx.compose.foundation.layout.Box(Modifier.size(22.dp), contentAlignment = Alignment.Center) { leadingIcon() }
            }
            Spacer(Modifier.width(14.dp))
        }
        Column(Modifier.weight(1f)) {
            CompositionLocalProvider(LocalContentColor provides tone) {
                ProvideTextStyle(MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp, letterSpacing = 0.sp, lineHeight = 20.sp)) { text() }
            }
        }
        if (selected && trailingIcon == null) {
            Spacer(Modifier.width(12.dp))
            Icon(androidx.compose.material.icons.Icons.Rounded.Check, "Chosen", Modifier.size(20.dp), tint = scheme.primary)
        }
        if (trailingIcon != null) {
            Spacer(Modifier.width(12.dp))
            CompositionLocalProvider(LocalContentColor provides scheme.onSurfaceVariant) {
                ProvideTextStyle(MaterialTheme.typography.bodyMedium.copy(letterSpacing = 0.sp)) {
                    androidx.compose.foundation.layout.Box(Modifier.heightIn(max = 20.dp), contentAlignment = Alignment.Center) { trailingIcon() }
                }
            }
        }
    }
}

/** The line between groups in a menu: a hairline inset from both edges, the same in every Obsi menu. */
@Composable
fun MenuDivider() {
    androidx.compose.material3.HorizontalDivider(
        Modifier.padding(horizontal = Space.xl, vertical = Space.s), thickness = 1.dp,
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
    )
}

/** A quiet name over a group of rows in a menu, like "Sort by" or "Show". Grey, not a button. */
@Composable
fun MenuLabel(text: String) {
    Text(
        text, Modifier.fillMaxWidth().padding(start = Space.xl, end = Space.xl, top = Space.s, bottom = Space.xs),
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/**
 * The top of every sheet: a name, one line under it when there is something to say, a back arrow when
 * this is a deeper step, and a button at the end when the sheet has one.
 */
@Composable
fun SheetHeader(
    title: String,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    // The title sits in the middle; back (or nothing) on the left, the sheet's one button on the right.
    // Both sides keep the same room, so the title stays centred whatever is beside it.
    androidx.compose.foundation.layout.Box(
        modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = Space.xs),
        contentAlignment = Alignment.Center,
    ) {
        if (onBack != null) androidx.compose.foundation.layout.Box(Modifier.align(Alignment.CenterStart)) {
            IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 56.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                title, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 20.sp),
                maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            if (!subtitle.isNullOrBlank()) Text(
                subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
        if (trailing != null) androidx.compose.foundation.layout.Box(Modifier.align(Alignment.CenterEnd)) { trailing() }
    }
}

/**
 * Steps inside one sheet. [page] null is the first page; any other value is a deeper step that slides in
 * from the right, and slides back out to the right on Back. The sheet itself stays open the whole time.
 * With steps inside steps (a More page, then one of its rows), give [depth]: a step with a bigger number
 * slides in from the right, a smaller one slides back. Without it, only the first page counts as shallower.
 */
@Composable
fun <T> SheetPages(page: T?, onBack: () -> Unit, modifier: Modifier = Modifier, depth: ((T?) -> Int)? = null, content: @Composable (T?) -> Unit) {
    if (page != null) BackHandler(onBack = onBack)
    AnimatedContent(
        targetState = page,
        modifier = modifier,
        transitionSpec = {
            pageSlide(deeper = if (depth != null) depth(targetState) > depth(initialState) else initialState == null && targetState != null)
        },
        label = "sheet pages",
    ) { content(it) }
}

/** A [SheetPages] step that asks for one line of text: a name for a new list, a better title. */
@Composable
fun TextStep(
    title: String,
    initial: String = "",
    placeholder: String = "",
    saveLabel: String = "Save",
    onBack: () -> Unit,
    onSave: (String) -> Unit,
) {
    var field by remember { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(initial, androidx.compose.ui.text.TextRange(initial.length))) }
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    androidx.compose.runtime.LaunchedEffect(Unit) { kotlinx.coroutines.delay(350); runCatching { focus.requestFocus() } }
    val v = field.text.trim()
    val ok = v.isNotEmpty() && v != initial.trim()
    Column(
        Modifier.fillMaxWidth().imePadding().navigationBarsPadding().padding(start = 8.dp, end = 20.dp, bottom = 20.dp),
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp),
    ) {
        SheetHeader(title, onBack = onBack)
        androidx.compose.material3.OutlinedTextField(
            field, { field = it },
            Modifier.fillMaxWidth().padding(start = 12.dp).focusRequester(focus),
            maxLines = 4, shape = RoundedCornerShape(18.dp),
            placeholder = if (placeholder.isNotEmpty()) ({ Text(placeholder) }) else null,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Done),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { if (ok) onSave(v) }),
        )
        PillButton(saveLabel, { onSave(v) }, Modifier.padding(start = 12.dp), enabled = ok)
    }
}

/** A [SheetPages] step that makes sure before something is undone for good. [yes] runs the action. */
@Composable
fun ConfirmStep(title: String, text: String, yesLabel: String, noLabel: String = "Keep it", onBack: () -> Unit, yes: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 8.dp, end = 20.dp, bottom = 20.dp),
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp),
    ) {
        SheetHeader(title, onBack = onBack)
        Text(text, Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        PillButton(yesLabel, yes, Modifier.padding(start = 12.dp), tone = PillTone.Danger)
        PillButton(noLabel, onBack, Modifier.padding(start = 12.dp), tone = PillTone.Quiet)
    }
}

/** A [SheetPages] step with a question and a few answers. The first answer is the main one. */
@Composable
fun ChoiceStep(title: String, text: String, onBack: () -> Unit, vararg choices: Pair<String, () -> Unit>) {
    Column(
        Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 8.dp, end = 20.dp, bottom = 20.dp),
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp),
    ) {
        SheetHeader(title, onBack = onBack)
        Text(text, Modifier.padding(start = 12.dp, bottom = 4.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        choices.forEachIndexed { i, (label, run) ->
            PillButton(label, run, Modifier.padding(start = 12.dp), tone = if (i == 0) PillTone.Main else PillTone.Quiet)
        }
    }
}

/** How a step inside a sheet moves: a deeper one comes in from the right, going back it leaves to the right. */
fun <S> androidx.compose.animation.AnimatedContentTransitionScope<S>.pageSlide(deeper: Boolean): androidx.compose.animation.ContentTransform =
    (slideInHorizontally { w -> if (deeper) w else -w / 3 } + fadeIn()) togetherWith
        (slideOutHorizontally { w -> if (deeper) -w / 3 else w } + fadeOut())
