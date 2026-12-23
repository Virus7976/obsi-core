package app.obsi.core

import app.obsi.core.data.ColourNames
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ColourNamesTest {
    @Test fun anUnnamedColourKeepsTheGuidesJob() {
        assertEquals("Point", ColourNames.word(emptyList(), 0))
        assertNull(ColourNames.own(emptyList(), 0))
        assertEquals("Yellow · Point", ColourNames.label(emptyList(), 0))
        assertFalse(ColourNames.anyOwn(listOf("", "  ")))
    }

    @Test fun yourWordWins() {
        val names = ColourNames.set(emptyList(), 1, "disagree")
        assertEquals(listOf("", "disagree"), names)
        assertEquals("disagree", ColourNames.word(names, 1))
        assertEquals("Red · disagree", ColourNames.label(names, 1))
        assertTrue(ColourNames.anyOwn(names))
    }

    @Test fun blankOrTheGuidesOwnWordTakesYourNameAway() {
        val names = ColourNames.set(listOf("idea", "disagree"), 1, "  ")
        assertEquals(listOf("idea"), names)
        assertEquals(emptyList<String>(), ColourNames.set(names, 0, "point"))
    }

    @Test fun namesAreMadeSafeForMarkdown() {
        assertEquals("big idea", ColourNames.clean("  big\n==idea== "))
        assertEquals(ColourNames.MAX, ColourNames.clean("x".repeat(80)).length)
        assertEquals(listOf("tag"), ColourNames.set(emptyList(), 0, "#tag"))
    }

    @Test fun aWordFindsItsColour() {
        val names = listOf("idea", "disagree")
        assertEquals(1, ColourNames.find(names, "Disagree"))
        assertEquals(2, ColourNames.find(names, "green"))
        assertEquals(3, ColourNames.find(names, "precise"))
        assertNull(ColourNames.find(names, "nothing"))
    }

    @Test fun theKeyNoteListsEveryColourWithItsCircle() {
        val key = ColourNames.key(listOf("idea"), "obsiread-colours", "ObsiRead")
        assertTrue(key.startsWith("---\ntype: obsiread-colours\n---\n"))
        assertTrue(key.contains("- 🟡 Yellow: idea\n"))
        assertTrue(key.contains("- 🔴 Red: Peril\n"))
        assertFalse(key.contains("—"))
    }

    @Test fun aColourOutOfRangeIsLeftAlone() {
        assertEquals(listOf("a"), ColourNames.set(listOf("a"), 99, "b"))
        assertEquals("", ColourNames.label(emptyList(), 99))
    }
}
