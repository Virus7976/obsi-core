package app.obsi.core.data


import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

val storeJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    prettyPrint = false
}

/** Small JSON-file store. One file, rewritten on change. Plenty for a personal library. */
abstract class JsonFileStore<T>(private val file: File) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    protected abstract fun encode(value: T): String
    protected abstract fun decode(text: String): T

    private val backup get() = File(file.path + ".bak")

    /**
     * The file, or the copy from the save before it when the file is empty or broken. A phone that dies
     * mid-save can leave an empty file, and reading that as "nothing saved" would wipe the library on
     * the next save.
     */
    protected fun readOrNull(): T? {
        val found = StoreFiles.readChecked(file, backup, ::decode)
        // The file has data this version cannot read. A copy of it is kept, whatever else happens.
        if (found.fileBroken) StoreFiles.keepBroken(file)
        // Nothing could be read, yet there was data: the store starts empty but never saves over it.
        if (found.broken) { unreadable = true; StoreFiles.broken(file) }
        return found.value
    }

    /**
     * True when the file holds data that could not be read, so the store started empty. Nothing is saved
     * then: an empty list written over a library this version could not read would wipe it for good.
     */
    @Volatile var unreadable = false
        private set

    /** The newest value not yet written, or [NOTHING]. */
    private var pending: Any? = NOTHING

    /**
     * Writes the newest value. Many quick changes each start a write, and they can run in any order, so
     * each write takes whatever is newest at that moment. An older value can never land after a newer one.
     */
    protected fun persist(value: T) {
        synchronized(this) { pending = value }
        writeNewest()
    }

    private fun writeNewest(): Job = scope.launch {
        lock.withLock {
            // A restore is swapping files in: a save now would put the old data back over it. The value
            // stays waiting, so it is written by the next save if the restore does not go ahead.
            if (!StoreFiles.beginWrite()) return@withLock
            if (unreadable) { StoreFiles.endWrite(); return@withLock }
            try {
                val next = synchronized(this@JsonFileStore) { pending.also { pending = NOTHING } }
                @Suppress("UNCHECKED_CAST")
                if (next !== NOTHING) runCatching { StoreFiles.write(file, backup, encode(next as T)) }.onFailure { StoreFiles.failed(file, it) }
            } finally {
                StoreFiles.endWrite()
            }
        }
    }

    /** How long [persistSoon] waits before it writes. Override for a store that wants a different gap. */
    protected open val soonMillis: Long = 5_000L

    /** The write [persistSoon] has waiting, or null. */
    private var soon: Job? = null

    /**
     * Like [persist], for edits that come very often, like the playing or reading place. The write waits
     * [soonMillis]; edits in that time only replace the value waiting, so the file is written at most once
     * per gap, not once per edit. A normal [persist] in between writes the newest value at once, and the
     * waiting write then has nothing left to do. Call [flushNow] when the app goes to the background, so
     * the last place is not lost if the phone ends the app.
     */
    protected fun persistSoon(value: T) {
        synchronized(this) {
            pending = value
            if (soon?.isActive == true) return
            soon = scope.launch {
                delay(soonMillis)
                synchronized(this@JsonFileStore) { soon = null }
                writeNewest().join()
            }
        }
    }

    /**
     * Writes a value [persistSoon] still has waiting, now, off the main thread. Does nothing when nothing
     * waits. Call it from the app's onPause or onStop. The returned job ends when the file is written.
     */
    fun flushNow(): Job {
        synchronized(this) {
            soon?.cancel()
            soon = null
        }
        return writeNewest()
    }

    private object NOTHING
}

/** Saving that survives the phone dying halfway: the new text reaches the disk before it replaces the old. */
object StoreFiles {
    fun <T> read(file: File, backup: File, decode: (String) -> T): T? = readChecked(file, backup, decode).value

    /**
     * What a read found. [value] is null when nothing could be read. [broken] is true when that is not
     * because nothing was saved: some copy had data, and none of it could be read. [fileBroken] is true
     * when the file itself had data that could not be read, even if an older copy could.
     */
    class Found<T>(val value: T?, val broken: Boolean, val fileBroken: Boolean)

    fun <T> readChecked(file: File, backup: File, decode: (String) -> T): Found<T> {
        var hadData = false
        fun from(f: File): T? {
            // A file with bytes counts as data even when reading it fails, so a read error is never "empty".
            if (f.length() > 0) hadData = true
            return runCatching { f.readText().takeIf { it.isNotBlank() }?.let(decode) }.getOrNull()
        }
        from(file)?.let { return Found(it, broken = false, fileBroken = false) }
        val fileBroken = hadData
        val older = from(backup) ?: from(day(file))
        return Found(older, broken = older == null && hadData, fileBroken = fileBroken)
    }

    /** Files that held data no copy of which could be read. Their stores save nothing; the app says so. */
    val unreadable = kotlinx.coroutines.flow.MutableStateFlow<Set<String>>(emptySet())

    /** Told when a store could not read its file and started empty. The app shows a message. */
    @Volatile var onBroken: ((String) -> Unit)? = null

    internal fun broken(file: File) {
        runCatching { android.util.Log.e("Obsi", "Could not read ${file.name}; saving it is blocked") }
        unreadable.update { it + file.name }
        runCatching { onBroken?.invoke(file.name) }
    }

    /**
     * Keeps a copy of a file that could not be read, next to it, as name.broken-time, so a later version
     * (or a person) can still get the data out. One copy per size: the same broken file is not copied twice.
     */
    fun keepBroken(file: File): File? = runCatching {
        val len = file.length()
        if (len <= 0) return null
        val dir = file.parentFile ?: return null
        val same = dir.listFiles()?.firstOrNull { it.name.startsWith(file.name + ".broken-") && it.length() == len }
        same ?: File(dir, file.name + ".broken-" + System.currentTimeMillis()).also { file.copyTo(it) }
    }.getOrNull()

    /** The copy of the save before is made at most this often, so many quick saves do not each copy the file. */
    const val BACKUP_GAP = 3 * 60_000L

    /** A second copy, at most a day old. If a bad save also spoiled the last copy, this one is older. */
    fun day(file: File) = File(file.path + ".day")

    /** True while a restore swaps files in. Stores write nothing then. */
    @Volatile var paused = false
        private set
    private val writing = java.util.concurrent.atomic.AtomicInteger()

    /**
     * Stops every store from saving, and waits (at most [waitMillis]) for a save already running to end.
     * A restore calls this just before it swaps its files in. The app is ended right after, so this is
     * not undone on success; [resumeWrites] is for a restore that did not go ahead.
     */
    fun pauseWrites(waitMillis: Long = 3_000L) {
        paused = true
        val end = System.currentTimeMillis() + waitMillis
        while (writing.get() > 0 && System.currentTimeMillis() < end) Thread.sleep(10)
    }

    fun resumeWrites() { paused = false }

    /** A store about to save asks first. False while paused. Every true must be followed by [endWrite]. */
    internal fun beginWrite(): Boolean {
        writing.incrementAndGet()
        if (paused) { writing.decrementAndGet(); return false }
        return true
    }

    internal fun endWrite() { writing.decrementAndGet() }

    /** Told when a save fails, for example when the phone is full. The app shows a message. */
    @Volatile var onFail: ((String) -> Unit)? = null

    internal fun failed(file: File, e: Throwable) {
        android.util.Log.w("Obsi", "Could not save ${file.name}", e)
        runCatching { onFail?.invoke(file.name) }
    }

    /**
     * Writes [text] so the phone dying halfway leaves the old file, never half a file. No backup copy: for
     * files that can be fetched again, like transcripts.
     */
    fun writeAtomic(file: File, text: String) {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        java.io.FileOutputStream(tmp).use { out ->
            out.write(text.toByteArray())
            out.flush()
            out.fd.sync()
        }
        if (!tmp.renameTo(file)) { tmp.copyTo(file, overwrite = true); tmp.delete() }
    }

    fun write(file: File, backup: File, text: String) {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        java.io.FileOutputStream(tmp).use { out ->
            out.write(text.toByteArray())
            out.flush()
            out.fd.sync()
        }
        // Keep the last good copy. A file that is empty now is not good, so it never replaces the copy.
        if (file.length() > 0) {
            if (!backup.exists() || backup.length() == 0L || System.currentTimeMillis() - backup.lastModified() > BACKUP_GAP) file.copyTo(backup, overwrite = true)
            val day = day(file)
            if (!day.exists() || System.currentTimeMillis() - day.lastModified() > 24 * 60 * 60 * 1000L) file.copyTo(day, overwrite = true)
        }
        if (!tmp.renameTo(file)) { tmp.copyTo(file, overwrite = true); tmp.delete() }
    }
}

class SettingsStore(context: Context) : JsonFileStore<AppSettings>(File(context.filesDir, "settings.json")) {
    /** The file, read once: it was read twice on the main thread before. */
    private val saved = readOrNull()
    private val _state = MutableStateFlow(migrate(saved ?: AppSettings(), File(context.filesDir, "settings.json").lastModified()))
    val state: StateFlow<AppSettings> = _state.asStateFlow()
    val value: AppSettings get() = _state.value

    val isFirstRun: Boolean = saved == null && !unreadable

    private fun migrate(s0: AppSettings, savedAt: Long): AppSettings {
        var s = s0
        if (s.tabsVersion < 1) {
            s = s.copy(
                homeTabs = (s.homeTabs.filter { it == "add" || it == "library" } + listOf("add", "library", "playlists", "queue")).distinct()
                    .filter { it in setOf("add", "library", "playlists", "queue") },
            )
        }
        if (s.tabsVersion < 2 && s.vaultFolders.isNotEmpty()) {
            // Older versions copied vault names from imported templates and from clips into the list.
            // Keep the vaults that have a folder, and the one that is selected.
            val keep = s.vaults.filter { it in s.vaultFolders || it == s.vault }
            s = s.copy(vaults = keep, vault = if (s.vault in keep) s.vault else keep.firstOrNull().orEmpty())
        }
        if (s.tabsVersion < 3) s = s.copy(lockStyle = "page", lockBackground = "black")
        // Adding a video is a pop-up now, and playlists live inside the library.
        if (s.tabsVersion < 4) s = s.copy(homeTabs = listOf("library", "feed", "queue"))
        // Purple is the Obsi look now. Ink was only ever the default, so it moves over once.
        if (s.tabsVersion < 5 && s.themePreset == "ink" && s.styleAt == 0L) s = s.copy(themePreset = "obsidian")
        // A look picked before looks were shared has no stamp. It counts from when it was saved,
        // so an app that still has the default look takes it.
        if (s.styleAt == 0L && !app.obsi.core.share.ObsiStyle.of(s).sameLook(app.obsi.core.share.ObsiStyle.of(AppSettings())))
            s = s.copy(styleAt = savedAt.coerceAtLeast(1L))
        // ObsiLearn has a Podcasts tab now. It shows once; turn it off in Settings › Look like any tab.
        if (s.tabsVersion < 6 && app.obsi.core.Brand.app == app.obsi.core.ObsiApp.Learn && "podcasts" !in s.homeTabs) s = s.copy(homeTabs = s.homeTabs + "podcasts")
        // All Obsi apps keep their notes in one folder now. A template still on the old default goes there too.
        if (s.tabsVersion < 7) s = s.copy(templates = s.templates.map {
            if (it.path.trim('/') == "Clippings") it.copy(path = app.obsi.core.obsidian.ObsiFolder.of(s)) else it
        })
        // ObsiRead has a Books tab now, next to Library.
        if (s.tabsVersion < 8 && app.obsi.core.Brand.app == app.obsi.core.ObsiApp.Read && "books" !in s.homeTabs) {
            val i = s.homeTabs.indexOf("library")
            s = s.copy(homeTabs = if (i < 0) s.homeTabs + "books" else s.homeTabs.toMutableList().apply { add(i + 1, "books") })
        }
        return s.copy(tabsVersion = 8)
    }

    override fun encode(value: AppSettings) = storeJson.encodeToString(AppSettings.serializer(), value)
    override fun decode(text: String) = storeJson.decodeFromString(AppSettings.serializer(), text)

    /** A change made here. A new look is stamped, so the other Obsi apps take it too. */
    fun update(block: (AppSettings) -> AppSettings) {
        _state.update { old ->
            var new = block(old)
            if (!app.obsi.core.share.ObsiStyle.of(old).sameLook(app.obsi.core.share.ObsiStyle.of(new))) new = new.copy(styleAt = System.currentTimeMillis())
            // A shared setting changed here, so the other Obsi apps take it too.
            if (app.obsi.core.share.SharedSettings.differ(old, new)) new = new.copy(settingsAt = System.currentTimeMillis())
            new
        }
        persist(_state.value)
    }

    /** A look taken from another Obsi app. It keeps that app's stamp, so it is not sent back as new. */
    fun syncStyle(block: (AppSettings) -> AppSettings) {
        _state.update(block)
        persist(_state.value)
    }
}


/** Imported playlists. The videos live in [Library], marked with the playlist id. */
const val WATCH_LATER = "watch-later"

class Playlists(context: Context) : JsonFileStore<List<Playlist>>(File(context.filesDir, "playlists.json")) {
    private val _state = MutableStateFlow(readOrNull().orEmpty())
    val all: StateFlow<List<Playlist>> = _state.asStateFlow()

    override fun encode(value: List<Playlist>) = storeJson.encodeToString(ListSerializer(Playlist.serializer()), value)
    override fun decode(text: String) = storeJson.decodeFromString(ListSerializer(Playlist.serializer()), text)

    fun get(id: String): Playlist? = _state.value.firstOrNull { it.id == id }

    /** Puts in the whole list at once (another device's changes). */
    fun replaceAll(list: List<Playlist>) {
        _state.value = list
        persist(list)
    }

    /** Changes the whole list in one step, from the list as it is now. For DeviceSync.Collection's edit. */
    fun editAll(change: (List<Playlist>) -> List<Playlist>) {
        _state.update(change)
        persist(_state.value)
    }

    /**
     * Puts in [p], first in the list. Saving an imported playlist again keeps the folder it was moved to,
     * its cover and its sort, which the import does not know about.
     */
    fun put(p: Playlist) {
        _state.update { list ->
            val old = list.firstOrNull { it.id == p.id }
            val kept = if (old == null) p else p.copy(
                parent = p.parent.ifEmpty { old.parent },
                cover = p.cover.ifEmpty { old.cover },
                sort = p.sort.ifEmpty { old.sort },
                folder = p.folder || old.folder,
            )
            listOf(kept) + list.filterNot { it.id == p.id }
        }
        persist(_state.value)
    }

    /** A new folder inside [parent] ("" for the top). */
    fun createFolder(title: String, parent: String = ""): Playlist {
        val now = System.currentTimeMillis()
        var id = PlaylistTree.newFolderId(now)
        var n = 0
        while (get(id) != null) id = PlaylistTree.newFolderId(now, ++n)
        val f = Playlist(id, title.trim(), importedAt = now, folder = true, parent = parent)
        put(f)
        return f
    }

    /** A playlist you make yourself, inside [parent]. */
    fun createIn(title: String, parent: String): Playlist {
        val p = create(title)
        if (parent.isNotEmpty()) move(listOf(p.id), parent)
        return get(p.id) ?: p
    }

    /** Moves playlists and folders into [to] ("" for the top). One that would end up inside itself stays put. */
    fun move(ids: Collection<String>, to: String) = editAll { PlaylistTree.move(it, ids, to) }

    /** Deletes a folder. What was in it moves up one level. */
    fun deleteFolder(id: String) = editAll { PlaylistTree.deleteFolder(it, id) }

    fun rename(id: String, title: String) {
        val t = title.trim()
        if (t.isEmpty()) return
        editAll { list -> list.map { if (it.id == id) it.copy(title = t) else it } }
    }

    fun setCover(id: String, videoId: String) = editAll { list -> list.map { if (it.id == id) it.copy(cover = videoId) else it } }

    fun setSort(id: String, sort: String) = editAll { list -> list.map { if (it.id == id) it.copy(sort = sort) else it } }

    /** The playlist's videos, in this order. */
    fun setVideos(id: String, videoIds: List<String>) = editAll { list -> list.map { if (it.id == id) it.copy(videoIds = videoIds.distinct()) else it } }

    /** A copy of a playlist you can change on its own, next to it. */
    fun duplicate(id: String): Playlist? {
        val p = get(id)?.takeIf { !it.folder } ?: return null
        val now = System.currentTimeMillis()
        val copy = p.copy(id = "my-" + now.toString(36), title = p.title + " copy", listId = "", importedAt = now)
        editAll { list -> val i = list.indexOfFirst { it.id == id }; list.toMutableList().apply { add(i + 1, copy) } }
        return copy
    }

    fun remove(id: String) {
        _state.update { list -> list.filterNot { it.id == id } }
        persist(_state.value)
    }

    /** A playlist you make yourself. A name a list already has gives that list, so two lists never share a name. */
    fun create(title: String, removeWhenWatched: Boolean = false): Playlist {
        ListTree.find(_state.value, title)?.let { return it }
        val now = System.currentTimeMillis()
        val p = Playlist("my-" + now.toString(36), title.trim(), "", emptyList(), now, removeWhenWatched)
        put(p)
        return p
    }

    /** The built in "Watch later" playlist. Made the first time it is used. Videos leave it when watched. */
    /** "Watch later" in ObsiTube, "Read later" in ObsiRead. A list saved under the other name is renamed. */
    fun watchLater(): Playlist {
        val title = if (app.obsi.core.Brand.app.timed) "Watch later" else "Read later"
        return get(WATCH_LATER)?.let { if (it.title != title && it.title in setOf("Watch later", "Read later")) it.copy(title = title).also { p -> put(p) } else it }
            ?: Playlist(WATCH_LATER, title, "", emptyList(), System.currentTimeMillis(), removeWhenWatched = true).also { put(it) }
    }

    /**
     * Renames or moves a list and everything inside it. Lists nest by their names: "Work/Research" is the list
     * Research inside Work. [from] may be a list or a folder that only holds lists.
     */
    fun renamePath(from: String, to: String) {
        val f = ListTree.clean(from)
        val t = ListTree.clean(to)
        if (f.isEmpty() || t.isEmpty() || f == t || t.startsWith("$f/")) return
        // A list that lands on a name already taken is merged into that list.
        _state.update { list -> ListTree.renamed(list, f, t) }
        persist(_state.value)
    }

    /** True when [to] is the name of a list that is not [from] or inside it: renaming there merges the two. */
    fun wouldMerge(from: String, to: String): Boolean {
        val f = ListTree.clean(from)
        return _state.value.any { ListTree.same(it.title, to) && ListTree.moved(it.title, f, f) == null }
    }

    /** Deletes [path] and every list inside it. The articles stay where they are. */
    fun removePath(path: String) {
        _state.update { list -> ListTree.removed(list, path) }
        persist(_state.value)
    }

    /** [videoId] was finished: it leaves every list set to drop what you finish. */
    fun finished(videoId: String) {
        if (_state.value.none { it.removeWhenWatched && videoId in it.videoIds }) return
        _state.update { list -> list.map { if (it.removeWhenWatched && videoId in it.videoIds) it.copy(videoIds = it.videoIds - videoId) else it } }
        persist(_state.value)
    }

    /** Puts several videos on a list at once, in order, each once. */
    fun addVideos(playlistId: String, videoIds: List<String>) {
        _state.update { list -> list.map { if (it.id == playlistId) it.copy(videoIds = (it.videoIds + videoIds).distinct()) else it } }
        persist(_state.value)
    }

    fun setRemoveWhenWatched(id: String, on: Boolean) {
        _state.update { list -> list.map { if (it.id == id) it.copy(removeWhenWatched = on) else it } }
        persist(_state.value)
    }

    fun addVideo(playlistId: String, videoId: String) {
        _state.update { list -> list.map { if (it.id == playlistId && videoId !in it.videoIds) it.copy(videoIds = it.videoIds + videoId) else it } }
        persist(_state.value)
    }

    fun removeVideo(playlistId: String, videoId: String) {
        _state.update { list -> list.map { if (it.id == playlistId) it.copy(videoIds = it.videoIds - videoId) else it } }
        persist(_state.value)
    }
}

/** The play queue. It is kept in the settings file so it survives a restart. What plays now is not in it. */
class PlayQueue(private val settings: SettingsStore) {
    val ids: StateFlow<List<String>> get() = queueFlow
    private val queueFlow = MutableStateFlow(settings.value.queue)
    /** Ids put in with Play next since the current item started. See [QueueOrder]. */
    private var picks: Set<String> = emptySet()
    private var current: String? = null

    /** What the last add did, for the small notice with Undo. One screen takes it. */
    val added = MutableStateFlow<QueueAdded?>(null)

    private fun order() = QueueOrder(queueFlow.value, picks)

    private fun set(next: List<String>) {
        picks = picks.filterTo(LinkedHashSet()) { it in next }
        queueFlow.value = next
        settings.update { it.copy(queue = next) }
    }

    private fun set(next: QueueOrder) {
        picks = next.picks
        set(next.ids)
    }

    /**
     * Puts [ids], in this order, at [at]. Something already queued moves there instead of showing twice.
     * With [tell], the screen shows a small "Added to queue" or "Playing next" with Undo.
     */
    fun put(ids: List<String>, at: QueueAt, tell: Boolean = true) {
        val adding = ids.distinct()
        if (adding.isEmpty()) return
        val before = order()
        val after = before.put(adding, at)
        set(after)
        if (tell) added.value = QueueAdded(adding, at, before, after, System.currentTimeMillis())
    }

    /** Add to queue: at the end, and the screen says so. */
    fun add(vararg id: String) = put(id.toList(), QueueAt.END)
    /** Add to queue: at the end, in this order. */
    fun addToEnd(ids: List<String>, tell: Boolean = true) = put(ids, QueueAt.END, tell)
    /**
     * Play next: after what plays now and after what you picked with Play next since it started, so several
     * picked in a row play in the order you picked them. Something queued moves there.
     */
    fun playNext(ids: List<String>, tell: Boolean = true) = put(ids, QueueAt.AFTER_PICKS, tell)
    /** Play next for one. */
    fun playNext(id: String, tell: Boolean = true) = playNext(listOf(id), tell)

    /** Takes back [a]. Changes made since then stay; only what [a] put in, or moved, goes back. */
    fun undo(a: QueueAdded) {
        if (queueFlow.value == a.after.ids) { set(a.before); return }
        val was = a.before.ids.toSet()
        set(queueFlow.value.filter { it !in a.ids || it in was })
    }

    /** [id] is on now. When that is a new one, Play next starts again right after it. */
    fun nowPlaying(id: String?) {
        if (id != current) { current = id; picks = emptySet() }
    }

    /** [id] started playing: it leaves the queue, and Play next starts again right after it. */
    fun started(id: String?) {
        nowPlaying(id)
        if (id != null) remove(id)
    }

    /** Puts [ids], in this order, at the front of the queue. What was queued before comes after them. */
    fun putFirst(ids: List<String>) = set(ids.distinct() + queueFlow.value.filter { it !in ids })
    fun remove(id: String) = set(order().without(id))
    fun clear() { picks = emptySet(); set(emptyList()) }
    /** Puts back a whole queue, for example to undo Clear. */
    fun replace(ids: List<String>) = set(ids.distinct())
    /** Moves [id] to [index] (0 is the front). Out of range goes to the nearest end. */
    fun move(id: String, index: Int) = set(moved(queueFlow.value, id, index))
    /** Moves [id] one place towards the front. */
    fun moveUp(id: String) = queueFlow.value.indexOf(id).let { if (it > 0) move(id, it - 1) }
    /** Moves [id] to the end. It is no longer one of your picks. */
    fun moveToEnd(id: String) { picks = picks - id; move(id, Int.MAX_VALUE) }

    companion object {
        /** [list] with [id] moved to [index]; the same list when [id] is not in it. */
        fun moved(list: List<String>, id: String, index: Int): List<String> {
            if (id !in list) return list
            val rest = list - id
            val at = index.coerceIn(0, rest.size)
            return rest.take(at) + id + rest.drop(at)
        }
    }

    /** Takes the first id off the queue. It plays next, so Play next starts again after it. */
    fun pop(): String? {
        val first = queueFlow.value.firstOrNull() ?: return null
        current = first
        picks = emptySet()
        set(queueFlow.value.drop(1))
        return first
    }
}

/** One add to the queue: what went in, where, and the queue before and after, for Undo. */
data class QueueAdded(val ids: List<String>, val at: QueueAt, val before: QueueOrder, val after: QueueOrder, val time: Long)
