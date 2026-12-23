package app.obsi.core.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerRulesTest {
    @Test fun sleepDeadlineFromMinutes() {
        assertEquals(1_000L + 10 * 60_000L, PlayerRules.sleepDeadline(10, 1_000L))
        assertEquals(0L, PlayerRules.sleepDeadline(0, 1_000L))
        assertEquals(PlayerRules.SLEEP_AT_END.toLong(), PlayerRules.sleepDeadline(PlayerRules.SLEEP_AT_END, 1_000L))
    }

    @Test fun sleepTextSaysWhatIsLeft() {
        val now = 100_000L
        assertEquals("12:30 left", PlayerRules.sleepText(now + 750_000L, now))
        assertEquals("0:05 left", PlayerRules.sleepText(now + 5_000L, now))
        assertEquals("Off", PlayerRules.sleepText(0L, now))
        // A deadline already past reads as off, not as a negative time.
        assertEquals("Off", PlayerRules.sleepText(now - 1L, now))
        assertEquals("End of lesson", PlayerRules.sleepText(PlayerRules.SLEEP_AT_END.toLong(), now, "End of lesson"))
        assertEquals("End of video", sleepText(PlayerRules.SLEEP_AT_END.toLong(), now))
        assertEquals("End of lesson", sleepText(PlayerRules.SLEEP_AT_END.toLong(), now, "lesson"))
    }

    @Test fun speedText() {
        assertEquals("1x", PlayerRules.speedText(1f))
        assertEquals("1.5x", PlayerRules.speedText(1.5f))
        assertEquals("0.25x", PlayerRules.speedText(0.25f))
    }

    @Test fun loopRangeInEitherOrder() {
        assertEquals(LoopRange(10.0, 20.0), PlayerRules.loopRange(10.0, 20.0))
        assertEquals(LoopRange(10.0, 20.0), PlayerRules.loopRange(20.0, 10.0))
        assertEquals(LoopRange(0.0, 3.0), PlayerRules.loopRange(-2.0, 3.0))
    }

    @Test fun tooShortALoopIsRefused() {
        assertNull(PlayerRules.loopRange(10.0, 10.5))
        assertNull(PlayerRules.loopRange(10.0, 10.0))
    }

    @Test fun loopJumpsBackOnlyAtTheEnd() {
        val r = LoopRange(30.0, 45.0)
        assertNull(PlayerRules.loopJump(31.0, r))
        assertNull(PlayerRules.loopJump(44.9, r))
        assertEquals(30.0, PlayerRules.loopJump(45.0, r)!!, 0.0)
        assertEquals(30.0, PlayerRules.loopJump(50.0, r)!!, 0.0)
        // Before the part, it plays on into it.
        assertNull(PlayerRules.loopJump(5.0, r))
        assertNull(PlayerRules.loopJump(50.0, null))
    }

    @Test fun nothingWaitsBehindALoopOrATimerAtTheEnd() {
        assertTrue(PlayerRules.mayQueueAhead(looping = false, sleepAt = 0L))
        assertTrue(PlayerRules.mayQueueAhead(looping = false, sleepAt = 5_000_000L))
        assertFalse(PlayerRules.mayQueueAhead(looping = true, sleepAt = 0L))
        assertFalse(PlayerRules.mayQueueAhead(looping = false, sleepAt = PlayerRules.SLEEP_AT_END.toLong()))
    }

    @Test fun placeIsWrittenAtMostEvery45Seconds() {
        val every = PlayerHost.SAVE_EVERY_MS
        assertEquals(45_000L, every)
        assertFalse(PlayerRules.saveDue(44_999L, 0L, every))
        assertTrue(PlayerRules.saveDue(45_000L, 0L, every))
    }

    @Test fun oldLinksAreFoundButSavedFilesNeverGoOld() {
        val h = 60L * 60 * 1000
        assertFalse(PlayerRules.linkOld(1 * h, 0L, "android", 2 * h)) // never started
        assertFalse(PlayerRules.linkOld(3 * h, 2 * h, "android", 2 * h))
        assertTrue(PlayerRules.linkOld(5 * h, 2 * h, "android", 2 * h))
        assertFalse(PlayerRules.linkOld(50 * h, 2 * h, "saved", 2 * h))
    }

    @Test fun summaryNamesWhatIsOn() {
        val now = 0L
        assertEquals("", playbackSummary(1f, 0L, false, now = now))
        assertEquals("1.5x · End of lesson · Loop", playbackSummary(1.5f, PlayerRules.SLEEP_AT_END.toLong(), true, "lesson", now))
        assertEquals("1:00 left", playbackSummary(1f, 60_000L, false, now = now))
    }

    @Test fun summarySaysWhenQuietPartsAreSkipped() {
        assertEquals("Skip quiet", playbackSummary(1f, 0L, false, now = 0L, skipQuiet = true))
        assertEquals("2x · Skip quiet · Loop", playbackSummary(2f, 0L, true, now = 0L, skipQuiet = true))
    }

    @Test fun streamsKnowWhenTheyHaveAPicture() {
        assertFalse(Streams("a", null, "x").hasPicture)
        assertTrue(Streams("a", "v", "x").hasPicture)
        assertTrue(Streams("a", null, "x", pictureUrl = "p").hasPicture)
    }

    @Test fun nextSpeedStepsThroughTheCycle() {
        val cycle = listOf(1f, 1.25f, 1.5f, 1.75f, 2f, 0.75f)
        assertEquals(1.25f, PlayerRules.nextSpeed(1f, cycle))
        assertEquals(0.75f, PlayerRules.nextSpeed(2f, cycle))
        assertEquals(1f, PlayerRules.nextSpeed(0.75f, cycle))
    }

    @Test fun nextSpeedFromASpeedNotInTheCycleGoesToTheNextLarger() {
        val cycle = listOf(1f, 1.25f, 1.5f, 1.75f, 2f, 0.75f)
        assertEquals(0.75f, PlayerRules.nextSpeed(0.5f, cycle))
        assertEquals(0.75f, PlayerRules.nextSpeed(0.25f, cycle))
        assertEquals(1f, PlayerRules.nextSpeed(0.9f, cycle))
        // Past the largest: back to the first.
        assertEquals(1f, PlayerRules.nextSpeed(2.5f, cycle))
        assertEquals(1f, PlayerRules.nextSpeed(3f, cycle))
    }

    @Test fun heldSkipGoesByChapter() {
        val ch = listOf(0.0, 60.0, 120.0)
        // Forward: the next chapter's start.
        assertEquals(60.0, PlayerRules.chapterJump(10.0, ch, 1), 0.0)
        assertEquals(120.0, PlayerRules.chapterJump(60.0, ch, 1), 0.0)
        // Back: this chapter's start, or the one before when just past a start.
        assertEquals(60.0, PlayerRules.chapterJump(90.0, ch, -1), 0.0)
        assertEquals(0.0, PlayerRules.chapterJump(61.0, ch, -1), 0.0)
        assertEquals(0.0, PlayerRules.chapterJump(2.0, ch, -1), 0.0)
        // Past the last chapter forward: 30 seconds, kept inside the length.
        assertEquals(160.0, PlayerRules.chapterJump(130.0, ch, 1), 0.0)
        assertEquals(140.0, PlayerRules.chapterJump(130.0, ch, 1, duration = 140.0), 0.0)
        // Unsorted starts work the same.
        assertEquals(60.0, PlayerRules.chapterJump(10.0, listOf(120.0, 0.0, 60.0), 1), 0.0)
    }

    @Test fun chapterStepIsNullWhenThereIsNoneThatWay() {
        val ch = listOf(0.0, 60.0, 120.0)
        assertEquals(60.0, PlayerRules.chapterStep(10.0, ch, 1)!!, 0.0)
        assertNull(PlayerRules.chapterStep(130.0, ch, 1))
        // The 3 second rule: more than 3 s in goes to this start, 3 s or less to the one before.
        assertEquals(60.0, PlayerRules.chapterStep(64.0, ch, -1)!!, 0.0)
        assertEquals(0.0, PlayerRules.chapterStep(63.0, ch, -1)!!, 0.0)
        assertEquals(0.0, PlayerRules.chapterStep(5.0, ch, -1)!!, 0.0)
        assertNull(PlayerRules.chapterStep(2.0, ch, -1))
        // Before the first chapter there is nothing back.
        assertNull(PlayerRules.chapterStep(5.0, listOf(10.0, 60.0), -1))
        // Just past a start (within half a second) forward skips it.
        assertEquals(120.0, PlayerRules.chapterStep(60.3, ch, 1)!!, 0.0)
        // Highlights look a whole second ahead, so the one just jumped to is skipped.
        assertEquals(120.0, PlayerRules.chapterStep(59.2, ch, 1, ahead = 1.0)!!, 0.0)
        assertNull(PlayerRules.chapterStep(10.0, ch, 0))
        assertNull(PlayerRules.chapterStep(10.0, emptyList(), 1))
    }

    @Test fun chapterStepIndexKeepsTheGivenOrder() {
        val ch = listOf(0.0, 60.0, 120.0)
        assertEquals(1, PlayerRules.chapterStepIndex(10.0, ch, 1))
        assertEquals(1, PlayerRules.chapterStepIndex(90.0, ch, -1))
        assertEquals(0, PlayerRules.chapterStepIndex(61.0, ch, -1))
        assertNull(PlayerRules.chapterStepIndex(1.0, ch, -1))
        assertNull(PlayerRules.chapterStepIndex(125.0, ch, 1))
        assertEquals(0, PlayerRules.chapterStepIndex(70.0, listOf(120.0, 0.0, 60.0), 1))
    }

    @Test fun heldSkipWithoutChaptersJumpsThirty() {
        assertEquals(70.0, PlayerRules.chapterJump(40.0, emptyList(), 1), 0.0)
        assertEquals(10.0, PlayerRules.chapterJump(40.0, emptyList(), -1), 0.0)
        assertEquals(0.0, PlayerRules.chapterJump(5.0, emptyList(), -1), 0.0)
    }

    @Test fun holdSpeedGoesFasterThanNow() {
        assertEquals(2f, PlayerRules.holdSpeed(1f))
        assertEquals(2f, PlayerRules.holdSpeed(1.75f))
        assertEquals(3f, PlayerRules.holdSpeed(2f))
        assertEquals(4f, PlayerRules.holdSpeed(3.5f))
    }

    @Test fun scrubRateHalvesAwayFromTheBar() {
        assertEquals(1f, PlayerRules.scrubRate(0f, 60f))
        assertEquals(1f, PlayerRules.scrubRate(59f, 60f))
        assertEquals(0.5f, PlayerRules.scrubRate(-61f, 60f))
        assertEquals(0.25f, PlayerRules.scrubRate(130f, 60f))
        assertEquals(0.125f, PlayerRules.scrubRate(1000f, 60f))
        assertEquals(1f, PlayerRules.scrubRate(500f, 0f))
        assertNull(PlayerRules.scrubText(1f))
        assertEquals("Fine seek", PlayerRules.scrubText(0.125f))
    }

    @Test fun barSwipeTakesTheLongerWay() {
        assertEquals(0, PlayerRules.barSwipe(30f, 10f, 40f))
        // Like turning a page: a drag to the left goes forward, to the right goes back.
        assertEquals(1, PlayerRules.barSwipe(-50f, 10f, 40f))
        assertEquals(-1, PlayerRules.barSwipe(50f, 30f, 40f))
        assertEquals(-1, PlayerRules.barSwipe(40f, 0f, 40f))
        // Right-to-left mirrors it: a drag to the right goes forward.
        assertEquals(1, PlayerRules.barSwipe(50f, 0f, 40f, rtl = true))
        assertEquals(-1, PlayerRules.barSwipe(-50f, 0f, 40f, rtl = true))
        assertEquals(2, PlayerRules.barSwipe(10f, 60f, 40f))
        assertEquals(-2, PlayerRules.barSwipe(-20f, -60f, 40f))
        assertEquals(0, PlayerRules.barSwipe(100f, 100f, 0f))
    }
}
