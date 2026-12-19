package app.obsi.core

import app.obsi.core.data.Playlist
import app.obsi.core.data.storeJson
import app.obsi.core.folder.Filed
import app.obsi.core.folder.Folder
import app.obsi.core.folder.FolderTree
import app.obsi.core.folder.FolderView
import app.obsi.core.share.SyncEntry
import app.obsi.core.share.SyncFile
import app.obsi.core.share.SyncMerge
import app.obsi.core.share.SyncState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderTreeTest {
    // Work › Research › a1 ; Work › a2 ; Home › a3 ; a4 loose ; "Empty" is only a record.
    private val items = listOf(Filed("a1", "Work/Research"), Filed("a2", "Work"), Filed("a3", "Home"), Filed("a4", ""))
    private val records = listOf(Folder("articles", "Empty", made = 1))

    private fun after(items: List<Filed>, moves: Map<String, String>) = items.map { f -> moves[f.id]?.let { f.copy(path = it) } ?: f }

    @Test fun foldersNestByTheirPath() {
        assertEquals(listOf("Empty", "Home", "Work", "Work/Research"), FolderTree.all(items, records))
        assertEquals(listOf("Empty", "Home", "Work"), FolderTree.children(items, records, ""))
        assertEquals(listOf("Work/Research"), FolderTree.children(items, records, "Work"))
        assertEquals(listOf("a4"), FolderTree.itemsIn(items, ""))
        assertEquals(listOf("a2"), FolderTree.itemsIn(items, "Work"))
        assertEquals(setOf("a1", "a2"), FolderTree.itemsUnder(items, "Work").toSet())
    }

    @Test fun aFolderAboveAnItemIsThereWithNoRecord() {
        val deep = listOf(Filed("x", "A/B/C"))
        assertEquals(listOf("A", "A/B", "A/B/C"), FolderTree.all(deep, emptyList()))
        assertEquals(listOf("A"), FolderTree.children(deep, emptyList(), ""))
    }

    @Test fun bigAndSmallLettersAreOneFolder() {
        val mixed = listOf(Filed("x", "Work"), Filed("y", "work/ideas"))
        assertEquals(listOf("Work", "Work/ideas"), FolderTree.all(mixed, emptyList()))
        assertEquals(listOf("x"), FolderTree.itemsIn(mixed, "WORK"))
        // A record's spelling wins over an item's.
        assertEquals(listOf("WORK", "WORK/ideas"), FolderTree.all(mixed, listOf(Folder("articles", "WORK"))))
    }

    @Test fun cleanAndNames() {
        assertEquals("Work/Research", FolderTree.clean(" Work//Research/ "))
        assertEquals("Research", FolderTree.name("Work/Research"))
        assertEquals("Work", FolderTree.parent("Work/Research"))
        assertEquals("", FolderTree.parent("Work"))
        assertEquals("A B", FolderTree.cleanName(" A/B "))
        assertEquals("Work › Research", FolderTree.where("Work/Research"))
    }

    @Test fun aFolderCannotGoInsideItself() {
        assertFalse(FolderTree.canMove("Work", "Work"))
        assertFalse(FolderTree.canMove("Work", "Work/Research"))
        assertFalse(FolderTree.canMove("Work", "work/research/deeper"))
        // Where it is already: nothing to do.
        assertFalse(FolderTree.canMove("Work/Research", "Work"))
        assertTrue(FolderTree.canMove("Work/Research", ""))
        assertTrue(FolderTree.canMove("Home", "Work"))
        // "Workshop" is not inside "Work".
        assertTrue(FolderTree.canMove("Work", "Workshop"))
        val c = FolderTree.moveFolder(items, records, "Work", "Work/Research")
        assertTrue(c.items.isEmpty())
        assertEquals(records, c.folders)
    }

    @Test fun movingAFolderTakesWhatIsInIt() {
        val c = FolderTree.moveFolder(items, records, "Work", "Home")
        assertEquals(mapOf("a1" to "Home/Work/Research", "a2" to "Home/Work"), c.items)
        assertEquals(mapOf("Work" to "Home/Work", "Work/Research" to "Home/Work/Research"), c.renamed)
        val moved = after(items, c.items)
        assertEquals(listOf("Empty", "Home"), FolderTree.children(moved, c.folders, ""))
    }

    @Test fun movingOntoAFolderOfTheSameNameJoinsIt() {
        val two = listOf(Filed("a", "Old/Notes"), Filed("b", "Notes"))
        val c = FolderTree.moveFolder(two, listOf(Folder("articles", "Old/Notes"), Folder("articles", "Notes")), "Old/Notes", "")
        assertEquals(mapOf("a" to "Notes"), c.items)
        assertEquals(1, c.folders.count { FolderTree.same(it.path, "Notes") })
        assertEquals(setOf("a", "b"), FolderTree.itemsIn(after(two, c.items), "Notes").toSet())
    }

    @Test fun renameKeepsItWhereItIs() {
        val c = FolderTree.rename(items, records, "Work/Research", "Papers")
        assertEquals(mapOf("a1" to "Work/Papers"), c.items)
        // An empty folder is renamed through its record.
        val e = FolderTree.rename(items, records, "Empty", "Later")
        assertEquals(listOf("Later"), e.folders.map { it.path })
        // A slash in a new name does not nest it.
        assertEquals(mapOf("a3" to "A B"), FolderTree.rename(items, records, "Home", "A/B").items)
        assertTrue(FolderTree.rename(items, records, "Home", "  ").items.isEmpty())
    }

    @Test fun deletingATopFolderPutsItsItemsAtTheTop() {
        val c = FolderTree.delete(items, records, "Home")
        assertEquals(mapOf("a3" to ""), c.items)
        assertEquals(setOf("a3", "a4"), FolderTree.itemsIn(after(items, c.items), "").toSet())
    }

    @Test fun deletingNeverDeletesWhatIsInside() {
        val c = FolderTree.delete(items, records, "Work")
        // Research moves up to the top, and so does the article right in Work.
        assertEquals(mapOf("a1" to "Research", "a2" to ""), c.items)
        assertEquals(mapOf("Work/Research" to "Research"), c.renamed)
        val now = after(items, c.items)
        assertEquals(items.size, now.size)
        assertEquals(listOf("Empty", "Home", "Research"), FolderTree.children(now, c.folders, ""))
        // An empty folder's record goes.
        assertTrue(FolderTree.delete(items, records, "Empty").folders.isEmpty())
    }

    @Test fun deletingANestedFolderMovesItUpOneLevel() {
        val c = FolderTree.delete(items, records, "Work/Research")
        assertEquals(mapOf("a1" to "Work"), c.items)
    }

    @Test fun newFoldersAndYourOrder() {
        var recs = FolderTree.created(items, records, "articles", "Zed", 5)
        assertEquals(0L, recs.last().order)
        assertEquals(listOf("Empty", "Home", "Work", "Zed"), FolderTree.children(items, recs, ""))
        // Making one that is there already adds nothing.
        assertEquals(recs, FolderTree.created(items, recs, "articles", "home", 6))
        recs = FolderTree.reorder(items, recs, "articles", "Zed", -1, 7)
        assertEquals(listOf("Empty", "Home", "Zed", "Work"), FolderTree.children(items, recs, ""))
        recs = FolderTree.reorder(items, recs, "articles", "Zed", -10, 8)
        assertEquals(listOf("Zed", "Empty", "Home", "Work"), FolderTree.children(items, recs, ""))
        // Once placed, a new folder goes after the placed ones.
        recs = FolderTree.created(items, recs, "articles", "Alpha", 9)
        assertEquals("Alpha", FolderTree.children(items, recs, "").last())
    }

    @Test fun labels() {
        assertEquals("Empty", FolderTree.label(0, 0, "article", "articles"))
        assertEquals("1 folder · 2 articles", FolderTree.label(1, 2, "article", "articles"))
        assertEquals("1 article", FolderTree.label(0, 1, "article", "articles"))
    }

    @Test fun viewCountsCoversAndWhere() {
        val v = FolderView("articles", items, items.map { it.id }.toSet(), records, emptyList())
        assertEquals(2, v.count("Work"))
        assertEquals(4, v.count(""))
        assertEquals("1 folder · 2 articles", v.label("Work", "article", "articles"))
        assertEquals(listOf("a1", "a2"), v.coverIds("Work"))
        assertEquals("Work/Research", v.folderOf("a1"))
        assertEquals(listOf("a4"), v.itemsIn(""))
        assertEquals(listOf("Work/Research"), v.children("Work"))
        assertEquals(listOf("Work", "Empty", "Home").sorted(), v.children("", "az").sorted())
        assertEquals("Work", v.children("", "size").first())
    }

    @Test fun aPrivateFolderHidesEverythingInIt() {
        val marks = listOf(FolderTree.markId("articles", "Work"))
        val v = FolderView("articles", items, items.map { it.id }.toSet(), records, marks)
        assertEquals(listOf("Empty", "Home"), v.children(""))
        assertFalse(v.has("Work/Research"))
        assertTrue(v.hidden("a1"))
        assertTrue(v.hidden("a2"))
        assertFalse(v.hidden("a3"))
        assertEquals(2, v.count(""))
        assertTrue(v.isPrivate("Work"))
        // Another app's space is not touched.
        assertEquals(3, FolderView("books", items, items.map { it.id }.toSet(), records, marks).children("").size)
    }

    @Test fun aFolderOfPrivateItemsShowsItsCountOnlyWhenUnlocked() {
        val visible = setOf("a2", "a3", "a4")
        val locked = FolderView("articles", items, visible, records, emptyList(), unlocked = false)
        assertEquals(0, locked.count("Work/Research"))
        assertTrue(locked.has("Work/Research"))
        assertEquals(emptyList<String>(), locked.itemsIn("Work/Research"))
        val open = FolderView("articles", items, visible, records, emptyList(), unlocked = true)
        assertEquals(1, open.count("Work/Research"))
    }

    @Test fun listsBecomeFolders() {
        val lists = listOf(
            Playlist("l2", "Work/Research", videoIds = listOf("a", "b"), importedAt = 20),
            Playlist("l1", "Reading", videoIds = listOf("b", "c", "gone"), importedAt = 10),
            Playlist("later", "Read later", videoIds = listOf("d"), importedAt = 5),
            Playlist("l3", "Empty list", importedAt = 30),
        )
        val now = mapOf("a" to "", "b" to "", "c" to "", "d" to "", "e" to "Books/Old")
        val m = FolderTree.fromLists(lists, now, skip = setOf("later"))
        // b was in both: the list made first wins, the other is kept as a note.
        assertEquals(mapOf("b" to "Reading", "c" to "Reading", "a" to "Work/Research"), m.items)
        assertEquals(mapOf("b" to listOf("Work/Research")), m.alsoIn)
        assertEquals(listOf("Reading", "Work/Research", "Empty list"), m.folders)
        // Read later stays a list, and an item gone from the library is left out.
        assertNull(m.items["d"])
        assertNull(m.items["gone"])
    }

    @Test fun anItemInAFolderKeepsItWhenListsMove() {
        val lists = listOf(Playlist("l1", "Reading", videoIds = listOf("e")))
        val m = FolderTree.fromLists(lists, mapOf("e" to "Books/Old"))
        assertTrue(m.items.isEmpty())
        assertEquals(mapOf("e" to listOf("Reading")), m.alsoIn)
    }

    @Test fun migratingTwiceGivesTheSameFolders() {
        val lists = listOf(Playlist("l1", "Reading", videoIds = listOf("a"), importedAt = 1), Playlist("l2", "reading", videoIds = listOf("b"), importedAt = 2))
        val m = FolderTree.fromLists(lists, mapOf("a" to "", "b" to ""))
        assertEquals(listOf("Reading"), m.folders)
        assertEquals(mapOf("a" to "Reading", "b" to "Reading"), m.items)
        // A second phone, after the first phone's moves came in, moves nothing more.
        val again = FolderTree.fromLists(lists, mapOf("a" to "Reading", "b" to "Reading"))
        assertTrue(again.items.isEmpty())
        assertTrue(again.alsoIn.isEmpty())
    }

    @Test fun twoPhonesMakingOneFolderGetOneFolder() {
        fun json(f: Folder) = storeJson.encodeToJsonElement(Folder.serializer(), f)
        val mine = Folder("articles", "Work", made = 1)
        val theirs = Folder("articles", "work", made = 2)
        assertEquals(mine.key, theirs.key)
        val remote = SyncFile(device = "b", items = mapOf(theirs.key to SyncEntry(50, json(theirs))))
        val r = SyncMerge.merge(SyncState(), mapOf(mine.key to json(mine)), listOf(remote), now = 100)
        assertEquals(setOf(mine.key), r.ownItems.keys)
        // Items from both phones sit in one folder, whatever letters each used.
        val items = listOf(Filed("x", "Work"), Filed("y", "work"))
        assertEquals(listOf("Work"), FolderTree.all(items, emptyList()))
        assertEquals(setOf("x", "y"), FolderTree.itemsIn(items, "Work").toSet())
    }

    @Test fun aFolderDeletedOnOnePhoneStaysDeleted() {
        fun json(f: Folder) = storeJson.encodeToJsonElement(Folder.serializer(), f)
        val f = Folder("articles", "Old", made = 1)
        // This phone knew the folder, then deleted it; the other phone's copy is older than the delete.
        val known = SyncState(known = mapOf(f.key to SyncState.Known(SyncMerge.fingerprint(json(f)), 10)))
        val remote = SyncFile(device = "b", items = mapOf(f.key to SyncEntry(10, json(f))))
        val r = SyncMerge.merge(known, emptyMap(), listOf(remote), now = 100)
        assertTrue(r.changed.isEmpty())
        assertTrue(f.key in r.state.gone)
    }
}
