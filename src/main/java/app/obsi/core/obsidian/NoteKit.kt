package app.obsi.core.obsidian

import app.obsi.core.data.AppSettings
import app.obsi.core.data.ClipTemplate
import app.obsi.core.data.Highlight
import app.obsi.core.data.HighlightColors
import app.obsi.core.data.Highlights
import app.obsi.core.data.TemplateProperty
import app.obsi.core.data.VocabWord

/**
 * The parts of a clipped note that are the same in every Obsi app: the YAML properties, one highlight as
 * Markdown, the highlights list and the finished note. Each app says only what differs: where a highlight
 * is ("25:34" or "40% in") and where its link goes.
 *
 * Notes in the vault are updated in place, so nothing here may change how a note is laid out.
 */
object NoteKit {
    /** The colour is a coloured circle right after the opening marks, then the text. */
    fun styled(h: Highlight, settings: AppSettings): String {
        val text = h.text.replace(Regex("\\s*\\n\\s*"), " ").trim()
        if (settings.highlightSyntax != "obsidian") return text
        val emoji = HighlightColors.getOrNull(h.color)?.emoji.orEmpty()
        return "==$emoji$text=="
    }

    /** The tags of one highlight as Obsidian tags, after a space. Empty when it has none. */
    fun tagText(h: Highlight): String =
        if (h.tags.isEmpty()) "" else " " + h.tags.joinToString(" ") { "#" + it }

    /**
     * One highlight as it goes into the note.
     * - [place]: where it is, like "25:34" or "40% in". [link]: where it opens.
     * - [pictureLink]: the link of a highlight that is only a picture.
     * - [pictures]: the pictures under the quote. Apps that look up older highlights' pictures pass them here.
     * - [chapter]: a book's chapter, put on the link as "[Chapter 7 ↗](" the way Readest does. Null for none.
     * - [timedNote]: a note with no words starts with its place as a link ("- [2:05](...) note"). False: "- note".
     */
    fun entry(
        h: Highlight,
        all: List<Highlight>,
        settings: AppSettings,
        place: String,
        link: String,
        pictureLink: String = link,
        pictures: List<String> = h.pictures,
        chapter: String? = null,
        timedNote: Boolean = true,
    ): String {
        fun named(body: String) = if (chapter == null) body else body.replaceFirst("[↗](", "[$chapter ↗](")
        // A picture alone: the picture stands where the quote's words go.
        if (h.picture && h.pictures.isNotEmpty()) {
            val body = named(
                settings.highlightFormat
                    .replace("{text}", Highlights.picturesMarkdown(h.pictures))
                    .replace("{time}", place)
                    .replace("{link}", pictureLink)
            )
            return (if (h.note.isBlank()) body else body + "\n\n" + h.note.trim()) + tagText(h)
        }
        // A note with no highlighted words, such as one written while a song plays.
        if (h.text.isBlank()) {
            val note = h.note.replace(Regex("\\s*\\n\\s*"), " ").trim()
            return if (timedNote) "- [$place]($link)" + (if (note.isEmpty()) "" else " $note") + tagText(h)
            else "- $note" + tagText(h)
        }
        var body = named(
            settings.highlightFormat
                .replace("{text}", styled(h, settings))
                .replace("{time}", place)
                .replace("{link}", link)
        )
        // Your note and tags right under the quote, as always; the context after them, in its own callout,
        // so Clips and Obsidian search can tell your words from the AI's.
        val ctx = app.obsi.core.ai.HighlightContext.markdown(h, all, settings.contextInNote)
        // The pictures the highlight goes around, under the quote.
        if (pictures.isNotEmpty()) body += "\n\n" + Highlights.picturesMarkdown(pictures)
        val mine = (if (h.note.isBlank()) body else body + "\n\n" + h.note.trim()) + tagText(h)
        return if (ctx.isEmpty()) mine else mine + "\n\n" + ctx
    }

    /** The highlights in order, the AI overview above them, then the saved words under a Vocabulary heading. */
    fun highlightsMarkdown(itemId: String, highlights: List<Highlight>, settings: AppSettings, words: List<VocabWord>, entry: (Highlight) -> String): String {
        val marks = highlights.sortedBy { it.startSec }.joinToString("\n\n") { entry(it) }
            .let { m -> app.obsi.core.ai.HighlightContext.overviewMarkdown(itemId, highlights, settings.contextInNote).let { o -> if (o.isBlank() || m.isBlank()) m else o + "\n\n" + m } }
        val vocab = VocabNote.section(words)
        return listOf(marks, vocab).filter { it.isNotBlank() }.joinToString("\n\n")
    }

    /**
     * Adds the always-on tags and properties to a template's properties.
     * A template value that is already filled in is kept. Tags are joined, never replaced.
     */
    fun withAutos(base: List<TemplateProperty>, autoTags: List<String>, autoProps: List<TemplateProperty>): List<TemplateProperty> {
        val out = base.toMutableList()
        fun clean(t: String) = t.trim().removePrefix("#").trim('"')
        val tagsToAdd = autoTags.map(::clean).filter { it.isNotBlank() }
        if (tagsToAdd.isNotEmpty()) {
            val i = out.indexOfFirst { it.name.equals("tags", ignoreCase = true) }
            if (i < 0) {
                out += TemplateProperty("auto:tags", "tags", tagsToAdd.joinToString(","), "multitext")
            } else {
                val have = splitList(out[i].value).map(::clean).filter { it.isNotBlank() }
                out[i] = out[i].copy(value = (have + tagsToAdd).distinct().joinToString(","))
            }
        }
        for (a in autoProps) {
            if (a.name.isBlank() || a.name.equals("tags", ignoreCase = true)) continue
            val i = out.indexOfFirst { it.name.equals(a.name, ignoreCase = true) }
            if (i < 0) out += a.copy(id = "auto:" + a.name)
            else if (out[i].value.isBlank()) out[i] = out[i].copy(value = a.value)
        }
        return out
    }

    /**
     * The finished note: properties from the template filled with [vars], then the note text.
     * [fallbackName] is used when the name comes out empty.
     */
    fun build(
        template: ClipTemplate,
        vars: Map<String, String>,
        settings: AppSettings,
        fallbackName: String,
        valueOverrides: Map<String, String> = emptyMap(),
        nameOverride: String? = null,
        folderOverride: String? = null,
        vaultOverride: String? = null,
    ): BuiltNote {
        val props = withAutos(template.properties, settings.autoTags, settings.autoProps).map { p ->
            val raw = valueOverrides[p.id] ?: Template.render(p.value, vars)
            val type = p.type.ifBlank { settings.propertyTypes[p.name] ?: inferType(raw) }
            BuiltProperty(p, type, raw)
        }
        val content = Template.render(template.noteContentFormat, vars)
        val name = Template.safeName(nameOverride ?: Template.render(template.noteNameFormat, vars)).ifBlank { fallbackName }
        val folder = (folderOverride ?: Template.render(template.path, vars)).trim().trim('/')
        // The vault chosen in Settings wins. A vault name inside an imported template is only a fallback.
        val vault = vaultOverride ?: settings.vault.ifBlank { template.vault }
        val md = buildString {
            if (props.isNotEmpty()) {
                append("---\n")
                props.forEach { append(yaml(it)) }
                append("---\n\n")
            }
            append(content)
        }
        return BuiltNote(vault, folder, name, template.behavior, props, content, md)
    }

    /** Obsidian's Automatic: the value decides the type. */
    fun inferType(value: String): String {
        val t = value.trim()
        return when {
            t.equals("true", true) || t.equals("false", true) -> "checkbox"
            Regex("^\\d{4}-\\d{2}-\\d{2}$").matches(t) -> "date"
            Regex("^\\d{4}-\\d{2}-\\d{2}T.*").matches(t) && Template.parseDate(t) != null -> "datetime"
            Regex("^-?\\d+(\\.\\d+)?$").matches(t) -> "number"
            else -> "text"
        }
    }

    // ---------- YAML properties ----------

    private fun quote(s: String) =
        "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace(Regex("\\s*\\n\\s*"), " ").trim() + "\""

    fun splitList(value: String): List<String> = NoteLists.split(value)

    fun yaml(p: BuiltProperty): String {
        val key = if (Regex("^[A-Za-z0-9_ -]+$").matches(p.property.name)) p.property.name else quote(p.property.name)
        val v = p.value.trim()
        return when (p.type) {
            "multitext" -> {
                val items = splitList(v)
                if (items.isEmpty()) "$key:\n" else "$key:\n" + items.joinToString("") { "  - ${quote(it)}\n" }
            }
            "date" -> {
                val f = Template.formatDate(v, "YYYY-MM-DD")
                if (v.isEmpty()) "$key:\n" else "$key: ${f ?: v}\n"
            }
            "datetime" -> {
                val f = Template.formatDate(v, "YYYY-MM-DD[T]HH:mm:ss")
                if (v.isEmpty()) "$key:\n" else "$key: ${f ?: v}\n"
            }
            "number" -> if (v.toDoubleOrNull() != null) "$key: $v\n" else "$key:\n"
            "checkbox" -> "$key: ${v.equals("true", true) || v == "1" || v.equals("yes", true)}\n"
            else -> if (v.isEmpty()) "$key:\n" else "$key: ${quote(v)}\n"
        }
    }
}
