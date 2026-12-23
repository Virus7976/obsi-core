package app.obsi.core

import app.obsi.core.nfc.CondKind
import app.obsi.core.nfc.NfcCondition
import app.obsi.core.nfc.NfcDoc
import app.obsi.core.nfc.NfcFacts
import app.obsi.core.nfc.NfcModel
import app.obsi.core.nfc.NfcRecipe
import app.obsi.core.nfc.NfcStep
import app.obsi.core.nfc.NfcTag
import app.obsi.core.nfc.NfcTapState
import app.obsi.core.nfc.TagMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** NFC tag recipes: conditions, which recipe a tap runs, turns, merging copies, and the JSON they travel in. */
class NfcModelTest {
    private fun step(id: String, action: String = id, cond: List<NfcCondition> = emptyList(), off: Boolean = false) =
        NfcStep(id = id, app = "Time", action = action, title = action, conditions = cond, off = off)

    private fun facts(minute: Int = 600, weekday: Int = 3, timer: String? = null, first: Boolean = false) = NfcFacts(minute, weekday, timer, first)

    private val start = NfcRecipe("a", listOf(step("start")))
    private val stop = NfcRecipe("b", listOf(step("stop")))

    // ---- conditions

    @Test fun timeWindowIncludesStartExcludesEnd() {
        val c = NfcCondition(CondKind.Time, from = 9 * 60, to = 17 * 60)
        assertTrue(NfcModel.passes(c, facts(minute = 9 * 60)))
        assertTrue(NfcModel.passes(c, facts(minute = 16 * 60 + 59)))
        assertFalse(NfcModel.passes(c, facts(minute = 17 * 60)))
        assertFalse(NfcModel.passes(c, facts(minute = 8 * 60 + 59)))
    }

    @Test fun timeWindowWrapsPastMidnight() {
        val c = NfcCondition(CondKind.Time, from = 22 * 60, to = 6 * 60)
        assertTrue(NfcModel.passes(c, facts(minute = 23 * 60)))
        assertTrue(NfcModel.passes(c, facts(minute = 2 * 60)))
        assertFalse(NfcModel.passes(c, facts(minute = 12 * 60)))
    }

    @Test fun sameStartAndEndMeansAllDay() {
        assertTrue(NfcModel.passes(NfcCondition(CondKind.Time, from = 300, to = 300), facts(minute = 1)))
    }

    @Test fun daysMatchTheWeekdayAndEmptyMeansEveryDay() {
        val weekdays = NfcCondition(CondKind.Days, days = listOf(1, 2, 3, 4, 5))
        assertTrue(NfcModel.passes(weekdays, facts(weekday = 5)))
        assertFalse(NfcModel.passes(weekdays, facts(weekday = 6)))
        assertTrue(NfcModel.passes(NfcCondition(CondKind.Days), facts(weekday = 7)))
    }

    @Test fun timerConditionWithAndWithoutPath() {
        val runs = NfcCondition(CondKind.Timer, on = true)
        val idle = NfcCondition(CondKind.Timer, on = false)
        val work = NfcCondition(CondKind.Timer, on = true, path = "Work")
        assertTrue(NfcModel.passes(runs, facts(timer = "Home/Cook")))
        assertFalse(NfcModel.passes(runs, facts(timer = null)))
        assertTrue(NfcModel.passes(idle, facts(timer = null)))
        assertTrue(NfcModel.passes(work, facts(timer = "work / Email")))
        assertFalse(NfcModel.passes(work, facts(timer = "Workout")))
        assertTrue(NfcModel.passes(NfcCondition(CondKind.Timer, on = false, path = "Work"), facts(timer = "Home")))
    }

    @Test fun firstTapToday() {
        assertTrue(NfcModel.passes(NfcCondition(CondKind.FirstToday, on = true), facts(first = true)))
        assertFalse(NfcModel.passes(NfcCondition(CondKind.FirstToday, on = true), facts(first = false)))
        assertTrue(NfcModel.passes(NfcCondition(CondKind.FirstToday, on = false), facts(first = false)))
        assertTrue(NfcModel.firstToday(NfcTapState(day = "2026-12-22", todayCount = 4), "2026-12-23"))
        assertFalse(NfcModel.firstToday(NfcTapState(day = "2026-12-23", todayCount = 1), "2026-12-23"))
    }

    // ---- which recipe

    @Test fun firstModeRunsTheFirstRecipeThatFits() {
        val morning = NfcRecipe("m", listOf(step("coffee")), listOf(NfcCondition(CondKind.Time, from = 0, to = 12 * 60)))
        val evening = NfcRecipe("e", listOf(step("sleep")))
        val tag = NfcTag("t", "Kitchen", recipes = listOf(morning, evening))
        assertEquals(0, NfcModel.pick(tag, NfcTapState(), facts(minute = 8 * 60), 0L)!!.recipe)
        assertEquals(1, NfcModel.pick(tag, NfcTapState(), facts(minute = 20 * 60), 0L)!!.recipe)
    }

    @Test fun nothingFitsGivesNull() {
        val tag = NfcTag("t", "x", recipes = listOf(NfcRecipe("a", listOf(step("s")), listOf(NfcCondition(CondKind.Days, days = listOf(6))))))
        assertNull(NfcModel.pick(tag, NfcTapState(), facts(weekday = 1), 0L))
    }

    @Test fun stepsFilteredByTheirOwnConditionsAndOff() {
        val r = NfcRecipe("a", listOf(
            step("always"),
            step("weekend", cond = listOf(NfcCondition(CondKind.Days, days = listOf(6, 7)))),
            step("off", off = true),
        ))
        val p = NfcModel.pick(NfcTag("t", "x", recipes = listOf(r)), NfcTapState(), facts(weekday = 2), 0L)!!
        assertEquals(listOf("always"), p.steps.map { it.id })
    }

    @Test fun turnsAlternateAndWrap() {
        val tag = NfcTag("t", "Desk", mode = TagMode.Turns, recipes = listOf(start, stop))
        var state = NfcTapState()
        val now = 1_000_000L
        val order = (0 until 4).map { i ->
            val p = NfcModel.pick(tag, state, facts(), now + i)!!
            state = NfcModel.tapped(tag, state, p, now + i, "2026-12-23")
            p.recipe
        }
        assertEquals(listOf(0, 1, 0, 1), order)
        assertEquals(4, state.count)
        assertEquals(4, state.todayCount)
    }

    @Test fun turnsStartOverAfterTheResetGap() {
        val tag = NfcTag("t", "Desk", mode = TagMode.Turns, resetHours = 12, recipes = listOf(start, stop))
        val afterStart = NfcTapState(lastAt = 1_000L, next = 1)
        assertEquals(1, NfcModel.pick(tag, afterStart, facts(), 1_000L + 3_600_000L)!!.recipe)
        assertEquals(0, NfcModel.pick(tag, afterStart, facts(), 1_000L + 13 * 3_600_000L)!!.recipe)
        assertEquals(1, NfcModel.pick(tag.copy(resetHours = 0), afterStart, facts(), 1_000L + 99 * 3_600_000L)!!.recipe)
    }

    @Test fun turnsSkipARecipeWhoseConditionsFail() {
        val weekendOnly = NfcRecipe("w", listOf(step("w")), listOf(NfcCondition(CondKind.Days, days = listOf(6, 7))))
        val tag = NfcTag("t", "x", mode = TagMode.Turns, resetHours = 0, recipes = listOf(start, weekendOnly, stop))
        val p = NfcModel.pick(tag, NfcTapState(next = 1), facts(weekday = 3), 0L)!!
        assertEquals(2, p.recipe)
        assertEquals(0, NfcModel.tapped(tag, NfcTapState(next = 1), p, 0L, "d").next)
    }

    @Test fun aTapWithNothingToRunKeepsTheTurn() {
        val tag = NfcTag("t", "x", mode = TagMode.Turns, recipes = listOf(start, stop))
        val s = NfcModel.tapped(tag, NfcTapState(next = 1, count = 2), null, 5L, "d")
        assertEquals(1, s.next)
        assertEquals(3, s.count)
    }

    // ---- finding and changing

    @Test fun findPrefersTheWrittenIdThenTheHardwareId() {
        val a = NfcTag("aaa", "A", uids = listOf("04AABB"))
        val b = NfcTag("bbb", "B", uids = listOf("04CCDD"))
        val doc = NfcDoc(tags = listOf(a, b))
        assertEquals("bbb", NfcModel.find(doc, "bbb", "04AABB")?.id)
        assertEquals("aaa", NfcModel.find(doc, "zzz", "04aabb")?.id)
        assertNull(NfcModel.find(doc, null, "FF"))
    }

    @Test fun aHardwareIdMovesToTheTagThatTakesIt() {
        val doc = NfcDoc(tags = listOf(NfcTag("a", "A", uids = listOf("04AA")), NfcTag("b", "B")))
        val after = NfcModel.put(doc, NfcTag("b", "B", uids = listOf("04aa")), 100L)
        assertEquals(emptyList<String>(), after.tags.first { it.id == "a" }.uids)
        assertEquals(listOf("04aa"), after.tags.first { it.id == "b" }.uids)
    }

    @Test fun removeRemembersTheDeletion() {
        val doc = NfcDoc(tags = listOf(NfcTag("a", "A")), taps = mapOf("a" to NfcTapState(count = 3)))
        val after = NfcModel.remove(doc, "a", 50L)
        assertTrue(after.tags.isEmpty())
        assertTrue(after.taps.isEmpty())
        assertEquals(50L, after.gone["a"])
    }

    @Test fun duplicateHasNewIdsAndNoHardware() {
        val t = NfcTag("a", "Desk", uids = listOf("04"), written = true, locked = true, recipes = listOf(start))
        val d = NfcModel.duplicate(t, 9L, Random(1))
        assertNotEquals(t.id, d.id)
        assertEquals("Desk copy", d.name)
        assertTrue(d.uids.isEmpty())
        assertFalse(d.written || d.locked)
        assertNotEquals(t.recipes[0].steps[0].id, d.recipes[0].steps[0].id)
        assertEquals("Desk copy 2", NfcModel.copyName("Desk copy"))
        assertEquals("Desk copy 3", NfcModel.copyName("Desk copy 2"))
    }

    @Test fun nextNameSkipsTaken() {
        val doc = NfcDoc(tags = listOf(NfcTag("a", "Tag 2")))
        assertEquals("Tag 3", NfcModel.nextName(doc))
    }

    @Test fun idsAreShortAndPlain() {
        val id = NfcModel.newId(Random(7))
        assertEquals(10, id.length)
        assertTrue(id.all { it.isLetterOrDigit() && !it.isUpperCase() })
    }

    // ---- merge between apps

    @Test fun mergeTakesTheNewestEditPerTag() {
        val a = NfcDoc(tags = listOf(NfcTag("x", "Old", editedAt = 10), NfcTag("y", "Mine", editedAt = 5)))
        val b = NfcDoc(tags = listOf(NfcTag("x", "New", editedAt = 20), NfcTag("z", "Theirs", editedAt = 1)))
        val m = NfcModel.merge(a, b)
        assertEquals(listOf("x", "y", "z"), m.tags.map { it.id })
        assertEquals("New", m.tags[0].name)
    }

    @Test fun mergeDeletionWinsOnlyOverOlderEdits() {
        val a = NfcDoc(tags = listOf(NfcTag("x", "X", editedAt = 10), NfcTag("y", "Y", editedAt = 30)))
        val b = NfcDoc(gone = mapOf("x" to 15L, "y" to 20L))
        val m = NfcModel.merge(a, b)
        assertEquals(listOf("y"), m.tags.map { it.id })
        assertEquals(15L, m.gone["x"])
    }

    @Test fun mergeKeepsTheNewestTapsAndSettings() {
        val a = NfcDoc(tags = listOf(NfcTag("x", "X")), taps = mapOf("x" to NfcTapState(lastAt = 5, next = 1)), answerUnknown = true, settingsAt = 1)
        val b = NfcDoc(tags = listOf(NfcTag("x", "X")), taps = mapOf("x" to NfcTapState(lastAt = 9, next = 0)), answerUnknown = false, settingsAt = 2)
        val m = NfcModel.merge(a, b)
        assertEquals(9L, m.taps["x"]!!.lastAt)
        assertFalse(m.answerUnknown)
        assertEquals(m, NfcModel.merge(m, a))
    }

    // ---- JSON

    @Test fun docRoundTrips() {
        val tag = NfcTag(
            "abc", "Desk", icon = "desk", uids = listOf("04A1"), written = true, opensIn = "Time", mode = TagMode.Turns,
            recipes = listOf(
                NfcRecipe("r1", listOf(NfcStep("s1", "Time", "start", "Start", mapOf("path" to "Work"), listOf(NfcCondition(CondKind.Days, days = listOf(1, 2)))))),
                NfcRecipe("r2", listOf(NfcStep("s2", "Time", "stop", "Stop"))),
            ),
            createdAt = 1, editedAt = 2,
        )
        val doc = NfcDoc(tags = listOf(tag), taps = mapOf("abc" to NfcTapState(lastAt = 3, next = 1)), gone = mapOf("old" to 4L))
        assertEquals(doc, NfcModel.decode(NfcModel.encode(doc)))
    }

    @Test fun decodeIgnoresUnknownFieldsAndRejectsJunk() {
        assertNotNull(NfcModel.decode("""{"tags":[{"id":"a","name":"A","future":1}],"later":true}"""))
        assertNull(NfcModel.decode("not json"))
    }

    @Test fun exportAndImport() {
        val doc = NfcDoc(tags = listOf(NfcTag("a", "A", editedAt = 5), NfcTag("b", "B", editedAt = 5)), taps = mapOf("a" to NfcTapState(count = 9)))
        val text = NfcModel.exportText(doc, "ObsiTime", 100L)
        assertFalse(text.contains("count"))
        val tags = NfcModel.readExport(text)!!
        val target = NfcDoc(tags = listOf(NfcTag("a", "A", editedAt = 9)))
        val r = NfcModel.import(target, tags + NfcTag("", "no id"), 200L)
        assertEquals(1, r.added)
        assertEquals(0, r.updated)
        assertEquals(1, r.same)
        assertEquals(listOf("a", "b"), r.doc.tags.map { it.id })
        assertNull(NfcModel.readExport("[]"))
    }

    // ---- words

    @Test fun typedTimes() {
        assertEquals(7 * 60, NfcModel.parseClock("7"))
        assertEquals(7 * 60 + 45, NfcModel.parseClock("7:45"))
        assertEquals(7 * 60 + 45, NfcModel.parseClock("745"))
        assertEquals(19 * 60 + 30, NfcModel.parseClock("7:30 pm"))
        assertEquals(0, NfcModel.parseClock("12am"))
        assertEquals(12 * 60, NfcModel.parseClock("12 pm"))
        assertNull(NfcModel.parseClock("25:00"))
        assertNull(NfcModel.parseClock("7:75"))
        assertNull(NfcModel.parseClock("soon"))
    }

    @Test fun words() {
        assertEquals("9:05", NfcModel.clock(545))
        assertEquals("Weekdays", NfcModel.daysText(listOf(5, 4, 3, 2, 1)))
        assertEquals("Mon, Wed", NfcModel.daysText(listOf(3, 1)))
        assertEquals("Start: Work", NfcModel.stepText(NfcStep("s", "Time", "start", "Start", mapOf("path" to "x", "path.label" to "Work"))))
        assertEquals("Does nothing yet", NfcModel.summary(NfcTag("a", "A")))
        assertEquals("Takes turns: start, then 1 more", NfcModel.summary(NfcTag("a", "A", mode = TagMode.Turns, recipes = listOf(start, stop))))
        assertEquals("Never", NfcModel.ago(0, 5))
        assertEquals("3 h ago", NfcModel.ago(0 + 1, 1 + 3 * 3_600_000L))
    }
}
