package app.obsi.core.export

import app.obsi.core.ObsiApp
import app.obsi.core.data.Highlight
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ObsiFileTest {
    private val hl = listOf(
        Highlight("a", 12.0, 15.5, "Fear is the mind-killer", note = "say it", color = 2, w0 = 3, w1 = 7, createdAt = 99, tags = listOf("dune")),
        Highlight("b", 30.0, 31.0, "Second"),
    )

    private fun item() = ObsiFile.Item(
        app = ObsiFile.appKey(ObsiApp.Tube), kind = "video", id = "dQw4w9WgXcQ", url = "https://youtu.be/dQw4w9WgXcQ",
        title = "A talk", author = "Someone", place = ObsiFile.Place(sec = 42.5), highlights = hl, notes = "Good one", tags = listOf("talks"),
    )

    @Test fun roundTripKeepsEverything() {
        val thumb = byteArrayOf(1, 2, 3, 4, 5)
        val out = ByteArrayOutputStream()
        ObsiFile.write(out, item(), listOf(ObsiFile.Asset.bytes("../../thumb.jpg", thumb), ObsiFile.Asset.bytes("thumb.jpg", byteArrayOf(9))))
        val dir = Files.createTempDirectory("obsi").toFile()
        try {
            val pack = ObsiFile.read(ByteArrayInputStream(out.toByteArray()), dir)
            assertNotNull(pack)
            val it = pack!!.item
            assertEquals("obsitube", it.app)
            assertEquals(ObsiApp.Tube, it.target)
            assertEquals("video", it.kind)
            assertEquals("dQw4w9WgXcQ", it.id)
            assertEquals(42.5, it.place!!.sec!!, 0.0)
            assertEquals(hl, it.highlights)
            assertEquals("Good one", it.notes)
            assertEquals(listOf("talks"), it.tags)
            assertTrue(it.made > 0)
            assertEquals(ObsiFile.VERSION, it.version)
            // Names cleaned to plain file names, and the second one made unique.
            assertEquals(listOf("thumb.jpg", "thumb (2).jpg"), it.assets)
            assertArrayEquals(thumb, pack.assets["thumb.jpg"]!!.readBytes())
            assertArrayEquals(byteArrayOf(9), pack.assets["thumb (2).jpg"]!!.readBytes())
            assertTrue(dir.listFiles()!!.all { f -> f.parentFile.canonicalFile == dir.canonicalFile })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun readsWithoutAssetsFolder() {
        val out = ByteArrayOutputStream()
        ObsiFile.write(out, item(), listOf(ObsiFile.Asset.bytes("cover.png", byteArrayOf(1))))
        val pack = ObsiFile.read(ByteArrayInputStream(out.toByteArray()))
        assertNotNull(pack)
        assertTrue(pack!!.assets.isEmpty())
        assertEquals(listOf("cover.png"), pack.item.assets)
    }

    @Test fun hostileZipStaysInItsFolder() {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.putNextEntry(ZipEntry("obsi.json")); z.write(ObsiFile.toJson(item()).toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("../../evil.sh")); z.write("x".toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("/abs/..")); z.write("y".toByteArray()); z.closeEntry()
        }
        val root = Files.createTempDirectory("obsiroot").toFile()
        val dir = File(root, "assets")
        try {
            val pack = ObsiFile.read(ByteArrayInputStream(out.toByteArray()), dir)!!
            assertTrue(pack.assets.keys.containsAll(listOf("evil.sh", "asset")))
            assertFalse(File(root, "evil.sh").exists())
            assertFalse(File(root.parentFile, "evil.sh").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun notAnObsiFile() {
        assertNull(ObsiFile.read(ByteArrayInputStream("not a zip".toByteArray())))
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z -> z.putNextEntry(ZipEntry("obsi.json")); z.write("{\"app\":\"\",\"kind\":\"x\",\"id\":\"y\"}".toByteArray()); z.closeEntry() }
        assertNull("no app: not one", ObsiFile.read(ByteArrayInputStream(out.toByteArray())))
    }

    @Test fun newerFilesStillRead() {
        val json = """{"app":"obsiread","kind":"article","id":"x1","version":7,"shiny":{"a":1},"place":{"word":120,"later":true}}"""
        val it = ObsiFile.fromJson(json)!!
        assertEquals(ObsiApp.Read, it.target)
        assertEquals(120, it.place!!.word)
        assertEquals(7, it.version)
    }

    @Test fun appKeys() {
        assertEquals("obsitube", ObsiFile.appKey(ObsiApp.Tube))
        assertEquals("obsilearn", ObsiFile.appKey(ObsiApp.Learn))
        assertEquals(ObsiApp.Learn, ObsiFile.appOf("ObsiLearn"))
        assertEquals(ObsiApp.Read, ObsiFile.appOf("app.obsiread"))
        assertNull(ObsiFile.appOf("notepad"))
        assertEquals("evil.sh", ObsiFile.safeName("..\\..\\evil.sh"))
        assertEquals("asset", ObsiFile.safeName("../.."))
    }
}
