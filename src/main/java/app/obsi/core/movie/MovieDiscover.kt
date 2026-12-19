package app.obsi.core.movie

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Calendar

/**
 * Films to watch next, from TMDB, as a feed that never ends.
 *
 * It used to be three rows of twenty, fetched at once: the page ended and that was all. Now there is a
 * long plan of rows: more like the films you rated highly, what is on now, your genres, your genres by
 * decade, the best of each year, and then popular films, paged forever. Rows are fetched as you scroll
 * down to them, and each row fetches its next page as you scroll it sideways.
 *
 * The feed lives here, not in the screen, so opening a film and coming back finds it as you left it.
 * Films on your shelf, and films you said "Not interested" to, are left out. A film is shown once.
 * Needs a TMDB key; without one there is nothing.
 */
object MovieDiscover {
    /** Where a row's films come from: a TMDB list [path] with [params]. */
    data class Source(
        val id: String,
        val title: String,
        val path: String,
        val params: Map<String, String> = emptyMap(),
        /** One short line on why it is here, or "". */
        val reason: String = "",
        val firstPage: Int = 1,
    )

    data class Row(
        val source: Source,
        val films: List<Tmdb.Film> = emptyList(),
        val next: Int = 1,
        val done: Boolean = false,
        val loading: Boolean = false,
        /** Pages in a row that brought nothing new. Three ends the row. */
        val misses: Int = 0,
    ) {
        val id: String get() = source.id
        val title: String get() = source.title
    }

    data class Feed(
        val rows: List<Row> = emptyList(),
        /** Rows are being added at the bottom. */
        val loading: Boolean = false,
        /** Why the feed is empty: "key", "offline", "empty", or "". */
        val problem: String = "",
        val started: Boolean = false,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val _feed = MutableStateFlow(Feed())
    val feed: StateFlow<Feed> = _feed.asStateFlow()

    private var plan: List<Source> = emptyList()
    @Volatile private var planned = 0
    private var salt = 0
    private var builtAt = 0L
    private val seen = HashSet<String>()
    @Volatile private var have: Set<String> = emptySet()

    private fun keyOf(f: Tmdb.Film) = (if (f.tv) "t" else "m") + f.id
    private fun keyOf(i: MovieShelf.Item) = (if (i.isTv) "t" else "m") + i.tmdbId

    /** Seeds: your best-rated or liked films, newest first. */
    fun seeds(shelf: List<MovieShelf.Item>): List<MovieShelf.Item> =
        shelf.filter { it.tmdbId > 0 && !it.isTv && (it.rating >= 4.0 || it.liked) }.sortedByDescending { it.last }.take(8)

    private fun seriesSeeds(shelf: List<MovieShelf.Item>) =
        shelf.filter { it.tmdbId > 0 && it.isTv && (it.rating >= 4.0 || it.liked) }.sortedByDescending { it.last }.take(3)

    /** TMDB's film genres. Reel writes the names; TMDB filters by number. */
    val genres: Map<String, Int> = linkedMapOf(
        "action" to 28, "adventure" to 12, "animation" to 16, "comedy" to 35, "crime" to 80, "documentary" to 99,
        "drama" to 18, "family" to 10751, "fantasy" to 14, "history" to 36, "horror" to 27, "music" to 10402,
        "mystery" to 9648, "romance" to 10749, "science fiction" to 878, "sci-fi" to 878, "thriller" to 53,
        "war" to 10752, "western" to 37,
    )

    /** Your genres, most loved first: films you rated well count more, films you only watched count a little. */
    fun tasteGenres(shelf: List<MovieShelf.Item>): List<Pair<String, Int>> {
        val score = HashMap<Int, Double>()
        val name = HashMap<Int, String>()
        for (i in shelf) {
            if (i.isTv) continue
            val w = when {
                i.rating >= 4.0 || i.liked -> 3.0
                i.rating >= 3.0 -> 1.5
                i.rating > 0.0 -> 0.0
                i.last.isNotBlank() || i.watchCount > 0 -> 1.0
                else -> 0.0
            }
            if (w <= 0.0) continue
            for (g in i.film()?.genres.orEmpty()) {
                val id = genres[g.trim().lowercase()] ?: continue
                score[id] = (score[id] ?: 0.0) + w
                name.putIfAbsent(id, g.trim().let { if (it.equals("science fiction", true)) "Sci-fi" else it })
            }
        }
        return score.entries.sortedByDescending { it.value }.map { name[it.key]!! to it.key }
    }

    /**
     * Every row this shelf can make, in order. Personal rows come first and are mixed with the broad ones,
     * so the top of the feed is never five rows of the same kind. The list is long; [tail] carries on past it.
     */
    fun plan(shelf: List<MovieShelf.Item>, salt: Int = 0): List<Source> {
        val at = 1 + salt
        val pop = mapOf("sort_by" to "popularity.desc", "vote_count.gte" to "150")
        val personal = ArrayList<Source>()
        for (s in seeds(shelf)) personal += Source("rec-${s.tmdbId}", "Because you liked ${s.title}", "movie/${s.tmdbId}/recommendations")
        for (s in seriesSeeds(shelf)) personal += Source("rect-${s.tmdbId}", "Because you liked ${s.title}", "tv/${s.tmdbId}/recommendations")
        val taste = tasteGenres(shelf).take(8)
        taste.forEachIndexed { n, (g, id) ->
            personal += Source("genre-$id", "Highly rated ${g.lowercase()}", "discover/movie",
                pop + mapOf("with_genres" to "$id", "vote_average.gte" to "7"), if (n == 0) "Your most-watched genre" else "", at)
        }
        val broad = listOf(
            Source("trending", "Trending this week", "trending/movie/week", firstPage = at),
            Source("cinemas", "In cinemas now", "movie/now_playing", firstPage = at),
            Source("top", "Acclaimed films you have missed", "movie/top_rated", firstPage = at),
            Source("tv-trending", "Series everyone is watching", "trending/tv/week", firstPage = at),
            Source("upcoming", "Coming soon", "movie/upcoming", firstPage = at),
            Source("tv-top", "Acclaimed series", "tv/top_rated", firstPage = at),
            Source("gems", "Loved, but not famous", "discover/movie",
                mapOf("sort_by" to "vote_average.desc", "vote_count.gte" to "300", "vote_count.lte" to "3000", "vote_average.gte" to "7.3"), firstPage = at),
        )
        // Two personal rows, then a broad one.
        val out = ArrayList<Source>()
        val p = personal.iterator()
        val b = broad.iterator()
        while (p.hasNext() || b.hasNext()) {
            repeat(2) { if (p.hasNext()) out += p.next() }
            if (b.hasNext()) out += b.next()
        }
        val decades = listOf(2020, 2010, 2000, 1990, 1980, 1970)
        for (d in decades) for ((g, id) in taste.take(5)) {
            out += Source("genre-$id-$d", "$g from the ${d.toString().takeLast(2)}s", "discover/movie",
                pop + mapOf("with_genres" to "$id", "primary_release_date.gte" to "$d-01-01", "primary_release_date.lte" to "${d + 9}-12-31"), firstPage = at)
        }
        return out
    }

    /**
     * Row [n] past the end of the plan, for ever: the best of each year going back, mixed with deeper
     * pages of what is popular. So the feed never ends, even on a phone with nothing rated yet.
     */
    fun tail(n: Int, salt: Int = 0, thisYear: Int = Calendar.getInstance().get(Calendar.YEAR)): Source {
        val year = thisYear - 1 - n / 2
        return if (n % 2 == 0 && year >= 1930) {
            Source("year-$year", "Best of $year", "discover/movie",
                mapOf("primary_release_year" to "$year", "sort_by" to "vote_count.desc"), firstPage = 1 + salt)
        } else {
            Source("more-$n", if (n <= 1) "More to look at" else "Still more", "discover/movie",
                mapOf("sort_by" to "popularity.desc", "vote_count.gte" to "100"), firstPage = 1 + salt + n * 3)
        }
    }

    private fun sourceAt(i: Int): Source = if (i < plan.size) plan[i] else tail(i - plan.size, salt)

    private fun dismissed(context: Context): Set<String> =
        context.getSharedPreferences("obsi-movie-discover", Context.MODE_PRIVATE).getStringSet("hidden", emptySet()).orEmpty()

    private fun fresh(context: Context, films: List<Tmdb.Film>): List<Tmdb.Film> {
        val hidden = dismissed(context)
        return synchronized(seen) {
            films.filter { f -> val k = keyOf(f); k !in have && k !in hidden && f.poster.isNotBlank() && seen.add(k) }
        }
    }

    /**
     * Shows the feed. A feed made in the last 30 minutes is kept as it is, scrolled rows and all; films
     * added to your shelf since are taken out of it.
     */
    fun start(context: Context, shelf: List<MovieShelf.Item>) {
        val ctx = context.applicationContext
        have = shelf.filter { it.tmdbId > 0 }.map(::keyOf).toSet()
        val f = _feed.value
        if (f.started && (f.rows.isNotEmpty() || f.loading) && System.currentTimeMillis() - builtAt < 30 * 60_000L) {
            val now = have
            _feed.update { s -> s.copy(rows = s.rows.map { r -> r.copy(films = r.films.filter { keyOf(it) !in now }) }) }
            return
        }
        build(ctx, shelf)
    }

    /** New picks: every row moves on to titles you have not seen here. */
    fun refresh(context: Context, shelf: List<MovieShelf.Item>) {
        salt += 1
        build(context.applicationContext, shelf)
    }

    private fun build(ctx: Context, shelf: List<MovieShelf.Item>) {
        if (SubtitleSources.tmdbKey(ctx).isBlank()) { _feed.value = Feed(started = true, problem = "key"); return }
        plan = plan(shelf, salt)
        planned = 0
        synchronized(seen) { seen.clear() }
        builtAt = System.currentTimeMillis()
        _feed.value = Feed(started = true, loading = true)
        load(ctx, 4)
    }

    /** Adds rows at the bottom. Called as you near the end of the feed. */
    fun more(context: Context) {
        if (_feed.value.loading || !_feed.value.started) return
        _feed.update { it.copy(loading = true) }
        load(context.applicationContext, 3)
    }

    private fun load(ctx: Context, count: Int) {
        scope.launch {
            mutex.withLock {
                val key = SubtitleSources.tmdbKey(ctx)
                if (key.isBlank()) { _feed.update { it.copy(loading = false, problem = "key") }; return@withLock }
                val api = Tmdb(key)
                var added = 0
                var tries = 0
                var failed = 0
                // Rows that come back empty (every film already yours) are skipped, so a few more are tried.
                while (added < count && tries < count + 8) {
                    val batch = (0 until (count - added)).map { sourceAt(planned + it) }
                    planned += batch.size
                    tries += batch.size
                    val pages = batch.map { s ->
                        async { s to runCatching { api.page(s.path, s.firstPage, s.params) }.getOrNull() }
                    }.awaitAll()
                    var failedNow = 0
                    val rows = pages.mapNotNull { (s, page) ->
                        if (page == null) { failedNow++; return@mapNotNull null }
                        val films = fresh(ctx, page.films)
                        if (films.isEmpty()) null
                        else Row(s, films, next = s.firstPage + 1, done = s.firstPage >= page.pages)
                    }
                    failed += failedNow
                    added += rows.size
                    if (rows.isNotEmpty()) _feed.update { f -> f.copy(rows = f.rows + rows, problem = "") }
                    // Offline: give the rows back to the plan and stop, so scrolling again tries them again.
                    if (failedNow == batch.size) { planned -= batch.size; break }
                }
                _feed.update { f ->
                    f.copy(loading = false, problem = if (f.rows.isEmpty()) (if (failed > 0) "offline" else "empty") else "")
                }
            }
        }
    }

    /** Fetches the next page of one row. Called as you scroll near its end. */
    fun next(context: Context, rowId: String) {
        val ctx = context.applicationContext
        val row = _feed.value.rows.firstOrNull { it.id == rowId } ?: return
        if (row.loading || row.done) return
        setRow(rowId) { it.copy(loading = true) }
        scope.launch {
            val key = SubtitleSources.tmdbKey(ctx)
            val page = if (key.isBlank()) null else runCatching { Tmdb(key).page(row.source.path, row.next, row.source.params) }.getOrNull()
            if (page == null) { setRow(rowId) { it.copy(loading = false) }; return@launch }
            val films = fresh(ctx, page.films)
            setRow(rowId) { r ->
                val misses = if (films.isEmpty()) r.misses + 1 else 0
                r.copy(films = r.films + films, next = r.next + 1, loading = false, misses = misses, done = r.next >= page.pages || misses >= 3)
            }
        }
    }

    private fun setRow(id: String, change: (Row) -> Row) =
        _feed.update { f -> f.copy(rows = f.rows.map { if (it.id == id) change(it) else it }) }

    /** "Not interested": the film leaves the feed and does not come back. */
    fun dismiss(context: Context, film: FilmInfo) {
        val k = (if (film.tv) "t" else "m") + film.tmdbId
        val p = context.getSharedPreferences("obsi-movie-discover", Context.MODE_PRIVATE)
        val next = (p.getStringSet("hidden", emptySet()).orEmpty() + k).toList().takeLast(1000).toSet()
        p.edit().putStringSet("hidden", next).apply()
        _feed.update { f -> f.copy(rows = f.rows.map { r -> r.copy(films = r.films.filterNot { keyOf(it) == k }) }.filter { it.films.isNotEmpty() }) }
    }
}
