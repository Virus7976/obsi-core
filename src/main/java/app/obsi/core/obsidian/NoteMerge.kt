package app.obsi.core.obsidian

import app.obsi.core.data.AppSettings
import app.obsi.core.data.Highlight
import app.obsi.core.data.Highlights
import app.obsi.core.data.ObsidianText
import app.obsi.core.data.VocabWord

/**
 * What the shared note code needs to know about one kind of item: a video, a lesson, a file, an article
 * or a book. Each app's NoteBuilder is one.
 */
interface NoteShape<T> {
    fun itemId(item: T): String
    fun highlightsOf(item: T): List<Highlight>
    /** One highlight as the app writes it in the note. */
    fun entry(item: T, h: Highlight, settings: AppSettings): String
    /** The words saved from this item. */
    fun wordsOf(item: T): List<VocabWord>
    /**
     * The first line of [h]'s entry as it was written before chapters were named on it, or null when this
     * app names no chapters. A note with that exact line gets the chapter put in.
     */
    fun entryWithoutChapter(item: T, h: Highlight, settings: AppSettings): String? = null
}

/**
 * Updates a note that already exists, the careful way. Nothing the user wrote is changed or
 * removed: missing properties are added, new tags are added to the tag list, and highlights
 * that are not in the note yet are added at the end.
 */
object NoteMerge {
    /**
     * [addedHighlights] counts every change to the body. Of those, [notes] are notes written or rewritten
     * after the quote was saved, and [fixes] are chapters and context lines put into what was there.
     */
    data class Merged(val text: String, val addedHighlights: Int, val addedProps: Int, val notes: Int = 0, val fixes: Int = 0) {
        val changed: Boolean get() = addedHighlights > 0 || addedProps > 0
        /** New highlights and saved words, without notes, chapters and context. */
        val newHighlights: Int get() = (addedHighlights - notes - fixes).coerceAtLeast(0)
    }

    /** The Obsidian block id the app gives the note it writes for highlight [id], so a later edit replaces it. */
    fun blockId(id: String): String = "^h-" + id.replace(Regex("[^A-Za-z0-9-]"), "-")

    /** [entry] with [marker] at its end, where Obsidian reads it: on the last line, or on its own line after a quote. */
    internal fun withBlock(entry: String, marker: String): String {
        val body = entry.trimEnd()
        val last = body.substringAfterLast('\n').trimStart()
        return if (last.startsWith(">") || last.startsWith("|") || last.startsWith("```")) "$body\n\n$marker" else "$body $marker"
    }

    /**
     * Where the block that ends with [marker] is in [body], or null. The block is the entry the app wrote:
     * the list item or paragraph the marker ends, or, for a marker on its own line, the block above it too.
     */
    internal fun blockRange(body: String, marker: String): IntRange? {
        val lines = body.split("\n")
        val at = lines.indexOfFirst { it.trimEnd().endsWith(marker) && (it.trimEnd().length == marker.length || it.trimEnd()[it.trimEnd().length - marker.length - 1].isWhitespace()) }
        if (at < 0) return null
        var from = at
        if (lines[at].trim() == marker) {
            // On its own line: the block above it, past one blank line.
            if (from > 0 && lines[from - 1].isBlank()) from--
            while (from > 0 && lines[from - 1].isNotBlank()) from--
        } else {
            // A list item starts at its dash; anything else at the start of its paragraph.
            while (from > 0 && lines[from - 1].isNotBlank() && !lines[from].trimStart().startsWith("- ")) from--
        }
        val start = lines.take(from).sumOf { it.length + 1 }
        val end = lines.take(at + 1).sumOf { it.length + 1 } - 1
        return start until end
    }

    private fun norm(s: String) = s.lowercase()
        .replace(Regex("<[^>]+>"), " ")
        .replace("==", " ")
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
        .trim()

    private fun blockRegex(key: String) = Regex("(?m)^" + Regex.escape(key) + "[ \\t]*:[^\\n]*(?:\\n[ \\t]+-[^\\n]*)*")

    private fun existingItems(block: String): List<String> {
        val first = block.lines().first().substringAfter(':').trim()
        val inline = if (first.isNotEmpty()) first.removePrefix("[").removeSuffix("]").split(',') else emptyList()
        val listed = block.lines().drop(1).map { it.trim().removePrefix("-").trim() }
        return (inline + listed).map { it.trim().trim('"', '\'') }.filter { it.isNotEmpty() }
    }

    /** The frontmatter as plain text values, by lower-case property name. A list is joined with commas. */
    fun readValues(text: String): Map<String, String> {
        val fm = ObsidianText.splitFrontmatter(text).first
        val out = LinkedHashMap<String, String>()
        var key: String? = null
        val items = ArrayList<String>()
        fun unquote(v: String) = v.trim().trim('"', '\'')
        fun flush() {
            val k = key ?: return
            if (items.isNotEmpty()) out[k] = items.joinToString(",")
            items.clear()
        }
        val head = Regex("^([^\\s#-][^:]*?)\\s*:\\s*(.*)$")
        for (line in fm.lines()) {
            val m = head.find(line)
            if (m != null) {
                flush()
                key = unquote(m.groupValues[1]).lowercase()
                val inline = m.groupValues[2].trim()
                if (inline.isNotEmpty()) {
                    out[key] = inline.removePrefix("[").removeSuffix("]").split(',').joinToString(",") { unquote(it) }
                    key = null
                }
            } else if (key != null && line.trim().startsWith("-")) {
                items += unquote(line.trim().removePrefix("-"))
            }
        }
        flush()
        return out
    }

    /** What finds a highlight in a note: its words, its note, or, for a picture alone, the picture. */
    private fun keyOf(h: Highlight): String =
        if (h.picture && h.pictures.isNotEmpty()) norm(Highlights.picturesMarkdown(h.pictures)) else norm(h.text.ifBlank { h.note })

    /** [replace] lists property ids whose new value should replace the one already in the note. */
    fun <T> merge(existing: String, note: BuiltNote, item: T, settings: AppSettings, shape: NoteShape<T>, replace: Set<String> = emptySet()): Merged {
        val (fm0, body0) = ObsidianText.splitFrontmatter(existing)
        var fm = fm0
        var addedProps = 0

        for (p in note.properties) {
            val value = p.value.trim()
            if (value.isEmpty()) continue
            val key = p.property.name
            val block = blockRegex(key).find(fm)
            if (block == null) {
                fm = fm.trimEnd('\n') + (if (fm.isBlank()) "" else "\n") + NoteKit.yaml(p).trimEnd('\n')
                addedProps++
            } else if (p.type == "multitext") {
                val have = existingItems(block.value)
                val fresh = NoteKit.splitList(value).filter { n -> have.none { it.equals(n.trim('"'), true) } }
                if (fresh.isNotEmpty()) {
                    val merged = (have + fresh).joinToString(",")
                    val rebuilt = NoteKit.yaml(p.copy(value = merged)).trimEnd('\n')
                    fm = fm.replaceRange(block.range, rebuilt)
                    addedProps++
                }
            } else if (p.property.id in replace) {
                // A box you filled in on the sheet. If you changed what the note had, the note changes too.
                val cur = readValues("---\n" + block.value + "\n---\n")[key.lowercase()].orEmpty()
                if (cur.trim() != value) {
                    fm = fm.replaceRange(block.range, NoteKit.yaml(p).trimEnd('\n'))
                    addedProps++
                }
            }
        }

        val highlights = shape.highlightsOf(item)
        // Quotes written before chapters were named get their chapter, only where the line is exactly as the app wrote it.
        var named = 0
        var bodyCh = body0
        for (h in highlights) {
            if (h.text.isBlank()) continue
            val bare = h.copy(note = "", tags = emptyList())
            val plain = shape.entryWithoutChapter(item, bare, settings)?.lineSequence()?.first() ?: continue
            val with = shape.entry(item, bare, settings).lineSequence().first()
            if (plain == with) continue
            val lines = bodyCh.split("\n")
            if (lines.none { it == plain }) continue
            bodyCh = lines.joinToString("\n") { if (it == plain) with else it }
            named++
        }

        // Context AI wrote after the quote was saved goes right under the quote.
        val (withCtx, ctxAdded) = app.obsi.core.ai.HighlightContext.mergeInto(bodyCh, shape.itemId(item), highlights, settings.contextInNote)
        bodyCh = withCtx
        // A note the app wrote after the clip carries a block id. When the note changes, that block is replaced,
        // so editing a note never piles up copies of it (a half-typed one, then the finished one).
        var notesChanged = 0
        for (h in highlights) {
            if (h.text.isBlank() || h.picture || h.note.isBlank()) continue
            val marker = blockId(h.id)
            val range = blockRange(bodyCh, marker) ?: continue
            if (norm(bodyCh.substring(range.first, range.last + 1)).contains(norm(h.note))) continue
            val entry = withBlock(shape.entry(item, h.copy(text = "", endSec = h.startSec), settings), marker)
            bodyCh = bodyCh.replaceRange(range, entry)
            notesChanged++
        }
        val bodyNorm = norm(bodyCh)
        var notesAdded = 0
        val fresh = highlights.sortedBy { it.startSec }.mapNotNull { h ->
            val key = keyOf(h)
            when {
                key.isEmpty() -> null
                !bodyNorm.contains(key) -> shape.entry(item, h, settings)
                // The quote is there, but this note was written after the clip. Add it as a timed note and leave the quote alone.
                h.text.isNotBlank() && !h.picture && h.note.isNotBlank() && !bodyNorm.contains(norm(h.note)) && blockRange(bodyCh, blockId(h.id)) == null -> {
                    notesAdded++
                    withBlock(shape.entry(item, h.copy(text = "", endSec = h.startSec), settings), blockId(h.id))
                }
                else -> null
            }
        }

        // New highlights go before the Vocabulary part, so they stay with the other highlights.
        val vocabAt = VocabNote.headingAt(bodyCh)
        val withMarks = when {
            fresh.isEmpty() -> bodyCh
            vocabAt < 0 -> bodyCh.trimEnd() + "\n\n" + fresh.joinToString("\n\n") + "\n"
            else -> bodyCh.substring(0, vocabAt).trimEnd() + "\n\n" + fresh.joinToString("\n\n") + "\n\n" + bodyCh.substring(vocabAt)
        }
        // Words saved from this item that the note does not have yet.
        val (newBody, addedWords) = VocabNote.mergeInto(withMarks, shape.wordsOf(item))
        if (addedProps == 0 && fresh.isEmpty() && addedWords == 0 && named == 0 && ctxAdded == 0 && notesChanged == 0) return Merged(existing, 0, 0)

        val text = buildString {
            if (fm.isNotBlank()) append("---\n").append(fm.trimEnd('\n')).append("\n---\n\n")
            append(newBody)
        }
        return Merged(text, fresh.size + addedWords + named + ctxAdded + notesChanged, addedProps, notes = notesAdded + notesChanged, fixes = named + ctxAdded)
    }
}
