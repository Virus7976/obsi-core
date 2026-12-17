package app.obsi.core

import app.obsi.core.data.TimeCounter
import org.junit.Assert.assertEquals
import org.junit.Test

/** Listening and reading at once count once; listening alone (screen off) counts too. */
class TimeCountTest {
    private val added = ArrayList<Pair<Int, String>>()
    private val c = TimeCounter { sec, item -> added += sec to item }
    private val total get() = added.sumOf { it.first }

    @Test fun listeningAloneCounts() {
        c.begin("listen", "Book", 0)
        c.count(15_000)
        c.end("listen", 40_500)
        assertEquals(40, total)
        assertEquals("Book", added.last().second)
    }

    @Test fun readerAndListenAtOnceCountOnce() {
        c.begin("screen", "Book", 0)
        c.begin("listen", "Book", 10_000)
        c.count(30_000)
        c.end("screen", 50_000)
        c.end("listen", 60_000)
        assertEquals(60, total)
    }

    @Test fun nothingBusyCountsNothing() {
        c.begin("listen", "A", 0)
        c.end("listen", 5_000)
        c.count(100_000)
        c.end("listen", 200_000)
        c.begin("listen", "A", 300_000)
        c.end("listen", 302_000)
        assertEquals(7, total)
    }
}
