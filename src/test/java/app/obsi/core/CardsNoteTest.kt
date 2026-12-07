package app.obsi.core

import app.obsi.core.data.CardsNote
import app.obsi.core.data.Lookup
import app.obsi.core.data.VocabMerge
import app.obsi.core.data.VocabWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CardsNoteTest {
    private val note = listOf(
        "---",
        "tags: cards",
        "---",
        "# My cards",
        "",
        "Cs + Ch + P + A :: Current situation, hypothesis, plan, action",
        "- Capital of Peru :: Lima",
        "",
        "> The guards, too, treated the common criminals",
        "> with a certain forbearance.",
        "— [Nineteen Eighty-Four](https://x.com)",
        "",
        "> ==Discipline is choosing what you want most.==",
        "> — Abraham Lincoln",
        "",
        "> [!quote] Not a source line",
        "> Fair is foul.",
        "",
        "```",
        "inside :: code",
        "```",
        "Just a line with no card.",
    ).joinToString("\n")

    @Test fun cardsAndQuotesAreRead() {
        val c = CardsNote.parse(note)
        assertEquals(c.joinToString { it.word }, 5, c.size)
        assertEquals("card", c[0].kind)
        assertEquals("Cs + Ch + P + A", c[0].word)
        assertEquals("Current situation, hypothesis, plan, action", c[0].meaning)
        assertEquals("Capital of Peru", c[1].word)
        assertEquals("quote", c[2].kind)
        assertEquals("The guards, too, treated the common criminals with a certain forbearance.", c[2].word)
        assertEquals("Nineteen Eighty-Four", c[2].source)
        assertEquals("Discipline is choosing what you want most.", c[3].word)
        assertEquals("Abraham Lincoln", c[3].source)
        assertEquals("Fair is foul.", c[4].word)
        assertEquals("", c[4].source)
    }

    @Test fun onlyNewOnesAreAddedAndADeletedOneStaysDeleted() {
        val c = CardsNote.parse(note)
        val have = listOf(VocabWord("capital of peru", gone = true), VocabWord("Fair is foul.", kind = "quote"))
        val fresh = CardsNote.fresh(c, have)
        assertEquals(3, fresh.size)
        assertTrue(fresh.none { it.word == "Capital of Peru" || it.word == "Fair is foul." })
    }

    @Test fun anOlderAppNeverWipesWhatKindACardIs() {
        val mine = VocabWord("Front", meaning = "Back", kind = "card", at = 1)
        val old = VocabWord("Front", meaning = "Back", at = 2)
        val m = VocabMerge.merge(listOf(mine), listOf(old), now = 3)
        assertEquals("card", m.single().kind)
    }

    @Test fun similarWordsAreRead() {
        val s = Lookup.parseSimilar("""[{"word":"patience","score":1},{"word":"self control"},{"word":"a very long phrase"},{"word":"patience"}]""")
        assertEquals(listOf("patience", "self control"), s)
    }

    @Test fun thePlainMeaningIsTheFirstRealOne() {
        val tab = "\\t"
        val text = "[{\"word\":\"run\",\"defs\":[\"v${tab}(obsolete) To risk. \",\"v${tab}(intransitive) To move swiftly. \"]}]"
        assertEquals("To move swiftly.", Lookup.parsePlain(text, "run"))
        assertEquals("", Lookup.parsePlain("[]", "run"))
        assertEquals("", Lookup.parsePlain("[{\"word\":\"ran\",\"defs\":[\"v${tab}Moved.\"]}]", "run"))
        val name = "[{\"word\":\"bell\",\"defs\":[\"n${tab}A surname. \",\"v${tab}To ring. \",\"n${tab}A hollow metal cup that rings. \"]}]"
        assertEquals("A hollow metal cup that rings.", Lookup.parsePlain(name, "bell", "Noun"))
        assertEquals("To ring.", Lookup.parsePlain(name, "bell"))
    }

    @Test fun aFormOfAWordPointsToTheWord() {
        assertEquals("run", Lookup.formOf("simple past of run"))
        assertEquals("concatenate", Lookup.formOf("present participle and gerund of concatenate"))
        assertEquals("mouse", Lookup.formOf("plural of mouse"))
        assertEquals(null, Lookup.formOf("Patient self-control; restraint and tolerance under provocation."))
        assertEquals(null, Lookup.formOf("The action of forbearing"))
    }

    @Test fun aClozeLineIsOneCardForEachNumber() {
        val got = CardsNote.parse("- {{c1::Paris}} is the capital of {{c2::France::a country}}.\n{{c1::Mitochondria}} make energy, and {{c1::ATP}} carries it.")
        assertEquals(
            listOf(
                Triple("[…] is the capital of France.", "Paris", "Paris is the capital of France."),
                Triple("Paris is the capital of [a country].", "France", "Paris is the capital of France."),
                Triple("[…] make energy, and […] carries it.", "Mitochondria, ATP", "Mitochondria make energy, and ATP carries it."),
            ),
            got.map { Triple(it.word, it.meaning, it.context) },
        )
        assertTrue(got.all { it.kind == "card" })
    }

    @Test fun aThreeColonCardAsksBothWays() {
        val got = CardsNote.parse("Hola ::: Hello\nCat :: Gato")
        assertEquals(listOf("Hola" to "Hello", "Hello" to "Hola", "Cat" to "Gato"), got.map { it.word to it.meaning })
    }

    @Test fun aLineDeletedInObsidianTakesItsCardsAway() {
        val before = CardsNote.parse("Cat :: Gato\nHola ::: Hello\n{{c1::Paris}} is in {{c2::France}}.").map { it.key }.toSet()
        val after = CardsNote.parse("Cat :: Gato\n").map { it.key }.toSet()
        assertEquals(setOf("hola", "hello", "[…] is in france.", "paris is in […]."), CardsNote.deleted(before, after))
        // The first time (nothing seen yet), nothing is taken away.
        assertTrue(CardsNote.deleted(emptySet(), after).isEmpty())
    }
}
