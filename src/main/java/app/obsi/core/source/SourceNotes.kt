package app.obsi.core.source

import app.obsi.core.data.ClipOrigin
import app.obsi.core.data.Highlight
import app.obsi.core.data.NoteName
import app.obsi.core.data.QuoteSource
import app.obsi.core.link.Sources

/**
 * The web of notes, as text: one note per source in the vault (Obsi/Sources/The Simpsons.md, shared by
 * every Obsi app), listing each quote from it with a link back to the highlight in its own note. A
 * highlight's note links to the source note. So two highlights from the same person in two different
 * videos or books meet in Obsidian's graph through that note.
 *
 * Only adds: a line once, never twice, and nothing you wrote in a source note is changed or taken out.
 * Pure text, so it is tested without a phone. [SourceFinder] reads and writes the files.
 */
object SourceNotes {
    /** Where the source notes go, under the one Obsi folder. Set by [SourceFinder] from the settings. */
    @Volatile var folder: String = "Obsi/Sources"

    /** A source's file name, without .md: no character a file name or a link cannot hold. */
    fun fileName(name: String): String =
        // Taken out, not made spaces, so a source note keeps the name older versions gave it ("AC/DC" is "ACDC").
        // The shared cut keeps an emoji or a Chinese name whole and under the storage limit.
        NoteName.safe(name.replace(Regex("""[\\/:*?"<>|#^\[\]]"""), ""), maxBytes = 200, maxChars = 80).ifEmpty { "Source" }

    private fun alias(s: String) = s.replace("|", "/").replace("[", "(").replace("]", ")").replace(Regex("""\s+"""), " ").trim()

    /** A link to the source's note: [[Obsi/Sources/The Simpsons|The Simpsons]]. */
    fun noteLink(src: QuoteSource, folder: String = this.folder): String =
        "[[" + folder.trim('/') + "/" + fileName(src.name) + "|" + alias(src.name) + "]]"

    /** Where it can be heard or read: the original video at the second, else the Wikiquote page. "" for none. */
    fun whereLink(src: QuoteSource): String = when {
        // A film or show: "S4 E7 · 31:12 · [▶ Scene](…) · [Reel](obsidian://reel?…)".
        src.onScreen -> listOfNotNull(
            src.screenPlace.ifBlank { null },
            if (src.videoId.isNotBlank()) "[▶ Scene](" + src.videoUrl + ")" else null,
            "[Reel](" + app.obsi.core.link.ReelLink.build(vault = vault, tmdbId = src.tmdbId, tv = src.tv, title = src.name, year = src.year, tab = app.obsi.core.link.ReelLink.TAB_QUOTES) + ")",
        ).joinToString(" · ")
        // A film or show Wikiquote named: its scene when found, its page, and Reel by name.
        src.screenWork -> listOfNotNull(
            when {
                src.videoId.isNotBlank() -> "[▶ " + (if (src.at >= 0) Sources.time(src.at) else "Watch") + "](" + src.videoUrl + ")"
                src.wikiquote.isNotBlank() -> "[Wikiquote](" + src.wikiquote + ")"
                else -> null
            },
            "[Reel](" + app.obsi.core.link.ReelLink.build(vault = vault, title = src.name, year = src.year, tab = app.obsi.core.link.ReelLink.TAB_QUOTES) + ")",
        ).joinToString(" · ")
        src.videoId.isNotBlank() -> "[▶ " + (if (src.at >= 0) Sources.time(src.at) else "Watch") + "](" + src.videoUrl + ")"
        src.wikiquote.isNotBlank() -> "[Wikiquote](" + src.wikiquote + ")"
        else -> ""
    }

    /** The vault's name, for Reel links. Set by the app with the folder. */
    @Volatile var vault: String = ""

    /** The lines said around a film's or show's line, as they go under its source in a note: "*…line…*". "" for none. */
    fun aroundLines(h: Highlight): String {
        val src = h.source?.takeIf { it.certain && it.onScreen && it.around.isNotEmpty() } ?: return ""
        return src.around.joinToString(" / ") { it.replace("*", "").replace("|", "/").trim() }.let { "*$it*" }
    }

    /**
     * The source as it goes into a highlight's context in its own note: "[[…|The Simpsons]] · [▶ 1:23](…)".
     * "" when the highlight has no source sure enough to write as fact.
     */
    fun inContext(h: Highlight, folder: String = this.folder): String {
        val src = h.source?.takeIf { it.certain && it.name.isNotBlank() } ?: return ""
        val where = whereLink(src)
        return noteLink(src, folder) + if (where.isEmpty()) "" else " · $where"
    }

    /**
     * The full video a highlight was cut from, as it goes into its note: "[Full interview, 1:02:14](https://youtu.be/ID?t=3734)
     * · *Channel*", with "(close match)" when the words only nearly line up. "" when it has none.
     */
    fun fullVideo(h: Highlight): String {
        val o = h.origin?.takeIf { it.videoId.isNotBlank() && it.status != ClipOrigin.NONE } ?: return ""
        val title = alias(o.title.ifBlank { "Full video" }).let { if (it.length > 120) it.take(119).trimEnd() + "…" else it }
        val channel = o.channel.replace("*", "").replace(Regex("""\s+"""), " ").trim()
        return "[" + title + ", " + Sources.time(o.t) + "](" + o.url + ")" +
            (if (channel.isNotEmpty()) " · *$channel*" else "") + (if (o.confirmed) "" else " (close match)")
    }

    /** The clip the highlight was made in, at its second: "[Compilation, 4:21](https://youtu.be/COMP?t=261)". "" when not known. */
    fun via(h: Highlight): String {
        val o = h.origin?.takeIf { it.viaId.isNotBlank() && it.videoId.isNotBlank() } ?: return ""
        val title = alias(o.viaTitle.ifBlank { "Clip" }).let { if (it.length > 120) it.take(119).trimEnd() + "…" else it }
        return "[" + title + ", " + Sources.time(h.startSec) + "](" + ClipOrigin.link(o.viaId, h.startSec) + ")"
    }

    /**
     * A sure full video as a source of its own, so its note (Obsi/Sources/<its title>.md) lists the clips cut from it
     * in every compilation, each linking back to the highlight. Null for a close match or one with no title yet.
     */
    fun originSource(h: Highlight): QuoteSource? {
        val o = h.origin?.takeIf { it.confirmed && it.videoId.isNotBlank() && it.title.isNotBlank() } ?: return null
        return QuoteSource(o.title, "video", 90, "full-video", o.videoId, o.t, o.title)
    }

    /** The mark that finds a highlight's line in a source note. */
    fun marker(h: Highlight): String = "q-" + h.id.lowercase().filter { it.isLetterOrDigit() }.take(16)

    /** One quote's line in a source note: what it is, and where it came from. */
    data class Entry(
        val marker: String,
        val quote: String,
        /** The highlight's own note in the vault, like "Obsi/ObsiTube/Some video.md". "" before it is saved. */
        val notePath: String,
        /** The highlight's block id in that note, like "hl-abc123". */
        val blockId: String,
        val itemTitle: String,
    )

    /** The line: the quote, the highlight it came from (a link once its note exists), and where it is said. */
    fun line(e: Entry, src: QuoteSource, withLink: Boolean = true): String {
        val words = e.quote.replace(Regex("""\s+"""), " ").trim().let { if (it.length > 300) it.take(299).trimEnd() + "…" else it }
        val title = alias(e.itemTitle.ifBlank { "A highlight" })
        val from = if (withLink && e.notePath.isNotBlank()) "[[" + e.notePath.removeSuffix(".md") + "#^" + e.blockId + "|" + title + "]]" else title
        val where = if (src.videoId.isNotBlank() && src.at >= 0) " · " + whereLink(src) else ""
        return "- \u201C$words\u201D · $from$where ^${e.marker}"
    }

    private fun yamlText(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    /** The base address of the original video, for the note's links. */
    private fun videoBase(src: QuoteSource) = if (src.videoId.isBlank()) "" else "https://www.youtube.com/watch?v=${src.videoId}"

    /** A new source note, with no quotes yet. */
    fun newNote(src: QuoteSource): String = buildString {
        append("---\n")
        append("type: obsi-source\n")
        if (src.kind.isNotBlank()) append("kind: ").append(src.kind).append('\n')
        if (src.wikiquote.isNotBlank()) append("wikiquote: ").append(yamlText(src.wikiquote)).append('\n')
        val base = videoBase(src)
        if (base.isNotBlank()) append("links:\n  - ").append(yamlText(base)).append('\n') else append("links:\n")
        append("tags:\n  - obsi-source\n")
        append("---\n\n")
        append("## Quotes\n\n")
    }

    private val entryEnd = Regex("""\s\^q-[a-z0-9]+\s*$""")

    /**
     * [existing] (null when there is no note yet) with [e]'s line in it. A line already there stays as it is,
     * except that a line written before the highlight's note existed gets its link. A video or Wikiquote page
     * the note does not name yet goes into its properties. Null when nothing changes.
     */
    fun add(existing: String?, src: QuoteSource, e: Entry): String? {
        val text = (existing ?: newNote(src)).replace("\r\n", "\n")
        val lines = text.split("\n").toMutableList()
        val mark = " ^${e.marker}"
        val at = lines.indexOfFirst { it.trimEnd().endsWith(mark) }
        if (at >= 0) {
            if (e.notePath.isNotBlank() && lines[at] == line(e, src, withLink = false)) lines[at] = line(e, src, withLink = true)
        } else {
            val ln = line(e, src)
            val last = lines.indexOfLast { entryEnd.containsMatchIn(it) }
            val head = lines.indexOfFirst { it.trim().equals("## Quotes", true) }
            when {
                last >= 0 -> lines.add(last + 1, ln)
                head >= 0 -> {
                    // Right after the heading and one blank line, before anything you wrote there.
                    if (head + 1 < lines.size && lines[head + 1].isBlank()) lines.add(head + 2, ln)
                    else { lines.add(head + 1, ""); lines.add(head + 2, ln) }
                    if (head + 3 < lines.size && lines[head + 3].isNotBlank()) lines.add(head + 3, "")
                }
                else -> {
                    while (lines.isNotEmpty() && lines.last().isBlank()) lines.removeAt(lines.lastIndex)
                    lines += listOf("", "## Quotes", "", ln)
                }
            }
        }
        var out = lines.joinToString("\n")
        if (!out.endsWith("\n")) out += "\n"
        out = withProperty(out, "wikiquote", src.wikiquote, list = false)
        out = withProperty(out, "links", videoBase(src), list = true)
        return if (existing != null && out == existing.replace("\r\n", "\n")) null else out
    }

    /**
     * [existing] without [e]'s line, for a source you said is not right. Only a line exactly as the app
     * wrote it is taken out: one you changed stays. Null when nothing changes.
     */
    fun drop(existing: String, src: QuoteSource, e: Entry): String? {
        val lines = existing.replace("\r\n", "\n").split("\n")
        val mine = setOf(line(e, src, true), line(e, src, false))
        if (lines.none { it in mine }) return null
        return lines.filter { it !in mine }.joinToString("\n")
    }

    /**
     * Adds [value] to property [key] in the frontmatter when the properties do not hold it yet: as a
     * list item when [list], else only when the property is missing or empty. A note with no frontmatter is left.
     */
    internal fun withProperty(text: String, key: String, value: String, list: Boolean): String {
        if (value.isBlank() || !text.startsWith("---\n")) return text
        val end = text.indexOf("\n---", 4)
        if (end < 0) return text
        val fm = text.substring(4, end).split("\n").toMutableList()
        // Already a property: a quote line below with the same video at a second does not count.
        if (fm.any { it.contains(value) }) return text
        val at = fm.indexOfFirst { Regex("""^${Regex.escape(key)}\s*:""").containsMatchIn(it) }
        if (list) {
            if (at < 0) fm += listOf("$key:", "  - ${yamlText(value)}")
            else {
                val inline = fm[at].substringAfter(':').trim()
                if (inline.isNotEmpty() && inline != "[]") return text
                if (inline == "[]") fm[at] = "$key:"
                var k = at + 1
                while (k < fm.size && fm[k].trimStart().startsWith("-")) k++
                fm.add(k, "  - ${yamlText(value)}")
            }
        } else {
            if (at < 0) fm += "$key: ${yamlText(value)}"
            else if (fm[at].substringAfter(':').trim().trim('"').isEmpty()) fm[at] = "$key: ${yamlText(value)}"
            else return text
        }
        return "---\n" + fm.joinToString("\n") + text.substring(end)
    }
}
