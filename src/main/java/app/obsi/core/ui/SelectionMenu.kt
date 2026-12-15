package app.obsi.core.ui

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** One button in the menu over picked words. [dot] draws a colour dot in place of an icon. */
class SelectionItem(val id: Int, val label: String, val icon: ImageVector?, val dot: Color? = null)

/**
 * The menu over picked words, in the Obsi look. The first [QUICK] items are big buttons in a row. The rest are
 * in a list that opens in the same card, so nothing is cut off. It sits above the words, or under them when
 * there is no room.
 *
 * It is drawn in the screen's own view tree, on top of the page, not in a window of its own. So its place,
 * its size and its animation all change in the same frame, and nothing jumps. The empty space around the card
 * takes no touches: they go on to the page, so scrolling and the selection handles work as normal.
 */
internal class SelectionMenu(private val host: View, private val onPick: (Int) -> Unit) {
    private var overlay: ComposeView? = null
    private val items = mutableStateOf<List<SelectionItem>>(emptyList())
    private val more = mutableStateOf(false)
    /** The menu is wanted. False while it fades out before it is taken away. */
    private val shown = mutableStateOf(false)
    /** True while the page scrolls under it: it fades out, then comes back by the words. */
    private val hidden = mutableStateOf(false)
    /** The picked words, in window pixels. */
    private val anchor = mutableStateOf(Rect())
    /** Each show counts up, so a new menu decides again which side of the words it goes. */
    private val showId = mutableIntStateOf(0)

    val showing: Boolean get() = overlay != null && shown.value

    fun show(list: List<SelectionItem>, at: Rect) {
        items.value = list
        more.value = false
        anchor.value = Rect(at)
        hidden.value = false
        showId.intValue++
        attach()
        shown.value = true
    }

    /** The picked words moved, for example a handle was dragged. The card follows them. */
    fun move(at: Rect) {
        if (!showing || at == anchor.value) return
        anchor.value = Rect(at)
        // The pick grew or shrank: pick the side with room again, unless the list is open.
        if (!more.value) showId.intValue++
    }

    /** The page is scrolling: the card fades out. */
    fun hide() {
        if (!showing) return
        hidden.value = true
        more.value = false
    }

    /** The page stopped. The card comes back next to the words, on the side with room. */
    fun reveal(at: Rect) {
        if (!showing || !hidden.value) return
        anchor.value = Rect(at)
        showId.intValue++
        hidden.value = false
    }

    /** Fades the card out, then takes it away. */
    fun dismiss() {
        val v = overlay ?: return
        shown.value = false
        more.value = false
        // If the fade never ends, for example the screen went away, it still goes.
        host.postDelayed({ if (!shown.value && overlay === v) detach() }, 400)
    }

    private fun detach() {
        val v = overlay ?: return
        overlay = null
        (v.parent as? ViewGroup)?.removeView(v)
    }

    private fun attach() {
        if (overlay?.parent != null) return
        val root = host.rootView.findViewById<ViewGroup>(android.R.id.content) ?: return
        val view = ComposeView(host.context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent { Themed { Frame(this) } }
        }
        root.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        overlay = view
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

    /**
     * Places the card by the words. Which side is decided once per show, with the list shut, so opening More
     * never makes it jump to the other side. Above the words, its bottom edge stays put and it grows upward;
     * under them, its top edge stays put and it grows down. The list gets only the room there is, and scrolls.
     */
    @Composable
    private fun Frame(view: View) {
        val visible = shown.value && !hidden.value
        val t by animateFloatAsState(
            targetValue = if (visible) 1f else 0f,
            animationSpec = tween(if (visible) 200 else 140, easing = FastOutSlowInEasing),
            label = "menu",
            finishedListener = { v -> if (v == 0f && !shown.value) detach() },
        )
        val id = showId.intValue
        // 0 not decided, 1 above the words, 2 under them, 3 inside a long pick that fills the screen.
        val side = remember(id) { mutableIntStateOf(0) }
        // The card's height with the list shut, and whether the list opens upward. Above the words near the top of
        // the screen there is no room for the list, so it opens down, over the words, and the row stays put.
        val shutH = remember(id) { mutableIntStateOf(0) }
        val listUp = remember(id) { mutableStateOf(true) }
        val d = view.resources.displayMetrics.density
        if (t == 0f && !visible) return
        Layout(
            modifier = Modifier.fillMaxSize(),
            content = {
                Box(
                    Modifier.graphicsLayer {
                        alpha = t
                        val sc = 0.94f + 0.06f * t
                        scaleX = sc
                        scaleY = sc
                        // It grows out of the picked words, like the other Obsi menus.
                        transformOrigin = TransformOrigin(0.5f, if (side.intValue == 1) 1f else 0f)
                    },
                ) { Card(up = side.intValue == 1 && listUp.value) }
            },
        ) { ms, c ->
            val loc = IntArray(2).also { view.getLocationInWindow(it) }
            val a = anchor.value
            val top = a.top - loc[1]
            val bottom = a.bottom - loc[1]
            val gap = (2 * d).toInt()
            val handles = (22 * d).toInt()
            val edge = (40 * d).toInt()
            val w = c.maxWidth
            val h = c.maxHeight
            if (side.intValue == 0) {
                // The card with the list shut, to see where it fits.
                val shut = ms[0].minIntrinsicHeight(w)
                shutH.intValue = shut
                side.intValue = when {
                    top - gap - shut >= edge -> 1
                    bottom + handles + shut <= h - edge -> 2
                    // A long pick fills the screen, with no room on either side: the card sits inside it, near
                    // its top, as Android's own menu does.
                    else -> 3
                }
                listUp.value = top - gap - shut - edge >= (LIST_ROOM.value * d).toInt()
            }
            val down = side.intValue == 1 && !listUp.value
            val rowTop = top - gap - shutH.intValue
            val inside = (top + (16 * d).toInt()).coerceIn(edge, (h - edge).coerceAtLeast(edge))
            val room = when (side.intValue) {
                1 -> if (down) h - rowTop - edge else top - gap - edge
                2 -> h - bottom - handles - edge
                else -> h - inside - edge
            }.coerceAtLeast((120 * d).toInt())
            val p = ms[0].measure(Constraints(maxWidth = w, maxHeight = room))
            layout(w, h) {
                val x = (a.centerX() - loc[0] - p.width / 2).coerceIn(0, (w - p.width).coerceAtLeast(0))
                val y = when (side.intValue) {
                    1 -> if (down) rowTop else top - gap - p.height
                    2 -> bottom + handles
                    else -> inside
                }.coerceIn(0, (h - p.height).coerceAtLeast(0))
                p.place(x, y)
            }
        }
    }

    @Composable
    private fun Card(up: Boolean) {
        val list = items.value
        val quick = list.take(QUICK)
        val rest = list.drop(QUICK)
        val scheme = MaterialTheme.colorScheme
        val listState = remember { MutableTransitionState(false) }
        listState.targetState = more.value
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = scheme.surfaceContainerHigh,
            shadowElevation = 8.dp,
            border = androidx.compose.foundation.BorderStroke(0.5.dp, scheme.outlineVariant.copy(alpha = 0.5f)),
            // Room around the card for its shadow. The card takes every touch on it, so none falls to the page.
            modifier = Modifier.padding(14.dp).widthIn(min = 248.dp, max = 340.dp)
                .clickable(interactionSource = null, indication = null) {},
        ) {
            Column(Modifier.width(androidx.compose.foundation.layout.IntrinsicSize.Max)) {
                // Above the words, the list opens upward, nearest the row; under them, downward.
                // The row of buttons is measured first; the list gets only the room left, and scrolls in it.
                if (up) MoreList(listState, rest, divider = false, Modifier.weight(1f, fill = false))
                Row(Modifier.padding(horizontal = 6.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    quick.forEach { Big(it, Modifier.width(BUTTON)) { onPick(it.id) } }
                    if (rest.isNotEmpty()) Big(SelectionItem(-1, if (more.value) "Less" else "More", Icons.Rounded.MoreHoriz), Modifier.width(BUTTON)) { more.value = !more.value }
                }
                if (!up) MoreList(listState, rest, divider = true, Modifier.weight(1f, fill = false))
            }
        }
    }

    @Composable
    private fun MoreList(state: MutableTransitionState<Boolean>, rest: List<SelectionItem>, divider: Boolean, modifier: Modifier) {
        val scheme = MaterialTheme.colorScheme
        val spec = tween<IntSize>(220, easing = FastOutSlowInEasing)
        AnimatedVisibility(
            visibleState = state,
            modifier = modifier,
            enter = expandVertically(spec, expandFrom = if (divider) Alignment.Top else Alignment.Bottom) + fadeIn(tween(160, 60)),
            exit = shrinkVertically(spec, shrinkTowards = if (divider) Alignment.Top else Alignment.Bottom) + fadeOut(tween(100)),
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
        /** Room the list needs above the card to open upward. With less, it opens down. */
        val LIST_ROOM = 200.dp
    }
}
