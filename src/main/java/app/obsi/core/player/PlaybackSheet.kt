package app.obsi.core.player

import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.obsi.core.data.Transcripts
import app.obsi.core.data.Usual
import app.obsi.core.ui.SmoothSheet
import kotlinx.coroutines.delay

/** What the speed menu offers, as YouTube does. */
val PlaybackSpeeds = listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f, 3f)

/** "Off", "12:30 left" or "End of video", for the menu row. [noun] is "video" or "lesson". */
fun sleepText(at: Long, now: Long = System.currentTimeMillis(), noun: String = "video"): String =
    PlayerRules.sleepText(at, now, "End of $noun")

/**
 * "1.5x · Skip quiet · 12:30 left · Loop": what the speed, quiet parts, timer and loop are set to, for a menu row.
 * Empty when all are off.
 */
fun playbackSummary(
    speed: Float, sleepAt: Long, looping: Boolean, noun: String = "video", now: Long = System.currentTimeMillis(),
    skipQuiet: Boolean = false,
): String = listOfNotNull(
    PlayerRules.speedText(speed).takeIf { speed != 1f },
    "Skip quiet".takeIf { skipQuiet },
    sleepText(sleepAt, now, noun).takeIf { sleepAt != 0L },
    "Loop".takeIf { looping },
).joinToString(" · ")

/** Speed, sleep timer and loop, in one sheet. [noun] is "video" or "lesson". */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PlaybackSheet(host: PlayerHost, onDismiss: () -> Unit, noun: String = "video") {
    val ps by host.state.collectAsState()
    val sleepAt by host.sleepAt.collectAsState()
    val sleepMinutes by host.sleepMinutes.collectAsState()
    val loop by host.loop.collectAsState()
    val skipQuiet by host.skipSilence.collectAsState()
    val part by host.abLoop.collectAsState()
    val partStart by host.loopStart.collectAsState()
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    // Ticks only while a timer is set and the screen is in front.
    LaunchedEffect(sleepAt, owner) {
        if (sleepAt <= 0) return@LaunchedEffect
        owner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            while (true) { now = System.currentTimeMillis(); delay(1000) }
        }
    }
    val scheme = MaterialTheme.colorScheme
    SmoothSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 24.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Speed", style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PlaybackSpeeds.forEach { s ->
                    FilterChip(selected = ps.speed == s, onClick = { host.setSpeed(s) }, label = { Text(if (s == 1f) "Normal" else PlayerRules.speedText(s)) })
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Skip quiet parts", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Jumps over pauses, so it takes less time.",
                        style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
                    )
                }
                Switch(checked = skipQuiet, onCheckedChange = { host.setSkipSilence(it) })
            }
            Spacer(Modifier.size(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Sleep timer", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                if (sleepAt != 0L) Text(sleepText(sleepAt, now, noun), style = MaterialTheme.typography.labelLarge, color = scheme.primary)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val ctx = androidx.compose.ui.platform.LocalContext.current
                val all = listOf(0 to "Off", 10 to "10 min", 15 to "15 min", 20 to "20 min", 30 to "30 min", 45 to "45 min", 60 to "1 hour", PlayerHost.SLEEP_AT_END to "End of $noun")
                // The timer you set last comes right after Off, so the usual one is the first tap.
                val last = remember { Usual.get(ctx, Usual.SLEEP)?.toIntOrNull() }
                val usual = all.firstOrNull { it.first == last && it.first != 0 }
                val picks = if (usual == null) all else listOf(all.first(), usual) + all.drop(1).filter { it != usual }
                picks.forEach { (m, label) ->
                    val on = when (m) {
                        0 -> sleepAt == 0L
                        PlayerHost.SLEEP_AT_END -> sleepAt == PlayerHost.SLEEP_AT_END.toLong()
                        else -> sleepAt > 0L && sleepMinutes == m
                    }
                    FilterChip(selected = on, onClick = { host.setSleep(m); if (m != 0) Usual.set(ctx, Usual.SLEEP, m.toString()) }, label = { Text(label) })
                }
            }
            Spacer(Modifier.size(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Loop", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                val r = part
                val status = when {
                    loop -> "Whole $noun"
                    r != null -> Transcripts.formatTime(r.start) + " to " + Transcripts.formatTime(r.end)
                    partStart != null -> "From " + Transcripts.formatTime(partStart ?: 0.0)
                    else -> null
                }
                if (status != null) Text(status, style = MaterialTheme.typography.labelLarge, color = scheme.primary)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !loop && part == null && partStart == null, onClick = { host.loopOff() }, label = { Text("Off") })
                FilterChip(selected = loop, onClick = { host.setLoop(!loop) }, label = { Text("Whole $noun") })
                FilterChip(
                    selected = partStart != null || part != null,
                    onClick = { host.markLoopStart(ps.positionSec) },
                    label = { Text("A: start here") },
                )
                FilterChip(
                    selected = part != null,
                    enabled = partStart != null && PlayerRules.loopRange(partStart ?: 0.0, ps.positionSec) != null,
                    onClick = { host.markLoopEnd(ps.positionSec) },
                    label = { Text("B: end here") },
                )
            }
            Text(
                "Set A, let it play, then set B. That part plays again and again.",
                style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
            )
        }
    }
}
