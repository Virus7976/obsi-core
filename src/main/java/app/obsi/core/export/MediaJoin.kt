package app.obsi.core.export

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

/**
 * Video and audio files put together or cut with the phone's own [MediaMuxer]: no ffmpeg, no re-encoding, so it is
 * fast and the quality stays exactly as downloaded.
 *
 * - [join]: one video-only file and one audio-only file into one video ("Video (MP4, 1080p)" from YouTube's separate
 *   1080p video and m4a audio streams).
 * - [clip]: a stretch of a video or audio file, from a highlight or a selection, as its own file.
 * - [audioOnly]: the sound of a video as an M4A (or WebM) file.
 *
 * What fits together: MP4 takes H.264, H.265 or MPEG-4 video (and AV1 on Android 14 and up) with AAC audio; WebM
 * takes VP8 or VP9 video with Opus or Vorbis audio. Pick streams that pair up ([container] says), for YouTube:
 * `avc1` video with the `mp4a` (itag 140) audio for an MP4, or `vp9` with `opus` (itag 251) for a WebM.
 *
 * ```
 * val c = MediaJoin.container(videoStream.mime, audioStream.mime) ?: return   // no pairing: offer another stream
 * MediaJoin.join(videoFile, audioFile, outFile) { f -> progress(0.9f + f * 0.1f) }
 * ```
 * Android only, except [container] and [Container], which are pure and tested on the computer. Every function blocks:
 * call it off the main thread. Each throws [IOException] with a plain message when the files do not fit together.
 */
object MediaJoin {
    /** The kind of file made. [ext] is its ending, [mime] its type. */
    enum class Container(val ext: String, val mime: String, val audioExt: String, val audioMime: String) {
        Mp4("mp4", "video/mp4", "m4a", "audio/mp4"),
        WebM("webm", "video/webm", "webm", "audio/webm"),
    }

    private val mp4Video = setOf("video/avc", "video/hevc", "video/mp4v-es", "video/3gpp")
    private val mp4Audio = setOf("audio/mp4a-latm", "audio/aac", "audio/mp4")
    private val webmVideo = setOf("video/x-vnd.on2.vp8", "video/x-vnd.on2.vp9", "video/vp8", "video/vp9")
    private val webmAudio = setOf("audio/opus", "audio/vorbis")

    /**
     * The kind of file a video of [videoMime] and audio of [audioMime] can be put into, or null when no kind takes
     * both. Takes Android's types (`video/avc`, `audio/mp4a-latm`) and the codec names in stream lists (`avc1.640028`,
     * `mp4a.40.2`, `vp9`, `opus`, `av01.0.08M.08`). A null [videoMime] asks about audio alone; a null [audioMime]
     * about video alone. [sdk] is the Android version ([Build.VERSION.SDK_INT]); AV1 into MP4 needs 34.
     */
    fun container(videoMime: String?, audioMime: String?, sdk: Int = Build.VERSION.SDK_INT): Container? {
        val v = videoMime?.let { normal(it) }
        val a = audioMime?.let { normal(it) }
        val mp4V = v == null || v in mp4Video || (v == "video/av01" && sdk >= 34)
        val mp4A = a == null || a in mp4Audio
        if (mp4V && mp4A && (v != null || a != null)) return Container.Mp4
        val webV = v == null || v in webmVideo
        val webA = a == null || a in webmAudio
        if (webV && webA && (v != null || a != null)) return Container.WebM
        return null
    }

    /** A codec or type name as Android names the type: "avc1.64001F" is "video/avc", "opus" is "audio/opus". */
    internal fun normal(name: String): String {
        val n = name.trim().lowercase().substringBefore(';').trim()
        if ('/' in n && !n.startsWith("codecs")) {
            // A full type like `video/mp4; codecs="avc1.64001F"` names its codec after "codecs=".
            val codecs = name.substringAfter("codecs=", "").trim('"', '\'', ' ')
            if (codecs.isNotEmpty()) return normal(codecs.split(',').first { it.isNotBlank() }.trim())
            return when (n) {
                "video/mp4" -> "video/avc"
                "audio/mp4", "audio/m4a", "audio/x-m4a" -> "audio/mp4a-latm"
                "video/webm" -> "video/x-vnd.on2.vp9"
                "audio/webm" -> "audio/opus"
                else -> n
            }
        }
        return when {
            n.startsWith("avc") || n == "h264" -> "video/avc"
            n.startsWith("hev") || n.startsWith("hvc") || n == "h265" -> "video/hevc"
            n.startsWith("av01") || n == "av1" -> "video/av01"
            n.startsWith("vp09") || n == "vp9" -> "video/x-vnd.on2.vp9"
            n.startsWith("vp08") || n == "vp8" -> "video/x-vnd.on2.vp8"
            n.startsWith("mp4v") -> "video/mp4v-es"
            n.startsWith("mp4a") || n == "aac" -> "audio/mp4a-latm"
            n == "opus" -> "audio/opus"
            n == "vorbis" -> "audio/vorbis"
            else -> n
        }
    }

    /**
     * Puts the video track of [video] and the audio track of [audio] into [out] (replaced when there). The kind of
     * file comes from the tracks ([container]): name [out] with its [Container.ext]. Returns the kind made. The
     * rotation of the video is kept. [progress] goes from 0 to 1.
     */
    fun join(video: File, audio: File, out: File, active: () -> Boolean = { true }, progress: (Float) -> Unit = {}): Container {
        val ve = MediaExtractor()
        val ae = MediaExtractor()
        try {
            ve.setDataSource(video.path)
            ae.setDataSource(audio.path)
            val vi = track(ve, "video/") ?: throw IOException("The video file has no picture.")
            val ai = track(ae, "audio/") ?: throw IOException("The audio file has no sound.")
            val vf = ve.getTrackFormat(vi)
            val af = ae.getTrackFormat(ai)
            val kind = container(vf.getString(MediaFormat.KEY_MIME), af.getString(MediaFormat.KEY_MIME))
                ?: throw IOException("This video and this audio cannot go in one file. Pick an MP4 video with M4A audio, or WebM with Opus.")
            out.delete()
            val mux = MediaMuxer(out.path, format(kind))
            var ok = false
            try {
                rotation(vf)?.let { mux.setOrientationHint(it) }
                val sources = listOf(Track(ve, vi, mux.addTrack(vf)), Track(ae, ai, mux.addTrack(af)))
                mux.start()
                copy(mux, sources, 0L, Long.MAX_VALUE, maxOf(duration(vf), duration(af)), active, progress)
                ok = true
            } finally {
                runCatching { if (ok) mux.stop() }
                runCatching { mux.release() }
                if (!ok) out.delete()
            }
            progress(1f)
            return kind
        } finally {
            ve.release()
            ae.release()
        }
    }

    /**
     * Cuts [fromSec] to [toSec] out of [input] (video, audio, or both) into [out], every track kept. With video the
     * clip starts at the key frame at or before [fromSec] (a cut without re-encoding can only start on one), so it may
     * begin up to a few seconds early. Times start at 0 in the clip. Returns the kind made.
     */
    fun clip(input: File, out: File, fromSec: Double, toSec: Double, active: () -> Boolean = { true }, progress: (Float) -> Unit = {}): Container {
        if (toSec <= fromSec) throw IOException("The clip ends before it starts.")
        val probe = MediaExtractor()
        try {
            probe.setDataSource(input.path)
            val tracks = (0 until probe.trackCount).map { it to probe.getTrackFormat(it) }
                .filter { (_, f) -> f.getString(MediaFormat.KEY_MIME).orEmpty().let { it.startsWith("video/") || it.startsWith("audio/") } }
            if (tracks.isEmpty()) throw IOException("This file has no picture or sound.")
            val v = tracks.firstOrNull { it.second.getString(MediaFormat.KEY_MIME)!!.startsWith("video/") }
            val a = tracks.firstOrNull { it.second.getString(MediaFormat.KEY_MIME)!!.startsWith("audio/") }
            val kind = container(v?.second?.getString(MediaFormat.KEY_MIME), a?.second?.getString(MediaFormat.KEY_MIME))
                ?: throw IOException("This file cannot be cut here.")
            val keep = listOfNotNull(v, a)
            // One extractor per track, so each reads at its own pace.
            val ex = ArrayList<MediaExtractor>()
            val mux = try {
                keep.forEach { (i, _) -> ex += MediaExtractor().apply { setDataSource(input.path); selectTrack(i) } }
                out.delete()
                MediaMuxer(out.path, format(kind))
            } catch (e: Throwable) {
                ex.forEach { runCatching { it.release() } }
                throw e
            }
            var ok = false
            try {
                v?.let { rotation(it.second)?.let { r -> mux.setOrientationHint(r) } }
                val sources = keep.mapIndexed { n, (i, f) -> Track(ex[n], i, mux.addTrack(f)) }
                val fromUs = (fromSec * 1_000_000).toLong()
                val toUs = (toSec * 1_000_000).toLong()
                // Video starts on its key frame; that time is the clip's 0, so sound stays in step with picture.
                sources.forEach { it.ex.seekTo(fromUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC) }
                val base = if (v != null) sources.first().ex.sampleTime.coerceAtLeast(0) else fromUs
                if (v != null) sources.drop(1).forEach { it.ex.seekTo(base, MediaExtractor.SEEK_TO_PREVIOUS_SYNC) }
                mux.start()
                copy(mux, sources, base, toUs, toUs - base, active, progress)
                ok = true
            } finally {
                runCatching { if (ok) mux.stop() }
                runCatching { mux.release() }
                ex.forEach { runCatching { it.release() } }
                if (!ok) out.delete()
            }
            progress(1f)
            return kind
        } finally {
            probe.release()
        }
    }

    /**
     * One file a clip is cut from by [clipParts]: [file], whose times must be moved by [shiftSec] to be the stream's
     * own (a cut-down stream read from 0, see [RangeClip.shiftSec]).
     */
    class Part(val file: File, val shiftSec: Double = 0.0)

    /**
     * Cuts [fromSec] to [toSec] (the streams' own times) out of [parts] into [out]: the first picture among them and
     * the first sound, so a video-only part and a sound-only part make one clip. Made for the small files of
     * [RangeClip.fetch], which hold only the few seconds around the clip: they are read from their start, no seeking
     * (a cut-down fragmented file cannot always seek). With video the clip starts at the key frame at or before
     * [fromSec]. Times start at 0 in the clip. Returns the kind made.
     */
    fun clipParts(parts: List<Part>, out: File, fromSec: Double, toSec: Double, active: () -> Boolean = { true }, progress: (Float) -> Unit = {}): Container {
        if (toSec <= fromSec) throw IOException("The clip ends before it starts.")
        class Pick(val part: Part, val index: Int, val format: MediaFormat)
        var v: Pick? = null
        var a: Pick? = null
        for (p in parts) {
            val probe = MediaExtractor()
            try {
                probe.setDataSource(p.file.path)
                for (i in 0 until probe.trackCount) {
                    val f = probe.getTrackFormat(i)
                    val m = f.getString(MediaFormat.KEY_MIME).orEmpty()
                    if (v == null && m.startsWith("video/")) v = Pick(p, i, f)
                    else if (a == null && m.startsWith("audio/")) a = Pick(p, i, f)
                }
            } finally {
                probe.release()
            }
        }
        val pv = v
        val pa = a
        if (pv == null && pa == null) throw IOException("The downloaded part has no picture or sound.")
        val kind = container(pv?.format?.getString(MediaFormat.KEY_MIME), pa?.format?.getString(MediaFormat.KEY_MIME))
            ?: throw IOException("This picture and this sound cannot go in one clip.")
        val fromUs = (fromSec * 1_000_000).toLong()
        val toUs = (toSec * 1_000_000).toLong()
        // The clip starts on the picture's key frame at or before the start, so sound and picture stay in step.
        val base = pv?.let { syncAtOrBefore(it.part, it.index, fromUs) } ?: fromUs
        val keep = listOfNotNull(pv, pa)
        val ex = ArrayList<MediaExtractor>()
        val mux = try {
            keep.forEach { k -> ex += MediaExtractor().apply { setDataSource(k.part.file.path); selectTrack(k.index) } }
            out.delete()
            MediaMuxer(out.path, format(kind))
        } catch (e: Throwable) {
            ex.forEach { runCatching { it.release() } }
            throw e
        }
        var ok = false
        try {
            pv?.let { rotation(it.format)?.let { r -> mux.setOrientationHint(r) } }
            val sources = keep.mapIndexed { n, k -> Track(ex[n], k.index, mux.addTrack(k.format), (k.part.shiftSec * 1_000_000).toLong()) }
            mux.start()
            copy(mux, sources, base, toUs, toUs - base, active, progress)
            ok = true
        } finally {
            runCatching { if (ok) mux.stop() }
            runCatching { mux.release() }
            ex.forEach { runCatching { it.release() } }
            if (!ok) out.delete()
        }
        if (out.length() < 64) { out.delete(); throw IOException("The clip came out empty. The part downloaded may not cover it.") }
        progress(1f)
        return kind
    }

    /** The time of the first sample of the first track of [file], in seconds, or null when it cannot be read. */
    fun firstSampleSec(file: File): Double? = runCatching {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(file.path)
            if (ex.trackCount == 0) return@runCatching null
            ex.selectTrack(0)
            ex.sampleTime.takeIf { it >= 0 }?.let { it / 1_000_000.0 }
        } finally {
            ex.release()
        }
    }.getOrNull()

    /** The key frame of track [index] of [part] at or before [atUs] (the stream's own time), read from the start. */
    private fun syncAtOrBefore(part: Part, index: Int, atUs: Long): Long? {
        val shift = (part.shiftSec * 1_000_000).toLong()
        val ex = MediaExtractor()
        try {
            ex.setDataSource(part.file.path)
            ex.selectTrack(index)
            var best: Long? = null
            while (true) {
                val t = ex.sampleTime
                if (t < 0) break
                val at = t + shift
                val sync = (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                if (at > atUs) {
                    // Nothing at or before: the first key frame after it.
                    if (best == null && sync) best = at
                    if (best != null) break
                } else if (sync) best = at
                ex.advance()
            }
            return best
        } finally {
            ex.release()
        }
    }

    /**
     * The sound of [input] alone into [out]: an M4A from an MP4, a WebM audio file from a WebM. Name [out] with the
     * returned kind's [Container.audioExt].
     */
    fun audioOnly(input: File, out: File, active: () -> Boolean = { true }, progress: (Float) -> Unit = {}): Container {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(input.path)
            val ai = track(ex, "audio/") ?: throw IOException("This file has no sound.")
            val af = ex.getTrackFormat(ai)
            val kind = container(null, af.getString(MediaFormat.KEY_MIME)) ?: throw IOException("This sound cannot be saved on its own here.")
            out.delete()
            val mux = MediaMuxer(out.path, format(kind))
            var ok = false
            try {
                val t = Track(ex, ai, mux.addTrack(af))
                mux.start()
                copy(mux, listOf(t), 0L, Long.MAX_VALUE, duration(af), active, progress)
                ok = true
            } finally {
                runCatching { if (ok) mux.stop() }
                runCatching { mux.release() }
                if (!ok) out.delete()
            }
            progress(1f)
            return kind
        } finally {
            ex.release()
        }
    }

    // ------------------------------------------------------------ the copying

    /** One track being copied. [shiftUs] moves its times to the stream's own (see [Part]). */
    private class Track(val ex: MediaExtractor, val index: Int, val out: Int, val shiftUs: Long = 0L) {
        var ended = false
        val video: Boolean = ex.getTrackFormat(index).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("video/")
        /** The time of the next sample, moved by [shiftUs]; below 0 when there is none. */
        fun time(): Long = ex.sampleTime.let { if (it < 0) -1L else it + shiftUs }
    }

    private fun format(kind: Container) = when (kind) {
        Container.Mp4 -> MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
        Container.WebM -> MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM
    }

    private fun track(ex: MediaExtractor, prefix: String): Int? {
        for (i in 0 until ex.trackCount) {
            if (ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty().startsWith(prefix)) {
                ex.selectTrack(i)
                return i
            }
        }
        return null
    }

    private fun duration(f: MediaFormat): Long = if (f.containsKey(MediaFormat.KEY_DURATION)) f.getLong(MediaFormat.KEY_DURATION) else 0L

    private fun rotation(f: MediaFormat): Int? =
        if (f.containsKey(MediaFormat.KEY_ROTATION)) f.getInteger(MediaFormat.KEY_ROTATION).takeIf { it in setOf(90, 180, 270) } else null

    /**
     * Copies samples from every track into the muxer, the earliest one first each time so the tracks interleave.
     * Samples before [fromUs] are skipped (except the key frame a video starts on, which sets [fromUs]); a track stops
     * after [toUs]. Times are moved back by [fromUs]. Stops with a [CancellationException] as soon as [active] says
     * no (checked every few samples), so a cancelled export lets go of its files at once; the caller's finally
     * releases the muxer and extractors and deletes the half-made file.
     */
    private fun copy(mux: MediaMuxer, tracks: List<Track>, fromUs: Long, toUs: Long, spanUs: Long, active: () -> Boolean, progress: (Float) -> Unit) {
        if (tracks.isEmpty()) return
        if (!active()) throw CancellationException("The export was stopped.")
        var samples = 0
        var buf = ByteBuffer.allocateDirect(2 * 1024 * 1024)
        val info = MediaCodec.BufferInfo()
        var shown = -1f
        // Each track's last written time, so a sample can never go back in time (a muxer refuses that).
        val last = LongArray(tracks.size) { -1L }
        fun next(): Int? {
            var pick: Int? = null
            var best = Long.MAX_VALUE
            tracks.forEachIndexed { i, t ->
                if (t.ended) return@forEachIndexed
                val time = t.time()
                if (time < 0 || time > toUs) { t.ended = true; return@forEachIndexed }
                if (time < best) { best = time; pick = i }
            }
            return pick
        }
        while (true) {
            if (++samples % CHECK_EVERY == 0 && !active()) throw CancellationException("The export was stopped.")
            val i = next() ?: break
            val t = tracks[i]
            val time = t.time()
            var size: Int
            while (true) {
                size = try { t.ex.readSampleData(buf, 0) } catch (e: IllegalArgumentException) { -2 }
                if (size != -2) break
                // One sample bigger than the buffer: make room and read it again.
                if (buf.capacity() >= 64 * 1024 * 1024) throw IOException("A frame in this file is too big to copy.")
                buf = ByteBuffer.allocateDirect(buf.capacity() * 2)
            }
            if (size < 0) { t.ended = true; continue }
            val at = time - fromUs
            // Video may run out of time order (B-frames) and must keep every frame; sound must only go forward.
            if (at >= 0 && (t.video || at > last[i])) {
                info.offset = 0
                info.size = size
                info.presentationTimeUs = at
                info.flags = if ((t.ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                mux.writeSampleData(t.out, buf, info)
                last[i] = at
            }
            t.ex.advance()
            if (spanUs > 0) {
                val f = (at.toFloat() / spanUs).coerceIn(0f, 1f)
                if (f - shown >= 0.01f) { shown = f; progress(f) }
            }
        }
    }

    /** How many samples [copy] writes between looks at whether the export was stopped. */
    private const val CHECK_EVERY = 64
}
