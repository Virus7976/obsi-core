package app.obsi.core.export

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

class MediaZipTest {
    @Test fun whatFitsTogether() {
        assertEquals(MediaJoin.Container.Mp4, MediaJoin.container("avc1.64001F", "mp4a.40.2", 30))
        assertEquals(MediaJoin.Container.Mp4, MediaJoin.container("video/avc", "audio/mp4a-latm", 30))
        assertEquals(MediaJoin.Container.Mp4, MediaJoin.container("video/mp4; codecs=\"avc1.4d401f\"", "audio/mp4; codecs=\"mp4a.40.2\"", 30))
        assertEquals(MediaJoin.Container.WebM, MediaJoin.container("vp9", "opus", 30))
        assertEquals(MediaJoin.Container.WebM, MediaJoin.container("video/webm; codecs=\"vp09.00.40.08\"", "audio/webm; codecs=\"opus\"", 30))
        assertNull("VP9 with AAC fits no file", MediaJoin.container("vp9", "mp4a.40.2", 30))
        assertNull("AV1 into MP4 needs Android 14", MediaJoin.container("av01.0.08M.08", "mp4a.40.2", 33))
        assertEquals(MediaJoin.Container.Mp4, MediaJoin.container("av01.0.08M.08", "mp4a.40.2", 34))
        assertEquals(MediaJoin.Container.Mp4, MediaJoin.container(null, "mp4a.40.2", 30))
        assertEquals(MediaJoin.Container.WebM, MediaJoin.container(null, "opus", 30))
        assertNull(MediaJoin.container(null, null, 30))
        assertEquals("m4a", MediaJoin.Container.Mp4.audioExt)
    }

    @Test fun zipStoresMediaAndCompressesText() = runBlocking {
        val video = File.createTempFile("lesson", ".mp4").apply { writeBytes(ByteArray(5000) { (it % 7).toByte() }) }
        try {
            val out = ByteArrayOutputStream()
            var last = 0f
            ExportZip.write(out, listOf(
                ExportZip.Entry.text("index.md", "# Course\n".repeat(200)),
                ExportZip.Entry.file("Lesson 1/video.mp4", video),
                ExportZip.Entry.text("index.md", "again"),
                ExportZip.Entry.bytes("../../escape.txt", "x".toByteArray()),
                ExportZip.Entry.text("Bad: name?/notes.md", "n"),
            )) { last = it }
            assertEquals(1f, last)
            val f = File.createTempFile("course", ".zip").apply { writeBytes(out.toByteArray()) }
            try {
                ZipFile(f).use { z ->
                    val names = z.entries().toList().map { it.name }
                    assertEquals(listOf("index.md", "Lesson 1/video.mp4", "index (2).md", "escape.txt", "Bad name/notes.md"), names)
                    assertEquals(ZipEntry.STORED, z.getEntry("Lesson 1/video.mp4").method)
                    assertEquals(ZipEntry.DEFLATED, z.getEntry("index.md").method)
                    assertEquals(5000, z.getInputStream(z.getEntry("Lesson 1/video.mp4")).readBytes().size)
                    assertEquals("again", z.getInputStream(z.getEntry("index (2).md")).readBytes().decodeToString())
                }
            } finally { f.delete() }
        } finally { video.delete() }
    }

    @Test fun aMissingFileIsNeverAnEmptyEntry() = runBlocking {
        val gone = File.createTempFile("gone", ".mp4").apply { delete() }
        val out = ByteArrayOutputStream()
        val report = ExportZip.write(out, listOf(
            ExportZip.Entry.text("index.md", "# Course"),
            ExportZip.Entry.file("Lesson 1/video.mp4", gone).optional("l1"),
        ))
        assertEquals(listOf("index.md"), report.written)
        assertEquals(listOf("l1"), report.skippedTags)
        val f = File.createTempFile("course", ".zip").apply { writeBytes(out.toByteArray()) }
        try {
            ZipFile(f).use { z -> assertEquals(listOf("index.md"), z.entries().toList().map { it.name }) }
        } finally { f.delete() }
        // Not optional: the zip stops with an error.
        val failed = runCatching { ExportZip.write(ByteArrayOutputStream(), listOf(ExportZip.Entry.file("notes.md", gone))) }
        assertTrue(failed.exceptionOrNull() is FileNotFoundException)
    }

    @Test fun cleanPaths() {
        assertEquals("a/b.txt", ExportZip.cleanPath("/a/./b.txt"))
        assertEquals("file", ExportZip.cleanPath("../.."))
        assertTrue(ExportZip.stored("x.MP4"))
    }
}
