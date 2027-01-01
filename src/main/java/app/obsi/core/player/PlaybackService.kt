package app.obsi.core.player

import app.obsi.core.notify.MediaNotice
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
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Keeps playback alive in the background and draws the media notification. Shared by every Obsi app
 * with a player; the app's Application is a [PlayerApp]. Declare it in the app's manifest with
 * foregroundServiceType="mediaPlayback".
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate)
    private val host get() = application as PlayerApp

    /**
     * When you wake a locked phone while sound plays, show the lock screen player (if it is turned on).
     * Only then: never as the screen goes off. Opened with the screen off, it lit the screen again and again
     * and drained the battery. Screen off and unlocking are followed by the player itself.
     */
    private val screenOn = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, intent: Intent) {
            if (intent.action != Intent.ACTION_SCREEN_ON) return
            val h = host
            val locked = getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true
            // Playing, or about to (a moment of buffering counts too).
            val st = h.player.state.value
            val playing = st.videoId != null && st.error == null && (st.playing || h.player.exo.playWhenReady)
            // Never for a private item: the lock screen player shows its words to anyone holding the phone.
            if (h.player.privateItem(st.videoId)) return
            if (PowerRules.shouldShowLockScreen(screenOn = true, locked = locked, playing = playing, enabled = h.settings.value.lockScreen)) {
                LockScreenActivity.launch(this@PlaybackService)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        // The notification's small icon is the app's own mark, like every other Obsi notification.
        MediaNotice.provider(this)?.let { setMediaNotificationProvider(it) }
        androidx.core.content.ContextCompat.registerReceiver(
            this, screenOn, android.content.IntentFilter(Intent.ACTION_SCREEN_ON),
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        val h = host
        val player = h.player
        player.phoneLocked.value = getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true
        val actionHighlight = "$packageName.HIGHLIGHT"
        val actionBack10 = "$packageName.BACK10"
        val actionFwd10 = "$packageName.FWD10"
        val actionLock = "$packageName.LOCK"
        val actionLike = "$packageName.LIKE"
        val actionPrevious = "$packageName.PREVIOUS"
        val actionNext = "$packageName.NEXT"
        val highlight = SessionCommand(actionHighlight, Bundle.EMPTY)
        val back10 = SessionCommand(actionBack10, Bundle.EMPTY)
        val fwd10 = SessionCommand(actionFwd10, Bundle.EMPTY)
        val lock = SessionCommand(actionLock, Bundle.EMPTY)
        val like = SessionCommand(actionLike, Bundle.EMPTY)
        val previous = SessionCommand(actionPrevious, Bundle.EMPTY)
        val next = SessionCommand(actionNext, Bundle.EMPTY)
        val likes = h.likeButton

        // Back 10 and forward 10 take the back and forward slots, where "previous" and "next" would be.
        // [tracks]: a song in a queue takes Previous and Next there instead, like a music player.
        // Highlight goes in the extra slot. Play, pause and the seek bar are drawn by Android itself.
        // [liked]: null leaves Like off (the app has none, or nothing plays); else the thumb is full when liked.
        fun buttons(locked: Boolean, showLock: Boolean, liked: Boolean? = null, tracks: Boolean = false) = ImmutableList.builder<CommandButton>().add(
            // These are custom actions, the same kind as Highlight. Phone makers draw custom actions
            // on their media card, but they often skip the standard seek buttons.
            if (tracks) CommandButton.Builder(CommandButton.ICON_PREVIOUS)
                .setDisplayName("Previous")
                .setSessionCommand(previous)
                .setSlots(CommandButton.SLOT_BACK)
                .build()
            else CommandButton.Builder(CommandButton.ICON_SKIP_BACK_10)
                .setDisplayName("Back 10 seconds")
                .setSessionCommand(back10)
                .setSlots(CommandButton.SLOT_BACK)
                .build(),
            if (tracks) CommandButton.Builder(CommandButton.ICON_NEXT)
                .setDisplayName("Next")
                .setSessionCommand(next)
                .setSlots(CommandButton.SLOT_FORWARD)
                .build()
            else CommandButton.Builder(CommandButton.ICON_SKIP_FORWARD_10)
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
            // Like what plays: the thumb fills when it is liked, the same as in the player.
            if (liked != null) it.add(
                CommandButton.Builder(if (liked) CommandButton.ICON_THUMB_UP_FILLED else CommandButton.ICON_THUMB_UP_UNFILLED)
                    .setDisplayName(if (liked) "Liked. Tap to take the like back" else "Like")
                    .setSessionCommand(like)
                    .setSlots(CommandButton.SLOT_OVERFLOW)
                    .build(),
            )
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
        // The lock button shows only on a locked phone with the lock screen player off. With it on, touch
        // protection lives in the lock screen player, so locking and unlocking never redraw the notification.
        fun lockKey(locked: Boolean, phone: Boolean, lockScreen: Boolean): Pair<Boolean, Boolean> {
            val show = PowerRules.notificationLockButton(phone, lockScreen)
            return show to (show && locked)
        }
        var shown = lockKey(player.locked.value, player.phoneLocked.value, h.settings.value.lockScreen)
        fun likedNow(): Boolean? = likes?.let { l -> player.state.value.videoId?.takeIf { !player.privateItem(it) }?.let { l.liked(it) } }
        var shownLike = likedNow()
        // A song with something before or after it in the queue: the card shows Previous and Next.
        fun tracksNow(): Boolean {
            val id = player.state.value.videoId ?: return false
            val st = player.steps.value
            return TrackSteps.cardButtons(st.queue, st.previous, st.next, runCatching { player.soundOnly?.invoke(id) == true }.getOrDefault(false))
        }
        var shownTracks = tracksNow()
        val skipPlayer = SkipPlayer(
            player.exo, { player.locked.value },
            // Headphones, a car and Bluetooth send previous and next: they move through the queue.
            previous = { player.skipToPrevious() },
            next = { player.skipToNext() },
        )
        session = MediaSession.Builder(this, skipPlayer)
            .setSessionActivity(open)
            .setMediaButtonPreferences(buttons(shown.second, shown.first, shownLike, shownTracks))
            .setCallback(object : MediaSession.Callback {
                override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
                    val commands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon().add(highlight).add(back10).add(fwd10).add(lock).add(like).add(previous).add(next).build()
                    val result = MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                        .setAvailableSessionCommands(commands)
                    // The notification and Android's media card get no standard previous and next, so the back and
                    // forward slots keep the buttons set above. Android's card follows this controller's commands.
                    if (session.isMediaNotificationController(controller)) result.setAvailablePlayerCommands(
                        MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon().removeAll(*SkipPlayer.TRACK_COMMANDS).build(),
                    )
                    return result.build()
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
                        actionLike -> player.state.value.videoId?.let { id -> likes?.toggle(id) }
                        actionPrevious -> player.skipToPrevious()
                        actionNext -> player.skipToNext()
                    }
                    if (customCommand.customAction == actionHighlight) {
                        // The clock may be stopped (screen off), so the place comes from the player first.
                        player.syncPosition()
                        // Off the main thread: it may read and lay out the transcript.
                        val ctx = applicationContext
                        h.appScope.launch {
                            val words = h.highlightNotice
                            val message = if (words == null) runCatching { h.lockHost.quickHighlight() }.getOrElse { "Could not highlight." }
                            else {
                                val m = runCatching { QuickHighlight.mark(h.lockHost) }.getOrElse { QuickHighlight.Marked("Could not highlight.") }
                                // The app's own notice in place of the toast: the quote, a box for a note, and Remove.
                                if (m.highlightId.isNotEmpty() && postMarked(ctx, words, m)) null else m.message
                            }
                            if (message != null) Handler(Looper.getMainLooper()).post { Toast.makeText(ctx, message, Toast.LENGTH_SHORT).show() }
                        }
                    }
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
            })
            .build()
        // Swap the lock button between open and closed, and take it away once the phone is unlocked. The
        // notification is drawn again only when the buttons really change.
        scope.launch {
            kotlinx.coroutines.flow.combine(player.locked, player.phoneLocked, h.settings.state) { locked, phone, st -> lockKey(locked, phone, st.lockScreen) }
                .distinctUntilChanged()
                .collect { key ->
                    if (key == shown) return@collect
                    shown = key
                    session?.setMediaButtonPreferences(buttons(key.second, key.first, shownLike, shownTracks))
                }
        }
        // The thumb follows what plays and every like made anywhere (the player, a list, youtube.com).
        if (likes != null) scope.launch {
            kotlinx.coroutines.flow.combine(player.state.map { it.videoId }.distinctUntilChanged(), likes.changes) { _, _ -> likedNow() }
                .distinctUntilChanged()
                .collect { now ->
                    if (now == shownLike) return@collect
                    shownLike = now
                    session?.setMediaButtonPreferences(buttons(shown.second, shown.first, now, shownTracks))
                }
        }
        // Previous and Next come and go with the queue and with what plays.
        scope.launch {
            kotlinx.coroutines.flow.combine(player.steps, player.state.map { it.videoId }.distinctUntilChanged()) { _, _ -> tracksNow() }
                .distinctUntilChanged()
                .collect { now ->
                    if (now == shownTracks) return@collect
                    shownTracks = now
                    session?.setMediaButtonPreferences(buttons(shown.second, shown.first, shownLike, now))
                }
        }
        // The "Now playing" widget follows play, pause and the title from now on.
        app.obsi.core.widget.PlayerWidget.watch(this)
    }

    /** "Quote saved · <the words>" with a text box for a note and Remove. False when it could not post. */
    private fun postMarked(ctx: android.content.Context, words: HighlightNotice, m: QuickHighlight.Marked): Boolean =
        app.obsi.core.notify.ItemNotices.post(
            ctx,
            app.obsi.core.notify.ItemNotice(
                id = app.obsi.core.notify.NoticeIds.MARKED,
                tag = m.highlightId,
                title = words.title,
                text = m.text.ifBlank { m.message },
                lockTitle = words.title,
                open = app.obsi.core.notify.ObsiNotify.openItem(ctx, m.itemId),
                reply = app.obsi.core.notify.NoticeReply(words.kind, m.itemId, m.highlightId, words.reply, words.hint),
                // Remove works from the lock screen too: a tap in a pocket is undone without unlocking.
                acts = listOf(app.obsi.core.notify.NoticeAct(words.removeKind, m.itemId, m.highlightId, words.remove, onLock = true)),
                timeoutMs = app.obsi.core.notify.NoticeKit.NOTE_TIMEOUT_MS,
            ),
        )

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
        runCatching { unregisterReceiver(screenOn) }
        scope.cancel()
        session?.release()
        session = null
        super.onDestroy()
    }
}

/**
 * The player as the outside sees it. Previous and next (headphones, a car, Bluetooth) move through the app's queue,
 * since the player itself only ever holds the one playing. The notification does not get them (see onConnect), so it
 * shows back 10 and forward 10 where Android would show previous and next.
 */
private class SkipPlayer(
    player: Player,
    private val locked: () -> Boolean,
    private val previous: () -> Unit,
    private val next: () -> Unit,
) : androidx.media3.common.ForwardingPlayer(player) {
    companion object {
        val TRACK_COMMANDS = intArrayOf(
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_NEXT,
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
        )
    }

    override fun getAvailableCommands(): Player.Commands {
        val b = super.getAvailableCommands().buildUpon()
        TRACK_COMMANDS.forEach { b.add(it) }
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

    override fun seekToPrevious() { if (!locked()) previous() }
    override fun seekToNext() { if (!locked()) next() }
    override fun seekToPreviousMediaItem() = seekToPrevious()
    override fun seekToNextMediaItem() = seekToNext()
}
