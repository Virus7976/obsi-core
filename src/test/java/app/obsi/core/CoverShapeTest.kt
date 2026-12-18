package app.obsi.core

import app.obsi.core.data.Epub
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoverShapeTest {
    private fun png(w: Int, h: Int) = ByteArray(24).also {
        byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte()).copyInto(it)
        for (k in 0..3) { it[16 + k] = (w shr (24 - 8 * k)).toByte(); it[20 + k] = (h shr (24 - 8 * k)).toByte() }
    }

    @Test fun readsPngSize() = assertEquals(600 to 900, Epub.pictureSize(png(600, 900)))

    @Test fun readsJpegSize() {
        val b = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xC0.toByte(), 0, 17, 8, 0x03, 0x20, 0x02, 0x58, 0, 0, 0, 0, 0, 0, 0, 0, 0)
        assertEquals(600 to 800, Epub.pictureSize(b))
    }

    @Test fun onlyTallBigPicturesAreCovers() {
        assertTrue(Epub.looksLikeCover(600 to 900))
        assertFalse(Epub.looksLikeCover(800 to 300))
        assertFalse(Epub.looksLikeCover(100 to 150))
        assertTrue(Epub.looksLikeCover(null))
    }
}
