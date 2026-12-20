package app.obsi.core.time

import app.obsi.core.ai.TimeTagIdeas
import app.obsi.core.time.notify.TimeActions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The next-path ranking, the notification's labels and the plain tag ideas: everything with no Android in it. */
class NextPathsTest {
    private fun entries(date: String, vararg lines: String): List<Entry> =
        TimeDoc.parseDoc("%% hours p %%\n" + lines.joinToString("\n") + "\n%% /hours p %%\n", date).entries

    private fun days(vararg d: Pair<String, List<String>>): List<Day> {
        val es = d.flatMap { (date, lines) -> entries(date, *lines.toTypedArray()) }
        return DayBuild.buildDays(d.map { it.first }, BuildInput(es))
    }

    @Test fun clockDistanceWrapsMidnight() {
        assertEquals(0, NextPaths.clockDistance(600, 600))
        assertEquals(30, NextPaths.clockDistance(15, 1425))
        assertEquals(720, NextPaths.clockDistance(0, 720))
    }

    @Test fun voteFavoursTheHourThenTheWeekdayThenRecency() {
        val near = NextPaths.vote(600, 610, sameWeekday = false, ageDays = 1, follows = false)
        val far = NextPaths.vote(200, 610, sameWeekday = false, ageDays = 1, follows = false)
        val nearSame = NextPaths.vote(600, 610, sameWeekday = true, ageDays = 1, follows = false)
        val old = NextPaths.vote(600, 610, sameWeekday = false, ageDays = 28, follows = false)
        assertTrue(near > far)
        assertTrue(nearSame > near)
        assertTrue(near > old)
        assertTrue(NextPaths.vote(200, 610, false, 1, follows = true) > far)
    }

    @Test fun rankByTimeOfDay() {
        // 2026-12-19 is a Saturday. Mornings are School, evenings Phone.
        val d = days(
            "2026-12-16" to listOf("- 09:00 – 10:00 **School/Math** ^a", "- 20:00 – 21:00 **Phone** ^b"),
            "2026-12-17" to listOf("- 09:00 – 10:00 **School/Math** ^c", "- 20:00 – 21:00 **Phone** ^d"),
            "2026-12-18" to listOf("- 20:00 – 21:00 **Phone** ^e"),
        )
        assertEquals("School/Math", NextPaths.rank(d, "2026-12-19", 9 * 60).first())
        assertEquals("Phone", NextPaths.rank(d, "2026-12-19", 20 * 60).first())
        assertEquals(listOf("Phone"), NextPaths.rank(d, "2026-12-19", 20 * 60, exclude = listOf("school/math")))
    }

    @Test fun sameWeekdayBreaksAnEvenHour() {
        // Saturdays at 10: Gym. One weekday at 10: Work. Today is Saturday.
        val d = days(
            "2026-12-12" to listOf("- 10:00 – 11:00 **Gym** ^a"),
            "2026-12-15" to listOf("- 10:00 – 11:00 **Work** ^b"),
        )
        assertEquals("Gym", NextPaths.rank(d, "2026-12-19", 600).first())
    }

    @Test fun whatUsuallyFollowsWins() {
        // After Sleep comes Eating, whatever the hour.
        val d = days(
            "2026-12-16" to listOf("- 07:00 – 07:30 **Body/Sleep** ^a", "- 07:30 – 08:00 **Body/Eating** ^b", "- 12:00 – 13:00 **Phone** ^c"),
            "2026-12-17" to listOf("- 08:00 – 08:30 **Body/Sleep** ^d", "- 08:35 – 09:00 **Body/Eating** ^e", "- 10:00 – 11:00 **Phone** ^f"),
        )
        val r = NextPaths.rank(d, "2026-12-19", 12 * 60, exclude = listOf("Body/Sleep"), after = "Body/Sleep")
        assertEquals("Body/Eating", r.first())
        assertFalse(r.contains("Body/Sleep"))
    }

    @Test fun archivedAndFutureEntriesNeverShow() {
        val d = days(
            "2026-12-18" to listOf("- 09:00 – 10:00 **Old** ^a", "- 09:10 – 10:00 **School** ^b"),
            "2026-12-19" to listOf("- 15:00 – 16:00 **Later** ^c"),
        )
        val r = NextPaths.rank(d, "2026-12-19", 9 * 60, rows = mapOf("old" to PathRow("Old", archived = true)))
        assertEquals(listOf("School"), r)
    }

    @Test fun buttonLabels() {
        assertEquals("School/Math", TimeActions.buttonLabel("School/Math"))
        assertEquals("Homework", TimeActions.buttonLabel("School/Math/Homework"))
        assertEquals("Extraordinari…", TimeActions.buttonLabel("A/Extraordinarily long"))
        assertEquals("Start Math", TimeActions.startLabel("School/Math/Math"))
        assertEquals(listOf("Phone", "Body"), TimeActions.nextAfter(listOf("school", "Phone", "phone", "Body", "X"), "School"))
    }

    @Test fun liveChipTicksWhileTiming() {
        assertNull("a chronometer shows the time; text would hide it", TimeActions.liveChip("School/Math", timing = true))
        assertEquals("Math", TimeActions.liveChip("School/Math", timing = false))
    }

    @Test fun runningTextIsTheNoteWhenThereIsOne() {
        val d = days("2026-12-19" to listOf("- 09:00 – **School** Worksheet 1.8  #focus ^a", "- 08:00 – 09:00 **Body** ^b"))
        val run = d.first().entries.first { it.id == "a" }
        assertEquals("Worksheet 1.8 #focus", TimeActions.runningText(run, 120))
        val plain = d.first().entries.first { it.id == "b" }
        assertTrue(TimeActions.runningText(plain, 120).startsWith("Since 08:00"))
    }

    @Test fun plainTagsMatchTheNotesWords() {
        val known = listOf("focus", "with-josiah", "math", "deep-work", "x")
        assertEquals(listOf("focus", "math"), TimeTagIdeas.plain("Focused on math problems", known))
        assertEquals(listOf("with-josiah"), TimeTagIdeas.plain("Played chess with Josiah", known))
        assertEquals("a tag the note has is not offered", listOf("math"), TimeTagIdeas.plain("math, stayed in #focus", known))
        assertEquals("tag words in the note do not count", emptyList<String>(), TimeTagIdeas.plain("#math", known))
        assertEquals(emptyList<String>(), TimeTagIdeas.plain("", known))
        assertEquals("never more than asked", 1, TimeTagIdeas.plain("focus math", known, max = 1).size)
    }

    @Test fun mergeKeepsTheirTagsAndNewOnesOnlyWhenSure() {
        val known = listOf("focus", "Math")
        assertEquals(listOf("Math"), TimeTagIdeas.merge("algebra", known, listOf("math", "algebra"), sure = false))
        assertEquals(listOf("Math", "algebra"), TimeTagIdeas.merge("algebra", known, listOf("#Math", "algebra"), sure = true))
        assertEquals(3, TimeTagIdeas.merge("focus", known, listOf("a", "b", "c", "d"), sure = true).size)
        assertEquals("the note's own tag is skipped", listOf("focus"), TimeTagIdeas.merge("x #math", known, listOf("math", "focus"), sure = false))
    }

    @Test fun appendAddsOnlyNewTags() {
        assertEquals("Read #focus #math", TimeTagIdeas.appendTo("Read #focus", listOf("Focus", "#math")))
        assertEquals("#math", TimeTagIdeas.appendTo("", listOf("math")))
        assertEquals("Read", TimeTagIdeas.appendTo("Read", emptyList()))
    }
}
