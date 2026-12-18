package app.obsi.core.doc

import java.io.File
import java.util.zip.ZipFile

/**
 * What kind of file this really is: by what is in it, not only by its name. A file with no type in its
 * name, a long one (".markdown"), a wrong one, or a download whose address says nothing, still gets the
 * right reader. Plain JVM code, so it runs in unit tests too.
 */
object FileKind {
    /** Types no Obsi app can read. A file of one of these gets [refusal], not junk. */
    val refused: Set<String> = setOf("mobi", "azw", "azw3", "azw4", "kfx", "prc", "pdb", "lit", "cbr", "cb7", "rar", "7z", "djvu", "djv", "lrf", "pages", "key", "numbers")

    /**
     * Why a file of type [ext] cannot be read, in one plain sentence, or null when it can be tried.
     */
    fun refusal(ext: String): String? {
        val e = ext.lowercase()
        if (e !in refused) return null
        return when (e) {
            "mobi", "azw", "azw3", "azw4", "kfx", "prc", "pdb", "lit", "lrf" -> "${label(e)} books can't be opened here. Convert it to EPUB, for example with Calibre."
            "cbr", "cb7", "rar", "7z" -> "${label(e)} files can't be opened here. Save the comic as CBZ, for example with Calibre."
            "djvu", "djv" -> "DjVu files can't be opened here. Convert it to PDF first."
            else -> "${label(e)} files can't be opened here. Export it as PDF first."
        }
    }

    private fun label(e: String) = when (e) {
        "mobi" -> "MOBI"; "azw", "azw3", "azw4", "kfx" -> "Kindle"; "prc", "pdb" -> "Palm"; "lit" -> "Microsoft Reader"
        "lrf" -> "Sony Reader"; "cbr" -> "CBR"; "cb7" -> "CB7"; "rar" -> "RAR"; "7z" -> "7z"
        "pages" -> "Pages"; "key" -> "Keynote"; "numbers" -> "Numbers"; else -> e.uppercase()
    }

    /** The usual type for a MIME type a phone or a server gives, like "application/pdf" to "pdf". Null when it says nothing useful. */
    fun fromMime(mime: String?): String? {
        val m = mime?.substringBefore(';')?.trim()?.lowercase() ?: return null
        return when (m) {
            "application/pdf", "application/x-pdf" -> "pdf"
            "application/epub+zip" -> "epub"
            "application/x-fictionbook+xml", "application/x-fictionbook", "text/fb2+xml" -> "fb2"
            "application/vnd.comicbook+zip", "application/x-cbz" -> "cbz"
            "application/vnd.comicbook-rar", "application/x-cbr" -> "cbr"
            "application/x-mobipocket-ebook" -> "mobi"
            "application/vnd.amazon.ebook", "application/vnd.amazon.mobi8-ebook" -> "azw3"
            "image/vnd.djvu", "image/x-djvu" -> "djvu"
            "message/rfc822", "multipart/related", "application/x-mimearchive" -> "mhtml"
            "application/rtf", "text/rtf" -> "rtf"
            "text/markdown", "text/x-markdown" -> "md"
            "text/plain" -> "txt"
            "text/html", "application/xhtml+xml" -> "html"
            "text/csv" -> "csv"
            "text/tab-separated-values" -> "tsv"
            "application/msword" -> "doc"
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> "docx"
            "application/vnd.openxmlformats-officedocument.presentationml.presentation" -> "pptx"
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" -> "xlsx"
            "application/vnd.ms-powerpoint" -> "ppt"
            "application/vnd.ms-excel" -> "xls"
            "application/vnd.oasis.opendocument.text" -> "odt"
            "image/png" -> "png"; "image/jpeg" -> "jpg"; "image/gif" -> "gif"; "image/webp" -> "webp"
            else -> null
        }
    }

    /**
     * The type of [file] from its first bytes, or null when they do not say (plain text, Markdown, CSV).
     * A zip is looked into: an EPUB, Word, slides, a sheet, OpenDocument or a comic (CBZ). A zip that is
     * none of those gives "zip".
     */
    fun sniff(file: File): String? {
        val head = ByteArray(4096)
        val n = runCatching { file.inputStream().use { input -> var got = 0; while (got < head.size) { val r = input.read(head, got, head.size - got); if (r <= 0) break; got += r }; got } }.getOrDefault(0)
        if (n <= 0) return null
        val h = head.copyOf(n)
        if (h.startsWith("PK\u0003\u0004")) return zipKind(file)
        return sniff(h)
    }

    /** The type from a file's first bytes (about 4 KB). A zip gives "zip"; see [sniff] for a file. */
    fun sniff(h: ByteArray): String? {
        val ascii = String(h, Charsets.ISO_8859_1)
        return when {
            ascii.startsWith("PK\u0003\u0004") -> "zip"
            ascii.take(1024).contains("%PDF-") -> "pdf"
            ascii.startsWith("{\\rtf") -> "rtf"
            ascii.startsWith("ÐÏ\u0011à¡±\u001Aá") -> "doc"
            ascii.startsWith("Rar!\u001A\u0007") -> "rar"
            ascii.startsWith("7z¼¯'\u001C") -> "7z"
            ascii.startsWith("AT&TFORM") -> "djvu"
            ascii.startsWith("ITOLITLS") -> "lit"
            ascii.length >= 68 && ascii.substring(60, 68) == "BOOKMOBI" -> "mobi"
            ascii.length >= 68 && ascii.substring(60, 68) == "TEXtREAd" -> "prc"
            ascii.startsWith("êDRMIONî") || ascii.startsWith("CONT\u0002\u0000") -> "kfx"
            ascii.startsWith("\u0089PNG") -> "png"
            ascii.startsWith("ÿØÿ") -> "jpg"
            ascii.startsWith("GIF8") -> "gif"
            ascii.startsWith("RIFF") && ascii.length >= 12 && ascii.substring(8, 12) == "WEBP" -> "webp"
            else -> textKind(h)
        }
    }

    /** A text file that says what it is near its top: FictionBook, a saved web archive, or a web page. */
    private fun textKind(h: ByteArray): String? {
        val t = TextBytes.decode(h).trimStart('﻿', ' ', '\t', '\r', '\n')
        val top = t.take(2048)
        return when {
            top.startsWith("<?xml") && top.contains("<FictionBook", true) -> "fb2"
            top.startsWith("<FictionBook", true) -> "fb2"
            Regex("(?im)^MIME-Version:").containsMatchIn(top) && Regex("(?i)multipart/related|text/html").containsMatchIn(top) -> "mhtml"
            top.startsWith("From: <Saved by", true) -> "mhtml"
            top.startsWith("<!doctype html", true) || top.startsWith("<html", true) -> "html"
            else -> null
        }
    }

    /** What a zip holds: a book, an office file, a comic of pictures, or just "zip". */
    fun zipKind(file: File): String = runCatching {
        ZipFile(file).use { z ->
            val names = z.entries().asSequence().filter { !it.isDirectory }.map { it.name.replace('\\', '/') }.toList()
            val lower = names.map { it.lowercase() }
            val mimetype = z.getEntry("mimetype")?.let { e -> z.getInputStream(e).use { String(it.readBytes().take(100).toByteArray(), Charsets.US_ASCII).trim() } }
            when {
                mimetype == "application/epub+zip" -> "epub"
                mimetype == "application/vnd.oasis.opendocument.text" -> "odt"
                mimetype == "application/vnd.oasis.opendocument.spreadsheet" -> "ods"
                mimetype == "application/vnd.oasis.opendocument.presentation" -> "odp"
                "meta-inf/container.xml" in lower && lower.any { it.endsWith(".opf") } -> "epub"
                "word/document.xml" in lower -> "docx"
                "ppt/presentation.xml" in lower -> "pptx"
                "xl/workbook.xml" in lower -> "xlsx"
                lower.size == 1 && lower[0].endsWith(".fb2") -> "fb2"
                // Only pictures (and perhaps a ComicInfo.xml or a note): a comic.
                Cbz.pages(names).isNotEmpty() && names.none { Cbz.isPage(it) == false && !Cbz.isExtra(it) } -> "cbz"
                else -> "zip"
            }
        }
    }.getOrDefault("zip")

    /**
     * The type to read a file as. [named] is the type from its name, [mime] the one its app or server
     * gave, [sniffed] what [sniff] found. What is in the file wins, except where it only says "zip" or an
     * old Office file, which the name says better.
     */
    fun decide(named: String, mime: String?, sniffed: String?): String {
        val n = named.lowercase()
        return when {
            sniffed == null -> n.ifBlank { mime.orEmpty() }
            sniffed == "zip" -> n.ifBlank { mime?.takeIf { it != "txt" } ?: "zip" }
            sniffed == "doc" && n in setOf("doc", "dot", "ppt", "pps", "xls", "wps", "pub") -> n
            // A web page saved as .htm or .xhtml is the same thing.
            sniffed == "html" && n in setOf("htm", "xhtml", "html") -> n
            sniffed == "jpg" && n == "jpeg" -> n
            else -> sniffed
        }
    }

    private fun ByteArray.startsWith(s: String): Boolean = size >= s.length && s.indices.all { this[it] == s[it].code.toByte() }
}
