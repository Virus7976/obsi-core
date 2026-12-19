package app.obsi.core.movie

import android.Manifest
import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import app.obsi.core.ai.Ai
import app.obsi.core.speech.Cloud
import app.obsi.core.speech.Pcm
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * The last 30 seconds of sound from the microphone, in memory only. Older sound is written over all
 * the time; nothing goes to disk until you tap Mark quote, and then only those 30 seconds.
 */
class RingMic(private val seconds: Int = 30) {
    private val rate = Pcm.RATE
    private val ring = ShortArray(rate * seconds)
    private var at = 0
    private var filled = false
    @Volatile private var running = false
    private var thread: Thread? = null

    val on: Boolean get() = running

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (running) return true
        val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) return false
        val rec = runCatching {
            AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, rate))
        }.getOrNull() ?: return false
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); return false }
        running = true
        thread = Thread({
            val buf = ShortArray(rate / 10)
            runCatching { rec.startRecording() }
            while (running) {
                val n = rec.read(buf, 0, buf.size)
                if (n <= 0) continue
                synchronized(ring) {
                    for (i in 0 until n) { ring[at] = buf[i]; at++; if (at == ring.size) { at = 0; filled = true } }
                }
            }
            runCatching { rec.stop() }
            rec.release()
        }, "obsi-ring-mic").apply { isDaemon = true; start() }
        return true
    }

    fun stop() {
        running = false
        thread = null
        synchronized(ring) { at = 0; filled = false; ring.fill(0) }
    }

    /** The sound so far, oldest first, as 16-bit little-endian PCM at [Pcm.RATE]. */
    fun snapshot(): ByteArray = synchronized(ring) {
        val n = if (filled) ring.size else at
        val out = java.nio.ByteBuffer.allocate(n * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        if (filled) { for (i in at until ring.size) out.putShort(ring[i]) }
        for (i in 0 until at) out.putShort(ring[i])
        out.array()
    }
}

/**
 * Holds the microphone's right to listen while you watch a movie on the TV. Its notification holds Mark
 * quote. The microphone itself is off nearly all the time: with subtitles it listens for a few seconds
 * to sync the words, then again only every few minutes ([MovieSync.nextCheckMs]), and never while the
 * movie is paused. With no subtitles, Mark quote needs the last 30 seconds of sound, so it runs while
 * the movie plays, and stops when it is paused.
 */
class MovieListenService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var good = 0
    private var failed = 0
    private var nextAt = 0L
    private var wasRunning = false
    private var lastSubs = ""
    private val check = Runnable { syncNow() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val m = Movies.store(this).active
        if (m == null || m.mode != Movies.LISTEN || intent?.action == STOP) { quit(); return START_NOT_STICKY }
        val n = MovieMarker.notification(this, m)
        val ok = runCatching {
            if (Build.VERSION.SDK_INT >= 30) startForeground(MovieMarker.NOTE_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            else startForeground(MovieMarker.NOTE_ID, n)
            true
        }.getOrDefault(false)
        if (!ok) { fallBack(); return START_NOT_STICKY }
        live = this
        plan()
        return START_STICKY
    }

    /** What the microphone should do now. Called on start and whenever the movie plays, pauses or gets subtitles. */
    internal fun plan() {
        val m = Movies.store(this).active
        if (m == null || m.mode != Movies.LISTEN) { quit(); return }
        main.removeCallbacks(check)
        val running = m.clockSince > 0
        val now = System.currentTimeMillis()
        if (m.subs != lastSubs) { lastSubs = m.subs; good = 0; failed = 0; nextAt = now }
        // Back from a pause: the TV may have skipped. Check soon.
        if (running && !wasRunning && nextAt != Long.MAX_VALUE) nextAt = minOf(nextAt, now + 5_000L)
        wasRunning = running
        if (m.subs.isBlank()) {
            if (!running) mic.stop() else if (!mic.start()) fallBack()
            return
        }
        mic.stop()
        if (!running || nextAt == Long.MAX_VALUE) return
        main.postDelayed(check, (nextAt - now).coerceAtLeast(0L))
    }

    private fun syncNow() {
        val id = Movies.store(this).active?.id ?: return
        scope.launch {
            val r = SyncListen.once(this@MovieListenService, id)
            when (r) {
                SyncListen.Result.SYNCED -> { good++; failed = 0 }
                // No microphone or no way to hear words: trying again will not help.
                SyncListen.Result.NO_MIC, SyncListen.Result.CANT_HEAR, SyncListen.Result.NO_SUBS -> failed = -1
                SyncListen.Result.BUSY -> {}
                else -> failed++
            }
            nextAt = if (failed < 0) Long.MAX_VALUE else System.currentTimeMillis() + MovieSync.nextCheckMs(good, failed)
            main.post { plan() }
        }
    }

    // No microphone (taken away, or busy): the clock still places marks once one line is found.
    private fun fallBack() {
        Movies.store(this).active?.let { m -> Movies.store(this).edit(m.id) { it.copy(mode = Movies.CLOCK) } }
        quit()
        MovieMarker.show(this)
    }

    private fun quit() {
        main.removeCallbacks(check)
        mic.stop()
        if (live === this) live = null
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    override fun onDestroy() {
        main.removeCallbacks(check)
        mic.stop()
        scope.cancel()
        if (live === this) live = null
        super.onDestroy()
    }

    companion object {
        const val STOP = "app.obsi.movie.STOP_LISTEN"
        internal val mic = RingMic()
        @Volatile private var live: MovieListenService? = null

        fun canListen(context: Context) =
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

        fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, MovieListenService::class.java)) }
        }

        fun stop(context: Context) {
            runCatching { context.startService(Intent(context, MovieListenService::class.java).setAction(STOP)) }
            mic.stop()
        }

        /** The movie played, paused or changed: the running service looks again. Does nothing when it is not running. */
        fun poke() { live?.let { s -> s.main.post { s.plan() } } }
    }
}

/**
 * Syncs the words by listening for [MovieSync.CLIP_SEC] seconds, then the microphone goes off. The sound
 * stays in memory and one short file in the app's cache until its words are found, then it is deleted.
 */
object SyncListen {
    enum class Result { SYNCED, NOT_FOUND, NO_WORDS, NO_MIC, CANT_HEAR, NO_SUBS, BUSY }

    private val lock = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _busy = MutableStateFlow(false)
    /** True while it listens or works out the words. */
    val busy: StateFlow<Boolean> = _busy

    /** Plain words for the result, for a snackbar. */
    fun said(r: Result): String = when (r) {
        Result.SYNCED -> "Synced."
        Result.NOT_FOUND -> "Could not tell which line that was. Try again when someone speaks, or tap a line you just heard."
        Result.NO_WORDS -> "Heard no words. Try again when someone speaks."
        Result.NO_MIC -> "The microphone is off for this app."
        Result.CANT_HEAR -> "This phone cannot turn speech into words. Tap a line you just heard instead."
        Result.NO_SUBS -> "This movie has no subtitles to sync."
        Result.BUSY -> "Already listening."
    }

    /** Listens once in the background and says how it went. */
    fun start(context: Context, movieId: String, done: (Result) -> Unit = {}) {
        val app = context.applicationContext
        scope.launch {
            val r = once(app, movieId)
            withContext(Dispatchers.Main) { done(r) }
        }
    }

    suspend fun once(context: Context, movieId: String): Result {
        if (!MovieListenService.canListen(context)) return Result.NO_MIC
        if (!Hearing.ready(context)) return Result.CANT_HEAR
        if (MovieMarker.cues(context, movieId).isEmpty()) return Result.NO_SUBS
        if (!lock.tryLock()) return Result.BUSY
        _busy.value = true
        try {
            val (pcm, startMs) = withContext(Dispatchers.IO) { record(MovieSync.CLIP_SEC) } ?: return Result.NO_MIC
            val st = Movies.store(context)
            val m0 = st.get(movieId) ?: return Result.NOT_FOUND
            val wav = File(context.cacheDir, "obsi-sync-${System.nanoTime()}.wav")
            val pieces = try {
                withContext(Dispatchers.IO) {
                    val bytes = java.nio.ByteBuffer.allocate(pcm.size * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                    for (x in pcm) bytes.putShort(x)
                    wav.writeBytes(Pcm.wavHeader(pcm.size * 2) + bytes.array())
                }
                runCatching { Hearing.pieces(context, wav, m0.label, phoneFirst = true) }.getOrDefault(emptyList())
            } finally { wav.delete() }
            val heard = pieces.joinToString(" ") { it.second }.trim()
            if (heard.isBlank()) return Result.NO_WORDS
            val cues = MovieMarker.cues(context, movieId)
            val m = st.get(movieId) ?: return Result.NOT_FOUND
            // Where the subtitles should be now, when the movie's place is known: look there first.
            val near = if (m.clockKnown) MovieClock.at(m, startMs) - m.shiftSec else null
            val hit = MovieSync.bestLines(heard, cues, near) ?: return Result.NOT_FOUND
            val d = withContext(Dispatchers.Default) {
                MovieSync.clipStartTimed(pieces, cues, hit) ?: MovieSync.clipStart(MovieSync.speechFrames(pcm, Pcm.RATE), cues, hit)
            }
            val rate = m.subRate.takeIf { it > 0 } ?: 1.0
            st.edit(movieId) { x ->
                val y = MovieSync.apply(x, d / rate, startMs, MovieSync.HEARD, System.currentTimeMillis())
                // Marks made before the clock was known get their place now.
                if (!x.clockKnown && y.clockKnown) y.copy(marks = y.marks.map { k ->
                    if (!k.done && k.state == MovieMark.LOST) k.copy(posSec = MovieClock.at(y, k.at), state = MovieMark.PLACED) else k
                }) else y
            }
            MovieMarker.show(context)
            return Result.SYNCED
        } finally {
            _busy.value = false
            lock.unlock()
        }
    }

    /** [seconds] of sound from the microphone, and when it began (wall clock). Null when the microphone cannot be had. */
    @SuppressLint("MissingPermission")
    private fun record(seconds: Int): Pair<ShortArray, Long>? {
        val rate = Pcm.RATE
        val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) return null
        val rec = runCatching {
            AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, rate))
        }.getOrNull() ?: return null
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); return null }
        val out = ShortArray(rate * seconds)
        var n = 0
        try {
            rec.startRecording()
            while (n < out.size) {
                val got = rec.read(out, n, minOf(rate / 10, out.size - n))
                if (got <= 0) return null
                n += got
            }
        } catch (_: Exception) {
            return null
        } finally {
            runCatching { rec.stop() }
            rec.release()
        }
        // The last sound just arrived: the first was this long before.
        return out to System.currentTimeMillis() - n * 1000L / rate
    }
}

/** Turning a mark's 30 seconds of sound into words. */
object Hearing {
    /** True when the phone can turn sound into words: a transcript service with a key, or the phone's own. */
    fun ready(context: Context): Boolean = Ai.store(context).value.speech != null || onPhone(context)

    private fun onPhone(context: Context): Boolean =
        Build.VERSION.SDK_INT >= 33 && runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }.getOrDefault(false)

    /** The words in [wav] (16 kHz mono, with a header), or "" when nothing was heard. */
    suspend fun words(context: Context, wav: File, hint: String): String =
        pieces(context, wav, hint).joinToString(" ") { it.second }.trim()

    /**
     * The words in [wav] in pieces, each with its start in seconds into the sound, or -1 when that is not
     * told (the phone's own recognizer does not). [phoneFirst]: try the phone's own, offline, before a service.
     */
    suspend fun pieces(context: Context, wav: File, hint: String, phoneFirst: Boolean = false): List<Pair<Double, String>> {
        suspend fun phone(): List<Pair<Double, String>> =
            if (Build.VERSION.SDK_INT >= 33 && onPhone(context)) listOf(-1.0 to onPhoneWords(context, wav)).filter { it.second.isNotBlank() } else emptyList()
        if (phoneFirst) phone().takeIf { it.isNotEmpty() }?.let { return it }
        val ai = Ai.store(context).value
        val p = ai.speech
        if (p != null) {
            val t = runCatching {
                withContext(Dispatchers.IO) {
                    Cloud(okhttp3.OkHttpClient(), ai.url(p), ai.key(p), p.speechModel, "", hint).transcribe(context, Uri.fromFile(wav), emptyMap()) {}
                }
            }.getOrNull()
            val got = t?.cues.orEmpty().map { it.start to it.text.trim() }.filter { it.second.isNotEmpty() }
            if (got.isNotEmpty()) return got
        }
        return if (phoneFirst) emptyList() else phone()
    }

    /** The phone's own speech recognizer, fed the saved sound instead of the microphone (Android 13 and up). */
    private suspend fun onPhoneWords(context: Context, wav: File): String {
        if (Build.VERSION.SDK_INT < 33) return ""
        val raw = File(wav.parentFile, wav.name + ".pcm")
        withContext(Dispatchers.IO) { wav.inputStream().use { i -> i.skip(44); raw.outputStream().use { o -> i.copyTo(o) } } }
        val done = CompletableDeferred<String>()
        val main = Handler(Looper.getMainLooper())
        var sr: SpeechRecognizer? = null
        val pfd = ParcelFileDescriptor.open(raw, ParcelFileDescriptor.MODE_READ_ONLY)
        main.post {
            val r = runCatching { SpeechRecognizer.createOnDeviceSpeechRecognizer(context) }.getOrNull()
            if (r == null) { done.complete(""); return@post }
            sr = r
            // A segmented session goes through all the sound, not only up to the first pause.
            val parts = ArrayList<String>()
            fun best(b: Bundle?) = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            r.setRecognitionListener(object : RecognitionListener {
                override fun onSegmentResults(segmentResults: Bundle) { best(segmentResults).takeIf { it.isNotBlank() }?.let(parts::add) }
                override fun onEndOfSegmentedSession() { done.complete(parts.joinToString(" ")) }
                override fun onResults(results: Bundle?) {
                    done.complete((parts + best(results)).filter { it.isNotBlank() }.joinToString(" "))
                }
                override fun onError(error: Int) { done.complete(parts.joinToString(" ")) }
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pfd)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, Pcm.RATE)
                .putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
            runCatching { r.startListening(i) }.onFailure { done.complete("") }
        }
        val out = withTimeoutOrNull(60_000) { done.await() }.orEmpty()
        main.post { runCatching { sr?.destroy() } }
        runCatching { pfd.close() }
        raw.delete()
        return out
    }
}
