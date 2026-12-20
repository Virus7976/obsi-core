package app.obsi.core.obsidian

import app.obsi.core.Brand
import app.obsi.core.ObsiApp
import app.obsi.core.ai.HighlightContext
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

    /**
     * A tag the way Obsidian reads it: no #, no spaces (they become "-"), only letters, numbers, "_", "-"
     * and "/". "my tag" is "my-tag", "#Big Idea!" is "Big-Idea". Empty when nothing is left.
     */
    fun tagSlug(tag: String): String = tag.trim().trimStart('#').trim()
        .replace(Regex("\\s+"), "-")
        .replace(Regex("[^\\p{L}\\p{N}_/-]"), "")
        .replace(Regex("-{2,}"), "-")
        .replace(Regex("/{2,}"), "/")
        .trim('-', '/')

    /** The tags of one highlight as Obsidian tags, after a space. Empty when it has none. */
    fun tagText(h: Highlight): String {
        val tags = h.tags.map(::tagSlug).filter { it.isNotEmpty() }.distinct()
        return if (tags.isEmpty()) "" else " " + tags.joinToString(" ") { "#" + it }
    }

    /** The block id every highlight ends with in the note, with its ^: "^hl-abc123". */
    fun marker(h: Highlight): String = "^" + HighlightContext.blockId(h)

    /**
     * Your note as it goes under the quote. A line that Markdown would read as something else (a heading, a
     * quote, a rule, a code fence, a block id) gets a \ in front, so the note stays your words and Clips reads it.
     */
    fun noteText(note: String): String = note.trim().lines().joinToString("\n") { l ->
        val t = l.trimStart()
        if (Regex("^(#{1,6}(\\s|$)|>|```|~~~|(-{3,}|\\*{3,}|_{3,}|={3,})\\s*$|\\^[A-Za-z0-9-]+\\s*$)").containsMatchIn(t)) "\\" + t else l
    }

    /**
     * One highlight as it goes into the note. It always ends with its block id ([marker]), so the app finds it
     * again after you edit it, and links like [[note#^hl-…]] reach it.
     * - [place]: where it is, like "25:34" or "40% in". [link]: where it opens.
     * - [pictureLink]: the link of a highlight that is only a picture.
     * - [pictures]: the pictures under the quote. Apps that look up older highlights' pictures pass them here.
     * - [chapter]: a book's chapter, put on the link as "[Chapter 7 ↗](" the way Readest does. Null for none.
     * - [timedNote]: a note with no words starts with its place as a link ("- [2:05](...) note"). False: "- note".
     *
     * The parts, in order: the quote (tags on its last line when there is no note), the pictures, your note
     * and tags, then the context. Nothing here may change how the parts are laid out: NoteMerge reads them back.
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
        pictureAlt: String = "",
    ): String {
        fun named(body: String) = if (chapter == null) body else body.replaceFirst("[↗](", "[$chapter ↗](")
        val id = marker(h)
        val tags = tagText(h)
        val note = noteText(h.note)
        // A note with no highlighted words, such as one written while a song plays: one list item, id at its end.
        if (h.text.isBlank() && !(h.picture && h.pictures.isNotEmpty())) {
            val line = note.replace(Regex("\\s*\\n\\s*"), " ").trim()
            return (if (timedNote) "- [$place]($link)" + (if (line.isEmpty()) "" else " $line") else "- $line") + tags + " " + id
        }
        val alone = h.picture && h.pictures.isNotEmpty()
        // A picture alone: the picture stands where the quote's words go.
        val head = named(
            settings.highlightFormat
                .replace("{text}", if (alone) Highlights.picturesMarkdown(h.pictures, pictureAlt) else styled(h, settings))
                .replace("{time}", place)
                .replace("{link}", if (alone) pictureLink else link)
        ).trimEnd()
        val parts = ArrayList<String>()
        // Tags with no note go on the quote's last line, never on a picture's line.
        parts += if (note.isEmpty()) head + tags else head
        // The pictures the highlight goes around, under the quote.
        if (!alone && pictures.isNotEmpty()) parts += Highlights.picturesMarkdown(pictures, pictureAlt)
        // Your note and tags right under the quote; the context after them, in its own callout,
        // so Clips and Obsidian search can tell your words from the AI's.
        if (note.isNotEmpty()) parts += note + tags
        val ctx = if (alone) "" else HighlightContext.markdown(h, all, settings.contextInNote)
        parts += if (ctx.contains(id)) ctx else listOf(ctx, id).filter { it.isNotEmpty() }.joinToString("\n\n")
        return parts.joinToString("\n\n")
    }

    /** The highlights in order, the AI overview above them, then the saved words under a Vocabulary heading. */
    fun highlightsMarkdown(itemId: String, highlights: List<Highlight>, settings: AppSettings, words: List<VocabWord>, entry: (Highlight) -> String): String {
        val marks = highlights.sortedBy { it.startSec }.joinToString("\n\n") { entry(it) }
            .let { m -> HighlightContext.overviewMarkdown(itemId, highlights, settings.contextInNote).let { o -> if (o.isBlank() || m.isBlank()) m else o + "\n\n" + m } }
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

    /** Ids of the properties every Obsi note carries (see [withObsi]). */
    const val OBSI_ID = "obsi:obsi_id"
    const val OBSI_TYPE = "obsi:type"
    const val OBSI_APP = "obsi:app"
    const val OBSI_COUNT = "obsi:highlights"
    const val OBSI_UPDATED = "obsi:updated"

    /** This app's short key, the first part of an obsi_id: "obsitube", "obsiread", "obsilearn". */
    fun appKey(app: ObsiApp = Brand.app): String = ObsiFolder.name(app).lowercase()

    /**
     * The id that finds an item's note again after it is renamed or moved: "obsitube:dQw4w9WgXcQ".
     * VaultIndex.noteForId looks it up.
     */
    fun obsiId(itemId: String, app: ObsiApp = Brand.app): String = appKey(app) + ":" + itemId.trim()

    /**
     * The properties every Obsi note has, so Obsidian Bases, Dataview and Clips can find and sort them:
     * obsi_id, type ("obsiread-book"), app ("ObsiRead"), highlights (how many) and updated (the day).
     * A template that already has one of these names keeps its own. [vars] may carry "obsiId" and "obsiType";
     * without them the id is [itemId] and the type is the app's thing ("obsitube-video").
     */
    fun withObsi(base: List<TemplateProperty>, vars: Map<String, String>, itemId: String, app: ObsiApp = Brand.app): List<TemplateProperty> {
        val id = vars["obsiId"]?.takeIf { it.isNotBlank() } ?: itemId
        if (id.isBlank()) return base
        val day = Template.formatDate(vars["date"].orEmpty(), "YYYY-MM-DD") ?: java.time.LocalDate.now().toString()
        val add = listOf(
            TemplateProperty(OBSI_ID, "obsi_id", obsiId(id, app), "text"),
            TemplateProperty(OBSI_TYPE, "type", vars["obsiType"]?.takeIf { it.isNotBlank() } ?: (appKey(app) + "-" + app.noun), "text"),
            TemplateProperty(OBSI_APP, "app", app.title, "text"),
            TemplateProperty(OBSI_COUNT, "highlights", vars["highlightCount"].orEmpty().ifBlank { "0" }, "number"),
            TemplateProperty(OBSI_UPDATED, "updated", day, "date"),
        )
        val out = base.toMutableList()
        for (a in add) if (out.none { it.name.equals(a.name, ignoreCase = true) }) out += a
        return out
    }

    /**
     * What is wrong with a highlight layout, in one sentence, or null when it is fine. Clips finds a quote by
     * its words, its place and its link, so all three must be in it ({time} only in apps with a timeline).
     */
    fun layoutProblem(format: String, timed: Boolean = Brand.app.timed): String? {
        val missing = listOfNotNull(
            "{text}".takeIf { it !in format },
            "{time}".takeIf { timed && it !in format },
            "{link}".takeIf { it !in format },
        )
        if (missing.isEmpty()) return null
        return "Add " + missing.joinToString(" and ") + ". Clips will not read this layout without it."
    }

    /** The layout a fresh install has: the one Reset puts back. */
    fun defaultLayout(timed: Boolean = Brand.app.timed): String = if (timed) "> {text}\n> [{time}]({link})" else "> {text} [↗]({link})"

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
        val props = withObsi(withAutos(template.properties, settings.autoTags, settings.autoProps), vars, fallbackName).map { p ->
            val rendered = valueOverrides[p.id] ?: Template.render(p.value, vars)
            // Tags the way Obsidian reads them: "my tag" is "my-tag", the same in the note and its properties.
            val raw = if (p.name.equals("tags", ignoreCase = true)) splitList(rendered).map(::tagSlug).filter { it.isNotEmpty() }.distinct().joinToString(",") else rendered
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
