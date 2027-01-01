package app.obsi.core.source

import android.content.Context
import app.obsi.core.ObsiHost
import app.obsi.core.data.Cue
import app.obsi.core.data.QuoteSource
import app.obsi.core.data.Transcripts
import app.obsi.core.data.VideoHit
import app.obsi.core.movie.Movies
import app.obsi.core.movie.SubtitleSources
import app.obsi.core.movie.Tmdb
import app.obsi.core.movie.Wyzie
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Lines from films and shows: finds the film, or the show's episode, that a line you highlighted is from, and the
 * minute it is said, by reading the film's own subtitles. Then it looks on YouTube for the longer scene, so you can
 * watch it uncut, and the line links to the film in Reel.
 *
 * Which film or show: the one [SourceFinder] already named (Wikiquote or a guess), else the one the clip's title
 * names ("Thragg vs Mark | Invincible S4"), checked on TMDB. Which episode: the one the title names, else the
 * newest season first. A film or episode only counts when its subtitles hold the words. Subtitles are kept on the
 * phone, so an episode is read once. No AI.
 */
object ScreenFinder {
    /** Episodes whose subtitles one look may download for a show the clip names. Kept ones are free. */
    const val MAX_SCAN = 30
    /** The same for a show only guessed from a nickname in the title ("Oregairu"): fewer, as it may be wrong. */
    const val GUESS_SCAN = 8
    /** Films and shows one look may check in their subtitles. */
    const val MAX_WORKS = 6
    /** Lines kept before and after the words, for context. */
    private const val BEFORE = 2
    private const val AFTER = 2
    private const val DAY = 86_400_000L

    /** A film or show the words may be from. */
    data class Work(val id: Int, val title: String, val year: Int, val tv: Boolean, val guessed: Boolean = false)

    /** Where the words were found: the work, the episode (0 for a film), the second, and the lines around it. */
    data class Hit(val work: Work, val season: Int, val episode: Int, val episodeName: String, val at: Double, val around: List<String>)

    // ---------- what the words and titles say (no network) ----------

    private val noise = Regex(
        """\b(season|episode|ep|s\d{1,2}\s*e\d{1,3}|s\d{1,2}|e\d{1,3}|\d{3,4}p|4k|hd|uhd|full|official|clip|clips|scene|scenes|fight|moment|moments|""" +
            """edit|edits|amv|trailer|teaser|reaction|explained|review|recap|breakdown|compilation|best|vs|versus|the\s+end|ending|hindi|english|dub|dubbed|sub|subbed|""" +
            """part\s*\d+|pt\s*\d+|\d{1,3})\b""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * The parts of a clip's title that may name a film or show, best first: "Thragg vs Mark | Invincible Season 4"
     * gives "Invincible" and "Thragg Mark". At most four, each one to six words. Words in quotes, and pieces made
     * mostly of [quote]'s own words, are the line itself, not a name, and are left out. A long piece gives its last
     * words in capitals ("… Vito Corleone The Godfather mp4" gives "The Godfather").
     */
    fun titleParts(title: String, quote: String = ""): List<String> {
        val said = SourceRules.tokens(quote).toSet()
        val bare = title.replace(Regex("""["“”❝❞«»][^"“”❝❞«»]{8,}["“”❝❞«»]"""), " | ")
        val raw = bare.split(Regex("""\s*(?:[|/•·–—:()\[\]{}«»"“”❝❞,#]|\\|//)+\s*|\s+-\s*|\s*-\s+""")).map { p ->
            p.replace(noise, " ").replace(Regex("""\b(mp4|mkv|avi|wmv|vlc|record|\d+h\d+m\d+s)\b""", RegexOption.IGNORE_CASE), " ")
                .replace(Regex("""[^\p{L}\p{N}'&.! ]+"""), " ").replace(Regex("""\s+"""), " ").trim()
        }.filter { p ->
            val t = SourceRules.tokens(p)
            // A short piece made mostly of the line's own words is the line. A long one may end in the name, so it stays.
            p.length >= 3 && t.isNotEmpty() && (said.isEmpty() || t.size > 6 || t.count { it in said } * 2 < t.size)
        }
        val out = ArrayList<String>()
        // A piece after a bar or dash is most often the show ("… | Invincible"), so those come first.
        val ordered = if (raw.size > 1) raw.drop(1) + raw.first() else raw
        for (p in ordered) {
            val words = p.split(' ')
            if (words.size <= 6) { out += p; continue }
            // A long piece: its last run of capitalised words, at most four ("Vito Corleone The Godfather" → its end).
            val caps = words.takeLastWhile { w -> w.firstOrNull()?.isUpperCase() == true || w.lowercase() in setOf("of", "the", "and", "a") }
            if (caps.size >= 2) { out += caps.takeLast(2).joinToString(" "); if (caps.size > 2) out += caps.takeLast(minOf(4, caps.size)).joinToString(" ") }
        }
        return out.distinctBy { it.lowercase() }.take(4)
    }

    private fun norm(s: String) = s.lowercase().replace('’', '\'').replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()

    /** True when [work]'s name is in [text] as whole words, like "Invincible" in "Thragg vs Mark | Invincible S4". */
    fun named(work: String, text: String): Boolean {
        val w = norm(work).removePrefix("the ").trim()
        if (w.length < 3) return false
        // A short one-word name ("Her", "Troy", "Cars") is an everyday word: it counts only as a whole part of the
        // title on its own ("… | Her"), never inside a sentence.
        if (' ' !in w && w.length < 5)
            return text.split(Regex("""\s*(?:[|/•·–—:()\[\]{}«»"“”,#]|\s-\s)+\s*""")).any { norm(it).removePrefix("the ").trim() == w }
        return Regex("""(^| )${Regex.escape(w)}( |$)""").containsMatchIn(norm(text))
    }

    /** The season and episode a clip's title or description gives ("S4E7", "Season 4 Episode 7", "4x07"). 0 when none. */
    fun hints(text: String): Pair<Int, Int> {
        Regex("""\bs(\d{1,2})\s*[ .]?\s*e(\d{1,3})\b""", RegexOption.IGNORE_CASE).find(text)?.let { return it.groupValues[1].toInt() to it.groupValues[2].toInt() }
        Regex("""\b(\d{1,2})x(\d{2})\b""").find(text)?.let { return it.groupValues[1].toInt() to it.groupValues[2].toInt() }
        val s = Regex("""\bseason\s*(\d{1,2})\b""", RegexOption.IGNORE_CASE).find(text)?.groupValues?.get(1)?.toInt()
            ?: Regex("""\bs(\d{1,2})\b""", RegexOption.IGNORE_CASE).find(text)?.groupValues?.get(1)?.toInt() ?: 0
        val e = Regex("""\b(?:episode|ep\.?)\s*(\d{1,3})\b""", RegexOption.IGNORE_CASE).find(text)?.groupValues?.get(1)?.toInt() ?: 0
        return s to e
    }

    /**
     * The episodes to read, in order. The one the title names; then the rest of the season it names. Then each
     * season's first and last two episodes, newest season first, as famous lines are most often in a first episode
     * or a finale; then every other episode, newest first. [seasons] is season number to episode count.
     */
    fun order(seasons: List<Pair<Int, Int>>, season: Int, episode: Int, max: Int = MAX_SCAN): List<Pair<Int, Int>> {
        val real = seasons.filter { it.first > 0 && it.second > 0 }.sortedByDescending { it.first }
        val out = LinkedHashSet<Pair<Int, Int>>()
        val named = real.firstOrNull { it.first == season }
        if (named != null) {
            if (episode in 1..named.second) out += season to episode
            for (e in named.second downTo 1) out += season to e
        } else if (season == 0 && episode > 0) {
            // "Episode 7" with no season: that episode of each season, newest first.
            for ((s, n) in real) if (episode <= n) out += s to episode
        }
        for ((s, n) in real) { out += s to 1; out += s to n; if (n > 2) out += s to n - 1 }
        for ((s, n) in real) for (e in n downTo 1) out += s to e
        return out.take(max)
    }

    /** Little words that say nothing about which line it is. Left out when a line is long enough to tell without them. */
    private val small = setOf(
        "a", "an", "the", "and", "or", "but", "of", "to", "in", "on", "at", "for", "with", "by", "from", "is", "are", "was", "were", "be",
        "been", "it", "its", "this", "that", "these", "those", "i", "you", "he", "she", "we", "they", "me", "him", "her", "us", "them", "my",
        "your", "his", "our", "their", "im", "youre", "dont", "not", "no", "so", "as", "if", "then", "than", "do", "does", "did", "have", "has",
        "had", "will", "would", "can", "could", "just", "what", "who", "all", "any", "one", "oh", "uh", "um", "yeah", "hey",
    )

    /**
     * Where [quote] is said in [cues]: the cue it starts in, or null. Subtitles are a translation or a tidy copy of
     * what is said, and the clip's captions are often heard wrong ("Thrag"), so the words need not be exact.
     * A long line is matched on its telling words, in order, and needs fewer of them: 24 telling words found 60% in
     * order in one stretch never happens by chance; a short line needs 80% of all its words, as everywhere else.
     */
    fun matchCue(quote: String, cues: List<Cue>): Int? {
        val words = ArrayList<String>()
        val cueOf = ArrayList<Int>()
        cues.forEachIndexed { i, c ->
            for (w in SourceRules.tokens(c.text.replace(Regex("""\[[^\]]*]|\([^)]*\)|[♪♫]|^\s*-|\{[^}]*}"""), " "))) { words += w; cueOf += i }
        }
        if (words.isEmpty()) return null
        val all = SourceRules.tokens(quote).take(60)
        val telling = all.filter { it !in small }
        val (q, t, need) = when {
            telling.size >= 12 -> Triple(telling, words.withIndex().filter { it.value !in small }, 0.6)
            telling.size >= 6 -> Triple(telling, words.withIndex().filter { it.value !in small }, 0.7)
            else -> Triple(all, words.withIndex().toList(), SourceRules.MATCH)
        }
        if (q.size < 3 || t.isEmpty()) return null
        val tw = t.map { it.value }
        val span = q.size + q.size / 3 + 3
        val firsts = q.take(6)
        var best = -1.0
        var at = -1
        for (i in tw.indices) {
            if (firsts.none { SourceRules.near(it, tw[i]) }) continue
            val window = tw.subList(i, minOf(tw.size, i + span))
            val score = inOrder(q, window).toDouble() / q.size
            if (score > best + 1e-9) { best = score; at = i }
            if (score >= 0.999) break
        }
        if (at < 0 || best < need) return null
        // The best stretch may start early, on a word that only looks like the first one ("life" for "like"): move
        // its start on while the match stays as good, so it starts where the line does.
        fun scoreAt(i: Int) = inOrder(q, tw.subList(i, minOf(tw.size, i + span))).toDouble() / q.size
        var start = at
        while (start + 1 < tw.size && start + 1 < at + span && scoreAt(start + 1) >= best - 1e-9) start++
        return cueOf[t[start].index]
    }

    /** How many words of [q] are in [w] in the same order, allowing near words. */
    private fun inOrder(q: List<String>, w: List<String>): Int {
        val dp = IntArray(w.size + 1)
        for (x in q) {
            var prev = 0
            for (k in 1..w.size) {
                val tmp = dp[k]
                dp[k] = if (SourceRules.near(x, w[k - 1])) prev + 1 else maxOf(dp[k], dp[k - 1])
                prev = tmp
            }
        }
        return dp[w.size]
    }

    /** Where [quote] is said in [cues], with the lines around it, or null when the words are not there. */
    fun lineUp(quote: String, cues: List<Cue>): Pair<Double, List<String>>? {
        val i = matchCue(quote, cues) ?: return null
        val at = cues[i].start
        val qn = norm(quote)
        val lines = (maxOf(0, i - BEFORE)..minOf(cues.lastIndex, i + AFTER))
            .map { cues[it].text.replace('\n', ' ').replace(Regex("""\s+"""), " ").trim() }
            .filter { it.isNotEmpty() && !qn.contains(norm(it)) }
        return at to lines
    }

    // ---------- the network ----------

    private fun prefs(c: Context) = c.getSharedPreferences("obsi_screen1", Context.MODE_PRIVATE)
    private fun lang(c: Context) = runCatching { Movies.store(c).settings.value.lang }.getOrDefault("en").ifBlank { "en" }
    internal fun enc(w: Work) = "${w.id}\t${w.tv}\t${w.year}\t${w.title.replace('\t', ' ')}\t${w.guessed}"
    internal fun dec(s: String): Work? = s.split('\t').takeIf { it.size >= 4 }?.let { p ->
        p[0].toIntOrNull()?.let { Work(it, p[3], p[2].toIntOrNull() ?: 0, p[1] == "true", p.getOrNull(4) == "true") }
    }

    /** True when films and shows can be looked up: a TMDB key and a subtitle key. */
    fun ready(c: Context): Boolean = SubtitleSources.tmdbKey(c).isNotBlank() && SubtitleSources.keys(c).wyzie.isNotBlank()

    /**
     * The film or show a clip is from, by its title, checked on TMDB, or null. Kept per clip: looked up once, and
     * again after a month when nothing was found.
     */
    suspend fun workOf(c: Context, itemId: String, title: String, description: String = "", quote: String = ""): Work? = withContext(Dispatchers.IO) {
        if (title.isBlank() || !ready(c)) return@withContext null
        val p = prefs(c)
        val key = "w:$itemId"
        p.getString(key, null)?.let { kept ->
            if (kept.startsWith("none:")) {
                if ((kept.removePrefix("none:").toLongOrNull() ?: 0L) > System.currentTimeMillis() - 30 * DAY) return@withContext null
            } else return@withContext dec(kept)
        }
        val tmdb = Tmdb(SubtitleSources.tmdbKey(c))
        val text = title + " " + description.lineSequence().take(3).joinToString(" ")
        var found: Work? = null
        var guess: Work? = null
        for (part in titleParts(title, quote)) {
            val hits = runCatching { tmdb.searchAll(part) }.getOrNull() ?: return@withContext null
            val f = hits.take(5).firstOrNull { named(it.title, text) || (it.original.isNotBlank() && named(it.original, text)) }
            if (f != null) { found = Work(f.id, f.title, f.year, f.tv); break }
            // A nickname ("Oregairu", "JoJo", "GoT") finds the show on TMDB, but its name is not in the title. The top
            // hit for a part of two or more letters-only words, or one long word, is kept as a guess, checked later by
            // the subtitles holding the words.
            if (guess == null && (part.split(' ').size >= 2 || part.length >= 6)) hits.firstOrNull()?.let { guess = Work(it.id, it.title, it.year, it.tv, guessed = true) }
        }
        val out = found ?: guess
        p.edit().putString(key, out?.let { enc(it) } ?: "none:${System.currentTimeMillis()}").apply()
        out
    }

    /**
     * The film or show called [name] on TMDB, or null. [tv] prefers a show. [loose] is a hashtag ("fightclub"): the
     * name may have lost its spaces.
     */
    suspend fun workNamed(c: Context, name: String, tv: Boolean?, loose: Boolean = false): Work? = withContext(Dispatchers.IO) {
        if (name.isBlank() || !ready(c)) return@withContext null
        val p = prefs(c)
        val key = "n:" + (if (loose) "~" else "") + norm(name) + ":" + tv
        p.getString(key, null)?.let { return@withContext if (it == "none") null else dec(it) }
        val hits = runCatching { Tmdb(SubtitleSources.tmdbKey(c)).searchAll(name) }.getOrNull() ?: return@withContext null
        fun same(t: String) = if (loose) squash(t) == squash(name) else norm(t) == norm(name)
        val match = hits.take(8).filter { same(it.title) || same(it.original) }
        val f = match.firstOrNull { tv == null || it.tv == tv } ?: match.firstOrNull()
        val w = f?.let { Work(it.id, it.title, it.year, it.tv) }
        p.edit().putString(key, w?.let { enc(it) } ?: "none").apply()
        w
    }

    private fun squash(s: String) = norm(s).replace(" ", "")

    /** Hashtags that say nothing about which film: a compilation's own words. */
    private val plainTags = setOf(
        "motivation", "motivational", "inspiration", "inspirational", "mindset", "quotes", "quote", "moviequotes", "movies", "movie",
        "film", "films", "bestmovies", "cinema", "edit", "edits", "tiktok", "shorts", "short", "viral", "fyp", "foryou", "hopecore",
        "sigma", "success", "discipline", "selfimprovement", "life", "lifelessons", "wisdom", "speech", "speeches", "hardwork", "grind",
        "gym", "fitness", "love", "sad", "deep", "philosophy", "stoic", "stoicism", "anime", "animeedit", "trending", "youtube", "music",
    )

    /**
     * Hashtags in a description that may name a film or show ("#fightclub", "#KungFuPanda"), at most four.
     * Words every compilation uses (#motivation) and years are left out.
     */
    fun tagParts(description: String): List<String> =
        Regex("""#([\p{L}][\p{L}\p{N}_]{3,40})""").findAll(description).map { it.groupValues[1] }
            .filter { t -> t.lowercase() !in plainTags && !Regex("""\d{4}""").containsMatchIn(t) && !t.lowercase().endsWith("motivation") }
            // "KungFuPanda" reads better to TMDB as "Kung Fu Panda".
            .map { it.replace(Regex("""(?<=\p{Ll})(?=\p{Lu})"""), " ").replace('_', ' ') }
            .distinctBy { it.lowercase() }.take(4).toList()

    /** YouTube videos with these words whose titles may name the film: checked in their subtitles, never believed alone. */
    suspend fun sceneHits(searcher: ObsiHost, quote: String, notId: String): List<VideoHit> {
        fun ok(v: VideoHit) = v.id != notId && !SourceRules.looksMixed(v.title, v.channel)
        val exact = runCatching { searcher.findVideos("\"" + SourceRules.phrase(quote, 10) + "\"", 10) }.getOrNull().orEmpty().filter(::ok)
        if (exact.size >= 2) return exact.take(4)
        // The exact words found little: a caption heard a little wrong. The rarest words, without quotes.
        val rare = SourceRules.rareWords(quote, 6)
        val loose = if (rare.size < 3) emptyList() else runCatching { searcher.findVideos(rare.joinToString(" "), 10) }.getOrNull().orEmpty().filter(::ok)
        return (exact + loose).distinctBy { it.id }.take(4)
    }

    /** One film's or episode's subtitles, kept on the phone. Null when none could be had (asked again after two weeks). */
    private suspend fun subs(c: Context, w: Work, season: Int, episode: Int, alt: Int = 0): List<Cue>? {
        val dir = File(c.cacheDir, "screen-subs").apply { mkdirs() }
        val tag = "${w.id}-$season-$episode" + if (alt > 0) "-alt$alt" else ""
        val f = File(dir, "$tag.srt")
        val none = File(dir, "$tag.none")
        if (f.isFile) return runCatching { Transcripts.parseSubtitles(f.readText()).cues }.getOrNull()
        if (none.isFile && none.lastModified() > System.currentTimeMillis() - 14 * DAY) return null
        val wyzie = Wyzie(SubtitleSources.keys(c).wyzie)
        val hits = runCatching { wyzie.search(w.id.toString(), lang(c), season, episode) }.getOrNull().orEmpty()
        // The second try takes another file: a different translation may hold the words the first did not.
        for (h in hits.drop(alt).take(3)) {
            val text = runCatching { wyzie.download(h.url) }.getOrNull() ?: continue
            val cues = runCatching { Transcripts.parseSubtitles(text).cues }.getOrNull().orEmpty()
            if (cues.size < 40) continue
            runCatching { f.writeText(text) }
            return cues
        }
        runCatching { none.writeText("") }
        return null
    }

    /**
     * Finds [quote] in [w]'s subtitles: the film's, or its episodes' in [order]. [hintText] is the clip's title and
     * description, for a season or episode it names. Null when the words are not found.
     */
    suspend fun find(c: Context, w: Work, quote: String, hintText: String): Hit? = withContext(Dispatchers.IO) {
        if (!ready(c)) return@withContext null
        if (!w.tv) {
            for (alt in 0..1) {
                val cues = subs(c, w, 0, 0, alt) ?: continue
                val (at, around) = lineUp(quote, cues) ?: continue
                return@withContext Hit(w, 0, 0, "", at, around)
            }
            return@withContext null
        }
        val tmdb = Tmdb(SubtitleSources.tmdbKey(c))
        val seasons = runCatching { tmdb.seasons(w.id) }.getOrNull().orEmpty().map { it.n to it.episodes }
        if (seasons.isEmpty()) return@withContext null
        val (hs, he) = hints(hintText)
        val plan = order(seasons, hs, he, if (w.guessed) GUESS_SCAN else MAX_SCAN)
        suspend fun hit(s: Int, e: Int, alt: Int): Hit? {
            val cues = subs(c, w, s, e, alt) ?: return null
            val (at, around) = lineUp(quote, cues) ?: return null
            val name = runCatching { tmdb.episodes(w.id, s).firstOrNull { it.n == e }?.name }.getOrNull().orEmpty()
            return Hit(w, s, e, name, at, around)
        }
        for ((s, e) in plan) hit(s, e, 0)?.let { return@withContext it }
        // Not found: the most likely few again, in another translation.
        for ((s, e) in plan.take(4)) hit(s, e, 1)?.let { return@withContext it }
        null
    }

    /**
     * The longer scene on YouTube: a video whose captions hold the words, not [notId] and not another edit.
     * The longest first, so a full scene wins over a short clip. Null when none.
     */
    suspend fun scene(c: Context, searcher: ObsiHost, hit: Hit, quote: String, notId: String, notIds: Set<String>): Triple<String, Double, String>? {
        val ep = if (hit.season > 0) " season ${hit.season} episode ${hit.episode}" else ""
        val queries = listOf(hit.work.title + " \"" + SourceRules.phrase(quote, 8) + "\"", hit.work.title + ep + " scene")
        val seen = HashSet<String>()
        val kept = CaptionCache(File(c.cacheDir, "source-captions"))
        for (q in queries) {
            val hits = runCatching { searcher.findVideos(q, 10) }.getOrNull().orEmpty()
                .filter { it.id != notId && it.id !in notIds && seen.add(it.id) && !SourceRules.looksMixed(it.title, it.channel) && named(hit.work.title, it.title) }
                .sortedWith(compareByDescending<VideoHit> { it.durationSec }.thenByDescending { it.views })
            for (v in hits.take(3)) {
                val cues = kept.getOrFetch(v.id) { runCatching { searcher.captionsOf(v.id) }.getOrNull() }
                if (cues.isNullOrEmpty()) continue
                val at = SourceRules.inCaptions(quote, cues) ?: continue
                return Triple(v.id, at, v.title)
            }
        }
        return null
    }

    /** The source a hit makes: the film or show, the place in it, the lines around, and the scene on YouTube if found. */
    fun source(hit: Hit, scene: Triple<String, Double, String>?): QuoteSource = QuoteSource(
        name = hit.work.title,
        kind = if (hit.work.tv) "show" else "film",
        sure = 92,
        from = "subtitles",
        videoId = scene?.first.orEmpty(),
        at = scene?.second ?: -1.0,
        videoTitle = scene?.third.orEmpty(),
        tmdbId = hit.work.id,
        tv = hit.work.tv,
        year = hit.work.year,
        season = hit.season,
        episode = hit.episode,
        episodeName = hit.episodeName,
        sceneAt = hit.at,
        around = hit.around,
    )
}
