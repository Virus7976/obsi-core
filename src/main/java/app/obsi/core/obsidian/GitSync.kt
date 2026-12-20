package app.obsi.core.obsidian

import android.app.AlarmManager
import android.app.Application
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.documentfile.provider.DocumentFile
import app.obsi.core.Brand
import app.obsi.core.ObsiHost
import app.obsi.core.data.AppSettings
import app.obsi.core.share.SharedHighlights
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
 * start a service of an app that sits idle in the background; then the request goes the way GitSync's own
 * "Sync now" shortcut and widget go, a broadcast to its widget receiver, which Android lets through.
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

    private fun settings(c: Context): AppSettings? = runCatching { (c.applicationContext as? ObsiHost)?.settings?.value }.getOrNull()
    private fun tree(s: AppSettings): Uri? = s.linkedVault(s.vault)?.let { s.vaultFolders[it] }?.let { runCatching { Uri.parse(it) }.getOrNull() }

    /** GitSync's package on this phone, or null. A GitSync turned off in the phone's settings counts as there. */
    fun installedPackage(c: Context): String? = packages.firstOrNull { p ->
        runCatching { c.packageManager.getPackageInfo(p, 0); true }.getOrDefault(false)
    }

    private fun turnedOff(c: Context, pkg: String): Boolean =
        runCatching { !c.packageManager.getApplicationInfo(pkg, 0).enabled }.getOrDefault(false)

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
     * nothing back; [pullDone] reads the repo to see a pull land.
     */
    fun request(c: Context): Boolean {
        val ctx = c.applicationContext
        val now = System.currentTimeMillis()
        val pkg = installedPackage(ctx)
        val problem = when {
            pkg == null -> "GitSync is not installed."
            turnedOff(ctx, pkg) -> "GitSync is turned off in the phone's settings."
            send(ctx, pkg) -> null
            else -> "GitSync did not start. Open it once, then tap Sync now."
        }
        val p = prefs(ctx).edit()
        if (problem == null) p.putLong(REQUEST, now).remove(PROBLEM) else p.putString(PROBLEM, problem)
        p.apply()
        if (problem != null) tell(ctx, problem, now)
        else Thread { runCatching { Thread.sleep(GitSyncPlan.ANSWER_MS); checkAnswer(ctx, now) } }.start()
        return problem == null
    }

    /**
     * Handing the request over is not the same as GitSync syncing: when Android has stopped GitSync, the request
     * wakes it but its sync never starts. So look in the repo a little later, and say so when no fetch came.
     */
    private fun checkAnswer(c: Context, requestedAt: Long) {
        val p = prefs(c)
        if (p.getLong(REQUEST, 0L) != requestedAt) return // a newer request checks for itself
        val fetchAt = fetchHeadAt(c) ?: return
        if (GitSyncPlan.answered(requestedAt, fetchAt)) {
            if (p.getString(PROBLEM, null) == GitSyncPlan.NO_ANSWER) p.edit().remove(PROBLEM).apply()
        } else {
            p.edit().putString(PROBLEM, GitSyncPlan.NO_ANSWER).apply()
            tell(c, GitSyncPlan.NO_ANSWER, System.currentTimeMillis())
        }
    }

    /** When .git/FETCH_HEAD last changed, or null when the vault or its .git folder cannot be read. */
    private fun fetchHeadAt(c: Context): Long? {
        val s = settings(c) ?: return null
        val t = tree(s) ?: return null
        val git = gitDir(c, t) ?: return null
        val gitId = runCatching { DocumentsContract.getDocumentId(git.uri) }.getOrNull() ?: return null
        return repoState(c, t, gitId).first
    }

    private fun send(c: Context, pkg: String): Boolean {
        // The documented way: GitSync's exported service, action INTENT_SYNC. No extras: GitSync syncs the repo it
        // has selected, with its own commit message.
        val started = try {
            c.startService(Intent(ACTION).setClassName(pkg, SERVICE)) != null
        } catch (e: IllegalStateException) {
            false // GitSync is idle in the background: Android does not let anyone start its services now
        } catch (e: SecurityException) {
            false
        }
        if (started) return true
        // GitSync's own "Sync now" shortcut path, a broadcast to its widget receiver: Android delivers it even when
        // GitSync is idle. It needs GitSync to have been opened once (that is when it registers the callback).
        return runCatching {
            c.sendBroadcast(
                Intent(WIDGET_ACTION).setClassName(pkg, WIDGET_RECEIVER)
                    .setData(Uri.parse("gitsync://sync-now"))
                    .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES),
            )
            true
        }.getOrDefault(false)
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

    // ---------- pull before write ----------

    /** The newest request by any Obsi app. Asks the other apps only when this app's own request is old. */
    private fun lastRequestAny(c: Context, now: Long): Long {
        val mine = prefs(c).getLong(REQUEST, 0L)
        if (!GitSyncPlan.pullDue(mine, now)) return mine
        return maxOf(mine, others(c).second)
    }

    /** When the app comes to the front: pull, if nobody asked lately. Never waits. */
    private fun pullNow(c: Context) {
        if (!enabled(c)) return
        val now = System.currentTimeMillis()
        if (GitSyncPlan.pullDue(lastRequestAny(c, now), now)) request(c)
    }

    /**
     * Call right before reading a note to change it. After a long gap with no sync, it asks GitSync to pull and
     * waits for the pull to land, at most [GitSyncPlan.WAIT_MS]. It never waits on the main thread, and costs one
     * look at a saved time when a sync was asked lately.
     */
    fun beforeWrite(c: Context) {
        if (!enabled(c)) return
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

    /** Call after any write to the vault. Costs a saved time and an alarm. */
    fun wrote(c: Context) {
        if (!runCatching { enabled(c) }.getOrDefault(false)) return
        val now = System.currentTimeMillis()
        prefs(c).edit().putLong(WRITE, now).apply()
        schedule(c, now + GitSyncPlan.QUIET_MS)
    }

    private fun alarm(c: Context): PendingIntent = PendingIntent.getBroadcast(
        c.applicationContext, 7301, Intent(c.applicationContext, GitSyncReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** One alarm per app: a new write moves it. Inexact, so it needs no permission; it still runs with the app closed. */
    private fun schedule(c: Context, at: Long) {
        runCatching { c.getSystemService(AlarmManager::class.java)?.set(AlarmManager.RTC_WAKEUP, at, alarm(c)) }
    }

    /** Sends the push request when it is due. [leaving]: the app just left the screen. */
    internal fun check(c: Context, leaving: Boolean) {
        if (!enabled(c)) return
        val p = prefs(c)
        val myWrite = p.getLong(WRITE, 0L)
        val myRequest = p.getLong(REQUEST, 0L)
        if (myWrite <= 0L || myRequest > myWrite) return
        val (theirWrite, theirRequest) = others(c)
        val now = System.currentTimeMillis()
        when (val d = GitSyncPlan.push(GitSyncPlan.newest(myWrite, theirWrite), GitSyncPlan.newest(myRequest, theirRequest), now, leaving)) {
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
                    scope.launch { runCatching { check(app, leaving = true) } }
                }
            })
        }
    }

    /** What the setting row shows. Off the main thread: it may look in the vault and ask the other apps. */
    data class Info(val installed: Boolean, val on: Boolean, val line: String, val problem: Boolean)

    fun info(c: Context, s: AppSettings): Info {
        val installed = installedPackage(c) != null
        val repo = vaultIsRepo(c, s, fresh = true)
        val on = GitSyncPlan.on(s.gitSync, installed, repo)
        val now = System.currentTimeMillis()
        val p = prefs(c)
        val problem = when {
            !installed && s.gitSync == "on" -> "GitSync is not installed."
            on -> p.getString(PROBLEM, null)
            else -> null
        }
        val last = if (on) maxOf(p.getLong(REQUEST, 0L), others(c).second) else 0L
        return Info(installed, on, GitSyncPlan.status(on, repo, last, problem, now), problem != null)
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
