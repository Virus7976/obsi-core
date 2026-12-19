package app.obsi.core.movie

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Subtitles from Wyzie Subs (sub.wyzie.io), which gathers several subtitle sites. A free key gives
 * 1,000 requests a day. It finds a movie by its TMDB number, so it needs one.
 */
class Wyzie(private val key: String, private val http: OkHttpClient = client) {
    data class Hit(val url: String, val release: String, val lang: String, val downloads: Int)

    /** With a [season] and [episode], [tmdbId] is a series and this finds that one episode. */
    suspend fun search(tmdbId: Int, lang: String, season: Int = 0, episode: Int = 0): List<Hit> = search(tmdbId.toString(), lang, season, episode)

    /** [id] is a TMDB number or an IMDb number like "tt0312172". */
    suspend fun search(id: String, lang: String, season: Int = 0, episode: Int = 0): List<Hit> = withContext(Dispatchers.IO) {
        val url = "$BASE/search".toHttpUrl().newBuilder()
            .addQueryParameter("id", id)
            .apply { if (season > 0 && episode > 0) { addQueryParameter("season", season.toString()); addQueryParameter("episode", episode.toString()) } }
            .addQueryParameter("language", lang.ifBlank { "en" })
            .addQueryParameter("format", "srt")
            .addQueryParameter("sort", "downloads")
            .addQueryParameter("key", key.trim())
            .build()
        val text = get(url.toString()) ?: return@withContext emptyList()
        parse(String(text, Charsets.UTF_8))
    }

    /** The file's text. A zipped file is opened and its first subtitle file read. */
    suspend fun download(url: String): String = withContext(Dispatchers.IO) {
        val bytes = get(url) ?: throw OpenSubtitles.Problem("Wyzie Subs has lost that file. Try another.")
        OpenSubtitles.text(unzip(bytes) ?: bytes)
    }

    /** The answer's bytes, or null when there is nothing there (404). */
    private fun get(url: String): ByteArray? {
        if (key.isBlank()) throw OpenSubtitles.Problem("Add your Wyzie Subs key first.")
        val req = Request.Builder().url(url).header("Accept", "application/json").header("User-Agent", "Obsi v1").build()
        return try {
            http.newCall(req).execute().use { r ->
                when (r.code) {
                    404 -> null
                    in 200..299 -> r.body?.bytes() ?: ByteArray(0)
                    401, 403 -> throw OpenSubtitles.Problem("Wyzie Subs did not take your key.")
                    429 -> throw OpenSubtitles.Problem("Today's Wyzie Subs requests are used up.")
                    else -> throw OpenSubtitles.Problem("Wyzie Subs said no (${r.code}).")
                }
            }
        } catch (e: java.io.IOException) {
            throw OpenSubtitles.Problem("Could not reach Wyzie Subs. Check the internet.")
        }
    }

    companion object {
        const val BASE = "https://sub.wyzie.io"
        const val KEY_PAGE = "https://sub.wyzie.io/redeem"
        private val client by lazy { OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build() }

        fun parse(text: String): List<Hit> {
            val root = runCatching { Movies.json.parseToJsonElement(text) }.getOrNull() ?: return emptyList()
            val list: List<JsonElement> = when (root) {
                is JsonArray -> root
                is JsonObject -> (root["data"] as? JsonArray ?: root["results"] as? JsonArray ?: JsonArray(listOf(root)))
                else -> emptyList()
            }
            return list.mapNotNull { e ->
                val o = e as? JsonObject ?: return@mapNotNull null
                fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
                val url = s("url")?.takeIf { it.startsWith("http") } ?: return@mapNotNull null
                if (s("format")?.equals("srt", true) == false) return@mapNotNull null
                Hit(url, s("release") ?: s("fileName") ?: s("media").orEmpty(), s("language").orEmpty(), (o["downloadCount"] as? JsonPrimitive)?.intOrNull ?: 0)
            }
        }

        /** The first subtitle file in a zip, or null when [bytes] is not a zip. */
        fun unzip(bytes: ByteArray): ByteArray? {
            if (bytes.size < 4 || bytes[0] != 'P'.code.toByte() || bytes[1] != 'K'.code.toByte()) return null
            return runCatching {
                java.util.zip.ZipInputStream(bytes.inputStream()).use { z ->
                    generateSequence { z.nextEntry }.firstOrNull { !it.isDirectory && Regex("""\.(srt|vtt)$""", RegexOption.IGNORE_CASE).containsMatchIn(it.name) }
                        ?.let { z.readBytes() }
                }
            }.getOrNull()
        }
    }
}
