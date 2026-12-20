package app.obsi.core

import app.obsi.core.ui.NoteBarLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The note bar's button row: every button the same size, a full 48dp unless a narrow phone has no room. */
class NoteBarLayoutTest {
    // A 360dp phone, less the bar's 12dp padding on each side.
    private val narrow = 336f

    @Test fun everyButtonCounts() {
        assertEquals(7, NoteBarLayout.buttons(link = true, share = true, memorize = true, play = true))
        assertEquals(3, NoteBarLayout.buttons(link = false, share = false, memorize = false, play = false))
        assertEquals(5, NoteBarLayout.buttons(link = true, share = true, memorize = false, play = false))
    }

    @Test fun allSevenFitA360dpPhoneAtFullSize() {
        val n = NoteBarLayout.buttons(link = true, share = true, memorize = true, play = true)
        val size = NoteBarLayout.buttonDp(narrow, n)
        assertEquals(48f, size, 0.001f)
        assertTrue(size * n <= narrow + 0.001f)
    }

    @Test fun neverBiggerThan48() = assertEquals(48f, NoteBarLayout.buttonDp(800f, 4), 0.001f)

    @Test fun shrinksEvenlyWhenTooNarrowSoNothingIsCutOff() {
        // Big display size: the row is only 300dp wide.
        val size = NoteBarLayout.buttonDp(300f, 7)
        assertEquals(300f / 7, size, 0.001f)
        assertTrue(size * 7 <= 300f + 0.001f)
    }

    @Test fun noButtonsIsSafe() {
        assertEquals(48f, NoteBarLayout.buttonDp(336f, 0), 0.001f)
        assertEquals(0f, NoteBarLayout.buttonDp(-5f, 3), 0.001f)
    }
}
