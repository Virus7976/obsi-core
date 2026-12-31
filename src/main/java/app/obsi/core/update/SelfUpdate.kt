package app.obsi.core.update

import app.obsi.core.notify.NoticeIds
import app.obsi.core.notify.ObsiNotify
import app.obsi.core.*
import app.obsi.core.data.*
import app.obsi.core.obsidian.*
import app.obsi.core.ui.*
import app.obsi.core.update.*
import app.obsi.core.link.*
import app.obsi.core.share.*

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import app.obsi.core.Brand
import app.obsi.core.ObsiHost
import app.obsi.core.data.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

data class UpdateInfo(
    val version: String,
    val notes: String,
    val url: String,
    val size: Long,
    val assetName: String,
    /** True when [url] is a GitHub API asset link, which needs the token and an octet-stream header. */
    val api: Boolean,
)

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    /**
     * [skipped]: you tapped Skip this version, which means "not now": it does not pop up again for a day,
     * but Settings still shows it (with its New mark, if you like) and can install it.
     */
    data class Available(val info: UpdateInfo, val skipped: Boolean = false) : UpdateState
    data class Downloading(val info: UpdateInfo, val done: Long, val total: Long) : UpdateState
    data class Ready(val info: UpdateInfo, val file: File) : UpdateState
    data class Installing(val info: UpdateInfo) : UpdateState
    data class Failed(val message: String) : UpdateState
}

/**
 * Updates the app from its own releases. It reads a GitHub release (or a small JSON mirror),
 * downloads the APK inside the app with live progress, and hands it to Android's installer.
 */
class SelfUpdate(private val context: Context, private val settings: SettingsStore) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    val currentVersion: String get() = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty()

    private val prefs = context.getSharedPreferences("obsi-update", Context.MODE_PRIVATE)

    /** How long Skip this version keeps the pop-up away. */
    private val snoozeMs = 24 * 3600_000L

    /** True while [version] was skipped less than a day ago: no pop-up for it. Settings still shows it. */
    fun isSnoozed(version: String): Boolean =
        version == settings.value.ignoredVersion && System.currentTimeMillis() - prefs.getLong("snoozedAt", 0L) < snoozeMs

    /** Whether an update is out that you have not said "not now" to, for a New mark. */
    val hasNew: Boolean get() = (_state.value as? UpdateState.Available)?.let { !it.skipped } == true

    /** The app came to the front. Every app gets this from core; an app can also call it from its own resume. */
    fun onAppFront() {
        resumeWaiting()
        checkIfDue()
    }

    fun checkIfDue() {
        val s = settings.value
        if (s.autoCheckUpdates && System.currentTimeMillis() - s.lastUpdateCheck > 12 * 3600_000L) check()
    }

    /** Called when playback fails: a fix may already be out. At most once every ten minutes. */
    fun checkSoon() {
        if (System.currentTimeMillis() - settings.value.lastUpdateCheck > 10 * 60_000L) check()
    }

    /** Update now: installs the update already found, or checks first and installs what it finds. */
    fun updateNow() {
        (_state.value as? UpdateState.Available)?.let { installFlow(it.info); return }
        check(install = true)
    }

    fun check(install: Boolean = false) {
        if (_state.value is UpdateState.Checking || _state.value is UpdateState.Downloading || _state.value is UpdateState.Installing) return
        _state.value = UpdateState.Checking
        scope.launch {
            val s = settings.value
            val errors = ArrayList<String>()
            var found: UpdateInfo? = null
            var reached = false
            val sources = SelfUpdate.sources(s.updateMirror, s.updateRepo)
            for (src in sources) {
                runCatching { fetch(src, s.updateToken) }
                    .onSuccess { reached = true; if (found == null) found = it }
                    .onFailure { errors += it.message ?: "failed" }
                if (found != null) break
            }
            settings.update { it.copy(lastUpdateCheck = System.currentTimeMillis()) }
            val info = found
            _state.value = when {
                info != null && newer(info.version, currentVersion) -> UpdateState.Available(info, skipped = isSnoozed(info.version))
                reached -> UpdateState.UpToDate
                else -> UpdateState.Failed(errors.firstOrNull() ?: "No update source is set.")
            }
            if (install && info != null && newer(info.version, currentVersion)) withContext(Dispatchers.Main) { installFlow(info) }
        }
    }

    private fun fetch(url: String, token: String): UpdateInfo? = fetchRelease(client, json, url, token)

    /** A 404 with no token: the repo is private, or gone. "Update all Obsi apps" tells this apart. */
    class NotFound(message: String) : Exception(message)

    companion object {
        private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull

        /**
         * Reads one update source: a GitHub "latest release" API link or a mirror JSON. Null when it has no APK for
         * this phone. Used for this app's own update and, with another app's repo, by [UpdateAll].
         */
        internal fun fetchRelease(client: OkHttpClient, json: Json, url: String, token: String): UpdateInfo? {
            val req = Request.Builder().url(url).header("Accept", "application/vnd.github+json")
                .apply { if (token.isNotBlank() && url.contains("api.github.com")) header("Authorization", "Bearer $token") }.build()
            client.newCall(req).execute().use { r ->
                if (r.code == 404 && token.isBlank()) throw NotFound("Not found. If the repo is private, add an access token.")
                // GitHub allows 60 API calls an hour per internet address with no token, shared by every phone and
                // computer behind it. Past that it answers 403 or 429: read the public release page instead.
                if ((r.code == 403 || r.code == 429) && token.isBlank()) {
                    apiLatest.find(url)?.let { m -> return fetchFromPage(client, m.groupValues[1], m.groupValues[2]) }
                }
                if (!r.isSuccessful) error("Update source answered ${r.code}.")
                return parse(json.parseToJsonElement(r.body!!.string()).jsonObject, token.isNotBlank())
            }
        }

        private val apiLatest = Regex("""api\.github\.com/repos/([^/]+)/([^/]+)/releases/latest""")
        private val apkLink = Regex("""href="/[^"]+/releases/download/[^"/]+/([^"/]+\.apk)"""", RegexOption.IGNORE_CASE)

        /**
         * The same release read from github.com's public pages, which have no hourly limit: /releases/latest
         * redirects to the newest tag, and that tag's asset list names the APKs. No notes or size come with it.
         */
        internal fun fetchFromPage(client: OkHttpClient, owner: String, repo: String, abis: List<String> = Build.SUPPORTED_ABIS.toList()): UpdateInfo? {
            val base = "https://github.com/$owner/$repo"
            val tag = client.newCall(Request.Builder().url("$base/releases/latest").build()).execute().use { r ->
                if (!r.isSuccessful) error("Update source answered ${r.code}.")
                tagFromUrl(r.request.url.toString()) ?: error("No release found.")
            }
            val html = client.newCall(Request.Builder().url("$base/releases/expanded_assets/$tag").build()).execute().use { r ->
                if (!r.isSuccessful) error("Update source answered ${r.code}.")
                r.body!!.string()
            }
            return fromAssetsPage(owner, repo, tag, html, abis)
        }

        /** "v2.0.1" from a github.com/…/releases/tag/v2.0.1 link; null when the link is not a tag page. */
        fun tagFromUrl(url: String): String? = url.substringAfter("/releases/tag/", "").substringBefore('?').substringBefore('#')
            .takeIf { it.isNotBlank() }?.let { java.net.URLDecoder.decode(it, "UTF-8") }

        /** The APK for this phone from a release's asset list page. */
        fun fromAssetsPage(owner: String, repo: String, tag: String, html: String, abis: List<String>): UpdateInfo? {
            val names = apkLink.findAll(html).map { it.groupValues[1] }.distinct().toList()
            val name = pickAsset(names, abis) ?: return null
            val url = "https://github.com/$owner/$repo/releases/download/$tag/$name"
            return UpdateInfo(tag.removePrefix("v"), "", url, 0L, name, false)
        }

        /** Where an app looks for its update, first to last: the mirror, then the GitHub repo. */
        fun sources(mirror: String, repo: String): List<String> = listOfNotNull(
            mirror.takeIf { it.isNotBlank() },
            repo.takeIf { it.isNotBlank() }?.let { "https://api.github.com/repos/$it/releases/latest" },
        )

        /** Reads either a GitHub release or the small mirror shape {version, notes, url, size}. */
        fun parse(o: JsonObject, hasToken: Boolean, abis: List<String> = Build.SUPPORTED_ABIS.toList()): UpdateInfo? {
            val tag = o.s("tag_name")
            if (tag == null) {
                val v = o.s("version") ?: return null
                val u = o.s("url") ?: return null
                return UpdateInfo(v.removePrefix("v"), o.s("notes").orEmpty(), u, (o["size"] as? JsonPrimitive)?.longOrNull ?: 0L, u.substringAfterLast('/'), false)
            }
            val assets = (o["assets"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
                .filter { it.s("name")?.endsWith(".apk", true) == true }
            val asset = pickAsset(assets.map { it.s("name")!! }, abis)?.let { n -> assets.first { it.s("name") == n } } ?: return null
            val api = hasToken && asset.s("url") != null
            val url = if (api) asset.s("url")!! else asset.s("browser_download_url") ?: return null
            return UpdateInfo(tag.removePrefix("v"), o.s("body").orEmpty(), url, (asset["size"] as? JsonPrimitive)?.longOrNull ?: 0L, asset.s("name")!!, api)
        }

        /** The APK for this phone's CPU. A file with no CPU name in it is a universal build. */
        fun pickAsset(names: List<String>, abis: List<String>): String? {
            val all = listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
            for (abi in abis) names.firstOrNull { it.contains(abi, true) }?.let { return it }
            return names.firstOrNull { n -> all.none { n.contains(it, true) } } ?: names.firstOrNull()
        }

        /**
         * What an install costs on a metered network, for a line under the Install button. Null on Wi-Fi:
         * nothing to warn about there. [size] is the APK's size in bytes, 0 when the release did not say.
         */
        fun dataNote(size: Long, metered: Boolean): String? = when {
            !metered -> null
            size >= 1_000_000 -> "On mobile data: this uses about ${(size + 500_000) / 1_000_000} MB."
            else -> "On mobile data: this download uses your data."
        }

        /** True when a file already on the phone is the whole update, so it needs no second download. */
        fun alreadyDownloaded(fileLength: Long, size: Long): Boolean = size > 0 && fileLength == size

        /**
         * Whether to ask Android's up-front approval (Android 14 and up). Not when this app is its own installer of
         * record: then the update installs with no prompt, and the approval would add one.
         */
        fun needsPreapproval(sdk: Int, ownInstaller: Boolean): Boolean = sdk >= 34 && !ownInstaller

        fun newer(a: String, b: String): Boolean {
            fun parts(v: String) = v.removePrefix("v").split('.', '-').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
            val x = parts(a)
            val y = parts(b)
            for (i in 0 until maxOf(x.size, y.size)) {
                val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
                if (d != 0) return d > 0
            }
            return false
        }
    }

    /** "Not now": no pop-up for this version for a day. The update stays in Settings, ready to install. */
    fun ignore(info: UpdateInfo) {
        settings.update { it.copy(ignoredVersion = info.version) }
        prefs.edit().putLong("snoozedAt", System.currentTimeMillis()).apply()
        _state.value = UpdateState.Available(info, skipped = true)
    }

    private var downloadJob: kotlinx.coroutines.Job? = null

    fun download(info: UpdateInfo) {
        if (_state.value is UpdateState.Downloading) return
        _state.value = UpdateState.Downloading(info, 0, info.size)
        downloadJob = scope.launch {
            runCatching {
                val dir = File(context.cacheDir, "updates").apply { mkdirs() }
                val file = File(dir, "marginalia-${info.version}.apk")
                // Only this version's file stays. When it is already whole (an install that was cancelled
                // or failed), it is used again: a second tap on Install costs no data.
                dir.listFiles()?.forEach { if (it.name != file.name) it.deleteRecursively() }
                if (alreadyDownloaded(file.length(), info.size)) return@runCatching file
                val token = settings.value.updateToken
                val req = Request.Builder().url(info.url).apply {
                    if (info.api) { header("Accept", "application/octet-stream"); header("Authorization", "Bearer $token") }
                }.build()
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
                                if (coroutineContext[kotlinx.coroutines.Job]?.isActive == false) throw kotlinx.coroutines.CancellationException("Stopped")
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                done += n
                                val now = System.currentTimeMillis()
                                if (now - last > 120) {
                                    last = now
                                    _state.value = UpdateState.Downloading(info, done, total)
                                    WorkNotice.progress(context, "update", "Downloading ${Brand.name} ${info.version}", "${done / 1_000_000} of ${total / 1_000_000} MB", (done / 1024).toInt(), (total / 1024).toInt(), promote = installWhenDone)
                                }
                            }
                        }
                    }
                    if (total > 0 && done != total) error("The download stopped early. Try again.")
                }
                file
            }.onSuccess {
                val ready = UpdateState.Ready(info, it)
                _state.value = ready
                WorkNotice.done(context, "update", "${Brand.name} ${info.version} is ready", "Open the app to install it.")
                if (installWhenDone) { installWhenDone = false; downloaded = ready; finishInstall() }
            }
                .onFailure {
                    // Stopped on purpose (you said no to Android's prompt): stopDownload already set the state.
                    if (it is kotlinx.coroutines.CancellationException) return@onFailure
                    _state.value = UpdateState.Failed(it.message ?: "Download failed.")
                    WorkNotice.failed(context, "update", "Update not downloaded", it.message ?: "Download failed.")
                }
        }
    }

    /** The line to show under Install: how much mobile data it takes, or null on Wi-Fi. */
    fun dataNote(info: UpdateInfo): String? = dataNote(info.size, app.obsi.core.data.Network.paysForData(context))

    fun canInstall(): Boolean = context.packageManager.canRequestPackageInstalls()

    /** Opens the Android screen where the user allows installs from this app. */
    fun askPermission() {
        context.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    // One tap does it all: ask Android for approval first, download while the user taps OK,
    // then install with no second prompt. Android 14 and up can do the approval up front.
    private var sessionId = -1
    private var approved = false
    private var downloaded: UpdateState.Ready? = null
    private var installWhenDone = false

    private fun newSession(): Int {
        val pi = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        return pi.createSession(params)
    }

    private fun resultIntent(id: Int) = PendingIntent.getBroadcast(
        context, id, Intent(context, InstallReceiver::class.java).setPackage(context.packageName),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
    )

    /** An install waiting for Android's "allow installs from this app" page. It goes on when you come back. */
    private var waitingFor: UpdateInfo? = null
    private var waitingReady: UpdateState.Ready? = null

    /** The installer's own "Install?" prompt, held when it came while the app was in the background. */
    private var pendingConfirm: Intent? = null
    private val _needsTap = MutableStateFlow(false)
    /** True when Android's install prompt is waiting: a tap on the notification (or opening the app) shows it. */
    val needsTap: StateFlow<Boolean> = _needsTap.asStateFlow()

    private fun resumeWaiting() {
        pendingConfirm?.let { confirm -> pendingConfirm = null; _needsTap.value = false; showConfirm(confirm) }
        if (!canInstall()) return
        waitingFor?.let { waitingFor = null; installFlow(it); return }
        waitingReady?.let { waitingReady = null; install(it) }
    }

    /** Shows the installer's prompt when the app is in front; otherwise a notification that opens it. */
    internal fun confirmNeeded(confirm: Intent) {
        val front = runCatching {
            androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
        }.getOrDefault(false)
        if (front && showConfirm(confirm)) return
        pendingConfirm = confirm
        _needsTap.value = true
        val info = (_state.value as? UpdateState.Installing)?.info
        postTapToInstall("Tap to install ${Brand.name}${info?.let { " " + it.version } ?: ""}", "The update is downloaded.",
            PendingIntent.getActivity(context, 7401, confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
        )
    }

    private fun showConfirm(confirm: Intent): Boolean = runCatching {
        context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); WorkNotice.cancel(context, "update")
    }.isSuccess

    /** Shows the waiting install prompt, for a "Tap to install" row. */
    fun confirmInstall() { pendingConfirm?.let { pendingConfirm = null; _needsTap.value = false; showConfirm(it) } }

    /** True when this app installed itself last time, so Android 12 and up updates it with no prompt. */
    private fun ownInstaller(): Boolean = installerOf(context, context.packageName) == context.packageName

    /** The Install button. Approval first, then download, then install. */
    fun installFlow(info: UpdateInfo) {
        val method = settings.value.installMethod
        if (method == "system" && !canInstall()) { waitingFor = info; askPermission(); return }
        waitingFor = null
        _notice.value = null
        sessionId = -1; approved = false; downloaded = null; installWhenDone = true
        // Android 14 up-front approval always shows a dialog. When this app installed itself last time, Android 12
        // and up installs the update with no prompt at all (like F-Droid), so the dialog is skipped then.
        if (method == "system" && needsPreapproval(Build.VERSION.SDK_INT, ownInstaller())) {
            runCatching {
                val id = newSession()
                val pi = context.packageManager.packageInstaller
                pi.openSession(id).use { s ->
                    val details = PackageInstaller.PreapprovalDetails.Builder()
                        .setPackageName(context.packageName)
                        .setLabel(Brand.name)
                        .setLocale(android.icu.util.ULocale.getDefault())
                        .build()
                    s.requestUserPreapproval(details, resultIntent(id).intentSender)
                }
                sessionId = id
            }
        }
        download(info)
    }

    internal fun onPreapproved() { approved = true; finishInstall() }

    fun install(ready: UpdateState.Ready) {
        val method = settings.value.installMethod
        if (method == "system" && !canInstall()) { waitingReady = ready; askPermission(); return }
        waitingReady = null
        downloaded = ready
        finishInstall()
    }

    /** A short note about the last install, such as "Wireless ADB failed, used the normal installer". */
    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice.asStateFlow()

    /** Shizuku or wireless ADB. If it fails, the normal Android installer takes over. */
    private fun installOutside(ready: UpdateState.Ready, method: String) {
        _state.value = UpdateState.Installing(ready.info)
        scope.launch {
            val problem = when (method) {
                "shizuku" -> when {
                    !ShizukuInstaller.running() -> "Shizuku is not running."
                    !ShizukuInstaller.allowed() -> { ShizukuInstaller.askPermission(); "Allow ${Brand.name} in Shizuku first." }
                    else -> ShizukuInstaller.install(ready.file)
                }
                else -> AdbInstaller.get(context).install(ready.file)
            }
            if (problem != null) {
                _notice.value = problem + " Used the normal installer instead."
                if (canInstall()) {
                    sessionId = -1
                    scope.launch { systemInstall(ready) }
                } else {
                    _state.value = UpdateState.Failed(problem)
                    askPermission()
                }
            }
        }
    }

    private fun finishInstall() {
        val ready = downloaded ?: return
        val method = settings.value.installMethod
        if (method != "system") { installOutside(ready, method); return }
        _state.value = UpdateState.Installing(ready.info)
        if (sessionId >= 0 && !approved) return // wait for the OK; onPreapproved() calls back here
        scope.launch { systemInstall(ready) }
    }

    private fun systemInstall(ready: UpdateState.Ready) {
        _state.value = UpdateState.Installing(ready.info)
        runCatching {
            val pi = context.packageManager.packageInstaller
            val id = if (sessionId >= 0) sessionId else newSession()
            sessionId = -1
            pi.openSession(id).use { session ->
                ready.file.inputStream().use { input ->
                    session.openWrite("marginalia.apk", 0, ready.file.length()).use { out ->
                        input.copyTo(out)
                        session.fsync(out)
                    }
                }
                session.commit(resultIntent(id).intentSender)
            }
        }.onFailure { _state.value = UpdateState.Failed(it.message ?: "Could not start the install.") }
    }

    /**
     * The install stopped. When it was Android's up-front approval that was turned down (Android 14 and
     * up), the download running for it stops too, and the update is back to its Install button: without
     * this the download carried on and the screen waited for an OK that never came.
     */
    internal fun installFailed(message: String, preApproval: Boolean = false) {
        val waitingForOk = sessionId >= 0 && !approved
        if (preApproval || waitingForOk) {
            val id = sessionId
            sessionId = -1; approved = false; installWhenDone = false; downloaded = null
            runCatching { if (id >= 0) context.packageManager.packageInstaller.abandonSession(id) }
            val info = when (val s = _state.value) {
                is UpdateState.Downloading -> s.info
                is UpdateState.Installing -> s.info
                is UpdateState.Ready -> s.info
                else -> null
            }
            downloadJob?.cancel(); downloadJob = null
            WorkNotice.cancel(context, "update")
            _notice.value = "Install cancelled."
            _state.value = if (info != null) UpdateState.Available(info, skipped = isSnoozed(info.version)) else UpdateState.Failed(message)
            return
        }
        pendingConfirm = null; _needsTap.value = false
        _state.value = UpdateState.Failed(message)
    }

    /** A notice that stays until tapped: the tap opens Android's install prompt. Same slot as the download notice. */
    private fun postTapToInstall(title: String, text: String, tap: PendingIntent) {
        val nm = ObsiNotify.manager(context, ObsiNotify.Channel.Update) ?: return
        val n = ObsiNotify.builder(context, ObsiNotify.Channel.Update.id)
            .setContentTitle(title).setContentText(text)
            .setContentIntent(tap).setAutoCancel(true)
            .setCategory(androidx.core.app.NotificationCompat.CATEGORY_STATUS)
            .setVisibility(androidx.core.app.NotificationCompat.VISIBILITY_PUBLIC)
            .build()
        runCatching { nm.notify("update", NoticeIds.WORK, n) }
    }

    init {
        // Each time the app comes to the front: look for an update when one is due, and carry on with an
        // install that was waiting for you (for Android's "allow installs" page, or for a tap on its prompt).
        runCatching {
            androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
                override fun onStart(owner: androidx.lifecycle.LifecycleOwner) = onAppFront()
            })
        }
    }
}

/** The app that installed [pkg] last (its installer of record), or null when unknown. */
@Suppress("DEPRECATION")
fun installerOf(context: Context, pkg: String): String? = runCatching {
    if (Build.VERSION.SDK_INT >= 30) context.packageManager.getInstallSourceInfo(pkg).installingPackageName
    else context.packageManager.getInstallerPackageName(pkg)
}.getOrNull()

class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as? ObsiHost ?: return
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -1)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) else intent.getParcelableExtra(Intent.EXTRA_INTENT)
                // Android 10 and up blocks opening a screen from the background: then a notification asks for a tap.
                confirm?.let { app.updates.confirmNeeded(it) }
            }
            PackageInstaller.STATUS_SUCCESS ->
                if (intent.getBooleanExtra("android.content.pm.extra.PRE_APPROVAL", false)) app.updates.onPreapproved()
            else -> app.updates.installFailed(
                intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "The install did not finish.",
                preApproval = intent.getBooleanExtra("android.content.pm.extra.PRE_APPROVAL", false),
            )
        }
    }
}
