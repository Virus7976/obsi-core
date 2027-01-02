package app.obsi.core.source

import app.obsi.core.data.Cue
import app.obsi.core.data.QuoteSource
import app.obsi.core.data.RealAuthor
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * The plain rules behind "Find the source", with no network and no phone: how words are compared, which
 * highlights are worth a look, and how Wikiquote's answers are read. [SourceFinder] does the fetching.
 */
object SourceRules {
    // ---------- comparing words ----------

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** Wiki markup, HTML and punctuation off; lower case; one space between words. "Don't" is "dont". */
    fun norm(s: String): String = s
        .replace(Regex("""<ref[^>]*/>|<ref[^>]*>.*?</ref>""", RegexOption.DOT_MATCHES_ALL), " ")
        .replace(Regex("""<[^>]+>"""), " ")
        .replace(Regex("""\{\{[^{}]*\}\}"""), " ")
        .replace(Regex("""\[\[(?:[^|\]]*\|)?([^\]]*)\]\]"""), "$1")
        .replace(Regex("""\[https?://\S+\s([^\]]*)\]"""), "$1")
        .replace("&#039;", "'").replace("&#39;", "'").replace("&quot;", "\"").replace("&amp;", "&").replace("&nbsp;", " ")
        .lowercase()
        .replace(Regex("""['’‘`´]"""), "")
        .replace(Regex("""[^\p{L}\p{N}]+"""), " ")
        .trim()

    fun tokens(s: String): List<String> = norm(s).split(' ').filter { it.isNotEmpty() }

    /** Words too common to tell one line from another in a loose search. */
    private val plainWords = setOf(
        "the", "and", "but", "for", "with", "from", "are", "was", "were", "been", "this", "that", "these", "those", "you", "she", "they",
        "them", "your", "his", "her", "our", "their", "youre", "dont", "not", "then", "than", "does", "did", "have", "has", "had", "will",
        "would", "can", "could", "just", "what", "who", "all", "any", "one", "yeah", "hey", "got", "gonna", "get", "like", "its", "thats",
        "there", "here", "know", "want", "going", "make", "really", "because", "cause", "cuz", "about", "when", "where", "how", "why",
    )

    /** The rarest [n] words of [quote], longest first, for a loose search that survives a word heard wrong. */
    fun rareWords(quote: String, n: Int): List<String> =
        tokens(quote).filter { it.length > 2 && it !in plainWords && !it.all(Char::isDigit) }.distinct().sortedWith(compareBy({ -it.length }, { it })).take(n)

    /** How much of a quote was found ([score], 0 to 1), and where: the word number in the text it starts at. */
    data class Match(val score: Double, val at: Int)

    /** A quote this well found is the same words. */
    const val MATCH = 0.8

    /** Two words are the same, or nearly: one letter off, or one a longer form of the other (live, living). */
    internal fun near(a: String, b: String): Boolean {
        if (a == b) return true
        if (a.length < 4 || b.length < 4) return false
        if (a.startsWith(b) || b.startsWith(a)) return true
        if (kotlin.math.abs(a.length - b.length) > 1) return false
        // One letter changed, added or dropped.
        var i = 0; var j = 0; var edits = 0
        while (i < a.length && j < b.length) {
            if (a[i] == b[j]) { i++; j++; continue }
            if (++edits > 1) return false
            when {
                a.length > b.length -> i++
                b.length > a.length -> j++
                else -> { i++; j++ }
            }
        }
        return edits + (a.length - i) + (b.length - j) <= 1
    }

    /** Words of [q] found in order in [w], allowing near words. */
    private fun common(q: List<String>, w: List<String>): Int {
        val dp = IntArray(w.size + 1)
        for (x in q) {
            var prev = 0
            for (k in 1..w.size) {
                val tmp = dp[k]
                dp[k] = if (near(x, w[k - 1])) prev + 1 else maxOf(dp[k], dp[k - 1])
                prev = tmp
            }
        }
        return dp[w.size]
    }

    /** The best place of the quote words [q] in the text words [t]. Null when the quote is too short to tell. */
    fun matchTokens(q0: List<String>, t: List<String>): Match? {
        // A long highlight is told by its first 40 words.
        val q = q0.take(40)
        if (q.size < 3 || t.isEmpty()) return null
        val firsts = q.take(3)
        val span = q.size + q.size / 4 + 2
        var best: Match? = null
        for (i in t.indices) {
            if (firsts.none { near(it, t[i]) }) continue
            val w = t.subList(i, minOf(t.size, i + span))
            val score = common(q, w).toDouble() / q.size
            if (best == null || score > best.score + 1e-9) best = Match(score, i)
            if (score >= 0.999) break
        }
        return best
    }

    fun match(quote: String, text: String): Match? = matchTokens(tokens(quote), tokens(text))

    /**
     * The second at which [quote] is said in captions [cues], when it is there. A quote split over two
     * or more caption lines is found: the lines are read as one text.
     */
    fun inCaptions(quote: String, cues: List<Cue>): Double? {
        val words = ArrayList<String>()
        val cueOf = ArrayList<Int>()
        cues.forEachIndexed { i, c ->
            // "[Music]", "(laughs)", "♪" say nothing.
            for (w in tokens(c.text.replace(Regex("""\[[^\]]*]|\([^)]*\)|[♪♫]"""), " "))) { words += w; cueOf += i }
        }
        val m = matchTokens(tokens(quote), words) ?: return null
        if (m.score < MATCH) return null
        return cues[cueOf[m.at]].start
    }

    // ---------- what is worth a look ----------

    private val quoteMarks = "\"“”„«»‘’'"
    private val endCredit = Regex("""\s*(?:[—–~―]|\s-\s|^-)\s*([\p{Lu}][\p{L}.'’-]*(?:\s+(?:[\p{Lu}][\p{L}.'’-]*|de|van|von|da|of|the))*(?:\s*,\s*[^,]{2,60})?)\s*$""")

    /**
     * A name the words themselves give: "… — Steve Jobs" at the end, or a note like "Jordan Peterson said
     * this" or "quote from Marcus Aurelius". Null when there is none.
     */
    fun attribution(text: String, note: String = ""): String? {
        endCredit.find(text.trim())?.let { m ->
            val n = m.groupValues[1].substringBefore(',').trim().trimEnd('.')
            if (okName(n)) return n
        }
        val nt = note.trim()
        if (nt.isNotEmpty()) {
            Regex("""^[—–~-]?\s*([\p{Lu}][\p{L}.'’-]*(?:\s+[\p{Lu}][\p{L}.'’-]*){0,3})\s*\.?$""").find(nt)?.let { m ->
                val n = m.groupValues[1].trim(); if (okName(n)) return n
            }
            Regex("""\b(?:said by|quoted? (?:from|by)|words of|from)\s+([\p{Lu}][\p{L}.'’-]*(?:\s+[\p{Lu}][\p{L}.'’-]*){0,3})""").find(nt)?.let { m ->
                val n = m.groupValues[1].trim(); if (okName(n)) return n
            }
            Regex("""^([\p{Lu}][\p{L}.'’-]*(?:\s+[\p{Lu}][\p{L}.'’-]*){0,3})\s+(?:said|says|wrote|writes)\b""").find(nt)?.let { m ->
                val n = m.groupValues[1].trim(); if (okName(n)) return n
            }
        }
        return null
    }

    private fun okName(n: String): Boolean {
        if (n.length !in 2..60) return false
        val words = n.split(Regex("""\s+"""))
        if (words.size > 6) return false
        if (words.size == 1) return n.length >= 3 && n[0].isUpperCase() && n.drop(1).any { it.isLowerCase() }
        return RealAuthor.looksLikeName(n) || words.count { it.firstOrNull()?.isUpperCase() == true } >= 2
    }

    /** The words of a highlight to look for: no quote marks around them, no "— Name" after them. */
    fun quoteOf(text: String): String {
        var t = text.replace(Regex("""\s+"""), " ").trim()
        endCredit.find(t)?.let { m -> if (okName(m.groupValues[1].substringBefore(',').trim().trimEnd('.'))) t = t.substring(0, m.range.first).trim() }
        return t.trim { it in quoteMarks || it.isWhitespace() }
    }

    /** The highlight is set out as a quote: in quote marks, or with the name of who said it. */
    fun looksQuoted(text: String, note: String = ""): Boolean {
        val t = text.trim()
        if (t.length > 8 && t.first() in "\"“„«" && t.last() in "\"”»") return true
        return attribution(text, note) != null
    }

    private val mixedTitle = Regex(
        """\b(motivat\w*|inspir\w*|compilations?|mashups?|best quotes|quotes?|words of wisdom|life lessons|wisdom|speeches|monologues?|""" +
            """best scenes|greatest scenes|most powerful|will change your (?:life|mind)|changed my life|wake up|mindset|discipline|""" +
            """movie lines|film lines|famous lines|best lines|sound ?bites?|tribute|edit)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val timedLine = Regex("""^\s*[(\[]?\d{1,2}:\d{2}(?::\d{2})?[)\]]?\s*[-–—:|]?\s*(.+)$""")

    /**
     * True when a video likely holds many people's words, so the channel is not who said them: a
     * motivational mix, "best quotes", speeches, a tribute, or a description that names a speaker at each time.
     */
    /** Words a video title adds that are never who said something: "En vivo", "Official video", "Lyrics". */
    private val notAName = Regex(
        """^(en vivo|live|official|official (music )?video|official audio|audio|video|lyrics?|lyric video|letra|remix|acoustic|ac[uú]stico|hd|4k|1080p|full|clip|trailer|teaser|cover|karaoke|extended|version|edit|explicit|clean|remastered|visuali[sz]er)$""",
        RegexOption.IGNORE_CASE,
    )

    /** False for a name that is only title filler, like "En Vivo" or "Official Video", or too short to mean anyone. */
    /**
     * True when a YouTube channel is a person's own ("Jordan Peterson", "David Goggins"), so its name can be the
     * speaker. A channel that reposts speeches ("A5omic", "Motivation Hub", "Ben Lionel Scott Clips") never is.
     */
    fun personChannel(channel: String): Boolean {
        val c = channel.trim().removeSuffix(" - Topic").removeSuffix(" Official").removeSuffix(" TV").trim()
        return c.none { it.isDigit() } && !app.obsi.core.data.RealAuthor.soundsLikeReposts(c) && app.obsi.core.data.RealAuthor.looksLikeName(c)
    }

    fun realName(name: String): Boolean {
        val n = name.trim().trim('(', ')', '[', ']', '-', '|', ' ')
        return n.length >= 2 && !notAName.matches(n) && n.any { it.isLetter() }
    }

    /**
     * True when two titles are the same work: "Despacito ft. Daddy Yankee" and "Despacito (En Vivo)". A quote found
     * in another upload of the very song or talk it was heard in has no other source to show.
     */
    fun sameWork(a: String, b: String): Boolean {
        fun core(t: String) = t.lowercase().replace(Regex("""[\(\[].*?[\)\]]"""), " ")
            .replace(Regex("""\b(ft|feat|featuring)\b.*"""), " ").split(Regex("""\s+[-–|:]\s+""")).map { it.replace(Regex("""[^\p{L}\p{N} ]"""), " ").trim() }
            .filter { it.length >= 4 }
        // The work is the last part: "Artist - Song". Two talks by one person are not the same work.
        val x = core(a).lastOrNull() ?: return false
        return core(b).lastOrNull() == x
    }

    fun looksMixed(title: String, channel: String, description: String = ""): Boolean {
        if (mixedTitle.containsMatchIn(title)) return true
        if (RealAuthor.soundsLikeReposts(channel) && Regex("""\b(motivat\w*|inspir\w*|quotes?|wisdom|speeches|mindset|compilations?)\b""", RegexOption.IGNORE_CASE).containsMatchIn(channel)) return true
        // "Speakers: A, B, C" or a list of times with a name at each.
        if (Regex("""(?im)^\W*(?:speakers?|voices?|featuring|people in this video)\s*[:\-–]\s*\S+.*,""").containsMatchIn(description)) return true
        val named = description.lines().take(80).count { l ->
            val rest = timedLine.find(l)?.groupValues?.get(1)?.trim() ?: return@count false
            RealAuthor.looksLikeName(rest.split(Regex("""\s+[-–—|:]\s+|\s*[,(]""")).first().trim())
        }
        return named >= 2
    }

    /** The first [n] words of [quote], or the last [n] when [fromEnd], for an exact search. */
    fun phrase(quote: String, n: Int = 10, fromEnd: Boolean = false): String {
        val words = quote.replace(Regex("""[“”"«»„]"""), " ").split(Regex("""\s+""")).filter { it.isNotBlank() }
        val pick = if (fromEnd) words.takeLast(n) else words.take(n)
        return pick.joinToString(" ").trim { !it.isLetterOrDigit() }
    }

    // ---------- Wikiquote ----------

    /** One page that has the words. */
    data class Hit(val title: String, val snippet: String)

    /** The pages of a Wikiquote search answer, best first. */
    fun parseSearch(body: String): List<Hit> = runCatching {
        val root = json.parseToJsonElement(body).jsonObject
        val list = (root["query"] as? JsonObject)?.get("search") as? JsonArray ?: return emptyList()
        list.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val title = (o["title"] as? JsonPrimitive)?.content ?: return@mapNotNull null
            if ((o["ns"] as? JsonPrimitive)?.content?.let { it != "0" } == true) return@mapNotNull null
            Hit(title, (o["snippet"] as? JsonPrimitive)?.content.orEmpty())
        }
    }.getOrDefault(emptyList())

    /** Each page's categories, without "Category:", by title. Works with formatversion 1 and 2. */
    fun parseCategories(body: String): Map<String, List<String>> = runCatching {
        val root = json.parseToJsonElement(body).jsonObject
        val pages = (root["query"] as? JsonObject)?.get("pages") ?: return emptyMap()
        val list = when (pages) {
            is JsonArray -> pages.mapNotNull { it as? JsonObject }
            is JsonObject -> pages.values.mapNotNull { it as? JsonObject }
            else -> emptyList()
        }
        list.mapNotNull { p ->
            val title = (p["title"] as? JsonPrimitive)?.content ?: return@mapNotNull null
            val cats = (p["categories"] as? JsonArray).orEmpty().mapNotNull { c -> ((c as? JsonObject)?.get("title") as? JsonPrimitive)?.content?.removePrefix("Category:") }
            title to cats
        }.toMap()
    }.getOrDefault(emptyMap())

    /** A page's wiki text from an action=parse answer, or null. */
    fun parseWikitext(body: String): String? = runCatching {
        val p = json.parseToJsonElement(body).jsonObject["parse"] as? JsonObject ?: return null
        when (val w = p["wikitext"]) {
            is JsonPrimitive -> w.content
            is JsonObject -> (w["*"] as? JsonPrimitive)?.content
            else -> null
        }
    }.getOrNull()

    /** What a page is about: person, show, film, book, song, speech, or "theme" for a page of many people's quotes on one topic. */
    fun kindOf(title: String, cats: List<String>): String {
        val t = title.lowercase()
        when {
            Regex("""\((?:\d{4} )?(?:\w+ )?film\)""").containsMatchIn(t) -> return "film"
            Regex("""\((?:\w+ )?(?:tv series|tv show|television series|miniseries|web series|season \d+)\)|/season \d+|/series \d+""").containsMatchIn(t) -> return "show"
            Regex("""\((?:\w+ )?(?:novel|book|play|poem|novella)\)""").containsMatchIn(t) -> return "book"
            Regex("""\((?:\w+ )?(?:song|album)\)""").containsMatchIn(t) -> return "song"
        }
        val c = cats.map { it.lowercase() }
        fun any(r: String) = c.any { Regex(r).containsMatchIn(it) }
        return when {
            any("""\b(?:births|deaths)$|^living people$|^people from|^\d+(?:st|nd|rd|th)-century """) -> "person"
            any("""\bfilms?\b""") -> "film"
            any("""television|\btv series\b|sitcoms|\bseasons$|animated series|\bepisodes\b|web series""") -> "show"
            any("""\bsongs\b|\balbums\b|\bsingles\b""") -> "song"
            any("""\bspeeches\b""") -> "speech"
            any("""\bnovels\b|\bbooks\b|\bplays\b|\bpoems\b|short stories|\bvideo games\b|\bcomics\b""") -> "book"
            any("""^days$|^months$|^themes|proverbs|^lists|^years|misquotations|last words""") -> "theme"
            RealAuthor.looksLikeName(nameOf(title)) -> "person"
            else -> "theme"
        }
    }

    /** "The Simpsons/Season 11" is The Simpsons; "Fight Club (film)" is Fight Club. */
    fun nameOf(title: String): String =
        title.substringBefore('/').replace(Regex("""\s*\([^)]*\)\s*$"""), "").trim()

    /** The page's address on Wikiquote. */
    fun pageUrl(title: String): String =
        "https://en.wikiquote.org/wiki/" + java.net.URLEncoder.encode(title.replace(' ', '_'), "UTF-8")
            .replace("%2F", "/").replace("%28", "(").replace("%29", ")").replace("%2C", ",").replace("%27", "'").replace("%3A", ":")

    /** The line of [wikitext] the quote is on, or -1. */
    fun lineOf(wikitext: String, quote: String): Int {
        val q = tokens(quote)
        if (q.size < 3) return -1
        val firsts = q.take(3)
        var best = -1
        var bestScore = 0.0
        wikitext.lines().forEachIndexed { i, l ->
            if (l.length < 12) return@forEachIndexed
            val t = tokens(l)
            if (t.none { w -> firsts.any { near(it, w) } }) return@forEachIndexed
            // A short line can hold only part of a long highlight: the share of the line's own words found counts too.
            val m = matchTokens(q, t) ?: return@forEachIndexed
            val score = maxOf(m.score, if (t.size >= 6 && q.size > t.size) matchTokens(t, q)?.score?.times(0.95) ?: 0.0 else 0.0)
            if (score > bestScore) { bestScore = score; best = i }
        }
        return if (bestScore >= MATCH) best else -1
    }

    /** The heading [line] sits under, without its = marks. "" before the first heading. */
    fun sectionOf(wikitext: String, line: Int): String {
        val lines = wikitext.lines()
        for (i in minOf(line, lines.size - 1) downTo 0) {
            val m = Regex("""^\s*(=+)\s*(.*?)\s*\1\s*$""").find(lines[i]) ?: continue
            return norm(m.groupValues[2])
        }
        return ""
    }

    /** Quotes in this part are not the page's own: about them, or said by someone else. */
    fun notTheirs(section: String): Boolean =
        Regex("""\b(about|misattributed|misattribution|misquot\w*|disputed|wrongly)\b""").containsMatchIn(section)

    /** Quotes in this part are only said to be theirs. */
    fun weak(section: String): Boolean = Regex("""\b(attributed|unsourced|apocryphal)\b""").containsMatchIn(section)

    /**
     * Who said the quote at [line] of a page of many people's quotes: the line under it, like
     * "**[[Steve Jobs]] in: Commencement address…". Null when there is no such line.
     */
    fun creditUnder(wikitext: String, line: Int): String? {
        val lines = wikitext.lines()
        for (k in line + 1..minOf(lines.size - 1, line + 3)) {
            val l = lines[k].trim()
            if (l.isEmpty()) continue
            if (!(l.startsWith("**") || l.startsWith("*:") || l.startsWith(":") || l.startsWith("~"))) {
                if (l.startsWith("*")) return null else continue
            }
            val body = l.trimStart('*', ':', '~', ' ', '-', '—', '–')
            val link = Regex("""\[\[(?:w:|wikipedia:)?([^|\]]+)(?:\|([^\]]+))?\]\]""").find(body)
            val name = if (link != null && link.range.first < 4) (link.groupValues[2].ifBlank { link.groupValues[1] })
            else body.replace(Regex("""'{2,}"""), "").replace(Regex("""\[\[(?:[^|\]]*\|)?([^\]]*)\]\]"""), "$1")
                .split(Regex(""",| in:|\(|;| - """)).first()
            val n = name.trim().trim('.', ',', '\'', '"')
            return n.takeIf { it.length in 2..60 && it[0].isUpperCase() }
        }
        return null
    }

    // ---------- the AI's guess ----------

    /** AI's answer, as a guess: never surer than 60, so it always shows as "Maybe". */
    fun parseAi(reply: String): QuoteSource? = runCatching {
        val body = Regex("""\{[\s\S]*\}""").find(reply)?.value ?: return null
        val o = json.parseToJsonElement(body).jsonObject
        val name = (o["source"] as? JsonPrimitive)?.content?.trim().orEmpty()
        if (name.isBlank() || name.length > 80 || name.equals("unknown", true)) return null
        val kind = (o["kind"] as? JsonPrimitive)?.content?.trim()?.lowercase().orEmpty().takeIf { it in QuoteSource.Kinds }.orEmpty()
        val sure = (o["sure"] as? JsonPrimitive)?.content?.toDoubleOrNull()?.toInt() ?: 0
        if (sure < 30) return null
        QuoteSource(name, kind, sure.coerceAtMost(60), "ai")
    }.getOrNull()

    // ---------- choosing ----------

    /** One page as a possible source. */
    data class Page(val title: String, val kind: String)

    /**
     * Which pages to try, in order: a person's or a work's own page before a page of many people's
     * quotes; one whose name matches [hint] (a name the words give) first; [rejected] names never.
     */
    fun order(hits: List<Hit>, cats: Map<String, List<String>>, hint: String?, rejected: Set<String>): List<Page> {
        val pages = hits.map { Page(it.title, kindOf(it.title, cats[it.title].orEmpty())) }
            .filter { p -> rejected.none { RealAuthor.same(it, nameOf(p.title)) } }
        val own = pages.filter { it.kind != "theme" }
        val themes = pages.filter { it.kind == "theme" }
        val hinted = if (hint == null) emptyList() else own.filter { RealAuthor.same(nameOf(it.title), hint) }
        return (hinted + own + themes).distinct()
    }
}
