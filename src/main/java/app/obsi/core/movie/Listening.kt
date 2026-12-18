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
import kotlinx.coroutines.Dispatchers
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

/** Keeps the microphone running while you watch a movie on the TV. Its notification holds Mark quote. */
class MovieListenService : Service() {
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
        if (!ok || !mic.start()) {
            // No microphone (taken away, or busy): the clock still places marks once one line is found.
            Movies.store(this).edit(m.id) { it.copy(mode = Movies.CLOCK) }
            quit()
            MovieMarker.show(this)
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    private fun quit() {
        mic.stop()
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    override fun onDestroy() { mic.stop(); super.onDestroy() }

    companion object {
        const val STOP = "app.obsi.movie.STOP_LISTEN"
        internal val mic = RingMic()

        fun canListen(context: Context) =
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

        fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, MovieListenService::class.java)) }
        }

        fun stop(context: Context) {
            runCatching { context.startService(Intent(context, MovieListenService::class.java).setAction(STOP)) }
            mic.stop()
        }
    }
}

/** Turning a mark's 30 seconds of sound into words. */
object Hearing {
    /** True when the phone can turn sound into words: a transcript service with a key, or the phone's own. */
    fun ready(context: Context): Boolean = Ai.store(context).value.speech != null || onPhone(context)

    private fun onPhone(context: Context): Boolean =
        Build.VERSION.SDK_INT >= 33 && runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }.getOrDefault(false)

    /** The words in [wav] (16 kHz mono, with a header), or "" when nothing was heard. */
    suspend fun words(context: Context, wav: File, hint: String): String {
        val ai = Ai.store(context).value
        val p = ai.speech
        if (p != null) {
            val t = runCatching {
                withContext(Dispatchers.IO) {
                    Cloud(okhttp3.OkHttpClient(), ai.url(p), ai.key(p), p.speechModel, "", hint).transcribe(context, Uri.fromFile(wav), emptyMap()) {}
                }
            }.getOrNull()
            val text = t?.cues?.joinToString(" ") { it.text }.orEmpty().trim()
            if (text.isNotEmpty()) return text
        }
        if (Build.VERSION.SDK_INT >= 33 && onPhone(context)) return onPhoneWords(context, wav)
        return ""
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
