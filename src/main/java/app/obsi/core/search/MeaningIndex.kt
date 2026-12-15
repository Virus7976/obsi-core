package app.obsi.core.search

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.security.MessageDigest

/** One thing search looks through: a highlight, with its words, your note, its context, where it is from and tags. */
data class SearchItem(
    val id: String,
    val text: String,
    val note: String = "",
    val context: String = "",
    val source: String = "",
    val tags: List<String> = emptyList(),
    /** More words a search can match, like the author or the place. */
    val more: String = "",
) {
    /** Everything a typed search looks in, as Clips does. */
    val haystack: String by lazy { listOf(text, note, context, source, more, tags.joinToString(" ") { "#$it" }).joinToString("\n") }
}

/**
 * Meaning search on the phone: gets the small model once, keeps a meaning vector for each highlight, and finds
 * the highlights closest in meaning to a search. No AI, no key, no tokens. A copy of the Clips plugin's
 * src/meaning.ts. Nothing loads until a search needs it, and each highlight's meaning is 128 bytes.
 */
object MeaningIndex {
    // One fixed version of the model, so every device gets the same bytes.
    private const val REV = "9b3cff412d30be9ae8603fe10224c224f3401869"
    private const val BASE = "https://huggingface.co/minishlab/potion-base-4M/resolve/$REV/"
    private const val MODEL_SHA = "8a7140edd17ffab30ddcff1135eda127df57abfae856203dbd7b3d061295c31a"
    private const val MODEL_SIZE = 15118424
    private const val VOCAB_SHA = "1394523a67ddd404a825428018c0582a6998bcfa044ecbcbf1f4d71adb94c61c"
    private const val KEPT = "potion-base-4M.bin"
    private const val KEPT_VOCAB = "vocab.txt"

    const val GET_MB = 15
    const val KEEP_MB = 4

    /** "idle": the model is on the phone but not loaded. It loads the first time it is needed. */
    enum class State { Off, Missing, Idle, Getting, Loading, Ready, Failed }

    private val _state = MutableStateFlow(State.Off)
    val state: StateFlow<State> = _state.asStateFlow()
    var error = ""
        private set

    private var model: StaticModel? = null
    private var folder: File? = null
    private var job: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private class Vec(val text: String, val more: String, val tags: List<String>, val v: ByteArray?)
    private val vecs = HashMap<String, Vec>()

    val ready: Boolean get() = model != null && _state.value == State.Ready

    /** Turned on, but the model is still on its way. */
    val waking: Boolean get() = model == null && _state.value in setOf(State.Idle, State.Getting, State.Loading, State.Missing)

    private fun set(s: State, e: String = "") { error = e; _state.value = s }

    /** When the app opens: only looks for the files. Nothing is loaded or downloaded until it is needed. */
    fun start(context: Context) {
        val f = File(context.filesDir, "meaning")
        folder = f
        if (!SearchSettings.get(context).meaning) { set(State.Off); return }
        if (model != null) return
        set(if (File(f, KEPT).exists() && File(f, KEPT_VOCAB).exists()) State.Idle else State.Missing)
    }

    /** Loads the model, or gets it first when the phone has none. */
    fun wake(context: Context) {
        if (folder == null) start(context)
        if (model != null || job?.isActive == true || !SearchSettings.get(context).meaning || _state.value == State.Failed) return
        val f = folder ?: return
        job = scope.launch {
            try {
                if (!File(f, KEPT).exists() || !File(f, KEPT_VOCAB).exists()) get(f)
                set(State.Loading)
                val packed = Embed.unpack(File(f, KEPT).readBytes())
                val words = File(f, KEPT_VOCAB).readText().split(Regex("\r?\n"))
                synchronized(vecs) { vecs.clear() }
                model = StaticModel(packed, WordPiece(words))
                set(State.Ready)
            } catch (e: Throwable) {
                model = null
                set(State.Failed, e.message ?: "Could not get the meaning model.")
            }
        }
    }

    /** Try again after it failed. */
    fun retry(context: Context) {
        if (_state.value == State.Failed) set(State.Missing)
        wake(context)
    }

    /** Downloads the model once (15 MB), checks it, and keeps a small copy (4 MB). */
    private fun get(f: File) {
        set(State.Getting)
        fun fetch(url: String): ByteArray {
            val r = app.obsi.core.ai.Ai.http.newCall(okhttp3.Request.Builder().url(url).build()).execute()
            r.use { if (!it.isSuccessful) error("Could not get the model (${it.code})."); return it.body!!.bytes() }
        }
        val model = fetch(BASE + "model.safetensors")
        val vocab = fetch(BASE + "vocab.txt")
        if (model.size != MODEL_SIZE) error("The download was cut short. Try again.")
        if (sha(model) != MODEL_SHA || sha(vocab) != VOCAB_SHA) error("The download is not the right file.")
        val (rows, dim, data) = Embed.readSafetensors(model)
        f.mkdirs()
        File(f, "$KEPT.part").writeBytes(Embed.pack(rows, dim, data))
        File(f, "$KEPT.part").renameTo(File(f, KEPT))
        File(f, KEPT_VOCAB).writeBytes(vocab)
    }

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    /** Deletes the model from the phone. */
    fun remove(context: Context) {
        job?.cancel()
        model = null
        synchronized(vecs) { vecs.clear() }
        File(context.filesDir, "meaning").deleteRecursively()
        set(State.Off)
    }

    /** After the setting changes. Off frees the memory at once. */
    fun turned(context: Context, on: Boolean) {
        if (!on) { job?.cancel(); model = null; synchronized(vecs) { vecs.clear() }; set(State.Off) } else start(context)
    }

    fun embed(text: String, maxPieces: Int = 2048): FloatArray? = model?.embed(text, maxPieces)

    /** The item's meaning, made once and again only when its words or tags change. */
    private fun vector(m: StaticModel, c: SearchItem): ByteArray? {
        // The words first, then your note and the context, so a search by topic finds a short quote.
        val more = listOf(c.note, c.context).joinToString("\n").trim()
        synchronized(vecs) {
            val have = vecs[c.id]
            if (have != null && have.text == c.text && have.more == more && have.tags == c.tags) return have.v
        }
        val f = m.embed(c.text + "\n" + more + "\n" + c.tags.joinToString(" "))
        val v = f?.let { a -> ByteArray(a.size) { i -> kotlin.math.floor(a[i] * 127 + 0.5f).toInt().toByte() } }
        synchronized(vecs) { vecs[c.id] = Vec(c.text, more, c.tags, v) }
        return v
    }

    class Near(val item: SearchItem, val sim: Float)

    /**
     * The items closest in meaning, best first, past [min]. The first call loads the model and returns nothing;
     * watch [state] to search again when it is ready.
     */
    fun near(context: Context, what: String, pool: List<SearchItem>, skip: Set<String> = emptySet(), limit: Int = 40, maxPieces: Int = 2048, min: Float = SearchSettings.get(context).nearCut): List<Near> {
        val m = model
        if (m == null) { wake(context); return emptyList() }
        val q = m.embed(what, maxPieces) ?: return emptyList()
        val out = ArrayList<Near>()
        for (c in pool) {
            if (c.id in skip) continue
            val v = vector(m, c) ?: continue
            var s = 0f
            for (i in v.indices) s += q[i] * v[i]
            val sim = s / 127f
            if (sim >= min) out.add(Near(c, sim))
        }
        out.sortByDescending { it.sim }
        return out.take(limit)
    }
}
