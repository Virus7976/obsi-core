package app.obsi.core.speech

import android.content.ComponentName
import app.obsi.core.WorkNotice
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.media.MediaPlayer
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import app.obsi.core.data.TimeCount
import app.obsi.core.lock.PrivateRules
import app.obsi.core.player.AdvanceGate
import app.obsi.core.player.ReadingHold
import app.obsi.core.player.StepHistory

/** Something to read out loud: an article, a note. [paras] are the paragraphs as the page shows them. */
data class ListenDoc(
    val id: String,
    val title: String,
    val source: String,
    val paras: List<String>,
    val locale: String = "en-US",
    /** What kind of text each part is (heading, caption, footnote number), so it can be skipped. */
    val marks: List<ListenMark> = emptyList(),
    /** The first word number of each paragraph, so the app can save the place you listened to. */
    val firstWords: List<Int> = emptyList(),
)

/** What the player bar and the listen sheet show. */
data class ListenUi(
    val active: Boolean = false,
    /** Read to the end, with nothing after it. */
    val ended: Boolean = false,
    val playing: Boolean = false,
    val loading: Boolean = false,
    val docId: String = "",
    val title: String = "",
    val source: String = "",
    /** The paragraph being read. It changes with each sentence, never with each word. */
    val para: Int = -1,
    /** Always null now. The word being read is in [ReadAloud.follow], which only a page on screen collects. */
    val word: IntRange? = null,
    val line: Int = 0,
    val lines: Int = 0,
    val minutesLeft: Int = 0,
    val speed: Float = 1f,
    val voice: SpeakerVoice? = null,
    val error: String? = null,
    /**
     * The online voice that stopped answering. Reading goes on with the phone's voice, and the online
     * voice is tried again at [retryAt] (wall clock, ms). When it answers, reading switches back to it.
     */
    val waitingFor: SpeakerVoice? = null,
    val retryAt: Long = 0L,
    /** 0 = off, [SLEEP_END] = at the end of this one, [SLEEP_CHAPTER] = at the end of the chapter, else minutes. */
    val sleepMinutes: Int = 0,
    val sleepLeft: Long = 0L,
)

/** The word being read: in paragraph [para] of document [docId], as character offsets in that paragraph. */
data class ListenWord(val docId: String = "", val para: Int = -1, val word: IntRange? = null)

/** How much of one document's audio is kept on the phone for [voiceId]. */
data class KeepState(
    val docId: String,
    val voiceId: String = "",
    val done: Int = 0,
    val total: Int = 0,
    val running: Boolean = false,
    val error: String? = null,
) {
    val complete get() = total > 0 && done >= total
    val partly get() = done in 1 until total
}

const val SLEEP_END = -1
/** The sleep timer stops reading where the next chapter starts. */
const val SLEEP_CHAPTER = -2

/**
 * Read aloud for every Obsi app. One ExoPlayer plays every voice, so speed, seeking, the lock screen,
 * headphone buttons and the notification work the same way for all of them.
 *
 * The text is cut into pieces of whole sentences. Each piece is spoken into a short file just before it
 * plays (the player asks for the next one while the current one plays) and kept in a cache. A document
 * can be kept on the phone for good with [keep], so an online voice plays later with no internet.
 */
@OptIn(UnstableApi::class)
class ReadAloud private constructor(private val app: Context) {
    private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true }
    val prefs = ListenPrefs(app)
    val phone = PhoneVoices(app)

    private val cacheDir = File(app.cacheDir, "listen").apply { mkdirs() }
    /** The lock screen pictures. Their own folder, so trimming the audio cache never takes one away. */
    private val coverDir = File(app.cacheDir, "listen-art")
    private val keptRoot = File(app.filesDir, "listen/kept").apply { mkdirs() }

    /** One piece of text in the playlist. [offset] is where it starts in paragraph [para]. */
    private data class Line(val doc: String, val para: Int, val offset: Int, val text: String)

    @Volatile private var doc: ListenDoc? = null
    @Volatile private var lines: List<Line> = emptyList()
    /** Where each line starts, in letters from the top of what is read. The last entry is the total. */
    @Volatile private var lineStarts: IntArray = IntArray(1)

    /**
     * The player holds only a window of sentences, not the whole document: one item per sentence for a whole
     * Bible ran the phone out of memory. [base] is the sentence of the player's first item. The window moves
     * on as reading goes on, and a jump outside it loads a new one.
     */
    private var base = 0
    private var itemMeta: MediaMetadata = MediaMetadata.EMPTY
    private var itemDoc = 0

    /** The sentence playing now, or -1. */
    private val cur: Int get() = if (player.mediaItemCount == 0) -1 else base + player.currentMediaItemIndex

    private fun item(i: Int) = MediaItem.Builder().setUri(Uri.parse("listen://line/$itemDoc/$i")).setMediaId("$i").setMediaMetadata(itemMeta).build()

    /** Gives the player the sentences around [line], and starts at it. */
    private fun loadWindow(line: Int, posMs: Long = 0L) {
        val w = ListenWindow.around(line, lines.size)
        base = w.first
        player.setMediaItems(w.map(::item), line - base, posMs)
    }

    /** Goes to sentence [line]: inside the window by a seek, outside it with a new window. */
    private fun seekLine(line: Int, posMs: Long = 0L) {
        if (line < 0 || line >= lines.size) return
        if (line >= base && line < base + player.mediaItemCount) player.seekTo(line - base, posMs)
        else { loadWindow(line, posMs); if (player.playbackState == Player.STATE_IDLE) player.prepare() }
    }

    /** Keeps sentences ready ahead of the voice, and lets go of the ones well behind it. */
    private fun slideWindow() {
        val n = player.mediaItemCount
        if (n == 0) return
        val at = player.currentMediaItemIndex
        ListenWindow.more(base, n, at, lines.size)?.let { player.addMediaItems(it.map(::item)) }
        val k = ListenWindow.drop(at)
        if (k > 0) {
            player.removeMediaItems(0, k)
            base += k
        }
    }
    @Volatile private var lineVoice: SpeakerVoice? = null
    private val words = ConcurrentHashMap<Int, List<WordTime>>()

    private val _ui = MutableStateFlow(ListenUi(speed = prefs.speed))
    val ui: StateFlow<ListenUi> = _ui.asStateFlow()

    private val _follow = MutableStateFlow(ListenWord())
    /**
     * The word being read, for lighting it on the page. Collect it only while the page is on screen: while
     * something collects it, the screen is on and the voice plays, the voice's place is checked at each word.
     * With nobody collecting, nothing is checked at all; [ui] still moves on with each sentence.
     */
    val follow: StateFlow<ListenWord> = _follow.asStateFlow()

    /** How many collect [follow] now, and whether the screen is on. The word is only followed with both. */
    @Volatile private var watchers = 0
    @Volatile private var screenOn = true

    /** Your place, for [onPlace]: told at a new sentence at most once each 30 s, and always on pause and stop. */
    private val place = PlaceGate()

    private val _voices = MutableStateFlow<List<SpeakerVoice>>(emptyList())
    /** Every voice that can be picked now: the phone's, then Microsoft's when a key is set. */
    val voices: StateFlow<List<SpeakerVoice>> = _voices.asStateFlow()
    private val _voicesError = MutableStateFlow<String?>(null)
    val voicesError: StateFlow<String?> = _voicesError.asStateFlow()
    private val _serviceErrors = MutableStateFlow<Map<VoiceKind, String>>(emptyMap())
    /** What went wrong loading each paid service's voices, like a wrong key. */
    val serviceErrors: StateFlow<Map<VoiceKind, String>> = _serviceErrors.asStateFlow()

    private val _keeps = MutableStateFlow<Map<String, KeepState>>(emptyMap())
    /** Offline audio, by document id. */
    val keeps: StateFlow<Map<String, KeepState>> = _keeps.asStateFlow()

    val player: ExoPlayer = ExoPlayer.Builder(app)
        .setMediaSourceFactory(DefaultMediaSourceFactory(LineSourceFactory()))
        .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), true)
        .setHandleAudioBecomingNoisy(true)
        // Set again for each document in startWith: the Wi-Fi lock only for a voice that streams.
        .setWakeMode(C.WAKE_MODE_LOCAL)
        .build()

    private var controller: com.google.common.util.concurrent.ListenableFuture<MediaController>? = null
    private var ticker: Job? = null
    private var sleepJob: Job? = null

    /** Opens a document in the app, from the notification. Each app sets it. */
    var opener: ((docId: String) -> Unit)? = null

    init {
        player.setPlaybackSpeed(prefs.speed)
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                // Paused, stopped or at the end (not a wait for the next sentence): your place is told first,
                // so an app that saves on pause saves the latest one.
                if (!isPlaying && (!player.playWhenReady || player.playbackState != Player.STATE_BUFFERING)) flushPlace()
                _ui.update { it.copy(playing = isPlaying, ended = if (isPlaying) false else it.ended) }
                followCheck()
                // Listening counts in Stats with the screen off too. Once only, with the reader open as well.
                if (isPlaying) TimeCount.begin(app, COUNT_KEY, outsideTitle(doc?.id, doc?.title.orEmpty())) else TimeCount.end(COUNT_KEY)
            }

            override fun onPlaybackStateChanged(state: Int) {
                _ui.update { it.copy(loading = state == Player.STATE_BUFFERING) }
                if (state == Player.STATE_ENDED) onEnded()
                tick()
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                // The online voice is back: switch to it between two sentences, not in the middle of one.
                if (backReady) { backReady = false; switchBack(); return }
                // After this callback, not inside it: the list changes while the player tells about the last change.
                main.launch(Dispatchers.Main) { slideWindow() }
                tick(); makeAhead()
            }

            override fun onPlayerError(error: PlaybackException) = onError(error)
        })
        // The word is followed only while a page on screen collects it.
        main.launch { _follow.subscriptionCount.collect { watchers = it; followCheck() } }
        // And never with the screen off: a page left open under the lock screen still collects it.
        runCatching {
            screenOn = (app.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).isInteractive
            val f = android.content.IntentFilter().apply {
                addAction(android.content.Intent.ACTION_SCREEN_ON)
                addAction(android.content.Intent.ACTION_SCREEN_OFF)
            }
            androidx.core.content.ContextCompat.registerReceiver(app, object : android.content.BroadcastReceiver() {
                override fun onReceive(c: Context, i: android.content.Intent) {
                    screenOn = i.action == android.content.Intent.ACTION_SCREEN_ON
                    followCheck()
                }
            }, f, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        }
        refreshVoices()
        // When the phone gets a network again, try the online voice at once instead of waiting.
        runCatching {
            (app.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager)
                .registerDefaultNetworkCallback(object : android.net.ConnectivityManager.NetworkCallback() {
                    // "Validated": the phone checked that the internet really works. Before that, a try fails.
                    private var online = false
                    override fun onCapabilitiesChanged(network: android.net.Network, caps: android.net.NetworkCapabilities) {
                        val now = caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                        if (now && !online) main.launch { netBackAt = System.currentTimeMillis(); if (wanted != null) scheduleRetry(NET_SETTLE) }
                        online = now
                    }
                    override fun onLost(network: android.net.Network) { online = false }
                })
        }
    }

    // ---------- back to the online voice ----------

    /** The online voice that stopped answering, while the phone's voice reads instead. */
    @Volatile private var wanted: SpeakerVoice? = null
    @Volatile private var backReady = false
    private var retryJob: Job? = null
    private var tries = 0
    /** When the internet last came back. Its first seconds are often shaky, so tries come close together then. */
    @Volatile private var netBackAt = 0L

    private fun waitFor(v: SpeakerVoice) {
        wanted = v
        tries = 0
        scheduleRetry(RETRY_STEPS.first())
    }

    /** Stops waiting for the online voice: you picked a voice, stopped, or it is back. */
    private fun clearWait() {
        wanted = null
        backReady = false
        retryJob?.cancel()
        _ui.update { it.copy(waitingFor = null, retryAt = 0L) }
    }

    /** Tries the online voice again now (the Try now button, or the network came back). */
    fun retrySoon() { if (wanted != null) scheduleRetry(1_500L) }

    private fun scheduleRetry(wait: Long) {
        val w = wanted ?: return
        retryJob?.cancel()
        _ui.update { it.copy(waitingFor = w, retryAt = System.currentTimeMillis() + wait) }
        retryJob = main.launch {
            delay(wait)
            _ui.update { it.copy(retryAt = 0L) }
            // The test is real work: the next sentence is made in the online voice, so it is ready to play.
            val line = cur.let { c -> lines.getOrNull(c + 1) ?: lines.getOrNull(c) }
            val ok = line != null && withContext(Dispatchers.IO) {
                // Connections kept from before the drop are dead: start fresh ones.
                runCatching { EdgeVoices.dropConnections(); MicrosoftVoices.dropConnections(); dropCloudConnections() }
                runCatching { audio(line.doc, line.text, w) }.onFailure { android.util.Log.w("ReadAloud", "Online voice still not answering", it) }.isSuccess
            }
            if (wanted?.id != w.id) return@launch
            if (!ok) {
                if (System.currentTimeMillis() - netBackAt < 30_000) { scheduleRetry(NET_SETTLE); return@launch }
                tries++; scheduleRetry(RETRY_STEPS[tries.coerceAtMost(RETRY_STEPS.lastIndex)]); return@launch
            }
            if (player.isPlaying) backReady = true else switchBack()
        }
    }

    private fun switchBack() {
        val w = wanted ?: return
        val d = doc ?: return
        val i = cur.coerceAtLeast(0)
        val l = lines.getOrNull(i)
        val play = player.playWhenReady
        clearWait()
        if (l == null || l.para < 0) start(d, paraAt(i), w, play = play)
        else start(d, l.para, w, play = play, fromChar = l.offset)
    }

    // ---------- voices ----------

    /** Loads the voice lists again: after a Microsoft key is added, or new phone voices are downloaded. */
    fun refreshVoices() {
        io.launch {
            val phoneList = runCatching { phone.voices() }.getOrDefault(emptyList())
            var ms = emptyList<SpeakerVoice>()
            var err: String? = null
            if (prefs.msKey.isNotBlank() && prefs.msRegion.isNotBlank()) {
                ms = runCatching { MicrosoftVoices.voices(prefs.msKey, prefs.msRegion) }
                    .onFailure { err = it.message }.getOrDefault(prefs.msVoicesCache())
                if (ms.isNotEmpty()) prefs.saveMsVoices(ms)
            }
            // Edge voices: free, no key. The list is kept, so it shows with no internet too.
            val edge = runCatching { EdgeVoices.voices() }.onSuccess { if (it.isNotEmpty()) prefs.saveEdgeVoices(it) }
                .getOrElse { prefs.edgeVoicesCache() }
            val errors = HashMap<VoiceKind, String>()
            err?.let { errors[VoiceKind.MICROSOFT] = it }
            fun cloud(kind: VoiceKind, key: String, load: () -> List<SpeakerVoice>): List<SpeakerVoice> {
                if (key.isBlank()) return emptyList()
                return runCatching(load).onSuccess { if (it.isNotEmpty()) prefs.saveCache(kind, it) }
                    .onFailure { errors[kind] = it.message ?: "Could not load the voices." }
                    .getOrElse { prefs.cache(kind) }
            }
            val eleven = cloud(VoiceKind.ELEVENLABS, prefs.elevenKey) { ElevenVoices.voices(prefs.elevenKey) }
            val google = cloud(VoiceKind.GOOGLE_CLOUD, prefs.googleKey) { GoogleVoices.voices(prefs.googleKey) }
            _voices.value = phoneList + edge + ms + eleven + google
            _voicesError.value = err
            _serviceErrors.value = errors
            _ui.update { it.copy(voice = it.voice ?: pickVoice(doc?.locale ?: "en-US", doc?.id)) }
        }
    }

    /** The voice to read [locale] text with: the one picked, else the phone's best offline voice. */
    fun pickVoice(locale: String, docId: String? = null): SpeakerVoice? {
        // Each book or article keeps the voice you last used for it.
        val own = docId?.let { prefs.docVoice(it) }.orEmpty()
        if (own.isNotBlank()) _voices.value.firstOrNull { it.id == own }?.let { v ->
            if (!v.kind.premium || prefs.hasKey(v.kind)) return v
        }
        return resolve(prefs.lastVoiceId.ifBlank { prefs.voiceId }, locale)
    }

    /** The default voice, from Settings. */
    fun defaultVoice(locale: String): SpeakerVoice? = resolve(prefs.voiceId, locale)

    /** The voice audio is saved with: the default, or the last one used, as set in Settings. */
    fun keepVoice(locale: String, docId: String? = null): SpeakerVoice? = if (prefs.saveWithLast) pickVoice(locale, docId) else defaultVoice(locale)

    private fun resolve(id: String, locale: String): SpeakerVoice? {
        val all = _voices.value
        val lang = locale.substringBefore('-').lowercase()
        val chosen = all.firstOrNull { it.id == id }
        if (chosen != null && (!chosen.kind.premium || prefs.hasKey(chosen.kind))) return chosen
        // Nothing picked yet: a natural Edge voice, like Readest. With no internet it falls back to the phone.
        val edge = all.filter { it.kind == VoiceKind.EDGE && it.language == lang }
        val best = edge.firstOrNull { it.id == "edge:en-US-EmmaMultilingualNeural" && lang == "en" }
            ?: edge.firstOrNull { it.locale.equals(locale, true) && it.note.contains("Multilingual") }
            ?: edge.firstOrNull { it.locale.equals(locale, true) } ?: edge.firstOrNull()
        if (id.isBlank() && best != null) return best
        return all.firstOrNull { it.kind == VoiceKind.PHONE && it.language == lang }
            ?: all.firstOrNull { it.kind == VoiceKind.PHONE }
            ?: SpeakerVoice("phone:", "Phone voice", locale)
    }

    /** Sets the default voice (Settings). It is also the voice used from now on. */
    fun setDefaultVoice(v: SpeakerVoice) {
        prefs.voiceId = v.id
        setVoice(v)
    }

    /** Changes the voice while listening. It becomes the last voice used. */
    fun setVoice(v: SpeakerVoice) {
        clearWait()
        prefs.lastVoiceId = v.id
        val d = doc
        d?.let { prefs.setDocVoice(it.id, v.id) }
        val at = _ui.value.line
        _ui.update { it.copy(voice = v) }
        if (d != null && _ui.value.active) start(d, paraAt(at), v, play = player.playWhenReady)
        d?.let { refreshKeep(it) }
    }

    private var sample: MediaPlayer? = null

    /** Says a short sample in [v]. Online voices need the internet for this. */
    fun preview(v: SpeakerVoice, text: String = "You dance, or you don't dance. Here is how I sound.") {
        stopPreview()
        when (v.kind) {
            VoiceKind.PHONE, VoiceKind.PHONE_ONLINE -> phone.preview(v.id.removePrefix("phone:"), text)
            else -> io.launch {
                val f = File(cacheDir, "sample-${sha1(v.id)}.mp3")
                runCatching {
                    if (!f.exists()) {
                        // A free sample on the web is used when there is one, so hearing a voice costs nothing.
                        if (v.sample.startsWith("https://")) {
                            val r = okhttp3.OkHttpClient().newCall(okhttp3.Request.Builder().url(v.sample).build()).execute()
                            r.use { if (!it.isSuccessful) throw IOException("No sample."); f.outputStream().use { o -> it.body!!.byteStream().copyTo(o) } }
                        } else make(text, v, f)
                    }
                    withContext(Dispatchers.Main) {
                        sample = MediaPlayer().apply { setDataSource(f.path); setOnPreparedListener { it.start() }; prepareAsync() }
                    }
                }.onFailure { e -> _ui.update { it.copy(error = e.message ?: "The sample did not play.") } }
            }
        }
    }

    fun stopPreview() {
        phone.stopPreview()
        sample?.let { runCatching { it.stop() }; it.release() }
        sample = null
    }

    // ---------- playing ----------

    /** Reads [d] from paragraph [fromPara]. If [d] is already playing, it jumps there instead. */
    /**
     * Reads [d] from paragraph [fromPara] (and character [fromChar] in it). [inQueue]: it is played from the
     * app's queue, so its title is said first when the person asked for that.
     */
    fun play(d: ListenDoc, fromPara: Int = 0, fromChar: Int = 0, inQueue: Boolean = false) {
        val voice = pickVoice(d.locale, d.id) ?: return
        // The first time a book is read aloud, it keeps that voice. A phone voice here is often only a
        // stand-in while the online voices load, so only a voice you pick yourself makes a book keep it.
        if (prefs.docVoice(d.id).isBlank() && voice.kind != VoiceKind.PHONE) prefs.setDocVoice(d.id, voice.id)
        // Still waiting for the online voice: go on with the phone's voice, and the wait goes on too.
        if (wanted?.id == voice.id && _ui.value.active && doc?.id == d.id) {
            if (fromChar > 0 || fromPara != _ui.value.para) lineVoice?.let { start(d, fromPara, it, play = true, fromChar = fromChar) }
            else if (!player.playWhenReady) player.play()
            return
        }
        clearWait()
        if (fromChar > 0) { start(d, fromPara, voice, play = true, fromChar = fromChar); return }
        if (inQueue && !(_ui.value.active && doc?.id == d.id)) { start(d, fromPara, voice, play = true, announce = prefs.sayTitle); return }
        if (_ui.value.active && doc?.id == d.id && doc?.paras == d.paras && lineVoice?.id == voice.id) {
            seekToPara(fromPara)
            if (!player.playWhenReady) player.play()
            return
        }
        start(d, fromPara, voice, play = true)
    }

    /** Counts starts, so a start still cutting its book in the background gives way to a newer one, or to Stop. */
    private var startGen = 0

    /**
     * Starts reading [d]. Its sentence pieces come from the cache when they are there (a voice change, a
     * fallback to the phone's voice, a jump). Otherwise they are cut on another thread first: for a whole
     * Bible, cutting took seconds on the screen's thread.
     */
    private fun start(d: ListenDoc, fromPara: Int, picked: SpeakerVoice, play: Boolean, fromChar: Int = 0, announce: Boolean = false) {
        val gen = ++startGen
        // The lock screen picture is drawn once into a file, off the screen's thread, then only its address is passed on.
        if (coverMade(d)) cached(d)?.let { startWith(it, d, fromPara, picked, play, fromChar, announce); return }
        _ui.update { it.copy(loading = true, error = null) }
        main.launch {
            val whole = withContext(Dispatchers.Default) { makeCover(d); cut(d) }
            if (gen != startGen) return@launch
            startWith(whole, d, fromPara, picked, play, fromChar, announce)
        }
    }

    private fun startWith(whole: List<Line>, d: ListenDoc, fromPara: Int, picked: SpeakerVoice, play: Boolean, fromChar: Int, announce: Boolean) {
        // Saved audio comes first: when this one was saved in another voice and the picked online voice
        // has nothing on the phone here, read with the saved voice and need no internet.
        val voice = run {
            if (!picked.online) return@run picked
            val first = whole.firstOrNull { it.para >= fromPara } ?: return@run picked
            if (hasAudio(d.id, first.text, picked)) return@run picked
            val savedId = _keeps.value[d.id]?.voiceId?.ifBlank { null } ?: keepVoice(d.locale, d.id)?.id
            _voices.value.firstOrNull { it.id == savedId && it.id != picked.id }?.takeIf { hasAudio(d.id, first.text, it) } ?: picked
        }
        // Saved audio is kept per piece. Cutting a saved piece makes new text that only the internet can voice,
        // so with saved audio, reading starts at the start of that piece instead.
        val held = voice.online && whole.firstOrNull { it.para == fromPara && fromChar >= it.offset && fromChar < it.offset + it.text.length }
            ?.let { hasAudio(d.id, it.text, voice) } == true
        val body = if (held) whole else splitAt(whole, fromPara, fromChar)
        if (body.isEmpty()) { _ui.update { it.copy(error = "There is nothing to read here.", loading = false) }; return }
        // Starting in a skipped part (the sources at the end) reads the last part before it, never the top.
        val at = body.indexOfFirst { it.para > fromPara || (it.para == fromPara && it.offset + it.text.length > fromChar) }.let { if (it < 0) body.lastIndex else it }
        // The title goes just before where reading starts, so you hear where one article ends and the next begins.
        // It is in no paragraph (-1), so nothing on the page lights up for it.
        val title = spokenTitle(d)
        // With saved audio and no saved title, the title is left out: asking the internet for it would drop to the phone voice.
        val sayIt = announce && title.isNotBlank() &&
            (!voice.online || hasAudio(d.id, title, voice) || body.getOrNull(at)?.let { hasAudio(d.id, it.text, voice) } != true)
        val pieces = if (sayIt) body.take(at) + Line(d.id, -1, 0, title) + body.drop(at) else body
        // Another document now (the queue moved on): the place in the last one is told before it goes.
        if (doc?.id != d.id) flushPlace()
        doc = d
        lines = pieces
        lineStarts = IntArray(pieces.size + 1).also { a -> pieces.forEachIndexed { i, l -> a[i + 1] = a[i] + l.text.length } }
        lineVoice = voice
        words.clear()
        chapters = ListenSkip.chapterStarts(d)
        sleptHere = false
        // Every sentence item shares this one metadata, so moving to the next sentence changes nothing the
        // notification shows. The picture is a file's address: no picture bytes ride along with each item.
        // A private one says "Private", with no picture: the notification shows outside the app.
        val hide = privateDoc(d.id)
        val shownTitle = outsideTitle(d.id, d.title)
        val meta = MediaMetadata.Builder()
            .setTitle(shownTitle).setDisplayTitle(shownTitle)
            .setArtist(listOf(if (hide) "" else d.source, voice.name).filter { it.isNotBlank() }.joinToString(" · "))
            .apply { if (!hide && coverMade(d)) setArtworkUri(Uri.fromFile(coverFile(d))) }
            .build()
        itemMeta = meta
        // The Wi-Fi lock is only for a voice that streams. A phone voice, or audio saved for this voice, needs no network.
        val saved = _keeps.value[d.id]?.let { it.complete && it.voiceId == voice.id } == true
        player.setWakeMode(if (ListenFollow.streams(voice.online, saved)) C.WAKE_MODE_NETWORK else C.WAKE_MODE_LOCAL)
        itemDoc = d.id.hashCode()
        val first = at
        loadWindow(first)
        player.setPlaybackSpeed(prefs.speed)
        _ui.value = _ui.value.copy(
            active = true, docId = d.id, title = d.title, source = d.source, para = pieces[first].para, word = null,
            line = first, lines = pieces.size, voice = voice, error = null, loading = true, speed = prefs.speed,
            minutesLeft = minutesLeft(first),
        )
        // The "Now playing" widget shows it, and goes on with it, after the app was closed.
        prefs.rememberLast(d.id, d.title, d.source)
        // Already playing (the queue moved on): the time counts for the new title from now.
        if (player.isPlaying) TimeCount.begin(app, COUNT_KEY, outsideTitle(d.id, d.title))
        player.prepare()
        if (play) player.play()
        connectSession()
    }

    /** What is said before a document when the queue moves on to it: "Title, from Source." */
    private fun spokenTitle(d: ListenDoc): String {
        val t = listOf(d.title.trim().trimEnd('.'), d.source.trim().takeIf { it.isNotBlank() }?.let { "from $it" })
            .filterNotNull().filter { it.isNotBlank() }.joinToString(", ")
        return if (t.isBlank()) "" else "$t."
    }

    /** True when [text] in voice [v] is on the phone already (saved or cached), so it plays with no internet. */
    private fun hasAudio(docId: String, text: String, v: SpeakerVoice): Boolean {
        val name = sha1("${v.id}|$text")
        return listOf(keptDir(docId), cacheDir).any { dir -> listOf("m4a", "mp3", "wav").any { File(dir, "$name.$it").let { f -> f.exists() && f.length() > 0 } } }
    }

    /** The paragraph of line [i]. The spoken title is in none, so it gives the paragraph after it. */
    private fun paraAt(i: Int): Int {
        // A loop, not drop(): drop copies every sentence after this one, and a whole Bible has tens of thousands.
        val l = lines
        for (j in i.coerceAtLeast(0) until l.size) if (l[j].para >= 0) return l[j].para
        return 0
    }

    /** What the pieces of a doc depend on. Lists compare as the same object first, so a hit is quick. */
    private data class CutKey(val id: String, val paras: List<String>, val marks: List<ListenMark>, val skip: Set<String>)

    /** The pieces of the last doc cut. One doc only: a whole book's pieces are big. */
    @Volatile private var cutCache: Pair<CutKey, List<Line>>? = null

    private fun cutKey(d: ListenDoc) = CutKey(d.id, d.paras, d.marks, prefs.skip)

    /** The pieces of [d] when they are cut already, else null. Never cuts. */
    private fun cached(d: ListenDoc): List<Line>? {
        val c = cutCache ?: return null
        return if (c.first == cutKey(d)) c.second else null
    }

    /** The pieces of [d]: from the cache, or cut now and kept. Slow for a big book: call it off the screen's thread. */
    private fun cut(d: ListenDoc): List<Line> {
        val k = cutKey(d)
        cutCache?.let { if (it.first == k) return it.second }
        // A skipped part stays as spaces, so each line keeps its length and the lit word lines up.
        val l = ListenSkip.apply(d, k.skip).flatMapIndexed { p, text -> SpeechTimings.pieces(text).map { (at, t) -> Line(d.id, p, at, t) } }
        cutCache = k to l
        return l
    }

    /**
     * Pieces join several short sentences. To start at a word, the piece that holds it is split where that
     * word's sentence starts, so the voice begins with that sentence and not a few before it.
     */
    private fun splitAt(pieces: List<Line>, para: Int, char: Int): List<Line> {
        if (char <= 0) return pieces
        val i = pieces.indexOfFirst { it.para == para && char >= it.offset && char < it.offset + it.text.length }
        if (i < 0) return pieces
        val l = pieces[i]
        val rel = char - l.offset
        val cut = Regex("(?<=[.!?…][\"'”’)\\]]?)\\s+").findAll(l.text).map { it.range.last + 1 }.lastOrNull { it <= rel } ?: return pieces
        val head = l.text.substring(0, cut).trimEnd()
        val tail = l.text.substring(cut)
        if (head.isEmpty() || tail.isBlank()) return pieces
        return pieces.subList(0, i) + Line(l.doc, l.para, l.offset, head) + Line(l.doc, l.para, l.offset + cut, tail) + pieces.subList(i + 1, pieces.size)
    }

    // The notification and the lock screen show the whole article as one track, not one sentence.
    // Its time is a guess from the letters (about 15 a second at normal speed), made exact inside each sentence.
    private fun letterMs(letters: Int): Long = letters * 1000L / 15

    /** How long the whole article takes at normal speed, in ms. */
    fun wholeDurationMs(): Long = letterMs(lineStarts.last())

    /** The address of the picture shown for what is read now (a file), or null when there is none. For the widget. */
    fun coverUri(): String? = if (_ui.value.active) itemMeta.artworkUri?.toString() else null

    /** How far into the whole article the voice is, in ms at normal speed. */
    fun wholePositionMs(): Long {
        val s = lineStarts
        val i = cur
        if (i < 0 || i + 1 >= s.size) return 0
        val guess = letterMs(s[i + 1] - s[i])
        val dur = player.duration
        val inLine = if (dur > 0) player.currentPosition.coerceIn(0, dur) * guess / dur else 0
        return letterMs(s[i]) + inLine
    }

    /** Jumps to the sentence at [ms] into the whole article (the notification's time bar). */
    fun seekWholeMs(ms: Long) {
        val s = lineStarts
        if (s.size < 2) return
        val letters = ms * 15 / 1000
        seekToLine(s.indexOfLast { it <= letters }.coerceIn(0, s.size - 2))
    }

    private fun minutesLeft(line: Int): Int {
        // From the running sums: adding up every sentence left in a whole Bible on each new sentence was slow.
        val s = lineStarts
        val chars = s.last() - s[line.coerceIn(0, s.size - 1)]
        // About 15 letters a second at normal speed.
        return Math.ceil(chars / (15.0 * 60 * prefs.speed)).toInt()
    }

    private fun connectSession() {
        if (controller != null) return
        controller = MediaController.Builder(app, SessionToken(app, ComponentName(app, ReadAloudService::class.java))).buildAsync()
    }

    fun toggle() {
        if (!_ui.value.active) return
        // The sleep timer stopped it: you were likely asleep for the last words, so it goes back a sentence.
        if (sleptHere && !player.isPlaying) { sleptHere = false; cur.takeIf { it >= 0 }?.let { seekLine((it - 1).coerceAtLeast(0)) } }
        when {
            player.isPlaying -> player.pause()
            player.playbackState == Player.STATE_ENDED -> { seekLine(0); player.play() }
            player.playbackState == Player.STATE_IDLE -> { player.prepare(); player.play() }
            else -> player.play()
        }
    }

    fun pause() = player.pause()

    fun stop() {
        // Your place is told before everything is let go.
        flushPlace()
        startGen++
        cutCache = null
        sleepJob?.cancel()
        sleepStep = 0
        shake.stop()
        player.volume = 1f
        clearWait()
        player.stop()
        player.clearMediaItems()
        base = 0
        doc = null
        sleptHere = false
        chapters = emptySet()
        lines = emptyList()
        lineStarts = IntArray(1)
        _ui.update { ListenUi(speed = it.speed, voice = it.voice) }
        _follow.value = ListenWord()
        // Stopped: a later Previous does not reach back into what was read before, and nothing waits to go on.
        readBefore.clear()
        heldDoc = null
        gate.reset()
    }

    /** Next sentence. */
    /** Next sentence. On the last one, the next document in the app's queue. */
    fun next() {
        if (!_ui.value.active) return
        val i = cur
        if (i + 1 < lines.size) seekLine(i + 1)
        else doc?.let { advance(it, skipped = true) }
    }

    /**
     * Back a sentence. Late in a sentence, back to its start first, like a music player. At the start of the first
     * sentence, back to the document the queue went on from (see [reopen]).
     */
    fun previous() {
        if (!_ui.value.active) return
        val i = cur
        val d = doc
        if (i <= 0 && player.currentPosition <= 2500 && d != null && readBefore.peek() != null && reopen != null) { backToBefore(d); return }
        if (player.currentPosition > 2500 || i <= 0) seekLine(i.coerceAtLeast(0)) else seekLine(i - 1)
    }

    /** The documents the queue went on from, newest on top, for Previous at the very start. */
    private val readBefore = StepHistory<String>(50) { it }

    /**
     * Set by an app with a queue: opens [id] again to read aloud, with the paragraph to start at. Null: Previous
     * never leaves the document.
     */
    var reopen: (suspend (id: String) -> Pair<ListenDoc, Int>?)? = null

    /** Called when Previous went back to [started] from [left], so the app can put [left] back at the front of its queue. */
    var onWentBack: ((left: String, started: String) -> Unit)? = null

    private fun backToBefore(d: ListenDoc) {
        val id = readBefore.pop() ?: return
        val open = reopen ?: return
        main.launch {
            val found = withContext(Dispatchers.IO) { runCatching { open(id) }.getOrNull() } ?: return@launch
            // Something else started while it loaded.
            if (doc?.id != d.id) return@launch
            val v = pickVoice(found.first.locale, found.first.id) ?: return@launch
            // From the start, like a music player's Previous.
            start(found.first, 0, v, play = true, announce = prefs.sayTitle)
            runCatching { onWentBack?.invoke(d.id, found.first.id) }
        }
    }

    fun seekToPara(p: Int) {
        val i = lines.indexOfFirst { it.para >= p }
        if (i >= 0) seekLine(i)
        tick()
    }

    /** Jump to sentence [i] (the progress slider). */
    fun seekToLine(i: Int) {
        if (!_ui.value.active || lines.isEmpty()) return
        seekLine(i.coerceIn(0, lines.size - 1))
        tick()
    }

    fun setSpeed(x: Float) {
        val s = x.coerceIn(0.5f, 3f)
        prefs.speed = s
        player.setPlaybackSpeed(s)
        _ui.update { it.copy(speed = s, minutesLeft = minutesLeft(it.line)) }
    }

    /** When the sleep timer stops the reading (wall clock, ms). A shake can still add time after that. */
    @Volatile private var sleepEnd = 0L
    private var sleepStep = 0
    private var sleptAt = 0L

    /** True after the sleep timer stopped the reading, until it plays again. */
    private var sleptHere = false

    /** The paragraphs where a chapter starts, for the sleep timer's "end of the chapter". */
    private var chapters: Set<Int> = emptySet()

    /** True when this document has chapters, so the sleep timer can stop at the end of one. */
    val hasChapters: Boolean get() = chapters.isNotEmpty()

    /** 0 turns the timer off. [SLEEP_END] stops at the end of this document, [SLEEP_CHAPTER] at the end of the chapter. */
    fun setSleep(minutes: Int) {
        sleepJob?.cancel()
        player.volume = 1f
        _ui.update { it.copy(sleepMinutes = minutes, sleepLeft = if (minutes > 0) minutes * 60_000L else 0L) }
        if (minutes <= 0) { sleepStep = 0; shake.stop(); return }
        sleepStep = minutes
        sleepEnd = System.currentTimeMillis() + minutes * 60_000L
        shake.start()
        sleepJob = main.launch {
            var last = System.currentTimeMillis()
            while (isActive) {
                // Paused by you: the time waits too, so a pause never uses up the timer.
                val now = System.currentTimeMillis()
                if (!player.playWhenReady) sleepEnd += now - last
                last = now
                val left = sleepEnd - now
                _ui.update { it.copy(sleepLeft = left.coerceAtLeast(0)) }
                if (left > 0) { delay(1000); continue }
                // Fade out. A shake while it fades adds time, and the voice comes back up.
                var more = false
                for (i in 10 downTo 0) {
                    if (sleepEnd > System.currentTimeMillis()) { more = true; break }
                    player.volume = i / 10f
                    delay(250)
                }
                if (more) { player.volume = 1f; continue }
                player.pause()
                player.volume = 1f
                sleptHere = true
                break
            }
            sleptAt = System.currentTimeMillis()
            _ui.update { it.copy(sleepMinutes = 0, sleepLeft = 0) }
            // For a few minutes after it stops, a shake still starts it again with the same time.
            delay(SHAKE_AFTER_STOP)
            shake.stop()
        }
    }

    /** A shake of the phone, with the screen on or off: add the same time again, and buzz twice to say so. */
    private fun onShake() {
        val step = sleepStep
        if (step <= 0 || !_ui.value.active) return
        val now = System.currentTimeMillis()
        when {
            _ui.value.sleepMinutes > 0 -> {
                sleepEnd = maxOf(sleepEnd, now) + step * 60_000L
                _ui.update { it.copy(sleepLeft = sleepEnd - now) }
            }
            now - sleptAt < SHAKE_AFTER_STOP -> {
                sleptHere = false
                setSleep(step)
                player.play()
            }
            else -> return
        }
        buzz()
    }

    private val shake = ShakeWatch(app) { main.launch { onShake() } }

    private fun buzz() = runCatching {
        val vib = if (android.os.Build.VERSION.SDK_INT >= 31)
            (app.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as android.os.VibratorManager).defaultVibrator
        else @Suppress("DEPRECATION") (app.getSystemService(Context.VIBRATOR_SERVICE) as android.os.Vibrator)
        vib.vibrate(android.os.VibrationEffect.createWaveform(longArrayOf(0, 60, 120, 60), -1))
    }

    fun clearError() = _ui.update { it.copy(error = null) }

    /** The document being read now, if any. */
    val current: ListenDoc? get() = doc

    /**
     * Set by an app with a queue. Called when [finished] has been read to the end. It gives back what to read
     * next and the paragraph to start at, or null to stop.
     */
    var upNext: (suspend (finished: String) -> Pair<ListenDoc, Int>?)? = null

    /**
     * True for a document marked private in the app (Settings › Private). The notification, the lock screen,
     * the Now playing widget and Stats then say "Private", with no picture. It still reads.
     */
    var isPrivate: ((String) -> Boolean)? = null

    /** True when the document [id] is private: see [isPrivate]. */
    fun privateDoc(id: String?): Boolean = !id.isNullOrEmpty() && runCatching { isPrivate?.invoke(id) == true }.getOrDefault(false)

    /** [title] as shown outside the app: "Private" for a private document. */
    private fun outsideTitle(id: String?, title: String) = PrivateRules.outsideTitle(title, privateDoc(id))

    /**
     * Set by an app to save where you are: called with the document and the first word of the paragraph
     * being read. Called when a new sentence starts, at most once each 30 s, and always on pause and stop,
     * so the app can write it at once and needs no timer of its own.
     */
    var onPlace: ((docId: String, word: Int) -> Unit)? = null

    private fun flushPlace() { place.flush()?.let { (id, w) -> onPlace?.invoke(id, w) } }

    /**
     * Set by an app: called on the main thread when [docId] was read to its very end and nothing more plays,
     * because nothing waits after it or the sleep timer was set to stop there ([bySleep]). ObsiRead offers a note.
     */
    var onStoppedAtEnd: ((docId: String, bySleep: Boolean) -> Unit)? = null

    private fun onEnded() {
        val stopHere = _ui.value.sleepMinutes == SLEEP_END || _ui.value.sleepMinutes == SLEEP_CHAPTER
        _ui.update { it.copy(playing = false, ended = true, minutesLeft = 0, sleepMinutes = if (stopHere) 0 else it.sleepMinutes) }
        val d = doc ?: return
        if (stopHere) { runCatching { onStoppedAtEnd?.invoke(d.id, true) }; return }
        // Text is picked or a highlight is open: the next one waits until you let go.
        if (!gate.ended(ReadingHold.held.value)) { heldDoc = d; return }
        advance(d, skipped = false)
    }

    /** Keeps the queue from going on while text is picked (see [ReadingHold]). */
    private val gate = AdvanceGate()
    /** The one that ended while held, to go on from once you let go. */
    private var heldDoc: ListenDoc? = null

    init {
        // The first value is skipped: it is not a change.
        main.launch {
            ReadingHold.held.drop(1).collect { held ->
                if (held) return@collect
                val d = heldDoc
                heldDoc = null
                // Still on that one, at its end: you did not start something else meanwhile.
                if (gate.release(d != null && doc?.id == d.id && _ui.value.ended) && d != null) advance(d, skipped = false)
            }
        }
    }

    /** Goes on to what the app's queue has next. [skipped]: Next was pressed on the last sentence. */
    private fun advance(d: ListenDoc, skipped: Boolean) {
        val next = upNext ?: run { if (!skipped) runCatching { onStoppedAtEnd?.invoke(d.id, false) }; return }
        main.launch {
            val found = withContext(Dispatchers.IO) { runCatching { next(d.id) }.getOrNull() }
            if (found == null) {
                // Nothing waits: it stopped at the end, unless something else started meanwhile.
                if (!skipped && doc?.id == d.id && player.playbackState == Player.STATE_ENDED) runCatching { onStoppedAtEnd?.invoke(d.id, false) }
                return@launch
            }
            val (n, para) = found
            // Something else may have started while the next one loaded.
            if (doc?.id != d.id || (!skipped && player.playbackState != Player.STATE_ENDED)) return@launch
            val v = pickVoice(n.locale, n.id) ?: return@launch
            // Previous at the very start comes back here.
            readBefore.push(d.id)
            start(n, para, v, play = true, announce = prefs.sayTitle)
        }
    }

    private fun onError(e: PlaybackException) {
        val cause = generateSequence(e as Throwable) { it.cause }.firstOrNull { it is IOException && !it.message.isNullOrBlank() }?.message
        val d = doc
        val v = lineVoice
        // An online voice failed (no internet, a wrong key): carry on with the phone's own voice.
        if (d != null && v != null && v.online) {
            val fallback = _voices.value.firstOrNull { it.kind == VoiceKind.PHONE && it.language == v.language }
                ?: _voices.value.firstOrNull { it.kind == VoiceKind.PHONE }
            if (fallback != null) {
                val at = paraAt(cur)
                start(d, at, fallback, play = true)
                // No error box: the status shows which voice it waits for, and when it tries again.
                waitFor(v)
                return
            }
        }
        _ui.update { it.copy(error = cause ?: "Read aloud stopped.", playing = false, loading = false) }
    }

    // ---------- following along ----------

    /** Follows the word only while it is watched, the screen is on and the voice plays. Else nothing runs at all. */
    private fun followCheck() {
        if (ListenFollow.shouldTick(player.isPlaying, watchers, screenOn)) startTicker()
        else { ticker?.cancel(); ticker = null }
    }

    private fun startTicker() {
        if (ticker?.isActive == true) return
        ticker = main.launch {
            while (isActive) {
                // It wakes when the next word starts, not on a fixed beat.
                val wait = tick()
                if (!player.isPlaying) break
                delay(wait)
            }
        }
    }

    /**
     * Brings [ui] and [follow] up to the voice. Runs at each new sentence (the player says so), on a seek, and
     * while the word is watched. Gives back how long to wait before the next word starts, in ms.
     */
    private fun tick(): Long {
        val u = _ui.value
        if (!u.active) return ListenFollow.POLL_MS
        val i = cur
        val line = lines.getOrNull(i) ?: return ListenFollow.POLL_MS
        val t = player.currentPosition / 1000.0
        var ws = words[i]
        if (ws.isNullOrEmpty()) {
            val dur = player.duration.takeIf { it > 0 && cur == i }?.div(1000.0)
            if (dur != null) ws = SpeechTimings.estimateWords(line.text, dur).also { words[i] = it }
        }
        val w = ws?.let { SpeechTimings.wordAt(it, t) }
        val range = w?.let { (line.offset + it.start) until (line.offset + it.end) }
        val d = doc
        if (u.para != line.para && d != null) d.firstWords.getOrNull(line.para)?.let { fw -> place.moved(d.id, fw) }
        if (u.line != i) place.onLine()?.let { (id, fw) -> onPlace?.invoke(id, fw) }
        val docId = d?.id.orEmpty()
        // Sleep at the end of the chapter: stop just as the next one starts, so a play begins with its heading.
        if (u.para != line.para && u.para >= 0 && line.para > u.para && u.sleepMinutes == SLEEP_CHAPTER && line.para in chapters) {
            player.pause()
            sleepStep = 0
            _ui.value = u.copy(line = i, para = line.para, word = null, sleepMinutes = 0, sleepLeft = 0, minutesLeft = minutesLeft(i))
            _follow.value = ListenWord(docId, line.para, null)
            return ListenFollow.POLL_MS
        }
        // The player bar and the rest change once a sentence. Only the page that lights the word sees each word.
        if (u.line != i || u.para != line.para) {
            _ui.value = u.copy(line = i, para = line.para, word = null, minutesLeft = if (u.line != i) minutesLeft(i) else u.minutesLeft)
        }
        val now = ListenWord(docId, line.para, range)
        if (_follow.value != now) _follow.value = now
        return ListenFollow.nextCheckMs(ws, t, player.playbackParameters.speed)
    }

    // ---------- audio files ----------

    private fun sha1(s: String) = MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun keptDir(docId: String) = File(keptRoot, sha1(docId).take(16))

    private fun ext(v: SpeakerVoice) = if (v.kind == VoiceKind.PHONE || v.kind == VoiceKind.PHONE_ONLINE) "wav" else "mp3"

    private var ahead: Job? = null
    private val making = java.util.concurrent.ConcurrentHashMap<String, Any>()

    /**
     * Makes the audio for the next few sentences now, while this one plays. An online voice then has
     * time to spare: a slow moment on the network (often in the background, with the screen off) no
     * longer leaves the player waiting between sentences.
     */
    private fun makeAhead() {
        val v = lineVoice ?: return
        if (v.kind == VoiceKind.PHONE) return
        val from = cur + 1
        val todo = lines.subList(from.coerceIn(0, lines.size), (from + AHEAD).coerceIn(0, lines.size)).toList()
        ahead?.cancel()
        ahead = io.launch {
            for (line in todo) {
                if (!isActive || lineVoice?.id != v.id) break
                runCatching { live { audio(line.doc, line.text, v) } }
            }
        }
    }

    /**
     * How many sentences are being made for what you listen to now. Saving audio for later waits while
     * this is above 0, so the voice service answers the listening first and there is no gap.
     */
    private val liveMaking = java.util.concurrent.atomic.AtomicInteger(0)

    private inline fun <T> live(block: () -> T): T {
        liveMaking.incrementAndGet()
        try { return block() } finally { liveMaking.decrementAndGet() }
    }

    /** The audio for one piece of text: from what was kept, from the cache, or made now. */
    private fun audio(docId: String, text: String, v: SpeakerVoice): Pair<File, List<WordTime>?> {
        val name = sha1("${v.id}|$text")
        // The player and the look-ahead can ask for the same sentence at once: it is made only once.
        return synchronized(making.getOrPut(name) { Any() }) { audioOf(docId, text, v, name) }
    }

    private fun audioOf(docId: String, text: String, v: SpeakerVoice, name: String): Pair<File, List<WordTime>?> {
        for (dir in listOf(keptDir(docId), cacheDir)) {
            for (e in listOf("m4a", "mp3", "wav")) {
                val f = File(dir, "$name.$e")
                if (f.exists() && f.length() > 0) return f to readWords(File(dir, "$name.json"))
            }
        }
        // Saved audio before the internet: a piece saved in another voice plays rather than being made online.
        if (v.online) savedInOtherVoice(docId, text, v)?.let { return it }
        val out = File(cacheDir, "$name.${ext(v)}")
        // A half-made file (the network dropped) must not be played later as if it were whole.
        val ws = try { make(text, v, out) } catch (e: Throwable) { out.delete(); throw e }
        if (ws != null) File(cacheDir, "$name.json").writeText(json.encodeToString(ListSerializer(WordTime.serializer()), ws))
        trimCache()
        return out to ws
    }

    private fun savedInOtherVoice(docId: String, text: String, v: SpeakerVoice): Pair<File, List<WordTime>?>? {
        val dir = keptDir(docId)
        val ids = listOfNotNull(_keeps.value[docId]?.voiceId, doc?.takeIf { it.id == docId }?.let { keepVoice(it.locale, it.id)?.id })
            .filter { it.isNotBlank() && it != v.id }.distinct()
        for (id in ids) {
            val n = sha1("$id|$text")
            for (e in listOf("m4a", "mp3", "wav")) {
                val f = File(dir, "$n.$e")
                if (f.exists() && f.length() > 0) return f to readWords(File(dir, "$n.json"))
            }
        }
        return null
    }

    private fun make(text: String, v: SpeakerVoice, out: File): List<WordTime>? = when (v.kind) {
        VoiceKind.PHONE, VoiceKind.PHONE_ONLINE -> phone.synth(text, v.id.removePrefix("phone:"), v.locale, out)
        VoiceKind.MICROSOFT -> {
            if (prefs.msKey.isBlank()) throw IOException("Add your Microsoft key to use this voice.")
            MicrosoftVoices.synth(prefs.msKey, prefs.msRegion, v.id.removePrefix("ms:"), text, out)
            null
        }
        VoiceKind.EDGE -> SpeechTimings.placeWords(text, EdgeVoices.synth(v.id.removePrefix("edge:"), text, out)).ifEmpty { null }
        VoiceKind.ELEVENLABS -> {
            if (prefs.elevenKey.isBlank()) throw IOException("Add your ElevenLabs key to use this voice.")
            ElevenVoices.synth(prefs.elevenKey, prefs.elevenModel, v.id.removePrefix("eleven:"), text, out)
        }
        VoiceKind.GOOGLE_CLOUD -> {
            if (prefs.googleKey.isBlank()) throw IOException("Add your Google Cloud key to use this voice.")
            GoogleVoices.synth(prefs.googleKey, v.id.removePrefix("google:"), text, out)
            null
        }
    }

    private fun readWords(f: File): List<WordTime>? =
        if (!f.exists()) null else runCatching { json.decodeFromString(ListSerializer(WordTime.serializer()), f.readText()) }.getOrNull()

    private fun trimCache() {
        val files = cacheDir.listFiles().orEmpty().sortedBy { it.lastModified() }
        var total = files.sumOf { it.length() }
        for (f in files) {
            if (total < 300L * 1024 * 1024) break
            total -= f.length()
            f.delete()
        }
    }

    /** Sends listen:// to the voice maker; the player then reads the file. */
    private inner class LineSourceFactory : DataSource.Factory {
        override fun createDataSource(): DataSource = LineSource()
    }

    private inner class LineSource : DataSource {
        private val file = FileDataSource()
        override fun addTransferListener(transferListener: TransferListener) = file.addTransferListener(transferListener)

        override fun open(dataSpec: DataSpec): Long {
            // Runs on the player's loading thread, so making the audio here is allowed.
            val i = dataSpec.uri.lastPathSegment?.toIntOrNull() ?: throw IOException("Unknown piece.")
            val line = lines.getOrNull(i) ?: throw IOException("Nothing to say.")
            val v = lineVoice ?: throw IOException("No voice.")
            val (f, ws) = live { audio(line.doc, line.text, v) }
            if (!ws.isNullOrEmpty()) words[i] = ws
            return file.open(dataSpec.buildUpon().setUri(Uri.fromFile(f)).build())
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = file.read(buffer, offset, length)
        override fun getUri(): Uri? = file.uri
        override fun close() = file.close()
    }

    // ---------- keeping audio offline ----------

    private val keepLock = Mutex()
    private val keepJobs = ConcurrentHashMap<String, Job>()

    /** Counts how much of [d] is kept for the current voice. */
    fun refreshKeep(d: ListenDoc) {
        io.launch {
            val v = keepVoice(d.locale, d.id) ?: return@launch
            val pieces = cut(d)
            val dir = keptDir(d.id)
            val done = pieces.count { p -> val n = sha1("${v.id}|${p.text}"); listOf("m4a", "mp3", "wav").any { File(dir, "$n.$it").exists() } }
            _keeps.update { it + (d.id to (it[d.id] ?: KeepState(d.id)).copy(voiceId = v.id, done = done, total = pieces.size)) }
        }
    }

    /**
     * Makes and keeps every piece of [d] for the current voice, so it plays with no internet.
     * Phone voices that work offline need nothing kept. One document at a time, in the background.
     * With [prune] (the text changed, as when its note was edited in the vault), a run on the old text stops, only
     * the pieces that changed are made, and the audio of pieces no longer in the text is deleted at the end.
     */
    fun keep(d: ListenDoc, prune: Boolean = false) {
        val v = keepVoice(d.locale, d.id) ?: return
        if (keepJobs[d.id]?.isActive == true) { if (prune) keepJobs.remove(d.id)?.cancel() else return }
        prefs.queue(d.id, true)
        keepJobs[d.id] = io.launch {
            keepLock.withLock {
                val pieces = cut(d)
                val dir = keptDir(d.id).apply { mkdirs() }
                File(dir, "doc.txt").writeText(d.id)
                var done = 0
                var made = 0
                val tag = "keep:${d.id}"
                _keeps.update { it + (d.id to KeepState(d.id, v.id, 0, pieces.size, running = true)) }
                try {
                    for (p in pieces) {
                        // Making a piece blocks and never looks at Stop. Look here, before each one and after it.
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        val n = sha1("${v.id}|${p.text}")
                        val have = listOf("m4a", "mp3", "wav").any { File(dir, "$n.$it").exists() }
                        if (!have) {
                            WorkNotice.progress(app, tag, "Saving audio", "${d.title} · ${done + 1} of ${pieces.size}", done, pieces.size, open = d.id)
                            made++
                            // Wi-Fi only and on mobile data: wait here, on show, until Wi-Fi comes back. Then go on.
                            while (prefs.wifiOnly && onMobileData()) {
                                WorkNotice.progress(app, tag, "Saving audio", "${d.title} · Waiting for Wi-Fi", done, pieces.size, open = d.id)
                                delay(15_000)
                            }
                            WorkNotice.progress(app, tag, "Saving audio", "${d.title} · ${done + 1} of ${pieces.size}", done, pieces.size, open = d.id)
                            // Listening comes first: wait while the player needs its next sentences.
                            while (liveMaking.get() > 0) delay(250)
                            // A dropped connection is common on a phone: try again a few times before giving up.
                            var tries = 0
                            val (src, ws) = run {
                                while (true) {
                                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                                    try { return@run audio(d.id, p.text, v) } catch (e: IOException) {
                                        if (++tries >= 4) throw e
                                        delay(2000L * tries)
                                    }
                                }
                                @Suppress("UNREACHABLE_CODE") error("")
                            }
                            if (src.extension == "wav") {
                                runCatching { AudioPack.wavToM4a(src, File(dir, "$n.m4a")) }
                                    .onFailure { src.copyTo(File(dir, "$n.wav"), overwrite = true) }
                            } else src.copyTo(File(dir, "$n.${src.extension}"), overwrite = true)
                            ws?.let { File(dir, "$n.json").writeText(json.encodeToString(ListSerializer(WordTime.serializer()), it)) }
                        }
                        done++
                        // Stopped while this piece was made: keep the piece, but do not say "running" again.
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        _keeps.update { it + (d.id to KeepState(d.id, v.id, done, pieces.size, running = true)) }
                    }
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    // The title said before it in a queue, so that plays with no internet too. Not counted.
                    spokenTitle(d).takeIf { it.isNotBlank() }?.let { t ->
                        val n = sha1("${v.id}|$t")
                        if (listOf("m4a", "mp3", "wav").none { File(dir, "$n.$it").exists() }) runCatching {
                            val (src, _) = audio(d.id, t, v)
                            src.copyTo(File(dir, "$n.${src.extension}"), overwrite = true)
                        }
                    }
                    if (prune) {
                        val keepNames = (pieces.map { it.text } + spokenTitle(d)).map { sha1("${v.id}|$it") }.toHashSet()
                        dir.listFiles().orEmpty().filter { it.extension in setOf("m4a", "mp3", "wav", "json") && it.nameWithoutExtension !in keepNames }.forEach { it.delete() }
                    }
                    prefs.queue(d.id, false)
                    _keeps.update { it + (d.id to KeepState(d.id, v.id, done, pieces.size, running = false)) }
                    // Only work that took time gets a "saved" notice. Audio that was already there needs none.
                    if (made > 0) WorkNotice.done(app, tag, "Audio saved", "${d.title} plays with no internet.", open = d.id)
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) { WorkNotice.cancel(app, tag); throw e }
                    _keeps.update { it + (d.id to KeepState(d.id, v.id, done, pieces.size, running = false, error = keepError(e))) }
                    WorkNotice.failed(app, tag, "Audio not saved", "${d.title}: ${keepError(e).substringBefore(" Tap")}")
                }
            }
        }
    }

    private fun keepError(e: Exception): String = when {
        e is kotlinx.coroutines.CancellationException -> "Stopped."
        e.message == "Waiting for Wi-Fi." -> "Waiting for Wi-Fi. It goes on by itself."
        e is java.net.UnknownHostException || e is java.net.SocketException || e is java.net.SocketTimeoutException ->
            "No connection. Tap Finish to go on."
        else -> (e.message ?: "Could not save the audio.") + " Tap Finish to try again."
    }

    /** Keeps [d] when the person asked for audio with everything they save, and the voice needs the internet. */
    fun keepIfWanted(d: ListenDoc) {
        if (!prefs.keepWithSaves) return
        io.launch { voicesReady(); if (keepVoice(d.locale, d.id)?.online == true) keep(d) }
    }

    /** At app start the voice list is still loading. Waits for it, but not for ever. */
    private suspend fun voicesReady() {
        kotlinx.coroutines.withTimeoutOrNull(15_000) { _voices.first { it.isNotEmpty() } }
    }

    /** Starts again the documents that were still being kept when the app closed. */
    fun resumeKeeps(load: suspend (String) -> ListenDoc?) {
        io.launch { voicesReady(); for (id in prefs.queued()) load(id)?.let { keep(it) } ?: prefs.queue(id, false) }
    }

    fun stopKeep(docId: String) {
        keepJobs.remove(docId)?.cancel()
        WorkNotice.cancel(app, "keep:$docId")
        prefs.queue(docId, false)
        _keeps.update { m -> m[docId]?.let { m + (docId to it.copy(running = false)) } ?: m }
    }

    /** Deletes the kept audio of one document. */
    fun removeKept(docId: String) {
        stopKeep(docId)
        keptDir(docId).deleteRecursively()
        _keeps.update { m -> m[docId]?.let { m + (docId to it.copy(done = 0, error = null)) } ?: m }
    }

    /** True on mobile data. Wi-Fi counts as Wi-Fi even when the phone marks it as metered. */
    private fun onMobileData(): Boolean {
        val cm = app.getSystemService(android.net.ConnectivityManager::class.java) ?: return false
        val c = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        if (c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) || c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)) return false
        return c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) || cm.isActiveNetworkMetered
    }

    /** Deletes every bit of kept audio. */
    fun removeAllKept() {
        keepJobs.values.forEach { it.cancel() }
        keepJobs.clear()
        prefs.queued().forEach { prefs.queue(it, false) }
        keptRoot.listFiles().orEmpty().forEach { it.deleteRecursively() }
        _keeps.value = emptyMap()
    }

    /** True when some audio of [docId] is kept on the phone. Reads the disk: call it off the main thread. */
    fun hasKept(docId: String): Boolean = keptDir(docId).listFiles().orEmpty().any { it.extension in setOf("m4a", "mp3", "wav") }

    /** How many articles have audio on the phone. */
    fun keptCount(): Int = keptRoot.listFiles().orEmpty().count { d -> d.isDirectory && d.listFiles().orEmpty().any { it.extension in setOf("m4a", "mp3", "wav") } }

    /** Bytes of kept audio, for Settings. */
    fun keptBytes(docId: String? = null): Long =
        (if (docId != null) keptDir(docId).walkTopDown() else keptRoot.walkTopDown()).filter { it.isFile }.sumOf { it.length() }

    // ---------- the picture on the lock screen ----------

    /** The big letter on the picture: the source's first letter, else the title's. */
    private fun coverLetter(d: ListenDoc) = (d.source.ifBlank { d.title }).trim().firstOrNull()?.uppercaseChar()?.toString() ?: "“"

    /** The picture's file. It depends only on the letter and the source, so one source has one file. */
    private fun coverFile(d: ListenDoc) = File(coverDir, "cover-${sha1(coverLetter(d) + "|" + d.source).take(16)}.png")

    /** The pictures known to be on disk, so the screen's thread never has to look. */
    private val coversMade: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private fun coverMade(d: ListenDoc) = coverFile(d).path in coversMade

    /** Draws the picture into its file once. Slow-ish (a PNG): call it off the screen's thread. */
    private fun makeCover(d: ListenDoc) {
        val f = coverFile(d)
        if (f.path in coversMade) return
        runCatching {
            if (!(f.exists() && f.length() > 0)) {
                coverDir.mkdirs()
                val size = 512
                val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                val c = Canvas(bmp)
                c.drawColor(Color.rgb(0x14, 0x14, 0x16))
                val big = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0x55, 0x55, 0x5A); typeface = Typeface.create(Typeface.SERIF, Typeface.NORMAL); textSize = 220f; textAlign = Paint.Align.CENTER }
                c.drawText(coverLetter(d), size / 2f, 300f, big)
                val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0x80, 0x80, 0x86); typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC); textSize = 36f; textAlign = Paint.Align.CENTER }
                var name = d.source.ifBlank { "" }
                while (name.isNotEmpty() && small.measureText(name) > size - 60) name = name.dropLast(2) + "…"
                c.drawText(name, size / 2f, 380f, small)
                // Written beside it and moved in, so a half-written picture is never shown.
                val tmp = File(coverDir, f.name + ".tmp")
                tmp.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bmp.recycle()
                if (!tmp.renameTo(f)) { tmp.delete(); return }
            }
            coversMade += f.path
        }.onFailure { android.util.Log.w("ReadAloud", "No lock screen picture", it) }
    }

    /** Read aloud's key in [TimeCount]. */
    private object COUNT_KEY

    companion object {
        @Volatile private var one: ReadAloud? = null

        /** The app's one read-aloud player. Call on the main thread. */
        fun get(context: Context): ReadAloud = one ?: synchronized(this) { one ?: ReadAloud(context.applicationContext).also { one = it } }

        /** Only when it was made already: the media service must not make one by itself in a cold app. */
        fun peek(): ReadAloud? = one
    }
}

/** Read-aloud choices, kept on this phone. */
class ListenPrefs(context: Context) {
    private val p: SharedPreferences = context.getSharedPreferences("obsi_listen", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    /** The default voice, set in Settings. Blank: a natural Edge voice, else the phone's. */
    var voiceId: String
        get() = p.getString("voice", "") ?: ""
        set(v) = p.edit().putString("voice", v).apply()
    /** The voice last picked in the player. Blank: the default. */
    var lastVoiceId: String
        get() = p.getString("lastVoice", "") ?: ""
        set(v) = p.edit().putString("lastVoice", v).apply()
    /** The voice last used for one book or article. Blank: none yet. */
    fun docVoice(docId: String): String = p.getString("docVoice:$docId", "") ?: ""
    fun setDocVoice(docId: String, voiceId: String) = p.edit().putString("docVoice:$docId", voiceId).apply()

    /** The last document read aloud, for the "Now playing" widget: id, title, source. Blank id: none. */
    val lastDoc: Triple<String, String, String>
        get() = Triple(p.getString("lastDoc", "") ?: "", p.getString("lastDocTitle", "") ?: "", p.getString("lastDocSource", "") ?: "")
    fun rememberLast(id: String, title: String, source: String) {
        if (p.getString("lastDoc", null) == id && p.getString("lastDocTitle", null) == title) return
        p.edit().putString("lastDoc", id).putString("lastDocTitle", title).putString("lastDocSource", source).apply()
    }
    fun forgetLast() = p.edit().remove("lastDoc").remove("lastDocTitle").remove("lastDocSource").apply()

    /** Save audio only on Wi-Fi, not on mobile data. */
    var wifiOnly: Boolean
        get() = p.getBoolean("wifiOnly", false)
        set(v) = p.edit().putBoolean("wifiOnly", v).apply()
    /** Light up the word being read. */
    var highlightWords: Boolean
        get() = p.getBoolean("highlightWords", true)
        set(v) = p.edit().putBoolean("highlightWords", v).apply()
    /** Scroll the page with the voice. */
    var followAlong: Boolean
        get() = p.getBoolean("followAlong", true)
        set(v) = p.edit().putBoolean("followAlong", v).apply()
    /** Say each article's title before it, when it plays from the queue. */
    var sayTitle: Boolean
        get() = p.getBoolean("sayTitle", true)
        set(v) = p.edit().putBoolean("sayTitle", v).apply()
    /** The parts of a page that are not read, by [SkipPart.key]. */
    var skip: Set<String>
        get() = p.getStringSet("skip", null) ?: SkipPart.entries.filter { it.default }.map { it.key }.toSet()
        set(v) = p.edit().putStringSet("skip", v).apply()
    /** Save audio with the last voice used (true) or the default voice (false). */
    var saveWithLast: Boolean
        get() = p.getBoolean("saveWithLast", false)
        set(v) = p.edit().putBoolean("saveWithLast", v).apply()
    var speed: Float
        get() = p.getFloat("speed", 1f)
        set(v) = p.edit().putFloat("speed", v).apply()
    /** Keep audio with each saved article when the voice needs the internet. */
    var keepWithSaves: Boolean
        get() = p.getBoolean("keepWithSaves", true)
        set(v) = p.edit().putBoolean("keepWithSaves", v).apply()
    var msKey: String
        get() = p.getString("msKey", "") ?: ""
        set(v) = p.edit().putString("msKey", v.trim()).apply()
    var msRegion: String
        get() = p.getString("msRegion", "") ?: ""
        set(v) = p.edit().putString("msRegion", v.trim().lowercase()).apply()

    fun msVoicesCache(): List<SpeakerVoice> = runCatching {
        json.decodeFromString(ListSerializer(SpeakerVoice.serializer()), p.getString("msVoices", "[]") ?: "[]")
    }.getOrDefault(emptyList())

    fun saveMsVoices(v: List<SpeakerVoice>) = p.edit().putString("msVoices", json.encodeToString(ListSerializer(SpeakerVoice.serializer()), v)).apply()

    fun edgeVoicesCache(): List<SpeakerVoice> = runCatching {
        json.decodeFromString(ListSerializer(SpeakerVoice.serializer()), p.getString("edgeVoices", "[]") ?: "[]")
    }.getOrDefault(emptyList())

    var elevenKey: String
        get() = p.getString("elevenKey", "") ?: ""
        set(v) = p.edit().putString("elevenKey", v.trim()).apply()
    /** The ElevenLabs model. Each one sounds a little different and costs a different amount. */
    var elevenModel: String
        get() = p.getString("elevenModel", "").orEmpty().ifBlank { ElevenVoices.Models.first().first }
        set(v) = p.edit().putString("elevenModel", v).apply()
    var googleKey: String
        get() = p.getString("googleKey", "") ?: ""
        set(v) = p.edit().putString("googleKey", v.trim()).apply()

    /** A paid service has the key it needs. */
    fun hasKey(kind: VoiceKind): Boolean = when (kind) {
        VoiceKind.MICROSOFT -> msKey.isNotBlank() && msRegion.isNotBlank()
        VoiceKind.ELEVENLABS -> elevenKey.isNotBlank()
        VoiceKind.GOOGLE_CLOUD -> googleKey.isNotBlank()
        else -> true
    }

    /** The voice list kept from last time, so it shows with no internet. */
    fun cache(kind: VoiceKind): List<SpeakerVoice> = runCatching {
        json.decodeFromString(ListSerializer(SpeakerVoice.serializer()), p.getString("voices-$kind", "[]") ?: "[]")
    }.getOrDefault(emptyList())

    fun saveCache(kind: VoiceKind, v: List<SpeakerVoice>) = p.edit().putString("voices-$kind", json.encodeToString(ListSerializer(SpeakerVoice.serializer()), v)).apply()

    fun saveEdgeVoices(v: List<SpeakerVoice>) = p.edit().putString("edgeVoices", json.encodeToString(ListSerializer(SpeakerVoice.serializer()), v)).apply()

    fun queued(): Set<String> = p.getStringSet("keepQueue", emptySet()).orEmpty()
    @Synchronized fun queue(id: String, on: Boolean) {
        val s = queued().toMutableSet()
        if (on) s += id else s -= id
        p.edit().putStringSet("keepQueue", s).apply()
    }
}

/** Sentences made ahead of the one playing. */
private const val AHEAD = 6
/**
 * Which sentences the player holds: a window around the voice, never the whole document. One item per
 * sentence for a whole Bible ran the phone out of memory. Plain numbers, so a test can check a huge book.
 */
object ListenWindow {
    /** Sentences the player holds at once, how many it keeps behind the voice, and when and how far the window moves. */
    const val SIZE = 300
    const val BEHIND = 50
    const val AHEAD_MIN = 60
    const val STEP = 200

    /** The window for starting at sentence [line] of [total]. */
    fun around(line: Int, total: Int): IntRange {
        val base = (line - BEHIND).coerceIn(0, (total - 1).coerceAtLeast(0))
        return base until (base + SIZE).coerceAtMost(total)
    }

    /** The sentences to add when the voice, at item [at] of [held] items starting at sentence [base], nears the end. Null: none. */
    fun more(base: Int, held: Int, at: Int, total: Int): IntRange? =
        if (held - at < AHEAD_MIN && base + held < total) base + held until (base + held + STEP).coerceAtMost(total) else null

    /** How many items to let go of at the front, with the voice at item [at]. */
    fun drop(at: Int): Int = if (at > BEHIND * 2) at - BEHIND else 0
}

/** When to follow the word being read, and how often. Plain values, so a test can check it. */
object ListenFollow {
    /** The wait when the word times are not known yet. */
    const val POLL_MS = 50L
    const val MIN_MS = 16L
    const val MAX_MS = 250L

    /** The word is followed only while the voice plays, something on screen watches it, and the screen is on. */
    fun shouldTick(playing: Boolean, watchers: Int, screenOn: Boolean): Boolean = playing && watchers > 0 && screenOn

    /** Ms until the word after the one at [t] s starts, at [speed]. Never less than [MIN_MS] or more than [MAX_MS]. */
    fun nextCheckMs(words: List<WordTime>?, t: Double, speed: Float): Long {
        if (words.isNullOrEmpty()) return POLL_MS
        val next = words.firstOrNull { it.at > t } ?: return MAX_MS
        val ms = Math.round((next.at - t) * 1000 / speed.coerceAtLeast(0.1f)) + 5
        return ms.coerceIn(MIN_MS, MAX_MS)
    }

    /** The voice needs the network while it plays: an online voice with no audio saved for it. */
    fun streams(online: Boolean, saved: Boolean): Boolean = online && !saved
}

/**
 * When to tell the app your place. A new paragraph is noted with [moved]; it is told at the next sentence
 * ([onLine]) when [gapMs] passed since the last time, and always on pause or stop ([flush]). The same place
 * is never told twice in a row.
 */
class PlaceGate(private val gapMs: Long = 30_000L, private val clock: () -> Long = System::currentTimeMillis) {
    private var pending: Pair<String, Int>? = null
    private var told: Pair<String, Int>? = null
    private var toldAt = 0L

    /** The voice reached a new paragraph, whose first word is [word]. */
    fun moved(docId: String, word: Int) {
        val p = docId to word
        pending = if (p == told) null else p
    }

    /** A new sentence started: the place to tell now, or null. */
    fun onLine(): Pair<String, Int>? {
        val p = pending ?: return null
        val now = clock()
        if (told != null && now - toldAt < gapMs) return null
        return tell(p, now)
    }

    /** Paused or stopped: the place not told yet, or null. */
    fun flush(): Pair<String, Int>? = pending?.let { tell(it, clock()) }

    private fun tell(p: Pair<String, Int>, now: Long): Pair<String, Int> {
        pending = null
        told = p
        toldAt = now
        return p
    }
}

/** How long to wait before trying the online voice again: soon at first, then less often. */
private val RETRY_STEPS = longArrayOf(15_000, 30_000, 60_000, 120_000, 300_000)

/** The wait after the internet comes back, and between tries in its first half minute. */
private const val NET_SETTLE = 5_000L

/** After the sleep timer stops the reading, a shake can start it again for this long. */
private const val SHAKE_AFTER_STOP = 5 * 60_000L

/**
 * Watches for a firm shake: two strong moves within a second. One bump, like turning over in bed, is not
 * enough. Only on while a sleep timer runs, so it costs no battery the rest of the time.
 */
private class ShakeWatch(context: Context, private val onShake: () -> Unit) : android.hardware.SensorEventListener {
    private val sm = context.getSystemService(Context.SENSOR_SERVICE) as android.hardware.SensorManager
    private var on = false
    private var lastPeak = 0L
    private var lastShake = 0L
    private var settled = true

    fun start() {
        if (on) return
        val acc = sm.getDefaultSensor(android.hardware.Sensor.TYPE_ACCELEROMETER) ?: return
        // 25 a second, handed over in batches up to 0.4 s apart: the main processor can sleep between them.
        // A shake is two moves within a second, so this is still plenty. The moves are timed by the
        // sensor's own clock below, since a batch arrives all at once.
        on = sm.registerListener(this, acc, SAMPLE_US, BATCH_US)
    }

    fun stop() {
        if (!on) return
        sm.unregisterListener(this)
        on = false
    }

    override fun onSensorChanged(e: android.hardware.SensorEvent) {
        val (x, y, z) = Triple(e.values[0], e.values[1], e.values[2])
        val g = kotlin.math.sqrt(x * x + y * y + z * z) / android.hardware.SensorManager.GRAVITY_EARTH
        // Each move counts once: the phone must settle between the two moves.
        if (g < 1.6f) { settled = true; return }
        if (g < 2.4f || !settled) return
        settled = false
        // When the move happened, not when it arrived: a batch brings several moves at the same moment.
        val now = e.timestamp / 1_000_000
        if (now - lastShake < 2_500) return
        if (now - lastPeak in 100..1_000) { lastShake = now; lastPeak = 0; onShake() }
        else lastPeak = now
    }

    override fun onAccuracyChanged(s: android.hardware.Sensor?, accuracy: Int) {}

    private companion object {
        const val SAMPLE_US = 40_000
        const val BATCH_US = 400_000
    }
}
