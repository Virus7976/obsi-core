package app.obsi.core.time

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** test/doc.test.ts, case for case. */
class TimeDocTest {
    private val DAILY = Place("Time", false, false)
    private val LOG = Place("", true, false)

    @Test fun theDesignsDailyNote() {
        val p = TimeDoc.parseDoc(DESIGN_NOTE, "2026-12-19")
        assertEquals(listOf("phone", "desk"), p.regions.map { it.device })
        assertEquals(6, p.entries.size)
        assertEquals(0, p.bad.size)
        assertEquals(listOf("phone", "phone", "phone", "phone", "phone", "desk"), p.entries.map { it.device })
        assertTrue(p.entries.all { it.date == "2026-12-19" })
        assertNull(p.entries[4].end)
        assertEquals("Wrote the storage part [[time-design]]", p.entries[5].note)
    }

    @Test fun writingChangesOnlyLinesInsideOurRegion() {
        val l = Lines(DESIGN_NOTE)
        TimeDoc.putEntry(l, "desk", "2026-12-19", line("- 20:15 – 21:00 **Read** ^tnew001"), DAILY)
        val before = DESIGN_NOTE.split("\n")
        val now = l.toString().split("\n")
        assertEquals(before.size + 1, now.size)
        assertEquals("- 20:15 – 21:00 **Read** ^tnew001", now[22])
        assertEquals(before.subList(0, 22), now.subList(0, 22))
        assertEquals(before.subList(22, before.size), now.subList(23, now.size))
    }

    @Test fun startOrderAndSameIdReplaces() {
        val l = Lines("# Time\n%% hours desk %%\n- 08:00 – 09:00 **A** ^a\n- 12:00 – 13:00 **C** ^c\n%% /hours desk %%\n")
        TimeDoc.putEntry(l, "desk", "d", line("- 10:00 – 11:00 **B** ^b"), DAILY)
        TimeDoc.putEntry(l, "desk", "d", line("- 06:00 – 07:00 **Z** ^z"), DAILY)
        TimeDoc.putEntry(l, "desk", "d", line("- 10:00 – 11:30 **B** ★5 ^b"), DAILY)
        assertEquals("# Time\n%% hours desk %%\n- 06:00 – 07:00 **Z** ^z\n- 08:00 – 09:00 **A** ^a\n- 10:00 – 11:30 **B** ★5 ^b\n- 12:00 – 13:00 **C** ^c\n%% /hours desk %%\n", l.toString())
    }

    @Test fun newRegionUnderHeadingAfterHoursBlock() {
        val l = Lines("# Plan\nx\n\n# Time\n```hours\n```\n\n# Notes\ny\n")
        TimeDoc.ensureRegion(l, "desk", DAILY)
        assertEquals("# Plan\nx\n\n# Time\n```hours\n```\n%% hours desk %%\n%% /hours desk %%\n\n# Notes\ny\n", l.toString())
    }

    @Test fun secondDeviceRegionAfterFirst() {
        val l = Lines("# Time\n%% hours phone %%\n- 08:00 – 09:00 **A** ^a\n%% /hours phone %%\n# Next\n")
        TimeDoc.ensureRegion(l, "desk", DAILY)
        assertEquals("# Time\n%% hours phone %%\n- 08:00 – 09:00 **A** ^a\n%% /hours phone %%\n\n%% hours desk %%\n%% /hours desk %%\n\n# Next\n", l.toString())
    }

    @Test fun noHeadingAddedAtEnd() {
        val l = Lines("---\na: 1\n---\n# Day\ntext\n\n\n")
        TimeDoc.ensureRegion(l, "desk", DAILY)
        assertEquals("---\na: 1\n---\n# Day\ntext\n\n# Time\n%% hours desk %%\n%% /hours desk %%\n\n\n", l.toString())
        val m = Lines("text")
        TimeDoc.ensureRegion(m, "desk", DAILY)
        assertEquals("text\n\n# Time\n%% hours desk %%\n%% /hours desk %%", m.toString())
        val empty = Lines("")
        TimeDoc.ensureRegion(empty, "desk", DAILY)
        assertEquals("# Time\n%% hours desk %%\n%% /hours desk %%\n", empty.toString())
    }

    @Test fun headingAnyLevelAnyCaseNotInCode() {
        val l = Lines("```\n# Time\n```\n## time\n")
        TimeDoc.ensureRegion(l, "desk", DAILY)
        assertEquals("```\n# Time\n```\n## time\n%% hours desk %%\n%% /hours desk %%\n", l.toString())
    }

    @Test fun movedRegionUsedWhereItIs() {
        val l = Lines("%% hours desk %%\n%% /hours desk %%\n# Time\n")
        TimeDoc.putEntry(l, "desk", "d", line("- 01:00 – 02:00 **A** ^a"), DAILY)
        assertEquals("%% hours desk %%\n- 01:00 – 02:00 **A** ^a\n%% /hours desk %%\n# Time\n", l.toString())
    }

    @Test fun userEditsKept() {
        val text = "# Time\nMy own line above\n%% hours desk %%\n- 08:00 – 09:00 **A** my edit ^a\nsomething I typed\n- 10:00 – 11:00 **B** ^b\n%% /hours desk %%\nMy own line below\n"
        val l = Lines(text)
        val p = TimeDoc.parseDoc(l, "d")
        assertEquals(2, p.entries.size)
        assertEquals(1, p.bad.size)
        assertEquals("something I typed", p.bad[0].text)
        TimeDoc.putEntry(l, "desk", "d", line("- 08:00 – 09:30 **A** my edit ^a"), DAILY)
        assertEquals(text.replace("09:00 **A**", "09:30 **A**"), l.toString())
    }

    @Test fun malformedLinesKeptAndCounted() {
        val l = Lines("%% hours desk %%\n- 08:00 – 09:00 no path ^x\n- 99:00 – **A** ^y\n- 10:00 – 11:00 **B** ^b\n%% /hours desk %%\n")
        val p = TimeDoc.parseDoc(l, "d")
        assertEquals(1, p.entries.size)
        assertEquals(2, p.bad.size)
        TimeDoc.putEntry(l, "desk", "d", line("- 12:00 – 13:00 **C** ^c"), DAILY)
        assertTrue(l.toString().contains("- 08:00 – 09:00 no path ^x\n- 99:00 – **A** ^y\n"))
    }

    @Test fun crlfStaysCrlf() {
        val l = Lines("# Time\r\n%% hours desk %%\r\n%% /hours desk %%\r\n")
        TimeDoc.putEntry(l, "desk", "d", line("- 01:00 – 02:00 **A** ^a"), DAILY)
        assertEquals("# Time\r\n%% hours desk %%\r\n- 01:00 – 02:00 **A** ^a\r\n%% /hours desk %%\r\n", l.toString())
    }

    @Test fun unclosedRegionRunsToNextHeading() {
        val l = Lines("# Time\n%% hours desk %%\n- 01:00 – 02:00 **A** ^a\n\n# Next\n")
        val r = TimeDoc.findRegions(l)
        assertEquals(-1, r[0].close)
        assertEquals(2, r[0].end)
        TimeDoc.putEntry(l, "desk", "d", line("- 03:00 – 04:00 **B** ^b"), DAILY)
        assertEquals("# Time\n%% hours desk %%\n- 01:00 – 02:00 **A** ^a\n- 03:00 – 04:00 **B** ^b\n%% /hours desk %%\n\n# Next\n", l.toString())
    }

    @Test fun markersInCodeAreNotRegions() {
        val p = TimeDoc.parseDoc("```\n%% hours desk %%\n- 01:00 – 02:00 **A** ^a\n%% /hours desk %%\n```\n", "d")
        assertEquals(0, p.regions.size)
        assertEquals(0, p.entries.size)
    }

    @Test fun monthFileDayHeadings() {
        val text = "---\ntags: [hours-log]\nmonth: 2026-12\n---\n%% hours phone %%\n## 2026-12-19\n- 07:05 – 09:03 **School/Math/Homework** ★5 Finished the 1.8 worksheet ^t7k2m3\n- 09:03 – 09:25 **Phone** ★1 ^t7k2m4\n## 2026-12-20\n- 08:00 – **School/Physics** ^t7k3a0\n%% /hours phone %%\n\n%% hours desk %%\n## 2026-12-19\n- 19:30 – 20:15 **Projects/ObsiTime** ★4 ^t8a1c4\n%% /hours desk %%\n"
        val p = TimeDoc.parseDoc(text)
        assertEquals(
            listOf(
                listOf("phone", "2026-12-19", "t7k2m3"),
                listOf("phone", "2026-12-19", "t7k2m4"),
                listOf("phone", "2026-12-20", "t7k3a0"),
                listOf("desk", "2026-12-19", "t8a1c4"),
            ),
            p.entries.map { listOf(it.device, it.date, it.id) },
        )
        val l = Lines(text)
        TimeDoc.putEntry(l, "desk", "2026-12-21", line("- 09:00 – 10:00 **A** ^a"), LOG)
        TimeDoc.putEntry(l, "desk", "2026-12-18", line("- 09:00 – 10:00 **Z** ^z"), LOG)
        TimeDoc.putEntry(l, "desk", "2026-12-19", line("- 08:00 – 09:00 **B** ^b"), LOG)
        assertTrue(l.toString().endsWith("%% hours desk %%\n## 2026-12-18\n- 09:00 – 10:00 **Z** ^z\n## 2026-12-19\n- 08:00 – 09:00 **B** ^b\n- 19:30 – 20:15 **Projects/ObsiTime** ★4 ^t8a1c4\n## 2026-12-21\n- 09:00 – 10:00 **A** ^a\n%% /hours desk %%\n"))
        assertTrue("the phone's region is untouched", l.toString().startsWith(text.substring(0, text.indexOf("%% hours desk %%"))))
    }

    @Test fun monthFileNewRegionAtEnd() {
        val l = Lines("---\nmonth: 2026-12\n---\n")
        TimeDoc.putEntry(l, "desk", "2026-12-19", line("- 09:00 – 10:00 **A** ^a"), LOG)
        assertEquals("---\nmonth: 2026-12\n---\n\n%% hours desk %%\n## 2026-12-19\n- 09:00 – 10:00 **A** ^a\n%% /hours desk %%\n", l.toString())
    }

    @Test fun removingLastEntryOfDayRemovesHeading() {
        val l = Lines("%% hours desk %%\n## 2026-12-19\n- 09:00 – 10:00 **A** ^a\n## 2026-12-20\n- 09:00 – 10:00 **B** ^b\n%% /hours desk %%\n")
        assertTrue(TimeDoc.removeEntry(l, "a"))
        assertEquals("%% hours desk %%\n## 2026-12-20\n- 09:00 – 10:00 **B** ^b\n%% /hours desk %%\n", l.toString())
        assertFalse(TimeDoc.removeEntry(l, "nope"))
        TimeDoc.removeEntry(l, "b")
        assertEquals("%% hours desk %%\n%% /hours desk %%\n", l.toString())
    }

    @Test fun replaceEntryEditsAnotherDevicesLine() {
        val l = Lines(DESIGN_NOTE)
        val ok = TimeDoc.replaceEntry(l, line("- 14:10 – 15:00 **School/Physics** ^t7k2m9").copy(device = "phone"), false, "2026-12-19")
        assertTrue(ok)
        assertTrue(l.toString().contains("- 14:10 – 15:00 **School/Physics** ^t7k2m9\n%% /hours phone %%"))
    }

    @Test fun hiddenRegions() {
        val text = "# Time\n%% hours desk\n- 08:00 – 09:00 **A** ^a\n/hours desk %%\n"
        val p = TimeDoc.parseDoc(text, "d")
        assertEquals(1, p.entries.size)
        assertTrue(p.regions[0].hidden)
        val l = Lines(text)
        TimeDoc.putEntry(l, "desk", "d", line("- 10:00 – 11:00 **B** ^b"), DAILY)
        assertEquals("# Time\n%% hours desk %%\n- 08:00 – 09:00 **A** ^a\n- 10:00 – 11:00 **B** ^b\n%% /hours desk %%\n", l.toString())
        val m = Lines(l.toString())
        TimeDoc.ensureRegion(m, "desk", DAILY.copy(hidden = true))
        assertEquals(text.replace("^a\n", "^a\n- 10:00 – 11:00 **B** ^b\n"), m.toString())
    }

    @Test fun removeRegionTakesOneBlankLine() {
        val l = Lines(DESIGN_NOTE)
        TimeDoc.removeRegion(l, "desk")
        assertTrue(l.toString().endsWith("%% /hours phone %%\n"))
        assertFalse(TimeDoc.removeRegion(l, "nope"))
    }

    @Test fun deviceNamesAreOneWord() {
        assertEquals("my-laptop", TimeDoc.cleanDevice("My Laptop"))
        assertEquals("desk", TimeDoc.cleanDevice("  "))
        assertEquals("desk_2", TimeDoc.cleanDevice("Desk_2"))
    }

    @Test fun noIdGetsStableId() {
        val a = TimeDoc.parseDoc("%% hours desk %%\n- 08:00 – 09:00 **A**\n%% /hours desk %%\n", "d").entries[0]
        val b = TimeDoc.parseDoc("%% hours desk %%\n- 08:00 – 09:00 **A**\n%% /hours desk %%\n", "d").entries[0]
        assertEquals(a.id, b.id)
        assertFalse(a.hasId)
    }

    @Test fun removeRegionKeepsBlankBeforeNextHeading() {
        val l = Lines("# Time\n```hours\n```\n%% hours desk %%\n- 08:00 – 09:00 **A** ^a\n%% /hours desk %%\n\n# Notes\n")
        TimeDoc.removeRegion(l, "desk")
        assertEquals("# Time\n```hours\n```\n\n# Notes\n", l.toString())
    }
}
