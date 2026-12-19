package app.obsi.core.movie

import android.content.Context
import app.obsi.core.data.Secrets

/**
 * Every subtitle source you have a key for, used in turn: Wyzie Subs first (1,000 a day), then
 * OpenSubtitles (5 a day, or 20 signed in). When one is used up for the day, or finds nothing, the next
 * one is tried, so you do not run out.
 */
object SubtitleSources {
    data class Hit(val source: String, val ref: String, val title: String, val year: Int, val release: String, val downloads: Int) {
        val label: String get() = "$source · " + release.take(60)
    }

    const val WYZIE = "Wyzie Subs"
    const val OPEN = "OpenSubtitles"

    internal class Keys(val tmdb: String, val wyzie: String, val open: String, val user: String, val pass: String)
    internal fun keys(context: Context): Keys {
        val s = Movies.store(context).settings.value
        return Keys(
            Secrets.open(s.tmdbKey).ifBlank { builtIn(context, "obsi_tmdb_key") },
            Secrets.open(s.wyzieKey).ifBlank { builtIn(context, "obsi_wyzie_key") },
            Secrets.open(s.apiKey).ifBlank { builtIn(context, "obsi_os_key") },
            s.osUser, Secrets.open(s.osPass),
        )
    }

    /** A key the app was built with (see res/values/obsi_movie_keys.xml), or "". A key you type always wins. */
    fun builtIn(context: Context, name: String): String = runCatching {
        val id = context.resources.getIdentifier(name, "string", context.packageName)
        if (id == 0) "" else context.getString(id).trim()
    }.getOrDefault("")

    /** The TMDB key to use: yours, else the built-in one. "" when there is none. */
    fun tmdbKey(context: Context): String = keys(context).tmdb

    /** True when the app came with its own key for [name], so you need not make one. */
    fun hasBuiltIn(context: Context, name: String): Boolean = builtIn(context, name).isNotBlank()

    /** True when at least one subtitle source can be asked. */
    fun any(context: Context): Boolean = keys(context).let { it.wyzie.isNotBlank() || it.open.isNotBlank() }

    /** The names of the sources you have keys for, like "Wyzie Subs and OpenSubtitles". */
    fun names(context: Context): String = keys(context).let { k ->
        listOfNotNull(WYZIE.takeIf { k.wyzie.isNotBlank() }, OPEN.takeIf { k.open.isNotBlank() }).joinToString(" and ")
    }

    // A sign-in lasts a day; asking again each time would spend requests.
    @Volatile private var token: Pair<String, Long>? = null
    private suspend fun open(k: Keys): OpenSubtitles {
        if (k.user.isBlank() || k.pass.isBlank()) return OpenSubtitles(k.open)
        val t = token?.takeIf { System.currentTimeMillis() - it.second < 20 * 3600_000L }?.first
            ?: runCatching { OpenSubtitles(k.open).login(k.user, k.pass) }.getOrNull()?.also { token = it to System.currentTimeMillis() }
        return OpenSubtitles(k.open, t.orEmpty())
    }

    /**
     * The movie's TMDB number: the one it has, or the one TMDB is sure of for its name and year. It is
     * kept on the movie. 0 when not known.
     */
    suspend fun tmdbId(context: Context, m: Movie): Int {
        if (m.tmdbId > 0) return m.tmdbId
        // A series' number is never guessed from a movie search.
        if (m.show) return 0
        val k = keys(context)
        if (k.tmdb.isBlank()) return 0
        val f = runCatching { Tmdb.sure(Tmdb(k.tmdb).search(m.title, m.year), m.title, m.year) }.getOrNull() ?: return 0
        Movies.store(context).edit(m.id) { it.copy(tmdbId = f.id, year = if (it.year == 0) f.year else it.year) }
        return f.id
    }

    /** Subtitles from every source, best first. Throws the first problem only when every source failed. */
    suspend fun search(context: Context, m: Movie, title: String = m.title, year: Int = m.year): List<Hit> {
        val k = keys(context)
        val lang = m.lang.ifBlank { Movies.store(context).settings.value.lang }
        val id = if (title == m.title && year == m.year) tmdbId(context, m) else 0
        val out = ArrayList<Hit>()
        var problem: Exception? = null
        // With no TMDB number, the IMDb number finds the exact movie too.
        val imdb = if (title == m.title && year == m.year) m.imdbId.ifBlank { m.film?.imdbId.orEmpty() } else ""
        val ref = if (id > 0) id.toString() else imdb
        if (k.wyzie.isNotBlank() && ref.isNotBlank()) runCatching { Wyzie(k.wyzie).search(ref, lang, m.season, m.episode) }
            .onSuccess { l -> l.take(15).mapTo(out) { Hit(WYZIE, it.url, title, year, it.release, it.downloads) } }.onFailure { problem = it as? Exception }
        if (k.open.isNotBlank()) runCatching { open(k).search(title, year, lang, id, m.season, m.episode, imdb) }
            .onSuccess { l -> l.mapTo(out) { Hit(OPEN, it.fileId.toString(), it.title, it.year, it.release, it.downloads) } }.onFailure { problem = problem ?: it as? Exception }
        if (out.isEmpty()) problem?.let { throw it }
        return out
    }

    suspend fun download(context: Context, hit: Hit): String {
        val k = keys(context)
        return when (hit.source) {
            WYZIE -> Wyzie(k.wyzie).download(hit.ref)
            else -> open(k).download(hit.ref.toLong())
        }
    }

    /**
     * Gets subtitles for [m] by itself: the best file from the first source that has one and still
     * has downloads left today. [keep] stores a file and says whether it was good. False when none was.
     */
    suspend fun fetch(context: Context, m: Movie, keep: (text: String, label: String) -> Boolean): Boolean {
        val hits = runCatching { search(context, m) }.getOrNull() ?: return false
        // The best of each source first: a used-up source fails every file, so move on to the next source.
        val order = (hits.distinctBy { it.source } + hits).distinct().take(5)
        for (h in order) {
            val text = runCatching { download(context, h) }.getOrNull() ?: continue
            if (text.isNotBlank() && keep(text, h.label)) return true
        }
        return false
    }
}
