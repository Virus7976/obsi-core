package app.obsi.core

import app.obsi.core.data.AppSettings
import app.obsi.core.data.Highlight
import app.obsi.core.data.NoteRef
import app.obsi.core.data.Omni
import app.obsi.core.data.OmniKind
import app.obsi.core.data.VaultIndex
import app.obsi.core.data.WritingFor
import app.obsi.core.obsidian.NoteKit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** For: a highlight saved for a note you write, as a for/ tag the Clips plugin reads (its src/writing.ts). */
class WritingForTest {
    private val s = AppSettings(contextInNote = "off", highlightFormat = "> {text}\n> [{time}]({link})")

    @Test fun theTagComesFromTheNotesNameTheWayClipsMakesIt() {
        assertEquals("My essay", WritingFor.noteName("Writing/Essays/My essay.md"))
        assertEquals("for/My-essay-part-2", WritingFor.tagFor("Writing/My essay: part 2.md"))
        assertEquals("for/Ünïcode-café", WritingFor.tagFor("Ünïcode café.md"))
        // A name with no letters or numbers cannot be a tag.
        assertNull(WritingFor.tagFor("🔥.md"))
        assertNull(WritingFor.tagFor("!!!.md"))
    }

    @Test fun onlyForTagsCount() {
        assertTrue(WritingFor.isForTag("for/x"))
        assertTrue(WritingFor.isForTag("#For/x"))
        assertFalse(WritingFor.isForTag("for/"))
        assertFalse(WritingFor.isForTag("form/x"))
        assertFalse(WritingFor.isForTag("idea"))
        assertEquals("for/Talk", WritingFor.of(listOf("idea", "#for/Talk")))
        assertNull(WritingFor.of(listOf("idea")))
    }

    @Test fun oneNoteAtATimeAndCaseDoesNotMatter() {
        val one = WritingFor.set(listOf("idea", "for/Old"), "W/New one.md")
        assertEquals(listOf("idea", "for/New-one"), one)
        assertTrue(WritingFor.isFor(one, "Elsewhere/new ONE.md"))
        assertFalse(WritingFor.isFor(one, "W/Old.md"))
        assertEquals(listOf("idea"), WritingFor.clear(one))
        // A name that cannot be a tag leaves the tags as they were.
        assertEquals(listOf("idea"), WritingFor.set(listOf("idea"), "🔥.md"))
    }

    @Test fun undoPutsBackOnlyTheForTag() {
        // Saved for Essay, then a tag added, then Undo: the new tag stays, the For tag goes back to none.
        val saved = WritingFor.set(listOf("time"), "Writing/Essay.md")
        val meanwhile = saved + "idea"
        assertEquals(listOf("time", "idea"), WritingFor.restore(meanwhile, null))
        // Moved from Talk to Essay, then Undo: back to Talk, with the tag added since.
        val before = listOf("time", "for/Talk")
        val moved = WritingFor.set(before, "Essay.md") + "idea"
        assertEquals(listOf("time", "idea", "for/Talk"), WritingFor.restore(moved, WritingFor.of(before)))
        // Taken off, then Undo: the For tag comes back, whatever case it had.
        assertEquals(listOf("time", "For/Talk"), WritingFor.restore(listOf("time"), "For/Talk"))
    }

    @Test fun recentNotesPutTheLatestFirst() {
        assertEquals(listOf("c", "a", "b"), WritingFor.remember(listOf("a", "b", "c"), "c", 3))
        assertEquals(listOf("d", "a", "b"), WritingFor.remember(listOf("a", "b", "c"), "d", 3))
        assertEquals(listOf("b"), WritingFor.firstPicks(listOf("gone", "b"), listOf("a", "b")))
    }

    @Test fun aTagReadsAsItsNotesName() {
        assertEquals("My essay", WritingFor.nameFor("for/My-essay", listOf("W/My essay.md")))
        assertEquals("Talk", WritingFor.nameFor("#for/talk", emptyList(), listOf("A/x.md", "B/Talk.md")))
        // Renamed or not made yet: the tag made readable.
        assertEquals("Old name", WritingFor.nameFor("for/Old-name", emptyList()))
    }

    @Test fun theNoteLineCarriesTheTagWhereClipsReadsIt() {
        val h = Highlight("a1", 935.0, 940.0, "Tomorrow was never a day.", tags = listOf("time", WritingFor.tagFor("W/My essay.md")!!))
        assertEquals(
            "> ==\uD83D\uDFE1Tomorrow was never a day.==\n> [15:35](obsitube://x) #time #for/My-essay\n\n^hl-a1",
            NoteKit.entry(h, listOf(h), s, "15:35", "obsitube://x"),
        )
        val noted = h.copy(note = "Mine.")
        assertEquals(
            "> ==\uD83D\uDFE1Tomorrow was never a day.==\n> [15:35](obsitube://x)\n\nMine. #time #for/My-essay\n\n^hl-a1",
            NoteKit.entry(noted, listOf(noted), s, "15:35", "obsitube://x"),
        )
    }

    @Test fun thePickerPutsRecentNotesFirstAndLeavesOutTheAppsFolder() {
        fun note(path: String, mtime: Long) = NoteRef(path, "content://$path", mtime)
        val index = VaultIndex(
            "v",
            notes = listOf(
                note("Writing/Essay.md", 1_000L),
                note("Writing/Talk.md", 3_000L),
                note("Obsi/ObsiTube/A video.md", 9_000L),
                note("Obsi/ObsiRead/Kept.md", 8_000L),
                note("Journal.md", 5_000L),
            ),
        )
        val kinds = setOf(OmniKind.Note)
        // Nothing typed: the ones picked lately first, in that order, then the newest. The apps' notes only when picked.
        val empty = Omni.search(index, "", kinds, first = listOf("Writing/Essay.md", "Obsi/ObsiRead/Kept.md"), outside = "Obsi").map { it.value }
        assertEquals(listOf("Writing/Essay.md", "Obsi/ObsiRead/Kept.md", "Journal.md", "Writing/Talk.md"), empty)
        // Typed: a picked note wins a match that is as good. "Journal" has its "a" furthest in, so it would be last.
        assertEquals("Journal.md", Omni.search(index, "a", kinds, outside = "Obsi").last().value)
        val typed = Omni.search(index, "a", kinds, first = listOf("Journal.md"), outside = "Obsi").map { it.value }
        assertEquals("Journal.md", typed.first())
        assertFalse(typed.contains("Obsi/ObsiTube/A video.md"))
        // Without the new arguments nothing changes.
        assertTrue(Omni.search(index, "", kinds).map { it.value }.contains("Obsi/ObsiTube/A video.md"))
    }
}
