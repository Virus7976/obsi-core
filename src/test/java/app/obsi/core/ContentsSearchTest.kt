package app.obsi.core

import app.obsi.core.ui.Heading
import app.obsi.core.ui.contentsSearch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContentsSearchTest {
    private val heads = buildList {
        var w = 0
        for (book in listOf("Genesis", "John", "1 John")) {
            add(Heading(book, 1, w++))
            for (c in 1..21) add(Heading("Chapter $c", 2, w++))
        }
    }
    private val partOf = IntArray(heads.size).also { a -> var p = -1; heads.forEachIndexed { i, h -> if (h.level <= 1) p = i; a[i] = p } }
    private fun find(q: String) = contentsSearch(heads, partOf, 1, q).map { i ->
        val p = partOf[i]; if (p == i) heads[i].text else heads[p].text + " / " + heads[i].text
    }

    @Test fun aBookAndAChapter() {
        val r = find("john 4")
        assertTrue(r.toString(), r.first() == "John / Chapter 4" || r.first() == "1 John / Chapter 4")
        assertTrue(r.contains("John / Chapter 4"))
        // "4" is a whole number: Chapter 14 does not match.
        assertTrue(r.none { it.endsWith("Chapter 14") })
    }

    @Test fun aBookAlone() {
        assertEquals("Genesis", find("gen").first())
    }

    @Test fun nothingForNoMatch() {
        assertTrue(find("zzz").isEmpty())
    }
}
