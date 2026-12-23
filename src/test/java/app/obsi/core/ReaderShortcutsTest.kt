package app.obsi.core

import android.view.KeyEvent
import app.obsi.core.ui.PinchSize
import app.obsi.core.ui.ReaderKey
import app.obsi.core.ui.ReaderShortcuts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReaderShortcutsTest {
    private fun key(code: Int, shift: Boolean = false, ctrl: Boolean = false, alt: Boolean = false) =
        ReaderShortcuts.actionOf(code, shift, ctrl, alt)

    @Test fun spaceTurnsOnAndShiftSpaceTurnsBack() {
        assertEquals(ReaderKey.NextPage, key(KeyEvent.KEYCODE_SPACE))
        assertEquals(ReaderKey.PrevPage, key(KeyEvent.KEYCODE_SPACE, shift = true))
    }

    @Test fun jAndKTurnPagesLikeArrows() {
        assertEquals(ReaderKey.NextPage, key(KeyEvent.KEYCODE_J))
        assertEquals(ReaderKey.PrevPage, key(KeyEvent.KEYCODE_K))
        assertEquals(ReaderKey.NextPage, key(KeyEvent.KEYCODE_DPAD_DOWN))
        assertEquals(ReaderKey.PrevPage, key(KeyEvent.KEYCODE_PAGE_UP))
    }

    @Test fun questionMarkIsHelpAndSlashIsFind() {
        assertEquals(ReaderKey.Help, key(KeyEvent.KEYCODE_SLASH, shift = true))
        assertEquals(ReaderKey.Find, key(KeyEvent.KEYCODE_SLASH))
        assertEquals(ReaderKey.Find, key(KeyEvent.KEYCODE_F, ctrl = true))
    }

    @Test fun doneNeedsShiftSoAStrayDNeverLeaves() {
        assertNull(key(KeyEvent.KEYCODE_D))
        assertEquals(ReaderKey.Done, key(KeyEvent.KEYCODE_D, shift = true))
    }

    @Test fun altAndUnknownKeysAreLeftAlone() {
        assertNull(key(KeyEvent.KEYCODE_J, alt = true))
        assertNull(key(KeyEvent.KEYCODE_Z))
        assertNull(key(KeyEvent.KEYCODE_J, ctrl = true))
    }

    @Test fun gGoesToStartAndShiftGToEnd() {
        assertEquals(ReaderKey.Start, key(KeyEvent.KEYCODE_G))
        assertEquals(ReaderKey.End, key(KeyEvent.KEYCODE_G, shift = true))
    }

    @Test fun everyActionHasAKey() {
        // No action is left without a key that reaches it.
        val reached = (0..300).flatMap { c -> listOf(false, true).flatMap { sh -> listOf(false, true).mapNotNull { ct -> key(c, sh, ct) } } }.toSet()
        assertEquals(ReaderKey.entries.toSet(), reached)
    }

    @Test fun helpNamesTheMainKeys() {
        val said = ReaderShortcuts.help.map { it.second }
        listOf("Next page", "Page back", "Next chapter", "Chapter back", "Find", "Contents", "Text size", "These shortcuts")
            .forEach { assertEquals(it, true, it in said) }
    }

    @Test fun pinchSizesAreWholeStepsInRange() {
        assertEquals(20f, PinchSize.sizeFor(18f, 1.1f))
        assertEquals(PinchSize.MAX, PinchSize.sizeFor(18f, 5f))
        assertEquals(PinchSize.MIN, PinchSize.sizeFor(18f, 0.2f))
        assertEquals(18f, PinchSize.sizeFor(18f, Float.NaN))
        assertEquals(18f, PinchSize.sizeFor(18f, 0f))
    }

    @Test fun stepStopsAtTheEnds() {
        assertEquals(19f, PinchSize.step(18f, bigger = true))
        assertEquals(17f, PinchSize.step(18f, bigger = false))
        assertEquals(PinchSize.MAX, PinchSize.step(PinchSize.MAX, bigger = true))
        assertEquals(PinchSize.MIN, PinchSize.step(PinchSize.MIN, bigger = false))
    }
}
