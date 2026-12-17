package app.obsi.core

import app.obsi.core.data.storeJson
import app.obsi.core.share.DeviceSync
import app.obsi.core.share.SyncEntry
import app.obsi.core.share.SyncFile
import app.obsi.core.share.SyncMerge
import app.obsi.core.share.SyncState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import org.junit.Assert.assertEquals
import org.junit.Test

/** Sync reads the vault slowly. Edits made in that time must survive when sync puts its changes in. */
class DeviceSyncLiveTest {
    @Serializable data class Item(val id: String, val pos: Int)

    private class Fake(start: List<Item>, useEdit: Boolean) {
        val state = MutableStateFlow(start)
        val c = DeviceSync.Collection(
            name = "test", serializer = Item.serializer(), idOf = { it.id },
            current = { state.value }, replace = { state.value = it }, changes = state,
            edit = if (useEdit) { f -> state.update(f) } else null,
        )
    }

    private fun json(list: List<Item>): Map<String, JsonElement> =
        list.associate { it.id to storeJson.encodeToJsonElement(Item.serializer(), it) }

    private fun run(useEdit: Boolean) {
        val start = listOf(Item("a", 1), Item("b", 1), Item("c", 1))
        val f = Fake(start, useEdit)
        // Sync reads the list, then the vault.
        val seen = json(f.c.current())
        val s1 = SyncMerge.merge(SyncState(), seen, emptyList(), 100).state
        val remote = SyncFile(
            device = "other",
            items = mapOf(
                "a" to SyncEntry(200, storeJson.encodeToJsonElement(Item.serializer(), Item("a", 9))),
                "b" to SyncEntry(200, storeJson.encodeToJsonElement(Item.serializer(), Item("b", 9))),
                "c" to SyncEntry(50, storeJson.encodeToJsonElement(Item.serializer(), Item("c", 1))),
                "n" to SyncEntry(200, storeJson.encodeToJsonElement(Item.serializer(), Item("n", 5))),
            ),
        )
        val r = SyncMerge.merge(s1, seen, listOf(remote), 300)
        // Meanwhile, on this phone: b is read further, d is added, c is removed.
        f.state.update { l -> l.map { if (it.id == "b") it.copy(pos = 2) else it }.filterNot { it.id == "c" } + Item("d", 1) }
        DeviceSync.apply(f.c, seen, r.changed, r.removed)
        val out = f.state.value.associate { it.id to it.pos }
        assertEquals("a untouched here takes the other phone's copy", 9, out["a"])
        assertEquals("b edited during sync keeps its edit", 2, out["b"])
        assertEquals("d added during sync stays", 1, out["d"])
        assertEquals("n from the other phone comes in", 5, out["n"])
        assertEquals("c removed during sync stays removed", null, out["c"])
        assertEquals(4, f.state.value.size)
    }

    @Test fun editsDuringSyncSurviveWithEdit() = run(useEdit = true)
    @Test fun editsDuringSyncSurviveWithReplaceOnly() = run(useEdit = false)

    @Test fun removalSkipsAnItemEditedDuringSync() {
        val f = Fake(listOf(Item("a", 1), Item("b", 1)), useEdit = true)
        val seen = json(f.c.current())
        f.state.update { l -> l.map { if (it.id == "a") it.copy(pos = 3) else it } }
        DeviceSync.apply(f.c, seen, emptyMap(), setOf("a", "b"))
        assertEquals(listOf(Item("a", 3)), f.state.value)
    }
}
