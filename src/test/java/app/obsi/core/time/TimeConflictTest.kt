package app.obsi.core.time

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** test/conflict.test.ts, case for case. */
class TimeConflictTest {
    private val PATH = "Daily/2026-12-21.md"
    private val ANY_MARK = Regex("""^(<{7}|={7}|>{7}|\|{7})""", RegexOption.MULTILINE)

    /** Jake's note after repeated bad merges: nested markers, a diff3 base marker, never closed in order. */
    private val JAKE = listOf(
        "# Time",
        "```hours",
        "```",
        "",
        "%% hours phone %%",
        "- 15:06 – 15:48 **school** ★1 ^tf7akcu",
        "<<<<<<< HEAD",
        "- 15:48 – 16:13 **school** ★1 ^thitait",
        "=======",
        "- 15:48 – 16:11 **school** ★1 ^thitait",
        "- 16:12 – 16:13 **Friends** ^tdapqiq",
        "<<<<<<< HEAD",
        "- 20:12 – 21:04 **school** ★5 Math #Math ^t43hry5",
        "=======",
        "- 20:12 – 21:04 **school** ★5 ^t43hry5",
        "- 21:06 – 21:47 **Daily Tasks** ★1 Just wasted time ^tfz7ybv",
        "||||||| origin/main",
        "<<<<<<< HEAD",
        "||||||| origin/main",
        "=======",
        "## 2026-12-21",
        "- 05:20 – **claude** ^tzrq49l",
        "- 07:03 – 08:17 **school** #Math ^tlzjj45",
        ">>>>>>> origin/main",
        "%% /hours phone %%",
        "",
        "# Notes",
        "my own words",
        "",
    ).joinToString("\n")

    private val MERGED_PHONE = listOf(
        "%% hours phone %%",
        "- 05:20 – **claude** ^tzrq49l",
        "- 07:03 – 08:17 **school** #Math ^tlzjj45",
        "- 15:06 – 15:48 **school** ★1 ^tf7akcu",
        "- 15:48 – 16:13 **school** ★1 ^thitait",
        "- 16:12 – 16:13 **Friends** ^tdapqiq",
        "- 20:12 – 21:04 **school** ★5 Math #Math ^t43hry5",
        "- 21:06 – 21:47 **Daily Tasks** ★1 Just wasted time ^tfz7ybv",
        "%% /hours phone %%",
    ).joinToString("\n")

    private fun vault(extra: Map<String, String> = emptyMap()) = MemVault(mapOf(".obsidian/daily-notes.json" to DAILY_JSON) + extra)

    @Test fun jakesNoteMergesIntoOneCopyOfEveryEntry() {
        val r = TimeConflict.resolveConflicts(JAKE, "2026-12-21")
        assertNotNull(r)
        assertEquals("# Time\n```hours\n```\n\n$MERGED_PHONE\n\n# Notes\nmy own words\n", r!!.text)
        assertEquals("the six entries the conflict held", 6, r.entries)
        assertNull("a second run finds nothing", TimeConflict.resolveConflicts(r.text, "2026-12-21"))
        assertTrue("the safety check lets the merge through", TimeSafety.keepsTheirText(JAKE, r.text))
    }

    @Test fun aRefreshMergesAndWritesOnceThenNothing() {
        val merged = ArrayList<Pair<String, Int>>()
        val v = vault(mapOf(PATH to JAKE))
        val s = makeStore(v, TestClock("2026-12-21 22:00"), "phone", onConflictMerged = { p, n -> merged += p to n })
        s.loadShared()
        val day = s.day("2026-12-21")
        assertEquals(0, day.bad)
        assertEquals(7, day.entries.size)
        assertFalse(ANY_MARK.containsMatchIn(v[PATH]!!))
        assertTrue(v[PATH]!!.contains(MERGED_PHONE))
        assertEquals(listOf(PATH to 6), merged)
        val writes = v.writes[PATH]
        assertEquals(-1, s.resolveFile(PATH))
        s.day("2026-12-21")
        assertEquals("idempotent: no second write", writes, v.writes[PATH])
        assertEquals("one note to the person", 1, merged.size)
        assertEquals("Merged a sync conflict in 2026-12-21: 6 entries kept from both sides.", TimeConflict.mergedText(PATH, 6))
    }

    @Test fun aConflictWithThePersonsTextIsLeftAlone() {
        val text = listOf(
            "# Time",
            "%% hours phone %%",
            "- 08:00 – 09:00 **A** ^a",
            "<<<<<<< HEAD",
            "- 09:00 – 10:00 **B** ^b",
            "I wrote this on the desk",
            "=======",
            "- 09:00 – 10:30 **B** ^b",
            ">>>>>>> origin/main",
            "%% /hours phone %%",
            "",
        ).joinToString("\n")
        assertNull(TimeConflict.resolveConflicts(text, "2026-12-21"))
        assertFalse("dropping its markers would be refused", TimeSafety.keepsTheirText(text, text.replace("<<<<<<< HEAD\n", "")))
        val v = vault(mapOf(PATH to text))
        val s = makeStore(v, TestClock("2026-12-21 22:00"), "phone")
        s.loadShared()
        assertEquals(-1, s.resolveFile(PATH))
        assertEquals("markers and the person's line still count as unreadable", 4, s.day("2026-12-21").bad)
        assertEquals(text, v[PATH])
    }

    @Test fun oursIsMergedEvenWithThePersonsBesideIt() {
        val text = listOf(
            "<<<<<<< HEAD", "my words", "=======", "their words", ">>>>>>> origin/main",
            "# Time", "%% hours phone %%",
            "<<<<<<< HEAD", "- 09:00 – 10:00 **B** ^b", "=======", "- 09:00 – 10:30 **B** ^b", ">>>>>>> origin/main",
            "%% /hours phone %%",
        ).joinToString("\n")
        val r = TimeConflict.resolveConflicts(text, "2026-12-21")!!
        assertEquals(listOf("<<<<<<< HEAD", "my words", "=======", "their words", ">>>>>>> origin/main", "# Time", "%% hours phone %%", "- 09:00 – 10:30 **B** ^b", "%% /hours phone %%").joinToString("\n"), r.text)
        assertTrue(TimeSafety.keepsTheirText(text, r.text))
    }

    private fun one(a: String, b: String): List<Entry> {
        val t = listOf("%% hours phone %%", "<<<<<<< HEAD", a, "=======", b, ">>>>>>> origin/main", "%% /hours phone %%", "").joinToString("\n")
        return TimeDoc.parseDoc(TimeConflict.resolveConflicts(t, "2026-12-21")!!.text, "2026-12-21").entries
    }

    @Test fun tagsJoinAndAnEndedLineBeatsARunningOne() {
        assertEquals("Math #Math #Work", one("- 20:12 – 21:04 **school** ★5 Math #Math ^x", "- 20:12 – 21:04 **school** ★5 Algebra #Work ^x")[0].note)
        val filled = one("- 20:12 – 21:04 **school** ^x", "- 20:12 – 21:04 **school** ★3 #Math ^x")[0]
        assertEquals(3, filled.rating)
        assertEquals("#Math", filled.note)
        for ((a, b) in listOf("- 05:20 – **claude** ^y" to "- 05:20 – 06:00 **claude** ^y", "- 05:20 – 06:00 **claude** ^y" to "- 05:20 – **claude** ^y")) {
            val es = one(a, b)
            assertEquals(1, es.size)
            assertEquals("the ended line wins", 360, es[0].end)
        }
        assertEquals(16 * 60 + 13, one("- 15:48 – 16:11 **s** ^z", "- 15:48 – 16:13 **s** ^z")[0].end)
    }

    @Test fun eachSideWithItsOwnRegionMarkers() {
        val text = listOf(
            "# Time", "<<<<<<< HEAD", "%% hours phone %%", "- 08:00 – 09:00 **A** ^a", "%% /hours phone %%", "=======",
            "%% hours phone %%", "- 08:00 – 09:00 **A** ^a", "- 09:00 – 10:00 **B** ^b", "%% /hours phone %%", ">>>>>>> origin/main",
            "", "%% hours desk %%", "- 11:00 – 12:00 **C** ^c", "%% /hours desk %%", "",
        ).joinToString("\n")
        val r = TimeConflict.resolveConflicts(text, "2026-12-21")!!
        assertEquals(listOf("# Time", "%% hours phone %%", "- 08:00 – 09:00 **A** ^a", "- 09:00 – 10:00 **B** ^b", "%% /hours phone %%", "", "%% hours desk %%", "- 11:00 – 12:00 **C** ^c", "%% /hours desk %%", "").joinToString("\n"), r.text)
        assertEquals(2, r.entries)
    }

    @Test fun aLoneLeftoverMarkerInARegionGoes() {
        val text = "# Time\n%% hours phone %%\n- 08:00 – 09:00 **A** ^a\n>>>>>>> origin/main\n%% /hours phone %%\n\n>>>>>>> a quote of mine\n"
        val r = TimeConflict.resolveConflicts(text, "2026-12-21")!!
        assertEquals("# Time\n%% hours phone %%\n- 08:00 – 09:00 **A** ^a\n%% /hours phone %%\n\n>>>>>>> a quote of mine\n", r.text)
        assertEquals(0, r.entries)
        assertEquals(listOf(false), TimeConflict.conflictZones(Lines(r.text)).map { it.ours })
    }

    @Test fun aMonthFileEntriesGoBackUnderTheirDays() {
        val text = listOf(
            "%% hours phone %%", "## 2026-12-20", "- 08:00 – 09:00 **A** ^a",
            "<<<<<<< HEAD", "## 2026-12-21", "- 10:00 – 11:00 **B** ^b", "=======", "- 09:00 – 09:30 **X** ^x", "## 2026-12-21", "- 10:00 – 11:15 **B** ^b", ">>>>>>> origin/main",
            "- 12:00 – 13:00 **C** ^c", "%% /hours phone %%", "",
        ).joinToString("\n")
        val r = TimeConflict.resolveConflicts(text, "")!!
        assertEquals(listOf("%% hours phone %%", "## 2026-12-20", "- 08:00 – 09:00 **A** ^a", "- 09:00 – 09:30 **X** ^x", "## 2026-12-21", "- 10:00 – 11:15 **B** ^b", "- 12:00 – 13:00 **C** ^c", "%% /hours phone %%", "").joinToString("\n"), r.text)
    }

    @Test fun aWriteMergesFirstNoMarkersNothingDoubled() {
        val v = vault(mapOf(PATH to JAKE))
        val s = makeStore(v, TestClock("2026-12-21 22:00"), "desk")
        s.loadShared()
        s.start("Reading")
        val text = v[PATH]!!
        assertFalse(ANY_MARK.containsMatchIn(text))
        assertTrue("phone's lines merged, once each", text.contains(MERGED_PHONE))
        val es = TimeDoc.parseDoc(text, "2026-12-21").entries
        assertEquals(es.size, es.map { it.device + it.id }.toSet().size)
        assertEquals(1, es.count { it.device == "desk" })
        assertTrue(text.endsWith("# Notes\nmy own words\n"))
    }

    @Test fun anEntryOnAnotherDayInADailyNoteConflictIsLeft() {
        val text = listOf("%% hours phone %%", "<<<<<<< HEAD", "- 08:00 – 09:00 **A** ^a", "=======", "## 2026-12-22", "- 08:00 – 09:00 **A** ^a", ">>>>>>> origin/main", "%% /hours phone %%").joinToString("\n")
        assertNull(TimeConflict.resolveConflicts(text, "2026-12-21"))
    }

    @Test fun crlfStaysCrlf() {
        val text = "%% hours phone %%\r\n<<<<<<< HEAD\r\n- 08:00 – 09:00 **A** ^a\r\n=======\r\n- 08:00 – 09:30 **A** ^a\r\n>>>>>>> origin/main\r\n%% /hours phone %%\r\n"
        assertEquals("%% hours phone %%\r\n- 08:00 – 09:30 **A** ^a\r\n%% /hours phone %%\r\n", TimeConflict.resolveConflicts(text, "2026-12-21")!!.text)
    }
    /** Jake's 2026-12-23 month file after git's union merge: the phone and the desk changed one entry. */
    private val UNION_MONTH = listOf(
        "---", "tags: [hours-log]", "month: 2026-12", "---", "",
        "%% hours desk %%", "## 2026-12-23",
        "- 07:00 – 08:48 **sleep** ^tsleep01",
        "- 08:48 – 09:44 **school** ★5 ^th5fmwb",
        "- 08:48 – 09:41 **school** ★5 #physics ^th5fmwb",
        "- 09:41 – **school** ^twyqlyv",
        "%% /hours desk %%", "",
    ).joinToString("\n")

    @Test fun aUnionMergeKeepsEachEntryOnceTheFullerLine() {
        assertTrue(TimeConflict.mayHaveConflict(UNION_MONTH))
        val r = TimeConflict.resolveConflicts(UNION_MONTH, "")!!
        val ids = r.text.lines().filter { it.contains("^th5fmwb") }
        assertEquals(r.text, 1, ids.size)
        assertTrue(ids[0], ids[0].contains("09:44") && ids[0].contains("#physics") && ids[0].contains("★5"))
        assertTrue(r.text.contains("- 09:41 – **school** ^twyqlyv"))
        assertTrue(r.text.contains("^tsleep01"))
        assertTrue(r.text.startsWith("---\ntags: [hours-log]\nmonth: 2026-12\n---\n"))
        assertEquals("one entry was twice", 1, r.entries)
        assertNull("a second run finds nothing", TimeConflict.resolveConflicts(r.text, ""))
        assertTrue(TimeSafety.keepsTheirText(UNION_MONTH, r.text))
    }

    @Test fun oneIdOnTwoDevicesIsNotATwin() {
        val text = listOf("%% hours desk %%", "## 2026-12-23", "- 08:00 – 09:00 **A** ^ta", "%% /hours desk %%",
            "%% hours phone %%", "## 2026-12-23", "- 08:00 – 09:00 **A** ^ta", "%% /hours phone %%", "").joinToString("\n")
        assertNull(TimeConflict.resolveConflicts(text, ""))
    }

    @Test fun aMonthFileWithTwinsIsMergedOnWrite() {
        val path = "Obsi/ObsiTime/2026-12.md"
        val v = vault(mapOf(TimeShared.SHARED_PATH to "---\nstorage: month\n---\n", path to UNION_MONTH))
        val s = makeStore(v, TestClock("2026-12-23 10:00"), "desk")
        s.loadShared()
        s.start("Reading")
        assertEquals(v[path]!!, 1, v[path]!!.lines().count { it.contains("^th5fmwb") })
    }

    @Test fun theFolderGetsGitAttributesOnceAndNeverOverwritten() {
        val v = vault(mapOf(TimeShared.SHARED_PATH to "---\nstorage: month\n---\n"))
        makeStore(v, TestClock("2026-12-23 10:00"), "desk").loadShared()
        assertEquals(TimeConflict.GIT_ATTRIBUTES, v["Obsi/ObsiTime/.gitattributes"])
        val mine = vault(mapOf(TimeShared.SHARED_PATH to "---\nstorage: month\n---\n", "Obsi/ObsiTime/.gitattributes" to "*.md text\n"))
        makeStore(mine, TestClock("2026-12-23 10:00"), "desk").loadShared()
        assertEquals("*.md text\n", mine["Obsi/ObsiTime/.gitattributes"])
        val fresh = vault()
        makeStore(fresh, TestClock("2026-12-23 10:00"), "desk").loadShared()
        assertNull("no settings file yet: the vault is not set up", fresh["Obsi/ObsiTime/.gitattributes"])
    }
}
