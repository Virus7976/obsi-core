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
        /** Set when the row comes from IMDb (no TMDB key): then [path] and [params] are not used. */
        val imdb: ImdbLists.Query? = null,
        /** For a "Because you liked" row: that film's genres (TMDB numbers, or IMDb names), for when its list runs out. */
        val genreHint: String = "",
    )

    data class Row(
        val source: Source,
        val films: List<Tmdb.Film> = emptyList(),
        val next: Int = 1,
        val done: Boolean = false,
        val loading: Boolean = false,
        /** Pages in a row that brought nothing new. Three move the row on to its next source. */
        val misses: Int = 0,
        /** IMDb rows page by cursor, not by number. */
        val cursor: String = "",
        /** Where the row goes on when [current] runs out, so it never ends. See [continuation]. */
        val chain: List<Source> = emptyList(),
        /** The source being paged now; null while it is still [source]. */
        val now: Source? = null,
    ) {
        val id: String get() = source.id
        val title: String get() = source.title
        val current: Source get() = now ?: source
    }

    /**
     * A page came in for row [r]: [fresh] is what it adds, [last] says the source has no more. When the
     * source runs out (or three pages in a row add nothing) the row moves on to the next source in its
     * chain, so it keeps going. It is done only when every source is spent.
     */
    fun step(r: Row, fresh: List<Tmdb.Film>, last: Boolean, cursor: String): Row {
        val misses = if (fresh.isEmpty()) r.misses + 1 else 0
        val grown = r.copy(films = r.films + fresh, next = r.next + 1, cursor = cursor, loading = false, misses = misses)
        if (!last && misses < 3) return grown
        val to = r.chain.firstOrNull() ?: return grown.copy(done = true)
        return grown.copy(now = to, chain = r.chain.drop(1), next = to.firstPage, cursor = "", misses = 0, done = false)
    }

    /** TMDB's broad lists that go on for hundreds of pages: the last stop of every row. */
    private fun forever(id: String, tv: Boolean = false): List<Source> {
        val p = if (tv) "discover/tv" else "discover/movie"
        return listOf(
            Source("$id~pop", "", p, mapOf("sort_by" to "popularity.desc", "vote_count.gte" to "50")),
            Source("$id~votes", "", p, mapOf("sort_by" to "vote_count.desc")),
        )
    }

    private fun imdbForever(id: String, series: Boolean = false) = listOf(
        Source("$id~ipop", "", "", imdb = ImdbLists.Query(series = series, minVotes = 300)),
        Source("$id~ivotes", "", "", imdb = ImdbLists.Query(series = series, sort = "USER_RATING_COUNT", minVotes = 50)),
    )

    /**
     * Where a row goes when its own list ends, staying near its theme: "Because you liked" moves to similar
     * films, then the same genres; a genre by decade drops the decade, then the vote bar; everything ends in
     * a broad list that has no real end.
     */
    fun continuation(s: Source): List<Source> {
        val q = s.imdb
        if (q != null) {
            val out = ArrayList<Source>()
            when {
                q.like.isNotBlank() -> s.genreHint.split(',').map { it.trim() }.filter { it.isNotBlank() }.take(1).forEach { g ->
                    out += Source("${s.id}~g", "", "", imdb = ImdbLists.Query(genre = g, sort = "USER_RATING_COUNT", minVotes = 10_000))
                }
                q.genre.isNotBlank() && (q.from.isNotBlank() || q.to.isNotBlank()) -> {
                    out += Source("${s.id}~any", "", "", imdb = ImdbLists.Query(genre = q.genre, series = q.series, sort = "USER_RATING_COUNT", minVotes = 2_000))
                    out += Source("${s.id}~low", "", "", imdb = ImdbLists.Query(genre = q.genre, series = q.series, minVotes = 200))
                }
                q.genre.isNotBlank() -> {
                    out += Source("${s.id}~low", "", "", imdb = ImdbLists.Query(genre = q.genre, series = q.series, minVotes = 500))
                    out += Source("${s.id}~lower", "", "", imdb = ImdbLists.Query(genre = q.genre, series = q.series, sort = "USER_RATING_COUNT", minVotes = 50))
                }
            }
            return out + imdbForever(s.id, q.series)
        }
        val rec = Regex("^(movie|tv)/(\\d+)/recommendations$").find(s.path)
        if (rec != null) {
            val (kind, id) = rec.destructured
            val out = arrayListOf(Source("${s.id}~similar", "", "$kind/$id/similar"))
            if (kind == "movie" && s.genreHint.isNotBlank()) {
                out += Source("${s.id}~g", "", "discover/movie", mapOf("with_genres" to s.genreHint.replace(',', '|'), "sort_by" to "vote_count.desc", "vote_count.gte" to "200"))
            }
            return out + forever(s.id, kind == "tv")
        }
        val tv = s.path.startsWith("tv/") || s.path.contains("/tv")
        val genre = s.params["with_genres"]
        if (genre != null) {
            val out = ArrayList<Source>()
            if (s.params.keys.any { it.startsWith("primary_release_date") }) {
                out += Source("${s.id}~any", "", "discover/movie", mapOf("with_genres" to genre, "sort_by" to "vote_count.desc", "vote_count.gte" to "200"))
            }
            out += Source("${s.id}~low", "", "discover/movie", mapOf("with_genres" to genre, "sort_by" to "popularity.desc", "vote_count.gte" to "30"))
            return out + forever(s.id)
        }
        s.params["primary_release_year"]?.let { y ->
            return listOf(Source("${s.id}~more", "", "discover/movie", mapOf("primary_release_year" to y, "sort_by" to "popularity.desc"))) + forever(s.id)
        }
        // A broad list that already pages for ever goes on with itself sorted another way.
        if (s.path == "discover/movie" || s.path == "discover/tv") return forever(s.id, tv).filter { it.params != s.params }
        return forever(s.id, tv)
    }

    /** The films of [films] not yet shown, not yours ([have]) and not turned down ([hidden]). [seen] is updated. */
    fun freshOf(films: List<Tmdb.Film>, have: Set<String>, hidden: Set<String>, seen: MutableSet<String>): List<Tmdb.Film> =
        films.filter { f -> val k = keyOf(f); k !in have && k !in hidden && f.poster.isNotBlank() && seen.add(k) }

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

    /** One key per film across both sources: the TMDB number, or the IMDb id for a film from IMDb. */
    fun keyOf(f: Tmdb.Film) = (if (f.tv) "t" else "m") + (if (f.id > 0) f.id.toString() else f.imdb)
    private fun keysOf(i: MovieShelf.Item): List<String> {
        val k = if (i.isTv) "t" else "m"
        val imdb = i.reel?.imdbId?.ifBlank { null } ?: i.film()?.imdbId.orEmpty()
        return listOfNotNull(if (i.tmdbId > 0) k + i.tmdbId else null, if (imdb.startsWith("tt")) k + imdb else null)
    }
    @Volatile private var keyless = false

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
        for (s in seeds(shelf)) personal += Source("rec-${s.tmdbId}", "Because you liked ${s.title}", "movie/${s.tmdbId}/recommendations",
            genreHint = s.film()?.genres.orEmpty().mapNotNull { genres[it.trim().lowercase()] }.distinct().take(2).joinToString(","))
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

    /** IMDb's genre names, from the names Reel writes. */
    internal fun imdbGenre(name: String): String = when (name.trim().lowercase()) {
        "science fiction", "sci-fi" -> "Sci-Fi"
        else -> name.trim().split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
    }

    /** The same feed from IMDb, for phones with no TMDB key: no key, no account, and it never ends. */
    fun imdbPlan(shelf: List<MovieShelf.Item>, thisYear: Int = Calendar.getInstance().get(Calendar.YEAR)): List<Source> {
        val personal = ArrayList<Source>()
        for (s in shelf.filter { !it.isTv && (it.rating >= 4.0 || it.liked) }.sortedByDescending { it.last }) {
            val imdb = s.reel?.imdbId?.ifBlank { null } ?: s.film()?.imdbId.orEmpty()
            if (imdb.startsWith("tt")) personal += Source("like-$imdb", "Because you liked ${s.title}", "", imdb = ImdbLists.Query(like = imdb),
                genreHint = s.film()?.genres.orEmpty().take(1).joinToString(",") { imdbGenre(it) })
            if (personal.size >= 8) break
        }
        val taste = tasteGenres(shelf).take(8)
        taste.forEachIndexed { n, (g, _) ->
            personal += Source("igenre-$g", "Highly rated ${g.lowercase()}", "", reason = if (n == 0) "Your most-watched genre" else "",
                imdb = ImdbLists.Query(genre = imdbGenre(g), minRating = 7.0, minVotes = 20_000))
        }
        val broad = listOf(
            Source("ipopular", "Popular right now", "", imdb = ImdbLists.Query(minVotes = 1_000)),
            Source("inew", "New this year", "", imdb = ImdbLists.Query(from = "$thisYear-01-01", minVotes = 500)),
            Source("itop", "Acclaimed films you have missed", "", imdb = ImdbLists.Query(sort = "USER_RATING", minVotes = 150_000)),
            Source("itv", "Series everyone is watching", "", imdb = ImdbLists.Query(series = true, minVotes = 1_000)),
            Source("igems", "Loved, but not famous", "", imdb = ImdbLists.Query(sort = "USER_RATING", minRating = 7.3, minVotes = 5_000, maxVotes = 40_000)),
            Source("itvtop", "Acclaimed series", "", imdb = ImdbLists.Query(series = true, sort = "USER_RATING", minVotes = 60_000)),
        )
        val out = ArrayList<Source>()
        val p = personal.iterator()
        val b = broad.iterator()
        while (p.hasNext() || b.hasNext()) {
            repeat(2) { if (p.hasNext()) out += p.next() }
            if (b.hasNext()) out += b.next()
        }
        for (d in listOf(2020, 2010, 2000, 1990, 1980, 1970)) for ((g, _) in taste.take(5)) {
            out += Source("igenre-$g-$d", "$g from the ${d.toString().takeLast(2)}s", "",
                imdb = ImdbLists.Query(genre = imdbGenre(g), from = "$d-01-01", to = "${d + 9}-12-31", minVotes = 5_000))
        }
        return out
    }

    /** IMDb's main genres, for rows anyone would want before any are known from your shelf. */
    val imdbGenres = listOf(
        "Action", "Comedy", "Drama", "Thriller", "Sci-Fi", "Crime", "Adventure", "Romance", "Horror", "Mystery",
        "Animation", "Fantasy", "Family", "War", "History", "Biography", "Music", "Western", "Documentary", "Sport",
    )

    /**
     * IMDb's endless tail, best first: each genre, popular then acclaimed; then the best of each year back to
     * 1950, with series from 1990; then each genre by decade. Every row asks for enough votes that only films
     * people actually know come back, so the bottom of the feed is as good as the top. Row [n] is fixed, so
     * the same scroll gives the same rows.
     */
    fun imdbTail(n: Int, thisYear: Int = Calendar.getInstance().get(Calendar.YEAR)): Source {
        val genres = imdbGenres
        val g2 = genres.size * 2
        if (n < g2) {
            val g = genres[n / 2]
            return if (n % 2 == 0) Source("ig-pop-$g", "Popular ${g.lowercase()}", "",
                imdb = ImdbLists.Query(genre = g, minVotes = 15_000))
            else Source("ig-top-$g", "Acclaimed ${g.lowercase()}", "",
                imdb = ImdbLists.Query(genre = g, sort = "USER_RATING", minVotes = 40_000))
        }
        val years = ArrayList<Pair<Int, Boolean>>()
        for (y in thisYear - 1 downTo 1950) { years += y to false; if (y >= 1990) years += y to true }
        val k = n - g2
        if (k < years.size) {
            val (y, tv) = years[k]
            return Source(if (tv) "iy-tv-$y" else "iy-$y", if (tv) "Series from $y" else "Best of $y", "",
                imdb = ImdbLists.Query(series = tv, from = "$y-01-01", to = "$y-12-31", sort = "USER_RATING_COUNT",
                    minVotes = if (tv) 5_000 else if (y < 1980) 8_000 else 20_000))
        }
        val decades = listOf(2020, 2010, 2000, 1990, 1980, 1970, 1960)
        val combos = genres.size * decades.size
        val j = (k - years.size) % combos
        val round = (k - years.size) / combos
        val g = genres[j % genres.size]
        val d = decades[j / genres.size]
        // Past every combination the rows come round again with a lower bar, so there is always more.
        return Source("igd-$g-$d-$round", "$g from the ${d.toString().takeLast(2)}s", "",
            imdb = ImdbLists.Query(genre = g, from = "$d-01-01", to = "${d + 9}-12-31", sort = "USER_RATING_COUNT",
                minVotes = (10_000 shr round.coerceAtMost(6)).coerceAtLeast(300)))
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

    private fun sourceAt(i: Int): Source = if (i < plan.size) plan[i] else if (keyless) imdbTail(i - plan.size) else tail(i - plan.size, salt)

    /** One page of a row, from TMDB or IMDb. Null when it could not be read. */
    suspend fun fetch(api: Tmdb?, s: Source, page: Int, cursor: String): Fetched? = runCatching {
        if (s.imdb != null) ImdbLists.page(s.imdb, cursor).let { Fetched(it.films, it.next, it.next.isBlank()) }
        else if (api != null) api.page(s.path, page, s.params).let { Fetched(it.films, "", page >= it.pages) }
        else null
    }.getOrNull()

    data class Fetched(val films: List<Tmdb.Film>, val cursor: String, val last: Boolean)

    fun dismissed(context: Context): Set<String> =
        context.getSharedPreferences("obsi-movie-discover", Context.MODE_PRIVATE).getStringSet("hidden", emptySet()).orEmpty()

    private fun fresh(context: Context, films: List<Tmdb.Film>): List<Tmdb.Film> {
        val hidden = dismissed(context)
        return synchronized(seen) { freshOf(films, have, hidden, seen) }
    }

    /**
     * Shows the feed. A feed made in the last 30 minutes is kept as it is, scrolled rows and all; films
     * added to your shelf since are taken out of it.
     */
    fun start(context: Context, shelf: List<MovieShelf.Item>) {
        val ctx = context.applicationContext
        ImdbRatings.warm(ctx)
        have = shelf.flatMap(::keysOf).toSet()
        val f = _feed.value
        val nowKeyless = SubtitleSources.tmdbKey(ctx).isBlank()
        if (f.started && nowKeyless == keyless && (f.rows.isNotEmpty() || f.loading) && System.currentTimeMillis() - builtAt < 30 * 60_000L) {
            val now = have
            _feed.update { s -> s.copy(rows = s.rows.map { r -> r.copy(films = r.films.filter { keyOf(it) !in now }) }) }
            return
        }
        build(ctx, shelf)
    }

    /** New picks: every row moves on to titles you have not seen here. */
    fun refresh(context: Context, shelf: List<MovieShelf.Item>) {
        salt += 1
        build(context.applicationContext, shelf, keepSeen = keyless)
    }

    private fun build(ctx: Context, shelf: List<MovieShelf.Item>, keepSeen: Boolean = false) {
        keyless = SubtitleSources.tmdbKey(ctx).isBlank()
        plan = if (keyless) imdbPlan(shelf) else plan(shelf, salt)
        planned = 0
        // IMDb cannot start a list further on, so New picks keeps what you saw and skips past it instead.
        if (!keepSeen) synchronized(seen) { seen.clear() }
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
                val api = if (key.isBlank()) null else Tmdb(key)
                var added = 0
                var tries = 0
                var failed = 0
                // Rows that come back empty (every film already yours) are skipped, so a few more are tried.
                while (added < count && tries < count + 8) {
                    val batch = (0 until (count - added)).map { sourceAt(planned + it) }
                    planned += batch.size
                    tries += batch.size
                    val pages = batch.map { s -> async { s to first(ctx, api, s) } }.awaitAll()
                    var failedNow = 0
                    val rows = pages.mapNotNull { (s, row) ->
                        if (row == null) failedNow++
                        row?.takeIf { it.films.isNotEmpty() }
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

    /**
     * A row's first films. When every film on its first page is already yours or already shown, it looks
     * up to two pages further, so a row is not dropped just because it starts with films you know.
     */
    private suspend fun first(ctx: Context, api: Tmdb?, s: Source): Row? {
        var row = Row(s, next = s.firstPage, chain = continuation(s))
        repeat(3) {
            val got = fetch(api, row.current, row.next, row.cursor) ?: return if (it == 0) null else row.copy(done = true)
            val films = fresh(ctx, got.films)
            // The ratings come with the page: the row shows with them, and no card asks on its own.
            if (films.isNotEmpty()) ImdbRatings.fill(ctx, films.map(ImdbRatings.Ask::of))
            row = step(row, films, got.last, got.cursor)
            if (row.films.isNotEmpty()) return row
        }
        return row.copy(done = true)
    }

    /** Fetches the next page of one row. Called as you scroll near its end. */
    fun next(context: Context, rowId: String) {
        val ctx = context.applicationContext
        val row = _feed.value.rows.firstOrNull { it.id == rowId } ?: return
        if (row.loading || row.done) return
        setRow(rowId) { it.copy(loading = true) }
        scope.launch {
            val key = SubtitleSources.tmdbKey(ctx)
            val got = fetch(if (key.isBlank()) null else Tmdb(key), row.current, row.next, row.cursor)
            if (got == null) { setRow(rowId) { it.copy(loading = false) }; return@launch }
            val films = fresh(ctx, got.films)
            // Appended once its ratings are in (or after a moment's wait), so nothing on screen moves for them.
            if (films.isNotEmpty()) ImdbRatings.fill(ctx, films.map(ImdbRatings.Ask::of))
            setRow(rowId) { r -> if (r.current.id != row.current.id || r.next != row.next) r.copy(loading = false) else step(r, films, got.last, got.cursor) }
        }
    }

    private fun setRow(id: String, change: (Row) -> Row) =
        _feed.update { f -> f.copy(rows = f.rows.map { if (it.id == id) change(it) else it }) }

    /** "Not interested": the film leaves the feed and does not come back. */
    fun dismiss(context: Context, film: FilmInfo) {
        val k = (if (film.tv) "t" else "m") + (if (film.tmdbId > 0) film.tmdbId.toString() else film.imdbId)
        val p = context.getSharedPreferences("obsi-movie-discover", Context.MODE_PRIVATE)
        val next = (p.getStringSet("hidden", emptySet()).orEmpty() + k).toList().takeLast(1000).toSet()
        p.edit().putStringSet("hidden", next).apply()
        _feed.update { f -> f.copy(rows = f.rows.map { r -> r.copy(films = r.films.filterNot { keyOf(it) == k }) }.filter { it.films.isNotEmpty() }) }
    }
}
