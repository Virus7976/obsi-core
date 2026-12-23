package app.obsi.core.player

import android.content.Context
import android.content.Intent
import app.obsi.core.data.SettingsStore
import app.obsi.core.ui.LockScreenHost
import kotlinx.coroutines.CoroutineScope

/**
 * What the shared player service and lock screen need from an app with a player. The app's
 * Application class is one.
 */
interface PlayerApp {
    val player: PlayerHost
    val settings: SettingsStore
    val appScope: CoroutineScope

    /** The app's name, for "Locked. Open ObsiTube to unlock". */
    val playerAppName: String

    /** Opens the app at what plays now. Tapping the notification sends it. */
    fun nowPlayingIntent(context: Context): Intent

    /** The app's library and player, for the lock screen and the Highlight button. */
    val lockHost: LockScreenHost

    /**
     * What a headset or the media card plays after Android closed the app: the last one you played,
     * from its place. Null means nothing.
     */
    fun resumeItem(): PlayerHost.Upcoming? = null

    /**
     * After Highlight on the media notification or the lock screen: a quiet notice in this app's words, with a
     * text box for a note on the highlight and a Remove for a tap made in a pocket. Null (the default) keeps the
     * short toast only. The app's [app.obsi.core.notify.NoticeHost] gets the note and the Remove
     * ([QuickHighlight.note], [QuickHighlight.remove]).
     */
    val highlightNotice: HighlightNotice? get() = null

    /** A Like button on the media card and lock screen, for apps that can like what plays. Null leaves it off. */
    val likeButton: LikeButton? get() = null
}

/**
 * The media card's Like: the thumb fills when what plays is liked. [changes] moves whenever any like changes,
 * so the card is drawn again; [toggle] likes it, or takes the like back.
 */
interface LikeButton {
    fun liked(id: String): Boolean
    fun toggle(id: String)
    val changes: kotlinx.coroutines.flow.Flow<Any?>
}

/** The words of the notice after a Highlight from outside the app. [kind] tells its note and Remove apart. */
data class HighlightNotice(
    val title: String,
    val reply: String,
    val hint: String,
    val remove: String = "Remove",
    val kind: String = "quote",
) {
    /** The kind of its Remove button. */
    val removeKind: String get() = "$kind-remove"
}
