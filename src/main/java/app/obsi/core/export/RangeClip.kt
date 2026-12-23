package app.obsi.core.export

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap

/**
 * A clip of a long stream without downloading the whole stream: only the stream's header and the few segments the
 * clip falls in. A 20 second clip of an hour-long 720p video is a few megabytes instead of a few hundred.
 *
 * It works on fragmented MP4 (how YouTube and most DASH servers serve their video-only and M4A streams): the file
 * starts with a header (`ftyp` and `moov`), then an index (`sidx`) that says where each segment starts and how long
 * it plays, then the segments (`moof` and `mdat`). [plan] reads the header and the index (a few kilobytes), [span]
 * picks the segments that cover the clip, and [fetch] writes the header and those segments into one small file that
 * the phone's [android.media.MediaExtractor] reads like any MP4. [MediaJoin.clipParts] cuts the clip from it.
 *
 * When a stream has no index (a progressive MP4 like YouTube's 360p file, a WebM), [plan] fails with [NoIndex]: cut
 * from the whole file instead.
 *
 * ```
 * val v = RangeClip.Stream(videoSource, RangeClip.Index.of(initEnd, indexStart, indexEnd))
 * val part = RangeClip.fetch(http, v, from, to, workFile) { done, total -> progress(done.toFloat() / total) }
 * MediaJoin.clipParts(listOf(part.toPart()), out, from, to)
 * ```
 * The pure parts ([boxes], [parseSidx], [span], [shiftSec], [bytes]) are tested on the computer, and [plan] and
 * [fetch] against a local server.
 */
object RangeClip {
    /** How far into a stream the index is looked for when the server did not say where it is. */
    const val LOOK = 256L * 1024

    /** The most of a stream's start read to find its index. Past it, the stream is treated as having none. */
    const val LOOK_MAX = 2L * 1024 * 1024

    /** The stream has no index to cut by: cut from the whole file. */
    class NoIndex(message: String) : IOException(message)

    /**
     * Where a stream's index is, when the server says (YouTube's `initRange` and `indexRange`): the header is bytes 0
     * to [initEnd], the `sidx` box [indexStart] to [indexEnd].
     */
    data class Index(val initEnd: Long, val indexStart: Long, val indexEnd: Long) {
        companion object {
            /** An [Index] from the three numbers, or null when any is missing or they do not make sense. */
            fun of(initEnd: Long?, indexStart: Long?, indexEnd: Long?): Index? {
                if (initEnd == null || indexStart == null || indexEnd == null) return null
                if (initEnd <= 0 || indexStart <= initEnd || indexEnd <= indexStart) return null
                return Index(initEnd, indexStart, indexEnd)
            }
        }
    }

    /**
     * One stream to cut from: where to fetch it ([source]), where its index is when known ([index]), and a [key] that
     * names it for the remembered plans (the link by default; pass something steadier when the link changes).
     */
    class Stream(val source: ChunkDownload.Source, val index: Index? = null, val key: String = source.url)

    /** One segment: bytes [start] to [end] (both included) in the stream, playing from [fromSec] for [durSec]. */
    data class Segment(val start: Long, val end: Long, val fromSec: Double, val durSec: Double) {
        val size: Long get() = end - start + 1
        val toSec: Double get() = fromSec + durSec
    }

    /** The segments a clip needs, in a row: bytes [start] to [end] of the stream, playing [fromSec] to [toSec]. */
    data class Span(val first: Int, val last: Int, val start: Long, val end: Long, val fromSec: Double, val toSec: Double) {
        val size: Long get() = end - start + 1
    }

    /** What [plan] learned of a stream: its [header] (everything before the index) and its [segments]. */
    class Plan(val header: ByteArray, val segments: List<Segment>) {
        /** The bytes a clip of [fromSec] to [toSec] downloads: the header and its segments. Null when none fit. */
        fun bytes(fromSec: Double, toSec: Double): Long? = span(segments, fromSec, toSec)?.let { header.size + it.size }
    }

    /** A stream's clip on the phone: the [file] made by [fetch], whose first segment starts at [fromSec]. */
    class Fetched(val file: File, val fromSec: Double, val shiftSec: Double) {
        /** As [MediaJoin.clipParts] takes it. */
        fun toPart() = MediaJoin.Part(file, shiftSec)
    }

    // ------------------------------------------------------------------ pure: boxes and the index

    /** One top-level box of an MP4 file: its four-letter [type], where it starts and how big it is. */
    data class Box(val type: String, val offset: Long, val size: Long) {
        val end: Long get() = offset + size
    }

    /**
     * The top-level boxes in [head], the first bytes of a file. Stops at a box that does not fit (it is still listed,
     * so its size says how much more to read) or one that cannot be read. A size of 0 runs to the end of the file:
     * listed with the bytes there are.
     */
    fun boxes(head: ByteArray): List<Box> {
        val out = ArrayList<Box>()
        var at = 0L
        while (at + 8 <= head.size) {
            val i = at.toInt()
            var size = u32(head, i)
            val type = String(head, i + 4, 4, Charsets.ISO_8859_1)
            if (!type.all { it.code in 0x20..0x7E }) break
            if (size == 1L) {
                if (i + 16 > head.size) { out += Box(type, at, Long.MAX_VALUE); break }
                size = u64(head, i + 8)
            } else if (size == 0L) size = head.size - at
            if (size < 8) break
            out += Box(type, at, size)
            if (at + size > head.size) break
            at += size
        }
        return out
    }

    /**
     * The segments of a `sidx` box held in [box] (the whole box), which starts at [boxOffset] in the stream. Empty when
     * it is not one, or it points to further indexes (not used by the servers this is for).
     */
    fun parseSidx(box: ByteArray, boxOffset: Long): List<Segment> {
        if (box.size < 32) return emptyList()
        var size = u32(box, 0)
        var p = 8
        if (String(box, 4, 4, Charsets.ISO_8859_1) != "sidx") return emptyList()
        if (size == 1L) { size = u64(box, 8); p = 16 }
        if (box.size < size) return emptyList()
        val version = box[p].toInt() and 0xFF
        p += 4 // version and flags
        p += 4 // reference id
        val timescale = u32(box, p).takeIf { it > 0 } ?: return emptyList()
        p += 4
        val earliest: Long
        val firstOffset: Long
        if (version == 0) {
            earliest = u32(box, p); firstOffset = u32(box, p + 4); p += 8
        } else {
            earliest = u64(box, p); firstOffset = u64(box, p + 8); p += 16
        }
        p += 2 // reserved
        val count = ((box[p].toInt() and 0xFF) shl 8) or (box[p + 1].toInt() and 0xFF)
        p += 2
        if (p + count * 12L > box.size) return emptyList()
        val out = ArrayList<Segment>(count)
        var byte = boxOffset + size + firstOffset
        var time = earliest
        repeat(count) {
            val ref = u32(box, p)
            if (ref ushr 31 == 1L) return emptyList()
            val bytes = ref and 0x7FFFFFFF
            val dur = u32(box, p + 4)
            out += Segment(byte, byte + bytes - 1, time.toDouble() / timescale, dur.toDouble() / timescale)
            byte += bytes
            time += dur
            p += 12
        }
        return out
    }

    /**
     * The segments that cover [fromSec] to [toSec]: from the one [fromSec] falls in to the one [toSec] falls in.
     * A clip past the end takes the last segments; before the start, the first. Null when there are none.
     */
    fun span(segments: List<Segment>, fromSec: Double, toSec: Double): Span? {
        if (segments.isEmpty()) return null
        val a = minOf(fromSec, toSec)
        val b = maxOf(fromSec, toSec)
        val first = segments.indexOfLast { it.fromSec <= a + 1e-6 }.coerceAtLeast(0)
        var last = segments.indexOfFirst { it.toSec >= b - 1e-6 }
        if (last < 0) last = segments.size - 1
        if (last < first) last = first
        val s = segments[first]
        val e = segments[last]
        return Span(first, last, s.start, e.end, s.fromSec, e.toSec)
    }

    /**
     * How far to move the times read from a fetched file so they are the stream's own. Some phones read a cut-down
     * fragmented file from 0 (the times then start at the first segment's [segmentStartSec]); others keep the
     * stream's own times. [firstSampleSec] is the first time read: whichever it is nearer to says which.
     */
    fun shiftSec(firstSampleSec: Double, segmentStartSec: Double): Double =
        if (kotlin.math.abs(firstSampleSec - segmentStartSec) <= kotlin.math.abs(firstSampleSec)) 0.0 else segmentStartSec

    /** The bytes a clip of [fromSec] to [toSec] downloads across [plans]. Null when any has no segment for it. */
    fun bytes(plans: List<Plan>, fromSec: Double, toSec: Double): Long? {
        var total = 0L
        for (p in plans) total += p.bytes(fromSec, toSec) ?: return null
        return total
    }

    private fun u32(b: ByteArray, i: Int): Long =
        ((b[i].toLong() and 0xFF) shl 24) or ((b[i + 1].toLong() and 0xFF) shl 16) or ((b[i + 2].toLong() and 0xFF) shl 8) or (b[i + 3].toLong() and 0xFF)

    private fun u64(b: ByteArray, i: Int): Long = (u32(b, i) shl 32) or u32(b, i + 4)

    // ------------------------------------------------------------------ the network

    private val plans = ConcurrentHashMap<String, Plan>()
    private val noIndex = ConcurrentHashMap.newKeySet<String>()
    // One read per stream at a time: a sheet asks the size of several clips of one video at once.
    private val reading = ConcurrentHashMap<String, Mutex>()

    /** The plan of [stream] if it was read already, else null. Never fetches. */
    fun known(stream: Stream): Plan? = plans[stream.key]

    /**
     * Reads the header and index of [stream] (a few kilobytes), remembered by its key. Throws [NoIndex] when the
     * stream has none, and the download's own error when the server refuses.
     */
    suspend fun plan(http: OkHttpClient, stream: Stream): Plan {
        plans[stream.key]?.let { return it }
        return reading.getOrPut(stream.key) { Mutex() }.withLock { read(http, stream) }
    }

    private suspend fun read(http: OkHttpClient, stream: Stream): Plan {
        plans[stream.key]?.let { return it }
        if (stream.key in noIndex) throw NoIndex("This stream cannot be cut without the whole file.")
        val ix = stream.index
        var want = ix?.indexEnd ?: (LOOK - 1)
        while (true) {
            val head = ChunkDownload.bytes(http, stream.source, 0, want)
            val found = boxes(head)
            val sidx = found.firstOrNull { it.type == "sidx" }
            if (sidx != null && sidx.end <= head.size) {
                val segments = parseSidx(head.copyOfRange(sidx.offset.toInt(), sidx.end.toInt()), sidx.offset)
                if (segments.isEmpty()) break
                val plan = Plan(head.copyOfRange(0, sidx.offset.toInt()), segments)
                plans[stream.key] = plan
                return plan
            }
            // The segments started, or the file ended, before any index: there is none.
            if (sidx == null && (found.any { it.type == "moof" || it.type == "mdat" } || head.size < want + 1)) break
            val more = (sidx?.end ?: found.lastOrNull()?.end ?: break) + 4096
            if (more > LOOK_MAX || more <= want + 1) break
            want = more - 1
        }
        noIndex += stream.key
        throw NoIndex("This stream cannot be cut without the whole file.")
    }

    /** Forgets what was read of [stream], so the next [plan] reads it again. */
    fun forget(stream: Stream) { plans.remove(stream.key); noIndex.remove(stream.key) }

    /**
     * Writes the header of [stream] and the segments that cover [fromSec] to [toSec] into [dest]. [progress] gets the
     * bytes done and the total. The returned [Fetched] says where its times start ([shiftSec] is filled in by
     * [MediaJoin.firstSampleSec] when [measureShift] is true, which needs Android).
     */
    suspend fun fetch(
        http: OkHttpClient, stream: Stream, fromSec: Double, toSec: Double, dest: File,
        measureShift: Boolean = true, progress: (done: Long, total: Long) -> Unit = { _, _ -> },
    ): Fetched {
        val plan = plan(http, stream)
        val span = span(plan.segments, fromSec, toSec) ?: throw NoIndex("This stream has no part for that time.")
        val total = plan.header.size + span.size
        dest.parentFile?.mkdirs()
        var done = plan.header.size.toLong()
        RandomAccessFile(dest, "rw").use { raf ->
            raf.setLength(0)
            raf.write(plan.header)
            progress(done, total)
            ChunkDownload.range(http, stream.source, span.start, span.end, raf.channel, at = plan.header.size.toLong()) { n ->
                done += n
                progress(done, total)
            }
            raf.channel.force(false)
        }
        if (dest.length() != total) throw IOException("The clip came out the wrong size (${dest.length()} of $total bytes).")
        val shift = if (measureShift) MediaJoin.firstSampleSec(dest)?.let { shiftSec(it, span.fromSec) } ?: 0.0 else 0.0
        return Fetched(dest, span.fromSec, shift)
    }
}
