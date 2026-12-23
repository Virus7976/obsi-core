package app.obsi.core.nfc

import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import app.obsi.core.Brand
import app.obsi.core.ObsiApp
import app.obsi.core.share.SharedHighlights
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The NFC tags, kept once per app and the same in all of them. Every Obsi app keeps a copy in its own files
 * (nfc-tags.json). A change in one app is handed to the others at once through the guarded share provider
 * ([PUT]); an app that was off when it happened takes the newest copy when its Tags screen opens ([pull]).
 * Copies are merged per tag, newest edit first (see [NfcModel.merge]), so nothing is lost when two apps change
 * different tags. Tag ids and recipes never leave the phone, except in a file you export yourself.
 */
object NfcStore {
    /** The share provider path that hands this app's copy to another Obsi app. */
    const val PATH = "nfc"
    /** The share provider call that takes another app's copy in. */
    const val PUT = "nfc.put"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _doc = MutableStateFlow(NfcDoc())
    val doc: StateFlow<NfcDoc> = _doc.asStateFlow()
    @Volatile private var file: File? = null
    private val lock = Any()

    private fun fileOf(context: Context) = File(context.applicationContext.filesDir, "nfc-tags.json")

    /** Reads the file once. Small, so it is fine on any thread. */
    fun load(context: Context) {
        if (file != null) return
        synchronized(lock) {
            if (file != null) return
            val f = fileOf(context)
            val read = runCatching { if (f.exists()) NfcModel.decode(f.readText()) else null }.getOrNull()
                ?: runCatching { File(f.path + ".bak").takeIf { it.exists() }?.readText()?.let(NfcModel::decode) }.getOrNull()
            if (read != null) _doc.value = read
            file = f
        }
    }

    /** The tags now. */
    fun value(context: Context): NfcDoc { load(context); return _doc.value }

    /** True when at least one tag is set up, so the apps read tags while they are open. */
    fun hasTags(context: Context): Boolean = value(context).tags.isNotEmpty()

    /** Changes the tags, saves them and hands them to the other apps. [share] false keeps it to this app. */
    fun edit(context: Context, share: Boolean = true, change: (NfcDoc) -> NfcDoc): NfcDoc {
        load(context)
        val after = synchronized(lock) {
            val before = _doc.value
            val next = change(before)
            if (next == before) return before
            _doc.value = next
            save(next)
            if ((before.tags.isEmpty() != next.tags.isEmpty()) || before.catchWhileOpen != next.catchWhileOpen) NfcReader.refresh()
            next
        }
        if (share) push(context)
        return after
    }

    private fun save(doc: NfcDoc) {
        val f = file ?: return
        runCatching {
            val text = NfcModel.encode(doc)
            val tmp = File(f.path + ".tmp")
            tmp.writeText(text)
            if (f.exists()) f.copyTo(File(f.path + ".bak"), overwrite = true)
            if (!tmp.renameTo(f)) { f.writeText(text); tmp.delete() }
        }
    }

    /** Hands this app's copy to every other Obsi app on the phone. Quiet when one is missing or old. */
    fun push(context: Context) {
        val ctx = context.applicationContext
        val text = NfcModel.encode(_doc.value)
        scope.launch {
            for (other in Brand.others) {
                if (!other.installed(ctx)) continue
                runCatching { ctx.contentResolver.call(uri(other), PUT, text, null) }
            }
        }
    }

    /** Takes the other apps' copies in. True when something changed. */
    suspend fun pull(context: Context): Boolean = withContext(Dispatchers.IO) {
        load(context)
        var changed = false
        for (other in Brand.others) {
            if (!other.installed(context)) continue
            val theirs = runCatching {
                context.contentResolver.query(uri(other), null, null, null, null)?.use { c ->
                    if (c.moveToFirst()) NfcModel.decode(c.getString(0).orEmpty()) else null
                }
            }.getOrNull() ?: continue
            if (take(theirs)) changed = true
        }
        changed
    }

    /** Merges [theirs] into this app's copy and saves it. Not handed on: the sender already told everyone. */
    private fun take(theirs: NfcDoc): Boolean = synchronized(lock) {
        val before = _doc.value
        val merged = NfcModel.merge(before, theirs)
        if (merged == before) return false
        _doc.value = merged
        save(merged)
        if (before.tags.isEmpty() != merged.tags.isEmpty()) NfcReader.refresh()
        true
    }

    private fun uri(other: ObsiApp) = Uri.parse("content://${SharedHighlights.authority(other)}/$PATH")

    /** The share provider's answer to [PATH]. */
    internal fun cursor(context: Context): Cursor = MatrixCursor(arrayOf("json"), 1).apply {
        addRow(arrayOf<Any>(NfcModel.encode(value(context))))
    }

    /** The share provider's [PUT]: another Obsi app's copy. */
    internal fun put(context: Context, text: String?) {
        load(context)
        val theirs = text?.let(NfcModel::decode) ?: return
        take(theirs)
    }
}
