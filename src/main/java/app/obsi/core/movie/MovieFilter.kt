package app.obsi.core.movie

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

/**
 * One filter for every list of films: Watched, Watchlist, Series, Discover, search, Quotes, Diary, Stats, a person's
 * films and More like this all narrow the same way, so a filter set once holds wherever you look.
 *
 * Only a KNOWN fact outside the filter hides a film: one whose genre, rating or parents guide is not known yet stays,
 * so a filter never empties a list just because the facts are still coming in. [guideKnownOnly] turns that off for
 * the parents guide, for a parent who wants to see only films checked.
 */
@Serializable
data class MovieFilter(
    val genres: Set<String> = emptySet(),
    val yearFrom: Int = 0,
    val yearTo: Int = 0,
    /** IMDb rating at least. 0: any. */
    val imdbMin: Double = 0.0,
    /** Your own rating at least, out of 5. 0: any. */
    val myMin: Double = 0.0,
    /** Minutes at most. 0: any. */
    val maxRuntime: Int = 0,
    /** The ratings allowed, like "PG", "PG-13". Empty: all. */
    val certs: Set<String> = emptySet(),
    val providers: Set<String> = emptySet(),
    /** "watched", "watchlist", "watching", "abandoned". Empty: all. Series mixes these. */
    val statuses: Set<String> = emptySet(),
    val lists: Set<String> = emptySet(),
    val likedOnly: Boolean = false,
    /** Parents guide: the strongest level allowed per topic short name ("Sex", "Violence", "Language", "Drugs", "Scary"), 0 none … 2 moderate. */
    val guideMax: Map<String, Int> = emptyMap(),
    val guideKnownOnly: Boolean = false,
) {
    /** How many filters are on: shown on the Filter chip. */
    val count: Int get() = listOf(
        genres.isNotEmpty(), yearFrom > 0 || yearTo > 0, imdbMin > 0, myMin > 0, maxRuntime > 0, certs.isNotEmpty(),
        providers.isNotEmpty(), statuses.isNotEmpty(), lists.isNotEmpty(), likedOnly,
    ).count { it } + guideMax.size + (if (guideKnownOnly) 1 else 0)

    val isEmpty: Boolean get() = count == 0
    val usesGuide: Boolean get() = guideMax.isNotEmpty() || guideKnownOnly

    /** What one film is known to be. Empty or 0 means not known. */
    data class Facts(
        val genres: List<String> = emptyList(),
        val year: Int = 0,
        val imdb: Double = 0.0,
        val mine: Double = 0.0,
        val runtime: Int = 0,
        val cert: String = "",
        val providers: List<String> = emptyList(),
        val status: String = "",
        val lists: List<String> = emptyList(),
        val liked: Boolean = false,
        /** Null: the guide is not known yet. */
        val guide: List<GuideTopic>? = null,
    )

    fun keeps(f: Facts): Boolean {
        if (genres.isNotEmpty() && f.genres.isNotEmpty() && f.genres.none { g -> genres.any { it.equals(g, true) } }) return false
        if (yearFrom > 0 && f.year in 1 until yearFrom) return false
        if (yearTo > 0 && f.year > yearTo) return false
        if (imdbMin > 0 && f.imdb > 0 && f.imdb < imdbMin) return false
        // Your own rating is always known for a film you rated; one you never rated is not "low".
        if (myMin > 0 && (f.mine <= 0 || f.mine < myMin)) return false
        if (maxRuntime > 0 && f.runtime > maxRuntime) return false
        if (certs.isNotEmpty() && f.cert.isNotBlank() && certs.none { it.equals(f.cert.trim(), true) }) return false
        if (providers.isNotEmpty() && f.providers.none { p -> providers.any { it.equals(p, true) } }) return false
        if (statuses.isNotEmpty() && f.status.isNotBlank() && statuses.none { it.equals(f.status, true) }) return false
        if (lists.isNotEmpty() && f.lists.none { l -> lists.any { it.equals(l, true) } }) return false
        if (likedOnly && !f.liked) return false
        if (usesGuide) {
            val g = f.guide?.takeIf { it.isNotEmpty() }
            if (g == null) return !guideKnownOnly
            for ((topic, max) in guideMax) {
                val rank = g.firstOrNull { it.short.equals(topic, true) }?.rank ?: -1
                if (rank < 0) { if (guideKnownOnly) return false else continue }
                if (rank > max) return false
            }
        }
        return true
    }

    companion object {
        /** The parents guide topics, in the order IMDb lists them. */
        val GUIDE_TOPICS = listOf("Sex", "Violence", "Language", "Drugs", "Scary")
        val GUIDE_LEVELS = listOf("None", "Mild", "Moderate")
        val IMDB_STEPS = listOf(0.0, 6.0, 6.5, 7.0, 7.5, 8.0)
        val MY_STEPS = listOf(0.0, 3.0, 3.5, 4.0, 4.5)
        val RUNTIME_STEPS = listOf(0, 90, 120, 150)
        val FILM_CERTS = listOf("G", "PG", "PG-13", "R", "NC-17")
        val TV_CERTS = listOf("TV-Y", "TV-Y7", "TV-G", "TV-PG", "TV-14", "TV-MA")

        /** The facts of a film on your shelf. [imdb] and [guide] come from the app's caches. */
        fun factsOf(i: MovieShelf.Item, imdb: Double, guide: List<GuideTopic>?): Facts {
            val film = i.film()
            return Facts(
                genres = i.reel?.genres?.takeIf { it.isNotEmpty() } ?: film?.genres.orEmpty(),
                year = i.year,
                imdb = imdb,
                mine = i.rating,
                runtime = i.runtime,
                cert = i.cert,
                providers = i.reel?.providers.orEmpty(),
                status = i.status,
                lists = i.reel?.lists.orEmpty(),
                liked = i.liked,
                guide = film?.guide?.takeIf { it.isNotEmpty() } ?: guide
                    ?: i.reel?.guide?.let { ParentsGuide.fromFrontmatter(it) }?.takeIf { it.isNotEmpty() },
            )
        }

        /** The facts of a film that is not yours yet (Discover, a person's films, More like this). */
        fun factsOf(f: FilmInfo, imdb: Double, guide: List<GuideTopic>?): Facts = Facts(
            genres = f.genres, year = f.year, imdb = imdb, runtime = f.runtime, cert = f.cert,
            guide = f.guide.takeIf { it.isNotEmpty() } ?: guide,
        )
    }
}

/** The one filter, kept between visits. */
object MovieFilters {
    private val _current = MutableStateFlow(MovieFilter())
    val current: StateFlow<MovieFilter> = _current
    private var loaded = false

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("movie-filter", Context.MODE_PRIVATE)

    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        val p = prefs(ctx)
        val saved = p.getString("filter", null)?.let { runCatching { Movies.json.decodeFromString(MovieFilter.serializer(), it) }.getOrNull() }
        // The IMDb floor of earlier versions becomes the filter's IMDb rating.
        val floor = ctx.applicationContext.getSharedPreferences("imdb-floor", Context.MODE_PRIVATE).getFloat("min", 0f).toDouble()
        _current.value = saved ?: MovieFilter(imdbMin = floor)
    }

    fun set(ctx: Context, f: MovieFilter) {
        _current.value = f
        prefs(ctx).edit().putString("filter", Movies.json.encodeToString(MovieFilter.serializer(), f)).apply()
    }
}
