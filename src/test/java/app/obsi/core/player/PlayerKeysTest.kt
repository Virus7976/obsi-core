package app.obsi.core.player

import android.view.KeyEvent
import app.obsi.core.player.PlayerKeys.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayerKeysTest {
    private fun d(code: Int, shift: Boolean = false, ctrl: Boolean = false, typing: Boolean = false, repeat: Int = 0) =
        PlayerKeys.decide(code, shift, ctrl, false, typing, repeat)?.action

    @Test fun youTubesKeys() {
        assertEquals(Action.PLAY_PAUSE, d(KeyEvent.KEYCODE_SPACE))
        assertEquals(Action.PLAY_PAUSE, d(KeyEvent.KEYCODE_K))
        assertEquals(Action.BACK_10, d(KeyEvent.KEYCODE_J))
        assertEquals(Action.FORWARD_10, d(KeyEvent.KEYCODE_L))
        assertEquals(Action.BACK_5, d(KeyEvent.KEYCODE_DPAD_LEFT))
        assertEquals(Action.NEXT_CHAPTER, d(KeyEvent.KEYCODE_DPAD_RIGHT, shift = true))
        assertEquals(Action.FASTER, d(KeyEvent.KEYCODE_PERIOD, shift = true))
        assertEquals(Action.BACK_TO_NOW, d(KeyEvent.KEYCODE_PERIOD))
        assertEquals(Action.SHOW_KEYS, d(KeyEvent.KEYCODE_SLASH, shift = true))
        assertEquals(Action.FIND, d(KeyEvent.KEYCODE_F, ctrl = true))
        assertEquals(Action.FULL_SCREEN, d(KeyEvent.KEYCODE_F))
        assertEquals(3, PlayerKeys.decide(KeyEvent.KEYCODE_3, false, false, false, false)?.tenth)
    }

    @Test fun shiftPAndShiftNStepThroughTheQueue() {
        assertEquals(Action.PREVIOUS_VIDEO, d(KeyEvent.KEYCODE_P, shift = true))
        assertEquals(Action.NEXT_VIDEO, d(KeyEvent.KEYCODE_N, shift = true))
        assertNull(d(KeyEvent.KEYCODE_P))
        // Held, it steps once, not through the whole queue.
        assertNull(d(KeyEvent.KEYCODE_P, shift = true, repeat = 1))
    }

    @Test fun typingLetsEverythingThroughButEscape() {
        assertNull(d(KeyEvent.KEYCODE_SPACE, typing = true))
        assertNull(d(KeyEvent.KEYCODE_J, typing = true))
        assertEquals(Action.ESCAPE, d(KeyEvent.KEYCODE_ESCAPE, typing = true))
    }

    @Test fun onlySeeksRepeatWhileHeld() {
        assertEquals(Action.FORWARD_5, d(KeyEvent.KEYCODE_DPAD_RIGHT, repeat = 3))
        assertNull(d(KeyEvent.KEYCODE_SPACE, repeat = 1))
        assertNull(d(KeyEvent.KEYCODE_H, repeat = 2))
    }

    @Test fun otherCtrlKeysAreNotOurs() {
        assertNull(d(KeyEvent.KEYCODE_C, ctrl = true))
        assertNull(d(KeyEvent.KEYCODE_K, ctrl = true))
    }

    @Test fun speedSteps() {
        assertEquals(1.25f, PlayerKeys.stepSpeed(1f, true))
        assertEquals(0.75f, PlayerKeys.stepSpeed(1f, false))
        assertEquals(3f, PlayerKeys.stepSpeed(3f, true))
        assertEquals(0.25f, PlayerKeys.stepSpeed(0.25f, false))
        assertEquals(1.5f, PlayerKeys.stepSpeed(1.3f, true))
        assertEquals(1.25f, PlayerKeys.stepSpeed(1.3f, false))
    }

    @Test fun tenths() {
        assertEquals(30.0, PlayerKeys.tenthAt(3, 100.0), 0.0)
        assertEquals(0.0, PlayerKeys.tenthAt(5, 0.0), 0.0)
    }
}
