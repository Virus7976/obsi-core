package app.obsi.core.data

import app.obsi.core.obsidian.NoteKit

/**
 * A highlight saved "For" a note you write in Obsidian. It is a tag on the highlight, `for/My-essay`, so it goes into
 * the highlight's line in the vault note the way its other tags do (#for/My-essay), syncs with the vault and needs no
 * file of its own. On the computer, the Clips plugin reads it: Gather in that note shows these highlights first, and
 * its Writing list shows every note with highlights waiting.
 *
 * The slug is NoteKit.tagSlug of the note's name, the same rule Clips uses (src/writing.ts), so both ends agree.
 * One note at a time: saving for a new note takes the old one off.
 */
object WritingFor {
    const val PREFIX = "for/"

    /** A note's name from its vault path: "Writing/My essay.md" is "My essay". */
    fun noteName(path: String): String = path.substringAfterLast('/').removeSuffix(".md").removeSuffix(".MD")

    /** The tag that saves a highlight for the note at [path], without the #. Null when its name has no letters or numbers. */
    fun tagFor(path: String): String? {
        val slug = NoteKit.tagSlug(noteName(path)).replace('/', '-').trim('-')
        return if (slug.isEmpty()) null else PREFIX + slug
    }

    /** True when [tag] saves a highlight for a note. */
    fun isForTag(tag: String): Boolean {
        val t = tag.trim().removePrefix("#")
        return t.length > PREFIX.length && t.startsWith(PREFIX, ignoreCase = true)
    }

    /** The note tag of a highlight's [tags], or null when it is saved for none. */
    fun of(tags: List<String>): String? = tags.firstOrNull(::isForTag)?.trim()?.removePrefix("#")

    /** True when [tags] save the highlight for the note at [path]. Obsidian reads tags whatever their case. */
    fun isFor(tags: List<String>, path: String): Boolean {
        val want = tagFor(path) ?: return false
        return tags.any { isForTag(it) && it.trim().removePrefix("#").equals(want, ignoreCase = true) }
    }

    /** [tags] saved for the note at [path], in place of any note before. Unchanged when the name has no letters. */
    fun set(tags: List<String>, path: String): List<String> {
        val tag = tagFor(path) ?: return tags
        return tags.filterNot(::isForTag) + tag
    }

    /** [tags] saved for no note. */
    fun clear(tags: List<String>): List<String> = tags.filterNot(::isForTag)

    /**
     * Undo of a For change: the [current] tags with the For tag put back to [previous] (the note tag before the
     * change, from [of]; null for none). Only the For tag changes, so a tag added since the change stays.
     */
    fun restore(current: List<String>, previous: String?): List<String> =
        if (previous == null) clear(current) else clear(current) + previous

    /** The notes saved for lately, newest first, with [path] first. At most [max]. */
    fun remember(recent: List<String>, path: String, max: Int = 12): List<String> =
        (listOf(path) + recent.filterNot { it == path }).take(max)

    /**
     * What to call the note [tag] names: the name of a recent note, or of a note in the vault ([notes], paths), with
     * that slug. Else the tag made readable ("for/My-essay" is "My essay"), as when the note was renamed.
     */
    fun nameFor(tag: String, recent: List<String>, notes: List<String> = emptyList()): String {
        val want = tag.trim().removePrefix("#")
        val hit = (recent.asSequence() + notes.asSequence()).firstOrNull { tagFor(it)?.equals(want, ignoreCase = true) == true }
        return hit?.let(::noteName) ?: want.drop(PREFIX.length).replace('-', ' ')
    }

    /** The recent notes that still exist in [notes] (paths), newest first, for the top of the picker. */
    fun firstPicks(recent: List<String>, notes: Collection<String>): List<String> {
        val have = notes as? Set<String> ?: notes.toSet()
        return recent.filter { it in have }
    }
}
