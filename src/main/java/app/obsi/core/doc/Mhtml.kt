package app.obsi.core.doc

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64

/**
 * A web page saved as one file (.mhtml or .mht), as Chrome's "Download page" and other browsers save
 * it: the page's HTML part, decoded, with the pictures saved beside it pointing at their copies.
 * Plain JVM code, so it runs in unit tests too.
 */
object Mhtml {
    private class Part(val headers: Map<String, String>, val body: ByteArray) {
        val type get() = headers["content-type"].orEmpty().substringBefore(';').trim().lowercase()
        val charset get() = Regex("(?i)charset\\s*=\\s*\"?([^\";\\s]+)").find(headers["content-type"].orEmpty())?.groupValues?.get(1)
        val location get() = headers["content-location"]?.trim().orEmpty()
        val id get() = headers["content-id"]?.trim()?.removePrefix("<")?.removeSuffix(">").orEmpty()

        fun decoded(): ByteArray = when (headers["content-transfer-encoding"]?.trim()?.lowercase()) {
            "base64" -> runCatching { Base64.getMimeDecoder().decode(body) }.getOrDefault(ByteArray(0))
            "quoted-printable" -> quotedPrintable(body)
            else -> body
        }

        fun text(): String = decoded().let { b -> charset?.let { TextBytes.charset(it) }?.let { String(b, it) } ?: TextBytes.xml(b) }
    }

    /**
     * The page's HTML, or null when the file holds no web page. With [pictures], the page's pictures
     * are copied there and the page points at the copies.
     */
    fun html(file: File, pictures: File?): String? = runCatching { html(file.readBytes(), pictures) }.getOrNull()

    fun html(bytes: ByteArray, pictures: File?): String? {
        val raw = String(bytes, Charsets.ISO_8859_1)
        val (topHeaders, topBody) = split(raw) ?: return null
        val type = topHeaders["content-type"].orEmpty()
        val boundary = Regex("(?i)boundary\\s*=\\s*\"?([^\";\\r\\n]+)\"?").find(type)?.groupValues?.get(1)?.trim()
        val parts = if (boundary == null) listOf(Part(topHeaders, topBody.toByteArray(Charsets.ISO_8859_1)))
            else topBody.split("--$boundary").mapNotNull { chunk ->
                val c = chunk.removePrefix("\r\n").removePrefix("\n")
                if (c.startsWith("--") || c.isBlank()) return@mapNotNull null
                split(c)?.let { (h, b) -> Part(h, b.toByteArray(Charsets.ISO_8859_1)) }
            }
        val page = parts.firstOrNull { it.type == "text/html" } ?: return null
        var html = page.text()
        if (pictures != null) {
            parts.filter { it.type.startsWith("image/") && (it.location.isNotEmpty() || it.id.isNotEmpty()) }.forEach { p ->
                val ext = when (p.type) { "image/png" -> "png"; "image/gif" -> "gif"; "image/webp" -> "webp"; "image/svg+xml" -> "svg"; else -> "jpg" }
                val data = p.decoded()
                if (data.isEmpty()) return@forEach
                pictures.mkdirs()
                val f = File(pictures, "mht-" + Cbz.hash(p.location + p.id) + "." + ext)
                if (f.length() == 0L) f.writeBytes(data)
                val to = Cbz.uri(f)
                if (p.location.isNotEmpty()) html = html.replace("\"" + p.location + "\"", "\"" + to + "\"").replace("\"" + p.location.replace("&", "&amp;") + "\"", "\"" + to + "\"")
                if (p.id.isNotEmpty()) html = html.replace("\"cid:" + p.id + "\"", "\"" + to + "\"")
            }
        }
        return html
    }

    /** Headers and body of one MIME part. Folded header lines are joined. */
    private fun split(s: String): Pair<Map<String, String>, String>? {
        val m = Regex("\\r?\\n\\r?\\n").find(s) ?: return null
        val head = s.substring(0, m.range.first).replace(Regex("\\r?\\n[ \\t]+"), " ")
        val headers = head.lines().mapNotNull { l -> l.indexOf(':').takeIf { it > 0 }?.let { i -> l.substring(0, i).trim().lowercase() to l.substring(i + 1).trim() } }.toMap()
        if (headers.isEmpty()) return null
        return headers to s.substring(m.range.last + 1)
    }

    /** Quoted-printable bytes decoded: "=3D" is "=", and a "=" at a line end joins the lines. */
    fun quotedPrintable(b: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(b.size)
        var i = 0
        fun hex(c: Byte): Int = Character.digit(c.toInt().toChar(), 16)
        while (i < b.size) {
            val c = b[i]
            if (c == '='.code.toByte()) {
                if (i + 1 < b.size && b[i + 1] == '\n'.code.toByte()) { i += 2; continue }
                if (i + 2 < b.size && b[i + 1] == '\r'.code.toByte() && b[i + 2] == '\n'.code.toByte()) { i += 3; continue }
                if (i + 2 < b.size && hex(b[i + 1]) >= 0 && hex(b[i + 2]) >= 0) { out.write(hex(b[i + 1]) * 16 + hex(b[i + 2])); i += 3; continue }
            }
            out.write(c.toInt())
            i++
        }
        return out.toByteArray()
    }
}
