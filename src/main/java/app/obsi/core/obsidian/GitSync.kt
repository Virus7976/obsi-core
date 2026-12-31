package app.obsi.core.obsidian

import android.app.AlarmManager
import android.app.Application
import android.app.PendingIntent
import android.app.Activity
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.documentfile.provider.DocumentFile
import app.obsi.core.Brand
import app.obsi.core.ObsiHost
import app.obsi.core.data.AppSettings
import app.obsi.core.notify.NoticeIds
import app.obsi.core.notify.ObsiNotify
import app.obsi.core.share.SharedHighlights
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Keeps the vault in step with git through GitSync (com.viscouspot.gitsync), so the phone and the computer
 * rarely edit a note from different starting points. The rules are in [GitSyncPlan]; what GitSync really
 * offers, with links to its source, is in docs/gitsync.md.
 *
 * - Pull: when the app comes to the front, and before a write after a long gap, it asks GitSync to sync while
 *   the folder is clean (GitSync only pulls into a clean folder). A write waits for that pull, at most
 *   [GitSyncPlan.WAIT_MS], and never on the main thread; it then writes from a fresh read, as every writer does.
 * - Push: each vault write sets one alarm; when the four Obsi apps have stopped writing for
 *   [GitSyncPlan.QUIET_MS], one request goes out. Also one when the app leaves the screen with writes not sent.
 *   The apps read each other's times through the share door (path [PATH]), so they make one request between them.
 *
 * GitSync is asked through its documented service intent (INTENT_SYNC to GitSyncService). Android refuses to
 * start a service of an app that sits idle in the background. While this app is on screen it first binds to
 * GitSyncService, which wakes GitSync with this app's standing, then starts it. Otherwise the request goes the
 * way GitSync's own "Sync now" shortcut and widget go, a broadcast to its widget receiver.
 *
 * Every request is then watched in the repo (.git/FETCH_HEAD). A sync you started (Sync now, a tap on "Not
 * synced") shows a quiet "Syncing with GitSync…", then "Synced" or "Not synced. Tap to sync". The syncs that run
 * by themselves (on open, unlock, the timer, around saves) show nothing unless they fail, and a failure at most once
 * per [GitSyncPlan.FAIL_GAP_MS] ([GitSyncPlan.failNotice]). Settings › Sync › Show sync in notifications turns all of it off.
 * The four apps share that notice: one posting it tells the others to take theirs away ([GitSyncPlan.tellOthers]),
 * so the phone shows one at most.
 */
object GitSync {
    /** The share door path where each app tells the others when it last wrote and asked. */
    const val PATH = "gitsync"

    /** GitSync from Google Play and F-Droid, then its debug build. */
    val packages = listOf("com.viscouspot.gitsync", "com.viscouspot.gitsync.dev")
    private const val SERVICE = "com.viscouspot.gitsync.GitSyncService"
    private const val ACTION = "INTENT_SYNC"
    private const val WIDGET_RECEIVER = "es.antonborri.home_widget.HomeWidgetBackgroundReceiver"
    private const val WIDGET_ACTION = "es.antonborri.home_widget.action.BACKGROUND"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("obsi-gitsync", Context.MODE_PRIVATE)

    private const val WRITE = "write"
    private const val REQUEST = "request"
    private const val PROBLEM = "problem"
    private const val PROBLEM_TOLD = "problemTold"
    /** When a background sync last showed "Not synced", so it shows at most once per [GitSyncPlan.FAIL_GAP_MS]. */
    private const val FAIL_TOLD = "failTold"

    /** The notification channel for sync, quiet: no sound, no badge. */
    private const val CHANNEL = "sync"

    /** How long a request waits for a bound GitSync to accept the start. */
    private const val WAKE_MS = 3_000L

    /** Whether this app is on screen. Set from the app's lifecycle in [start]. */
    @Volatile private var inFront = false

    private val _changes = MutableStateFlow(0L)

    /** Moves on each request and each answer, so a screen showing the sync state can look again. */
    val changes: StateFlow<Long> = _changes
    private fun bump() { _changes.value = System.currentTimeMillis() }

    private fun settings(c: Context): AppSettings? = runCatching { (c.applicationContext as? ObsiHost)?.settings?.value }.getOrNull()
    private fun tree(s: AppSettings): Uri? = s.linkedVault(s.vault)?.let { s.vaultFolders[it] }?.let { runCatching { Uri.parse(it) }.getOrNull() }

    /** GitSync's package on this phone, or null. A GitSync turned off in the phone's settings counts as there. */
    fun installedPackage(c: Context): String? = packages.firstOrNull { p ->
        runCatching { c.packageManager.getPackageInfo(p, 0); true }.getOrDefault(false)
    }

    private fun turnedOff(c: Context, pkg: String): Boolean =
        runCatching { !c.packageManager.getApplicationInfo(pkg, 0).enabled }.getOrDefault(false)

    /**
     * True when GitSync is on the phone but not on its battery allowlist (battery "Optimized", not
     * "Unrestricted"). Android then refuses our start while GitSync sits idle, and a sync needs a tap. On the
     * allowlist, Android lets other apps start its service at any time. Needs no permission: GitSync is in the
     * manifest's <queries>, so this app can see it.
     */
    fun asleep(c: Context): Boolean {
        val pkg = installedPackage(c) ?: return false
        val pm = c.getSystemService(PowerManager::class.java) ?: return false
        return runCatching { !pm.isIgnoringBatteryOptimizations(pkg) }.getOrDefault(false)
    }

    /** GitSync's app page in the phone's settings, where its battery can be set to Unrestricted. */
    private fun batteryIntent(pkg: String): Intent =
        Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", pkg, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Opens GitSync's app page in the phone's settings. */
    fun openBatterySettings(c: Context) {
        val pkg = installedPackage(c) ?: return
        runCatching { c.startActivity(batteryIntent(pkg)) }
    }

    // ---------- is the vault a git repo ----------

    /** The .git folder at the top of the vault folder, or null. Cached by folder: it costs one listing. */
    private val repoCache = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    private fun gitDir(c: Context, t: Uri): DocumentFile? =
        runCatching { DocumentFile.fromTreeUri(c, t)?.findFile(".git")?.takeIf { it.isDirectory } }.getOrNull()

    /** True when the vault folder holds a .git folder at its top. Off the main thread: the first look lists the folder. */
    fun vaultIsRepo(c: Context, s: AppSettings, fresh: Boolean = false): Boolean {
        val t = tree(s) ?: return false
        val key = t.toString()
        if (!fresh) repoCache[key]?.let { return it }
        return (gitDir(c, t) != null).also { repoCache[key] = it }
    }

    // ---------- on or off ----------

    @Volatile private var onAt = 0L
    @Volatile private var onWas = false

    /** Whether the apps sync with GitSync now. Looked up at most once a minute, so a write pays nothing. */
    fun enabled(c: Context, now: Long = System.currentTimeMillis()): Boolean {
        if (now - onAt in 0 until 60_000L) return onWas
        val s = settings(c)
        val on = s != null && s.gitSync != "off" &&
            GitSyncPlan.on(s.gitSync, installedPackage(c) != null, s.gitSync == "on" || vaultIsRepo(c, s))
        onWas = on; onAt = now
        return on
    }

    /** Forget the kept answer: the setting changed. */
    fun changed() { onAt = 0L }

    // ---------- times, shared between the apps ----------

    /** This app's times, for the other apps (the share door). */
    internal fun cursor(c: Context): Cursor = MatrixCursor(arrayOf(WRITE, REQUEST), 1).apply {
        val p = prefs(c)
        addRow(arrayOf<Any>(p.getLong(WRITE, 0L), p.getLong(REQUEST, 0L)))
    }

    /** The newest write and request of the other Obsi apps. An app that is missing or older gives 0. */
    private fun others(c: Context): Pair<Long, Long> {
        var w = 0L
        var r = 0L
        for (other in Brand.others) {
            if (!other.installed(c)) continue
            runCatching {
                c.contentResolver.query(Uri.parse("content://${SharedHighlights.authority(other)}/$PATH"), null, null, null, null)?.use { q ->
                    if (q.moveToFirst()) { w = maxOf(w, q.getLong(0)); r = maxOf(r, q.getLong(1)) }
                }
            }
        }
        return w to r
    }

    // ---------- asking GitSync ----------

    /**
     * Asks GitSync to sync now: pull, commit, push. True when the request was handed over. GitSync sends
     * nothing back; a watch reads the repo to see it answer, and the notification says how it went.
     * [retry]: the quiet second ask after one went unanswered ([GitSyncPlan.missed]); it shows no "Syncing…".
     * [manual]: you asked for it (Sync now, a tap on "Not synced"). Only then do "Syncing…" and "Synced" show;
     * the automatic pulls and pushes around every save stay silent unless they fail.
     */
    fun request(c: Context, retry: Boolean = false, manual: Boolean = false): Boolean {
        val ctx = c.applicationContext
        val now = System.currentTimeMillis()
        val pkg = installedPackage(ctx)
        val off = pkg != null && turnedOff(ctx, pkg)
        val problem = when {
            pkg == null -> "GitSync is not installed."
            off -> "GitSync is turned off in the phone's settings."
            send(ctx, pkg) -> null
            else -> "GitSync did not start. Open it once, then tap Sync now."
        }
        val p = prefs(ctx).edit()
        if (problem == null) p.putLong(REQUEST, now).remove(PROBLEM) else p.putString(PROBLEM, problem)
        p.apply()
        bump()
        if (problem != null) {
            unbind(ctx)
            // Not installed or turned off: the Sync page says so. A GitSync that would not start: tap to wake it.
            // A background sync says so at most once per few hours; the Sync page's line says it every time.
            if (failAllowed(ctx, manual, now)) {
                val shown = pkg != null && !off && showFailure(ctx, manual, now)
                if (!shown) tell(ctx, problem, now)
            }
        } else {
            if (!retry && manual) showNotice(ctx, GitSyncPlan.Answer.Waiting, now)
            Thread { runCatching { watch(ctx, now, retry, manual) } }.start()
        }
        return problem == null
    }

    /**
     * Handing the request over is not the same as GitSync syncing: when Android has stopped GitSync, the request
     * wakes it but its sync never starts. So look in the repo every [GitSyncPlan.POLL_MS] until a fetch after the
     * request lands, or [GitSyncPlan.ANSWER_MS] passes, and say which.
     */
    private fun watch(c: Context, requestedAt: Long, retried: Boolean = false, manual: Boolean = false) {
        val p = prefs(c)
        var busy = false
        try {
            while (true) {
                Thread.sleep(GitSyncPlan.POLL_MS)
                if (p.getLong(REQUEST, 0L) != requestedAt) return // a newer request watches for itself
                val state = repoStateNow(c)
                if (state == null) { cancelNotice(c); return } // the .git folder cannot be read: nothing to tell
                val waited = System.currentTimeMillis() - requestedAt
                if (state.second) busy = true // GitSync holds index.lock: it is at work, so wait longer
                val answer = GitSyncPlan.answer(requestedAt, state.first, state.second, waited, busy = busy)
                // Another Obsi app asked since and holds the one sync notice: its request covers this one.
                if (answer == GitSyncPlan.Answer.NoAnswer && !GitSyncPlan.showAfterTold(answer, requestedAt, toldAt)) { bump(); return }
                when (answer) {
                    GitSyncPlan.Answer.Waiting -> continue
                    GitSyncPlan.Answer.Synced -> {
                        if (p.getString(PROBLEM, null) == GitSyncPlan.NO_ANSWER) p.edit().remove(PROBLEM).apply()
                        // Asked by hand: "Synced" for a moment. Automatic: nothing to say, but an old
                        // "Not synced" (here or in another Obsi app) is over, so it goes.
                        if (manual) showNotice(c, GitSyncPlan.Answer.Synced, requestedAt)
                        else { cancelNotice(c); cancelOthers(c) }
                        bump()
                        return
                    }
                    GitSyncPlan.Answer.NoAnswer -> when (GitSyncPlan.missed(retried, state.first, System.currentTimeMillis())) {
                        // Ask once more, quietly. "Syncing…" stays up; the second watch takes over.
                        GitSyncPlan.Missed.Retry -> { request(c, retry = true, manual = manual); return }
                        GitSyncPlan.Missed.Notify -> {
                            p.edit().putString(PROBLEM, GitSyncPlan.NO_ANSWER).apply()
                            val at = System.currentTimeMillis()
                            // A background sync's failure pops up at most once per few hours; the sync line always says it.
                            if (!failAllowed(c, manual, at)) cancelNotice(c)
                            else if (!showFailure(c, manual, at, requestedAt)) tell(c, GitSyncPlan.NO_ANSWER, at)
                            bump()
                            return
                        }
                        // GitSync synced lately: the app's sync line says "Not synced", no notification.
                        GitSyncPlan.Missed.Quiet -> {
                            p.edit().putString(PROBLEM, GitSyncPlan.NO_ANSWER).apply()
                            cancelNotice(c)
                            bump()
                            return
                        }
                    }
                }
            }
        } finally {
            if (p.getLong(REQUEST, 0L) == requestedAt) unbind(c)
        }
    }

    /** FETCH_HEAD's time and whether index.lock is there, or null when the vault or its .git folder cannot be read. */
    private fun repoStateNow(c: Context): Pair<Long, Boolean>? {
        val s = settings(c) ?: return null
        val t = tree(s) ?: return null
        val git = gitDir(c, t) ?: return null
        val gitId = runCatching { DocumentsContract.getDocumentId(git.uri) }.getOrNull() ?: return null
        return repoState(c, t, gitId)
    }

    /** Opens GitSync, which wakes it, then asks again a moment later: the one tap that fixes "did not answer". */
    fun openAndSync(c: Context) {
        val ctx = c.applicationContext
        val pkg = installedPackage(ctx) ?: return
        val launch = ctx.packageManager.getLaunchIntentForPackage(pkg) ?: return
        runCatching { c.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        Thread { runCatching { Thread.sleep(2_000L); request(ctx, manual = true) } }.start()
    }

    // ---------- the notification ----------

    /** When another Obsi app last told this one to take its sync notice away, 0 for never. */
    @Volatile private var toldAt = 0L

    /** The request this app last told the other apps about, so one request tells them once. */
    @Volatile private var toldOthersFor = 0L

    /**
     * Shows where a request stands in a quiet notification, when the person wants it and the app may post, and
     * tells the other Obsi apps to take theirs away ([GitSyncPlan.tellOthers]). [requestedAt]: the request it
     * answers, 0 for none. True when it was posted.
     */
    private fun showNotice(c: Context, answer: GitSyncPlan.Answer, requestedAt: Long = 0L): Boolean {
        val posted = postNotice(c, answer)
        if (GitSyncPlan.tellOthers(answer, posted, requestedAt, toldOthersFor, toldAt)) {
            toldOthersFor = requestedAt
            cancelOthers(c)
        }
        return posted
    }

    /** Whether a failure may show now: always for a sync you started, else once per [GitSyncPlan.FAIL_GAP_MS]. */
    private fun failAllowed(c: Context, manual: Boolean, now: Long): Boolean =
        GitSyncPlan.failNotice(manual, prefs(c).getLong(FAIL_TOLD, 0L), now)

    /** Shows "Not synced" and, for a background sync, notes when, so the next one waits its turn. */
    private fun showFailure(c: Context, manual: Boolean, now: Long, requestedAt: Long = 0L): Boolean {
        val posted = showNotice(c, GitSyncPlan.Answer.NoAnswer, requestedAt)
        if (posted && !manual) prefs(c).edit().putLong(FAIL_TOLD, now).apply()
        return posted
    }

    /** Tells each other Obsi app on the phone to take its sync notice away. Off the main thread; only "cancel" is sent. */
    private fun cancelOthers(c: Context) {
        val ctx = c.applicationContext
        scope.launch {
            for (other in Brand.others) {
                if (!other.installed(ctx)) continue
                // An older version does not know the method and does nothing.
                runCatching { ctx.contentResolver.call(Uri.parse("content://${SharedHighlights.authority(other)}"), GitSyncPlan.CANCEL_METHOD, null, null) }
            }
        }
    }

    /** Another Obsi app posted its sync notice, or synced: this app's notice goes ([GitSyncPlan.CANCEL_METHOD]). */
    internal fun told(c: Context) {
        toldAt = System.currentTimeMillis()
        cancelNotice(c.applicationContext)
    }

    private fun postNotice(c: Context, answer: GitSyncPlan.Answer): Boolean {
        val show = settings(c)?.syncNotice ?: true
        // Turned off: also take away a notice from a sync that started while it was on.
        val n = GitSyncPlan.notice(show, answer) ?: run { cancelNotice(c); return false }
        if (!ObsiNotify.canPost(c)) return false
        val nm = ObsiNotify.ensure(c, CHANNEL, "Sync", NotificationManager.IMPORTANCE_LOW, "A sync you started, while it runs and how it went. Other syncs show only when they fail.")
            ?: return false
        val b = ObsiNotify.builder(c, CHANNEL).setContentTitle(n.text).setSilent(true).setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
        when (n) {
            GitSyncPlan.Notice.Syncing -> b.setProgress(0, 0, true).setTimeoutAfter(GitSyncPlan.SYNCING_TIMEOUT_MS)
            GitSyncPlan.Notice.Synced -> b.setAutoCancel(true).setTimeoutAfter(GitSyncPlan.SYNCED_TIMEOUT_MS)
            GitSyncPlan.Notice.NotSynced -> {
                val asleep = asleep(c)
                val (title, text) = GitSyncPlan.notSyncedLines(asleep)
                b.setContentTitle(title).setAutoCancel(true).setContentText(text)
                    .setContentIntent(
                        PendingIntent.getActivity(
                            c, NoticeIds.SYNC, Intent(c, GitSyncOpenActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                        ),
                    )
                // The lasting fix: GitSync's app page, to set its battery to Unrestricted.
                val pkg = if (asleep) installedPackage(c) else null
                if (pkg != null) b.addAction(
                    0, "Battery setting",
                    PendingIntent.getActivity(c, NoticeIds.SYNC + 1, batteryIntent(pkg), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
                )
            }
        }
        // "Syncing…" and the answer have their own tags. Android keeps a notice's timeout when the notice is
        // replaced, so an answer posted over "Syncing…" went away when the "Syncing…" timeout ran out.
        return runCatching {
            if (n == GitSyncPlan.Notice.Syncing) nm.cancel(TAG_ANSWER, NoticeIds.SYNC)
            else nm.cancel(TAG_SYNCING, NoticeIds.SYNC)
            nm.notify(if (n == GitSyncPlan.Notice.Syncing) TAG_SYNCING else TAG_ANSWER, NoticeIds.SYNC, b.build())
            true
        }.getOrDefault(false)
    }

    private const val TAG_SYNCING = "obsi.sync.syncing"
    private const val TAG_ANSWER = "obsi.sync.answer"

    private fun cancelNotice(c: Context) {
        runCatching {
            val nm = c.getSystemService(NotificationManager::class.java) ?: return@runCatching
            nm.cancel(TAG_SYNCING, NoticeIds.SYNC)
            nm.cancel(TAG_ANSWER, NoticeIds.SYNC)
        }
    }

    /** When .git/FETCH_HEAD last changed, or null when the vault or its .git folder cannot be read. */
    private fun fetchHeadAt(c: Context): Long? = repoStateNow(c)?.first

    private fun send(c: Context, pkg: String): Boolean {
        // The documented way: GitSync's exported service, action INTENT_SYNC. No extras: GitSync syncs the repo it
        // has selected, with its own commit message.
        if (startSync(c, pkg)) return true
        // GitSync is idle. While this app is on screen, binding to GitSyncService lifts GitSync out of idle (a
        // bound app takes its client's standing), and then the start is allowed. Not on the main thread: it waits.
        if (inFront && Looper.myLooper() != Looper.getMainLooper() && bind(c, pkg)) {
            val until = System.currentTimeMillis() + WAKE_MS
            while (System.currentTimeMillis() < until) {
                Thread.sleep(250)
                if (startSync(c, pkg)) return true // the binding stays until the watch ends
            }
            unbind(c)
        }
        // GitSync's own "Sync now" shortcut path, a broadcast to its widget receiver. It needs GitSync to have been
        // opened once (that is when it registers the callback). Foreground: delivered without the queue's wait.
        return runCatching {
            c.sendBroadcast(
                Intent(WIDGET_ACTION).setClassName(pkg, WIDGET_RECEIVER)
                    .setData(Uri.parse("gitsync://sync-now"))
                    .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES or Intent.FLAG_RECEIVER_FOREGROUND),
            )
            true
        }.getOrDefault(false)
    }

    private fun startSync(c: Context, pkg: String): Boolean = try {
        c.startService(Intent(ACTION).setClassName(pkg, SERVICE)) != null
    } catch (e: IllegalStateException) {
        false // GitSync is idle in the background: Android does not let anyone start its services now
    } catch (e: SecurityException) {
        false
    }

    // GitSyncService answers a bind with no binder (onBind returns null). The binding still holds GitSync's
    // process up at this app's standing until it is let go.
    private val bindLock = Any()
    private var binding: ServiceConnection? = null

    private fun bind(c: Context, pkg: String): Boolean = synchronized(bindLock) {
        if (binding != null) return@synchronized true
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {}
            override fun onServiceDisconnected(name: ComponentName?) {}
        }
        val ok = runCatching {
            c.applicationContext.bindService(Intent().setClassName(pkg, SERVICE), conn, Context.BIND_AUTO_CREATE)
        }.getOrDefault(false)
        if (ok) binding = conn else runCatching { c.applicationContext.unbindService(conn) }
        ok
    }

    private fun unbind(c: Context) {
        synchronized(bindLock) {
            binding?.let { runCatching { c.applicationContext.unbindService(it) } }
            binding = null
        }
    }

    /** A failed request says so once a day, and only while the app is on screen. */
    private fun tell(c: Context, problem: String, now: Long) {
        val p = prefs(c)
        if (now - p.getLong(PROBLEM_TOLD, 0L) in 0 until 24 * 3_600_000L) return
        Handler(Looper.getMainLooper()).post {
            val life = androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle
            if (!life.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) return@post
            p.edit().putLong(PROBLEM_TOLD, now).apply()
            android.widget.Toast.makeText(c, problem, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    /**
     * The newest of this app's last ask and GitSync's last fetch, 0 for never. Any Obsi app's ask moves the fetch,
     * so this is the clock for one ask at a time across the apps ([SyncPlan.GAP_MS]). Off the main thread: it
     * lists the .git folder once.
     */
    fun lastAsked(c: Context): Long = maxOf(prefs(c).getLong(REQUEST, 0L), fetchHeadAt(c) ?: 0L)

    // ---------- pull before write ----------

    /** The newest request by any Obsi app. Asks the other apps only when this app's own request is old. */
    private fun lastRequestAny(c: Context, now: Long): Long {
        val mine = prefs(c).getLong(REQUEST, 0L)
        if (!GitSyncPlan.pullDue(mine, now)) return mine
        return maxOf(mine, others(c).second)
    }

    /**
     * When the app comes to the front: pull, if nobody asked lately. Never waits. An app that runs [SyncTriggers]
     * leaves this to it (its own rules for open, unlock and the timer).
     */
    private fun pullNow(c: Context) {
        if (SyncTriggers.started) return
        if (!enabled(c) || settings(c)?.syncOnOpen == false) return
        val now = System.currentTimeMillis()
        if (GitSyncPlan.pullDue(lastRequestAny(c, now), now)) request(c)
    }

    /**
     * Call right before reading a note to change it. After a long gap with no sync, it asks GitSync to pull and
     * waits for the pull to land, at most [GitSyncPlan.WAIT_MS]. It never waits on the main thread, and costs one
     * look at a saved time when a sync was asked lately.
     */
    fun beforeWrite(c: Context) {
        if (!enabled(c) || settings(c)?.syncPullFirst == false) return
        val now = System.currentTimeMillis()
        if (!GitSyncPlan.pullDue(lastRequestAny(c, now), now)) return
        if (!request(c)) return
        if (Looper.myLooper() == Looper.getMainLooper()) return
        val s = settings(c) ?: return
        val t = tree(s) ?: return
        val git = gitDir(c, t) ?: return
        val gitId = runCatching { DocumentsContract.getDocumentId(git.uri) }.getOrNull() ?: return
        val start = System.currentTimeMillis()
        while (true) {
            val (fetchAt, locked) = repoState(c, t, gitId)
            if (GitSyncPlan.pullDone(now, fetchAt, locked, System.currentTimeMillis() - start)) return
            Thread.sleep(300)
        }
    }

    /** When .git/FETCH_HEAD last changed, and whether .git/index.lock is there: one listing of the .git folder. */
    private fun repoState(c: Context, t: Uri, gitId: String): Pair<Long, Boolean> = runCatching {
        var fetch = 0L
        var lock = false
        c.contentResolver.query(
            DocumentsContract.buildChildDocumentsUriUsingTree(t, gitId),
            arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_LAST_MODIFIED), null, null, null,
        )?.use { q ->
            while (q.moveToNext()) when (q.getString(0)) {
                "FETCH_HEAD" -> fetch = if (q.isNull(1)) 0L else q.getLong(1)
                "index.lock" -> lock = true
            }
        }
        fetch to lock
    }.getOrDefault(0L to false)

    // ---------- push after write ----------

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val frontCheck = Runnable { scope.launch { runCatching { appRef?.let { check(it, leaving = false) } } } }
    @Volatile private var appRef: Context? = null

    /**
     * Call after any write to the vault. Costs a saved time and an alarm. The push goes out once saving has
     * stopped for the Sync page's "Push after saving" time; while the app is on screen a timer runs it on time
     * (an alarm can wait), with the alarm kept as a back-up for an app that is closed.
     */
    fun wrote(c: Context) {
        if (!runCatching { enabled(c) }.getOrDefault(false)) return
        val s = settings(c) ?: return
        val now = System.currentTimeMillis()
        val quiet = GitSyncPlan.quietMs(s.syncPushDelay)
        prefs(c).edit().putLong(WRITE, now).apply()
        if (!s.syncPushAfter) return
        if (inFront) {
            appRef = c.applicationContext
            main.removeCallbacks(frontCheck)
            main.postDelayed(frontCheck, quiet + 250L) // a hair late, so the quiet has surely passed
            schedule(c, now + quiet + GitSyncPlan.QUIET_MS)
        } else schedule(c, now + quiet)
    }

    private fun alarm(c: Context): PendingIntent = PendingIntent.getBroadcast(
        c.applicationContext, 7301, Intent(c.applicationContext, GitSyncReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /**
     * One alarm per app: a new write moves it. Inexact, so it needs no permission; it still runs with the app
     * closed, and "while idle" lets it through a dozing phone (Android spaces those out).
     */
    private fun schedule(c: Context, at: Long) {
        runCatching { c.getSystemService(AlarmManager::class.java)?.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, alarm(c)) }
    }

    /** Sends the push request when it is due. [leaving]: the app just left the screen. */
    internal fun check(c: Context, leaving: Boolean) {
        if (!enabled(c)) return
        val s = settings(c) ?: return
        if (!GitSyncPlan.pushWanted(leaving, s.syncPushAfter, s.syncOnLeave)) return
        val p = prefs(c)
        val myWrite = p.getLong(WRITE, 0L)
        val myRequest = p.getLong(REQUEST, 0L)
        if (myWrite <= 0L || myRequest > myWrite) return
        val (theirWrite, theirRequest) = others(c)
        val now = System.currentTimeMillis()
        val quiet = GitSyncPlan.quietMs(s.syncPushDelay)
        when (val d = GitSyncPlan.push(GitSyncPlan.newest(myWrite, theirWrite), GitSyncPlan.newest(myRequest, theirRequest), now, leaving, quiet)) {
            GitSyncPlan.Push.None -> {}
            is GitSyncPlan.Push.Wait -> schedule(c, now + d.ms)
            GitSyncPlan.Push.Send -> request(c)
        }
    }

    // ---------- start ----------

    /** Call once from the app's start ([app.obsi.core.ObsiStart]). Pulls when the app comes to the front, pushes when it leaves. */
    fun start(app: Application) {
        Handler(Looper.getMainLooper()).post {
            val life = androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle
            life.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
                override fun onStart(owner: androidx.lifecycle.LifecycleOwner) {
                    inFront = true
                    scope.launch {
                        runCatching {
                            // The vault may have become a repo (or stopped being one) while the app was away. Looked
                            // at here, off the main thread, so a write never lists the vault folder.
                            settings(app)?.let { vaultIsRepo(app, it, fresh = true) }
                            changed()
                            pullNow(app)
                        }
                    }
                }

                override fun onStop(owner: androidx.lifecycle.LifecycleOwner) {
                    inFront = false
                    main.removeCallbacks(frontCheck)
                    scope.launch { runCatching { check(app, leaving = true) } }
                }
            })
        }
    }

    /**
     * What the Sync page and a status line show. Off the main thread: it may look in the vault and ask the other
     * apps. [line]: the page's line. [short]: "Synced 2 min ago", "Syncing…", "Not synced", or null.
     */
    data class Info(
        val installed: Boolean, val on: Boolean, val line: String, val problem: Boolean, val short: String? = null,
        /** GitSync is not on the battery allowlist, so syncs can need a tap ([asleep]). */
        val asleep: Boolean = false,
    )

    fun info(c: Context, s: AppSettings): Info {
        val installed = installedPackage(c) != null
        val repo = vaultIsRepo(c, s, fresh = true)
        val on = GitSyncPlan.on(s.gitSync, installed, repo)
        val now = System.currentTimeMillis()
        val p = prefs(c)
        val last = if (on) maxOf(p.getLong(REQUEST, 0L), others(c).second) else 0L
        val fetchAt = if (on) fetchHeadAt(c) ?: 0L else 0L
        var problem = when {
            !installed && s.gitSync == "on" -> "GitSync is not installed."
            on -> p.getString(PROBLEM, null)
            else -> null
        }
        // GitSync synced since (opened by hand, or on its own): the old "did not answer" is over.
        if (GitSyncPlan.problemCleared(problem, last, fetchAt)) { p.edit().remove(PROBLEM).apply(); problem = null }
        val short = if (on) GitSyncPlan.shortLine(problem != null, last, fetchAt, now) else null
        return Info(installed, on, GitSyncPlan.status(on, repo, last, fetchAt, problem, now), problem != null, short, installed && asleep(c))
    }
}

/**
 * The tap on "Not synced. Tap to sync": opens GitSync (a notification may open an activity, not start a
 * service) and asks again once it is awake. Shows nothing of its own.
 */
class GitSyncOpenActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        GitSync.openAndSync(this)
        finish()
    }
}

/** The push alarm: sends the request when the apps have stopped writing. Not exported: only this app's alarm reaches it. */
class GitSyncReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val pending = goAsync()
        Thread {
            try { runCatching { GitSync.check(app, leaving = false) } } finally { pending.finish() }
        }.start()
    }
}
