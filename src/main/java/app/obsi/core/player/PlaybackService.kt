package app.obsi.core.player

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.media3.common.Player
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import app.obsi.core.R
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Keeps playback alive in the background and draws the media notification. Shared by every Obsi app
 * with a player; the app's Application is a [PlayerApp]. Declare it in the app's manifest with
 * foregroundServiceType="mediaPlayback".
 */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate)
    private val host get() = application as PlayerApp

    /** When the screen goes off while audio plays, show the lock screen player (if it is turned on). */
    private val screenOff = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, intent: Intent) {
            val h = host
            // You unlocked the phone yourself, so the touch lock is no longer needed.
            if (intent.action == Intent.ACTION_USER_PRESENT) { h.player.phoneUnlocked(); return }
            h.player.phoneLocked.value = true
            if (h.settings.value.lockScreen && h.player.state.value.playing) {
                LockScreenActivity.launch(this@PlaybackService)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        androidx.core.content.ContextCompat.registerReceiver(
            this, screenOff, android.content.IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_USER_PRESENT) },
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        val h = host
        val player = h.player
        player.phoneLocked.value = getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true
        val actionHighlight = "$packageName.HIGHLIGHT"
        val actionBack10 = "$packageName.BACK10"
        val actionFwd10 = "$packageName.FWD10"
        val actionLock = "$packageName.LOCK"
        val highlight = SessionCommand(actionHighlight, Bundle.EMPTY)
        val back10 = SessionCommand(actionBack10, Bundle.EMPTY)
        val fwd10 = SessionCommand(actionFwd10, Bundle.EMPTY)
        val lock = SessionCommand(actionLock, Bundle.EMPTY)

        // Back 10 and forward 10 take the back and forward slots, where "previous" and "next" would be.
        // Highlight goes in the extra slot. Play, pause and the seek bar are drawn by Android itself.
        fun buttons(locked: Boolean, showLock: Boolean) = ImmutableList.builder<CommandButton>().add(
            // These are custom actions, the same kind as Highlight. Phone makers draw custom actions
            // on their media card, but they often skip the standard seek buttons.
            CommandButton.Builder(CommandButton.ICON_SKIP_BACK_10)
                .setDisplayName("Back 10 seconds")
                .setSessionCommand(back10)
                .setSlots(CommandButton.SLOT_BACK)
                .build(),
            CommandButton.Builder(CommandButton.ICON_SKIP_FORWARD_10)
                .setDisplayName("Forward 10 seconds")
                .setSessionCommand(fwd10)
                .setSlots(CommandButton.SLOT_FORWARD)
                .build(),
            CommandButton.Builder(CommandButton.ICON_UNDEFINED)
                .setCustomIconResId(R.drawable.obsi_ic_highlight)
                .setDisplayName("Highlight")
                .setSessionCommand(highlight)
                .setSlots(CommandButton.SLOT_OVERFLOW)
                .build(),
        ).also {
            // Touch protection is for a phone in a pocket, so the button shows only on the lock screen.
            // Unlocking is not here on purpose: it happens when you unlock the phone or open the app.
            if (showLock) it.add(
                CommandButton.Builder(CommandButton.ICON_UNDEFINED)
                    .setCustomIconResId(if (locked) R.drawable.obsi_ic_lock else R.drawable.obsi_ic_lock_open)
                    .setDisplayName(if (locked) "Locked. Open ${h.playerAppName} to unlock" else "Lock the controls")
                    .setSessionCommand(lock)
                    .setSlots(CommandButton.SLOT_OVERFLOW)
                    .build(),
            )
        }.build()

        // Tapping the notification opens what is playing.
        val open = android.app.PendingIntent.getActivity(
            this, 0,
            h.nowPlayingIntent(this),
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, SkipPlayer(player.exo) { player.locked.value })
            .setSessionActivity(open)
            .setMediaButtonPreferences(buttons(player.locked.value, player.phoneLocked.value))
            .setCallback(object : MediaSession.Callback {
                override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
                    val commands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon().add(highlight).add(back10).add(fwd10).add(lock).build()
                    return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                        .setAvailableSessionCommands(commands)
                        .build()
                }

                // Android closed the app, and the media card or a headset asks to go on: play the last
                // one from its saved place. Without this the card does nothing.
                override fun onPlaybackResumption(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                    val f = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
                    val last = h.resumeItem()
                    if (last == null) { f.setException(UnsupportedOperationException("Nothing to go on with.")); return f }
                    player.load(last.id, last.title, last.author, last.startSec, force = true)
                    scope.launch {
                        val exo = player.exo
                        for (i in 0 until 150) {
                            val st = player.state.value
                            if (st.error != null || (!st.loading && exo.mediaItemCount > 0)) break
                            kotlinx.coroutines.delay(100)
                        }
                        if (exo.mediaItemCount == 0) f.setException(IllegalStateException("It could not be loaded."))
                        else f.set(MediaSession.MediaItemsWithStartPosition(listOf(exo.getMediaItemAt(0)), 0, exo.currentPosition))
                    }
                    return f
                }

                override fun onCustomCommand(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    customCommand: SessionCommand,
                    args: Bundle,
                ): ListenableFuture<SessionResult> {
                    if (customCommand.customAction == actionLock) player.setLocked(true)
                    // A locked phone ignores every other button here.
                    if (player.locked.value) return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                    when (customCommand.customAction) {
                        actionBack10 -> player.skip(-10.0)
                        actionFwd10 -> player.skip(10.0)
                    }
                    if (customCommand.customAction == actionHighlight) {
                        // Off the main thread: it may read and lay out the transcript.
                        val ctx = applicationContext
                        h.appScope.launch {
                            val message = runCatching { h.lockHost.quickHighlight() }.getOrElse { "Could not highlight." }
                            Handler(Looper.getMainLooper()).post { Toast.makeText(ctx, message, Toast.LENGTH_SHORT).show() }
                        }
                    }
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
            })
            .build()
        // Swap the lock button between open and closed, and take it away once the phone is unlocked.
        scope.launch {
            kotlinx.coroutines.flow.combine(player.locked, player.phoneLocked) { locked, phone -> locked to phone }
                .collect { (locked, phone) -> session?.setMediaButtonPreferences(buttons(locked, phone)) }
        }
        // The "Now playing" widget follows play, pause and the title from now on.
        app.obsi.core.widget.PlayerWidget.watch(this)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val h = host
        // Swiping the app away stops playback unless the user turned on background play.
        if (!h.settings.value.backgroundPlay || !h.player.state.value.playing) {
            h.player.stop()
            stopSelf()
        }
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(screenOff) }
        scope.cancel()
        session?.release()
        session = null
        super.onDestroy()
    }
}

/** Shows back 10 and forward 10 where Android would show previous and next. */
private class SkipPlayer(player: Player, private val locked: () -> Boolean) : androidx.media3.common.ForwardingPlayer(player) {
    private val removed = listOf(
        Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_NEXT,
        Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
    )

    override fun getAvailableCommands(): Player.Commands {
        val b = super.getAvailableCommands().buildUpon()
        removed.forEach { b.remove(it) }
        return b.add(Player.COMMAND_SEEK_BACK).add(Player.COMMAND_SEEK_FORWARD).build()
    }

    override fun isCommandAvailable(command: Int): Boolean =
        availableCommands.contains(command)

    // With the touch lock on, nothing from outside the app can change playback.
    override fun play() { if (!locked()) super.play() }
    override fun pause() { if (!locked()) super.pause() }
    override fun setPlayWhenReady(playWhenReady: Boolean) { if (!locked()) super.setPlayWhenReady(playWhenReady) }
    override fun seekTo(positionMs: Long) { if (!locked()) super.seekTo(positionMs) }
    override fun seekTo(mediaItemIndex: Int, positionMs: Long) { if (!locked()) super.seekTo(mediaItemIndex, positionMs) }
    override fun seekBack() { if (!locked()) super.seekBack() }
    override fun seekForward() { if (!locked()) super.seekForward() }
    override fun stop() { if (!locked()) super.stop() }
    override fun setPlaybackSpeed(speed: Float) { if (!locked()) super.setPlaybackSpeed(speed) }

    override fun seekToPrevious() = seekBack()
    override fun seekToNext() = seekForward()
    override fun seekToPreviousMediaItem() = seekBack()
    override fun seekToNextMediaItem() = seekForward()
}
