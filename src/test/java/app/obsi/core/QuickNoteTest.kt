package app.obsi.core

import app.obsi.core.quick.QuickNoteText
import app.obsi.core.time.TimeSafety
import app.obsi.core.widget.AppShortcuts
import app.obsi.core.widget.ShortcutText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Quick note: where the line goes in a daily note, and that nothing else in the note changes. */
class QuickNoteTest {
    private fun add(note: String, text: String = "two", heading: String = "Notes", time: String? = "10:00") =
        QuickNoteText.add(note, QuickNoteText.line(text, time), heading).also {
            // The safe vault writer refuses any change that drops or alters the person's own lines.
            assertTrue("changed their text:\n$it", TimeSafety.keepsTheirText(note, it))
        }

    @Test fun theLineHasTheTimeOrNot() {
        assertEquals("- 14:05 an idea", QuickNoteText.line("an idea", "14:05"))
        assertEquals("- an idea", QuickNoteText.line("  an idea  ", null))
        assertEquals("09:03", QuickNoteText.hhmm(9, 3))
        assertEquals("", QuickNoteText.line("  \n ", "14:05"))
    }

    @Test fun severalLinesStayOneListItem() {
        assertEquals("- 14:05 first\n  second\n  third", QuickNoteText.line("first\r\n\n  second\nthird  ", "14:05"))
    }

    @Test fun goesAtTheEndOfTheHeadingsSection() {
        val note = "# Day\n\n## Notes\n- 09:00 one\n\n## Tasks\n- [ ] x\n"
        assertEquals("# Day\n\n## Notes\n- 09:00 one\n- 10:00 two\n\n## Tasks\n- [ ] x\n", add(note))
    }

    @Test fun aDeeperHeadingIsPartOfTheSection() {
        val note = "## Notes\n### Work\nmeeting\n\n## Next\n"
        assertEquals("## Notes\n### Work\nmeeting\n- 10:00 two\n\n## Next\n", add(note))
    }

    @Test fun anEmptySectionGetsTheLineRightUnderTheHeading() {
        assertEquals("## Notes\n- 10:00 two\n\n## Tasks\n", add("## Notes\n\n## Tasks\n"))
    }

    @Test fun theHeadingMatchesAnyCaseAndLevel() {
        assertEquals("### notes ##\n- 10:00 two\n", add("### notes ##\n"))
        assertEquals("# C#\n- 10:00 two\n", add("# C#\n", heading = "C#"))
    }

    @Test fun aMissingHeadingIsAddedAtTheEnd() {
        assertEquals("# Day\nhello\n\n## Notes\n- 10:00 two\n", add("# Day\nhello\n"))
        assertEquals("hello\n\n## Notes\n- 10:00 two\n", add("hello"))
        assertEquals("hello\n\n### Ideas\n- 10:00 two\n", add("hello\n", heading = "### Ideas"))
        // Already a blank line at the end: no second one.
        assertEquals("hello\n\n## Notes\n- 10:00 two\n", add("hello\n\n"))
    }

    @Test fun anEmptyNoteGetsTheHeadingAndTheLine() {
        assertEquals("## Notes\n- 10:00 two\n", add(""))
        assertEquals("- 10:00 two\n", add("", heading = ""))
    }

    @Test fun noHeadingMeansTheEndOfTheNote() {
        assertEquals("## Notes\nold\n\nend\n- 10:00 two\n", add("## Notes\nold\n\nend\n", heading = ""))
        assertEquals("end\n- 10:00 two\n", add("end", heading = "  "))
    }

    @Test fun headingsInFrontMatterOrCodeDoNotCount() {
        val fm = "---\n# Notes\nk: v\n---\nbody\n"
        assertEquals("$fm\n## Notes\n- 10:00 two\n", add(fm))
        val code = "```\n## Notes\n```\n"
        assertEquals("$code\n## Notes\n- 10:00 two\n", add(code))
    }

    @Test fun windowsLineEndingsAreKept() {
        val note = "## Notes\r\n- one\r\n\r\n## Next\r\n"
        assertEquals("## Notes\r\n- one\r\n- 10:00 two\r\n\r\n## Next\r\n", add(note))
        assertEquals("a\r\n\r\n## Notes\r\n- 10:00 two\r\n", add("a\r\n"))
        assertEquals("## Notes\r\n- 10:00 a\r\n  b\r\n", add("## Notes\r\n", text = "a\nb"))
    }

    @Test fun aLastLineWithNoNewlineGetsOne() {
        assertEquals("## Notes\n- one\n- 10:00 two\n", add("## Notes\n- one"))
        assertEquals("## Notes\r\n- one\r\n- 10:00 two\r\n", add("## Notes\r\n- one"))
        assertEquals("## Notes\n- 10:00 two\n", add("## Notes"))
    }

    @Test fun theHeadingSettingReadsHashesAsTheLevel() {
        assertEquals("Notes" to 2, QuickNoteText.headingOf("Notes"))
        assertEquals("Ideas" to 3, QuickNoteText.headingOf(" ### Ideas "))
        assertEquals("" to 2, QuickNoteText.headingOf(""))
    }

    @Test fun theAppIconMenuHasQuickNoteAfterReview() {
        val order = listOf(AppShortcuts.LOOKUP, AppShortcuts.QUICK_NOTE, AppShortcuts.SEARCH, AppShortcuts.CONTINUE, AppShortcuts.REVIEW, AppShortcuts.ADD)
            .sortedBy { ShortcutText.rank(it) }
        assertEquals(listOf(AppShortcuts.CONTINUE, AppShortcuts.ADD, AppShortcuts.REVIEW, AppShortcuts.QUICK_NOTE, AppShortcuts.SEARCH, AppShortcuts.LOOKUP), order)
        assertTrue(ShortcutText.QUICK_NOTE.length <= 15)
        assertTrue(ShortcutText.QUICK_NOTE_LONG.length <= ShortcutText.LONG_MAX)
    }

    @Test fun anEmptyLineChangesNothing() {
        assertEquals("note\n", QuickNoteText.add("note\n", "", "Notes"))
    }
}
