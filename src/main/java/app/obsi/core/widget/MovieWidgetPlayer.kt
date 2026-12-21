package app.obsi.core.widget

import android.content.Context
import android.content.Intent
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import app.obsi.core.movie.MediaNow
import app.obsi.core.movie.Movie
import app.obsi.core.movie.MovieClock
import app.obsi.core.movie.MovieMarker
import app.obsi.core.movie.Movies
import app.obsi.core.movie.Tmdb
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge

/** Which one the "Now playing" widget shows, and the words for a movie. No Android here, so it is unit tested. */
object WidgetPick {
    /**
     * True when the widget shows the movie you are following instead of the app's own player. A video
     * playing in the app wins: its sound is on this phone. Otherwise the movie shows while it plays, and
     * while both are paused unless a video is still loaded in the player (that one was likely touched last).
     */
    fun movieFirst(movieOn: Boolean, moviePlaying: Boolean, videoPlaying: Boolean, videoLoaded: Boolean): Boolean =
        movieOn && !videoPlaying && (moviePlaying || !videoLoaded)

    /** The line under the movie's title: where it plays. */
    fun movieSource(playerName: String, mode: String): String = when {
        playerName.isNotBlank() -> "Movie · " + playerName.trim()
        mode == Movies.LISTEN -> "Movie · listening"
        mode == Movies.CLOCK -> "Movie · on the clock"
        else -> "Movie"
    }

    /** How far a 10 second jump lands from [posSec]: never before the start. */
    fun jump(posSec: Double, bySec: Double): Double = (posSec + bySec).coerceAtLeast(0.0)
}

/**
 * The "Now playing" widget with movies: while you follow a movie (cast from Web Video Caster, on the TV,
 * or on the clock), the widget shows that movie, its place and play or pause, instead of the last video.
 * Its buttons drive the movie's own player, which for a cast movie drives the cast: Play or Pause, Back and
 * Forward 10 seconds, and the highlighter saves the line just said, like Mark quote. With no movie on, every
 * call goes to [inner], the app's own player.
 *
 * It is drawn again when the movie starts, ends, plays, pauses or jumps (the movie store changes then), not
 * on a timer: [PlayerWidget] only ticks the time while something plays and the screen is on.
 */
class MovieWidgetPlayer(context: Context, private val inner: WidgetPlayer) : WidgetPlayer {
    private val app = context.applicationContext

    /** The movie on now and its player's controls, when the widget should show it. */
    private class Shown(val m: Movie, val control: MediaController?, val place: MediaNow.Playing?) {
        val playing: Boolean get() = place?.playing ?: (m.clockSince > 0)
        val canSeek: Boolean get() = control != null && place?.givesPlace == true &&
            ((control.playbackState?.actions ?: 0L) and PlaybackState.ACTION_SEEK_TO) != 0L
    }

    /** What the last [now] showed: a movie or not. The widget reads [step] and [canHighlight] right after it. */
    @Volatile private var showingMovie = false

    /** [video] is what the app's own player shows now. */
    private fun shown(video: NowPlaying? = null): Shown? {
        val m = runCatching { Movies.store(app).active }.getOrNull() ?: return null
        val control = runCatching { MediaNow.controller(app, m.player) }.getOrNull()
        val place = control?.let { c -> runCatching { MediaNow.read(app, c) }.getOrNull() }
        val s = Shown(m, control, place)
        val v = video ?: runCatching { inner.now() }.getOrNull() ?: NowPlaying()
        return s.takeIf { WidgetPick.movieFirst(true, it.playing, v.playing, v.loaded) }
    }

    override val step: WidgetStep get() = if (showingMovie) WidgetStep.TEN_SECONDS else inner.step
    override val canHighlight: Boolean get() = showingMovie || inner.canHighlight

    override fun now(): NowPlaying {
        val video = inner.now()
        val s = shown(video)
        showingMovie = s != null
        if (s == null) return video
        val m = s.m
        val p = s.place
        val known = p?.givesPlace == true || m.clockKnown
        val pos = when {
            p != null && p.givesPlace -> p.posSec
            m.clockKnown -> MovieClock.now(m)
            else -> 0.0
        }
        val dur = if (!known) 0.0 else p?.durationSec?.takeIf { it > 0 } ?: ((m.film?.runtime ?: 0) * 60.0)
        return NowPlaying(
            title = m.label, source = WidgetPick.movieSource(m.playerName, m.mode), playing = s.playing, loaded = true,
            positionSec = pos, durationSec = dur, canSkip = s.canSeek,
        )
    }

    private data class Key(val id: String, val label: String, val running: Boolean, val base: Double, val known: Boolean, val player: String)

    override fun changes(): Flow<Any> {
        val movie = Movies.store(app).movies
            .map { l -> l.firstOrNull { it.active }?.let { Key(it.id, it.label, it.clockSince > 0, it.clockBase, it.clockKnown, it.player) } ?: NONE }
            .distinctUntilChanged()
        return merge(inner.changes(), movie)
    }

    /** Auto track hears the app's own player only: a movie on the TV is not this app's item. */
    override fun seen(): app.obsi.core.time.Seen? = inner.seen()

    override fun toggle(context: Context) {
        val s = shown() ?: return inner.toggle(context)
        val playing = s.playing
        // The player's own Play and Pause: for a movie cast to a TV, these drive the cast.
        s.control?.let { c -> runCatching { if (playing) c.transportControls.pause() else c.transportControls.play() } }
        // The movie's clock follows at once, so the widget and the words change with the tap. The player's
        // own news (MediaWatch) puts it right when it comes.
        if (playing) MovieMarker.pause(app, s.m.id) else MovieMarker.resume(app, s.m.id)
        MediaNow.wake(app)
        drawSoon()
    }

    /**
     * The other app takes a moment to play, pause or jump, and a player that tells no place sends no change
     * the movie store would see. So the widget looks again shortly after a tap, twice, and then stops.
     */
    private fun drawSoon() {
        val h = Handler(Looper.getMainLooper())
        for (ms in longArrayOf(700L, 2_000L)) h.postDelayed({ runCatching { PlayerWidget.refresh(app) } }, ms)
    }

    override fun back() = jump(-10.0) { inner.back() }
    override fun forward() = jump(10.0) { inner.forward() }

    private inline fun jump(by: Double, otherwise: () -> Unit) {
        val s = shown() ?: return otherwise()
        // Only a player that can seek is moved. A TV the phone cannot reach is not: moving only the words
        // would put them out of step with the picture.
        if (!s.canSeek) return
        val to = WidgetPick.jump(s.place?.posSec ?: return, by)
        runCatching { s.control?.transportControls?.seekTo((to * 1000).toLong()) }
        MovieMarker.setClock(app, s.m.id, to)
        drawSoon()
    }

    override fun next() { if (!showingMovie) inner.next() }

    override fun highlight(context: Context) {
        if (shown() == null) return inner.highlight(context)
        // The same as Mark quote on the movie's notification: saves the line just said, or marks the moment.
        val said = runCatching { MovieMarker.mark(app) }.getOrNull() ?: "Nothing is playing."
        Toast.makeText(app, said, Toast.LENGTH_SHORT).show()
    }

    /** The movie's poster while it shows the movie (a small one: the widget's cover is tiny). */
    override fun artUri(): String? {
        if (!showingMovie) return inner.artUri()
        val path = runCatching { Movies.store(app).active?.film?.poster }.getOrNull().orEmpty()
        if (path.startsWith("http")) return path
        return Tmdb.poster(path, "w185").ifBlank { null }
    }

    override fun openIntent(context: Context): Intent? {
        if (!showingMovie) return inner.openIntent(context)
        val id = Movies.store(app).active?.id ?: return inner.openIntent(context)
        return context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            ?.putExtra(Movies.EXTRA_MOVIE, id)
    }

    private companion object { val NONE = Any() }
}
