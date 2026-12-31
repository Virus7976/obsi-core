package app.obsi.core.movie

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import app.obsi.core.ObsiHost
import app.obsi.core.obsidian.VaultNotes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File

/** One film or series from Reel: what its note's frontmatter says. Read only: Reel owns the note. */
@Serializable
data class ReelTitle(
    /** The note's path in the vault, like "Movies/1917 (2019).md". */
    val path: String,
    val modified: Long = 0L,
    val tmdbId: Int = 0,
    /** "film" or "tv". */
    val type: String = "film",
    val title: String = "",
    val year: Int = 0,
    /** "watched", "watchlist", "watching", "abandoned"… as Reel writes it. */
    val status: String = "",
    val rating: Double = 0.0,
    val liked: Boolean = false,
    val lastWatched: String = "",
    val watchCount: Int = 0,
    val runtime: Int = 0,
    val cert: String = "",
    val imdbId: String = "",
    val genres: List<String> = emptyList(),
    val overview: String = "",
    val director: List<String> = emptyList(),
    /** A poster the phone can show: a content:// file in the vault, or a web address. */
    val poster: String = "",
    /** Every viewing, oldest first, as Reel keeps them in `watched`. */
    val viewings: List<Viewing> = emptyList(),
    val cast: List<String> = emptyList(),
    /** Same order as [cast]. */
    val characters: List<String> = emptyList(),
    /** Streaming services in your region. */
    val providers: List<String> = emptyList(),
    val tmdbRating: Double = 0.0,
    val imdbRating: Double = 0.0,
    val imdbVotes: String = "",
    val metacritic: Int = 0,
    val tomatoes: Int = 0,
    val collection: String = "",
    val studios: List<String> = emptyList(),
    /** A YouTube address. */
    val trailer: String = "",
    val releaseDate: String = "",
    val lists: List<String> = emptyList(),
    /** What viewers reported, from DoesTheDogDie. */
    val topics: List<String> = emptyList(),
    /** IMDb's parents guide as the note keeps it: "Violence: Severe" lines. */
    val guide: List<String> = emptyList(),
    val wouldRewatch: Boolean = false,
    /** Series only. */
    val seasons: List<SeasonInfo> = emptyList(),
    val totalEpisodes: Int = 0,
    /** "Ended", "Returning Series"… */
    val showStatus: String = "",
    /** "S3E4". */
    val lastEpisode: String = "",
    val progress: Int = 0,
) {
    val isTv: Boolean get() = type == "tv"

    /** As a film for the film header, with the parents guide added later. */
    fun film(): FilmInfo = FilmInfo(
        tmdbId = tmdbId, imdbId = imdbId, title = title, year = year, runtime = runtime,
        overview = overview, poster = poster, cert = cert, genres = genres,
    )
}

/** One time you watched it. [rating] 0 = no stars that day. */
@Serializable
data class Viewing(val date: String, val rating: Double = 0.0, val rewatch: Boolean = false)

/** A season of a series: how many episodes you have seen of [total]. */
@Serializable
data class SeasonInfo(val n: Int, val seen: Int, val total: Int, val rating: Double = 0.0)

/** A review in a Reel note: a `## 4 Aug 2026 · ★★★★½` heading and the words under it. */
data class ReelReview(val date: String, val rating: Double, val text: String, val episode: String = "")

/**
 * Reel's library, read from the vault, so the phone shows every film and series without opening Reel.
 * Reel's notes are only read here, never written: a rating or a viewing made in this app goes in this
 * app's own movie note, and Reel takes it from there.
 *
 * Reading two hundred notes through Android's file access takes a few seconds, so the list is kept and
 * only notes that changed since are read again.
 */
object ReelLibrary {
    private val _titles = MutableStateFlow<List<ReelTitle>>(emptyList())
    val titles: StateFlow<List<ReelTitle>> = _titles.asStateFlow()
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()
    private val lock = Mutex()
    private var loaded = false

    @Serializable
    private data class Cache(val titles: List<ReelTitle> = emptyList(), val v: Int = 0)

    /** Raised when the kept list holds less than [parse] reads now: then every note is read again once. */
    private const val CACHE_V = 2
    @Volatile private var stale = false

    private fun cacheFile(context: Context) = File(File(context.applicationContext.filesDir, "movies").apply { mkdirs() }, "reel.json")

    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)

    /** The kept list, at once, then an update in the background. Call it as early as you like. */
    fun load(context: Context) {
        if (loaded) return
        loaded = true
        runCatching {
            val f = cacheFile(context)
            if (f.exists()) Movies.json.decodeFromString(Cache.serializer(), f.readText()).let { c -> _titles.value = c.titles; stale = c.v < CACHE_V }
        }
        val app = context.applicationContext
        scope.launch { runCatching { refresh(app) } }
    }

    /** Reads the notes that changed. Does nothing without a linked vault or without Reel. */
    suspend fun refresh(context: Context) = withContext(Dispatchers.IO) {
        load(context)
        lock.withLock {
            _busy.value = true
            try {
                val host = context.applicationContext as? ObsiHost ?: return@withLock
                val s = host.settings.value
                if (!VaultNotes.hasVault(s)) return@withLock
                val folders = folders(context)
                val before = if (stale) emptyMap() else _titles.value.associateBy { it.path }
                val posters = HashMap<String, String>()
                folders.posters.let { p ->
                    VaultNotes.folder(context, s, p, false)?.listFiles()?.forEach { f -> f.name?.let { posters["$p/$it"] = f.uri.toString() } }
                }
                val out = ArrayList<ReelTitle>()
                for (folder in listOf(folders.films, folders.series).distinct()) {
                    val dir = VaultNotes.folder(context, s, folder, false) ?: continue
                    for (f in dir.listFiles()) {
                        val name = f.name ?: continue
                        if (!f.isFile || !name.endsWith(".md")) continue
                        val path = "$folder/$name"
                        val mod = f.lastModified()
                        val old = before[path]
                        if (old != null && old.modified == mod) { out += old; continue }
                        val head = readHead(context, f.uri) ?: continue
                        parse(path, mod, head, posters)?.let { out += it }
                    }
                }
                out.sortBy { it.title.lowercase() }
                _titles.value = out
                // Watchlist changes made here that Reel has now taken are done.
                val films = out.filter { !it.isTv && it.tmdbId > 0 }
                if (Movies.store(context).settle(films.filter { it.status == "watchlist" }.map { it.tmdbId }.toSet(), films.map { it.tmdbId }.toSet())) {
                    MovieMarker.writeWatchlist(context)
                }
                stale = false
                runCatching { cacheFile(context).writeText(Movies.json.encodeToString(Cache.serializer(), Cache(out, CACHE_V))) }
            } finally {
                _busy.value = false
            }
        }
    }

    @Serializable
    private data class Guides(val byImdb: Map<String, List<GuideTopic>> = emptyMap())
    private var guides: MutableMap<String, List<GuideTopic>>? = null

    private fun guidesFile(context: Context) = File(File(context.applicationContext.filesDir, "movies").apply { mkdirs() }, "guides.json")
    private fun guideMap(context: Context): MutableMap<String, List<GuideTopic>> = guides
        ?: runCatching { Movies.json.decodeFromString(Guides.serializer(), guidesFile(context).readText()).byImdb.toMutableMap() }
            .getOrDefault(HashMap()).also { guides = it }

    /** Bumped each time a guide is read, so a filtered list looks again. */
    val guidesRead = kotlinx.coroutines.flow.MutableStateFlow(0)

    /** The parents guide already read for an IMDb title, or null. Never asks IMDb: for filtering a list. */
    fun guideKnown(context: Context, imdbId: String): List<GuideTopic>? =
        if (imdbId.isBlank()) null else synchronized(this) { guideMap(context)[imdbId] }

    /** The parents guide for an IMDb title, kept once read, so it opens at once next time and offline. */
    suspend fun guide(context: Context, imdbId: String): List<GuideTopic> = withContext(Dispatchers.IO) {
        if (imdbId.isBlank()) return@withContext emptyList()
        synchronized(this@ReelLibrary) { guideMap(context)[imdbId] }?.let { return@withContext it }
        val got = ParentsGuide.fetch(imdbId)
        if (got.isNotEmpty()) synchronized(this@ReelLibrary) {
            val map = guideMap(context)
            map[imdbId] = got
            runCatching { guidesFile(context).writeText(Movies.json.encodeToString(Guides.serializer(), Guides(map))) }
            guidesRead.value++
        }
        got
    }

    /**
     * Reads the parents guides a filter needs and does not have yet, a few at a time, nearest the top first. A
     * film that has none on IMDb is remembered too (as empty), so it is not asked again this run.
     */
    suspend fun fillGuides(context: Context, imdbIds: List<String>, most: Int = 60) {
        val asked = askedGuides
        for (id in imdbIds.distinct().filter { it.isNotBlank() && guideKnown(context, it) == null && it !in asked }.take(most)) {
            asked += id
            runCatching { guide(context, id) }
        }
    }
    private val askedGuides = java.util.Collections.synchronizedSet(HashSet<String>())

    /** The one Reel note for this TMDB number, if Reel has it. */
    fun byTmdb(tmdbId: Int): ReelTitle? = if (tmdbId <= 0) null else _titles.value.firstOrNull { it.tmdbId == tmdbId && !it.isTv }

    data class Folders(val films: String, val series: String, val posters: String)

    /** Where Reel keeps its notes: its own settings say, else its defaults. */
    fun folders(context: Context): Folders {
        val json = ReelLink.readData(context)
        fun get(k: String, d: String): String = runCatching {
            ((Movies.json.parseToJsonElement(json) as JsonObject)[k] as? JsonPrimitive)?.contentOrNull
        }.getOrNull()?.trim('/', ' ')?.ifBlank { null } ?: d
        // A folder asked from the phone counts at once; once Reel has it too, the ask is done.
        val st = Movies.store(context)
        val ask = st.settings.value.reelAsk
        val done = ask.filter { (k, v) -> get(k, "") == v }.keys
        if (done.isNotEmpty()) st.setSettings { it.copy(reelAsk = it.reelAsk - done) }
        fun pick(k: String, d: String) = ask[k]?.takeIf { k !in done } ?: get(k, d)
        return Folders(pick("filmFolder", "Movies"), pick("seriesFolder", "Series"), pick("posterFolder", "Movies/_posters"))
    }

    /** The frontmatter of a note, without reading the whole file. */
    private fun readHead(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.openInputStream(uri)!!.bufferedReader().use { r ->
            val sb = StringBuilder()
            var line = r.readLine() ?: return null
            if (line.trim() != "---") return null
            while (true) {
                line = r.readLine() ?: break
                if (line.trim() == "---") break
                sb.append(line).append('\n')
                if (sb.length > 64_000) break
            }
            sb.toString()
        }
    }.getOrNull()

    /** A Reel note from its frontmatter. Null when it is not a Reel title. */
    fun parse(path: String, modified: Long, yaml: String, posters: Map<String, String> = emptyMap()): ReelTitle? {
        val fm = Frontmatter.read(yaml)
        val type = fm.str("type")
        if (type != "film" && type != "tv") return null
        val tmdb = fm.str("tmdb_id").toIntOrNull() ?: 0
        val title = fm.str("title").ifBlank { path.substringAfterLast('/').removeSuffix(".md") }
        val localPoster = fm.str("poster")
        val poster = posters[localPoster] ?: fm.str("poster_url").takeIf { it.startsWith("http") }.orEmpty()
        val people = fm.list("director").ifEmpty { fm.list("creators") }.map { Frontmatter.linkText(it) }
        return ReelTitle(
            path = path, modified = modified, tmdbId = tmdb, type = type, title = title,
            year = (fm.str("year").ifBlank { fm.str("first_air_year") }).toIntOrNull() ?: 0,
            status = fm.str("status"), rating = fm.str("rating").toDoubleOrNull() ?: 0.0,
            liked = fm.str("liked") == "true", lastWatched = fm.str("last_watched_date"),
            watchCount = fm.str("watch_count").toIntOrNull() ?: 0,
            runtime = (fm.str("runtime").ifBlank { fm.str("episode_runtime") }).toIntOrNull() ?: 0,
            cert = fm.str("certification"), imdbId = fm.str("imdb_id"), genres = fm.list("genres"),
            overview = fm.str("overview"), director = people, poster = poster,
            viewings = fm.maps("watched").mapNotNull { m ->
                val d = m["date"].orEmpty().trim()
                if (!Regex("""\d{4}-\d{2}-\d{2}""").matches(d)) null
                else Viewing(d, m["rating"]?.toDoubleOrNull() ?: 0.0, m["rewatch"] == "true")
            }.ifEmpty { fm.list("watched").filter { Regex("""\d{4}-\d{2}-\d{2}""").matches(it) }.map { Viewing(it) } }.sortedBy { it.date },
            cast = fm.list("cast").map { Frontmatter.linkText(it) }, characters = fm.list("characters"),
            providers = fm.list("providers"), tmdbRating = fm.str("tmdb_rating").toDoubleOrNull() ?: 0.0,
            imdbRating = fm.str("imdb_rating").toDoubleOrNull() ?: 0.0, imdbVotes = fm.str("imdb_votes"),
            metacritic = fm.str("metacritic").toIntOrNull() ?: 0, tomatoes = fm.str("rotten_tomatoes").trimEnd('%').toIntOrNull() ?: 0,
            collection = fm.str("collection"), studios = fm.list("production_companies"), trailer = fm.str("trailer"),
            releaseDate = fm.str("release_date"), lists = fm.list("lists"), topics = fm.list("content_topics"), guide = fm.list("parents_guide"),
            wouldRewatch = fm.str("would_rewatch") == "true",
            seasons = fm.maps("seasons").mapNotNull { m ->
                val n = m["n"]?.toIntOrNull() ?: return@mapNotNull null
                SeasonInfo(n, Ranges.count(m["watched"].orEmpty()), m["total"]?.toIntOrNull() ?: 0, m["rating"]?.toDoubleOrNull() ?: 0.0)
            }.filter { it.n > 0 }.sortedBy { it.n },
            totalEpisodes = fm.str("total_episodes").toIntOrNull() ?: 0, showStatus = fm.str("show_status"),
            lastEpisode = fm.str("last_watched_ep"), progress = fm.str("progress").toDoubleOrNull()?.toInt() ?: 0,
        )
    }

    /** The whole note, for its reviews. Null without a vault or when it is gone. */
    suspend fun readNote(context: Context, path: String): String? = withContext(Dispatchers.IO) {
        val host = context.applicationContext as? ObsiHost ?: return@withContext null
        val s = host.settings.value
        val dir = VaultNotes.folder(context, s, path.substringBeforeLast('/', ""), false) ?: return@withContext null
        val file = dir.findFile(path.substringAfterLast('/')) ?: return@withContext null
        runCatching { context.contentResolver.openInputStream(file.uri)!!.bufferedReader().use { it.readText() } }.getOrNull()
    }

    private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")

    /** The reviews in a note's body, newest first. Any `##` heading with a date is one, like Reel reads them. */
    fun reviews(note: String): List<ReelReview> {
        val body = note.replace("\r\n", "\n").replace(Regex("""^---\n[\s\S]*?\n---\n?"""), "")
        val out = ArrayList<ReelReview>()
        var head: String? = null
        val text = StringBuilder()
        fun flush() {
            val h = head ?: return
            head = null
            // Older Reel wrote the dot between date and stars as "Â·".
            val clean = h.replace("Â", "")
            val iso = Regex("""\d{4}-\d{2}-\d{2}""").find(clean)?.value ?: Regex("""(\d{1,2})\s+([A-Za-z]{3})[a-z]*\s+(\d{4})""").find(clean)?.let { m ->
                val mon = MONTHS.indexOf(m.groupValues[2].lowercase()) + 1
                if (mon == 0) null else "%s-%02d-%02d".format(java.util.Locale.ROOT, m.groupValues[3], mon, m.groupValues[1].toInt())
            } ?: return
            val stars = clean.count { it == '★' } + if (clean.contains('½')) 0.5 else 0.0
            val ep = Regex("""^(S\d+E\d+[^·]*?)\s*·\s""").find(clean)?.groupValues?.get(1)?.trim().orEmpty()
            out += ReelReview(iso, stars, text.toString().trim(), ep)
            text.setLength(0)
        }
        for (line in body.lines()) {
            if (line.startsWith("## ")) { flush(); head = line.removePrefix("## ").trim(); text.setLength(0) }
            else if (line.startsWith("# ")) flush()
            else if (head != null) text.append(line).append('\n')
        }
        flush()
        return out.filter { it.text.isNotBlank() || it.rating > 0 }.sortedByDescending { it.date }
    }
}

/** Reel's episode ranges, like "1-5,7-9". */
object Ranges {
    fun count(r: String): Int = r.split(',').sumOf { p ->
        val bits = p.trim().split('-').mapNotNull { it.trim().toIntOrNull() }
        when (bits.size) { 1 -> 1; 2 -> (bits[1] - bits[0] + 1).coerceAtLeast(0); else -> 0 }
    }
}

/**
 * Just enough YAML for frontmatter: `key: value` (quoted or not), and lists of `- item` under a key.
 * Lists of maps (like Reel's `watched`) are skipped; their totals have their own keys.
 */
class Frontmatter private constructor(
    private val scalars: Map<String, String>,
    private val lists: Map<String, List<String>>,
    private val mapLists: Map<String, List<Map<String, String>>> = emptyMap(),
) {
    fun str(k: String): String = scalars[k].orEmpty()
    fun list(k: String): List<String> = lists[k].orEmpty()
    /** A list of maps, like Reel's `watched` or `seasons`. Values deeper than one level are skipped. */
    fun maps(k: String): List<Map<String, String>> = mapLists[k].orEmpty()

    companion object {
        private val KEY = Regex("""^([A-Za-z_][\w-]*):\s*(.*)$""")

        fun read(yaml: String): Frontmatter {
            val scalars = HashMap<String, String>()
            val lists = HashMap<String, MutableList<String>>()
            val maps = HashMap<String, MutableList<MutableMap<String, String>>>()
            var current: String? = null
            var map: MutableMap<String, String>? = null
            var mapIndent = 0
            for (raw in yaml.lines()) {
                if (raw.isBlank()) continue
                val top = !raw.startsWith(" ") && !raw.startsWith("\t") && !raw.startsWith("-")
                if (top) {
                    map = null
                    val m = KEY.find(raw)
                    if (m == null) { current = null; continue }
                    val k = m.groupValues[1]
                    val v = m.groupValues[2].trim()
                    if (v.isEmpty()) { current = k; lists[k] = ArrayList() }
                    else {
                        current = null
                        if (v.startsWith("[{")) maps[k] = splitTop(v.drop(1).dropLast(1)).mapNotNull { flowMap(it)?.toMutableMap() }.toMutableList()
                        else if (v.startsWith("[") && v.endsWith("]")) lists[k] = v.drop(1).dropLast(1).split(',').map { unquote(it.trim()) }.filter { it.isNotEmpty() }.toMutableList()
                        else scalars[k] = unquote(v)
                    }
                    continue
                }
                val k = current ?: continue
                val t = raw.trim()
                val indent = raw.length - raw.trimStart().length
                if (t.startsWith("- ") || t == "-") {
                    val item = t.removePrefix("-").trim()
                    val kv = KEY.find(item)
                    when {
                        // "- {date: 2024-03-11, rating: 4.5}"
                        item.startsWith("{") -> { map = null; flowMap(item)?.let { maps.getOrPut(k) { ArrayList() }.add(it.toMutableMap()) } }
                        // "- date: 2024-03-11" starts a map; the lines under it add to it.
                        kv != null -> {
                            map = mutableMapOf(kv.groupValues[1] to unquote(kv.groupValues[2])).also { maps.getOrPut(k) { ArrayList() }.add(it) }
                            mapIndent = indent + 2
                        }
                        else -> { map = null; lists[k]?.add(unquote(item)) }
                    }
                    continue
                }
                val kv = KEY.find(t)
                val m = map
                if (m != null && kv != null && indent <= mapIndent + 1 && indent >= mapIndent - 1) m[kv.groupValues[1]] = unquote(kv.groupValues[2])
            }
            maps.forEach { (k, v) -> if (lists[k]?.isEmpty() == true) lists.remove(k); if (v.isEmpty()) maps.remove(k) }
            return Frontmatter(scalars, lists, maps)
        }

        /** "a, {b: c}, 'd, e'" split at the commas outside quotes and braces. */
        private fun splitTop(s: String): List<String> {
            val out = ArrayList<String>(); val cur = StringBuilder(); var depth = 0; var q: Char? = null
            for (c in s) {
                when {
                    q != null -> { if (c == q) q = null; cur.append(c) }
                    c == '"' || c == '\'' -> { q = c; cur.append(c) }
                    c == '{' || c == '[' -> { depth++; cur.append(c) }
                    c == '}' || c == ']' -> { depth--; cur.append(c) }
                    c == ',' && depth == 0 -> { out += cur.toString().trim(); cur.setLength(0) }
                    else -> cur.append(c)
                }
            }
            if (cur.isNotBlank()) out += cur.toString().trim()
            return out
        }

        /** "{date: 2024-03-11, rating: 4.5}" as a map. */
        private fun flowMap(s: String): Map<String, String>? {
            val v = s.trim()
            if (!v.startsWith("{") || !v.endsWith("}")) return null
            return splitTop(v.drop(1).dropLast(1)).mapNotNull { p ->
                val i = p.indexOf(':'); if (i <= 0) null else unquote(p.substring(0, i)) to unquote(p.substring(i + 1))
            }.toMap()
        }

        fun unquote(v: String): String {
            val s = v.trim()
            if (s.length >= 2 && ((s.startsWith('"') && s.endsWith('"')) || (s.startsWith('\'') && s.endsWith('\'')))) {
                val inner = s.substring(1, s.length - 1)
                return if (s.startsWith('"')) inner.replace("\\\"", "\"").replace("\\\\", "\\") else inner.replace("''", "'")
            }
            return s
        }

        /** "[[People/Sam Mendes|Sam Mendes]]" -> "Sam Mendes". */
        fun linkText(v: String): String {
            val m = Regex("""^\[\[([^\]|]+)(?:\|([^\]]+))?]]$""").find(v.trim()) ?: return v
            return m.groupValues[2].ifBlank { m.groupValues[1].substringAfterLast('/') }
        }
    }
}
