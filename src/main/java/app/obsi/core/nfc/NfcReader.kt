package app.obsi.core.nfc

import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.nfc.FormatException
import android.nfc.NdefMessage
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.tech.Ndef
import android.nfc.tech.NdefFormatable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.IOException
import java.lang.ref.WeakReference

/**
 * Reads tags while an Obsi app is on screen. Android would otherwise open a chooser (or the tag's own app); here the
 * open app takes the tag itself and runs it at once. On only when there is a tag set up (or the Tags screen is
 * listening), so an app with no tags never gets in the way of anything else on the phone. Set up once for the whole
 * app in [start]: every activity is covered, with no code in the app's own screens.
 *
 * Catching while open uses Android's foreground dispatch, which leaves tap-to-pay (card emulation) working while an
 * Obsi app is on screen; the tag comes back to the screen as a new intent, taken here through the activity's
 * new-intent listener. Reader mode, which turns tap-to-pay off, is used only while the Tags screen finds, writes or
 * links a tag. The tap screens ([NfcTapActivity], [NfcAskActivity], [NfcRunActivity]) never read. A tag still in the
 * field when reading starts over is not run again ([ReadGate]).
 */
object NfcReader : Application.ActivityLifecycleCallbacks {
    private var current: WeakReference<Activity>? = null
    @Volatile private var listener: ((TagRead, Tag) -> Unit)? = null
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val gate = ReadGate()
    private const val FLAGS = NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or NfcAdapter.FLAG_READER_NFC_F or NfcAdapter.FLAG_READER_NFC_V
    /** Marks the intents foreground dispatch sends back, so no other new intent is taken for a tag. */
    private const val EXTRA_CAUGHT = "app.obsi.nfc.CAUGHT"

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

    /** True when a read of [uid] is a new tap, not the same tag found again. Also for the tap screen Android opens. */
    internal fun fresh(uid: String): Boolean = gate.pass(uid, System.currentTimeMillis())

    /** The tap screens show a sheet or run a tap; they never read tags themselves. */
    private fun quiet(a: Activity) = a is NfcTapActivity || a is NfcAskActivity || a is NfcRunActivity

    private fun apply(a: Activity) {
        val adapter = runCatching { NfcAdapter.getDefaultAdapter(a) }.getOrNull() ?: return
        if (quiet(a)) { off(adapter, a); return }
        val listening = listener != null
        val doc = NfcStore.value(a)
        // Foreground dispatch hands the tag back as a new intent, which only a ComponentActivity lets core hear.
        val catching = !listening && doc.catchWhileOpen && doc.tags.isNotEmpty() && a is ComponentActivity
        val now = System.currentTimeMillis()
        if (listening) {
            runCatching { adapter.disableForegroundDispatch(a) }
            runCatching { adapter.enableReaderMode(a, callback, FLAGS, Bundle().apply { putInt(NfcAdapter.EXTRA_READER_PRESENCE_CHECK_DELAY, 300) }) }
            gate.armed(now)
        } else {
            runCatching { adapter.disableReaderMode(a) }
            if (catching) {
                runCatching { adapter.enableForegroundDispatch(a, pendingFor(a), null, null) }
                gate.armed(now)
            } else runCatching { adapter.disableForegroundDispatch(a) }
        }
    }

    private fun off(adapter: NfcAdapter, a: Activity) {
        runCatching { adapter.disableReaderMode(a) }
        runCatching { adapter.disableForegroundDispatch(a) }
    }

    /** Where foreground dispatch sends a tag: back to the same screen, as a new intent (no new screen opens). */
    private fun pendingFor(a: Activity): PendingIntent {
        val i = Intent(a, a.javaClass).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(EXTRA_CAUGHT, true)
        // Mutable from Android 12: the NFC service fills in the tag.
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
        return PendingIntent.getActivity(a, 0, i, flags)
    }

    private val callback = NfcAdapter.ReaderCallback { tag -> handle(tag) }

    /** A new intent on an app screen: a tag foreground dispatch caught, or anything else (left alone). */
    private fun caught(a: Activity, intent: Intent) {
        if (!intent.getBooleanExtra(EXTRA_CAUGHT, false)) return
        val tag = tagOf(intent) ?: return
        // The screen is paused while Android hands it the intent, so it is not [current] yet: run against it.
        handle(tag, a)
    }

    private fun handle(tag: Tag, from: Activity? = null) {
        val read = readOf(tag)
        listener?.let { gate.saw(read.uid, System.currentTimeMillis()); it(read, tag); return }
        if (!fresh(read.uid)) return
        val a = from ?: current?.get() ?: return
        scope.launch {
            val out = NfcRunner.tap(a, read)
            if (out.unknown && NfcRules.askUnknown(NfcStore.value(a))) NfcAskActivity.ask(a, read)
        }
    }

    /** The tag an NFC intent carries, or null when it carries none (an intent made up by some other app). */
    internal fun tagOf(intent: Intent): Tag? {
        @Suppress("DEPRECATION")
        return runCatching {
            if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(NfcAdapter.EXTRA_TAG, Tag::class.java) else intent.getParcelableExtra(NfcAdapter.EXTRA_TAG)
        }.getOrNull()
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
        runCatching { NfcAdapter.getDefaultAdapter(activity)?.let { off(it, activity) } }
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
        if (quiet(activity)) return
        (activity as? ComponentActivity)?.addOnNewIntentListener { intent -> caught(activity, intent) }
    }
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
