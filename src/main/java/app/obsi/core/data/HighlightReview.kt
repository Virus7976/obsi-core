package app.obsi.core.data

import android.content.Context

/** One highlight Review can show, with the video, article or lesson [item] it is from. [madeAt] is when it was made. */
data class ReviewDue<S>(val item: S, val highlight: Highlight, val madeAt: Long)

/**
 * Where an app keeps its highlights, so core can build that app's Review.
 * [highlights] are one item's highlights. [addedAt] is when the item was saved: a highlight is never older than that.
 */
class ReviewSource<S>(
    val highlights: (S) -> List<Highlight>,
    val addedAt: (S) -> Long,
)

/**
 * The Review rules every Obsi app uses, with no Android in them so they can be tested. Only highlights you
 * picked to memorize come up ([ReviewQueue]); the rest never do, however old they are.
 */
object HighlightReview {
    /** Every highlight that can be reviewed, due or not: anything with words or a note. */
    fun <S> all(items: List<S>, source: ReviewSource<S>): List<ReviewDue<S>> = items.flatMap { item ->
        val added = source.addedAt(item)
        source.highlights(item).filter { it.text.isNotBlank() || it.note.isNotBlank() }.map { ReviewDue(item, it, maxOf(it.createdAt, added)) }
    }

    /** What Review has for today, like Anki: learning, due and new cards within the daily limits. */
    fun <S> today(
        items: List<S>, source: ReviewSource<S>, cards: Map<String, ReviewCard>,
        newPerDay: Int, maxPerDay: Int, now: Long,
    ): List<ReviewDue<S>> {
        val queue = all(items, source).map { ReviewQueue.Item(it.highlight.id, it.madeAt, it) }
        val p = ReviewQueue.build(queue, cards, now, newPerDay, maxPerDay)
        return (p.learning + p.due + p.new).map { it.value }
    }

    /** How many cards Review has today: highlights and saved words together. */
    fun <S> todayCount(
        items: List<S>, source: ReviewSource<S>, words: List<VocabWord>, cards: Map<String, ReviewCard>,
        newPerDay: Int, maxPerDay: Int, now: Long,
    ): Int {
        val queue = all(items, source).map { ReviewQueue.Item(it.highlight.id, it.madeAt, Unit) } + VocabReview.items(words) { Unit }
        return ReviewQueue.build(queue, cards + VocabReview.cards(words), now, newPerDay, maxPerDay).total
    }
}

/** An app's review schedule (review.json, shared format), with its own highlights to pick from. */
open class HighlightReviews<S>(context: Context, val source: ReviewSource<S>) : ReviewCards(context) {
    /** More cards on the same schedule, from outside [source]: the quotes saved in films. Null: none. */
    @Volatile var extra: (() -> List<app.obsi.core.ui.ReviewEntry>)? = null

    /** Every highlight that can be reviewed, due or not. Review picks from these with the schedule and the daily limits. */
    fun all(items: List<S>): List<ReviewDue<S>> = HighlightReview.all(items, source)

    /** What Review has for today. */
    fun today(items: List<S>, newPerDay: Int, maxPerDay: Int, now: Long = System.currentTimeMillis()): List<ReviewDue<S>> =
        HighlightReview.today(items, source, cards.value, newPerDay, maxPerDay, now)

    /** What Review has for today, with the daily limits from [settings]. */
    fun today(items: List<S>, settings: AppSettings, now: Long = System.currentTimeMillis()): List<ReviewDue<S>> =
        today(items, settings.reviewNewPerDay, settings.reviewMaxPerDay, now)

    /** How many cards Review has today: highlights and saved words together. */
    fun todayCount(items: List<S>, words: List<VocabWord>, newPerDay: Int, maxPerDay: Int, now: Long = System.currentTimeMillis()): Int {
        val more = extra?.invoke().orEmpty().map { ReviewQueue.Item(it.highlight.id, it.highlight.createdAt, Unit) }
        val queue = HighlightReview.all(items, source).map { ReviewQueue.Item(it.highlight.id, it.madeAt, Unit) } + more + VocabReview.items(words) { Unit }
        return ReviewQueue.build(queue, cards.value + VocabReview.cards(words), now, newPerDay, maxPerDay).total
    }
}
