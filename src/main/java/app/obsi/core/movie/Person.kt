package app.obsi.core.movie

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Who to open: a TMDB person number, an IMDb "nm…" id, or only a name (found once, then kept). */
@Serializable
data class PersonRef(val name: String, val tmdbId: Int = 0, val imdbId: String = "") {
    val key: String get() = when {
        tmdbId > 0 -> "p$tmdbId"
        imdbId.startsWith("nm") -> imdbId
        else -> People.nameKey(name)
    }
}

/** One film or series a person was in or made. [poster] is a TMDB path or a full address. */
@Serializable
data class Credit(
    val title: String,
    val year: Int = 0,
    /** Who they played, or "Director". */
    val role: String = "",
    val poster: String = "",
    val tmdbId: Int = 0,
    val imdbId: String = "",
    val tv: Boolean = false,
    /** True when they directed (or created) it, not acted in it. */
    val directed: Boolean = false,
    /** How many people rated it: the known-for order. */
    val votes: Int = 0,
) {
    val key: String get() = (if (tv) "t" else "m") + (if (tmdbId > 0) tmdbId.toString() else imdbId)
    fun film(): FilmInfo = FilmInfo(tmdbId = tmdbId, imdbId = imdbId, title = title, year = year, poster = poster, tv = tv)
}

/** A person's page: who they are, what they are known for, and everything they made. */
@Serializable
data class Person(
    val name: String,
    val tmdbId: Int = 0,
    val imdbId: String = "",
    /** A TMDB profile path or a full address. */
    val photo: String = "",
    /** "1980-11-12", or only "1980" when IMDb knows only the year. */
    val born: String = "",
    val died: String = "",
    val birthplace: String = "",
    val bio: String = "",
    val knownFor: List<Credit> = emptyList(),
    val credits: List<Credit> = emptyList(),
    /** When it was read, so a week-old page is read again. */
    val at: Long = 0L,
) {
    val ref: PersonRef get() = PersonRef(name, tmdbId, imdbId)
}

/** One part of a filmography, like "Films", newest first. */
data class CreditGroup(val title: String, val credits: List<Credit>)

/**
 * People from TMDB (with a key) or IMDb (without one). A page is kept on the phone for a week, so
 * opening someone again is instant and works offline. IMDb answers are for personal use only.
 */
object People {
    private const val WEEK = 7 * 24 * 3600_000L
    private val client by lazy { OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).build() }
    private val KINDS = setOf("movie", "tvMovie", "tvSeries", "tvMiniSeries")
    private val SERIES = setOf("tvSeries", "tvMiniSeries")
    /** TMDB's talk show and news genres: appearances as themselves, not roles. */
    private val TALK = setOf(10767, 10763)
    private val SELF = Regex("^(self|himself|herself|themselves)\\b", RegexOption.IGNORE_CASE)

    fun nameKey(name: String) = "n:" + name.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    // ---- Shaping ----

    /**
     * The filmography in parts: films, then series, newest first. Someone who acts and also directs gets a
     * third part, "Directed". A title listed twice (two roles) shows once, with both roles.
     */
    fun filmography(credits: List<Credit>): List<CreditGroup> {
        val acting = credits.filter { !it.directed }
        val directing = credits.filter { it.directed }
        fun order(list: List<Credit>): List<Credit> {
            val merged = LinkedHashMap<String, Credit>()
            for (c in list) {
                val have = merged[c.key]
                merged[c.key] = if (have == null) c else have.copy(
                    role = listOf(have.role, c.role).filter { it.isNotBlank() }.distinct().joinToString(" / "),
                    poster = have.poster.ifBlank { c.poster }, year = if (have.year > 0) have.year else c.year,
                    votes = maxOf(have.votes, c.votes),
                )
            }
            // Newest first; a title with no year yet goes last. Same year: the better known first.
            return merged.values.sortedWith(compareBy<Credit> { it.year <= 0 }.thenByDescending { it.year }.thenByDescending { it.votes })
        }
        val main = if (acting.isEmpty()) directing else acting
        return listOfNotNull(
            order(main.filter { !it.tv }).takeIf { it.isNotEmpty() }?.let { CreditGroup("Films", it) },
            order(main.filter { it.tv }).takeIf { it.isNotEmpty() }?.let { CreditGroup("Series", it) },
            if (acting.isNotEmpty()) order(directing).takeIf { it.isNotEmpty() }?.let { CreditGroup("Directed", it) } else null,
        )
    }

    /** "1980–2020", "Born 1980", or "". */
    fun years(p: Person): String {
        val b = p.born.take(4).toIntOrNull()
        val d = p.died.take(4).toIntOrNull()
        return when {
            b != null && d != null -> "$b–$d"
            b != null -> "Born $b"
            d != null -> "Died $d"
            else -> ""
        }
    }

    /** What they are known for, best known first, when the source gives no list of its own. */
    fun knownFrom(credits: List<Credit>, n: Int = 10): List<Credit> {
        val acting = credits.filter { !it.directed }.ifEmpty { credits }
        return acting.filter { it.year > 0 }.distinctBy { it.key }.sortedByDescending { it.votes }.take(n)
    }

    // ---- TMDB ----

    /** A person from TMDB's person/{id} with combined_credits and external_ids appended. */
    fun parseTmdb(text: String, now: Long = System.currentTimeMillis()): Person? {
        val o = runCatching { Movies.json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return null
        fun s(x: JsonObject, k: String) = (x[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val id = (o["id"] as? JsonPrimitive)?.intOrNull ?: return null
        val name = s(o, "name").ifBlank { return null }
        val cc = o["combined_credits"] as? JsonObject
        fun credit(e: JsonElement, directed: Boolean): Credit? {
            val c = e as? JsonObject ?: return null
            val kind = s(c, "media_type")
            if (kind != "movie" && kind != "tv") return null
            val tv = kind == "tv"
            val cid = (c["id"] as? JsonPrimitive)?.intOrNull ?: return null
            val title = s(c, if (tv) "name" else "title").ifBlank { return null }
            val genres = (c["genre_ids"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.intOrNull }
            val role = if (directed) (if (s(c, "job") == "Creator") "Creator" else "Director") else s(c, "character").trim()
            if (!directed && (genres.any { it in TALK } || SELF.containsMatchIn(role))) return null
            return Credit(
                title = title, year = s(c, if (tv) "first_air_date" else "release_date").take(4).toIntOrNull() ?: 0,
                role = role, poster = s(c, "poster_path"), tmdbId = cid, tv = tv, directed = directed,
                votes = (c["vote_count"] as? JsonPrimitive)?.intOrNull ?: 0,
            )
        }
        val cast = (cc?.get("cast") as? JsonArray).orEmpty().mapNotNull { credit(it, false) }
        val crew = (cc?.get("crew") as? JsonArray).orEmpty()
            .filter { e -> (e as? JsonObject)?.let { s(it, "job") in setOf("Director", "Creator") } == true }
            .mapNotNull { credit(it, true) }
        val imdb = s(o, "imdb_id").ifBlank { (o["external_ids"] as? JsonObject)?.let { s(it, "imdb_id") }.orEmpty() }
        return Person(
            name = name, tmdbId = id, imdbId = imdb.takeIf { it.startsWith("nm") }.orEmpty(), photo = s(o, "profile_path"),
            born = s(o, "birthday"), died = s(o, "deathday"), birthplace = s(o, "place_of_birth"), bio = s(o, "biography").trim(),
            knownFor = knownFrom(if (s(o, "known_for_department") == "Directing") crew.ifEmpty { cast } else cast.ifEmpty { crew }),
            credits = cast + crew, at = now,
        )
    }

    /** The person TMDB's search found for [name]: the same name first. 0 when none. */
    fun parseTmdbSearch(text: String, name: String): Int {
        val o = runCatching { Movies.json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return 0
        val list = (o["results"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        val want = nameKey(name)
        val hit = list.firstOrNull { nameKey((it["name"] as? JsonPrimitive)?.contentOrNull.orEmpty()) == want } ?: list.firstOrNull()
        return (hit?.get("id") as? JsonPrimitive)?.intOrNull ?: 0
    }

    // ---- IMDb ----

    private const val TITLE = "id titleText{text} titleType{id} releaseYear{year} primaryImage{url} ratingsSummary{aggregateRating voteCount}"

    fun imdbQuery(nm: String) =
        "{name(id:\"${nm.replace("\"", "")}\"){id nameText{text} primaryImage{url} bio{text{plainText}} " +
            "birthDate{date dateComponents{year}} deathDate{date dateComponents{year}} birthLocation{text} " +
            "knownFor(first:12){edges{node{title{$TITLE} summary{principalCharacters{name}}}}} " +
            "credits(first:250,filter:{categories:[\"actor\",\"actress\",\"director\"]}){edges{node{category{id} title{$TITLE} ... on Cast{characters{name}}}}}}}"

    /** IMDb's answer: the person, and the ratings of their titles so the chips show at once. */
    fun parseImdb(json: String, now: Long = System.currentTimeMillis()): Pair<Person, Map<String, ImdbRatings.Rating>>? {
        val root = runCatching { Movies.json.parseToJsonElement(json) }.getOrNull() as? JsonObject
        val n = (root?.get("data") as? JsonObject)?.get("name") as? JsonObject ?: return null
        fun s(o: JsonObject?, k: String) = (o?.get(k) as? JsonPrimitive)?.contentOrNull
        val id = s(n, "id")?.takeIf { it.startsWith("nm") } ?: return null
        val name = s(n["nameText"] as? JsonObject, "text")?.takeIf { it.isNotBlank() } ?: return null
        val ratings = HashMap<String, ImdbRatings.Rating>()
        fun title(t: JsonObject?, role: String, directed: Boolean): Credit? {
            t ?: return null
            val tid = s(t, "id")?.takeIf { it.startsWith("tt") } ?: return null
            val kind = s(t["titleType"] as? JsonObject, "id").orEmpty()
            if (kind !in KINDS) return null
            val name0 = s(t["titleText"] as? JsonObject, "text")?.takeIf { it.isNotBlank() } ?: return null
            val rs = t["ratingsSummary"] as? JsonObject
            val votes = (rs?.get("voteCount") as? JsonPrimitive)?.intOrNull ?: 0
            (rs?.get("aggregateRating") as? JsonPrimitive)?.doubleOrNull?.takeIf { it > 0 }?.let { ratings[tid] = ImdbRatings.Rating(it, votes, now) }
            return Credit(
                title = name0, year = ((t["releaseYear"] as? JsonObject)?.get("year") as? JsonPrimitive)?.intOrNull ?: 0,
                role = role, poster = ImdbLists.smaller(s(t["primaryImage"] as? JsonObject, "url").orEmpty()),
                imdbId = tid, tv = kind in SERIES, directed = directed, votes = votes,
            )
        }
        fun edges(e: JsonElement?) = ((e as? JsonObject)?.get("edges") as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.get("node") as? JsonObject }
        fun chars(a: JsonElement?) = (a as? JsonArray).orEmpty().mapNotNull { s(it as? JsonObject, "name")?.trim()?.ifBlank { null } }.joinToString(" / ")
        val known = edges(n["knownFor"]).mapNotNull { k ->
            title(k["title"] as? JsonObject, chars((k["summary"] as? JsonObject)?.get("principalCharacters")), false)
        }
        val credits = edges(n["credits"]).mapNotNull { c ->
            val directed = s(c["category"] as? JsonObject, "id") == "director"
            title(c["title"] as? JsonObject, if (directed) "Director" else chars(c["characters"]), directed)
        }
        fun day(e: JsonElement?): String {
            val o = e as? JsonObject ?: return ""
            return s(o, "date")?.ifBlank { null } ?: ((o["dateComponents"] as? JsonObject)?.get("year") as? JsonPrimitive)?.intOrNull?.toString().orEmpty()
        }
        val person = Person(
            name = name, imdbId = id, photo = ImdbLists.smaller(s(n["primaryImage"] as? JsonObject, "url").orEmpty()),
            born = day(n["birthDate"]), died = day(n["deathDate"]), birthplace = s(n["birthLocation"] as? JsonObject, "text").orEmpty(),
            bio = s((n["bio"] as? JsonObject)?.get("text") as? JsonObject, "plainText").orEmpty().trim(),
            knownFor = known.distinctBy { it.key }.ifEmpty { knownFrom(credits) }, credits = credits, at = now,
        )
        return person to ratings
    }

    /** The "nm…" id IMDb's search box gives for [name]: the same name first. "" when none. */
    fun parseImdbSuggest(json: String, name: String): String {
        val o = runCatching { Movies.json.parseToJsonElement(json) }.getOrNull() as? JsonObject ?: return ""
        val people = (o["d"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            .filter { (it["id"] as? JsonPrimitive)?.contentOrNull.orEmpty().startsWith("nm") }
        val want = nameKey(name)
        val hit = people.firstOrNull { nameKey((it["l"] as? JsonPrimitive)?.contentOrNull.orEmpty()) == want } ?: people.firstOrNull()
        return (hit?.get("id") as? JsonPrimitive)?.contentOrNull.orEmpty()
    }

    // ---- Fetching and keeping ----

    @Serializable
    private data class Saved(val people: Map<String, Person> = emptyMap(), val ids: Map<String, PersonRef> = emptyMap())

    private val mem = ConcurrentHashMap<String, Person>()
    /** Names already found: name key → the person's ids. */
    private val ids = ConcurrentHashMap<String, PersonRef>()
    @Volatile private var loaded = false

    /** The page kept for [ref], if any, at once. Never reads the disk: call [get] for that. */
    fun now(ref: PersonRef): Person? =
        mem[ref.key] ?: if (ref.tmdbId <= 0 && !ref.imdbId.startsWith("nm")) ids[nameKey(ref.name)]?.let { mem[it.key] } else null

    /** The person's page. Throws [OpenSubtitles.Problem] with a short line when it cannot be read and none is kept. */
    suspend fun get(context: Context, ref: PersonRef): Person = withContext(Dispatchers.IO) {
        load(context)
        val kept = now(ref)
        if (kept != null && System.currentTimeMillis() - kept.at < WEEK) return@withContext kept
        val key = SubtitleSources.tmdbKey(context)
        try {
            val known = if (ref.tmdbId > 0 || ref.imdbId.startsWith("nm")) ref else ids[nameKey(ref.name)] ?: ref
            val p = when {
                key.isNotBlank() && known.tmdbId > 0 -> tmdb(key, known.tmdbId)
                known.imdbId.startsWith("nm") -> imdb(known.imdbId)
                key.isNotBlank() -> {
                    val id = Tmdb(key).findPerson(ref.name)
                    if (id <= 0) throw OpenSubtitles.Problem("TMDB does not know ${ref.name}.")
                    tmdb(key, id)
                }
                else -> {
                    val nm = suggest(ref.name)
                    if (nm.isBlank()) throw OpenSubtitles.Problem("IMDb does not know ${ref.name}.")
                    imdb(nm)
                }
            }
            mem[ref.key] = p
            mem[p.ref.key] = p
            if (ref.name.isNotBlank()) ids[nameKey(ref.name)] = p.ref
            save(context)
            p
        } catch (e: OpenSubtitles.Problem) {
            kept ?: throw e
        } catch (e: java.io.IOException) {
            kept ?: throw OpenSubtitles.Problem("Could not reach ${if (key.isBlank()) "IMDb" else "TMDB"}. Check the internet.")
        }
    }

    private suspend fun tmdb(key: String, id: Int): Person =
        parseTmdb(Tmdb(key).personText(id)) ?: throw OpenSubtitles.Problem("TMDB gave no page for that person.")

    private fun imdb(nm: String): Person {
        val body = buildJsonObject { put("query", imdbQuery(nm)) }.toString().toRequestBody("application/json".toMediaType())
        val req = Request.Builder().url("https://api.graphql.imdb.com/").post(body)
            .header("Accept", "application/json").header("x-imdb-client-name", "imdb-web-next-localized").build()
        val text = client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw OpenSubtitles.Problem("IMDb said no (${r.code}).")
            r.body?.string().orEmpty()
        }
        val (p, ratings) = parseImdb(text) ?: throw OpenSubtitles.Problem("IMDb gave no page for that person.")
        ratings.forEach { (id, rt) -> ImdbRatings.seed(id, rt.score, rt.votes, fresh = true) }
        return p
    }

    private fun suggest(name: String): String {
        val q = name.trim().lowercase()
        if (q.isEmpty()) return ""
        val url = "https://v3.sg.media-imdb.com/suggestion/x".toHttpUrl().newBuilder().addPathSegment("$q.json").build()
        val req = Request.Builder().url(url).header("User-Agent", "Obsi v1").header("Accept", "application/json").build()
        return client.newCall(req).execute().use { r -> if (r.isSuccessful) parseImdbSuggest(r.body?.string().orEmpty(), name) else "" }
    }

    private fun file(context: Context) = File(context.applicationContext.filesDir, "people.json")

    private fun load(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            loaded = true
            val s = runCatching { Movies.json.decodeFromString(Saved.serializer(), file(context).readText()) }.getOrNull() ?: return
            s.people.forEach { (k, v) -> mem.putIfAbsent(k, v) }
            s.ids.forEach { (k, v) -> ids.putIfAbsent(k, v) }
        }
    }

    /** Keeps the 40 newest pages and the names found. Called on the IO thread. */
    private fun save(context: Context) {
        synchronized(this) {
            val newest = mem.values.distinctBy { it.ref.key }.sortedByDescending { it.at }.take(40).associateBy { it.ref.key }
            val keep = Saved(newest, ids.entries.toList().takeLast(2_000).associate { it.key to it.value })
            runCatching {
                val f = file(context)
                val tmp = File(f.parentFile, f.name + ".tmp")
                tmp.writeText(Movies.json.encodeToString(Saved.serializer(), keep))
                if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
            }
        }
    }
}
