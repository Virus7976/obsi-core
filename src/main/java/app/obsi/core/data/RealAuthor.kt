package app.obsi.core.data

import android.content.Context

/**
 * Who really made a video, when the channel that put it up is not them. A clip channel posts a talk by
 * someone else; a fan posts a song; a podcast posts a guest. The channel name is then the wrong author.
 *
 * Every rule here reads only the text YouTube gives: the title, the description and the channel name.
 * No AI and no network. The app adds two more steps on top: a look for the first upload of the same
 * video, and AI as a backup (see [app.obsi.core.ai.AuthorAi]).
 *
 * [Guess.sure] is how sure a rule is, 0 to 100. A guess under [ENOUGH] is not used.
 */
object RealAuthor {
    /** A guess this sure is used. */
    const val ENOUGH = 60

    /** Where an author came from. The id is kept with the video; the label is shown. */
    enum class From(val id: String, val label: String) {
        Channel("channel", "the channel"),
        Music("music", "YouTube's song details"),
        Original("original", "the original video"),
        Credit("credit", "the description"),
        Title("title", "the title"),
        Lookup("lookup", "the first upload of this video"),
        Ai("ai", "AI"),
        Rule("rule", "your rule for this channel"),
        You("you", "you");

        companion object {
            fun of(id: String): From? = entries.firstOrNull { it.id == id }
        }
    }

    data class Guess(val name: String, val from: From, val sure: Int, val originalId: String = "")

    // ---------- music ----------

    /**
     * YouTube's own song details. An "Artist - Topic" channel is the artist. A description that starts
     * "Provided to YouTube by" has "Song · Artist · Artist" on its next text line.
     */
    fun fromMusic(description: String, channel: String): Guess? {
        Regex("""^(.+?)\s+-\s+Topic$""").find(channel.trim())?.let { return Guess(it.groupValues[1].trim(), From.Music, 95) }
        val lines = description.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val at = lines.indexOfFirst { it.startsWith("Provided to YouTube by", ignoreCase = true) }
        if (at < 0) return null
        val song = lines.getOrNull(at + 1) ?: return null
        val parts = song.split('·').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size < 2) return null
        return Guess(parts.drop(1).joinToString(", "), From.Music, 95)
    }

    // ---------- a link to the original ----------

    private val originalWords = Regex(
        """\b(original|full|source|credit|credits|watch the (?:full|whole|entire)|entire|complete|uncut|from|taken from|clip from|via|courtesy)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val ytLink = Regex("""(?:youtube\.com/(?:watch\?(?:[^\s]*&)?v=|live/|shorts/|embed/)|youtu\.be/)([A-Za-z0-9_-]{11})""")

    /**
     * Ids of videos the description names as the original: a YouTube link on a line that says
     * "original", "full video", "source", "credit" and so on. A bare link with no such word is not
     * taken, because most descriptions link to other videos of the same channel.
     */
    fun originalIds(description: String, selfId: String): List<String> =
        description.lines().filter { originalWords.containsMatchIn(it) }
            .flatMap { line -> ytLink.findAll(line).map { it.groupValues[1] }.toList() }
            .filter { it != selfId }.distinct().take(3)

    // ---------- a credit line ----------

    private val creditLine = Regex(
        """^\W*(?:all\s+)?(?:credits?|speaker|speakers|guest|guests|source|sources|original(?:ly)?(?:\s+(?:video|talk|speech|clip|content))?(?:\s+(?:by|from))?|""" +
            """(?:video|talk|speech|lecture|sermon|interview|podcast|music|song|audio|footage|clip|content)\s+(?:by|from|of)|""" +
            """(?:full|entire|whole|complete)\s+(?:video|talk|speech|lecture|interview|podcast|episode)(?:\s+(?:by|from|of))?|""" +
            """courtesy\s+of|presented\s+by|featuring|speech\s+by|words\s+by|voice|narrated\s+by|by)""" +
            """(?:\s+(?:goes|go))?(?:\s+to)?\s*[:\-–—|]?\s+(.+)$""",
        RegexOption.IGNORE_CASE,
    )

    /** "Credit: Jordan Peterson", "Speaker - Alan Watts", "Original video by TED", "All credits go to …". */
    fun fromCredit(description: String, channel: String): Guess? {
        for (raw in description.lines().take(60)) {
            val m = creditLine.find(raw.trim()) ?: continue
            val name = nameIn(m.groupValues[1]) ?: continue
            if (same(name, channel)) continue
            return Guess(name, From.Credit, 75)
        }
        return null
    }

    // ---------- the title ----------

    private val splitters = listOf(" | ", " - ", " – ", " — ", ": ", " ~ ", " // ")

    /** Words a person's name never holds, so "How To Focus" is not a name. */
    private val notName = setOf(
        "the", "how", "why", "what", "when", "who", "where", "this", "that", "these", "those", "you", "your", "my", "our",
        "we", "i", "is", "are", "was", "be", "to", "for", "of", "in", "on", "at", "with", "and", "or", "but", "if", "not",
        "a", "an", "it", "its", "will", "can", "do", "does", "don't", "never", "always", "every", "all", "best", "most",
        "full", "official", "video", "audio", "lyrics", "lyric", "live", "interview", "podcast", "episode", "ep", "part",
        "lecture", "talk", "speech", "sermon", "clip", "clips", "highlights", "motivation", "motivational", "advice",
        "life", "love", "success", "money", "mindset", "speaker", "explained", "explains", "reveals", "shorts", "short",
        "hd", "4k", "remastered", "new", "music", "song", "trailer", "documentary", "story", "stories", "secret", "secrets",
        "truth", "power", "rules", "lessons", "tips", "steps", "ways", "reasons", "things", "minutes", "hours", "years",
        "day", "days", "watch", "listen", "must", "change", "changed", "changes", "world", "people", "man", "woman",
        "god", "jesus", "christ", "bible", "ai", "tedx", "ted", "news", "show", "channel", "official", "feat", "ft",
        "vs", "versus", "reaction", "review", "guide", "tutorial", "course", "class", "q&a", "update",
    )
    private val particles = setOf("de", "da", "di", "del", "van", "von", "der", "den", "la", "le", "bin", "al", "ibn", "y", "st.", "mc")
    private val honorifics = Regex("""^(?:dr|prof|professor|sir|dame|rev|pastor|father|fr|mr|mrs|ms|sister|brother|rabbi|imam|sheikh|saint|st)\.?\s+""", RegexOption.IGNORE_CASE)

    /**
     * True when [s] reads like a person's name: two to four words, each starting with a capital, none a
     * common title word. "Jordan Peterson", "J. K. Rowling", "Dr. Andrew Huberman", "Ludwig van Beethoven".
     */
    fun looksLikeName(s: String): Boolean {
        val t = honorifics.replace(s.trim(), "").trim()
        val words = t.split(Regex("""\s+""")).filter { it.isNotEmpty() }
        if (words.size !in 2..4) return false
        if (t.length > 40) return false
        var caps = 0
        for (w in words) {
            val low = w.lowercase().trim('.', ',', '\'', '"')
            if (low in particles) continue
            if (low in notName) return false
            if (!w[0].isUpperCase()) return false
            if (w.any { it.isDigit() }) return false
            if (!w.all { it.isLetter() || it == '.' || it == '\'' || it == '-' || it == '’' }) return false
            caps++
        }
        // ALL CAPS shouting titles ("THIS WILL CHANGE YOU") are not names.
        if (t.length > 4 && t == t.uppercase() && t.any { it.isLetter() }) return false
        return caps >= 2
    }

    /**
     * The name a title gives, when one side of "Name - Title", "Title | Name", "Title by Name",
     * "Name on Title" or "Title (Name)" is a person and not the channel.
     */
    fun fromTitle(title: String, channel: String): Guess? {
        val t = title.replace(Regex("""\s*[\[(](?:official|full|hd|4k|lyrics?|audio|video|live|remastered|subtitles?)[^\])]*[\])]""", RegexOption.IGNORE_CASE), "").trim()
        fun ok(n: String) = looksLikeName(n) && !same(n, channel)
        // "… by Name", at the end.
        Regex("""\b(?:by|with|ft\.?|feat\.?|featuring)\s+([^|:\-–—()\[\]]+)$""", RegexOption.IGNORE_CASE).find(t)?.let {
            val n = it.groupValues[1].trim(); if (ok(n)) return Guess(n, From.Title, 65)
        }
        // "… (Name)" or "… [Name]" at the end.
        Regex("""[(\[]([^()\[\]]+)[)\]]\s*$""").find(t)?.let {
            val n = it.groupValues[1].trim(); if (ok(n)) return Guess(n, From.Title, 60)
        }
        for (s in splitters) {
            val i = t.indexOf(s)
            if (i <= 0) continue
            val left = t.substring(0, i).trim()
            val right = t.substring(i + s.length).trim()
            val rightName = right.split(*splitters.toTypedArray()).first().trim()
            if (ok(left)) return Guess(left, From.Title, 65)
            if (ok(rightName)) return Guess(rightName, From.Title, 60)
            val lastName = right.split(*splitters.toTypedArray()).last().trim()
            if (lastName != rightName && ok(lastName)) return Guess(lastName, From.Title, 60)
        }
        // "Name on …", "Name explains …", "Name's advice …" at the start.
        Regex("""^((?:[A-Z][\w.'’-]*\s+){1,3}?[A-Z][\w.'’-]*)(?:'s|’s|\s+(?:on|explains|talks|speaks|shares|reveals|says|describes|answers|destroys|breaks|tells|gives|interview|interviews)\b)""").find(t)?.let {
            val n = it.groupValues[1].trim(); if (ok(n)) return Guess(n, From.Title, 60)
        }
        return null
    }

    // ---------- names ----------

    /** A name out of a credit's text: links and handles off, cut at the first comma or sentence end. */
    fun nameIn(text: String): String? {
        var s = text.replace(Regex("""https?://\S+"""), "").replace(Regex("""\s+"""), " ").trim()
        s = s.split(Regex("""\s*(?:[,;|•·]|\s-\s|\s–\s|\s—\s|\.\s|!|\?|\(|\[)\s*""")).first().trim().trim('.', ':', '-', '"', '\'')
        if (s.startsWith("@")) s = handleName(s)
        if (s.isEmpty() || s.length > 50) return null
        val words = s.split(' ')
        if (words.size > 6) return null
        if (words.size == 1 && s.length < 3) return null
        if (s.lowercase() in setOf("me", "us", "the owner", "owners", "the original owner", "the original owners", "the rightful owners", "rightful owners", "owner", "the creators", "the creator", "n/a", "none", "unknown")) return null
        if (s.lowercase().startsWith("the rightful") || s.lowercase().startsWith("respective")) return null
        return s
    }

    /** "@JordanBPeterson" → "Jordan B Peterson"; "@lexfridman" stays "lexfridman". */
    fun handleName(h: String): String {
        val s = h.removePrefix("@").trim()
        return s.replace(Regex("""(?<=[a-z])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])"""), " ").replace('_', ' ').trim()
    }

    /** True when two names are the same person: case, spaces, dots and "Official"/"VEVO" do not count. */
    fun same(a: String, b: String): Boolean {
        fun key(s: String) = s.lowercase().replace(Regex("""\b(official|vevo|tv|channel|music)\b"""), "").replace(Regex("""[^\p{L}\p{N}]"""), "")
        val x = key(a); val y = key(b)
        if (x.isEmpty() || y.isEmpty()) return false
        return x == y || (x.length >= 6 && y.contains(x)) || (y.length >= 6 && x.contains(y))
    }

    /** A channel whose name says it posts other people's work: clips, quotes, motivation, a fan page. */
    fun soundsLikeReposts(channel: String): Boolean =
        Regex("""\b(clips?|highlights?|motivat\w*|inspir\w*|wisdom|quotes?|shorts|daily|archives?|fan|fans|compilations?|best of|speeches|reuploads?|vault|library|lectures|sermons|talks|uncut|moments|mindset|success|insights?|knowledge|philosophy|podcast clips|edits?)\b""", RegexOption.IGNORE_CASE)
            .containsMatchIn(channel)

    /** The best of the text rules, or null. Music beats a credit line, which beats the title. */
    fun fromText(title: String, description: String, channel: String): Guess? =
        fromMusic(description, channel) ?: fromCredit(description, channel) ?: fromTitle(title, channel)

    /** The guess to use from [guesses]: the surest one that is sure enough. */
    fun best(guesses: List<Guess?>): Guess? = guesses.filterNotNull().filter { it.sure >= ENOUGH && it.name.isNotBlank() }.maxByOrNull { it.sure }
}

/**
 * Your rules: "every video from this channel is by this person". Set when you fix an author and tick
 * the box. Kept on this phone, by channel name.
 */
object ChannelAuthors {
    private fun prefs(c: Context) = c.getSharedPreferences("obsi_channel_authors", Context.MODE_PRIVATE)
    private fun key(channel: String) = channel.trim().lowercase()

    fun get(c: Context, channel: String): String? = channel.takeIf { it.isNotBlank() }?.let { prefs(c).getString(key(it), null) }?.takeIf { it.isNotBlank() }

    fun set(c: Context, channel: String, author: String?) {
        if (channel.isBlank()) return
        prefs(c).edit().apply { if (author.isNullOrBlank()) remove(key(channel)) else putString(key(channel), author.trim()) }.apply()
    }
}
