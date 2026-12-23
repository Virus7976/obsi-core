package app.obsi.core.export

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.FileNotFoundException
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.coroutines.coroutineContext

/**
 * Many files in one zip: a whole course (its lesson videos, notes and an index), every highlight file of a library.
 * Media that is compressed already (video, audio, pictures, EPUB, PDF) is stored as is, which is much faster; text is
 * compressed. Names are cleaned and made unique, folders kept (`Lesson 1/video.mp4`). Pure Kotlin, tested on the
 * computer.
 *
 * ```
 * ExportOption.zip("course", "Whole course (zip)", "Every lesson, notes and an index", Icons.Rounded.FolderZip, course.title) {
 *     listOf(ExportZip.Entry.text("index.md", indexMd)) + lessons.map { ExportZip.Entry.file("${it.n} ${it.title}.mp4", it.file) }
 * }
 * ```
 */
object ExportZip {
    /**
     * One file in the zip: its path inside it, its size when known (for progress), and how to write it. An [optional]
     * one that fails (a lesson that could not be fetched) is left out and the rest of the zip goes on; [write] then
     * reports it in [Report.skipped] with its [tag] (the caller's id for it, like the lesson's). Any other entry that
     * fails stops the zip.
     */
    class Entry(
        val path: String, val size: Long = -1, internal val source: File? = null, val optional: Boolean = false, val tag: String = "",
        val write: suspend (OutputStream) -> Unit,
    ) {
        /** The same entry, left out (not failing the zip) when it cannot be written. [tag] names it in the report. */
        fun optional(tag: String = path) = Entry(path, size, source, true, tag, write)

        companion object {
            /** A text file (UTF-8). */
            fun text(path: String, text: String) = text.toByteArray(Charsets.UTF_8).let { b -> Entry(path, b.size.toLong()) { it.write(b) } }
            /** Bytes held in memory. */
            fun bytes(path: String, bytes: ByteArray) = Entry(path, bytes.size.toLong()) { it.write(bytes) }
            /**
             * A file on the phone, read when the zip is written. Missing then: never an empty entry; as [optional] it
             * is left out and named in [Report.skipped], else the zip stops with an error.
             */
            fun file(path: String, file: File) = Entry(path, file.length(), file) { out -> if (file.isFile) file.inputStream().use { it.copyTo(out, 64 * 1024) } }
        }
    }

    /** An optional entry that was left out: its path in the zip, its [Entry.tag], and why, in plain words. */
    class Skipped(val path: String, val tag: String, val why: String)

    /** How a zip came out: the paths written, and the optional entries left out. */
    class Report(val written: List<String>, val skipped: List<Skipped>) {
        /** The tags of the entries left out, once each. */
        val skippedTags: List<String> get() = skipped.map { it.tag }.distinct()
    }

    /** Endings that are compressed already: stored, not compressed again. */
    private val packed = setOf(
        "mp4", "m4a", "webm", "mkv", "mp3", "opus", "ogg", "aac", "jpg", "jpeg", "png", "webp", "gif",
        "epub", "pdf", "zip", "cbz", "obsi", "docx", "pptx", "xlsx",
    )

    /** True when a file named [path] is stored rather than compressed. */
    fun stored(path: String) = path.substringAfterLast('.', "").lowercase() in packed

    /**
     * Writes [entries] to [out] as a zip (left open) and says how it came out. [progress] goes from 0 to 1 by bytes
     * when sizes are known, else by files. An [Entry.optional] entry that fails is left out (nothing of it reaches the
     * zip: it is made in a temp file first); any other failure stops the zip. Stops when the coroutine is cancelled.
     */
    suspend fun write(out: OutputStream, entries: List<Entry>, progress: (Float) -> Unit = {}): Report {
        val zip = ZipOutputStream(out)
        val taken = HashSet<String>()
        val written = ArrayList<String>()
        val skipped = ArrayList<Skipped>()
        val total = entries.sumOf { it.size.coerceAtLeast(0) }.takeIf { t -> t > 0 && entries.all { it.size >= 0 } }
        var done = 0L
        entries.forEachIndexed { i, e ->
            coroutineContext.ensureActive()
            val path = ExportNames.unique(cleanPath(e.path), taken)
            // A stored entry needs its size and checksum before its bytes, and an optional one must not reach the zip
            // half made: both are written to a temp file first. A file on the phone is read in place.
            val own = e.source?.takeIf { it.isFile }
            val viaTemp = own == null && (stored(path) || e.optional)
            val tmp = if (viaTemp) File.createTempFile("zip", ".part") else null
            try {
                // A file that is not there (deleted since the list was made) must not become an empty entry.
                if (e.source != null && own == null) throw FileNotFoundException("${path.substringAfterLast('/')} is no longer on this phone.")
                if (tmp != null) tmp.outputStream().buffered().use { e.write(it) }
                val made = own ?: tmp
                if (stored(path) && made != null) {
                    val crc = CRC32()
                    made.inputStream().use { input -> val b = ByteArray(64 * 1024); while (true) { val n = input.read(b); if (n < 0) break; crc.update(b, 0, n) } }
                    zip.putNextEntry(ZipEntry(path).apply { method = ZipEntry.STORED; size = made.length(); compressedSize = made.length(); this.crc = crc.value })
                    made.inputStream().use { it.copyTo(zip, 64 * 1024) }
                } else if (made != null) {
                    zip.putNextEntry(ZipEntry(path))
                    made.inputStream().use { it.copyTo(zip, 64 * 1024) }
                } else {
                    zip.putNextEntry(ZipEntry(path))
                    e.write(NoClose(zip))
                }
                zip.closeEntry()
                taken += path
                written += path
            } catch (c: CancellationException) {
                throw c
            } catch (x: Exception) {
                if (!e.optional) throw x
                coroutineContext.ensureActive()
                skipped += Skipped(path, e.tag.ifBlank { path }, ExportErrors.plain(x))
            } finally {
                tmp?.delete()
            }
            done += e.size.coerceAtLeast(0)
            progress(if (total != null) (done.toFloat() / total).coerceIn(0f, 1f) else (i + 1f) / entries.size)
        }
        zip.finish()
        progress(1f)
        return Report(written, skipped)
    }

    /** A path that stays inside the zip: no leading slash, no `..`, no marks a phone refuses, in each part. */
    fun cleanPath(path: String): String = path.replace('\\', '/').split('/')
        .map { it.trim() }.filter { it.isNotEmpty() && it != "." && it != ".." }
        .map { part ->
            val dot = part.lastIndexOf('.')
            if (dot > 0) ExportNames.fileName(part.substring(0, dot), part.substring(dot + 1)) else ExportNames.fileName(part, "")
        }
        .joinToString("/").ifEmpty { "file" }

    /** Keeps a writer from closing the zip when it closes its stream. */
    private class NoClose(private val out: OutputStream) : OutputStream() {
        override fun write(b: Int) = out.write(b)
        override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
        override fun flush() = out.flush()
        override fun close() = flush()
    }
}
