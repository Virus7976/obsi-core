package app.obsi.core

import app.obsi.core.ai.WordNotes
import app.obsi.core.data.AppSettings
import app.obsi.core.data.Highlight
import app.obsi.core.data.NoteKeeper
import app.obsi.core.data.NoteName
import app.obsi.core.data.NoteRef
import app.obsi.core.data.ObsidianText
import app.obsi.core.data.VaultIndex
import app.obsi.core.obsidian.AutoSave
import app.obsi.core.obsidian.Template
import app.obsi.core.share.DeviceSync
import app.obsi.core.source.SourceNotes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The save path: Windows notes, safe file names, finding the note again, the waiting list, synced highlights. */
class NoteSaveTest {
    private val s = AppSettings()

    // ---------- Windows line ends ----------

    @Test fun aWindowsNoteHasItsPropertiesRead() {
        val text = "---\r\nsource: https://example.com/a\r\ntags: [one, two]\r\n---\r\nBody #three\r\n"
        val (fm, body) = ObsidianText.splitFrontmatter(text)
        assertEquals("source: https://example.com/a\ntags: [one, two]\n", fm)
        assertEquals("Body #three\n", body)
        val p = ObsidianText.parse(text)
        assertEquals("https://example.com/a", p.source)
        assertEquals(listOf("one", "two", "three"), p.tags)
    }

    @Test fun aWindowsNoteKeepsItsLineEndsWhenWrittenBack() {
        val old = "---\r\ntitle: x\r\n---\r\nmine\r\n"
        val merged = "---\ntitle: x\n---\nmine\n\n> new\n"
        assertEquals("---\r\ntitle: x\r\n---\r\nmine\r\n\r\n> new\r\n", ObsidianText.lineEnds(merged, old))
        // Already "\r\n": never "\r\r\n".
        assertEquals("a\r\nb", ObsidianText.lineEnds("a\r\nb", old))
        // A plain note stays plain.
        assertEquals(merged, ObsidianText.lineEnds(merged, "---\ntitle: x\n---\n"))
    }

    // ---------- safe file names ----------

    private fun bytes(x: String) = x.toByteArray(Charsets.UTF_8).size

    @Test fun aChineseTitleFitsTheStorage() {
        val name = NoteName.safe("漢".repeat(150))
        assertTrue(bytes(name) <= 200)
        assertEquals(66, name.length)
        assertTrue(name.all { it == '漢' })
        // The note name keeps its old 120-character cap for Latin titles, and the byte cap for the rest.
        assertEquals(120, Template.safeName("a".repeat(130)).length)
        assertTrue(bytes(Template.safeName("漢".repeat(150))) <= 200)
    }

    @Test fun anEmojiAtTheCutIsNeverHalved() {
        val cut = NoteName.safe("a".repeat(199) + "😀")
        assertEquals("a".repeat(199), cut)
        assertEquals("a".repeat(196) + "😀", NoteName.safe("a".repeat(196) + "😀"))
        // No half of a surrogate pair, and no joiner left dangling at the end.
        assertEquals("a".repeat(196) + "👨", NoteName.safe("a".repeat(196) + "👨\u200D👩"))
        val source = SourceNotes.fileName("b".repeat(79) + "😀😀")
        assertEquals("b".repeat(79) + "😀", source)
    }

    @Test fun windowsNamesGetAMark() {
        assertEquals("CON_", NoteName.safe("CON"))
        assertEquals("nul_.txt", NoteName.safe("nul.txt"))
        assertEquals("Com1_", NoteName.safe("Com1"))
        assertEquals("Console", NoteName.safe("Console"))
    }

    @Test fun linkBreakingCharactersGo() {
        assertEquals("C notes a b", NoteName.safe("C# [notes] ^a | b"))
        assertEquals("a bc", NoteName.safe("a\tb\u0007c"))
        assertEquals("x", NoteName.safe("..x.."))
        assertEquals("", NoteName.safe("#^[]|"))
        // A source note keeps the name older versions gave it.
        assertEquals("ACDC Live", SourceNotes.fileName("AC/DC: Live"))
        assertEquals("Source", SourceNotes.fileName("[]"))
    }

    // ---------- finding the note again ----------

    @Test fun aRenamedNoteIsFoundByItsId() {
        // Brand.app is ObsiRead in core's own tests.
        val moved = NoteRef("Obsi/ObsiRead/New name.md", "u1", 0L, props = mapOf("obsi_id" to listOf("obsiread:abc")))
        val other = NoteRef("Obsi/ObsiLearn/Same id.md", "u2", 0L, props = mapOf("obsi_id" to listOf("obsilearn:zzz")))
        val index = VaultIndex("v", notes = listOf(other, moved))
        // The path it was saved at is stale and there is no address: the id still finds it.
        assertEquals(moved, AutoSave.findInIndex(index, "Obsi/ObsiRead/Old name", "", "abc"))
        assertNull(AutoSave.findInIndex(index, "Obsi/ObsiRead/Old name", "", "zzz"))
        assertNull(AutoSave.findInIndex(index, "", "", ""))
    }

    @Test fun aNoteAtTheSameNameIsAddedToOnlyWhenItIsThisItems() {
        val mine = "---\r\nsource: https://example.com/a\r\n---\r\nmine\r\n"
        assertTrue(AutoSave.sameItem(mine, "https://example.com/a", ""))
        assertFalse(AutoSave.sameItem(mine, "https://example.com/b", ""))
        assertTrue(AutoSave.sameItem("---\nobsi_id: obsiread:abc\n---\n", "", "abc"))
        assertFalse(AutoSave.sameItem("---\nobsi_id: obsilearn:abc\n---\n", "", "abc"))
        // A note of yours with that name and no source: never written into; a new name is made instead.
        assertFalse(AutoSave.sameItem("Just my own note.\n", "https://example.com/a", "abc"))
    }

    @Test fun messagesUseOneNameAndOldOnesStillCount() {
        assertFalse(AutoSave.worked(AutoSave.NOT_SAVED + "pick your vault folder in Settings."))
        assertFalse(AutoSave.worked("Auto-save failed. Phone full."))
        assertTrue(AutoSave.worked("Saved x to Obsidian."))
        assertTrue(AutoSave.worked(null))
        assertEquals("vault access lost", AutoSave.reason(AutoSave.NOT_SAVED + "pick your vault folder in Settings."))
        assertEquals("vault access lost", AutoSave.reason(AutoSave.NOT_SAVED + "no write access to the vault folder. Pick it again."))
        assertTrue(AutoSave.notFound(AutoSave.NOT_FOUND))
    }

    // ---------- the waiting list ----------

    @Test fun waitingNotesSurviveARestartAndGoWhenWritten() {
        val f = File.createTempFile("waiting", ".json").apply { delete() }
        try {
            val store = NoteKeeper.open(f)
            assertFalse(store.existed)
            assertTrue(f.exists())
            store.add("a")
            NoteKeeper.report("b", AutoSave.NOT_SAVED + "pick your vault folder in Settings.")
            // The app is closed and opened again.
            val again = NoteKeeper.open(f)
            assertTrue(again.existed)
            assertEquals(setOf("a", "b"), NoteKeeper.waiting.value.keys)
            assertEquals("2 notes waiting: vault access lost", NoteKeeper.summary(NoteKeeper.waiting.value))
            assertTrue(NoteKeeper.needsVault(NoteKeeper.waiting.value))
            // A failure keeps it; only a save that worked clears it.
            NoteKeeper.report("a", AutoSave.NOT_SAVED + "could not write x.")
            assertTrue(NoteKeeper.waiting.value.containsKey("a"))
            NoteKeeper.report("a", "Saved to x.")
            NoteKeeper.report("b", null)
            assertTrue(NoteKeeper.waiting.value.isEmpty())
            assertNull(NoteKeeper.summary(NoteKeeper.waiting.value))
            assertTrue(NoteKeeper.open(f).ids.value.isEmpty())
            // A note that is gone is not retried: it is offered as "Save again?".
            NoteKeeper.report("c", AutoSave.NOT_FOUND)
            assertFalse(NoteKeeper.waiting.value.containsKey("c"))
            assertTrue("c" in NoteKeeper.missing.value)
            NoteKeeper.dismissMissing()
        } finally {
            f.delete()
            File(f.parentFile, f.name + ".tmp").delete()
        }
    }

    @Test fun vaultTroubleIsSaidOnceASession() {
        val m = AutoSave.NOT_SAVED + "pick your vault folder in Settings."
        assertNotNull(NoteKeeper.toShow(m, quiet = false))
        assertNull(NoteKeeper.toShow(m, quiet = false))
        assertNull(NoteKeeper.toShow(AutoSave.NOT_SAVED + "could not write x.", quiet = false))
        assertEquals("Saved x to Obsidian.", NoteKeeper.toShow("Saved x to Obsidian.", quiet = false))
        assertNull(NoteKeeper.toShow("Saved x to Obsidian.", quiet = true))
    }

    // ---------- highlights from another device ----------

    @Test fun highlightsFromSyncWriteNoNote() {
        val h = listOf(Highlight("h", 1.0, 2.0, "words"))
        val on = s.copy(keepNotesUpdated = true, autoClip = true)
        val clipped = NoteKeeper.Item("v1", h, clippedAt = 10L)
        DeviceSync.arrived(listOf("v1"))
        assertEquals(NoteKeeper.Plan.None, NoteKeeper.plan(1, 2, clipped, on, false, false) { DeviceSync.cameFromSync(it) })
        // The mark answers once: the next change here is written.
        assertEquals(NoteKeeper.Plan.Update, NoteKeeper.plan(2, 3, clipped, on, false, false) { DeviceSync.cameFromSync(it) })
        val fresh = NoteKeeper.Item("v2", h, clippedAt = 0L)
        DeviceSync.arrived(listOf("v2"))
        assertEquals(NoteKeeper.Plan.None, NoteKeeper.plan(1, 2, fresh, on, false, false) { DeviceSync.cameFromSync(it) })
        assertEquals(NoteKeeper.Plan.First, NoteKeeper.plan(2, 3, fresh, on, false, false) { DeviceSync.cameFromSync(it) })
        // An old mark does not swallow a change made here later.
        DeviceSync.arrived(listOf("v3"), now = 0L)
        assertFalse(DeviceSync.cameFromSync("v3", now = 60_000L))
        // Nothing changed at start: nothing to write.
        assertEquals(NoteKeeper.Plan.None, NoteKeeper.plan(null, 2, clipped, on, false, false) { false })
    }

    // ---------- linking a vault ----------

    @Test fun theFirstVaultTurnsOnSaveByItselfUnlessSetByHand() {
        val linked = s.copy(vaultFolders = mapOf("V" to "content://x"))
        assertTrue(NoteKeeper.firstLink(s, linked).autoClip)
        assertFalse(NoteKeeper.firstLink(s.copy(autoClipTouched = true), linked.copy(autoClipTouched = true)).autoClip)
        // A second vault changes nothing.
        assertFalse(NoteKeeper.firstLink(linked, linked.copy(vaultFolders = linked.vaultFolders + ("W" to "content://y"))).autoClip)
    }

    @Test fun wordNotesStayInTheObsiFolder() {
        assertEquals("Obsi/Words", WordNotes.wordFolder(s, null))
        assertEquals("Words", WordNotes.wordFolder(s, "{}"))
        assertEquals("Vocab", WordNotes.wordFolder(s, """{"wordFolder":"Vocab"}"""))
    }
}
