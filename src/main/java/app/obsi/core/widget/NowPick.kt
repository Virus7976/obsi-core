package app.obsi.core.widget

import app.obsi.core.ObsiApp

/**
 * What one Obsi app gives the shared "Now playing" widget: what plays in it ([Kind.Live]), or, with nothing in
 * its player, the last one it played, which Play goes on with ([Kind.Last]). Plain data with no Android in it,
 * so which one the widget shows, and its words, are unit tested. [NowShare] carries it between the apps.
 */
data class AppNow(
    val app: ObsiApp,
    val kind: Kind,
    /** The item's id in [app], to open it there. Blank when not known. */
    val id: String = "",
    val title: String = "",
    val source: String = "",
    val playing: Boolean = false,
    val loading: Boolean = false,
    val positionSec: Double = 0.0,
    val durationSec: Double = 0.0,
    val error: String? = null,
    val hasNext: Boolean = false,
    /** False when Back and Forward cannot move it (a movie on a TV the phone cannot reach). */
    val canSkip: Boolean = true,
    val canHighlight: Boolean = false,
    /** Back and Forward step a sentence (read aloud), not 10 seconds. */
    val sentence: Boolean = false,
    /** Wall clock (ms) of the app's last play, pause or new item. The newest one wins when nothing plays. */
    val at: Long = 0L,
    /** Wall clock (ms) when it was sent. A playing one not sent again for [NowPick.STALE_MS] shows as paused. */
    val sentAt: Long = 0L,
    /** SystemClock.elapsedRealtime() when [positionSec] was read, so the time can move on while it plays. */
    val clockAt: Long = 0L,
) {
    enum class Kind { Live, Last }
}

/** Which app's state the "Now playing" widget shows, worked out with no Android. */
object NowPick {
    /**
     * The player apps, in the order they host the shared widgets and break ties. ObsiTime and the retired
     * Obsi Bible play nothing, so they never host them and never send to them.
     */
    val ORDER = listOf(ObsiApp.Tube, ObsiApp.Read, ObsiApp.Learn)

    /** A playing app sends again at least every [PlayerWidget.TICK_MS]. Silent this long: it died, so it shows as paused. */
    const val STALE_MS = 3 * 60_000L

    fun rank(a: ObsiApp): Int = ORDER.indexOf(a).let { if (it < 0) ORDER.size else it }

    /** True when [a] plays now, as far as anyone can tell at [nowMs]. */
    fun playingNow(a: AppNow, nowMs: Long): Boolean =
        a.kind == AppNow.Kind.Live && a.playing && nowMs - a.sentAt <= STALE_MS

    /**
     * The one the widget shows: something playing wins (the newest, if two do); else the newest of all, paused
     * or played last. A tie goes to the app first in [ORDER]. Null: nothing anywhere.
     */
    fun pick(all: Collection<AppNow>, nowMs: Long): AppNow? {
        val playing = all.filter { playingNow(it, nowMs) }
        val pool = playing.ifEmpty { all.toList() }
        return pool.sortedWith(compareByDescending<AppNow> { it.at }.thenBy { rank(it.app) }).firstOrNull()
    }

    /** [a] as the widget draws it at [nowMs]: a "playing" one gone silent shows as paused. */
    fun shown(a: AppNow, nowMs: Long): AppNow = if (a.playing && !playingNow(a, nowMs)) a.copy(playing = false) else a

    /** Where it is at [clockNow] (elapsedRealtime): moved on since it was sent while it plays, never past the end. */
    fun positionAt(a: AppNow, clockNow: Long): Double {
        if (!a.playing || a.clockAt <= 0L || clockNow <= a.clockAt) return a.positionSec
        val p = a.positionSec + (clockNow - a.clockAt) / 1000.0
        return if (a.durationSec > 0) p.coerceAtMost(a.durationSec) else p
    }

    /** What an app sends, from its own player [n]. [liveAt] is when its player last changed. Null: nothing to show. */
    fun fromPlayer(app: ObsiApp, n: NowPlaying, sentence: Boolean, canHighlight: Boolean, liveAt: Long, nowMs: Long, clock: Long): AppNow? = when {
        n.loaded -> AppNow(
            app = app, kind = AppNow.Kind.Live, id = n.id, title = n.title, source = n.source, playing = n.playing,
            loading = n.loading, positionSec = n.positionSec, durationSec = n.durationSec, error = n.error,
            hasNext = n.hasNext, canSkip = n.canSkip, canHighlight = canHighlight, sentence = sentence,
            at = liveAt, sentAt = nowMs, clockAt = clock,
        )
        n.resumable -> AppNow(
            app = app, kind = AppNow.Kind.Last, id = n.id, title = n.title, source = n.source, loading = n.loading,
            positionSec = n.positionSec, sentence = sentence, at = liveAt, sentAt = nowMs, clockAt = clock,
        )
        else -> null
    }

    /** The key of a live state: when it changes, the app's [AppNow.at] moves to now. Position is left out on purpose. */
    fun changeKey(n: NowPlaying): String? =
        if (!n.loaded) null else listOf(n.id, n.title, n.source, n.playing, n.loading, n.error.orEmpty()).joinToString("\u001f")
}

/**
 * Which app shows a shared widget (Now playing, Continue) in the phone's widget list, so each is listed once
 * and not once per app. Every player app declares both; each turns its own on or off when it opens
 * ([NowShare.settle]), for each widget on its own.
 *
 * The rule, in order:
 *  1. An app with that widget on the home screen keeps it on. Turning off a provider deletes its placed
 *     widgets, so a placed widget is never broken. (Two apps with placed widgets both stay on and draw the same.)
 *  2. No other player app has it on: this one turns it on (the host was removed, or this is the only app).
 *  3. An app earlier in [NowPick.ORDER] has it on: this one turns it off.
 *  4. Only later apps have it on: an app that has it off leaves it off (the one listed stays listed). An app
 *     that has it on (two came up at once, or a fresh install) keeps it only when none of the later ones has
 *     one placed ([laterPlaced] 0); they turn theirs off at their next open, by step 3. Not known ([laterPlaced]
 *     null, an older app that cannot say): it stays on, so nothing disappears.
 */
object NowHostRule {
    fun keep(self: ObsiApp, selfOn: Boolean, selfPlaced: Int, othersOn: Collection<ObsiApp>, laterPlaced: Int?): Boolean {
        if (selfPlaced > 0) return true
        val others = othersOn.filter { it != self }
        if (others.isEmpty()) return true
        val me = NowPick.ORDER.indexOf(self)
        if (me < 0) return false
        if (others.any { NowPick.ORDER.indexOf(it) in 0 until me }) return false
        if (!selfOn) return false
        return laterPlaced == null || laterPlaced == 0
    }

    /** True when [keep] needs to know how many the later apps have placed: only in step 4, with it on. */
    fun needsLaterPlaced(self: ObsiApp, selfOn: Boolean, selfPlaced: Int, othersOn: Collection<ObsiApp>): Boolean {
        if (!selfOn || selfPlaced > 0) return false
        val others = othersOn.filter { it != self }
        val me = NowPick.ORDER.indexOf(self)
        return me >= 0 && others.isNotEmpty() && others.all { NowPick.ORDER.indexOf(it) > me }
    }
}

/** The words on the shared "Now playing" widget. No Android here, so it is unit tested. */
object NowText {
    const val NOTHING = "Nothing played yet"
    const val PICK = "Tap to open"

    fun title(a: AppNow?): String = a?.title?.trim()?.ifBlank { "Untitled" } ?: NOTHING

    /** "ObsiTube · Someone", or "Loading…", or the error. */
    fun source(a: AppNow?): String = when {
        a == null -> PICK
        a.error != null -> a.error
        a.loading -> "Loading…"
        else -> listOf(a.app.title, a.source.trim()).filter { it.isNotBlank() }.joinToString(" · ")
    }

    /**
     * The time when it is not ticking: "3:10 / 42:00" paused, "Stopped at 3:10" for the last one played. Blank
     * when there is nothing to show. While it plays, the widget ticks it instead ([clockFormat]).
     */
    fun timeLine(a: AppNow?, positionSec: Double): String = when {
        a == null || a.error != null || a.loading -> ""
        a.kind == AppNow.Kind.Last -> if (a.positionSec >= 1) "Stopped at " + PlayerWidgetText.time(a.positionSec) else ""
        a.durationSec > 0 -> PlayerWidgetText.time(positionSec.coerceAtMost(a.durationSec)) + " / " + PlayerWidgetText.time(a.durationSec)
        positionSec >= 1 -> PlayerWidgetText.time(positionSec)
        else -> ""
    }

    /** The ticking clock's format while it plays: "%s / 42:00", or "%s" with no length. Null: no clock. */
    fun clockFormat(a: AppNow?): String? = when {
        a == null || a.kind != AppNow.Kind.Live || !a.playing || a.loading || a.error != null -> null
        a.durationSec > 0 -> "%s / " + PlayerWidgetText.time(a.durationSec)
        else -> "%s"
    }

    /** Progress out of [PlayerWidgetText.MAX], or -1 for no bar. */
    fun progress(a: AppNow?, positionSec: Double): Int = when {
        // The last one played shows where you stopped too, when its length is known.
        a == null || a.durationSec <= 0 -> -1
        else -> ((positionSec.coerceAtLeast(0.0) / a.durationSec) * PlayerWidgetText.MAX).toInt().coerceIn(0, PlayerWidgetText.MAX)
    }

    fun playLabel(a: AppNow?): String = when {
        a == null -> PICK
        a.playing -> "Pause"
        else -> "Play"
    }

    /**
     * Which layout fits a widget [widthDp] by [heightDp], for Android 11 and older (12 and up pick it themselves):
     * 0 one row with Play, 1 one row with Back, Play and Forward, 2 the full card. Not known (0): the full card.
     */
    fun size(widthDp: Int, heightDp: Int): Int = when {
        heightDp in 1 until FULL_HEIGHT_DP -> if (widthDp >= ROW_WIDTH_DP) 1 else 0
        widthDp in 1 until FULL_WIDTH_DP -> 0
        else -> 2
    }

    const val FULL_HEIGHT_DP = 100
    const val FULL_WIDTH_DP = 200
    const val ROW_WIDTH_DP = 240
}

/** One row of the shared Continue widget: one app's item, with the app it opens in. */
data class ContinueRow(val app: ObsiApp, val item: WidgetItem)

/** Which rows the shared Continue widget shows, and their words. No Android here, so it is unit tested. */
object ContinuePick {
    /**
     * Up to [n] rows from every app's list, newest first ([WidgetItem.at]). A tie keeps each app's own order,
     * then [NowPick.ORDER]. The same item twice (same app and id) shows once.
     */
    fun merge(lists: Map<ObsiApp, List<WidgetItem>>, n: Int): List<ContinueRow> {
        val all = lists.entries.flatMap { (app, items) -> items.mapIndexed { i, it -> Triple(app, i, it) } }
        return all.sortedWith(
            compareByDescending<Triple<ObsiApp, Int, WidgetItem>> { it.third.at }
                .thenBy { it.second }
                .thenBy { NowPick.rank(it.first) },
        ).map { ContinueRow(it.first, it.third) }
            .distinctBy { it.app to it.item.id }
            .take(n.coerceAtLeast(0))
    }

    /** The muted line under a row's title: "ObsiRead · 40% · 12 min left". */
    fun line(r: ContinueRow): String =
        listOf(r.app.title, r.item.subtitle.trim()).filter { it.isNotBlank() }.joinToString(" · ")
}
