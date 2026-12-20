package app.obsi.core.movie

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Finds a movie's real name, year and TMDB number at themoviedb.org, with your own free key. The number
 * lets the subtitle sources find the exact movie, not one with a similar name.
 */
class Tmdb(private val key: String, private val http: OkHttpClient = client) {
    data class Film(val id: Int, val title: String, val year: Int, val original: String = "", val poster: String = "", val tv: Boolean = false, val imdb: String = "")

    /** One season of a series: its number, name and how many episodes it has. */
    data class Season(val n: Int, val name: String, val episodes: Int)
    data class Episode(val n: Int, val name: String)

    /** Movies and series with this name, the best known first. People are left out. */
    suspend fun searchAll(query: String): List<Film> = withContext(Dispatchers.IO) {
        if (key.isBlank()) throw OpenSubtitles.Problem("Add your TMDB key first.")
        parse(get("$BASE/search/multi".toHttpUrl().newBuilder().addQueryParameter("query", query.trim()).addQueryParameter("include_adult", "false")))
    }

    /** A series' seasons, specials last. */
    suspend fun seasons(id: Int): List<Season> = withContext(Dispatchers.IO) {
        if (key.isBlank()) throw OpenSubtitles.Problem("Add your TMDB key first.")
        parseSeasons(get("$BASE/tv/$id".toHttpUrl().newBuilder()))
    }

    /** The episodes of one season. */
    suspend fun episodes(id: Int, season: Int): List<Episode> = withContext(Dispatchers.IO) {
        if (key.isBlank()) throw OpenSubtitles.Problem("Add your TMDB key first.")
        parseEpisodes(get("$BASE/tv/$id/season/$season".toHttpUrl().newBuilder()))
    }

    /** One series in full, as a film page shows it. The rating is the US one, then any other. */
    suspend fun tvDetails(id: Int): FilmInfo = withContext(Dispatchers.IO) {
        if (key.isBlank()) throw OpenSubtitles.Problem("Add your TMDB key first.")
        val text = get("$BASE/tv/$id".toHttpUrl().newBuilder().addQueryParameter("append_to_response", "content_ratings,external_ids,credits,videos"))
        parseTvDetails(text) ?: throw OpenSubtitles.Problem("TMDB gave no details for that series.")
    }

    /** One movie in full: what the film page shows. */
    suspend fun details(id: Int): FilmInfo = withContext(Dispatchers.IO) {
        if (key.isBlank()) throw OpenSubtitles.Problem("Add your TMDB key first.")
        val text = get("$BASE/movie/$id".toHttpUrl().newBuilder().addQueryParameter("append_to_response", "release_dates,external_ids,credits,videos"))
        parseDetails(text) ?: throw OpenSubtitles.Problem("TMDB gave no details for that movie.")
    }

    /** A TMDB list of movies, like "trending/movie/week" or "movie/603/recommendations". */
    suspend fun list(path: String): List<Film> = withContext(Dispatchers.IO) {
        if (key.isBlank()) throw OpenSubtitles.Problem("Add your TMDB key first.")
        parse(get("$BASE/$path".toHttpUrl().newBuilder().addQueryParameter("include_adult", "false")))
    }

    /** One page of a list, and how many pages TMDB says it has. */
    data class Page(val films: List<Film>, val pages: Int)

    /** Page [page] of a TMDB list, with extra query [params] (for "discover/movie" filters). */
    suspend fun page(path: String, page: Int, params: Map<String, String> = emptyMap()): Page = withContext(Dispatchers.IO) {
        if (key.isBlank()) throw OpenSubtitles.Problem("Add your TMDB key first.")
        val b = "$BASE/$path".toHttpUrl().newBuilder().addQueryParameter("include_adult", "false").addQueryParameter("page", page.coerceIn(1, 500).toString())
        params.forEach { (k, v) -> b.addQueryParameter(k, v) }
        val text = get(b)
        val total = (runCatching { Movies.json.parseToJsonElement(text) }.getOrNull() as? JsonObject)
            ?.get("total_pages")?.let { (it as? JsonPrimitive)?.intOrNull } ?: page
        Page(parse(text), total.coerceAtMost(500))
    }

    /** The IMDb id ("tt…") of a film or series, or "" when TMDB has none. */
    suspend fun imdbId(id: Int, tv: Boolean): String = withContext(Dispatchers.IO) {
        if (key.isBlank()) return@withContext ""
        val text = get("$BASE/${if (tv) "tv" else "movie"}/$id/external_ids".toHttpUrl().newBuilder())
        ((runCatching { Movies.json.parseToJsonElement(text) }.getOrNull() as? JsonObject)?.get("imdb_id") as? JsonPrimitive)
            ?.contentOrNull.orEmpty().takeIf { it.startsWith("tt") }.orEmpty()
    }

    /** A person's page as TMDB sends it: details, every credit, and their IMDb id. See [People.parseTmdb]. */
    suspend fun personText(id: Int): String = withContext(Dispatchers.IO) {
        if (key.isBlank()) throw OpenSubtitles.Problem("Add your TMDB key first.")
        get("$BASE/person/$id".toHttpUrl().newBuilder().addQueryParameter("append_to_response", "combined_credits,external_ids"))
    }

    /** The TMDB number of the person called [name], or 0. */
    suspend fun findPerson(name: String): Int = withContext(Dispatchers.IO) {
        if (key.isBlank()) throw OpenSubtitles.Problem("Add your TMDB key first.")
        People.parseTmdbSearch(get("$BASE/search/person".toHttpUrl().newBuilder().addQueryParameter("query", name.trim()).addQueryParameter("include_adult", "false")), name)
    }

    /**
     * Stills of a film for Save scene: a movie's backdrops, an episode's stills (else its series' backdrops).
     * Only the ones with no words on them or English words. Empty when TMDB has none.
     */
    suspend fun stills(id: Int, tv: Boolean = false, season: Int = 0, episode: Int = 0): List<Scenes.Still> = withContext(Dispatchers.IO) {
        if (key.isBlank()) throw OpenSubtitles.Problem("Add your TMDB key first.")
        fun ask(path: String) = parseStills(get("$BASE/$path".toHttpUrl().newBuilder().addQueryParameter("include_image_language", "null,en")))
        when {
            !tv -> ask("movie/$id/images")
            season > 0 && episode > 0 -> runCatching { ask("tv/$id/season/$season/episode/$episode/images") }.getOrDefault(emptyList()).ifEmpty { ask("tv/$id/images") }
            else -> ask("tv/$id/images")
        }
    }

    private fun get(b: okhttp3.HttpUrl.Builder): String {
        // A long "read access token" goes in a header; the short v3 key goes in the address.
        val bearer = key.trim().startsWith("eyJ")
        if (!bearer) b.addQueryParameter("api_key", key.trim())
        val req = Request.Builder().url(b.build()).header("Accept", "application/json")
            .apply { if (bearer) header("Authorization", "Bearer " + key.trim()) }.build()
        try {
            http.newCall(req).execute().use { r ->
                return when (r.code) {
                    in 200..299 -> r.body?.string().orEmpty()
                    401 -> throw OpenSubtitles.Problem("TMDB did not take your key.")
                    404 -> throw OpenSubtitles.Problem("TMDB does not know that movie.")
                    429 -> throw OpenSubtitles.Problem("TMDB is busy. Try again in a moment.")
                    else -> throw OpenSubtitles.Problem("TMDB said no (${r.code}).")
                }
            }
        } catch (e: java.io.IOException) {
            throw OpenSubtitles.Problem("Could not reach TMDB. Check the internet.")
        }
    }

    suspend fun search(query: String, year: Int = 0): List<Film> = withContext(Dispatchers.IO) {
        if (key.isBlank()) throw OpenSubtitles.Problem("Add your TMDB key first.")
        val b = "$BASE/search/movie".toHttpUrl().newBuilder()
            .addQueryParameter("query", query.trim())
            .addQueryParameter("include_adult", "false")
            .apply { if (year > 0) addQueryParameter("year", year.toString()) }
        parse(get(b))
    }

    companion object {
        const val BASE = "https://api.themoviedb.org/3"
        const val KEY_PAGE = "https://www.themoviedb.org/settings/api"
        private val client by lazy { OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).build() }

        /** The stills in TMDB's answer to an images call: an episode's "stills", else the "backdrops". */
        fun parseStills(text: String): List<Scenes.Still> {
            val o = runCatching { Movies.json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return emptyList()
            val list = ((o["stills"] as? JsonArray)?.takeIf { it.isNotEmpty() } ?: (o["backdrops"] as? JsonArray)).orEmpty()
            return list.mapNotNull { e ->
                val x = e as? JsonObject ?: return@mapNotNull null
                val path = (x["file_path"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.startsWith("/") } ?: return@mapNotNull null
                val lang = (x["iso_639_1"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                val votes = (x["vote_average"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: 0.0
                Scenes.Still(path, lang, votes)
            }
        }

        /** A poster's address at TMDB, from its path. "" when there is none. */
        fun poster(path: String, size: String = "w342"): String = if (path.isBlank()) "" else "https://image.tmdb.org/t/p/$size$path"

        /** A movie's details from TMDB's answer. The rating is the US one, then any other. */
        fun parseDetails(text: String): FilmInfo? {
            val o = runCatching { Movies.json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return null
            fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val id = (o["id"] as? JsonPrimitive)?.intOrNull ?: return null
            val genres = (o["genres"] as? JsonArray).orEmpty().mapNotNull { ((it as? JsonObject)?.get("name") as? JsonPrimitive)?.contentOrNull }
            val imdb = s("imdb_id").ifBlank { (((o["external_ids"] as? JsonObject)?.get("imdb_id")) as? JsonPrimitive)?.contentOrNull.orEmpty() }
            val regions = ((o["release_dates"] as? JsonObject)?.get("results") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            fun certIn(r: JsonObject): String = (r["release_dates"] as? JsonArray).orEmpty()
                .mapNotNull { ((it as? JsonObject)?.get("certification") as? JsonPrimitive)?.contentOrNull?.trim() }
                .firstOrNull { it.isNotBlank() }.orEmpty()
            val us = regions.firstOrNull { (it["iso_3166_1"] as? JsonPrimitive)?.contentOrNull == "US" }
            val cert = us?.let(::certIn).orEmpty()
            return FilmInfo(
                tmdbId = id, imdbId = imdb, title = s("title"), year = s("release_date").take(4).toIntOrNull() ?: 0,
                runtime = (o["runtime"] as? JsonPrimitive)?.intOrNull ?: 0, overview = s("overview"),
                poster = s("poster_path"), backdrop = s("backdrop_path"), cert = cert, genres = genres,
                cast = parseCast(o), trailer = parseTrailer(o),
                directors = parseDirectors(o).map { it.name }, directorPeople = parseDirectors(o),
            )
        }

        /** The first 15 billed actors from an answer with "credits". */
        fun parseCast(o: JsonObject): List<CastMember> =
            ((o["credits"] as? JsonObject)?.get("cast") as? JsonArray).orEmpty().mapNotNull { e ->
                val c = e as? JsonObject ?: return@mapNotNull null
                fun s(k: String) = (c[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
                val id = (c["id"] as? JsonPrimitive)?.intOrNull ?: 0
                s("name").takeIf { it.isNotBlank() }?.let { CastMember(it, s("character"), s("profile_path"), tmdbId = id) }
            }.take(15)

        /** Who directed it, from an answer with "credits": up to two, with their TMDB numbers. */
        fun parseDirectors(o: JsonObject): List<CastMember> =
            ((o["credits"] as? JsonObject)?.get("crew") as? JsonArray).orEmpty().mapNotNull { e ->
                val c = e as? JsonObject ?: return@mapNotNull null
                fun s(k: String) = (c[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
                if (s("job") != "Director") return@mapNotNull null
                s("name").takeIf { it.isNotBlank() }?.let { CastMember(it, "Director", s("profile_path"), tmdbId = (c["id"] as? JsonPrimitive)?.intOrNull ?: 0) }
            }.distinctBy { it.name }.take(2)

        /** Who made a series, from its "created_by". */
        fun parseCreators(o: JsonObject): List<CastMember> =
            (o["created_by"] as? JsonArray).orEmpty().mapNotNull { e ->
                val c = e as? JsonObject ?: return@mapNotNull null
                fun s(k: String) = (c[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
                s("name").takeIf { it.isNotBlank() }?.let { CastMember(it, "Creator", s("profile_path"), tmdbId = (c["id"] as? JsonPrimitive)?.intOrNull ?: 0) }
            }.take(2)

        /** The best YouTube trailer from an answer with "videos": an official trailer first, then any trailer, then a teaser. */
        fun parseTrailer(o: JsonObject): String {
            val vids = ((o["videos"] as? JsonObject)?.get("results") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
                .filter { (it["site"] as? JsonPrimitive)?.contentOrNull == "YouTube" }
            fun s(v: JsonObject, k: String) = (v[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val best = vids.sortedByDescending { v ->
                (if (s(v, "type") == "Trailer") 4 else if (s(v, "type") == "Teaser") 1 else 0) + (if (s(v, "official") == "true") 2 else 0)
            }.firstOrNull { s(it, "type") in setOf("Trailer", "Teaser") }
            return best?.let { s(it, "key") }.orEmpty()
        }

        /** Movies, and series from a mixed search. A series has a "name" and a first air date. */
        fun parse(text: String): List<Film> {
            val root = runCatching { Movies.json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return emptyList()
            val list = root["results"] as? JsonArray ?: return emptyList()
            return list.mapNotNull { e ->
                val o = e as? JsonObject ?: return@mapNotNull null
                fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
                val id = (o["id"] as? JsonPrimitive)?.intOrNull ?: return@mapNotNull null
                val kind = s("media_type")
                if (kind != null && kind != "movie" && kind != "tv") return@mapNotNull null
                // A list from a "tv/…" path has no media_type: a series is known by its "name".
                val tv = kind == "tv" || (kind == null && o["title"] == null && o["name"] != null)
                val title = (if (tv) s("name") else s("title"))?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val day = if (tv) s("first_air_date") else s("release_date")
                Film(id, title, day?.take(4)?.toIntOrNull() ?: 0, (if (tv) s("original_name") else s("original_title")).orEmpty(), s("poster_path").orEmpty(), tv)
            }
        }

        fun parseSeasons(text: String): List<Season> {
            val o = runCatching { Movies.json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return emptyList()
            return (o["seasons"] as? JsonArray).orEmpty().mapNotNull { e ->
                val s = e as? JsonObject ?: return@mapNotNull null
                val n = (s["season_number"] as? JsonPrimitive)?.intOrNull ?: return@mapNotNull null
                val count = (s["episode_count"] as? JsonPrimitive)?.intOrNull ?: 0
                if (count <= 0) return@mapNotNull null
                Season(n, (s["name"] as? JsonPrimitive)?.contentOrNull.orEmpty(), count)
            }.sortedBy { if (it.n == 0) Int.MAX_VALUE else it.n }
        }

        fun parseEpisodes(text: String): List<Episode> {
            val o = runCatching { Movies.json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return emptyList()
            return (o["episodes"] as? JsonArray).orEmpty().mapNotNull { e ->
                val s = e as? JsonObject ?: return@mapNotNull null
                val n = (s["episode_number"] as? JsonPrimitive)?.intOrNull ?: return@mapNotNull null
                Episode(n, (s["name"] as? JsonPrimitive)?.contentOrNull.orEmpty())
            }.sortedBy { it.n }
        }

        fun parseTvDetails(text: String): FilmInfo? {
            val o = runCatching { Movies.json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return null
            fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val id = (o["id"] as? JsonPrimitive)?.intOrNull ?: return null
            val genres = (o["genres"] as? JsonArray).orEmpty().mapNotNull { ((it as? JsonObject)?.get("name") as? JsonPrimitive)?.contentOrNull }
            val imdb = (((o["external_ids"] as? JsonObject)?.get("imdb_id")) as? JsonPrimitive)?.contentOrNull.orEmpty()
            val ratings = ((o["content_ratings"] as? JsonObject)?.get("results") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            fun r(x: JsonObject) = (x["rating"] as? JsonPrimitive)?.contentOrNull.orEmpty().trim()
            val cert = (ratings.firstOrNull { (it["iso_3166_1"] as? JsonPrimitive)?.contentOrNull == "US" } ?: ratings.firstOrNull())?.let(::r).orEmpty()
            val run = (o["episode_run_time"] as? JsonArray).orEmpty().firstNotNullOfOrNull { (it as? JsonPrimitive)?.intOrNull } ?: 0
            return FilmInfo(
                tmdbId = id, imdbId = imdb, title = s("name"), year = s("first_air_date").take(4).toIntOrNull() ?: 0,
                runtime = run, overview = s("overview"), poster = s("poster_path"), backdrop = s("backdrop_path"), cert = cert, genres = genres,
                cast = parseCast(o), trailer = parseTrailer(o), tv = true,
                directors = parseCreators(o).map { it.name }, directorPeople = parseCreators(o),
            )
        }

        /** The film that is plainly [title]: the same name, and the same year when one is known. Null when unsure. */
        fun sure(films: List<Film>, title: String, year: Int): Film? {
            fun norm(s: String) = s.lowercase().replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()
            val t = norm(title)
            return films.firstOrNull { f -> (norm(f.title) == t || norm(f.original) == t) && (year == 0 || f.year == 0 || f.year == year) }
        }
    }
}
