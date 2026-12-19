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
    data class Film(val id: Int, val title: String, val year: Int, val original: String = "", val poster: String = "")

    /** One movie in full: what the film page shows. */
    suspend fun details(id: Int): FilmInfo = withContext(Dispatchers.IO) {
        if (key.isBlank()) throw OpenSubtitles.Problem("Add your TMDB key first.")
        val text = get("$BASE/movie/$id".toHttpUrl().newBuilder().addQueryParameter("append_to_response", "release_dates,external_ids"))
        parseDetails(text) ?: throw OpenSubtitles.Problem("TMDB gave no details for that movie.")
    }

    /** A TMDB list of movies, like "trending/movie/week" or "movie/603/recommendations". */
    suspend fun list(path: String): List<Film> = withContext(Dispatchers.IO) {
        if (key.isBlank()) throw OpenSubtitles.Problem("Add your TMDB key first.")
        parse(get("$BASE/$path".toHttpUrl().newBuilder().addQueryParameter("include_adult", "false")))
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
            )
        }

        fun parse(text: String): List<Film> {
            val root = runCatching { Movies.json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return emptyList()
            val list = root["results"] as? JsonArray ?: return emptyList()
            return list.mapNotNull { e ->
                val o = e as? JsonObject ?: return@mapNotNull null
                fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
                val id = (o["id"] as? JsonPrimitive)?.intOrNull ?: return@mapNotNull null
                val title = s("title")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                Film(id, title, s("release_date")?.take(4)?.toIntOrNull() ?: 0, s("original_title").orEmpty(), s("poster_path").orEmpty())
            }
        }

        /** The film that is plainly [title]: the same name, and the same year when one is known. Null when unsure. */
        fun sure(films: List<Film>, title: String, year: Int): Film? {
            fun norm(s: String) = s.lowercase().replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()
            val t = norm(title)
            return films.firstOrNull { f -> (norm(f.title) == t || norm(f.original) == t) && (year == 0 || f.year == 0 || f.year == year) }
        }
    }
}
