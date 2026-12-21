package app.obsi.core.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import app.obsi.core.Brand
import app.obsi.core.ObsiApp
import app.obsi.core.ObsiHost
import app.obsi.core.WorkNotice
import app.obsi.core.notify.NoticeIds
import app.obsi.core.notify.ObsiNotify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/** Where one Obsi app is in "Update all Obsi apps". */
sealed interface AllStep {
    data object Idle : AllStep
    /** In the queue, after the app before it. */
    data object Waiting : AllStep
    data class Downloading(val done: Long, val total: Long) : AllStep
    /** Handed to Android; its Install prompt may be up. */
    data object Installing : AllStep
    /** Android's prompt came while this app was out of sight: a tap shows it. */
    data object NeedsTap : AllStep
    data object Done : AllStep
    /** This app itself: its own update flow took over, as it goes last. */
    data object HandedToSelf : AllStep
    data class Failed(val message: String) : AllStep
    /** Its release could not be read without a token this app does not have. That app updates itself. */
    data object OwnAppOnly : AllStep
}

/** One installed Obsi app: its version on the phone and the newest one out. */
data class ObsiAppUpdate(
    val app: ObsiApp,
    val installed: String,
    val newest: String? = null,
    val info: UpdateInfo? = null,
    val step: AllStep = AllStep.Idle,
)

/** The choices behind "Update all Obsi apps", kept apart from Android so they are tested. */
object UpdateAllPlan {
    /** Android's install failure, in words. Its own message is code ("INSTALL_FAILED_..."), never shown. */
    fun failText(status: Int, title: String): String = when (status) {
        PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
            "This $title was installed from somewhere else. Uninstall it, then install it from GitHub once."
        PackageInstaller.STATUS_FAILURE_STORAGE -> "Not enough space on the phone."
        PackageInstaller.STATUS_FAILURE_BLOCKED -> "Android blocked the install."
        PackageInstaller.STATUS_FAILURE_INVALID -> "The download was damaged. Try again."
        else -> "The install did not finish. Try again."
    }

    /** Out of date: a newer version is out than the one on the phone. */
    fun isBehind(u: ObsiAppUpdate): Boolean = u.newest != null && u.info != null && SelfUpdate.newer(u.newest, u.installed)

    /**
     * The apps to update, in order: the others first, in the usual order of the apps, and [self] last, because
     * installing itself closes it and nothing after it would run.
     */
    fun order(rows: List<ObsiAppUpdate>, self: ObsiApp): List<ObsiAppUpdate> =
        rows.filter(::isBehind).sortedWith(compareBy<ObsiAppUpdate> { it.app == self }.thenBy { it.app.ordinal })

    /** "2 Obsi apps have updates", for the apps other than [self]. Null when none of them is behind. */
    fun summary(rows: List<ObsiAppUpdate>, self: ObsiApp): String? {
        val n = rows.count { it.app != self && isBehind(it) }
        return when (n) {
            0 -> null
            1 -> "1 Obsi app has an update"
            else -> "$n Obsi apps have updates"
        }
    }

    /** "ObsiRead 0.89.0 → 0.90.0", or "ObsiRead 0.90.0" when it is up to date. */
    fun label(u: ObsiAppUpdate): String =
        if (isBehind(u)) "${u.app.title} ${u.installed} → ${u.newest}" else "${u.app.title} ${u.installed}"

    /** Which apps the list shows: the ones still made that are on the phone. [installed] gives the version, or null. */
    fun rows(live: List<ObsiApp>, installed: (ObsiApp) -> String?): List<ObsiAppUpdate> =
        live.mapNotNull { app -> installed(app)?.let { ObsiAppUpdate(app, it) } }

    /** The list is only worth showing when another Obsi app is on the phone. */
    fun worthShowing(rows: List<ObsiAppUpdate>, self: ObsiApp): Boolean = rows.any { it.app != self }

    /** A check older than this runs again when the Updates screen opens. */
    const val RECHECK_MS = 30 * 60_000L

    fun due(lastCheck: Long, now: Long): Boolean = now - lastCheck > RECHECK_MS
}

/**
 * "Update all Obsi apps": reads each installed Obsi app's newest release, the same way that app reads its own
 * (its GitHub repo's latest release, the APK for this phone), and installs the ones that are behind, one after
 * the other, each with Android's own Install prompt. This app goes last, through its own [SelfUpdate].
 *
 * An app cannot update another app silently: Android asks each time, unless Shizuku or wireless ADB is the
 * install method, which then installs the others the same way it installs this one.
 */
class UpdateAll private constructor(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()

    private val _rows = MutableStateFlow<List<ObsiAppUpdate>>(emptyList())
    val rows: StateFlow<List<ObsiAppUpdate>> = _rows.asStateFlow()

    private val _checking = MutableStateFlow(false)
    val checking: StateFlow<Boolean> = _checking.asStateFlow()

    private val _running = MutableStateFlow(false)
    /** True while the queue runs. */
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private var lastCheck = 0L
    private var job: Job? = null

    private val host get() = context.applicationContext as? ObsiHost

    private fun versionOf(app: ObsiApp): String? =
        if (app == Brand.app) host?.updates?.currentVersion?.takeIf { it.isNotBlank() }
            ?: runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
        else runCatching { context.packageManager.getPackageInfo(app.pkg, 0).versionName }.getOrNull()

    /** Checks again when the last check is old. The Updates screen calls this when it opens. */
    fun checkIfDue() {
        if (_rows.value.isEmpty() || UpdateAllPlan.due(lastCheck, System.currentTimeMillis())) checkAll()
    }

    /** "Check all": every installed Obsi app's newest version, read at the same time. */
    fun checkAll() {
        if (_checking.value || _running.value) return
        _checking.value = true
        scope.launch {
            try {
                val base = UpdateAllPlan.rows(Brand.live) { versionOf(it) }
                val checked = base.map { row -> async { look(row) } }.awaitAll()
                _rows.value = checked
                lastCheck = System.currentTimeMillis()
            } finally {
                _checking.value = false
            }
        }
    }

    /** Reads [row]'s newest release. This app uses its own update settings (mirror, repo, token); the others their repo. */
    private fun look(row: ObsiAppUpdate): ObsiAppUpdate {
        val self = row.app == Brand.app
        val s = host?.settings?.value
        val sources = if (self && s != null) SelfUpdate.sources(s.updateMirror, s.updateRepo) else SelfUpdate.sources("", row.app.repo)
        val token = if (self && s != null) s.updateToken else ""
        var lastError: Throwable? = null
        for (src in sources) {
            val r = runCatching { SelfUpdate.fetchRelease(client, json, src, token) }
            r.getOrNull()?.let { return row.copy(newest = it.version, info = it, step = AllStep.Idle) }
            lastError = r.exceptionOrNull() ?: lastError
            if (r.isSuccess) break // read fine, but no APK for this phone
        }
        return when {
            !self && lastError is SelfUpdate.NotFound -> row.copy(step = AllStep.OwnAppOnly)
            lastError != null -> row.copy(step = AllStep.Failed(lastError.message ?: "Could not check."))
            else -> row.copy(step = AllStep.Idle)
        }
    }

    private fun set(app: ObsiApp, f: (ObsiAppUpdate) -> ObsiAppUpdate) =
        _rows.update { list -> list.map { if (it.app == app) f(it) else it } }

    fun canInstall(): Boolean = context.packageManager.canRequestPackageInstalls()

    /** Set while Android's "allow installs from this app" page is open; the queue starts when you come back. */
    @Volatile private var startWhenAllowed = false

    /** The "Update all Obsi apps" button. */
    fun updateAll() {
        if (_running.value) return
        val method = host?.settings?.value?.installMethod ?: "system"
        if (method == "system" && !canInstall()) {
            startWhenAllowed = true
            host?.updates?.askPermission()
            return
        }
        val queue = UpdateAllPlan.order(_rows.value, Brand.app)
        if (queue.isEmpty()) return
        _running.value = true
        queue.forEach { q -> set(q.app) { it.copy(step = AllStep.Waiting) } }
        job = scope.launch {
            try {
                for (q in queue) {
                    ensureActive()
                    val info = q.info ?: continue
                    if (q.app == Brand.app) {
                        // Last in line: this app's own flow downloads it and installs it, which closes the app.
                        set(q.app) { it.copy(step = AllStep.HandedToSelf) }
                        kotlinx.coroutines.withContext(Dispatchers.Main) { host?.updates?.installFlow(info) }
                        continue
                    }
                    val problem = runCatching { updateOne(q.app, info, method) }.getOrElse {
                        if (it is kotlinx.coroutines.CancellationException) throw it
                        it.message ?: "Failed."
                    }
                    if (problem == null) {
                        val now = versionOf(q.app) ?: info.version
                        set(q.app) { it.copy(installed = now, step = AllStep.Done) }
                    } else set(q.app) { it.copy(step = AllStep.Failed(problem)) }
                }
            } finally {
                _running.value = false
                // Stopped part way: the ones still waiting go back to their plain row.
                _rows.update { list -> list.map { if (it.step == AllStep.Waiting || it.step is AllStep.Downloading) it.copy(step = AllStep.Idle) else it } }
                WorkNotice.cancel(context, TAG)
            }
        }
    }

    /** Stops after the app being installed now. An Install prompt already up stays up. */
    fun stop() {
        job?.cancel()
        pending.values.forEach { it.complete("Stopped.") }
    }

    /** Downloads one app and installs it. Null when it is installed, else what went wrong. */
    private suspend fun updateOne(app: ObsiApp, info: UpdateInfo, method: String): String? {
        val file = download(app, info)
        if (method == "shizuku" || method == "adb") {
            set(app) { it.copy(step = AllStep.Installing) }
            val problem = if (method == "shizuku") {
                if (ShizukuInstaller.allowed()) ShizukuInstaller.install(file) else "Shizuku is not ready."
            } else AdbInstaller.get(context).install(file)
            if (problem == null) { file.delete(); return null }
            // Same as this app's own update: the normal installer takes over.
            if (!canInstall()) return problem
        }
        val result = systemInstall(app, file)
        if (result == null) file.delete()
        return result
    }

    private suspend fun download(app: ObsiApp, info: UpdateInfo): File {
        val dir = File(context.cacheDir, "updates-all").apply { mkdirs() }
        val file = File(dir, "${app.pkg}-${info.version}.apk")
        // Only the newest file per app stays.
        dir.listFiles()?.forEach { if (it.name.startsWith(app.pkg + "-") && it.name != file.name) it.delete() }
        if (SelfUpdate.alreadyDownloaded(file.length(), info.size)) return file
        set(app) { it.copy(step = AllStep.Downloading(0, info.size)) }
        val req = Request.Builder().url(info.url).build() // the others are read with no token: a public link
        client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) error("Download answered ${r.code}.")
            val body = r.body!!
            val total = body.contentLength().takeIf { it > 0 } ?: info.size
            var done = 0L
            var last = 0L
            file.outputStream().use { out ->
                body.byteStream().use { input ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        val now = System.currentTimeMillis()
                        if (now - last > 150) {
                            last = now
                            set(app) { it.copy(step = AllStep.Downloading(done, total)) }
                            WorkNotice.progress(context, TAG, "Downloading ${app.title} ${info.version}", "${done / 1_000_000} of ${total / 1_000_000} MB", (done / 1024).toInt(), (total / 1024).toInt(), promote = true)
                        }
                    }
                }
            }
            if (total > 0 && done != total) { file.delete(); error("The download stopped early. Try again.") }
        }
        WorkNotice.cancel(context, TAG)
        return file
    }

    /** Waiting installs, by package: the receiver completes them with null (installed) or a message. */
    private val pending = java.util.concurrent.ConcurrentHashMap<String, CompletableDeferred<String?>>()
    /** Android's prompt for a package, held while this app was out of sight. */
    private val held = java.util.concurrent.ConcurrentHashMap<String, Intent>()

    private suspend fun systemInstall(app: ObsiApp, file: File): String? {
        set(app) { it.copy(step = AllStep.Installing) }
        val done = CompletableDeferred<String?>()
        pending[app.pkg] = done
        try {
            val pi = context.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            params.setAppPackageName(app.pkg)
            if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            val id = pi.createSession(params)
            pi.openSession(id).use { session ->
                file.inputStream().use { input ->
                    session.openWrite("${app.pkg}.apk", 0, file.length()).use { out ->
                        input.copyTo(out)
                        session.fsync(out)
                    }
                }
                session.commit(resultIntent(app).intentSender)
            }
            return done.await()
        } finally {
            pending.remove(app.pkg)
            held.remove(app.pkg)
        }
    }

    private fun resultIntent(app: ObsiApp) = PendingIntent.getBroadcast(
        context, REQUEST_BASE + app.ordinal,
        Intent(context, UpdateAllReceiver::class.java).setPackage(context.packageName).putExtra(EXTRA_PKG, app.pkg),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
    )

    internal fun onResult(pkg: String, status: Int, message: String?, confirm: Intent?) {
        val app = ObsiApp.ofPackage(pkg) ?: return
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> confirm?.let { showOrHold(app, it) }
            PackageInstaller.STATUS_SUCCESS -> pending[pkg]?.complete(null)
            PackageInstaller.STATUS_FAILURE_ABORTED -> pending[pkg]?.complete("Not installed.")
            else -> pending[pkg]?.complete(UpdateAllPlan.failText(status, app.title))
        }
    }

    private fun front(): Boolean = runCatching {
        androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
    }.getOrDefault(false)

    private fun showOrHold(app: ObsiApp, confirm: Intent) {
        if (front() && runCatching { context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess) return
        // Android blocks opening a screen from the background: a notification asks for a tap instead.
        held[app.pkg] = confirm
        set(app) { it.copy(step = AllStep.NeedsTap) }
        val version = _rows.value.firstOrNull { it.app == app }?.newest
        val nm = ObsiNotify.manager(context, ObsiNotify.Channel.Update) ?: return
        val tap = PendingIntent.getActivity(
            context, REQUEST_BASE + 50 + app.ordinal, Intent(confirm).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = ObsiNotify.builder(context, ObsiNotify.Channel.Update.id)
            .setContentTitle("Tap to install ${app.title}${version?.let { " $it" } ?: ""}")
            .setContentText("The update is downloaded.")
            .setContentIntent(tap).setAutoCancel(true)
            .setCategory(androidx.core.app.NotificationCompat.CATEGORY_STATUS)
            .setVisibility(androidx.core.app.NotificationCompat.VISIBILITY_PUBLIC)
            .build()
        runCatching { nm.notify(TAG, NoticeIds.WORK, n) }
    }

    /** The Install button on a row whose prompt is waiting. */
    fun confirm(app: ObsiApp) {
        val c = held.remove(app.pkg) ?: return
        set(app) { it.copy(step = AllStep.Installing) }
        runCatching { context.startActivity(c.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        runCatching { ObsiNotify.manager(context, ObsiNotify.Channel.Update)?.cancel(TAG, NoticeIds.WORK) }
    }

    /** Opens [app] itself, for one whose release only it can read. */
    fun open(app: ObsiApp) {
        val i = context.packageManager.getLaunchIntentForPackage(app.pkg) ?: return
        runCatching { context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    private fun onAppFront() {
        held.keys.firstOrNull()?.let { pkg -> ObsiApp.ofPackage(pkg)?.let { confirm(it) } }
        if (startWhenAllowed && canInstall()) { startWhenAllowed = false; updateAll() }
    }

    init {
        runCatching {
            androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
                override fun onStart(owner: androidx.lifecycle.LifecycleOwner) = onAppFront()
            })
        }
    }

    companion object {
        private const val TAG = "update-all"
        private const val REQUEST_BASE = 7600
        internal const val EXTRA_PKG = "app.obsi.core.update.PKG"

        @Volatile private var instance: UpdateAll? = null
        fun get(context: Context): UpdateAll =
            instance ?: synchronized(this) { instance ?: UpdateAll(context.applicationContext).also { instance = it } }
    }
}

/** Android's answer for an install that "Update all Obsi apps" started. Declared in core's manifest. */
class UpdateAllReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pkg = intent.getStringExtra(UpdateAll.EXTRA_PKG) ?: return
        @Suppress("DEPRECATION")
        val confirm = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) else intent.getParcelableExtra(Intent.EXTRA_INTENT)
        UpdateAll.get(context).onResult(
            pkg,
            intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE),
            intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE),
            confirm,
        )
    }
}
