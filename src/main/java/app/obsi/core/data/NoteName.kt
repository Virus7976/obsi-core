package app.obsi.core.data

import java.time.LocalDate

/** The file name style date_subject_description_v#, for people who file notes that way. */
object NoteName {
    /** Lower case, words joined by hyphens, nothing a file name or a link cannot hold. */
    fun slug(text: String, max: Int = 60): String =
        text.lowercase()
            .map { if (it.isLetterOrDigit()) it else ' ' }
            .joinToString("")
            .split(' ').filter { it.isNotEmpty() }
            .joinToString("-")
            .take(max).trim('-')

    fun prefix(date: LocalDate, subject: String, description: String): String =
        "${date}_${slug(subject).ifBlank { "clipping" }}_${slug(description).ifBlank { "untitled" }}_v"

    fun build(date: LocalDate, subject: String, description: String, version: Int): String =
        prefix(date, subject, description) + version.coerceAtLeast(1)

    /** One more than the highest version already filed under this prefix. 1 when there is none. */
    fun nextVersion(existingNames: List<String>, prefix: String): Int =
        (existingNames.filter { it.startsWith(prefix) }.mapNotNull { it.removePrefix(prefix).toIntOrNull() }.maxOrNull() ?: 0) + 1

    /** Names Windows keeps for itself: a vault synced to a Windows computer cannot hold a file called "CON.md". */
    private val RESERVED = setOf("CON", "PRN", "AUX", "NUL") + (1..9).flatMap { listOf("COM$it", "LPT$it") }

    /** Characters a file name or an Obsidian link cannot hold: \ / : * ? " < > | and # ^ [ ], which break [[links]]. */
    private const val BAD = "\\/:*?\"<>|#^[]"

    /**
     * A name every phone, computer and sync service can save, and every Obsidian link can point at. Used for
     * every note an Obsi app writes, so the same item always gets the same file name.
     * - The characters in [BAD] become spaces; control characters go (a tab or a line break becomes a space).
     * - It is cut to [maxBytes] bytes of UTF-8 (most storage allows 255 for the whole name with ".md"), and to
     *   [maxChars] characters, always between two whole characters, so an emoji or a Chinese character is never cut in half.
     * - No dot or space at either end; a Windows name like CON gets a "_" after it.
     * Gives "" when nothing is left: the caller picks the fallback.
     */
    fun safe(name: String, maxBytes: Int = 200, maxChars: Int = Int.MAX_VALUE): String {
        val sb = StringBuilder(name.length)
        var i = 0
        while (i < name.length) {
            val cp = name.codePointAt(i)
            i += Character.charCount(cp)
            when {
                cp == '\t'.code || cp == '\n'.code || cp == '\r'.code -> sb.append(' ')
                Character.isISOControl(cp) -> {}
                // A lone half of a surrogate pair is not a character: no file system takes it.
                Character.getType(cp) == Character.SURROGATE.toInt() -> {}
                cp < 0x80 && BAD.indexOf(cp.toChar()) >= 0 -> sb.append(' ')
                else -> sb.appendCodePoint(cp)
            }
        }
        val clean = sb.toString().replace(Regex("\\s+"), " ").trim().trim('.', ' ')
        // Cut by bytes and by characters, at a character boundary.
        val out = StringBuilder()
        var bytes = 0
        var chars = 0
        var j = 0
        while (j < clean.length && chars < maxChars) {
            val cp = clean.codePointAt(j)
            val n = when { cp < 0x80 -> 1; cp < 0x800 -> 2; cp < 0x10000 -> 3; else -> 4 }
            if (bytes + n > maxBytes) break
            out.appendCodePoint(cp)
            bytes += n
            chars++
            j += Character.charCount(cp)
        }
        // A cut that ends on an emoji joiner or a variation mark leaves half a picture.
        var cut = out.toString()
        while (cut.isNotEmpty() && (cut.last() == '\u200D' || cut.last() == '\uFE0F')) cut = cut.dropLast(1)
        cut = cut.trim().trim('.', ' ')
        if (cut.substringBefore('.').trim().uppercase() in RESERVED) {
            val dot = cut.indexOf('.')
            cut = if (dot < 0) cut + "_" else cut.substring(0, dot) + "_" + cut.substring(dot)
        }
        return cut
    }
}
