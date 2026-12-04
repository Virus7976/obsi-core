package app.obsi.core

import app.obsi.core.data.ReviewCards
import app.obsi.core.data.ReviewQueue
import app.obsi.core.data.VocabReview
import app.obsi.core.data.VocabWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VocabReviewTest {
    private val now = 1_800_000_000_000L
    private fun w(word: String, status: String = "learning", gone: Boolean = false) = VocabWord(word, status = status, addedAt = now - 1000, gone = gone)

    @Test fun savedWordsAreNewCards() {
        val cards = VocabReview.cards(listOf(w("ephemeral"), w("known", "mastered"), w("gone", gone = true)))
        assertEquals(setOf("vocab:ephemeral"), cards.keys)
        assertTrue(cards.values.single().chosen)
    }

    @Test fun aWordKeepsItsSchedule() {
        val id = "vocab:lucid"
        val after = ReviewCards.answer(null, id, ReviewCards.GOOD, now)
        val words = listOf(w("lucid").copy(card = after))
        val p = ReviewQueue.build(VocabReview.items(words) { it }, VocabReview.cards(words), now, 20, 200)
        assertEquals(0, p.new.size)
        assertEquals(after.due, VocabReview.cards(words)[id]!!.due)
    }

    @Test fun wordsShareTheNewLimit() {
        val words = (1..30).map { w("word$it") }
        val p = ReviewQueue.build(VocabReview.items(words) { it }, VocabReview.cards(words), now, 20, 200)
        assertEquals(20, p.new.size)
    }

    @Test fun buriedWordWaits() {
        val id = "vocab:terse"
        val card = app.obsi.core.data.ReviewCard(id, buriedUntil = ReviewCards.nextDayStart(now))
        val words = listOf(w("terse").copy(card = card))
        val p = ReviewQueue.build(VocabReview.items(words) { it }, VocabReview.cards(words), now, 20, 200)
        assertEquals(0, p.total)
    }

    @Test fun aWordFromAnOlderAppKeepsItsSchedule() {
        val card = ReviewCards.answer(null, "vocab:esoteric", ReviewCards.GOOD, now)
        val mine = w("esoteric").copy(card = card, at = now)
        // An older app passed the word on without the schedule, and its copy looks newer.
        val stripped = w("esoteric").copy(at = now + 60_000)
        val merged = app.obsi.core.data.VocabMerge.merge(listOf(mine), listOf(stripped), now + 120_000).single()
        assertEquals(card, merged.card)
        // The same copy with the same time also gives the schedule back.
        val back = app.obsi.core.data.VocabMerge.merge(listOf(w("esoteric").copy(at = now)), listOf(mine), now).single()
        assertEquals(card, back.card)
    }

    @Test fun aNewerScheduleStillWins() {
        val first = ReviewCards.answer(null, "vocab:terse", ReviewCards.GOOD, now)
        val second = ReviewCards.answer(first, "vocab:terse", ReviewCards.GOOD, now + 700_000)
        val merged = app.obsi.core.data.VocabMerge.merge(
            listOf(w("terse").copy(card = first, at = now)), listOf(w("terse").copy(card = second, at = now + 700_000)), now + 800_000,
        ).single()
        assertEquals(second, merged.card)
    }
}
