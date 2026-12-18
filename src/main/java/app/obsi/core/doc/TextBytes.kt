package app.obsi.core.doc

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * Bytes of text into a string, in the right encoding. Text files come in UTF-8, UTF-16 (with a byte
 * order mark), or an older one-byte Windows encoding; XML files can name theirs in their first line.
 * Plain JVM code, so it runs in unit tests too.
 */
object TextBytes {
    private val cp1252: Charset = Charset.forName("windows-1252")

    /**
     * Plain text: a byte order mark wins, then UTF-16 when every other byte is zero, then UTF-8 when the
     * bytes are valid UTF-8, else Windows-1252 (the usual encoding of older Western text files).
     */
    fun decode(bytes: ByteArray): String {
        bom(bytes)?.let { (cs, skip) -> return String(bytes, skip, bytes.size - skip, cs) }
        // Before UTF-8: zero bytes are valid UTF-8, so UTF-16 would pass as it.
        utf16NoBom(bytes)?.let { return String(bytes, it) }
        strictUtf8(bytes)?.let { return it }
        return String(bytes, cp1252)
    }

    /**
     * An XML or XHTML file: a byte order mark wins, then the encoding its first line names
     * (`<?xml version="1.0" encoding="windows-1251"?>`), then the plain text rules of [decode].
     */
    fun xml(bytes: ByteArray): String {
        bom(bytes)?.let { (cs, skip) -> return String(bytes, skip, bytes.size - skip, cs) }
        declared(bytes)?.let { cs ->
            // A file that says UTF-8 but is not is read the plain way, so it does not turn into question marks.
            if (cs == Charsets.UTF_8) return strictUtf8(bytes) ?: String(bytes, cp1252)
            return String(bytes, cs)
        }
        return decode(bytes)
    }

    /** The encoding named in an XML declaration or an HTML meta tag near the top, or null. */
    fun declared(bytes: ByteArray): Charset? {
        val head = String(bytes, 0, minOf(bytes.size, 1024), Charsets.ISO_8859_1)
        val name = Regex("""<\?xml[^>]*?encoding\s*=\s*["']([A-Za-z0-9._:-]+)["']""").find(head)?.groupValues?.get(1)
            ?: Regex("""<meta[^>]+charset\s*=\s*["']?([A-Za-z0-9._:-]+)""", RegexOption.IGNORE_CASE).find(head)?.groupValues?.get(1)
            ?: return null
        return charset(name)
    }

    /** A charset by name, or null when this phone does not know it. */
    fun charset(name: String): Charset? = runCatching { Charset.forName(name.trim()) }.getOrNull()

    private fun bom(b: ByteArray): Pair<Charset, Int>? = when {
        b.size >= 3 && b[0] == 0xEF.toByte() && b[1] == 0xBB.toByte() && b[2] == 0xBF.toByte() -> Charsets.UTF_8 to 3
        b.size >= 2 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte() -> Charsets.UTF_16LE to 2
        b.size >= 2 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte() -> Charsets.UTF_16BE to 2
        else -> null
    }

    private fun strictUtf8(b: ByteArray): String? = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(b)).toString()
    } catch (e: CharacterCodingException) {
        null
    }

    /** UTF-16 without a byte order mark: in Western text nearly every other byte is zero. */
    private fun utf16NoBom(b: ByteArray): Charset? {
        val n = minOf(b.size, 4096) / 2 * 2
        if (n < 8) return null
        var evenZero = 0
        var oddZero = 0
        for (i in 0 until n step 2) { if (b[i].toInt() == 0) evenZero++; if (b[i + 1].toInt() == 0) oddZero++ }
        val pairs = n / 2
        return when {
            oddZero > pairs * 0.4 && evenZero < pairs * 0.05 -> Charsets.UTF_16LE
            evenZero > pairs * 0.4 && oddZero < pairs * 0.05 -> Charsets.UTF_16BE
            else -> null
        }
    }
}
