package app.obsi.core.time

import app.obsi.core.ObsiApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Auto track's message from an app to ObsiTime: what it carries, who it is from, and when it is sent again. */
class TimeShareSeenTest {
    private val seen = Seen(
        ObsiApp.Read, Seen.Kind.Article, "a1", "Rome", "Wikipedia", "en.wikipedia.org", "", listOf("history", "latin"),
        active = true, at = 123L,
    )

    @Test fun roundTripKeepsEveryValue() {
        val values = TimeShare.seenValues(seen)
        assertEquals(seen, TimeShare.seenFrom({ values[it] }, ObsiApp.Read))
    }

    @Test fun theAppIsTheCallersNeverTheMessages() {
        val values = TimeShare.seenValues(seen)
        assertEquals("Read", values["app"])
        val got = TimeShare.seenFrom({ values[it] }, ObsiApp.Tube)!!
        assertEquals(ObsiApp.Tube, got.app)
        assertEquals(seen.copy(app = ObsiApp.Tube), got)
    }

    @Test fun aMessageWithNoKindOrIdIsDropped() {
        val values = TimeShare.seenValues(seen)
        assertNull(TimeShare.seenFrom({ if (it == "kind") null else values[it] }, ObsiApp.Read))
        assertNull(TimeShare.seenFrom({ if (it == "kind") "Movie" else values[it] }, ObsiApp.Read))
        assertNull(TimeShare.seenFrom({ if (it == "id") "" else values[it] }, ObsiApp.Read))
    }

    @Test fun missingValuesReadAsEmpty() {
        val got = TimeShare.seenFrom({ mapOf<String, Any>("kind" to "Video", "id" to "v1")[it] }, ObsiApp.Tube)!!
        assertEquals(Seen(ObsiApp.Tube, Seen.Kind.Video, "v1", "", "", active = false, at = 0L), got)
    }

    @Test fun sendsOnlyANewItemOrAPlayPauseChange() {
        assertTrue(TimeShare.shouldSend(null, seen))
        val last = TimeShare.seenKey(seen)
        // A new title, new tags or a later time: the same thing, nothing to send.
        assertFalse(TimeShare.shouldSend(last, seen.copy(title = "Rome (city)", tags = emptyList(), at = 999L)))
        assertTrue(TimeShare.shouldSend(last, seen.copy(active = false)))
        assertTrue(TimeShare.shouldSend(last, seen.copy(id = "a2")))
        assertFalse(TimeShare.shouldSend(null, seen.copy(id = " ")))
    }
}
