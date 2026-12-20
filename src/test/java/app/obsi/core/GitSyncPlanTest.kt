package app.obsi.core

import app.obsi.core.obsidian.GitSyncPlan
import app.obsi.core.obsidian.GitSyncPlan.Push
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitSyncPlanTest {
    private val min = 60_000L
    private val t0 = 1_800_000_000_000L

    @Test fun pullIsDueAfterTheIdleGapOrNever() {
        assertTrue(GitSyncPlan.pullDue(0L, t0))
        assertTrue(GitSyncPlan.pullDue(t0 - 10 * min, t0))
        assertFalse(GitSyncPlan.pullDue(t0 - 9 * min, t0))
        assertFalse(GitSyncPlan.pullDue(t0, t0))
        // A clock set back counts as due, so a wrong clock never stops pulls for good.
        assertTrue(GitSyncPlan.pullDue(t0 + 5 * min, t0))
    }

    @Test fun nothingToPushWithoutAWrite() {
        assertEquals(Push.None, GitSyncPlan.push(0L, 0L, t0))
        assertEquals(Push.None, GitSyncPlan.push(0L, t0 - min, t0, leaving = true))
    }

    @Test fun aRequestAfterTheLastWriteCoversIt() {
        // Another Obsi app asked after our write: GitSync commits every change in the folder, so ours goes too.
        assertEquals(Push.None, GitSyncPlan.push(t0 - 40_000L, t0 - 5_000L, t0))
        assertEquals(Push.None, GitSyncPlan.push(t0 - 40_000L, t0 - 5_000L, t0, leaving = true))
    }

    @Test fun waitsForQuietThenSendsOnce() {
        val w = t0 - 10_000L
        assertEquals(Push.Wait(15_000L), GitSyncPlan.push(w, 0L, t0))
        assertEquals(Push.Send, GitSyncPlan.push(w, 0L, w + GitSyncPlan.QUIET_MS))
        // A request older than the write does not cover it.
        assertEquals(Push.Send, GitSyncPlan.push(w, w - 1, w + 60_000L))
        // Once sent, the same write needs nothing more.
        val sentAt = w + GitSyncPlan.QUIET_MS
        assertEquals(Push.None, GitSyncPlan.push(w, sentAt, sentAt + 1))
    }

    @Test fun aNewerWriteByAnyAppPutsTheWaitBack() {
        // ObsiTime wrote 30 s ago, ObsiTube 3 s ago: the newest write counts, so one request goes out for both.
        val newest = GitSyncPlan.newest(t0 - 30_000L, t0 - 3_000L)
        assertEquals(Push.Wait(22_000L), GitSyncPlan.push(newest, 0L, t0))
    }

    @Test fun leavingSendsWithoutWaiting() {
        assertEquals(Push.Send, GitSyncPlan.push(t0 - 1_000L, 0L, t0, leaving = true))
    }

    @Test fun aClockSetBackWaitsTheFullQuiet() {
        assertEquals(Push.Wait(GitSyncPlan.QUIET_MS), GitSyncPlan.push(t0 + 5 * min, 0L, t0))
    }

    @Test fun pullIsDoneWhenAFetchLandsAndTheLockIsGone() {
        val asked = t0
        assertFalse(GitSyncPlan.pullDone(asked, 0L, false, 500L))
        assertFalse(GitSyncPlan.pullDone(asked, asked - 60_000L, false, 500L))
        assertFalse(GitSyncPlan.pullDone(asked, asked + 2_000L, true, 2_500L))
        assertTrue(GitSyncPlan.pullDone(asked, asked + 2_000L, false, 2_500L))
        // A coarse storage clock: a fetch in the same second counts.
        assertTrue(GitSyncPlan.pullDone(asked, asked - 800L, false, 300L))
    }

    @Test fun pullWaitIsBounded() {
        assertTrue(GitSyncPlan.pullDone(t0, 0L, true, GitSyncPlan.WAIT_MS))
        assertTrue(GitSyncPlan.WAIT_MS < 10_000L)
    }

    @Test fun onFollowsTheSettingAndWhatIsThere() {
        assertTrue(GitSyncPlan.on("", installed = true, vaultIsRepo = true))
        assertFalse(GitSyncPlan.on("", installed = true, vaultIsRepo = false))
        assertFalse(GitSyncPlan.on("", installed = false, vaultIsRepo = true))
        assertTrue(GitSyncPlan.on("on", installed = true, vaultIsRepo = false))
        assertFalse(GitSyncPlan.on("on", installed = false, vaultIsRepo = true))
        assertFalse(GitSyncPlan.on("off", installed = true, vaultIsRepo = true))
    }

    @Test fun aFetchAfterTheRequestMeansGitSyncAnswered() {
        assertTrue(GitSyncPlan.answered(t0, t0 + 4_000L))
        assertTrue(GitSyncPlan.answered(t0, t0 - 500L)) // same second on coarse storage clocks
        assertFalse(GitSyncPlan.answered(t0, t0 - 60_000L)) // the fetch before: GitSync never started
        assertFalse(GitSyncPlan.answered(t0, 0L))
    }

    @Test fun theRowSaysWhatHappened() {
        assertEquals("Last sync request 2 min ago", GitSyncPlan.status(true, true, t0 - 2 * min, null, t0))
        assertEquals("Last sync request just now", GitSyncPlan.status(true, true, t0 - 10_000L, null, t0))
        assertEquals("GitSync is not installed.", GitSyncPlan.status(true, true, t0, "GitSync is not installed.", t0))
        assertEquals("Your vault folder is not a git repo.", GitSyncPlan.status(false, false, 0L, null, t0))
        assertEquals("3 h ago", GitSyncPlan.ago(3 * 60 * min))
        assertEquals("2 days ago", GitSyncPlan.ago(50 * 60 * min))
    }
}
