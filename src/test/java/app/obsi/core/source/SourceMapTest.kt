package app.obsi.core.source

import app.obsi.core.data.ClipOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/** The map of where each part of a clip comes from: overlaps, lookups, highlights' origins, and keeping it. */
class SourceMapTest {
    private val a = Origin("AAAAAAAAAAA", "Full interview", "Pod", originT = 3600.0, offset = 3600.0)
    private val b = Origin("BBBBBBBBBBB", "Reef talk", "Sea", originT = 100.0, offset = 40.0)

    private fun seg(from: Double, to: Double, o: Origin?, status: String, conf: Double = 0.9) = Segment(from, to, o, conf, status, "search", 1L)

    @Test fun aHighlightGetsTheFullVideoAtTheSameWords() {
        val m = SourceMap("COMP0000001").with(seg(0.0, 60.0, a, ClipOrigin.CONFIRMED)).with(seg(60.0, 120.0, b, ClipOrigin.LIKELY, 0.6))
        val o = m.originFor(30.0, "Best of")!!
        assertEquals("AAAAAAAAAAA", o.videoId)
        assertEquals(3630.0, o.t, 1e-9)
        assertEquals(ClipOrigin.CONFIRMED, o.status)
        assertEquals("COMP0000001", o.viaId)
        assertEquals("Best of", o.viaTitle)
        assertEquals("Full interview", o.title)
        val o2 = m.originFor(90.0)!!
        assertEquals(ClipOrigin.LIKELY, o2.status)
        assertEquals(130.0, o2.t, 1e-9)
        assertNull(m.originFor(500.0))
    }

    @Test fun nothingFoundNeverHidesAFoundPart() {
        val m = SourceMap("c").with(seg(10.0, 50.0, a, ClipOrigin.CONFIRMED)).with(seg(0.0, 100.0, null, ClipOrigin.NONE, 0.0))
        // The none only fills around the found part.
        assertEquals(ClipOrigin.CONFIRMED, m.at(20.0)!!.status)
        assertNull(m.at(70.0))
        assertTrue(m.triedAt(70.0))
        assertEquals(listOf(0.0 to 10.0, 10.0 to 50.0, 50.0 to 100.0), m.segments.map { it.fromT to it.toT })
        // A found part replaces the none it lands on.
        val m2 = m.with(seg(60.0, 80.0, b, ClipOrigin.CONFIRMED))
        assertEquals("BBBBBBBBBBB", m2.at(70.0)!!.origin!!.videoId)
        assertEquals(listOf(0.0, 10.0, 50.0, 60.0, 80.0), m2.segments.map { it.fromT })
    }

    @Test fun theNextPlaceToLookSkipsWhatIsDone() {
        val m = SourceMap("c").with(seg(0.0, 30.0, a, ClipOrigin.CONFIRMED)).with(seg(30.0, 45.0, null, ClipOrigin.NONE, 0.0))
        assertEquals(45.01, m.nextGap(0.0, 100.0)!!, 1e-6)
        assertEquals(70.0, m.nextGap(70.0, 100.0)!!, 1e-6)
        assertNull(SourceMap("c").with(seg(0.0, 100.0, a, ClipOrigin.CONFIRMED)).nextGap(5.0, 100.0))
    }

    @Test fun keptOnThePhoneAndNothingFoundIsForgottenAfterAWeek() {
        val dir = Files.createTempDirectory("maps").toFile()
        val store = SourceMapStore(dir)
        assertNull(store.get("c"))
        val now = System.currentTimeMillis()
        val m = SourceMap("c", now, listOf(Segment(0.0, 10.0, a, 0.9, ClipOrigin.CONFIRMED, "search", now), Segment(10.0, 20.0, null, 0.0, ClipOrigin.NONE, "", now)), spent = 7,
            hints = listOf(SourceSignals.Candidate("AAAAAAAAAAA", 12.0, 3600.0, 4)))
        store.put(m)
        assertTrue(store.has("c"))
        assertEquals(m, store.get("c", now))
        val later = store.get("c", now + 8L * 86_400_000L)!!
        assertEquals(1, later.segments.size)
        assertEquals(7, later.spent)
        assertEquals(12.0, later.hints.single().compT, 1e-9)
        // A broken file is no map, never a crash.
        dir.listFiles()!!.first { it.name.endsWith(".json") }.writeText("{not json")
        assertNull(store.get("c"))
        dir.deleteRecursively()
    }

    @Test fun anOriginIsRewrittenOnlyWhenItGetsBetter() {
        val sure = ClipOrigin("AAAAAAAAAAA", 100.0, 0.9, ClipOrigin.CONFIRMED, "T")
        assertTrue(SourceMapper.changed(null, sure))
        assertFalse(SourceMapper.changed(sure, sure.copy(t = 100.6)))
        assertTrue(SourceMapper.changed(sure, sure.copy(t = 104.0)))
        val close = sure.copy(status = ClipOrigin.LIKELY, confidence = 0.6)
        assertTrue(SourceMapper.changed(close, sure))
        // A sure full video is never swapped for a close match of another one.
        assertFalse(SourceMapper.changed(sure, close.copy(videoId = "BBBBBBBBBBB")))
        assertTrue(SourceMapper.changed(sure.copy(title = ""), sure))
    }

    @Test fun thePassageAroundAPlaceHasEnoughWords() {
        val ws = (0 until 100).map { SourceAlign.Word("w$it", it * 0.5) }
        val r = SourceMapper.passage(ws, 10.0)
        assertNotNull(r)
        assertTrue(r.first <= 20 && r.last >= 20 + 14)
        assertTrue(SourceMapper.passage(ws.take(3), 0.0).isEmpty())
    }

    @Test fun captionsAreTrimmedOldestFirst() {
        val dir = Files.createTempDirectory("caps").toFile()
        val c = CaptionCache(dir)
        c.put("old", listOf(app.obsi.core.data.Cue(0.0, 1.0, "x".repeat(500))))
        dir.listFiles()!!.single().setLastModified(System.currentTimeMillis() - 60_000)
        c.put("new", listOf(app.obsi.core.data.Cue(0.0, 1.0, "y".repeat(500))))
        c.trim(maxBytes = 700)
        assertNull(c.get("old"))
        assertNotNull(c.get("new"))
        dir.deleteRecursively()
    }
}
