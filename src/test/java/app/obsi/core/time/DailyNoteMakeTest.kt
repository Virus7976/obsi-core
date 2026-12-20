package app.obsi.core.time

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Making a daily note on the phone: the plain Templater tags, and [TimeStore.makeDaily]. */
class DailyNoteMakeTest {
    private val f = PlainFormatter
    private val o = TemplateOptions("2026-12-19", "2026-12-19", "07:00", simpleTemplater = true, today = "2026-12-20")

    private fun fill(t: String) = DailyNote.fillTemplate(t, o, f)

    @Test fun plainTemplaterTagsAreFilled() {
        assertEquals("# 2026-12-19", fill("# <% tp.file.title %>"))
        assertEquals("2026-12-20", fill("<% tp.date.now() %>"))
        assertEquals("Sunday 20", fill("<% tp.date.now(\"dddd D\") %>"))
        assertEquals("2026-12-21", fill("<% tp.date.now('YYYY-MM-DD', 1) %>"))
        assertEquals("2026-12-19", fill("<% tp.date.yesterday(\"YYYY-MM-DD\") %>"))
        assertEquals("2026-12-21", fill("<% tp.date.tomorrow(\"YYYY-MM-DD\") %>"))
        // The daily-note idiom: relative to the note's own date, not today.
        assertEquals(
            "[[2026-12-18]] [[2026-12-20]]",
            fill("[[<% tp.date.now(\"YYYY-MM-DD\", -1, tp.file.title, \"YYYY-MM-DD\") %>]] [[<% tp.date.now(\"YYYY-MM-DD\", 1, tp.file.title, \"YYYY-MM-DD\") %>]]"),
        )
        // Whitespace control: "-%>" eats the newline after the tag.
        assertEquals("a 2026-12-19b", fill("a <% tp.file.title -%>\nb"))
        // {{tokens}} and tags together.
        assertEquals("2026-12-19 / 2026-12-20", fill("{{date}} / <%tp.date.now()%>"))
    }

    @Test fun anythingElseIsLeftAsItIs() {
        for (t in listOf(
            "<%* const x = await tp.system.prompt(\"Mood\") %>",
            "<% tp.system.prompt(\"Mood\") %>",
            "<% tp.date.now(\"HH:mm\") %>",
            "<% tp.date.now(\"YYYY-MM-DD\", \"P1D\") %>",
            "<% tp.date.now(\"YYYY-MM-DD\", 0, tp.file.title, \"DD.MM.YYYY\") %>",
            "<% tp.file.creation_date() %>",
            "<% tp.date.now(`${'$'}{x}`) %>",
            "<% {{date}} %>",
            "<% tp.date.now(\"YYYY\" %>",
        )) assertEquals(t, fill(t))
        // Off (the desktop plugin's way): every tag stays.
        assertEquals("<% tp.file.title %>", DailyNote.fillTemplate("<% tp.file.title %>", o.copy(simpleTemplater = false), f))
    }

    @Test fun makeDailyMakesTheNoteFromTheTemplateOnce() {
        val v = MemVault(mapOf(".obsidian/daily-notes.json" to DAILY_JSON, "Templates/Daily Note Template.md" to "# {{date:dddd}} <% tp.file.title %>\n"))
        val s = makeStore(v, TestClock("2026-12-20 07:00"))
        s.loadShared()
        assertTrue(s.makeDaily("2026-12-19"))
        assertEquals("# Saturday 2026-12-19\n", v["Daily/2026-12-19.md"])
        // Never overwrites.
        v.put("Daily/2026-12-19.md", "mine")
        assertFalse(s.makeDaily("2026-12-19"))
        assertEquals("mine", v["Daily/2026-12-19.md"])
    }

    @Test fun makeDailyIgnoresTheCreateSettingAndWorksWithNoTemplate() {
        val v = MemVault(mapOf(TimeShared.SHARED_PATH to "---\ncreate-daily: false\n---\n", ".obsidian/daily-notes.json" to """{"folder":"Journal/Days","format":"YYYY/MM/YYYY-MM-DD"}"""))
        val s = makeStore(v, TestClock("2026-12-20 07:00"))
        s.loadShared()
        assertEquals(null, s.ensureDaily("2026-12-20"))
        assertTrue(s.makeDaily("2026-12-20"))
        assertEquals("", v["Journal/Days/2026/12/2026-12-20.md"])
    }

    @Test fun aMissingTemplateFileMakesAnEmptyNote() {
        val v = MemVault(mapOf(".obsidian/daily-notes.json" to """{"folder":"Daily","template":"Templates/Gone"}"""))
        val s = makeStore(v, TestClock("2026-12-20 07:00"))
        s.loadShared()
        assertTrue(s.makeDaily("2026-12-20"))
        assertEquals("", v["Daily/2026-12-20.md"])
    }
}
