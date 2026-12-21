package app.obsi.core.time

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import app.obsi.core.Brand
import app.obsi.core.ObsiApp
import app.obsi.core.share.SharedHighlights
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** What ObsiTime is tracking now, as the other Obsi apps see it. */
data class TimeNow(
    val path: String,
    /** "#4c7bd9", or "" for the app's accent. */
    val colour: String,
    /** When it started, in ms since 1970. */
    val startMs: Long,
) {
    /** "School/Math · 25 min" at [nowMs]. */
    fun line(nowMs: Long): String = "$path · ${TimeShare.minutesText(((nowMs - startMs) / 60_000L).toInt())}"
}

/**
 * ObsiTime's running entry, shared with the other Obsi apps (design §7). ObsiTime answers `time` on its share
 * provider (guarded by OBSI_SHARE, like the highlights) and takes `time.start` / `time.stop` calls. On every
 * change it sends one broadcast to each Obsi app on the phone. Nothing polls: an app reads the state once when
 * it comes to the front, and keeps what the broadcasts tell it while it runs.
 */
object TimeShare {
    const val ACTION_CHANGED = "app.obsi.TIME_CHANGED"
    const val PATH = "time"
    const val START = "time.start"
    const val STOP = "time.stop"
    /** Auto track: another app tells ObsiTime what it shows now ([Seen]). One call per play, pause or new item. */
    const val SEEN = "time.seen"
    /** Opens ObsiTime's "Track this as…" screen for a [Seen] in the extras. */
    const val ACTION_TRACK_AS = "app.obsitime.TRACK_AS"
    /** The permission ObsiTime defines (core manifest): only apps with an Obsi key hold it. */
    val PERMISSION = ObsiApp.Time.pkg + ".permission.OBSI_SHARE"
    private val columns = arrayOf("path", "colour", "start")

    /** ObsiTime only: what runs now. Set in Application.onCreate. */
    @Volatile var source: (() -> TimeNow?)? = null
    /** ObsiTime only: starts ([START], with a path) or stops ([STOP]) for another app. */
    @Volatile var act: ((method: String, path: String?) -> Unit)? = null
    /** ObsiTime only: Auto track hears what another app shows now. Its app is the caller's, never what it says. */
    @Volatile var onSeen: ((Seen) -> Unit)? = null

    /** "25 min", "1 h 5 min". */
    fun minutesText(min: Int): String {
        val m = maxOf(0, min)
        return if (m >= 60) "${m / 60} h ${m % 60} min" else "$m min"
    }

    internal fun cursor(): Cursor = MatrixCursor(columns, 1).apply {
        runCatching { source?.invoke() }.getOrNull()?.let { addRow(arrayOf<Any>(it.path, it.colour, it.startMs)) }
    }

    /**
     * Handles a share-provider call. True when it was one of ours. [caller] is the calling package: a [SEEN]
     * from a package that is not an Obsi app is dropped.
     */
    internal fun call(method: String, arg: String?, extras: Bundle? = null, caller: String? = null): Boolean {
        if (method == SEEN) {
            val from = caller?.let { ObsiApp.ofPackage(it) } ?: return true
            val seen = extras?.let { seenOf(it, from) } ?: return true
            runCatching { onSeen?.invoke(seen) }
            return true
        }
        if (method != START && method != STOP) return false
        runCatching { act?.invoke(method, arg) }
        return true
    }

    // ---------------------------------------------------------------- Auto track: what an app shows now

    /** [seen] as plain values, the form [seenBundle] carries. No Android here, so it is unit tested. */
    fun seenValues(seen: Seen): Map<String, Any> = linkedMapOf(
        "app" to seen.app.name,
        "kind" to seen.kind.name,
        "id" to seen.id,
        "title" to seen.title,
        "source" to seen.source,
        "domain" to seen.domain,
        "book" to seen.book,
        "tags" to seen.tags.joinToString("\u001f"),
        "active" to seen.active,
        "at" to seen.at,
    )

    /**
     * A [Seen] from values [get] reads (a Bundle's, or a map's in tests). Its app is [from], the caller: the
     * "app" value is never trusted. Null when the kind or the id is missing.
     */
    fun seenFrom(get: (String) -> Any?, from: ObsiApp): Seen? {
        val kind = runCatching { Seen.Kind.valueOf(get("kind") as? String ?: return null) }.getOrNull() ?: return null
        val id = (get("id") as? String).orEmpty()
        if (id.isBlank()) return null
        return Seen(
            app = from, kind = kind, id = id,
            title = (get("title") as? String).orEmpty(),
            source = (get("source") as? String).orEmpty(),
            domain = (get("domain") as? String).orEmpty(),
            book = (get("book") as? String).orEmpty(),
            tags = (get("tags") as? String).orEmpty().split('\u001f').filter { it.isNotBlank() },
            active = get("active") as? Boolean ?: false,
            at = (get("at") as? Long) ?: 0L,
        )
    }

    fun seenBundle(seen: Seen): Bundle = Bundle().apply {
        for ((k, v) in seenValues(seen)) when (v) {
            is String -> putString(k, v)
            is Boolean -> putBoolean(k, v)
            is Long -> putLong(k, v)
        }
    }

    /** The [Seen] in [b], from [caller] (the package that sent it, mapped to its app). */
    @Suppress("DEPRECATION")
    fun seenOf(b: Bundle, caller: ObsiApp): Seen? = seenFrom({ b.get(it) }, caller)

    /**
     * The app a "Track this as…" screen was opened from, as the opener says. An activity cannot see its caller,
     * so this is not proof: use it only to fill in a form you confirm, never to act on its own.
     */
    fun claimedApp(b: Bundle?): ObsiApp? = b?.getString("app")?.let { n -> ObsiApp.entries.firstOrNull { it.name == n } }

    /** What makes a [Seen] worth sending again: a new item, or play turned into pause or back. */
    fun seenKey(seen: Seen): String = seen.kind.name + "\u001f" + seen.id + "\u001f" + seen.active

    /** True when [seen] should go to ObsiTime, after [last] (the key of the last one sent for its kind, or null). */
    fun shouldSend(last: String?, seen: Seen): Boolean = seen.id.isNotBlank() && seenKey(seen) != last

    /** ObsiTime only: tells every other Obsi app on the phone what runs now. One broadcast each, no reply. */
    fun tell(context: Context, now: TimeNow?) {
        val ctx = context.applicationContext
        for (other in Brand.others) {
            if (!other.installed(ctx)) continue
            val i = Intent(ACTION_CHANGED).setPackage(other.pkg).putExtras(bundle(now))
            runCatching { ctx.sendBroadcast(i, PERMISSION) }
        }
    }

    internal fun bundle(now: TimeNow?): Bundle = Bundle().apply {
        if (now != null) {
            putString("path", now.path)
            putString("colour", now.colour)
            putLong("start", now.startMs)
        }
    }

    internal fun fromBundle(b: Bundle?): TimeNow? {
        val path = b?.getString("path").orEmpty()
        if (path.isEmpty()) return null
        return TimeNow(path, b?.getString("colour").orEmpty(), b?.getLong("start") ?: 0L)
    }
}

/**
 * The other Obsi apps' side: what ObsiTime tracks, kept in memory, and Start/Stop. [watch] once when a screen
 * shows the chip; [refresh] when the app comes to the front. All of it does nothing when ObsiTime is not on
 * the phone or does not let this app in.
 */
object TimeClient {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _now = MutableStateFlow<TimeNow?>(null)
    val now: StateFlow<TimeNow?> = _now.asStateFlow()
    private val _installed = MutableStateFlow(false)
    /** ObsiTime is on the phone and answers this app. */
    val installed: StateFlow<Boolean> = _installed.asStateFlow()
    @Volatile private var receiver: BroadcastReceiver? = null

    private fun uri() = Uri.parse("content://${SharedHighlights.authority(ObsiApp.Time)}/${TimeShare.PATH}")

    /** Listens for ObsiTime's broadcasts while this app runs. Registered once; costs nothing between changes. */
    fun watch(context: Context) {
        if (Brand.app == ObsiApp.Time || receiver != null) return
        val ctx = context.applicationContext
        synchronized(this) {
            if (receiver != null) return
            val r = object : BroadcastReceiver() {
                override fun onReceive(c: Context, intent: Intent) {
                    _installed.value = true
                    _now.value = TimeShare.fromBundle(intent.extras)
                }
            }
            val filter = IntentFilter(TimeShare.ACTION_CHANGED)
            runCatching {
                if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(r, filter, TimeShare.PERMISSION, null, Context.RECEIVER_EXPORTED)
                else ctx.registerReceiver(r, filter, TimeShare.PERMISSION, null)
                receiver = r
            }
        }
        refresh(ctx)
    }

    /** Reads what runs now, once. */
    fun refresh(context: Context) {
        if (Brand.app == ObsiApp.Time) return
        val ctx = context.applicationContext
        scope.launch {
            if (!ObsiApp.Time.installed(ctx)) { _installed.value = false; _now.value = null; return@launch }
            val read = runCatching {
                ctx.contentResolver.query(uri(), null, null, null, null)?.use { c ->
                    if (!c.moveToFirst()) null
                    else TimeNow(c.getString(0).orEmpty(), c.getString(1).orEmpty(), c.getLong(2))
                }
            }
            _installed.value = read.isSuccess
            if (read.isSuccess) _now.value = read.getOrNull()
        }
    }

    /** Starts [path] in ObsiTime (ending what ran). The broadcast that follows brings the new state. */
    fun start(context: Context, path: String) = call(context, TimeShare.START, path)

    fun stop(context: Context) = call(context, TimeShare.STOP, null)

    /** The last [Seen] sent, per kind, so a title change or a progress tick sends nothing. */
    private val lastSeen = java.util.concurrent.ConcurrentHashMap<Seen.Kind, String>()

    /**
     * Auto track: tells ObsiTime what this app shows now. Sends only when the item or play/pause changed since the
     * last one of its kind. Nothing when ObsiTime is not on the phone. Never throws; safe from any thread.
     */
    fun seen(context: Context, seen: Seen) {
        if (Brand.app == ObsiApp.Time) return
        val key = TimeShare.seenKey(seen)
        if (!TimeShare.shouldSend(lastSeen[seen.kind], seen)) return
        lastSeen[seen.kind] = key
        val ctx = context.applicationContext
        scope.launch {
            runCatching {
                if (!ObsiApp.Time.installed(ctx)) return@runCatching
                ctx.contentResolver.call(uri(), TimeShare.SEEN, seen.id, TimeShare.seenBundle(seen))
            }
        }
    }

    /**
     * Opens ObsiTime's "Track this as…" screen for [seen], to make an Auto track rule for it. False (and nothing
     * opens) when ObsiTime is not on the phone.
     */
    fun trackAs(context: Context, seen: Seen): Boolean {
        if (!ObsiApp.Time.installed(context)) return false
        val i = Intent(TimeShare.ACTION_TRACK_AS).setPackage(ObsiApp.Time.pkg)
            .putExtras(TimeShare.seenBundle(seen)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { context.startActivity(i) }.isSuccess
    }

    private fun call(context: Context, method: String, arg: String?) {
        val ctx = context.applicationContext
        scope.launch { runCatching { ctx.contentResolver.call(uri(), method, arg, null) } }
    }

    /** Opens ObsiTime's picker over this app, to switch to another path. */
    fun openPicker(context: Context) {
        val i = Intent("app.obsitime.PICK").setPackage(ObsiApp.Time.pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(i) }
    }

    /** Opens ObsiTime. */
    fun open(context: Context) {
        context.packageManager.getLaunchIntentForPackage(ObsiApp.Time.pkg)?.let { runCatching { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
    }

    /**
     * The path to offer as "Track this": [base]/[name] ("Learning/Swift course"), or null when it is already
     * tracked (that path or one under it) or there is nothing to name.
     */
    fun suggestion(base: String, name: String, current: String?): String? {
        val n = name.replace('/', '-').replace(Regex("[*\\[\\]|^]"), "").trim()
        val p = TimePaths.cleanPath(if (n.isEmpty()) base else "$base/${n.take(60)}")
        if (p.isEmpty()) return null
        if (current != null && TimePaths.isUnder(current, p)) return null
        return p
    }
}
