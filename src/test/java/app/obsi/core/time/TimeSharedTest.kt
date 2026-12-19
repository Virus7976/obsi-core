package app.obsi.core.time

import app.obsi.core.time.TimeShared.askAfter
import app.obsi.core.time.TimeShared.newSharedFile
import app.obsi.core.time.TimeShared.readRows
import app.obsi.core.time.TimeShared.readShared
import app.obsi.core.time.TimeShared.removeRow
import app.obsi.core.time.TimeShared.setRow
import app.obsi.core.time.TimeShared.setShared
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** test/shared.test.ts, case for case. */
class TimeSharedTest {
    companion object {
        val DESIGN_SETTINGS = """---
storage: daily-note          # daily-note | month | year
folder: Obsi/ObsiTime        # for month/year files
daily-heading: Time
create-daily: true
totals: true
totals-writer: phone
key-prefix: time-
key-depth: 1
keys: [total, untracked, good, rating, paths]
rounding: 1                  # minutes: 1 | 5 | 15
list-entries: true           # false = no lines, totals only
rating: faces                # faces (3) | stars (5) | off
ask: over-10-min             # every-stop | over-10-min | end-of-day | never
mode: every-minute           # every-minute | normal
awake: "06:30-22:30"
days-off: [2026-12-25, 2026-12-26]
devices: { phone: America/Edmonton, desk: America/Edmonton }
tags: [hours-settings]
---
| Path | Colour | Goal | Keywords | Old names |
| ---- | ------ | ---- | -------- | --------- |
| School | #4C7BD9 | ≥ 4h day Mon-Fri | sch | |
| Body | #2FA36B | | | |
| Body/Eating | | | eat food | Mix eating ect |
| Body/Sleep | | ≥ 8h day | bed | |
| Phone | #D9534F | ≤ 1h day | yt | |
"""
    }

    @Test fun designSettingsReadInFull() {
        val s = readShared(DESIGN_SETTINGS)
        assertEquals(StorageMode.DailyNote, s.storage)
        assertEquals("Obsi/ObsiTime", s.folder)
        assertEquals("phone", s.totalsWriter)
        assertEquals(listOf("total", "untracked", "good", "rating", "paths"), s.keys.map { it.id })
        assertEquals(1, s.rounding)
        assertEquals("faces", s.rating)
        assertEquals("over-10-min", s.ask)
        assertEquals("06:30-22:30", s.awake)
        assertEquals(listOf("2026-12-25", "2026-12-26"), s.daysOff)
        assertEquals(mapOf("phone" to "America/Edmonton", "desk" to "America/Edmonton"), s.devices)
        val rows = readRows(DESIGN_SETTINGS)
        assertEquals(5, rows.size)
        assertEquals(PathRow("School", "#4c7bd9", "≥ 4h day Mon-Fri", listOf("sch"), emptyList(), false), rows[0])
        assertEquals(listOf("Mix eating ect"), rows[2].aliases)
        assertEquals(listOf("eat", "food"), rows[2].keywords)
    }

    @Test fun wrongValuesFallBack() {
        val s = readShared("---\nstorage: weekly\nrounding: 7\nkey-depth: 0\nrating: emoji\nask: sometimes\ncreate-daily: maybe\nkeys: [total, bogus]\n---\n")
        assertEquals(StorageMode.DailyNote, s.storage)
        assertEquals(1, s.rounding)
        assertEquals(1, s.keyDepth)
        assertEquals("faces", s.rating)
        assertEquals("over-10-min", s.ask)
        assertTrue(s.createDaily)
        assertEquals(listOf(KeyName.Total), s.keys)
        assertEquals(TimeShared.DEFAULT, readShared(""))
        assertEquals("an empty key list means no keys", emptyList<KeyName>(), readShared("---\nkeys: []\n---\n").keys)
    }

    @Test fun settingAValueChangesOneLine() {
        val l = Lines(DESIGN_SETTINGS)
        val s = readShared(DESIGN_SETTINGS)
        setShared(l, "storage", s.copy(storage = StorageMode.Month))
        setShared(l, "daysOff", s.copy(daysOff = listOf("2026-12-25")))
        val out = l.toString()
        assertTrue(out.contains("storage: month # daily-note | month | year\n"))
        assertTrue(out.contains("days-off: [2026-12-25]\n"))
        assertEquals(DESIGN_SETTINGS.split("\n").size, out.split("\n").size)
    }

    @Test fun rows() {
        val l = Lines(DESIGN_SETTINGS)
        setRow(l, PathRow.empty("phone").copy(colour = "#000000", keywords = listOf("yt", "tiktok")))
        setRow(l, PathRow.empty("Projects/Hours").copy(colour = "#123456"))
        var rows = readRows(l)
        assertEquals("#000000", rows.first { it.path == "phone" }.colour)
        assertEquals("Projects/Hours", rows.last().path)
        setRow(l, rows.first { it.path == "Body" }.copy(archived = true))
        rows = readRows(l)
        assertTrue(rows.first { it.path == "Body" }.archived)
        assertEquals("other cells stay", "≥ 4h day Mon-Fri", rows.first { it.path == "School" }.goal)
        assertTrue(l.toString().contains("| Path | Colour | Goal | Keywords | Old names | Archived |"))
        setRow(l, rows.first { it.path == "School" }.copy(archived = true))
        assertEquals(1, Regex("Archived").findAll(l.toString()).count())
        assertTrue(removeRow(l, "projects/hours"))
        assertFalse(readRows(l).any { it.path == "Projects/Hours" })
    }

    @Test fun pipeInCell() {
        val l = Lines(newSharedFile())
        setRow(l, PathRow.empty("A").copy(goal = "a | b"))
        assertEquals("a | b", readRows(l)[0].goal)
    }

    @Test fun fileWithNoTableGetsOne() {
        val l = Lines("---\nstorage: year\n---\n")
        setRow(l, PathRow.empty("Read"))
        assertEquals("---\nstorage: year\n---\n| Path | Colour | Goal | Keywords | Old names |\n| ---- | ------ | ---- | -------- | --------- |\n| Read |  |  |  |  |\n", l.toString())
    }

    @Test fun newFileReadsAsDefaults() {
        assertEquals(TimeShared.DEFAULT, readShared(newSharedFile()))
        assertEquals(emptyList<PathRow>(), readRows(newSharedFile()))
    }

    @Test fun whenToAsk() {
        assertEquals(0, askAfter("every-stop"))
        assertEquals(10, askAfter("over-10-min"))
        assertEquals(25, askAfter("over-25-min"))
        assertEquals(Int.MAX_VALUE, askAfter("end-of-day"))
        assertEquals(Int.MAX_VALUE, askAfter("never"))
    }

    @Test fun totalsWriterOfNamedOnceSeenElseFirstSeenElseAnyone() {
        val d = TimeSettings()
        assertEquals("nothing seen: whoever runs writes", "", TimeShared.totalsWriterOf(d.copy(totalsWriter = "phone", devices = emptyMap())))
        assertEquals("desk", TimeShared.totalsWriterOf(d.copy(totalsWriter = "phone", devices = mapOf("desk" to "UTC"))))
        assertEquals("phone", TimeShared.totalsWriterOf(d.copy(totalsWriter = "phone", devices = mapOf("desk" to "UTC", "phone" to "UTC"))))
        assertEquals("a renamed phone: by name", "desk", TimeShared.totalsWriterOf(d.copy(totalsWriter = "phone", devices = mapOf("pixel" to "UTC", "desk" to "UTC"))))
        assertEquals("my-laptop", TimeShared.totalsWriterOf(d.copy(totalsWriter = "My Laptop", devices = mapOf("my-laptop" to "UTC", "desk" to "UTC"))))
        assertEquals("phone", TimeShared.totalsWriterOf(readShared(DESIGN_SETTINGS)))
    }
}
