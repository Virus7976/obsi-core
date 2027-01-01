package app.obsi.core.source

import app.obsi.core.data.ClipOrigin
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

/**
 * Where each part of a compilation or clip comes from: one [Segment] per stretch of it, with the full video it was
 * cut from and the second there. Built in the background by [SourceMapper], kept on the phone by [SourceMapStore],
 * so a compilation is worked out once. Pure Kotlin, tested on the computer.
 */
@Serializable
data class SourceMap(
    val compilationId: String,
    val resolvedAt: Long = 0L,
    val segments: List<Segment> = emptyList(),
    /** Network asks spent on this video so far, against [SourceMapper.BUDGET]. */
    val spent: Int = 0,
    /** The description and YouTube's own links were read (so they are not read again). */
    val hintsRead: Boolean = false,
    /** Videos the description or YouTube names as a possible source, best first. Each is checked before it counts. */
    val hints: List<SourceSignals.Candidate> = emptyList(),
    /** Every full video found for this clip, best first: tried first for any other part, with no search. */
    val origins: List<Origin> = emptyList(),
) {
    /** The part with a full video that covers second [t]: a sure one before a close match. Null when none. */
    fun at(t: Double): Segment? =
        segments.filter { it.origin != null && it.status != ClipOrigin.NONE && t >= it.fromT - 0.5 && t <= it.toT + 0.5 }
            .minWithOrNull(compareBy<Segment> { if (it.status == ClipOrigin.CONFIRMED) 0 else 1 }.thenByDescending { it.confidence })

    /** True when second [t] was looked at and nothing was found (within the last [SourceMapStore.FORGET_NONE_DAYS]). */
    fun triedAt(t: Double): Boolean = segments.any { t >= it.fromT - 0.5 && t <= it.toT + 0.5 }

    /** The origin of a highlight that starts at [t] in this clip, for its note. Null when its part has none. */
    fun originFor(t: Double, viaTitle: String = ""): ClipOrigin? {
        val s = at(t) ?: return null
        val o = s.origin ?: return null
        return ClipOrigin(
            o.videoId, (t + o.offset).coerceAtLeast(0.0), s.confidence, s.status, o.title, o.channel, compilationId, viaTitle,
        )
    }

    /** This map with [s] in it. Parts it overlaps that are worse (none, or a lower status) are cut back or go. */
    fun with(s: Segment): SourceMap {
        val out = ArrayList<Segment>()
        for (x in segments) {
            val overlaps = x.toT > s.fromT && x.fromT < s.toT
            if (!overlaps) { out += x; continue }
            if (rank(x) > rank(s)) {
                // A better part is already there: the new one only fills around it.
                out += x
                continue
            }
            if (x.fromT < s.fromT) out += x.copy(toT = s.fromT)
            if (x.toT > s.toT) out += x.copy(fromT = s.toT)
        }
        val keep = out.filter { it.toT - it.fromT > 0.2 }
        // What the new part overlaps of a better part is trimmed off it.
        var piece = listOf(s)
        for (b in keep.filter { rank(it) > rank(s) }) piece = piece.flatMap { p ->
            if (b.toT <= p.fromT || b.fromT >= p.toT) listOf(p)
            else listOfNotNull(p.copy(toT = b.fromT).takeIf { b.fromT > p.fromT }, p.copy(fromT = b.toT).takeIf { b.toT < p.toT })
        }
        return copy(segments = (keep + piece.filter { it.toT - it.fromT > 0.2 }).sortedBy { it.fromT })
    }

    private fun rank(s: Segment): Int = when (s.status) { ClipOrigin.CONFIRMED -> 2; ClipOrigin.LIKELY -> 1; else -> 0 }

    /** The first second at or after [t] that no part covers yet, or null when all is covered up to [end]. */
    fun nextGap(t: Double, end: Double): Double? {
        var x = t.coerceAtLeast(0.0)
        var moved = true
        while (moved && x < end) {
            moved = false
            for (s in segments) if (x >= s.fromT - 0.5 && x < s.toT) { x = s.toT + 0.01; moved = true }
        }
        return if (x < end) x else null
    }
}

/** One stretch of a clip, [fromT] until [toT] seconds, and the full video it comes from. */
@Serializable
data class Segment(
    val fromT: Double,
    val toT: Double,
    val origin: Origin? = null,
    val confidence: Double = 0.0,
    /** [ClipOrigin.CONFIRMED], [ClipOrigin.LIKELY] or [ClipOrigin.NONE] (looked at, nothing found). */
    val status: String = ClipOrigin.NONE,
    /** How it was found: description, chapter, shorts_link, search or same_source ([SourceSignals]). */
    val via: String = "",
    /** When it was found, in milliseconds. A none is forgotten after [SourceMapStore.FORGET_NONE_DAYS]. */
    val at: Long = 0L,
)

/** A full video, and how its time relates to the clip's: second t of the clip is second t + [offset] in it. */
@Serializable
data class Origin(
    val videoId: String,
    val title: String = "",
    val channel: String = "",
    /** The second in the full video where the segment starts. */
    val originT: Double = 0.0,
    val offset: Double = 0.0,
)

/**
 * The source maps on the phone, one small file per clip, like [CaptionCache]. A part where nothing was found is
 * forgotten after [FORGET_NONE_DAYS], so a full video that goes up later is still found.
 */
class SourceMapStore(private val dir: File) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    private fun file(id: String): File {
        val h = MessageDigest.getInstance("SHA-1").digest(id.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }.take(24)
        return File(dir, "$h.json")
    }

    fun has(id: String): Boolean = file(id).isFile

    /** The kept map of [id], or null. Old "nothing found" parts are left out. */
    fun get(id: String, now: Long = System.currentTimeMillis()): SourceMap? {
        val f = file(id)
        if (!f.isFile) return null
        val m = runCatching { json.decodeFromString(SourceMap.serializer(), f.readText(Charsets.UTF_8)) }.getOrNull() ?: return null
        if (m.compilationId != id) return null
        val fresh = m.segments.filter { it.status != ClipOrigin.NONE || now - it.at < FORGET_NONE_DAYS * 86_400_000L }
        return if (fresh.size == m.segments.size) m else m.copy(segments = fresh)
    }

    /** Keeps [m]: a new file first, then put in place, so a kill while writing never leaves half a file. */
    fun put(m: SourceMap) {
        runCatching {
            dir.mkdirs()
            val f = file(m.compilationId)
            val tmp = File(dir, f.name + ".tmp")
            tmp.writeText(json.encodeToString(SourceMap.serializer(), m), Charsets.UTF_8)
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }
    }

    companion object {
        const val FORGET_NONE_DAYS = 7
    }
}
