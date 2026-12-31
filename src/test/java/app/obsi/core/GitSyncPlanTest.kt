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

    @Test fun theRowSaysWhenItLastSyncedAndWhetherItWorked() {
        // FETCH_HEAD is the truth: every GitSync sync starts with a fetch.
        assertEquals("Synced 2 min ago", GitSyncPlan.status(true, true, t0 - 3 * min, t0 - 2 * min, null, t0))
        assertEquals("Synced just now", GitSyncPlan.status(true, true, t0 - 50_000L, t0 - 40_000L, null, t0))
        // Asked a moment ago, no fetch yet.
        assertEquals("Syncing…", GitSyncPlan.status(true, true, t0 - 5_000L, t0 - 60 * min, null, t0))
        // Asked long ago and the repo cannot be read: the request time is all there is.
        assertEquals("Last sync request 2 min ago", GitSyncPlan.status(true, true, t0 - 2 * min, 0L, null, t0))
        assertEquals("GitSync is not installed.", GitSyncPlan.status(true, true, t0, t0, "GitSync is not installed.", t0))
        assertEquals(GitSyncPlan.NO_ANSWER, GitSyncPlan.status(true, true, t0 - min, 0L, GitSyncPlan.NO_ANSWER, t0))
        assertEquals("Your vault folder is not a git repo.", GitSyncPlan.status(false, false, 0L, 0L, null, t0))
        assertEquals("3 h ago", GitSyncPlan.ago(3 * 60 * min))
        assertEquals("2 days ago", GitSyncPlan.ago(50 * 60 * min))
    }

    @Test fun theShortLineForTheTimeLog() {
        assertEquals("Not synced", GitSyncPlan.shortLine(true, t0 - min, t0 - 2 * min, t0))
        assertEquals("Syncing…", GitSyncPlan.shortLine(false, t0 - 2_000L, t0 - 10 * min, t0))
        assertEquals("Synced 4 min ago", GitSyncPlan.shortLine(false, t0 - 5 * min, t0 - 4 * min, t0))
        assertEquals(null, GitSyncPlan.shortLine(false, 0L, 0L, t0))
    }

    @Test fun pendingEndsWithAFetchOrTheAnswerTime() {
        assertTrue(GitSyncPlan.pending(t0 - 1_000L, 0L, t0))
        assertFalse(GitSyncPlan.pending(t0 - 1_000L, t0, t0))
        assertFalse(GitSyncPlan.pending(t0 - GitSyncPlan.ANSWER_MS, 0L, t0))
        assertFalse(GitSyncPlan.pending(0L, 0L, t0))
    }

    @Test fun aLaterFetchClearsDidNotAnswer() {
        // Jake opened GitSync by hand and it synced everything: the red line goes.
        assertTrue(GitSyncPlan.problemCleared(GitSyncPlan.NO_ANSWER, t0 - 5 * min, t0 - min))
        assertFalse(GitSyncPlan.problemCleared(GitSyncPlan.NO_ANSWER, t0 - 5 * min, t0 - 10 * min))
        // Other problems stay until fixed: a fetch does not install GitSync.
        assertFalse(GitSyncPlan.problemCleared("GitSync is not installed.", t0 - 5 * min, t0 - min))
        assertFalse(GitSyncPlan.problemCleared(null, t0 - 5 * min, t0 - min))
    }

    @Test fun aRequestEndsSyncedOrNotAnswered() {
        val asked = t0
        assertEquals(GitSyncPlan.Answer.Waiting, GitSyncPlan.answer(asked, 0L, false, 3_000L))
        assertEquals(GitSyncPlan.Answer.Synced, GitSyncPlan.answer(asked, asked + 2_000L, false, 3_000L))
        // Fetched but still pushing: wait for the lock to go, up to the answer time.
        assertEquals(GitSyncPlan.Answer.Waiting, GitSyncPlan.answer(asked, asked + 2_000L, true, 3_000L))
        assertEquals(GitSyncPlan.Answer.Synced, GitSyncPlan.answer(asked, asked + 2_000L, true, GitSyncPlan.ANSWER_MS))
        // No fetch at all by the answer time: GitSync never started.
        assertEquals(GitSyncPlan.Answer.NoAnswer, GitSyncPlan.answer(asked, asked - 60_000L, false, GitSyncPlan.ANSWER_MS))
    }

    @Test fun theNotificationFollowsTheAnswerAndCanBeTurnedOff() {
        assertEquals(GitSyncPlan.Notice.Syncing, GitSyncPlan.notice(true, GitSyncPlan.Answer.Waiting))
        assertEquals(GitSyncPlan.Notice.Synced, GitSyncPlan.notice(true, GitSyncPlan.Answer.Synced))
        assertEquals(GitSyncPlan.Notice.NotSynced, GitSyncPlan.notice(true, GitSyncPlan.Answer.NoAnswer))
        GitSyncPlan.Answer.entries.forEach { assertEquals(null, GitSyncPlan.notice(false, it)) }
        assertEquals("Not synced. Tap to sync", GitSyncPlan.Notice.NotSynced.text)
        // "Syncing…" never outlives the check by much, and "Synced" goes quickly.
        assertTrue(GitSyncPlan.SYNCING_TIMEOUT_MS > GitSyncPlan.ANSWER_MS)
        assertTrue(GitSyncPlan.SYNCED_TIMEOUT_MS <= 5_000L)
    }

    @Test fun rightAwayPushesSoonAfterSaving() {
        // Start a timer, lock the phone: the push should not wait 25 s for an alarm Doze may hold.
        val right = GitSyncPlan.PUSH_DELAYS.first()
        assertEquals("Right away", right.second)
        val quiet = GitSyncPlan.quietMs(right.first)
        assertTrue(quiet <= 5_000L)
        val w = t0 - quiet
        assertEquals(Push.Send, GitSyncPlan.push(w, 0L, t0, quietMs = quiet))
        assertEquals(Push.Wait(quiet - 1_000L), GitSyncPlan.push(t0 - 1_000L, 0L, t0, quietMs = quiet))
        // The default setting is Right away.
        assertEquals(right.first, app.obsi.core.data.AppSettings().syncPushDelay)
    }

    @Test fun pushDelayWordsAndBounds() {
        assertEquals("After 30 s", GitSyncPlan.pushDelayLabel(30))
        assertEquals("After 2 min", GitSyncPlan.pushDelayLabel(120))
        assertEquals("After 45 s", GitSyncPlan.pushDelayLabel(45))
        assertEquals(1_000L, GitSyncPlan.quietMs(0))
        assertEquals(600_000L, GitSyncPlan.quietMs(99_999))
    }

    @Test fun theSwitchesDecideWhichPushesRun() {
        assertTrue(GitSyncPlan.pushWanted(leaving = false, pushAfterSave = true, onLeave = false))
        assertFalse(GitSyncPlan.pushWanted(leaving = false, pushAfterSave = false, onLeave = true))
        assertTrue(GitSyncPlan.pushWanted(leaving = true, pushAfterSave = false, onLeave = true))
        assertFalse(GitSyncPlan.pushWanted(leaving = true, pushAfterSave = true, onLeave = false))
    }

    @Test fun modeWords() {
        assertEquals("Automatic", GitSyncPlan.modeLabel(""))
        assertEquals("On", GitSyncPlan.modeLabel("on"))
        assertEquals("Off", GitSyncPlan.modeLabel("off"))
        assertEquals("Automatic", GitSyncPlan.modeLabel("weird"))
    }

    @Test fun newSyncSettingsDefaultOn() {
        val s = app.obsi.core.data.AppSettings()
        assertTrue(s.syncNotice && s.syncPullFirst && s.syncPushAfter && s.syncOnLeave && s.syncOnOpen)
    }

    // ---------- fewer false "Not synced" ----------

    @Test fun busyGitSyncGetsLonger() {
        val asked = 1_000_000L
        // Past the normal wait with no fetch: waiting still while GitSync was seen holding index.lock.
        assertEquals(GitSyncPlan.Answer.Waiting, GitSyncPlan.answer(asked, 0L, false, GitSyncPlan.ANSWER_MS + 5_000L, busy = true))
        assertEquals(GitSyncPlan.Answer.NoAnswer, GitSyncPlan.answer(asked, 0L, false, GitSyncPlan.ANSWER_MS + 5_000L, busy = false))
        assertEquals(GitSyncPlan.Answer.NoAnswer, GitSyncPlan.answer(asked, 0L, false, GitSyncPlan.BUSY_ANSWER_MS, busy = true))
        // A fetch that lands in the long wait counts.
        assertEquals(GitSyncPlan.Answer.Synced, GitSyncPlan.answer(asked, asked + 90_000L, false, 100_000L, busy = true))
    }

    @Test fun firstMissRetriesQuietly() {
        val now = 10_000_000L
        assertEquals(GitSyncPlan.Missed.Retry, GitSyncPlan.missed(retried = false, fetchHeadAt = 0L, now = now))
        assertEquals(GitSyncPlan.Missed.Retry, GitSyncPlan.missed(retried = false, fetchHeadAt = now - 5 * 3_600_000L, now = now))
    }

    @Test fun secondMissNotifiesOnlyWhenStale() {
        val now = 10_000_000L
        assertEquals(GitSyncPlan.Missed.Quiet, GitSyncPlan.missed(true, now - 5 * 60_000L, now))
        assertEquals(GitSyncPlan.Missed.Notify, GitSyncPlan.missed(true, now - GitSyncPlan.STALE_MS, now))
        assertEquals(GitSyncPlan.Missed.Notify, GitSyncPlan.missed(true, 0L, now)) // never synced: say so
        assertEquals(GitSyncPlan.Missed.Notify, GitSyncPlan.missed(true, now + 60_000L, now)) // clock set back
    }

    @Test fun syncingNoticeOutlivesTheLongWait() {
        assertTrue(GitSyncPlan.SYNCING_TIMEOUT_MS > GitSyncPlan.BUSY_ANSWER_MS)
    }

    @Test fun aSyncYouStartedAlwaysSaysItFailed() {
        assertTrue(GitSyncPlan.failNotice(manual = true, lastFailNoticeAt = t0 - min, now = t0))
        assertTrue(GitSyncPlan.failNotice(manual = true, lastFailNoticeAt = t0, now = t0))
    }

    @Test fun aBackgroundFailureShowsAtMostOncePerFewHours() {
        val h = 60 * min
        // Never told: tell.
        assertTrue(GitSyncPlan.failNotice(false, 0L, t0))
        // Ten unlocks in an hour with GitSync asleep: only the first one pops up.
        assertFalse(GitSyncPlan.failNotice(false, t0 - 10 * min, t0))
        assertFalse(GitSyncPlan.failNotice(false, t0 - 3 * h, t0))
        assertTrue(GitSyncPlan.failNotice(false, t0 - 4 * h, t0))
        assertTrue(GitSyncPlan.failNotice(false, t0 - GitSyncPlan.FAIL_GAP_MS, t0))
        // A clock set back never silences failures for good.
        assertTrue(GitSyncPlan.failNotice(false, t0 + h, t0))
    }

    @Test fun backgroundSyncsShowNoSyncingOrSynced() {
        // The words exist only for a sync you started: request() posts Waiting and Synced only when manual,
        // and the notice is off entirely with the setting off.
        assertEquals(null, GitSyncPlan.notice(false, GitSyncPlan.Answer.Synced))
        assertEquals(null, GitSyncPlan.notice(false, GitSyncPlan.Answer.NoAnswer))
        assertEquals(GitSyncPlan.Notice.NotSynced, GitSyncPlan.notice(true, GitSyncPlan.Answer.NoAnswer))
    }
}
