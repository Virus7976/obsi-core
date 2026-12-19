package app.obsi.core.time

import app.obsi.core.ai.NoteTidy
import app.obsi.core.ai.TimeCorrection
import app.obsi.core.ai.TimeTags
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The picker's matching, the plain gap guess and the AI-free halves of tagging and tidying. */
class TimePickTest {
    private val known = listOf("School", "School/Math", "School/Math/Homework", "School/Physics", "Body/Sleep", "Phone")

    @Test fun minutesAgoIsReadFromTheBox() {
        assertEquals(Query("school", 15), PathQuery.parse("school -15"))
        assertEquals(Query("school", 15), PathQuery.parse("-15 school"))
        assertEquals(Query("", 15), PathQuery.parse("-15"))
        assertEquals(Query("gym", 20), PathQuery.parse("gym -20m"))
        assertEquals("a dash inside a word is not a time", Query("x-15", 0), PathQuery.parse("x-15"))
        assertEquals(Query("Self-care", 0), PathQuery.parse("Self-care"))
    }

    @Test fun emptyBoxShowsRecentsThenTheRest() {
        val rows = PathQuery.rows("", known, listOf("Phone", "School/Math"), emptyMap())
        assertEquals(listOf("Phone", "School/Math"), rows.take(2).map { it.path })
        assertTrue(rows.take(2).all { it.recent })
        assertEquals(known.size, rows.size)
        assertFalse(rows.any { it.isNew })
    }

    @Test fun fuzzyPerSegmentAndNewPathRow() {
        val rows = PathQuery.rows("sch/ma", known, emptyList(), emptyMap())
        assertEquals("School/Math", rows.first().path)
        assertTrue(rows.none { it.path == "Phone" })
        assertEquals("known levels are filled in; the last is kept as typed", PickRow("School/ma", true, false), rows.last())
        val exact = PathQuery.rows("phone", known, emptyList(), emptyMap())
        assertFalse("no Start row when the path exists", exact.any { it.isNew })
    }

    @Test fun keywordsFindPaths() {
        val rows = PathQuery.rows("yt", known, emptyList(), mapOf("phone" to PathRow("Phone", keywords = listOf("yt"))))
        assertEquals("Phone", rows.first().path)
    }

    @Test fun aRecentPathWinsATie() {
        val rows = PathQuery.rows("s", listOf("Sleep", "Study"), listOf("Study"), emptyMap())
        assertEquals("Study", rows.first().path)
    }

    @Test fun createFor() {
        assertEquals("School/Math/Quiz", PathQuery.createFor("sch/math/Quiz", known))
        assertEquals("School/Math/Quiz", PathQuery.createFor("school/ma/Quiz", known))
        assertEquals("Music/Piano", PathQuery.createFor("Music/Piano", known))
        assertEquals("Body/Sleep", PathQuery.createFor("body/sleep", known))
        assertEquals("", PathQuery.createFor(" / ", known))
    }

    private fun day(date: String, vararg lines: String): List<Entry> =
        TimeDoc.parseDoc("%% hours p %%\n" + lines.joinToString("\n") + "\n%% /hours p %%\n", date).entries

    @Test fun gapGuessUsesTheSameHourOnPastDays() {
        // 2026-12-19 is a Saturday; the two Saturdays before it had Gym at 10:00.
        val es = day("2026-12-05", "- 10:00 – 11:00 **Gym** ^a") + day("2026-12-12", "- 10:00 – 11:00 **Gym** ^b") + day("2026-12-18", "- 10:00 – 11:00 **Work** ^c")
        val past = DayBuild.buildDays(listOf("2026-12-05", "2026-12-12", "2026-12-18"), BuildInput(es))
        val g = GapGuess.guess("2026-12-19", Gap(600, 660), past)
        assertEquals(Guess("Gym", 4), g)
        assertNull("one odd day is not a guess", GapGuess.guess("2026-12-19", Gap(600, 660), past.filter { it.date == "2026-12-18" }))
        assertNull("nothing at that hour", GapGuess.guess("2026-12-19", Gap(1200, 1260), past))
    }

    @Test fun plainTaggingNeedsEveryLevelNamed() {
        val rows = mapOf("school/math/homework" to PathRow("School/Math/Homework", keywords = listOf("worksheet")))
        assertEquals("School/Math/Homework", TimeTags.plain("Did my math homework", "School", known, rows))
        assertEquals("School/Math", TimeTags.plain("Math review", "School", known, rows))
        assertNull("only the leaf named: no jump", TimeTags.plain("homework", "School", known, emptyMap()))
        assertEquals("keywords count", "School/Math/Homework", TimeTags.plain("math worksheet done", "School", known, rows))
        assertNull("nothing under the path", TimeTags.plain("slept", "Phone", known, rows))
        assertNull(TimeTags.plain("", "School", known, rows))
    }

    @Test fun decideAppliesOnlySureMovesToKnownPaths() {
        assertTrue(TimeTags.decide("School", "School/Math", true, known, emptyList())!!.apply)
        assertFalse("a new path is only a chip", TimeTags.decide("School", "School/Art", true, known, emptyList())!!.apply)
        assertFalse(TimeTags.decide("School", "School/Math", false, known, emptyList())!!.apply)
        assertNull("same path", TimeTags.decide("School", "school", true, known, emptyList()))
        assertNull("undone before", TimeTags.decide("School", "School/Math", true, known, listOf(TimeCorrection("x", "School/Math", "School"))))
        assertEquals(listOf("focus", "deep"), TimeTags.tagsIn("Worked #focus and #Deep #focus"))
    }

    @Test fun tidyKeepsOnlyYourWords() {
        assertEquals("Finished the worksheet.", NoteTidy.plain("  finished the   worksheet "))
        assertEquals("Done!", NoteTidy.plain("done!"))
        assertEquals("", NoteTidy.plain("   "))
        val said = "um so I finished the uh the worksheet and got distracted at the end"
        assertTrue(NoteTidy.faithful(said, "Finished the worksheet and got distracted at the end."))
        assertFalse("a new word", NoteTidy.faithful(said, "Completed the worksheet and got distracted."))
        assertFalse("too much cut", NoteTidy.faithful(said, "Finished."))
        assertFalse(NoteTidy.faithful(said, ""))
    }
}
