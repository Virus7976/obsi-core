package app.obsi.core.export

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.zip.ZipFile

/** A zip that leaves out what could not be fetched, and failures said in plain words. */
class ExportPartialTest {
    private fun unzip(bytes: ByteArray): Map<String, String> {
        val f = File.createTempFile("partial", ".zip")
        try {
            f.writeBytes(bytes)
            ZipFile(f).use { z -> return z.entries().toList().associate { e -> e.name to z.getInputStream(e).readBytes().toString(Charsets.UTF_8) } }
        } finally {
            f.delete()
        }
    }

    @Test fun aFailedOptionalEntryIsLeftOutAndTheRestIsSaved() = runBlocking {
        val out = ByteArrayOutputStream()
        val report = ExportZip.write(out, listOf(
            ExportZip.Entry.text("index.md", "# Course"),
            ExportZip.Entry("01 Intro.mp4") { it.write("video one".toByteArray()) }.optional("lesson:1"),
            // Fails half way: nothing of it may reach the zip.
            ExportZip.Entry("02 Basics.mp4") { it.write("half".toByteArray()); throw IOException("The server refused the download (403). The link may have expired.") }.optional("lesson:2"),
            ExportZip.Entry("02 Basics.md") { it.write("notes".toByteArray()); throw UnknownHostException("rr3---sn.googlevideo.com") }.optional("file:02 Basics.md"),
            ExportZip.Entry("03 More.mp4") { it.write("video three".toByteArray()) }.optional("lesson:3"),
        ))
        val files = unzip(out.toByteArray())
        assertEquals(setOf("index.md", "01 Intro.mp4", "03 More.mp4"), files.keys)
        assertEquals("video three", files["03 More.mp4"])
        assertEquals(listOf("lesson:2", "file:02 Basics.md"), report.skippedTags)
        assertEquals(listOf("index.md", "01 Intro.mp4", "03 More.mp4"), report.written)
        assertEquals("The server refused the download (403). The link may have expired.", report.skipped[0].why)
        assertEquals("No connection. Check your internet and try again.", report.skipped[1].why)
    }

    @Test fun aFailedRequiredEntryStopsTheZip() = runBlocking {
        try {
            ExportZip.write(ByteArrayOutputStream(), listOf(ExportZip.Entry("a.md") { throw IOException("boom") }))
            fail("a required entry that fails stops the zip")
        } catch (e: IOException) {
            assertEquals("boom", e.message)
        }
    }

    @Test fun failuresAreSaidPlainly() {
        assertEquals("No connection. Check your internet and try again.", ExportErrors.plain(UnknownHostException("rr3---sn-ab5l6n7s.googlevideo.com")))
        // Deep in the causes: a download that kept failing for want of a signal.
        val kept = ChunkDownload.Failed("The download kept failing: Unable to resolve host.", null, IOException("x", UnknownHostException("h")))
        assertEquals("No connection. Check your internet and try again.", ExportErrors.plain(kept))
        assertEquals("The server took too long to answer. Try again.", ExportErrors.plain(SocketTimeoutException("timeout")))
        assertEquals("The phone is out of space. Free some up and try again.", ExportErrors.plain(IOException("write failed: ENOSPC (No space left on device)")))
        assertEquals("The file is not there any more (404).", ExportErrors.plain(ChunkDownload.Failed("The file is not there any more (404).", 404)))
        assertEquals("The server refused (500).", ExportErrors.plain(IOException("HTTP 500")))
        assertEquals("Could not save the note.", ExportErrors.plain(IllegalStateException("Could not save the note.")))
        val blank = ExportErrors.plain(IllegalStateException())
        assertTrue(blank, blank.startsWith("Something went wrong"))
        assertTrue(ExportErrors.plain(RuntimeException("x".repeat(400))).startsWith("Something went wrong"))
    }
}
