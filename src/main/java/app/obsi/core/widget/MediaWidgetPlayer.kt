package app.obsi.core.widget

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import app.obsi.core.Brand
import app.obsi.core.ObsiApp
import app.obsi.core.player.PlayerApp
import app.obsi.core.time.Seen
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import app.obsi.core.lock.PrivateRules

/**
 * The "Now playing" widget on the shared video and sound player ([PlayerApp]): ObsiTube and ObsiLearn.
 * Back and Forward jump 10 seconds; Highlight marks the sentence heard now, like the notification's button.
 * [kind] is what Auto track hears it as: a lesson in ObsiLearn, a video anywhere else.
 */
class MediaWidgetPlayer(
    private val app: PlayerApp,
    private val kind: Seen.Kind = if (Brand.app == ObsiApp.Learn) Seen.Kind.Lesson else Seen.Kind.Video,
) : WidgetPlayer {
    override val step = WidgetStep.TEN_SECONDS
    override val canHighlight = true

    override fun now(): NowPlaying {
        val s = app.player.state.value
        // A private one says "Private": a widget shows outside the app, where the lock never reaches.
        val hide = app.player.privateItem(s.videoId)
        if (s.videoId != null) return NowPlaying(
            title = PrivateRules.outsideTitle(s.title, hide), source = if (hide) "" else s.author, playing = s.playing, loading = s.loading, loaded = true,
            positionSec = s.positionSec, durationSec = s.durationSec, error = s.error,
            hasNext = runCatching { app.player.hasNext() }.getOrDefault(false), id = s.videoId.orEmpty(),
        )
        val last = runCatching { app.resumeItem() }.getOrNull() ?: return NowPlaying()
        return NowPlaying(title = last.title, source = last.author, resumable = true, positionSec = last.startSec, id = last.id)
    }

    private data class Key(val id: String?, val title: String, val author: String, val playing: Boolean, val loading: Boolean, val error: String?)

    override fun changes(): Flow<Any> =
        app.player.state.map { Key(it.videoId, it.title, it.author, it.playing, it.loading, it.error) }.distinctUntilChanged()

    override fun toggle(context: Context) {
        val p = app.player
        // Bound first, so the media notification (and with it the foreground service) comes up as soon as it plays.
        p.connectService(context)
        if (p.state.value.videoId != null) { p.toggle(); return }
        val last = app.resumeItem() ?: return
        // The same as the media card after Android closed the app: the last one, from its place, playing.
        p.load(last.id, last.title, last.author, last.startSec, force = true)
    }

    override fun back() { if (app.player.state.value.videoId != null) app.player.skip(-10.0) }
    override fun forward() { if (app.player.state.value.videoId != null) app.player.skip(10.0) }
    override fun next() { app.player.connectService(app as android.content.Context); app.player.skipToNext() }

    override fun highlight(context: Context) {
        if (app.player.state.value.videoId == null) return
        val ctx = context.applicationContext
        // Off the main thread: it may read and lay out the transcript.
        app.appScope.launch {
            val message = runCatching { app.lockHost.quickHighlight() }.getOrElse { "Could not highlight." }
            Handler(Looper.getMainLooper()).post { Toast.makeText(ctx, message, Toast.LENGTH_SHORT).show() }
        }
    }

    /** The same picture the lock screen and the notification show: the video's thumbnail, the lesson's image. */
    override fun artUri(): String? {
        val id = app.player.state.value.videoId ?: runCatching { app.resumeItem()?.id }.getOrNull() ?: return null
        if (app.player.privateItem(id)) return null
        return runCatching { app.player.artworkFor?.invoke(id) }.getOrNull()?.takeIf { NowArtSize.usable(it) }
    }

    override fun seen(): Seen? = WidgetPlayer.seenOf(now(), kind)

    override fun openIntent(context: Context): Intent? =
        if (app.player.state.value.videoId != null) app.nowPlayingIntent(context) else null
}
