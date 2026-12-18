package app.obsi.core.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Words for a song that has no captions. Most music on YouTube has none, so the lyrics come from
 * LRCLIB (lrclib.net), a free, open library of song lyrics with times. Timed lyrics become a
 * transcript like any other: each line starts at its time, so highlights and seeking work.
 * Lyrics with no times are spread over the song.
 */
object Lyrics {
    const val LANG = "lyrics"

    private val http by lazy { OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build() }
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private const val UA = "Obsi apps (Android; open source)"

    /** An artist and a song name, as well as a video's title and channel tell them. */
    data class Song(val artist: String, val track: String)

    private val junk = Regex(
        """\s*[\[(](?:official|lyrics?|audio|video|music video|mv|hd|hq|4k|remaster(?:ed)?|visuali[sz]er|live|explicit|clean|extended|color coded|with lyrics|lyric video|full album)[^\])]*[\])]""",
        RegexOption.IGNORE_CASE,
    )

    /** "Artist - Song (Official Video)" → Song(Artist, Song). A "- Topic" channel names the artist. */
    fun songOf(title: String, channel: String): Song {
        val t = junk.replace(title, "").replace(Regex("""\s+"""), " ").trim()
        val topic = Regex("""^(.+?)\s+-\s+Topic$""").find(channel.trim())?.groupValues?.get(1)
        if (topic != null) return Song(topic, t)
        for (sep in listOf(" - ", " – ", " — ", " | ")) {
            val i = t.indexOf(sep)
            if (i > 0) return Song(t.substring(0, i).trim(), t.substring(i + sep.length).trim().substringBefore(" | ").trim())
        }
        return Song(channel.replace(Regex("""(?i)vevo$|\s*official$"""), "").trim(), t)
    }

    /** A video that is most likely a song: a Topic channel, YouTube's song details, or music words in the title. */
    fun looksLikeMusic(title: String, channel: String, description: String): Boolean =
        channel.trim().endsWith(" - Topic") || channel.endsWith("VEVO", ignoreCase = true) ||
            description.contains("Provided to YouTube by", ignoreCase = true) ||
            Regex("""(?i)[\[(](official (?:music )?video|official audio|lyrics?|lyric video|audio|visuali[sz]er|mv)[\])]""").containsMatchIn(title) ||
            Regex("""(?i)\b(ft\.|feat\.)""").containsMatchIn(title)

    /** Timed lines out of LRC text: "[01:02.50] words". Lines with no words are dropped. */
    fun parseLrc(lrc: String): List<Cue> {
        val stamp = Regex("""\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?]""")
        val raw = mutableListOf<Pair<Double, String>>()
        for (line in lrc.lines()) {
            val stamps = stamp.findAll(line).toList()
            if (stamps.isEmpty()) continue
            val text = line.substring(stamps.last().range.last + 1).trim()
            for (m in stamps) {
                val frac = m.groupValues[3].let { if (it.isEmpty()) 0.0 else ("0.$it").toDouble() }
                raw += (m.groupValues[1].toInt() * 60 + m.groupValues[2].toInt() + frac) to text
            }
        }
        val sorted = raw.sortedBy { it.first }
        return sorted.mapIndexedNotNull { i, (start, text) ->
            if (text.isEmpty()) return@mapIndexedNotNull null
            val next = sorted.getOrNull(i + 1)?.first ?: (start + 5.0)
            Cue(start, (next - start).coerceIn(0.5, 15.0), text)
        }
    }

    /** Lyrics with no times, spread over [durationSec] by their length. */
    fun spread(plain: String, durationSec: Int): List<Cue> {
        val lines = plain.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) return emptyList()
        val total = (if (durationSec > 0) durationSec.toDouble() else lines.size * 4.0)
        val weight = lines.sumOf { it.length + 10 }.toDouble()
        var at = 0.0
        return lines.map { l ->
            val d = total * (l.length + 10) / weight
            Cue(at, d, l).also { at += d }
        }
    }

    /**
     * The lyrics of the song in [title] by [channel], as a transcript. Null when the library has none
     * or the song is instrumental. [durationSec] picks the right version when there are several.
     */
    suspend fun find(title: String, channel: String, durationSec: Int, artistHint: String = ""): TranscriptData? = withContext(Dispatchers.IO) {
        val song = songOf(title, channel).let { if (artistHint.isNotBlank()) it.copy(artist = artistHint) else it }
        val hits = buildList {
            runCatching { addAll(search(mapOf("track_name" to song.track, "artist_name" to song.artist))) }
            if (isEmpty()) runCatching { addAll(search(mapOf("q" to "${song.artist} ${song.track}"))) }
            if (isEmpty()) runCatching { addAll(search(mapOf("q" to junk.replace(title, "").trim()))) }
        }
        val pick = pickBest(hits, durationSec) ?: return@withContext null
        val cues = pick.synced?.let(::parseLrc)?.takeIf { it.isNotEmpty() } ?: pick.plain?.let { spread(it, durationSec) }?.takeIf { it.isNotEmpty() }
            ?: return@withContext null
        TranscriptData(lang = LANG, auto = pick.synced == null, cues = cues)
    }

    data class Hit(val duration: Double, val synced: String?, val plain: String?, val instrumental: Boolean)

    /** The hit closest in length; timed lyrics win when two are as close. Too far off (over 8 s) is not the song. */
    fun pickBest(hits: List<Hit>, durationSec: Int): Hit? =
        hits.filter { !it.instrumental && (!it.synced.isNullOrBlank() || !it.plain.isNullOrBlank()) }
            .filter { durationSec <= 0 || it.duration <= 0 || kotlin.math.abs(it.duration - durationSec) <= 8 }
            .minWithOrNull(compareBy<Hit>({ if (durationSec > 0 && it.duration > 0) kotlin.math.abs(it.duration - durationSec).let { d -> if (d <= 2) 0.0 else d } else 4.0 }, { if (it.synced.isNullOrBlank()) 1 else 0 }))

    private fun search(params: Map<String, String>): List<Hit> {
        val url = "https://lrclib.net/api/search".toHttpUrl().newBuilder().apply { params.forEach { (k, v) -> if (v.isNotBlank()) addQueryParameter(k, v) } }.build()
        val req = Request.Builder().url(url).header("User-Agent", UA).build()
        val body = http.newCall(req).execute().use { if (it.isSuccessful) it.body?.string().orEmpty() else "" }
        val arr = runCatching { json.parseToJsonElement(body) as? JsonArray }.getOrNull() ?: return emptyList()
        return arr.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            Hit((o["duration"] as? JsonPrimitive)?.doubleOrNull ?: 0.0, s("syncedLyrics"), s("plainLyrics"), (o["instrumental"] as? JsonPrimitive)?.booleanOrNull == true)
        }.take(20)
    }
}
