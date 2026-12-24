package app.obsi.core.folder

import android.content.Context
import app.obsi.core.data.JsonFileStore
import app.obsi.core.data.storeJson
import app.obsi.core.lock.PrivateMarks
import app.obsi.core.lock.PrivateUi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.builtins.ListSerializer
import java.io.File

/**
 * The folder records of this app, every space in one small file, folders.json, in the app's own folder, so
 * it is in every backup. One sync collection keeps them the same on every phone: a record is joined by its
 * [Folder.key], so two phones that make the same folder end up with one.
 */
object FolderShelf {
    private class Store(file: File) : JsonFileStore<List<Folder>>(file) {
        val state = MutableStateFlow(readOrNull().orEmpty())
        override fun encode(value: List<Folder>) = storeJson.encodeToString(ListSerializer(Folder.serializer()), value)
        override fun decode(text: String) = storeJson.decodeFromString(ListSerializer(Folder.serializer()), text)
        fun edit(block: (List<Folder>) -> List<Folder>) {
            state.update { FolderTree.joinSame(block(it)) }
            persist(state.value)
        }
    }

    @Volatile private var store: Store? = null
    private val _all = MutableStateFlow<List<Folder>>(emptyList())

    /** Every record, of every space. */
    val all: StateFlow<List<Folder>> = _all.asStateFlow()

    /** Reads the file and joins sync. Called once by ObsiStart, before sync starts. */
    fun init(context: Context) {
        if (store != null) return
        val s = Store(File(context.applicationContext.filesDir, "folders.json"))
        store = s
        _all.value = s.state.value
        app.obsi.core.share.DeviceSync.add(
            app.obsi.core.share.DeviceSync.Collection(
                name = "folders",
                serializer = Folder.serializer(),
                idOf = { it.key },
                current = { s.state.value },
                replace = { list -> edit { list } },
                changes = s.state,
                edit = { step -> edit(step) },
            ),
        )
    }

    private fun edit(block: (List<Folder>) -> List<Folder>) {
        val s = store ?: return
        s.edit(block)
        _all.value = s.state.value
    }

    /** The records of one space. */
    fun of(space: String): List<Folder> = _all.value.filter { it.space == space }

    /** Puts in [list] as every record of [space]. */
    fun replaceSpace(space: String, list: List<Folder>) = edit { all -> all.filter { it.space != space } + list.map { it.copy(space = space) } }
}

/**
 * The folders of one kind of thing in an app: articles, books, courses. The app says how to read each item's
 * folder ([read]) and how to move items ([write], item id to folder path, many at once); this does the rest,
 * with the rules of [FolderTree], and keeps the records and private marks in step.
 */
class FolderSpace(
    val space: String,
    /** How one and many are said: "article", "articles". */
    val noun: String,
    val nouns: String,
    /** What the top is called: "Library", "Books". */
    val top: String,
    private val read: () -> List<Filed>,
    private val write: (Map<String, String>) -> Unit,
) {
    fun records(): List<Folder> = FolderShelf.of(space)

    /** Every folder there is now, A to Z. */
    fun paths(): List<String> = FolderTree.all(read(), records())

    /** The folder as spelled now, for a path typed another way. */
    fun spell(path: String): String = FolderTree.canonical(read(), records())[FolderTree.clean(path).lowercase()] ?: FolderTree.clean(path)

    /**
     * Makes [path] (and the folders above it, for a typed "Fantasy/Tolkien") when it is not there, and gives
     * it back as spelled. One that is there already is used, so no two folders share a name.
     */
    fun ensure(path: String): String {
        val p = FolderTree.clean(path.split('/').joinToString("/") { FolderTree.cleanName(it) })
        if (p.isEmpty()) return ""
        val items = read()
        val known = FolderTree.canonical(items, records())[p.lowercase()]
        if (known != null) return known
        FolderShelf.replaceSpace(space, FolderTree.created(items, records(), space, p, System.currentTimeMillis()))
        return p
    }

    /** A new folder called [name] inside [parent]. Gives its path, or "" for a blank name. */
    fun create(parent: String, name: String): String {
        val n = FolderTree.cleanName(name)
        return if (n.isEmpty()) "" else ensure(FolderTree.join(parent, n))
    }

    /** Renames [path]. Gives the new path, or null when nothing changed. */
    fun rename(path: String, name: String): String? {
        val c = FolderTree.rename(read(), records(), path, name)
        if (c.renamed.isEmpty() && c.items.isEmpty()) return null
        apply(c)
        return FolderTree.join(FolderTree.parent(path), FolderTree.cleanName(name))
    }

    /** Moves [path] into [toParent]. Gives the new path, or null when it cannot go there. */
    fun move(path: String, toParent: String): String? {
        if (!FolderTree.canMove(path, toParent)) return null
        apply(FolderTree.moveFolder(read(), records(), path, toParent))
        return FolderTree.join(toParent, FolderTree.name(path))
    }

    /**
     * Deletes [path]. Its items and folders move up to where it was; nothing in it is deleted. Gives an undo
     * that puts every item and folder back.
     */
    fun delete(path: String): () -> Unit {
        val items = read()
        val beforeItems = items.filter { FolderTree.isIn(it.path, path) }.associate { it.id to it.path }
        val beforeRecords = records()
        val wasPrivate = isPrivate(path)
        val c = FolderTree.delete(items, beforeRecords, path)
        if (wasPrivate) PrivateMarks.set(FolderTree.KIND, FolderTree.markId(space, path), false)
        apply(c)
        return {
            write(beforeItems)
            FolderShelf.replaceSpace(space, beforeRecords)
            c.renamed.forEach { (old, new) -> follow(new, old) }
            if (wasPrivate) PrivateMarks.set(FolderTree.KIND, FolderTree.markId(space, path), true)
        }
    }

    /** True when [path] has no item and no folder in it, so taking it away loses nothing. */
    fun isEmpty(path: String): Boolean {
        val p = FolderTree.clean(path)
        if (p.isEmpty()) return false
        return read().none { FolderTree.isIn(it.path, p) } && paths().none { !it.equals(p, true) && FolderTree.isIn(it, p) }
    }

    /** Moves the items [ids] into [to] ("" for the top), making the folder first when it is new. */
    fun moveItems(ids: Collection<String>, to: String) {
        if (ids.isEmpty()) return
        val dest = ensure(to)
        write(ids.associateWith { dest })
    }

    /** Moves [path] up (-1) or down (1) among the folders next to it, in your order. */
    fun reorder(path: String, by: Int) =
        FolderShelf.replaceSpace(space, FolderTree.reorder(read(), records(), space, path, by, System.currentTimeMillis()))

    fun isPrivate(path: String): Boolean = PrivateMarks.isPrivate(FolderTree.KIND, FolderTree.markId(space, path))

    /** Makes [path] private (asks for a lock to be set up first when there is none), or not private. */
    fun setPrivate(path: String, on: Boolean): Boolean {
        val id = FolderTree.markId(space, path)
        return if (on) PrivateUi.makePrivate(FolderTree.KIND, id) else { PrivateUi.makeNotPrivate(FolderTree.KIND, id); true }
    }

    private fun apply(c: FolderChange) {
        if (c.items.isNotEmpty()) write(c.items)
        FolderShelf.replaceSpace(space, c.folders)
        c.renamed.forEach { (old, new) -> follow(old, new) }
    }

    /** A private mark on [from] moves to [to]. */
    private fun follow(from: String, to: String) {
        if (!PrivateMarks.isPrivate(FolderTree.KIND, FolderTree.markId(space, from))) return
        PrivateMarks.set(FolderTree.KIND, FolderTree.markId(space, from), false)
        PrivateMarks.set(FolderTree.KIND, FolderTree.markId(space, to), true)
    }
}
