package app.obsi.core.data

/**
 * Where a new voice starts in a transcript. [word] is its first word (the mark itself when it has one, like
 * ">>"), [speaker] the name the captions give ("John" from "JOHN:"), and [mark] the characters the reader draws
 * as the speaker mark. A turn with an empty [mark] has nothing to draw: the opening voice, before the first mark.
 */
data class Turn(val word: Int, val speaker: String? = null, val mark: IntRange = IntRange.EMPTY)

/**
 * Speaker changes in captions and subtitles. A turn starts at:
 * - ">>", YouTube's mark for a new voice (also in course captions),
 * - a dialogue dash at the start of a line or after a full stop ("- Hi. - Hello."), two people in one subtitle,
 * - a name the subtitles give for the hard of hearing: "JOHN:", "[John]", "(MARY)", "DR. SMITH:".
 *
 * Names a person gives a voice are kept per item as a small map (see [SpeakerNames]):
 * - "v0" and "v1": the two voices when the captions name nobody. Turns take them in turn, so one name covers
 *   every turn of that voice in a two-person talk.
 * - "n:john": a voice the captions named.
 * - "w123": one turn only, by its first word, which never moves.
 *
 * Nothing here asks AI. It all reads the caption text.
 */
object TranscriptTurns {

    /** One mark: how many tokens it takes, the name it gives, and [dash] when it is a dash stuck to a word ("-Hello"). */
    class Found(val take: Int, val speaker: String?, val dash: Boolean = false)

    /** The turn marks in one caption's tokens. [starts] a turn begins here; [mark] the token is part of a mark. */
    class Marks(val starts: BooleanArray, val speaker: Array<String?>, val mark: BooleanArray, val dash: BooleanArray)

    /** Who speaks a turn: its voice key, the name it has (yours or the captions'), and how it is labelled. */
    data class Who(val voice: String, val name: String?, val label: String)

    private val dashes = setOf("-", "\u2013", "\u2014")

    /** Words that look like a name in a tag but are sounds: [LAUGHS], (music), [APPLAUSE]. */
    private val sounds = setOf(
        "music", "laughs", "laughing", "laughter", "applause", "sighs", "sigh", "chuckles", "chuckling", "chuckle", "gasps", "gasp",
        "groans", "groan", "screams", "screaming", "scream", "cheering", "cheers", "crying", "cries", "coughs", "coughing", "cough",
        "inaudible", "indistinct", "silence", "sniffs", "sniffles", "grunts", "grunting", "panting", "pants", "whispers", "whispering",
        "shouting", "shouts", "yells", "yelling", "exhales", "inhales", "clears", "door", "phone", "footsteps", "thunder", "wind",
        "breathing", "singing", "sings", "humming", "hums", "speaking", "foreign", "explosion", "gunshot", "gunshots", "beeping", "beeps",
        "ringing", "rings", "knocking", "knocks", "static", "crowd", "dog", "birds", "engine", "siren", "sirens", "upbeat", "dramatic",
        "soft", "tense", "ominous", "suspenseful", "gentle", "playing", "continues", "blank", "background", "noise", "sound", "sounds",
        "unintelligible", "crosstalk", "muffled", "laugh", "claps", "clapping", "intro", "outro", "outro music", "theme", "song",
        "silent", "pause", "pauses", "beep", "bleep", "bleeped", "censored", "no audio", "audio", "video", "chime", "chimes", "tone",
        "mumbles", "mumbling", "stammers", "stutters", "scoffs", "snorts", "sobs", "sobbing", "screeching", "rumbling", "whooshing",
    )

    /** All-capital words that end with ":" in speech or notes but are not speakers. */
    private val notSpeakers = setOf("OK", "TV", "US", "UK", "AM", "PM", "NOTE", "PS", "EDIT", "UPDATE", "WARNING", "BTW", "FYI", "LOL", "ETA", "FAQ", "TIP", "STEP", "PART", "TLDR")

    /** True when [tk] closes a sentence, so the next token may start a new voice. */
    fun endsSentence(tk: String): Boolean {
        val t = tk.trimEnd('"', '\'', ')', ']', '\u201D', '\u2019')
        val c = t.lastOrNull() ?: return false
        return c == '.' || c == '?' || c == '!' || c == '\u2026' || c == '\u266A'
    }

    /** "JOHN" as "John", "DR. SMITH" as "Dr. Smith". A name already in mixed case is kept. */
    fun display(name: String): String {
        val t = name.trim().trimEnd(':').trim()
        if (t != t.uppercase()) return t
        return t.lowercase().split(' ').joinToString(" ") { w ->
            w.split('-').joinToString("-") { p -> p.replaceFirstChar { it.uppercaseChar() } }
        }
    }

    /** True when every letter of [w] is a capital and it has some. */
    private fun allCaps(w: String) = w.any { it.isLetter() } && w.none { it.isLowerCase() }

    /** A word a name can be made of: letters, digits ("MAN 2"), and . ' - # in it. */
    private fun nameWord(w: String) = w.isNotEmpty() && w.all { it.isLetterOrDigit() || it == '.' || it == '\'' || it == '-' || it == '\u2019' || it == '#' } && w.any { it.isLetter() }

    /**
     * A name in a tag, "[John]" or "(MARY)", given as the words inside. [colon]: a ":" came after it, which makes
     * it a name for sure. Sounds ([LAUGHS], (music)) and lowercase notes are never names.
     */
    private fun tagName(inner: String, colon: Boolean): String? {
        val words = inner.trim().split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty() || words.size > 3) return null
        if (!words.all(::nameWord)) return null
        if (!words[0][0].isUpperCase() && !words[0][0].isDigit()) return null
        val low = inner.trim().lowercase()
        if (low in sounds || words[0].lowercase() in sounds) return null
        if (!colon && allCaps(inner) && (words.last().endsWith("ING") || words.last().endsWith("ED"))) return null
        // Title Case words each, or all capitals.
        if (!allCaps(inner) && !words.all { it[0].isUpperCase() || it[0].isDigit() }) return null
        return display(inner)
    }

    /**
     * A speaker name at [at]: a tag ("[John]", "(MARY)", "[John]:") or a label ending in ":" ("JOHN:", "DR. SMITH:").
     * [loose]: right after a ">>" or a dash, where "Gary:" in Title Case is a name too. Returns how many tokens it
     * takes and the name.
     */
    internal fun nameAt(tokens: List<String>, at: Int, loose: Boolean): Pair<Int, String>? {
        if (at !in tokens.indices) return null
        val first = tokens[at]
        if (first.startsWith("[") || first.startsWith("(")) {
            val close = if (first[0] == '[') ']' else ')'
            var j = at
            while (j < tokens.size && j < at + 4 && close !in tokens[j]) j++
            if (j >= tokens.size || close !in tokens[j]) return null
            val last = tokens[j]
            // Only marks may follow the closing bracket: "[John]:" or "[John]".
            val after = last.substringAfterLast(close)
            if (after.isNotEmpty() && after != ":") return null
            val inner = tokens.subList(at, j + 1).joinToString(" ").drop(1).substringBeforeLast(close)
            val name = tagName(inner, after == ":") ?: return null
            return (j - at + 1) to name
        }
        for (j in at until minOf(tokens.size, at + 3)) {
            val tk = tokens[j]
            val end = tk.endsWith(":") && tk.length > 1
            val word = if (end) tk.dropLast(1) else tk
            if (!nameWord(word)) return null
            if (!end) continue
            val words = tokens.subList(at, j).toList() + word
            val joined = words.joinToString(" ")
            if (joined.count { it.isLetter() } < 2) return null
            if (allCaps(joined)) {
                if (words.size == 1 && word in notSpeakers) return null
                return (j - at + 1) to display(joined)
            }
            if (loose && words.all { it[0].isUpperCase() }) return (j - at + 1) to joined
            return null
        }
        return null
    }

    /**
     * The mark at token [i], or null. [fresh] is true where a new sentence starts (a caption's start after a full
     * stop, or after a full stop in the caption): only there may a dash or a name start a voice. ">>" starts one
     * anywhere.
     */
    fun find(tokens: List<String>, i: Int, fresh: Boolean): Found? {
        val tk = tokens[i]
        if (tk.isNotEmpty() && tk.all { it == '>' }) {
            val n = nameAt(tokens, i + 1, loose = true)
            return Found(1 + (n?.first ?: 0), n?.second)
        }
        if (!fresh) return null
        if (tk in dashes) {
            val n = nameAt(tokens, i + 1, loose = true)
            return Found(1 + (n?.first ?: 0), n?.second)
        }
        if (tk.length > 1 && tk[0] == '-' && (tk[1].isLetter() || tk[1] == '[' || tk[1] == '(')) {
            // "-JOHN:" is a dash and a name in one token. "-Hello" is a dash on a word.
            val rest = listOf(tk.substring(1))
            nameAt(rest, 0, loose = true)?.let { return Found(1, it.second) }
            return Found(0, null, dash = true)
        }
        return nameAt(tokens, i, loose = false)?.let { Found(it.first, it.second) }
    }

    /** The turn marks in one caption. [freshStart]: the caption starts a new sentence. */
    fun marks(tokens: List<String>, freshStart: Boolean): Marks {
        val n = tokens.size
        val m = Marks(BooleanArray(n), arrayOfNulls(n), BooleanArray(n), BooleanArray(n))
        var i = 0
        while (i < n) {
            val fresh = if (i == 0) freshStart else endsSentence(tokens[i - 1]) || m.mark[i - 1]
            val f = find(tokens, i, fresh)
            if (f == null) { i++; continue }
            m.starts[i] = true
            m.speaker[i] = f.speaker
            if (f.dash) m.dash[i] = true
            for (k in i until minOf(n, i + f.take)) m.mark[k] = true
            i += maxOf(1, f.take)
        }
        return m
    }

    // ------------------------------------------------------------------ voices and names

    /** The voice of each turn: "n:<name>" for a voice the captions named, else "v0" and "v1" in turn. */
    fun voices(turns: List<Turn>): Array<String> {
        var unknown = 0
        return Array(turns.size) { i ->
            val sp = turns[i].speaker
            if (sp != null) "n:" + sp.lowercase() else "v" + (unknown++ % 2)
        }
    }

    /** The turn word [word] is in, or -1 before the first turn. */
    fun turnAt(turns: List<Turn>, word: Int): Int {
        var lo = 0
        var hi = turns.lastIndex
        var ans = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (turns[mid].word <= word) { ans = mid; lo = mid + 1 } else hi = mid - 1
        }
        return ans
    }

    /** The label for a voice with no name: "Speaker 1" or "Speaker 2". */
    fun unnamed(voice: String): String = when {
        voice.startsWith("v") -> "Speaker " + ((voice.drop(1).toIntOrNull() ?: 0) + 1)
        voice.startsWith("n:") -> display(voice.drop(2))
        else -> "Speaker"
    }

    /** Who speaks turn [t]: a name you gave this turn, then this voice, then the captions' own name. */
    fun who(turns: List<Turn>, voices: Array<String>, t: Int, names: Map<String, String>): Who {
        val voice = voices[t]
        val name = names["w" + turns[t].word]?.takeIf { it.isNotBlank() }
            ?: names[voice]?.takeIf { it.isNotBlank() }
            ?: turns[t].speaker
        return Who(voice, name, name ?: unnamed(voice))
    }

    /**
     * [names] with [name] given to turn [t]: to its whole voice, or only to that turn when [onlyThis]. A blank
     * name takes the name away. A voice name clears no turn names, so a turn fixed by hand stays fixed.
     */
    fun rename(names: Map<String, String>, turns: List<Turn>, t: Int, name: String, onlyThis: Boolean): Map<String, String> {
        if (t !in turns.indices) return names
        val key = if (onlyThis) "w" + turns[t].word else voices(turns)[t]
        val clean = name.replace(Regex("\\s+"), " ").trim()
        return if (clean.isEmpty()) names - key else names + (key to clean)
    }

    // ------------------------------------------------------------------ text with turns

    /**
     * The words [i0] to [i1] as text, a new line at each change of voice inside them, and "Name: " in front of
     * each part whose voice has a name. With no change of voice inside, it is [TranscriptDoc.plainText] as is.
     */
    fun text(doc: TranscriptDoc, i0: Int, i1: Int, names: Map<String, String> = emptyMap()): String {
        val turns = doc.turns
        if (turns.isEmpty() || i1 <= i0) return doc.plainText(i0, i1)
        val inside = turns.indices.filter { turns[it].word in (i0 + 1)..i1 }
        if (inside.isEmpty()) return doc.plainText(i0, i1)
        val voices = voices(turns)
        val out = ArrayList<String>()
        val bounds = listOf(i0) + inside.map { turns[it].word }
        for ((k, a) in bounds.withIndex()) {
            val b = if (k + 1 < bounds.size) bounds[k + 1] - 1 else i1
            if (b < a) continue
            val words = doc.plainText(a, b).trim()
            if (words.isEmpty()) continue
            val t = turnAt(turns, a)
            val name = if (t >= 0) who(turns, voices, t, names).name else null
            out += if (name != null) "$name: $words" else words
        }
        return out.joinToString("\n")
    }

    /**
     * The whole transcript for AI or search, one paragraph per turn, each starting with who speaks it:
     * "[Gary] ..." or "[Speaker 2] ...". With no turns, the paragraphs as they are. Ask, Knowledge and the
     * analysis read this so "who said it" is clear.
     */
    fun labelled(doc: TranscriptDoc, names: Map<String, String> = emptyMap()): String {
        if (doc.words.isEmpty()) return ""
        val turns = doc.turns
        if (turns.isEmpty()) {
            return doc.paras.mapNotNull { p ->
                if (p.firstWord !in doc.words.indices || p.lastWord !in doc.words.indices) null
                else doc.plainText(p.firstWord, p.lastWord).trim().takeIf { it.isNotEmpty() }
            }.joinToString("\n\n")
        }
        val voices = voices(turns)
        val out = ArrayList<String>()
        if (turns[0].word > 0) doc.plainText(0, turns[0].word - 1).trim().takeIf { it.isNotEmpty() }?.let { out += it }
        for (t in turns.indices) {
            val a = turns[t].word
            val b = if (t + 1 < turns.size) turns[t + 1].word - 1 else doc.words.lastIndex
            if (b < a) continue
            val words = doc.plainText(a, b).trim()
            if (words.isEmpty()) continue
            out += "[" + who(turns, voices, t, names).label + "] " + words
        }
        return out.joinToString("\n\n")
    }

    /**
     * One caption line, or the part of it one voice says: its words without the marks, its start and end, who
     * speaks it, and [turn] when a voice starts here (the opening voice too). For the vault transcript and the
     * analysis.
     */
    data class Piece(val start: Double, val end: Double, val text: String, val who: Who?, val turn: Boolean)

    /**
     * [lines] cut at each change of voice. Word numbers count the same way as [TranscriptDoc.build], so a name
     * given to one turn in the reader finds it here too. With no turn marks at all, every piece has no [Piece.who].
     */
    fun pieces(lines: List<Line>, names: Map<String, String> = emptyMap()): List<Piece> {
        class Tok(val line: Int, val text: String, val word: Int, val turn: Boolean, val speaker: String?, val mark: Boolean)
        val toks = ArrayList<Tok>()
        var word = 0
        var prevEnded = true
        lines.forEachIndexed { li, line ->
            val tokens = line.text.split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (tokens.isEmpty()) return@forEachIndexed
            val m = marks(tokens, prevEnded)
            var inTag = false
            tokens.forEachIndexed { i, tk ->
                val tag = inTag || tk.startsWith("[")
                if (tag) inTag = !tk.contains("]")
                val shown = if (m.dash[i]) tk.drop(1) else tk
                toks += Tok(li, shown, word + i, m.starts[i], m.speaker[i], m.mark[i] || tag || tk.all { it == '>' })
            }
            word += tokens.size
            prevEnded = endsSentence(tokens.last())
        }
        val turns = ArrayList<Turn>()
        if (toks.any { it.turn }) {
            val firstTurn = toks.indexOfFirst { it.turn }
            if (toks.take(firstTurn).any { !it.mark }) turns += Turn(toks[0].word)
            for (t in toks) if (t.turn) turns += Turn(t.word, t.speaker)
        }
        val voices = voices(turns)
        val out = ArrayList<Piece>()
        val sb = StringBuilder()
        var line = -1
        var speakerNow: Who? = null
        var starts = false
        fun flush() {
            val t = sb.toString().trim()
            if (t.isNotEmpty() && line >= 0) {
                out += Piece(lines[line].start, lines[line].end, t, speakerNow, starts)
                starts = false
            }
            sb.setLength(0)
        }
        for (t in toks) {
            if (t.line != line) { flush(); line = t.line }
            if (t.turn) {
                flush()
                val ti = turnAt(turns, t.word)
                speakerNow = if (ti >= 0) who(turns, voices, ti, names) else null
                starts = true
            } else if (speakerNow == null && turns.isNotEmpty() && turns[0].speaker == null && turns[0].word == toks[0].word && !t.mark) {
                // The opening voice, before the first mark.
                speakerNow = who(turns, voices, 0, names)
                starts = true
            }
            if (t.mark) continue
            if (sb.isNotEmpty()) sb.append(' ')
            sb.append(t.text)
        }
        flush()
        return out
    }

    /**
     * [lines] as they go into a vault note: one per line as before, a new one at each change of voice (marks
     * like ">>" left out), with the name when the voice has one. Lines with no turn marks come back as they are.
     */
    fun noteLines(lines: List<Line>, names: Map<String, String> = emptyMap()): List<Pair<Line, String?>> {
        val p = pieces(lines, names)
        if (p.none { it.turn }) return lines.map { it to null }
        return p.map { Line(it.start, it.end, it.text) to (if (it.turn) it.who?.name else null) }
    }

    // ------------------------------------------------------------------ name ideas

    private val capsRun = Regex("""\b([A-Z][a-z\u00C0-\u024F'\u2019.-]+(?:\s+[A-Z][a-z\u00C0-\u024F'\u2019.-]+){1,2})\b""")
    private val handle = Regex("""(?<![\w@])@([A-Za-z][A-Za-z0-9_]{2,30})""")

    /**
     * Likely names for a voice, best first, each with where it came from: the person the video is by ([author],
     * the real author when it is known), the [channel], names in the [title] and [description], names the
     * captions give ([captions]), and names already given in this app ([given]). The same person is listed once.
     */
    fun nameIdeas(
        author: String,
        channel: String,
        title: String,
        description: String,
        captions: List<String> = emptyList(),
        given: List<String> = emptyList(),
        /** More names with where they came from, after the captions' own: a film's characters, say. */
        more: List<Pair<String, String>> = emptyList(),
    ): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        fun add(name: String, from: String) {
            val n = name.replace(Regex("\\s+"), " ").trim().trim('.', ',', ':', '-', '"', '\'')
            if (n.length < 2 || n.length > 40) return
            if (out.any { it.first.equals(n, true) || RealAuthor.same(it.first, n) }) return
            out += n to from
        }
        captions.forEach { add(it, "In the captions") }
        more.forEach { (n, from) -> add(n, from) }
        if (author.isNotBlank()) add(author, "Who it is by")
        RealAuthor.fromTitle(title, channel)?.let { add(it.name, "In the title") }
        capsRun.findAll(title).map { it.groupValues[1] }.filter(RealAuthor::looksLikeName).forEach { add(it, "In the title") }
        if (channel.isNotBlank()) add(channel, "The channel")
        val desc = description.take(1500)
        capsRun.findAll(desc).map { it.groupValues[1] }.filter(RealAuthor::looksLikeName).take(6).forEach { add(it, "In the description") }
        handle.findAll(desc).map { RealAuthor.handleName(it.value) }.filter(RealAuthor::looksLikeName).take(4).forEach { add(it, "In the description") }
        given.forEach { add(it, "Named before") }
        return out
    }
}
