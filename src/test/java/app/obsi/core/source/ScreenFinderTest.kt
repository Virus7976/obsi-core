package app.obsi.core.source

import app.obsi.core.data.Cue
import app.obsi.core.data.QuoteSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Test

/**
 * Lines from films and shows found in their own subtitles: real lines from real compilations, heard a little wrong
 * by YouTube's captions, in another translation, with subtitle markup, and lines that must NOT be found.
 */
class ScreenFinderTest {
    /** The vault name is shared by all tests: put it back, so no other test sees this one's. */
    @After fun noVault() { SourceNotes.vault = "" }

    /** Subtitles, one cue every three seconds from [start]. */
    private fun subs(vararg lines: String, start: Double = 600.0) = lines.mapIndexed { i, t -> Cue(start + i * 3.0, 2.5, t) }

    private val filler = listOf(
        "Where were you last night?", "I told you, I was at the lab.", "We need to move before sunrise.",
        "Nobody is coming to help us.", "Get the car ready.", "I'll be right behind you.",
    )

    // ---------- lines heard wrong, and other translations ----------

    @Test fun aLineIsFoundThoughTheCaptionHeardANameWrong() {
        val cues = subs(
            *filler.toTypedArray(),
            "However hard you push, Brannoc pushes harder.", "Quit holding out on me!", "Show me what is really in there!",
            "You were meant to be more than this!", "You are wasting it!",
            *filler.toTypedArray(),
        )
        // As a clip's captions give it: the made-up name heard as "Brannock", and a word added.
        val quote = "However hard you push, Brannock pushes hard. Quit holding out on me! Show me what is really in there! " +
            "You were meant to be more than this! You're totally wasting it!"
        val (at, around) = ScreenFinder.lineUp(quote, cues)!!
        assertEquals(cues[filler.size].start, at, 0.001)
        // The lines said just before, for context; never the quote's own lines.
        assertTrue(around.contains("Get the car ready.") || around.contains("I'll be right behind you."))
        assertFalse(around.any { it.contains("really in there") })
    }

    @Test fun aLongSpeechIsFoundInAnotherTranslation() {
        // Subtitles word a long speech differently from the clip's captions, as another translation does.
        val cues = subs(
            "Class report, second year.", "Thoughts on school life.",
            "Summer is a trick. It is cruel.", "Those who celebrate summer only fool themselves and everyone near them.",
            "They take on every condition that swallows them.",
            "Before the mighty word summer, they bend every rule and common custom.",
            "To them, mistakes and secrets are only the flavour of summer.",
            "So, to all of you who love summer, good luck with that.",
        )
        val quote = "Summer is a trick. It is nothing but cruel. Those who like to celebrate summer fool themselves and " +
            "everyone around them, taking on in full the conditions that swallow them. Before the great and mighty word " +
            "summer, they will bend any common rule or custom out of shape."
        assertEquals(2, ScreenFinder.matchCue(quote, cues))
    }

    @Test fun aShortLineNeedsNearlyAllItsWords() {
        val cues = subs(*filler.toTypedArray(), "Quit holding out on me!", *filler.toTypedArray())
        assertEquals(filler.size, ScreenFinder.matchCue("Quit holding out on me!", cues))
        assertNull(ScreenFinder.matchCue("Quit looking out for me now please", cues))
    }

    @Test fun subtitleMarkupIsReadThrough() {
        val cues = subs("{\\an8}<i>[low music]</i>", "- <i>A traveller often finds the storm</i>", "- on the path he picks to miss it. ♪")
        assertEquals(1, ScreenFinder.matchCue("A traveller often finds the storm on the path he picks to miss it.", cues))
    }

    // ---------- lines that must not be found ----------

    /** A long made-up script with many lines, to check that only the right line is found, at its own place. */
    private val script = subs(
        "Is it wiser to be trusted or obeyed? Hard to say.", "Both would be best, but that rarely happens.",
        "If I must pick one, I pick obeyed.", "Obedience outlasts trust.",
        "Loyalty you pay for is worth nothing.", "My mother always told me",
        "whatever you start, finish it.", "When you build, build. When you rest, rest.", "When you cook, cook like guests are coming.",
        "It is not what we can do that shows who we are.", "It is what we choose.",
        "Your thoughts are like a muddy pond, my friend.", "When you stir it, you cannot see the bottom.",
        "But if you wait, the water clears by itself.", "The hidden spice is nothing at all.",
        "To make a dish special, you only have to believe in it.",
    )

    @Test fun aLineFromAnotherFilmIsNotFound() {
        assertNull(ScreenFinder.matchCue("Brother, I love you, but never stand with anyone against this house again.", script))
        assertNull(ScreenFinder.matchCue("Summer is a trick. It is nothing but cruel. Those who like to celebrate summer fool themselves", script))
        assertNull(ScreenFinder.matchCue("My guard is a wall, my pace is a storm, and nobody walks away.", script))
    }

    @Test fun commonWordsAloneNeverMakeAMatch() {
        // Every word here is common, and most are in the script somewhere, but not as this line.
        assertNull(ScreenFinder.matchCue("But if you do it like that, it is not what you love, my friend, and you know it.", script))
    }

    @Test fun eachLineIsFoundAtItsOwnPlace() {
        assertEquals(9, ScreenFinder.matchCue("It is not what we can do that shows who we are. It is what we choose.", script))
        assertEquals(11, ScreenFinder.matchCue("Your thoughts are like a muddy pond, my friend. When you stir it, you cannot see the bottom.", script))
        assertEquals(14, ScreenFinder.matchCue("The hidden spice is nothing at all. You only have to believe in it.", script))
        // The clip's captions ran two lines together and dropped a word.
        assertEquals(0, ScreenFinder.matchCue("Is it wiser to be trusted or obeyed? Hard to say. Both would be best but that rarely happens", script))
    }

    @Test fun aGarbledSongCaptionStillMatchesTheRealQuote() {
        // A song's captions mix a spoken sample up with the beat: words repeat and swap. This is the Wikiquote check.
        val caption = "My guard is a wall. My pace is a storm. And I'm just I so relentless. want I your best."
        val real = "My guard is a wall, my pace is a storm, and I'm just relentless. I want your best."
        assertTrue(SourceRules.match(caption, real)!!.score >= SourceRules.MATCH)
    }

    // ---------- which film or show a title names ----------

    @Test fun titlePartsFindTheShowAfterABar() {
        assertTrue("Invincible" in ScreenFinder.titleParts("Thragg vs Mark | Invincible Season 4"))
        assertTrue("Oregairu" in ScreenFinder.titleParts("\"Youth is a LIE. It is nothing but EVIL.\" - Hachiman's Cynical Manifesto | Oregairu | Words We Carry", "Youth is a lie. It is nothing but evil."))
        assertTrue("kingdom of heaven" in ScreenFinder.titleParts("I'm Jerusalem ✝️ (kingdom of heaven)"))
    }

    @Test fun titlePartsTakeTheNameAtTheEndOfALongTitle() {
        val parts = ScreenFinder.titleParts("vlc record 2016 01 24 17h58m02s You can act like a man!   Vito Corleone The Godfather mp4", "You can act like a man")
        assertTrue(parts.toString(), "The Godfather" in parts)
    }

    @Test fun titlePartsLeaveOutTheLineItself() {
        val parts = ScreenFinder.titleParts("There Is No Nobility In Poverty. -The Wolf Of Wall Street(2013)", "There is no nobility in poverty.")
        assertTrue(parts.toString(), parts.any { it.contains("Wolf Of Wall Street") })
        assertFalse(parts.toString(), parts.any { it.contains("Nobility", ignoreCase = true) })
    }

    @Test fun aNameCountsOnlyAsWholeWords() {
        assertTrue(ScreenFinder.named("Invincible", "Thragg vs Mark | Invincible S4"))
        assertTrue(ScreenFinder.named("The Godfather", "Vito Corleone The Godfather mp4"))
        assertFalse(ScreenFinder.named("Up", "Never give up"))
        assertFalse(ScreenFinder.named("Her", "Her words changed me"))
        assertFalse(ScreenFinder.named("Troy", "Troyes in France"))
    }

    @Test fun seasonAndEpisodeHints() {
        assertEquals(4 to 7, ScreenFinder.hints("Invincible S4E7 Thragg"))
        assertEquals(4 to 7, ScreenFinder.hints("Invincible Season 4 Episode 7"))
        assertEquals(4 to 7, ScreenFinder.hints("Invincible 4x07"))
        assertEquals(2 to 0, ScreenFinder.hints("Oregairu season 2 best moments"))
        assertEquals(0 to 5, ScreenFinder.hints("Ep 5 ending"))
        assertEquals(0 to 0, ScreenFinder.hints("Thragg vs Mark"))
    }

    // ---------- which episodes are read, and how many ----------

    @Test fun aNamedEpisodeIsReadFirst() {
        val order = ScreenFinder.order(listOf(1 to 8, 2 to 8, 3 to 8, 4 to 8, 0 to 3), 4, 7)
        assertEquals(4 to 7, order.first())
        assertFalse(order.any { it.first == 0 })
    }

    @Test fun withNoHintFirstEpisodesAndFinalesComeEarly() {
        // Invincible: the Thragg fight is near the end of season 4.
        val inv = ScreenFinder.order(listOf(1 to 8, 2 to 8, 3 to 8, 4 to 8), 0, 0)
        assertTrue(inv.take(12).containsAll(listOf(4 to 7, 4 to 8)))
        // Oregairu's essay is season 1, episode 1: inside the smaller scan of a show only guessed from a nickname.
        val ore = ScreenFinder.order(listOf(1 to 13, 2 to 13, 3 to 12), 0, 0, ScreenFinder.GUESS_SCAN)
        assertTrue(ore.toString(), (1 to 1) in ore)
        assertEquals(ScreenFinder.GUESS_SCAN, ore.size)
    }

    @Test fun episodeWithNoSeasonTriesThatEpisodeOfEachSeason() {
        val order = ScreenFinder.order(listOf(1 to 8, 2 to 6), 0, 7)
        assertEquals(1 to 7, order.first())
    }

    // ---------- hashtags and rare words ----------

    @Test fun hashtagsNameFilmsAndSkipCompilationWords() {
        val desc = "#WhatYourDadForgotToTeachYou #Motivation #Hopecore #MovieQuotes #Inspiration #Mindset  #2025Motivation #bestmovies #fightclub #kungfupanda #tiktok"
        val tags = ScreenFinder.tagParts(desc)
        assertTrue(tags.toString(), "fightclub" in tags && "kungfupanda" in tags)
        assertFalse(tags.toString(), tags.any { it.lowercase() in setOf("motivation", "hopecore", "moviequotes", "bestmovies", "tiktok") || it.contains("2025") })
        assertTrue("Kung Fu Panda" in ScreenFinder.tagParts("#KungFuPanda"))
    }

    @Test fun rareWordsSkipCommonOnes() {
        val rare = SourceRules.rareWords("This country, you got to make the money first. Then when you get the money, you get the power.", 6)
        assertTrue(rare.toString(), "country" in rare && "money" in rare && "power" in rare)
        assertFalse(rare.toString(), rare.any { it in setOf("you", "the", "got", "get", "then", "when") })
    }

    // ---------- what is kept, shown and written ----------

    @Test fun aKeptWorkReadsBack() {
        val w = ScreenFinder.Work(95557, "Invincible\tTitle", 2021, tv = true, guessed = true)
        val back = ScreenFinder.dec(ScreenFinder.enc(w))!!
        assertEquals(95557, back.id)
        assertTrue(back.tv && back.guessed)
        assertEquals(2021, back.year)
        // A work kept before "guessed" existed reads back as not guessed.
        assertEquals(false, ScreenFinder.dec("603\tfalse\t1999\tThe Matrix")!!.guessed)
    }

    @Test fun aHitBecomesAShowSourceWithItsPlace() {
        val hit = ScreenFinder.Hit(ScreenFinder.Work(95557, "Invincible", 2021, true), 4, 7, "Don't Do Anything Rash", 1872.0, listOf("Get the car ready."))
        val src = ScreenFinder.source(hit, Triple("SCENE000001", 61.0, "Thragg vs Mark full fight"))
        assertEquals("show", src.kind)
        assertTrue(src.certain && src.onScreen)
        assertEquals("S4 E7 · 31:12", src.screenPlace)
        assertEquals("SCENE000001", src.videoId)
        val film = ScreenFinder.source(ScreenFinder.Hit(ScreenFinder.Work(238, "The Godfather", 1972, false), 0, 0, "", 3734.0, emptyList()), null)
        assertEquals("film", film.kind)
        assertEquals("1:02:14", film.screenPlace)
    }

    @Test fun theNoteLinksTheSceneAndReel() {
        SourceNotes.vault = "Vault"
        val src = QuoteSource("Invincible", "show", 92, "subtitles", videoId = "SCENE000001", at = 61.0, tmdbId = 95557, tv = true, year = 2021, season = 4, episode = 7, sceneAt = 1872.0)
        val where = SourceNotes.whereLink(src)
        assertTrue(where, where.startsWith("S4 E7 · 31:12"))
        assertTrue(where, where.contains("[▶ Scene](https://www.youtube.com/watch?v=SCENE000001&t=61s)"))
        assertTrue(where, where.contains("obsidian://reel?vault=Vault&tmdb=95557&type=tv"))
        assertTrue(where, where.contains("tab=quotes"))
    }

    @Test fun anOldSourceWithoutTheNewFieldsStillReads() {
        val old = """{"name":"Mike Tyson","kind":"person","sure":92,"from":"wikiquote"}"""
        val src = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }.decodeFromString(QuoteSource.serializer(), old)
        assertFalse(src.onScreen)
        assertEquals("", src.screenPlace)
        assertNotNull(src)
    }

    @Test fun theLineUnderAHighlightReadsWell() {
        assertEquals("\u2014 Rocky IV", QuoteSource("Rocky IV", "film", 90, "wikiquote").label)
        assertEquals("Maybe: Steve Jobs", QuoteSource("Steve Jobs", "person", 60, "ai").label)
        assertEquals("\u2014 Mike Tyson · 0:45", QuoteSource("Mike Tyson", "person", 92, "youtube", videoId = "TYSON000001", at = 45.0).label)
        assertEquals("\u2014 Invincible · S4 E7 · 31:12", QuoteSource("Invincible", "show", 92, "subtitles", tmdbId = 95557, tv = true, season = 4, episode = 7, sceneAt = 1872.0).label)
    }

    @Test fun aFilmFoundWithoutKeysStillOpensInReel() {
        SourceNotes.vault = "Vault"
        val src = QuoteSource("Rocky IV", "film", 90, "wikiquote", videoId = "ROCKY000001", at = 12.0, wikiquote = "https://en.wikiquote.org/wiki/Rocky_IV")
        assertTrue(src.screenWork)
        assertFalse(src.onScreen)
        val where = SourceNotes.whereLink(src)
        assertTrue(where, where.startsWith("[▶ 0:12](https://www.youtube.com/watch?v=ROCKY000001&t=12s) · [Reel]("))
        assertTrue(SourceNotes.whereLink(src.copy(videoId = "")).startsWith("[Wikiquote](https://en.wikiquote.org/wiki/Rocky_IV) · [Reel]("))
        assertTrue(where, where.contains("obsidian://reel?vault=Vault&title=Rocky%20IV&tab=quotes"))
        // A person is not a film: no Reel link.
        assertFalse(SourceNotes.whereLink(QuoteSource("Mike Tyson", "person", 92, "wikiquote", wikiquote = "https://x")).contains("reel"))
    }

    @Test fun aRepostChannelIsNeverTheSpeaker() {
        assertFalse(SourceRules.personChannel("A5omic"))
        assertFalse(SourceRules.personChannel("Motivation Hub"))
        assertFalse(SourceRules.personChannel("Ben Lionel Scott Clips"))
        assertFalse(SourceRules.personChannel("Daily Wisdom"))
        assertTrue(SourceRules.personChannel("Jordan Peterson"))
        assertTrue(SourceRules.personChannel("David Goggins"))
    }
}
