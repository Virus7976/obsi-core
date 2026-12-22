package app.obsi.core

import app.obsi.core.data.SavedLinks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Saved lists from other read-later apps, as their exports really look. */
class SavedLinksTest {
    @Test fun pocketCsv() {
        val csv = "title,url,time_added,cursor,tags,status\r\n" +
            "\"Hello, world\",https://a.com/1,1700000000,,news|tech,unread\r\n" +
            "Old one,https://b.com/2,1600000000,,,archive\r\n"
        val f = SavedLinks.readText("part_000000.csv", csv)
        assertEquals("Pocket", f.from)
        assertEquals(2, f.links.size)
        val a = f.links[0]
        assertEquals("Hello, world", a.title)
        assertEquals(listOf("news", "tech"), a.tags)
        assertEquals(1_700_000_000_000L, a.addedAt)
        assertFalse(a.done)
        assertTrue(f.links[1].done)
        assertEquals(1, f.toRead)
    }

    @Test fun instapaperCsvFolderBecomesATag() {
        val csv = "URL,Title,Selection,Folder,Timestamp\n" +
            "https://a.com/x,A,,Unread,1700000000\n" +
            "https://b.com/y,B,,Archive,1700000001\n" +
            "https://c.com/z,C,,Cooking,1700000002\n"
        val f = SavedLinks.readText("instapaper-export.csv", csv)
        assertEquals("Instapaper", f.from)
        assertEquals(emptyList<String>(), f.links[0].tags)
        assertTrue(f.links[1].done)
        assertEquals(listOf("Cooking"), f.links[2].tags)
        assertFalse(f.links[2].done)
    }

    @Test fun readwiseCsvSkipsFeedPosts() {
        val csv = "Title,URL,ID,Document tags,Saved date,Reading progress,Location,Seen\n" +
            "One,https://a.com/1,1,\"['x', 'y']\",2024-01-02 10:11:12+00:00,0.1,later,True\n" +
            "Two,https://a.com/2,2,,2024-01-03 10:11:12+00:00,1,archive,True\n" +
            "Feed,https://a.com/3,3,,2024-01-04 10:11:12+00:00,0,feed,False\n"
        val f = SavedLinks.readText("export.csv", csv)
        assertEquals("Readwise", f.from)
        assertEquals(2, f.links.size)
        assertEquals(listOf("x", "y"), f.links[0].tags)
        assertEquals(java.time.Instant.parse("2024-01-02T10:11:12Z").toEpochMilli(), f.links[0].addedAt)
        assertTrue(f.links[1].done)
    }

    @Test fun omnivoreZip() {
        val json = """[{"id":"1","slug":"s","title":"Omni","url":"https://o.com/a","state":"Archived","labels":["read-later","ai"],"savedAt":"2024-05-01T12:00:00.000Z","readingProgress":100},
                       {"id":"2","slug":"t","title":"Two","url":"https://o.com/b","state":"Succeeded","labels":[],"savedAt":"2024-05-02T12:00:00.000Z","readingProgress":5}]"""
        val page = "<html><body><a href='https://elsewhere.com/x'>a link inside a saved page</a></body></html>"
        val f = SavedLinks.read("omnivore.zip", zip(mapOf("metadata_0_to_2.json" to json, "content/s.html" to page)))
        assertEquals("Omnivore", f.from)
        assertEquals(listOf("https://o.com/a", "https://o.com/b"), f.links.map { it.url })
        assertTrue(f.links[0].done)
        assertEquals(listOf("read-later", "ai"), f.links[0].tags)
        assertFalse(f.links[1].done)
    }

    @Test fun pocketOldHtmlAndBookmarks() {
        val html = """<!DOCTYPE html><html><head><title>Pocket Export</title></head><body>
            <h1>Unread</h1><ul><li><a href="https://a.com/1" time_added="1700000000" tags="x,y">First</a></li></ul>
            <h1>Read Archive</h1><ul><li><a href="https://a.com/2" time_added="1600000000" tags="">Second</a></li></ul></body></html>"""
        val f = SavedLinks.readText("ril_export.html", html)
        assertEquals("Pocket", f.from)
        assertFalse(f.links[0].done)
        assertEquals(listOf("x", "y"), f.links[0].tags)
        assertTrue(f.links[1].done)

        val marks = """<!DOCTYPE NETSCAPE-Bookmark-file-1><DL><p><DT><H3>Bar</H3><DL><p>
            <DT><A HREF="https://b.com/" ADD_DATE="1700000000">B</A><DT><A HREF="javascript:void(0)">no</A></DL></DL>"""
        val b = SavedLinks.readText("bookmarks.html", marks)
        assertEquals("your bookmarks", b.from)
        assertEquals(listOf("https://b.com/"), b.links.map { it.url })
    }

    @Test fun plainListAndDuplicates() {
        val f = SavedLinks.readText("links.txt", "Read https://a.com/x.\nhttps://a.com/x/\nhttps://b.com/y, then sleep")
        assertEquals(listOf("https://a.com/x", "https://b.com/y"), f.links.map { it.url })
    }

    @Test fun csvQuotesAndLineBreaks() {
        val rows = SavedLinks.csvRows("a,b\n\"one\nline, two\",\"say \"\"hi\"\"\"\n")
        assertEquals(listOf("one\nline, two", "say \"hi\""), rows[1])
    }

    @Test fun datesAndTags() {
        assertEquals(1_700_000_000_000L, SavedLinks.date("1700000000"))
        assertEquals(1_700_000_000_000L, SavedLinks.date("1700000000000"))
        assertEquals(0L, SavedLinks.date("soon"))
        assertEquals(listOf("a", "b"), SavedLinks.splitTags("a|b"))
        assertEquals(listOf("a b", "c"), SavedLinks.splitTags("a b, c"))
    }

    private fun zip(files: Map<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z -> files.forEach { (n, t) -> z.putNextEntry(ZipEntry(n)); z.write(t.toByteArray()); z.closeEntry() } }
        return out.toByteArray()
    }
}
