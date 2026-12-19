package app.obsi.core.ui

import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.obsi.core.Brand
import app.obsi.core.ObsiApp
import app.obsi.core.share.SharedBackup
import kotlinx.coroutines.launch

/** What must be typed again after a restore on a new phone or a new install: these are locked to the old one. */
const val KEYS_AFTER_RESTORE = "the AI service key, movie site keys and passwords for course folders"

/**
 * The file picker, opened at Documents/Obsi Backups, where the automatic backups are. After a reinstall the
 * app cannot list that folder by itself any more (Android only shows an app the files it made), so the
 * person picks the file there.
 */
private class OpenBackup : ActivityResultContracts.OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>): Intent = super.createIntent(context, input).apply {
        if (android.os.Build.VERSION.SDK_INT >= 26) runCatching {
            putExtra(
                android.provider.DocumentsContract.EXTRA_INITIAL_URI,
                android.provider.DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:" + app.obsi.core.AutoBackup.PLACE),
            )
        }
    }
}

/**
 * Save every Obsi app to one file, or put one back. Shown in Settings › Backup of each app, and the
 * same in all of them: any app can save or restore all of them.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupPanel(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme
    var busy by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var restoreFrom by remember { mutableStateOf<Pair<android.net.Uri, List<ObsiApp>>?>(null) }
    // This app's part of a restore, waiting to go in, with what happened to the other apps.
    var ready by remember { mutableStateOf<Pair<SharedBackup.Result, Report>?>(null) }
    var loading by remember { mutableStateOf(false) }

    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = "Saving…"
        scope.launch {
            message = runCatching { SharedBackup.backupAll(context, uri) }.fold(
                { r -> listOfNotNull("Saved ${names(r.apps)}. ${r.files} files, ${size(r.bytes)}.", SharedBackup.skippedText(r.tooBig)).joinToString(" ") },
                { "Could not save the backup. ${it.message.orEmpty()}".trim() },
            )
            busy = null
        }
    }
    val picker = rememberLauncherForActivityResult(OpenBackup()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val apps = SharedBackup.appsIn(context, uri)
            if (apps.isEmpty()) message = "That file is not an Obsi backup."
            else restoreFrom = uri to apps
        }
    }
    fun pick() = picker.launch(arrayOf("application/zip", "application/octet-stream"))

    Column(modifier.fillMaxWidth()) {
        Section(
            "Backup file",
            footer = "One file holds every Obsi app on this phone: settings, libraries, highlights, review, stats and notes. " +
                "Downloaded videos, Bibles and speech models are not in it. Keep the file private. " +
                "Keys and passwords are locked to this phone: after a new install or on a new phone, type $KEYS_AFTER_RESTORE again.",
        ) {
            ListRow("Save a backup", icon = Icons.Rounded.Save, onClick = { if (busy == null) saver.launch("Obsi backup ${java.time.LocalDate.now()}.zip") })
            ListRow("Put one back", "Automatic ones are in ${app.obsi.core.AutoBackup.PLACE}", icon = Icons.Rounded.Restore, onClick = { if (busy == null) pick() })
        }

        // ----- Every day, by itself -----
        val host = context.applicationContext as? app.obsi.core.ObsiHost
        val s = host?.settings?.state?.let { st -> st.collectAsState() }?.value
        if (host != null && s != null) {
            var last by remember { mutableStateOf(app.obsi.core.AutoBackup.lastAt(context)) }
            Section(
                "Every day",
                footer = "Into ${app.obsi.core.AutoBackup.PLACE} on this phone, never the vault. The newest 3 are kept, without book files and keys.",
            ) {
                ListRow(
                    "Save a backup every day", icon = Icons.Rounded.Backup,
                    onClick = { host.settings.update { it.copy(autoBackup = !it.autoBackup) } },
                ) { Switch(checked = s.autoBackup, onCheckedChange = { v -> host.settings.update { it.copy(autoBackup = v) } }) }
                if (s.autoBackup) {
                    ListRow(
                        "Save one now", icon = Icons.Rounded.Save,
                        value = if (last > 0) java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(last)) else null,
                        onClick = {
                            if (busy != null) return@ListRow
                            busy = "Saving…"
                            scope.launch {
                                val name = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { app.obsi.core.AutoBackup.save(context) }.getOrNull() }
                                last = app.obsi.core.AutoBackup.lastAt(context)
                                message = if (name != null) "Saved $name in ${app.obsi.core.AutoBackup.PLACE}." else "Could not save it."
                                busy = null
                            }
                        },
                    )
                    var copyName by remember { mutableStateOf(app.obsi.core.AutoBackup.copyFolderName(context)) }
                    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
                        if (tree == null) return@rememberLauncherForActivityResult
                        app.obsi.core.AutoBackup.setCopyFolder(context, tree)
                        copyName = app.obsi.core.AutoBackup.copyFolderName(context)
                        message = "Once a week a backup is also copied to ${copyName ?: "that folder"}. The first goes with the next backup."
                    }
                    ListRow(
                        "Also copy to a folder", "Once a week, to an SD card or a cloud folder, so a lost phone does not take the backups with it.",
                        icon = Icons.Rounded.Backup, value = copyName ?: "Off",
                        onClick = { runCatching { folderPicker.launch(null) } },
                    )
                    if (copyName != null) ListRow("Stop copying to ${copyName}", icon = Icons.Rounded.Backup, onClick = {
                        app.obsi.core.AutoBackup.setCopyFolder(context, null)
                        copyName = null
                    })
                    ListRow("Put the newest back", icon = Icons.Rounded.History, onClick = {
                        if (busy != null) return@ListRow
                        scope.launch {
                            val uri = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { app.obsi.core.AutoBackup.newest(context) }.getOrNull() }
                            if (uri == null) {
                                // A new install cannot see the files an older one saved: pick it in the folder.
                                message = "Pick a backup in ${app.obsi.core.AutoBackup.PLACE}."
                                pick()
                            } else restoreFrom = uri to SharedBackup.appsIn(context, uri)
                        }
                    })
                }
            }
        }

        // ----- The same library on every device -----
        if (host != null && s != null) {
            var syncAt by remember { mutableStateOf(app.obsi.core.share.DeviceSync.lastAt(context)) }
            val hasVault = app.obsi.core.obsidian.VaultNotes.hasVault(s)
            Section(
                "Your devices",
                footer = if (!hasVault) "Pick your vault folder first, in Settings › Obsidian."
                else "Through ${app.obsi.core.obsidian.ObsiFolder.of(s, "Sync")} in your vault. Turn it on in each device.",
            ) {
                ListRow(
                    "Same library on all your devices", icon = Icons.Rounded.Sync,
                    onClick = { host.settings.update { it.copy(deviceSync = !it.deviceSync) } },
                ) { Switch(checked = s.deviceSync, onCheckedChange = { v -> host.settings.update { it.copy(deviceSync = v) } }) }
                if (s.deviceSync && hasVault) ListRow(
                    "Sync now",
                    value = if (syncAt > 0) java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(syncAt)) else null,
                    onClick = {
                        if (busy != null) return@ListRow
                        busy = "Syncing…"
                        scope.launch {
                            val n = runCatching { app.obsi.core.share.DeviceSync.syncAll(context) }.getOrDefault(0)
                            syncAt = app.obsi.core.share.DeviceSync.lastAt(context)
                            message = if (n == 0) "Up to date." else "$n changes from your other devices."
                            busy = null
                        }
                    },
                )
            }
        }

        if (busy != null || message != null) GroupCard(Modifier.padding(horizontal = Space.gutter, vertical = Space.s)) {
            busy?.let { b -> ListRow(b) { CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp) } }
            if (busy == null) message?.let { m -> ListRow(m) }
        }
    }

    restoreFrom?.let { (uri, apps) ->
        val here = apps.filter { it == Brand.app || it.installed(context) }
        val missing = apps - here.toSet()
        val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        SmoothSheet(onDismissRequest = { restoreFrom = null }, sheetState = sheet) {
            Column(
                Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = Space.l).padding(bottom = Space.l),
                verticalArrangement = Arrangement.spacedBy(Space.m),
            ) {
                SheetHeader("Put this backup back?")
                Text(
                    "This replaces the settings, libraries and highlights in ${names(here)}. Those apps close and start again.",
                    style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant,
                )
                if (missing.isNotEmpty()) NoticeCard(
                    "${names(missing)} ${if (missing.size == 1) "is" else "are"} not on this phone, so ${if (missing.size == 1) "it is" else "they are"} skipped. " +
                        "Install ${if (missing.size == 1) "it" else "them"} first to put ${if (missing.size == 1) "it" else "them"} back too.",
                )
                NoticeCard("After a new install or on a new phone, type $KEYS_AFTER_RESTORE again.", tone = NoticeTone.Info)
                PillButton("Put it back", {
                    restoreFrom = null
                    busy = "Putting it back…"
                    scope.launch {
                        val r = runCatching { SharedBackup.restoreAll(context, uri) }
                        busy = null
                        r.onSuccess { done ->
                            val report = Report.build("Backup put back") {
                                done.apps.forEach { done("Put back ${it.title}.") }
                                done.failed.forEach { failed("${it.title} did not take it. Open ${it.title} once, then try again.") }
                                done.skipped.forEach { warn("${it.title} is not on this phone, so it was skipped.") }
                                summary = "${Report.count(done.files, "file")} in the backup."
                            }
                            // This app's own part goes in only as it closes, so nothing it holds now is saved over it.
                            if (done.own != null) ready = done to report
                            else { message = "Put back ${names(done.apps)}."; Reports.show(report) }
                        }.onFailure {
                            message = null
                            Reports.show(Report.build("Backup not put back") { failed(it.message?.let { m -> "Could not read it: $m" } ?: "Could not read the backup.") })
                        }
                    }
                })
                PillButton("Cancel", { restoreFrom = null }, tone = PillTone.Quiet)
            }
        }
    }

    ready?.let { (result, report) ->
        // It cannot be swiped away: this app's part is put in only by the button.
        val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { it != SheetValue.Hidden })
        SmoothSheet(onDismissRequest = {}, sheetState = sheet) {
            Column(
                Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = Space.l).padding(bottom = Space.l),
                verticalArrangement = Arrangement.spacedBy(Space.s),
            ) {
                SheetHeader("Ready to put back")
                report.lines.forEach { Text("• " + it.text, style = MaterialTheme.typography.bodyMedium) }
                NoticeCard("Type $KEYS_AFTER_RESTORE again if this is a new phone or a new install.", tone = NoticeTone.Info)
                PillButton(if (loading) "Putting it back…" else "Close ${Brand.app.title} and load it", {
                    val own = result.own ?: return@PillButton
                    if (loading) return@PillButton
                    loading = true
                    SharedBackup.loadOwnAndClose(context, own) { e ->
                        loading = false
                        ready = null
                        Reports.show(Report.build("Backup not put back") { failed("Could not put ${Brand.app.title} back: ${e.message ?: "the file is broken"}.") })
                    }
                }, enabled = !loading)
                Caption("${Brand.app.title} closes. Open it again to see your backup.")
            }
        }
    }
}

private fun names(apps: List<ObsiApp>): String = apps.map { it.title }.let {
    when (it.size) { 0 -> "nothing"; 1 -> it[0]; else -> it.dropLast(1).joinToString(", ") + " and " + it.last() }
}

private fun size(bytes: Long): String = when {
    bytes >= 1024 * 1024 -> "%.1f MB".format(bytes / 1048576.0)
    bytes >= 1024 -> "${bytes / 1024} KB"
    else -> "$bytes bytes"
}
