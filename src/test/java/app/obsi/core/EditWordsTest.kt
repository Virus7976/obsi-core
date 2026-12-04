package app.obsi.core

import app.obsi.core.ai.FillIn
import app.obsi.core.data.Cue
import app.obsi.core.data.TranscriptDoc
import app.obsi.core.data.Transcripts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EditWordsTest {
    private val cues = listOf(
        Cue(0.0, 2.0, "the stoic philosophy of", listOf(0.0, 0.3, 0.6, 1.2)),
        Cue(2.0, 2.0, "mark is cool", listOf(0.0, 0.4, 0.7)),
    )
    private fun text(c: List<Cue>) = TranscriptDoc.build(c, emptyList(), 1, false).text.trim()

    @Test fun oneWordForOne() {
        val (out, delta) = Transcripts.replaceWords(cues, 1, 1, "Stoic")
        assertEquals("the Stoic philosophy of mark is cool", text(out))
        assertEquals(0, delta)
        assertEquals(cues[0].offs, out[0].offs)
    }

    @Test fun moreWordsKeepTheirTimes() {
        val (out, delta) = Transcripts.replaceWords(cues, 4, 4, "Marcus Aurelius")
        assertEquals("the stoic philosophy of Marcus Aurelius is cool", text(out))
        assertEquals(1, delta)
        assertEquals(4, out[1].offs!!.size)
    }

    @Test fun aPickAcrossTwoCues() {
        val (out, delta) = Transcripts.replaceWords(cues, 3, 4, "of Marcus")
        assertEquals("the stoic philosophy of Marcus is cool", text(out))
        assertEquals(0, delta)
        assertEquals(out[0].text.split(" ").size, out[0].offs!!.size)
        assertEquals(out[1].text.split(" ").size, out[1].offs!!.size)
    }

    @Test fun removingAWord() {
        val (out, delta) = Transcripts.replaceWords(cues, 5, 5, "")
        assertEquals("the stoic philosophy of mark cool", text(out))
        assertEquals(-1, delta)
    }

    @Test fun fillInSendsHighlightsFirstAndShort() {
        val sent = FillIn.input("A talk", "Ann", "> one quote\n> two quote", "x".repeat(10_000))
        assertTrue(sent.indexOf("Their highlights") < sent.indexOf("Text:"))
        assertTrue(sent.length < 4300)
    }

    @Test fun fillInDropsALabel() {
        assertEquals("Habits beat goals.", FillIn.tidy("\"Big Idea: Habits beat goals.\"", "Big Idea"))
    }

    @Test fun contextStartsAtASentence() {
        val t = "Some words before, e.g., this one. A whole sentence here. THE QUOTE. After it. More after."
        val s = t.indexOf("THE QUOTE")
        val (b, a) = app.obsi.core.data.Highlights.aroundText(t, s, s + 10, chars = 40)
        assertEquals("A whole sentence here.", b)
        assertTrue(a, a.startsWith("After it."))
    }
}
