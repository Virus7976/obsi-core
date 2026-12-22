package app.obsi.core

import app.obsi.core.player.SkipPart
import app.obsi.core.player.SponsorSkip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SponsorSkipTest {
    private val id = "dQw4w9WgXcQ"

    private fun reply(vararg segs: String, videoId: String = id) =
        """[{"videoID":"other123456","segments":[{"category":"sponsor","actionType":"skip","segment":[1.0,50.0]}]},
           {"videoID":"$videoId","hash":"abc","segments":[${segs.joinToString(",")}]}]"""

    private fun seg(kind: String, a: Double, b: Double, action: String = "skip") =
        """{"category":"$kind","actionType":"$action","segment":[$a,$b],"UUID":"x","votes":3}"""

    @Test fun onlyThisVideosPartsAreKept() {
        val parts = SponsorSkip.parse(reply(seg("sponsor", 30.0, 60.5)), id)
        assertEquals(listOf(SkipPart(30.0, 60.5, "sponsor")), parts)
    }

    @Test fun otherKindsActionsAndBadTextGiveNothing() {
        assertEquals(emptyList<SkipPart>(), SponsorSkip.parse(reply(seg("filler", 5.0, 20.0), seg("sponsor", 30.0, 40.0, "mute")), id))
        assertEquals(emptyList<SkipPart>(), SponsorSkip.parse("not json", id))
        assertEquals(emptyList<SkipPart>(), SponsorSkip.parse("{}", id))
    }

    @Test fun overlappingPartsJoinAndTinyOnesGo() {
        val parts = SponsorSkip.clean(listOf(
            SkipPart(100.0, 130.0, "selfpromo"),
            SkipPart(10.0, 20.0, "sponsor"),
            SkipPart(18.0, 25.0, "interaction"),
            SkipPart(50.0, 50.4, "sponsor"),
        ))
        assertEquals(listOf(SkipPart(10.0, 25.0, "sponsor"), SkipPart(100.0, 130.0, "selfpromo")), parts)
    }

    @Test fun partsAheadArePlannedAtTheirStart() {
        val parts = listOf(SkipPart(10.0, 20.0, "sponsor"), SkipPart(100.0, 130.0, "selfpromo"))
        assertEquals(listOf(parts[0] to 10_000L, parts[1] to 100_000L), SponsorSkip.plan(parts, 0, emptySet()))
        // Past the first: only the second.
        assertEquals(listOf(parts[1] to 100_000L), SponsorSkip.plan(parts, 25_000, emptySet()))
    }

    @Test fun aPartJustReachedIsSkippedNowButOneSoughtIntoPlays() {
        val p = SkipPart(0.0, 15.0, "interaction")
        // A video that starts with one: skipped at once.
        assertEquals(listOf(p to 200L), SponsorSkip.plan(listOf(p), 200, emptySet()))
        // You moved into the middle of it: it plays.
        assertEquals(emptyList<Pair<SkipPart, Long>>(), SponsorSkip.plan(listOf(p), 7_000, emptySet()))
        // Almost at its end: not worth a jump.
        val short = SkipPart(10.0, 11.2, "sponsor")
        assertEquals(emptyList<Pair<SkipPart, Long>>(), SponsorSkip.plan(listOf(short), 10_800, emptySet()))
    }

    @Test fun undonePartsPlay() {
        val p = SkipPart(10.0, 20.0, "sponsor")
        assertEquals(emptyList<Pair<SkipPart, Long>>(), SponsorSkip.plan(listOf(p), 10_000, setOf(p.key)))
        assertEquals(emptyList<Pair<SkipPart, Long>>(), SponsorSkip.plan(listOf(p), 0, setOf(p.key)))
    }

    @Test fun onlyAHashStartIsSent() {
        val url = SponsorSkip.url(id)
        assertTrue(id !in url)
        assertTrue(url.contains("/skipSegments/" + SponsorSkip.hashPrefix(id) + "?"))
        assertEquals(4, SponsorSkip.hashPrefix(id).length)
    }

    @Test fun noticesArePlain() {
        assertEquals("Skipped a sponsor", SponsorSkip.notice("sponsor"))
        assertEquals("Skipped a subscribe reminder", SponsorSkip.notice("interaction"))
    }

    @Test fun onlyYouTubeIdsAreLookedUp() {
        var asked = 0
        val dir = Files.createTempDirectory("skip").toFile()
        val lookup = SponsorSkip.Lookup(File(dir, "parts.json"), { asked++; null })
        assertEquals(emptyList<SkipPart>(), lookup.get("lesson-42"))
        assertEquals(0, asked)
        assertEquals(emptyList<SkipPart>(), lookup.get(id))
        assertEquals(1, asked)
        dir.deleteRecursively()
    }

    @Test fun partsAreKeptOnThePhoneAndUsedOffline() {
        val dir = Files.createTempDirectory("skip").toFile()
        val file = File(dir, "parts.json")
        var now = 1_000L
        var asked = 0
        val body = reply(seg("sponsor", 30.0, 60.0))
        val first = SponsorSkip.Lookup(file, { asked++; body }, { now })
        assertEquals(1, first.get(id).size)
        // A fresh copy is used as it is.
        assertEquals(1, first.get(id).size)
        assertEquals(1, asked)
        // A new start of the app reads the file.
        val again = SponsorSkip.Lookup(file, { throw java.io.IOException("offline") }, { now })
        assertEquals(1, again.cached(id)?.size)
        // Old, and the network fails: the kept copy still works.
        now += SponsorSkip.Lookup.FRESH_MS + 1
        assertEquals(1, again.get(id).size)
        dir.deleteRecursively()
    }
}
