package app.obsi.core.widget

import android.content.Context
import android.content.Intent
import app.obsi.core.Brand
import app.obsi.core.time.Seen
import kotlinx.coroutines.flow.Flow

/** What the "Now playing" widget shows. Plain data, so the words can be tested. */
data class NowPlaying(
    val title: String = "",
    val source: String = "",
    val playing: Boolean = false,
    val loading: Boolean = false,
    /** Something is in the player now. False: [title] is the last one played, or nothing. */
    val loaded: Boolean = false,
    /** Nothing is loaded, but Play goes on with the last one ([title]) from [positionSec]. */
    val resumable: Boolean = false,
    val positionSec: Double = 0.0,
    val durationSec: Double = 0.0,
    val error: String? = null,
    /** Something waits after this one, so Next can skip to it. */
    val hasNext: Boolean = false,
    /** False when Back and Forward cannot move it: a movie on a TV the phone cannot reach. They are dimmed then. */
    val canSkip: Boolean = true,
    /** The item's id in this app, to open it there from another app's widget. Blank when not known. */
    val id: String = "",
) {
    /** Nothing loaded and nothing to go on with: every tap opens the app. */
    val empty get() = !loaded && !resumable
}

/** How far Back and Forward jump. */
enum class WidgetStep { TEN_SECONDS, SENTENCE }

/**
 * The player behind the "Now playing" widget. An app with a video or sound player uses
 * [MediaWidgetPlayer]; read aloud uses [ListenWidgetPlayer]. Every call comes on the main thread.
 */
interface WidgetPlayer {
    val step: WidgetStep
    /** False hides the Highlight button. */
    val canHighlight: Boolean

    /** What plays now, or the last one when nothing does. */
    fun now(): NowPlaying

    /** Gives a new value when the widget must be drawn again: play or pause, a new title, a new item. Not every second. */
    fun changes(): Flow<Any>

    /** Play or pause. With nothing loaded, plays the last one from its saved place. */
    fun toggle(context: Context)
    fun back()
    fun forward()
    /** Skips to the next one in the queue or course. */
    fun next() {}
    /** Highlights what is heard now. Shows its own short message. */
    fun highlight(context: Context) {}

    /** Opens the app at what plays (or the last one). Null: the app's start screen. */
    fun openIntent(context: Context): Intent?

    /**
     * Where the picture for what [now] shows is: a web, file or content address, or null for none. Read right
     * after [now], on the main thread, so keep it cheap: the picture itself is loaded elsewhere, off it.
     */
    fun artUri(): String? = null

    /**
     * What plays now, for Auto track in ObsiTime: sent on play, pause and a new item, never on a tick. Null sends
     * nothing. By default an article made from [now].
     */
    fun seen(): Seen? = WidgetPlayer.seenOf(now(), Seen.Kind.Article)

    companion object {
        /** [n] as a [Seen] of [kind] in this app, or null when nothing is in it. Active while it plays. */
        fun seenOf(n: NowPlaying, kind: Seen.Kind, nowMs: Long = System.currentTimeMillis()): Seen? {
            if (n.empty || n.id.isBlank()) return null
            return Seen(
                app = Brand.app, kind = kind, id = n.id, title = n.title, source = n.source,
                active = n.loaded && n.playing, at = nowMs,
            )
        }
    }
}

/** An app with the "Now playing" widget. Its Application is one. */
interface WidgetPlayerApp {
    val widgetPlayer: WidgetPlayer
}

/** The words on the widget, worked out from [NowPlaying]. No Android here, so it is unit tested. */
object PlayerWidgetText {
    const val NOTHING = "Nothing played yet"
    const val PICK = "Tap to pick something to play"

    /** 0:42, 12:05, 1:02:09. */
    fun time(sec: Double): String {
        val s = if (sec.isNaN() || sec < 0) 0L else sec.toLong()
        val h = s / 3600
        val m = (s % 3600) / 60
        val r = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, r) else "%d:%02d".format(m, r)
    }

    fun title(n: NowPlaying): String = when {
        n.empty -> NOTHING
        else -> n.title.trim().ifBlank { "Untitled" }
    }

    fun source(n: NowPlaying): String = when {
        n.empty -> PICK
        n.error != null -> n.error
        n.loading -> "Loading…"
        else -> n.source.trim()
    }

    /** "3:10 / 42:00" while loaded; "Stopped at 3:10" for the last one; blank when there is no time to show. */
    fun timeLine(n: NowPlaying): String = when {
        n.empty -> ""
        !n.loaded -> if (n.positionSec >= 1) "Stopped at " + time(n.positionSec) else ""
        n.durationSec > 0 -> time(n.positionSec.coerceAtMost(n.durationSec)) + " / " + time(n.durationSec)
        n.positionSec >= 1 -> time(n.positionSec)
        else -> ""
    }

    /** Progress out of [MAX]. */
    fun progress(n: NowPlaying): Int {
        if (n.durationSec <= 0 || n.positionSec <= 0) return 0
        return ((n.positionSec / n.durationSec) * MAX).toInt().coerceIn(0, MAX)
    }

    const val MAX = 1000

    fun playLabel(n: NowPlaying): String = if (n.playing) "Pause" else "Play"

    fun backLabel(step: WidgetStep) = if (step == WidgetStep.SENTENCE) "Back a sentence" else "Back 10 seconds"
    fun forwardLabel(step: WidgetStep) = if (step == WidgetStep.SENTENCE) "Next sentence" else "Forward 10 seconds"

    /** The small layout (play and title only) below this size, in dp. Android 11 and older ask this. */
    fun small(widthDp: Int, heightDp: Int): Boolean = widthDp in 1 until 200 || heightDp in 1 until 96
}
