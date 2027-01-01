package app.obsi.core.player

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import app.obsi.core.data.AppSettings
import app.obsi.core.data.ReadCounter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import app.obsi.core.lock.PrivateRules

data class PlayerState(
    val videoId: String? = null,
    val title: String = "",
    val author: String = "",
    val playing: Boolean = false,
    val buffering: Boolean = false,
    val loading: Boolean = false,
    val ended: Boolean = false,
    val positionSec: Double = 0.0,
    val durationSec: Double = 0.0,
    val speed: Float = 1f,
    val error: String? = null,
    val videoOn: Boolean = false,
    val canWatch: Boolean = false,
    /** Every source was asked for a picture and none had one. Only the sound can play. */
    val noPicture: Boolean = false,
    /** Which fallback tier is playing right now. */
    val via: String = "",
)

/**
 * The one player for the whole app, shared by every Obsi app that plays video or sound. It lives in the
 * Application, not in a screen, so audio keeps going when the screen goes away. Sources come from the app's
 * [StreamSource]; if one dies, the next one takes over at the same spot.
 */
class PlayerHost(
    private val application: Application,
    private val source: StreamSource,
    private val settings: () -> AppSettings,
    /** The app's media service, for the notification and the lock screen card. */
    private val serviceClass: Class<*> = PlaybackService::class.java,
) {
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(PlayerState())
    val state: StateFlow<PlayerState> = _state.asStateFlow()

    private val _locked = MutableStateFlow(false)

    /**
     * Touch lock, for a phone in a pocket. While it is on, the notification, the lock screen card and
     * the headset buttons cannot pause, skip or seek. The screens in the app still work.
     */
    val locked: StateFlow<Boolean> = _locked.asStateFlow()
    fun setLocked(on: Boolean) { _locked.value = on }

    private val keyguard = application.getSystemService(android.app.KeyguardManager::class.java)
    private val power = application.getSystemService(android.os.PowerManager::class.java)

    /** True while the phone is locked. The lock button on the media card exists only then. */
    val phoneLocked = MutableStateFlow(false)

    /** The phone is open in your hand, so no touch protection is needed. */
    fun phoneUnlocked() {
        phoneLocked.value = false
        _locked.value = false
    }

    /** False while the screen is off. Then nothing ticks: no one can see the time. */
    private var screenOn = power?.isInteractive ?: true

    /** True while a screen of the app is on show (see [setSeen]). */
    private var seen = false

    /** How many pages follow the spoken word right now (see [followClosely]). */
    private var fineHolds = 0

    /**
     * The screen and the keyguard, from Android's own broadcasts. The keyguard is looked at once, when the
     * screen comes on, instead of on every tick of the clock.
     */
    private val screenWatch = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context, intent: android.content.Intent) {
            when (intent.action) {
                android.content.Intent.ACTION_SCREEN_OFF -> {
                    screenOn = false
                    main.removeCallbacks(tick)
                }
                android.content.Intent.ACTION_SCREEN_ON -> {
                    screenOn = true
                    if (keyguard?.isKeyguardLocked == true) phoneLocked.value = true else phoneUnlocked()
                    // The time on screen is right the moment it lights up.
                    kickTick()
                }
                android.content.Intent.ACTION_USER_PRESENT -> phoneUnlocked()
            }
        }
    }

    init {
        runCatching {
            androidx.core.content.ContextCompat.registerReceiver(
                application, screenWatch,
                android.content.IntentFilter().apply {
                    addAction(android.content.Intent.ACTION_SCREEN_OFF)
                    addAction(android.content.Intent.ACTION_SCREEN_ON)
                    addAction(android.content.Intent.ACTION_USER_PRESENT)
                },
                androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }
    }

    /** A refused link stays refused. Asking again only adds seconds before the next source. */
    private val noRetryOnRefusal = object : DefaultLoadErrorHandlingPolicy() {
        override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
            val e = info.exception
            if (e is HttpDataSource.InvalidResponseCodeException && e.responseCode in 400..499) return C.TIME_UNSET
            return super.getRetryDelayMsFor(info)
        }
    }

    private fun factory(data: androidx.media3.datasource.DataSource.Factory): DefaultMediaSourceFactory =
        DefaultMediaSourceFactory(data).also { if (source.refusalIsFinal) it.setLoadErrorHandlingPolicy(noRetryOnRefusal) }

    val exo: ExoPlayer by lazy {
        ExoPlayer.Builder(application)
            .setMediaSourceFactory(factory(source.dataSource(null, null)))
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            // Without this the player never hears about volume changes, so Pause on mute cannot work.
            .setDeviceVolumeControlEnabled(true)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            // Sound first, like a music app: up to ten minutes is fetched in one go, then the radio sleeps
            // until about a minute is left. The byte cap keeps a video from filling the memory the same way;
            // for a video it buffers about as much as before. One setting for both, as the player cannot
            // swap it while it runs, and most of what plays here is listened to, not watched.
            .setLoadControl(
                androidx.media3.exoplayer.DefaultLoadControl.Builder()
                    .setBufferDurationsMs(60_000, 600_000, 2_500, 5_000)
                    .setTargetBufferBytes(32 * 1024 * 1024)
                    .setPrioritizeTimeOverSizeThresholds(false)
                    .build(),
            )
            .build()
            .also {
                it.addListener(listener)
                it.trackSelectionParameters = it.trackSelectionParameters.buildUpon().setAudioOffloadPreferences(offload(!skipSilence.value)).build()
                it.skipSilenceEnabled = skipSilence.value
            }
    }

    // ---------- skip quiet parts ----------

    private val playerPrefs by lazy { application.getSharedPreferences("obsi_player", Context.MODE_PRIVATE) }

    /**
     * Quiet parts (pauses between sentences, a silent slide) are skipped, so a lesson takes less time. It stays
     * on for every video and lesson until turned off, and is kept on this phone.
     */
    val skipSilence = MutableStateFlow(runCatching { playerPrefs.getBoolean(KEY_SKIP_SILENCE, false) }.getOrDefault(false))

    fun setSkipSilence(on: Boolean) {
        skipSilence.value = on
        runCatching { playerPrefs.edit().putBoolean(KEY_SKIP_SILENCE, on).apply() }
        exo.skipSilenceEnabled = on
        // The audio chip cannot find the quiet parts: the sound is decoded here while it is on.
        setOffload(abLoop.value == null)
    }

    /**
     * With no picture, the sound may be decoded by the phone's audio chip while the processor sleeps. Only
     * where the chip can also change speed, so the speed buttons keep working. A picture turns it off by
     * itself. A looping part turns it off too: the chip wakes the player only now and then, and the loop
     * must turn at its end on time.
     */
    private fun offload(on: Boolean) =
        androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences.Builder()
            .setAudioOffloadMode(
                if (on) androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED
                else androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED,
            )
            .setIsGaplessSupportRequired(false)
            .setIsSpeedChangeSupportRequired(true)
            .build()

    private fun setOffload(on: Boolean) {
        val p = exo.trackSelectionParameters
        val want = offload(on && !skipSilence.value)
        if (p.audioOffloadPreferences == want) return
        exo.trackSelectionParameters = p.buildUpon().setAudioOffloadPreferences(want).build()
    }

    /** The picture on the lock screen and in the notification, for an id. Only http, file and content links are used. */
    var artworkFor: ((String) -> String?)? = null

    /**
     * True for an id marked private in the app (Settings › Private). The notification, the lock screen and the
     * Now playing widget then say "Private", with no picture: they show outside the app, where the lock never
     * reaches. It still plays, and the app's own screens show it while Private is open.
     */
    var isPrivate: ((String) -> Boolean)? = null

    /** True when [id] is private: see [isPrivate]. */
    fun privateItem(id: String?): Boolean = !id.isNullOrEmpty() && runCatching { isPrivate?.invoke(id) == true }.getOrDefault(false)

    /** Called when a video plays to its end and nothing was waiting after it. The queue hooks in here. */
    var onEnded: (() -> Unit)? = null

    /** What plays after a video or lesson, and from which second. */
    class Upcoming(val id: String, val title: String, val author: String, val startSec: Double = 0.0)

    /** Asked for what plays after [current]. Null when nothing does. */
    var upNext: ((current: String) -> Upcoming?)? = null

    /** Called when you skipped to the next one: the one you left (not finished), the one that started. */
    var onSkipped: ((left: String, started: String) -> Unit)? = null

    /** Something waits after the one playing now. */
    fun hasNext(): Boolean {
        val cur = _state.value.videoId ?: return false
        return upNext?.invoke(cur) != null
    }

    /** Skips to what plays next, from its saved place. The one you left is not marked done. False: nothing waits. */
    fun skipToNext(): Boolean {
        val cur = _state.value.videoId ?: return false
        val n = upNext?.invoke(cur) ?: return false
        dropAhead()
        queueStep = true
        try { begin(n.id, n.title, n.author, n.startSec, true) } finally { queueStep = false }
        main.post { onSkipped?.invoke(cur, n.id) }
        return true
    }

    // ---------- previous ----------

    /** What played before, newest on top: the queue moved on (by itself, or with Next) from each of them. */
    private val played = StepHistory<Upcoming>(50) { it.id }
    /** The next [begin] is the queue moving on, so the one leaving goes into [played]. */
    private var queueStep = false
    /** The next [begin] is Previous, so nothing goes into [played]. */
    private var goingBack = false

    /** Called when Previous went back to [started] from [left], so the app can put [left] back at the front of its queue. */
    var onWentBack: ((left: String, started: String) -> Unit)? = null

    /** Whether the player has a queue, and what Previous and Next can do now. For the buttons. */
    data class Steps(val queue: Boolean = false, val previous: Boolean = false, val next: Boolean = false)
    private val _steps = MutableStateFlow(Steps())
    val steps: StateFlow<Steps> = _steps.asStateFlow()

    /** Works out [steps] again. Called when what plays or the queue changes. */
    private fun refreshSteps() {
        val cur = _state.value.videoId
        _steps.value = Steps(
            queue = upNext != null,
            previous = cur != null && played.peek() != null,
            next = cur != null && runCatching { upNext?.invoke(cur) != null }.getOrDefault(false),
        )
    }

    /**
     * Previous, like a music player: in the first 3 seconds it goes back to the one that played before (also
     * when the queue went on by itself), later it starts this one again. False: nothing plays.
     */
    fun skipToPrevious(): Boolean {
        val cur = _state.value.videoId ?: return false
        val at = if (_state.value.loading) 0.0 else exo.currentPosition / 1000.0
        val prev = played.peek()
        when (TrackSteps.back(at, prev != null)) {
            TrackSteps.Back.RESTART -> {
                seekTo(0.0)
                if (_state.value.ended) exo.play()
            }
            TrackSteps.Back.PREVIOUS -> {
                played.pop()
                dropAhead()
                goingBack = true
                // From the start, like a music player's Previous.
                try { begin(prev!!.id, prev.title, prev.author, 0.0, true) } finally { goingBack = false }
                main.post { onWentBack?.invoke(cur, prev.id) }
            }
        }
        refreshSteps()
        return true
    }

    // ---------- holding while you work on the text ----------

    /** Keeps the queue from going on while text is picked (see [ReadingHold]). */
    private val gate = AdvanceGate()

    init {
        // The first value is skipped: it is not a change, and the rest of the player is not made yet.
        scope.launch {
            ReadingHold.held.drop(1).collect { held ->
                if (held) dropAhead()
                else {
                    // Let go: it goes on if it ended meanwhile, else the next one is looked up again.
                    if (gate.release(_state.value.ended)) main.post { onEnded?.invoke() }
                    else armMarks()
                }
            }
        }
    }

    /** Called when the player went on to the next one by itself: the one that ended, the one that started. */
    var onAdvanced: ((ended: String, started: String) -> Unit)? = null

    /**
     * The next one, already in the player's own list behind this one. Like a music player, it is found
     * before this one ends, so the player goes on by itself, with no gap, even when the app is closed.
     */
    private class Ahead(val next: Upcoming, val streams: Streams, val useVideo: Boolean)
    private var ahead: Ahead? = null
    private var aheadJob: Job? = null
    /** "this > next", once tried. A lookup that failed is not tried again every second. */
    private var aheadKey: String? = null

    /** Called with the id and second to keep, while playing and whenever playback stops or moves on. */
    var onPosition: ((String, Double) -> Unit)? = null

    /** Called once per video or lesson with its length in seconds, as soon as the player knows it. */
    var onDuration: ((String, Double) -> Unit)? = null
    private var durationFor: String? = null

    /** The speed kept for [id], for example for its course. Null keeps the speed that plays now. */
    var speedFor: ((id: String) -> Float?)? = null

    /** Called when the speed changed while [id] plays, from any button, so the app can keep it. Not for a temporary speed (see [setSpeed]). */
    var onSpeed: ((id: String, speed: Float) -> Unit)? = null

    /** Puts on the speed kept for [id], if there is one. */
    private fun applySpeed(id: String?) {
        val want = id?.let { speedFor?.invoke(it) } ?: return
        if (want > 0f && kotlin.math.abs(exo.playbackParameters.speed - want) > 0.001f) exo.setPlaybackSpeed(want)
    }

    /** Turns what went wrong into words. Null keeps the source's own texts. */
    var explain: ((Throwable) -> String)? = null

    /** Called each time a video plays to its end after being before 90%: the watch count goes up. */
    var onReadThrough: ((String) -> Unit)? = null
    private var readCounter = ReadCounter()
    private var readId: String? = null

    /** Tells the counter how far into [id] playback is. A new video starts a new count. */
    private fun readAt(id: String, frac: Double) {
        if (readId != id) { readId = id; readCounter = ReadCounter() }
        if (readCounter.at(frac)) onReadThrough?.invoke(id)
    }

    /** Called once when a video gets within the last 5 percent, so a playlist can drop it. */
    var onWatched: ((String) -> Unit)? = null
    private var watchedId: String? = null

    // ---------- skip sponsors ----------

    /**
     * Finds the parts of [id] to skip (see [SponsorSkip]). Called off the main thread. Null (the default) skips
     * nothing: only an app that plays YouTube videos sets it. Settings › Playback › Skip sponsors turns it off.
     */
    var skipLookup: ((id: String) -> List<SkipPart>)? = null
    private val _skips = MutableStateFlow<List<SkipPart>>(emptyList())

    /** The parts of what plays now that will be skipped, for marks on the seek bar. Empty while it is off. */
    val skips: StateFlow<List<SkipPart>> = _skips.asStateFlow()
    private var skipsFor: String? = null
    private var skipJob: Job? = null

    /** Parts you went back to with Undo: they play from now on, for this video. */
    private val skipUndone = HashSet<String>()
    private val _skipped = MutableStateFlow<Skipped?>(null)

    /** The part skipped last, for a notice with Undo. A screen that showed it calls [skipSeen]. */
    val skipped: StateFlow<Skipped?> = _skipped.asStateFlow()
    fun skipSeen(s: Skipped) { _skipped.compareAndSet(s, null) }

    /** Plays the part that was just skipped, and does not skip it again. */
    fun undoSkip(s: Skipped) {
        if (_state.value.videoId != s.id) return
        skipUndone += s.part.key
        _skipped.compareAndSet(s, null)
        seekTo(s.part.start)
    }

    /** A new one plays: forget the last one's parts, and look up this one's. */
    private fun loadSkips(id: String) {
        if (skipsFor == id) return
        skipJob?.cancel()
        skipsFor = id
        skipUndone.clear()
        _skips.value = emptyList()
        val lookup = skipLookup ?: return
        if (!settings().skipSponsors || !SponsorSkip.isVideoId(id)) return
        skipJob = scope.launch {
            val parts = kotlinx.coroutines.withContext(Dispatchers.IO) { runCatching { lookup(id) }.getOrDefault(emptyList()) }
            if (skipsFor != id || _state.value.videoId != id) return@launch
            _skips.value = parts
            if (parts.isNotEmpty()) armMarks()
        }
    }

    /** Playback reached a part of [vid] to skip: jump to its end. */
    private fun onSkip(part: SkipPart, vid: String) {
        if (_state.value.videoId != vid || part.key in skipUndone || !settings().skipSponsors) return
        // Planned twice before the first one ran (two plans in a row): it is already past.
        if (exo.currentPosition >= (part.end * 1000).toLong() - SponsorSkip.END_MARGIN_MS) return
        val dur = exo.duration.takeIf { it != C.TIME_UNSET && it > 0 }?.div(1000.0)
        // A part that runs to the end ends the video, so the next one starts as if it had played out.
        seekTo(if (dur != null) minOf(part.end, dur) else part.end)
        _skipped.value = Skipped(vid, part, System.currentTimeMillis())
    }

    private var controllerFuture: Any? = null
    private var queue: ReceiveChannel<Streams>? = null
    private var current: Streams? = null

    /**
     * True for an item that should start as sound only, like a song. Drawing a video costs about five times
     * the battery of playing its sound, and a song needs no picture. Tap Watch to see it anyway.
     */
    var soundOnly: ((String) -> Boolean)? = null
    /** When [current] started to play. Its links go old after some hours. */
    private var linkAt = 0L
    /** A fresh lookup was already made after a failure, for this video. One is enough; then the error shows. */
    private var freshTried = false
    private var job: Job? = null
    private var pausedByMute = false

    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED) {
                // A part that loops runs to the very end: start the part again, nothing ended.
                val r = abLoop.value
                if (r != null) { exo.seekTo((r.start * 1000).toLong()); exo.play(); return }
                _state.value.videoId?.let { readAt(it, 1.0) }
                // Text is picked or a highlight is open: it waits here, on the last one, until you let go.
                if (gate.ended(ReadingHold.held.value)) main.post { onEnded?.invoke() }
            }
            if (playbackState == Player.STATE_READY) {
                val id = _state.value.videoId
                val s = current
                if (id != null && s != null) source.remember(id, s)
                // It plays, so a later failure may try a new lookup again.
                freshTried = false
            }
            _state.update {
                it.copy(
                    buffering = playbackState == Player.STATE_BUFFERING,
                    ended = playbackState == Player.STATE_ENDED,
                    durationSec = exo.duration.takeIf { d -> d != C.TIME_UNSET }?.div(1000.0) ?: it.durationSec,
                )
            }
            if (playbackState == Player.STATE_READY) { noteDuration(); armMarks() }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _state.update { it.copy(playing = isPlaying) }
            if (isPlaying) {
                main.removeCallbacks(idleStop)
                kickTick()
                armMarks()
            } else {
                main.removeCallbacks(tick)
                savePosition()
                armIdle()
            }
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            // A seek, a loop going round, or the next one starting: the planned places move with it.
            syncPosition()
            armMarks()
        }

        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
            // The length is known now, or changed: the places near the end move.
            if (exo.playbackState == Player.STATE_READY) { syncPosition(); armMarks() }
        }

        override fun onDeviceVolumeChanged(volume: Int, muted: Boolean) {
            val silent = volume <= 0 || muted
            if (silent && exo.playWhenReady && settings().pauseOnMute) {
                pausedByMute = true
                exo.pause()
            } else if (!silent && pausedByMute) {
                pausedByMute = false
                if (settings().pauseOnMute && !exo.playWhenReady) exo.play()
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            // You pressed play yourself, so the volume no longer decides.
            if (playWhenReady) { pausedByMute = false; main.removeCallbacks(idleStop) }
            // Play after a long pause, from the app, the notification or a widget: the old links may be dead.
            // Get new ones first, at the same second, instead of failing.
            if (playWhenReady) {
                // Play pressed while an error shows (a widget, the notification): try again, like Reload.
                if (_state.value.error != null) main.post { if (_state.value.error != null) retry() }
                else {
                    refreshIfOld()
                    // Let go of after a long pause (see [armIdle]): load it again at the same second.
                    main.post { prepareIfLetGo() }
                }
            } else armIdle()
        }

        override fun onPlaybackParametersChanged(playbackParameters: androidx.media3.common.PlaybackParameters) {
            _state.update { it.copy(speed = playbackParameters.speed) }
            // A held speed (see setSpeed's keep) is not one to keep.
            if (!speedIsTemporary) _state.value.videoId?.let { id -> onSpeed?.invoke(id, playbackParameters.speed) }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) return
            val a = ahead ?: return
            if (mediaItem?.mediaId != a.next.id) return
            val ended = _state.value.videoId ?: return
            readAt(ended, 1.0)
            // Previous takes you back to it, like undoing the queue going on.
            _state.value.let { played.push(Upcoming(ended, it.title, it.author)) }
            ahead = null
            aheadKey = null
            // Only the playing one stays in the list. The next one is added near its end.
            if (exo.currentMediaItemIndex > 0) exo.removeMediaItems(0, exo.currentMediaItemIndex)
            job?.cancel()
            queue?.cancel()
            queue = null
            current = a.streams
            watchedId = null
            // It starts where you stopped, like opening it yourself.
            if (a.next.startSec > 1) exo.seekTo((a.next.startSec * 1000).toLong())
            _state.value = PlayerState(
                videoId = a.next.id, title = a.next.title, author = a.next.author, playing = exo.isPlaying, speed = _state.value.speed,
                positionSec = a.next.startSec, videoOn = a.useVideo, canWatch = a.streams.hasPicture || a.streams.via == "saved", via = a.streams.via,
            )
            // After the new one is the one playing, so its speed is kept for it, not for the one that ended.
            applySpeed(a.next.id)
            setWakeFor(a.streams)
            loadSkips(a.next.id)
            armMarks()
            refreshSteps()
            main.post { onAdvanced?.invoke(ended, a.next.id) }
        }

        override fun onPlayerError(error: PlaybackException) {
            // This source died. Move to the next one and carry on from the same second.
            // The last good second, not the player's: after an error the player may say 0.
            val at = (exo.currentPosition / 1000.0).takeIf { it > 0.5 } ?: _state.value.positionSec
            next(at, error.errorCodeName, error)
        }
    }

    /** Where playback is, in seconds. Moves on screen only while a screen that shows it is on (see [state]). */
    private val _position = MutableStateFlow(0.0)
    val position: StateFlow<Double> = _position.asStateFlow()

    /**
     * Moves the time on screen. It runs only while sound plays and the screen is on, once a second, or four
     * times a second while a page follows the spoken word or a screen of the app is open. With the screen
     * off it does not run at all: the jobs that need a place in the video are messages to the player
     * instead (see [armMarks]), so a phone in a pocket sleeps between them.
     */
    private val tick = object : Runnable {
        override fun run() {
            if (_state.value.videoId == null) return
            syncPosition()
            val ms = PowerRules.tickMs(screenOn, exo.isPlaying, seen || fineHolds > 0)
            if (ms > 0) main.postDelayed(this, ms)
        }
    }

    private fun kickTick() {
        main.removeCallbacks(tick)
        if (_state.value.videoId != null) main.post(tick)
    }

    /**
     * A page that follows the spoken word asks for a quicker clock while it is on show. Call the function
     * this gives back when it goes away. With the screen off the clock stops anyway.
     */
    fun followClosely(): () -> Unit {
        fineHolds++
        kickTick()
        var done = false
        return { if (!done) { done = true; fineHolds = (fineHolds - 1).coerceAtLeast(0) } }
    }

    /** Copies the player's place into [state] and [position], and gives it back in seconds. */
    fun syncPosition(): Double {
        val st = _state.value
        // While a source loads, or after every source failed, the player has no position. The last good one stays.
        if (st.videoId == null || st.loading || st.error != null || exo.mediaItemCount == 0 || exo.playerError != null) return st.positionSec
        // Right as the next one starts, the player is already on it while the state still names the last one.
        if (exo.currentMediaItem?.mediaId != st.videoId) return st.positionSec
        val pos = exo.currentPosition / 1000.0
        val dur = exo.duration.takeIf { it != C.TIME_UNSET && it > 0 }?.div(1000.0)
        _state.update { s ->
            if (kotlin.math.abs(s.positionSec - pos) < 0.04 && (dur == null || dur == s.durationSec)) s
            else s.copy(positionSec = pos, durationSec = dur ?: s.durationSec)
        }
        _position.value = pos
        noteDuration()
        return pos
    }

    /** Tells the app the length once per video or lesson, as soon as the player knows it. */
    private fun noteDuration() {
        val vid = _state.value.videoId ?: return
        val dur = exo.duration.takeIf { it != C.TIME_UNSET && it > 0 }?.div(1000.0) ?: return
        if (durationFor != vid && exo.currentMediaItem?.mediaId == vid) { durationFor = vid; onDuration?.invoke(vid, dur) }
    }

    /** The messages waiting in the player, one per planned place. */
    private val marks = ArrayList<androidx.media3.exoplayer.PlayerMessage>()

    private fun dropMarks() {
        marks.forEach { runCatching { it.cancel() } }
        marks.clear()
    }

    /**
     * Plans the jobs that belong to a place in the video as messages to the player: save the place every
     * [SAVE_EVERY_MS] of playback, find the next one [AHEAD_SEC] before the end, count it watched, count a
     * read-through, and loop a part. The player wakes the app only when it gets there. Planned again after
     * every seek, a new one, a loop change and a change in length.
     */
    private fun armMarks() {
        dropMarks()
        val st = _state.value
        val vid = st.videoId ?: return
        if (st.loading || st.error != null || exo.mediaItemCount == 0) return
        if (exo.playbackState == Player.STATE_IDLE || exo.currentMediaItem?.mediaId != vid) return
        val posMs = exo.currentPosition
        val durMs = exo.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0L
        if (durMs > 0) readAt(vid, posMs / durMs.toDouble())
        // Back before the middle: it may count as watched again later.
        if (durMs > PowerRules.WATCHED_MIN_MS && posMs < durMs / 2 && watchedId == vid) watchedId = null
        val plan = PowerRules.marks(posMs, durMs, abLoop.value, SAVE_EVERY_MS, (AHEAD_SEC * 1000).toLong(), watched = watchedId == vid)
        val index = exo.currentMediaItemIndex
        for ((kind, at) in plan) {
            if (PowerRules.dueNow(at, posMs)) { main.post { onMark(kind, vid) }; continue }
            marks += exo.createMessage { _, _ -> onMark(kind, vid) }
                .setLooper(Looper.getMainLooper())
                .setPosition(index, at)
                .setDeleteAfterDelivery(true)
                .send()
        }
        // Skip sponsors: one message at the start of each part still ahead.
        if (skipsFor == vid && settings().skipSponsors) for ((part, at) in SponsorSkip.plan(_skips.value, posMs, skipUndone)) {
            if (at <= posMs) { main.post { onSkip(part, vid) }; continue }
            marks += exo.createMessage { _, _ -> onSkip(part, vid) }
                .setLooper(Looper.getMainLooper())
                .setPosition(index, at)
                .setDeleteAfterDelivery(true)
                .send()
        }
    }

    /** Playback reached a planned place of [vid]. */
    private fun onMark(kind: PowerRules.Mark, vid: String) {
        if (_state.value.videoId != vid) return
        when (kind) {
            PowerRules.Mark.SAVE -> {
                savePosition()
                // The next save, and the rest planned again from here.
                armMarks()
            }
            PowerRules.Mark.AHEAD -> if (exo.playWhenReady) loadAhead()
            PowerRules.Mark.WATCHED -> if (watchedId != vid) {
                syncPosition()
                watchedId = vid
                onWatched?.invoke(vid)
            }
            PowerRules.Mark.READ -> {
                val dur = exo.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: return
                readAt(vid, exo.currentPosition / dur.toDouble())
            }
            PowerRules.Mark.LOOP_END -> PlayerRules.loopJump(exo.currentPosition / 1000.0, abLoop.value)?.let { back ->
                // The seek plans everything again, this end included.
                seekTo(back)
            }
        }
    }

    /**
     * Paused for [PowerRules.IDLE_STOP_MS] with no screen of the app open: the player lets go of the decoder,
     * the buffer and the notification, like a music app. What plays and its place stay, so Play (from the
     * app, a widget, a headset or the media card) loads it again at the same second. The timer counts time
     * the phone is awake.
     */
    private val idleStop = Runnable {
        val st = _state.value
        if (st.videoId == null || st.loading || st.error != null || exo.playWhenReady || seen) return@Runnable
        if (exo.playbackState == Player.STATE_IDLE) return@Runnable
        savePosition()
        dropAhead()
        dropMarks()
        exo.stop()
    }

    private fun armIdle() {
        main.removeCallbacks(idleStop)
        val st = _state.value
        val loaded = st.videoId != null && st.error == null && !st.loading && exo.mediaItemCount > 0
        if (PowerRules.idleStopArmed(exo.playWhenReady, seen, loaded, exo.playbackState == Player.STATE_IDLE)) {
            main.postDelayed(idleStop, PowerRules.IDLE_STOP_MS)
        }
    }

    /** Play was pressed on one the player let go of after a long pause: load it again where it was. */
    private fun prepareIfLetGo() {
        val st = _state.value
        if (!exo.playWhenReady || st.videoId == null || st.loading || st.error != null) return
        if (exo.playbackState == Player.STATE_IDLE && exo.mediaItemCount > 0 && exo.playerError == null) exo.prepare()
    }

    /** Keeps only the processor awake for a copy on the phone; a stream keeps the Wi-Fi awake too. */
    private fun setWakeFor(s: Streams) {
        exo.setWakeMode(if (isLocal(s)) C.WAKE_MODE_LOCAL else C.WAKE_MODE_NETWORK)
    }

    private fun isLocal(s: Streams): Boolean =
        PowerRules.localSource(s.via, s.audioUrl) &&
            (s.videoUrl == null || PowerRules.localSource(s.via, s.videoUrl)) &&
            (s.pictureUrl == null || PowerRules.localSource(s.via, s.pictureUrl))

    /**
     * False while no screen of the app is on show. Then the picture is not fetched or drawn, only the sound,
     * like a music app. It saves a lot of battery and data. The picture comes back when you open the app.
     */
    fun setSeen(seen: Boolean) {
        this.seen = seen
        // The clock changes speed, and a paused player may be let go of from now on, or not.
        if (exo.isPlaying) kickTick()
        armIdle()
        val p = exo.trackSelectionParameters
        if (p.disabledTrackTypes.contains(C.TRACK_TYPE_VIDEO) == !seen) return
        exo.trackSelectionParameters = p.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, !seen).build()
    }

    /** Keeps the current second, wherever the app is: reader open, reader closed, or the queue moving on. */
    fun savePosition() {
        // With the screen off the clock does not run, so the place comes from the player itself.
        syncPosition()
        val s = _state.value
        val id = s.videoId ?: return
        if (s.positionSec > 1) onPosition?.invoke(id, s.positionSec)
    }

    // ---------- loading ----------

    fun load(id: String, title: String, author: String, startSec: Double, force: Boolean = false) {
        val cur = _state.value
        if (!force && cur.videoId == id && cur.error == null && (cur.loading || exo.mediaItemCount > 0)) {
            _state.update { it.copy(title = title, author = author) }
            return
        }
        begin(id, title, author, startSec, force || settings().autoPlay)
    }

    /**
     * The one playing from the network was just saved on the phone: go on from the saved copy,
     * at the same second. It needs no network.
     */
    fun moveToSaved(id: String) {
        val s = _state.value
        if (s.videoId != id || s.via == "saved" || s.loading || s.error != null) return
        begin(id, s.title, s.author, exo.currentPosition / 1000.0, exo.playWhenReady)
    }

    fun retry() {
        val s = _state.value
        val id = s.videoId ?: return
        begin(id, s.title, s.author, s.positionSec, true)
    }

    /** If the links playing now are old, look up new ones and go on from the same second. */
    private fun refreshIfOld() {
        val s = current ?: return
        val st = _state.value
        val id = st.videoId ?: return
        if (st.loading || !PlayerRules.linkOld(android.os.SystemClock.elapsedRealtime(), linkAt, s.via, OLD_LINK_MS)) return
        linkAt = 0L
        val at = (exo.currentPosition / 1000.0).takeIf { it > 0.5 } ?: st.positionSec
        main.post { if (_state.value.videoId == id) begin(id, st.title, st.author, at, true) }
    }

    private fun begin(id: String, title: String, author: String, startSec: Double, autoplay: Boolean) {
        val sameVideo = _state.value.videoId == id
        if (!sameVideo) freshTried = false
        // The queue moving on (Next, or the app playing what comes after one that ended) keeps the one leaving
        // for Previous. Opening something yourself and Previous itself do not.
        val leaving = _state.value
        if (!sameVideo && !goingBack && leaving.videoId != null && (queueStep || leaving.ended)) {
            played.push(Upcoming(leaving.videoId, leaving.title, leaving.author))
        }
        gate.reset()
        savePosition()
        job?.cancel()
        queue?.cancel()
        exo.stop()
        exo.clearMediaItems()
        current = null
        // "Show the video" on: the first source plays with its picture, not sound first and the picture after.
        _state.value = PlayerState(videoId = id, title = title, author = author, positionSec = startSec, loading = true, speed = _state.value.speed, videoOn = settings().pinPlayer && soundOnly?.invoke(id) != true)
        // Nothing ticks or waits while it loads: playing starts the clock and plans the places again.
        main.removeCallbacks(tick)
        main.removeCallbacks(idleStop)
        dropMarks()
        // A loop belongs to the one it was set on.
        if (!sameVideo) loopOff()
        loadSkips(id)
        refreshSteps()

        val local = source.local(id)
        if (local != null) {
            // A copy on the phone needs no lookup. The other sources are only asked if the file fails.
            queue = null
            job = scope.launch { start(local, startSec, autoplay) }
            return
        }
        // The next source is only used if the current one fails.
        val q = source.candidates(id).produceIn(scope)
        queue = q
        job = scope.launch {
            val r = q.receiveCatching()
            val first = r.getOrNull()
            // The real reason first, like "Sign in again" or being away from the server.
            if (first == null) fail(r.exceptionOrNull()?.let { e -> explain?.invoke(e) } ?: source.noSourceText)
            else start(first, startSec, autoplay)
        }
    }

    private fun next(resumeSec: Double, why: String, cause: Throwable? = null) {
        val id = _state.value.videoId ?: return
        // The rest of an old lookup has old links too. Start a new lookup instead.
        val old = PlayerRules.linkOld(android.os.SystemClock.elapsedRealtime(), linkAt, current?.via.orEmpty(), FRESH_LOOKUP_MS)
        if (old) { queue?.cancel(); queue = null }
        val q = queue ?: source.candidates(id).produceIn(scope).also { queue = it }
        // A paused video stays paused when its source changes.
        val play = exo.playWhenReady
        _state.update { it.copy(loading = true, buffering = false) }
        job?.cancel()
        job = scope.launch {
            val r = q.receiveCatching()
            val n = r.getOrNull()
            // Every link of this lookup failed. Links go old, so one new lookup is tried before the error shows.
            if (n == null && !freshTried) {
                freshTried = true
                queue = null
                val f = source.candidates(id).produceIn(scope).also { queue = it }
                val again = f.receiveCatching().getOrNull()
                if (again != null) { start(again, resumeSec, play); return@launch }
            }
            if (n == null) fail(
                r.exceptionOrNull()?.let { e -> explain?.invoke(e) }
                    ?: explain?.invoke(PlaybackFailed(why, source.allFailedText(why), cause))
                    ?: source.allFailedText(why),
            )
            else start(n, resumeSec, play)
        }
    }

    /** Every source failed while playing. [why] is the player's own code name. */
    class PlaybackFailed(val why: String, message: String, cause: Throwable? = null) : Exception(message, cause)

    private fun start(s: Streams, startSec: Double, autoplay: Boolean) {
        dropAhead()
        current = s
        linkAt = android.os.SystemClock.elapsedRealtime()
        val st = _state.value
        val useVideo = st.videoOn && s.hasPicture
        applySpeed(st.videoId)
        setWakeFor(s)
        exo.setMediaSource(sourceFor(s, st.videoId.orEmpty(), st.title, st.author, useVideo), (startSec * 1000).toLong())
        exo.prepare()
        exo.playWhenReady = autoplay
        _state.update { it.copy(loading = false, error = null, canWatch = s.hasPicture || s.via == "saved", via = s.via, videoOn = useVideo) }
    }

    /** One item for the player's list. Each has its own connection settings, so two can sit in the list at once. */
    private fun sourceFor(s: Streams, id: String, title: String, author: String, useVideo: Boolean): MediaSource {
        // No file with both: the picture-only file and the sound file play together.
        val merged = useVideo && s.videoUrl == null && s.pictureUrl != null
        val url = if (useVideo && !merged) s.videoUrl!! else s.audioUrl
        val data = source.dataSource(url, s)
        // A private item shows as "Private" on the notification and the lock screen, with no picture.
        val hide = privateItem(id)
        val art = if (hide) null else artworkFor?.invoke(id)?.takeIf { it.startsWith("http") || it.startsWith("file") || it.startsWith("content") }
        val item = MediaItem.Builder()
            .setUri(url)
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(PrivateRules.outsideTitle(title, hide))
                    .setArtist(if (hide) "" else author)
                    .apply { art?.let { setArtworkUri(Uri.parse(it)) } }
                    .build(),
            )
            .build()
        if (!merged) return factory(data).createMediaSource(item)
        val f = ProgressiveMediaSource.Factory(data).also { if (source.refusalIsFinal) it.setLoadErrorHandlingPolicy(noRetryOnRefusal) }
        // The sound comes first, so the notification shows its title and picture.
        return MergingMediaSource(f.createMediaSource(item), f.createMediaSource(MediaItem.fromUri(s.pictureUrl!!)))
    }

    /** Finds what plays next and puts it in the player's list behind this one. */
    private fun loadAhead() {
        if (ahead != null || aheadJob?.isActive == true) return
        if (!PlayerRules.mayQueueAhead(looping, sleepAt.value) || exo.mediaItemCount != 1) return
        // Text is picked: nothing waits in the player's list, so it cannot go on by itself under your finger.
        if (ReadingHold.held.value) return
        val cur = _state.value.videoId ?: return
        val n = upNext?.invoke(cur) ?: return
        val key = "$cur>${n.id}"
        if (aheadKey == key) return
        aheadKey = key
        aheadJob = scope.launch {
            val s = source.local(n.id)
                ?: runCatching { source.candidates(n.id).firstOrNull() }.getOrNull()
                ?: return@launch
            // The one playing or the list changed while it was looked up.
            if (_state.value.videoId != cur || exo.mediaItemCount != 1 || looping || ReadingHold.held.value) return@launch
            val useVideo = _state.value.videoOn && s.hasPicture && soundOnly?.invoke(n.id) != true
            exo.addMediaSource(sourceFor(s, n.id, n.title, n.author, useVideo))
            ahead = Ahead(n, s, useVideo)
            // The next one comes over the network: keep the Wi-Fi awake for it while this one plays from the phone.
            if (!isLocal(s)) exo.setWakeMode(C.WAKE_MODE_NETWORK)
        }
    }

    /** Takes the waiting one out of the player's list. */
    private fun dropAhead() {
        aheadJob?.cancel()
        aheadJob = null
        aheadKey = null
        if (ahead != null && exo.mediaItemCount > 1) exo.removeMediaItems(exo.currentMediaItemIndex + 1, exo.mediaItemCount)
        ahead = null
    }

    /** The queue changed. If the waiting one is no longer next, it goes, and the right one is found later. */
    fun queueChanged() {
        val cur = _state.value.videoId
        val nextId = cur?.let { upNext?.invoke(it)?.id }
        if (ahead?.next?.id != nextId || (ahead == null && aheadKey != null)) dropAhead()
        refreshSteps()
        // Near the end already: the right one is looked up now, not at the next planned place.
        armMarks()
    }

    private fun fail(message: String) {
        _state.update { it.copy(loading = false, buffering = false, playing = false, error = message) }
    }

    /** Switch between listening and watching without losing the spot. */
    fun setVideo(on: Boolean) {
        val s = current ?: return
        if (on && !s.hasPicture) {
            // This source has sound only. Look for one with a picture; the sound plays on meanwhile.
            findPicture()
            return
        }
        _state.update { it.copy(videoOn = on) }
        start(s, exo.currentPosition / 1000.0, exo.playWhenReady)
    }

    /**
     * Asks the other sources, one by one, for one with a picture. The first that has one takes over at the same
     * spot. If none has one, playback stays as it was and [PlayerState.noPicture] says so.
     */
    private fun findPicture() {
        val id = _state.value.videoId ?: return
        _state.update { it.copy(videoOn = true, loading = true) }
        job?.cancel()
        job = scope.launch {
            // What is left of this lookup first, then one fresh lookup, since an earlier source may have a picture now.
            val tries = listOfNotNull(queue, source.candidates(id).produceIn(scope))
            for (q in tries) {
                while (true) {
                    val n = q.receiveCatching().getOrNull() ?: break
                    if (n.hasPicture) {
                        queue = q
                        start(n, exo.currentPosition / 1000.0, exo.playWhenReady)
                        return@launch
                    }
                }
            }
            tries.forEach { it.cancel() }
            queue = null
            _state.update { it.copy(videoOn = false, loading = false, noPicture = true) }
        }
    }

    fun connectService(context: Context) {
        if (controllerFuture != null) return
        runCatching {
            val token = SessionToken(context, ComponentName(context, serviceClass))
            controllerFuture = MediaController.Builder(context.applicationContext, token).buildAsync()
        }
    }

    // ---------- controls ----------

    fun play() {
        // An error shows: play means try again, like Reload. The old links are dead.
        if (_state.value.error != null) { retry(); return }
        if (_state.value.ended) exo.seekTo(0)
        exo.play()
        refreshIfOld()
    }

    fun pause() = exo.pause()

    /** Play or pause. After an error the player may still count as "playing", so it would pause; it tries again instead. */
    fun toggle() = if (_state.value.error == null && (exo.isPlaying || exo.playWhenReady)) pause() else play()

    fun seekTo(sec: Double) {
        val s = sec.coerceAtLeast(0.0)
        exo.seekTo((s * 1000).toLong())
        _state.update { it.copy(positionSec = s) }
    }

    fun skip(deltaSec: Double) = seekTo(exo.currentPosition / 1000.0 + deltaSec)

    /**
     * True while the speed playing now is a short-lived one, like 2x while the picture is held down. [onSpeed] is
     * not called for it, so an app that keeps a speed (per course, per video) never keeps a hold's speed.
     */
    var speedIsTemporary = false
        private set

    /**
     * Plays at [speed]. [keep] false marks it as temporary (see [speedIsTemporary]): [onSpeed] is not told, and
     * the next plain [setSpeed] (keep true, the default) ends it. Use it for a speed that lasts only while a
     * finger is down, and always set the old speed back after.
     */
    fun setSpeed(speed: Float, keep: Boolean = true) {
        speedIsTemporary = !keep
        exo.setPlaybackSpeed(speed)
    }

    // ---------- sleep timer and loop ----------

    /** When the sleep timer pauses: a time in ms, [SLEEP_AT_END] for the end of this one, or 0 when it is off. */
    val sleepAt = MutableStateFlow(0L)

    /** What the sleep timer was set to: minutes, [SLEEP_AT_END], or 0 when it is off. For the chip that shows it. */
    val sleepMinutes = MutableStateFlow(0)
    private val sleepNow = Runnable { sleepAt.value = 0L; sleepMinutes.value = 0; exo.pause() }

    /** Pauses after [minutes]. [SLEEP_AT_END] stops at the end of this one, so the queue does not go on. 0 turns it off. */
    fun setSleep(minutes: Int) {
        main.removeCallbacks(sleepNow)
        sleepAt.value = PlayerRules.sleepDeadline(minutes, System.currentTimeMillis())
        sleepMinutes.value = if (sleepAt.value == 0L) 0 else minutes
        if (minutes > 0) main.postDelayed(sleepNow, minutes * 60_000L)
        // Stop at the end of this one: nothing may wait behind it.
        if (minutes == SLEEP_AT_END) dropAhead()
        // Turned off near the end: the next one may wait behind this one again.
        armMarks()
    }

    /** True one time when it ended with the timer set to its end: nothing more plays. */
    fun sleepAtEndHit(): Boolean {
        if (sleepAt.value != SLEEP_AT_END.toLong()) return false
        sleepAt.value = 0L
        sleepMinutes.value = 0
        return true
    }

    /** Plays this one again and again. A new one turns it off. */
    val loop = MutableStateFlow(false)

    /** A part that plays again and again, from its start to its end. A new one turns it off. */
    val abLoop = MutableStateFlow<LoopRange?>(null)

    /** The start of a part to loop, set before its end is. */
    val loopStart = MutableStateFlow<Double?>(null)

    /** True while the whole thing or a part of it loops. */
    val looping: Boolean get() = loop.value || abLoop.value != null

    fun setLoop(on: Boolean) {
        loop.value = on
        if (on) { abLoop.value = null; loopStart.value = null; dropAhead() }
        exo.repeatMode = if (on) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        armMarks()
    }

    /** Marks where the part to loop starts. The part loops once its end is set. */
    fun markLoopStart(sec: Double = exo.currentPosition / 1000.0) {
        loopStart.value = sec.coerceAtLeast(0.0)
    }

    /** Marks where the part ends and starts looping it. Gives back false when the part is too short. */
    fun markLoopEnd(sec: Double = exo.currentPosition / 1000.0): Boolean {
        val a = loopStart.value ?: return false
        val r = PlayerRules.loopRange(a, sec) ?: return false
        setLoopRange(r)
        return true
    }

    /** Loops [range], or stops looping a part when it is null. */
    fun setLoopRange(range: LoopRange?) {
        abLoop.value = range
        setOffload(range == null)
        loopStart.value = null
        if (range != null) {
            loop.value = false
            exo.repeatMode = Player.REPEAT_MODE_OFF
            dropAhead()
            if (exo.currentPosition / 1000.0 !in range.start..range.end) seekTo(range.start)
        }
        // The end of the part is a planned place, so the player wakes the app only there.
        armMarks()
    }

    /** No loop of any kind. */
    fun loopOff() {
        if (loop.value) setLoop(false)
        abLoop.value = null
        loopStart.value = null
        setOffload(true)
        armMarks()
    }

    fun stop() {
        savePosition()
        dropAhead()
        job?.cancel()
        queue?.cancel()
        queue = null
        exo.stop()
        exo.clearMediaItems()
        main.removeCallbacks(tick)
        main.removeCallbacks(idleStop)
        dropMarks()
        _state.value = PlayerState(speed = _state.value.speed)
        _locked.value = false
        // Stopped: a later Previous does not reach back into what played before.
        played.clear()
        gate.reset()
        refreshSteps()
    }

    companion object {
        /**
         * While playing, the place is written this often. Pause, stop, a new one and leaving the
         * app write it at once. More often rewrote the whole library file and redrew every list for nothing.
         */
        const val SAVE_EVERY_MS = 45_000L
        /** How long before the end the next one is looked up. */
        const val AHEAD_SEC = 45.0
        /** Pressing play after this long gets new links first. YouTube links last about six hours. */
        const val OLD_LINK_MS = 2L * 60 * 60 * 1000
        /** A failure after this long gets a new lookup, not the rest of the old one. */
        const val FRESH_LOOKUP_MS = 20L * 60 * 1000
        const val SLEEP_AT_END = PlayerRules.SLEEP_AT_END
        /** Where Skip quiet parts is kept, in the player's own small settings file. */
        private const val KEY_SKIP_SILENCE = "skip_silence"
    }
}
