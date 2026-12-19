package app.obsi.core.ui

import android.content.Context
import app.obsi.core.lock.PrivateItem
import app.obsi.core.lock.PrivateMarks
import app.obsi.core.lock.PrivateRules
import app.obsi.core.movie.MovieShelf
import app.obsi.core.movie.Movies
import app.obsi.core.movie.ReelLibrary
import app.obsi.core.movie.Tmdb
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Films and series in Private. A film's private id is "m<tmdbId>" or "t<tmdbId>" (a series), so it stays the
 * same whether the film is on your shelf, on your watchlist, in Discover or in search. A film with no TMDB id
 * uses its shelf key.
 */
object PrivateMovies {
    const val KIND = "movie"

    /** A film tapped in Settings › Private: MoviesScreen opens it, then clears this. */
    val openFilm = MutableStateFlow<String?>(null)

    fun idOf(i: MovieShelf.Item): String = if (i.tmdbId > 0) idOf(i.tmdbId, i.isTv) else i.key
    fun idOf(tmdbId: Int, tv: Boolean): String = (if (tv) "t" else "m") + tmdbId
    fun idOf(f: Tmdb.Film): String = if (f.id > 0) idOf(f.id, f.tv) else (if (f.tv) "t" else "m") + f.imdb

    /** True when the film this quote session belongs to is private. */
    fun isPrivate(m: app.obsi.core.movie.Movie): Boolean = m.tmdbId > 0 && PrivateMarks.isPrivate(KIND, idOf(m.tmdbId, m.show))

    /** The films on the shelf without the private ones. */
    fun shown(shelf: List<MovieShelf.Item>, hidden: Set<String>): List<MovieShelf.Item> = PrivateRules.shown(shelf, hidden, KIND, ::idOf)

    /** TMDB films (Discover, search) without the private ones. */
    fun shownFilms(films: List<Tmdb.Film>, hidden: Set<String>): List<Tmdb.Film> = PrivateRules.shown(films, hidden, KIND, ::idOf)

    /** The private films, for Settings › Private. Films only known by id (from Discover) show by their id. */
    fun items(context: Context): List<PrivateItem> {
        val ids = PrivateMarks.ids(KIND)
        if (ids.isEmpty()) return emptyList()
        ReelLibrary.load(context)
        val store = Movies.store(context)
        val shelf = MovieShelf.build(ReelLibrary.titles.value, store.movies.value, store.wants.value, store.dropped.value, store.settings.value.viewingEdits)
        val byId = shelf.associateBy(::idOf)
        return ids.map { id ->
            val i = byId[id]
            if (i != null) PrivateItem(
                KIND, id, i.title, if (i.isTv) "Series" else "Movies",
                listOfNotNull(i.year.takeIf { it > 0 }?.toString(), shelfLine(i).ifBlank { null }).joinToString(" · "),
                if (i.poster.startsWith("/")) Tmdb.poster(i.poster) else i.poster,
            ) else {
                // Not on your shelf: a film made private from Discover or search. Its name was kept on this phone.
                val kept = names(context).getString(id, null)?.split('\t')
                PrivateItem(
                    KIND, id, kept?.getOrNull(0)?.ifBlank { null } ?: "A film from Discover", if (id.startsWith("t")) "Series" else "Movies",
                    kept?.getOrNull(1)?.takeIf { it != "0" }.orEmpty(), kept?.getOrNull(2)?.let { if (it.startsWith("/")) Tmdb.poster(it) else it }.orEmpty(),
                )
            }
        }.sortedBy { it.title.lowercase() }
    }

    private fun names(context: Context) = context.applicationContext.getSharedPreferences("obsi-private-films", Context.MODE_PRIVATE)

    /** Makes [i] private, and keeps its name on this phone, so Settings › Private can list a film that is not on your shelf. */
    fun makePrivate(context: Context, i: MovieShelf.Item, after: () -> Unit) {
        val id = idOf(i)
        names(context).edit().putString(id, listOf(i.title.replace('\t', ' '), i.year.toString(), i.poster).joinToString("\t")).apply()
        makePrivateNow(context, KIND, id, after)
    }
}
