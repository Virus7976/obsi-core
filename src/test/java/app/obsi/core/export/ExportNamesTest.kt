package app.obsi.core.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportNamesTest {
    @Test fun fileNameDropsMarksAPhoneRefuses() {
        assertEquals("Dune Part 1 notes.md", ExportNames.fileName("Dune: Part 1 / notes", "md"))
        assertEquals("a b.txt", ExportNames.fileName("a\n\tb", ".TXT"))
        assertEquals("What is it.pdf", ExportNames.fileName("What is it?", "pdf"))
    }

    @Test fun fileNameNeverBlankAndNeverDoubled() {
        assertEquals("Export.md", ExportNames.fileName("  ///  ", "md"))
        assertEquals("Export.md", ExportNames.fileName("", "md"))
        assertEquals("Lecture 3.mp4", ExportNames.fileName("Lecture 3.mp4", "mp4"))
        assertEquals("Notes", ExportNames.fileName("Notes", ""))
        // Trailing dots make a name Windows cannot open.
        assertEquals("Wait.txt", ExportNames.fileName("Wait...", "txt"))
    }

    @Test fun longTitlesCutOnAWord() {
        val title = (1..40).joinToString(" ") { "word$it" }
        val name = ExportNames.fileName(title, "epub")
        assertTrue(name.endsWith(".epub"))
        val base = name.removeSuffix(".epub")
        assertTrue(base.length <= ExportNames.MAX_BASE)
        assertTrue("cut on a word: $base", title.startsWith(base) && title[base.length] == ' ')
    }

    @Test fun mimeAndExtGoBothWays() {
        for (ext in listOf("md", "txt", "html", "csv", "json", "ics", "srt", "vtt", "pdf", "epub", "zip", "obsi", "mp4", "webm", "m4a", "jpg", "png")) {
            val mime = ExportNames.mime(ext)
            assertTrue("$ext has a type", mime != "application/octet-stream")
            assertEquals(ext, ExportNames.ext(mime))
        }
        assertEquals("application/octet-stream", ExportNames.mime("weird"))
        assertEquals("application/vnd.obsi+zip", ExportNames.mime(".OBSI"))
    }

    @Test fun sizesReadLikePeopleSayThem() {
        assertNull(ExportNames.size(null))
        assertNull(ExportNames.size(-1))
        assertEquals("512 bytes", ExportNames.size(512))
        assertEquals("1.5 KB", ExportNames.size(1500))
        assertEquals("84 MB", ExportNames.size(84_000_000))
        assertEquals("4.5 MB", ExportNames.size(4_500_000))
        assertEquals("1 GB", ExportNames.size(1_000_000_000))
        assertEquals("1.2 GB", ExportNames.size(1_234_000_000))
        assertEquals("about 15 MB", ExportNames.aboutSize(128_000, 937.5))
        assertNull(ExportNames.aboutSize(null, 10.0))
    }

    @Test fun uniqueNamesCountUp() {
        assertEquals("a.md", ExportNames.unique("a.md", setOf("b.md")))
        assertEquals("a (2).md", ExportNames.unique("a.md", setOf("A.md")))
        assertEquals("a (3).md", ExportNames.unique("a.md", setOf("a.md", "a (2).md")))
        assertEquals("index (2)", ExportNames.unique("index", setOf("index")))
    }

    @Test fun downloadsFolderAndClock() {
        assertEquals("Download/Obsi/ObsiTube/", ExportNames.downloadsFolder("ObsiTube"))
        assertEquals("Download/Obsi/Obsi/", ExportNames.downloadsFolder(" / "))
        assertEquals("0:05", ExportNames.clock(5.9))
        assertEquals("12:04", ExportNames.clock(724.0))
        assertEquals("1:02:03", ExportNames.clock(3723.0))
        assertEquals("0:00", ExportNames.clock(-3.0))
    }
}
