package app.obsi.core.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptionsTest {
    private val lines = listOf(
        Captions.Line(1.5, 3.0, "Hello there"),
        Captions.Line(0.0, 1.2, "First"),
        Captions.Line(3.0, 0.0, "No end of its own"),
        Captions.Line(5.0, 9.0, "   "),
        Captions.Line(6.0, 20.0, "Runs long\n\nwith a blank line"),
        Captions.Line(8.0, 10.0, "a --> b & <c>"),
    )

    @Test fun timesInBothFormats() {
        assertEquals("00:00:01,500", Captions.time(1.5, ','))
        assertEquals("01:02:03.004", Captions.time(3723.004, '.'))
        assertEquals("00:00:00,000", Captions.time(-2.0, ','))
    }

    @Test fun tidySortsDropsBlanksAndFixesEnds() {
        val t = Captions.tidy(lines)
        assertEquals(listOf("First", "Hello there", "No end of its own", "Runs long\nwith a blank line", "a -> b & <c>"), t.map { it.text })
        // No end: runs to the next line's start.
        assertEquals(6.0, t[2].end, 0.0001)
        // Runs into the next line: cut back to it.
        assertEquals(8.0, t[3].end, 0.0001)
        // Last line keeps its own end.
        assertEquals(10.0, t[4].end, 0.0001)
        t.zipWithNext().forEach { (a, b) -> assertTrue("${a.text} overlaps ${b.text}", a.end <= b.start + 1e-9) }
    }

    @Test fun srtIsNumberedAndBlankLineSeparated() {
        val srt = Captions.srt(lines)
        assertTrue(srt.startsWith("1\n00:00:00,000 --> 00:00:01,200\nFirst\n\n2\n00:00:01,500 --> 00:00:03,000\nHello there\n\n"))
        assertFalse("a blank line inside a cue would end it", "long\n\nwith" in srt)
        assertTrue("5\n" in srt)
    }

    @Test fun vttHasHeaderAndEscapes() {
        val vtt = Captions.vtt(lines, "My video")
        assertTrue(vtt.startsWith("WEBVTT - My video\n\n00:00:00.000 --> 00:00:01.200\nFirst\n\n"))
        assertTrue("a -&gt; b &amp; &lt;c&gt;" in vtt)
        // "-->" shows only on the five timing lines, never in the words.
        assertEquals(5, Regex("-->").findAll(vtt).count())
    }

    @Test fun clipKeepsOnlyItsStretchFromZero() {
        val c = Captions.clip(lines, 2.0, 7.0)
        assertEquals(listOf("Hello there", "No end of its own", "Runs long\nwith a blank line"), c.map { it.text })
        assertEquals(0.0, c[0].start, 0.0001)
        assertEquals(1.0, c[0].end, 0.0001)
        assertEquals(5.0, c.last().end, 0.0001)
        assertTrue(Captions.clip(lines, 5.0, 5.0).isEmpty())
    }
}
