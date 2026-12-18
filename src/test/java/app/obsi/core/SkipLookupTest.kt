package app.obsi.core

import org.junit.Assert.assertEquals
import org.junit.Test

class SkipLookupTest {
    @Test fun lettersInSkippedRangesAreFound() {
        val d = app.obsi.core.data.TranscriptDoc("abcdefghij", emptyList(), emptyList(), emptyList(), emptyList(), skip = listOf(6..7, 1..2, 2..3, 9..9))
        val out = (0..9).filter { d.skipped(it) }
        assertEquals(listOf(1, 2, 3, 6, 7, 9), out)
    }
}
