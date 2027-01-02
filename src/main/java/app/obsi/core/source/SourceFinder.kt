package app.obsi.core.source

import app.obsi.core.ai.metered
import app.obsi.core.obsidian.GitSync
import android.content.Context
import java.io.File
import android.content.Intent
import android.net.Uri
import app.obsi.core.ObsiApp
import app.obsi.core.ObsiHost
import app.obsi.core.ai.Ai
import app.obsi.core.ai.HighlightContext
import app.obsi.core.data.ClipOrigin
import app.obsi.core.data.Highlight
import app.obsi.core.data.QuoteSource
import app.obsi.core.data.RealAuthor
import app.obsi.core.data.VideoHit
import app.obsi.core.link.Links
import app.obsi.core.obsidian.ObsiFolder
import app.obsi.core.obsidian.VaultNotes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import app.obsi.core.WhenOpened
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * "Find the source": who first said a quote you highlighted. A motivational mix or a song holds many
 * people's words; this finds the person, show or film they come from, and the original video at the
 * second they are said, so your notes link to the source and not to the mix.
 *
 * In order, with no key: Wikiquote (the page that has the words: a person, or a show or film), then
 * YouTube through the app's own search (ObsiTube only), where a video counts only when its captions say
 * the words. AI is a quiet backup when it is set up, and its answer is only ever a guess ("Maybe").
 *
 * Runs by itself in the background for highlights in videos that hold many people's words and for
 * highlights set out as quotes, a few at a time, and from "Find the source" in a highlight's menu.
 * Answers are kept, so nothing is asked twice. With no network nothing changes.
 */
object SourceFinder {
    /** A video, article, book or lesson with its highlights, as the finder needs it. */
    class Item(
        val id: String,
        val title: String,
        val author: String,
        /** "video", "lesson", "article" or "book". */
        val kind: String,
        val highlights: List<Highlight>,
        /** The channel that put a video up. */
        val channel: String = "",
        val description: String = "",
        /** Its own YouTube id, so a search for the original never picks this same video. */
        val videoId: String = "",
        /** Its note in the vault, like "Obsi/ObsiTube/Some video.md". "" before it is saved. */
        val notePath: String = "",
    )

    /** What the app gives: its items, and a way to keep a highlight's source. */
    interface Host {
        fun items(): List<Item>
        /** Sets (or with null, clears) one highlight's source. The app's note gets it with the next note update. */
        fun save(itemId: String, highlightId: String, source: QuoteSource?)

        /**
         * Sets one highlight's full video (see [SourceMapper]): the video a compilation or clip was cut from. The app's
         * note gets it with the next note update. An app with no videos keeps the default, which does nothing.
         */
        fun saveOrigin(itemId: String, highlightId: String, origin: ClipOrigin?) {}
    }

    @Volatile var host: Host? = null

    /** Highlights being looked up right now, by id, so a sheet can say so. */
    val working = MutableStateFlow<Set<String>>(emptySet())

    /** A guess this sure is kept and shown as "Maybe". Under it, nothing is kept. */
    const val KEEP = 50
    /** Highlights looked at by themselves in one pass. */
    private const val PER_SWEEP = 6
    private const val DAY = 86_400_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sweeping = Mutex()
    /** At most two look-ups talk to the network at once. */
    private val net = Semaphore(2)
    private var started = false
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    // Version 2: every highlight gets a fresh look with the film and show finder, and none is left out for its age.
    private fun prefs(c: Context) = c.getSharedPreferences("obsi_quote_sources2", Context.MODE_PRIVATE)
    private fun cache(c: Context) = c.getSharedPreferences("obsi_quote_cache2", Context.MODE_PRIVATE)
    private val http by lazy {
        OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).callTimeout(20, TimeUnit.SECONDS).build()
    }
    private const val API = "https://en.wikiquote.org/w/api.php?"

    /** Watches [changes] and looks up new quotes in the background. Called once by the app. */
    @OptIn(FlowPreview::class)
    fun start(context: Context, changes: Flow<*>) {
        if (started) return
        started = true
        val app = context.applicationContext
        scope.launch {
            val p = prefs(app)
            if (p.getLong("since", 0L) == 0L) p.edit().putLong("since", System.currentTimeMillis()).apply()
            // Only a change to the highlights counts, not the playing place saved every 45 seconds.
            changes.map { changeSig() }.distinctUntilChanged().drop(1).debounce(15_000).collect { sweeping.withLock { runCatching { sweep(app) } } }
        }
        // Quotes whose look-up waited for the network get their turn when the app is next opened, every few
        // hours at most. It used to be a loop that woke the phone and the network each hour in the background.
        WhenOpened.every(app, "source-finder", SWEEP_GAP) { sweeping.withLock { runCatching { sweep(app) } } }
        // The full videos of highlights made in compilations and clips (videos only: other apps have none).
        SourceMapper.start(app, changes)
    }

    /** The least time between two looks that come from time passing, not from a change. */
    private const val SWEEP_GAP = 6 * 3_600_000L

    /** What a look depends on: the items and their highlights. The same while only the place moves. */
    private fun changeSig(): Int = host?.items()?.map { it.id.hashCode() * 31 + it.highlights.hashCode() }?.hashCode() ?: 0

    private fun online(c: Context): Boolean = runCatching {
        c.getSystemService(android.net.ConnectivityManager::class.java)?.activeNetwork != null
    }.getOrDefault(false)

    private fun settingsOf(c: Context) = (c.applicationContext as? ObsiHost)?.settings?.value

    /** True when a highlight in [item] is worth a look by itself. */
    internal fun wanted(item: Item, h: Highlight, mixed: Boolean): Boolean =
        h.source == null && h.text.isNotBlank() && !h.picture &&
            // In a video every highlight is tried: a song or a plain clip can hold a line from a film, a speech or an
            // interview. Elsewhere only lines set out as quotes.
            (mixed || item.kind == "video" || item.kind == "lesson" || SourceRules.looksQuoted(h.text, h.note))

    private fun mixed(item: Item) = (item.kind == "video" || item.kind == "lesson") && SourceRules.looksMixed(item.title, item.channel, item.description)

    /** Looks up a few new quotes, then brings the source notes in the vault up to date. */
    private suspend fun sweep(c: Context) {
        val h = host ?: return
        settingsOf(c)?.let { SourceNotes.folder = ObsiFolder.shared(it, "Sources"); SourceNotes.vault = VaultNotes.vaultName(it) }
        val p = prefs(c)
        val now = System.currentTimeMillis()
        if (online(c)) {
            var budget = PER_SWEEP
            // Newest highlights first, in every item: what you just made is looked up first, then the older ones.
            val all = h.items()
            val order = all.flatMap { item -> item.highlights.map { item to it } }.sortedByDescending { it.second.createdAt }
            val mixOf = HashMap<String, Boolean>()
            val screenAsked = HashSet<String>()
            // A guess from before this rule that named a repost channel ("Maybe: A5omic") is taken away and looked up again.
            for ((item, x) in order) {
                val old = x.source ?: continue
                if (old.from == "youtube" && old.sure < 70 && !SourceRules.personChannel(old.name) && RealAuthor.fromTitle(old.videoTitle, "")?.name == null) {
                    h.save(item.id, x.id, null)
                    p.edit().remove("tried:" + x.id).apply()
                }
            }
            loop@ for ((item, x) in order) {
                    if (budget <= 0) break@loop
                    var mix = mixOf.getOrPut(item.id) { mixed(item) }
                    val screenChecked = item.id in screenAsked
                    // A clip from a film or show ("Thragg vs Mark | Invincible") holds lines worth finding, like a mix.
                    // Asked once per clip, and only when it has a highlight still to look up.
                    if (!mix && !screenChecked && x.source == null && x.text.isNotBlank() && !x.picture && (item.kind == "video" || item.kind == "lesson")) {
                        screenAsked += item.id
                        mix = runCatching { ScreenFinder.workOf(c, item.id, item.title, item.description) }.getOrNull() != null
                        mixOf[item.id] = mix
                    }
                    if (!wanted(item, x, mix)) continue
                    val key = "tried:" + x.id
                    if (p.getLong(key, 0L) > now - 30 * DAY) continue
                    // A look the network broke is tried again after an hour, not after a month.
                    if (p.getLong("retry:" + x.id, 0L) > now - 3_600_000L) continue
                    budget--
                    val fails = netFails
                    val found = runCatching { find(c, item, x, manual = false) }.getOrNull()
                    if (netFails != fails && found == null) { p.edit().putLong("retry:" + x.id, now).apply(); continue }
                    p.edit().putLong(key, now).remove("retry:" + x.id).apply()
                    if (found == null) continue
                    // A mix or a quote keeps a good guess ("Maybe"). A plain video keeps only what is sure, so an
                    // ordinary talk does not fill with guesses.
                    val keepAt = if (mix || SourceRules.looksQuoted(x.text, x.note)) KEEP else QuoteSource.SURE
                    if (found.sure >= keepAt) h.save(item.id, x.id, found)
            }
        }
        runCatching { syncNotes(c, h.items()) }
    }

    // ---------- finding ----------

    /**
     * Who first said [h]'s words, or null when nothing was found. [manual] is a tap on "Find the source":
     * it asks again even when an answer is kept, and looks at shorter quotes too. Never throws.
     */
    suspend fun find(context: Context, item: Item, h: Highlight, manual: Boolean): QuoteSource? = withContext(Dispatchers.IO) {
        val c = context.applicationContext
        val quote = SourceRules.quoteOf(h.text)
        if (SourceRules.tokens(quote).size < (if (manual) 3 else 5)) return@withContext null
        val rejected = rejectedNames(c, h.id)
        val key = "q:" + SourceRules.norm(quote).take(300).hashCode().toString(16)
        if (!manual) kept(c, key)?.let { (src, has) ->
            if (has) return@withContext src?.takeIf { s -> rejected.none { RealAuthor.same(it, s.name) } }
        }
        working.value = working.value + h.id
        try {
            val fails = netFails
            val found = runCatching { net.withPermit { look(c, item, h, quote, rejected) } }.getOrNull()
            // "Nothing found" is only kept when every ask was answered: a dropped network is not an answer.
            if (found != null || netFails == fails) keep(c, key, found)
            found
        } finally {
            working.value = working.value - h.id
        }
    }

    private suspend fun look(c: Context, item: Item, h: Highlight, quote: String, rejected: Set<String>): QuoteSource? {
        val hint = SourceRules.attribution(h.text, h.note)?.takeIf { n -> rejected.none { RealAuthor.same(it, n) } }
        val named = runCatching { wikiquote(quote, hint, rejected) }.getOrNull()
        // A line from a film or show: the episode and minute from its own subtitles, the scene on YouTube, Reel.
        runCatching { screen(c, item, h, quote, named, rejected) }.getOrNull()?.let { return it }
        var found = named
        val searcher = c as? ObsiHost
        // A film or show Wikiquote named, with no keys for its subtitles: the full scene on YouTube all the same,
        // the longest video named for it whose captions hold the words.
        if (searcher != null && named != null && (named.kind == "film" || named.kind == "show") && named.videoId.isBlank()) {
            val work = ScreenFinder.Work(0, named.name, named.year, named.kind == "show", guessed = true)
            val scene = runCatching {
                ScreenFinder.scene(c, searcher, ScreenFinder.Hit(work, 0, 0, "", -1.0, emptyList()), quote, item.videoId, rejectedVideos(c, h.id))
            }.getOrNull()
            if (scene != null) return named.copy(videoId = scene.first, at = scene.second, videoTitle = scene.third, sure = minOf(98, named.sure + 4))
        }
        if (searcher != null) {
            val who = named?.name ?: hint
            val noVideos = rejectedVideos(c, h.id)
            val heard = runCatching { youtube(c, searcher, quote, who, item, rejected, noVideos) }.getOrNull()
            if (heard != null) found = if (named == null) heard
                // The video where the words are said, for the source Wikiquote named.
                else named.copy(videoId = heard.videoId, at = heard.at, videoTitle = heard.videoTitle, sure = minOf(98, named.sure + 4))
        }
        if (found == null && hint != null) found = QuoteSource(hint, "", 62, "words")
        if (found == null && Ai.readyNow) found = runCatching { ai(c, quote, item) }.getOrNull()?.takeIf { s -> rejected.none { RealAuthor.same(it, s.name) } }
        // The guess named a film or show: its subtitles can make the guess a fact, with the minute.
        val guessed = found
        if (guessed != null && guessed.from == "ai" && (guessed.kind == "show" || guessed.kind == "film"))
            runCatching { screen(c, item, h, quote, guessed, rejected) }.getOrNull()?.let { return it }
        return found
    }

    /**
     * The film or show [quote] is from, found in its subtitles (see [ScreenFinder]): the one [named] gives when it is a
     * show or film, else the one the clip's title names. Null when there is none or the words are not in it.
     */
    private suspend fun screen(c: Context, item: Item, h: Highlight, quote: String, named: QuoteSource?, rejected: Set<String>): QuoteSource? {
        if (!ScreenFinder.ready(c)) return null
        val tried = HashSet<Int>()
        val hintText = item.title + "\n" + item.description
        val searcher = c as? ObsiHost
        // Each film or show is only believed when its own subtitles hold the words.
        suspend fun check(w: ScreenFinder.Work?): QuoteSource? {
            if (w == null || tried.size >= ScreenFinder.MAX_WORKS || !tried.add(w.id) || rejected.any { RealAuthor.same(it, w.title) }) return null
            val hit = ScreenFinder.find(c, w, quote, hintText) ?: return null
            val scene = searcher?.let { host -> runCatching { ScreenFinder.scene(c, host, hit, quote, item.videoId, rejectedVideos(c, h.id)) }.getOrNull() }
            return ScreenFinder.source(hit, scene)
        }
        val video = item.kind == "video" || item.kind == "lesson"
        // 1. The film or show Wikiquote (or a guess) named.
        named?.takeIf { it.kind == "show" || it.kind == "film" }?.let { check(ScreenFinder.workNamed(c, it.name, it.kind == "show")) }?.let { return it }
        // 2. The one the clip's title names ("Thragg vs Mark | Invincible").
        if (video) check(ScreenFinder.workOf(c, item.id, item.title, item.description))?.let { return it }
        // A compilation of many films names none in its title. Its words point to the film instead.
        if (!video || !(mixed(item) || SourceRules.looksMixed(item.title, item.channel, item.description) || named != null || SourceRules.looksQuoted(h.text, h.note))) return null
        // 3. Films and shows Wikiquote has for these words, searched loosely: a caption heard a little wrong still finds them.
        for ((name, kind) in runCatching { wikiquoteWorks(quote) }.getOrDefault(emptyList()).take(3))
            check(ScreenFinder.workNamed(c, name, kind == "show"))?.let { return it }
        // 4. Scenes on YouTube with these words, whose titles name the film ("Scarface (1983) - The World Is Yours").
        if (searcher != null) for (v in runCatching { ScreenFinder.sceneHits(searcher, quote, item.videoId) }.getOrDefault(emptyList()))
            check(ScreenFinder.workOf(c, "v:" + v.id, v.title, "", quote))?.let { return it }
        // 5. Films the compilation names in its hashtags (#fightclub, #kungfupanda).
        for (tag in ScreenFinder.tagParts(item.description)) check(ScreenFinder.workNamed(c, tag, null, loose = true))?.let { return it }
        return null
    }

    /**
     * Films and shows whose Wikiquote pages may hold [quote], found by its rarest words, not the exact phrase, so a
     * word heard wrong still finds them. Only names to check in their subtitles: never a source by themselves.
     */
    internal fun wikiquoteWorks(quote: String): List<Pair<String, String>> {
        val rare = SourceRules.rareWords(quote, 7)
        if (rare.size < 3) return emptyList()
        val hits = get(API + "action=query&list=search&srprop=snippet&srlimit=8&format=json&srsearch=" + enc(rare.joinToString(" ")))
            ?.let(SourceRules::parseSearch).orEmpty()
        if (hits.isEmpty()) return emptyList()
        val cats = get(API + "action=query&prop=categories&cllimit=max&clshow=!hidden&format=json&formatversion=2&titles=" + enc(hits.joinToString("|") { it.title }))
            ?.let(SourceRules::parseCategories).orEmpty()
        return hits.mapNotNull { p ->
            val kind = SourceRules.kindOf(p.title, cats[p.title].orEmpty())
            if (kind == "film" || kind == "show") SourceRules.nameOf(p.title) to kind else null
        }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    /** A page's text, at most [max] bytes. Null when it fails or is too big. */
    /** Network asks that failed (no answer, a timeout, "too many requests"), so a look that hit one is tried again soon. */
    @Volatile private var netFails = 0

    private fun get(url: String, max: Long = 1_500_000): String? = runCatching {
        http.newCall(Request.Builder().url(url).header("User-Agent", "ObsiApps/1.0 (Android; quote source lookup)").build()).execute().use { r ->
            val body = r.body ?: return null
            if (!r.isSuccessful) { if (r.code == 429 || r.code >= 500) netFails++; return null }
            if (body.contentLength() > max) return null
            val src = body.source()
            src.request(max + 1)
            if (src.buffer.size > max) return null
            src.buffer.readUtf8()
        }
    }.onFailure { netFails++ }.getOrNull()

    private fun search(phrase: String): List<SourceRules.Hit> =
        get(API + "action=query&list=search&srprop=snippet&srlimit=6&format=json&srsearch=" + enc("\"$phrase\""))?.let(SourceRules::parseSearch).orEmpty()

    private fun wikitext(title: String): String? =
        get(API + "action=parse&prop=wikitext&format=json&formatversion=2&redirects=1&page=" + enc(title))?.let(SourceRules::parseWikitext)

    /** The source Wikiquote gives: the page that has these words, or the name under them on a page of many quotes. */
    internal fun wikiquote(quote: String, hint: String?, rejected: Set<String>): QuoteSource? {
        var hits = search(SourceRules.phrase(quote, 10))
        if (hits.isEmpty() && SourceRules.tokens(quote).size >= 12) hits = search(SourceRules.phrase(quote, 8, fromEnd = true))
        if (hits.isEmpty()) return null
        val top = hits.take(6)
        val cats = get(API + "action=query&prop=categories&cllimit=max&clshow=!hidden&format=json&formatversion=2&titles=" + enc(top.joinToString("|") { it.title }))
            ?.let(SourceRules::parseCategories).orEmpty()
        for (page in SourceRules.order(top, cats, hint, rejected).take(4)) {
            val url = SourceRules.pageUrl(page.title)
            when (page.kind) {
                "theme" -> {
                    val text = wikitext(page.title) ?: continue
                    val line = SourceRules.lineOf(text, quote)
                    if (line < 0 || SourceRules.notTheirs(SourceRules.sectionOf(text, line))) continue
                    val who = SourceRules.creditUnder(text, line) ?: continue
                    if (rejected.any { RealAuthor.same(it, who) }) continue
                    return QuoteSource(who, if (RealAuthor.looksLikeName(who)) "person" else "", 74, "wikiquote", wikiquote = url)
                }
                "person" -> {
                    var sure = 84
                    val text = wikitext(page.title)
                    if (text != null) {
                        val line = SourceRules.lineOf(text, quote)
                        if (line >= 0) {
                            val section = SourceRules.sectionOf(text, line)
                            // "Quotes about him" and "Misattributed" are other people's words.
                            if (SourceRules.notTheirs(section)) continue
                            sure = if (SourceRules.weak(section)) 72 else 92
                        }
                    }
                    // Another person's page in the top hits may hold the same line as their own words: someone who
                    // quoted it is often found first. The bigger page is the better known person, and most often the one.
                    val rival = if (text == null || sure < 92) null else SourceRules.order(top, cats, hint, rejected).take(4)
                        .filter { it.kind == "person" && it.title != page.title }.take(2).firstNotNullOfOrNull { other ->
                            val t = wikitext(other.title) ?: return@firstNotNullOfOrNull null
                            val ln = SourceRules.lineOf(t, quote)
                            if (ln < 0 || SourceRules.notTheirs(SourceRules.sectionOf(t, ln)) || SourceRules.weak(SourceRules.sectionOf(t, ln))) null
                            else other.takeIf { t.length > text.length * 2 }
                        }
                    if (rival != null) return QuoteSource(SourceRules.nameOf(rival.title), "person", 90, "wikiquote", wikiquote = SourceRules.pageUrl(rival.title))
                    return QuoteSource(SourceRules.nameOf(page.title), "person", sure, "wikiquote", wikiquote = url)
                }
                else -> return QuoteSource(SourceRules.nameOf(page.title), page.kind, 90, "wikiquote", wikiquote = url)
            }
        }
        return null
    }

    /**
     * A video where the words are really said: found with the app's YouTube search, and checked in its captions.
     * Not the video the highlight is from, and not another mix. The most watched first, then the oldest.
     */
    private suspend fun youtube(c: Context, searcher: ObsiHost, quote: String, name: String?, item: Item, rejected: Set<String>, noVideos: Set<String>): QuoteSource? {
        val query = if (name != null) "$name ${SourceRules.phrase(quote, 10)}" else "\"${SourceRules.phrase(quote, 12)}\""
        val hits = searcher.findVideos(query, 10)
            .filter { it.id != item.videoId && it.id !in noVideos && !SourceRules.looksMixed(it.title, it.channel) && !SourceRules.sameWork(it.title, item.title) }
            .sortedWith(
                compareBy<VideoHit> { v -> if (name != null && (v.title.contains(name, true) || RealAuthor.same(v.channel, name))) 0 else 1 }
                    .thenByDescending { it.views }
                    .thenBy { if (it.publishedMs > 0) it.publishedMs else Long.MAX_VALUE },
            )
        for (v in hits.take(3)) {
            // Kept 30 days per video, so the same video's captions are fetched once a month at most.
            val kept = CaptionCache(File(c.cacheDir, "source-captions"))
            val cues = kept.getOrFetch(v.id) { runCatching { searcher.captionsOf(v.id) }.getOrNull() }
            if (cues.isNullOrEmpty()) continue
            val at = SourceRules.inCaptions(quote, cues) ?: continue
            val kind = if (Regex("""\b(speech|commencement|address|talk|sermon|lecture)\b""", RegexOption.IGNORE_CASE).containsMatchIn(v.title)) "speech" else ""
            if (name != null) return QuoteSource(name, kind, 76, "youtube", v.id, at, v.title)
            val titled = RealAuthor.fromTitle(v.title, v.channel)?.name?.takeIf { SourceRules.realName(it) }
            // The channel is the speaker only when it is a person's own channel, never one that reposts speeches.
            val who = titled ?: v.channel.takeIf { SourceRules.personChannel(it) } ?: continue
            if (rejected.any { RealAuthor.same(it, who) }) continue
            return QuoteSource(who, kind, if (titled != null) 72 else 64, "youtube", v.id, at, v.title)
        }
        return null
    }

    private const val AI_SYSTEM =
        "You find where a quote first comes from: the person who said or wrote it, or the TV show, film, book, song or speech it is from. " +
            "Motivational videos and songs often reuse lines from films, shows and speeches; name the original, not the video it was heard in. " +
            "For a line from a show or film, give the show or film. Never invent a source. Say how sure you are, 0 to 100. " +
            "Reply with JSON only: {\"source\":\"\",\"kind\":\"person|show|film|book|song|speech\",\"sure\":0}."

    private suspend fun ai(c: Context, quote: String, item: Item): QuoteSource? {
        val body = "Quote: \"" + quote.take(400) + "\"\nHeard in: " + item.title.take(120) + (if (item.channel.isNotBlank()) " (" + item.channel.take(60) + ")" else "")
        return SourceRules.parseAi(metered("source") { Ai.ask(c, AI_SYSTEM, body, fast = true, jsonOut = true, maxTokens = 80) })
    }

    // ---------- what is kept ----------

    /** A kept answer: the source, or null for "nothing found". [Pair.second] is false when nothing is kept. */
    private fun kept(c: Context, key: String): Pair<QuoteSource?, Boolean>? {
        val raw = cache(c).getString(key, null) ?: return null
        val at = raw.substringBefore('|').toLongOrNull() ?: 0L
        val body = raw.substringAfter('|', "")
        if (body.isEmpty()) {
            // Nothing found: asked again after two weeks, when Wikiquote may have it.
            return if (System.currentTimeMillis() - at < 14 * DAY) null to true else null
        }
        return runCatching { json.decodeFromString(QuoteSource.serializer(), body) }.getOrNull()?.let { it to true }
    }

    private fun keep(c: Context, key: String, src: QuoteSource?) {
        val body = src?.let { json.encodeToString(QuoteSource.serializer(), it) }.orEmpty()
        cache(c).edit().putString(key, "${System.currentTimeMillis()}|$body").apply()
    }

    private fun rejectedNames(c: Context, id: String): Set<String> = prefs(c).getStringSet("no:$id", emptySet()).orEmpty()
    private fun rejectedVideos(c: Context, id: String): Set<String> = prefs(c).getStringSet("novid:$id", emptySet()).orEmpty()

    // ---------- what you say ----------

    /** "Use this": the source is kept as sure, and goes into your notes. */
    fun use(context: Context, itemId: String, h: Highlight, src: QuoteSource) {
        val c = context.applicationContext
        val sure = if (src.certain) src else src.copy(sure = 95, from = "you")
        host?.save(itemId, h.id, sure)
        prefs(c).edit().putLong("tried:" + h.id, System.currentTimeMillis()).apply()
        scope.launch { sweeping.withLock { runCatching { host?.let { syncNotes(c, it.items()) } } } }
    }

    /**
     * "Not right": the source goes from the highlight and never comes back for it, and neither does that video.
     * Its line in the source note goes too, unless you changed it.
     */
    fun reject(context: Context, itemId: String, h: Highlight, src: QuoteSource) {
        val c = context.applicationContext
        val p = prefs(c)
        val e = p.edit().putStringSet("no:${h.id}", rejectedNames(c, h.id) + src.name).putLong("tried:" + h.id, System.currentTimeMillis())
        if (src.videoId.isNotBlank()) e.putStringSet("novid:${h.id}", rejectedVideos(c, h.id) + src.videoId)
        e.apply()
        val cur = h.source
        if (cur != null && RealAuthor.same(cur.name, src.name)) host?.save(itemId, h.id, null)
        val item = host?.items()?.firstOrNull { it.id == itemId }
        scope.launch { sweeping.withLock { runCatching { dropFromNote(c, item, h, src) } } }
    }

    /** True when [name] was turned down for highlight [id]. */
    fun rejected(context: Context, id: String, name: String): Boolean = rejectedNames(context.applicationContext, id).any { RealAuthor.same(it, name) }

    /** Opens where the words are said: the original video in ObsiTube at the second, else on YouTube, else the Wikiquote page. */
    fun open(context: Context, src: QuoteSource) {
        if (src.videoId.isNotBlank()) {
            if (ObsiApp.Tube.installed(context)) {
                Links.openIn(context, ObsiApp.Tube, src.videoId, if (src.at >= 0) src.at.toString() else "")
                return
            }
            view(context, src.videoUrl)
            return
        }
        // A film or show with no scene found: its Wikiquote page. Reel opens only from "Open in Reel", never from a tap,
        // so reading a quote never sends you to Obsidian.
        if (src.wikiquote.isNotBlank()) view(context, src.wikiquote)
    }

    /** The Reel link for a film or show source, on its quotes tab, or "" when it is not one. */
    fun reelLink(context: Context, src: QuoteSource): String {
        if (!src.screenWork) return ""
        val vault = runCatching { (context.applicationContext as? ObsiHost)?.settings?.value?.let { VaultNotes.vaultName(it) } }.getOrNull().orEmpty()
        return app.obsi.core.link.ReelLink.build(vault = vault, tmdbId = src.tmdbId, tv = src.tv, title = src.name, year = src.year, tab = app.obsi.core.link.ReelLink.TAB_QUOTES)
    }

    /** Opens a film or show source in Reel, the Obsidian plugin. Says so when Obsidian is not on the phone. */
    fun openInReel(context: Context, src: QuoteSource) {
        val link = reelLink(context, src).ifBlank { return }
        if (!app.obsi.core.link.ReelLink.open(context, link))
            android.widget.Toast.makeText(context, "Obsidian is not installed.", android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun view(context: Context, url: String) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    // ---------- the source notes in the vault ----------

    private fun entry(item: Item?, h: Highlight) = SourceNotes.Entry(
        SourceNotes.marker(h), SourceRules.quoteOf(h.text), item?.notePath.orEmpty(), HighlightContext.blockId(h), item?.title.orEmpty(),
    )

    /** Each highlight with a sure source gets its line in that source's note, once. At most 20 notes written per pass. */
    private fun syncNotes(c: Context, items: List<Item>) {
        val s = settingsOf(c) ?: return
        if (!VaultNotes.hasVault(s)) return
        SourceNotes.folder = ObsiFolder.shared(s, "Sources"); SourceNotes.vault = VaultNotes.vaultName(s)
        val p = prefs(c)
        val done = p.getStringSet("notes", emptySet()).orEmpty().toMutableSet()
        var writes = 0
        for (item in items) for (h in item.highlights) for (src in listOfNotNull(h.source?.takeIf { it.certain && it.name.isNotBlank() }, SourceNotes.originSource(h))) {
            if (writes >= 20) break
            val e = entry(item, h)
            val mark = listOf(e.marker, SourceNotes.fileName(src.name), e.notePath.isNotBlank(), src.videoId, src.at.toLong()).joinToString("|")
            if (mark in done) continue
            val dir = VaultNotes.folder(c, s, SourceNotes.folder, true) ?: return
            val name = SourceNotes.fileName(src.name) + ".md"
            val f = dir.findFile(name)
            val old = f?.let { runCatching { c.contentResolver.openInputStream(it.uri)?.bufferedReader()?.use { r -> r.readText() } }.getOrNull() ?: return@let null }
            // A file there that cannot be read is left alone.
            if (f != null && old == null) continue
            val next = SourceNotes.add(old, src, e)
            if (next != null) {
                val file = f ?: dir.createFile("application/octet-stream", name) ?: continue
                val ok = runCatching { c.contentResolver.openOutputStream(file.uri, "wt")?.use { it.write(next.toByteArray()) } != null }.getOrDefault(false)
                if (!ok) continue
                GitSync.wrote(c)
                writes++
            }
            done += mark
        }
        p.edit().putStringSet("notes", done).apply()
    }

    private fun dropFromNote(c: Context, item: Item?, h: Highlight, src: QuoteSource) {
        val s = settingsOf(c) ?: return
        if (!VaultNotes.hasVault(s)) return
        val dir = VaultNotes.folder(c, s, ObsiFolder.shared(s, "Sources"), false) ?: return
        val f = dir.findFile(SourceNotes.fileName(src.name) + ".md") ?: return
        val old = c.contentResolver.openInputStream(f.uri)?.bufferedReader()?.use { it.readText() } ?: return
        val next = SourceNotes.drop(old, src, entry(item, h)) ?: return
        c.contentResolver.openOutputStream(f.uri, "wt")?.use { it.write(next.toByteArray()) }
        GitSync.wrote(c)
        val p = prefs(c)
        p.edit().putStringSet("notes", p.getStringSet("notes", emptySet()).orEmpty().filterNot { it.startsWith(SourceNotes.marker(h) + "|") }.toSet()).apply()
    }
}
