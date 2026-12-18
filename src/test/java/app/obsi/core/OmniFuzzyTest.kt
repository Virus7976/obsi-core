package app.obsi.core

import app.obsi.core.data.Omni
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class OmniFuzzyTest {
    @Test fun lettersSpreadOverALongTitleDoNotMatch() {
        assertNull(Omni.fuzzy("#147 How to Master Long-Distance Relationships - with Aida Manduley", "lonly"))
        assertNull(Omni.fuzzy("#450 The Art of Lasting Passion - Your Mashup with Dr. Aly", "lonly"))
        assertNull(Omni.fuzzy("The Effects of Microplastics on Your Health & How to Reduce Them", "iheart"))
        assertNull(Omni.fuzzy("Charting the Architecture of the Universe & Human Life | Dr. Brian Keating", "iheart"))
        assertNull(Omni.fuzzy("How Smell, Taste & Pheromone-Like Chemicals Control You", "lonly"))
    }

    @Test fun typosAndWordStartsStillMatch() {
        assertNotNull(Omni.fuzzy("Feeling Lonely at Night", "lonly"))
        assertNotNull(Omni.fuzzy("Long-Distance Relationships", "ldr"))
        assertNotNull(Omni.fuzzy("My Friends", "frnds"))
        assertNotNull(Omni.fuzzy("Long-Distance Relationships", "distance"))
    }

    @Test fun tagsWorkWithNoVault() {
        val kinds = setOf(app.obsi.core.data.OmniKind.Tag, app.obsi.core.data.OmniKind.Create)
        val recent = app.obsi.core.data.Omni.search(null, "", kinds, recentTags = listOf("mental-models", "ideas"))
        org.junit.Assert.assertEquals(setOf("mental-models", "ideas"), recent.map { it.value }.toSet())
        val typed = app.obsi.core.data.Omni.search(null, "mtl", kinds, recentTags = listOf("mental-models", "ideas"))
        org.junit.Assert.assertEquals("mental-models", typed.first().value)
        org.junit.Assert.assertEquals(app.obsi.core.data.OmniKind.Create, typed.last().kind)
        val same = app.obsi.core.data.Omni.search(null, "ideas", kinds, recentTags = listOf("ideas"))
        org.junit.Assert.assertTrue(same.none { it.kind == app.obsi.core.data.OmniKind.Create })
    }
}
