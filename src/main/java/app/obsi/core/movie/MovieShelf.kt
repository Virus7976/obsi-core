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
        /** Every viewing, newest first: Reel's, with the days seen here that Reel has not taken yet. */
        val viewings: List<Viewing> = emptyList(),
        /** The newest movie followed here but not finished: shown as "Watched 5 min of 2 h", never as a viewing. */
        val partial: Movie? = null,
        /** The key its viewing changes are kept by (see [filmKey]). */
        val filmKey: String = "",
    ) {
        val runtime: Int get() = reel?.runtime ?: movies.firstNotNullOfOrNull { it.film }?.runtime ?: found?.runtime ?: 0
        val cert: String get() = reel?.cert?.ifBlank { null } ?: movies.firstNotNullOfOrNull { it.film }?.cert.orEmpty()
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

    /** The key a film's viewing changes are kept by: its TMDB number, else its name and year. */
    fun filmKey(tmdbId: Int, title: String, year: Int, tv: Boolean): String =
        if (tmdbId > 0) (if (tv) "s" else "t") + tmdbId else "n" + norm(title) + year + (if (tv) "s" else "")

    /** The key in [MovieSettings.viewingEdits] for viewing [date] of film [filmKey]. */
    fun editKey(filmKey: String, date: String) = "$filmKey|$date"

    fun build(
        reel: List<ReelTitle>, movies: List<Movie>, wants: List<Want> = emptyList(), dropped: List<Int> = emptyList(),
        edits: Map<String, ViewingEdit> = emptyMap(),
    ): List<Item> {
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
            // Episodes go with their series, movies with their film: a TV number and a film number can be the same.
            val mine = left.filter { m ->
                if (m.show != r.isTv) false
                else if (m.tmdbId > 0 && r.tmdbId > 0) m.tmdbId == r.tmdbId
                else norm(m.title) == norm(r.title) && (m.year == 0 || r.year == 0 || m.year == r.year)
            }
            left.removeAll(mine.toSet())
            out += merge(r, mine, edits = edits)
        }
        // Movies marked here that Reel does not have (yet): one item per film.
        left.groupBy { if (it.tmdbId > 0) (if (it.show) "s" else "t") + it.tmdbId else "n" + norm(it.title) + it.year + it.show }.forEach { (k, ms) -> out += merge(null, ms, k, edits) }
        // Wants Reel does not have yet, and no movie here either.
        val have = out.map { it.tmdbId }.filter { it > 0 }.toSet()
        for (w in wants) if (w.tmdbId !in have) out += Item(
            key = "w${w.tmdbId}", title = w.title, year = w.year, poster = w.poster, isTv = false, status = "watchlist",
            rating = 0.0, liked = false, last = "", watchCount = 0, quotes = 0, reel = null, movies = emptyList(), want = w,
        )
        return out
    }

    private fun merge(r: ReelTitle?, mine: List<Movie>, key: String = "", edits: Map<String, ViewingEdit> = emptyMap()): Item {
        val sorted = mine.sortedByDescending { it.startedAt }
        // Only real viewings: a movie still on, or one ended a few minutes in, is not a watch.
        val ended = sorted.filter { !it.active && it.counted }
        val fk = filmKey(
            r?.tmdbId ?: sorted.firstOrNull { it.tmdbId > 0 }?.tmdbId ?: 0, r?.title ?: sorted.first().title,
            r?.year ?: sorted.first().year, r?.isTv ?: sorted.any { it.show },
        )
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
            isTv = r?.isTv ?: sorted.any { it.show },
            status = when {
                ended.isNotEmpty() && (r == null || r.status == "watchlist") -> "watched"
                r != null -> r.status
                ended.isNotEmpty() -> "watched"
                else -> "watching"
            },
            rating = rating,
            liked = (r?.liked ?: false) || sorted.any { it.liked },
            last = maxOf(hereLast, reelLast),
            // Days seen here that Reel has not logged yet are added to its count.
            watchCount = (r?.watchCount ?: 0) + hereDays.count { it > reelLast },
            quotes = sorted.sumOf { it.quotes.size },
            reel = r,
            movies = sorted,
            viewings = edited(viewings(r, ended), fk, edits),
            partial = sorted.firstOrNull { !it.active && !it.counted && it.playedMs > 0 }?.takeIf { p -> ended.none { it.startedAt >= p.startedAt } },
            filmKey = fk,
        )
    }

    /** [list] with the changes made here: moved days, Rewatch set, and viewings taken out. Newest first. */
    fun edited(list: List<Viewing>, filmKey: String, edits: Map<String, ViewingEdit>): List<Viewing> {
        if (edits.isEmpty()) return list
        val out = list.mapNotNull { v ->
            val e = edits[editKey(filmKey, v.date)] ?: return@mapNotNull v to false
            if (e.removed) null else v.copy(date = e.date.ifBlank { v.date }, rewatch = e.rewatch) to (e.date.isNotBlank() && e.date != v.date)
        }
        // A day moved onto a day already listed shows once: the one already there wins, it has the newer stars.
        return out.groupBy { it.first.date }.values.map { same -> (same.firstOrNull { !it.second } ?: same.first()).first }
            .sortedByDescending { it.date }
    }

    /** Reel's viewings, plus each day seen here that Reel does not list yet, with that day's stars. */
    fun viewings(r: ReelTitle?, ended: List<Movie>): List<Viewing> {
        val reelDays = r?.viewings.orEmpty()
        val have = reelDays.map { it.date }.toSet()
        val here = ended.groupBy { day(it.startedAt) }.filterKeys { it !in have }.map { (d, ms) ->
            Viewing(d, ms.firstOrNull { it.rating > 0 }?.rating ?: 0.0, rewatch = reelDays.isNotEmpty())
        }
        // A rating made here for a day Reel has wins until Reel takes it.
        val rated = ended.filter { it.rating > 0 }.groupBy { day(it.startedAt) }.mapValues { it.value.first().rating }
        return (reelDays.map { v -> rated[v.date]?.let { v.copy(rating = it) } ?: v } + here).sortedByDescending { it.date }
    }

    /** Ways to order the shelf, like Reel's. The first order is the natural one: newest, best or A to Z. */
    enum class Sort(val id: String, val label: String, val firstDown: Boolean) {
        WATCHED("watched", "Last watched", true),
        RATING("rating", "My rating", true),
        IMDB("imdb", "IMDb rating", true),
        TITLE("title", "Title", false),
        YEAR("year", "Year", true),
        RUNTIME("runtime", "Length", true),
        COUNT("count", "Times watched", true),
        QUOTES("quotes", "Quotes", true);
        companion object { fun of(id: String) = entries.firstOrNull { it.id == id } ?: WATCHED }
    }

    private fun plain(t: String) = t.lowercase().replace(Regex("^(the|a|an)\\s+"), "")

    /** [items] in [sort]'s natural order, turned round when [down] differs from it. Missing values go last. */
    fun sort(items: List<Item>, sort: Sort, down: Boolean, imdb: (Item) -> Double = { it.reel?.imdbRating ?: 0.0 }): List<Item> {
        val byTitle = compareBy<Item> { plain(it.title) }
        fun <T : Comparable<T>> by(missing: (Item) -> Boolean, key: (Item) -> T): List<Item> {
            val (none, some) = items.partition(missing)
            val asc = some.sortedWith(compareBy<Item>(key).then(byTitle))
            return (if (down) asc.reversed() else asc) + none.sortedWith(byTitle)
        }
        return when (sort) {
            Sort.WATCHED -> by({ it.last.isBlank() && !it.active }) { (if (it.active) "9" else "") + it.last }
            Sort.RATING -> by({ it.rating <= 0 }) { it.rating }
            Sort.IMDB -> by({ imdb(it) <= 0 }) { imdb(it) }
            Sort.TITLE -> items.sortedWith(byTitle).let { if (down) it.reversed() else it }
            Sort.YEAR -> by({ it.year <= 0 }) { it.year }
            Sort.RUNTIME -> by({ it.runtime <= 0 }) { it.runtime }
            Sort.COUNT -> by({ it.watchCount <= 0 }) { it.watchCount }
            Sort.QUOTES -> by({ it.quotes <= 0 }) { it.quotes }
        }
    }

    /** A TMDB film that is not on the shelf, for Discover and search. */
    fun found(f: FilmInfo): Item = Item(
        key = (if (f.tv) "fs" else "f") + (if (f.tmdbId > 0) f.tmdbId.toString() else f.imdbId.ifBlank { f.title }), title = f.title, year = f.year, poster = f.poster, isTv = f.tv, status = "", rating = 0.0,
        liked = false, last = "", watchCount = 0, quotes = 0, reel = null, movies = emptyList(), found = f,
    )

    /** Newest viewing first; never-watched last, by name. */
    fun sort(items: List<Item>): List<Item> = items.sortedWith(compareByDescending<Item> { it.active }.thenByDescending { it.last }.thenBy { it.title.lowercase() })
}
