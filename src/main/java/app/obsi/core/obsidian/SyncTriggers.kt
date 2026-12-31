package app.obsi.core.obsidian

import android.app.AlarmManager
import android.app.Application
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.obsi.core.Brand
import app.obsi.core.ObsiHost
import app.obsi.core.data.AppSettings
import app.obsi.core.notify.NoticeIds
import app.obsi.core.notify.ObsiNotify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Keeps an Obsi app's screens, widgets and notifications in step with the vault, by the rules in [SyncPlan].
 * One call from the app's Application.onCreate, after ObsiStart:
 *
 * ```
 * SyncTriggers.start(this) { why -> myStore.rereadIfChanged() }
 * ```
 *
 * The callback reads the vault again and should be cheap when nothing changed (compare file times): it runs
 * every [WATCH_MS] while the app is on screen, and after each sync. What it does:
 *
 * - **Open**: reads at once, then asks GitSync (if [SyncPlan] says so) and reads again when the pull lands.
 * - **While on screen**: reads every [WATCH_MS], so a change synced in shows without leaving the app.
 * - **GitSync answered**: reads, in any app that is alive, whoever asked.
 * - **Unlock** (High priority only): the app listens for the unlock while it runs, and a small foreground service
 *   ([SyncKeeper]) keeps it running, because Android sends the unlock only to a running app. Screen on reads at once
 *   (no waiting for the network), unlock asks GitSync and reads again, silently. The service's notification is quiet
 *   and posted once per run; a tap opens Android's page to hide it. Swiped away, it never comes back: the service
 *   stops for good ([SyncPlan.Keeper.Quiet]) and the app listens only while Android keeps it in memory.
 * - **Every N minutes** (High only): an alarm that does not wake the phone; it asks only with the screen on.
 *
 * Starting this also takes "Sync when you open the app" over from [GitSync] for this app.
 */
object SyncTriggers {
    /** Why the callback runs. */
    enum class Why { Open, Watch, Screen, Unlock, Synced, Tick }

    /** Reads while the app is on screen this often. */
    const val WATCH_MS = 4_000L

    /** The longest a trigger waits for GitSync's pull before reading anyway. */
    const val WAIT_MS = 25_000L

    private const val TAG = "ObsiSync"
    private const val CHANNEL = "sync-keep"

    @Volatile var started = false
        private set

    /** For tests on a real vault: log that it would ask GitSync, and never ask. */
    @Volatile var dryRun = false

    /** When this app last asked (or would have, in a dry run): the gap holds even before GitSync's own time is saved. */
    @Volatile private var askedAt = 0L

    @Volatile private var reread: (suspend (Why) -> Unit)? = null
    @Volatile private var inFront = false
    private var watchJob: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val reading = Mutex()
    private val asking = Mutex()
    /** The one unlock listener of this process, while [SyncPlan.listenForUnlock] says so. */
    private var unlock: BroadcastReceiver? = null
    private const val PREFS = "obsi-sync-keeper"
    private const val HIDDEN = "hidden"

    /** True once you swiped the unlock notice away: it is not posted again until unlock sync is turned off and on. */
    internal fun hidden(c: Context): Boolean = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(HIDDEN, false)

    internal fun setHidden(c: Context, on: Boolean) {
        val p = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (p.getBoolean(HIDDEN, false) != on) p.edit().putBoolean(HIDDEN, on).apply()
    }

    private fun settings(c: Context): AppSettings? = runCatching { (c.applicationContext as? ObsiHost)?.settings?.value }.getOrNull()

    /** Call once from Application.onCreate. [onReread] reads the vault again (see the class notes). */
    fun start(app: Application, onReread: suspend (Why) -> Unit) {
        reread = onReread
        if (started) return
        started = true
        // A pull that lands while this app is alive, asked by any app: read it.
        scope.launch { GitSync.changes.drop(1).collect { scope.launch { delay(500); read(Why.Synced) } } }
        // A choice changed here or in another app (taken in by the shared settings): listener and timer again.
        scope.launch {
            (app as? ObsiHost)?.settings?.state
                ?.map { Triple(SyncPlan.priority(it, Brand.app), it.syncOnUnlock to it.syncEveryMin, it.gitSync) }
                ?.distinctUntilChanged()?.drop(1)
                ?.collect { GitSync.changed(); arm(app) }
        }
        Handler(Looper.getMainLooper()).post {
            val life = androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle
            life.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
                override fun onStart(owner: androidx.lifecycle.LifecycleOwner) {
                    inFront = true
                    watchJob?.cancel()
                    watchJob = scope.launch {
                        // On screen: the listener may start now (Android lets a visible app start one).
                        runCatching { arm(app) }
                        read(Why.Open)
                        launch { sync(app, SyncPlan.Trigger.Open) }
                        while (isActive && inFront) { delay(WATCH_MS); read(Why.Watch) }
                    }
                }

                override fun onStop(owner: androidx.lifecycle.LifecycleOwner) {
                    inFront = false
                    watchJob?.cancel()
                    watchJob = null
                }
            })
        }
        // A cold start in the background (an alarm, a widget, after a restart): the listener and timer as chosen.
        scope.launch { runCatching { arm(app) } }
    }

    /** Runs the app's read, one at a time. */
    internal suspend fun read(why: Why) {
        val f = reread ?: return
        runCatching { reading.withLock { f(why) } }.onFailure { Log.w(TAG, "read after $why failed", it) }
    }

    /**
     * Asks GitSync to sync for [trigger] when [SyncPlan] says so, waits for the pull (at most [WAIT_MS]) and reads
     * again. True when it asked. Never on the main thread.
     */
    suspend fun sync(c: Context, trigger: SyncPlan.Trigger): Boolean {
        val ctx = c.applicationContext
        val s = settings(ctx) ?: return false
        if (!GitSync.enabled(ctx)) { Log.i(TAG, "$trigger: GitSync is off, reading only"); return false }
        val p = SyncPlan.priority(s, Brand.app)
        if (!SyncPlan.allowed(trigger, p, s)) { Log.i(TAG, "$trigger: off for a $p app"); return false }
        val asked = asking.withLock {
            val last = maxOf(GitSync.lastAsked(ctx), askedAt)
            if (!SyncPlan.shouldAsk(trigger, p, s, last, System.currentTimeMillis())) {
                Log.i(TAG, "$trigger: a sync ran ${(System.currentTimeMillis() - last) / 1000} s ago, not asking again")
                return false
            }
            askedAt = System.currentTimeMillis()
            if (dryRun) { Log.i(TAG, "$trigger: would ask GitSync to sync now (dry run)"); return false }
            val before = GitSync.changes.value
            if (!GitSync.request(ctx, manual = trigger == SyncPlan.Trigger.Manual)) return false
            maxOf(before, GitSync.changes.value)
        }
        Log.i(TAG, "asked GitSync to sync: $trigger")
        withTimeoutOrNull(WAIT_MS) { GitSync.changes.first { it != asked } }
        read(Why.Synced)
        return true
    }

    /** Starts or stops the unlock listener and sets or clears the timer, as the settings say now. */
    suspend fun arm(c: Context) {
        val ctx = c.applicationContext
        val s = settings(ctx) ?: return
        val p = SyncPlan.priority(s, Brand.app)
        val on = runCatching { GitSync.enabled(ctx) }.getOrDefault(false)
        val wants = SyncPlan.listenForUnlock(s, p, on)
        // You turned unlock sync off (or gave High to another app): turning it on again shows the notice once more,
        // which says what it is for. GitSync briefly off or unreadable does not count, so a hidden notice stays hidden.
        if (!(p == SyncPlan.Priority.High && s.syncOnUnlock)) setHidden(ctx, false)
        val keeper = SyncPlan.keeper(wants, hidden(ctx))
        Log.i(TAG, "arm: priority=$p unlock=${s.syncOnUnlock} every=${s.syncEveryMin} gitSync=$on keeper=$keeper")
        if (keeper == SyncPlan.Keeper.None) unlisten(ctx) else listen(ctx)
        if (keeper == SyncPlan.Keeper.Service) startKeeper(ctx) else ctx.stopService(Intent(ctx, SyncKeeper::class.java))
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val at = SyncPlan.nextTick(s, p, on, System.currentTimeMillis())
        // RTC, not RTC_WAKEUP: it never wakes a sleeping phone; it comes when the phone is next awake.
        if (at != null) runCatching { am.set(AlarmManager.RTC, at, tickIntent(ctx)) } else am.cancel(tickIntent(ctx))
    }

    /** Starts this process's unlock listener, once. Android sends these two only to a receiver registered while running. */
    @Synchronized internal fun listen(c: Context) {
        if (unlock != null) return
        val app = c.applicationContext
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                Log.i(TAG, "phone: ${i.action?.substringAfterLast('.')}")
                scope.launch {
                    when (i.action) {
                        // At once, before any network: what is already in the folder shows as the screen comes on.
                        Intent.ACTION_SCREEN_ON -> {
                            read(Why.Screen)
                            // No lock screen (or Smart Lock): Android may not send the unlock, so the screen on counts.
                            val locked = app.getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked ?: true
                            if (!locked) sync(app, SyncPlan.Trigger.Unlock)
                        }
                        Intent.ACTION_USER_PRESENT -> {
                            read(Why.Unlock)
                            sync(app, SyncPlan.Trigger.Unlock)
                        }
                    }
                }
            }
        }
        val f = IntentFilter().apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_USER_PRESENT) }
        // Exported: only the system can send these two (protected broadcasts), and some phones hold back the unlock
        // from a receiver marked not exported.
        if (runCatching { ContextCompat.registerReceiver(app, r, f, ContextCompat.RECEIVER_EXPORTED) }.isSuccess) unlock = r
    }

    @Synchronized private fun unlisten(c: Context) {
        unlock?.let { runCatching { c.applicationContext.unregisterReceiver(it) } }
        unlock = null
    }

    /** You swiped the unlock notice away: it stays away, and the service that needed it stops. */
    internal fun noticeSwiped(c: Context) {
        val ctx = c.applicationContext
        setHidden(ctx, true)
        runCatching { ctx.stopService(Intent(ctx, SyncKeeper::class.java)) }
        Log.i(TAG, "unlock notice swiped away: listening while the app is in memory only")
    }

    private fun startKeeper(c: Context) {
        // Once per run: each start posts the notice again, so a notice the user swiped away would keep coming back.
        if (SyncKeeper.running) return
        // Refused when the app is in the background (Android 12 and up); it starts the next time the app opens.
        runCatching { ContextCompat.startForegroundService(c, Intent(c, SyncKeeper::class.java)) }
            .onFailure { Log.i(TAG, "unlock listener not started now: ${it.javaClass.simpleName}") }
    }

    private fun tickIntent(c: Context): PendingIntent = PendingIntent.getBroadcast(
        c, 7491, Intent(c, SyncTickReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    internal fun keeperNotice(c: Context): android.app.Notification {
        ObsiNotify.ensure(c, CHANNEL, "Sync on unlock", NotificationManager.IMPORTANCE_MIN, "Lets the app sync your vault when you unlock the phone.")
        // A tap opens Android's page for this notice, where it can be hidden for good. Unlock sync keeps working.
        val hide = Intent(android.provider.Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, c.packageName)
            .putExtra(android.provider.Settings.EXTRA_CHANNEL_ID, CHANNEL)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val open = PendingIntent.getActivity(c, 7492, hide, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return ObsiNotify.builder(c, CHANNEL)
            .setContentTitle("Syncs your vault when you unlock")
            .setContentText("Tap to hide this notice. Sync keeps working.")
            .setSilent(true).setShowWhen(false).setOngoing(false)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(open)
            // Swiped away (Android 14 and up allows it): never posted again, see [noticeSwiped].
            .setDeleteIntent(
                PendingIntent.getBroadcast(
                    c, 7493, Intent(c, SyncKeeperSwipedReceiver::class.java),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
            .build()
    }

    internal val keeperScope get() = scope
}

/**
 * Listens for the screen coming on and the phone being unlocked, which Android sends only to a running app. A
 * foreground service, so Android keeps it; started and stopped by [SyncTriggers.arm].
 */
class SyncKeeper : Service() {
    /** The notice is posted once per run, not on each start. */
    private var posted = false

    companion object {
        /** True while the service runs, so [SyncTriggers.arm] does not start it again (and post the notice again). */
        @Volatile var running = false
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        // The listener lives in the process ([SyncTriggers.listen]); this service only keeps the process alive.
        SyncTriggers.listen(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (posted) return START_STICKY
        val n = SyncTriggers.keeperNotice(this)
        val ok = runCatching {
            if (Build.VERSION.SDK_INT >= 34) startForeground(NoticeIds.SYNC_KEEP, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(NoticeIds.SYNC_KEEP, n)
        }.onFailure { Log.i("ObsiSync", "unlock listener refused: ${it.javaClass.simpleName}") }.isSuccess
        if (!ok) { stopSelf(); return START_NOT_STICKY }
        // Swiped away before this start landed: Android still needed the notice above, so take it straight down.
        if (SyncTriggers.hidden(this)) {
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            stopSelf()
            return START_NOT_STICKY
        }
        posted = true
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        super.onDestroy()
    }
}

/** The unlock notice was swiped away ([SyncTriggers.noticeSwiped]). Not exported: only this app's notice sends it. */
class SyncKeeperSwipedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = SyncTriggers.noticeSwiped(context)
}

/** The "Sync every" timer. Sets the next one, then syncs if the screen is on. Not exported. */
class SyncTickReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val done = goAsync()
        SyncTriggers.keeperScope.launch {
            try {
                SyncTriggers.arm(app)
                val screenOn = app.getSystemService(PowerManager::class.java)?.isInteractive == true
                if (SyncPlan.tickAsks(screenOn)) {
                    SyncTriggers.read(SyncTriggers.Why.Tick)
                    // A broadcast has about 10 seconds; the read after a slow pull comes from the GitSync answer.
                    withTimeoutOrNull(8_000) { SyncTriggers.sync(app, SyncPlan.Trigger.Tick) }
                }
            } finally { done.finish() }
        }
    }
}

/**
 * After a restart or an update of the app: the unlock listener again, without opening the app. Android lets an app
 * start its listener from these two broadcasts only (an app start in the background is refused). Not exported.
 */
class SyncBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val app = context.applicationContext
        val done = goAsync()
        SyncTriggers.keeperScope.launch { try { withTimeoutOrNull(8_000) { SyncTriggers.arm(app) } } finally { done.finish() } }
    }
}
