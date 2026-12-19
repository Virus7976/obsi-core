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
) {
    val isTv: Boolean get() = type == "tv"

    /** As a film for the film header, with the parents guide added later. */
    fun film(): FilmInfo = FilmInfo(
        tmdbId = tmdbId, imdbId = imdbId, title = title, year = year, runtime = runtime,
        overview = overview, poster = poster, cert = cert, genres = genres,
    )
}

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
    private data class Cache(val titles: List<ReelTitle> = emptyList())

    private fun cacheFile(context: Context) = File(File(context.applicationContext.filesDir, "movies").apply { mkdirs() }, "reel.json")

    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)

    /** The kept list, at once, then an update in the background. Call it as early as you like. */
    fun load(context: Context) {
        if (loaded) return
        loaded = true
        runCatching {
            val f = cacheFile(context)
            if (f.exists()) _titles.value = Movies.json.decodeFromString(Cache.serializer(), f.readText()).titles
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
                val before = _titles.value.associateBy { it.path }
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
                runCatching { cacheFile(context).writeText(Movies.json.encodeToString(Cache.serializer(), Cache(out))) }
            } finally {
                _busy.value = false
            }
        }
    }

    @Serializable
    private data class Guides(val byImdb: Map<String, List<GuideTopic>> = emptyMap())
    private var guides: MutableMap<String, List<GuideTopic>>? = null

    /** The parents guide for an IMDb title, kept once read, so it opens at once next time and offline. */
    suspend fun guide(context: Context, imdbId: String): List<GuideTopic> = withContext(Dispatchers.IO) {
        if (imdbId.isBlank()) return@withContext emptyList()
        val f = File(File(context.applicationContext.filesDir, "movies").apply { mkdirs() }, "guides.json")
        val map = guides ?: runCatching { Movies.json.decodeFromString(Guides.serializer(), f.readText()).byImdb.toMutableMap() }
            .getOrDefault(HashMap()).also { guides = it }
        map[imdbId]?.let { return@withContext it }
        val got = ParentsGuide.fetch(imdbId)
        if (got.isNotEmpty()) {
            map[imdbId] = got
            runCatching { f.writeText(Movies.json.encodeToString(Guides.serializer(), Guides(map))) }
        }
        got
    }

    /** The one Reel note for this TMDB number, if Reel has it. */
    fun byTmdb(tmdbId: Int): ReelTitle? = if (tmdbId <= 0) null else _titles.value.firstOrNull { it.tmdbId == tmdbId && !it.isTv }

    data class Folders(val films: String, val series: String, val posters: String)

    /** Where Reel keeps its notes: its own settings say, else its defaults. */
    fun folders(context: Context): Folders {
        val json = ReelLink.readData(context)
        fun get(k: String, d: String): String = runCatching {
            ((Movies.json.parseToJsonElement(json) as JsonObject)[k] as? JsonPrimitive)?.contentOrNull
        }.getOrNull()?.trim('/', ' ')?.ifBlank { null } ?: d
        return Folders(get("filmFolder", "Movies"), get("seriesFolder", "Series"), get("posterFolder", "Movies/_posters"))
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
        )
    }
}

/**
 * Just enough YAML for frontmatter: `key: value` (quoted or not), and lists of `- item` under a key.
 * Lists of maps (like Reel's `watched`) are skipped; their totals have their own keys.
 */
class Frontmatter private constructor(private val scalars: Map<String, String>, private val lists: Map<String, List<String>>) {
    fun str(k: String): String = scalars[k].orEmpty()
    fun list(k: String): List<String> = lists[k].orEmpty()

    companion object {
        private val KEY = Regex("""^([A-Za-z_][\w-]*):\s*(.*)$""")

        fun read(yaml: String): Frontmatter {
            val scalars = HashMap<String, String>()
            val lists = HashMap<String, MutableList<String>>()
            var current: String? = null
            for (raw in yaml.lines()) {
                if (raw.isBlank()) continue
                val top = !raw.startsWith(" ") && !raw.startsWith("\t") && !raw.startsWith("-")
                if (top) {
                    val m = KEY.find(raw)
                    if (m == null) { current = null; continue }
                    val k = m.groupValues[1]
                    val v = m.groupValues[2].trim()
                    if (v.isEmpty()) { current = k; lists[k] = ArrayList() }
                    else {
                        current = null
                        if (v.startsWith("[") && v.endsWith("]")) lists[k] = v.drop(1).dropLast(1).split(',').map { unquote(it.trim()) }.filter { it.isNotEmpty() }.toMutableList()
                        else scalars[k] = unquote(v)
                    }
                    continue
                }
                val k = current ?: continue
                val t = raw.trim()
                // "- item" is a list item; "- date: …" starts a map, which is skipped.
                if (t.startsWith("- ") && !KEY.matches(t.removePrefix("- ").trim())) lists[k]?.add(unquote(t.removePrefix("- ").trim()))
            }
            return Frontmatter(scalars, lists)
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
