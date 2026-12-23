package app.obsi.core.player

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File
import java.security.MessageDigest

/** One part of a video that viewers marked to skip, in seconds. [kind] is a SponsorBlock category. */
@Serializable
data class SkipPart(val start: Double, val end: Double, val kind: String) {
    /** The same part on every lookup, so an Undo keeps it from being skipped again. */
    val key: String get() = "$kind@${(start * 10).toLong()}"
}

/** A part of video [id] was skipped just now, at [at] (clock ms). Undo goes back to its start. */
data class Skipped(val id: String, val part: SkipPart, val at: Long)

/**
 * Skip sponsors: parts of a YouTube video that viewers marked as a paid ad, a self-promo, a subscribe
 * reminder or the talk in a music video, from SponsorBlock (sponsor.ajay.app, free and open).
 *
 * Only the first 4 letters of a hash of the video id are sent, so the server does not learn which video
 * plays: it sends back the parts of every video whose hash starts the same, and the right one is picked
 * here. The parts are kept on the phone, so a video saved for offline skips them too.
 */
object SponsorSkip {
    /** What is skipped. */
    val KINDS = listOf("sponsor", "selfpromo", "interaction", "music_offtopic")

    /** Shorter than this is not worth a jump. */
    const val MIN_SEC = 1.0

    /** Reached this close to its start (a resume, or a video that starts with one): still skipped. */
    const val LATE_MS = 1_500L

    /** A part that ends this close to where you are is left alone: the jump would be smaller than the notice. */
    const val END_MARGIN_MS = 700L

    fun hashPrefix(id: String): String =
        MessageDigest.getInstance("SHA-256").digest(id.toByteArray()).joinToString("") { "%02x".format(it) }.take(4)

    fun url(id: String): String {
        val cats = java.net.URLEncoder.encode(KINDS.joinToString(",", "[", "]") { "\"$it\"" }, "UTF-8")
        val actions = java.net.URLEncoder.encode("[\"skip\"]", "UTF-8")
        return "https://sponsor.ajay.app/api/skipSegments/${hashPrefix(id)}?categories=$cats&actionTypes=$actions"
    }

    /** The parts of [id] in a reply that holds every video with the same hash start. Bad text gives none. */
    fun parse(body: String, id: String): List<SkipPart> = runCatching {
        val all = Json.parseToJsonElement(body) as? JsonArray ?: return emptyList()
        val mine = all.firstOrNull { (it as? JsonObject)?.get("videoID")?.jsonPrimitive?.contentOrNull == id } as? JsonObject
            ?: return emptyList()
        val parts = mine["segments"]?.jsonArray.orEmpty().mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val kind = o["category"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val action = o["actionType"]?.jsonPrimitive?.contentOrNull ?: "skip"
            if (kind !in KINDS || action != "skip") return@mapNotNull null
            val seg = o["segment"]?.jsonArray ?: return@mapNotNull null
            val a = seg.getOrNull(0)?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
            val b = seg.getOrNull(1)?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
            SkipPart(a, b, kind)
        }
        clean(parts)
    }.getOrDefault(emptyList())

    /** In order, too-short ones gone, and parts that overlap joined into one (the first one's kind). */
    fun clean(parts: List<SkipPart>): List<SkipPart> {
        val out = ArrayList<SkipPart>()
        parts.filter { it.start >= 0 && it.end - it.start >= MIN_SEC }.sortedBy { it.start }.forEach { p ->
            val last = out.lastOrNull()
            if (last != null && p.start <= last.end + 0.2) out[out.lastIndex] = last.copy(end = maxOf(last.end, p.end))
            else out += p
        }
        return out
    }

    /**
     * Where each part is skipped, in ms of the video, from [posMs]. A place at or before [posMs] means "now":
     * that is only so when you are within [LATE_MS] of a part's start. Further in, you went there on purpose,
     * by a seek or Undo, so it plays. Parts in [undone] play too.
     */
    fun plan(parts: List<SkipPart>, posMs: Long, undone: Set<String>): List<Pair<SkipPart, Long>> = parts.mapNotNull { p ->
        if (p.key in undone) return@mapNotNull null
        val a = (p.start * 1000).toLong()
        val b = (p.end * 1000).toLong()
        when {
            a > posMs -> p to a
            posMs - a <= LATE_MS && b - posMs > END_MARGIN_MS -> p to posMs
            else -> null
        }
    }

    /** "Skipped a sponsor": what the notice says. */
    fun notice(kind: String): String = "Skipped " + when (kind) {
        "sponsor" -> "a sponsor"
        "selfpromo" -> "a self-promo"
        "interaction" -> "a subscribe reminder"
        "music_offtopic" -> "the talk"
        IntroLearn.KIND -> "the intro"
        else -> "a part"
    }

    /** A word for a part on the seek bar's card. */
    fun label(kind: String): String = when (kind) {
        "sponsor" -> "Sponsor"
        "selfpromo" -> "Self-promo"
        "interaction" -> "Subscribe reminder"
        "music_offtopic" -> "Talk"
        IntroLearn.KIND -> "Intro"
        else -> "Skipped"
    }

    /** A YouTube video id. Anything else (a lesson, a file) has no parts to look up. */
    fun isVideoId(id: String): Boolean = Regex("[A-Za-z0-9_-]{11}").matches(id)

    /**
     * The parts of each video, from the phone first. A copy younger than [FRESH_MS] is used as it is; an
     * older one is looked up again, and kept when the lookup fails (no network). [fetch] gets the url and gives
     * the reply, null for "no parts" (the server says 404), or throws when it cannot ask.
     */
    class Lookup(private val file: File, private val fetch: (String) -> String?, private val now: () -> Long = System::currentTimeMillis) {
        @Serializable
        data class Kept(val parts: List<SkipPart>, val at: Long)

        private val serializer = MapSerializer(String.serializer(), Kept.serializer())
        private val json = Json { ignoreUnknownKeys = true }
        private var kept: MutableMap<String, Kept>? = null

        private fun load(): MutableMap<String, Kept> = kept ?: runCatching {
            if (file.exists()) json.decodeFromString(serializer, file.readText()).toMutableMap() else null
        }.getOrNull().orEmpty().toMutableMap().also { kept = it }

        private fun save(m: Map<String, Kept>) = runCatching {
            // The newest only, so the file stays small.
            val trimmed = if (m.size <= MAX_KEPT) m else m.entries.sortedByDescending { it.value.at }.take(MAX_KEPT).associate { it.key to it.value }
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.writeText(json.encodeToString(serializer, trimmed))
            tmp.renameTo(file) || run { file.writeText(tmp.readText()); tmp.delete() }
        }

        /** Parts kept on the phone for [id], however old. Never asks the network. */
        @Synchronized fun cached(id: String): List<SkipPart>? = load()[id]?.parts

        /** The parts of [id]. Call it off the main thread. */
        fun get(id: String): List<SkipPart> {
            if (!isVideoId(id)) return emptyList()
            val had = synchronized(this) { load()[id] }
            if (had != null && now() - had.at < FRESH_MS) return had.parts
            val parts = runCatching { fetch(url(id))?.let { parse(it, id) } ?: emptyList() }.getOrElse { return had?.parts.orEmpty() }
            synchronized(this) {
                val m = load()
                m[id] = Kept(parts, now())
                save(m)
            }
            return parts
        }

        companion object {
            const val FRESH_MS = 3L * 24 * 60 * 60 * 1000
            const val MAX_KEPT = 600
        }
    }
}
