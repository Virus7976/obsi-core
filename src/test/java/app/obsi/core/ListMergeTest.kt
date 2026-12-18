package app.obsi.core

import app.obsi.core.data.ListTree
import app.obsi.core.data.Opml
import app.obsi.core.data.PlayQueue
import app.obsi.core.data.Playlist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ListMergeTest {
    private fun p(id: String, title: String, vararg v: String) = Playlist(id, title, videoIds = v.toList())

    @Test fun renameOntoATakenNameMerges() {
        val lists = listOf(p("a", "A", "1", "2"), p("b", "B", "2", "3"))
        val out = ListTree.renamed(lists, "A", "b")
        assertEquals(1, out.size)
        assertEquals("B", out[0].title)
        assertEquals(listOf("2", "3", "1"), out[0].videoIds)
    }

    @Test fun moveTakesInsideListsAndMergesEach() {
        val lists = listOf(p("w", "Work/Ideas", "1"), p("h", "Home/Ideas", "2"), p("x", "Work/Old", "3"))
        val out = ListTree.renamed(lists, "Work", "Home")
        assertEquals(listOf("Home/Ideas", "Home/Old"), out.map { it.title })
        assertEquals(listOf("2", "1"), out.first { it.title == "Home/Ideas" }.videoIds)
    }

    @Test fun plainRenameKeepsEverything() {
        val lists = listOf(p("a", "A", "1"), p("b", "A/B", "2"))
        assertEquals(listOf("C", "C/B"), ListTree.renamed(lists, "A", "C").map { it.title })
        // Into itself is refused.
        assertEquals(lists, ListTree.renamed(lists, "A", "A/B/C"))
    }

    @Test fun removedTakesTheFolderAndItsLists() {
        val lists = listOf(p("a", "Work/One"), p("b", "Work/Two"), p("c", "Workshop"), p("d", "Home"))
        assertEquals(listOf("Workshop", "Home"), ListTree.removed(lists, "work").map { it.title })
    }

    @Test fun findIgnoresCaseAndSlashes() {
        val lists = listOf(p("a", "Work/Research"))
        assertEquals("a", ListTree.find(lists, " work//research/ ")?.id)
        assertNull(ListTree.find(lists, "Work"))
    }

    @Test fun queueMove() {
        val q = listOf("a", "b", "c", "d")
        assertEquals(listOf("c", "a", "b", "d"), PlayQueue.moved(q, "c", 0))
        assertEquals(listOf("b", "c", "d", "a"), PlayQueue.moved(q, "a", Int.MAX_VALUE))
        assertEquals(listOf("a", "c", "b", "d"), PlayQueue.moved(q, "c", 1))
        assertEquals(q, PlayQueue.moved(q, "z", 0))
    }

    @Test fun opmlReadsNestedOutlines() {
        val text = """<?xml version="1.0"?>
<opml version="2.0"><head><title>x</title></head><body>
<outline text="Tech">
  <outline type="rss" text="A &amp; B" xmlUrl="https://a.com/feed"/>
  <outline type="rss" title="Bee" text="b" xmlURL="https://b.com/rss"/>
</outline>
<outline type="rss" text="dup" xmlUrl="https://a.com/feed"/>
<outline text="not a feed" htmlUrl="https://c.com"/>
</body></opml>"""
        assertEquals(listOf(Opml.Entry("A & B", "https://a.com/feed"), Opml.Entry("Bee", "https://b.com/rss")), Opml.read(text))
        assertEquals(emptyList<Opml.Entry>(), Opml.read("not xml at all"))
    }
}
