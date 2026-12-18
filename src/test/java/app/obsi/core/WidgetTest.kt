package app.obsi.core

import app.obsi.core.data.Cloze
import app.obsi.core.data.ReviewCard
import app.obsi.core.data.ReviewCards
import app.obsi.core.data.VocabReview
import app.obsi.core.data.VocabWord
import app.obsi.core.widget.ContinueText
import app.obsi.core.widget.ReviewPick
import app.obsi.core.widget.WidgetCard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Review and Continue widgets' rules: which card shows, what it says, and the row lines. */
class WidgetTest {
    private val now = 1_800_000_000_000L
    private val day = ReviewCards.DAY

    private fun h(id: String, text: String = "A highlight with enough words to make a card from it.", note: String = "") =
        ReviewPick.of(WidgetCard(id, text, note, "The Video", now - 10 * day))

    private fun picked(id: String, due: Long, state: Int = ReviewCard.REVIEW) =
        ReviewCard(id, due = due, chosen = true, state = state, step = if (state == ReviewCard.REVIEW) 2 else 0, firstAt = now - 30 * day, lastAt = now - 5 * day)

    // Which card shows

    @Test fun showsTheDueCardFirstAndCountsAll() {
        val cards = listOf(h("a"), h("b"), h("c"))
        val schedule = mapOf(
            "a" to picked("a", now + 3 * day),
            "b" to picked("b", now - day),
            "c" to ReviewCard("c", chosen = true),
        )
        val p = ReviewPick.pick(cards, schedule, now, 20, 200)
        assertEquals("b", p.card?.id)
        assertEquals(2, p.total)
        assertEquals(setOf("b", "c"), p.dueIds)
        assertNull(p.nextAt)
    }

    @Test fun unpickedHighlightsNeverShow() {
        val p = ReviewPick.pick(listOf(h("a")), emptyMap(), now, 20, 200)
        assertNull(p.card)
        assertEquals(0, p.total)
        assertNull(p.nextAt)
    }

    @Test fun learningCardComesBeforeDue() {
        val cards = listOf(h("a"), h("b"))
        val schedule = mapOf("a" to picked("a", now - day), "b" to picked("b", now - 1000, ReviewCard.LEARNING))
        assertEquals("b", ReviewPick.pick(cards, schedule, now, 20, 200).card?.id)
    }

    @Test fun allDoneSaysWhenTheNextCardComes() {
        val cards = listOf(h("a"), h("b"))
        val schedule = mapOf("a" to picked("a", now + 3 * day), "b" to picked("b", now + 5 * day))
        val p = ReviewPick.pick(cards, schedule, now, 20, 200)
        assertNull(p.card)
        assertEquals(now + 3 * day, p.nextAt)
        assertEquals("Next card in 3 days", ReviewPick.next(p.nextAt, now))
    }

    @Test fun aCardHeldBackByTheDailyLimitComesTomorrow() {
        val schedule = mapOf("a" to ReviewCard("a", chosen = true))
        // A new card was already studied today, and the limit is one a day.
        val p = ReviewPick.pick(listOf(h("a")), schedule + ("x" to ReviewCard("x", firstAt = now)), now, 1, 200)
        assertNull(p.card)
        assertEquals(ReviewCards.nextDayStart(now), p.nextAt)
    }

    @Test fun aGradedCardLeavesTodaysCards() {
        val cards = listOf(h("a"))
        val before = mapOf("a" to picked("a", now - day))
        assertTrue("a" in ReviewPick.pick(cards, before, now, 20, 200).dueIds)
        val after = mapOf("a" to ReviewCards.answer(before["a"], "a", ReviewCards.GOOD, now))
        assertFalse("a" in ReviewPick.pick(cards, after, now, 20, 200).dueIds)
    }

    @Test fun savedWordsShowWithHighlights() {
        val w = VocabWord("lucid", meaning = "Clear and easy to understand.", addedAt = now - day, source = "A Book")
        val cards = listOf(ReviewPick.of(w))
        val p = ReviewPick.pick(cards, VocabReview.cards(listOf(w)), now, 20, 200)
        assertEquals("vocab:lucid", p.card?.id)
        assertEquals("lucid", p.card?.wordKey)
    }

    // What a card says

    @Test fun aWordAsksForItsMeaning() {
        val f = ReviewPick.face(ReviewPick.of(VocabWord("lucid", meaning = "Clear.")), null)
        assertEquals("What does it mean?", f.ask)
        assertEquals("lucid", f.front)
        assertEquals("Clear.", f.answer)
        assertEquals("No meaning saved yet.", ReviewPick.face(ReviewPick.of(VocabWord("odd")), null).answer)
    }

    @Test fun aCardYouWroteShowsItsBack() {
        val f = ReviewPick.face(ReviewPick.of(VocabWord("Capital of Peru?", meaning = "Lima", kind = "card")), null)
        assertEquals("", f.ask)
        assertEquals("Capital of Peru?", f.front)
        assertEquals("Lima", f.answer)
    }

    @Test fun aHighlightWithAGapHidesTheWord() {
        val text = "The quick brown fox jumps over the lazy dog."
        val gap = Cloze.Gap(text.indexOf("fox"), text.indexOf("fox") + 3)
        val f = ReviewPick.face(h("a", text, note = "my note"), gap)
        assertEquals("Which word is missing?", f.ask)
        assertEquals("my note", f.detail)
        val (front, range) = ReviewPick.shown(f, revealed = false)
        assertFalse(front.contains("fox"))
        assertEquals("____", front.substring(range!!.first, range.last + 1))
        val (back, r2) = ReviewPick.shown(f, revealed = true)
        assertEquals("fox", back.substring(r2!!.first, r2.last + 1))
    }

    @Test fun aHighlightWithoutAGapShowsItAll() {
        val f = ReviewPick.face(h("a", "Short text here."), null)
        assertEquals("", f.ask)
        val (front, range) = ReviewPick.shown(f, false)
        assertEquals("Short text here.", front)
        assertNull(range)
    }

    @Test fun aNoteOnlyHighlightShowsTheNote() {
        val f = ReviewPick.face(h("a", "", note = "Only a note"), null)
        assertEquals("Only a note", f.front)
        assertEquals("", f.detail)
    }

    @Test fun spacesAreSqueezedAndTheGapStillFits() {
        val text = "One   two\n\nthree  four five six seven."
        val gap = Cloze.Gap(text.indexOf("four"), text.indexOf("four") + 4)
        val (back, r) = ReviewPick.shown(ReviewPick.face(h("a", text), gap), true)
        assertEquals("One two three four five six seven.", back)
        assertEquals("four", back.substring(r!!.first, r.last + 1))
    }

    @Test fun aLongHighlightIsCutSoTheGapShows() {
        val text = (1..80).joinToString(" ") { "word$it" } + " target end."
        val gap = Cloze.Gap(text.indexOf("target"), text.indexOf("target") + 6)
        val (front, r) = ReviewPick.shown(ReviewPick.face(h("a", text), gap), true, max = 240)
        assertTrue(front.startsWith("…"))
        assertEquals("target", front.substring(r!!.first, r.last + 1))
        assertTrue(r.first < 240)
    }

    // The short lines

    @Test fun headerCounts() {
        assertEquals("Review", ReviewPick.count(0))
        assertEquals("1 to review", ReviewPick.count(1))
        assertEquals("12 to review", ReviewPick.count(12))
    }

    @Test fun nextCardLines() {
        assertNull(ReviewPick.next(null, now))
        assertEquals("Next card in 1 min", ReviewPick.next(now + 20_000, now))
        assertEquals("Next card in 10 min", ReviewPick.next(now + 10 * ReviewCards.MINUTE, now))
        assertEquals("Next card tomorrow", ReviewPick.next(ReviewCards.nextDayStart(now) + 60 * ReviewCards.MINUTE, now))
    }

    @Test fun rowLines() {
        assertEquals("40% · 12 min left", ContinueText.line(0.4f, 12))
        assertEquals("1 h 5 min left", ContinueText.line(null, 65))
        assertEquals("Book · 99%", ContinueText.line(0.999f, 0, "Book"))
        assertEquals("", ContinueText.line(0f, null))
    }

    @Test fun timedRow() {
        val r = ContinueText.timed("v1", "A talk", 600.0, 1800.0)
        assertEquals(1f / 3, r.progress!!, 0.001f)
        assertEquals("33% · 20 min left", r.subtitle)
        val unknown = ContinueText.timed("v2", "Live", 100.0, 0.0)
        assertNull(unknown.progress)
        assertEquals("", unknown.subtitle)
    }

    @Test fun readRow() {
        val r = ContinueText.read("a1", "An article", 230, 2300)
        assertEquals(0.1f, r.progress!!, 0.001f)
        assertEquals("10% · 9 min left", r.subtitle)
    }

    @Test fun rowsByHeight() {
        assertEquals(2, ContinueText.rows(0))
        assertEquals(2, ContinueText.rows(180))
        assertEquals(3, ContinueText.rows(260))
    }
}
