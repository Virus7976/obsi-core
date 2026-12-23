package app.obsi.core

import app.obsi.core.nfc.NdefCodec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The bytes on an NFC tag: building the Obsi message, reading it back, and reading tags made by other apps. */
class NdefCodecTest {
    @Test fun obsiMessageRoundTrips() {
        val bytes = NdefCodec.obsiMessage("abc123defg", "app.obsitime")
        val read = NdefCodec.read(bytes)
        assertEquals("abc123defg", read.obsiId)
        assertEquals("app.obsitime", read.pkg)
        assertNull(read.link)
        assertFalse(read.empty)
    }

    @Test fun obsiMessageFitsTheSmallestStickers() {
        // NTAG213 holds 137 bytes of NDEF.
        assertTrue(NdefCodec.obsiMessage("abcdefghij", "app.marginalia").size < 100)
    }

    @Test fun headerFlagsAreRight() {
        val bytes = NdefCodec.obsiMessage("x", "p")
        // First record: message begin, short, well known.
        assertEquals(0x91, bytes[0].toInt() and 0xFF)
        val records = NdefCodec.parse(bytes)!!
        assertEquals(2, records.size)
        assertEquals("U", records[0].typeText)
        assertEquals("android.com:pkg", records[1].typeText)
    }

    @Test fun withoutAPackageThereIsNoAppRecord() {
        val records = NdefCodec.parse(NdefCodec.obsiMessage("abc", null))!!
        assertEquals(1, records.size)
        // One record: begin and end both set.
        assertEquals(0xD1, NdefCodec.encode(records)[0].toInt() and 0xFF)
    }

    @Test fun uriPrefixesShortenAndExpand() {
        val r = NdefCodec.uriRecord("https://www.example.com/a")
        assertEquals(2, r.payload[0].toInt())
        assertEquals("https://www.example.com/a", NdefCodec.uriOf(r))
        assertEquals(0, NdefCodec.uriRecord("obsi://nfc/abc").payload[0].toInt())
    }

    @Test fun aForeignUrlTagGivesItsLink() {
        val bytes = NdefCodec.encode(listOf(NdefCodec.uriRecord("https://example.com/menu")))
        val read = NdefCodec.read(bytes)
        assertNull(read.obsiId)
        assertEquals("https://example.com/menu", read.link)
    }

    @Test fun smartPosterLinkIsFound() {
        val inner = NdefCodec.encode(listOf(NdefCodec.uriRecord("https://example.com/p")))
        val sp = NdefCodec.Record(NdefCodec.TNF_WELL_KNOWN, "Sp".toByteArray(), inner)
        assertEquals("https://example.com/p", NdefCodec.read(NdefCodec.encode(listOf(sp))).link)
    }

    @Test fun longPayloadUsesTheLongForm() {
        val big = ByteArray(300) { 'a'.code.toByte() }
        val r = NdefCodec.Record(NdefCodec.TNF_EXTERNAL, "x:y".toByteArray(), big)
        val back = NdefCodec.parse(NdefCodec.encode(listOf(r)))!!.single()
        assertArrayEquals(big, back.payload)
    }

    @Test fun recordIdSurvives() {
        val r = NdefCodec.Record(NdefCodec.TNF_WELL_KNOWN, "U".toByteArray(), byteArrayOf(0, 'a'.code.toByte()), id = byteArrayOf(7, 8))
        assertArrayEquals(byteArrayOf(7, 8), NdefCodec.parse(NdefCodec.encode(listOf(r)))!!.single().id)
    }

    @Test fun brokenBytesGiveNullNotACrash() {
        assertNull(NdefCodec.parse(byteArrayOf(0x91.toByte(), 1, 50, 'U'.code.toByte(), 0)))
        assertNull(NdefCodec.parse(byteArrayOf(0x91.toByte())))
        val read = NdefCodec.read(byteArrayOf(1, 2, 3))
        assertNull(read.obsiId)
        assertTrue(read.empty)
        assertTrue(NdefCodec.read(null).empty)
    }

    @Test fun linkIds() {
        assertEquals("abc", NdefCodec.idOf("obsi://nfc/abc"))
        assertEquals("abc", NdefCodec.idOf("OBSI://NFC/abc?a=Time"))
        assertNull(NdefCodec.idOf("obsi://nfc/"))
        assertNull(NdefCodec.idOf("https://nfc/abc"))
        assertNull(NdefCodec.idOf("obsi://nfc/a b"))
    }

    @Test fun hardwareIdsAsHex() {
        assertEquals("04A2FF", NdefCodec.hex(byteArrayOf(0x04, 0xA2.toByte(), 0xFF.toByte())))
        assertEquals("04:A2:FF", NdefCodec.pretty("04a2ff"))
        assertEquals("", NdefCodec.hex(null))
    }
}
