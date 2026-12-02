package app.obsi.core.share

import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import app.obsi.core.Brand
import app.obsi.core.data.VocabWord
import app.obsi.core.data.Vocabulary
import app.obsi.core.data.storeJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer

/**
 * One vocabulary for every Obsi app. Each app hands its words (with removals) to the others through the
 * same guarded door as the highlights, and takes theirs when it comes to the front. Other devices get the
 * words through the vault, as a [DeviceSync] collection.
 */
object SharedVocab {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val list = ListSerializer(VocabWord.serializer())
    private var started = false

    internal fun cursor(context: Context): Cursor = MatrixCursor(arrayOf("json"), 1).apply {
        addRow(arrayOf<Any>(storeJson.encodeToString(list, Vocabulary.get(context).everything())))
    }

    fun read(context: Context, from: app.obsi.core.ObsiApp): List<VocabWord> = runCatching {
        context.contentResolver.query(Uri.parse("content://${SharedHighlights.authority(from)}/vocab"), null, null, null, null)?.use { c ->
            if (!c.moveToFirst()) emptyList() else storeJson.decodeFromString(list, c.getString(0))
        }.orEmpty()
    }.getOrDefault(emptyList())

    /** Takes the newest words from the other Obsi apps on this phone. True when anything changed. */
    suspend fun pull(context: Context): Boolean = withContext(Dispatchers.IO) {
        val vocab = Vocabulary.get(context)
        var changed = false
        Brand.others.filter { it.installed(context) }.forEach { other ->
            val theirs = read(context, other)
            if (theirs.isNotEmpty() && vocab.merge(theirs)) changed = true
        }
        changed
    }

    /** Pulls when the app comes to the front, and adds the words to the vault sync. Called by ObsiStart. */
    fun start(context: Context) {
        if (started) return
        started = true
        val app = context.applicationContext
        val vocab = Vocabulary.get(app)
        DeviceSync.add(DeviceSync.Collection("vocabulary", VocabWord.serializer(), { it.key }, { vocab.words.value }, { vocab.replaceVisible(it) }, vocab.words))
        runCatching {
            androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
                override fun onStart(owner: androidx.lifecycle.LifecycleOwner) { scope.launch { runCatching { pull(app) } } }
            })
        }
    }
}
