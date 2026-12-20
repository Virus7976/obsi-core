package app.obsi.core.share

import app.obsi.core.obsidian.GitSync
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

    /**
     * One kind of thing to keep the same on every device: the library, playlists, highlights.
     *
     * [edit], when given, changes the list in one step: it gets a function from the list as it is at
     * that moment to the new list, and should run it atomically (for example inside a StateFlow update)
     * and save the result. Sync applies its changes through it, so an edit made while sync read the
     * vault is never lost. Without it, sync reads [current] again right before [replace], which leaves
     * only a tiny gap.
     */
    class Collection<T>(
        val name: String,
        val serializer: KSerializer<T>,
        val idOf: (T) -> String,
        val current: () -> List<T>,
        val replace: (List<T>) -> Unit,
        val changes: Flow<Any?>,
        val edit: (((List<T>) -> List<T>) -> Unit)? = null,
        /**
         * When given, two copies of one item are joined instead of the newest one winning whole. It gets
         * the newer copy first, then the older one, and returns the joined item: for example the union of
         * the highlights in a video, while the play position comes from the newer copy. It must give the
         * same answer whichever device runs it, so every device ends up with the same item.
         */
        val combine: ((newer: T, older: T) -> T)? = null,
        /**
         * When given, the item with the parts that change all the time taken out (like a play position).
         * A change only in those parts rewrites this device's file in the vault at most once an hour, so a
         * big file is not written again every minute while a video plays.
         */
        val quiet: ((T) -> T)? = null,
    )

    fun <T> add(c: Collection<T>) { collections += c }

    /** Item ids that sync just changed here, with when: their highlights were made on another device. */
    private val arrivals = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * True when the latest change to item [id] came from another device through sync, within the last ten seconds (the list shows the change at once).
     * It answers once per arrival. Notes are written only by the device a highlight was made on, so two phones
     * never both write the same note after sync joins their highlights.
     */
    fun cameFromSync(id: String, now: Long = System.currentTimeMillis()): Boolean {
        val at = arrivals.remove(id) ?: return false
        return now - at < 10_000
    }

    /** Marks [ids] as changed by sync. Before the change is applied, so whoever watches the list sees the mark first. */
    internal fun arrived(ids: kotlin.collections.Collection<String>, now: Long = System.currentTimeMillis()) {
        ids.forEach { arrivals[it] = now }
    }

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
        val decode: (JsonElement) -> T = { storeJson.decodeFromJsonElement(c.serializer, it) }
        val combine = c.combine?.let { join ->
            { newer: JsonElement, older: JsonElement ->
                runCatching { storeJson.encodeToJsonElement(c.serializer, join(decode(newer), decode(older))) }.getOrDefault(newer)
            }
        }
        val result = SyncMerge.merge(state, local, remotes, System.currentTimeMillis(), combine)

        apply(c, local, result.changed, result.removed)

        // Write our own file when it changed.
        val own = SyncFile(device = me, name = android.os.Build.MODEL, at = System.currentTimeMillis(), items = result.ownItems, gone = result.state.gone)
        val text = storeJson.encodeToString(SyncFile.serializer(), own.copy(at = 0))
        val hash = text.hashCode()
        // The same file without the parts that change all the time: when only those changed, wait an hour.
        val quietHash = c.quiet?.let { q -> SyncMerge.quietHash(result.ownItems, result.state.gone) { e -> runCatching { storeJson.encodeToJsonElement(c.serializer, q(decode(e))) }.getOrDefault(e) } } ?: hash
        val now = System.currentTimeMillis()
        val write = SyncMerge.shouldWrite(hash, quietHash, result.state, now)
        var written = result.state
        if (write) {
            val f = dir.findFile("$prefix$me.json") ?: dir.createFile("application/octet-stream", "$prefix$me.json")
            if (f != null) {
                context.contentResolver.openOutputStream(f.uri, "wt")!!.use { it.write(storeJson.encodeToString(SyncFile.serializer(), own).toByteArray()) }
                GitSync.wrote(context)
                written = written.copy(writtenHash = hash, writtenQuiet = quietHash, writtenAt = now)
            }
        }
        stateFile.parentFile?.mkdirs()
        stateFile.writeText(storeJson.encodeToString(SyncState.serializer(), written))
        return result.changed.size + result.removed.size
    }

    /**
     * Puts sync's [changed] and [removed] items into the collection as it is NOW, not as it was when
     * sync read it ([seen]). The reading of the vault is slow, and the person may edit, add or remove
     * things meanwhile. An item edited here since [seen] keeps the edit (the next sync sends it out);
     * an item added here stays. Everything else in the list is left as it is.
     */
    internal fun <T> apply(c: Collection<T>, seen: Map<String, JsonElement>, changed: Map<String, JsonElement>, removed: Set<String>) {
        if (changed.isEmpty() && removed.isEmpty()) return
        val decoded = LinkedHashMap<String, T>()
        changed.forEach { (id, data) ->
            runCatching { storeJson.decodeFromJsonElement(c.serializer, data) }.getOrNull()?.let { decoded[id] = it }
        }
        val step: (List<T>) -> List<T> = { now -> SyncMerge.applyTo(now, c.idOf, { storeJson.encodeToJsonElement(c.serializer, it) }, seen, decoded, removed) }
        arrived(changed.keys + removed)
        val edit = c.edit
        if (edit != null) edit(step) else c.replace(step(c.current()))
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
    /** The written file's hash without the parts that change all the time, and when it was written. */
    val writtenQuiet: Int = 0,
    val writtenAt: Long = 0L,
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

    private const val QUIET_MS = 60L * 60 * 1000

    /** The hash of this device's items with [quiet] applied to each, and its removals. */
    fun quietHash(items: Map<String, SyncEntry>, gone: Map<String, Long>, quiet: (JsonElement) -> JsonElement): Int {
        val sb = StringBuilder()
        items.forEach { (id, e) -> sb.append(id).append('=').append(quiet(e.data).toString()).append(';') }
        gone.forEach { (id, at) -> sb.append('-').append(id).append('@').append(at).append(';') }
        return sb.toString().hashCode()
    }

    /**
     * Whether this device's file must be written again. Nothing changed: no. Something that matters
     * changed (not only the quiet parts): yes. Only quiet parts changed: once an hour at most.
     */
    fun shouldWrite(hash: Int, quietHash: Int, state: SyncState, now: Long): Boolean = when {
        hash == state.writtenHash -> false
        quietHash != state.writtenQuiet -> true
        else -> now - state.writtenAt >= QUIET_MS
    }

    /**
     * The list [now] with sync's changes in it. [seen] is each item as it was when sync read the list.
     * An item that is not as it was then was edited here meanwhile: its edit stays and sync's copy or
     * removal of it is skipped. New items from sync go first, as before. Only changed ids are encoded.
     */
    fun <T> applyTo(
        now: List<T>,
        idOf: (T) -> String,
        encode: (T) -> JsonElement,
        seen: Map<String, JsonElement>,
        changed: Map<String, T>,
        removed: Set<String>,
    ): List<T> {
        fun untouched(id: String, t: T): Boolean {
            val was = seen[id] ?: return false
            return fingerprint(was) == fingerprint(encode(t))
        }
        val out = ArrayList<T>(now.size + changed.size)
        val present = HashSet<String>()
        val kept = ArrayList<T>(now.size)
        for (t in now) {
            val id = idOf(t)
            present += id
            when {
                id in removed && untouched(id, t) -> {}
                id in changed && untouched(id, t) -> kept += changed.getValue(id)
                else -> kept += t
            }
        }
        // New from sync: not here now. One that was here when sync read it was removed here meanwhile, so it stays out.
        changed.forEach { (id, t) -> if (id !in present && id !in seen) out += t }
        out += kept
        return out
    }

    /**
     * [combine], when given, joins the copies of one item instead of the newest one winning whole: it
     * gets the newer copy first and the older one second (see [DeviceSync.Collection.combine]).
     */
    fun merge(
        old: SyncState,
        local: Map<String, JsonElement>,
        remotes: List<SyncFile>,
        now: Long,
        combine: ((newer: JsonElement, older: JsonElement) -> JsonElement)? = null,
    ): Result {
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
            if (combine != null && best != null) {
                // Join every copy, oldest first, so a highlight added on one phone is not lost because
                // another phone played the video later. Copies that are all the same need no join.
                val copies = ArrayList<Pair<Long, JsonElement>>()
                local[id]?.let { copies += (known[id]?.at ?: -1L) to it }
                remotes.forEach { r -> r.items[id]?.let { e -> copies += e.at to e.data } }
                if (copies.map { fingerprint(it.second) }.distinct().size > 1) {
                    // Ties keep a fixed order, by the text, so every device joins them the same way.
                    val sorted = copies.sortedWith(compareBy<Pair<Long, JsonElement>> { it.first }.thenBy { it.second.toString() })
                    var acc = sorted.first().second
                    for (k in 1 until sorted.size) acc = combine(sorted[k].second, acc)
                    best = acc
                }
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
