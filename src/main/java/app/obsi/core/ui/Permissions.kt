package app.obsi.core.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.obsi.core.Brand
import app.obsi.core.ObsiHost

/** The Android permissions an Obsi app needs, each with what it is for. Only the ones this app asks for in its manifest. */
object AppPermissions {
    class Need(
        val key: String,
        val title: String,
        val why: String,
        val granted: (Context) -> Boolean,
        /** The page in Android's settings where you turn it on. */
        val page: (Context) -> Intent,
        /** A runtime permission, asked with Android's own pop-up first. */
        val runtime: String? = null,
    )

    private fun declared(ctx: Context): Set<String> = runCatching {
        ctx.packageManager.getPackageInfo(ctx.packageName, android.content.pm.PackageManager.GET_PERMISSIONS).requestedPermissions?.toSet()
    }.getOrNull().orEmpty()

    private fun pkg(ctx: Context) = Uri.parse("package:" + ctx.packageName)

    fun all(ctx: Context): List<Need> {
        val d = declared(ctx)
        val list = mutableListOf<Need>()
        if (Build.VERSION.SDK_INT >= 33 && "android.permission.POST_NOTIFICATIONS" in d) list += Need(
            "notifications", "Notifications",
            if (app.obsi.core.Brand.app == app.obsi.core.ObsiApp.Time) "Shows the timer with Stop and Switch, and asks how it went." else "Shows the play controls, downloads and updates.",
            granted = { androidx.core.app.NotificationManagerCompat.from(it).areNotificationsEnabled() },
            page = { Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, it.packageName) },
            runtime = "android.permission.POST_NOTIFICATIONS",
        )
        if ("android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS" in d) list += Need(
            "background", "Keep playing in the background", "Lets the queue and read aloud go on when the app is closed. Without it, Android may stop them.",
            granted = { it.getSystemService(android.os.PowerManager::class.java)?.isIgnoringBatteryOptimizations(it.packageName) == true },
            page = { Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkg(it)) },
        )
        if ("android.permission.REQUEST_INSTALL_PACKAGES" in d) list += Need(
            "install", "Install updates", "Lets ${Brand.name} install its own updates.",
            granted = { it.packageManager.canRequestPackageInstalls() },
            page = { Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, pkg(it)) },
        )
        if ("android.permission.SYSTEM_ALERT_WINDOW" in d) list += Need(
            "overlay", "Show on the lock screen", "Lets the player show by itself when the screen turns off.",
            granted = { android.provider.Settings.canDrawOverlays(it) },
            page = { Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkg(it)) },
        )
        return list
    }

    fun missing(ctx: Context): List<Need> = all(ctx).filterNot { it.granted(ctx) }

    /**
     * The permissions a feature you have on needs: showing on the lock screen only with the lock screen on,
     * installing updates only with update checks on, keeping on in the background only in an app that plays.
     */
    fun wanted(ctx: Context, s: app.obsi.core.data.AppSettings): List<Need> = all(ctx).filter { n ->
        when (n.key) {
            "overlay" -> s.lockScreen
            "install" -> s.autoCheckUpdates
            "background" -> Brand.app.timed
            else -> true
        }
    }

    private const val WEEK = 7L * 24 * 60 * 60 * 1000
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("obsi-core", Context.MODE_PRIVATE)

    /** True when the reminder has not been shown in the last week. */
    fun dueToAsk(ctx: Context): Boolean = System.currentTimeMillis() - prefs(ctx).getLong("permissionsAskedAt", 0L) >= WEEK

    fun markAsked(ctx: Context) { prefs(ctx).edit().putLong("permissionsAskedAt", System.currentTimeMillis()).apply() }

    fun open(ctx: Context, n: Need) {
        val i = n.page(ctx).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // Some phones do not have the exact page. Then the app's own settings page.
        runCatching { ctx.startActivity(i) }.onFailure {
            runCatching { ctx.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg(ctx)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }
}

/** Counts up each time you come back to the app, so what was turned on in Android's settings shows at once. */
@Composable
private fun rememberResumes(): Int {
    val ctx = LocalContext.current
    var n by remember { mutableIntStateOf(0) }
    val owner = remember {
        var c: Context = ctx
        while (c is android.content.ContextWrapper && c !is androidx.lifecycle.LifecycleOwner) c = c.baseContext
        c as? androidx.lifecycle.LifecycleOwner
    }
    DisposableEffect(owner) {
        val o = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) n++ }
        owner?.lifecycle?.addObserver(o)
        onDispose { owner?.lifecycle?.removeObserver(o) }
    }
    return n
}

/** Each permission with "On" when it is on, or an Allow button when it is not. Rows for a [GroupCard] or a [Section]. */
@Composable
fun PermissionList(onlyMissing: Boolean = false, only: List<AppPermissions.Need>? = null) {
    val ctx = LocalContext.current
    val resumes = rememberResumes()
    var asked by remember { mutableIntStateOf(0) }
    val all = remember(resumes, asked, only) { only ?: AppPermissions.all(ctx) }
    var pending by remember { mutableStateOf<AppPermissions.Need?>(null) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        // Android stops showing its pop-up after you say no twice. Then its settings page opens instead.
        if (!ok) pending?.let { AppPermissions.open(ctx, it) }
        asked++
    }
    all.forEach { n ->
        val on = n.granted(ctx)
        if (onlyMissing && on) return@forEach
        ListRow(n.title, n.why, value = if (on) "On" else null) {
            if (!on) RowAction("Allow", {
                val r = n.runtime
                if (r != null) { pending = n; ask.launch(r) } else AppPermissions.open(ctx, n)
            })
        }
    }
}

/**
 * Put once at the root of the app (WhatsNewAfterUpdate does). When a permission a feature you use needs is
 * still off, it asks, at most once a week, and never when you come back from a moment away (a file picker,
 * a settings page): only after the app was closed or away for a while. Turn it off in Settings › Permissions.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun PermissionsNag() {
    val ctx = LocalContext.current
    val host = ctx.applicationContext as ObsiHost
    val s by host.settings.state.collectAsState()
    val busy by LaunchSheets.busy.collectAsState()
    // Counts each time the app comes to the front after it was away for a while, not each pop-up or picker that closes.
    var opens by remember { mutableIntStateOf(1) }
    DisposableEffect(Unit) {
        val life = androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle
        var awayAt = 0L
        val o = androidx.lifecycle.LifecycleEventObserver { _, e ->
            when (e) {
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> awayAt = System.currentTimeMillis()
                androidx.lifecycle.Lifecycle.Event.ON_START -> if (awayAt > 0 && System.currentTimeMillis() - awayAt > AWAY_FOR) opens++
                else -> {}
            }
        }
        life.addObserver(o)
        onDispose { life.removeObserver(o) }
    }
    val resumes = rememberResumes()
    var seen by remember { mutableIntStateOf(0) }
    var open by remember { mutableStateOf(false) }
    // Waits for what's new, the crash report and the update sheet: one sheet at a time.
    if (opens > seen && busy.isEmpty()) {
        seen = opens
        if (s.onboarded && s.askPermissions && AppPermissions.dueToAsk(ctx) && AppPermissions.wanted(ctx, s).any { !it.granted(ctx) }) {
            AppPermissions.markAsked(ctx)
            open = true
        }
    }
    if (!open) return
    // All on now: the reminder closes by itself.
    val missing = remember(resumes, s.lockScreen, s.autoCheckUpdates) { AppPermissions.wanted(ctx, s).filterNot { it.granted(ctx) } }
    if (missing.isEmpty()) { open = false; return }
    val sheet = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true)
    SmoothSheet(onDismissRequest = { open = false }, sheetState = sheet) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = Space.l).padding(bottom = Space.l),
            verticalArrangement = Arrangement.spacedBy(Space.m),
        ) {
            SheetHeader("${Brand.name} needs these")
            GroupCard { PermissionList(onlyMissing = true, only = missing) }
            PillButton("Not now", { open = false }, tone = PillTone.Quiet)
            Caption("Asked at most once a week. To stop it: Settings › Permissions › Remind me.")
        }
    }
}

/** How long the app must be away before coming back counts as opening it again: a picker or a settings page is quicker. */
private const val AWAY_FOR = 10L * 60 * 1000
