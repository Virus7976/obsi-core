package app.obsi.core.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.obsi.core.time.TimeClient

/**
 * The time chip of the other Obsi apps (design §7): "● School/Math · 25 min" while ObsiTime tracks
 * something, ticking once a minute only while the screen is in front. Tap it for Stop, Switch and Open
 * ObsiTime. With nothing tracked (or something else), [suggest] shows as "Track Learning/<course>?": one tap
 * starts it. Shows nothing when ObsiTime is not on the phone, or when there is nothing to say.
 */
@Composable
fun TimeChip(modifier: Modifier = Modifier, suggest: String? = null) {
    val context = LocalContext.current
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val now by TimeClient.now.collectAsState()
    val installed by TimeClient.installed.collectAsState()
    var clock by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(owner) {
        TimeClient.watch(context)
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            TimeClient.refresh(context)
            while (true) {
                clock = System.currentTimeMillis()
                // Wake on the next whole minute of the running time, not on a fixed beat.
                val start = TimeClient.now.value?.startMs ?: clock
                kotlinx.coroutines.delay(60_000L - ((clock - start) % 60_000L).coerceIn(0L, 59_999L))
            }
        }
    }
    if (!installed) return
    val running = now
    // Already tracking it (or a path under it): no offer.
    val offer = suggest?.takeIf { it.isNotBlank() && (running == null || !app.obsi.core.time.TimePaths.isUnder(running.path, it)) }
    if (running == null && offer == null) return
    var menu by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    val dot = running?.colour?.takeIf { it.isNotBlank() }?.let { runCatching { Color(android.graphics.Color.parseColor(it)) }.getOrNull() } ?: scheme.primary
    Box(modifier) {
        Surface(
            onClick = { if (running == null && offer != null) TimeClient.start(context, offer) else menu = true },
            shape = CircleShape,
            color = scheme.surfaceContainerHigh,
            modifier = Modifier.heightIn(min = 32.dp).widthIn(max = 280.dp),
        ) {
            Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                PathDot(if (running != null) dot else scheme.outline, size = 8)
                Spacer(Modifier.width(8.dp))
                Text(
                    if (running != null) running.line(clock) else "Track $offer?",
                    style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            if (offer != null) DropdownMenuItem(text = { Text("Track $offer") }, onClick = { menu = false; TimeClient.start(context, offer) })
            if (running != null) DropdownMenuItem(text = { Text("Stop") }, onClick = { menu = false; TimeClient.stop(context) })
            DropdownMenuItem(text = { Text("Switch…") }, onClick = { menu = false; TimeClient.openPicker(context) })
            DropdownMenuItem(text = { Text("Open ObsiTime") }, onClick = { menu = false; TimeClient.open(context) })
        }
    }
}
