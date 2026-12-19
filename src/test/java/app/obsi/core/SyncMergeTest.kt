package app.obsi.core

import app.obsi.core.share.SyncEntry
import app.obsi.core.share.SyncFile
import app.obsi.core.share.SyncMerge
import app.obsi.core.share.SyncState
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncMergeTest {
    private fun j(s: String) = JsonPrimitive(s)

    @Test fun newerRemoteCopyWins() {
        val first = SyncMerge.merge(SyncState(), mapOf("a" to j("pos 10")), emptyList(), 100)
        val remote = SyncFile(device = "b", items = mapOf("a" to SyncEntry(200, j("pos 50"))))
        val r = SyncMerge.merge(first.state, mapOf("a" to j("pos 10")), listOf(remote), 300)
        assertEquals(j("pos 50"), r.changed["a"])
    }

    @Test fun localChangeAfterRemoteWins() {
        val s1 = SyncMerge.merge(SyncState(), mapOf("a" to j("v1")), emptyList(), 100).state
        val remote = SyncFile(device = "b", items = mapOf("a" to SyncEntry(150, j("v2"))))
        val r = SyncMerge.merge(s1, mapOf("a" to j("v3")), listOf(remote), 200)
        assertTrue(r.changed.isEmpty())
        assertEquals(j("v3"), r.ownItems["a"]!!.data)
    }

    @Test fun removalSpreadsAndStays() {
        val s1 = SyncMerge.merge(SyncState(), mapOf("a" to j("v1")), emptyList(), 100).state
        val remote = SyncFile(device = "b", items = emptyMap(), gone = mapOf("a" to 150))
        val r = SyncMerge.merge(s1, mapOf("a" to j("v1")), listOf(remote), 200)
        assertTrue("a" in r.removed)
        // The other device still has the old copy from before: it does not come back.
        val old = SyncFile(device = "c", items = mapOf("a" to SyncEntry(100, j("v1"))))
        val r2 = SyncMerge.merge(r.state, emptyMap(), listOf(remote, old), 300)
        assertTrue(r2.changed.isEmpty())
    }

    @Test fun newPhoneDoesNotOverwriteNewerWork() {
        val remote = SyncFile(device = "b", items = mapOf("a" to SyncEntry(500, j("watched to 40 min"))))
        val r = SyncMerge.merge(SyncState(), mapOf("a" to j("watched to 2 min")), listOf(remote), 900)
        assertEquals(j("watched to 40 min"), r.changed["a"])
    }

    @Test fun itemsFromOtherDevicesArrive() {
        val remote = SyncFile(device = "b", items = mapOf("x" to SyncEntry(50, j("new"))))
        val r = SyncMerge.merge(SyncState(), mapOf("a" to j("mine")), listOf(remote), 100)
        assertEquals(j("new"), r.changed["x"])
        assertEquals(setOf("a", "x"), r.ownItems.keys)
    }

    @Test fun nothingChangedWritesTheSame() {
        val s1 = SyncMerge.merge(SyncState(), mapOf("a" to j("v")), emptyList(), 100)
        val s2 = SyncMerge.merge(s1.state, mapOf("a" to j("v")), emptyList(), 500)
        assertEquals(s1.ownItems, s2.ownItems)
    }

    // Copies are sets of words like "x,y": joining is their union, as an app joins the highlights in a video.
    private val union = { newer: kotlinx.serialization.json.JsonElement, older: kotlinx.serialization.json.JsonElement ->
        j((newer.toString().trim('"').split(',') + older.toString().trim('"').split(',')).filter { it.isNotEmpty() }.toSortedSet().joinToString(","))
    }

    @Test fun combineKeepsWhatAnOlderCopyAdded() {
        // This phone added "y" earlier; the other phone touched the item later (a play position) and has "x".
        val s1 = SyncMerge.merge(SyncState(), mapOf("a" to j("x")), emptyList(), 100, union).state
        val remote = SyncFile(device = "b", items = mapOf("a" to SyncEntry(300, j("x"))))
        val r = SyncMerge.merge(s1, mapOf("a" to j("x,y")), listOf(remote), 200, union)
        assertEquals(j("x,y"), r.ownItems["a"]!!.data)
        // And the other way round: the newer remote copy has "z", this older one "y": both stay.
        val remote2 = SyncFile(device = "b", items = mapOf("a" to SyncEntry(900, j("x,z"))))
        val r2 = SyncMerge.merge(r.state, mapOf("a" to j("x,y")), listOf(remote2), 400, union)
        assertEquals(j("x,y,z"), r2.changed["a"])
    }

    @Test fun onlyQuietChangesWaitAnHour() {
        val s = SyncState(writtenHash = 1, writtenQuiet = 7, writtenAt = 1_000)
        assertEquals(false, SyncMerge.shouldWrite(1, 7, s, 2_000))
        assertEquals(true, SyncMerge.shouldWrite(2, 8, s, 2_000))
        assertEquals(false, SyncMerge.shouldWrite(2, 7, s, 2_000))
        assertEquals(true, SyncMerge.shouldWrite(2, 7, s, 1_000 + 60L * 60 * 1000))
    }
}
