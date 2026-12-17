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
}
