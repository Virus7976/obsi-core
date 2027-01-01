package app.obsi.core.source

import android.content.Context
import android.content.Intent
import android.net.Uri
import app.obsi.core.ObsiApp
import app.obsi.core.ObsiHost
import app.obsi.core.data.Chapter
import app.obsi.core.data.ClipOrigin
import app.obsi.core.data.Cue
import app.obsi.core.data.Lyrics
import app.obsi.core.data.Network
import app.obsi.core.data.RealAuthor
import app.obsi.core.data.VideoHit
import app.obsi.core.link.Links
import app.obsi.core.lock.PrivateMarks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.coroutineContext

/**
 * "Find full video": for a compilation of many people, or a short clip of one, finds the longer video each part
 * was cut from and the second there, so you can watch the whole thing and your highlights link to it.
 *
 * It matches words, not sound. In order of cost:
 * 1. The map kept on the phone ([SourceMapStore]): a clip is worked out once.
 * 2. Free hints ([SourceSignals]): links in the description (a time stamp ties a part to its source), chapters, and
 *    the links YouTube puts on a Short or in the description's cards.
 * 3. Full videos already found for this clip: a compilation often comes back to the same one.
 * 4. A YouTube search in quotes for the rarest words of the passage.
 * Every hint and every search hit is checked by lining its captions up with the clip's ([SourceAlign]): a hint
 * alone is never believed. A found part is followed forward and back through the clip, so one search usually covers
 * several minutes.
 *
 * Runs in the background while the app is open, for a clip you open or save (Settings: On, Wi-Fi only or Off), the
 * part around where you are first. At most [BUDGET] asks per clip, one every [GAP_MS] or more, and it stops and
 * waits when YouTube says it is busy ([busy]). A tap on Find full video looks up that one passage now.
 * No AI anywhere.
 */
object SourceMapper {
    /** Network asks one clip may spend in the background, ever. */
    const val BUDGET = 30
    /** More asks a tap may spend when the background ones are used up. */
    const val TAP_BUDGET = 8
    /** Least time between two asks, and the most added to it at random. */
    const val GAP_MS = 1_500L
    const val JITTER_MS = 700L
    /** The length of the passage looked up around a place, in seconds, and the fewest words it needs. */
    const val PROBE_SECONDS = 18.0
    const val PROBE_MIN_WORDS = 14
    /** Search hits whose captions are read per search. */
    const val SEARCH_HITS = 3
    /** Full videos whose words are held in memory while a clip is worked on. */
    private const val HELD = 6

    const val MODE_ON = "on"
    const val MODE_WIFI = "wifi"
    const val MODE_OFF = "off"

    /** A clip to work on: its words, and what it says about itself. */
    class Clip(
        val id: String,
        val title: String,
        val channel: String,
        val description: String,
        val durationSec: Int,
        val chapters: List<Chapter>,
        val cues: List<Cue>,
    ) {
        val words: List<SourceAlign.Word> by lazy { SourceAlign.words(cues) }
        val tokens: List<String> by lazy { words.map { it.w } }
        val end: Double get() = if (durationSec > 0) durationSec.toDouble() else (cues.lastOrNull()?.let { it.start + it.dur } ?: 0.0)
        val music: Boolean get() = Lyrics.looksLikeMusic(title, channel, description)
        /** Worth a look: a compilation, a description that names sources, or a short clip that is not music. */
        val clipLike: Boolean get() = SourceSignals.looksLikeClip(title, channel, description, end.toInt(), id, music)
    }

    /** YouTube said it is busy: no asks until then. */
    class Busy : Exception("busy")

    /** This clip's asks are used up. */
    class Spent : Exception("spent")

    /** The maps of the clips looked at, by video id, for the menu and the marks. */
    val maps = MutableStateFlow<Map<String, SourceMap>>(emptyMap())

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val pace = Mutex()
    private var lastAsk = 0L
    @Volatile private var busyUntil = 0L
    @Volatile private var fails = 0
    private var job: Job? = null
    private var jobFor: String? = null
    private var started = false
    /** Words of full videos read lately, by id. */
    private val held = LinkedHashMap<String, List<SourceAlign.Word>>()
    /** Titles and channels of full videos, by id, from search hits, so a found one needs no ask for its name. */
    private val named = HashMap<String, VideoHit>()

    private fun store(c: Context) = SourceMapStore(File(c.applicationContext.filesDir, "source-maps"))
    private fun captions(c: Context) = CaptionCache(File(c.applicationContext.cacheDir, "source-captions"))
    private fun host(c: Context) = c.applicationContext as? ObsiHost

    /** What the setting says: [MODE_ON], [MODE_WIFI] or [MODE_OFF]. */
    fun mode(c: Context): String = host(c)?.settings?.value?.findFullVideos?.takeIf { it in setOf(MODE_ON, MODE_WIFI, MODE_OFF) } ?: MODE_ON

    private fun online(c: Context): Boolean = runCatching {
        c.getSystemService(android.net.ConnectivityManager::class.java)?.activeNetwork != null
    }.getOrDefault(false)

    /** True when the setting lets it look in the background right now. */
    fun backgroundAllowed(c: Context): Boolean = when (mode(c)) {
        MODE_OFF -> false
        MODE_WIFI -> online(c) && !Network.paysForData(c)
        else -> online(c)
    }

    /** The map of [id]: in memory, else on the phone. */
    fun get(c: Context, id: String): SourceMap? = maps.value[id] ?: store(c).get(id)?.also { m -> maps.update { it + (id to m) } }

    /** The part of [id] with a full video at second [t], from the maps in memory only (for a menu). */
    fun segmentAt(id: String, t: Double): Segment? = maps.value[id]?.at(t)

    /** Called by the app when YouTube answered "too many requests": every ask waits, longer each time. */
    fun busy() {
        fails = (fails + 1).coerceAtMost(8)
        busyUntil = System.currentTimeMillis() + backoffMs(fails)
    }

    /** 30 seconds, doubling each time, at most 30 minutes. */
    fun backoffMs(fails: Int): Long = (30_000L shl (fails - 1).coerceIn(0, 6)).coerceAtMost(30L * 60 * 1000)

    // ---------- starting ----------

    /**
     * Watches [changes] (the app's library) for new highlights in clips, finds their full videos in the background,
     * and writes each one's origin into the highlight once found. Called once by the app.
     */
    @OptIn(FlowPreview::class)
    fun start(context: Context, changes: Flow<*>) {
        if (started) return
        started = true
        val app = context.applicationContext
        scope.launch {
            // Only a change to the highlights counts, not the playing place saved every 45 seconds.
            changes.map { highlightSig() }.distinctUntilChanged().drop(1).debounce(4_000).collect { runCatching { onChange(app) } }
        }
        scope.launch { runCatching { captions(app).trim() } }
    }

    private fun highlightSig(): Int = SourceFinder.host?.items()?.map { i -> i.id.hashCode() * 31 + i.highlights.map { it.id to it.origin?.videoId }.hashCode() }?.hashCode() ?: 0

    /** A highlight made this long ago or less is looked up by itself; older ones only when their clip is opened. */
    private const val RECENT_MS = 2 * 86_400_000L
    /** Highlights already considered this run, so a big library is never gone through twice. */
    private val considered = HashSet<String>()

    /** Highlights in clips with no origin yet: filled from the maps, and a few new ones looked up. */
    private suspend fun onChange(c: Context) {
        val items = SourceFinder.host?.items() ?: return
        val now = System.currentTimeMillis()
        var looks = 3
        for (item in items) {
            if (item.kind != "video" || item.videoId.isBlank()) continue
            if (runCatching { PrivateMarks.isPrivate("video", item.id) }.getOrDefault(false)) continue
            val map = get(c, item.videoId)
            if (map != null) fill(c, item.id)
            val fresh = item.highlights.filter {
                it.origin == null && it.text.isNotBlank() && !it.picture && it.createdAt > now - RECENT_MS &&
                    it.id !in considered && map?.triedAt(it.startSec) != true
            }
            if (fresh.isEmpty() || looks <= 0 || !backgroundAllowed(c)) continue
            if (map != null && map.spent >= BUDGET) { considered += fresh.map { it.id }; continue }
            // Cheap checks first: a transcript is read only for a video that may be a clip.
            val clip = clipOf(c, item) ?: continue
            if (!clip.clipLike) { considered += fresh.map { it.id }; continue }
            for (h in fresh.sortedByDescending { it.createdAt }.take(looks)) {
                looks--
                considered += h.id
                runCatching { lock.withLock { probe(c, clip, h.startSec, BUDGET) } }
            }
            fill(c, item.id)
        }
    }

    private suspend fun clipOf(c: Context, item: SourceFinder.Item): Clip? {
        val cues = runCatching { host(c)?.captionsOf(item.videoId) }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return null
        val end = cues.last().let { it.start + it.dur }
        return Clip(item.videoId, item.title, item.channel, item.description, end.toInt(), emptyList(), cues)
    }

    /**
     * A clip was opened (or saved): its map is loaded for the menu and the marks, and when the setting allows, its
     * parts are looked up in the background, around [playhead] first. Opening another clip moves the work there.
     */
    fun watch(context: Context, clip: Clip, playhead: () -> Double) {
        val c = context.applicationContext
        scope.launch { get(c, clip.id) }
        if (runCatching { PrivateMarks.isPrivate("video", clip.id) }.getOrDefault(false)) return
        if (jobFor == clip.id && job?.isActive == true) return
        job?.cancel()
        jobFor = clip.id
        job = scope.launch {
            delay(3_000)
            if (!clip.clipLike || clip.cues.isEmpty() || !backgroundAllowed(c)) return@launch
            runCatching { build(c, clip, playhead) }
        }
    }

    /** Stops the background work for [id] (the clip was closed). Its map so far is kept. */
    fun unwatch(id: String) {
        if (jobFor == id) { job?.cancel(); job = null; jobFor = null }
    }

    private suspend fun build(c: Context, clip: Clip, playhead: () -> Double) {
        while (coroutineContext.isActive) {
            if (!backgroundAllowed(c)) return
            val m = get(c, clip.id) ?: SourceMap(clip.id)
            if (m.spent >= BUDGET) return
            val here = runCatching { playhead() }.getOrDefault(0.0)
            val next = m.nextGap((here - 5).coerceAtLeast(0.0), clip.end) ?: m.nextGap(0.0, clip.end) ?: return
            val before = m.spent
            lock.withLock { probe(c, clip, next, BUDGET) }
            fill(c, clipItemId(clip.id))
            // Nothing spent and nothing new: all that could be tried was tried.
            val after = get(c, clip.id)
            if (after == null || (after.spent == before && after.nextGap(next, clip.end) == next)) return
        }
    }

    private fun clipItemId(videoId: String): String = videoId

    // ---------- a tap ----------

    /**
     * Finds the full video of the passage at second [t] of [clip] now, for a tap on Find full video. May spend
     * [TAP_BUDGET] asks past the background budget. The part found, or null when there is none (or no network).
     */
    suspend fun resolveAt(context: Context, clip: Clip, t: Double): Segment? = withContext(Dispatchers.IO) {
        val c = context.applicationContext
        get(c, clip.id)?.at(t)?.let { return@withContext it }
        val spent = get(c, clip.id)?.spent ?: 0
        val found = runCatching { lock.withLock { probe(c, clip, t, maxOf(BUDGET, spent) + TAP_BUDGET, force = true) } }.getOrNull()
        fill(c, clipItemId(clip.id))
        found?.takeIf { it.status != ClipOrigin.NONE }
    }

    // ---------- the work ----------

    private suspend fun save(c: Context, m: SourceMap) {
        maps.update { it + (m.compilationId to m) }
        store(c).put(m)
    }

    /** Waits for its turn to ask YouTube, and counts the ask. Throws [Spent] past [limit], [Busy] while YouTube is busy. */
    private suspend fun ask(c: Context, id: String, limit: Int) {
        val m = get(c, id) ?: SourceMap(id)
        if (m.spent >= limit) throw Spent()
        if (System.currentTimeMillis() < busyUntil) throw Busy()
        pace.withLock {
            val wait = lastAsk + GAP_MS + (Math.random() * JITTER_MS).toLong() - System.currentTimeMillis()
            if (wait > 0) delay(wait)
            lastAsk = System.currentTimeMillis()
        }
        if (System.currentTimeMillis() < busyUntil) throw Busy()
        save(c, (get(c, id) ?: m).copy(spent = (get(c, id) ?: m).spent + 1))
    }

    /** The words of full video [vid], from memory, the kept captions, or one ask. Null when it has none. Throws [Spent] or [Busy]. */
    private suspend fun wordsOf(c: Context, clipId: String, vid: String, limit: Int): List<SourceAlign.Word>? {
        synchronized(held) { held[vid] }?.let { return it }
        val kept = captions(c)
        val cues = kept.get(vid) ?: run {
            ask(c, clipId, limit)
            val got = runCatching { host(c)?.captionsOf(vid) }.getOrNull()
            if (got == null) return null
            fails = 0
            kept.put(vid, got)
            got
        }
        val ws = SourceAlign.words(cues)
        synchronized(held) {
            held[vid] = ws
            while (held.size > HELD) held.remove(held.keys.first())
        }
        return ws
    }

    /** The description's and YouTube's hints for [clip], read once. */
    private suspend fun hints(c: Context, clip: Clip, limit: Int): SourceMap {
        val m = get(c, clip.id) ?: SourceMap(clip.id)
        if (m.hintsRead) return m
        val fromText = SourceSignals.fromDescription(clip.description, clip.id)
        var linked = emptyList<SourceSignals.Candidate>()
        var more = emptyList<SourceSignals.Candidate>()
        val h = host(c)
        if (h != null) {
            ask(c, clip.id, limit)
            val facts = runCatching { h.videoFacts(clip.id, full = true) }.getOrNull()
            if (facts != null) {
                linked = facts.linked.map { SourceSignals.Candidate(it, weight = 5, via = SourceSignals.VIA_LINK) }
                if (facts.description.length > clip.description.length) more = SourceSignals.fromDescription(facts.description, clip.id)
            }
        }
        val all = SourceSignals.merge(linked + fromText + more).take(SourceSignals.MAX_CANDIDATES)
        val next = (get(c, clip.id) ?: m).copy(hintsRead = true, hints = all)
        save(c, next)
        return next
    }

    /** The passage around second [t]: its first and last word number in the clip. Empty when it has too few words. */
    internal fun passage(ws: List<SourceAlign.Word>, t: Double): IntRange {
        var r = SourceAlign.range(ws, t - 1.0, t + PROBE_SECONDS)
        if (r.isEmpty() || r.last - r.first + 1 < PROBE_MIN_WORDS) r = SourceAlign.range(ws, t - PROBE_SECONDS, t + 2 * PROBE_SECONDS)
        return if (r.isEmpty() || r.last - r.first + 1 < SourceAlign.LIKELY_WORDS) IntRange.EMPTY else r
    }

    /**
     * Looks up the passage at second [t] of [clip]: kept full videos, hints, then a search. Puts what it finds (or
     * that nothing was found) into the map, and gives it. [limit] is the most asks the map may have spent.
     */
    private suspend fun probe(c: Context, clip: Clip, t: Double, limit: Int, force: Boolean = false): Segment? {
        val ws = clip.words
        get(c, clip.id)?.at(t)?.let { return it }
        val r = passage(ws, t)
        if (r.isEmpty()) {
            // No words here (music, silence): marked as looked at, so the background goes on past it.
            if (!force) (get(c, clip.id) ?: SourceMap(clip.id)).let { m ->
                save(c, m.with(Segment(t, t + PROBE_SECONDS, null, 0.0, ClipOrigin.NONE, "", System.currentTimeMillis())))
            }
            return null
        }
        val p = clip.tokens.subList(r.first, r.last + 1)
        val tried = HashSet<String>()
        var best: Triple<SourceAlign.Hit, String, String>? = null // hit, video id, via

        suspend fun tryVideo(vid: String, via: String): Boolean {
            if (vid == clip.id || !tried.add(vid)) return false
            val vw = wordsOf(c, clip.id, vid, limit) ?: return false
            val hit = SourceAlign.align(p, vw.map { it.w }) ?: return false
            if (SourceAlign.status(hit) == ClipOrigin.NONE) return false
            if (best == null || hit.confidence > best!!.first.confidence) best = Triple(hit, vid, via)
            return SourceAlign.status(hit) == ClipOrigin.CONFIRMED
        }

        try {
            val m = hints(c, clip, limit)
            // Full videos already found for this clip first: no search, often no ask at all.
            for (o in m.origins) if (tryVideo(o.videoId, SourceSignals.VIA_SAME)) break
            // Hints: a time stamp near this place first.
            if (best?.let { SourceAlign.status(it.first) } != ClipOrigin.CONFIRMED) {
                val order = m.hints.sortedWith(compareBy<SourceSignals.Candidate> { h -> if (h.compT >= 0) kotlin.math.abs(h.compT - t) else 1e9 }.thenByDescending { it.weight })
                for (h in order) if (tryVideo(h.videoId, h.via)) break
            }
            if (best?.let { SourceAlign.status(it.first) } != ClipOrigin.CONFIRMED) search(c, clip, p, t, limit, tried) { v, via -> tryVideo(v, via) }
        } catch (e: Busy) {
            // Not looked at to the end: never marked as nothing found.
            if (best == null) return null
        } catch (e: Spent) {
            if (best == null) return null
        }

        val b = best
        val now = System.currentTimeMillis()
        val m0 = get(c, clip.id) ?: SourceMap(clip.id)
        if (b == null) {
            // Nothing: this stretch is marked as looked at, so the background goes on past it.
            val none = Segment(ws[r.first].t, ws[r.last].t + 0.5, null, 0.0, ClipOrigin.NONE, "", now)
            save(c, m0.with(none).copy(resolvedAt = now))
            return null
        }
        val (hit, vid, via) = b
        val vw = runCatching { wordsOf(c, clip.id, vid, limit + 1) }.getOrNull() ?: return null
        val vt = vw.map { it.w }
        // Followed both ways through the clip, as long as the words keep lining up.
        val (p0, c0) = SourceAlign.extendBack(clip.tokens, vt, r.first + hit.pFrom, hit.cFrom)
        val (p1, _) = SourceAlign.extend(clip.tokens, vt, r.first + hit.pTo, hit.cTo)
        val from = ws[p0].t
        val to = ws.getOrNull(p1 + 1)?.t ?: (ws[p1].t + 1.0)
        val offset = vw[c0].t - from
        val name = named[vid] ?: runCatching {
            ask(c, clip.id, limit + 1)
            host(c)?.videoFacts(vid, full = false)?.let { f -> VideoHit(vid, f.title, f.channel, durationSec = f.durationSec) }
        }.getOrNull()?.also { named[vid] = it }
        val origin = Origin(vid, name?.title.orEmpty(), name?.channel.orEmpty(), vw[c0].t, offset)
        val seg = Segment(from, to, origin, hit.confidence, SourceAlign.status(hit), via, now)
        val m1 = get(c, clip.id) ?: m0
        val origins = (listOf(origin) + m1.origins.filter { it.videoId != vid }).take(HELD)
        var next = m1.with(seg)
        // The words right at [t] did not line up (the part starts a little later): marked as looked at, so the
        // background moves on instead of asking about the same place again.
        if (from > t + 0.5) next = next.with(Segment(t, from, null, 0.0, ClipOrigin.NONE, "", now))
        save(c, next.copy(resolvedAt = now, origins = origins))
        return seg
    }

    private suspend fun search(
        c: Context, clip: Clip, p: List<String>, t: Double, limit: Int, tried: MutableSet<String>,
        tryVideo: suspend (String, String) -> Boolean,
    ) {
        val h = host(c) ?: return
        val speaker = clip.chapters.lastOrNull { it.start <= t + 0.5 }?.title?.let(SourceSignals::speakerOf)
            ?: RealAuthor.fromTitle(clip.title, clip.channel)?.name?.takeIf { SourceRules.realName(it) }
        val used = HashSet<String>()
        repeat(2) {
            val phrase = SourceSignals.rarePhrase(p, 10, used) ?: return
            used += phrase
            ask(c, clip.id, limit)
            val query = "\"$phrase\"" + (speaker?.let { " $it" } ?: "")
            val hits = runCatching { h.findVideos(query, 10) }.getOrDefault(emptyList())
            if (hits.isNotEmpty()) fails = 0
            val mentioned = clip.description.lowercase()
            val pick = hits.filter { it.id != clip.id && it.id !in tried && SourceSignals.worthChecking(it.title, it.channel, it.durationSec, maxOf(60.0, PROBE_SECONDS * 2)) }
                .sortedWith(
                    compareBy<VideoHit> { v -> if (v.channel.isNotBlank() && mentioned.contains(v.channel.lowercase())) 0 else 1 }
                        .thenBy { v -> if (speaker != null && (v.title.contains(speaker, true) || RealAuthor.same(v.channel, speaker))) 0 else 1 }
                        .thenByDescending { it.views },
                )
                .take(SEARCH_HITS)
            pick.forEach { named[it.id] = it }
            for (v in pick) if (tryVideo(v.id, SourceSignals.VIA_SEARCH)) return
        }
    }

    // ---------- highlights ----------

    /**
     * Writes each highlight's full video into it, from the map of item [itemId], once it is known. A highlight whose
     * origin is already the same is left alone, so the note is rewritten once, not on every pass.
     */
    fun fill(context: Context, itemId: String) {
        val host = SourceFinder.host ?: return
        val item = runCatching { host.items().firstOrNull { it.id == itemId } }.getOrNull() ?: return
        val map = get(context.applicationContext, item.videoId.ifBlank { item.id }) ?: return
        for (h in item.highlights) {
            if (h.text.isBlank() || h.picture) continue
            val want = map.originFor(h.startSec, item.title) ?: continue
            if (!changed(h.origin, want)) continue
            host.saveOrigin(item.id, h.id, want)
        }
    }

    /** True when [want] is worth writing over [have]: a new video, a better status, or a place more than a second off. */
    internal fun changed(have: ClipOrigin?, want: ClipOrigin): Boolean {
        if (have == null) return true
        if (have.videoId != want.videoId) return !(have.confirmed && !want.confirmed)
        if (!have.confirmed && want.confirmed) return true
        return kotlin.math.abs(have.t - want.t) > 1.0 || (have.title.isBlank() && want.title.isNotBlank())
    }

    // ---------- opening ----------

    /**
     * Plays the full video at the second that matches second [t] of clip [fromId]: in the app when it has a player
     * (with a way back to the clip), else in ObsiTube, else on YouTube.
     */
    fun open(context: Context, seg: Segment, fromId: String, t: Double) {
        val o = seg.origin ?: return
        val at = (t + o.offset).coerceAtLeast(0.0)
        if (host(context)?.playVideoAt(context, o.videoId, at, fromId, t) == true) return
        if (ObsiApp.Tube.installed(context)) {
            Links.openIn(context, ObsiApp.Tube, o.videoId, at.toLong().toString())
            return
        }
        view(context, ClipOrigin.link(o.videoId, at))
    }

    /** Plays a highlight's full video at its place: in the app, with a way back to the clip at [fromT]; else elsewhere. */
    fun openOrigin(context: Context, o: ClipOrigin, fromT: Double) {
        if (host(context)?.playVideoAt(context, o.videoId, o.t, o.viaId, fromT) == true) return
        if (ObsiApp.Tube.installed(context)) {
            Links.openIn(context, ObsiApp.Tube, o.videoId, o.t.toLong().toString())
            return
        }
        view(context, o.url)
    }

    /** Opens a YouTube search for [words], for "Search YouTube for this line". */
    fun searchYouTube(context: Context, words: String) {
        view(context, "https://www.youtube.com/results?search_query=" + java.net.URLEncoder.encode(words.trim().take(120), "UTF-8"))
    }

    private fun view(context: Context, url: String) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
}
