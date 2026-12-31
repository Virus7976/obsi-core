package app.obsi.core.obsidian

import app.obsi.core.ObsiApp
import app.obsi.core.data.AppSettings
import app.obsi.core.obsidian.SyncPlan.Priority
import app.obsi.core.obsidian.SyncPlan.Trigger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncPlanTest {
    private val s = AppSettings()
    private val now = 1_000_000_000L

    @Test fun defaultsAreTimeHighOthersNormal() {
        assertEquals(Priority.High, SyncPlan.priority(s, ObsiApp.Time))
        assertEquals(Priority.Normal, SyncPlan.priority(s, ObsiApp.Read))
        assertEquals(Priority.Normal, SyncPlan.priority(s, ObsiApp.Tube))
        assertTrue(s.syncOnUnlock); assertTrue(s.syncOnOpen); assertEquals(15, s.syncEveryMin)
    }

    @Test fun choiceSticksAndUnknownFallsBack() {
        val t = SyncPlan.withPriority(s, ObsiApp.Read, Priority.High)
        assertEquals(Priority.High, SyncPlan.priority(t, ObsiApp.Read))
        assertEquals(Priority.Off, SyncPlan.priority(SyncPlan.withPriority(t, ObsiApp.Time, Priority.Off), ObsiApp.Time))
        assertEquals(Priority.Normal, SyncPlan.priority(s.copy(syncPriority = mapOf("Learn" to "bogus")), ObsiApp.Learn))
    }

    @Test fun onlyHighListensAndTicks() {
        assertTrue(SyncPlan.allowed(Trigger.Unlock, Priority.High, s))
        assertFalse(SyncPlan.allowed(Trigger.Unlock, Priority.Normal, s))
        assertFalse(SyncPlan.allowed(Trigger.Tick, Priority.Normal, s))
        assertTrue(SyncPlan.allowed(Trigger.Open, Priority.Normal, s))
        assertFalse(SyncPlan.allowed(Trigger.Open, Priority.Off, s))
        assertTrue(SyncPlan.allowed(Trigger.Manual, Priority.Off, s))
        assertFalse(SyncPlan.allowed(Trigger.Unlock, Priority.High, s.copy(syncOnUnlock = false)))
        assertFalse(SyncPlan.allowed(Trigger.Open, Priority.High, s.copy(syncOnOpen = false)))
        assertFalse(SyncPlan.allowed(Trigger.Tick, Priority.High, s.copy(syncEveryMin = 0)))
    }

    @Test fun unlockThenOpenWithinAMinuteAsksOnce() {
        // Unlock asks (nothing asked before), then the open 20 s later does not.
        assertTrue(SyncPlan.shouldAsk(Trigger.Unlock, Priority.High, s, 0L, now))
        assertFalse(SyncPlan.shouldAsk(Trigger.Open, Priority.High, s, now, now + 20_000))
        // Another app opened 59 s after the ask: still covered. At 60 s: asks again.
        assertFalse(SyncPlan.shouldAsk(Trigger.Open, Priority.Normal, s, now, now + 59_999))
        assertTrue(SyncPlan.shouldAsk(Trigger.Open, Priority.Normal, s, now, now + SyncPlan.GAP_MS))
    }

    @Test fun manualIgnoresTheGapAndAClockSetBackAsks() {
        assertTrue(SyncPlan.shouldAsk(Trigger.Manual, Priority.Off, s, now, now + 1))
        assertTrue(SyncPlan.shouldAsk(Trigger.Unlock, Priority.High, s, now + 600_000, now))
        assertFalse(SyncPlan.shouldAsk(Trigger.Unlock, Priority.Normal, s, 0L, now))
    }

    @Test fun listenerAndTimerNeedGitSync() {
        assertTrue(SyncPlan.listenForUnlock(s, Priority.High, gitSyncOn = true))
        assertFalse(SyncPlan.listenForUnlock(s, Priority.High, gitSyncOn = false))
        assertFalse(SyncPlan.listenForUnlock(s, Priority.Normal, gitSyncOn = true))
        assertEquals(now + 15 * 60_000L, SyncPlan.nextTick(s, Priority.High, true, now))
        assertEquals(now + 5 * 60_000L, SyncPlan.nextTick(s.copy(syncEveryMin = 5), Priority.High, true, now))
        assertNull(SyncPlan.nextTick(s, Priority.High, false, now))
        assertNull(SyncPlan.nextTick(s, Priority.Normal, true, now))
        assertNull(SyncPlan.nextTick(s.copy(syncEveryMin = 0), Priority.High, true, now))
    }

    @Test fun tickOnlyWithTheScreenOnAndLabels() {
        assertTrue(SyncPlan.tickAsks(screenOn = true))
        assertFalse(SyncPlan.tickAsks(screenOn = false))
        assertEquals(listOf("Off", "5 min", "15 min", "30 min", "1 hour"), SyncPlan.EVERY.map(SyncPlan::everyLabel))
    }

    @Test fun aSwipedAwayUnlockNoticeNeverComesBack() {
        assertEquals(SyncPlan.Keeper.Service, SyncPlan.keeper(listen = true, hidden = false))
        // Swiped away: no service, so no notice on the next restart; the app still listens while it is alive.
        assertEquals(SyncPlan.Keeper.Quiet, SyncPlan.keeper(listen = true, hidden = true))
        assertEquals(SyncPlan.Keeper.None, SyncPlan.keeper(listen = false, hidden = true))
        assertEquals(SyncPlan.Keeper.None, SyncPlan.keeper(listen = false, hidden = false))
    }
}
