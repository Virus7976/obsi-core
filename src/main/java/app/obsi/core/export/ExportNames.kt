package app.obsi.core.export

import java.util.Locale

/**
 * File names, file types and sizes for everything the export kit makes. Pure Kotlin: no Android, so it is tested
 * on the computer.
 */
object ExportNames {
    /** Marks a phone, Windows or a Mac refuse in a file name, plus line breaks and tabs. */
    private val bad = Regex("[\\\\/:*?\"<>|\\u0000-\\u001F\\u007F]+")

    /**
     * A clean file name: [title] with the marks a phone or computer refuses taken out, spaces tidied, at most 90
     * letters before the type (cut on a word where it can), then `.ext`. Never blank: "Export" when nothing is left.
     * A title that already ends in `.ext` does not get it twice.
     *
     * `fileName("Dune: Part 1 / notes", "md")` is `"Dune Part 1 notes.md"`.
     */
    fun fileName(title: String, ext: String): String {
        val e = ext.trim().trimStart('.').lowercase(Locale.ROOT)
        var base = title.replace(bad, " ").replace(Regex("\\s+"), " ").trim().trim('.', ' ')
        if (e.isNotEmpty() && base.lowercase(Locale.ROOT).endsWith(".$e")) base = base.dropLast(e.length + 1).trimEnd()
        if (base.length > MAX_BASE) {
            val cut = base.take(MAX_BASE)
            val space = cut.lastIndexOf(' ')
            base = (if (space > MAX_BASE / 2) cut.take(space) else cut).trimEnd('.', ' ', ',', '-')
        }
        if (base.isBlank()) base = "Export"
        return if (e.isEmpty()) base else "$base.$e"
    }

    /** The longest a name may be before its type. Long enough for a full video title, short enough for every phone. */
    const val MAX_BASE = 90

    /** The type other apps know a file by, from its ending. `application/octet-stream` when not known. */
    fun mime(ext: String): String = when (ext.trim().trimStart('.').lowercase(Locale.ROOT)) {
        "md", "markdown" -> "text/markdown"
        "txt" -> "text/plain"
        "html", "htm" -> "text/html"
        "csv" -> "text/csv"
        "json" -> "application/json"
        "ics" -> "text/calendar"
        "opml" -> "text/x-opml"
        "srt" -> "application/x-subrip"
        "vtt" -> "text/vtt"
        "pdf" -> "application/pdf"
        "epub" -> "application/epub+zip"
        "cbz" -> "application/vnd.comicbook+zip"
        "zip" -> "application/zip"
        "obsi" -> ObsiFile.MIME
        "mp4" -> "video/mp4"
        "webm" -> "video/webm"
        "mkv" -> "video/x-matroska"
        "m4a" -> "audio/mp4"
        "mp3" -> "audio/mpeg"
        "opus" -> "audio/ogg"
        "ogg" -> "audio/ogg"
        "wav" -> "audio/wav"
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "svg" -> "image/svg+xml"
        else -> "application/octet-stream"
    }

    /** The ending for a file type, the other way round from [mime]. Empty when not known. */
    fun ext(mime: String): String = when (mime.substringBefore(';').trim().lowercase(Locale.ROOT)) {
        "text/markdown" -> "md"
        "text/plain" -> "txt"
        "text/html" -> "html"
        "text/csv" -> "csv"
        "application/json" -> "json"
        "text/calendar" -> "ics"
        "application/x-subrip" -> "srt"
        "text/vtt" -> "vtt"
        "application/pdf" -> "pdf"
        "application/epub+zip" -> "epub"
        "application/zip" -> "zip"
        ObsiFile.MIME -> "obsi"
        "video/mp4" -> "mp4"
        "video/webm" -> "webm"
        "audio/mp4", "audio/m4a", "audio/x-m4a" -> "m4a"
        "audio/webm" -> "webm"
        "audio/mpeg" -> "mp3"
        "audio/ogg", "audio/opus" -> "opus"
        "image/jpeg" -> "jpg"
        "image/png" -> "png"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        else -> ""
    }

    /**
     * A size people read: "820 KB", "84 MB", "1.2 GB". Below 10 of a unit it shows one decimal ("4.5 MB"), above it
     * none. Null or a negative size gives null, so a row shows nothing rather than a wrong number.
     */
    fun size(bytes: Long?): String? {
        if (bytes == null || bytes < 0) return null
        if (bytes < 1000) return "$bytes bytes"
        val units = listOf("KB", "MB", "GB", "TB")
        var v = bytes / 1000.0
        var i = 0
        while (v >= 1000 && i < units.lastIndex) { v /= 1000; i++ }
        return if (v < 10) String.format(Locale.US, "%.1f %s", v, units[i]).replace(".0 ", " ") else "${v.toLong()} ${units[i]}"
    }

    /** About how big a stream is from its bitrate (bits a second) and length: "about 84 MB". Null when either is unknown. */
    fun aboutSize(bitsPerSecond: Long?, seconds: Double?): String? {
        if (bitsPerSecond == null || bitsPerSecond <= 0 || seconds == null || seconds <= 0) return null
        return size((bitsPerSecond / 8.0 * seconds).toLong())?.let { "about $it" }
    }

    /**
     * The folder under the phone's Downloads that an app saves into: `Download/Obsi/<App>/`. [app] is the app's
     * name, like "ObsiTube". Marks a folder cannot hold are taken out.
     */
    fun downloadsFolder(app: String): String {
        val clean = app.replace(bad, " ").trim().ifBlank { "Obsi" }
        return "Download/Obsi/$clean/"
    }

    /**
     * A name not in [taken] yet: `name.ext`, then `name (2).ext`, `name (3).ext`. Case does not matter, as on a phone.
     * For files put side by side in one folder or zip.
     */
    fun unique(name: String, taken: Set<String>): String {
        val lower = taken.map { it.lowercase(Locale.ROOT) }.toSet()
        if (name.lowercase(Locale.ROOT) !in lower) return name
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        val base = name.substring(0, dot)
        val ext = name.substring(dot)
        var n = 2
        while ("$base ($n)$ext".lowercase(Locale.ROOT) in lower) n++
        return "$base ($n)$ext"
    }

    /** A time for people: "1:02:03" or "4:05". Negative times count as 0. */
    fun clock(seconds: Double): String {
        val t = seconds.coerceAtLeast(0.0).toLong()
        val h = t / 3600
        val m = (t % 3600) / 60
        val s = t % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s) else String.format(Locale.US, "%d:%02d", m, s)
    }
}
