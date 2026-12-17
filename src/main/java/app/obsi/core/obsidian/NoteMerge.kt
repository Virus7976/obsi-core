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
    data class Merged(val text: String, val addedHighlights: Int, val addedProps: Int) {
        val changed: Boolean get() = addedHighlights > 0 || addedProps > 0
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
        val bodyNorm = norm(bodyCh)
        val fresh = highlights.sortedBy { it.startSec }.mapNotNull { h ->
            val key = keyOf(h)
            when {
                key.isEmpty() -> null
                !bodyNorm.contains(key) -> shape.entry(item, h, settings)
                // The quote is there, but this note was written after the clip. Add it as a timed note and leave the quote alone.
                h.text.isNotBlank() && !h.picture && h.note.isNotBlank() && !bodyNorm.contains(norm(h.note)) ->
                    shape.entry(item, h.copy(text = "", endSec = h.startSec), settings)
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
        if (addedProps == 0 && fresh.isEmpty() && addedWords == 0 && named == 0 && ctxAdded == 0) return Merged(existing, 0, 0)

        val text = buildString {
            if (fm.isNotBlank()) append("---\n").append(fm.trimEnd('\n')).append("\n---\n\n")
            append(newBody)
        }
        return Merged(text, fresh.size + addedWords + named + ctxAdded, addedProps)
    }
}
