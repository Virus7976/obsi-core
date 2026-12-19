package app.obsi.core

import app.obsi.core.data.Playlist
import app.obsi.core.data.PlaylistTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistTreeTest {
    private fun folder(id: String, parent: String = "") = Playlist(id, id.replaceFirstChar { it.uppercase() }, folder = true, parent = parent)
    private fun list(id: String, parent: String = "", vararg videos: String) = Playlist(id, id, videoIds = videos.toList(), parent = parent)

    // music > motivation > talks ; music > goggins ; chill at the top
    private val all = listOf(
        folder("music"), folder("motivation", "music"), folder("talks", "motivation"),
        list("goggins", "music", "v1", "v2"), list("speech", "talks", "v3"), list("chill", "", "v4"),
    )

    @Test fun childrenPutFoldersFirst() {
        assertEquals(listOf("music", "chill"), PlaylistTree.children(all, "").map { it.id })
        assertEquals(listOf("motivation", "goggins"), PlaylistTree.children(all, "music").map { it.id })
        assertEquals(listOf("speech"), PlaylistTree.children(all, "talks").map { it.id })
    }

    @Test fun aMissingParentCountsAsTheTop() {
        val orphan = all + list("lost", "gone-folder")
        assertTrue(PlaylistTree.children(orphan, "").any { it.id == "lost" })
        // A playlist is never a folder: something pointing at one sits at the top.
        val inList = all + list("odd", "chill")
        assertTrue(PlaylistTree.children(inList, "").any { it.id == "odd" })
    }

    @Test fun pathAndWhere() {
        assertEquals(listOf("music", "motivation", "talks"), PlaylistTree.path(all, "speech").map { it.id })
        assertEquals("Music › Motivation", PlaylistTree.where(all, "talks"))
        assertEquals("", PlaylistTree.where(all, "chill"))
    }

    @Test fun moveIntoAFolder() {
        val moved = PlaylistTree.move(all, listOf("chill"), "talks")
        assertEquals("talks", moved.first { it.id == "chill" }.parent)
        assertEquals(listOf("speech", "chill"), PlaylistTree.children(moved, "talks").map { it.id })
        // Back to the top.
        assertEquals("", PlaylistTree.move(moved, listOf("chill"), "").first { it.id == "chill" }.parent)
    }

    @Test fun aFolderNeverGoesInsideItself() {
        assertFalse(PlaylistTree.canMove(all, "music", "music"))
        assertFalse(PlaylistTree.canMove(all, "music", "motivation"))
        assertFalse(PlaylistTree.canMove(all, "music", "talks"))
        assertTrue(PlaylistTree.canMove(all, "talks", "music"))
        // Nor into a playlist.
        assertFalse(PlaylistTree.canMove(all, "chill", "goggins"))
        val tried = PlaylistTree.move(all, listOf("music"), "talks")
        assertEquals(all, tried)
        assertEquals(listOf("music"), PlaylistTree.targets(all, listOf("chill")).filter { it.id == "music" }.map { it.id })
        assertFalse(PlaylistTree.targets(all, listOf("motivation")).any { it.id == "talks" || it.id == "motivation" })
    }

    @Test fun deletingAFolderMovesItsInsideUpOneLevel() {
        val after = PlaylistTree.deleteFolder(all, "motivation")
        assertFalse(after.any { it.id == "motivation" })
        assertEquals("music", after.first { it.id == "talks" }.parent)
        // Deeper things keep their own folder.
        assertEquals("talks", after.first { it.id == "speech" }.parent)
        // Nothing but the folder is gone.
        assertEquals(all.size - 1, after.size)
        // A top folder's inside goes to the top.
        val top = PlaylistTree.deleteFolder(all, "music")
        assertEquals(listOf("motivation", "chill", "goggins").sorted(), PlaylistTree.children(top, "").map { it.id }.sorted())
        // A playlist is not deleted as a folder.
        assertEquals(all, PlaylistTree.deleteFolder(all, "chill"))
    }

    @Test fun aLoopFromTwoPhonesStillShows() {
        val loop = listOf(folder("a", "b"), folder("b", "a"), list("x", "a"))
        val top = PlaylistTree.children(loop, "").map { it.id }
        assertTrue("a" in top && "b" in top)
        // And walking up stops.
        PlaylistTree.path(loop, "x")
    }

    @Test fun videosOfAFolderComeFromEveryPlaylistInside() {
        assertEquals(listOf("v1", "v2", "v3"), PlaylistTree.videoIds(all, "music").sorted())
        assertEquals(listOf("v4"), PlaylistTree.videoIds(all, "chill"))
    }

    @Test fun counts() {
        assertEquals("1 folder · 1 playlist", PlaylistTree.countLabel(all, "music"))
        assertEquals("Empty", PlaylistTree.countLabel(all + folder("new"), "new"))
    }

    @Test fun sortsKeepFoldersFirst() {
        val nodes = PlaylistTree.children(all, "music") + all.first { it.id == "chill" }
        assertEquals(listOf("motivation", "chill", "goggins"), PlaylistTree.sorted(all, nodes, "az").map { it.id })
        assertEquals(listOf("motivation", "goggins", "chill"), PlaylistTree.sorted(all, nodes, "size").map { it.id })
        val played = mapOf("v4" to 50L, "v1" to 10L)
        assertEquals(listOf("motivation", "chill", "goggins"), PlaylistTree.sorted(all, nodes, "played") { played[it] ?: 0L }.map { it.id })
    }

    @Test fun oldPlaylistsLoadWithNoFolder() {
        val json = """[{"id":"p1","title":"Old","videoIds":["a"]}]"""
        val back = app.obsi.core.data.storeJson.decodeFromString(kotlinx.serialization.builtins.ListSerializer(Playlist.serializer()), json)
        assertEquals("", back.single().parent)
        assertFalse(back.single().folder)
        assertEquals(listOf("p1"), PlaylistTree.children(back, "").map { it.id })
    }

    @Test fun moveUpAndDownStaysAmongItsKind() {
        val top = all + list("focus", "", "v5") + folder("work")
        // Folders first: music, work. Playlists: chill, focus.
        assertEquals(listOf("music", "work", "chill", "focus"), PlaylistTree.children(top, "").map { it.id })
        val up = PlaylistTree.moveBy(top, "focus", -1)
        assertEquals(listOf("music", "work", "focus", "chill"), PlaylistTree.children(up, "").map { it.id })
        // A playlist never jumps above a folder, and the first one stays where it is.
        assertEquals(up, PlaylistTree.moveBy(up, "focus", -1))
        val down = PlaylistTree.moveBy(top, "music", 1)
        assertEquals(listOf("work", "music", "chill", "focus"), PlaylistTree.children(down, "").map { it.id })
        // Inside a folder only its own things move; nothing is lost or added.
        assertEquals(top.size, down.size)
        assertEquals(top.toSet(), down.toSet())
        assertEquals(PlaylistTree.children(top, "music"), PlaylistTree.children(down, "music"))
    }
}
