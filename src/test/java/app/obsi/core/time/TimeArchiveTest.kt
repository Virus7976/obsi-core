package app.obsi.core.time

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Archive files ("Obsi/ObsiTime/Imported from <Source>.md"): read for every date, counted like any entry,
 * never written by tracking, edited in place, gone when the file goes. (test/archive.test.ts)
 */
class TimeArchiveTest {
    private val ARCHIVE = "Obsi/ObsiTime/Imported from WorkingHours.md"
    private val ARCHIVE_TEXT = listOf(
        "---",
        "tags: [hours-log]",
        "---",
        "%% hours import %%",
        "## 2025-03-01",
        "- 09:00 – 10:00 **School/Math** ★5 ^ta1",
        "- 10:00 – 10:30 **Phone** ^tsame",
        "## 2025-03-02",
        "- 08:00 – 09:00 **Body/Gym** ^ta2",
        "- 10:00 – 10:30 **Phone** ^tsame",
        "%% /hours import %%",
        "",
    ).joinToString("\n")

    private fun vault(extra: Map<String, String> = emptyMap()) =
        MemVault(mapOf(".obsidian/daily-notes.json" to DAILY_JSON, ARCHIVE to ARCHIVE_TEXT) + extra)

    @Test fun archiveIsCountedForItsDates() {
        val v = vault()
        val s = makeStore(v, TestClock("2026-12-19 14:10"))
        s.loadShared()
        val d = s.day("2025-03-01")
        assertEquals(listOf("School/Math", "Phone"), d.entries.map { it.path })
        assertEquals(90, d.total)
        assertEquals(listOf("Body/Gym", "Phone"), s.day("2025-03-02").entries.map { it.path })
        assertTrue(s.day("2025-03-03").entries.isEmpty())
        assertTrue(s.isOurs(ARCHIVE))
        assertTrue(s.isArchive(ARCHIVE))
        assertFalse("only right in the folder", s.isArchive("Obsi/ObsiTime/old/Imported from X.md"))
        assertFalse(s.isArchive("Obsi/ObsiTime/Imported from X.sync-conflict-20261219-101010-ABCDEFG.md"))
        assertEquals(ARCHIVE, s.archivePath("WorkingHours"))
        assertEquals("Obsi/ObsiTime/Imported from Toggl Track.md", s.archivePath("Toggl/Track"))
        assertEquals(4, s.archiveEntries().single().entries.size)
    }

    @Test fun archiveIsReadInMonthModeToo() {
        val v = vault(mapOf(TimeShared.SHARED_PATH to "---\nstorage: month\n---\n"))
        val s = makeStore(v, TestClock("2026-12-19 14:10"))
        s.loadShared()
        assertEquals(90, s.day("2025-03-01").total)
        assertEquals("a move between modes leaves the archive alone", 0, s.countIn(StorageMode.Month))
    }

    @Test fun trackingNeverWritesTheArchive() {
        val v = vault()
        val c = TestClock("2025-03-01 11:00")
        val s = makeStore(v, c)
        s.loadShared()
        s.start("Read")
        c.set("2025-03-01 11:30")
        s.stop()
        s.add("2025-03-01", Entry("", 12 * 60, 13 * 60, "Lunch", null, ""))
        assertEquals(ARCHIVE_TEXT, v[ARCHIVE])
        assertEquals(listOf("School/Math", "Phone", "Read", "Lunch"), s.day("2025-03-01").entries.map { it.path })
    }

    @Test fun editRewritesTheLineInPlace() {
        val v = vault()
        val s = makeStore(v, TestClock("2026-12-19 14:10"))
        s.loadShared()
        // A new start keeps the line where it is (nothing else in the file moves).
        s.edit("2025-03-02", "tsame", Edit(start = 7 * 60, rating = 1, note = "Too long"))
        val want = ARCHIVE_TEXT.replace(
            "- 08:00 – 09:00 **Body/Gym** ^ta2\n- 10:00 – 10:30 **Phone** ^tsame",
            "- 08:00 – 09:00 **Body/Gym** ^ta2\n- 07:00 – 10:30 **Phone** ★1 Too long ^tsame",
        )
        assertEquals("only that day's line changed, not the same id a day before", want, v[ARCHIVE])
        assertNull("no daily note is made", v["Daily/2025-03-02.md"])
        assertEquals(1, s.day("2025-03-02").entries.first { it.id == "tsame" }.rating)
        assertEquals(30, s.day("2025-03-01").entries.first { it.id == "tsame" }.min)
        s.remove("2025-03-01", "tsame")
        assertFalse(v[ARCHIVE]!!.contains("- 10:00 – 10:30 **Phone** ^tsame"))
        assertTrue("the other day's line stays", v[ARCHIVE]!!.contains("- 07:00 – 10:30 **Phone** ★1 Too long ^tsame"))
        assertTrue(v[ARCHIVE]!!.contains("## 2025-03-01\n- 09:00 – 10:00 **School/Math** ★5 ^ta1\n## 2025-03-02"))
    }

    @Test fun eachFileIsParsedOncePerChange() {
        val v = vault()
        val s = makeStore(v, TestClock("2026-12-19 14:10"))
        s.loadShared()
        s.days("2025-01-01", "2025-12-31")
        assertEquals("a year of days reads the archive once", 1, v.reads[ARCHIVE])
        s.days("2025-02-01", "2025-03-31")
        s.day("2025-03-01")
        assertEquals("unchanged: taken from the cache", 1, v.reads[ARCHIVE])
        assertTrue(TimeStore.WAITING_PATH !in s.cachedPaths())
        // Changed outside (git pull, the plugin): read again.
        v.put(ARCHIVE, ARCHIVE_TEXT.replace("^ta1", "^ta1\n- 11:00 – 12:00 **Read** ^ta3"))
        assertEquals(150, s.day("2025-03-01").total)
        assertEquals(2, v.reads[ARCHIVE])
        // Our own edit forgets the parse too.
        s.edit("2025-03-01", "ta3", Edit(end = 11 * 60 + 30))
        assertEquals(120, s.day("2025-03-01").total)
    }

    @Test fun waitingIsCachedToo() {
        val waiting = "---\ntags: [hours-log]\n---\n%% hours phone %%\n## 2025-03-05\n- 09:00 – 10:00 **Walk** ^tw1\n%% /hours phone %%\n"
        val v = vault(mapOf(TimeStore.WAITING_PATH to waiting))
        val s = makeStore(v, TestClock("2026-12-19 14:10"))
        s.loadShared()
        assertEquals(60, s.days("2025-03-01", "2025-03-31").first { it.date == "2025-03-05" }.total)
        assertEquals(1, v.reads[TimeStore.WAITING_PATH])
    }

    @Test fun deletingTheFileTakesItAllOut() {
        val v = vault()
        val s = makeStore(v, TestClock("2026-12-19 14:10"))
        s.loadShared()
        assertEquals(90, s.day("2025-03-01").total)
        v.delete(ARCHIVE)
        assertEquals(0, s.day("2025-03-01").total)
        assertTrue(s.cachedPaths().none { s.isArchive(it) })
    }

    @Test fun theDatesOwnEntryWinsOverTheArchive() {
        val note = "# Time\n%% hours phone %%\n- 09:00 – 09:45 **School/Math** ★4 Redone ^ta1\n%% /hours phone %%\n"
        val v = vault(mapOf("Daily/2025-03-01.md" to note, "Obsi/ObsiTime/Imported from Toggl.md" to "%% hours import %%\n## 2025-03-01\n- 09:00 – 10:00 **School/Math** ^ta1\n- 13:00 – 14:00 **Gym** ^tg1\n%% /hours import %%\n"))
        val s = makeStore(v, TestClock("2026-12-19 14:10"))
        s.loadShared()
        val d = s.day("2025-03-01")
        assertEquals("one ta1, from the note; one tsame, from the first archive", listOf("ta1", "tsame", "tg1"), d.entries.map { it.id })
        assertEquals(45, d.entries.first { it.id == "ta1" }.min)
        // An edit finds the note's line first.
        s.edit("2025-03-01", "ta1", Edit(rating = 2))
        assertTrue(v["Daily/2025-03-01.md"]!!.contains("**School/Math** ★2 Redone ^ta1"))
        assertEquals(ARCHIVE_TEXT, v[ARCHIVE])
    }
}
