package app.obsi.core.share

import android.content.Context
import app.obsi.core.Brand
import app.obsi.core.ObsiHost
import app.obsi.core.data.storeJson
import app.obsi.core.obsidian.ObsiFolder
import app.obsi.core.obsidian.VaultNotes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import java.io.File

/**
 * The same library on every phone and tablet, through the vault.
 *
 * Each device writes only its own file, Obsi/<App>/Sync/<collection>-<device>.json, and reads the
 * others'. So whatever syncs the vault (Obsidian Sync, Syncthing, Remotely Save) never sees two devices
 * write the same file. Per item, the newest change wins; a removal is kept as a dated mark, so it wins
 * over older copies on other devices.
 */
object DeviceSync {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val collections = ArrayList<Collection<*>>()
    private var started = false

    /** One kind of thing to keep the same on every device: the library, playlists, highlights. */
    class Collection<T>(
        val name: String,
        val serializer: KSerializer<T>,
        val idOf: (T) -> String,
        val current: () -> List<T>,
        val replace: (List<T>) -> Unit,
        val changes: Flow<Any?>,
    )

    fun <T> add(c: Collection<T>) { collections += c }

    /** Starts syncing: when the app comes to the front, and a minute after each change. */
    @OptIn(FlowPreview::class)
    fun start(context: Context) {
        if (started) return
        started = true
        val app = context.applicationContext
        runCatching {
            androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
                override fun onStart(owner: androidx.lifecycle.LifecycleOwner) { now(app) }
            })
        }
        collections.forEach { c -> scope.launch { c.changes.drop(1).debounce(60_000).collect { now(app) } } }
    }

    /** Syncs every collection now, off the main thread. */
    fun now(context: Context) {
        scope.launch { runCatching { syncAll(context) } }
    }

    private fun settings(context: Context) = (context.applicationContext as? ObsiHost)?.settings?.value

    suspend fun syncAll(context: Context): Int = lock.withLock {
        val s = settings(context) ?: return 0
        if (!s.deviceSync || !VaultNotes.hasVault(s)) return 0
        var changed = 0
        collections.forEach { c -> changed += runCatching { one(context, c) }.getOrDefault(0) }
        context.getSharedPreferences("obsi-core", Context.MODE_PRIVATE).edit().putLong("syncAt", System.currentTimeMillis()).apply()
        changed
    }

    fun lastAt(context: Context): Long = context.getSharedPreferences("obsi-core", Context.MODE_PRIVATE).getLong("syncAt", 0L)

    /** This device's id. Made once. */
    fun device(context: Context): String {
        val p = context.getSharedPreferences("obsi-core", Context.MODE_PRIVATE)
        return p.getString("deviceId", null) ?: java.util.UUID.randomUUID().toString().take(8).also { p.edit().putString("deviceId", it).apply() }
    }

    private fun <T> one(context: Context, c: Collection<T>): Int {
        val s = settings(context) ?: return 0
        val folder = ObsiFolder.of(s, "Sync")
        val me = device(context)
        val stateFile = File(context.filesDir, "sync/${c.name}.json")
        val state = runCatching { storeJson.decodeFromString(SyncState.serializer(), stateFile.readText()) }.getOrDefault(SyncState())
        val dir = VaultNotes.folder(context, s, folder, true) ?: return 0

        // Others' files.
        val prefix = "${c.name}-"
        val remotes = dir.listFiles().filter { f ->
            val n = f.name.orEmpty()
            f.isFile && n.startsWith(prefix) && n.endsWith(".json") && n != "$prefix$me.json"
        }.mapNotNull { f ->
            runCatching {
                context.contentResolver.openInputStream(f.uri)!!.bufferedReader().use { storeJson.decodeFromString(SyncFile.serializer(), it.readText()) }
            }.getOrNull()
        }

        val items = c.current()
        val local = LinkedHashMap<String, JsonElement>()
        items.forEach { local[c.idOf(it)] = storeJson.encodeToJsonElement(c.serializer, it) }
        val result = SyncMerge.merge(state, local, remotes, System.currentTimeMillis())

        if (result.changed.isNotEmpty() || result.removed.isNotEmpty()) {
            val byId = LinkedHashMap<String, T>()
            items.forEach { byId[c.idOf(it)] = it }
            result.removed.forEach { byId.remove(it) }
            val added = ArrayList<T>()
            result.changed.forEach { (id, data) ->
                val t = runCatching { storeJson.decodeFromJsonElement(c.serializer, data) }.getOrNull() ?: return@forEach
                if (byId.containsKey(id)) byId[id] = t else added += t
            }
            c.replace(added + byId.values)
        }

        // Write our own file when it changed.
        val own = SyncFile(device = me, name = android.os.Build.MODEL, at = System.currentTimeMillis(), items = result.ownItems, gone = result.state.gone)
        val text = storeJson.encodeToString(SyncFile.serializer(), own.copy(at = 0))
        val hash = text.hashCode()
        if (hash != result.state.writtenHash) {
            val f = dir.findFile("$prefix$me.json") ?: dir.createFile("application/octet-stream", "$prefix$me.json")
            if (f != null) {
                context.contentResolver.openOutputStream(f.uri, "wt")!!.use { it.write(storeJson.encodeToString(SyncFile.serializer(), own).toByteArray()) }
            }
        }
        stateFile.parentFile?.mkdirs()
        stateFile.writeText(storeJson.encodeToString(SyncState.serializer(), result.state.copy(writtenHash = hash)))
        return result.changed.size + result.removed.size
    }
}

@Serializable
data class SyncEntry(val at: Long, val data: JsonElement)

@Serializable
data class SyncFile(
    val v: Int = 1,
    val device: String = "",
    val name: String = "",
    val at: Long = 0L,
    val items: Map<String, SyncEntry> = emptyMap(),
    val gone: Map<String, Long> = emptyMap(),
)

/** What this device knew at the last sync: a fingerprint and change time per item, and removals. */
@Serializable
data class SyncState(
    val known: Map<String, Known> = emptyMap(),
    val gone: Map<String, Long> = emptyMap(),
    val writtenHash: Int = 0,
) {
    @Serializable
    data class Known(val hash: Int, val at: Long)
}

/** The merge, with no Android in it, so it can be tested. */
object SyncMerge {
    private const val KEEP_GONE_MS = 180L * 24 * 60 * 60 * 1000

    class Result(
        /** Items to put in or replace here, by id. */
        val changed: Map<String, JsonElement>,
        /** Ids to take out here. */
        val removed: Set<String>,
        /** What this device writes to its own file. */
        val ownItems: Map<String, SyncEntry>,
        val state: SyncState,
    )

    fun fingerprint(e: JsonElement): Int = e.toString().hashCode()

    fun merge(old: SyncState, local: Map<String, JsonElement>, remotes: List<SyncFile>, now: Long): Result {
        val known = HashMap(old.known)
        val gone = HashMap(old.gone)
        // 1. What changed here since the last sync gets the time of now.
        val remoteIds = HashSet<String>().apply { remotes.forEach { addAll(it.items.keys) } }
        local.forEach { (id, data) ->
            val h = fingerprint(data)
            // An item this device never synced, that another device has: the other copy wins, so a new
            // phone does not overwrite newer work with what it had before.
            if (known[id] == null && id in remoteIds) known[id] = SyncState.Known(h, 0L)
            else if (known[id]?.hash != h) known[id] = SyncState.Known(h, now)
            gone.remove(id)
        }
        (known.keys - local.keys).toList().forEach { id -> known.remove(id); gone[id] = maxOf(gone[id] ?: 0L, now) }

        // 2. The newest copy of each item wins; a newer removal wins over it.
        val changed = LinkedHashMap<String, JsonElement>()
        val removed = HashSet<String>()
        val ids = LinkedHashSet<String>().apply { addAll(local.keys); remotes.forEach { addAll(it.items.keys) } }
        val goneAll = HashMap(gone).apply { remotes.forEach { r -> r.gone.forEach { (id, at) -> if (at > (this[id] ?: 0L)) this[id] = at } } }
        val own = LinkedHashMap<String, SyncEntry>()
        for (id in ids) {
            var bestAt = known[id]?.at ?: -1L
            var best: JsonElement? = local[id]
            for (r in remotes) {
                val e = r.items[id] ?: continue
                if (e.at > bestAt) { bestAt = e.at; best = e.data }
            }
            val goneAt = goneAll[id] ?: -1L
            if (best == null || goneAt >= bestAt) {
                if (local.containsKey(id)) removed += id
                known.remove(id)
                gone[id] = maxOf(goneAt, gone[id] ?: 0L)
                continue
            }
            if (local[id] == null || fingerprint(local[id]!!) != fingerprint(best)) changed[id] = best
            known[id] = SyncState.Known(fingerprint(best), bestAt)
            own[id] = SyncEntry(bestAt, best)
        }
        goneAll.forEach { (id, at) -> if (id !in own && at > (gone[id] ?: 0L)) gone[id] = at }
        val keptGone = gone.filterValues { now - it < KEEP_GONE_MS }
        return Result(changed, removed, own, SyncState(known, keptGone, old.writtenHash))
    }
}
