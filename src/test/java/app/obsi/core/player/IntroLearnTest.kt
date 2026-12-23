package app.obsi.core.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IntroLearnTest {
    private fun seen(v: String, to: Double, ch: String = "Chan") = IntroSeen(ch, v, to, 0L)

    @Test fun whatCountsAsSkippingAnIntro() {
        assertTrue(IntroLearn.looksLikeIntroSkip(1.0, 32.0, 5_000))
        assertFalse(IntroLearn.looksLikeIntroSkip(20.0, 60.0, 5_000))
        assertFalse(IntroLearn.looksLikeIntroSkip(1.0, 400.0, 5_000))
        assertFalse(IntroLearn.looksLikeIntroSkip(1.0, 32.0, 200_000))
    }

    @Test fun twoVideosToAboutTheSamePlaceMakeAnOffer() {
        var b = IntroLearn.record(IntroBook(), seen("a", 33.0))
        assertNull(IntroLearn.suggestion(b, "Chan"))
        b = IntroLearn.record(b, seen("b", 30.4))
        assertEquals(30.0, IntroLearn.suggestion(b, "chan")!!, 0.0)
    }

    @Test fun theSameVideoTwiceIsNotTwoVideos() {
        var b = IntroLearn.record(IntroBook(), seen("a", 33.0))
        b = IntroLearn.record(b, seen("a", 31.0))
        assertEquals(1, b.seen.size)
        assertNull(IntroLearn.suggestion(b, "Chan"))
    }

    @Test fun introsOfDifferentLengthsMakeNoOffer() {
        var b = IntroLearn.record(IntroBook(), seen("a", 20.0))
        b = IntroLearn.record(b, seen("b", 90.0))
        assertNull(IntroLearn.suggestion(b, "Chan"))
    }

    @Test fun noOfferOnceSaidYesOrNo() {
        var b = IntroLearn.record(IntroLearn.record(IntroBook(), seen("a", 30.0)), seen("b", 31.0))
        assertNull(IntroLearn.suggestion(IntroLearn.accept(b, "Chan", 30.0, 1L), "Chan"))
        assertNull(IntroLearn.suggestion(IntroLearn.decline(b, "Chan"), "Chan"))
    }

    @Test fun twoUndosDropTheRule() {
        var b = IntroLearn.accept(IntroBook(), "Chan", 30.0, 1L)
        val (once, dropped1) = IntroLearn.undone(b, "Chan")
        assertFalse(dropped1)
        assertEquals(1, IntroLearn.ruleFor(once, "Chan")!!.undos)
        val (twice, dropped2) = IntroLearn.undone(once, "Chan")
        assertTrue(dropped2)
        assertNull(IntroLearn.ruleFor(twice, "Chan"))
    }

    @Test fun thePartNeverRunsPastTheVideo() {
        val r = IntroRule("Chan", 30.0)
        assertEquals(SkipPart(0.0, 30.0, IntroLearn.KIND), IntroLearn.part(r, 600.0))
        assertEquals(15.0, IntroLearn.part(r, 20.0)!!.end, 0.0)
        assertNull(IntroLearn.part(r, 10.0))
        assertEquals("Skipped the intro", SponsorSkip.notice(IntroLearn.KIND))
    }

    @Test fun shortTime() {
        assertEquals("0:32", IntroLearn.time(32.4))
        assertEquals("1:05", IntroLearn.time(65.0))
    }
}
