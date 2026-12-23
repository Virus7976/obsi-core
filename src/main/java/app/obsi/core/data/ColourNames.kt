package app.obsi.core.data

import app.obsi.core.ai.ColourCoach

/**
 * Your own word for each highlight colour ("idea" for Yellow, "disagree" for Red), kept in
 * [AppSettings.colourNames]. A colour you never named keeps the colour guide's job (Point, Peril, ...).
 *
 * Notes in the vault never change for it: a highlight line keeps its coloured circle, so old notes and
 * other apps read them as before. The words go into one key note beside them instead (see [key]).
 */
object ColourNames {
    /** The longest word a colour can have. */
    const val MAX = 24

    /** The colour guide's job for colour [i], like "Point". Empty for a colour with no job. */
    fun job(i: Int): String = ColourCoach.jobs.getOrNull(i)?.word.orEmpty()

    /** A name made safe for a menu and for Markdown: one line, no marks Obsidian reads, at most [MAX] letters. */
    fun clean(s: String): String = s
        .replace(Regex("""[\r\n\t=#|\[\]^]"""), " ")
        .replace(Regex("""\s+"""), " ")
        .trim()
        .take(MAX)
        .trim()

    /** Your own word for colour [i], or null when you did not name it. */
    fun own(names: List<String>, i: Int): String? = names.getOrNull(i)?.let(::clean)?.takeIf { it.isNotEmpty() }

    /** The word shown for colour [i]: yours, else the guide's job. */
    fun word(names: List<String>, i: Int): String = own(names, i) ?: job(i)

    /** "Yellow · Idea": the colour and its word. Only the colour when the word is empty or the same. */
    fun label(names: List<String>, i: Int): String {
        val c = HighlightColors.getOrNull(i)?.name ?: return ""
        val w = word(names, i)
        return if (w.isEmpty() || w.equals(c, ignoreCase = true)) c else "$c · $w"
    }

    /**
     * The list with colour [i] named [word]. A blank word, or the guide's own job, takes your name away, so the
     * list only holds words you chose. Trailing blanks are dropped.
     */
    fun set(names: List<String>, i: Int, word: String): List<String> {
        if (i !in HighlightColors.indices) return names
        val out = MutableList(maxOf(names.size, i + 1)) { names.getOrElse(it) { "" } }
        val w = clean(word)
        out[i] = if (w.equals(job(i), ignoreCase = true)) "" else w
        return out.dropLastWhile { it.isBlank() }
    }

    /** True when at least one colour has a name you chose. */
    fun anyOwn(names: List<String>): Boolean = HighlightColors.indices.any { own(names, it) != null }

    /**
     * The colour whose name or word is [q], like "idea", "red" or "Peril". Null when none is. For search: a word
     * typed in a highlights search can narrow to a colour.
     */
    fun find(names: List<String>, q: String): Int? {
        val t = q.trim()
        if (t.isEmpty()) return null
        return HighlightColors.indices.firstOrNull { word(names, it).equals(t, true) }
            ?: HighlightColors.indices.firstOrNull { HighlightColors[it].name.equals(t, true) }
    }

    /**
     * The key note that goes into the app's vault folder: each colour's circle (as in your highlights), its name
     * and its word. [type] is the note's frontmatter type, like "obsiread-colours"; [app] says who keeps it.
     */
    fun key(names: List<String>, type: String, app: String): String = buildString {
        append("---\n")
        append("type: ").append(type).append('\n')
        append("---\n\n")
        append("# Highlight colours\n\n")
        append("What each colour means in your highlights. ").append(app).append(" keeps this note up to date: change the words in its colour guide.\n\n")
        HighlightColors.forEachIndexed { i, c ->
            append("- ").append(c.emoji).append(' ').append(c.name)
            val w = word(names, i)
            if (w.isNotEmpty()) append(": ").append(w)
            append('\n')
        }
    }
}
