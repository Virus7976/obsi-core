package app.obsi.core.ai

import android.content.Context
import app.obsi.core.Brand
import app.obsi.core.ObsiApp
import app.obsi.core.data.JsonFileStore
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Who an AI call is for, put in the coroutine that asks: the [kind] of job ("deep", "context", "tags"), the item
 * ([itemKey] as "<app>:<id>", [itemTitle]) and the app. [Ai.askFull] reads it and logs one [AiLedger.Entry] per call.
 *
 * ```
 * withContext(AiMeter("tags", "read:$id", title)) { TagIdeas.suggest(…) }
 * ```
 * [id] ties the calls of one job together, so [AiLedger.made] can say afterwards what the job made.
 */
class AiMeter(
    val kind: String,
    val itemKey: String = "",
    val itemTitle: String = "",
    val app: String = AiLedger.appWord(Brand.app),
    val id: String = UUID.randomUUID().toString().take(10),
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<AiMeter>
}

/**
 * Everything AI did on this phone, one [Entry] per call: when, which job, about which item, which service and
 * model, the tokens (in, out, cached) and what it cost. Kept in `files/ai-ledger.json`, the newest [MAX].
 * Settings › AI › What AI did shows it, and the Analyze sheet says what a run will cost from the same prices.
 *
 * The cost is the service's own figure when it gives one (OpenRouter's usage.cost), else the model's prices as the
 * service listed them ([learnPrices]), else a small table of known models ([TABLE]), else unknown (-1).
 * Pure but for [store] and [log], tested on the computer.
 */
object AiLedger {
    const val MAX = 3000

    /** One AI call. [usd] -1 when not known; [costFrom] says where it came from: service, prices, table or free. */
    @Serializable
    data class Entry(
        val id: String,
        val at: Long,
        val app: String = "",
        val kind: String = "other",
        val itemKey: String = "",
        val itemTitle: String = "",
        val service: String = "",
        val model: String = "",
        val input: Int = 0,
        val output: Int = 0,
        val cached: Int = 0,
        val usd: Double = -1.0,
        val costFrom: String = "",
        /** The [AiMeter.id] of the job it was part of. */
        val job: String = "",
        /** What the job made or changed, in a few words ("Added tags: habits, focus"). Filled by [made]. */
        val made: String = "",
        /** How to take it back, when it can be: "run:<analysis id>", "tags:<item id>". "" for none. */
        val undo: String = "",
        /** "undone" once taken back. */
        val state: String = "",
    )

    @Serializable
    data class Book(val entries: List<Entry> = emptyList())

    internal val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

    /** The word an app's items are keyed by: "tube", "read", "learn". */
    fun appWord(app: ObsiApp): String = when (app) {
        ObsiApp.Tube -> "tube"
        ObsiApp.Read -> "read"
        ObsiApp.Learn -> "learn"
        ObsiApp.Bible -> "bible"
        ObsiApp.Time -> "time"
    }

    /** [list] with [e] in front, the oldest past [max] dropped. */
    fun add(list: List<Entry>, e: Entry, max: Int = MAX): List<Entry> = (listOf(e) + list).take(max)

    /** [list] with every entry of [job] told what it made (and how to undo it). */
    fun withMade(list: List<Entry>, job: String, made: String, undo: String = ""): List<Entry> =
        list.map { if (it.job == job) it.copy(made = made, undo = undo.ifBlank { it.undo }) else it }

    // ------------------------------------------------------------------ prices

    /** Dollars per million tokens: in, cached in, out. */
    data class Price(val input: Double, val cached: Double, val output: Double)

    /**
     * Known models, matched by a part of the model id. Prices as published by the services in late 2026, per million
     * tokens; an estimate, never a bill. A model not here costs "unknown" unless the service told.
     */
    internal val TABLE: List<Pair<String, Price>> = listOf(
        "deepseek" to Price(0.28, 0.028, 0.42),
        "claude-haiku" to Price(1.0, 0.1, 5.0),
        "claude-sonnet" to Price(3.0, 0.3, 15.0),
        "claude-opus" to Price(5.0, 0.5, 25.0),
        "gpt-5-mini" to Price(0.25, 0.025, 2.0),
        "gpt-5" to Price(1.25, 0.125, 10.0),
        "gpt-4.1-mini" to Price(0.4, 0.1, 1.6),
        "gpt-4o-mini" to Price(0.15, 0.075, 0.6),
        "gemini-2.5-flash" to Price(0.3, 0.075, 2.5),
        "llama-3.3-70b" to Price(0.59, 0.59, 0.79),
        "mistral-small" to Price(0.1, 0.1, 0.3),
        "grok-3-mini" to Price(0.3, 0.075, 0.5),
    )

    /** Prices a service listed for its models (OpenRouter does), per model id. Filled by [learnPrices]. */
    private val listed = ConcurrentHashMap<String, Price>()
    @Volatile private var listedRead = false

    /** Keeps the prices [Ai.models] read, in dollars per token as OpenRouter gives them. */
    fun learnPrices(prices: Map<String, Price>) { listed.putAll(prices); dirty = true }

    @Volatile private var dirty = false

    /** The price of [model], and where it came from ("prices" or "table"). Null when not known. */
    fun price(model: String): Pair<Price, String>? {
        val m = model.lowercase(Locale.ROOT)
        listed[model]?.let { return it to "prices" }
        TABLE.firstOrNull { m.contains(it.first) }?.let { return it.second to "table" }
        return null
    }

    /** Dollars for [u] on [model] at [p]: cached tokens at the cached price. */
    fun cost(p: Price, u: Ai.Usage): Double {
        val fresh = (u.input - u.cached).coerceAtLeast(0)
        return (fresh * p.input + u.cached * p.cached + u.output * p.output) / 1_000_000.0
    }

    /**
     * What [u] cost on [service] [model], and from where: the service's own figure, the listed prices, the table, free
     * (a model on your own computer or phone), else -1 and "".
     */
    fun costOf(service: String, model: String, u: Ai.Usage): Pair<Double, String> = when {
        u.cost > 0 -> u.cost to "service"
        service == AiProvider.Ollama.title || service == "On the phone" -> 0.0 to "free"
        else -> price(model)?.let { (p, from) -> cost(p, u) to from } ?: (-1.0 to "")
    }

    /** "$0.03", "<$0.01", "" when unknown. */
    fun money(usd: Double): String = when {
        usd < 0 -> ""
        usd == 0.0 -> "free"
        usd < 0.01 -> "<$0.01"
        usd < 10 -> String.format(Locale.US, "$%.2f", usd)
        else -> String.format(Locale.US, "$%.0f", usd)
    }

    /** "12k tokens", "850 tokens". */
    fun tokens(n: Int): String = when {
        n >= 10_000 -> "${(n + 500) / 1000}k tokens"
        n >= 1_000 -> String.format(Locale.US, "%.1fk tokens", n / 1000.0).replace(".0k", "k")
        else -> "$n tokens"
    }

    /** One line for an entry: "DeepSeek deepseek-chat · 12k tokens (4k cached) · $0.01". */
    fun line(e: Entry): String = listOfNotNull(
        listOf(e.service, e.model).filter { it.isNotBlank() }.joinToString(" ").ifBlank { null },
        if (e.input + e.output > 0) tokens(e.input + e.output) + if (e.cached > 0) " (${tokens(e.cached).removeSuffix(" tokens")} cached)" else "" else null,
        money(e.usd).ifBlank { null },
    ).joinToString(" · ")

    // ------------------------------------------------------------------ the store

    @Volatile private var store: Store? = null

    fun store(context: Context): Store = store ?: synchronized(this) {
        store ?: Store(context.applicationContext).also { store = it }
    }

    class Store(context: Context) : JsonFileStore<Book>(File(context.filesDir, "ai-ledger.json")) {
        private val _state = MutableStateFlow(readOrNull() ?: Book())
        val state: StateFlow<Book> = _state.asStateFlow()
        val value: Book get() = _state.value
        override fun encode(value: Book) = json.encodeToString(Book.serializer(), value)
        override fun decode(text: String) = json.decodeFromString(Book.serializer(), text)
        fun update(block: (Book) -> Book) { _state.update(block); persist(_state.value) }
        fun forItem(itemKey: String): List<Entry> = value.entries.filter { it.itemKey == itemKey }
    }

    private fun pricesFile(c: Context) = File(c.filesDir, "ai-prices.json")
    private val priceMap = MapSerializer(String.serializer(), MapSerializer(String.serializer(), Double.serializer()))

    private fun readPrices(c: Context) {
        if (listedRead) return
        listedRead = true
        runCatching {
            json.decodeFromString(priceMap, pricesFile(c).readText()).forEach { (k, v) ->
                listed.putIfAbsent(k, Price(v["in"] ?: 0.0, v["cached"] ?: v["in"] ?: 0.0, v["out"] ?: 0.0))
            }
        }
    }

    /** Saves the prices learned this time, so the next start knows them without asking the service. */
    fun savePrices(c: Context) = runCatching {
        readPrices(c)
        if (listed.isEmpty()) return@runCatching
        pricesFile(c).writeText(json.encodeToString(priceMap, listed.mapValues { (_, p) -> mapOf("in" to p.input, "cached" to p.cached, "out" to p.output) }))
    }

    /** Logs one call. Never throws: the ledger must not break an answer. */
    fun log(context: Context, meter: AiMeter?, service: String, model: String, u: Ai.Usage) {
        runCatching {
            readPrices(context)
            if (dirty) { dirty = false; savePrices(context) }
            val (usd, from) = costOf(service, model, u)
            val e = Entry(
                id = UUID.randomUUID().toString().take(12), at = System.currentTimeMillis(), app = meter?.app ?: appWord(Brand.app),
                kind = meter?.kind ?: "other", itemKey = meter?.itemKey.orEmpty(), itemTitle = meter?.itemTitle.orEmpty(),
                service = service, model = model, input = u.input, output = u.output, cached = u.cached, usd = usd, costFrom = from,
                job = meter?.id.orEmpty(),
            )
            store(context).update { it.copy(entries = add(it.entries, e)) }
            if (meter != null && meter.itemKey.isNotBlank()) Knowledge.noteRun(context, meter, e)
        }
    }

    /** Says what the job of [meter] made, and how to undo it. */
    fun made(context: Context, meter: AiMeter, made: String, undo: String = "") {
        runCatching { store(context).update { it.copy(entries = withMade(it.entries, meter.id, made, undo)) } }
    }

    /** Marks every entry with [undo] as taken back. */
    fun undone(context: Context, undo: String) {
        runCatching { store(context).update { b -> b.copy(entries = b.entries.map { if (it.undo == undo) it.copy(state = "undone") else it }) } }
    }

    /** The plain name of a kind, for filters and rows. */
    fun kindWord(kind: String): String = when (kind) {
        "deep" -> "Deep analysis"
        "highlights" -> "Highlights analysis"
        "context" -> "Highlight context"
        "tags" -> "Tags"
        "fillin" -> "Filled-in fields"
        "words" -> "Word notes"
        "author" -> "Author"
        "time" -> "Time tags"
        "ask" -> "Ask"
        "colour" -> "Colour check"
        "meaning" -> "Search by meaning"
        "source" -> "Source finder"
        "translate" -> "Translate"
        "clean" -> "Transcript clean-up"
        "tidy" -> "Note tidy"
        "sort" -> "Playlist sort"
        "spelling" -> "Spelling"
        "cloze" -> "Review cards"
        "search" -> "Deep search"
        "movie" -> "Movie quotes"
        else -> "Other"
    }
}

/** Runs [block] with a meter of [kind] about the item, unless the caller already put one in (its job wins). */
suspend fun <T> metered(kind: String, itemKey: String = "", itemTitle: String = "", block: suspend () -> T): T {
    if (currentCoroutineContext()[AiMeter] != null) return block()
    return withContext(AiMeter(kind, itemKey, itemTitle)) { block() }
}

/**
 * One job of the ledger: every call made under one [AiMeter] (a deep analysis is many calls), added up. [calls] how
 * many; [at] the first call's time. What "What AI did" lists.
 */
data class AiJobDone(
    val id: String, val kind: String, val app: String, val itemKey: String, val itemTitle: String, val at: Long, val service: String, val model: String,
    val input: Int, val output: Int, val cached: Int, val usd: Double, val made: String, val undo: String, val state: String, val calls: Int,
) {
    /** "DeepSeek deepseek-chat · 40k tokens (12k cached) · $0.02". */
    val line: String get() = AiLedger.line(AiLedger.Entry(id, at, app, kind, itemKey, itemTitle, service, model, input, output, cached, usd))
}

/** The entries as jobs, newest first: entries of one job joined; an entry with no job is its own. */
fun AiLedger.jobs(entries: List<AiLedger.Entry>): List<AiJobDone> =
    entries.groupBy { it.job.ifBlank { it.id } }.map { (id, es) ->
        val known = es.filter { it.usd >= 0 }
        AiJobDone(
            id = id, kind = es.first().kind, app = es.first().app, itemKey = es.first().itemKey, itemTitle = es.first().itemTitle,
            at = es.minOf { it.at }, service = es.first().service, model = es.first().model,
            input = es.sumOf { it.input }, output = es.sumOf { it.output }, cached = es.sumOf { it.cached },
            usd = if (known.isEmpty()) -1.0 else known.sumOf { it.usd }, made = es.firstOrNull { it.made.isNotBlank() }?.made.orEmpty(),
            undo = es.firstOrNull { it.undo.isNotBlank() }?.undo.orEmpty(), state = if (es.any { it.state == "undone" }) "undone" else "", calls = es.size,
        )
    }.sortedByDescending { it.at }

/** What a run will cost before it runs: tokens in and out, from the size [Analysis.estimate] gives. */
object AiCost {
    /** About this many tokens in and out for [e]: the words read (about 1.35 tokens a word), each call's prompt, and the answers. */
    fun tokens(e: Analysis.Estimate, mode: Analysis.Mode): Pair<Int, Int> {
        val joins = (e.calls - e.parts - 1).coerceAtLeast(0)
        return when (mode) {
            Analysis.Mode.Deep -> (e.words * 1.35).toInt() + e.parts * 700 + joins * 3000 + 1500 to e.parts * 2500 + joins * 2500 + 1200
            Analysis.Mode.Highlights -> (e.words * 1.35).toInt() + e.calls * 600 to e.parts * 1800 + 400
        }
    }

    /** "Runs on DeepSeek deepseek-chat · about 70k tokens · ~$0.03" ([model] as "Service model"). */
    fun said(e: Analysis.Estimate, mode: Analysis.Mode, model: String): String {
        val (i, o) = tokens(e, mode)
        val usd = AiLedger.price(model.substringAfter(' ', model))?.let { (p, _) -> AiLedger.cost(p, Ai.Usage(i, 0, o)) } ?: -1.0
        return listOfNotNull(
            model.takeIf { it.isNotBlank() }?.let { "Runs on $it" },
            "about " + AiLedger.tokens(i + o),
            AiLedger.money(usd).takeIf { it.isNotBlank() && it != "free" }?.let { "~$it" },
        ).joinToString(" · ")
    }

    /** After a run: "3 parts reused · 40k tokens (12k cached)". */
    fun after(u: Ai.Usage, reused: Int): String = listOfNotNull(
        if (reused > 0) (if (reused == 1) "1 part reused" else "$reused parts reused") else null,
        if (u.input + u.output > 0) AiLedger.tokens(u.input + u.output) + if (u.cached > 0) " (${AiLedger.tokens(u.cached).removeSuffix(" tokens")} cached)" else "" else null,
    ).joinToString(" · ")
}
