package app.obsi.core.time

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** test/store.test.ts, case for case, on an in-memory vault. */
class TimeStoreTest {
    private val TEMPLATE = "---\ntags:\n  - daily\nm_log:\nb_log:\n---\n# {{date:dddd}}\n\n# Schedule\n\n# Time\n```hours\n```\n\n# Notes\n"
    private val SHARED = TimeShared.SHARED_PATH
    private val WAITING = TimeStore.WAITING_PATH

    private fun vault(extra: Map<String, String> = emptyMap()) =
        MemVault(mapOf(".obsidian/daily-notes.json" to DAILY_JSON, "Templates/Daily Note Template.md" to TEMPLATE) + extra)

    private fun at(s: String) = TestClock.at(s)

    @Test fun startMakesTodaysNoteFromTemplate() {
        val v = vault()
        val c = TestClock("2026-12-19 14:10")
        val s = makeStore(v, c)
        s.loadShared()
        val r = s.start("School/Math")
        // No phone seen: this desk writes the totals too.
        assertEquals("---\ntags:\n  - daily\nm_log:\nb_log:\ntime-total: 0\ntime-untracked: 0\ntime-good: 0\n---\n# Saturday\n\n# Schedule\n\n# Time\n```hours\n```\n%% hours desk %%\n- 14:10 – **School/Math** ^${r.entry.id}\n%% /hours desk %%\n\n# Notes\n", v["Daily/2026-12-19.md"])
        assertNull(r.ended)
        assertNull("no settings file is made just by tracking", v[SHARED])
        assertEquals(r.entry.id, s.running()!!.id)
    }

    @Test fun switchingStopAndMisTaps() {
        val v = vault()
        val c = TestClock("2026-12-19 09:00")
        val s = makeStore(v, c)
        s.loadShared()
        val a = s.start("Read")
        c.set("2026-12-19 09:45")
        val b = s.start("Phone")
        assertEquals(a.entry.id, b.ended!!.id)
        assertEquals(45, b.ended!!.min)
        c.set("2026-12-19 10:00")
        assertEquals(15, s.stop()!!.min)
        assertNull(s.running())
        val d = s.day("2026-12-19")
        assertEquals(listOf(Triple("Read", 540, 585), Triple("Phone", 585, 600)), d.entries.map { Triple(it.path, it.start, it.end) })
        s.start("Oops")
        assertNull(s.stop())
        assertEquals(2, s.day("2026-12-19").entries.size)
        assertNull("stop with nothing running does nothing", s.stop())
    }

    @Test fun pastMidnightEndsWithPlusOne() {
        val v = vault()
        val c = TestClock("2026-12-19 23:12")
        val s = makeStore(v, c)
        s.loadShared()
        val r = s.start("Body/Sleep")
        c.set("2026-12-20 06:48")
        s.start("Body/Eating")
        assertTrue(v["Daily/2026-12-19.md"]!!.contains("- 23:12 – 06:48+1 **Body/Sleep** ^${r.entry.id}"))
        assertTrue(v["Daily/2026-12-20.md"]!!.contains("- 06:48 – **Body/Eating**"))
        assertEquals(456, s.day("2026-12-19").total)
    }

    @Test fun anotherDevicesRunningEntry() {
        val phoneNote = "# Time\n%% hours phone %%\n- 08:00 – **Phone** ^tphone1\n%% /hours phone %%\n"
        val v = vault(mapOf(SHARED to "---\ndevices: { phone: UTC, desk: UTC }\n---\n", "Daily/2026-12-19.md" to phoneNote))
        val c = TestClock("2026-12-19 09:00")
        val s = makeStore(v, c)
        s.loadShared()
        val r = s.start("Work")
        assertNull(r.ended)
        assertTrue("the phone's lines are untouched", v["Daily/2026-12-19.md"]!!.startsWith(phoneNote.substring(0, phoneNote.indexOf("%% /hours phone %%") + 18)))
        assertEquals(540, s.day("2026-12-19").entries.first { it.id == "tphone1" }.until)
        v.put("Daily/2026-12-19.md", v["Daily/2026-12-19.md"]!!.replace("%% /hours phone %%", "- 09:30 – **Call** ^tphone2\n%% /hours phone %%"))
        c.set("2026-12-19 10:00")
        assertEquals("tphone2", s.stop()!!.id)
        assertTrue(v["Daily/2026-12-19.md"]!!.contains("- 09:30 – 10:00 **Call** ^tphone2"))
    }

    @Test fun startAgoNeverBeforeLastEnd() {
        val v = vault(mapOf("Daily/2026-12-19.md" to "# Time\n%% hours phone %%\n- 09:00 – 09:50 **Read** ^a\n%% /hours phone %%\n"))
        val s = makeStore(v, TestClock("2026-12-19 10:00"))
        s.loadShared()
        assertEquals(9 * 60 + 50, s.start("Phone", at("2026-12-19 09:30")).entry.start)
        assertEquals("the running entry is replaced, not overlapped", 9 * 60 + 50, s.start("Gym", at("2026-12-19 09:40")).entry.start)
        assertEquals("Gym", s.running()!!.path)
    }

    @Test fun startAgoNeverBeforeWhatRuns() {
        val v = vault()
        val c = TestClock("2026-12-19 10:00")
        val s = makeStore(v, c)
        s.loadShared()
        s.start("A")
        c.set("2026-12-19 10:30")
        s.start("B", at("2026-12-19 10:20"))
        var d = s.day("2026-12-19")
        assertEquals(listOf(Triple("A", 600, 620), Triple<String, Int, Int?>("B", 620, null)), d.entries.map { Triple(it.path, it.start, it.end) })
        s.start("C", at("2026-12-19 09:00"))
        d = s.day("2026-12-19")
        assertEquals("B was replaced (zero minutes)", listOf("A" to 600, "C" to 620), d.entries.map { it.path to it.start })
    }

    @Test fun editRateNoteRemoveAdd() {
        val v = vault()
        val c = TestClock("2026-12-19 09:00")
        val s = makeStore(v, c)
        s.loadShared()
        val a = s.start("Read")
        c.set("2026-12-19 10:00")
        s.stop()
        s.edit("2026-12-19", a.entry.id, Edit(rating = 5, note = "Chapter 3 #focus"))
        assertTrue(v["Daily/2026-12-19.md"]!!.contains("- 09:00 – 10:00 **Read** ★5 Chapter 3 #focus ^${a.entry.id}"))
        val g = s.add("2026-12-19", Entry("", 7 * 60, 8 * 60, "Gym", null, ""))
        s.edit("2026-12-19", a.entry.id, Edit(start = 6 * 60))
        assertEquals(listOf("Read", "Gym"), s.day("2026-12-19").entries.map { it.path })
        assertEquals("a new start moves the line into order", "Read", TimeDoc.parseDoc(v["Daily/2026-12-19.md"]!!, "2026-12-19").entries[0].path)
        s.remove("2026-12-19", g.id)
        assertEquals(1, s.day("2026-12-19").entries.size)
        assertThrows(NoSuchElementException::class.java) { s.edit("2026-12-19", "nope", Edit(rating = 1)) }
        assertTrue(v["Daily/2026-12-19.md"]!!.contains("# Notes\n"))
    }

    @Test fun totalsOnlyForTheTotalsWriter() {
        val v = vault(mapOf(SHARED to DESK_WRITES))
        val c = TestClock("2026-12-19 09:00")
        val s = makeStore(v, c)
        s.loadShared()
        s.start("School/Math")
        c.set("2026-12-19 10:00")
        val e = s.stop()
        s.edit("2026-12-19", e!!.id, Edit(rating = 5))
        val note = v["Daily/2026-12-19.md"]!!
        assertTrue(note, note.startsWith("---\ntags:\n  - daily\nm_log:\nb_log:\ntime-total: 60\ntime-untracked: 0\ntime-good: 60\ntime-school: 60\ntime-rating: 5\n---\n"))
        // The phone as writer, and the phone has been seen: the desk writes no keys.
        val v2 = vault(mapOf(SHARED to "---\ntotals-writer: phone\ndevices: { phone: America/Edmonton, desk: America/Edmonton }\n---\n"))
        val s2 = makeStore(v2, TestClock("2026-12-19 09:00"))
        s2.loadShared()
        s2.start("A")
        assertNull(TimeFrontmatter.read(v2["Daily/2026-12-19.md"]!!)["time-total"])
    }

    @Test fun standaloneNoPhoneEverSeenThisDeviceWritesTotals() {
        // No settings file at all: the default writer is "phone", but no device has been seen.
        val v = vault()
        val c = TestClock("2026-12-19 09:00")
        val s = makeStore(v, c, "desk", "America/Edmonton")
        s.loadShared()
        assertEquals("phone", s.shared.totalsWriter)
        assertTrue(s.isTotalsWriter())
        s.start("School/Math")
        c.set("2026-12-19 10:00")
        s.stop()
        assertEquals("60", TimeFrontmatter.read(v["Daily/2026-12-19.md"]!!)["time-total"])
        assertNull("still no settings file", v[SHARED])
        // A settings file made on this desk records only the desk: it stays the writer.
        s.setSetting("rounding") { it.copy(rounding = 5) }
        assertEquals(mapOf("desk" to "America/Edmonton"), s.shared.devices)
        assertEquals("phone", s.shared.totalsWriter)
        assertEquals("desk", TimeShared.totalsWriterOf(s.shared))
        assertTrue(s.isTotalsWriter())
        // Two desktops, no phone: only the first by name writes.
        val fm = "---\ntotals-writer: phone\ndevices: { laptop: UTC, desk: UTC }\n---\n"
        val desk = makeStore(vault(mapOf(SHARED to fm)), c, "desk")
        val laptop = makeStore(vault(mapOf(SHARED to fm)), c, "laptop")
        desk.loadShared()
        laptop.loadShared()
        assertEquals(listOf(true, false), listOf(desk.isTotalsWriter(), laptop.isTotalsWriter()))
        // Renaming the only desk keeps it the writer: its old name leaves `devices`.
        s.renameDevice("desk", "Office")
        assertEquals(mapOf("office" to "America/Edmonton"), s.shared.devices)
        val office = makeStore(v, c, "office", "America/Edmonton")
        office.loadShared()
        assertTrue(office.isTotalsWriter())
        // A writer picked by name follows the rename.
        val named = makeStore(vault(mapOf(SHARED to "---\ntotals-writer: desk\ndevices: { phone: UTC, desk: UTC }\n---\n")), c, "desk", "UTC")
        named.loadShared()
        named.renameDevice("desk", "laptop")
        assertEquals("laptop", named.shared.totalsWriter)
        assertEquals(mapOf("phone" to "UTC", "laptop" to "UTC"), named.shared.devices)
        // Same name, or no settings file: nothing changes.
        val bare = vault()
        makeStore(bare, c, "desk", "UTC").renameDevice("desk", "Desk")
        makeStore(bare, c, "desk", "UTC").renameDevice("desk", "laptop")
        assertNull(bare[SHARED])
        // Totals off: nobody writes.
        val off = makeStore(vault(mapOf(SHARED to "---\ntotals: false\n---\n")), c, "desk")
        off.loadShared()
        assertFalse(off.isTotalsWriter())
    }

    @Test fun withAPhoneSeenOnlyTheChosenWriterWrites() {
        val c = TestClock("2026-12-19 09:00")
        val both = { writer: String -> "---\ntotals-writer: $writer\ndevices: { phone: UTC, desk: UTC }\n---\n" }
        val writers = { writer: String ->
            listOf("phone", "desk", "laptop").filter { dev ->
                val s = makeStore(vault(mapOf(SHARED to both(writer))), c, dev)
                s.loadShared()
                s.isTotalsWriter()
            }
        }
        assertEquals("the default: the phone writes once it has been seen", listOf("phone"), writers("phone"))
        assertEquals(listOf("desk"), writers("desk"))
        assertEquals("names compare cleaned", listOf("desk"), writers("Desk"))
        assertEquals("a writer never seen: the first seen device by name", listOf("desk"), writers("laptop"))
        assertEquals(listOf("desk"), writers("auto"))
        // The desk is not the writer: tracking on it puts no totals in the note.
        val v = vault(mapOf(SHARED to both("phone")))
        val s = makeStore(v, c, "desk")
        s.loadShared()
        s.start("A")
        c.set("2026-12-19 10:00")
        s.stop()
        assertNull(TimeFrontmatter.read(v["Daily/2026-12-19.md"]!!)["time-total"])
    }

    @Test fun totalsDropStaleKeysKeepOwn() {
        val note = "---\ntime-zone: Paris\ntime-school: 99\ntime-total: 99\n---\n# Time\n%% hours desk %%\n- 08:00 – 09:00 **Body** ^a\n%% /hours desk %%\n"
        val v = vault(mapOf(SHARED to DESK_WRITES + "| Path | Colour | Goal | Keywords | Old names |\n| --- | --- | --- | --- | --- |\n| School | | | | |\n", "Daily/2026-12-19.md" to note))
        val s = makeStore(v, TestClock("2026-12-19 12:00"))
        s.loadShared()
        s.updateTotals(listOf("2026-12-19"))
        val fm = TimeFrontmatter.read(v["Daily/2026-12-19.md"]!!)
        assertEquals("Paris", fm["time-zone"])
        assertNull(fm["time-school"])
        assertEquals("60", fm["time-body"])
        assertEquals("60", fm["time-total"])
        val writes = v.writes["Daily/2026-12-19.md"]
        s.updateTotals(listOf("2026-12-19"))
        assertEquals("unchanged totals write nothing", writes, v.writes["Daily/2026-12-19.md"])
    }

    @Test fun createDailyOffEntriesWait() {
        val v = vault(mapOf(SHARED to "---\ncreate-daily: false\ntotals: false\n---\n"))
        val c = TestClock("2026-12-19 09:00")
        val s = makeStore(v, c)
        s.loadShared()
        val a = s.start("Read")
        assertNull(v["Daily/2026-12-19.md"])
        assertTrue(v[WAITING]!!.contains("## 2026-12-19\n- 09:00 – **Read** ^${a.entry.id}"))
        assertEquals("a waiting entry still runs", a.entry.id, s.running()!!.id)
        c.set("2026-12-19 09:30")
        s.stop()
        v.put("Daily/2026-12-19.md", "# My day\n")
        assertEquals(1, s.flushWaiting())
        assertEquals("# My day\n\n# Time\n%% hours desk %%\n- 09:00 – 09:30 **Read** ^${a.entry.id}\n%% /hours desk %%\n", v["Daily/2026-12-19.md"])
        assertEquals(0, TimeDoc.parseDoc(v[WAITING]!!).entries.size)
    }

    @Test fun monthAndYearFiles() {
        for ((mode, file) in listOf("month" to "Obsi/ObsiTime/2026-12.md", "year" to "Obsi/ObsiTime/2026.md")) {
            val v = vault(mapOf(SHARED to "---\nstorage: $mode\n---\n"))
            val c = TestClock("2026-12-19 09:00")
            val s = makeStore(v, c)
            s.loadShared()
            s.start("A")
            c.set("2026-12-20 08:00")
            s.start("B")
            val t = v[file]!!
            assertTrue(t, t.startsWith("---\ntags: [hours-log]\n$mode: ${if (mode == "month") "2026-12" else "2026"}\n---\n"))
            assertTrue(t, Regex("""%% hours desk %%\n## 2026-12-19\n- 09:00 – 08:00\+1 \*\*A\*\* \^t\w+\n## 2026-12-20\n- 08:00 – \*\*B\*\* \^t\w+\n%% /hours desk %%\n$""").containsMatchIn(t))
            assertNull("no daily note made", v["Daily/2026-12-19.md"])
            assertEquals(23 * 60, s.day("2026-12-19").total)
        }
    }

    @Test fun movingEntriesBetweenModes() {
        val v = vault(
            mapOf(
                "Daily/2026-12-18.md" to "# Day\nmine\n\n# Time\n%% hours phone %%\n- 08:00 – 09:00 **A** ^a\n%% /hours phone %%\n\n%% hours desk %%\n- 10:00 – 11:00 **B** ★4 note ^b\n%% /hours desk %%\n",
                "Daily/2026-12-19.md" to "# Time\n%% hours desk %%\n- 12:00 – 13:00 **C** ^c\n%% /hours desk %%\n",
                "Daily/2027-01-02.md" to "# Time\n%% hours desk %%\n- 12:00 – 13:00 **D** ^d\n%% /hours desk %%\n",
            ),
        )
        val s = makeStore(v, TestClock("2027-01-03 12:00"))
        s.loadShared()
        assertEquals(4, s.countIn(StorageMode.DailyNote))
        s.setSetting("storage") { it.copy(storage = StorageMode.Month) }
        assertEquals(Moved(4, 0), s.moveEntries(StorageMode.DailyNote))
        assertEquals("# Day\nmine\n\n# Time\n", v["Daily/2026-12-18.md"])
        val dec = TimeDoc.parseDoc(v["Obsi/ObsiTime/2026-12.md"]!!).entries
        assertEquals(
            listOf(listOf("phone", "2026-12-18", "a", ""), listOf("desk", "2026-12-18", "b", "note"), listOf("desk", "2026-12-19", "c", "")),
            dec.map { listOf(it.device, it.date, it.id, it.note) },
        )
        assertEquals(1, TimeDoc.parseDoc(v["Obsi/ObsiTime/2027-01.md"]!!).entries.size)
        assertEquals(4, s.countIn(StorageMode.Month))
        s.setSetting("storage") { it.copy(storage = StorageMode.DailyNote) }
        assertEquals(Moved(4, 0), s.moveEntries(StorageMode.Month))
        assertEquals(2, TimeDoc.parseDoc(v["Daily/2026-12-18.md"]!!, "2026-12-18").entries.size)
    }

    @Test fun renamingRecordsAlias() {
        val v = vault(mapOf("Daily/2026-12-19.md" to "# Time\n%% hours phone %%\n- 08:00 – 09:00 **Mix eating ect** ^a\n- 09:00 – 09:30 **Mix eating ect/Snack** ^b\n%% /hours phone %%\n"))
        val s = makeStore(v, TestClock("2026-12-19 12:00"))
        s.loadShared()
        s.saveRow(PathRow("Mix eating ect", "#2fa36b", "", listOf("food"), emptyList(), false))
        s.rename("Mix eating ect", "Body/Eating")
        val d = s.day("2026-12-19")
        assertEquals(90, d.rolled["body/eating"])
        assertEquals("Body/Eating/Snack", d.names["body/eating/snack"])
        assertTrue("old text is not changed", v["Daily/2026-12-19.md"]!!.contains("**Mix eating ect**"))
        val row = s.row("Body/Eating")
        assertEquals(listOf("Mix eating ect"), row.aliases)
        assertEquals("#2fa36b", row.colour)
        assertEquals(listOf("food"), row.keywords)
        s.rename("Body/Eating", "Food")
        assertEquals(90, s.day("2026-12-19").rolled["food"])
        assertEquals(listOf("Body/Eating", "Mix eating ect"), s.row("Food").aliases.sorted())
        assertFalse(s.knownPaths().contains("Mix eating ect"))
    }

    @Test fun archivedPathsLeaveThePicker() {
        val v = vault(mapOf("Daily/2026-12-19.md" to "# Time\n%% hours desk %%\n- 08:00 – 09:00 **Old** ^a\n- 09:00 – 10:00 **New** ^b\n%% /hours desk %%\n"))
        val s = makeStore(v, TestClock("2026-12-19 12:00"))
        s.loadShared()
        s.saveRow(PathRow("Old", archived = true))
        assertEquals(listOf("New"), s.recents())
        assertFalse(s.knownPaths().contains("Old"))
        assertEquals(60, s.day("2026-12-19").rolled["old"])
    }

    @Test fun recentsNearThisHourFirst() {
        fun lines(d: String) = "# Time\n%% hours desk %%\n- 07:00 – 08:00 **Gym** ^g$d\n- 13:00 – 14:00 **Lunch** ^l$d\n- 20:00 – 21:00 **Read** ^r$d\n%% /hours desk %%\n"
        val v = vault(mapOf("Daily/2026-12-17.md" to lines("1"), "Daily/2026-12-18.md" to lines("2")))
        val c = TestClock("2026-12-19 13:15")
        val s = makeStore(v, c)
        s.loadShared()
        assertEquals("Lunch", s.recents()[0])
        c.set("2026-12-19 07:30")
        assertEquals("Gym", s.recents()[0])
        assertEquals(2, s.recents(2).size)
    }

    @Test fun syncthingConflictCopies() {
        val orig = "# Time\n%% hours desk %%\n- 08:00 – 09:00 **A** ^a\n%% /hours desk %%\n\n%% hours phone %%\n- 10:00 – 11:00 **B** ^b\n%% /hours phone %%\n"
        val copy = "# Time\n%% hours desk %%\n- 08:00 – 09:00 **A** ^a\n%% /hours desk %%\n\n%% hours phone %%\n- 10:00 – 11:00 **B** ★5 good ^b\n- 12:00 – 13:00 **C** ^c\n%% /hours phone %%\n"
        val v = vault(mapOf("Daily/2026-12-19.md" to orig, "Daily/2026-12-19.sync-conflict-20261219-101010-ABCDEFG.md" to copy))
        val s = makeStore(v, TestClock("2026-12-19 14:00"))
        s.loadShared()
        val found = s.conflictCopies()
        assertEquals(listOf(ConflictCopy("Daily/2026-12-19.sync-conflict-20261219-101010-ABCDEFG.md", "Daily/2026-12-19.md")), found)
        assertEquals(2, s.mergeCopy(found[0].copy, found[0].original))
        val es = TimeDoc.parseDoc(v["Daily/2026-12-19.md"]!!, "2026-12-19").entries
        assertEquals(listOf(Triple<String, String, Int?>("desk", "a", null), Triple("phone", "b", 5), Triple("phone", "c", null)), es.map { Triple(it.device, it.id, it.rating) })
        assertEquals("a second merge changes nothing", 0, s.mergeCopy(found[0].copy, found[0].original))
    }

    @Test fun daysOffAndTemplateSection() {
        val v = vault()
        val s = makeStore(v, TestClock("2026-12-19 12:00"), "desk", zone = "America/Edmonton")
        s.loadShared()
        s.setDayOff("2026-12-25", true)
        s.setDayOff("2026-12-24", true)
        assertEquals(listOf("2026-12-24", "2026-12-25"), s.shared.daysOff)
        assertEquals("the new settings file records this device's zone", mapOf("desk" to "America/Edmonton"), s.shared.devices)
        s.setDayOff("2026-12-24", false)
        assertEquals(listOf("2026-12-25"), s.shared.daysOff)
        assertNull("the template already has # Time", s.templateSection(TEMPLATE))
        v.put("Templates/Daily Note Template.md", "# {{title}}\n\n")
        assertEquals("Templates/Daily Note Template.md", s.addSectionToTemplate())
        assertEquals("# {{title}}\n\n# Time\n```hours\n```\n\n", v["Templates/Daily Note Template.md"])
    }

    @Test fun unreadableLinesCountedPerDay() {
        val v = vault(mapOf("Daily/2026-12-19.md" to "# Time\n%% hours desk %%\n- 08:00 – 09:00 broken ^x\n- 09:00 – 10:00 **B** ^b\n%% /hours desk %%\n"))
        val s = makeStore(v, TestClock("2026-12-19 12:00"))
        s.loadShared()
        assertEquals(1, s.day("2026-12-19").bad)
        s.start("C")
        assertTrue(v["Daily/2026-12-19.md"]!!.contains("- 08:00 – 09:00 broken ^x\n"))
    }

    @Test fun twoQuickActionsNeverInterleave() {
        val v = vault()
        val c = TestClock("2026-12-19 09:00")
        val s = makeStore(v, c)
        s.loadShared()
        val t1 = Thread { s.start("A", at("2026-12-19 09:00")) }
        t1.start(); t1.join()
        c.set("2026-12-19 09:10")
        val t2 = Thread { s.start("B") }
        t2.start(); t2.join()
        assertEquals(listOf<Pair<String, Int?>>("A" to 550, "B" to null), s.day("2026-12-19").entries.map { it.path to it.end })
    }

    @Test fun periodicNotesUsedWhenOn() {
        val v = MemVault(
            mapOf(
                ".obsidian/community-plugins.json" to """["periodic-notes"]""",
                ".obsidian/plugins/periodic-notes/data.json" to """{"daily":{"enabled":true,"folder":"Journal","format":"YYYY/MM-DD","template":""}}""",
            ),
        )
        val s = makeStore(v, TestClock("2026-12-19 09:00"))
        s.loadShared()
        s.start("A")
        assertTrue(v["Journal/2026/12-19.md"]!!.contains("\n# Time\n%% hours desk %%\n- 09:00 – **A**"))
        assertEquals("2026-12-19", s.dateOf("Journal/2026/12-19.md"))
    }

    @Test fun crlfDailyNotesKeepCrlf() {
        val v = vault(mapOf("Daily/2026-12-19.md" to "---\r\ntags: [daily]\r\n---\r\n# Day\r\nText\r\n", SHARED to DESK_WRITES))
        val c = TestClock("2026-12-19 09:00")
        val s = makeStore(v, c)
        s.loadShared()
        s.start("A")
        c.set("2026-12-19 10:00")
        s.stop()
        val t = v["Daily/2026-12-19.md"]!!
        assertFalse(t, t.replace("\r\n", "").contains("\n"))
        assertTrue(t.startsWith("---\r\ntags: [daily]\r\ntime-total: 60\r\n"))
    }
}
