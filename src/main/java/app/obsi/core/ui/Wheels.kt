package app.obsi.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlin.math.abs

private val ROW = 56.dp

/**
 * A scroll wheel of numbers, like a clock app's timer: flick it, and the number in the middle is the one
 * picked. The rows above and below show faintly, so you see where you are.
 */
@Composable
fun Wheel(
    count: Int,
    value: Int,
    onValue: (Int) -> Unit,
    modifier: Modifier = Modifier,
    label: (Int) -> String = { it.toString().padStart(2, '0') },
) {
    if (count <= 0) return
    val scheme = MaterialTheme.colorScheme
    val state = rememberLazyListState(initialFirstVisibleItemIndex = value.coerceIn(0, count - 1))
    val fling = rememberSnapFlingBehavior(lazyListState = state, snapPosition = SnapPosition.Center)
    val centre by remember {
        derivedStateOf {
            val info = state.layoutInfo
            val mid = (info.viewportStartOffset + info.viewportEndOffset) / 2
            info.visibleItemsInfo.minByOrNull { abs(it.offset + it.size / 2 - mid) }?.index ?: -1
        }
    }
    val pick by rememberUpdatedState(onValue)
    LaunchedEffect(state) { snapshotFlow { centre }.distinctUntilChanged().collect { if (it >= 0) pick(it) } }
    // Set from outside (a new count, or a value typed elsewhere): turn the wheel there.
    LaunchedEffect(value, count) {
        val v = value.coerceIn(0, count - 1)
        if (!state.isScrollInProgress && centre != v) state.scrollToItem(v)
    }
    Box(modifier.height(ROW * 3).clip(RoundedCornerShape(Radius.tile)).background(scheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
        LazyColumn(state = state, flingBehavior = fling, contentPadding = PaddingValues(vertical = ROW), modifier = Modifier.fillMaxWidth()) {
            items(count) { i ->
                val on = i == centre
                Box(Modifier.fillMaxWidth().height(ROW), contentAlignment = Alignment.Center) {
                    Text(
                        label(i), Modifier.alpha(if (on) 1f else 0.35f), textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.headlineMedium.copy(fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal, fontSize = if (on) 34.sp else 26.sp),
                        color = scheme.onSurface, maxLines = 1,
                    )
                }
            }
        }
    }
}

/** Hours, minutes and seconds as three wheels. [sec] is the time; [onSec] gets the new one as you turn. */
@Composable
fun TimeWheels(sec: Double, onSec: (Double) -> Unit, modifier: Modifier = Modifier, maxHours: Int = 6) {
    val t = sec.coerceAtLeast(0.0).toInt()
    val h = t / 3600
    val m = t / 60 % 60
    val s = t % 60
    fun put(nh: Int = h, nm: Int = m, ns: Int = s) = onSec((nh * 3600 + nm * 60 + ns).toDouble())
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        Wheel(maxHours + 1, h, { put(nh = it) }, Modifier.weight(0.8f)) { it.toString() }
        Colon()
        Wheel(60, m, { put(nm = it) }, Modifier.weight(1f))
        Colon()
        Wheel(60, s, { put(ns = it) }, Modifier.weight(1f))
    }
}

@Composable
private fun Colon() = Text(":", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

/** A sheet that asks for a time with [TimeWheels]. */
@Composable
fun TimeSheet(
    title: String,
    startSec: Double,
    onDismiss: () -> Unit,
    onSave: (Double) -> Unit,
    caption: String? = null,
    saveLabel: String = "Save",
) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var sec by remember { mutableDoubleStateOf(startSec.coerceAtLeast(0.0)) }
    SmoothSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(Modifier.navigationBarsPadding().padding(horizontal = Space.gutter).padding(bottom = Space.l)) {
            SheetHeader(title, null)
            Row(Modifier.fillMaxWidth().padding(bottom = Space.xs), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                listOf("Hours" to 0.8f, "" to 0.05f, "Minutes" to 1f, "" to 0.05f, "Seconds" to 1f).forEach { (l, w) ->
                    Text(l, Modifier.weight(w), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            TimeWheels(sec, { sec = it })
            Box(Modifier.height(Space.xl).width(1.dp))
            PillButton(saveLabel, onClick = { onSave(sec); onDismiss() })
            caption?.let { Caption(it) }
        }
    }
}
