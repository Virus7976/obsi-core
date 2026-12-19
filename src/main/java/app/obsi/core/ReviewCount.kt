package app.obsi.core

import android.content.Context
import app.obsi.core.data.AppSettings
import app.obsi.core.data.ReviewCard
import app.obsi.core.data.ReviewQueue
import app.obsi.core.data.VocabReview
import app.obsi.core.data.Vocabulary
import app.obsi.core.share.SharedReview
import app.obsi.core.widget.WidgetSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * How many cards Review has today. One number, the same on the Home badge, in the daily reminder, on the
 * widgets and at the top of Review: this app's picked highlights, saved words and cards, and the other apps'
 * picked highlights, within the daily limits.
 */
object ReviewCount {
    /**
     * The count, with no Android in it. [made] is each card id with when it was made; [others] is how many
     * cards the other apps sent (their app keeps their schedule, so they are always due).
     */
    fun count(made: List<Pair<String, Long>>, schedule: Map<String, ReviewCard>, others: Int, now: Long, newPerDay: Int, maxPerDay: Int): Int {
        val items = made.map { ReviewQueue.Item(it.first, it.second, Unit) } +
            (0 until others).map { ReviewQueue.Item("other:$it", 0L, Unit, external = true) }
        return ReviewQueue.build(items, schedule, now, newPerDay, maxPerDay).total
    }

    /** Today's count with [others] cards from the other apps. Reads only what is in memory; still best off the main thread. */
    fun local(context: Context, others: Int = 0, now: Long = System.currentTimeMillis()): Int {
        val app = context.applicationContext
        val deck = (app as? WidgetSource)?.let { runCatching { it.reviewDeck() }.getOrNull() }
        val words = runCatching { VocabReview.studying(Vocabulary.get(app).words.value) }.getOrDefault(emptyList())
        val settings = (app as? ObsiHost)?.settings?.value ?: AppSettings()
        val made = deck?.highlights.orEmpty().map { it.id to it.madeAt } + words.map { VocabReview.id(it) to it.addedAt }
        val schedule = deck?.cards?.cards?.value.orEmpty() + VocabReview.cards(words)
        return count(made, schedule, others, now, settings.reviewNewPerDay, settings.reviewMaxPerDay)
    }

    /**
     * How many cards the other Obsi apps on this phone send to Review. Asks each of them, which starts any
     * that is not running: use it only with this app on screen. Each answer is kept for [othersCached].
     */
    suspend fun others(context: Context): Int = withContext(Dispatchers.IO) {
        Brand.others.filter { it.installed(context) }.sumOf { other ->
            runCatching { app.obsi.core.share.SharedHighlights.read(context, other, "picked").size }.getOrNull()
                ?.also { OthersDue.put(context, other, it) } ?: OthersDue.get(context, other)
        }
    }

    /**
     * The other apps' cards as last heard: from [others], or sent by those apps when their count changed
     * ([OthersDue.tell]). Starts no other app, so widgets, alarms and anything in the background use this.
     */
    fun othersCached(context: Context): Int = Brand.others.filter { it.installed(context) }.sumOf { OthersDue.get(context, it) }

    /** Today's whole count, the other apps' cards included. Asks the other apps: with this app on screen only. */
    suspend fun today(context: Context, now: Long = System.currentTimeMillis()): Int {
        val o = others(context)
        return withContext(Dispatchers.Default) { local(context, o, now) }
    }

    /** Today's whole count, with the other apps' cards as last heard. Starts no other app. */
    suspend fun todayCached(context: Context, now: Long = System.currentTimeMillis()): Int =
        withContext(Dispatchers.Default) { local(context, othersCached(context), now) }

    /** Review at a glance, for Stats: what you memorize, what you studied today, what comes up this week, what you know well. */
    data class Summary(val memorizing: Int, val studiedToday: Int, val thisWeek: Int, val wellKnown: Int)

    /** [Summary] of [cards], with no Android in it. Well known: Anki's "mature", three weeks or more of memory. */
    fun summary(cards: Collection<ReviewCard>, now: Long): Summary {
        val picked = cards.filter { it.chosen && !it.dropped }
        val today = app.obsi.core.data.ReviewCards.dayStart(now)
        val week = now + 7 * app.obsi.core.data.ReviewCards.DAY
        return Summary(
            memorizing = picked.size,
            studiedToday = cards.count { it.lastAt >= today },
            thisWeek = picked.count { it.kind != ReviewCard.NEW && it.due in (now + 1)..week },
            wellKnown = picked.count { it.kind == ReviewCard.REVIEW && it.stability >= 21.0 },
        )
    }
}
