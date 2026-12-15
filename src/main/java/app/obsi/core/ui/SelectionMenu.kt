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
    private var anchor = Rect()

    val showing: Boolean get() = popup?.isShowing == true

    fun show(list: List<SelectionItem>, at: Rect) {
        items.value = list
        more.value = false
        anchor = Rect(at)
        val p = popup ?: make().also { popup = it }
        if (!p.isShowing) {
            // First shown where it will most likely sit. The real size moves it once it is laid out.
            p.showAtLocation(host, Gravity.NO_GRAVITY, 0, -10_000)
        }
        place()
    }

    /** The picked words moved, for example a handle was dragged. */
    fun move(at: Rect) {
        if (!showing || at == anchor) return
        anchor = Rect(at)
        place()
    }

    fun dismiss() {
        popup?.dismiss()
        popup = null
    }

    private fun make(): PopupWindow {
        val view = ComposeView(host.context).apply {
            // A popup has its own window with no screen owner. The reader's screen is used instead.
            host.findViewTreeCompositionContext()?.let { setParentCompositionContext(it) }
            setViewTreeLifecycleOwner(host.findViewTreeLifecycleOwner())
            setViewTreeSavedStateRegistryOwner(host.findViewTreeSavedStateRegistryOwner())
            setViewTreeViewModelStoreOwner(host.findViewTreeViewModelStoreOwner())
            setContent { Themed { Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { Card() } } }
            addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob -> if (r - l != or - ol || b - t != ob - ot) place() }
        }
        // A set width: a window that wraps its content keeps the width it had when it first opened.
        return PopupWindow(view, windowWidth(), ViewGroup.LayoutParams.WRAP_CONTENT, false).apply {
            // Not focusable and not outside-touchable: the text and its handles under and around the card still work.
            isTouchable = true
            isOutsideTouchable = false
            isClippingEnabled = false
            elevation = 0f
            setBackgroundDrawable(null)
            inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
        }
    }

    private fun windowWidth(): Int {
        val m = host.resources.displayMetrics
        return minOf(m.widthPixels, ((340 + 28) * m.density).toInt())
    }

    /** Above the words, centred on them. Under them when the top of the screen is too close. */
    private fun place() {
        val p = popup ?: return
        val v = p.contentView
        val d = host.resources.displayMetrics.density
        val w = windowWidth()
        val h = v.height.takeIf { it > 0 } ?: (64 * d).toInt()
        val root = host.rootView
        val screenW = root.width.takeIf { it > 0 } ?: host.resources.displayMetrics.widthPixels
        val screenH = root.height.takeIf { it > 0 } ?: host.resources.displayMetrics.heightPixels
        val gap = (10 * d).toInt()
        val handles = (30 * d).toInt()
        val top = (48 * d).toInt()
        val margin = (8 * d).toInt()
        val x = (anchor.centerX() - w / 2).coerceIn(margin, (screenW - w - margin).coerceAtLeast(margin))
        val upY = anchor.top - h - gap
        val goUp = upY >= top || anchor.bottom + handles + h > screenH - margin
        val y = (if (goUp) upY else anchor.bottom + handles).coerceIn(top, (screenH - h - margin).coerceAtLeast(top))
        above.value = goUp
        p.update(x, y, -1, -1)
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

    @Composable
    private fun Card() {
        val list = items.value
        val quick = list.take(QUICK)
        val rest = list.drop(QUICK)
        val scheme = MaterialTheme.colorScheme
        // It grows out of the picked words, like the other Obsi menus.
        val origin = if (above.value) TransformOrigin(0.5f, 1f) else TransformOrigin(0.5f, 0f)
        androidx.compose.animation.AnimatedVisibility(
            visible = list.isNotEmpty(),
            enter = scaleIn(initialScale = 0.9f, transformOrigin = origin) + fadeIn(),
            exit = fadeOut(),
        ) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = scheme.surfaceContainerHigh,
                shadowElevation = 8.dp,
                border = androidx.compose.foundation.BorderStroke(0.5.dp, scheme.outlineVariant.copy(alpha = 0.5f)),
                // Room around the card, so its shadow is not cut off at the window edge.
                modifier = Modifier.padding(14.dp).widthIn(min = 248.dp, max = 340.dp),
            ) {
                Column(Modifier.width(androidx.compose.foundation.layout.IntrinsicSize.Max)) {
                    Row(Modifier.padding(horizontal = 6.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        quick.forEach { Big(it, Modifier.width(BUTTON)) { onPick(it.id) } }
                        if (rest.isNotEmpty()) Big(SelectionItem(-1, if (more.value) "Less" else "More", Icons.Rounded.MoreHoriz), Modifier.width(BUTTON)) { more.value = !more.value }
                    }
                    AnimatedVisibility(visible = more.value, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                        Column {
                            HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.5f))
                            Column(Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState()).padding(vertical = 4.dp)) {
                                rest.forEach { Small(it) { onPick(it.id) } }
                            }
                        }
                    }
                }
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
    }
}
