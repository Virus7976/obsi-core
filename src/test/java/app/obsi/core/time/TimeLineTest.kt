package app.obsi.core.time

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** test/line.test.ts, case for case. */
class TimeLineTest {
    @Test fun aFullLine() {
        val e = line("- 07:05 – 09:03 **School/Math/Homework** ★5 Finished the 1.8 worksheet #focus [[time-design]] ^t7k2m3")
        assertEquals(7 * 60 + 5, e.start)
        assertEquals(9 * 60 + 3, e.end)
        assertEquals("School/Math/Homework", e.path)
        assertEquals(5, e.rating)
        assertEquals("Finished the 1.8 worksheet #focus [[time-design]]", e.note)
        assertEquals("t7k2m3", e.id)
        assertTrue(e.hasId)
    }

    @Test fun aRunningLineHasNoEnd() {
        val e = line("- 14:10 – **School/Physics** ^t7k2m9")
        assertNull(e.end)
        assertEquals("School/Physics", e.path)
        assertNull(e.rating)
        assertEquals("", e.note)
    }

    @Test fun plusOneEndsOnTheNextDay() {
        assertEquals(1440 + 6 * 60 + 48, line("- 23:12 – 06:48+1 **Body/Sleep** ^t7k2m1").end)
        assertEquals(1440 + 6 * 60 + 48, line("- 23:12 – 06:48 **Body/Sleep** ^a").end)
        assertEquals(2 * 1440 + 60, line("- 22:00 – 01:00+2 **Trip** ^a").end)
    }

    @Test fun forgivingReading() {
        for (l in listOf("- 7:05 - 9:03 **Read** ^x1", "* 07:05 — 09:03 **Read** ^x1", "  + 07:05 –09:03 **Read** ^x1", "- 07:05 – 09:03 **Read** ^x1\r")) {
            val e = TimeLine.parseLine(l)
            assertNotNull(l, e)
            assertEquals(l, 425, e!!.start)
            assertEquals(l, 543, e.end)
            assertEquals(l, "x1", e.id)
        }
        val noId = line("- 07:05 – 09:03 **Read** a good book")
        assertEquals("", noId.id)
        assertFalse(noId.hasId)
        assertEquals("a good book", noId.note)
    }

    @Test fun notEntries() {
        for (l in listOf("Just some text", "- 25:00 – 26:00 **X** ^a", "- 07:05 – 09:03 no path ^a", "## 2026-12-19", "", "- 07:65 – **X** ^a")) assertNull(l, TimeLine.parseLine(l))
        assertTrue(TimeLine.looksLikeEntry("- 07:05 – 09:03 no path ^a"))
        assertFalse(TimeLine.looksLikeEntry("Just text"))
    }

    @Test fun aStarInTheNoteIsNotARating() {
        val e = line("- 08:00 – 09:00 **Music** played ★5 songs ^a")
        assertNull(e.rating)
        assertEquals("played ★5 songs", e.note)
        val f = line("- 08:00 – 09:00 **Music** ★3 ^a")
        assertEquals(3, f.rating)
        assertEquals("", f.note)
    }

    @Test fun writingGivesTheOneExactForm() {
        val cases = listOf(
            "- 07:05 – 09:03 **School/Math/Homework** ★5 Finished the 1.8 worksheet #focus ^t7k2m3",
            "- 14:10 – **School/Physics** ^t7k2m9",
            "- 23:12 – 06:48+1 **Body/Sleep** ^t7k2m1",
            "- 06:48 – 07:05 **Body/Eating** ★3 ^t7k2m2",
            "- 09:03 – 09:25 **Phone** ★1 Scrolled, not worth it ^t7k2m4",
        )
        for (c in cases) assertEquals(c, TimeLine.formatLine(line(c)))
        assertEquals("- 07:05 – 09:03 **Read** ^x1", TimeLine.formatLine(line("* 7:05 - 9:03 **Read** ^x1")))
    }

    @Test fun notesAreOneLineAndCannotFakeAnId() {
        assertEquals("one two three", TimeLine.cleanNote("one\ntwo\r\nthree"))
        assertEquals("text", TimeLine.cleanNote("text ^abc"))
        val l = TimeLine.formatLine(Entry("t1", 60, 120, "A", null, "x\ny ^zz"))
        assertEquals("- 01:00 – 02:00 **A** x y ^t1", l)
        assertEquals("t1", line(l).id)
    }

    @Test fun pathsAreTidied() {
        assertEquals("School/Math", line("- 01:00 – 02:00 ** School / Math ** ^a").path)
        assertEquals("- 00:00 – 00:05 **A/B** ^a", TimeLine.formatLine(Entry("a", 0, 5, "/A//B/", null, "")))
    }

    @Test fun ids() {
        val r = rng(3)
        repeat(50) { assertTrue(Regex("^t[0-9a-z]{6}$").matches(TimeLine.newId(r))) }
        assertEquals(TimeLine.derivedId(425, "Read"), TimeLine.derivedId(425, "read"))
        assertNotEquals(TimeLine.derivedId(425, "Read"), TimeLine.derivedId(426, "Read"))
        assertTrue(Regex("^t[0-9a-z]{6}$").matches(TimeLine.derivedId(1, "x")))
    }

    @Test fun minutes() {
        assertEquals(118, TimeLine.minutes(line("- 07:05 – 09:03 **A** ^a")))
        assertEquals(55, TimeLine.minutes(line("- 07:05 – **A** ^a"), 8 * 60))
        assertEquals(0, TimeLine.minutes(line("- 07:05 – **A** ^a"), 7 * 60))
    }

}
