package app.obsi.core.movie

/**
 * One list of everything you have watched or want to: Reel's library and the movies marked here, as one.
 *
 * A movie can be in both. Then it is one item: Reel's facts, with what you did here on top while Reel
 * has not caught up yet (Reel reads this app's notes on the computer, maybe days later).
 */
object MovieShelf {
    enum class Tab(val label: String) { WATCHED("Watched"), WATCHLIST("Watchlist"), DISCOVER("Discover"), SERIES("Series"), QUOTES("Quotes") }

    data class Item(
        val key: String,
        val title: String,
        val year: Int,
        val poster: String,
        val isTv: Boolean,
        /** "watched", "watchlist", "watching", "abandoned"… */
        val status: String,
        val rating: Double,
        val liked: Boolean,
        /** Newest viewing, YYYY-MM-DD. "" when none. */
        val last: String,
        val watchCount: Int,
        val quotes: Int,
        val reel: ReelTitle?,
        /** This app's movies for it, newest first. */
        val movies: List<Movie>,
        /** Added to the watchlist here, while Reel has not taken it yet. */
        val want: Want? = null,
        /** A film from TMDB that is not yet yours: Discover and search. */
        val found: FilmInfo? = null,
    ) {
        val tmdbId: Int get() = reel?.tmdbId ?: movies.firstOrNull { it.tmdbId > 0 }?.tmdbId ?: want?.tmdbId ?: found?.tmdbId ?: 0
        val onWatchlist: Boolean get() = status == "watchlist"
        val active: Boolean get() = movies.any { it.active }

        /** The film for the film header: Reel's facts, or what this app learned. */
        fun film(): FilmInfo? = reel?.film()?.let { f -> movies.firstNotNullOfOrNull { it.film }?.let { m -> f.copy(poster = f.poster.ifBlank { m.poster }, guide = m.guide, guideAt = m.guideAt) } ?: f }
            ?: movies.firstNotNullOfOrNull { it.film }
            ?: found
            ?: want?.let { FilmInfo(tmdbId = it.tmdbId, title = it.title, year = it.year, poster = it.poster) }

        fun on(tab: Tab): Boolean = when (tab) {
            Tab.SERIES -> isTv
            Tab.WATCHLIST -> !isTv && status == "watchlist"
            Tab.WATCHED -> !isTv && status != "watchlist" && (status == "watched" || last.isNotBlank() || movies.isNotEmpty())
            Tab.QUOTES -> movies.any { it.quotes.isNotEmpty() || it.active }
            Tab.DISCOVER -> false
        }
    }

    private fun day(ms: Long): String = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(ms))

    private fun norm(s: String) = s.lowercase().replace("&", "and").replace(Regex("^(the|a|an)\\s+"), "").replace(Regex("[^a-z0-9]"), "")

    fun build(reel: List<ReelTitle>, movies: List<Movie>, wants: List<Want> = emptyList(), dropped: List<Int> = emptyList()): List<Item> {
        val left = movies.toMutableList()
        val out = ArrayList<Item>()
        val wantIds = wants.map { it.tmdbId }.toSet()
        for (r0 in reel) {
            // A change made here wins until Reel takes it.
            val r = when {
                r0.tmdbId in dropped && r0.status == "watchlist" -> r0.copy(status = "")
                r0.tmdbId in wantIds && r0.status != "watchlist" && r0.watchCount == 0 -> r0.copy(status = "watchlist")
                else -> r0
            }
            val mine = if (r.isTv) emptyList() else left.filter { m ->
                if (m.tmdbId > 0 && r.tmdbId > 0) m.tmdbId == r.tmdbId
                else norm(m.title) == norm(r.title) && (m.year == 0 || r.year == 0 || m.year == r.year)
            }
            left.removeAll(mine.toSet())
            out += merge(r, mine)
        }
        // Movies marked here that Reel does not have (yet): one item per film.
        left.groupBy { if (it.tmdbId > 0) "t${it.tmdbId}" else "n" + norm(it.title) + it.year }.forEach { (k, ms) -> out += merge(null, ms, k) }
        // Wants Reel does not have yet, and no movie here either.
        val have = out.map { it.tmdbId }.filter { it > 0 }.toSet()
        for (w in wants) if (w.tmdbId !in have) out += Item(
            key = "w${w.tmdbId}", title = w.title, year = w.year, poster = w.poster, isTv = false, status = "watchlist",
            rating = 0.0, liked = false, last = "", watchCount = 0, quotes = 0, reel = null, movies = emptyList(), want = w,
        )
        return out
    }

    private fun merge(r: ReelTitle?, mine: List<Movie>, key: String = ""): Item {
        val sorted = mine.sortedByDescending { it.startedAt }
        val ended = sorted.filter { !it.active || it.quotes.isNotEmpty() }
        val hereLast = ended.firstOrNull()?.let { day(it.startedAt) }.orEmpty()
        val reelLast = r?.lastWatched.orEmpty()
        // The newest verdict wins: here when this app saw it last, else Reel.
        val newestHere = sorted.firstOrNull { it.rating > 0 }
        val rating = when {
            newestHere != null && (r == null || day(newestHere.startedAt) >= reelLast) -> newestHere.rating
            r != null && r.rating > 0 -> r.rating
            else -> newestHere?.rating ?: 0.0
        }
        val f = sorted.firstNotNullOfOrNull { it.film }
        val hereDays = ended.map { day(it.startedAt) }.toSet()
        return Item(
            key = r?.path ?: key,
            title = r?.title ?: sorted.first().title,
            year = r?.year ?: sorted.first().year,
            poster = r?.poster?.ifBlank { null } ?: f?.poster.orEmpty(),
            isTv = r?.isTv ?: false,
            status = when {
                ended.isNotEmpty() && (r == null || r.status == "watchlist") -> "watched"
                r != null -> r.status
                else -> "watched"
            },
            rating = rating,
            liked = (r?.liked ?: false) || sorted.any { it.liked },
            last = maxOf(hereLast, reelLast),
            // Days seen here that Reel has not logged yet are added to its count.
            watchCount = (r?.watchCount ?: 0) + hereDays.count { it > reelLast },
            quotes = sorted.sumOf { it.quotes.size },
            reel = r,
            movies = sorted,
        )
    }

    /** A TMDB film that is not on the shelf, for Discover and search. */
    fun found(f: FilmInfo): Item = Item(
        key = "f${f.tmdbId}", title = f.title, year = f.year, poster = f.poster, isTv = false, status = "", rating = 0.0,
        liked = false, last = "", watchCount = 0, quotes = 0, reel = null, movies = emptyList(), found = f,
    )

    /** Newest viewing first; never-watched last, by name. */
    fun sort(items: List<Item>): List<Item> = items.sortedWith(compareByDescending<Item> { it.active }.thenByDescending { it.last }.thenBy { it.title.lowercase() })
}
