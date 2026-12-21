package app.obsi.core.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.obsi.core.ai.AutoTags

/**
 * Settings › AI service: tagging the library in the background ([AutoTags]). While it runs, how far it is.
 * Otherwise "Tag untagged articles now" with how many have none, and after a run what it did, with Undo.
 * Shows nothing in an app that does not tag its library. Starts with a [RowDivider] when it shows.
 */
@Composable
fun AutoTagsRows() {
    val host = AutoTags.host ?: return
    val ctx = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val running by AutoTags.progress.collectAsState()
    val result by AutoTags.result.collectAsState()
    val last by AutoTags.lastRun.collectAsState()
    val left = remember(running, result) { AutoTags.untaggedCount() }
    val r = running
    if (r != null) {
        RowDivider()
        ListRow(AutoTags.progressLine(r, host.nouns), "One every few seconds, while the app is open.") {
            CircularProgressIndicator(Modifier.size(20.dp).padding(end = 8.dp), strokeWidth = 2.dp)
        }
        return
    }
    if (left == 0 && result.isBlank()) return
    RowDivider()
    ListRow(
        if (left > 0) "Tag untagged ${host.nouns} now" else "Untagged ${host.nouns}",
        result.ifBlank {
            (if (left == 1) "1 has no tags. " else "$left have no tags. ") + "AI picks a few for each, your own tags first."
        },
        titleColor = if (left > 0) scheme.primary else Color.Unspecified,
        onClick = if (left > 0) ({ AutoTags.tagAllNow(ctx) }) else null,
        trailing = if (last.isNotEmpty()) ({ TextButton(onClick = { AutoTags.undoLastRun(ctx) }) { Text("Undo") } }) else null,
    )
}
