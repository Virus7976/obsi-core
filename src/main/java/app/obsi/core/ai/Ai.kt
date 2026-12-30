package app.obsi.core.ai

import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import app.obsi.core.Brand
import app.obsi.core.data.HttpWords
import app.obsi.core.data.JsonFileStore
import app.obsi.core.share.SharedHighlights
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.util.concurrent.TimeUnit

/** How a service is spoken to. Most speak the OpenAI chat API; Anthropic has its own. */
enum class AiStyle { OpenAi, Anthropic }

/**
 * The AI services the Obsi apps can use. You bring your own key. [defaultModel] is picked when the
 * service lists it; you can pick any other from the service's own list.
 */
enum class AiProvider(
    val id: String,
    val title: String,
    val blurb: String,
    val baseUrl: String,
    /** Where you make a key. */
    val keyPage: String,
    val style: AiStyle = AiStyle.OpenAi,
    val defaultModel: String = "",
    /** Models to prefer, in order, when [defaultModel] is not in the list. A model id that contains one wins. */
    val prefer: List<String> = emptyList(),
    val needsKey: Boolean = true,
    /** You type the address: your own server. */
    val needsUrl: Boolean = false,
    /** A model that turns speech into a transcript with word times, when the service has one. */
    val speechModel: String = "",
    /** What a key looks like, as a hint in the box. */
    val keyHint: String = "",
    /** A stronger model for big jobs, like linking every highlight of a book. Blank: the everyday model. */
    val bigModel: String = "",
) {
    OpenRouter(
        "openrouter", "OpenRouter", "One key for models from every company. Also makes transcripts. Pay as you go.",
        "https://openrouter.ai/api/v1", "https://openrouter.ai/settings/keys",
        defaultModel = "anthropic/claude-haiku-5.5", prefer = listOf("claude-haiku-5", "gemini-3.5-flash", "gpt-5-mini"), speechModel = "openai/whisper-large-v3", keyHint = "sk-or-…",
        bigModel = "anthropic/claude-sonnet-5.5",
    ),
    Anthropic(
        "anthropic", "Anthropic", "Claude models, from the company that makes them.",
        "https://api.anthropic.com/v1", "https://console.anthropic.com/settings/keys", AiStyle.Anthropic,
        defaultModel = "claude-opus-5-5", keyHint = "sk-ant-…",
    ),
    OpenAi(
        "openai", "OpenAI", "GPT models. Also makes transcripts.",
        "https://api.openai.com/v1", "https://platform.openai.com/api-keys",
        prefer = listOf("gpt-5-mini", "gpt-5", "gpt-4.1-mini", "gpt-4o-mini"), speechModel = "whisper-1", keyHint = "sk-…", bigModel = "gpt-5",
    ),
    Google(
        "google", "Google Gemini", "Gemini models. Has a free tier.",
        "https://generativelanguage.googleapis.com/v1beta/openai", "https://aistudio.google.com/apikey",
        defaultModel = "gemini-2.5-flash", prefer = listOf("gemini-2.5-flash", "gemini-flash"), keyHint = "AIza…",
    ),
    Groq(
        "groq", "Groq", "Very fast open models. Also makes transcripts. Has a free tier.",
        "https://api.groq.com/openai/v1", "https://console.groq.com/keys",
        defaultModel = "llama-3.3-70b-versatile", prefer = listOf("llama-3.3-70b", "llama"), speechModel = "whisper-large-v3", keyHint = "gsk_…",
    ),
    Mistral(
        "mistral", "Mistral", "Models from Europe.",
        "https://api.mistral.ai/v1", "https://console.mistral.ai/api-keys",
        defaultModel = "mistral-small-latest", prefer = listOf("mistral-small", "mistral-medium"),
    ),
    DeepSeek(
        "deepseek", "DeepSeek", "Low-cost models.",
        "https://api.deepseek.com/v1", "https://platform.deepseek.com/api_keys", defaultModel = "deepseek-chat", keyHint = "sk-…",
    ),
    XAi(
        "xai", "xAI", "Grok models.",
        "https://api.x.ai/v1", "https://console.x.ai", prefer = listOf("grok-3-mini", "grok"), keyHint = "xai-…",
    ),
    Ollama(
        "ollama", "Ollama", "Models on your own computer. Free and private. The computer must be on.",
        "http://192.168.1.10:11434/v1", "https://ollama.com/download", needsKey = false, needsUrl = true,
    ),
    Custom(
        "custom", "Other service", "Any service that speaks the OpenAI chat API, like LM Studio or your own server.",
        "", "", needsKey = false, needsUrl = true, speechModel = "whisper-1",
    );

    val makesTranscripts: Boolean get() = speechModel.isNotBlank()

    companion object {
        fun of(id: String): AiProvider? = entries.firstOrNull { it.id == id }
    }
}

/** Your AI setup. Kept per service, so a key stays when you try another service. */
@Serializable
data class AiConfig(
    /** The service the apps use. Blank: AI is off. */
    val provider: String = "",
    val keys: Map<String, String> = emptyMap(),
    val models: Map<String, String> = emptyMap(),
    /** The model for big jobs, per service. Blank: the service's own pick, else the everyday model. */
    val bigModels: Map<String, String> = emptyMap(),
    /**
     * A job that uses another service than [provider]: job id (see [AiJob]) to that service's id.
     * The model is that service's model for the job. Missing: the job uses [provider].
     */
    val jobServices: Map<String, String> = emptyMap(),
    val urls: Map<String, String> = emptyMap(),
    /** The service that makes transcripts. Blank: the same as [provider] when it can, else none. */
    val speechProvider: String = "",
    /** Tag ideas: "auto" shows them by themselves when you add a quote, "ask" waits for a tap. */
    val tagIdeas: String = "auto",
    /** Fields you fill by hand when you save (like "Big Idea"): "ask" waits for a tap, "auto" fills an empty one by itself. */
    val fillIns: String = "ask",
    /** "Which colour?" in the text menu: explains which highlight colour picked words get, and why. */
    val coach: Boolean = true,
    /** Word notes: a note in the vault's Words folder for each word you save in this app, like the Spaced Writing plugin makes. */
    val wordNotes: Boolean = true,
    /** Context under each highlight, written once by AI from the text before it: "full", "short" or "off". */
    val highlightContext: String = "full",
    /** The model on the phone: "auto" is used when no service works (no internet, or the service fails), "off" never. */
    val onPhone: String = "auto",
    /** Big jobs think before they answer, where the service can (DeepSeek). Better links, more tokens. Small jobs never do. */
    val thinkBig: Boolean = true,
    /** Highlight colours, checked while context is made: "suggest" shows a better colour to take, "fix" changes it (with Undo), "off" never. */
    val colourFix: String = "suggest",
    /** Auto: tags, fields, word notes and context are done by themselves, with Undo, in every Obsi app. See [AiAuto]. */
    val auto: Boolean = false,
    val updatedAt: Long = 0L,
) {
    val service: AiProvider? get() = AiProvider.of(provider)
    fun key(p: AiProvider): String = keys[p.id].orEmpty().trim()
    fun model(p: AiProvider): String = models[p.id].orEmpty().ifBlank { p.defaultModel }
    fun bigModel(p: AiProvider): String = bigModels[p.id].orEmpty().ifBlank { p.bigModel }.ifBlank { model(p) }

    /** True when [p] has what it needs to answer: a key (when it needs one), an address and a model. */
    fun usableService(p: AiProvider): Boolean = (!p.needsKey || key(p).isNotBlank()) && (!p.needsUrl || url(p).isNotBlank()) && model(p).isNotBlank()

    /** The service and model that do [job]. Its own service when that one is set up, else the main one. */
    fun route(job: AiJob): Pair<AiProvider, String>? {
        val own = AiProvider.of(jobServices[job.id].orEmpty())?.takeIf { usableService(it) }
        val p = own ?: service?.takeIf { usableService(it) } ?: return null
        return p to if (job == AiJob.Big) bigModel(p) else model(p)
    }
    fun url(p: AiProvider): String = urls[p.id].orEmpty().ifBlank { p.baseUrl }.trim().trimEnd('/')

    /** A service picked and ready to use. */
    val ready: Boolean get() = service?.let { p -> (!p.needsKey || key(p).isNotBlank()) && (!p.needsUrl || url(p).isNotBlank()) && model(p).isNotBlank() } == true

    /** The service that makes transcripts, when there is one with a key. */
    val speech: AiProvider? get() {
        val p = AiProvider.of(speechProvider) ?: service?.takeIf { it.makesTranscripts }
        return p?.takeIf { it.makesTranscripts && (!it.needsKey || key(it).isNotBlank()) }
    }
}

/** The jobs AI does, each of which can use its own service and model. */
enum class AiJob(val id: String, val title: String, val blurb: String) {
    Everyday("everyday", "Everyday", "Tag ideas, filling in fields, word notes."),
    Big("big", "Big jobs", "Linking all the highlights of a book, video or lesson."),
}

/** A model a service offers. */
data class AiModel(val id: String, val name: String, val note: String = "")

open class AiException(message: String) : Exception(message)

/**
 * The service's content filter stopped the answer (DeepSeek: finish_reason "content_filter", the text wiped). Asking
 * the same thing again is refused again, so it is never retried as is: [Analysis] asks again in smaller pieces.
 */
class AiFiltered(message: String) : AiException(message)

/** The AI setup on this phone, shared by every Obsi app. */
class AiStore(private val context: Context) : JsonFileStore<AiConfig>(File(context.filesDir, "ai.json")) {
    private val _state = MutableStateFlow(readOrNull() ?: AiConfig())
    val state: StateFlow<AiConfig> = _state.asStateFlow()
    val value: AiConfig get() = _state.value
    // The file is locked: it holds the service keys.
    override fun encode(value: AiConfig) = app.obsi.core.data.Secrets.seal(Ai.json.encodeToString(AiConfig.serializer(), value))
    override fun decode(text: String) = Ai.json.decodeFromString(AiConfig.serializer(), app.obsi.core.data.Secrets.open(text))

    fun update(block: (AiConfig) -> AiConfig) {
        _state.update { block(it).copy(updatedAt = System.currentTimeMillis()) }
        persist(_state.value)
        Ai.recheck(context)
    }

    /** Takes a newer setup from another Obsi app, as it is. */
    internal fun adopt(c: AiConfig) {
        if (c.updatedAt <= _state.value.updatedAt) return
        _state.value = c
        persist(c)
        Ai.recheck(context)
    }
}

object Ai {
    internal val json = Json { ignoreUnknownKeys = true; isLenient = true; encodeDefaults = true; explicitNulls = false }

    @Volatile private var store: AiStore? = null
    fun store(context: Context): AiStore = store ?: synchronized(this) {
        store ?: AiStore(context.applicationContext).also { store = it; watchNetwork(context.applicationContext); recheck(context) }
    }

    private val _usable = MutableStateFlow(false)
    /**
     * Some AI works right now: a service with the internet up, or a model on the phone. When nothing
     * works, the AI parts of the apps are hidden, and Settings › AI says why.
     */
    val usable: StateFlow<Boolean> = _usable.asStateFlow()

    /** Readable anywhere, also outside a screen. */
    val readyNow: Boolean get() = _usable.value

    @Volatile var online: Boolean = true
        private set

    /** Works out [usable] again, after the setup, the network or the phone's model changed. */
    fun recheck(context: Context) {
        val c = store(context).value
        val phone = c.onPhone != "off" && OnPhone.state.value.ready
        _usable.value = (c.ready && (online || c.service?.needsUrl == true)) || phone
    }

    /** Which one answers now, for Settings: "service", "phone" or "" for none. */
    fun using(context: Context): String {
        val c = store(context).value
        return when {
            c.ready && (online || c.service?.needsUrl == true) -> "service"
            c.onPhone != "off" && OnPhone.state.value.ready -> "phone"
            else -> ""
        }
    }

    private fun watchNetwork(ctx: Context) {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager ?: return
        fun now() = cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        online = runCatching { now() }.getOrDefault(true)
        runCatching {
            cm.registerDefaultNetworkCallback(object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) { online = true; recheck(ctx) }
                override fun onLost(network: android.net.Network) { online = runCatching { now() }.getOrDefault(false); recheck(ctx) }
            })
        }
    }

    val http: OkHttpClient by lazy {
        OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(5, TimeUnit.MINUTES).callTimeout(6, TimeUnit.MINUTES).build()
    }

    /**
     * For long answers (a part of a deep analysis, a thinking join): DeepSeek writes about 20 to 60 tokens a second, so
     * 6000 tokens, or a join that thinks first, can take longer than [http]'s 6 minutes. Same connections, more time.
     */
    private val slowHttp: OkHttpClient by lazy { http.newBuilder().readTimeout(10, TimeUnit.MINUTES).callTimeout(20, TimeUnit.MINUTES).build() }

    /** True when an answer of [maxTokens] (thinking or not) may take longer than [http] waits. */
    internal fun longAnswer(maxTokens: Int, thinking: Boolean) = thinking || maxTokens > 4000

    // ---------- sharing between the apps ----------

    internal fun cursor(context: Context): Cursor = MatrixCursor(arrayOf("json"), 1).apply {
        val c = store(context).value
        if (c.updatedAt > 0) addRow(arrayOf<Any>(json.encodeToString(AiConfig.serializer(), c)))
    }

    /** The newest setup from the other Obsi apps comes here, so you set up AI once. */
    suspend fun pullFromOthers(context: Context) = withContext(Dispatchers.IO) {
        val newest = Brand.others.filter { it.installed(context) }.mapNotNull { other ->
            runCatching {
                context.contentResolver.query(Uri.parse("content://${SharedHighlights.authority(other)}/ai"), null, null, null, null)?.use { c ->
                    if (c.moveToFirst()) json.decodeFromString(AiConfig.serializer(), c.getString(0)) else null
                }
            }.getOrNull()
        }.maxByOrNull { it.updatedAt } ?: return@withContext
        store(context).adopt(newest)
    }

    // ---------- the models a service offers ----------

    suspend fun models(c: AiConfig, p: AiProvider): List<AiModel> = withContext(Dispatchers.IO) {
        val base = c.url(p)
        if (base.isBlank()) throw AiException("Type the address of the service first.")
        val req = Request.Builder().url("$base/models").apply { auth(this, c, p) }.build()
        val body = call(req, p)
        val data = json.parseToJsonElement(body).jsonObject["data"]?.jsonArray
            ?: json.parseToJsonElement(body).jsonObject["models"]?.jsonArray ?: JsonArray(emptyList())
        data.mapNotNull { it as? JsonObject }.mapNotNull { m ->
            val id = (m["id"] ?: m["name"])?.jsonPrimitive?.contentOrNull?.removePrefix("models/") ?: return@mapNotNull null
            // Speech, picture and embedding models cannot answer a question.
            if (listOf("whisper", "tts", "embed", "dall-e", "moderation", "image", "audio", "realtime", "transcribe", "guard").any { id.contains(it, true) }) return@mapNotNull null
            val name = (m["display_name"] ?: m["name"])?.jsonPrimitive?.contentOrNull?.takeIf { it != id }.orEmpty()
            price(m)?.let { AiLedger.learnPrices(mapOf(id to it)) }
            AiModel(id, name.ifBlank { id }, note(m))
        }.distinctBy { it.id }.sortedBy { it.name.lowercase() }
    }

    /** A model's prices per million tokens, when the service lists them (OpenRouter gives dollars per token). */
    private fun price(m: JsonObject): AiLedger.Price? {
        val p = m["pricing"] as? JsonObject ?: return null
        fun per(k: String) = (p[k] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.times(1_000_000)
        val inp = per("prompt") ?: return null
        val out = per("completion") ?: return null
        return AiLedger.Price(inp, per("input_cache_read") ?: inp, out)
    }

    /** "$0.30 / $2.50 per 1M words in / out", when the service says (OpenRouter does). */
    private fun note(m: JsonObject): String {
        val price = m["pricing"] as? JsonObject ?: return ""
        fun per(k: String) = price[k]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()?.times(1_000_000)
        val inp = per("prompt") ?: return ""
        val out = per("completion") ?: return ""
        if (inp == 0.0 && out == 0.0) return "Free"
        fun f(d: Double) = if (d < 1) String.format(java.util.Locale.US, "$%.2f", d) else String.format(java.util.Locale.US, "$%.1f", d)
        return "${f(inp)} / ${f(out)}"
    }

    /** The model to use from a service's list: its default, else the first preferred one, else the first. */
    fun pickDefault(p: AiProvider, list: List<AiModel>): String? {
        if (list.isEmpty()) return null
        list.firstOrNull { it.id == p.defaultModel }?.let { return it.id }
        for (want in p.prefer) list.firstOrNull { it.id.contains(want, true) && !it.id.contains("preview", true) }?.let { return it.id }
        return list.first().id
    }

    // ---------- asking ----------

    /**
     * One question, one answer. [system] says how to answer, [user] is the question with its sources.
     * [fast] asks for a quick answer, for small jobs like picking a word. [jsonOut] asks for JSON only.
     */
    suspend fun ask(context: Context, system: String, user: String, fast: Boolean = false, jsonOut: Boolean = false, maxTokens: Int = 16000, big: Boolean = false): String =
        askFull(context, system, user, fast, jsonOut, maxTokens, big).text

    /**
     * Tokens one answer cost, as the service told: [input] in all (cached ones included), [cached] of those read from
     * the service's prompt cache (cheaper: DeepSeek's prompt_cache_hit_tokens, OpenAI's cached_tokens, Anthropic's
     * cache_read_input_tokens), [output] written. Zero when the service said nothing.
     */
    @Serializable
    data class Usage(val input: Int = 0, val cached: Int = 0, val output: Int = 0, val cost: Double = 0.0) {
        operator fun plus(o: Usage) = Usage(input + o.input, cached + o.cached, output + o.output, cost + o.cost)
    }

    /** One answer with what it cost. [model]: who answered ("DeepSeek deepseek-chat", "On the phone"). */
    class Answer(val text: String, val usage: Usage = Usage(), val model: String = "")

    /**
     * [ask], with what it cost. [cache]: the same [system] is sent many times in a row (the parts of one long text), so
     * mark it for the service's prompt cache where that needs marking (Anthropic, and Claude through OpenRouter).
     * DeepSeek, OpenAI and Gemini cache a repeated start by themselves. [think]: whether a thinking model may think
     * (null: big jobs do, as Settings say).
     */
    suspend fun askFull(
        context: Context, system: String, user: String, fast: Boolean = false, jsonOut: Boolean = false, maxTokens: Int = 16000,
        big: Boolean = false, cache: Boolean = false, think: Boolean? = null,
    ): Answer =
        withContext(Dispatchers.IO) {
            val c = store(context).value
            val p = c.service
            val usePhone = c.onPhone != "off"
            if (usePhone && OnPhone.state.value.builtIn < 0) runCatching { OnPhone.check(context) }
            val phone = usePhone && OnPhone.state.value.ready
            // 1. The service, when it is set up and the internet is up (a server at home needs no internet).
            var failed: AiException? = null
            val (rp, model) = c.route(if (big) AiJob.Big else AiJob.Everyday) ?: (p to "")
            if (rp != null && model.isNotBlank() && (online || rp.needsUrl)) {
                try {
                    val a = when (rp.style) {
                        AiStyle.Anthropic -> anthropic(c, rp, system, user, fast, maxTokens, model, cache)
                        AiStyle.OpenAi -> openAi(c, rp, system, user, jsonOut, maxTokens, model, think = (think ?: big) && c.thinkBig, cache = cache)
                    }
                    // Every call goes in the ledger (Settings › AI › What AI did), with the job it was for.
                    AiLedger.log(context, coroutineContext[AiMeter], rp.title, model, a.usage)
                    return@withContext Answer(a.text.trim().let { if (jsonOut) stripFence(it) else it }, a.usage, "${rp.title} $model")
                } catch (e: AiException) { failed = e }
            }
            // 2. The model on the phone.
            if (phone) {
                val text = OnPhone.ask(context, system, user, maxTokens).trim().let { if (jsonOut) stripFence(it) else it }
                AiLedger.log(context, coroutineContext[AiMeter], "On the phone", "", Usage())
                return@withContext Answer(text, model = "On the phone")
            }
            // 3. Nothing works: say why. The screens that call this show nothing.
            throw failed ?: AiException(
                when {
                    p == null -> "Set up AI first: Settings, then AI."
                    !c.ready -> "Finish setting up AI: Settings, then AI."
                    else -> "No internet, and no AI on this phone."
                },
            )
        }

    /** A short test, so the setup page can say it works. */
    suspend fun test(context: Context, service: AiProvider? = null): String = withContext(Dispatchers.IO) {
        val c = store(context).value
        val p = service ?: c.service ?: throw AiException("Pick a service first.")
        if (!c.usableService(p)) throw AiException("Finish setting up ${p.title} first.")
        val sys = "Answer in at most five words."; val q = "Say hello to a new user of a learning app."
        when (p.style) {
            AiStyle.Anthropic -> anthropic(c, p, sys, q, true, 300)
            AiStyle.OpenAi -> openAi(c, p, sys, q, false, 300)
        }.text.trim()
    }

    /** A short test of the model on the phone. */
    suspend fun testPhone(context: Context): String = OnPhone.ask(context, "Answer in at most five words.", "Say hello to a new user of a learning app.", 40).trim()

    private fun openAi(
        c: AiConfig, p: AiProvider, system: String, user: String, jsonOut: Boolean, maxTokens: Int, model: String = c.model(p),
        think: Boolean = false, cache: Boolean = false,
    ): Answer {
        // An empty answer gets one more try. A thinking model can spend the whole budget thinking: more room.
        // JSON mode can send nothing at all (DeepSeek says so in its docs): ask once more without it.
        val first = openAiOnce(c, p, system, user, jsonOut, maxTokens, model, think, cache)
        if (first.text.isNotBlank()) return Answer(first.text, first.usage)
        if (first.filtered) throw AiFiltered("${p.title}'s content filter stopped the answer.")
        val (room, json) = retry(first, p, jsonOut, maxTokens, model, think)
        val again = openAiOnce(c, p, system, user, json, room, model, think, cache)
        if (again.text.isNotBlank()) return Answer(again.text, first.usage + again.usage)
        throw AiException("${p.title} sent an empty answer. Try again, or pick another model.")
    }

    /**
     * The second try after an empty answer: its token room and whether JSON mode stays on. DeepSeek does not always say
     * it ran out of room (no "length", no thinking text): it sends nothing, with the whole budget spent. So a reply
     * that spent nearly all of [budget] counts as cut, or as thought away when the model was thinking. Thought away:
     * much more room. Cut on DeepSeek: the same room without JSON mode, so the text comes back cut and [Analysis]
     * keeps what came whole, instead of nothing again.
     */
    internal fun retry(first: Reply, p: AiProvider, jsonOut: Boolean, maxTokens: Int, model: String, think: Boolean): Pair<Int, Boolean> {
        val deepSeek = p == AiProvider.DeepSeek
        val thinking = deepSeek && (think || model.contains("reasoner", true))
        val spentAll = first.usage.output > 0 && first.usage.output >= budget(p, maxTokens, model, think) * 9 / 10
        val thought = first.thought || (spentAll && thinking)
        val cut = first.cut || (spentAll && !thinking)
        // A thinking model's thinking counts against the budget and can be many thousand tokens on a long text.
        val room = when {
            thought -> maxOf(maxTokens * 4, 16000).coerceAtMost(32000)
            cut -> minOf(maxOf(maxTokens * 3, maxTokens + 4000), 8000)
            else -> maxTokens
        }
        val json = jsonOut && (thought || (cut && !deepSeek))
        return room to json
    }

    /** The token budget [openAiBody] asks for: DeepSeek's thinking gets room on top, within its limits. */
    internal fun budget(p: AiProvider, maxTokens: Int, model: String, think: Boolean): Int {
        val deepSeek = p == AiProvider.DeepSeek
        val reasoner = deepSeek && model.contains("reasoner", true)
        val deepThink = deepSeek && (think || reasoner)
        val asked = if (deepThink) maxTokens + THINK_ROOM else maxTokens
        return when {
            !deepSeek -> asked
            deepThink -> asked.coerceAtMost(DEEPSEEK_THINK_MAX)
            else -> asked.coerceAtMost(DEEPSEEK_MAX)
        }
    }

    /** Room for a thinking model's thinking, on top of the answer's own budget. */
    private const val THINK_ROOM = 16000

    /** One answer. [cut]: the model stopped at the token limit. [thought]: it thought, and ran out before it answered. */
    internal class Reply(val text: String, val cut: Boolean, val thought: Boolean = false, val usage: Usage = Usage(), val filtered: Boolean = false)

    /** DeepSeek's most output tokens per answer: 8K straight, 64K when it thinks (deepseek-reasoner, or thinking on). A bigger max_tokens is refused. */
    internal const val DEEPSEEK_MAX = 8192
    internal const val DEEPSEEK_THINK_MAX = 65536

    /**
     * The chat request for an OpenAI-style service. DeepSeek: thinking on or off by [think] (deepseek-reasoner always
     * thinks, so it is not told), with [THINK_ROOM] on top while it thinks, and max_tokens kept inside DeepSeek's own
     * limits ([DEEPSEEK_MAX], [DEEPSEEK_THINK_MAX]), which it refuses to go past. [cache] marks the system prompt for
     * the prompt cache when the model is Claude through OpenRouter (the others cache a repeated start by themselves).
     */
    internal fun openAiBody(p: AiProvider, system: String, user: String, jsonOut: Boolean, maxTokens: Int, model: String, think: Boolean = false, cache: Boolean = false): JsonObject {
        // DeepSeek's models think first unless told not to, and the thinking counts against the budget.
        // Big jobs (context for a whole book) think, with room for it on top. Small jobs answer straight away.
        val deepSeek = p == AiProvider.DeepSeek
        val reasoner = deepSeek && model.contains("reasoner", true)
        val deepThink = deepSeek && (think || reasoner)
        val budget = budget(p, maxTokens, model, think)
        val cacheMark = cache && p == AiProvider.OpenRouter && model.startsWith("anthropic/")
        return buildJsonObject {
            put("model", model)
            put("messages", buildJsonArray {
                add(buildJsonObject {
                    put("role", "system")
                    if (cacheMark) put("content", buildJsonArray {
                        add(buildJsonObject { put("type", "text"); put("text", system); put("cache_control", buildJsonObject { put("type", "ephemeral") }) })
                    }) else put("content", system)
                })
                add(buildJsonObject { put("role", "user"); put("content", user) })
            })
            // OpenAI's newer models take only max_completion_tokens. The others take max_tokens.
            if (p == AiProvider.OpenAi) put("max_completion_tokens", budget) else put("max_tokens", budget)
            if (deepSeek && !reasoner) put("thinking", buildJsonObject { put("type", if (deepThink) "enabled" else "disabled") })
            if (jsonOut && p in setOf(AiProvider.OpenAi, AiProvider.OpenRouter, AiProvider.Groq, AiProvider.Google, AiProvider.Mistral, AiProvider.DeepSeek, AiProvider.XAi)) {
                put("response_format", buildJsonObject { put("type", "json_object") })
            }
            // OpenRouter tells the tokens and cost only when asked.
            if (p == AiProvider.OpenRouter) put("usage", buildJsonObject { put("include", true) })
        }
    }

    private fun openAiOnce(c: AiConfig, p: AiProvider, system: String, user: String, jsonOut: Boolean, maxTokens: Int, model: String, think: Boolean = false, cache: Boolean = false): Reply {
        val body = openAiBody(p, system, user, jsonOut, maxTokens, model, think, cache)
        val req = Request.Builder().url(c.url(p) + "/chat/completions")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .apply { auth(this, c, p) }.build()
        val thinking = p == AiProvider.DeepSeek && (think || model.contains("reasoner", true))
        return reply(call(req, p, longAnswer(maxTokens, thinking)))
    }

    /** The answer's text out of a chat reply, and whether it stopped at the token limit. */
    internal fun reply(raw: String): Reply {
        val o = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return Reply("", false)
        val choice = o["choices"]?.jsonArray?.firstOrNull()?.jsonObject ?: return Reply("", false)
        val content = choice["message"]?.jsonObject?.get("content")
        val text = when (content) {
            is JsonPrimitive -> content.contentOrNull.orEmpty()
            is JsonArray -> content.mapNotNull { (it as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull }.joinToString("")
            else -> ""
        }
        val finish = choice["finish_reason"]?.jsonPrimitive?.contentOrNull
        val cut = finish == "length"
        val message = choice["message"]?.jsonObject
        val thought = text.isBlank() && listOf("reasoning_content", "reasoning").any { k ->
            (message?.get(k) as? JsonPrimitive)?.contentOrNull?.isNotBlank() == true
        }
        return Reply(text, cut, thought, usage(o), filtered = finish == "content_filter")
    }

    /**
     * The tokens a reply says it cost, in either shape: OpenAI-style (prompt_tokens, completion_tokens, and cached
     * ones as DeepSeek's prompt_cache_hit_tokens or OpenAI's prompt_tokens_details.cached_tokens) or Anthropic's
     * (input_tokens without the cache, plus cache_read_input_tokens and cache_creation_input_tokens, output_tokens).
     */
    internal fun usage(o: JsonObject): Usage {
        val u = o["usage"] as? JsonObject ?: return Usage()
        fun n(obj: JsonObject?, k: String) = (obj?.get(k) as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.toInt() ?: 0
        return if ("input_tokens" in u) {
            val read = n(u, "cache_read_input_tokens")
            Usage(n(u, "input_tokens") + read + n(u, "cache_creation_input_tokens"), read, n(u, "output_tokens"))
        } else {
            val cached = n(u, "prompt_cache_hit_tokens").takeIf { it > 0 } ?: n(u["prompt_tokens_details"] as? JsonObject, "cached_tokens")
            // OpenRouter says what the answer cost, in dollars, when asked (usage.include).
            val cost = (u["cost"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.takeIf { it > 0 } ?: 0.0
            Usage(n(u, "prompt_tokens"), cached, n(u, "completion_tokens"), cost)
        }
    }

    /**
     * The Messages request for Anthropic. [cache]: the system prompt is marked for the prompt cache, so the parts of
     * one long text after the first read it at a tenth of the price (only when it is long enough for the model's
     * cache; a shorter one is simply not cached, at no cost).
     */
    internal fun anthropicBody(system: String, user: String, fast: Boolean, maxTokens: Int, model: String, cache: Boolean = false): JsonObject {
        val current = listOf("claude-opus-5", "claude-sonnet-5", "claude-haiku-5", "claude-fable", "claude-mythos").any { model.startsWith(it) }
        // These models can decline a request; with fallbacks the service retries on a model that can answer.
        val fallbacks = anthropicFallbacks(model)
        return buildJsonObject {
            put("model", model)
            put("max_tokens", maxTokens)
            if (cache) put("system", buildJsonArray {
                add(buildJsonObject { put("type", "text"); put("text", system); put("cache_control", buildJsonObject { put("type", "ephemeral") }) })
            }) else put("system", system)
            put("messages", buildJsonArray { add(buildJsonObject { put("role", "user"); put("content", user) }) })
            // Thinking is left to the model. Effort says how hard to think: low for small jobs.
            if (current) put("output_config", buildJsonObject { put("effort", if (fast) "low" else "medium") })
            if (fallbacks) put("fallbacks", "default")
        }
    }

    private fun anthropicFallbacks(model: String) = listOf("claude-fable-5-2", "claude-fable-5-1", "claude-opus-5-5", "claude-opus-5", "claude-sonnet-5-5").any { model == it }

    private fun anthropic(c: AiConfig, p: AiProvider, system: String, user: String, fast: Boolean, maxTokens: Int, model: String = c.model(p), cache: Boolean = false): Answer {
        val fallbacks = anthropicFallbacks(model)
        val body = anthropicBody(system, user, fast, maxTokens, model, cache)
        val req = Request.Builder().url(c.url(p) + "/messages")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .apply {
                auth(this, c, p)
                if (fallbacks) header("anthropic-beta", "server-side-fallback-2026-07-01")
            }.build()
        val o = json.parseToJsonElement(call(req, p, longAnswer(maxTokens, false))).jsonObject
        if (o["stop_reason"]?.jsonPrimitive?.contentOrNull == "refusal") throw AiException("Claude would not answer that. Ask it another way.")
        val text = o["content"]?.jsonArray.orEmpty().mapNotNull { b ->
            val block = b as? JsonObject ?: return@mapNotNull null
            if (block["type"]?.jsonPrimitive?.contentOrNull == "text") block["text"]?.jsonPrimitive?.contentOrNull else null
        }.joinToString("")
        if (text.isBlank()) throw AiException("Claude sent an empty answer. Try again.")
        return Answer(text, usage(o))
    }

    private fun auth(b: Request.Builder, c: AiConfig, p: AiProvider) {
        val key = c.key(p)
        when (p.style) {
            AiStyle.Anthropic -> { b.header("x-api-key", key); b.header("anthropic-version", "2023-06-01") }
            AiStyle.OpenAi -> if (key.isNotBlank()) b.header("Authorization", "Bearer $key")
        }
        if (p == AiProvider.OpenRouter) { b.header("HTTP-Referer", "https://github.com/Virus7976"); b.header("X-Title", "Obsi apps") }
    }

    private fun call(req: Request, p: AiProvider, long: Boolean = false): String = try {
        (if (long) slowHttp else http).newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (r.isSuccessful) return text
            val said = runCatching {
                val e = json.parseToJsonElement(text).jsonObject["error"]
                (e as? JsonObject)?.get("message")?.jsonPrimitive?.contentOrNull ?: (e as? JsonPrimitive)?.contentOrNull
            }.getOrNull().orEmpty().take(200)
            throw AiException(
                when (r.code) {
                    401, 403 -> "${p.title} did not take this key. Check it, or make a new one."
                    402 -> "${p.title} says the account has no credit left."
                    404 -> if (said.contains("model", true)) "${p.title} does not have that model. Pick another." else HttpWords.say(404, p.title)
                    429 -> "${p.title} says: too many requests, or no credit left. Wait a minute, or check the account."
                    400 -> if (said.isNotBlank()) "${p.title}: $said" else HttpWords.say(400, p.title)
                    else -> HttpWords.say(r.code, p.title)
                },
            )
        }
    } catch (e: AiException) { throw e } catch (e: Exception) { throw AiException(HttpWords.error(e, "Could not reach ${p.title}. Try again.")) }

    /** Some models wrap JSON in a code fence. */
    fun stripFence(s: String): String {
        val t = s.trim()
        if (!t.startsWith("```")) return t
        return t.substringAfter('\n').substringBeforeLast("```").trim()
    }

    /** The first JSON object in a text, for models that talk before it. */
    fun jsonObject(s: String): JsonObject? {
        val t = stripFence(s)
        runCatching { return json.parseToJsonElement(t).jsonObject }
        val a = t.indexOf('{'); val b = t.lastIndexOf('}')
        if (a < 0 || b <= a) return null
        return runCatching { json.parseToJsonElement(t.substring(a, b + 1)).jsonObject }.getOrNull()
    }

    internal fun JsonObject.long(k: String) = this[k]?.jsonPrimitive?.longOrNull
}
