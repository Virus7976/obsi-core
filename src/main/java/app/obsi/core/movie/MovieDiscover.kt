package app.obsi.core.movie

import android.content.Context

/**
 * Films to watch next, from TMDB: more like the ones you rated highly, what is trending, and the best
 * rated. Films already on your shelf are left out. Needs a TMDB key; without one there is nothing.
 */
object MovieDiscover {
    data class Row(val title: String, val films: List<Tmdb.Film>)

    private var kept: Pair<Long, List<Row>>? = null

    /** Seeds: your best-rated films, newest first. */
    fun seeds(shelf: List<MovieShelf.Item>): List<MovieShelf.Item> =
        shelf.filter { it.tmdbId > 0 && !it.isTv && it.rating >= 4.0 }.sortedByDescending { it.last }.take(2)

    suspend fun rows(context: Context, shelf: List<MovieShelf.Item>, fresh: Boolean = false): List<Row> {
        kept?.let { (at, rows) -> if (!fresh && System.currentTimeMillis() - at < 30 * 60_000L) return rows }
        val key = SubtitleSources.keys(context).tmdb.ifBlank { return emptyList() }
        val t = Tmdb(key)
        val have = shelf.map { it.tmdbId }.filter { it > 0 }.toSet()
        val seen = HashSet<Int>()
        fun clean(l: List<Tmdb.Film>) = l.filter { it.id !in have && seen.add(it.id) }.take(20)
        val out = ArrayList<Row>()
        for (s in seeds(shelf)) {
            runCatching { t.list("movie/${s.tmdbId}/recommendations") }.getOrNull()?.let(::clean)?.takeIf { it.isNotEmpty() }
                ?.let { out += Row("Because you liked ${s.title}", it) }
        }
        runCatching { t.list("trending/movie/week") }.getOrNull()?.let(::clean)?.takeIf { it.isNotEmpty() }?.let { out += Row("Trending this week", it) }
        runCatching { t.list("movie/top_rated") }.getOrNull()?.let(::clean)?.takeIf { it.isNotEmpty() }?.let { out += Row("Best rated", it) }
        if (out.isNotEmpty()) kept = System.currentTimeMillis() to out
        return out
    }
}
