package app.obsi.core.player

import app.obsi.core.data.Para
import app.obsi.core.data.TranscriptDoc
import app.obsi.core.data.Word
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReadPlaceTest {
    /** A doc of words, each at its own second, one paragraph. */
    private fun doc(vararg words: Pair<String, Double>): TranscriptDoc {
        val sb = StringBuilder()
        val ws = ArrayList<Word>()
        words.forEach { (w, t) ->
            if (sb.isNotEmpty()) sb.append(' ')
            val a = sb.length
            sb.append(w)
            ws += Word(t, a, sb.length)
        }
        return TranscriptDoc(sb.toString(), ws, listOf(Para(0, sb.length, 0.0, 0, ws.lastIndex)), emptyList(), emptyList())
    }

    private val stops = doc(
        "One" to 0.0, "two." to 0.4, "Three" to 0.8, "four" to 1.2, "five." to 1.6, "Six" to 2.0, "seven." to 2.4,
    )

    @Test fun sentenceEndsAtAStop() {
        assertEquals(2..4, ReadPlace.sentence(stops, 3))
        assertEquals(0..1, ReadPlace.sentence(stops, 0))
        assertEquals(5..6, ReadPlace.sentence(stops, 6))
        assertNull(ReadPlace.sentence(stops, -1))
    }

    @Test fun autoCaptionsWithNoStopsSplitAtAPause() {
        val d = doc("so" to 0.0, "here" to 0.3, "we" to 0.6, "go" to 0.9, "and" to 3.0, "then" to 3.3, "more" to 3.6)
        assertEquals(4..6, ReadPlace.sentence(d, 5))
        assertEquals(0..3, ReadPlace.sentence(d, 2))
    }

    @Test fun aShortBreakStartsRightThere() {
        assertEquals(1.7, ReadPlace.resumeAt(stops, 1.7, 60_000L), 0.0001)
    }

    @Test fun aLongerBreakStartsAtTheSentence() {
        val d = doc(
            "Intro" to 0.0, "here." to 5.0, "This" to 10.0, "is" to 10.5, "the" to 11.0, "point." to 11.5, "Next" to 12.0, "one." to 12.5,
        )
        assertEquals(10.0 - ReadPlace.LEAD_SEC, ReadPlace.resumeAt(d, 11.2, 10 * 60_000L), 0.0001)
        // A night away: one sentence more, when that is close enough. "here." follows a long pause, so it starts one.
        assertEquals(5.0 - ReadPlace.LEAD_SEC, ReadPlace.resumeAt(d, 11.2, 13 * 60 * 60_000L), 0.0001)
    }

    @Test fun neverGoesBackFurtherThanTheLimit() {
        val words = (0 until 60).map { (if (it == 59) "end." else "word") to it * 1.0 }.toTypedArray()
        val d = doc(*words)
        // No stop and no pause for a minute: back a few seconds only.
        assertEquals(47.0, ReadPlace.resumeAt(d, 50.0, 10 * 60_000L), 0.0001)
    }
}
