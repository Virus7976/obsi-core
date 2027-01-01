package app.obsi.core.source

import app.obsi.core.data.Cue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.security.MessageDigest

/**
 * Captions of other videos, read while looking for where a quote is from ([SourceFinder]), kept [days] days per
 * video id, so the same video is never fetched twice in a month. A video with no captions is kept too (as none).
 * Pure Kotlin over a folder, tested on the computer.
 */
class CaptionCache(private val dir: File, private val days: Int = 30) {
    private fun file(videoId: String): File {
        val h = MessageDigest.getInstance("SHA-1").digest(videoId.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }.take(24)
        return File(dir, "$h.json")
    }

    /** The kept captions of [videoId] (empty: it has none), or null when not kept or older than [days]. */
    fun get(videoId: String, now: Long = System.currentTimeMillis()): List<Cue>? {
        val f = file(videoId)
        if (!f.isFile || now - f.lastModified() > days * 86_400_000L) return null
        val arr = runCatching { Json.parseToJsonElement(f.readText(Charsets.UTF_8)) as? JsonArray }.getOrNull() ?: return null
        return arr.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val s = (o["s"] as? JsonPrimitive)?.doubleOrNull ?: return@mapNotNull null
            Cue(s, (o["d"] as? JsonPrimitive)?.doubleOrNull ?: 0.0, (o["t"] as? JsonPrimitive)?.contentOrNull.orEmpty())
        }
    }

    /**
     * The kept captions of [videoId], else what [fetch] gives, kept. A fetch that failed (null: no network, YouTube
     * said no) is not kept, so one bad moment never hides a video's captions for [days] days.
     */
    suspend fun getOrFetch(videoId: String, fetch: suspend () -> List<Cue>?): List<Cue>? {
        get(videoId)?.let { return it }
        val got = fetch() ?: return null
        put(videoId, got)
        return got
    }

    /**
     * Takes out the oldest kept captions until all of them fit in [maxBytes]. A full video's captions can be a few
     * hundred KB, and the full-video finder reads many, so the folder is kept small.
     */
    fun trim(maxBytes: Long = MAX_BYTES) {
        runCatching {
            val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".json") }?.sortedBy { it.lastModified() } ?: return
            var total = files.sumOf { it.length() }
            for (f in files) {
                if (total <= maxBytes) break
                total -= f.length()
                f.delete()
            }
        }
    }

    /** Keeps [cues] for [videoId] (an empty list: it has none). */
    fun put(videoId: String, cues: List<Cue>) {
        runCatching {
            dir.mkdirs()
            val text = buildJsonArray { cues.forEach { c -> add(buildJsonObject { put("s", c.start); put("d", c.dur); put("t", c.text) }) } }.toString()
            file(videoId).writeText(text, Charsets.UTF_8)
        }
    }

    companion object {
        /** The most the kept captions may take on the phone. */
        const val MAX_BYTES = 50L * 1024 * 1024
    }
}
