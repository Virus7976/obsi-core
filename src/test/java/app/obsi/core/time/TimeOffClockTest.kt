package app.obsi.core.time

import app.obsi.core.time.TimeShared.readRows
import app.obsi.core.time.TimeShared.readShared
import app.obsi.core.time.TimeShared.setRow
import app.obsi.core.time.TimeShared.setShared
import app.obsi.core.time.notify.TimeActions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Off the clock in core, totals rounding scope, min-entry at stop, offer-shown and the notices' 12/24-hour times. */
class TimeOffClockTest {
    private val HEAD = "| Path | Colour | Goal | Keywords | Old names |\n| --- | --- | --- | --- | --- |\n"
    private val HEAD_OFF = "| Path | Colour | Goal | Keywords | Old names | Off the clock |\n| --- | --- | --- | --- | --- | --- |\n"

    private fun day(date: String, vararg lines: String): Day {
        val entries = TimeDoc.parseDoc("%% hours p %%\n" + lines.joinToString("\n") + "\n%% /hours p %%\n", date).entries
        return DayBuild.buildDays(listOf(date), BuildInput(entries))[0]
    }

    // ------------------------------------------------------------ The column

    @Test fun cellValues() {
        for (v in listOf("yes", "YES", "true", "on", "x", "off", "✓", " yes ")) assertEquals(v, true, TimeOffClock.cell(v))
        for (v in listOf("no", "false", "counts", "Count")) assertEquals(v, false, TimeOffClock.cell(v))
        for (v in listOf("", "maybe", "-")) assertNull(v, TimeOffClock.cell(v))
        assertEquals("yes", TimeOffClock.cellText(true))
        assertEquals("no", TimeOffClock.cellText(false))
        assertEquals("", TimeOffClock.cellText(null))
    }

    @Test fun readsTheColumnUnderAnyOfItsNames() {
        val rows = readRows(HEAD_OFF + "| Body/Sleep | | | | | no |\n| Reading | | | | | yes |\n| Work | | | | | |\n")
        assertEquals(listOf(false, true, null), rows.map { it.offClock })
        for (h in listOf("off-the-clock", "Off clock", "off-clock", "OffClock")) {
            val r = readRows("| Path | $h |\n| --- | --- |\n| Nap | yes |\n")
            assertEquals(h, true, r[0].offClock)
        }
        assertNull("no column: blank", readRows(HEAD + "| Body/Sleep | | | | |\n")[0].offClock)
    }

    @Test fun setRowAddsTheColumnOnlyWhenNeededAndKeepsIt() {
        val l = Lines("---\nstorage: month\n---\n" + HEAD + "| Work | #112233 | | | |\n")
        setRow(l, PathRow("Music"))
        assertFalse("a blank switch needs no column", l.toString().contains("Off the clock"))
        setRow(l, PathRow("Reading", offClock = true))
        val t = l.toString()
        assertTrue(t, t.contains("| Path | Colour | Goal | Keywords | Old names | Off the clock |\n"))
        assertTrue(t, t.contains("| Reading |  |  |  |  | yes |\n"))
        var rows = readRows(l)
        assertEquals(listOf(null, null, true), rows.map { it.offClock })
        // A row written again for another reason keeps its switch.
        setRow(l, rows.first { it.path == "Reading" }.copy(goal = "1h"))
        rows = readRows(l)
        assertEquals(true, rows.first { it.path == "Reading" }.offClock)
        setRow(l, rows.first { it.path == "Reading" }.copy(offClock = false))
        assertEquals(false, readRows(l).first { it.path == "Reading" }.offClock)
    }

    // ------------------------------------------------------------ The rules

    @Test fun sleepAndNapDefaultOffAtAnyLevelAndSwitchesInherit() {
        val c = TimeOffClock.Clock()
        assertTrue(c.isOff("Sleep"))
        assertTrue(c.isOff("Body/Sleep"))
        assertTrue(c.isOff("body/NAP"))
        assertTrue("under Sleep is off too", c.isOff("Body/Sleep/Deep"))
        assertFalse(c.isOff("Body"))
        assertFalse(c.isOff("Sleepy"))
        assertFalse(c.isOff(""))
        val rows = listOf(PathRow("Body/Sleep", offClock = false), PathRow("Travel", offClock = true), PathRow("Travel/Driving", offClock = false), PathRow("Work"))
        val k = TimeOffClock.clockOf(rows)
        assertEquals(mapOf("body/sleep" to false, "travel" to true, "travel/driving" to false), k.set)
        assertFalse("switched to count", k.isOff("Body/Sleep"))
        assertFalse("a child follows its parent's switch", k.isOff("Body/Sleep/Deep"))
        assertTrue(k.isOff("Travel/Bus"))
        assertFalse(k.isOff("Travel/Driving/Highway"))
        assertTrue(k.isSet("travel"))
        assertFalse(k.isSet("Travel/Bus"))
        assertTrue(k.counts("Work"))
    }

    @Test fun offTagTakesOneEntryOff() {
        assertTrue(TimeOffClock.hasTag("#off"))
        assertTrue(TimeOffClock.hasTag("lay down #OFF a bit"))
        assertFalse(TimeOffClock.hasTag("#offline"))
        assertFalse(TimeOffClock.hasTag("a#off"))
        assertFalse(TimeOffClock.hasTag(""))
        val c = TimeOffClock.Clock()
        assertTrue(c.isOff("Phone", "rest #off"))
        assertFalse(c.isOff("Phone", "rest"))
    }

    @Test fun switchForWritesOnlyRealChoices() {
        val c = TimeOffClock.clockOf(listOf(PathRow("Travel", offClock = true)))
        assertNull("Sleep is off anyway", c.switchFor("Body/Sleep", true))
        assertEquals(false, c.switchFor("Body/Sleep", false))
        assertNull("follows Travel", c.switchFor("Travel/Bus", true))
        assertEquals(true, c.switchFor("Work", true))
        assertNull("its own switch left out, it would count", c.switchFor("Travel", false))
    }

    @Test fun readAndWriteTheSettingsFile() {
        assertEquals(TimeOffClock.Clock(), TimeOffClock.read(null))
        assertEquals(TimeOffClock.Clock(), TimeOffClock.read("---\n---\n"))
        val l = Lines("---\nstorage: month\n---\n" + HEAD + "| Work | #112233 | 2h | | |\n")
        TimeOffClock.write(l, "Work", null)
        assertFalse("nothing to switch, no column", l.toString().contains("Off the clock"))
        TimeOffClock.write(l, "Nobody", null)
        assertFalse("no row added for a blank switch", l.toString().contains("Nobody"))
        TimeOffClock.write(l, "work", true)
        assertTrue(l.toString(), l.toString().contains("| Work | #112233 | 2h |  |  | yes |\n"))
        TimeOffClock.write(l, "Body/Sleep", false)
        assertTrue(l.toString(), l.toString().contains("| Body/Sleep |  |  |  |  | no |\n"))
        val c = TimeOffClock.read(l.toString())
        assertTrue(c.isOff("Work"))
        assertFalse(c.isOff("Body/Sleep"))
        TimeOffClock.write(l, "Work", null)
        assertFalse(TimeOffClock.read(l.toString()).isSet("Work"))
        assertEquals("the colour and goal stay", "2h", readRows(l).first { it.path == "Work" }.goal)
    }

    // ------------------------------------------------------------ Counting

    @Test fun countLeavesOffTimeOutOfTotalsButNotTheLog() {
        val d = day(
            "2026-12-19",
            "- 00:00 – 07:00 **Body/Sleep** ★5 ^a",
            "- 08:00 – 09:00 **Body/Eating** ★4 ^b",
            "- 09:00 – 09:30 **Phone** ★1 rest #off ^c",
        )
        assertEquals(510, d.total)
        val c = TimeOffClock.count(d, TimeOffClock.Clock())
        assertEquals(60, c.total)
        assertEquals(60, c.good)
        assertEquals(60, c.rated)
        assertEquals(4.0, c.rating!!, 0.0)
        assertEquals("the log keeps every entry", 3, c.entries.size)
        assertEquals("the time stays covered", d.untracked, c.untracked)
        assertEquals(d.gaps, c.gaps)
        assertEquals("Body holds only what counts", 60, c.rolled["body"])
        assertEquals("the off path keeps its own minutes", 420, c.rolled["body/sleep"])
        assertNull("a path that counts gets nothing from an #off entry", c.rolled["phone"])
        assertEquals("Phone", c.names["phone"])
        assertEquals("safe to count twice", c, TimeOffClock.count(c, TimeOffClock.Clock()))
        val plain = day("2026-12-19", "- 08:00 – 09:00 **School** ^b")
        assertSame("nothing off: the same day", plain, TimeOffClock.count(plain, TimeOffClock.Clock()))
        val sleepCounts = TimeOffClock.clockOf(listOf(PathRow("Body/Sleep", offClock = false)))
        assertEquals("Sleep switched to count; only the #off entry is left out", 480, TimeOffClock.count(d, sleepCounts).total)
        assertEquals(listOf("b"), TimeOffClock.counted(d.entries, TimeOffClock.Clock()).map { it.id })
        assertEquals(mapOf("body" to 480, "body/eating" to 60, "phone" to 30), TimeOffClock.countedRolled(d.rolled, d.names, TimeOffClock.Clock()))
    }

    // ------------------------------------------------------------ In the store

    private val TEMPLATE = "---\ntags:\n  - daily\n---\n# Time\n```hours\n```\n"

    private fun vault(shared: String, note: String? = null) = MemVault(
        mapOf(".obsidian/daily-notes.json" to DAILY_JSON, "Templates/Daily Note Template.md" to TEMPLATE, TimeShared.SHARED_PATH to shared) +
            (if (note != null) mapOf("Daily/2026-12-19.md" to note) else emptyMap()),
    )

    private val NOTE = "---\ntags: [daily]\n---\n# Time\n%% hours desk %%\n" +
        "- 00:00 – 07:00 **Body/Sleep** ^a\n- 08:00 – 09:00 **School** ^b\n- 09:00 – 09:30 **Phone** rest #off ^c\n%% /hours desk %%\n"

    @Test fun totalsLeaveOffTheClockTimeOut() {
        val v = vault(DESK_WRITES, NOTE)
        // The next day: no "since the last entry" gap on the 19th.
        val s = makeStore(v, TestClock("2026-12-20 12:00"))
        s.loadShared()
        s.updateTotals(listOf("2026-12-19"))
        val fm = TimeFrontmatter.read(v["Daily/2026-12-19.md"]!!)
        assertEquals("60", fm["time-total"])
        assertEquals("the hour between sleep and school is still untracked", "60", fm["time-untracked"])
        assertEquals("60", fm["time-school"])
        assertNull("Body holds only Sleep, which is off", fm["time-body"])
        assertNull("the #off entry leaves Phone out", fm["time-phone"])
        assertEquals("the day itself keeps every minute", 510, s.day("2026-12-19").total)
    }

    @Test fun totalsCountSleepSwitchedToCount() {
        val v = vault(DESK_WRITES + HEAD_OFF + "| Body/Sleep | | | | | no |\n", NOTE)
        val s = makeStore(v, TestClock("2026-12-20 12:00"))
        s.loadShared()
        assertFalse(s.offClock().isOff("Body/Sleep"))
        s.updateTotals(listOf("2026-12-19"))
        val fm = TimeFrontmatter.read(v["Daily/2026-12-19.md"]!!)
        assertEquals("480", fm["time-total"])
        assertEquals("420", fm["time-body"])
    }

    @Test fun totalsRoundOnlyWhenTheScopeCoversThem() {
        val note = "---\ntags: [daily]\n---\n# Time\n%% hours desk %%\n- 08:00 – 08:50 **School** ^b\n%% /hours desk %%\n"
        fun total(scope: String): String? {
            val v = vault("---\ntotals-writer: desk\nrounding: 15\nrounding-scope: $scope\n---\n", note)
            val s = makeStore(v, TestClock("2026-12-20 12:00"))
            s.loadShared()
            s.updateTotals(listOf("2026-12-19"))
            return TimeFrontmatter.read(v["Daily/2026-12-19.md"]!!)["time-total"] as? String
        }
        assertEquals("45", total("totals"))
        assertEquals("45", total("all"))
        assertEquals("exact when rounding is for reviews", "50", total("review"))
        assertEquals("50", total("export"))
    }

    @Test fun stopDropsRunsShorterThanMinEntry() {
        val v = vault("---\ntotals-writer: desk\nmin-entry: 5\n---\n")
        val c = TestClock("2026-12-19 09:00")
        val s = makeStore(v, c)
        s.loadShared()
        assertEquals(5, s.minKeep())
        s.start("School")
        c.set("2026-12-19 09:04")
        assertNull("4 minutes is under min-entry", s.stop())
        assertEquals(0, s.day("2026-12-19").entries.size)
        s.start("School")
        c.set("2026-12-19 09:09")
        assertEquals(5, s.stop()!!.min)
        // A switch drops the short run too, and the new one starts.
        c.set("2026-12-19 10:00")
        s.start("Read")
        c.set("2026-12-19 10:02")
        val next = s.start("Phone")
        assertNull(next.ended)
        assertEquals(listOf("School", "Phone"), s.day("2026-12-19").entries.map { it.path })
        // The default keeps anything of a minute or more.
        val s1 = makeStore(vault("---\ntotals-writer: desk\n---\n"), TestClock("2026-12-19 09:00"))
        s1.loadShared()
        assertEquals(1, s1.minKeep())
    }

    // ------------------------------------------------------------ offer-shown

    @Test fun offerShownIsShared() {
        assertNull(readShared("").offerShown)
        assertNull(readShared("---\noffer-shown: \"\"\n---\n").offerShown)
        assertNull(readShared("---\noffer-shown: soon\n---\n").offerShown)
        val s = readShared("---\noffer-shown: 2027-01-05\n---\n")
        assertEquals(LocalDate.of(2027, 1, 5), s.offerShown)
        assertFalse(s.mayOffer(LocalDate.of(2027, 1, 5)))
        assertFalse(s.mayOffer("2027-01-05"))
        assertTrue(s.mayOffer("2027-01-06"))
        assertTrue(s.mayOffer("not a date"))
        assertTrue(TimeSettings().mayOffer("2027-01-05"))
        val l = Lines("---\nstorage: month\noffer-shown: 2027-01-05 # kept\n---\n")
        assertFalse("the same value writes nothing", setShared(l, "offerShown", s))
        setShared(l, "offerShown", s.withOfferShown(LocalDate.of(2027, 1, 6)))
        assertEquals("---\nstorage: month\noffer-shown: 2027-01-06 # kept\n---\n", l.toString())
        assertTrue(TimeShared.newSharedFile().contains("offer-shown: \"\"\n"))
        assertEquals(TimeShared.DEFAULT, readShared(TimeShared.newSharedFile()))
    }

    // ------------------------------------------------------------ 12/24-hour notices

    @Test fun noticeTimesFollowThePhonesStyle() {
        assertEquals("14:10", TimeActions.clockText(850, true))
        assertEquals("2:10 PM", TimeActions.clockText(850, false))
        assertEquals("12:00 AM", TimeActions.clockText(0, false))
        assertEquals("12:30 PM", TimeActions.clockText(750, false))
        assertEquals("11:59 AM", TimeActions.clockText(719, false))
        assertEquals("wraps past a day", "1:00 AM", TimeActions.clockText(1500, false))
        assertEquals("07:05", TimeActions.clockText(425, true))
        val d = day("2026-12-19", "- 14:10 – 15:00 **School** ^a")
        val e = d.entries[0]
        assertEquals("Since 2:10 PM · Today 1h tracked", TimeActions.runningLine(e, 60, TimeActions.clockFor(false)))
        assertEquals("Since 14:10", TimeActions.runningText(e, 0, TimeActions.clockFor(true)))
        assertEquals("24-hour by default", "Since 14:10", TimeActions.runningText(e, 0))
    }
}
