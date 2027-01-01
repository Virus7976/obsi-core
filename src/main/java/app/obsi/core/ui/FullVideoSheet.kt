package app.obsi.core.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.obsi.core.source.SourceMapper

/**
 * "Find full video" on a passage whose full video is not known yet: looks for it now, with the only progress the
 * feature ever shows, here. Found: the full video opens at the same words and the sheet goes. Not found: says so,
 * and offers a YouTube search for the line.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun FullVideoSheet(clip: SourceMapper.Clip, t: Double, words: String, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    var round by remember(clip.id, t) { mutableIntStateOf(0) }
    // 0 looking, 1 nothing found, 2 no connection.
    var state by remember(clip.id, t) { mutableIntStateOf(0) }
    var opened by remember(clip.id, t) { mutableStateOf(false) }
    LaunchedEffect(clip.id, t, round) {
        state = 0
        val online = runCatching { ctx.getSystemService(android.net.ConnectivityManager::class.java)?.activeNetwork != null }.getOrDefault(true)
        val seg = SourceMapper.resolveAt(ctx, clip, t)
        if (seg != null) {
            if (!opened) { opened = true; SourceMapper.open(ctx, seg, clip.id, t) }
            onDismiss()
        } else state = if (online) 1 else 2
    }
    val short = words.trim().split(Regex("""\s+""")).let { w -> w.take(10).joinToString(" ") + if (w.size > 10) "…" else "" }
    SmoothSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SheetHeader("Find full video", "\u201C$short\u201D")
            when (state) {
                0 -> Row(Modifier.fillMaxWidth().padding(vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(12.dp))
                    Text("Looking for the video these words are from", style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
                }
                2 -> {
                    Text("No connection. Try again when you are online.", Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = onDismiss) { Text("Close") }
                        TextButton(onClick = { round++ }) { Text("Try again") }
                    }
                }
                else -> {
                    Text("No full video found", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "These words did not line up with any video found so far.",
                        style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant,
                    )
                    Button(onClick = { SourceMapper.searchYouTube(ctx, words); onDismiss() }, modifier = Modifier.fillMaxWidth()) { Text("Search YouTube for this line") }
                    TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) { Text("Close") }
                }
            }
        }
    }
}
