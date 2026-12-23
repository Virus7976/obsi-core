package app.obsi.core.movie

import android.content.Context
import app.obsi.core.data.Highlight
import app.obsi.core.data.ReviewCards
import app.obsi.core.ui.PrivateMovies
import app.obsi.core.ui.ReviewEntry

/**
 * Quotes saved in films, in Review. The app that marks quotes (ObsiTube) sets [cards] to its review schedule:
 * then each film quote has Memorize, and the picked ones come up in Review with the app's own highlights.
 */
object MovieReview {
    /** The app's review schedule. Null: film quotes have no Memorize. */
    @Volatile var cards: ReviewCards? = null

    /** True when the quote [id] is picked to memorize. */
    fun memorizing(id: String): Boolean = cards?.cards?.value?.get(id)?.let { it.chosen && !it.dropped } == true

    /** Every film quote with words or a note, as Review cards. Private films stay out. */
    fun entries(context: Context): List<ReviewEntry> =
        Movies.store(context).movies.value.filterNot { PrivateMovies.isPrivate(it) }.flatMap { m ->
            val title = if (m.year > 0) "${m.title} (${m.year})" else m.title
            m.quotes.filter { it.text.isNotBlank() || it.note.isNotBlank() }.map { h ->
                ReviewEntry(
                    h.copy(createdAt = maxOf(h.createdAt, m.startedAt)), m.id, title,
                    if (h.startSec >= 0) movieTime(h.startSec) else "", movieId = m.id,
                )
            }
        }

    /** Opens the film's page, where the quote is. */
    fun open(e: ReviewEntry) { e.movieId?.let { Movies.openRequest.value = it } }

    private fun change(context: Context, e: ReviewEntry, f: (List<Highlight>) -> List<Highlight>) {
        val id = e.movieId ?: return
        Movies.store(context).edit(id) { m -> m.copy(quotes = f(m.quotes)) }
    }

    fun editNote(context: Context, e: ReviewEntry, text: String) =
        change(context, e) { l -> l.map { if (it.id == e.highlight.id) it.copy(note = text) else it } }

    fun delete(context: Context, e: ReviewEntry) = change(context, e) { l -> l.filterNot { it.id == e.highlight.id } }

    fun restore(context: Context, e: ReviewEntry) =
        change(context, e) { l -> if (l.any { it.id == e.highlight.id }) l else l + e.highlight }
}
