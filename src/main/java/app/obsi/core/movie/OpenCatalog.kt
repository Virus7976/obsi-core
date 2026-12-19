package app.obsi.core.movie

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Finds movies and TV shows with no key at all, for people who have not added a TMDB key.
 * IMDb's search box answers the search. TVmaze gives a show's details and its episodes.
 */
object OpenCatalog {
    data class Title(val imdbId: String, val title: String, val year: Int, val tv: Boolean, val poster: String, val stars: String)
    data class Episode(val season: Int, val number: Int, val name: String, val airdate: String, val runtime: Int)
    data class Show(
        val tvmazeId: Int, val imdbId: String, val name: String, val year: Int, val poster: String,
        val summary: String, val genres: List<String>, val runtime: Int,
    )

    private const val IMDB = "https://v3.sg.media-imdb.com/suggestion/x"
    private const val TVMAZE = "https://api.tvmaze.com"

    // Shorts, games and podcasts also come back from IMDb. Only these have subtitles to find.
    private val KINDS = setOf("movie", "tvMovie", "tvSeries", "tvMiniSeries", "tvSpecial")
    private val SERIES = setOf("tvSeries", "tvMiniSeries")

    private val client by lazy {
        OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).followRedirects(true).followSslRedirects(true).build()
    }

    /** Movies and shows with this name, as IMDb's search box shows them. People are left out. */
    suspend fun search(query: String): List<Title> = withContext(Dispatchers.IO) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return@withContext emptyList()
        val url = IMDB.toHttpUrl().newBuilder().addPathSegment("$q.json").build()
        parseSearch(get(url, "IMDb") ?: return@withContext emptyList())
    }

    /** The show with this IMDb number at TVmaze. Null when TVmaze does not know it. */
    suspend fun show(imdbId: String): Show? = withContext(Dispatchers.IO) {
        if (!imdbId.startsWith("tt")) return@withContext null
        val url = "$TVMAZE/lookup/shows".toHttpUrl().newBuilder().addQueryParameter("imdb", imdbId).build()
        // TVmaze answers with a redirect to the show; OkHttp follows it.
        get(url, "TVmaze")?.let(::parseShow)
    }

    /** All episodes of a show, in order. Specials are left out. */
    suspend fun episodes(tvmazeId: Int): List<Episode> = withContext(Dispatchers.IO) {
        val url = "$TVMAZE/shows/$tvmazeId/episodes".toHttpUrl().newBuilder().addQueryParameter("specials", "0").build()
        parseEpisodes(get(url, "TVmaze") ?: return@withContext emptyList())
    }

    /** The answer's text. Null when the site does not know the thing asked for. */
    private fun get(url: HttpUrl, site: String): String? {
        val req = Request.Builder().url(url).header("User-Agent", "Obsi v1").header("Accept", "application/json").build()
        try {
            client.newCall(req).execute().use { r ->
                return when (r.code) {
                    in 200..299 -> r.body?.string().orEmpty()
                    404 -> null
                    429 -> throw OpenSubtitles.Problem("$site is busy. Try again in a moment.")
                    else -> throw OpenSubtitles.Problem("$site said no (${r.code}).")
                }
            }
        } catch (e: java.io.IOException) {
            throw OpenSubtitles.Problem("Could not reach $site. Check the internet.")
        }
    }

    /** Movies and shows from IMDb's search answer. People, games and shorts are left out. */
    fun parseSearch(json: String): List<Title> {
        val root = runCatching { Movies.json.parseToJsonElement(json) }.getOrNull() as? JsonObject ?: return emptyList()
        return (root["d"] as? JsonArray).orEmpty().mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val id = s("id")
            if (!id.startsWith("tt")) return@mapNotNull null
            val kind = s("qid")
            if (kind !in KINDS) return@mapNotNull null
            val title = s("l").trim().ifBlank { return@mapNotNull null }
            val image = ((o["i"] as? JsonObject)?.get("imageUrl") as? JsonPrimitive)?.contentOrNull.orEmpty()
            Title(id, title, (o["y"] as? JsonPrimitive)?.intOrNull ?: 0, kind in SERIES, smallPoster(image), s("s"))
        }
    }

    /** A show from TVmaze's answer. Null when it has no number or name. */
    fun parseShow(json: String): Show? {
        val o = runCatching { Movies.json.parseToJsonElement(json) }.getOrNull() as? JsonObject ?: return null
        fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val id = (o["id"] as? JsonPrimitive)?.intOrNull ?: return null
        val name = s("name").trim().ifBlank { return null }
        val image = o["image"] as? JsonObject
        val poster = (image?.get("medium") as? JsonPrimitive)?.contentOrNull
            ?: (image?.get("original") as? JsonPrimitive)?.contentOrNull ?: ""
        val genres = (o["genres"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        val runtime = (o["averageRuntime"] as? JsonPrimitive)?.intOrNull ?: (o["runtime"] as? JsonPrimitive)?.intOrNull ?: 0
        val imdb = ((o["externals"] as? JsonObject)?.get("imdb") as? JsonPrimitive)?.contentOrNull.orEmpty()
        return Show(id, imdb, name, s("premiered").take(4).toIntOrNull() ?: 0, poster, plainText(s("summary")), genres, runtime)
    }

    /** Episodes from TVmaze's answer, by season and then number. Ones with no number are left out. */
    fun parseEpisodes(json: String): List<Episode> {
        val list = runCatching { Movies.json.parseToJsonElement(json) }.getOrNull() as? JsonArray ?: return emptyList()
        return list.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val season = (o["season"] as? JsonPrimitive)?.intOrNull ?: return@mapNotNull null
            val number = (o["number"] as? JsonPrimitive)?.intOrNull ?: return@mapNotNull null
            Episode(
                season, number, (o["name"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                (o["airdate"] as? JsonPrimitive)?.contentOrNull.orEmpty(), (o["runtime"] as? JsonPrimitive)?.intOrNull ?: 0,
            )
        }.sortedWith(compareBy({ it.season }, { it.number }))
    }

    private val AMAZON = Regex("""^(https://m\.media-amazon\.com/images/.+?)(\._V1_[^/]*)?\.(jpg|jpeg|png)$""")

    /** IMDb gives the full-size poster, often several MB. Amazon makes a small one when the name asks for it. */
    internal fun smallPoster(url: String): String {
        val m = AMAZON.matchEntire(url) ?: return url
        return m.groupValues[1] + "._V1_QL75_UX300_." + m.groupValues[3]
    }

    /** TVmaze summaries are HTML. The app shows plain text. */
    internal fun plainText(html: String): String = html
        // A line break or paragraph end keeps a space; bold and links leave none, so a comma stays next to its word.
        .replace(Regex("(?i)<br\\s*/?>|</p>|</li>"), " ")
        .replace(Regex("<[^>]+>"), "")
        .replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'")
        .replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", " ")
        .replace(Regex("\\s+"), " ")
        .trim()
}
