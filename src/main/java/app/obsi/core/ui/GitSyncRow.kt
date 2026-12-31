package app.obsi.core.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import app.obsi.core.data.AppSettings
import app.obsi.core.obsidian.GitSync
import app.obsi.core.obsidian.GitSyncPlan
import app.obsi.core.obsidian.SyncPlan
import app.obsi.core.Brand
import app.obsi.core.ObsiApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Where sync stands now, looked up off the main thread: again when a request goes out or GitSync answers
 * ([GitSync.changes]), and once a minute so "2 min ago" moves on. Null until the first look is done.
 */
@Composable
fun rememberGitSyncInfo(s: AppSettings): GitSync.Info? {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(60_000L); tick++ } }
    val changed by GitSync.changes.collectAsState()
    val info by produceState<GitSync.Info?>(null, s.gitSync, s.vault, s.vaultFolders, tick, changed) {
        value = withContext(Dispatchers.IO) { runCatching { GitSync.info(ctx, s) }.getOrNull() }
    }
    return info
}

/**
 * Settings › Sync: every choice about syncing the vault with GitSync. One choice for every Obsi app (they
 * travel with the shared settings). With GitSync not on the phone it says so and offers it.
 */
@Composable
fun GitSyncSection(s: AppSettings, set: ((AppSettings) -> AppSettings) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val i = rememberGitSyncInfo(s) ?: return
    var modeMenu by remember { mutableStateOf(false) }
    var pushMenu by remember { mutableStateOf(false) }
    var everyMenu by remember { mutableStateOf(false) }
    var priorityMenu by remember { mutableStateOf<ObsiApp?>(null) }
    // The Obsi apps on this phone, this one first.
    val apps = remember { listOf(Brand.app) + Brand.others.filter { it.installed(ctx) } }
    val syncNow: () -> Unit = { scope.launch { withContext(Dispatchers.IO) { GitSync.request(ctx, manual = true) } } }
    // Read again on each return to the page, so the row goes once GitSync's battery is set to Unrestricted.
    var resumed by remember { mutableIntStateOf(0) }
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(owner) {
        val o = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) resumed++ }
        owner.lifecycle.addObserver(o)
        onDispose { owner.lifecycle.removeObserver(o) }
    }
    val asleep by produceState(i.asleep, i, resumed) { value = withContext(Dispatchers.IO) { GitSync.asleep(ctx) } }

    Section("GitSync") {
        if (!i.installed) {
            ListRow(
                "Get GitSync", "Syncs your vault with git. Free on Google Play and F-Droid.",
                icon = Icons.AutoMirrored.Rounded.OpenInNew,
                onClick = { openGitSyncPage(ctx) },
            )
        }
        Box {
            ListRow(
                "Sync with GitSync",
                when (s.gitSync) { "on" -> "Always"; "off" -> "Never"; else -> "When your vault folder is a git repo" },
                icon = Icons.Rounded.Sync,
                value = GitSyncPlan.modeLabel(s.gitSync),
                onClick = { modeMenu = true },
            )
            DrawerMenu(modeMenu, { modeMenu = false }) {
                GitSyncPlan.MODES.forEach { (k, label) ->
                    MenuItem(text = { Text(label) }, selected = k == s.gitSync, onClick = {
                        modeMenu = false
                        set { it.copy(gitSync = k) }
                        GitSync.changed()
                    })
                }
            }
        }
        if (i.installed) {
            ListRow(
                "Sync now", i.line,
                subtitleColor = if (i.problem) MaterialTheme.colorScheme.error else Color.Unspecified,
                onClick = if (i.on) syncNow else null,
            )
            ListRow(
                "Open GitSync", "Wakes GitSync and syncs. Use it when a sync did not go.",
                onClick = { GitSync.openAndSync(ctx) },
            )
            if (asleep) {
                ListRow(
                    "Let GitSync sync on its own", "Set GitSync's battery to Unrestricted. Then syncs never need a tap.",
                    icon = Icons.Rounded.BatteryChargingFull,
                    onClick = { GitSync.openBatterySettings(ctx) },
                )
            }
        }
    }
    if (!i.installed) return

    Section("When") {
        ListRow(
            "Pull before saving", "After 10 min with no sync, get the computer's changes first.",
            onClick = { set { it.copy(syncPullFirst = !it.syncPullFirst) } },
            trailing = { Switch(checked = s.syncPullFirst, onCheckedChange = { v -> set { it.copy(syncPullFirst = v) } }) },
        )
        Box {
            ListRow(
                "Push after saving", "Once saving stops, send it to git.",
                value = if (s.syncPushAfter) GitSyncPlan.pushDelayLabel(s.syncPushDelay) else "Off",
                onClick = { pushMenu = true },
            )
            DrawerMenu(pushMenu, { pushMenu = false }) {
                GitSyncPlan.PUSH_DELAYS.forEach { (sec, label) ->
                    MenuItem(text = { Text(label) }, selected = s.syncPushAfter && s.syncPushDelay == sec, onClick = {
                        pushMenu = false
                        set { it.copy(syncPushAfter = true, syncPushDelay = sec) }
                    })
                }
                MenuItem(text = { Text("Off") }, selected = !s.syncPushAfter, onClick = {
                    pushMenu = false
                    set { it.copy(syncPushAfter = false) }
                })
            }
        }
        ListRow(
            "Sync when you leave the app", "Sends what you saved that is not synced yet.",
            onClick = { set { it.copy(syncOnLeave = !it.syncOnLeave) } },
            trailing = { Switch(checked = s.syncOnLeave, onCheckedChange = { v -> set { it.copy(syncOnLeave = v) } }) },
        )
        ListRow(
            "Sync when you open the app", "Each time, unless a sync ran in the last minute.",
            onClick = { set { it.copy(syncOnOpen = !it.syncOnOpen) } },
            trailing = { Switch(checked = s.syncOnOpen, onCheckedChange = { v -> set { it.copy(syncOnOpen = v) } }) },
        )
        ListRow(
            "Sync when you unlock the phone", "High priority apps only. A quiet notification lets Android allow it; swipe it away and it stays away.",
            onClick = { set { it.copy(syncOnUnlock = !it.syncOnUnlock) } },
            trailing = { Switch(checked = s.syncOnUnlock, onCheckedChange = { v -> set { it.copy(syncOnUnlock = v) } }) },
        )
        Box {
            ListRow(
                "Sync every", "High priority apps only, while the screen is on.",
                value = SyncPlan.everyLabel(s.syncEveryMin),
                onClick = { everyMenu = true },
            )
            DrawerMenu(everyMenu, { everyMenu = false }) {
                SyncPlan.EVERY.forEach { min ->
                    MenuItem(text = { Text(SyncPlan.everyLabel(min)) }, selected = s.syncEveryMin == min, onClick = {
                        everyMenu = false
                        set { it.copy(syncEveryMin = min) }
                    })
                }
            }
        }
    }

    // One list for every Obsi app on the phone: the High one keeps the vault fresh, the rest wait to be opened.
    Section("Priority", footer = "High syncs on unlock and on the timer, even when closed. Normal syncs when you open it. Off syncs only when you tap Sync now.") {
        apps.forEach { a ->
            val p = SyncPlan.priority(s, a)
            Box {
                ListRow(a.title, if (a == Brand.app) "This app" else null, value = p.label, onClick = { priorityMenu = a })
                DrawerMenu(priorityMenu == a, { priorityMenu = null }) {
                    SyncPlan.Priority.entries.forEach { choice ->
                        MenuItem(text = { Text(choice.label) }, selected = p == choice, onClick = {
                            priorityMenu = null
                            set { SyncPlan.withPriority(it, a, choice) }
                        })
                    }
                }
            }
        }
    }

    Section("Notifications") {
        ListRow(
            "Show sync in notifications", "When you tap Sync now: Syncing, then Synced. Syncs that run by themselves show only a failure, at most every few hours.",
            onClick = { set { it.copy(syncNotice = !it.syncNotice) } },
            trailing = { Switch(checked = s.syncNotice, onCheckedChange = { v -> set { it.copy(syncNotice = v) } }) },
        )
    }
}

/** GitSync's store page: Google Play when it is on the phone, else the web. */
private fun openGitSyncPage(ctx: android.content.Context) {
    fun view(url: String) = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        ctx.startActivity(view("market://details?id=com.viscouspot.gitsync"))
    } catch (e: android.content.ActivityNotFoundException) {
        runCatching { ctx.startActivity(view("https://play.google.com/store/apps/details?id=com.viscouspot.gitsync")) }
    }
}
