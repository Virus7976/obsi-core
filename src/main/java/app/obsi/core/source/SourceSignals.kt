package app.obsi.core.source

import app.obsi.core.data.Chapter
import app.obsi.core.data.RealAuthor
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The free hints a clip gives about where it was cut from, read from what is already fetched: links in its
 * description (with a time when there is one), chapters, and the links YouTube itself puts on a Short or in the
 * description's cards. Every hint is only a candidate: [SourceMapper] checks each against the video's captions
 * before it is believed, because descriptions link to channel pages and other uploads as often as to the source.
 *
 * Pure Kotlin, tested on the computer. YouTube's answers are read by walking the JSON for the few keys that
 * matter, never by a fixed path: a renamed field then finds less, and never crashes.
 */
object SourceSignals {
    /** A video named as a possible source: [compT] the second in the clip it covers, [originT] the second in it. -1 when not known. */
    @Serializable
    data class Candidate(val videoId: String, val compT: Double = -1.0, val originT: Double = -1.0, val weight: Int = 1, val via: String = VIA_DESCRIPTION)

    const val VIA_DESCRIPTION = "description"
    const val VIA_CHAPTER = "chapter"
    const val VIA_LINK = "shorts_link"
    const val VIA_SEARCH = "search"
    const val VIA_SAME = "same_source"

    /** At most this many hinted videos are tried for one clip. */
    const val MAX_CANDIDATES = 8

    private val ytLink = Regex("""(?:youtube\.com/(?:watch\?(?:[^\s]*&)?v=|live/|shorts/|embed/|clip/)|youtu\.be/)([A-Za-z0-9_-]{11})([^\s)\]]*)""")
    private val sourceWords = Regex(
        """\b(original|full|source|sources|credit|credits|podcast|episode|ep\.?|interview|uncut|entire|complete|whole|taken from|clip from|via|courtesy|watch the)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val stamp = Regex("""(?:^|[\s(\[])((?:\d{1,2}:)?\d{1,2}:\d{2})(?=$|[\s)\]:\-–—|])""")

    /** "1:02:14" or "4:21" as seconds, or -1. */
    fun seconds(s: String): Double {
        val parts = s.trim().split(':').map { it.toIntOrNull() ?: return -1.0 }
        if (parts.size !in 2..3) return -1.0
        return parts.fold(0.0) { acc, n -> acc * 60 + n }
    }

    /** The t= of a link's query ("?t=3734", "&t=1h2m14s", "&start=90"), in seconds, or -1. */
    fun linkTime(rest: String): Double {
        val m = Regex("""[?&#](?:t|start|time_continue)=([0-9hms]+)""").find(rest) ?: return -1.0
        val v = m.groupValues[1]
        v.toIntOrNull()?.let { return it.toDouble() }
        val hms = Regex("""^(?:(\d+)h)?(?:(\d+)m)?(?:(\d+)s?)?$""").find(v) ?: return -1.0
        val (h, mi, s) = hms.destructured
        val total = (h.toIntOrNull() ?: 0) * 3600 + (mi.toIntOrNull() ?: 0) * 60 + (s.toIntOrNull() ?: 0)
        return if (total > 0) total.toDouble() else -1.0
    }

    /**
     * Videos the description names, best first. A time stamp on the same line ("02:14 Tate on discipline:
     * youtu.be/X?t=3300") ties a part of the clip to its place in the source. A line that says "full", "source",
     * "podcast" and so on weighs more than a bare link, which is most often another video of the same channel.
     */
    fun fromDescription(description: String, selfId: String): List<Candidate> {
        val out = ArrayList<Candidate>()
        for (line in description.lines().take(200)) {
            val links = ytLink.findAll(line).toList()
            if (links.isEmpty()) continue
            val at = stamp.find(line)?.groupValues?.get(1)?.let(::seconds) ?: -1.0
            val worded = sourceWords.containsMatchIn(line)
            for (m in links) {
                val id = m.groupValues[1]
                if (id == selfId) continue
                val t = linkTime(m.groupValues[2])
                val w = (if (at >= 0) 4 else 0) + (if (worded) 3 else 0) + (if (t >= 0) 1 else 0) + 1
                out += Candidate(id, at, t, w, VIA_DESCRIPTION)
            }
        }
        return merge(out)
    }

    /** One entry per video, the best hint kept, timed hints for other parts of the clip kept too. Best first. */
    fun merge(list: List<Candidate>): List<Candidate> {
        val seen = LinkedHashMap<String, Candidate>()
        val timed = ArrayList<Candidate>()
        for (c in list) {
            val was = seen[c.videoId]
            if (was == null || c.weight > was.weight) seen[c.videoId] = c
            if (c.compT >= 0 && timed.none { it.videoId == c.videoId && it.compT == c.compT }) timed += c
        }
        val best = seen.values.sortedByDescending { it.weight }
        // The same video at two times in a chapter list: both times are kept, as two hints.
        val extra = timed.filter { t -> best.none { it.videoId == t.videoId && it.compT == t.compT } }
        return (best + extra).take(MAX_CANDIDATES * 2)
    }

    /**
     * A chapter's speaker, when its title names one: "Andrew Tate on discipline", "David Goggins - Stay hard".
     * Null when the title names no one.
     */
    fun speakerOf(title: String): String? {
        val head = title.split(Regex("""\s+[-–—|:]\s+|\s+on\s+|\s*[,(]""")).first().trim()
        return head.takeIf { RealAuthor.looksLikeName(it) }
    }

    /**
     * True for a video that is likely pieces of other videos: a compilation ([SourceRules.looksMixed]), a
     * description that names sources, or a short clip that is not music. [durationSec] 0 is not known.
     */
    fun looksLikeClip(title: String, channel: String, description: String, durationSec: Int, selfId: String, music: Boolean): Boolean {
        if (SourceRules.looksMixed(title, channel, description)) return true
        if (fromDescription(description, selfId).any { it.weight >= 4 }) return true
        if (music) return false
        return durationSec in 1..CLIP_SECONDS
    }

    /** A video this short, not music, is treated as a clip that may have a full video. */
    const val CLIP_SECONDS = 20 * 60

    // ---------- YouTube's own answers ----------

    /** Keys whose insides hold what the uploader or YouTube links as the source: description, cards, the Short's related link. */
    private val linkAreas = setOf(
        "structuredDescriptionContentRenderer", "videoDescriptionInfocardsSectionRenderer", "attributedDescriptionBodyText",
        "reelPlayerOverlayRenderer", "reelPlayerHeaderSupportedRenderers", "pivotButton", "infoPanel", "videoAttributesSectionViewModel",
        "expandableVideoDescriptionBodyRenderer",
    )

    /**
     * Videos YouTube itself links from a clip's answer ([root], a /next or /reel answer): a Short's related video,
     * the description's cards and links. Only inside [linkAreas], never the recommendations beside it.
     */
    fun linkedIds(root: JsonElement?, selfId: String): List<String> {
        val out = LinkedHashSet<String>()
        fun collect(e: JsonElement?, depth: Int) {
            if (e == null || depth > 40 || out.size >= MAX_CANDIDATES) return
            when (e) {
                is JsonObject -> {
                    (e["watchEndpoint"] as? JsonObject)?.let { w -> (w["videoId"] as? JsonPrimitive)?.contentOrNullSafe()?.let { out += it } }
                    (e["reelWatchEndpoint"] as? JsonObject)?.let { w -> (w["videoId"] as? JsonPrimitive)?.contentOrNullSafe()?.let { out += it } }
                    for ((k, v) in e) {
                        if (k == "url" && v is JsonPrimitive) v.contentOrNullSafe()?.let { u -> ytLink.find(u)?.groupValues?.get(1)?.let { out += it } }
                        collect(v, depth + 1)
                    }
                }
                is JsonArray -> e.forEach { collect(it, depth + 1) }
                else -> {}
            }
        }
        fun find(e: JsonElement?, depth: Int) {
            if (e == null || depth > 60) return
            when (e) {
                is JsonObject -> for ((k, v) in e) if (k in linkAreas) collect(v, 0) else find(v, depth + 1)
                is JsonArray -> e.forEach { find(it, depth + 1) }
                else -> {}
            }
        }
        find(root, 0)
        return out.filter { it != selfId && Regex("""^[A-Za-z0-9_-]{11}$""").matches(it) }.take(MAX_CANDIDATES)
    }

    /** The chapters in a /next answer (macroMarkersListItemRenderer: title, timeDescription). Empty when none. */
    fun chaptersOf(root: JsonElement?): List<Chapter> {
        val out = ArrayList<Chapter>()
        fun text(e: JsonElement?): String = when (e) {
            is JsonPrimitive -> e.contentOrNullSafe().orEmpty()
            is JsonObject -> (e["simpleText"] as? JsonPrimitive)?.contentOrNullSafe()
                ?: (e["runs"] as? JsonArray)?.joinToString("") { r -> ((r as? JsonObject)?.get("text") as? JsonPrimitive)?.contentOrNullSafe().orEmpty() }
                ?: (e["content"] as? JsonPrimitive)?.contentOrNullSafe().orEmpty()
            else -> ""
        }
        fun walk(e: JsonElement?, depth: Int) {
            if (e == null || depth > 60) return
            when (e) {
                is JsonObject -> {
                    val m = e["macroMarkersListItemRenderer"] as? JsonObject
                    if (m != null) {
                        val t = seconds(text(m["timeDescription"]))
                        val title = text(m["title"]).trim()
                        if (t >= 0 && out.none { it.start == t }) out += Chapter(t, title)
                    } else for (v in e.values) walk(v, depth + 1)
                }
                is JsonArray -> e.forEach { walk(it, depth + 1) }
                else -> {}
            }
        }
        walk(root, 0)
        return out.sortedBy { it.start }
    }

    /** The full description in a /next answer (attributedDescriptionBodyText.content), or "". */
    fun descriptionOf(root: JsonElement?): String {
        fun walk(e: JsonElement?, depth: Int): String? {
            if (e == null || depth > 60) return null
            return when (e) {
                is JsonObject -> {
                    ((e["attributedDescriptionBodyText"] as? JsonObject)?.get("content") as? JsonPrimitive)?.contentOrNullSafe()
                        ?: e.values.firstNotNullOfOrNull { walk(it, depth + 1) }
                }
                is JsonArray -> e.firstNotNullOfOrNull { walk(it, depth + 1) }
                else -> null
            }
        }
        return walk(root, 0).orEmpty()
    }

    private fun JsonPrimitive.contentOrNullSafe(): String? = if (isString) content else null

    // ---------- searching ----------

    private val stop = setOf(
        "the", "a", "an", "and", "or", "but", "so", "to", "of", "in", "on", "at", "for", "with", "is", "are", "was", "were", "be",
        "been", "it", "its", "that", "this", "i", "you", "he", "she", "we", "they", "me", "my", "your", "im", "its", "dont", "like",
        "just", "know", "yeah", "uh", "um", "oh", "okay", "ok", "what", "mean", "gonna", "really", "do", "have", "has", "if", "not",
        "no", "yes", "all", "get", "got", "can", "will", "would", "there", "then", "thats", "right", "well", "going", "say", "said",
        "one", "as", "about", "up", "out", "them", "him", "her", "his", "our", "us",
    )

    /**
     * The rarest run of [n] words in [words], for a search in quotes: most words that are not filler, numbers and
     * long words first. Null when the words are too few or all filler.
     */
    fun rarePhrase(words: List<String>, n: Int = 10, skip: Set<String> = emptySet()): String? {
        if (words.size < minOf(n, 6)) return null
        val k = minOf(n, words.size)
        var best: String? = null
        var bestScore = -1.0
        for (i in 0..words.size - k) {
            val run = words.subList(i, i + k)
            val phrase = run.joinToString(" ")
            if (phrase in skip) continue
            val score = run.sumOf { w ->
                when {
                    w in stop -> 0.0
                    w.any { it.isDigit() } -> 2.0
                    w.length >= 7 -> 1.6
                    else -> 1.0
                }
            }
            if (score > bestScore) { bestScore = score; best = phrase }
        }
        return best?.takeIf { bestScore >= k * 0.35 }
    }

    private val notAnOriginal = Regex("""\b(compilations?|best of|#shorts|shorts|mashup|edit|reaction|reacts?|tiktok)\b""", RegexOption.IGNORE_CASE)

    /** A search hit worth checking as the full video of a [clipSeconds]-long part: longer than it, and not another clip. */
    fun worthChecking(title: String, channel: String, durationSec: Int, clipSeconds: Double): Boolean {
        // Not SourceRules.looksMixed: a full interview is often titled "… on discipline", which it counts as a mix.
        if (notAnOriginal.containsMatchIn(title) || channel.isBlank() && title.isBlank()) return false
        return durationSec <= 0 || durationSec >= 2 * clipSeconds
    }
}
