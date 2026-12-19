package app.obsi.core.movie

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * Subtitles from opensubtitles.com, with your own free API key. Searching is free; each download
 * counts against the key's daily limit (a few a day without an account), and one movie needs one.
 */
class OpenSubtitles(private val key: String, private val token: String = "", private val http: OkHttpClient = client) {
    data class Hit(val fileId: Long, val title: String, val year: Int, val release: String, val lang: String, val downloads: Int)

    class Problem(message: String) : Exception(message)

    /** With a [tmdbId], finds that exact movie; else by its name and year. */
    suspend fun search(title: String, year: Int, lang: String, tmdbId: Int = 0, season: Int = 0, episode: Int = 0, imdbId: String = ""): List<Hit> = withContext(Dispatchers.IO) {
        val ep = season > 0 && episode > 0
        // OpenSubtitles takes the IMDb number without its "tt".
        val imdb = imdbId.removePrefix("tt").trimStart('0').takeIf { it.isNotBlank() && it.all(Char::isDigit) }
        val url = (BASE + "/subtitles").toHttpUrl().newBuilder()
            .apply {
                // An episode: the series' number, then which season and episode.
                if (ep) {
                    when {
                        tmdbId > 0 -> addQueryParameter("parent_tmdb_id", tmdbId.toString())
                        imdb != null -> addQueryParameter("parent_imdb_id", imdb)
                        else -> addQueryParameter("query", title.lowercase().trim())
                    }
                    addQueryParameter("season_number", season.toString())
                    addQueryParameter("episode_number", episode.toString())
                } else if (tmdbId > 0) addQueryParameter("tmdb_id", tmdbId.toString())
                else if (imdb != null) addQueryParameter("imdb_id", imdb)
                else {
                    addQueryParameter("query", title.lowercase().trim())
                    if (year > 0) addQueryParameter("year", year.toString())
                }
            }
            .addQueryParameter("languages", lang.lowercase().ifBlank { "en" })
            .addQueryParameter("type", if (ep) "episode" else "movie")
            .addQueryParameter("order_by", "download_count")
            .build()
        parseSearch(call(Request.Builder().url(url).get()))
    }

    /** The subtitle file's text. */
    suspend fun download(fileId: Long): String = withContext(Dispatchers.IO) {
        val body = """{"file_id":$fileId,"sub_format":"srt"}""".toRequestBody("application/json".toMediaType())
        val link = parseLink(call(Request.Builder().url("$BASE/download").post(body)))
            ?: throw Problem("OpenSubtitles did not give a file.")
        http.newCall(Request.Builder().url(link).header("User-Agent", AGENT).build()).execute().use { r ->
            if (!r.isSuccessful) throw Problem("Could not get the subtitle file.")
            r.body?.bytes()?.let(::text) ?: throw Problem("The subtitle file was empty.")
        }
    }

    /** Signs in to your free account, which gives 20 downloads a day instead of 5. The answer is a token for [OpenSubtitles]. */
    suspend fun login(user: String, password: String): String = withContext(Dispatchers.IO) {
        val body = Movies.json.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), kotlinx.serialization.json.buildJsonObject {
            put("username", JsonPrimitive(user.trim())); put("password", JsonPrimitive(password))
        }).toRequestBody("application/json".toMediaType())
        val text = try { call(Request.Builder().url("$BASE/login").post(body)) }
        catch (e: Problem) { throw if (e.message?.contains("did not take") == true) Problem("OpenSubtitles did not take your name or password.") else e }
        runCatching { Movies.json.parseToJsonElement(text) }.getOrNull().obj()?.s("token") ?: throw Problem("OpenSubtitles did not sign you in.")
    }

    private fun call(b: Request.Builder): String {
        if (key.isBlank()) throw Problem("Add your OpenSubtitles key first.")
        val req = b.header("Api-Key", key.trim()).header("User-Agent", AGENT).header("Accept", "application/json")
            .apply { if (token.isNotBlank()) header("Authorization", "Bearer $token") }.build()
        return try {
            http.newCall(req).execute().use { r ->
                val text = r.body?.string().orEmpty()
                when (r.code) {
                    in 200..299 -> text
                    401, 403 -> throw Problem("OpenSubtitles did not take your key.")
                    406 -> throw Problem("Today's downloads for this key are used up. Try again tomorrow.")
                    429 -> throw Problem("OpenSubtitles is busy. Try again in a moment.")
                    else -> throw Problem("OpenSubtitles said no (${r.code}).")
                }
            }
        } catch (e: java.io.IOException) {
            throw Problem("Could not reach OpenSubtitles. Check the internet.")
        }
    }

    companion object {
        const val BASE = "https://api.opensubtitles.com/api/v1"
        const val KEY_PAGE = "https://www.opensubtitles.com/en/consumers"
        private val AGENT = "Obsi v1"
        private val client by lazy { OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build() }

        private fun JsonElement?.obj() = this as? JsonObject
        private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
        private fun JsonObject.i(k: String) = (this[k] as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() }

        fun parseSearch(text: String): List<Hit> {
            val root = runCatching { Movies.json.parseToJsonElement(text) }.getOrNull().obj() ?: return emptyList()
            val data = root["data"] as? JsonArray ?: return emptyList()
            return data.mapNotNull { e ->
                val a = e.obj()?.get("attributes").obj() ?: return@mapNotNull null
                val file = (a["files"] as? JsonArray)?.firstOrNull().obj() ?: return@mapNotNull null
                val id = (file["file_id"] as? JsonPrimitive)?.longOrNull ?: return@mapNotNull null
                val f = a["feature_details"].obj()
                Hit(
                    fileId = id,
                    title = f?.s("movie_name") ?: f?.s("title") ?: "",
                    year = f?.i("year") ?: 0,
                    release = a.s("release").orEmpty().ifBlank { file.s("file_name").orEmpty() },
                    lang = a.s("language").orEmpty(),
                    downloads = a.i("download_count") ?: 0,
                )
            }
        }

        fun parseLink(text: String): String? =
            runCatching { Movies.json.parseToJsonElement(text) }.getOrNull().obj()?.s("link")?.takeIf { it.startsWith("http") }

        /** Subtitle bytes as text. Most files are UTF-8; older ones are Windows-1252. */
        fun text(bytes: ByteArray): String {
            val b = if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) bytes.copyOfRange(3, bytes.size) else bytes
            val dec = Charsets.UTF_8.newDecoder()
            return runCatching { dec.decode(java.nio.ByteBuffer.wrap(b)).toString() }.getOrElse { String(b, charset("windows-1252")) }
        }
    }
}
