package app.obsi.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import app.obsi.core.ObsiHost
import app.obsi.core.data.HighlightReviews
import app.obsi.core.data.ReviewDue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Review mode for one app's highlights, the same in every Obsi app. [items] are the app's videos, articles or
 * lessons; [itemId], [itemTitle] and [place] say what the card shows about where a highlight came from.
 * Only highlights you picked to memorize come up.
 */
@Composable
fun <S> HighlightReviewScreen(
    onBack: () -> Unit,
    reviews: HighlightReviews<S>,
    items: List<S>,
    itemId: (S) -> String,
    itemTitle: (S) -> String,
    place: (ReviewDue<S>) -> String,
    onOpen: (ReviewEntry) -> Unit,
    /** Changes the note of one of this app's highlights. Null hides Edit note. */
    onEditNote: ((ReviewEntry, String) -> Unit)? = null,
    /** Deletes one of this app's highlights. Null hides Delete. */
    onDelete: ((ReviewEntry) -> Unit)? = null,
    /** Puts a deleted highlight back, for Undo. Null: Delete asks first instead. */
    onRestore: ((ReviewEntry) -> Unit)? = null,
    /** The session, remembered above the screens so it lives on while a card's source is open. */
    state: ReviewSessionState = rememberReviewSession(),
) {
    val context = LocalContext.current
    val host = context.applicationContext as ObsiHost
    // One Review use, for the hour you usually review (the app icon's menu) and for the launcher's own ranking.
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { app.obsi.core.phone.ShortcutRank.use(context, app.obsi.core.phone.ShortcutRank.REVIEW, app.obsi.core.widget.AppShortcuts.REVIEW) }
    }
    val settings by remember { host.settings.state }.collectAsState()
    // Quotes saved in films come up too, when the app reviews them (ObsiTube).
    val more = reviews.extra
    val films = if (more != null) remember { app.obsi.core.movie.Movies.store(context).movies }.collectAsState().value else null
    ReviewSession(
        onBack = onBack,
        cards = reviews,
        batchSize = settings.reviewBatch,
        changes = items to films,
        due = {
            reviews.all(items).map {
                ReviewEntry(it.highlight.copy(createdAt = it.madeAt), itemId(it.item), itemTitle(it.item), place(it))
            } + more?.invoke().orEmpty()
        },
        onOpen = { e -> if (e.movieId != null) app.obsi.core.movie.MovieReview.open(e) else onOpen(e) },
        onEditNote = if (onEditNote == null && more == null) null else { e, t ->
            if (e.movieId != null) app.obsi.core.movie.MovieReview.editNote(context, e, t) else onEditNote?.invoke(e, t)
        },
        onDelete = if (onDelete == null && more == null) null else { e ->
            if (e.movieId != null) app.obsi.core.movie.MovieReview.delete(context, e) else onDelete?.invoke(e)
        },
        onRestore = if (onRestore == null && more == null) null else { e ->
            if (e.movieId != null) app.obsi.core.movie.MovieReview.restore(context, e) else onRestore?.invoke(e)
        },
        state = state,
    )
}
