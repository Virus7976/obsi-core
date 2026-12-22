package app.obsi.core

import app.obsi.core.obsidian.GitSyncPlan
import app.obsi.core.obsidian.GitSyncPlan.Answer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** One sync notice across the Obsi apps, and the "asleep" words. */
class GitSyncNoticeTest {
    private val t0 = 1_800_000_000_000L

    @Test fun aNewSyncingAlwaysTellsTheOthers() {
        // Even when this app told them a moment ago for an older request.
        assertTrue(GitSyncPlan.tellOthers(Answer.Waiting, posted = true, requestedAt = t0, toldOthersFor = t0 - 5_000L, toldAt = 0L))
        assertTrue(GitSyncPlan.tellOthers(Answer.Waiting, posted = true, requestedAt = t0, toldOthersFor = 0L, toldAt = t0 - 1L))
    }

    @Test fun nothingPostedTellsNobodyUnlessSynced() {
        // A notice this app did not show must not take away another app's.
        assertFalse(GitSyncPlan.tellOthers(Answer.Waiting, posted = false, requestedAt = t0, toldOthersFor = 0L, toldAt = 0L))
        assertFalse(GitSyncPlan.tellOthers(Answer.NoAnswer, posted = false, requestedAt = t0, toldOthersFor = 0L, toldAt = 0L))
        // Synced with notices off here: another app's "Not synced" is over all the same.
        assertTrue(GitSyncPlan.tellOthers(Answer.Synced, posted = false, requestedAt = t0, toldOthersFor = 0L, toldAt = 0L))
    }

    @Test fun anAnswerDoesNotTellTwiceForOneRequest() {
        // "Syncing…" told them, nobody posted since: the answer just replaces this app's own notice.
        assertFalse(GitSyncPlan.tellOthers(Answer.Synced, posted = true, requestedAt = t0, toldOthersFor = t0, toldAt = 0L))
        assertFalse(GitSyncPlan.tellOthers(Answer.NoAnswer, posted = true, requestedAt = t0, toldOthersFor = t0, toldAt = t0 - 1L))
    }

    @Test fun anAnswerTellsAgainWhenAnotherAppPostedSince() {
        assertTrue(GitSyncPlan.tellOthers(Answer.Synced, posted = true, requestedAt = t0, toldOthersFor = t0, toldAt = t0 + 3_000L))
        assertTrue(GitSyncPlan.tellOthers(Answer.Synced, posted = true, requestedAt = t0, toldOthersFor = t0, toldAt = t0))
    }

    @Test fun anAnswerTellsWhenSyncingWasNotShown() {
        // Notices were off or could not post at the request: the others were never told.
        assertTrue(GitSyncPlan.tellOthers(Answer.Synced, posted = true, requestedAt = t0, toldOthersFor = t0 - 60_000L, toldAt = 0L))
        assertTrue(GitSyncPlan.tellOthers(Answer.NoAnswer, posted = true, requestedAt = t0, toldOthersFor = 0L, toldAt = 0L))
    }

    @Test fun aFailedStartWithNoRequestTellsWhenPosted() {
        assertTrue(GitSyncPlan.tellOthers(Answer.NoAnswer, posted = true, requestedAt = 0L, toldOthersFor = 0L, toldAt = 0L))
    }

    @Test fun aNewerRequestElsewhereHidesThisOnesNotSynced() {
        // Another app took the notice over after this request: its request covers this one.
        assertFalse(GitSyncPlan.showAfterTold(Answer.NoAnswer, requestedAt = t0, toldAt = t0 + 2_000L))
        // Told before this request: an old message, this request shows its own answer.
        assertTrue(GitSyncPlan.showAfterTold(Answer.NoAnswer, requestedAt = t0, toldAt = t0 - 2_000L))
        assertTrue(GitSyncPlan.showAfterTold(Answer.NoAnswer, requestedAt = t0, toldAt = 0L))
        // Synced always shows: a "Not synced" posted elsewhere must not outlive a sync that went.
        assertTrue(GitSyncPlan.showAfterTold(Answer.Synced, requestedAt = t0, toldAt = t0 + 2_000L))
    }

    @Test fun notSyncedPointsAtTheBatteryFixWhenAsleep() {
        val (title, text) = GitSyncPlan.notSyncedLines(asleep = true)
        assertEquals("GitSync is asleep. Tap to sync", title)
        assertTrue(text.contains("Unrestricted"))
        assertEquals(GitSyncPlan.Notice.NotSynced.text to "GitSync has not synced for a while.", GitSyncPlan.notSyncedLines(asleep = false))
    }

    @Test fun theCancelMethodIsItsOwn() {
        // The share door's call() also takes "review" and the Review count; the names must not meet.
        assertFalse(GitSyncPlan.CANCEL_METHOD == OthersDue.METHOD)
        assertFalse(GitSyncPlan.CANCEL_METHOD == "review")
    }
}
