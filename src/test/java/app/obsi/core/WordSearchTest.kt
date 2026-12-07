package app.obsi.core

import app.obsi.core.data.WordSearch
import app.obsi.core.ui.Dictionary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WordSearchTest {
    private val saved = listOf("ephemeral", "didactically", "forbearance", "candid", "timely")

    @Test fun yourWordsAreFoundSpelledWrongOrHalfTyped() {
        assertEquals(listOf("ephemeral"), WordSearch.local("ephem", saved))
        assertEquals(listOf("ephemeral"), WordSearch.local("ephemral", saved))
        assertEquals(listOf("forbearance"), WordSearch.local("forbaerance", saved))
        assertEquals(listOf("didactically"), WordSearch.local("didacticly", saved))
        assertTrue(WordSearch.local("zebra", saved).isEmpty())
        // One or two letters: only words that start with them.
        assertNull(WordSearch.score("ca", "ephemeral"))
        assertEquals(1, WordSearch.score("ca", "candid"))
    }

    @Test fun aSpellingFixComesBeforeTheTypo() {
        // As Datamuse answers "recieve": the typo is a listed word, but rare.
        val sounds = listOf("recieve" to 0.033, "receive" to 47.9, "relieve" to 6.9, "rajiv" to 0.58)
        val starts = listOf("recieve", "recieved", "reciever")
        val list = WordSearch.rankRemote("recieve", sounds, starts)
        assertEquals("receive", list.first())
        assertFalse("rajiv" in list)
        assertEquals("receive", WordSearch.best("recieve", emptyList(), list))
    }

    @Test fun aRealWordYouTypedStaysFirst() {
        // A rare real word is not a common sound-alike, so it comes from the words that start like it.
        assertEquals("fugacious", WordSearch.best("fugacious", emptyList(), WordSearch.rankRemote("fugacious", listOf("fugacious" to 0.01), listOf("fugacious", "fugaciousness"))))
        // A real word is not swapped for a more common one that sounds like it (what Datamuse gives for "posterity").
        val post = listOf("posterity" to 2.04, "peace treaty" to 2.5, "prosperity" to 10.9, "pastorate" to 0.28, "austerity" to 1.4, "hostility" to 9.6)
        assertEquals("posterity", WordSearch.best("posterity", emptyList(), WordSearch.rankRemote("posterity", post, listOf("posterity", "posterities", "prosperity"))))
        // A saved word you typed exactly wins, even over a longer saved word.
        assertEquals("candid", WordSearch.best("candid", WordSearch.local("candid", saved), listOf("candidate")))
        // A word you are still typing: the dictionary's first guess, not your longer saved word.
        assertEquals("time", WordSearch.best("time", WordSearch.local("time", saved), listOf("time", "timely")))
        // No internet: your closest word.
        assertEquals("ephemeral", WordSearch.best("ephemral", WordSearch.local("ephemral", saved), emptyList()))
    }

    @Test fun yourWordsComeFirstAndNoneTwice() {
        assertEquals(listOf("ephemeral", "ephemerality", "ephemerally"), WordSearch.merge(listOf("ephemeral"), listOf("Ephemeral", "ephemerality", "ephemerally")))
    }

    @Test fun datamuseFrequenciesAreRead() {
        val text = """[{"word":"receive","score":1,"tags":["f:47.926155"]},{"word":"send up","tags":["f:0.4"]},{"word":"odd"}]"""
        assertEquals(listOf("receive" to 47.926155, "odd" to 0.0), WordSearch.parseSounds(text))
        assertTrue(WordSearch.parseSounds("not json").isEmpty())
    }

    @Test fun searchOffersTheDictionaryOnlyForAWordOrTwo() {
        assertTrue(Dictionary.isWord("ephemral"))
        assertTrue(Dictionary.isWord("send up"))
        assertTrue(Dictionary.isWord("don't"))
        assertFalse(Dictionary.isWord("how the heart pumps blood"))
        assertFalse(Dictionary.isWord("chapter 8"))
        assertFalse(Dictionary.isWord("a"))
    }

    @Test fun swappedLettersCountAsOneSlip() {
        assertEquals(1, WordSearch.distance("teh", "the"))
        assertEquals(1, WordSearch.distance("recieve", "receive"))
        assertEquals(2, WordSearch.distance("didacticly", "didactically"))
        assertEquals(0, WordSearch.distance("word", "word"))
    }
}
