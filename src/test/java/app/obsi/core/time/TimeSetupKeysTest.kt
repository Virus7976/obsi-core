package app.obsi.core.time

import app.obsi.core.time.TimeShared.readRows
import app.obsi.core.time.TimeShared.readShared
import app.obsi.core.time.TimeShared.setRow
import app.obsi.core.time.TimeShared.setShared
import app.obsi.core.time.notify.TimeActions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset

/**
 * The setup keys both apps read from the shared settings note: week-start, day-starts, awake-<day>, min-entry,
 * rounding-scope, break-after, day-off ranges, and the Alongside and Rate path columns.
 * Time zones are fixed offsets only: never a named zone's offset.
 */
class TimeSetupKeysTest {
    private val all = """---
storage: month # keep me
week-start: sun
day-starts: "04:00"
awake: 07:00-23:00
awake-fri: "08:00-01:30"
awake-sat: 10:00-02:00
awake-sun: soon
min-entry: 5
rounding-scope: export
break-after: 90
ask-details: stop
learn-from: 2027-01-01 # fresh start
declined-offers: [off-the-clock:body/sleep, goal:math]
days-off: [2026-12-25, 2027-01-02..2027-01-09]
my-own-key: hello   # mine
devices: { phone: UTC }
---
Some words the user wrote.

| Path | Colour | Goal | Rate | Notes | Alongside |
| --- | --- | --- | --- | --- | --- |
| Work | #112233 |  | 25 | client A |  |
| Music |  |  |  | practice | yes |
"""

    private fun at(s: String) = LocalDateTime.parse(s)
    private fun day(s: String) = LocalDate.parse(s)

    @Test fun absentKeysChangeNothing() {
        val s = readShared("")
        assertEquals(DayOfWeek.MONDAY, s.weekStart)
        assertEquals("00:00", s.dayStarts)
        assertEquals(0, s.dayStartMinute)
        assertEquals(emptyMap<DayOfWeek, String>(), s.awakeDays)
        assertEquals(1, s.minEntry)
        assertEquals("totals", s.roundingScope)
        assertEquals(0, s.breakAfter)
        assertNull(s.breakAfterMinutes())
        assertEquals("evening", s.askDetails)
        assertNull(s.learnFrom)
        assertTrue(s.learnsFrom(day("1999-01-01")))
        assertEquals(emptyList<String>(), s.declinedOffers)
        assertEquals("no day boundary shift", day("2027-03-14"), s.logicalDate(at("2027-03-14T00:00")))
        assertEquals(day("2027-03-13"), s.logicalDate(at("2027-03-13T23:59")))
    }

    @Test fun readsEveryKey() {
        val s = readShared(all)
        assertEquals(StorageMode.Month, s.storage)
        assertEquals(DayOfWeek.SUNDAY, s.weekStart)
        assertEquals("04:00", s.dayStarts)
        assertEquals(240, s.dayStartMinute)
        assertEquals("a bad weekday value is skipped", mapOf(DayOfWeek.FRIDAY to "08:00-01:30", DayOfWeek.SATURDAY to "10:00-02:00"), s.awakeDays)
        assertEquals(5, s.minEntry)
        assertEquals("export", s.roundingScope)
        assertEquals(90, s.breakAfterMinutes())
        assertEquals("stop", s.askDetails)
        assertEquals(day("2027-01-01"), s.learnFrom)
        assertEquals(listOf("off-the-clock:body/sleep", "goal:math"), s.declinedOffers)
        assertEquals(listOf("2026-12-25", "2027-01-02..2027-01-09"), s.daysOff)
    }

    @Test fun wrongValuesFallBack() {
        val s = readShared("---\nweek-start: tue\nday-starts: 25:00\nmin-entry: 3\nrounding-scope: never\nbreak-after: 45\nawake-mon: 9-5\nask-details: always\n---\n")
        assertEquals(DayOfWeek.MONDAY, s.weekStart)
        assertEquals("00:00", s.dayStarts)
        assertEquals(1, s.minEntry)
        assertEquals("totals", s.roundingScope)
        assertNull(s.breakAfterMinutes())
        assertEquals(emptyMap<DayOfWeek, String>(), s.awakeDays)
        assertEquals("evening", s.askDetails)
    }

    @Test fun askDetailsValues() {
        assertEquals("off", readShared("---\nask-details: off\n---\n").askDetails)
        assertEquals("stop", readShared("---\nask-details: stop\n---\n").askDetails)
        assertEquals("evening", readShared("---\nask-details: evening\n---\n").askDetails)
        assertEquals("the rating's ask key is separate", "evening", readShared("---\nask: every-stop\n---\n").askDetails)
    }

    @Test fun learnFromFreshStart() {
        val s = readShared("---\nlearn-from: 2027-01-10\n---\n")
        assertEquals(day("2027-01-10"), s.learnFrom)
        assertFalse(s.learnsFrom(day("2027-01-09")))
        assertTrue(s.learnsFrom(day("2027-01-10")))
        assertTrue(s.learnsFrom("2027-02-01"))
        assertFalse(s.learnsFrom("2026-12-31"))
        assertFalse("an unreadable date is not learned from after a fresh start", s.learnsFrom("someday"))
        assertTrue(TimeSettings().learnsFrom("someday"))
        assertNull("blank = all history", readShared("---\nlearn-from:\n---\n").learnFrom)
        assertNull(readShared("---\nlearn-from: \"\"\n---\n").learnFrom)
        assertNull(readShared("---\nlearn-from: soon\n---\n").learnFrom)
        val l = Lines("---\nlearn-from: 2027-01-10\n---\n")
        setShared(l, "learnFrom", s.copy(learnFrom = null))
        assertEquals("---\nlearn-from: \"\"\n---\n", l.toString())
        assertNull(readShared(l.toString()).learnFrom)
    }

    @Test fun declinedOffers() {
        assertEquals("off-the-clock:body/sleep", TimeShared.offerId(" Off the clock:Body/Sleep "))
        assertEquals("a-b", TimeShared.offerId("a, [b]"))
        var list = TimeShared.declineOffer(emptyList(), "Goal:Math")
        assertEquals(listOf("goal:math"), list)
        assertEquals("added once", list, TimeShared.declineOffer(list, "goal:MATH"))
        list = TimeShared.declineOffer(list, "day-starts:04:00")
        assertEquals(listOf("goal:math", "day-starts:04:00"), list)
        assertEquals("", TimeShared.offerId("  "))
        assertEquals("an empty id is never stored", list, TimeShared.declineOffer(list, " "))
        val s = TimeSettings(declinedOffers = list)
        assertTrue(s.hasDeclined("Goal:Math"))
        assertFalse(s.hasDeclined("goal:reading"))
        assertFalse(s.hasDeclined(""))
        assertEquals(listOf("day-starts:04:00"), TimeShared.undeclineOffer(list, "goal:math"))
        val l = Lines("---\nstorage: month\n---\n")
        setShared(l, "declinedOffers", s)
        assertEquals("---\nstorage: month\ndeclined-offers: [goal:math, day-starts:04:00]\n---\n", l.toString())
        assertEquals(list, readShared(l.toString()).declinedOffers)
        assertTrue("a block list reads too", readShared("---\ndeclined-offers:\n  - goal:math\n---\n").hasDeclined("goal:math"))
    }

    @Test fun weekStartValues() {
        assertEquals(DayOfWeek.SATURDAY, readShared("---\nweek-start: sat\n---\n").weekStart)
        assertEquals(DayOfWeek.SUNDAY, readShared("---\nweek-start: SUN\n---\n").weekStart)
        assertEquals(DayOfWeek.MONDAY, readShared("---\nweek-start: mon\n---\n").weekStart)
    }

    @Test fun minEntryRoundingScopeBreakAfter() {
        assertEquals(2, readShared("---\nmin-entry: 2\n---\n").minEntry)
        val allScope = readShared("---\nrounding-scope: all\n---\n")
        assertTrue(allScope.roundsIn("totals") && allScope.roundsIn("review") && allScope.roundsIn("export"))
        val d = TimeSettings()
        assertTrue(d.roundsIn("totals"))
        assertFalse(d.roundsIn("review"))
        assertFalse(d.roundsIn("export"))
        assertEquals(60, readShared("---\nbreak-after: 60\n---\n").breakAfterMinutes())
        assertEquals(120, readShared("---\nbreak-after: 120\n---\n").breakAfterMinutes())
        assertNull(readShared("---\nbreak-after: off\n---\n").breakAfterMinutes())
        assertNull(readShared("---\nbreak-after: \"off\"\n---\n").breakAfterMinutes())
    }

    @Test fun logicalDateWithANightOwlBoundary() {
        val s = TimeSettings(dayStarts = "4:00")
        assertEquals(240, s.dayStartMinute)
        assertEquals(day("2027-03-13"), s.logicalDate(at("2027-03-14T01:30")))
        assertEquals(day("2027-03-13"), s.logicalDate(at("2027-03-14T03:59")))
        assertEquals(day("2027-03-14"), s.logicalDate(at("2027-03-14T04:00")))
        assertEquals(day("2027-03-14"), s.logicalDate(at("2027-03-14T23:59")))
    }

    @Test fun logicalDateAcrossDstUsesTheWallClock() {
        val s = TimeSettings(dayStarts = "04:00")
        val mst = ZoneOffset.ofHours(-7)
        val mdt = ZoneOffset.ofHours(-6)
        // Spring forward (02:00 → 03:00): 01:30 before the change, 03:30 just after, 04:30 a new day.
        assertEquals(day("2027-03-13"), s.logicalDate(Instant.parse("2027-03-14T08:30:00Z"), mst))
        assertEquals(day("2027-03-13"), s.logicalDate(Instant.parse("2027-03-14T09:30:00Z"), mdt))
        assertEquals(day("2027-03-14"), s.logicalDate(Instant.parse("2027-03-14T10:30:00Z"), mdt))
        // Fall back: 01:30 happens twice, both still the day before; 04:30 is the new day.
        assertEquals(day("2027-11-06"), s.logicalDate(Instant.parse("2027-11-07T07:30:00Z"), mdt))
        assertEquals(day("2027-11-06"), s.logicalDate(Instant.parse("2027-11-07T08:30:00Z"), mst))
        assertEquals(day("2027-11-07"), s.logicalDate(Instant.parse("2027-11-07T11:30:00Z"), mst))
    }

    @Test fun awakeOnAWeekday() {
        // 2027-01-01 is a Friday.
        val s = TimeSettings(awake = "07:00-23:00", awakeDays = mapOf(DayOfWeek.FRIDAY to "08:00-01:30"))
        assertEquals("08:00-01:30", s.awakeOn(day("2027-01-01")))
        assertEquals("07:00-23:00", s.awakeOn(day("2027-01-02")))
        assertEquals(480 to 90, s.awakeRange(day("2027-01-01")))
        assertFalse("Thursday's range does not wrap", s.isAwake(at("2027-01-01T00:30")))
        assertFalse(s.isAwake(at("2027-01-01T07:59")))
        assertTrue(s.isAwake(at("2027-01-01T08:00")))
        assertTrue(s.isAwake(at("2027-01-01T23:30")))
        assertTrue("Friday's late hours reach into Saturday", s.isAwake(at("2027-01-02T01:00")))
        assertFalse(s.isAwake(at("2027-01-02T01:30")))
        assertFalse(s.isAwake(at("2027-01-02T06:59")))
        assertTrue(s.isAwake(at("2027-01-02T07:00")))
        assertFalse(s.isAwake(at("2027-01-02T23:00")))
        assertTrue(s.isAwakeAt("2027-01-02", 60))
        assertFalse(s.isAwakeAt("2027-01-02", 120))
    }

    @Test fun noWeekdayOverridesIsTheOldRule() {
        for (awake in listOf("06:30-22:30", "22:00-06:00", "08:00-01:00", "nonsense", "00:00-00:00")) {
            val s = TimeSettings(awake = awake)
            for (m in 0 until TimeDates.DAY) {
                val t = day("2027-01-01").atStartOfDay().plusMinutes(m.toLong())
                assertEquals("$awake at $m", TimeActions.isAwake(m, awake), s.isAwake(t))
                assertEquals("$awake at $m", TimeActions.isAwake(m, awake), s.isAwakeAt("2027-01-01", m))
            }
        }
    }

    @Test fun awakeAcrossDstUsesTheWallClock() {
        val s = TimeSettings(awake = "22:00-06:00")
        val t = LocalDateTime.ofInstant(Instant.parse("2027-03-14T10:30:00Z"), ZoneOffset.ofHours(-6))
        assertEquals(at("2027-03-14T04:30"), t)
        assertTrue(s.isAwake(t))
    }

    @Test fun daysOffRanges() {
        assertEquals(day("2027-01-02") to day("2027-01-09"), TimeShared.dayOffSpan("2027-01-02..2027-01-09"))
        assertEquals(day("2026-12-25") to day("2026-12-25"), TimeShared.dayOffSpan(" 2026-12-25 "))
        assertNull(TimeShared.dayOffSpan("2027-01-09..2027-01-02"))
        assertNull(TimeShared.dayOffSpan("someday"))
        val s = TimeSettings(daysOff = listOf("2026-12-25", "2027-01-02..2027-01-04", "junk"))
        assertEquals(setOf(day("2026-12-25"), day("2027-01-02"), day("2027-01-03"), day("2027-01-04")), s.daysOffDates())
        assertTrue(s.isDayOff(day("2027-01-03")))
        assertTrue(s.isDayOff("2027-01-04"))
        assertTrue(s.isDayOff("2026-12-25"))
        assertFalse(s.isDayOff("2027-01-05"))
        assertFalse(s.isDayOff(day("2027-01-01")))
    }

    @Test fun settingADayOffSplitsRanges() {
        val r = listOf("2027-01-02..2027-01-09")
        assertEquals(listOf("2027-01-02..2027-01-04", "2027-01-06..2027-01-09"), TimeShared.setDayOff(r, "2027-01-05", false))
        assertEquals(listOf("2027-01-03..2027-01-09"), TimeShared.setDayOff(r, "2027-01-02", false))
        assertEquals(listOf("2027-01-02"), TimeShared.setDayOff(listOf("2027-01-02..2027-01-03"), "2027-01-03", false))
        assertEquals("already off inside a range", r, TimeShared.setDayOff(r, "2027-01-03", true))
        assertEquals(listOf("2026-12-24", "2026-12-25"), TimeShared.setDayOff(listOf("2026-12-25"), "2026-12-24", true))
        assertEquals(listOf("2026-12-25"), TimeShared.setDayOff(listOf("2026-12-24", "2026-12-25"), "2026-12-24", false))
        assertEquals(listOf("2026-12-25"), TimeShared.setDayOff(listOf("2026-12-25"), "2026-12-25", true))
    }

    @Test fun roundTripKeepsUnknownKeysOrderAndComments() {
        val l = Lines(all)
        val s = readShared(all)
        val keysBefore = TimeFrontmatter.keysOf(l)
        assertFalse(setShared(l, "weekStart", s))
        assertFalse(setShared(l, "minEntry", s))
        assertFalse(setShared(l, "roundingScope", s))
        assertFalse(setShared(l, "breakAfter", s))
        assertFalse(setShared(l, "daysOff", s))
        assertFalse(setShared(l, "askDetails", s))
        assertFalse(setShared(l, "learnFrom", s))
        assertFalse(setShared(l, "declinedOffers", s))
        assertEquals(all, l.toString())

        val next = s.copy(
            weekStart = DayOfWeek.SATURDAY,
            breakAfter = 0,
            minEntry = 2,
            awakeDays = mapOf(DayOfWeek.MONDAY to "09:00-17:00", DayOfWeek.SATURDAY to "10:00-02:00"),
            daysOff = listOf("2027-01-02..2027-01-09"),
            askDetails = "off",
            learnFrom = day("2027-02-01"),
            declinedOffers = TimeShared.declineOffer(s.declinedOffers, "Alongside:Podcast"),
        )
        for (f in listOf("weekStart", "breakAfter", "minEntry", "awakeDays", "daysOff", "askDetails", "learnFrom", "declinedOffers")) setShared(l, f, next)
        val out = l.toString()
        assertTrue(out.contains("storage: month # keep me\n"))
        assertTrue(out.contains("my-own-key: hello   # mine\n"))
        assertTrue(out.contains("week-start: sat\n"))
        assertTrue(out.contains("break-after: \"off\"\n"))
        assertTrue(out.contains("min-entry: 2\n"))
        assertTrue("off is quoted like any YAML word", out.contains("ask-details: \"off\"\n"))
        assertTrue("the comment stays", out.contains("learn-from: 2027-02-01 # fresh start\n"))
        assertTrue(out.contains("declined-offers: [off-the-clock:body/sleep, goal:math, alongside:podcast]\n"))
        assertTrue(out.contains("days-off: [2027-01-02..2027-01-09]\n"))
        assertFalse("an emptied weekday is removed", out.contains("awake-fri"))
        assertTrue(out.contains("awake-mon: 09:00-17:00\n"))
        assertTrue("the body stays", out.contains("Some words the user wrote.\n"))
        val keysAfter = TimeFrontmatter.keysOf(l)
        assertEquals("existing keys keep their order", keysBefore.filter { it != "awake-fri" }, keysAfter.filter { it != "awake-mon" })
        assertEquals("awake-mon", keysAfter.last())
        assertEquals(next, readShared(out))
    }

    @Test fun newFileListsTheNewKeysButNoWeekdays() {
        val text = TimeShared.newSharedFile()
        assertTrue(text.contains("week-start: mon\n"))
        assertTrue(text.contains("day-starts: 00:00\n"))
        assertTrue(text.contains("min-entry: 1\n"))
        assertTrue(text.contains("rounding-scope: totals\n"))
        assertTrue(text.contains("break-after: \"off\"\n"))
        assertTrue(text.contains("ask-details: evening\n"))
        assertTrue(text.contains("learn-from: \"\"\n"))
        assertTrue(text.contains("declined-offers: []\n"))
        assertFalse(text.contains("awake-"))
        assertEquals(TimeShared.DEFAULT, readShared(text))
    }

    @Test fun rateAndAlongsideColumns() {
        val l = Lines(all)
        var rows = readRows(l)
        assertEquals(25.0, rows[0].rate!!, 0.0)
        assertFalse(rows[0].alongside)
        assertNull(rows[1].rate)
        assertTrue(rows[1].alongside)
        setRow(l, rows[0].copy(rate = 30.5, alongside = true))
        assertTrue("an unknown column's cell stays", l.toString().contains("| Work | #112233 |  | 30.5 | client A | yes |\n"))
        setRow(l, rows[1].copy(rate = null, alongside = false))
        assertTrue(l.toString().contains("| Music |  |  |  | practice |  |\n"))
        rows = readRows(l)
        assertEquals(30.5, rows[0].rate!!, 0.0)
        assertTrue(rows[0].alongside)
        assertEquals(null, rows[1].rate)
    }

    @Test fun newColumnKeepsEmptyCellsBeforeIt() {
        val l = Lines("| Path | Colour | Goal | Keywords | Old names | Counts for |\n| ---- | ------ | ---- | -------- | --------- | ---------- |\n| Cleaning |  |  |  |  | Daily tasks |\n| Music |  |  |  |  |  |\n| Phone |  |  |  |  |  |\n")
        setRow(l, readRows(l).first { it.path == "Phone" }.copy(ask = true))
        val text = l.toString()
        assertTrue(text, text.contains("| Path | Colour | Goal | Keywords | Old names | Counts for | Ask |\n"))
        assertTrue(text, text.contains("| ---- | ------ | ---- | -------- | --------- | ---------- | --- |\n"))
        assertTrue("an empty Counts for cell stays |  |: $text", text.contains("| Music |  |  |  |  |  |  |\n"))
        assertTrue(text, text.contains("| Cleaning |  |  |  |  | Daily tasks |  |\n"))
        assertTrue(text, text.contains("| Phone |  |  |  |  |  | yes |\n"))
        assertFalse("no cell written as | |: $text", Regex("""\| \|""").containsMatchIn(text))
        // A row with no closing pipe still gets one cell more.
        val open = Lines("| Path | Counts for |\n| --- | --- |\n| Music |\n| Phone |  |\n")
        setRow(open, readRows(open).first { it.path == "Phone" }.copy(ask = true))
        assertTrue(open.toString(), open.toString().contains("| Music |  |\n"))
        assertTrue(readRows(open).first { it.path == "Phone" }.ask)
    }

    @Test fun countsForColumn() {
        val text = "| Path | Counts for | Notes |\n| --- | --- | --- |\n| Cleaning | Daily tasks, Home/Chores | mine |\n| Music |  | keep |\n"
        val l = Lines(text)
        var rows = readRows(l)
        assertEquals(listOf("Daily tasks", "Home/Chores"), rows[0].countsFor)
        assertEquals(emptyList<String>(), rows[1].countsFor)
        setRow(l, rows[1].copy(countsFor = listOf("Fun")))
        assertTrue("an unknown column's cell stays", l.toString().contains("| Music | Fun | keep |\n"))
        rows = readRows(l)
        assertEquals(listOf("Fun"), rows[1].countsFor)
        assertEquals("the other row is untouched", "| Cleaning | Daily tasks, Home/Chores | mine |", l.lines[2])
    }

    @Test fun countsForColumnIsAddedOnlyWhenNeeded() {
        val l = Lines(TimeSharedTest.DESIGN_SETTINGS)
        setRow(l, readRows(l).first { it.path == "Phone" }.copy(goal = "≤ 2h day"))
        assertFalse(l.toString().contains("Counts for"))
        setRow(l, PathRow.empty("Cleaning").copy(countsFor = listOf("Daily tasks")))
        assertTrue(l.toString().contains("| Path | Colour | Goal | Keywords | Old names | Counts for |\n"))
        assertTrue(l.toString().contains("| ---- | ------ | ---- | -------- | --------- | ---------- |\n"))
        val rows = readRows(l)
        assertEquals(listOf("Daily tasks"), rows.first { it.path == "Cleaning" }.countsFor)
        assertEquals(emptyList<String>(), rows.first { it.path == "School" }.countsFor)
        assertEquals("other cells stay", "≥ 4h day Mon-Fri", rows.first { it.path == "School" }.goal)
    }

    @Test fun fillsBlock() {
        val rows = listOf(
            PathRow("Cleaning", countsFor = listOf("Daily tasks")),
            PathRow("Home", countsFor = listOf("Chores", "Daily tasks/Evening")),
            PathRow("Music"),
        ).associateBy { TimePaths.keyOf(it.path) }
        assertTrue("same path", TimePaths.fillsBlock("Daily tasks", "daily tasks", rows))
        assertTrue("under the block", TimePaths.fillsBlock("Daily tasks/Dishes", "Daily tasks", rows))
        assertFalse("a parent does not fill a child block", TimePaths.fillsBlock("Daily tasks", "Daily tasks/Dishes", rows))
        assertTrue("listed in Counts for", TimePaths.fillsBlock("Cleaning", "Daily tasks", rows))
        assertTrue("a child of a listed path", TimePaths.fillsBlock("Cleaning/Kitchen", "Daily tasks", rows))
        assertTrue("the listed path covers blocks under it", TimePaths.fillsBlock("Cleaning", "Daily tasks/Morning", rows))
        assertFalse("not a parent of the listed path", TimePaths.fillsBlock("Home", "Daily tasks", rows))
        assertTrue(TimePaths.fillsBlock("Home/Laundry", "Daily tasks/Evening", rows))
        assertTrue(TimePaths.fillsBlock("Home", "Chores", rows))
        assertFalse(TimePaths.fillsBlock("Music", "Daily tasks", rows))
        assertFalse("no row for the path", TimePaths.fillsBlock("Gym", "Daily tasks", rows))
        assertFalse("an empty block", TimePaths.fillsBlock("Cleaning", "", rows))
        assertFalse("with no rows only the path rule", TimePaths.fillsBlock("Cleaning", "Daily tasks", emptyMap()))
    }

    @Test fun rateCells() {
        assertEquals(12.5, TimeShared.rateOf("12,5")!!, 0.0)
        assertEquals(25.0, TimeShared.rateOf("$25")!!, 0.0)
        assertEquals(0.0, TimeShared.rateOf("0")!!, 0.0)
        assertNull(TimeShared.rateOf(""))
        assertNull(TimeShared.rateOf("-3"))
        assertNull(TimeShared.rateOf("lots"))
        assertEquals("25", TimeShared.rateText(25.0))
        assertEquals("12.5", TimeShared.rateText(12.5))
        assertEquals("", TimeShared.rateText(null))
    }

    @Test fun columnsAreAddedOnlyWhenARowNeedsThem() {
        val l = Lines(TimeSharedTest.DESIGN_SETTINGS)
        setRow(l, readRows(l).first { it.path == "Body" }.copy(colour = "#000000"))
        assertFalse(l.toString().contains("Alongside"))
        assertFalse(l.toString().contains("Rate"))
        assertFalse(l.toString().contains("| Ask"))
        setRow(l, readRows(l).first { it.path == "School" }.copy(alongside = true, rate = 12.5))
        assertTrue(l.toString().contains("| Path | Colour | Goal | Keywords | Old names | Alongside | Rate |\n"))
        val rows = readRows(l)
        assertTrue(rows.first { it.path == "School" }.alongside)
        assertEquals(12.5, rows.first { it.path == "School" }.rate!!, 0.0)
        assertEquals("other rows stay as they were", "≥ 8h day", rows.first { it.path == "Body/Sleep" }.goal)
        assertFalse(rows.first { it.path == "Body/Sleep" }.alongside)
        assertNull(rows.first { it.path == "Body/Sleep" }.rate)
        assertFalse(rows.first { it.path == "Body/Sleep" }.ask)
        setRow(l, rows.first { it.path == "Phone" }.copy(ask = true))
        assertTrue(l.toString().contains("| Path | Colour | Goal | Keywords | Old names | Alongside | Rate | Ask |\n"))
        val after = readRows(l)
        assertTrue(after.first { it.path == "Phone" }.ask)
        assertFalse(after.first { it.path == "School" }.ask)
        assertTrue("the earlier columns stay", after.first { it.path == "School" }.alongside)
    }
}
