package app.obsi.core.export

import kotlinx.coroutines.ensureActive
import java.io.File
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
    /** One file in the zip: its path inside it, its size when known (for progress), and how to write it. */
    class Entry(val path: String, val size: Long = -1, internal val source: File? = null, val write: suspend (OutputStream) -> Unit) {
        companion object {
            /** A text file (UTF-8). */
            fun text(path: String, text: String) = text.toByteArray(Charsets.UTF_8).let { b -> Entry(path, b.size.toLong()) { it.write(b) } }
            /** Bytes held in memory. */
            fun bytes(path: String, bytes: ByteArray) = Entry(path, bytes.size.toLong()) { it.write(bytes) }
            /** A file on the phone, read when the zip is written. A missing file is left out. */
            fun file(path: String, file: File) = Entry(path, file.length(), file) { out -> if (file.isFile) file.inputStream().use { it.copyTo(out, 64 * 1024) } }
        }
    }

    /** Endings that are compressed already: stored, not compressed again. */
    private val packed = setOf(
        "mp4", "m4a", "webm", "mkv", "mp3", "opus", "ogg", "aac", "jpg", "jpeg", "png", "webp", "gif",
        "epub", "pdf", "zip", "cbz", "obsi", "docx", "pptx", "xlsx",
    )

    /** True when a file named [path] is stored rather than compressed. */
    fun stored(path: String) = path.substringAfterLast('.', "").lowercase() in packed

    /**
     * Writes [entries] to [out] as a zip (left open). [progress] goes from 0 to 1 by bytes when sizes are known, else
     * by files. Stops when the coroutine is cancelled.
     */
    suspend fun write(out: OutputStream, entries: List<Entry>, progress: (Float) -> Unit = {}) {
        val zip = ZipOutputStream(out)
        val taken = HashSet<String>()
        val total = entries.sumOf { it.size.coerceAtLeast(0) }.takeIf { t -> t > 0 && entries.all { it.size >= 0 } }
        var done = 0L
        entries.forEachIndexed { i, e ->
            coroutineContext.ensureActive()
            val path = ExportNames.unique(cleanPath(e.path), taken)
            taken += path
            if (stored(path)) {
                // A stored entry needs its size and checksum before its bytes: write it to a temp file first when needed.
                // A file on the phone is read twice in place; anything else goes through a temp file once.
                val own = e.source?.takeIf { it.isFile }
                val tmp = own ?: File.createTempFile("zip", ".part")
                try {
                    if (own == null) tmp.outputStream().buffered().use { e.write(it) }
                    val crc = CRC32()
                    tmp.inputStream().use { input -> val b = ByteArray(64 * 1024); while (true) { val n = input.read(b); if (n < 0) break; crc.update(b, 0, n) } }
                    zip.putNextEntry(ZipEntry(path).apply { method = ZipEntry.STORED; size = tmp.length(); compressedSize = tmp.length(); this.crc = crc.value })
                    tmp.inputStream().use { it.copyTo(zip, 64 * 1024) }
                } finally {
                    if (own == null) tmp.delete()
                }
            } else {
                zip.putNextEntry(ZipEntry(path))
                e.write(NoClose(zip))
            }
            zip.closeEntry()
            done += e.size.coerceAtLeast(0)
            progress(if (total != null) (done.toFloat() / total).coerceIn(0f, 1f) else (i + 1f) / entries.size)
        }
        zip.finish()
        progress(1f)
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
