package app.obsi.core.time

import java.time.DayOfWeek
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Daily tasks, aims, the one thing and funnel counts: what the shared vectors do not cover. Dates only, no zones. */
class DailyTasksTest {
    private val d = LocalDate.of(2026, 12, 31)
    private fun task(line: String) = DailyTasks.parseLine(line)!!

    // ------------------------------------------------------------ Definitions

    @Test fun setTaskChangesOneLine() {
        val text = "---\na: 1\n---\n## Daily tasks\n- Make bed\n- Read **School** ⏱ 20m\nMy text\n"
        val read = task("- Read **School** ⏱ 20m")
        assertEquals(text, DailyTasks.setTask(text, read))
        assertEquals("---\na: 1\n---\n## Daily tasks\n- Make bed\n- Read **School** ⏱ 30m\nMy text\n", DailyTasks.setTask(text, read.copy(minutes = 30)))
        val gym = DailyTask("Gym", repeat = Repeat.Weekdays(setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY)))
        assertEquals("---\na: 1\n---\n## Daily tasks\n- Make bed\n- Read **School** ⏱ 20m\n- Gym 🔁 every week on Monday, Wednesday, Friday\nMy text\n", DailyTasks.setTask(text, gym))
        val renamed = DailyTasks.rename(task("- Make bed"), "Make the bed")
        assertEquals("---\na: 1\n---\n## Daily tasks\n- Make the bed (was Make bed)\n- Read **School** ⏱ 20m\nMy text\n", DailyTasks.setTask(text, renamed, "Make bed"))
        assertEquals("---\na: 1\n---\n## Daily tasks\n- Read **School** ⏱ 20m\nMy text\n", DailyTasks.removeTask(text, "make BED"))
        assertEquals(text, DailyTasks.removeTask(text, "Nothing"))
    }

    @Test fun sectionIsAddedWhenMissing() {
        val bed = task("- Make bed")
        assertEquals("# Note\n\n## Daily tasks\n- Make bed\n", DailyTasks.setTask("# Note\n", bed))
        assertEquals("## Daily tasks\n- Make bed\n", DailyTasks.setTask("", bed))
        assertEquals("## Daily tasks\n- Make bed\n- Read", DailyTasks.setTask("## Daily tasks\n- Make bed", DailyTask("Read")))
        assertEquals("## Daily tasks\r\n- Make bed\r\n- Read ⏱ 20m\r\n", DailyTasks.setTask("## Daily tasks\r\n- Make bed\r\n", DailyTask("Read", minutes = 20)))
    }

    @Test fun writeReordersAndKeepsLines() {
        val text = "## Daily tasks\n- Make bed 🔁 every day\n- Read\n\nAfter\n"
        val ts = DailyTasks.parse(text)
        assertEquals(text, DailyTasks.write(text, ts))
        assertEquals("## Daily tasks\n- Read\n- Make bed 🔁 every day\n\nAfter\n", DailyTasks.write(text, ts.reversed()))
    }

    @Test fun neighboursAreNeverSwallowed() {
        val templates = "## Daily tasks\n- Make bed\n## Day templates\n### School day\n- [ ] 08:30 – 15:00 **School**\n"
        assertEquals(listOf("Make bed"), DailyTasks.parse(templates).map { it.name })
        assertEquals("## Daily tasks\n- Make bed\n- Read\n## Day templates\n### School day\n- [ ] 08:30 – 15:00 **School**\n", DailyTasks.setTask(templates, DailyTask("Read")))
        val table = "## Daily tasks\n- Make bed\n| Path | Goal |\n| --- | --- |\n| School | 1h |\n"
        val out = DailyTasks.setTask(table, DailyTask("Read"))
        assertEquals("## Daily tasks\n- Make bed\n- Read\n| Path | Goal |\n| --- | --- |\n| School | 1h |\n", out)
        assertEquals(listOf("School"), TimeShared.readRows(out).map { it.path })
        assertEquals(listOf("School"), TimeShared.readRows(DailyTasks.write(out, emptyList())).map { it.path })
    }

    @Test fun renameFindAndDue() {
        val t = task("- A")
        val back = DailyTasks.rename(DailyTasks.rename(t, "B"), "A")
        assertEquals("A", back.name)
        assertEquals(listOf("B"), back.was)
        val journal = task("- Journal (was Diary)")
        assertEquals(journal, DailyTasks.find(listOf(task("- Make bed"), journal), "diary"))
        assertNull(DailyTasks.find(listOf(journal), ""))
        val s = TimeSettings(daysOff = listOf("2026-12-31"))
        assertFalse(DailyTasks.isDue(task("- Make bed"), d, s))
        assertTrue(DailyTasks.isDue(task("- Make bed"), d.plusDays(1), s))
        assertEquals(listOf("Floss"), DailyTasks.dueOn(listOf(task("- Floss 🔁 every weekday"), task("- Gym 🔁 every week on Sat")), d).map { it.name })
    }

    // ------------------------------------------------------------ The daily note block

    @Test fun handWrittenLinesSurviveATick() {
        val note = "# Day\n- [ ] Call bank 📅 2027-01-04 ⏫ #admin [owner:: me] ^call1\n- [ ] Make bed 🔁 every day 📅 2026-12-31 ^mb\n"
        val bed = task("- Make bed")
        val ticked = TaskBlock.apply(note, bed, TaskOp.Tick, d)
        assertEquals("# Day\n- [ ] Call bank 📅 2027-01-04 ⏫ #admin [owner:: me] ^call1\n- [x] Make bed 🔁 every day 📅 2026-12-31 ✅ 2026-12-31 ^mb\n", ticked)
        assertTrue(TaskBlock.onlyTaskLinesChanged(note, ticked))
        assertEquals("tick then untick gives the same bytes", note, TaskBlock.apply(ticked, bed, TaskOp.Untick, d))
        assertEquals(TaskState.Done, TaskBlock.read(ticked, listOf(bed))[DailyTasks.key("Make bed")]!!.state)
    }

    @Test fun guardCatchesOtherChanges() {
        val old = "# Day\n- [ ] Make bed\n"
        assertTrue(TaskBlock.onlyTaskLinesChanged(old, "# Day\n- [x] Make bed ✅ 2026-12-31\n"))
        assertFalse(TaskBlock.onlyTaskLinesChanged(old, "# Day changed\n- [ ] Make bed\n"))
        assertFalse(TaskBlock.onlyTaskLinesChanged(old, "# Day\n- [x] Make bed now\n"))
        assertFalse(TaskBlock.onlyTaskLinesChanged(old, "# Day\n"))
        assertTrue(TaskBlock.onlyTaskLinesChanged("a\n%% obsi-tasks %%\n- [ ] X\n%% /obsi-tasks %%\n", "a\n%% obsi-tasks %%\n- [ ] Y\n%% /obsi-tasks %%\n"))
    }

    @Test fun neverANoteJustForTasks() {
        assertFalse(TaskBlock.needsWrite(writingNoteAnyway = false, userChangedATask = false))
        assertTrue(TaskBlock.needsWrite(writingNoteAnyway = true, userChangedATask = false))
        assertTrue(TaskBlock.needsWrite(writingNoteAnyway = false, userChangedATask = true))
        assertEquals("# Day\n", TaskBlock.ensure("# Day\n", emptyList(), d))
    }

    @Test fun tasksPluginSettings() {
        assertEquals(TaskFormat(dataview = true, globalFilter = "#task"), TaskFormat.fromTasksPlugin("""{"globalFilter":"#task","taskFormat":"dataview","other":1}"""))
        assertEquals(TaskFormat.EMOJI, TaskFormat.fromTasksPlugin("""{"taskFormat":"tasksPluginEmoji"}"""))
        assertEquals(TaskFormat.EMOJI, TaskFormat.fromTasksPlugin(null))
        assertEquals(TaskFormat.EMOJI, TaskFormat.fromTasksPlugin("not json"))
        assertEquals(TaskFormat.EMOJI, TaskFormat.fromTasksPlugin("[1, 2]"))
    }

    // ------------------------------------------------------------ Aims

    private val aims = "## Aims\n\n### Engineering\nBy: 2027-09-01\nSteps:\n- [x] A ✅ 2026-11-02\n- [ ] B\n- [ ] C\n\n### Fitness\nPaths: Body\n\n## Day templates\n### School day\nDays: Mon\n"

    @Test fun aimsReadAndSteps() {
        val a = Aims.parse(aims)
        assertEquals(listOf("Engineering", "Fitness"), a.map { it.name })
        assertEquals(LocalDate.of(2027, 9, 1), a[0].byDate)
        assertEquals(Triple(2, 3, AimStep("B", false)), Aims.nextStep(a[0]))
        assertNull(Aims.nextStep(a[1]))
        assertEquals(a[1], Aims.aimOf(a, "Body/Gym"))
        assertNull(Aims.aimOf(a, "School"))
        assertEquals(aims.replace("- [ ] B\n", "- [x] B ✅ 2026-12-31\n"), Aims.editStep(aims, "engineering", 1, TaskOp.Tick, d))
        assertEquals(aims, Aims.editStep(aims, "Engineering", 9, TaskOp.Tick, d))
    }

    @Test fun aimsWriteOnlyTheirLines() {
        val eng = Aims.parse(aims)[0]
        assertEquals(aims.replace("By: 2027-09-01\n", "By: 2027-09-01\nBecoming: An engineer\n"), Aims.setAim(aims, eng.copy(becoming = "An engineer")))
        assertEquals(aims.replace("Paths: Body\n", "Paths: Body\n\n### Music\nPaths: Piano\n"), Aims.setAim(aims, Aim("Music", paths = listOf("Piano"))))
        assertEquals(aims.replace("\n### Fitness\nPaths: Body\n", ""), Aims.removeAim(aims, "Fitness"))
        assertEquals(aims.replace("### Fitness", "### Health"), Aims.setAim(aims, Aims.parse(aims)[1].copy(name = "Health"), "Fitness"))
        assertEquals("# x\n\n## Aims\n\n### Run\nBy: 2027-06-01\n", Aims.setAim("# x\n", Aim("Run", by = "2027-06-01")))
    }

    // ------------------------------------------------------------ The one thing

    @Test fun oneThingKeepsOtherFrontMatter() {
        val note = "---\ntags: [daily]\nday-rating: 4\n---\nBody\n"
        val o = OneThing("Finish the lab", "School/Physics", OneThingDone.Yes)
        val out = OneThings.write(note, o)
        assertEquals("---\ntags: [daily]\nday-rating: 4\none-thing: Finish the lab\none-thing-path: School/Physics\none-thing-done: yes\n---\nBody\n", out)
        assertEquals(o, OneThings.read(out))
        assertEquals(out, OneThings.write(out, o))
        assertEquals(note, OneThings.write(out, OneThing()))
        assertEquals("Body\n", OneThings.write("Body\n", OneThing()))
        val colon = OneThing("Lab: part 2", inTheWay = "Kids were sick", tried = Tried.Kept)
        val back = OneThings.read(OneThings.write(note, colon))
        assertEquals(colon, back)
        assertNull(back.inTheWayKind)
        assertEquals(InTheWay.Avoided, InTheWay.of("Avoided it"))
        assertEquals(InTheWay.PlanOff, InTheWay.of("plan-off"))
        assertEquals(InTheWay.PlanOff, InTheWay.of("Plan was off"))
        assertEquals(InTheWay.Urgent, InTheWay.of("URGENT"))
        assertNull(InTheWay.of(""))
    }

    @Test fun autoDoneRule() {
        assertEquals(OneThingDone.Yes, OneThings.autoDone(OneThing("Make bed"), setOf("make bed"), null, false))
        val lab = OneThing("Lab", path = "School")
        assertEquals(OneThingDone.Yes, OneThings.autoDone(lab, emptySet(), 0.5, false))
        assertNull(OneThings.autoDone(lab, emptySet(), 0.49, false))
        assertNull(OneThings.autoDone(lab, emptySet(), null, false))
        assertEquals(OneThingDone.Yes, OneThings.autoDone(lab, emptySet(), null, true))
        assertEquals(OneThingDone.Partly, OneThings.autoDone(lab.copy(done = OneThingDone.Partly), setOf("lab"), 1.0, true))
        assertNull(OneThings.autoDone(OneThing(), emptySet(), 1.0, true))
    }

    // ------------------------------------------------------------ Funnel counts and the floor

    @Test fun funnelColumn() {
        val s = "---\na: 1\n---\n| Path | Colour | Goal | Counts for | Counts |\n| ---- | ------ | ---- | ---------- | ------ |\n" +
            "| Business/Outreach |  |  | Daily tasks | Dials › Pitches › Conversations › Booked |\n| Cleaning |  |  | Daily tasks |  |\n"
        assertEquals(mapOf("business/outreach" to listOf("Dials", "Pitches", "Conversations", "Booked")), Funnel.readSteps(s))
        assertEquals(emptyMap<String, List<String>>(), Funnel.readSteps("| Path | Counts for |\n| --- | --- |\n| Cleaning | Daily tasks |\n"))
        assertEquals(listOf("Calls", "Demos", "Won"), Funnel.splitSteps("Calls, Demos > Won, won"))

        val l = Lines("| Path | Goal |\n| --- | --- |\n| Sales | 5 times a day |\n| Gym |  |\n")
        assertTrue(Funnel.setSteps(l, "sales", listOf("Calls", "Demos")))
        assertEquals("| Path | Goal | Counts |\n| --- | --- | ------ |\n| Sales | 5 times a day | Calls › Demos |\n| Gym |  |  |\n", l.toString())
        assertFalse(Funnel.setSteps(l, "Sales", listOf("Calls", "Demos")))
        assertFalse(Funnel.setSteps(l, "Nope", listOf("Calls")))
        assertEquals(mapOf("sales" to listOf("Calls", "Demos")), Funnel.readSteps(l.toString()))
        assertEquals("5 times a day", TimeShared.readRows(l).first { it.path == "Sales" }.goal)
    }

    @Test fun funnelNumbers() {
        val p = "Business/Outreach"
        val steps = listOf("Dials", "Pitches", "Conversations", "Booked")
        assertEquals("outreach-dials", Funnel.stepKey(p, "Dials"))
        assertEquals("body-care-push-ups", Funnel.stepKey("Body Care", "Push ups"))
        val note = "---\noutreach-dials: 42\noutreach-pitches: 9\noutreach-booked: 1\n---\n"
        assertEquals(listOf(42, 9, 0, 1), Funnel.values(note, p, steps))
        assertEquals("---\noutreach-dials: 42\noutreach-pitches: 9\noutreach-booked: 1\noutreach-conversations: 1\n---\n", Funnel.add(note, p, "Conversations"))
        assertEquals(listOf(43, 9, 0, 1), Funnel.values(Funnel.add(note, p, "Dials"), p, steps))
        assertEquals("---\noutreach-dials: 42\noutreach-pitches: 9\n---\n", Funnel.setValue(note, p, "Booked", 0))
        // Over a spring-forward weekend: each date once.
        val from = LocalDate.of(2027, 3, 13)
        val notes = mapOf(from to note, from.plusDays(2) to note)
        assertEquals(listOf(84, 18, 0, 2), Funnel.totals(from, from.plusDays(2), p, steps) { notes[it] })
        assertEquals(listOf(9.0 / 42, 3.0 / 9, 1.0 / 3), Funnel.conversions(listOf(42, 9, 3, 1)))
        assertEquals(listOf<Double?>(null), Funnel.conversions(listOf(0, 0)))
        assertEquals("42 › 9 › 3 › 1", Funnel.formatValues(listOf(42, 9, 3, 1)))
    }

    @Test fun floorAverageBest() {
        val v = mapOf(d to 8, d.minusDays(1) to 3, d.minusDays(2) to 5)
        assertEquals(DaySpread(0, 16.0 / 7, 8, 7), DaySpreads.of(d, 7) { v[it] })
        assertEquals(DaySpread(3, 16.0 / 3, 8, 3), DaySpreads.of(d, 7, missingAsZero = false) { v[it] })
        assertEquals(DaySpread(5, 6.5, 8, 2), DaySpreads.of(d, 7, missingAsZero = false, skip = { it == d.minusDays(1) }) { v[it] })
        assertNull(DaySpreads.of(d, 7, missingAsZero = false) { null })
        assertEquals(28, DaySpreads.of(LocalDate.of(2027, 3, 20)) { 1 }!!.days)
    }
}
