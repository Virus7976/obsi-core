package app.obsi.core.obsidian

import app.obsi.core.data.VocabWord

/**
 * The words you saved while reading something, as a "Vocabulary" part of its note. Each word is in bold,
 * then its meaning, then the sentence it was in as a quote. Pure text, so every app writes it the same.
 */
object VocabNote {
    const val HEADING = "## Vocabulary"

    /** The words saved from [sourceId], oldest first. Removed words are left out. */
    fun from(all: List<VocabWord>, sourceId: String): List<VocabWord> =
        if (sourceId.isBlank()) emptyList() else all.filter { !it.gone && it.sourceId == sourceId }.sortedBy { it.addedAt }

    fun entry(w: VocabWord): String = buildString {
        append("- **").append(w.word.trim()).append("**")
        val meaning = w.meaning.replace(Regex("\\s+"), " ").trim()
        if (meaning.isNotEmpty()) append(": ").append(meaning)
        if (w.status == "mastered") append(" #known")
        val context = w.context.replace(Regex("\\s+"), " ").trim()
        if (context.isNotEmpty()) append("\n  > ").append(context)
    }

    /** The whole part, heading and all. Empty when there are no words. */
    fun section(words: List<VocabWord>): String =
        if (words.isEmpty()) "" else HEADING + "\n\n" + words.joinToString("\n") { entry(it) }

    /** Where the Vocabulary part starts in [body], or -1. */
    fun headingAt(body: String): Int = Regex("(?m)^" + Regex.escape(HEADING) + "[ \\t]*$").find(body)?.range?.first ?: -1

    /** The words not in [body] yet. A word counts as there when its bold form is. */
    fun missing(body: String, words: List<VocabWord>): List<VocabWord> {
        val low = body.lowercase()
        return words.filter { !low.contains("**" + it.word.trim().lowercase() + "**") }
    }

    /**
     * Adds the [words] not in [body] yet. They go at the end of its Vocabulary part, or in a new part at the
     * end. Returns the new body and how many were added.
     */
    fun mergeInto(body: String, words: List<VocabWord>): Pair<String, Int> {
        val add = missing(body, words)
        if (add.isEmpty()) return body to 0
        val at = headingAt(body)
        if (at < 0) return (body.trimEnd() + "\n\n" + section(add) + "\n") to add.size
        // The part ends at the next heading of the same or a higher level, or at the end.
        val next = Regex("(?m)^#{1,2} ").find(body, at + HEADING.length)?.range?.first ?: body.length
        val part = body.substring(at, next).trimEnd()
        val merged = part + "\n" + add.joinToString("\n") { entry(it) }
        val rest = body.substring(next)
        return (body.substring(0, at) + merged + (if (rest.isEmpty()) "\n" else "\n\n" + rest)) to add.size
    }
}
