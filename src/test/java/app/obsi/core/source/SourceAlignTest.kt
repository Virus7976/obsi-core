package app.obsi.core.source

import app.obsi.core.data.ClipOrigin
import app.obsi.core.data.Cue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Lining up a clip with a full video's captions: the same words, noisy captions, another video, two sources. */
class SourceAlignTest {
    // Two made-up "full videos": long, varied speech, so seed runs are rare in them.
    private val podcastA = (
        "welcome back to the show today we are talking about discipline and why most people never build it " +
            "the truth is motivation comes and goes but discipline is what gets you out of bed at five in the morning " +
            "when it is cold and dark and nobody is watching you have to decide who you are going to be " +
            "i started training when i was seventeen and my father told me that every champion was once a beginner " +
            "who refused to give up so i went to the gym every single day for three years without missing once " +
            "people ask me what the secret is and there is no secret you just do the work when you do not feel like it " +
            "money follows competence and competence follows repetition thousands of hours of boring repetition " +
            "that nobody sees and nobody claps for until one day they call it talent and you just smile"
        ).split(' ')
    private val podcastB = (
        "the ocean covers most of the planet and yet we have mapped less of its floor than the surface of mars " +
            "marine biologists found a new species of octopus last spring living near volcanic vents off the coast " +
            "these animals survive in water hot enough to cook an egg and pressure that would crush a submarine " +
            "our guest spent eleven years studying coral reefs across the pacific and watched half of them bleach " +
            "she says the reefs can recover if the water cools and the fishing stops for long enough " +
            "but that requires countries to agree on something and history shows how rarely that happens"
        ).split(' ')

    private fun noisy(words: List<String>, rate: Double, seed: Int): List<String> {
        val r = Random(seed)
        val out = ArrayList<String>()
        for (w in words) {
            val x = r.nextDouble()
            when {
                x < rate / 3 -> {} // dropped
                x < 2 * rate / 3 -> out += "uh" // misheard as filler
                x < rate -> { out += w; out += "um" } // an added word
                else -> out += w
            }
        }
        return out
    }

    @Test fun theSameWordsLineUpSure() {
        val clip = podcastA.subList(40, 80)
        val h = SourceAlign.align(clip, podcastA)
        assertNotNull(h)
        assertEquals(40, h!!.cFrom)
        assertEquals(79, h.cTo)
        assertEquals(1.0, h.confidence, 1e-9)
        assertEquals(ClipOrigin.CONFIRMED, SourceAlign.status(h))
    }

    @Test fun autoCaptionNoiseIsStillSure() {
        // Auto captions of the same audio disagree on about one word in ten.
        val clip = noisy(podcastA.subList(60, 110), 0.10, seed = 7)
        val h = SourceAlign.align(clip, podcastA)
        assertNotNull(h)
        assertTrue("starts near word 60, was ${h!!.cFrom}", h.cFrom in 58..63)
        assertTrue("confidence ${h.confidence}", h.confidence >= SourceAlign.CONFIRMED)
        assertEquals(ClipOrigin.CONFIRMED, SourceAlign.status(h))
    }

    @Test fun anotherVideoIsNotASource() {
        val clip = podcastA.subList(20, 60)
        val h = SourceAlign.align(clip, podcastB)
        assertEquals(ClipOrigin.NONE, SourceAlign.status(h))
    }

    @Test fun twoSourcesBackToBackSplitWhereTheyChange() {
        // A compilation: 40 words of A, then 40 words of B.
        val a = podcastA.subList(100, 140)
        val b = podcastB.subList(30, 70)
        val clip = a + b
        // A passage in the first half finds A, and following it stops where B starts.
        val ha = SourceAlign.align(clip.subList(5, 30), podcastA)!!
        assertEquals(ClipOrigin.CONFIRMED, SourceAlign.status(ha))
        val (endP, endC) = SourceAlign.extend(clip, podcastA, 5 + ha.pTo, ha.cTo)
        assertTrue("A ends near clip word 39, was $endP", endP in 36..40)
        assertTrue("A ends near its word 139, was $endC", endC in 136..140)
        val (startP, startC) = SourceAlign.extendBack(clip, podcastA, 5 + ha.pFrom, ha.cFrom)
        assertEquals(0, startP)
        assertEquals(100, startC)
        // A passage in the second half finds B, not A.
        val p2 = clip.subList(45, 75)
        assertEquals(ClipOrigin.NONE, SourceAlign.status(SourceAlign.align(p2, podcastA)))
        val hb = SourceAlign.align(p2, podcastB)!!
        assertEquals(ClipOrigin.CONFIRMED, SourceAlign.status(hb))
        assertEquals(35, hb.cFrom)
    }

    @Test fun aFewWordsAreNeverSure() {
        val h = SourceAlign.align(podcastA.subList(10, 18), podcastA)
        assertNotNull(h)
        // Eight words line up perfectly, but that is under the twelve a sure match needs.
        assertEquals(ClipOrigin.LIKELY, SourceAlign.status(h))
        assertNull(SourceAlign.align(emptyList(), podcastA))
    }

    @Test fun wordsCarryTheirOwnTimesOrAreSpreadOverTheCue() {
        val timed = SourceAlign.words(listOf(Cue(10.0, 2.0, "hello big world", listOf(0.0, 0.5, 1.2))))
        assertEquals(listOf(10.0, 10.5, 11.2), timed.map { it.t })
        val spread = SourceAlign.words(listOf(Cue(0.0, 4.0, "[Music] aa bbbbbb")))
        assertEquals(listOf("aa", "bbbbbb"), spread.map { it.w })
        assertEquals(0.0, spread[0].t, 1e-9)
        assertEquals(1.0, spread[1].t, 1e-9)
        // Number words are compared as digits.
        assertEquals(listOf("im", "17"), SourceAlign.tokens("I'm seventeen"))
        assertEquals(IntRange(1, 2), SourceAlign.range(timed, 10.4, 11.5))
    }
}
