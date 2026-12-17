package app.obsi.core.share

import android.content.Context
import android.net.Uri
import android.os.Bundle
import app.obsi.core.Brand
import app.obsi.core.data.ReviewCard
import app.obsi.core.data.ReviewCards
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * One review across the three apps. Each app keeps its own schedule, lists what is due, and takes
 * "keep", "later" or "drop" for its highlights from the other apps. So any app can show every
 * due highlight, and none comes up twice.
 */
object SharedReview {
    /** This app's highlights that are due now. Set by the app. */
    @Volatile
    var due: (() -> List<SharedHighlight>)? = null

    /** Keep, skip or drop one of this app's highlights, by its key. Set by the app. */
    @Volatile
    var act: ((key: String, action: String) -> Unit)? = null

    /** The other apps' highlights you picked to memorize. An app too old to know about picking sends none. */
    suspend fun fromOthers(context: Context): List<SharedHighlight> = withContext(Dispatchers.IO) {
        Brand.others.filter { it.installed(context) }.flatMap { SharedHighlights.read(context, it, "picked") }
    }

    /** This app's own due highlights. */
    fun own(): List<SharedHighlight> = runCatching { due?.invoke() }.getOrNull().orEmpty()

    /**
     * What the other apps get when they ask for "picked": this app's due highlights, but only those you
     * picked to memorize, did not stop, and did not skip for today. Core builds it from the review
     * schedule, so an app whose [due] lists every due highlight cannot flood the other apps' Review.
     * Empty until the app made its schedule ([ReviewCards]).
     */
    fun picked(now: Long = System.currentTimeMillis()): List<SharedHighlight> {
        // The app's list first: an app that makes its schedule only when first used makes it here.
        val due = own()
        val cards = ReviewCards.current?.cards?.value ?: return emptyList()
        return pickedFrom(due, cards, now)
    }

    /** [picked], with no Android in it, so it can be tested. */
    fun pickedFrom(due: List<SharedHighlight>, cards: Map<String, ReviewCard>, now: Long): List<SharedHighlight> =
        due.filter { h -> h.key.isNotBlank() && cards[h.key]?.let { it.chosen && !it.dropped && it.buriedUntil <= now } == true }

    /** Sends [action] to the app that owns [h]. */
    suspend fun act(context: Context, h: SharedHighlight, action: String) = withContext(Dispatchers.IO) {
        if (h.app == Brand.app) { act?.invoke(h.key, action); return@withContext }
        runCatching {
            context.contentResolver.call(
                Uri.parse("content://${SharedHighlights.authority(h.app)}"), "review", h.key,
                Bundle().apply { putString("action", action) },
            )
        }
    }
}
