package app.obsi.core.time

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** ObsiTime never drops or changes the person's own text: the guard, and every write path that leans on it. */
class TimeSafetyTest {
    private val DAILY = Place("Time", false, false)
    private val TEMPLATE = "---\ntags:\n  - daily\nm_log:\n---\n# {{date:dddd}}\n\n# Time\n```hours\n```\n\n# Notes\n"

    private fun vault(extra: Map<String, String> = emptyMap()) =
        MemVault(mapOf(".obsidian/daily-notes.json" to DAILY_JSON, "Templates/Daily Note Template.md" to TEMPLATE) + extra)

    /** A vault that runs every change twice (as a write does when the note changed under it), or fails one path. */
    private class Flaky(val v: MemVault, var twice: Boolean = false, var failPath: String? = null) : TimeIo by v {
        override fun process(path: String, fn: (String) -> String) {
            if (path == failPath) throw ChangedWhileWritingException(path)
            if (twice) v.files[path]?.let { fn(it) }
            v.process(path, fn)
        }
    }

    private fun store(io: TimeIo, v: MemVault, clock: TestClock, device: String = "desk") = TimeStore(
        StoreEnv(
            io = io,
            fmt = PlainFormatter,
            device = { device },
            daily = { DailyNote.dailyConfig(DailyFiles(v[".obsidian/daily-notes.json"], null, null)) },
            clock = clock.now,
            rand = rng(),
        ),
    )

    // ------------------------------------------------------------ The guard

    @Test fun ourLinesMayChangeTheirsMayNot() {
        val old = "---\ntags: [daily]\ntime-total: 30\n---\n# Day\nMy words\n\n# Time\n%% hours desk %%\n- 09:00 – 09:30 **A** ^a\n%% /hours desk %%\n"
        // Entry changed, totals changed, a region added: all ours.
        val ok = old.replace("time-total: 30", "time-total: 45").replace("- 09:00 – 09:30 **A** ^a", "- 09:00 – 09:45 **A** ^a") +
            "\n%% hours phone %%\n- 10:00 – **B** ^b\n%% /hours phone %%\n"
        assertTrue(TimeSafety.keepsTheirText(old, ok))
        // Their line gone.
        assertFalse(TimeSafety.keepsTheirText(old, old.replace("My words\n", "")))
        // Their line changed.
        assertFalse(TimeSafety.keepsTheirText(old, old.replace("My words", "My word")))
        // Their key changed.
        assertFalse(TimeSafety.keepsTheirText(old, old.replace("tags: [daily]", "tags: []")))
        // The whole note emptied.
        assertFalse(TimeSafety.keepsTheirText(old, ""))
        // The region taken out (entries moved elsewhere): fine.
        assertTrue(TimeSafety.keepsTheirText(old, "---\ntags: [daily]\n---\n# Day\nMy words\n\n# Time\n"))
    }

    @Test fun aLineInOurRegionWeCannotReadIsTheirs() {
        val old = "# Time\n%% hours desk %%\n- 09:00 – 09:30 **A** ^a\nremember to call\n%% /hours desk %%\n"
        assertFalse(TimeSafety.keepsTheirText(old, "# Time\n"))
        assertTrue(TimeSafety.keepsTheirText(old, "# Time\n%% hours desk %%\nremember to call\n%% /hours desk %%\n"))
    }

    @Test fun keysWithWordsOrListsAreTheirs() {
        val old = "---\ntime-total: lots\ntime-school:\n  - a\nrating: 4\n---\n"
        assertFalse(TimeSafety.keepsTheirText(old, "---\ntime-total: 5\ntime-school:\n  - a\nrating: 4\n---\n"))
        assertFalse(TimeSafety.keepsTheirText(old, "---\ntime-total: lots\ntime-school: 5\nrating: 4\n---\n"))
        // A number under a key without our prefix is theirs when the prefix is given.
        assertFalse(TimeSafety.keepsTheirText(old, "---\ntime-total: lots\ntime-school:\n  - a\n---\n") { it.startsWith("time-") })
    }

    @Test fun crlfAndBomNotesAreComparedByLine() {
        val old = "\uFEFF# Day\r\nMy words\r\n"
        val l = Lines(old)
        TimeFrontmatter.setKey(l, "time-total", "5")
        assertEquals("\uFEFF---\r\ntime-total: 5\r\n---\r\n# Day\r\nMy words\r\n", l.toString())
        assertTrue(TimeSafety.keepsTheirText(old, l.toString()))
        assertNotNull(TimeFrontmatter.fmRange(Lines(l.toString())))
    }

    @Test fun onlyPlainUtf8IsWritten() {
        assertTrue(TimeSafety.roundTrips("héllo \uFEFF".toByteArray(Charsets.UTF_8)))
        // "é" saved as Windows-1252.
        assertFalse(TimeSafety.roundTrips(byteArrayOf(0x68, 0xE9.toByte(), 0x6C)))
    }

    // ------------------------------------------------------------ Regions

    @Test fun anUnclosedRegionNeverSwallowsTheirText() {
        val l = Lines("# Time\n%% hours desk %%\n- 01:00 – 02:00 **A** ^a\n\nI typed this under it.\nAnd this.\n")
        TimeDoc.putEntry(l, "desk", "d", line("- 03:00 – 04:00 **B** ^b"), DAILY)
        assertEquals("# Time\n%% hours desk %%\n- 01:00 – 02:00 **A** ^a\n- 03:00 – 04:00 **B** ^b\n%% /hours desk %%\n\nI typed this under it.\nAnd this.\n", l.toString())
        val p = TimeDoc.parseDoc(l, "d")
        assertEquals(0, p.bad.size)
        assertEquals(2, p.entries.size)
    }

    @Test fun duplicateMarkersKeepEveryLine() {
        val text = "# Time\n%% hours desk %%\n- 01:00 – 02:00 **A** ^a\nnote to self\n%% hours desk %%\n- 05:00 – 06:00 **C** ^c\n%% /hours desk %%\n"
        val l = Lines(text)
        TimeDoc.putEntry(l, "desk", "d", line("- 03:00 – 04:00 **B** ^b"), DAILY)
        assertTrue(TimeSafety.keepsTheirText(text, l.toString()))
        assertEquals(3, TimeDoc.parseDoc(l, "d").entries.size)
    }

    // ------------------------------------------------------------ The store

    @Test fun totalsNeverOverwriteAKeyOfTheirs() {
        val v = vault(mapOf("Daily/2026-12-19.md" to "---\ntime-total: lots of time\n---\n# Day\n"))
        val c = TestClock("2026-12-19 09:00")
        val s = store(v, v, c)
        s.loadShared()
        val r = s.start("Read")
        val t = v["Daily/2026-12-19.md"]!!
        assertTrue(t.contains("time-total: lots of time\n"))
        assertTrue("the entry is still saved", t.contains("^${r.entry.id}"))
    }

    @Test fun aNoteThatKeepsChangingSendsTheEntryToWaiting() {
        val v = vault(mapOf("Daily/2026-12-19.md" to "# Day\n"))
        val io = Flaky(v, failPath = "Daily/2026-12-19.md")
        val c = TestClock("2026-12-19 09:00")
        val s = store(io, v, c)
        s.loadShared()
        val r = s.start("Read")
        assertEquals("# Day\n", v["Daily/2026-12-19.md"])
        assertTrue(v[TimeStore.WAITING_PATH]!!.contains("^${r.entry.id}"))
        assertEquals(r.entry.id, s.running()!!.id)
        // Once the note can be written, the entry moves in.
        io.failPath = null
        assertEquals(1, s.flushWaiting())
        assertTrue(v["Daily/2026-12-19.md"]!!.contains("^${r.entry.id}"))
        assertFalse(v[TimeStore.WAITING_PATH]!!.contains("^${r.entry.id}"))
    }

    @Test fun countsStayRightWhenAChangeRunsTwice() {
        val v = vault()
        val io = Flaky(v)
        val c = TestClock("2026-12-19 09:00")
        val s = store(io, v, c)
        s.loadShared()
        s.add("2026-12-19", Entry("", 540, 600, "A", null, ""))
        s.add("2026-12-19", Entry("", 600, 660, "B", null, ""))
        v.put(TimeShared.SHARED_PATH, "---\nstorage: month\n---\n")
        s.loadShared()
        io.twice = true
        assertEquals(Moved(2, 0), s.moveEntries(StorageMode.DailyNote))
    }
}
