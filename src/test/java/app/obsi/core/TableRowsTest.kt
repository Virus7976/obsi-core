package app.obsi.core

import app.obsi.core.data.ArticleDoc
import org.junit.Assert.assertEquals
import org.junit.Test

class TableRowsTest {
    private val built = ArticleDoc.build(
        "<p>Before</p><table><tr><th></th><th>Arteries</th><th>Veins</th></tr>" +
            "<tr><td>Wall</td><td><b>Thick</b></td><td>Thin</td></tr><tr><td>Valves</td><td>No</td><td>Yes</td></tr></table><p>After</p>",
    )
    private val text = built.doc.text
    private val rows = built.styles.filter { it.kind == "tablerow" }

    @Test fun eachRowIsOneLineWithAMark() {
        assertEquals(listOf("   |  Arteries  |  Veins", "Wall  |  Thick  |  Thin", "Valves  |  No  |  Yes"), rows.map { text.substring(it.range.first, it.range.last + 1) })
    }

    @Test fun theRowsSitRightUnderEachOther() {
        for (i in 1 until rows.size) assertEquals(rows[i - 1].range.last + 2, rows[i].range.first)
        assertEquals('\n', text[rows[0].range.last + 1])
    }

    @Test fun theMarkSaysHeaderFirstAndLast() {
        assertEquals(listOf(3, 0, 4), rows.map { it.level })
    }

    @Test fun theTextAroundStaysApart() {
        assertEquals("Before\n\n", text.substring(0, rows[0].range.first))
        assertEquals("\n\nAfter", text.substring(rows.last().range.last + 1))
    }
}
