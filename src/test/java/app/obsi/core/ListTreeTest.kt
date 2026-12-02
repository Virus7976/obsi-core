package app.obsi.core

import app.obsi.core.data.ListTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ListTreeTest {
    private val names = listOf("Work/Research", "Work/Ideas/New", "Home", "Work")

    @Test fun cleanAndParts() {
        assertEquals("Work/Research", ListTree.clean(" Work//Research/ "))
        assertEquals("Research", ListTree.leaf("Work/Research"))
        assertEquals("Work", ListTree.parent("Work/Research"))
        assertEquals("", ListTree.parent("Home"))
    }

    @Test fun childrenAtEachLevel() {
        assertEquals(listOf("Home", "Work"), ListTree.children(names, "").keys.toList())
        assertEquals(listOf("Work/Research", "Work/Ideas/New", "Work"), ListTree.children(names, "").getValue("Work"))
        assertEquals(listOf("Work/Ideas", "Work/Research"), ListTree.children(names, "Work").keys.toList())
        assertEquals(emptyMap<String, List<String>>(), ListTree.children(names, "Home"))
    }

    @Test fun allPathsHasFolders() {
        assertEquals(listOf("Home", "Work", "Work/Ideas", "Work/Ideas/New", "Work/Research"), ListTree.allPaths(names))
    }

    @Test fun movingTakesTheInsideToo() {
        assertEquals("Job", ListTree.moved("Work", "Work", "Job"))
        assertEquals("Job/Ideas/New", ListTree.moved("Work/Ideas/New", "Work", "Job"))
        assertNull(ListTree.moved("Workshop", "Work", "Job"))
        assertNull(ListTree.moved("Home", "Work", "Job"))
    }
}
