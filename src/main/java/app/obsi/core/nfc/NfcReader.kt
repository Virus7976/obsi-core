package app.obsi.core.nfc

import android.app.Activity
import android.app.Application
import android.content.Context
import android.nfc.FormatException
import android.nfc.NdefMessage
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.tech.Ndef
import android.nfc.tech.NdefFormatable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.IOException
import java.lang.ref.WeakReference

/**
 * Reads tags while an Obsi app is on screen. Android would otherwise open a chooser (or the tag's own app); here the
 * open app reads the tag itself and runs it at once. On only when there is a tag set up (or the Tags screen is
 * listening), so an app with no tags never gets in the way of anything else on the phone. Set up once for the whole
 * app in [start]: every activity is covered, with no code in the app's own screens.
 */
object NfcReader : Application.ActivityLifecycleCallbacks {
    private var current: WeakReference<Activity>? = null
    @Volatile private var listener: ((TagRead, Tag) -> Unit)? = null
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private const val FLAGS = NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or NfcAdapter.FLAG_READER_NFC_F or NfcAdapter.FLAG_READER_NFC_V

    /** True when the phone has NFC at all. Everything NFC stays hidden on a phone without it. */
    fun has(context: Context): Boolean = runCatching { NfcAdapter.getDefaultAdapter(context.applicationContext) != null }.getOrDefault(false)

    /** True when NFC is on in the phone's settings. */
    fun on(context: Context): Boolean = runCatching { NfcAdapter.getDefaultAdapter(context.applicationContext)?.isEnabled == true }.getOrDefault(false)

    fun start(app: Application) {
        if (!has(app)) return
        app.registerActivityLifecycleCallbacks(this)
    }

    /** Sends the next reads to [l] instead of running them: the Tags screen finding, writing or locking a tag. */
    fun listen(l: (TagRead, Tag) -> Unit) { listener = l; refresh() }

    /** Back to running taps. Only stops [l], so a screen that closed late does not stop a newer one. */
    fun stopListening(l: (TagRead, Tag) -> Unit) { if (listener === l) { listener = null; refresh() } }

    /** Turns reading on or off for the screen on show, after tags or the switch changed. */
    fun refresh() { main.post { current?.get()?.let { apply(it) } } }

    private fun apply(a: Activity) {
        val adapter = runCatching { NfcAdapter.getDefaultAdapter(a) }.getOrNull() ?: return
        val doc = NfcStore.value(a)
        val want = listener != null || (doc.catchWhileOpen && doc.tags.isNotEmpty())
        runCatching {
            if (want) adapter.enableReaderMode(a, callback, FLAGS, Bundle().apply { putInt(NfcAdapter.EXTRA_READER_PRESENCE_CHECK_DELAY, 300) })
            else adapter.disableReaderMode(a)
        }
    }

    private val callback = NfcAdapter.ReaderCallback { tag -> handle(tag) }

    private fun handle(tag: Tag) {
        val read = readOf(tag)
        listener?.let { it(read, tag); return }
        val a = current?.get() ?: return
        scope.launch {
            val out = NfcRunner.tap(a, read)
            if (out.unknown && NfcStore.value(a).answerUnknown) NfcTapActivity.ask(a, read)
        }
    }

    /** What a tag says, without writing anything. */
    fun readOf(tag: Tag): TagRead {
        val ndef = Ndef.get(tag)
        val bytes = runCatching { ndef?.cachedNdefMessage?.toByteArray() }.getOrNull()
        val techs = tag.techList.map { it.substringAfterLast('.') }
        val formatable = techs.contains("NdefFormatable")
        return TagRead.of(
            tag.id, bytes, techs,
            capacity = runCatching { ndef?.maxSize ?: 0 }.getOrDefault(0),
            writable = runCatching { ndef?.isWritable == true }.getOrDefault(false) || formatable,
        )
    }

    override fun onActivityResumed(activity: Activity) { current = WeakReference(activity); apply(activity) }

    override fun onActivityPaused(activity: Activity) {
        if (current?.get() === activity) current = null
        runCatching { NfcAdapter.getDefaultAdapter(activity)?.disableReaderMode(activity) }
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
    override fun onActivityStarted(activity: Activity) {}
    override fun onActivityStopped(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
    override fun onActivityDestroyed(activity: Activity) {}
}

/** How writing or locking a tag went, in words for the screen. */
sealed class Written(val ok: Boolean, val text: String) {
    data object Done : Written(true, "Written. Tap it to try it.")
    data object Locked : Written(true, "Written and locked.")
    data object ReadOnly : Written(false, "This tag is locked, so it cannot be written. It still works by its own id.")
    data class TooSmall(val need: Int, val has: Int) : Written(false, "This tag is too small: it needs $need bytes and holds $has.")
    data object Lost : Written(false, "Lost the tag. Hold it still against the phone and try again.")
    data object NotNdef : Written(false, "This kind of tag cannot be written. It still works by its own id.")
    data object CannotLock : Written(false, "Written, but this tag cannot be locked.")
    data object Failed : Written(false, "Could not write the tag. Try again, or use another tag.")
}

/** Writes and locks tags. Called on the reader's own thread, never the main one. */
object NfcWriter {
    fun write(tag: Tag, bytes: ByteArray, lock: Boolean): Written {
        val msg = try { NdefMessage(bytes) } catch (_: FormatException) { return Written.Failed }
        Ndef.get(tag)?.let { n ->
            return try {
                n.connect()
                when {
                    !n.isWritable -> Written.ReadOnly
                    n.maxSize < bytes.size -> Written.TooSmall(bytes.size, n.maxSize)
                    else -> {
                        n.writeNdefMessage(msg)
                        when {
                            !lock -> Written.Done
                            !n.canMakeReadOnly() -> Written.CannotLock
                            n.makeReadOnly() -> Written.Locked
                            else -> Written.CannotLock
                        }
                    }
                }
            } catch (_: IOException) { Written.Lost } catch (_: FormatException) { Written.Failed } catch (_: Exception) { Written.Failed }
            finally { runCatching { n.close() } }
        }
        NdefFormatable.get(tag)?.let { f ->
            return try {
                f.connect()
                if (lock) { f.formatReadOnly(msg); Written.Locked } else { f.format(msg); Written.Done }
            } catch (_: IOException) { Written.Lost } catch (_: FormatException) { Written.Failed } catch (_: Exception) { Written.Failed }
            finally { runCatching { f.close() } }
        }
        return Written.NotNdef
    }

    /** Locks a tag that is already written. */
    fun lock(tag: Tag): Written {
        val n = Ndef.get(tag) ?: return Written.NotNdef
        return try {
            n.connect()
            when {
                !n.isWritable -> Written.ReadOnly
                !n.canMakeReadOnly() -> Written.CannotLock
                n.makeReadOnly() -> Written.Locked
                else -> Written.CannotLock
            }
        } catch (_: IOException) { Written.Lost } catch (_: Exception) { Written.Failed }
        finally { runCatching { n.close() } }
    }
}
