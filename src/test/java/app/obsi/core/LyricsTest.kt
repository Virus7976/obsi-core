package app.obsi.core

import app.obsi.core.data.Lyrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsTest {
    @Test fun lrcBecomesTimedLines() {
        val cues = Lyrics.parseLrc("[00:01.50] First line\n[00:04.00]\n[00:05.25] Second line\n[ar: Someone]")
        assertEquals(2, cues.size)
        assertEquals(1.5, cues[0].start, 0.001)
        assertEquals("First line", cues[0].text)
        assertEquals(2.5, cues[0].dur, 0.001) // up to the empty line at 4.00
        assertEquals(5.25, cues[1].start, 0.001)
    }

    @Test fun repeatedStampsRepeatTheLine() {
        val cues = Lyrics.parseLrc("[00:10.00][00:30.00] Chorus\n[00:20.00] Verse")
        assertEquals(listOf("Chorus", "Verse", "Chorus"), cues.map { it.text })
    }

    @Test fun plainLyricsSpreadOverTheSong() {
        val cues = Lyrics.spread("One\n\nTwo two\nThree", 60)
        assertEquals(3, cues.size)
        assertEquals(0.0, cues[0].start, 0.001)
        assertEquals(60.0, cues.last().start + cues.last().dur, 0.01)
    }

    @Test fun songFromTitle() {
        assertEquals(Lyrics.Song("Rick Astley", "Never Gonna Give You Up"), Lyrics.songOf("Rick Astley - Never Gonna Give You Up (Official Music Video)", "Rick Astley"))
        assertEquals(Lyrics.Song("A5omic", "You Don't Have Enough"), Lyrics.songOf("You Don't Have Enough", "A5omic - Topic"))
        assertEquals(Lyrics.Song("Adele", "Hello"), Lyrics.songOf("Hello", "AdeleVEVO"))
    }

    @Test fun musicOrNot() {
        assertTrue(Lyrics.looksLikeMusic("You Don't Have Enough", "A5omic - Topic", ""))
        assertTrue(Lyrics.looksLikeMusic("Despacito", "Luis Fonsi", "Provided to YouTube by UMG"))
        assertTrue(Lyrics.looksLikeMusic("Song (Official Video)", "Band", ""))
        assertFalse(Lyrics.looksLikeMusic("The Meaning of Life", "Wisdom Clips", "A talk."))
    }

    @Test fun picksTheVersionOfTheRightLength() {
        val short = Lyrics.Hit(200.0, "[00:01.00] a", null, false)
        val right = Lyrics.Hit(241.0, "[00:01.00] b", null, false)
        val plainRight = Lyrics.Hit(240.0, null, "b", false)
        assertEquals(right, Lyrics.pickBest(listOf(short, plainRight, right), 240))
        assertNull(Lyrics.pickBest(listOf(short), 240))
        assertNull(Lyrics.pickBest(listOf(Lyrics.Hit(240.0, null, null, true)), 240))
    }

    @Test fun aLikeNameByAnotherArtistIsNotTheSong() {
        val song = Lyrics.Song("A5omic", "You Don't Have Enough Hate")
        assertFalse(Lyrics.isSong(Lyrics.Hit(268.0, "x", null, false, "Have I Told You Enough", "Moose Blood"), song))
        assertFalse(Lyrics.isSong(Lyrics.Hit(134.0, "x", null, false, "You Don't Have Enough Hate", "Someone Else"), song))
        assertTrue(Lyrics.isSong(Lyrics.Hit(134.0, "x", null, false, "You Don't Have Enough Hate", "A5omic"), song))
        // "Despacito ft. Daddy Yankee" on YouTube is "Despacito" in the library.
        assertTrue(Lyrics.isSong(Lyrics.Hit(240.0, "x", null, false, "Despacito", "Luis Fonsi"), Lyrics.Song("Luis Fonsi", "Despacito ft. Daddy Yankee")))
    }

    @Test fun theOriginalNameLosesRemixAndSpeedWords() {
        assertEquals("Blinding Lights", Lyrics.original("Blinding Lights (Slowed + Reverb)"))
        assertEquals("Blinding Lights", Lyrics.original("Blinding Lights - Sped Up"))
        assertEquals("Blinding Lights", Lyrics.original("Blinding Lights (Dimitri Vegas Remix)"))
        assertEquals("Blinding Lights", Lyrics.original("Blinding Lights slowed reverb"))
        assertEquals("Blinding Lights", Lyrics.original("Blinding Lights (feat. Someone)"))
        assertEquals("Blinding Lights (Part 2)", Lyrics.original("Blinding Lights (Part 2)"))
        assertTrue(Lyrics.versionOf("Song (Slowed + Reverb)").speed)
        assertTrue(Lyrics.versionOf("Song (Nightcore)").speed)
        assertFalse(Lyrics.versionOf("Song (DJ Remix)").speed)
        assertTrue(Lyrics.versionOf("Song (DJ Remix)").changed)
        assertFalse(Lyrics.versionOf("Song (Official Video)").changed)
    }

    @Test fun aSlowedSongGetsItsWordsStretched() {
        val lrc = "[00:10.00] First\n[00:20.00] Second"
        val hit = Lyrics.Hit(200.0, lrc, null, false, "Song", "Artist")
        // Slowed to 80%: 200 s becomes 250 s, so every time is 1.25 times later.
        val t = Lyrics.fitted(listOf(hit), 250, Lyrics.Version(speed = true, changed = true))!!
        assertEquals(12.5, t.cues[0].start, 0.01)
        assertEquals(25.0, t.cues[1].start, 0.01)
    }

    @Test fun aRemixOfAnotherLengthGetsTheWordsSpread() {
        val hit = Lyrics.Hit(200.0, "[00:10.00] First\n[00:20.00] Second", null, false, "Song", "Artist")
        val t = Lyrics.fitted(listOf(hit), 320, Lyrics.Version(speed = false, changed = true))!!
        assertEquals(listOf("First", "Second"), t.cues.map { it.text })
        assertTrue(t.auto)
    }

    @Test fun aReuploadNamesTheArtistInItsTitle() {
        val hit = Lyrics.Hit(200.0, null, "words", false, "Blinding Lights", "The Weeknd")
        // A slowed channel uploads "The Weeknd - Blinding Lights (slowed)", so the channel is not the artist.
        assertTrue(Lyrics.isSong(hit, Lyrics.Song("SlowedVibes", "Blinding Lights"), "The Weeknd - Blinding Lights (slowed)"))
        assertFalse(Lyrics.isSong(hit, Lyrics.Song("SlowedVibes", "Blinding Lights"), "Blinding Lights (slowed)"))
    }

    @Test fun readsYouTubeMusicLyrics() {
        val page = """{"contents":{"sectionListRenderer":{"contents":[{"musicDescriptionShelfRenderer":{"description":{"runs":[{"text":"Line one\r\nLine two\r\n\r\nLine three here"}]},"footer":{"runs":[{"text":"Source: LyricFind"}]}}}]}}}"""
        assertEquals("Line one\nLine two\n\nLine three here", Lyrics.lyricsIn(page))
        assertNull(Lyrics.lyricsIn("""{"contents":{"messageRenderer":{"text":{"runs":[{"text":"Lyrics not available"}]}}}}"""))
    }
}
