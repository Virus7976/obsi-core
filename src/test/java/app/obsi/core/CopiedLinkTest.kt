package app.obsi.core

import app.obsi.core.share.CopiedLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The dot on Add for a link you just copied: when it shows, and what gets filled in. */
class CopiedLinkTest {
    @Test fun newPhonesGoByThePhonesGuess() {
        assertTrue(CopiedLink.offer(34, true, stamp = 20, seen = 10, score = 0.9f, text = null))
        assertFalse(CopiedLink.offer(34, true, stamp = 20, seen = 10, score = 0.1f, text = null))
        // Not sorted out yet: no dot rather than a wrong one.
        assertFalse(CopiedLink.offer(34, true, stamp = 20, seen = 10, score = null, text = null))
    }

    @Test fun olderPhonesReadTheWords() {
        assertTrue(CopiedLink.offer(29, true, 20, 10, null, "look https://a.test/x"))
        assertFalse(CopiedLink.offer(29, true, 20, 10, null, "just words"))
    }

    @Test fun eachCopyIsOfferedOnce() {
        assertFalse(CopiedLink.offer(34, true, stamp = 10, seen = 10, score = 1f, text = null))
        assertFalse(CopiedLink.offer(34, false, stamp = 20, seen = 10, score = 1f, text = null))
    }

    @Test fun findsTheAddress() {
        assertEquals("https://a.test/x", CopiedLink.find("Read this: https://a.test/x."))
        assertEquals("https://en.wikipedia.org/wiki/Fall_(2022_film)", CopiedLink.find("https://en.wikipedia.org/wiki/Fall_(2022_film)"))
        assertNull(CopiedLink.find("no link"))
        assertNull(CopiedLink.find(null))
    }
}
