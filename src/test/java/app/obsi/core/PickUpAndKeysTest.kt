package app.obsi.core

import android.view.KeyEvent
import app.obsi.core.player.PickUp
import app.obsi.core.player.SleepShake
import app.obsi.core.ui.MediaKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PickUpAndKeysTest {
    private val min = 60_000L
    private val day = 24 * 60 * min

    @Test fun aShortPauseGoesOnExactly() {
        assertEquals(0.0, PickUp.rewindSec(9 * min), 0.0)
        assertEquals(120.0, PickUp.startSec(120.0, 1_000L, 1_000L + 5 * min), 0.0)
    }

    @Test fun longerAwayGoesBackFurther() {
        assertEquals(3.0, PickUp.rewindSec(20 * min), 0.0)
        assertEquals(8.0, PickUp.rewindSec(5 * 60 * min), 0.0)
        assertEquals(15.0, PickUp.rewindSec(3 * day), 0.0)
        assertEquals(30.0, PickUp.rewindSec(30 * day), 0.0)
        assertEquals(90.0, PickUp.startSec(120.0, 1L, 1L + 30 * day), 0.0)
    }

    @Test fun theStartAndNeverHeardStayPut() {
        assertEquals(15.0, PickUp.startSec(15.0, 1L, 1L + 30 * day), 0.0)
        assertEquals(500.0, PickUp.startSec(500.0, 0L, 30 * day), 0.0)
        // A clock that went backwards changes nothing.
        assertEquals(500.0, PickUp.startSec(500.0, 10 * day, day), 0.0)
        // Never before the start.
        assertEquals(0.0, PickUp.startSec(25.0, 1L, 1L + 30 * day), 0.0)
    }

    @Test fun oneGoingBackPerPause() {
        val pausedAt = 1_000L
        // Reopened after the pause, with a start that already went back: the player does not go back again.
        assertTrue(PickUp.alreadyRewound("l1", pausedAt + 20 * min, "l1", pausedAt))
        // A start from before this pause, another lesson, or no pause known: the player goes back as usual.
        assertFalse(PickUp.alreadyRewound("l1", pausedAt - 1, "l1", pausedAt))
        assertFalse(PickUp.alreadyRewound("l2", pausedAt + 20 * min, "l1", pausedAt))
        assertFalse(PickUp.alreadyRewound("l1", pausedAt + 20 * min, "l1", 0L))
        assertFalse(PickUp.alreadyRewound(null, pausedAt + 20 * min, null, pausedAt))
        // The start with an id still goes back the same.
        assertEquals(90.0, PickUp.startSec(120.0, 1L, 1L + 30 * day, "l1"), 0.0)
    }

    @Test fun theFadeIsFullUntilItsLastSeconds() {
        assertEquals(1f, SleepShake.fadeVolume(60_000L), 0f)
        assertEquals(1f, SleepShake.fadeVolume(SleepShake.FADE_MS), 0f)
        assertEquals(0.25f, SleepShake.fadeVolume(SleepShake.FADE_MS / 2), 0.001f)
        assertEquals(0f, SleepShake.fadeVolume(0L), 0f)
        assertEquals(0f, SleepShake.fadeVolume(-5L), 0f)
    }

    @Test fun ranOutOnlyAtItsTime() {
        assertTrue(SleepShake.ranOut(10_000L, 10_000L))
        assertTrue(SleepShake.ranOut(10_000L, 9_000L))
        assertFalse(SleepShake.ranOut(10_000L, 2_000L))
        assertFalse(SleepShake.ranOut(0L, 2_000L))
    }

    @Test fun keysMatchTheBigVideoSites() {
        assertEquals(MediaKeys.Action.Toggle, MediaKeys.actionFor(KeyEvent.KEYCODE_SPACE, false))
        assertEquals(MediaKeys.Action.Toggle, MediaKeys.actionFor(KeyEvent.KEYCODE_K, false))
        assertEquals(MediaKeys.Action.Skip(-10.0), MediaKeys.actionFor(KeyEvent.KEYCODE_J, false))
        assertEquals(MediaKeys.Action.Skip(5.0), MediaKeys.actionFor(KeyEvent.KEYCODE_DPAD_RIGHT, false))
        assertEquals(MediaKeys.Action.Speed(true), MediaKeys.actionFor(KeyEvent.KEYCODE_PERIOD, true))
        assertNull(MediaKeys.actionFor(KeyEvent.KEYCODE_PERIOD, false))
        assertEquals(MediaKeys.Action.Next, MediaKeys.actionFor(KeyEvent.KEYCODE_N, true))
        assertNull(MediaKeys.actionFor(KeyEvent.KEYCODE_N, false))
        assertEquals(MediaKeys.Action.Jump(0.3), MediaKeys.actionFor(KeyEvent.KEYCODE_3, false))
        assertEquals(MediaKeys.Action.Help, MediaKeys.actionFor(KeyEvent.KEYCODE_SLASH, true))
        // Ctrl+K and friends are the phone's.
        assertNull(MediaKeys.actionFor(KeyEvent.KEYCODE_K, false, ctrlAltMeta = true))
        assertNull(MediaKeys.actionFor(KeyEvent.KEYCODE_A, false))
    }

    @Test fun speedStepsSnapToTheNextStep() {
        assertEquals(1.25f, MediaKeys.stepSpeed(1f, true), 0f)
        assertEquals(0.75f, MediaKeys.stepSpeed(1f, false), 0f)
        assertEquals(1.5f, MediaKeys.stepSpeed(1.3f, true), 0f)
        assertEquals(1.25f, MediaKeys.stepSpeed(1.3f, false), 0f)
        assertEquals(3f, MediaKeys.stepSpeed(3f, true), 0f)
        assertEquals(0.5f, MediaKeys.stepSpeed(0.5f, false), 0f)
    }
}
