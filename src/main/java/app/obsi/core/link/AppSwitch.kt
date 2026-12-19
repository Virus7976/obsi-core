package app.obsi.core.link

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.net.Uri
import app.obsi.core.Brand
import app.obsi.core.ObsiApp
import app.obsi.core.ReviewReminders
import kotlin.math.abs

/** What another Obsi app is doing now, one line of it: "Playing: <title>", "3 to review". */
data class AppLive(
    val kind: Kind,
    val text: String,
    /** What a tap opens: a note link (obsitube://…), [AppSwitch.REVIEW], an intent: link, or "" for the app. */
    val link: String = "",
) {
    enum class Kind { Playing, Listening, Tracking, Review }
}

/**
 * Moving between the Obsi apps from the bottom bar: hold it for the switcher, swipe it sideways for the next
 * app. Each app works alone: with no other Obsi app on the phone, [enabled] is false and the bar does what it
 * always did. The rules are plain functions, so the tests need no phone.
 */
object AppSwitch {
    /** A live line's link that opens the app's Review. */
    const val REVIEW = "review"
    /** The share door's path that answers what this app is doing now ([app.obsi.core.share.SharedNow]). */
    const val PATH = "now"
    /** ObsiTime's package. Read by name so this works before and after ObsiTime is in [ObsiApp]. */
    const val TIME_PKG = "app.obsitime"
    /** ObsiTime's share door path for what it tracks now (path, colour, start). */
    const val TIME_PATH = "time"

    // ---------- Which apps ----------

    /** The other apps the switcher lists: on the phone, still made, never this one, always in the same order. */
    fun shown(self: ObsiApp, installed: Set<ObsiApp>, all: List<ObsiApp> = ObsiApp.entries): List<ObsiApp> =
        all.filter { !it.retired && it != self && it in installed }

    /** Hold and swipe work only with another Obsi app on the phone. */
    fun enabled(self: ObsiApp, installed: Set<ObsiApp>, all: List<ObsiApp> = ObsiApp.entries): Boolean =
        shown(self, installed, all).isNotEmpty()

    /** The apps in swipe order, this one included, in the same order as [shown]. */
    fun ring(self: ObsiApp, installed: Set<ObsiApp>, all: List<ObsiApp> = ObsiApp.entries): List<ObsiApp> =
        all.filter { !it.retired && (it == self || it in installed) }

    /**
     * The app a swipe goes to: [dir] +1 the next one, -1 the one before. It wraps round at the ends. Null when
     * there is no other app (then a swipe does nothing) or [dir] is 0.
     */
    fun step(self: ObsiApp, installed: Set<ObsiApp>, dir: Int, all: List<ObsiApp> = ObsiApp.entries): ObsiApp? {
        if (dir == 0) return null
        val ring = ring(self, installed, all)
        if (ring.size < 2) return null
        val i = ring.indexOf(self).coerceAtLeast(0)
        val n = ring.size
        return ring[((i + (if (dir > 0) 1 else -1)) % n + n) % n]
    }

    // ---------- The swipe ----------

    /** How far a finger goes sideways on the bar before a swipe counts, in dp. */
    const val SWIPE_DP = 56f

    /** Sideways enough: more than twice as far across as up or down. A slanted drag stays a tap or nothing. */
    fun sideways(dx: Float, dy: Float): Boolean = abs(dx) > 2f * abs(dy)

    /** The bar takes the drag over from the tabs: past the touch slop, and sideways. */
    fun takesOver(dx: Float, dy: Float, slop: Float): Boolean = abs(dx) > slop && sideways(dx, dy)

    /**
     * Which way a finished drag goes: +1 next, -1 back, 0 nothing. A finger moving left (dx < 0) brings the
     * next app in from the right, like turning a page; right-to-left layouts turn the other way.
     */
    fun swipe(dx: Float, dy: Float, threshold: Float, rtl: Boolean = false): Int {
        if (threshold <= 0f || abs(dx) < threshold || !sideways(dx, dy)) return 0
        val next = if (rtl) dx > 0 else dx < 0
        return if (next) 1 else -1
    }

    /** How far the bar follows the finger: a quarter of it, never more than [max]. */
    fun nudge(dx: Float, max: Float): Float = (dx * 0.25f).coerceIn(-max, max)

    // ---------- Live lines ----------

    /** "Playing: <title>", or "Paused: <title>" while it waits. Null when nothing is loaded. */
    fun playingText(title: String, playing: Boolean, loaded: Boolean, ended: Boolean = false): String? {
        val t = title.trim()
        if (!loaded || ended || t.isEmpty()) return null
        return (if (playing) "Playing: " else "Paused: ") + t
    }

    /** "Listening: <title>" for read aloud, or "Paused: <title>". */
    fun listeningText(title: String, playing: Boolean, active: Boolean, ended: Boolean = false): String? {
        val t = title.trim()
        if (!active || ended || t.isEmpty()) return null
        return (if (playing) "Listening: " else "Paused: ") + t
    }

    /** "1 to review", "3 to review". Null for none. */
    fun reviewText(n: Int): String? = if (n <= 0) null else "$n to review"

    /** "25 min", "1 h 5 min". */
    fun minutesText(min: Int): String {
        val m = maxOf(0, min)
        return if (m >= 60) "${m / 60} h ${m % 60} min" else "$m min"
    }

    /** "Tracking: School/Math · 25 min". Null when nothing runs. */
    fun trackingText(path: String, startMs: Long, nowMs: Long): String? {
        val p = path.trim()
        if (p.isEmpty()) return null
        val min = if (startMs <= 0L) 0 else ((nowMs - startMs) / 60_000L).toInt()
        return "Tracking: $p · ${minutesText(min)}"
    }

    /** The note link scheme each app opens. */
    fun schemeOf(app: ObsiApp): String? = when (app) {
        ObsiApp.Tube -> Links.TUBE
        ObsiApp.Read -> Links.READ
        ObsiApp.Learn -> Links.LEARN
        else -> null
    }

    /** What a live line's link is, checked: a note link must be one [to] opens, so no app can send another's. */
    enum class LinkKind { App, Review, Note, Intent }

    fun linkKind(link: String, to: ObsiApp): LinkKind {
        val l = link.trim()
        if (l.isEmpty()) return LinkKind.App
        if (l == REVIEW) return LinkKind.Review
        if (l.startsWith("intent:")) return LinkKind.Intent
        val open = Links.parseOpen(l) ?: return LinkKind.App
        return if (open.scheme == schemeOf(to)) LinkKind.Note else LinkKind.App
    }

    /** Keeps the lines worth showing: at most [max], one of each kind, the order they came in. */
    fun tidy(lines: List<AppLive>, max: Int = 2): List<AppLive> =
        lines.filter { it.text.isNotBlank() }.distinctBy { it.kind }.take(max)

    // ---------- On the phone ----------

    /** The Obsi apps on this phone, this one included. A few package lookups: cheap, but not in a loop. */
    fun installed(context: Context): Set<ObsiApp> =
        ObsiApp.entries.filter { it == Brand.app || (!it.retired && it.installed(context)) }.toSet()

    /**
     * What [app] is doing now, read once from its share door. An app that is old, not answering, or not letting
     * this one in gives nothing. Asking starts that app for a moment if it is not running: call it only when the
     * switcher opens. Off the main thread.
     */
    fun readLive(context: Context, app: ObsiApp, nowMs: Long = System.currentTimeMillis()): List<AppLive> {
        val out = ArrayList<AppLive>()
        out += query(context, app.pkg, PATH) { c ->
            val kind = runCatching { AppLive.Kind.valueOf(c.getString(c.getColumnIndexOrThrow("kind"))) }.getOrNull()
            val text = c.getString(c.getColumnIndexOrThrow("text")).orEmpty()
            val link = c.getString(c.getColumnIndexOrThrow("link")).orEmpty()
            kind?.let { AppLive(it, text, link) }
        }
        // ObsiTime keeps what it tracks under its own path. Read by package, so nothing here needs ObsiTime's code.
        if (app.pkg == TIME_PKG && out.none { it.kind == AppLive.Kind.Tracking }) {
            out += query(context, app.pkg, TIME_PATH) { c ->
                val path = c.getString(c.getColumnIndexOrThrow("path")).orEmpty()
                val start = c.getLong(c.getColumnIndexOrThrow("start"))
                trackingText(path, start, nowMs)?.let { AppLive(AppLive.Kind.Tracking, it) }
            }
        }
        return tidy(out)
    }

    private fun <T : Any> query(context: Context, pkg: String, path: String, row: (android.database.Cursor) -> T?): List<T> = runCatching {
        val uri = Uri.parse("content://$pkg.obsi/$path")
        context.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val list = ArrayList<T>(c.count)
            while (c.moveToNext()) runCatching { row(c) }.getOrNull()?.let { list += it }
            list
        }.orEmpty()
    }.getOrDefault(emptyList())

    /**
     * Opens [to], or the exact thing [live] points at in it. [dir] is which way it came in from: +1 from the
     * right (a swipe to the next app), -1 from the left, 0 the phone's own opening. Anything that cannot open
     * falls back to opening the app.
     */
    fun open(context: Context, to: ObsiApp, live: AppLive? = null, dir: Int = 0) {
        val options = slide(context, dir)
        val link = live?.link.orEmpty()
        val intent: Intent? = when (linkKind(link, to)) {
            LinkKind.App -> null
            LinkKind.Review -> context.packageManager.getLaunchIntentForPackage(to.pkg)
                ?.putExtra(ReviewReminders.EXTRA_REVIEW, true)
                ?.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
            LinkKind.Note -> Intent(Intent.ACTION_VIEW, Uri.parse(link)).setPackage(to.pkg)
            LinkKind.Intent -> safeIntent(link, to)
        }
        val ok = intent != null && runCatching {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), options)
        }.isSuccess
        if (ok) return
        val launch = context.packageManager.getLaunchIntentForPackage(to.pkg)
        if (launch == null) { Links.launch(context, to); return }
        runCatching { context.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), options) }
            .onFailure { Links.launch(context, to) }
    }

    /** An intent: link from [to]'s share door, kept inside [to]: no other package, no selector, no granted files. */
    private fun safeIntent(link: String, to: ObsiApp): Intent? = runCatching {
        val i = Intent.parseUri(link, Intent.URI_INTENT_SCHEME)
        if (i.component != null && i.component?.packageName != to.pkg) return null
        i.selector = null
        i.setPackage(to.pkg)
        i.flags = i.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION).inv()
        i
    }.getOrNull()

    /** The next app slides in from the side the finger came from. Null keeps the phone's own animation. */
    private fun slide(context: Context, dir: Int): android.os.Bundle? {
        if (dir == 0) return null
        val rtl = context.resources.configuration.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL
        val fromRight = (dir > 0) != rtl
        val enter = if (fromRight) app.obsi.core.R.anim.obsi_switch_in_right else app.obsi.core.R.anim.obsi_switch_in_left
        val exit = if (fromRight) app.obsi.core.R.anim.obsi_switch_out_left else app.obsi.core.R.anim.obsi_switch_out_right
        return runCatching { ActivityOptions.makeCustomAnimation(context, enter, exit).toBundle() }.getOrNull()
    }
}
