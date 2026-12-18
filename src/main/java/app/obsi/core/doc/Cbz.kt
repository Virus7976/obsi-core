package app.obsi.core.doc

import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile

/**
 * A book read from a file that is not an EPUB (FictionBook, a comic): its details as the file gives
 * them, a cover, and the whole text as HTML. Blank when the file does not say.
 */
class DocBook(
    val title: String,
    val author: String,
    val language: String,
    val series: String,
    val seriesIndex: Double,
    val cover: File?,
    val html: String,
    val description: String = "",
)

/**
 * A comic book (.cbz): a zip of pictures, one per page, read in name order ("page 2" before
 * "page 10"). A ComicInfo.xml, when there is one, gives the name, series and writer.
 */
object Cbz {
    private val pictureTypes = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "avif", "heic")

    /** True for a page picture, false for another file. Folders and hidden files are not pages. */
    fun isPage(path: String): Boolean {
        val p = path.replace('\\', '/')
        val name = p.substringAfterLast('/')
        if (p.startsWith("__MACOSX", true) || name.startsWith(".") || name.isEmpty()) return false
        return name.substringAfterLast('.', "").lowercase() in pictureTypes
    }

    /** Files a comic zip may hold beside its pages. */
    fun isExtra(path: String): Boolean {
        val p = path.replace('\\', '/')
        val name = p.substringAfterLast('/').lowercase()
        return p.startsWith("__MACOSX", true) || name.startsWith(".") || name.isEmpty() ||
            name.substringAfterLast('.', "") in setOf("xml", "txt", "nfo", "sfv", "json", "db", "url", "ini")
    }

    /** The page pictures of a comic, in reading order. */
    fun pages(names: List<String>): List<String> = names.filter { isPage(it) }.sortedWith(Natural)

    /** Names in the order a person reads them: numbers as numbers, so "2" comes before "10". */
    object Natural : Comparator<String> {
        private val part = Regex("\\d+|\\D+")
        override fun compare(a: String, b: String): Int {
            val x = part.findAll(a.lowercase()).map { it.value }.toList()
            val y = part.findAll(b.lowercase()).map { it.value }.toList()
            for (i in 0 until minOf(x.size, y.size)) {
                val p = x[i]; val q = y[i]
                val c = if (p[0].isDigit() && q[0].isDigit()) {
                    val a1 = p.trimStart('0'); val b1 = q.trimStart('0')
                    if (a1.length != b1.length) a1.length - b1.length else a1.compareTo(b1).takeIf { it != 0 } ?: (p.length - q.length)
                } else p.compareTo(q)
                if (c != 0) return c
            }
            return x.size - y.size
        }
    }

    /**
     * Reads a comic. The pages are copied into [pictures]; the HTML shows them one under the other.
     * Null when the zip holds no pictures.
     *
     * @param fallbackTitle the name to use when the comic does not give one, usually the file's name.
     */
    fun read(file: File, pictures: File, fallbackTitle: String): DocBook? = runCatching {
        ZipFile(file).use { zip ->
            val entries = zip.entries().asSequence().filter { !it.isDirectory }.toList()
            val byName = entries.associateBy { it.name }
            val order = pages(entries.map { it.name })
            if (order.isEmpty()) return@use null
            pictures.mkdirs()
            val files = order.mapIndexedNotNull { i, name ->
                val e = byName[name] ?: return@mapIndexedNotNull null
                val ext = name.substringAfterLast('.').lowercase()
                val out = File(pictures, "cbz-" + (i + 1).toString().padStart(4, '0') + "-" + hash(name) + "." + ext)
                if (out.length() == 0L) zip.getInputStream(e).use { input -> out.outputStream().use { input.copyTo(it) } }
                out
            }
            val info = entries.firstOrNull { it.name.substringAfterLast('/').equals("ComicInfo.xml", true) }
                ?.let { e -> zip.getInputStream(e).use { TextBytes.xml(it.readBytes()) } }.orEmpty()
            fun tag(t: String) = Regex("<$t>([\\s\\S]*?)</$t>", RegexOption.IGNORE_CASE).find(info)?.groupValues?.get(1)?.let { unescape(it).trim() }.orEmpty()
            val html = files.joinToString("\n") { "<p><img class=\"solo\" src=\"" + uri(it) + "\"></p>" }
            DocBook(
                title = tag("Title").ifBlank { fallbackTitle },
                author = tag("Writer"),
                language = tag("LanguageISO"),
                series = tag("Series"),
                seriesIndex = tag("Number").toDoubleOrNull() ?: 0.0,
                cover = files.firstOrNull(),
                html = html,
                description = tag("Summary"),
            )
        }
    }.getOrNull()

    /** A file's address for an <img>, as the reader wants it. */
    internal fun uri(f: File): String = f.toURI().toString().replaceFirst("file:/", "file:///").replace("file:////", "file:///")

    internal fun hash(s: String) = MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).take(6).joinToString("") { "%02x".format(it) }

    internal fun unescape(s: String) = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")
}
