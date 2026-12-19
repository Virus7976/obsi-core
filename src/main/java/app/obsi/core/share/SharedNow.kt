package app.obsi.core.share

import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import app.obsi.core.Brand
import app.obsi.core.ObsiApp
import app.obsi.core.ReviewCount
import app.obsi.core.data.ReviewCards
import app.obsi.core.player.PlayerApp
import app.obsi.core.speech.ReadAloud
import app.obsi.core.link.AppLive
import app.obsi.core.link.AppSwitch
import app.obsi.core.link.Links

/**
 * What this app is doing now, for the other Obsi apps' switcher (hold the bottom bar): what plays, what is read
 * aloud, how many cards wait in Review. Read once when a switcher opens, never on a timer. Reads only what is
 * already in memory: a cold app answers with what it knows, and makes no player to answer.
 */
object SharedNow {
    private val columns = arrayOf("kind", "text", "link")

    internal fun cursor(context: Context): Cursor {
        val rows = runCatching { lines(context) }.getOrDefault(emptyList())
        return MatrixCursor(columns, rows.size).apply { rows.forEach { addRow(arrayOf<Any>(it.kind.name, it.text, it.link)) } }
    }

    private fun lines(context: Context): List<AppLive> {
        val ctx = context.applicationContext
        val out = ArrayList<AppLive>()
        // The player. Read through a guard: a share door can be asked before the Application has made it.
        (ctx as? PlayerApp)?.let { host ->
            runCatching {
                val s = host.player.state.value
                AppSwitch.playingText(s.title, s.playing, loaded = s.videoId != null, ended = s.ended)?.let { text ->
                    val link = runCatching { host.nowPlayingIntent(ctx).toUri(Intent.URI_INTENT_SCHEME) }.getOrDefault("")
                    out += AppLive(AppLive.Kind.Playing, text, link)
                }
            }
        }
        // Read aloud: only when it was made already, so asking never makes one.
        ReadAloud.peek()?.let { listen ->
            runCatching {
                val u = listen.ui.value
                AppSwitch.listeningText(u.title, u.playing, u.active, u.ended)?.let { text ->
                    val link = if (Brand.app == ObsiApp.Read && u.docId.isNotBlank()) Links.readLink(u.docId) else ""
                    out += AppLive(AppLive.Kind.Listening, text, link)
                }
            }
        }
        // Review: this app's own cards. No schedule loaded yet means the number is not known, so none is sent.
        if (ReviewCards.current != null) runCatching {
            AppSwitch.reviewText(ReviewCount.local(ctx, others = 0))?.let { out += AppLive(AppLive.Kind.Review, it, AppSwitch.REVIEW) }
        }
        return AppSwitch.tidy(out)
    }
}
