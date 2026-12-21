package app.obsi.core.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import app.obsi.core.Brand
import app.obsi.core.ObsiApp
import app.obsi.core.share.SharedHighlights
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * One "Now playing" widget and one "Continue" widget for all the Obsi player apps, instead of one of each per app.
 *
 * **Who shows them.** Every player app (ObsiTube, ObsiRead, ObsiLearn) declares both widgets. Each turns its own
 * on or off when it opens ([settle], rule in [NowHostRule]), so the phone's widget list has each widget once.
 * An app whose widget is on is a *host*.
 *
 * **What they show.** Each app sends what it plays (with the buttons for it) and its few things to continue to
 * every host, through the share door ([SharedHighlightsProvider][app.obsi.core.share.SharedHighlightsProvider]
 * `call()`, guarded by the Obsi apps' own permission):
 *  - Now playing: on play, pause and a new item ([PlayerWidget.watch]), every [PlayerWidget.TICK_MS] while
 *    playing, after a widget button, and when you leave the app.
 *  - Continue: when you leave the app.
 *
 * A host keeps the newest from each app (and writes the words down, so they survive the host being closed) and
 * draws. When it draws from scratch (a widget placed, the phone restarted) it asks every app instead ([pullNow],
 * [pullContinue]).
 *
 * **Buttons.** Play, Back, Forward, Next, Highlight and the title tap are PendingIntents made by the app that
 * plays, sent along with its state: a tap runs in that app, as that app, and works with it closed, the same as
 * when each app had its own widget ([PlayerButtons]). When a host has the words but not the buttons (it was
 * closed since), a tap opens that app and the host asks it again.
 *
 * **Cost.** An app tells a host only while the host has one of the widgets on the home screen: the host says how
 * many with each answer, and an app stops sending to one that has none until that host asks or the app opens
 * again. No AI.
 */
object NowShare {
    /** An app sends what it plays to a host. The answer says how many Now playing widgets the host has placed. */
    const val NOW_PUSH = "nowPush"
    /** A host asks an app what it plays. The answer is what [NOW_PUSH] sends. */
    const val NOW_ASK = "nowAsk"
    /** An app sends its things to continue to a host. */
    const val CONTINUE_PUSH = "continuePush"
    /** A host asks an app for its things to continue. */
    const val CONTINUE_ASK = "continueAsk"
    /** How many of one widget ([NOW] or [CONTINUE], the arg) this app has on the home screen. */
    const val PLACED = "widgetPlaced"

    const val NOW = "now"
    const val CONTINUE = "continue"

    /** How many things to continue each app sends: as many as the widget shows at its tallest. */
    const val ROWS = 3

    private const val PREFS = "obsi-shared-widgets"
    private const val LIVE_KEY = "liveKey"
    private const val LIVE_AT = "liveAt"
    private const val KEY = "placed"
    /** In each answer to [NOW_PUSH]: the address of the caller's cover this host has, so it is sent only once. */
    private const val ART_HELD = "artHeld"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val main by lazy { Handler(Looper.getMainLooper()) }

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** This app, when it is a player app that declares the shared widgets. ObsiTime is not. */
    private val self: ObsiApp? get() = Brand.app.takeIf { it in NowPick.ORDER }

    // ---------------------------------------------------------------- who shows the widgets

    private fun widgetClass(which: String): Class<*> = if (which == NOW) PlayerWidget::class.java else ContinueWidget::class.java
    private fun component(c: Context, which: String) = ComponentName(c, widgetClass(which))

    /** True when this app's [which] widget is on (in the widget list). The manifest has them on. */
    fun isOn(c: Context, which: String): Boolean = self != null && runCatching {
        when (c.packageManager.getComponentEnabledSetting(component(c, which))) {
            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
            else -> false
        }
    }.getOrDefault(false)

    /** How many [which] widgets of this app are on the home screen. */
    fun placed(c: Context, which: String?): Int {
        val w = which?.takeIf { it == NOW || it == CONTINUE } ?: return 0
        return runCatching { AppWidgetManager.getInstance(c).getAppWidgetIds(component(c, w)).size }.getOrDefault(0)
    }

    /** True when [app] (another app) lists its [which] widget now. A widget turned off is not listed. */
    private fun otherOn(c: Context, app: ObsiApp, which: String): Boolean = runCatching {
        val name = widgetClass(which).name
        AppWidgetManager.getInstance(c).getInstalledProvidersForPackage(app.pkg, null).any { it.provider.className == name }
    }.getOrDefault(false)

    /** The apps that show [which] now, this one included. */
    fun hosts(c: Context, which: String): List<ObsiApp> {
        val me = self
        return NowPick.ORDER.filter { if (it == me) isOn(c, which) else it.installed(c) && otherOn(c, it, which) }
    }

    /**
     * Turns this app's Now playing and Continue widgets on or off by [NowHostRule]. Call when the app opens: it
     * reads two system lists, and asks another app only in the rare case the rule needs it.
     */
    fun settle(context: Context) {
        val c = context.applicationContext
        if (self == null) return
        // An app opened: send to every host again, even one that said it had no widget.
        synchronized(placedTold) { placedTold.clear() }
        scope.launch { for (w in listOf(NOW, CONTINUE)) runCatching { settleOne(c, w) } }
    }

    private fun settleOne(c: Context, which: String) {
        val me = self ?: return
        val on = isOn(c, which)
        val mine = placed(c, which)
        val others = NowPick.ORDER.filter { it != me && it.installed(c) && otherOn(c, it, which) }
        val later = if (NowHostRule.needsLaterPlaced(me, on, mine, others)) laterPlaced(c, others, which) else null
        val keep = NowHostRule.keep(me, on, mine, others, later)
        if (keep == on) return
        c.packageManager.setComponentEnabledSetting(
            component(c, which),
            if (keep) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP,
        )
    }

    /** How many [which] widgets [apps] have placed between them, or null when one cannot say. */
    private fun laterPlaced(c: Context, apps: List<ObsiApp>, which: String): Int? {
        var sum = 0
        for (a in apps) {
            val b = ask(c, a, PLACED, which, null) ?: return null
            if (!b.containsKey(KEY)) return null
            sum += b.getInt(KEY)
        }
        return sum
    }

    // ---------------------------------------------------------------- talking to the other apps

    private fun ask(c: Context, app: ObsiApp, method: String, arg: String?, extras: Bundle?): Bundle? = runCatching {
        c.contentResolver.call(Uri.parse("content://${SharedHighlights.authority(app)}"), method, arg, extras)
    }.getOrNull()

    /** What each host said it has placed, per widget: "now:Read" to 0. Missing: not known, so it is told. */
    private val placedTold = HashMap<String, Int>()

    private fun skip(which: String, host: ObsiApp): Boolean = synchronized(placedTold) { placedTold["$which:${host.name}"] == 0 }

    private fun heard(which: String, host: ObsiApp, answer: Bundle?) {
        val k = "$which:${host.name}"
        synchronized(placedTold) {
            if (answer != null && answer.containsKey(KEY)) placedTold[k] = answer.getInt(KEY)
            else placedTold.remove(k)
            Unit
        }
    }

    private fun placedAnswer(c: Context, which: String?) = Bundle().apply { putInt(KEY, placed(c, which)) }

    /**
     * The share door's call() for the shared widgets. [caller] is the calling package. Null when [method] is not
     * one of these. The door has already checked the caller holds the Obsi permission.
     */
    fun call(context: Context, method: String, arg: String?, extras: Bundle?, caller: String?): Bundle? {
        val c = context.applicationContext
        val from = caller?.let { ObsiApp.ofPackage(it) }?.takeIf { it in NowPick.ORDER }
        return when (method) {
            PLACED -> placedAnswer(c, arg)
            NOW_PUSH -> {
                if (from != null) takeNow(c, from, extras?.let { entryOf(it, from) })
                placedAnswer(c, NOW).apply { if (from != null) putString(ART_HELD, NowArt.heldKey(c, from)) }
            }
            NOW_ASK -> {
                // A host asks: it has a widget, so it is told again from now on.
                from?.let { heard(NOW, it, null) }
                val e = runBlocking { withTimeoutOrNull(4_000L) { ownNow(c) } }
                Bundle().also { b -> e?.let { putNow(b, it, withArt = true) } }
            }
            CONTINUE_PUSH -> {
                if (from != null && extras != null) takeRows(c, from, itemsOf(extras))
                placedAnswer(c, CONTINUE)
            }
            CONTINUE_ASK -> {
                from?.let { heard(CONTINUE, it, null) }
                val items = runBlocking { withTimeoutOrNull(5_000L) { ownRecent(c) } }
                if (items == null) Bundle() else putItems(Bundle(), items)
            }
            else -> null
        }
    }

    // ---------------------------------------------------------------- Now playing: this app's side

    /** The buttons an app made for what it plays. A null button opens the app instead. */
    class Buttons(
        val play: PendingIntent?, val back: PendingIntent?, val forward: PendingIntent?,
        val next: PendingIntent?, val highlight: PendingIntent?, val open: PendingIntent?,
    )

    /**
     * What one app plays, and its buttons when this host has them. [art] is the cover as a small JPEG, when the
     * app has it loaded (see [NowArt]); the host keeps it apart, by [AppNow.artKey].
     */
    class NowEntry(val now: AppNow, val buttons: Buttons?, val art: ByteArray? = null)

    /** When this app's player last changed (play, pause, a new item). Moves to [nowMs] when [n] differs from last time. */
    private fun liveAt(c: Context, n: NowPlaying, nowMs: Long): Long {
        val p = prefs(c)
        val key = NowPick.changeKey(n)
        if (key != null && key != p.getString(LIVE_KEY, null)) {
            p.edit().putString(LIVE_KEY, key).putLong(LIVE_AT, nowMs).apply()
            return nowMs
        }
        return p.getLong(LIVE_AT, 0L)
    }

    /** What this app plays now, with its buttons. Null: nothing, or not a player app. */
    private suspend fun ownNow(c: Context): NowEntry? {
        val me = self ?: return null
        val p = PlayerWidget.playerOf(c) ?: return null
        // The player lives on the main thread. step and canHighlight are read after now(): a movie changes them.
        val got = withContext(Dispatchers.Main) {
            runCatching {
                val n = p.now()
                val art = runCatching { p.artUri() }.getOrNull()?.takeIf { NowArtSize.usable(it) }.orEmpty()
                Triple(n, p.step == WidgetStep.SENTENCE, p.canHighlight) to (p.openIntent(c) to art)
            }.getOrNull()
        } ?: return null
        val (t, rest) = got
        val (openIntent, artUri) = rest
        val nowMs = System.currentTimeMillis()
        val a = NowPick.fromPlayer(me, t.first, t.second, t.third, liveAt(c, t.first, nowMs), nowMs, SystemClock.elapsedRealtime())
            ?.copy(artKey = artUri) ?: return null
        // A cover not loaded yet is loaded off this thread, and what plays is sent again once it is.
        val art = NowArt.ownBytes(c, artUri) { publishNow(c) }
        return NowEntry(a, PlayerWidget.buttons(c, a, openIntent), art)
    }

    private var nowJob: Job? = null

    /**
     * Sends what this app plays to every host, this app too when it is one. Quick calls in a row send once.
     * Safe from any thread.
     */
    fun publishNow(context: Context) {
        if (self == null) return
        val c = context.applicationContext
        synchronized(this) {
            nowJob?.cancel()
            nowJob = scope.launch { delay(150); runCatching { sendNow(c) } }
        }
    }

    /** Sends now and returns when done: for a widget tap, which holds the app open until then. */
    suspend fun sendNowAndWait(context: Context) {
        val c = context.applicationContext
        synchronized(this) { nowJob?.cancel() }
        withContext(Dispatchers.IO) { runCatching { sendNow(c) } }
    }

    private suspend fun sendNow(c: Context) {
        val me = self ?: return
        val hosts = hosts(c, NOW)
        if (hosts.isEmpty()) return
        val e = ownNow(c)
        for (h in hosts) {
            if (h == me) { takeNow(c, me, e); continue }
            if (skip(NOW, h)) continue
            // The cover goes only to a host that does not have this one yet.
            val withArt = e?.art != null && synchronized(artTold) { artTold[h] } != e.now.artKey
            // An empty bundle tells the host this app has nothing to show any more.
            val b = Bundle().also { b -> e?.let { putNow(b, it, withArt) } }
            val answer = ask(c, h, NOW_PUSH, null, b)
            heard(NOW, h, answer)
            if (answer != null) synchronized(artTold) {
                // An older host does not say: count it as told once it was sent.
                val has = answer.getString(ART_HELD) ?: if (withArt) e?.now?.artKey else artTold[h]
                if (has == null) artTold.remove(h) else artTold[h] = has
            }
        }
    }

    /** Which cover each host said it has from this app, by its address. Missing: not known, so it is sent. */
    private val artTold = HashMap<ObsiApp, String>()

    // ---------------------------------------------------------------- Now playing: the host's side

    private val nows = HashMap<ObsiApp, NowEntry>()
    private var nowsRead = false

    private fun readNows(c: Context) {
        if (nowsRead) return
        nowsRead = true
        val p = prefs(c)
        for (a in NowPick.ORDER) {
            val s = p.getString("now.${a.name}", null) ?: continue
            runCatching { nowFromJson(JSONObject(s), a) }.getOrNull()?.let { nows[a] = NowEntry(it, null) }
        }
    }

    /** Everything this host knows, one per app still on the phone. */
    fun nowEntries(context: Context): List<NowEntry> {
        val c = context.applicationContext
        val all = synchronized(nows) { readNows(c); nows.values.toList() }
        return all.filter { it.now.app == self || it.now.app.installed(c) }
    }

    private fun store(c: Context, from: ObsiApp, e: NowEntry?) {
        synchronized(nows) {
            readNows(c)
            // The cover's bytes are kept by NowArt, not here with the words.
            if (e == null) nows.remove(from) else nows[from] = if (e.art == null) e else NowEntry(e.now, e.buttons)
            val ed = prefs(c).edit()
            if (e == null) ed.remove("now.${from.name}") else ed.putString("now.${from.name}", nowToJson(e.now).toString())
            ed.apply()
        }
        runCatching { NowArt.take(c, from, e?.now?.artKey.orEmpty(), e?.art) }
    }

    private fun takeNow(c: Context, from: ObsiApp, e: NowEntry?) {
        store(c, from, e)
        main.post { runCatching { PlayerWidget.redraw(c) } }
    }

    /** Asks every player app what it plays (this one too) and keeps the answers. Slow: off the main thread. */
    suspend fun pullNow(context: Context) {
        val c = context.applicationContext
        val me = self
        for (a in NowPick.ORDER) {
            when {
                a == me -> store(c, a, ownNow(c))
                !a.installed(c) -> store(c, a, null)
                else -> {
                    // An older app does not know the question: keep what it sent before.
                    val b = ask(c, a, NOW_ASK, null, null) ?: continue
                    store(c, a, entryOf(b, a))
                }
            }
        }
    }

    private val asked = HashMap<ObsiApp, Long>()

    /** The widget has [app]'s words but not its buttons: ask it again, at most twice a minute, and draw. */
    fun askSoon(context: Context, app: ObsiApp) {
        val c = context.applicationContext
        val now = SystemClock.elapsedRealtime()
        synchronized(asked) {
            if (now - (asked[app] ?: -60_000L) < 30_000L) return
            asked[app] = now
        }
        scope.launch {
            val e = if (app == self) ownNow(c) else ask(c, app, NOW_ASK, null, null)?.let { entryOf(it, app) } ?: return@launch
            if (e != null && e.buttons != null) takeNow(c, app, e)
        }
    }

    // ---------------------------------------------------------------- Continue

    private val rows = HashMap<ObsiApp, List<WidgetItem>>()
    private var rowsRead = false

    private suspend fun ownRecent(c: Context): List<WidgetItem> =
        (c as? WidgetSource)?.let { s -> runCatching { s.recent(c, ROWS) }.getOrNull() }.orEmpty().take(ROWS)

    private fun readRows(c: Context) {
        if (rowsRead) return
        rowsRead = true
        val p = prefs(c)
        for (a in NowPick.ORDER) {
            val s = p.getString("continue.${a.name}", null) ?: continue
            runCatching { rows[a] = itemsFromJson(JSONArray(s)) }
        }
    }

    private fun keepRows(c: Context, from: ObsiApp, items: List<WidgetItem>) = synchronized(rows) {
        readRows(c)
        rows[from] = items
        prefs(c).edit().putString("continue.${from.name}", itemsToJson(items).toString()).apply()
    }

    private fun takeRows(c: Context, from: ObsiApp, items: List<WidgetItem>) {
        keepRows(c, from, items)
        scope.launch { runCatching { ContinueWidget.refresh(c) } }
    }

    /** Up to [n] rows across every app, newest first. */
    fun continueRows(context: Context, n: Int): List<ContinueRow> = synchronized(rows) {
        readRows(context.applicationContext)
        ContinuePick.merge(rows.filterKeys { it.installed(context) }, n)
    }

    /** Sends this app's things to continue to every host. Call when you leave the app. */
    fun publishContinue(context: Context) {
        val me = self ?: return
        val c = context.applicationContext
        scope.launch {
            runCatching {
                val hosts = hosts(c, CONTINUE)
                if (hosts.isEmpty()) return@runCatching
                val items = ownRecent(c)
                val b = putItems(Bundle(), items)
                for (h in hosts) {
                    if (h == me) { takeRows(c, me, items); continue }
                    if (skip(CONTINUE, h)) continue
                    heard(CONTINUE, h, ask(c, h, CONTINUE_PUSH, null, b))
                }
            }
        }
    }

    /** Asks every player app for its things to continue (this one too). Slow: off the main thread. */
    suspend fun pullContinue(context: Context) {
        val c = context.applicationContext
        val me = self
        for (a in NowPick.ORDER) {
            when {
                a == me -> keepRows(c, a, ownRecent(c))
                !a.installed(c) -> keepRows(c, a, emptyList())
                else -> {
                    val b = ask(c, a, CONTINUE_ASK, null, null) ?: continue
                    if (b.containsKey("n")) keepRows(c, a, itemsOf(b))
                }
            }
        }
    }

    // ---------------------------------------------------------------- the words in a Bundle and on disk

    /** [withArt]: the cover's bytes go too, when this app has them. */
    private fun putNow(b: Bundle, e: NowEntry, withArt: Boolean) {
        val a = e.now
        b.putString("artKey", a.artKey)
        if (withArt) e.art?.let { b.putByteArray("art", it) }
        b.putString("kind", a.kind.name); b.putString("id", a.id); b.putString("title", a.title); b.putString("source", a.source)
        b.putBoolean("playing", a.playing); b.putBoolean("loading", a.loading)
        b.putDouble("pos", a.positionSec); b.putDouble("dur", a.durationSec); b.putString("error", a.error)
        b.putBoolean("hasNext", a.hasNext); b.putBoolean("canSkip", a.canSkip); b.putBoolean("canHighlight", a.canHighlight)
        b.putBoolean("sentence", a.sentence); b.putLong("at", a.at); b.putLong("sentAt", a.sentAt); b.putLong("clockAt", a.clockAt)
        e.buttons?.let { k ->
            b.putParcelable("bPlay", k.play); b.putParcelable("bBack", k.back); b.putParcelable("bForward", k.forward)
            b.putParcelable("bNext", k.next); b.putParcelable("bHighlight", k.highlight); b.putParcelable("bOpen", k.open)
        }
    }

    @Suppress("DEPRECATION")
    private fun pi(b: Bundle, key: String): PendingIntent? = runCatching { b.getParcelable<PendingIntent>(key) }.getOrNull()

    /** [from] is who sent it: the caller's own package, so no app can speak for another. */
    private fun entryOf(b: Bundle, from: ObsiApp): NowEntry? {
        val kind = runCatching { AppNow.Kind.valueOf(b.getString("kind") ?: return null) }.getOrNull() ?: return null
        val a = AppNow(
            app = from, kind = kind, id = b.getString("id").orEmpty(), title = b.getString("title").orEmpty(),
            source = b.getString("source").orEmpty(), playing = b.getBoolean("playing"), loading = b.getBoolean("loading"),
            positionSec = b.getDouble("pos"), durationSec = b.getDouble("dur"), error = b.getString("error"),
            hasNext = b.getBoolean("hasNext"), canSkip = b.getBoolean("canSkip", true), canHighlight = b.getBoolean("canHighlight"),
            sentence = b.getBoolean("sentence"), at = b.getLong("at"), sentAt = b.getLong("sentAt"), clockAt = b.getLong("clockAt"),
            // An older app sends no cover: "" draws the letter.
            artKey = b.getString("artKey").orEmpty(),
        )
        val art = runCatching { b.getByteArray("art") }.getOrNull()?.takeIf { it.size <= NowArtSize.MAX_BYTES }
        val play = pi(b, "bPlay")
        val open = pi(b, "bOpen")
        val k = if (play == null && open == null) null
        else Buttons(play, pi(b, "bBack"), pi(b, "bForward"), pi(b, "bNext"), pi(b, "bHighlight"), open)
        return NowEntry(a, k, art)
    }

    private fun nowToJson(a: AppNow) = JSONObject().apply {
        put("kind", a.kind.name); put("id", a.id); put("title", a.title); put("source", a.source)
        put("playing", a.playing); put("pos", a.positionSec); put("dur", a.durationSec)
        put("hasNext", a.hasNext); put("canSkip", a.canSkip); put("canHighlight", a.canHighlight); put("sentence", a.sentence)
        put("at", a.at); put("sentAt", a.sentAt); put("clockAt", a.clockAt); put("artKey", a.artKey)
    }

    private fun nowFromJson(o: JSONObject, from: ObsiApp) = AppNow(
        app = from, kind = AppNow.Kind.valueOf(o.getString("kind")), id = o.optString("id"), title = o.optString("title"),
        source = o.optString("source"), playing = o.optBoolean("playing"), positionSec = o.optDouble("pos", 0.0),
        durationSec = o.optDouble("dur", 0.0), hasNext = o.optBoolean("hasNext"), canSkip = o.optBoolean("canSkip", true),
        canHighlight = o.optBoolean("canHighlight"), sentence = o.optBoolean("sentence"), at = o.optLong("at"),
        sentAt = o.optLong("sentAt"), artKey = o.optString("artKey"),
        // elapsedRealtime starts again at 0 when the phone restarts, so an old one could move the time wrongly.
        clockAt = 0L,
    )

    private fun putItems(b: Bundle, items: List<WidgetItem>): Bundle {
        b.putInt("n", items.size)
        items.forEachIndexed { i, it ->
            b.putString("id$i", it.id); b.putString("title$i", it.title); b.putString("sub$i", it.subtitle)
            b.putFloat("prog$i", it.progress ?: -1f); b.putLong("at$i", it.at)
        }
        return b
    }

    private fun itemsOf(b: Bundle): List<WidgetItem> = (0 until b.getInt("n").coerceIn(0, ROWS)).mapNotNull { i ->
        val id = b.getString("id$i") ?: return@mapNotNull null
        WidgetItem(id, b.getString("title$i").orEmpty(), b.getFloat("prog$i", -1f).takeIf { it >= 0f }, b.getString("sub$i").orEmpty(), b.getLong("at$i"))
    }

    private fun itemsToJson(items: List<WidgetItem>) = JSONArray().apply {
        items.forEach { put(JSONObject().put("id", it.id).put("title", it.title).put("sub", it.subtitle).put("prog", (it.progress ?: -1f).toDouble()).put("at", it.at)) }
    }

    private fun itemsFromJson(a: JSONArray): List<WidgetItem> = (0 until a.length()).map { i ->
        val o = a.getJSONObject(i)
        WidgetItem(o.getString("id"), o.optString("title"), o.optDouble("prog", -1.0).toFloat().takeIf { it >= 0f }, o.optString("sub"), o.optLong("at"))
    }
}
