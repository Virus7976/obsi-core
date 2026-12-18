package app.obsi.core

import app.obsi.core.data.RealAuthor
import app.obsi.core.data.RealAuthor.From
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RealAuthorTest {
    @Test fun topicChannelIsTheArtist() {
        val g = RealAuthor.fromMusic("", "Daddy Yankee - Topic")!!
        assertEquals("Daddy Yankee", g.name)
        assertEquals(From.Music, g.from)
    }

    @Test fun providedToYouTubeGivesTheArtists() {
        val d = "Provided to YouTube by Universal Music Group\n\nDespacito · Luis Fonsi · Daddy Yankee\n\nVida\n\n℗ 2017"
        assertEquals("Luis Fonsi, Daddy Yankee", RealAuthor.fromMusic(d, "Luis Fonsi")!!.name)
    }

    @Test fun creditLines() {
        assertEquals("Jordan Peterson", RealAuthor.fromCredit("Great talk.\nCredit: Jordan Peterson\nSubscribe!", "Wisdom Clips")!!.name)
        assertEquals("Alan Watts", RealAuthor.fromCredit("Speaker - Alan Watts", "Daily Motivation")!!.name)
        assertEquals("TEDx Talks", RealAuthor.fromCredit("Original video by TEDx Talks: https://youtu.be/abcdefghijk", "Clips")!!.name)
        assertEquals("Andrew Huberman", RealAuthor.fromCredit("All credits go to Andrew Huberman.", "Mind Clips")!!.name)
        assertEquals("Jordan B Peterson", RealAuthor.fromCredit("Full video: @JordanBPeterson", "Clips")!!.name)
    }

    @Test fun creditToTheOwnersIsNoName() {
        assertNull(RealAuthor.fromCredit("All credit goes to the rightful owners.", "Clips"))
        assertNull(RealAuthor.fromCredit("Credits: me", "Clips"))
    }

    @Test fun creditNamingTheChannelIsNotAReupload() {
        assertNull(RealAuthor.fromCredit("Video by Lex Fridman", "Lex Fridman"))
    }

    @Test fun titleNames() {
        assertEquals("Jordan Peterson", RealAuthor.fromTitle("Jordan Peterson - The Meaning of Life", "Wisdom Clips")!!.name)
        assertEquals("Alan Watts", RealAuthor.fromTitle("The Real You | Alan Watts", "Motivation Daily")!!.name)
        assertEquals("Naval Ravikant", RealAuthor.fromTitle("How To Get Rich by Naval Ravikant", "Clips")!!.name)
        assertEquals("Carl Jung", RealAuthor.fromTitle("Carl Jung on the shadow", "Psych Clips")!!.name)
        assertEquals("Dr. Andrew Huberman", RealAuthor.fromTitle("The Science of Focus (Dr. Andrew Huberman)", "Clips")!!.name)
    }

    @Test fun titleWithNoNameGivesNothing() {
        assertNull(RealAuthor.fromTitle("How To Focus Better - Full Guide", "Clips"))
        assertNull(RealAuthor.fromTitle("THIS WILL CHANGE YOUR LIFE - Best Motivation", "Clips"))
        assertNull(RealAuthor.fromTitle("Rick Astley - Never Gonna Give You Up (Official Video)", "Rick Astley"))
    }

    @Test fun names() {
        assertTrue(RealAuthor.looksLikeName("Ludwig van Beethoven"))
        assertTrue(RealAuthor.looksLikeName("J. K. Rowling"))
        assertFalse(RealAuthor.looksLikeName("Never Gonna Give You Up"))
        assertFalse(RealAuthor.looksLikeName("Jordan"))
    }

    @Test fun originalLinksNeedAWord() {
        val d = "Original video: https://www.youtube.com/watch?v=AAAAAAAAAAA\nMy other video: https://youtu.be/BBBBBBBBBBB"
        assertEquals(listOf("AAAAAAAAAAA"), RealAuthor.originalIds(d, "CCCCCCCCCCC"))
        assertEquals(emptyList<String>(), RealAuthor.originalIds("Full video https://youtu.be/CCCCCCCCCCC", "CCCCCCCCCCC"))
    }

    @Test fun sameName() {
        assertTrue(RealAuthor.same("RickAstleyVEVO", "Rick Astley"))
        assertTrue(RealAuthor.same("Lex Fridman", "lexfridman"))
        assertFalse(RealAuthor.same("Jordan Peterson", "Wisdom Clips"))
    }

    @Test fun repostChannels() {
        assertTrue(RealAuthor.soundsLikeReposts("Wisdom Clips"))
        assertTrue(RealAuthor.soundsLikeReposts("Daily Motivation"))
        assertFalse(RealAuthor.soundsLikeReposts("Rick Astley"))
    }

    @Test fun bestPicksTheSurest() {
        val g = RealAuthor.best(listOf(RealAuthor.Guess("A", From.Title, 60), RealAuthor.Guess("B", From.Credit, 75), RealAuthor.Guess("C", From.Ai, 40)))
        assertEquals("B", g!!.name)
        assertNull(RealAuthor.best(listOf(RealAuthor.Guess("C", From.Ai, 40))))
    }
}
