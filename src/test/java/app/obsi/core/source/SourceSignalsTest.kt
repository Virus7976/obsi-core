package app.obsi.core.source

import app.obsi.core.data.Chapter
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The free hints a clip gives about its full video: description links, times, chapters, YouTube's own links. */
class SourceSignalsTest {
    @Test fun descriptionLinksAreRankedAndTimed() {
        val d = """
            Full podcast: https://youtu.be/AAAAAAAAAAA
            02:14 Tate on discipline: https://youtu.be/BBBBBBBBBBB?t=3300
            Follow me on instagram
            https://www.youtube.com/watch?v=CCCCCCCCCCC
            Me again youtu.be/SELFSELFSEL
        """.trimIndent()
        val c = SourceSignals.fromDescription(d, "SELFSELFSEL")
        assertEquals(listOf("BBBBBBBBBBB", "AAAAAAAAAAA", "CCCCCCCCCCC"), c.map { it.videoId })
        // The time stamp ties part of the clip to a place in the source.
        assertEquals(134.0, c[0].compT, 1e-9)
        assertEquals(3300.0, c[0].originT, 1e-9)
        assertEquals(-1.0, c[1].compT, 1e-9)
        assertTrue(c[1].weight > c[2].weight)
        assertTrue(c.none { it.videoId == "SELFSELFSEL" })
    }

    @Test fun linkTimesInEveryShape() {
        assertEquals(3734.0, SourceSignals.linkTime("?t=3734"), 1e-9)
        assertEquals(3734.0, SourceSignals.linkTime("&t=1h2m14s"), 1e-9)
        assertEquals(45.0, SourceSignals.linkTime("?t=45s"), 1e-9)
        assertEquals(90.0, SourceSignals.linkTime("&start=90"), 1e-9)
        assertEquals(-1.0, SourceSignals.linkTime(""), 1e-9)
        assertEquals(3734.0, SourceSignals.seconds("1:02:14"), 1e-9)
        assertEquals(261.0, SourceSignals.seconds("4:21"), 1e-9)
        assertEquals(-1.0, SourceSignals.seconds("soon"), 1e-9)
    }

    private val next = """
        {"contents":{"twoColumnWatchNextResults":{"secondaryResults":{"results":[
          {"compactVideoRenderer":{"videoId":"RECOMMEND01","navigationEndpoint":{"watchEndpoint":{"videoId":"RECOMMEND01"}}}}]}}},
         "engagementPanels":[
          {"engagementPanelSectionListRenderer":{"content":{"structuredDescriptionContentRenderer":{"items":[
            {"videoDescriptionInfocardsSectionRenderer":{"infocards":[{"compactInfocardRenderer":{"content":{"watchEndpoint":{"videoId":"CARDCARD001"}}}}]}},
            {"expandableVideoDescriptionBodyRenderer":{"attributedDescriptionBodyText":{"content":"Full episode here: youtube.com/watch?v=RUNRUNRUN01","commandRuns":[
              {"onTap":{"innertubeCommand":{"commandMetadata":{"webCommandMetadata":{"url":"https://www.youtube.com/watch?v=RUNRUNRUN01&t=30s"}},"watchEndpoint":{"videoId":"RUNRUNRUN01"}}}}]}}}]}}}},
          {"engagementPanelSectionListRenderer":{"content":{"macroMarkersListRenderer":{"contents":[
            {"macroMarkersListItemRenderer":{"title":{"simpleText":"Andrew Tate on discipline"},"timeDescription":{"simpleText":"0:00"}}},
            {"macroMarkersListItemRenderer":{"title":{"runs":[{"text":"David Goggins - Stay hard"}]},"timeDescription":{"simpleText":"4:21"}}}]}}}}],
         "overlay":{"reelPlayerOverlayRenderer":{"pivotButton":{"command":{"reelWatchEndpoint":{"videoId":"SELFSELFSEL"}}},
           "infoPanel":{"x":{"watchEndpoint":{"videoId":"RELATED0001"}}}}}}
    """.trimIndent()

    @Test fun youTubesOwnLinksButNotItsRecommendations() {
        val root = Json.parseToJsonElement(next)
        assertEquals(listOf("CARDCARD001", "RUNRUNRUN01", "RELATED0001"), SourceSignals.linkedIds(root, "SELFSELFSEL"))
        assertEquals(listOf(Chapter(0.0, "Andrew Tate on discipline"), Chapter(261.0, "David Goggins - Stay hard")), SourceSignals.chaptersOf(root))
        assertEquals("Full episode here: youtube.com/watch?v=RUNRUNRUN01", SourceSignals.descriptionOf(root))
    }

    @Test fun aRenamedOrMissingFieldFindsLessAndNeverCrashes() {
        assertEquals(emptyList<String>(), SourceSignals.linkedIds(Json.parseToJsonElement("""{"a":[1,2,{"b":null}]}"""), "x"))
        assertEquals(emptyList<String>(), SourceSignals.linkedIds(null, "x"))
        assertEquals(emptyList<Chapter>(), SourceSignals.chaptersOf(Json.parseToJsonElement("""{"macroMarkersListItemRenderer":{"title":5}}""")))
        assertEquals("", SourceSignals.descriptionOf(Json.parseToJsonElement("[]")))
    }

    @Test fun speakersFromChapterTitles() {
        assertEquals("Andrew Tate", SourceSignals.speakerOf("Andrew Tate on discipline"))
        assertEquals("David Goggins", SourceSignals.speakerOf("David Goggins - Stay hard"))
        assertNull(SourceSignals.speakerOf("Intro"))
    }

    @Test fun theRarestRunIsSearched() {
        val words = "you know what i mean like the thing is we spent eleven years studying coral reefs in the pacific".split(' ')
        val p = SourceSignals.rarePhrase(words, 8)!!
        assertTrue(p, p.contains("coral"))
        assertFalse(p.startsWith("you know"))
        assertNull(SourceSignals.rarePhrase("you know what i mean".split(' '), 10))
        // A run already tried is skipped.
        assertTrue(SourceSignals.rarePhrase(words, 8, setOf(p)) != p)
    }

    @Test fun onlyLongerVideosThatAreNotClipsAreChecked() {
        assertTrue(SourceSignals.worthChecking("Andrew Tate on Discipline | Full Interview", "Some Podcast", 5400, 60.0))
        assertFalse(SourceSignals.worthChecking("Best of Tate compilation", "Clips", 900, 60.0))
        assertFalse(SourceSignals.worthChecking("Tate #shorts", "Clips", 50, 60.0))
        assertFalse(SourceSignals.worthChecking("Tate talks", "Pod", 90, 60.0))
        assertTrue(SourceSignals.worthChecking("Tate talks", "Pod", 0, 60.0))
    }

    @Test fun whatCountsAsAClip() {
        assertTrue(SourceSignals.looksLikeClip("Andrew Tate motivation compilation", "X", "", 3000, "id", music = false))
        assertTrue(SourceSignals.looksLikeClip("He said this", "X", "", 180, "id", music = false))
        assertFalse(SourceSignals.looksLikeClip("Song title", "Artist", "", 200, "id", music = true))
        assertFalse(SourceSignals.looksLikeClip("A two hour lecture", "Uni", "", 7200, "id", music = false))
    }
}
