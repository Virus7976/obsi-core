package app.obsi.core.time

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** test/daily.test.ts, case for case. */
class DailyNoteTest {
    private val f = PlainFormatter

    @Test fun dateFormatsLikeMoment() {
        assertEquals("2026-12-19", f.format("2026-12-19", "YYYY-MM-DD"))
        assertEquals("2026/12/Saturday, December 19th", f.format("2026-12-19", "YYYY/MM/dddd, MMMM Do"))
        assertEquals("3 Jan 26 Sat", f.format("2026-01-03", "D MMM YY ddd"))
        assertEquals("Week 51, 2026-W51", f.format("2026-12-19", "[Week] WW, gggg-[W]ww"))
        assertEquals("2026-W53", f.format("2027-01-01", "GGGG-[W]WW"))
        assertEquals("21st", f.format("2026-12-21", "Do"))
        assertEquals("11th", f.format("2026-12-11", "Do"))
        assertEquals("036", f.format("2026-02-05", "DDDD"))
    }

    @Test fun parsingNamesBackStrictly() {
        assertEquals("2026-12-19", f.parse("2026-12-19", "YYYY-MM-DD"))
        assertEquals("2026-12-19", f.parse("2026/12/Saturday, December 19th", "YYYY/MM/dddd, MMMM Do"))
        assertNull("wrong weekday", f.parse("2026/12/Friday, December 19th", "YYYY/MM/dddd, MMMM Do"))
        assertNull(f.parse("2026-02-30", "YYYY-MM-DD"))
        assertNull(f.parse("2026-12-19 extra", "YYYY-MM-DD"))
        assertEquals("2026-12-19", f.parse("19.12.2026", "DD.MM.YYYY"))
        assertNull(f.parse("Notes", "YYYY-MM-DD"))
    }

    @Test fun dailyConfig() {
        val dn = """{"folder":"Daily","format":"YYYY-MM-DD","template":"Templates/Daily Note Template"}"""
        assertEquals(DailyConfig("Daily", "YYYY-MM-DD", "Templates/Daily Note Template", "daily-notes"), DailyNote.dailyConfig(DailyFiles(dn, null, null)))
        val pn0 = """{"daily":{"enabled":true,"folder":"Journal/","format":"YYYY/MM/DD","template":"T/day"}}"""
        assertEquals(DailyConfig("Journal", "YYYY/MM/DD", "T/day", "periodic-notes"), DailyNote.dailyConfig(DailyFiles(dn, pn0, """["periodic-notes"]""")))
        assertEquals("Periodic Notes turned off", "daily-notes", DailyNote.dailyConfig(DailyFiles(dn, pn0, "[]")).source)
        val pn1 = """{"activeCalendarSet":"b","calendarSets":[{"id":"a","day":{"enabled":true,"folder":"A","format":"X"}},{"id":"b","day":{"enabled":true,"folder":"B","format":"DD-MM-YYYY","templatePath":"T.md"}}]}"""
        assertEquals(DailyConfig("B", "DD-MM-YYYY", "T.md", "periodic-notes"), DailyNote.dailyConfig(DailyFiles(null, pn1, """["periodic-notes"]""")))
        val off = """{"daily":{"enabled":false,"folder":"X"}}"""
        assertEquals("Daily", DailyNote.dailyConfig(DailyFiles(dn, off, """["periodic-notes"]""")).folder)
        assertEquals(DailyConfig("", "YYYY-MM-DD", "", "default"), DailyNote.dailyConfig(DailyFiles("{broken", "nope", "{")))
        assertEquals(DailyConfig("Days", "DD.MM.YYYY", "Templates/Daily Note Template", "daily-notes"), DailyNote.dailyConfig(DailyFiles(dn, null, null), "Days", "DD.MM.YYYY", ""))
        assertEquals("YYYY-MM-DD", DailyNote.dailyConfig(DailyFiles("""{"folder":"","format":""}""", null, null)).format)
    }

    @Test fun dailyPathsBothWays() {
        val c = DailyConfig("Daily", "YYYY/MM/YYYY-MM-DD", "", "default")
        assertEquals("Daily/2026/12/2026-12-19.md", DailyNote.dailyPath("2026-12-19", c, f))
        assertEquals("2026-12-19", DailyNote.dateOfDaily("Daily/2026/12/2026-12-19.md", c, f))
        assertNull(DailyNote.dateOfDaily("Other/2026-12-19.md", c, f))
        assertNull(DailyNote.dateOfDaily("Daily/2026/12/notes.md", c, f))
        val root = DailyConfig("", "YYYY-MM-DD", "", "default")
        assertEquals("2026-12-19.md", DailyNote.dailyPath("2026-12-19", root, f))
        assertEquals("2026-12-19", DailyNote.dateOfDaily("2026-12-19.md", root, f))
        assertEquals("Templates/Day.md", DailyNote.templatePath(root.copy(template = "Templates/Day")))
        assertEquals("Templates/Day.md", DailyNote.templatePath(root.copy(template = "Templates/Day.md")))
    }

    @Test fun fillingATemplate() {
        val tpl = "---\ndate: {{date}}\n---\n# {{title}}\nMade {{time}} · {{date:dddd D MMMM}} · {{yesterday}} / {{tomorrow}} · {{date+7d:YYYY-MM-DD}} · {{time:h:mm A}}\n<% tp.date.now(\"YYYY-MM-DD\") %> <% tp.file.title %>\n{{unknown}}\n"
        val out = DailyNote.fillTemplate(tpl, TemplateOptions("2026-12-19", "2026-12-19", "14:05"), f)
        assertEquals("---\ndate: 2026-12-19\n---\n# 2026-12-19\nMade 14:05 · Saturday 19 December · 2026-12-18 / 2026-12-20 · 2026-12-26 · 2:05 PM\n<% tp.date.now(\"YYYY-MM-DD\") %> <% tp.file.title %>\n{{unknown}}\n", out)
        assertEquals("19/12/2026", DailyNote.fillTemplate("{{date}}", TemplateOptions("2026-12-19", "", "00:00", dateFormat = "DD/MM/YYYY"), f))
        assertEquals("<% {{date}} %>", DailyNote.fillTemplate("<% {{date}} %>", TemplateOptions("2026-12-19", "", "00:00"), f))
        assertTrue(DailyNote.hasTemplater("a <%* x %> b"))
        assertFalse(DailyNote.hasTemplater("{{date}}"))
    }
}
