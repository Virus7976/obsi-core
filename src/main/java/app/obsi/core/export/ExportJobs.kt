package app.obsi.core.export

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import app.obsi.core.Jobs
import app.obsi.core.R
import app.obsi.core.notify.NoticeIds
import app.obsi.core.notify.NoticeKit
import app.obsi.core.notify.NoticeRules
import app.obsi.core.notify.ObsiNotify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Runs exports in the background, so the sheet can close and the phone can sleep while a video downloads. Each run
 * shows on the row it came from (a ring round its icon), in the app's jobs ring ([Jobs]), and, once it takes more than
 * a moment, in a notification with how far it is and Cancel. A run that took a while, or finished while the app was
 * away, ends with a notification that has Open and Share; a quick one ends with a short note on screen.
 *
 * Runs keep going while the app is out of sight (a foreground service holds the process up once a run passes a
 * second and a half). Runs are keyed: the same key cannot run twice at once.
 *
 * The sheet calls these; an app calls them only to start an export from somewhere else (a notification button,
 * a widget):
 * ```
 * ExportJobs.save(context, key = "video-$id-mp4", option, fileName = option.fileName(title))
 * ```
 */
object ExportJobs {
    enum class State { Running, Done, Failed }

    /** Where a run puts its file. */
    sealed class Where {
        /** Downloads/Obsi/<App>. */
        object Downloads : Where()
        /** A place picked with Save as. */
        class Picked(val uri: Uri) : Where()
        /** Made in the cache, then the share sheet opens. */
        object Share : Where()
        /** An [ExportOption.action]: no file. */
        object Action : Where()
    }

    /**
     * One run, as the row shows it. [progress] 0 to 1, null while it cannot tell. [message] says what happened when it
     * ended ("Saved to Downloads/Obsi/ObsiTube", or why it failed). [uri] is the file made.
     */
    data class Run(
        val key: String,
        val label: String,
        val name: String,
        val mime: String,
        val where: Where,
        val state: State = State.Running,
        val progress: Float? = null,
        val message: String = "",
        val uri: Uri? = null,
        val startedAt: Long = SystemClock.elapsedRealtime(),
        /** Set when it finished only in part ([exportPartly]): the row to run for what is missing. */
        val retry: ExportOption? = null,
    ) {
        /** True when it was saved, but not all of it ([exportPartly]). */
        val partial: Boolean get() = state == State.Done && retry != null
    }

    private val _runs = MutableStateFlow<Map<String, Run>>(emptyMap())

    /** Every run now, and the ones that ended (until [forget] or a new run on the same key). */
    val runs: StateFlow<Map<String, Run>> = _runs.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = ConcurrentHashMap<String, Job>()

    /** A run that takes longer than this gets the notification, and its end is told by notification too. */
    private const val SHOW_AFTER_MS = 1_500L

    /** True while [key] runs. */
    fun running(key: String) = _runs.value[key]?.state == State.Running

    /** True while any export runs. */
    fun anyRunning() = _runs.value.values.any { it.state == State.Running }

    /** Saves [option] as [fileName] to Downloads/Obsi/<App>, or to [to] when the person picked a place (Save as). */
    fun save(context: Context, key: String, option: ExportOption, fileName: String, to: Uri? = null) =
        start(context, key, option, fileName, if (to != null) Where.Picked(to) else Where.Downloads)

    /** Makes [option] as [fileName] in the cache, then opens the share sheet (or a notification with Share when away). */
    fun share(context: Context, key: String, option: ExportOption, fileName: String) = start(context, key, option, fileName, Where.Share)

    /** Runs an [ExportOption.action] row. */
    fun act(context: Context, key: String, option: ExportOption) = start(context, key, option, option.label, Where.Action)

    /** Stops [key]. What it wrote so far is removed (a stopped download keeps its pieces, to resume). */
    fun cancel(key: String) { jobs[key]?.cancel() }

    /** Stops every run. */
    fun cancelAll() { jobs.values.forEach { it.cancel() } }

    /**
     * Runs what [key]'s last run left out ([exportPartly]), under the same key so its row shows it, to the same kind
     * of place. False when there is nothing to retry (or it is a Save as, which needs the picker again).
     */
    fun retry(context: Context, key: String): Boolean {
        val last = _runs.value[key] ?: return false
        val again = last.retry ?: return false
        val name = again.fileName(last.name.substringBeforeLast('.'))
        when (last.where) {
            Where.Share -> share(context, key, again, name)
            Where.Downloads -> save(context, key, again, name)
            else -> return false
        }
        return true
    }

    /** Forgets how [key] ended, so its row looks fresh again. */
    fun forget(key: String) = _runs.update { m -> if (m[key]?.state == State.Running) m else m - key }

    private fun start(context: Context, key: String, option: ExportOption, fileName: String, where: Where) {
        val app = context.applicationContext
        if (running(key)) return
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            Jobs.askPermission.value = true
        }
        val run = Run(key, option.label, fileName, option.mime, where)
        _runs.update { it + (key to run) }
        val tag = tag(key)
        Jobs.put(tag, fileName, step(run), 0, 0, Jobs.State.Running)
        val job = scope.launch {
            val outcome = ExportOutcome()
            var last = -1f
            var lastAt = 0L
            val progress: (Float) -> Unit = { f ->
                val p = f.coerceIn(0f, 1f)
                val now = SystemClock.uptimeMillis()
                if (p - last >= 0.01f || p >= 1f && last < 1f) {
                    last = p
                    _runs.update { m -> m[key]?.let { m + (key to it.copy(progress = p)) } ?: m }
                    Jobs.put(tag, fileName, step(run), (p * 100).toInt(), 100, Jobs.State.Running)
                    if (now - lastAt >= 700) { lastAt = now; ExportService.refresh(app) }
                }
            }
            try {
                val uri: Uri? = withContext(outcome) {
                    when (where) {
                        Where.Downloads -> ExportSave.toDownloads(app, fileName, option.mime) { option.write(app, it, progress) }
                        is Where.Picked -> ExportSave.toUri(app, where.uri) { option.write(app, it, progress) }
                        Where.Share -> ExportSave.uriFor(app, ExportSave.toCache(app, fileName) { option.write(app, it, progress) })
                        Where.Action -> null
                    }
                }
                val said = if (where == Where.Action) withContext(ExportProgress(progress)) { option.action?.invoke(app) }.orEmpty() else ""
                val partly = outcome.message?.takeIf { it.isNotBlank() }
                val msg = partly ?: when (where) {
                    Where.Downloads -> "Saved to ${ExportSave.shownFolder()}"
                    is Where.Picked -> "Saved"
                    Where.Share -> "Ready to share"
                    Where.Action -> said
                }
                val took = SystemClock.elapsedRealtime() - run.startedAt
                val retry = if (partly != null) outcome.retry else null
                _runs.update { m -> m + (key to run.copy(state = State.Done, progress = 1f, message = msg, uri = uri, retry = retry)) }
                Jobs.put(tag, fileName, msg.ifBlank { "Done" }, 1, 1, Jobs.State.Done)
                val here = inFront()
                when {
                    where == Where.Share && uri != null && here -> withContext(Dispatchers.Main) { ExportSave.share(app, uri, option.mime, fileName) }
                    // A partial save always gets the notification: it has Retry, and it is worth knowing.
                    uri != null && (!here || took > SHOW_AFTER_MS || partly != null) -> doneNotice(app, key, fileName, msg, uri, option.mime, retry != null && where != Where.Share)
                    // An analysis that ends out of sight says so: it has no file to open, so a tap opens the app.
                    where == Where.Action && !here -> actionDoneNotice(app, key, run, msg)
                    msg.isNotBlank() -> toast(app, if (where == Where.Downloads) "$fileName saved to ${ExportSave.shownFolder()}" else msg)
                }
            } catch (e: CancellationException) {
                _runs.update { it - key }
                Jobs.remove(tag)
                throw e
            } catch (e: Throwable) {
                val why = ExportErrors.plain(e)
                _runs.update { m -> m + (key to run.copy(state = State.Failed, message = why)) }
                Jobs.put(tag, fileName, why, 0, 0, Jobs.State.Failed)
                val head = if (where == Where.Action) "${run.label} stopped" else "Could not save ${run.label}"
                if (inFront()) toast(app, "$head. $why") else failedNotice(app, key, if (where == Where.Action) head else "Could not save $fileName", why)
            } finally {
                jobs.remove(key)
                ExportService.refresh(app)
            }
        }
        jobs[key] = job
        // Quick exports (a Markdown file) end before this: no notification, no service.
        scope.launch {
            delay(SHOW_AFTER_MS)
            if (running(key)) ExportService.start(app)
        }
    }

    private fun step(run: Run) = when (run.where) {
        Where.Share -> "Making ${run.label}"
        Where.Action -> run.label
        else -> "Saving ${run.label}"
    }

    private fun tag(key: String) = "export:$key"

    /** What an action works on: an analysis key is "<title>|analyze-deep". Null when the key has no title. */
    private fun what(run: Run): String? = run.key.substringBefore('|', "").trim().takeIf { it.isNotEmpty() }

    private fun actionDoneNotice(context: Context, key: String, run: Run, msg: String) {
        val nm = ObsiNotify.manager(context, ObsiNotify.Channel.Work) ?: return
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return
        val open = PendingIntent.getActivity(
            context, NoticeRules.requestCode(CODE_OPEN, key), launch,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val text = listOfNotNull(what(run), msg.takeIf { it.isNotBlank() }).joinToString(" · ").ifBlank { "Done" }
        val b = ObsiNotify.builder(context, ObsiNotify.Channel.Work.id, R.drawable.obsi_ic_model)
            .setContentTitle("${run.label} done")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setTimeoutAfter(NoticeRules.DONE_TIMEOUT_MS)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
        ObsiNotify.lockScreenSafe(context, b, ObsiNotify.Channel.Work.id, "Done")
        runCatching { nm.notify(tag(key), NoticeIds.EXPORT, b.build()) }
    }

    private fun inFront(): Boolean = runCatching {
        ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    }.getOrDefault(false)

    private suspend fun toast(context: Context, text: String) = withContext(Dispatchers.Main) {
        runCatching { Toast.makeText(context, text, Toast.LENGTH_SHORT).show() }
    }

    // ------------------------------------------------------------------ notifications

    private const val CODE_OPEN = 0x58000
    private const val CODE_SHARE = 0x68000
    private const val CODE_CANCEL = 0x78000
    private const val CODE_RETRY = 0x88000

    /** The notification of the running exports: the first one's name and progress, Cancel (or Cancel all). */
    internal fun runningNotice(context: Context): Notification {
        val live = _runs.value.values.filter { it.state == State.Running }.sortedBy { it.startedAt }
        val first = live.firstOrNull()
        val ch = ObsiNotify.Channel.Work
        ObsiNotify.ensure(context, ch.id, ch.label, ch.importance, ch.about)
        // AI work (an analysis) wears the AI mark and names what it reads; a file being saved keeps the arrow.
        val acting = first?.where == Where.Action
        val b = ObsiNotify.builder(context, ch.id, if (acting) R.drawable.obsi_ic_model else android.R.drawable.stat_sys_download)
            .setSilent(true)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
        if (first == null) return b.setContentTitle("Saving").build()
        val pct = first.progress?.let { (it * 100).toInt() }
        val text = (if (acting) what(first) ?: "" else first.name) + (pct?.let { (if (acting && what(first) == null) "" else " · ") + "$it%" } ?: "")
        b.setContentTitle(
            when {
                live.size == 1 -> step(first)
                live.any { it.where == Where.Action } -> "${live.size} jobs running"
                else -> "Saving ${live.size} files"
            },
        ).setContentText(text)
            .setProgress(100, pct ?: 0, pct == null)
        val cancel = NoticeKit.broadcast(context, ExportReceiver::class.java, CODE_CANCEL, ExportReceiver.ACTION_CANCEL) {
            if (live.size == 1) putString(ExportReceiver.EXTRA_KEY, first.key)
        }
        b.addAction(0, if (live.size > 1) "Cancel all" else "Cancel", cancel)
        if (pct != null && NoticeRules.promotable(Build.VERSION.SDK_INT, ongoing = true, title = first.name, wanted = true)) ObsiNotify.promote(b, "$pct%")
        return ObsiNotify.lockScreenSafe(context, b, ch.id, if (acting) "Working" else "Saving", pct?.let { "$it%" } ?: "").build()
    }

    private fun doneNotice(context: Context, key: String, name: String, text: String, uri: Uri, mime: String, canRetry: Boolean = false) {
        val nm = ObsiNotify.manager(context, ObsiNotify.Channel.Work) ?: return
        val open = PendingIntent.getActivity(
            context, NoticeRules.requestCode(CODE_OPEN, key), ExportSave.openIntent(uri, mime),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val share = PendingIntent.getActivity(
            context, NoticeRules.requestCode(CODE_SHARE, key), ExportSave.shareIntent(uri, mime, name),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val b = ObsiNotify.builder(context, ObsiNotify.Channel.Work.id, android.R.drawable.stat_sys_download_done)
            .setContentTitle(name)
            .setContentText(text)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setTimeoutAfter(NoticeRules.DONE_TIMEOUT_MS)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
        val buttons = mutableListOf(NoticeKit.button(open, "Open", opens = true), NoticeKit.button(share, "Share", opens = true))
        if (canRetry) {
            // Fetches only what was left out, as its own file beside the first.
            val retry = NoticeKit.broadcast(context, ExportReceiver::class.java, NoticeRules.requestCode(CODE_RETRY, key), ExportReceiver.ACTION_RETRY) {
                putString(ExportReceiver.EXTRA_KEY, key)
            }
            buttons += NoticeKit.button(retry, "Retry", opens = false)
            b.setStyle(NotificationCompat.BigTextStyle().bigText(text)).setTimeoutAfter(0)
        }
        NoticeKit.actions(b, buttons)
        ObsiNotify.lockScreenSafe(context, b, ObsiNotify.Channel.Work.id, "Saved")
        runCatching { nm.notify(tag(key), NoticeIds.EXPORT, b.build()) }
    }

    private fun failedNotice(context: Context, key: String, name: String, why: String) {
        val nm = ObsiNotify.manager(context, ObsiNotify.Channel.Work) ?: return
        val b = ObsiNotify.builder(context, ObsiNotify.Channel.Work.id, android.R.drawable.stat_notify_error)
            .setContentTitle(name)
            .setContentText(why)
            .setStyle(NotificationCompat.BigTextStyle().bigText(why))
            .setAutoCancel(true)
        ObsiNotify.lockScreenSafe(context, b, ObsiNotify.Channel.Work.id, "Stopped")
        runCatching { nm.notify(tag(key), NoticeIds.EXPORT, b.build()) }
    }
}

/**
 * Keeps the app alive while exports run out of sight, with the running notification ([ExportJobs]). Started by
 * [ExportJobs] only once a run takes a moment; stops itself when the last run ends. Declared in core's manifest.
 */
class ExportService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        current = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Always go to the foreground first: a service started this way that skips it crashes the app.
        val n = ExportJobs.runningNotice(this)
        val ok = runCatching {
            if (Build.VERSION.SDK_INT >= 29) startForeground(NoticeIds.EXPORT, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else startForeground(NoticeIds.EXPORT, n)
        }.isSuccess
        if (!ok || !ExportJobs.anyRunning()) finish()
        return START_NOT_STICKY
    }

    /** Android 15: a data sync service may run 6 hours a day. Past that, stop rather than crash; the runs go on. */
    override fun onTimeout(startId: Int, fgsType: Int) = finish()

    override fun onDestroy() {
        if (current === this) current = null
        super.onDestroy()
    }

    private fun finish() {
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    companion object {
        @Volatile
        private var current: ExportService? = null

        /** Starts the service, if it is not running. Fails quietly where Android does not allow it (the app is away). */
        internal fun start(context: Context) {
            if (current != null) { refresh(context); return }
            runCatching { ContextCompat.startForegroundService(context, Intent(context, ExportService::class.java)) }
        }

        /** Shows the runs as they are now, or stops when none is left. */
        internal fun refresh(context: Context) {
            val s = current ?: return
            if (!ExportJobs.anyRunning()) { s.finish(); return }
            if (!ObsiNotify.canPost(context)) return
            runCatching { ObsiNotify.manager(context, ObsiNotify.Channel.Work)?.notify(NoticeIds.EXPORT, ExportJobs.runningNotice(context)) }
        }
    }
}

/** The Cancel button of the running exports' notification. Not exported: only this app's notification reaches it. */
class ExportReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val key = intent.getStringExtra(EXTRA_KEY)
        when (intent.action) {
            ACTION_CANCEL -> if (key != null) ExportJobs.cancel(key) else ExportJobs.cancelAll()
            ACTION_RETRY -> {
                if (key != null) ObsiNotify.manager(context, ObsiNotify.Channel.Work)?.cancel("export:$key", NoticeIds.EXPORT)
                // The app was closed since: what was missing is no longer known. Say so rather than do nothing.
                if (key == null || !ExportJobs.retry(context, key)) {
                    Toast.makeText(context, "Open the app and tap Retry on the row to fetch the rest.", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    companion object {
        const val ACTION_CANCEL = "app.obsi.core.export.CANCEL"
        const val ACTION_RETRY = "app.obsi.core.export.RETRY"
        const val EXTRA_KEY = "key"
    }
}

/**
 * How a row's write says it finished only in part. Call [exportPartly] from inside [ExportOption.write]; the file is
 * still saved, and the row then shows the message with a Retry that runs the given row.
 */
class ExportOutcome : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ExportOutcome>

    @Volatile var message: String? = null
    @Volatile var retry: ExportOption? = null
}

/**
 * From inside [ExportOption.write]: the file is saved, but not all of it. [message] is the row's line ("Saved 41 of
 * 42 lessons. 1 could not be fetched."), [retry] the row that fetches what is missing (its Retry). Does nothing
 * outside a run.
 */
suspend fun exportPartly(message: String, retry: ExportOption? = null) {
    currentCoroutineContext()[ExportOutcome]?.let { it.message = message; it.retry = retry }
}
