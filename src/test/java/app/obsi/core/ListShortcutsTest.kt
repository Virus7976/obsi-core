package app.obsi.core

import android.view.KeyEvent
import app.obsi.core.ui.ListKey
import app.obsi.core.ui.ListShortcuts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ListShortcutsTest {
    private fun key(code: Int, shift: Boolean = false, ctrl: Boolean = false, alt: Boolean = false) = ListShortcuts.actionOf(code, shift, ctrl, alt)

    @Test fun walkAndAct() {
        assertEquals(ListKey.Down, key(KeyEvent.KEYCODE_J))
        assertEquals(ListKey.Up, key(KeyEvent.KEYCODE_K))
        assertEquals(ListKey.Down, key(KeyEvent.KEYCODE_DPAD_DOWN))
        assertEquals(ListKey.Open, key(KeyEvent.KEYCODE_ENTER))
        assertEquals(ListKey.Save, key(KeyEvent.KEYCODE_S))
        assertEquals(ListKey.Hide, key(KeyEvent.KEYCODE_X))
        assertEquals(ListKey.Actions, key(KeyEvent.KEYCODE_M))
    }

    @Test fun searchAddHelpTabs() {
        assertEquals(ListKey.Search, key(KeyEvent.KEYCODE_SLASH))
        assertEquals(ListKey.Help, key(KeyEvent.KEYCODE_SLASH, shift = true))
        assertEquals(ListKey.Search, key(KeyEvent.KEYCODE_F, ctrl = true))
        assertEquals(ListKey.Add, key(KeyEvent.KEYCODE_N))
        assertEquals(ListKey.Refresh, key(KeyEvent.KEYCODE_R, ctrl = true))
        assertEquals(ListKey.Tab1, key(KeyEvent.KEYCODE_1))
        assertEquals(ListKey.Tab5, key(KeyEvent.KEYCODE_5))
        // Shift 1 is "!", not a tab.
        assertNull(key(KeyEvent.KEYCODE_1, shift = true))
    }

    @Test fun leavesOtherKeysAlone() {
        assertNull(key(KeyEvent.KEYCODE_Q))
        assertNull(key(KeyEvent.KEYCODE_S, alt = true))
        // Ctrl S is not Save: it is left to the system.
        assertNull(key(KeyEvent.KEYCODE_S, ctrl = true))
        // F alone is not search here: F is free for typing-like letters on a list.
        assertNull(key(KeyEvent.KEYCODE_F))
    }
}
