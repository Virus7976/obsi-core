package app.obsi.core.time

import app.obsi.core.time.TimePaths.ancestors
import app.obsi.core.time.TimePaths.atDepth
import app.obsi.core.time.TimePaths.cleanPath
import app.obsi.core.time.TimePaths.colourOf
import app.obsi.core.time.TimePaths.isUnder
import app.obsi.core.time.TimePaths.leafOf
import app.obsi.core.time.TimePaths.lighten
import app.obsi.core.time.TimePaths.matchPath
import app.obsi.core.time.TimePaths.normColour
import app.obsi.core.time.TimePaths.parentOf
import app.obsi.core.time.TimePaths.slug
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** test/paths.test.ts, case for case. */
class TimePathsTest {
    private fun row(path: String, colour: String = "", aliases: List<String> = emptyList()) = PathRow(path, colour = colour, aliases = aliases)

    @Test fun cleaning() {
        assertEquals("School/Math/Homework", cleanPath(" School / Math //Homework/ "))
        assertEquals("ab", cleanPath("a**b"))
        assertEquals("Code/C#", cleanPath("Code/C#"))
        assertEquals("xy", cleanPath("[[x]]|y"))
        assertEquals("", cleanPath("  "))
        assertEquals("Two spaces", cleanPath("Two  spaces"))
    }

    @Test fun treeHelpers() {
        assertEquals(listOf("School", "School/Math", "School/Math/Homework"), ancestors("School/Math/Homework"))
        assertEquals("School", atDepth("School/Math/Homework", 1))
        assertEquals("School/Math", atDepth("School/Math/Homework", 2))
        assertEquals("School", atDepth("School", 3))
        assertEquals("Math", leafOf("School/Math"))
        assertEquals("School", parentOf("School/Math"))
        assertTrue(isUnder("school/math/x", "School/Math"))
        assertFalse(isUnder("School/Mathematics", "School/Math"))
        assertEquals("body-care-eating", slug("Body Care/Éating!"))
        assertEquals("学校-数学", slug("学校/数学"))
    }

    @Test fun aliases() {
        val a = Aliases(listOf(row("Body/Eating", aliases = listOf("Mix eating ect", "Eat")), row("Work", aliases = listOf("Job")), row("Job2", aliases = listOf("Work2")), row("Final", aliases = listOf("Job2"))))
        assertEquals("Body/Eating", a.resolve("Mix eating ect"))
        assertEquals("Body/Eating", a.resolve("eat"))
        assertEquals("Work/Meetings", a.resolve("Job/Meetings"))
        assertEquals("Final", a.resolve("Work2"))
        assertEquals("Other", a.resolve("Other"))
        val loop = Aliases(listOf(row("A", aliases = listOf("B")), row("B", aliases = listOf("A"))))
        assertTrue(loop.resolve("A") in listOf("A", "B"))
    }

    @Test fun colours() {
        val rows = mapOf("school" to row("School", "#4C7BD9"), "school/art" to row("School/Art", "#ff0000"))
        assertEquals("#4c7bd9", colourOf("School", rows))
        assertEquals(lighten("#4c7bd9", 0.18), colourOf("School/Math", rows))
        assertEquals(lighten("#4c7bd9", 0.36), colourOf("School/Math/Hw", rows))
        assertEquals(lighten("#ff0000", 0.18), colourOf("School/Art/Clay", rows))
        assertEquals("", colourOf("Phone", rows))
        assertEquals("#aabbcc", normColour("#ABC"))
        assertEquals("", normColour("red"))
        assertEquals("#808080", lighten("#000000", 0.5))
    }

    @Test fun fuzzyPerSegment() {
        assertTrue(matchPath("sch/ma", "School/Math") > 0)
        assertTrue(matchPath("math hw", "School/Math/Homework") > 0)
        assertTrue("a word may skip a segment", matchPath("ma", "School/Math") > 0)
        assertEquals("order counts", 0.0, matchPath("ma/sch", "School/Math"), 0.0)
        assertEquals(0.0, matchPath("xyz", "School/Math"), 0.0)
        assertTrue("the shallower path wins", matchPath("sch/ma", "School/Math") > matchPath("sch/ma", "School/Math/Homework"))
        assertTrue(matchPath("math", "School/Math") > matchPath("math", "School/Mythical things"))
        assertTrue(matchPath("", "Anything") > 0)
    }

    @Test fun keywordsAndOldNames() {
        assertTrue(matchPath("yt", "Phone", listOf("yt")) > 0)
        assertTrue(matchPath("food", "Body/Eating", listOf("eat", "food", "Mix eating ect")) > 0)
        assertEquals(0.0, matchPath("food", "Body/Eating", emptyList()), 0.0)
    }
}
