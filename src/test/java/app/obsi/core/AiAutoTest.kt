package app.obsi.core

import app.obsi.core.ai.AiAuto
import app.obsi.core.ai.AiConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiAutoTest {
    @Test fun offByDefault() {
        val c = AiConfig()
        assertFalse(c.auto)
        assertFalse("tags are chips to tap", AiAuto.tagsAdded(c))
    }

    @Test fun offFollowsEachSwitch() {
        val c = AiConfig(tagIdeas = "ask", fillIns = "ask", highlightContext = "off", wordNotes = false)
        assertFalse(AiAuto.tagsBySelf(c))
        assertFalse(AiAuto.fillsBySelf(c))
        assertFalse(AiAuto.context(c))
        assertFalse(AiAuto.wordNotes(c))
        val on = AiConfig(tagIdeas = "auto", fillIns = "auto", highlightContext = "short", wordNotes = true)
        assertTrue(AiAuto.tagsBySelf(on))
        assertTrue(AiAuto.fillsBySelf(on))
        assertTrue(AiAuto.context(on))
        assertTrue(AiAuto.wordNotes(on))
        assertFalse("only Auto adds tags by itself", AiAuto.tagsAdded(on))
    }

    @Test fun autoTurnsEveryJobOn() {
        val c = AiConfig(auto = true, tagIdeas = "ask", fillIns = "ask", highlightContext = "off", wordNotes = false)
        assertTrue(AiAuto.tagsBySelf(c))
        assertTrue(AiAuto.tagsAdded(c))
        assertTrue(AiAuto.fillsBySelf(c))
        assertTrue(AiAuto.context(c))
        assertTrue(AiAuto.wordNotes(c))
    }

    @Test fun addsOnlyNewTagsTheirOwnFirst() {
        assertEquals(
            listOf("habits", "stoicism", "aristotle"),
            AiAuto.toAdd(listOf("aristotle", "#habits", "Focus", "stoicism"), current = listOf("focus"), known = listOf("habits", "stoicism")),
        )
        assertEquals("same tag in two cases once", listOf("Jung"), AiAuto.toAdd(listOf("Jung", "jung", " "), emptyList()))
        assertEquals("an undone tag counts as had", emptyList<String>(), AiAuto.toAdd(listOf("habits"), listOf("#Habits")))
        assertEquals(2, AiAuto.toAdd(listOf("a", "b", "c"), emptyList(), max = 2).size)
    }

    @Test fun addedLine() {
        assertEquals("Added #habits #jung", AiAuto.addedLine(listOf("habits", "jung")))
        assertEquals("", AiAuto.addedLine(emptyList()))
    }

    @Test fun menuValue() {
        assertEquals("Auto", AiAuto.menuValue(auto = true, ready = true, worksWithoutAi = false))
        assertEquals("no AI: the reading apps say Off", "Off", AiAuto.menuValue(auto = true, ready = false, worksWithoutAi = false))
        assertEquals("ObsiTime tags without AI", "Auto", AiAuto.menuValue(auto = true, ready = false, worksWithoutAi = true))
        assertEquals("On", AiAuto.menuValue(auto = false, ready = true, worksWithoutAi = false))
        assertEquals("Off", AiAuto.menuValue(auto = false, ready = false, worksWithoutAi = true))
    }
}
