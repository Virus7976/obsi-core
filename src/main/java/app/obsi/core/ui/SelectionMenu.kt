package app.obsi.core.ui

import android.graphics.Rect
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.PopupWindow
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.findViewTreeCompositionContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.findViewTreeViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.findViewTreeSavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner

/** One button in the menu over picked words. [dot] draws a colour dot in place of an icon. */
class SelectionItem(val id: Int, val label: String, val icon: ImageVector?, val dot: Color? = null)

/**
 * The menu over picked words, in the Obsi look. The first [QUICK] items are big buttons in a row. The rest are
 * in a list that opens under them, in the same card, so nothing is cut off. It sits above the words, or under
 * them when there is no room. The selection handles stay usable, because the card covers only itself.
 */
internal class SelectionMenu(private val host: View, private val onPick: (Int) -> Unit) {
    private var popup: PopupWindow? = null
    private val items = mutableStateOf<List<SelectionItem>>(emptyList())
    private val more = mutableStateOf(false)
    private val above = mutableStateOf(true)
    /** The card is measured and in place, so it may fade in. */
    private val placed = mutableStateOf(false)
    /** False while the card fades out before the window goes. */
    private val shown = mutableStateOf(false)
    /** True while the page scrolls. The card fades out and lets touches through, then comes back where the words are. */
    private val hidden = mutableStateOf(false)
    private var anchor = Rect()
    /** The window height with the list shut. Measured once per show. */
    private var shutHeight = 0

    val showing: Boolean get() = popup?.isShowing == true

    fun show(list: List<SelectionItem>, at: Rect) {
        items.value = list
        more.value = false
        anchor = Rect(at)
        placed.value = false
        shown.value = true
        hidden.value = false
        shutHeight = 0
        // A fresh window each time, so its size is measured new, even if the last one is still fading out.
        popup?.dismiss()
        val p = make().also { popup = it }
        // Shown off screen and unsized first. The card measures itself, then the window takes that size once.
        p.showAtLocation(host, Gravity.NO_GRAVITY, 0, -10_000)
    }

    /** The picked words moved, for example a handle was dragged. The window keeps its size; only its place changes. */
    fun move(at: Rect) {
        if (!showing || at == anchor) return
        anchor = Rect(at)
        if (placed.value && !hidden.value) place(shutHeight, currentHeight())
    }

    /** The page is scrolling: the card fades out and the window stops taking touches. */
    fun hide() {
        val p = popup ?: return
        if (hidden.value || !shown.value) return
        hidden.value = true
        more.value = false
        p.isTouchable = false
        p.update()
    }

    /** The page stopped. The card comes back next to the words, on the side with room. */
    fun reveal(at: Rect) {
        val p = popup ?: return
        if (!hidden.value || !shown.value || !placed.value) return
        anchor = Rect(at)
        place(shutHeight, shutHeight, choose = true)
        p.isTouchable = true
        p.update()
        hidden.value = false
    }

    /** Fades the card out, then takes the window away. */
    fun dismiss() {
        val p = popup ?: return
        shown.value = false
        // If the fade never ends, for example the screen went away, the window still goes.
        host.postDelayed({ if (!shown.value && popup === p) gone() }, 400)
    }

    private fun gone() {
        popup?.dismiss()
        popup = null
        placed.value = false
    }

    private fun currentHeight() = popup?.height?.takeIf { it > 0 } ?: shutHeight

    /** The card has its size with the list shut. Done once per show. */
    private fun measured(h: Int) {
        if (shutHeight > 0 || h <= 0 || !shown.value) return
        shutHeight = h
        place(h, h, choose = true)
        placed.value = true
    }

    /**
     * More and Less. The window grows once, before the list opens, and shrinks once, after it has shut.
     * The card sits against the window side near the words, so it does not move when the window changes.
     * In between, the animation runs in a window that holds still. With the list shut the window is only
     * as big as the card, so it never covers the words around it.
     */
    private fun setMore(open: Boolean) {
        if (open) {
            val d = host.resources.displayMetrics.density
            place(shutHeight, shutHeight + (LIST_MAX.value * d).toInt() + (2 * d).toInt())
            more.value = true
        } else more.value = false
    }

    private fun listShut() {
        if (!more.value && placed.value && currentHeight() != shutHeight) place(shutHeight, shutHeight)
    }

    private fun make(): PopupWindow {
        val view = ComposeView(host.context).apply {
            // A popup has its own window with no screen owner. The reader's screen is used instead.
            host.findViewTreeCompositionContext()?.let { setParentCompositionContext(it) }
            setViewTreeLifecycleOwner(host.findViewTreeLifecycleOwner())
            setViewTreeSavedStateRegistryOwner(host.findViewTreeSavedStateRegistryOwner())
            setViewTreeViewModelStoreOwner(host.findViewTreeViewModelStoreOwner())
            setContent { Themed { Frame() } }
        }
        // A set width: a window that wraps its content keeps the width it had when it first opened.
        return PopupWindow(view, windowWidth(), ViewGroup.LayoutParams.WRAP_CONTENT, false).apply {
            // Not focusable and not outside-touchable: the text and its handles around the card still work.
            isTouchable = true
            isOutsideTouchable = false
            isClippingEnabled = false
            elevation = 0f
            setBackgroundDrawable(null)
            inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
            // No window animation: the card animates itself.
            animationStyle = 0
        }
    }

    private fun windowWidth(): Int {
        val m = host.resources.displayMetrics
        return minOf(m.widthPixels, ((340 + 28) * m.density).toInt())
    }

    /**
     * Above the words, centred on them. Under them when the top of the screen is too close. Which side is
     * decided once per show, with the list shut, so opening More never makes the card jump to the other side.
     */
    private fun place(h: Int, full: Int, choose: Boolean = false) {
        val p = popup ?: return
        val d = host.resources.displayMetrics.density
        val w = windowWidth()
        val root = host.rootView
        val screenW = root.width.takeIf { it > 0 } ?: host.resources.displayMetrics.widthPixels
        val screenH = root.height.takeIf { it > 0 } ?: host.resources.displayMetrics.heightPixels
        val gap = (10 * d).toInt()
        val handles = (30 * d).toInt()
        val top = (48 * d).toInt()
        val margin = (8 * d).toInt()
        val x = (anchor.centerX() - w / 2).coerceIn(margin, (screenW - w - margin).coerceAtLeast(margin))
        if (choose) {
            above.value = anchor.top - h - gap >= top || anchor.bottom + handles + h > screenH - margin
        }
        // The window's edge near the words stays put. Where the full height does not fit, the list gets less room.
        val hh = if (above.value) full.coerceAtMost((anchor.top - gap - top).coerceAtLeast(h))
            else full.coerceAtMost((screenH - margin - anchor.bottom - handles).coerceAtLeast(h))
        val y = (if (above.value) anchor.top - gap - hh else anchor.bottom + handles).coerceIn(top, (screenH - hh - margin).coerceAtLeast(top))
        p.update(x, y, w, hh)
    }

    /** The app's colours and type only. The full app theme also fills the page, which would cover the screen. */
    @Composable
    private fun Themed(content: @Composable () -> Unit) {
        val store = (host.context.applicationContext as? app.obsi.core.ObsiHost)?.settings
        if (store == null) { content(); return }
        val s by store.state.collectAsState()
        val dark = androidx.compose.foundation.isSystemInDarkTheme()
        val mode = when (s.appearance) {
            "light", "dusk", "dark", "oled" -> s.appearance
            else -> if (dark) "dark" else "light"
        }
        MaterialTheme(
            colorScheme = buildScheme(paletteOf(s.themePreset, s.customPalettes), mode, s.accentOverride),
            typography = typography(null),
            content = content,
        )
    }

    /** The window's content: the card, held against the side near the words. A tap beside it shuts the list. */
    @Composable
    private fun Frame() {
        val up = above.value
        val visible = placed.value && shown.value && !hidden.value
        val t by androidx.compose.animation.core.animateFloatAsState(
            targetValue = if (visible) 1f else 0f,
            animationSpec = androidx.compose.animation.core.tween(if (visible) 180 else 120, easing = androidx.compose.animation.core.FastOutSlowInEasing),
            label = "menu",
            finishedListener = { v -> if (v == 0f && !shown.value) gone() },
        )
        Box(
            Modifier.fillMaxSize().then(
                // With the list open, a tap beside the card shuts the list.
                if (more.value) Modifier.clickable(interactionSource = null, indication = null) { setMore(false) } else Modifier,
            ),
            contentAlignment = if (up) Alignment.BottomCenter else Alignment.TopCenter,
        ) {
            Box(
                Modifier
                    .onSizeChanged { measured(it.height) }
                    .graphicsLayer {
                        alpha = t
                        val sc = 0.92f + 0.08f * t
                        scaleX = sc
                        scaleY = sc
                        // It grows out of the picked words, like the other Obsi menus.
                        transformOrigin = TransformOrigin(0.5f, if (up) 1f else 0f)
                    },
            ) { Card() }
        }
    }

    @Composable
    private fun Card() {
        val list = items.value
        val quick = list.take(QUICK)
        val rest = list.drop(QUICK)
        val scheme = MaterialTheme.colorScheme
        val listState = androidx.compose.runtime.remember { androidx.compose.animation.core.MutableTransitionState(false) }
        listState.targetState = more.value
        androidx.compose.runtime.LaunchedEffect(listState.isIdle, listState.currentState) {
            if (listState.isIdle && !listState.currentState) listShut()
        }
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = scheme.surfaceContainerHigh,
            shadowElevation = 8.dp,
            border = androidx.compose.foundation.BorderStroke(0.5.dp, scheme.outlineVariant.copy(alpha = 0.5f)),
            // Room around the card, so its shadow is not cut off at the window edge.
            modifier = Modifier.padding(14.dp).widthIn(min = 248.dp, max = 340.dp),
        ) {
            Column(Modifier.width(androidx.compose.foundation.layout.IntrinsicSize.Max)) {
                // Above the words, the list opens upward, nearest the row; under them, downward.
                // The row of buttons is measured first; the list gets only the room left, and scrolls in it.
                if (above.value) MoreList(listState, rest, divider = false, Modifier.weight(1f, fill = false))
                Row(Modifier.padding(horizontal = 6.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    quick.forEach { Big(it, Modifier.width(BUTTON)) { onPick(it.id) } }
                    if (rest.isNotEmpty()) Big(SelectionItem(-1, if (more.value) "Less" else "More", Icons.Rounded.MoreHoriz), Modifier.width(BUTTON)) { setMore(!more.value) }
                }
                if (!above.value) MoreList(listState, rest, divider = true, Modifier.weight(1f, fill = false))
            }
        }
    }

    @Composable
    private fun MoreList(state: androidx.compose.animation.core.MutableTransitionState<Boolean>, rest: List<SelectionItem>, divider: Boolean, modifier: Modifier) {
        val scheme = MaterialTheme.colorScheme
        val spec = androidx.compose.animation.core.tween<androidx.compose.ui.unit.IntSize>(200, easing = androidx.compose.animation.core.FastOutSlowInEasing)
        AnimatedVisibility(
            visibleState = state,
            modifier = modifier,
            enter = expandVertically(spec, expandFrom = if (divider) Alignment.Top else Alignment.Bottom) + fadeIn(androidx.compose.animation.core.tween(160, 40)),
            exit = shrinkVertically(spec, shrinkTowards = if (divider) Alignment.Top else Alignment.Bottom) + fadeOut(androidx.compose.animation.core.tween(100)),
        ) {
            Column {
                if (divider) HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.5f))
                Column(Modifier.weight(1f, fill = false).heightIn(max = LIST_MAX).verticalScroll(rememberScrollState()).padding(vertical = 4.dp)) {
                    rest.forEach { Small(it) { onPick(it.id) } }
                }
                if (!divider) HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.5f))
            }
        }
    }

    @Composable
    private fun Big(item: SelectionItem, modifier: Modifier, onClick: () -> Unit) {
        val scheme = MaterialTheme.colorScheme
        Column(
            modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(vertical = 8.dp, horizontal = 2.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Glyph(item, scheme.onSurface)
            Spacer(Modifier.size(4.dp))
            Text(item.label, fontSize = 12.sp, lineHeight = 14.sp, color = scheme.onSurfaceVariant, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
        }
    }

    @Composable
    private fun Small(item: SelectionItem, onClick: () -> Unit) {
        val scheme = MaterialTheme.colorScheme
        Row(
            Modifier.clickable(onClick = onClick).heightIn(min = 44.dp).padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Glyph(item, scheme.onSurfaceVariant, small = true)
            Spacer(Modifier.width(14.dp))
            Text(item.label, fontSize = 15.5.sp, color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        }
    }

    @Composable
    private fun Glyph(item: SelectionItem, tint: Color, small: Boolean = false) {
        val size = if (small) 20.dp else 22.dp
        Box(Modifier.size(size), contentAlignment = Alignment.Center) {
            when {
                item.dot != null -> Box(Modifier.size(if (small) 14.dp else 16.dp).clip(CircleShape).background(item.dot))
                item.icon != null -> Icon(item.icon, null, tint = tint, modifier = Modifier.size(size))
            }
        }
    }

    companion object {
        /** Big buttons in the top row, before More. */
        const val QUICK = 4

        /** Wide enough for the longest label, Highlight, at the phone's normal text size. */
        val BUTTON = 62.dp

        /** The tallest the More list gets before it scrolls. */
        val LIST_MAX = 280.dp
    }
}
