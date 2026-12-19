package app.obsi.core.movie

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * "More like this" on a film page, as a row that never ends: TMDB's recommendations, then similar films,
 * then films by the same director and the same lead actors, then the same genres in the same decade, then
 * the genre at large, then what is popular. IMDb's versions of the same without a key. A film is shown
 * once per row, and never one that is already yours or that you turned down.
 *
 * Rows live here, not in the page, so coming back to a film finds its row as you left it.
 */
object MoreLike {
    /** What a row is built from. */
    data class Seed(
        val key: String,
        val tmdbId: Int = 0,
        val imdbId: String = "",
        val tv: Boolean = false,
        val genres: List<String> = emptyList(),
        val year: Int = 0,
        val directors: List<CastMember> = emptyList(),
        val cast: List<CastMember> = emptyList(),
    )

    data class Like(
        val films: List<Tmdb.Film> = emptyList(),
        val loading: Boolean = false,
        val done: Boolean = false,
        val started: Boolean = false,
        internal val row: MovieDiscover.Row? = null,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val rows = ConcurrentHashMap<String, MutableStateFlow<Like>>()
    private val seen = ConcurrentHashMap<String, MutableSet<String>>()

    /** The row for film [key]. Empty until [start]. */
    fun flow(key: String): StateFlow<Like> = rows.getOrPut(key) { MutableStateFlow(Like()) }

    /** Every source a row can use, in order. With [hasKey] TMDB's, else IMDb's. */
    fun sources(s: Seed, hasKey: Boolean): List<MovieDiscover.Source> {
        val id = "like-" + s.key
        val decade = if (s.year > 0) s.year / 10 * 10 else 0
        val out = ArrayList<MovieDiscover.Source>()
        if (hasKey && s.tmdbId > 0) {
            val kind = if (s.tv) "tv" else "movie"
            out += MovieDiscover.Source("$id-rec", "", "$kind/${s.tmdbId}/recommendations")
            out += MovieDiscover.Source("$id-sim", "", "$kind/${s.tmdbId}/similar")
            if (!s.tv) {
                s.directors.firstOrNull { it.tmdbId > 0 }?.let { d ->
                    out += MovieDiscover.Source("$id-dir", "", "discover/movie", mapOf("with_crew" to d.tmdbId.toString(), "sort_by" to "vote_count.desc"))
                }
                val leads = s.cast.filter { it.tmdbId > 0 }.take(2)
                if (leads.isNotEmpty()) out += MovieDiscover.Source("$id-cast", "", "discover/movie",
                    mapOf("with_cast" to leads.joinToString("|") { it.tmdbId.toString() }, "sort_by" to "vote_count.desc"))
                val g = s.genres.mapNotNull { MovieDiscover.genres[it.trim().lowercase()] }.distinct().take(2)
                if (g.isNotEmpty() && decade > 0) out += MovieDiscover.Source("$id-dec", "", "discover/movie", mapOf(
                    "with_genres" to g.joinToString(","), "primary_release_date.gte" to "$decade-01-01",
                    "primary_release_date.lte" to "${decade + 9}-12-31", "sort_by" to "vote_count.desc", "vote_count.gte" to "100",
                ))
                if (g.isNotEmpty()) out += MovieDiscover.Source("$id-gen", "", "discover/movie",
                    mapOf("with_genres" to g.first().toString(), "sort_by" to "vote_count.desc", "vote_count.gte" to "200"))
            }
            out += MovieDiscover.Source("$id-pop", "", if (s.tv) "discover/tv" else "discover/movie", mapOf("sort_by" to "popularity.desc", "vote_count.gte" to "100"))
            return out
        }
        if (s.imdbId.startsWith("tt")) out += MovieDiscover.Source("$id-like", "", "", imdb = ImdbLists.Query(like = s.imdbId))
        s.directors.filter { it.imdbId.startsWith("nm") }.take(1).takeIf { it.isNotEmpty() && !s.tv }?.let { d ->
            out += MovieDiscover.Source("$id-dir", "", "", imdb = ImdbLists.Query(names = d.map { it.imdbId }, sort = "USER_RATING_COUNT"))
        }
        s.cast.filter { it.imdbId.startsWith("nm") }.take(2).takeIf { it.isNotEmpty() }?.let { c ->
            out += MovieDiscover.Source("$id-cast", "", "", imdb = ImdbLists.Query(names = c.map { it.imdbId }, series = s.tv, sort = "USER_RATING_COUNT"))
        }
        val g = s.genres.firstOrNull()?.let { MovieDiscover.imdbGenre(it) }
        if (g != null && decade > 0) out += MovieDiscover.Source("$id-dec", "", "", imdb = ImdbLists.Query(
            genre = g, series = s.tv, from = "$decade-01-01", to = "${decade + 9}-12-31", sort = "USER_RATING_COUNT", minVotes = 5_000,
        ))
        if (g != null) out += MovieDiscover.Source("$id-gen", "", "", imdb = ImdbLists.Query(genre = g, series = s.tv, sort = "USER_RATING_COUNT", minVotes = 2_000))
        out += MovieDiscover.Source("$id-pop", "", "", imdb = ImdbLists.Query(series = s.tv, minVotes = 1_000))
        return out
    }

    /**
     * Starts the row for [seed] when the page opens, so it is there before you scroll to it. [have] is the
     * keys of the films on your shelf ([MovieDiscover.keyOf] form). Does nothing when the row is started.
     */
    fun start(context: Context, seed: Seed, have: Set<String>) {
        val flow = rows.getOrPut(seed.key) { MutableStateFlow(Like()) }
        if (flow.value.started) return
        val all = sources(seed, SubtitleSources.tmdbKey(context).isNotBlank())
        if (all.isEmpty()) { flow.value = Like(started = true, done = true); return }
        val self = setOfNotNull(
            if (seed.tmdbId > 0) (if (seed.tv) "t" else "m") + seed.tmdbId else null,
            if (seed.imdbId.startsWith("tt")) (if (seed.tv) "t" else "m") + seed.imdbId else null,
        )
        seen[seed.key] = java.util.Collections.synchronizedSet(HashSet(self))
        val row = MovieDiscover.Row(all.first(), next = all.first().firstPage, chain = all.drop(1))
        flow.value = Like(started = true, row = row)
        load(context.applicationContext, seed.key, have, enough = 12)
    }

    /** The next films of the row. Called when you are a few posters from its end. */
    fun next(context: Context, key: String, have: Set<String>) {
        val l = rows[key]?.value ?: return
        if (!l.started || l.loading || l.done) return
        load(context.applicationContext, key, have, enough = 1)
    }

    private fun load(ctx: Context, key: String, have: Set<String>, enough: Int) {
        val flow = rows[key] ?: return
        flow.update { it.copy(loading = true) }
        scope.launch {
            val apiKey = SubtitleSources.tmdbKey(ctx)
            val api = if (apiKey.isBlank()) null else Tmdb(apiKey)
            val hidden = MovieDiscover.dismissed(ctx)
            val mine = seen[key] ?: java.util.Collections.synchronizedSet(HashSet())
            var row = flow.value.row ?: run { flow.update { it.copy(loading = false, done = true) }; return@launch }
            var added = 0
            var tries = 0
            // Sources that add nothing (all yours, or seen) are skipped quickly, up to a few pages at a time.
            while (added < enough && !row.done && tries < 8) {
                tries++
                val got = MovieDiscover.fetch(api, row.current, row.next, row.cursor)
                if (got == null) break  // offline: try again on the next scroll
                val fresh = MovieDiscover.freshOf(got.films, have, hidden, mine)
                if (fresh.isNotEmpty()) ImdbRatings.fill(ctx, fresh.map(ImdbRatings.Ask::of))
                row = MovieDiscover.step(row, fresh, got.last, got.cursor)
                added += fresh.size
                // Each page is shown as it comes, so the first posters are not held back for the rest.
                val r = row
                flow.update { it.copy(films = r.films, row = r, done = r.done) }
            }
            flow.update { it.copy(loading = false) }
        }
    }
}
