package app.obsi.core

import app.obsi.core.ai.HighlightContext
import app.obsi.core.ai.WebLore
import app.obsi.core.data.Highlight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebLoreTest {
    @Test fun titleAndYearAreSplit() {
        assertEquals("Breach" to "2007", WebLore.split("Breach (2007)"))
        assertEquals("Heat" to "", WebLore.split("Heat"))
        assertEquals("Breach 2007 film", WebLore.query("Breach (2007)", "", "film"))
    }

    @Test fun pickSkipsListsAndOtherWorks() {
        assertEquals("Breach (2007 film)", WebLore.pick(listOf("Breach (disambiguation)", "Breach (2007 film)", "Robert Hanssen"), "Breach"))
        assertNull(WebLore.pick(listOf("Robert Hanssen", "List of spy films"), "Breach"))
    }

    @Test fun cutKeepsUsefulSectionsOnly() {
        val page = "Breach is a 2007 film.\n\n== Plot ==\nEric watches Hanssen.\n\n== Cast ==\nChris Cooper\n\n== Themes ==\nFaith and betrayal.\n\n== References ==\nx"
        val c = WebLore.cut(page)
        assertTrue(c.contains("Eric watches Hanssen"))
        assertTrue(c.contains("Faith and betrayal"))
        assertFalse(c.contains("Chris Cooper"))
        assertTrue(c.length <= WebLore.MAX)
    }

    @Test fun pointsGoUnderTheContextInTheNote() {
        val h = Highlight(id = "a1", startSec = 1.0, endSec = 2.0, text = "Cooperation is counter-operational.", about = "Hanssen tests Eric.\n- It shows his contempt for teamwork.\n- Critics read it as a confession.")
        val md = HighlightContext.markdown(h, listOf(h))
        assertTrue(md, md.contains("> Hanssen tests Eric.\n>\n> - It shows his contempt for teamwork.\n> - Critics read it as a confession."))
        val text = HighlightContext.markdown(h, listOf(h), "text")
        assertEquals(text, 1, text.lines().count { it.isNotBlank() })
    }

    @Test fun overviewBulletsStayOnTheirLines() {
        assertEquals("One. Two.\n- A point.\n- Another.", HighlightContext.tidyLines("One.\nTwo.\n- A point.\n* Another."))
    }
}
