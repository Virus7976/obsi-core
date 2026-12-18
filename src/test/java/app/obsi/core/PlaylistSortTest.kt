package app.obsi.core

import app.obsi.core.ai.PlaylistSort
import app.obsi.core.data.Playlist
import app.obsi.core.data.PlaylistTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistSortTest {
    private val lists = listOf(
        Playlist("a", "Goggins", videoIds = listOf("v1")),
        Playlist("b", "Jocko", videoIds = listOf("v2")),
        Playlist("c", "Lo-fi"),
        Playlist("d", "Piano"),
        Playlist("e", "Taxes"),
    )

    @Test fun readsATree() {
        val reply = """```json
            {"folders":[{"name":"Motivation","items":[1,2]},{"name":"Music","items":[],"folders":[{"name":"Calm","items":[3,4]}]}]}
            ```"""
        val plan = PlaylistSort.parse(reply, lists.size)!!
        assertEquals(listOf("Motivation", "Music"), plan.folders.map { it.name })
        assertEquals(listOf(1, 2), plan.folders[0].items)
        assertEquals("Calm", plan.folders[1].folders.single().name)
        assertEquals(4, PlaylistSort.moved(plan))
    }

    @Test fun dropsBadNumbersRepeatsAndEmptyFolders() {
        val reply = """{"folders":[{"name":" Fitness ","items":[1,1,9,0,"x"]},{"name":"Again","items":[1]},{"name":"fitness","items":[2]},{"name":"","items":[3]},{"name":"Nothing"}]}"""
        val plan = PlaylistSort.parse(reply, lists.size)!!
        // "Again" only named a playlist already placed, so it is empty and dropped; same for the duplicate name.
        assertEquals(listOf("Fitness"), plan.folders.map { it.name })
        assertEquals(listOf(1), plan.folders.single().items)
    }

    @Test fun notATreeIsNull() {
        assertNull(PlaylistSort.parse("Sure! Here are some folders.", 3))
        assertNull(PlaylistSort.parse("""{"groups":[]}""", 3))
        assertTrue(PlaylistSort.parse("""{"folders":[]}""", 3)!!.isEmpty)
    }

    @Test fun cleansNames() {
        assertEquals("Work stuff", PlaylistSort.cleanName("  \"Work   stuff/\" "))
        assertEquals(40, PlaylistSort.cleanName("x".repeat(90)).length)
    }

    @Test fun applyMakesFoldersAndReusesOnesThatExist() {
        val existing = lists + Playlist("f1", "Motivation", folder = true)
        val plan = PlaylistSort.parse("""{"folders":[{"name":"motivation","items":[1,2]},{"name":"Music","folders":[{"name":"Calm","items":[3,4]}]}]}""", lists.size)!!
        var n = 0
        val after = PlaylistSort.apply(existing, "", plan, lists, newId = { "new${++n}" })
        assertEquals("f1", after.first { it.id == "a" }.parent)
        assertEquals("f1", after.first { it.id == "b" }.parent)
        val music = after.first { it.title == "Music" }
        val calm = after.first { it.title == "Calm" }
        assertTrue(music.folder && calm.folder)
        assertEquals(music.id, calm.parent)
        assertEquals(calm.id, after.first { it.id == "c" }.parent)
        // Not in the plan: stays where it was.
        assertEquals("", after.first { it.id == "e" }.parent)
        // Only two new folders; Motivation was used again.
        assertEquals(existing.size + 2, after.size)
        assertEquals(setOf("f1", music.id, "e"), PlaylistTree.children(after, "").map { it.id }.toSet())
    }

    @Test fun applyInsideAFolder() {
        val all = listOf(Playlist("top", "Top", folder = true)) + lists.map { it.copy(parent = "top") }
        val plan = PlaylistSort.parse("""{"folders":[{"name":"Calm","items":[3,4]}]}""", lists.size)!!
        val after = PlaylistSort.apply(all, "top", plan, lists.map { it.copy(parent = "top") }, newId = { "calm" })
        assertEquals("top", after.first { it.id == "calm" }.parent)
        assertEquals("calm", after.first { it.id == "d" }.parent)
    }

    @Test fun previewShowsFoldersThenTheirPlaylists() {
        val plan = PlaylistSort.parse("""{"folders":[{"name":"Music","items":[4],"folders":[{"name":"Calm","items":[3]}]}]}""", lists.size)!!
        val lines = PlaylistSort.preview(plan) { lists[it - 1].title }
        assertEquals(
            listOf(PlaylistSort.Line(0, "Music", true), PlaylistSort.Line(1, "Calm", true), PlaylistSort.Line(2, "Lo-fi", false), PlaylistSort.Line(1, "Piano", false)),
            lines,
        )
    }

    @Test fun promptNumbersEachPlaylistWithSomeTitles() {
        val p = PlaylistSort.prompt(lists.take(2), listOf("Old"), titleOf = { if (it == "v1") "Stay hard" else null })
        assertTrue(p.contains("Existing folders: Old"))
        assertTrue(p.contains("1. Goggins — Stay hard"))
        assertTrue(p.contains("2. Jocko\n"))
    }
}
