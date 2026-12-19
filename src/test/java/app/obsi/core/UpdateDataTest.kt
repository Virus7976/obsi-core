package app.obsi.core

import app.obsi.core.update.SelfUpdate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** An update on mobile data says what it costs, and an APK already on the phone is not fetched again. */
class UpdateDataTest {
    @Test fun wifiSaysNothing() {
        assertNull(SelfUpdate.dataNote(48_000_000, metered = false))
    }

    @Test fun mobileDataNamesTheSizeInWholeMegabytes() {
        assertEquals("On mobile data: this uses about 48 MB.", SelfUpdate.dataNote(47_600_000, metered = true))
    }

    @Test fun mobileDataWithNoKnownSizeStillWarns() {
        assertEquals("On mobile data: this download uses your data.", SelfUpdate.dataNote(0, metered = true))
    }

    @Test fun onlyAWholeFileCountsAsDownloaded() {
        assertTrue(SelfUpdate.alreadyDownloaded(fileLength = 1234, size = 1234))
        assertFalse("half a file", SelfUpdate.alreadyDownloaded(fileLength = 600, size = 1234))
        assertFalse("no file", SelfUpdate.alreadyDownloaded(fileLength = 0, size = 1234))
        assertFalse("size unknown: download to be safe", SelfUpdate.alreadyDownloaded(fileLength = 0, size = 0))
    }
}
