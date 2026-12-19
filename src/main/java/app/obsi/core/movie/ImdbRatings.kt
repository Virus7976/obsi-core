package app.obsi.core.movie

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * IMDb's star rating for films and series, with no key: the same endpoint the parents guide reads.
 *
 * A page of films asks for its ratings together, when it is fetched, never card by card as they come on
 * screen. The asks are gathered for a moment and sent as one
 * request, so a row of twenty posters costs one call to IMDb (plus one small TMDB call per film the
 * first time, to learn its IMDb id). Ratings are kept on the phone for a week, so they show at once
 * and offline. A film IMDb has no rating for shows nothing; nothing else depends on this.
 */
object ImdbRatings {
    /** [score] out of 10, from [votes] people. */
    @Serializable
    data class Rating(val score: Double, val votes: Int, val at: Long = 0L) {
        val text: String get() = String.format(Locale.US, "%.1f", score)
        /** "2.3M", "571K", "940". */
        val votesText: String get() = when {
            votes >= 1_000_000 -> String.format(Locale.US, "%.1fM", votes / 1_000_000.0).replace(".0M", "M")
            votes >= 1_000 -> "${votes / 1_000}K"
            else -> votes.toString()
        }
    }

    @Serializable
    private data class Saved(val ratings: Map<String, Rating> = emptyMap(), val ids: Map<String, String> = emptyMap())

    private const val WEEK = 7 * 24 * 3600_000L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client by lazy { OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).build() }

    private val _ratings = MutableStateFlow<Map<String, Rating>>(emptyMap())
    /** Ratings by IMDb id. */
    val ratings: StateFlow<Map<String, Rating>> = _ratings.asStateFlow()

    private val _ids = MutableStateFlow<Map<String, String>>(emptyMap())
    /** IMDb ids by TMDB key ("m603" for a film, "t1396" for a series). "" means TMDB has none. */
    val ids: StateFlow<Map<String, String>> = _ids.asStateFlow()

    private val lock = Any()
    private val queue = ArrayList<Ask>()
    private val asked = HashSet<String>()
    private var worker: Job? = null
    private var saver: Job? = null
    @Volatile private var loaded = false

    /** One film to rate: by its IMDb id, else its TMDB number, else its name. */
    data class Ask(val imdbId: String = "", val tmdbId: Int = 0, val tv: Boolean = false, val title: String = "", val year: Int = 0) {
        companion object {
            fun of(f: Tmdb.Film) = Ask(f.imdb, f.id, f.tv, f.title, f.year)
        }
    }

    /** What one round asks for: TMDB numbers to turn into IMDb ids, IMDb ids to rate, and names to find. */
    data class Batch(
        val tmdb: Map<String, Pair<Int, Boolean>> = emptyMap(),
        val imdb: List<String> = emptyList(),
        val titles: Map<String, Triple<String, Int, Boolean>> = emptyMap(),
    ) {
        val isEmpty: Boolean get() = tmdb.isEmpty() && imdb.isEmpty() && titles.isEmpty()
    }

    fun tmdbKey(tmdbId: Int, tv: Boolean) = (if (tv) "t" else "m") + tmdbId

    /** The key for a film known only by its name, for phones with no TMDB key. */
    fun titleKey(title: String, year: Int, tv: Boolean) =
        "n:" + title.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim() + ":" + year + ":" + (if (tv) "t" else "m")

    /** The rating for a film, by its IMDb id or else its TMDB number. Null until known. */
    fun of(imdbId: String, tmdbId: Int = 0, tv: Boolean = false): Rating? {
        val id = imdbId.ifBlank { _ids.value[tmdbKey(tmdbId, tv)].orEmpty() }
        return if (id.isBlank()) null else _ratings.value[id]
    }

    /** Reads the kept ratings from the phone, off the main thread. Call early, before the first screen of films. */
    fun warm(context: Context) {
        if (loaded) return
        val app = context.applicationContext
        scope.launch { load(app) }
    }

    /** Asks for one rating soon. Prefer [ask] with a whole page: one round for all of them. */
    fun want(context: Context, imdbId: String, tmdbId: Int = 0, tv: Boolean = false, title: String = "", year: Int = 0) =
        ask(context, listOf(Ask(imdbId, tmdbId, tv, title, year)))

    /**
     * Asks for the ratings of a page of films at once. Never touches the disk or the network on the calling
     * thread: the asks are sorted out in the background, each film is asked for once per run, and a rating
     * kept from the last week is shown as it is.
     */
    fun ask(context: Context, asks: List<Ask>) {
        if (asks.isEmpty()) return
        val app = context.applicationContext
        synchronized(lock) {
            queue += asks
            if (worker?.isActive != true) worker = scope.launch { drain(app) }
        }
    }

    /**
     * Asks for a page's ratings and waits for them, up to [waitMs], so the page can show with its ratings
     * already in. Past that it returns, and the rest fill in place when they come.
     */
    suspend fun fill(context: Context, asks: List<Ask>, waitMs: Long = 1_500) {
        ask(context, asks)
        val w = synchronized(lock) { worker } ?: return
        withTimeoutOrNull(waitMs) { w.join() }
    }

    /**
     * Sorts [asks] into one round. A film already asked for this run ([asked]), or rated in the last week,
     * is left out; [asked] is updated. No TMDB key (or no number): the film is found by its name.
     */
    fun plan(asks: List<Ask>, ids: Map<String, String>, ratings: Map<String, Rating>, now: Long, hasKey: Boolean, asked: MutableSet<String>): Batch {
        val tmdb = LinkedHashMap<String, Pair<Int, Boolean>>()
        val imdb = LinkedHashSet<String>()
        val titles = LinkedHashMap<String, Triple<String, Int, Boolean>>()
        fun rate(id: String) {
            val have = ratings[id]
            if ((have == null || now - have.at > WEEK) && asked.add(id)) imdb += id
        }
        for (a in asks) {
            val byName = !a.imdbId.startsWith("tt") && a.title.isNotBlank() && (a.tmdbId <= 0 || !hasKey)
            when {
                byName -> {
                    val k = titleKey(a.title, a.year, a.tv)
                    val known = ids[k]
                    if (known == null) { if (asked.add(k)) titles[k] = Triple(a.title, a.year, a.tv) } else if (known.isNotBlank()) rate(known)
                }
                a.imdbId.startsWith("tt") -> rate(a.imdbId)
                a.tmdbId > 0 -> {
                    val k = tmdbKey(a.tmdbId, a.tv)
                    val known = ids[k]
                    if (known == null) { if (asked.add(k)) tmdb[k] = a.tmdbId to a.tv } else if (known.isNotBlank()) rate(known)
                }
            }
        }
        return Batch(tmdb, imdb.toList(), titles)
    }

    private suspend fun drain(context: Context) {
        load(context)
        val key = SubtitleSources.tmdbKey(context)
        while (true) {
            delay(80)  // gather the asks that come together
            val batch = synchronized(lock) {
                val raw = queue.toList()
                queue.clear()
                val b = plan(raw, _ids.value, _ratings.value, System.currentTimeMillis(), key.isNotBlank(), asked)
                if (b.isEmpty && queue.isEmpty()) { worker = null; return }
                b
            }
            val ids = LinkedHashSet(batch.imdb)
            if (batch.titles.isNotEmpty()) {
                val gate = Semaphore(3)
                val found = coroutineScopeAll(batch.titles.map { (k, v) ->
                    suspend { gate.withPermit { k to runCatching { pick(OpenCatalog.search(v.first), v.first, v.second, v.third) }.getOrNull() } }
                })
                val learned = found.mapNotNull { (k, id) -> id?.let { k to it } }.toMap()
                if (learned.isNotEmpty()) _ids.update { it + learned }
                learned.values.filter { it.isNotBlank() && asked.add(it) }.forEach { ids += it }
            }
            if (batch.tmdb.isNotEmpty() && key.isNotBlank()) {
                val api = Tmdb(key)
                val gate = Semaphore(8)
                val found = coroutineScopeAll(batch.tmdb.map { (k, v) ->
                    suspend { gate.withPermit { k to runCatching { api.imdbId(v.first, v.second) }.getOrNull() } }
                })
                // A failed lookup is left unknown, so it is tried again next run; "" means TMDB has none.
                val learned = found.mapNotNull { (k, id) -> id?.let { k to it } }.toMap()
                if (learned.isNotEmpty()) _ids.update { it + learned }
                learned.values.filter { it.isNotBlank() && _ratings.value[it].let { r -> r == null || System.currentTimeMillis() - r.at > WEEK } }
                    .forEach { ids += it }
            }
            if (ids.isNotEmpty()) {
                // One request per 25 films; the whole page goes to the map in one update, so the screen redraws once.
                val got = ids.toList().chunked(25).flatMap { runCatching { fetch(it).entries }.getOrDefault(emptySet()) }
                if (got.isNotEmpty()) _ratings.update { it + got.associate { e -> e.key to e.value } }
            }
            saveSoon(context)
        }
    }

    /** The IMDb search result that is this film: same name, same kind, and the same year give or take one. "" when none is. */
    fun pick(found: List<OpenCatalog.Title>, title: String, year: Int, tv: Boolean): String {
        fun norm(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
        val want = norm(title)
        return found.firstOrNull { it.tv == tv && norm(it.title) == want && (year == 0 || it.year == 0 || kotlin.math.abs(it.year - year) <= 1) }
            ?.imdbId.orEmpty()
    }

    private suspend fun <T> coroutineScopeAll(jobs: List<suspend () -> T>): List<T> =
        kotlinx.coroutines.coroutineScope { jobs.map { j -> async { j() } }.awaitAll() }

    /** Ratings for up to ~25 IMDb ids, in one request. Ids IMDb has no rating for are left out. */
    suspend fun fetch(ids: List<String>, http: OkHttpClient = client): Map<String, Rating> = withContext(Dispatchers.IO) {
        val clean = ids.filter { Regex("tt\\d{5,10}").matches(it) }.distinct()
        if (clean.isEmpty()) return@withContext emptyMap()
        val body = buildJsonObject { put("query", query(clean)) }.toString().toRequestBody("application/json".toMediaType())
        val req = Request.Builder().url("https://api.graphql.imdb.com/").post(body)
            .header("Accept", "application/json").header("x-imdb-client-name", "imdb-web-next-localized").build()
        http.newCall(req).execute().use { r -> if (r.isSuccessful) parse(r.body?.string().orEmpty()) else emptyMap() }
    }

    /** One query that asks for every id at once, each under its own name. */
    fun query(ids: List<String>): String =
        "{" + ids.mapIndexed { n, id -> "t$n:title(id:\"$id\"){id ratingsSummary{aggregateRating voteCount}}" }.joinToString(" ") + "}"

    /** Reads IMDb's answer. */
    fun parse(json: String, now: Long = System.currentTimeMillis()): Map<String, Rating> {
        val data = (runCatching { Movies.json.parseToJsonElement(json) }.getOrNull() as? JsonObject)?.get("data") as? JsonObject
            ?: return emptyMap()
        return data.values.mapNotNull { v ->
            val o = v as? JsonObject ?: return@mapNotNull null
            val id = (o["id"] as? JsonPrimitive)?.content ?: return@mapNotNull null
            val s = o["ratingsSummary"] as? JsonObject ?: return@mapNotNull null
            val score = (s["aggregateRating"] as? JsonPrimitive)?.doubleOrNull ?: return@mapNotNull null
            val votes = (s["voteCount"] as? JsonPrimitive)?.intOrNull ?: 0
            if (score <= 0.0) null else id to Rating(score, votes, now)
        }.toMap()
    }

    private fun file(context: Context) = File(context.applicationContext.filesDir, "imdb-ratings.json")

    private val loadLock = Any()

    /** Reads imdb-ratings.json. Only ever on the IO thread ([warm], or the background round). */
    private fun load(context: Context) {
        if (loaded) return
        synchronized(loadLock) {
            if (loaded) return
            loaded = true
            val s = runCatching { Movies.json.decodeFromString(Saved.serializer(), file(context).readText()) }.getOrNull() ?: return
            _ratings.update { s.ratings + it }
            _ids.update { s.ids + it }
        }
    }

    /** Seeds a rating Reel already wrote in the note, so it shows before IMDb is asked. */
    fun seed(imdbId: String, score: Double, votes: Int, fresh: Boolean = false) {
        if (!imdbId.startsWith("tt") || score <= 0.0) return
        if (fresh) _ratings.update { it + (imdbId to Rating(score, votes, System.currentTimeMillis())) }
        else _ratings.update { if (imdbId in it) it else it + (imdbId to Rating(score, votes, 0L)) }
    }

    private fun saveSoon(context: Context) {
        if (saver?.isActive == true) return
        saver = scope.launch {
            delay(2_000)
            val keep = Saved(_ratings.value.entries.sortedByDescending { it.value.at }.take(4_000).associate { it.key to it.value },
                _ids.value.entries.toList().takeLast(6_000).associate { it.key to it.value })
            runCatching {
                val f = file(context)
                val tmp = File(f.parentFile, f.name + ".tmp")
                tmp.writeText(Movies.json.encodeToString(Saved.serializer(), keep))
                if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
            }
        }
    }
}
