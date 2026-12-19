package app.obsi.core.player

import app.obsi.core.player.PowerRules.Mark
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PowerRulesTest {
    private fun at(plan: List<Pair<Mark, Long>>, m: Mark): Long? = plan.firstOrNull { it.first == m }?.second

    @Test fun marksForAKnownLength() {
        val plan = PowerRules.marks(posMs = 10_000, durMs = 600_000, loop = null, saveEveryMs = 45_000, aheadMs = 45_000, watched = false)
        assertEquals(55_000L, at(plan, Mark.SAVE))
        assertEquals(555_000L, at(plan, Mark.AHEAD))
        assertEquals(570_000L, at(plan, Mark.WATCHED))
        assertEquals(582_000L, at(plan, Mark.READ))
        assertNull(at(plan, Mark.LOOP_END))
    }

    @Test fun unknownLengthPlansOnlyTheSave() {
        val plan = PowerRules.marks(5_000, 0, null, 45_000, 45_000, false)
        assertEquals(listOf(Mark.SAVE to 50_000L), plan)
    }

    @Test fun noSavePastTheEnd() {
        // The end, a pause or the next one each save already.
        val plan = PowerRules.marks(590_000, 600_000, null, 45_000, 45_000, false)
        assertNull(at(plan, Mark.SAVE))
    }

    @Test fun watchedOnlyOnceAndOnlyForLongOnes() {
        assertNull(at(PowerRules.marks(0, 600_000, null, 45_000, 45_000, watched = true), Mark.WATCHED))
        assertNull(at(PowerRules.marks(0, 50_000, null, 45_000, 45_000, watched = false), Mark.WATCHED))
        // A short one still counts read-throughs and still finds the next one.
        assertEquals(48_500L, at(PowerRules.marks(0, 50_000, null, 45_000, 45_000, false), Mark.READ))
        assertEquals(5_000L, at(PowerRules.marks(0, 50_000, null, 45_000, 45_000, false), Mark.AHEAD))
    }

    @Test fun aheadOfAShortOneIsNeverBelowZero() {
        assertEquals(0L, at(PowerRules.marks(0, 20_000, null, 45_000, 45_000, false), Mark.AHEAD))
    }

    @Test fun loopEndIsPlannedAtTheEndOfThePart() {
        val plan = PowerRules.marks(12_000, 600_000, LoopRange(10.0, 20.5), 45_000, 45_000, false)
        assertEquals(20_500L, at(plan, Mark.LOOP_END))
    }

    @Test fun aPlaceAlreadyPassedRunsNow() {
        // Opened past the last 45 seconds: the next one is looked up at once.
        val plan = PowerRules.marks(580_000, 600_000, null, 45_000, 45_000, false)
        assertTrue(PowerRules.dueNow(at(plan, Mark.AHEAD)!!, 580_000))
        assertFalse(PowerRules.dueNow(at(plan, Mark.READ)!!, 580_000))
        assertTrue(PowerRules.dueNow(1_000, 1_000))
    }

    @Test fun neverTicksWithTheScreenOffOrWhilePaused() {
        assertEquals(0L, PowerRules.tickMs(screenOn = false, playing = true, fine = true))
        assertEquals(0L, PowerRules.tickMs(screenOn = true, playing = false, fine = true))
        assertEquals(PowerRules.COARSE_TICK_MS, PowerRules.tickMs(true, true, fine = false))
        assertEquals(PowerRules.FINE_TICK_MS, PowerRules.tickMs(true, true, fine = true))
    }

    @Test fun idleStopOnlyWhenPausedUnseenAndLoaded() {
        assertTrue(PowerRules.idleStopArmed(playWhenReady = false, seen = false, loaded = true, alreadyStopped = false))
        assertFalse(PowerRules.idleStopArmed(playWhenReady = true, seen = false, loaded = true, alreadyStopped = false))
        assertFalse(PowerRules.idleStopArmed(playWhenReady = false, seen = true, loaded = true, alreadyStopped = false))
        assertFalse(PowerRules.idleStopArmed(playWhenReady = false, seen = false, loaded = false, alreadyStopped = false))
        assertFalse(PowerRules.idleStopArmed(playWhenReady = false, seen = false, loaded = true, alreadyStopped = true))
    }

    @Test fun lockScreenOpensOnlyWhenTheScreenComesOnLockedAndPlaying() {
        assertTrue(PowerRules.shouldShowLockScreen(screenOn = true, locked = true, playing = true, enabled = true))
        // Screen off: never. This is what lit the screen again and again.
        assertFalse(PowerRules.shouldShowLockScreen(screenOn = false, locked = true, playing = true, enabled = true))
        assertFalse(PowerRules.shouldShowLockScreen(screenOn = true, locked = false, playing = true, enabled = true))
        assertFalse(PowerRules.shouldShowLockScreen(screenOn = true, locked = true, playing = false, enabled = true))
        assertFalse(PowerRules.shouldShowLockScreen(screenOn = true, locked = true, playing = true, enabled = false))
    }

    @Test fun lockButtonOnTheNotificationOnlyWithoutTheLockScreen() {
        assertTrue(PowerRules.notificationLockButton(phoneLocked = true, lockScreenOn = false))
        assertFalse(PowerRules.notificationLockButton(phoneLocked = true, lockScreenOn = true))
        assertFalse(PowerRules.notificationLockButton(phoneLocked = false, lockScreenOn = false))
    }

    @Test fun localCopiesNeedNoWifiLock() {
        assertTrue(PowerRules.localSource("saved", "https://x"))
        assertTrue(PowerRules.localSource("", "file:///data/a.m4a"))
        assertTrue(PowerRules.localSource("", "content://media/1"))
        assertFalse(PowerRules.localSource("piped", "https://x/a.m4a"))
    }
}
