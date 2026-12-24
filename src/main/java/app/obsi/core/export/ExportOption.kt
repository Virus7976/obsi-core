package app.obsi.core.export

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.automirrored.rounded.Notes
import androidx.compose.material.icons.automirrored.rounded.TextSnippet
import androidx.compose.material.icons.rounded.Bookmarks
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.ui.graphics.vector.ImageVector
import app.obsi.core.data.PdfStyle
import kotlinx.coroutines.isActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.OutputStream

/**
 * One row in the [ExportSheet]: one thing you can get out, in one format. "Video (MP4, 720p)", "about 84 MB, plays
 * anywhere". Tap it to save to Downloads/Obsi/<App>, tap its share icon to send it, hold it for Save as.
 *
 * Build rows with the factories below ([markdown], [pdf], [epub], [html], [plain], [document], [srt], [vtt],
 * [captions], [obsi], [file], [download], [joined], [clip], [rangeClip], [zip], [action]); make your own with the constructor when
 * none fits.
 *
 * @property id unique within one sheet, stable (it keys the row's progress): "md", "mp4-720", "srt".
 * @property label the row's name: "Markdown", "Video (MP4, 720p)". Short; no em dashes.
 * @property about one line under it, what it is for: "For Obsidian, with highlights and tags".
 * @property icon the row's icon.
 * @property ext the file ending, without the dot: "md", "mp4".
 * @property mime the file type; from [ext] when not given.
 * @property size the size to show when known: "84 MB", "about 84 MB". Null: [measure] may find it, else nothing shows.
 * @property name the file's name before the ending; null uses the sheet's title.
 * @property group rows with the same group sit together under it: "Video", "Audio", "Text", "Obsi". Empty: no label.
 * @property measure finds the size when [size] is null, off the main thread (a HEAD request, a file's length).
 * @property measureLine like [measure], for when the size needs words: "Downloads 84 MB first". Used before [measure].
 * @property action for a row that does something instead of making a file ("Note in Obsidian"): returns the line
 *   to show when done ("Saved to Obsidian"), or null for a quiet finish. Throw to show a failure. [write] is unused.
 * @property span for a clip: its start and end in seconds. With [retime], holding the row offers to nudge them.
 * @property retime the same row cut from other times (a clip nudged a second earlier or later).
 * @property qualities the qualities this row can be made in, as shown ("360p", "720p"). With [requality], holding the
 *   row offers them, and the one picked is remembered as the default for rows of this [ext] ([ExportPrefs]).
 * @property quality which of [qualities] this row is.
 * @property requality the same row in another of [qualities].
 * @property write makes the file into the stream, reporting 0 to 1 through the progress function. Runs off the main
 *   thread, in the background, and may take minutes. Throw to fail (the message is shown, so keep it plain). The
 *   stream is closed for you.
 */
class ExportOption(
    val id: String,
    val label: String,
    val about: String,
    val icon: ImageVector,
    val ext: String,
    val mime: String = ExportNames.mime(ext),
    val size: String? = null,
    val name: String? = null,
    val group: String = "",
    val measure: (suspend () -> Long?)? = null,
    val action: (suspend (Context) -> String?)? = null,
    val measureLine: (suspend () -> String?)? = null,
    val span: Pair<Double, Double>? = null,
    val retime: ((Double, Double) -> ExportOption)? = null,
    val qualities: List<String> = emptyList(),
    val quality: String? = null,
    val requality: ((String) -> ExportOption)? = null,
    val write: suspend (Context, OutputStream, (Float) -> Unit) -> Unit,
) {
    /** The same row, saving under [newName] (a name you typed when holding it). */
    fun withName(newName: String): ExportOption =
        ExportOption(id, label, about, icon, ext, mime, size, newName, group, measure, action, measureLine, span, retime, qualities, quality, requality, write)

    /** The same row, offering [all] qualities ([quality] is this one); [make] builds the row in another. */
    fun withQualities(all: List<String>, quality: String?, make: (String) -> ExportOption): ExportOption =
        ExportOption(id, label, about, icon, ext, mime, size, name, group, measure, action, measureLine, span, retime, all, quality, make, write)

    /** True for a row that does something rather than make a file. */
    val isAction: Boolean get() = action != null

    /** The file name this row saves as, from [name] or [fallback] (the sheet title). */
    fun fileName(fallback: String): String = ExportNames.fileName(name ?: fallback, ext)

    companion object {
        // ---------------------------------------------------------------- documents

        /** Markdown for Obsidian: frontmatter, `==highlights==`, callouts and block ids ([ExportDoc.markdown]). */
        fun markdown(doc: ExportDoc, id: String = "md", label: String = "Markdown", about: String = "For Obsidian, with highlights and tags", group: String = "Text") =
            text(id, label, about, Icons.AutoMirrored.Rounded.Notes, "md", doc.shownTitle, group) { doc.markdown() }

        /** Plain text ([ExportDoc.text]). */
        fun plain(doc: ExportDoc, id: String = "txt", label: String = "Plain text", about: String = "Just the words. Any app opens it", group: String = "Text") =
            text(id, label, about, Icons.AutoMirrored.Rounded.TextSnippet, "txt", doc.shownTitle, group) { doc.text() }

        /**
         * One self-contained web page ([ExportDoc.html]). With [pictures] the web pictures are fetched and put inside
         * the page, so it works offline.
         */
        fun html(
            doc: ExportDoc, id: String = "html", label: String = "Web page", about: String = "One file with pictures. Opens in any browser and prints well",
            group: String = "Text", pictures: (suspend (String) -> ExportDoc.Picture?)? = ExportPictures.web,
        ) = ExportOption(id, label, about, Icons.Rounded.Language, "html", name = doc.shownTitle, group = group) { _, out, progress ->
            val d = pictures?.let { doc.withPictures(it) } ?: doc
            progress(0.7f)
            out.write(d.html().toByteArray(Charsets.UTF_8))
        }

        /** An EPUB e-book ([ExportEpub]), pictures fetched and put inside when [pictures] is given. */
        fun epub(
            doc: ExportDoc, id: String = "epub", label: String = "E-book (EPUB)", about: String = "For Apple Books, Play Books, Kindle and e-readers",
            group: String = "Text", pictures: (suspend (String) -> ExportDoc.Picture?)? = ExportPictures.web,
        ) = ExportOption(id, label, about, Icons.AutoMirrored.Rounded.MenuBook, "epub", name = doc.shownTitle, group = group) { _, out, progress ->
            val d = pictures?.let { doc.withPictures(it) } ?: doc
            progress(0.4f)
            ExportEpub.write(d, out) { progress(0.4f + it * 0.6f) }
        }

        /** A PDF ([ExportPdf]) in [style], pictures fetched and drawn when [pictures] is given. */
        fun pdf(
            doc: ExportDoc, id: String = "pdf", label: String = "PDF", about: String = "Pages to read, print or send",
            group: String = "Text", style: PdfStyle = PdfStyle(), pictures: (suspend (String) -> ExportDoc.Picture?)? = ExportPictures.web,
        ) = ExportOption(id, label, about, Icons.Rounded.PictureAsPdf, "pdf", name = doc.shownTitle, group = group) { _, out, progress ->
            val d = pictures?.let { doc.withPictures(it) } ?: doc
            progress(0.4f)
            ExportPdf.write(d, out, style) { progress(0.4f + it * 0.6f) }
        }

        /**
         * Every document format for [doc] at once, in the order people reach for them: Markdown, PDF, EPUB, web page,
         * plain text. [prefix] goes before each id, for two documents in one sheet ("hl-md" and "md").
         */
        fun document(doc: ExportDoc, group: String = "Text", prefix: String = "", pictures: (suspend (String) -> ExportDoc.Picture?)? = ExportPictures.web): List<ExportOption> = listOf(
            markdown(doc, id = prefix + "md", group = group),
            pdf(doc, id = prefix + "pdf", group = group, pictures = pictures),
            epub(doc, id = prefix + "epub", group = group, pictures = pictures),
            html(doc, id = prefix + "html", group = group, pictures = pictures),
            plain(doc, id = prefix + "txt", group = group),
        )

        /**
         * A text file made by [make] (any text: CSV, JSON, ICS). Written as UTF-8. [name] is the file name before the
         * ending; null uses the sheet title.
         */
        fun text(
            id: String, label: String, about: String, icon: ImageVector, ext: String, name: String? = null, group: String = "",
            make: suspend (Context) -> String,
        ) = ExportOption(id, label, about, icon, ext, name = name, group = group) { ctx, out, _ ->
            out.write(make(ctx).toByteArray(Charsets.UTF_8))
        }

        // ---------------------------------------------------------------- captions

        /** Captions as SubRip ([Captions.srt]). */
        fun srt(lines: List<Captions.Line>, name: String? = null, id: String = "srt", group: String = "Captions") =
            text(id, "Captions (SRT)", "For VLC, editors and most players", Icons.Rounded.ClosedCaption, "srt", name, group) { Captions.srt(lines) }

        /** Captions as WebVTT ([Captions.vtt]). */
        fun vtt(lines: List<Captions.Line>, name: String? = null, id: String = "vtt", group: String = "Captions") =
            text(id, "Captions (VTT)", "For browsers and web players", Icons.Rounded.Subtitles, "vtt", name, group) { Captions.vtt(lines, name) }

        /** Both caption formats. */
        fun captions(lines: List<Captions.Line>, name: String? = null, group: String = "Captions") = listOf(srt(lines, name, group = group), vtt(lines, name, group = group))

        // ---------------------------------------------------------------- Obsi

        /**
         * The `.obsi` file ([ObsiFile]): opens on any phone with the Obsi apps, in the right app at the same place,
         * with every highlight. [assets] go inside (a cover, the book file).
         */
        fun obsi(item: ObsiFile.Item, assets: List<ObsiFile.Asset> = emptyList(), id: String = "obsi", group: String = "Obsi"): ExportOption {
            val app = item.target?.title ?: "the Obsi app"
            val n = item.highlights.size
            val about = "Opens in $app at the same place" + if (n > 0) ", with ${if (n == 1) "your highlight" else "all $n highlights"}" else ""
            return ExportOption(id, "Obsi file", about, Icons.Rounded.Bookmarks, ObsiFile.EXT, ObsiFile.MIME, name = item.title.ifBlank { null }, group = group) { _, out, _ ->
                ObsiFile.write(out, item, assets)
            }
        }

        /**
         * A row that does something instead of making a file, like "Note in Obsidian". [run] returns the line to show
         * when done ("Saved to Obsidian"), or null. Throw to show a failure.
         */
        fun action(id: String, label: String, about: String, icon: ImageVector, group: String = "", run: suspend (Context) -> String?) =
            ExportOption(id, label, about, icon, "", "", group = group, action = run) { _, _, _ -> }

        // ---------------------------------------------------------------- files and media

        /** A file the app has, as it is: an imported book, a PDF, a downloaded lesson. Its size shows. */
        fun file(
            id: String, label: String, about: String, file: File, name: String? = null, icon: ImageVector = Icons.AutoMirrored.Rounded.InsertDriveFile,
            group: String = "File", ext: String = file.extension.lowercase(),
        ) = ExportOption(id, label, about, icon, ext, size = ExportNames.size(file.length().takeIf { file.isFile }), name = name, group = group) { _, out, progress ->
            copy(file, out, progress)
        }

        /**
         * A stream downloaded in ranged pieces ([ChunkDownload]) and saved as it is: an M4A or WebM audio stream, a
         * muxed MP4. [bytes] is its size when known (it shows on the row); else it is asked from the server when the
         * sheet opens. [icon] defaults by type. Pass [name] (the video's title): a stopped download then resumes on the
         * next tap.
         */
        fun download(
            id: String, label: String, about: String, ext: String, source: ChunkDownload.Source, bytes: Long? = null,
            name: String? = null, group: String = if (ext in setOf("m4a", "mp3", "opus", "ogg")) "Audio" else "Video",
            icon: ImageVector = if (group == "Audio") Icons.Rounded.Headphones else Icons.Rounded.Movie,
            http: OkHttpClient = ChunkDownload.client,
        ) = ExportOption(
            id, label, about, icon, ext, size = ExportNames.size(bytes), name = name, group = group,
            measure = if (bytes == null) suspend { ExportPictures.length(http, source) } else null,
        ) { ctx, out, progress ->
            val tmp = ExportSave.workFile(ctx, "dl-${workKey(name, source.url)}-$id.$ext")
            var saved = false
            try {
                // A stop during the copy left the whole download here: it is used again, not fetched again.
                if (!finished(tmp)) ChunkDownload.download(http, source, tmp) { d, t -> if (t > 0) progress(d.toFloat() / t * 0.95f) }
                copy(tmp, out) { progress(0.95f + it * 0.05f) }
                saved = true
            } finally {
                // Only a saved file lets the download go; a stopped one keeps what it has, to go on from there.
                if (saved) { ChunkDownload.discard(tmp); tmp.delete() }
            }
        }

        /**
         * A video-only stream and an audio-only stream, both downloaded in pieces and joined into one file with the
         * phone's muxer ([MediaJoin.join]): how YouTube serves 720p, 1080p and up. [kind] is the file made (MP4 for
         * avc1 + m4a, WebM for vp9 + opus: check with [MediaJoin.container] first). [videoBytes] and [audioBytes] weigh
         * the progress and make the size shown. Pass [name] (the video's title) so a stopped download resumes.
         */
        fun joined(
            id: String, label: String, about: String, video: ChunkDownload.Source, audio: ChunkDownload.Source,
            kind: MediaJoin.Container = MediaJoin.Container.Mp4, videoBytes: Long? = null, audioBytes: Long? = null,
            name: String? = null, group: String = "Video", icon: ImageVector = Icons.Rounded.Movie, http: OkHttpClient = ChunkDownload.client,
        ): ExportOption {
            val total = if (videoBytes != null && audioBytes != null) videoBytes + audioBytes else null
            val vShare = if (total != null && total > 0) videoBytes!!.toFloat() / total else 0.85f
            return ExportOption(id, label, about, icon, kind.ext, kind.mime, size = ExportNames.size(total), name = name, group = group) { ctx, out, progress ->
                val w = workKey(name, video.url)
                val v = ExportSave.workFile(ctx, "v-$w-$id.${kind.ext}")
                val a = ExportSave.workFile(ctx, "a-$w-$id.${kind.audioExt}")
                val joined = ExportSave.jobFile(ctx, "j-$w-$id.${kind.ext}")
                var saved = false
                var badJoin = false
                try {
                    val dl = 0.9f
                    // A stream finished on an earlier tap is used as it is; only what is missing is fetched.
                    if (!finished(v)) ChunkDownload.download(http, video, v) { d, t -> if (t > 0) progress(d.toFloat() / t * vShare * dl) }
                    else progress(vShare * dl)
                    if (!finished(a)) ChunkDownload.download(http, audio, a) { d, t -> if (t > 0) progress((vShare + d.toFloat() / t * (1 - vShare)) * dl) }
                    else progress(dl)
                    try {
                        withContext(Dispatchers.IO) { MediaJoin.join(v, a, joined, active = { isActive }) { progress(dl + it * 0.07f) } }
                    } catch (c: CancellationException) {
                        throw c
                    } catch (e: Exception) {
                        // The streams would not join: fetch them fresh next time rather than fail on them again.
                        badJoin = true
                        throw e
                    }
                    copy(joined, out) { progress(0.97f + it * 0.03f) }
                    saved = true
                } finally {
                    joined.delete()
                    // Saved (or broken): the streams go. Stopped: every finished stream and the pieces of the one in
                    // progress stay, so the next tap goes on from there instead of starting again.
                    if (saved || badJoin) listOf(v, a).forEach { ChunkDownload.discard(it); it.delete() }
                }
            }
        }

        /**
         * A clip from [fromSec] to [toSec] of a video or audio file, cut without re-encoding ([MediaJoin.clip]).
         * [input] gives the whole file (a cached file, or a download it starts), reporting 0 to 1. [ext] is the ending
         * of the clip: "mp4" for video, "m4a" for sound alone (the picture is dropped first).
         */
        fun clip(
            id: String, label: String, about: String, ext: String, fromSec: Double, toSec: Double,
            input: suspend (Context, (Float) -> Unit) -> File, name: String? = null, group: String = "Clip",
            icon: ImageVector = Icons.Rounded.ContentCut, deleteInput: Boolean = false,
        ): ExportOption = ExportOption(
            id, label, about, icon, ext, name = name, group = group, span = fromSec to toSec,
            retime = { f, t -> clip(id, label, about, ext, f, t, input, name, group, icon, deleteInput) },
        ) { ctx, out, progress ->
            val whole = input(ctx) { progress(it * 0.8f) }
            val cut = ExportSave.jobFile(ctx, "clip-$id.${if (ext == "m4a") "mp4" else ext}")
            val sound = ExportSave.jobFile(ctx, "clip-$id-audio.$ext")
            try {
                withContext(Dispatchers.IO) {
                    MediaJoin.clip(whole, cut, fromSec, toSec, active = { isActive }) { progress(0.8f + it * 0.1f) }
                    if (ext == "m4a" || ext == "opus" || (ext == "webm" && whole.extension == "webm" && !hasVideo(whole))) {
                        MediaJoin.audioOnly(cut, sound, active = { isActive }) { progress(0.9f + it * 0.05f) }
                        copy(sound, out) { progress(0.95f + it * 0.05f) }
                    } else copy(cut, out) { progress(0.9f + it * 0.1f) }
                }
            } finally {
                cut.delete(); sound.delete()
                if (deleteInput) whole.delete()
            }
        }

        /**
         * A clip from [fromSec] to [toSec] that downloads only what it needs ([RangeClip]): the header and the few
         * segments of each of [streams] that cover it (a video-only stream and a sound stream, or one stream), joined
         * and cut on the phone ([MediaJoin.clipParts]). The row shows the real download size as soon as the streams'
         * indexes are read. A stream with no index (a progressive MP4, a WebM) falls back to [whole], the whole file
         * (a cached file, or a download it starts); then the row says how much that downloads ([wholeBytes]).
         * [ext] is "mp4" for a video clip or "m4a" for sound alone.
         */
        fun rangeClip(
            id: String, label: String, about: String, ext: String, fromSec: Double, toSec: Double,
            streams: List<RangeClip.Stream>, whole: (suspend (Context, (Float) -> Unit) -> File)? = null, wholeBytes: Long? = null,
            name: String? = null, group: String = "Clip", icon: ImageVector = Icons.Rounded.ContentCut, deleteWhole: Boolean = true,
            http: OkHttpClient = ChunkDownload.client,
        ): ExportOption = ExportOption(
            id, label, about, icon, ext, name = name, group = group, span = fromSec to toSec,
            retime = { f, t -> rangeClip(id, label, about, ext, f, t, streams, whole, wholeBytes, name, group, icon, deleteWhole, http) },
            measureLine = suspend {
                val ranged = if (streams.isEmpty()) null else runCatching {
                    RangeClip.bytes(streams.map { RangeClip.plan(http, it) }, fromSec, toSec)
                }.getOrNull()
                when {
                    ranged != null -> ExportNames.size(ranged)
                    wholeBytes != null && wholeBytes > 0 -> "Downloads ${ExportNames.size(wholeBytes)} first"
                    else -> null
                }
            },
        ) { ctx, out, progress ->
            val tag = workKey(name, streams.firstOrNull()?.key ?: id)
            val cut = ExportSave.jobFile(ctx, "rclip-$tag-$id.mp4")
            val sound = ExportSave.jobFile(ctx, "rclip-$tag-$id-audio.$ext")
            val parts = ArrayList<File>()
            try {
                val ranged = streams.isNotEmpty() && try {
                    val plans = streams.map { RangeClip.plan(http, it) }
                    val total = (RangeClip.bytes(plans, fromSec, toSec) ?: throw RangeClip.NoIndex("No part covers this clip.")).coerceAtLeast(1)
                    var before = 0L
                    val fetched = streams.mapIndexed { i, s ->
                        val f = ExportSave.jobFile(ctx, "rpart-$tag-$id-$i.mp4").also { parts += it }
                        val got = RangeClip.fetch(http, s, fromSec, toSec, f) { d, _ -> progress((before + d).toFloat() / total * 0.85f) }
                        before += plans[i].bytes(fromSec, toSec) ?: 0L
                        got
                    }
                    withContext(Dispatchers.IO) { MediaJoin.clipParts(fetched.map { it.toPart() }, cut, fromSec, toSec, active = { isActive }) { progress(0.85f + it * 0.07f) } }
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // No index, or the phone could not read the cut-down file: the whole file still works.
                    if (whole == null) throw if (e is RangeClip.NoIndex) IOException("This clip cannot be cut without the whole file.") else e
                    parts.forEach { it.delete() }
                    false
                }
                if (!ranged) {
                    val w = whole?.invoke(ctx) { progress(it * 0.85f) } ?: throw IOException("This clip cannot be cut without the whole file.")
                    try {
                        withContext(Dispatchers.IO) { MediaJoin.clip(w, cut, fromSec, toSec, active = { isActive }) { progress(0.85f + it * 0.07f) } }
                    } finally {
                        if (deleteWhole) w.delete()
                    }
                }
                withContext(Dispatchers.IO) {
                    if (ext == "m4a") {
                        MediaJoin.audioOnly(cut, sound, active = { isActive }) { progress(0.92f + it * 0.04f) }
                        copy(sound, out) { progress(0.96f + it * 0.04f) }
                    } else copy(cut, out) { progress(0.92f + it * 0.08f) }
                }
            } finally {
                parts.forEach { it.delete() }
                cut.delete(); sound.delete()
            }
        }

        /** Many files in one zip ([ExportZip]): a whole course, every note. [entries] is called when the row runs. */
        fun zip(
            id: String, label: String, about: String, name: String? = null, group: String = "",
            icon: ImageVector = Icons.Rounded.FolderZip, entries: suspend (Context) -> List<ExportZip.Entry>,
        ) = ExportOption(id, label, about, icon, "zip", name = name, group = group) { ctx, out, progress ->
            ExportZip.write(out, entries(ctx), progress)
        }

        /** Copies [file] into [out], reporting 0 to 1. Stops when the coroutine is cancelled. */
        suspend fun copy(file: File, out: OutputStream, progress: (Float) -> Unit = {}) = withContext(Dispatchers.IO) {
            val total = file.length().coerceAtLeast(1)
            var done = 0L
            var shown = 0f
            file.inputStream().use { input ->
                val buf = ByteArray(256 * 1024)
                while (true) {
                    ensureActive()
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    val f = done.toFloat() / total
                    if (f - shown >= 0.01f) { shown = f; progress(f.coerceAtMost(1f)) }
                }
            }
            progress(1f)
        }

        /**
         * Names a download's work files after the item ([name]) so a stopped download resumes on the next tap, and
         * two items never share pieces. With no name, the link itself (no resume once the link changes, but safe).
         */
        /** A download that came out whole on an earlier tap: [ChunkDownload] only makes [f] once every piece is in. */
        private fun finished(f: File): Boolean = f.isFile && f.length() > 0 && !File(f.path + ".part").exists()

        private fun workKey(name: String?, url: String): String =
            Integer.toHexString((name?.takeIf { it.isNotBlank() } ?: url).hashCode())

        private fun hasVideo(f: File): Boolean = runCatching {
            val ex = android.media.MediaExtractor()
            try {
                ex.setDataSource(f.path)
                (0 until ex.trackCount).any { ex.getTrackFormat(it).getString(android.media.MediaFormat.KEY_MIME).orEmpty().startsWith("video/") }
            } finally { ex.release() }
        }.getOrDefault(false)
    }
}

/** Fetching pictures and sizes from the web, for the export rows. */
object ExportPictures {
    /** The most one picture may be. A bigger one is left out. */
    const val MAX_PICTURE = 15L * 1024 * 1024

    /** Fetches a web picture with [ChunkDownload.client]. Null when it fails, is not a picture, or is too big. */
    val web: suspend (String) -> ExportDoc.Picture? = { url -> fetch(ChunkDownload.client, url) }

    /** Fetches a web picture with [http]. Null when it fails, is not a picture, or is over [MAX_PICTURE]. */
    suspend fun fetch(http: OkHttpClient, url: String): ExportDoc.Picture? = withContext(Dispatchers.IO) {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return@withContext null
        runCatching {
            http.newCall(Request.Builder().url(url).header("Accept", "image/*").build()).execute().use { r ->
                if (!r.isSuccessful) return@use null
                val body = r.body ?: return@use null
                if (body.contentLength() > MAX_PICTURE) return@use null
                val type = body.contentType()?.let { "${it.type}/${it.subtype}" }.orEmpty()
                val bytes = body.byteStream().use { capped(it) } ?: return@use null
                val mime = type.takeIf { it.startsWith("image/") } ?: sniff(bytes) ?: return@use null
                // SVG cannot go in an EPUB picture slot or a PDF: leave it out.
                if (mime == "image/svg+xml") null else ExportDoc.Picture(bytes, mime)
            }
        }.getOrNull()
    }

    private fun capped(input: java.io.InputStream): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val b = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(b)
            if (n < 0) break
            total += n
            if (total > MAX_PICTURE) return null
            out.write(b, 0, n)
        }
        return out.toByteArray()
    }

    /** The type of a picture from its first bytes: JPEG, PNG, GIF or WebP. Null when it is none of them. */
    fun sniff(b: ByteArray): String? = when {
        b.size >= 3 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte() -> "image/jpeg"
        b.size >= 8 && b[0] == 0x89.toByte() && b[1] == 'P'.code.toByte() && b[2] == 'N'.code.toByte() -> "image/png"
        b.size >= 6 && b[0] == 'G'.code.toByte() && b[1] == 'I'.code.toByte() && b[2] == 'F'.code.toByte() -> "image/gif"
        b.size >= 12 && String(b, 0, 4, Charsets.US_ASCII) == "RIFF" && String(b, 8, 4, Charsets.US_ASCII) == "WEBP" -> "image/webp"
        else -> null
    }

    /** The size of a stream from the server (a 1-byte range request), or null when it will not say. */
    suspend fun length(http: OkHttpClient, source: ChunkDownload.Source): Long? = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder().url(source.url).apply { source.headers.forEach { (k, v) -> header(k, v) } }
                .header("Range", "bytes=0-0").header("Accept-Encoding", "identity").build()
            http.newCall(req).execute().use { r ->
                when (r.code) {
                    206 -> ChunkDownload.totalOf(r.header("Content-Range"))
                    200 -> r.body?.contentLength()?.takeIf { it > 0 }
                    else -> null
                }
            }
        }.getOrNull()
    }
}
