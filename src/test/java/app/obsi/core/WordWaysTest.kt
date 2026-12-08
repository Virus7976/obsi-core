package app.obsi.core

import app.obsi.core.data.Cloze
import app.obsi.core.data.Lookup
import app.obsi.core.data.ReviewCard
import app.obsi.core.data.WordWays
import app.obsi.core.data.WordWays.Way
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WordWaysTest {
    private fun review(step: Int) = ReviewCard("vocab:x", state = ReviewCard.REVIEW, step = step)

    @Test fun aNewOrLearningWordIsAskedTheSameWay() {
        assertEquals(Way.MEANING, WordWays.pick(null, true, true))
        assertEquals(Way.MEANING, WordWays.pick(ReviewCard("v", state = ReviewCard.LEARNING, learnStep = 1), true, true))
        assertEquals(Way.MEANING, WordWays.pick(ReviewCard("v", state = ReviewCard.RELEARNING, step = 3), true, true))
    }

    @Test fun eachReviewAsksANewWay() {
        val ways = (1..8).map { WordWays.pick(review(it), true, true) }
        for (i in 1 until ways.size) assertNotEquals(ways[i - 1], ways[i])
        assertEquals(Way.values().toSet(), ways.toSet())
    }

    @Test fun aWayWithNothingToShowIsSkipped() {
        val ways = (1..8).map { WordWays.pick(review(it), hasMeaning = false, hasExamples = false) }.toSet()
        assertEquals(setOf(Way.USE_IT, Way.MEANING), ways)
    }

    @Test fun formsOfTheWordAreFound() {
        val s = "She was deceived twice, and deceiving her again was hard."
        assertEquals(listOf("deceived", "deceiving"), WordWays.find(s, "deceive").map { s.substring(it) })
        assertEquals(listOf("Forbearance"), WordWays.find("Forbearance is a virtue.", "forbearance").map { "Forbearance is a virtue.".substring(it) })
        // Letters before it make another word.
        assertTrue(WordWays.find("Start the car.", "art").isEmpty())
        // A longer word that only starts the same is another word.
        assertTrue(WordWays.find("Which candidate is she backing?", "candid").isEmpty())
        assertEquals(listOf("candidly"), WordWays.find("He spoke candidly.", "candid").map { "He spoke candidly.".substring(it) })
        assertEquals(listOf("stopped"), WordWays.find("It stopped.", "stop").map { "It stopped.".substring(it) })    }

    @Test fun theGapHidesEveryForm() {
        assertEquals("He showed _____ with the noisy kids.", WordWays.blank("He showed forbearance with the noisy kids.", "forbearance"))
        assertNull(WordWays.blank("Nothing here.", "forbearance"))
    }

    @Test fun eachReviewShowsANewSentenceButNeverYourOwn() {
        val own = "He showed forbearance."
        val list = listOf(own, "Forbearance is a virtue.", "Do not mistake patience for forbearance.")
        val seen = (1..4).map { WordWays.exampleFor(list, own, review(it)) }
        assertTrue(seen.none { it == own })
        assertEquals(2, seen.toSet().size)
        assertNull(WordWays.exampleFor(listOf(own), own, review(1)))
    }

    @Test fun examplesComeFromWiktionaryThenTatoeba() {
        val parts = listOf(Lookup.Part("Noun", "English", listOf(Lookup.Sense("x", listOf("<i>His <b>forbearance</b> in the face of insults was admired.</i>", "Too short forbearance")))))
        val tat = """{"results":[{"text":"Do not mistake patience for forbearance.","lang":"eng"},{"text":"Ne confonds pas forbearance et patience ici.","lang":"fra"},{"text":"Nothing about the word at all here.","lang":"eng"}]}"""
        assertEquals(
            listOf("His forbearance in the face of insults was admired.", "Do not mistake patience for forbearance."),
            WordWays.examples("forbearance", parts, tat),
        )
        assertTrue(WordWays.parseTatoeba("not json").isEmpty())
    }

    @Test fun aMeaningThatOnlyPointsToAnotherWordIsFollowed() {
        assertEquals("In a didactic way" to "didactic", Lookup.pointsTo("In a didactic manner."))
        assertEquals("in a candid way" to "candid", Lookup.pointsTo("in a candid manner; frankly."))
        assertEquals("The quality of being kind" to "kind", Lookup.pointsTo("The quality of being kind."))
        assertNull(Lookup.pointsTo("Patient self-control; restraint and tolerance under provocation."))
        assertNull(Lookup.pointsTo("In a hurry, people forget things."))
        assertEquals("In a pedagogical way" to "pedagogical", Lookup.pointsTo("In a pedagogical manner, like a pedagogue."))
        assertEquals(
            "In a didactic way: instructive or intended to teach or demonstrate, especially with regard to morality.",
            Lookup.joinMeaning("In a didactic way", Lookup.parsePlain(
                """[{"word":"didactic","defs":["adj\tInstructive or intended to teach or demonstrate, especially with regard to morality. ","adj\tExcessively moralizing. "]}]""",
                "didactic",
            )),
        )
    }

    @Test fun eachReviewOfAHighlightHidesADifferentWord() {
        val text = "Marcus Aurelius wrote the Meditations while leading armies along the Danube frontier."
        val first = Cloze.pick(text)
        assertEquals(first, Cloze.turn(text, null, 0))
        val gaps = (0..2).map { Cloze.turn(text, null, it) }
        assertEquals(3, gaps.toSet().size)
        // A pick made before comes first, and the others never sit on top of it.
        val ai = Cloze.find(text, "Meditations")!!
        assertEquals(ai, Cloze.turn(text, ai, 0))
        (1..2).map { Cloze.turn(text, ai, it)!! }.forEach { g -> assertTrue(g.end <= ai.start || g.start >= ai.end) }
    }
}
