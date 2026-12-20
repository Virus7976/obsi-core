package app.obsi.core.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import app.obsi.core.data.AppSettings
import app.obsi.core.obsidian.GitSync
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings › Obsidian › Git: "Sync with GitSync". Shown when GitSync is on the phone (or the setting was turned
 * on and GitSync is gone since, to say so). The line under it says when a sync was last asked for, or what went
 * wrong. The choice is one for every Obsi app (it travels with the shared settings).
 */
@Composable
fun GitSyncSection(s: AppSettings, set: ((AppSettings) -> AppSettings) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    // "2 min ago" moves on while the page is open.
    LaunchedEffect(Unit) { while (true) { delay(60_000L); tick++ } }
    val info by produceState<GitSync.Info?>(null, s.gitSync, s.vault, s.vaultFolders, tick) {
        value = withContext(Dispatchers.IO) { runCatching { GitSync.info(ctx, s) }.getOrNull() }
    }
    val i = info ?: return
    if (!i.installed && s.gitSync != "on") return
    fun turn(on: Boolean) {
        set { it.copy(gitSync = if (on) "on" else "off") }
        GitSync.changed()
    }
    Section("Git") {
        ListRow(
            "Sync with GitSync", i.line,
            icon = Icons.Rounded.Sync,
            subtitleColor = if (i.problem) MaterialTheme.colorScheme.error else Color.Unspecified,
            onClick = { turn(!i.on) },
        ) {
            val pkg = if (i.problem) GitSync.installedPackage(ctx) else null
            if (pkg != null) TextButton(onClick = {
                ctx.packageManager.getLaunchIntentForPackage(pkg)?.let { ctx.startActivity(it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                // GitSync is awake now that it is open: ask again, so one tap fixes it.
                scope.launch { delay(2_000L); withContext(Dispatchers.IO) { GitSync.request(ctx) }; tick++ }
            }) { Text("Open GitSync") }
            else if (i.on) TextButton(onClick = {
                scope.launch { withContext(Dispatchers.IO) { GitSync.request(ctx) }; tick++ }
            }) { Text("Sync now") }
            Switch(checked = i.on, onCheckedChange = { turn(it) })
        }
    }
}
