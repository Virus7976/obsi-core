package app.obsi.core.folder

import app.obsi.core.data.Playlist
import kotlinx.serialization.Serializable

/**
 * Folders, the same in every Obsi app: articles, books, courses and podcasts each live in one folder, the way
 * files do. A folder is a path like "Work/Research" inside one space ("articles", "books", "courses",
 * "podcasts"), and each item keeps the path of its folder. So a folder that holds things needs nothing else;
 * a [Folder] record keeps a folder that is empty, and its place in your order.
 *
 * Two phones that both make "Work" make the same folder: a folder is its path, not a made-up id. Big and
 * small letters count as one ("work" and "Work" show as one folder).
 */
@Serializable
data class Folder(
    val space: String,
    val path: String,
    /** Its place among the folders next to it, smaller first. 0: not placed; those come after, A to Z. */
    val order: Long = 0L,
    val made: Long = 0L,
) {
    /** The same on every phone for the same folder, whatever its letters' case. Sync joins records by it. */
    val key: String get() = FolderTree.key(space, path)
}

/** One item and the folder it lives in. "" is the top: in no folder. */
data class Filed(val id: String, val path: String)

/**
 * What a folder change does. [items] are the items that move, each to its new folder. [folders] are every
 * record of the space afterwards. [renamed] maps each folder that moved to where it went, so a private
 * mark can follow it.
 */
data class FolderChange(
    val items: Map<String, String>,
    val folders: List<Folder>,
    val renamed: Map<String, String> = emptyMap(),
)

/**
 * The rules, with no Android in them, so the screens, sync and tests all use the same ones:
 * - nothing moves into itself or into a folder inside it, so folders never loop;
 * - deleting a folder never deletes what is in it: its items and folders move up to where it was
 *   (for a folder at the top, that is the top);
 * - a folder moved onto a folder of the same name joins it, so no two folders share a name.
 */
object FolderTree {
    /** The private-mark kind of a folder. A private folder hides everything in it. */
    const val KIND = "folder"

    /** How folders can be listed. The first is your own order (Move up, Move down). */
    val Sorts = listOf("" to "Your order", "az" to "A to Z", "size" to "Most inside")

    fun key(space: String, path: String): String = space + "|" + clean(path).lowercase()

    /** A path with no empty parts and no spaces at the ends of a part: " Work//Research/ " is "Work/Research". */
    fun clean(path: String): String = path.split('/').map { it.trim() }.filter { it.isNotEmpty() }.joinToString("/")

    /** A name for one folder: a slash would put it inside another folder, so it becomes a space. */
    fun cleanName(name: String): String = name.replace('/', ' ').replace('\\', ' ').trim().replace(Regex("\\s+"), " ")

    /** The folder's own name: "Work/Research" is "Research". */
    fun name(path: String): String = clean(path).substringAfterLast('/')

    /** The folder it is in: "Work/Research" is in "Work". The top is "". */
    fun parent(path: String): String = clean(path).substringBeforeLast('/', "")

    /** [name] inside [parent]. A name with slashes in it makes the folders in between, as typed. */
    fun join(parent: String, name: String): String = clean(if (parent.isBlank()) name else "$parent/$name")

    /** True when two paths are one folder: the same parts, big or small letters alike. */
    fun same(a: String, b: String): Boolean = clean(a).equals(clean(b), ignoreCase = true)

    /** True when [path] is [folder] or inside it. Everything is inside the top (""). */
    fun isIn(path: String, folder: String): Boolean {
        val p = clean(path)
        val f = clean(folder)
        if (f.isEmpty()) return true
        return p.equals(f, true) || p.startsWith("$f/", true)
    }

    /** [path] with [from] at its start swapped for [to]; null when [path] is not [from] or inside it. */
    fun moved(path: String, from: String, to: String): String? {
        val p = clean(path)
        val f = clean(from)
        if (f.isEmpty()) return null
        return when {
            p.equals(f, true) -> clean(to)
            p.startsWith("$f/", true) -> join(to, p.substring(f.length + 1))
            else -> null
        }
    }

    /** "Work › Research", for where something is. Empty at the top. */
    fun where(path: String): String = clean(path).split('/').filter { it.isNotEmpty() }.joinToString(" › ")

    /**
     * Every folder, by its lower-case path, spelled one way: as its record spells it, else as the first item
     * in it does. A folder's parent is always in the map too, so the tree has no gaps.
     */
    fun canonical(items: List<Filed>, folders: List<Folder>): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        fun add(path: String) {
            val parts = clean(path).split('/').filter { it.isNotEmpty() }
            var lower = ""
            for (part in parts) {
                val up = lower
                lower = if (lower.isEmpty()) part.lowercase() else lower + "/" + part.lowercase()
                if (lower !in out) out[lower] = if (up.isEmpty()) part else out.getValue(up) + "/" + part
            }
        }
        folders.forEach { add(it.path) }
        items.forEach { add(it.path) }
        return out
    }

    /** Every folder there is, A to Z. */
    fun all(items: List<Filed>, folders: List<Folder>): List<String> =
        canonical(items, folders).values.sortedWith(String.CASE_INSENSITIVE_ORDER)

    /** The folders right inside [at] ("" for the top), in your order. */
    fun children(items: List<Filed>, folders: List<Folder>, at: String): List<String> {
        val here = clean(at).lowercase()
        val kids = canonical(items, folders).filterKeys { it.substringBeforeLast('/', "") == here }.values
        return ordered(kids, folders)
    }

    /** [paths] in your order: placed ones by their place, then the rest A to Z. */
    fun ordered(paths: Collection<String>, folders: List<Folder>): List<String> {
        val orderOf = HashMap<String, Long>()
        folders.forEach { if (it.order > 0) orderOf[clean(it.path).lowercase()] = it.order }
        return paths.sortedWith(
            compareBy<String> { if (orderOf.containsKey(it.lowercase())) 0 else 1 }
                .thenBy { orderOf[it.lowercase()] ?: 0L }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { name(it) },
        )
    }

    /** The items right in [at]: for the top, the items in no folder. */
    fun itemsIn(items: List<Filed>, at: String): List<String> = items.filter { same(it.path, at) }.map { it.id }

    /** The items in [at] and every folder inside it. */
    fun itemsUnder(items: List<Filed>, at: String): List<String> = items.filter { isIn(it.path, at) }.map { it.id }

    /** True when the folder [path] can go into [to]: not into itself, not into a folder inside it, not where it is. */
    fun canMove(path: String, to: String): Boolean {
        val p = clean(path)
        if (p.isEmpty()) return false
        if (isIn(to, p)) return false
        return !same(parent(p), to)
    }

    /** The records after [path] is made: it gets the place after the folders next to it that have one. */
    fun created(items: List<Filed>, folders: List<Folder>, space: String, path: String, now: Long): List<Folder> {
        val p = clean(path)
        if (p.isEmpty() || canonical(items, folders).containsKey(p.lowercase())) return folders
        val siblings = children(items, folders, parent(p))
        val placed = folders.filter { r -> r.order > 0 && siblings.any { same(it, r.path) } }
        val order = if (placed.isEmpty()) 0L else placed.maxOf { it.order } + 1
        return folders + Folder(space, p, order, now)
    }

    /** [path] and everything in it moved into [toParent]. Nothing changes when it cannot go there. */
    fun moveFolder(items: List<Filed>, folders: List<Folder>, path: String, toParent: String): FolderChange {
        if (!canMove(path, toParent)) return FolderChange(emptyMap(), folders)
        return relocate(items, folders, path, join(toParent, name(path)))
    }

    /** [path] renamed to [newName], where it is. Its folders and items come along. */
    fun rename(items: List<Filed>, folders: List<Folder>, path: String, newName: String): FolderChange {
        val n = cleanName(newName)
        val p = clean(path)
        if (n.isEmpty() || p.isEmpty()) return FolderChange(emptyMap(), folders)
        val to = join(parent(p), n)
        if (to == p) return FolderChange(emptyMap(), folders)
        return relocate(items, folders, p, to)
    }

    /**
     * [path] deleted. What was in it, items and folders, moves up to where it was; nothing in it is deleted.
     * "Work" holding "Research" and two articles: Research goes to the top and so do the two articles.
     */
    fun delete(items: List<Filed>, folders: List<Folder>, path: String): FolderChange {
        val p = clean(path)
        if (p.isEmpty()) return FolderChange(emptyMap(), folders)
        val up = parent(p)
        val moves = LinkedHashMap<String, String>()
        items.forEach { f -> moved(f.path, p, up)?.let { moves[f.id] = it } }
        val records = folders.filterNot { same(it.path, p) }.map { r -> moved(r.path, p, up)?.let { r.copy(path = it) } ?: r }
        val renamed = LinkedHashMap<String, String>()
        all(items, folders).forEach { f -> if (!same(f, p)) moved(f, p, up)?.let { renamed[f] = it } }
        return FolderChange(moves, joinSame(records), renamed)
    }

    /** Moves [from] to [to], with every item and folder inside it. A folder already at [to] is joined. */
    private fun relocate(items: List<Filed>, folders: List<Folder>, from: String, to: String): FolderChange {
        val moves = LinkedHashMap<String, String>()
        items.forEach { f -> moved(f.path, from, to)?.let { moves[f.id] = it } }
        val records = folders.map { r -> moved(r.path, from, to)?.let { r.copy(path = it) } ?: r }
        val renamed = LinkedHashMap<String, String>()
        all(items, folders).forEach { f -> moved(f, from, to)?.let { renamed[f] = it } }
        return FolderChange(moves, joinSame(records), renamed)
    }

    /** One record per folder: when two land on one folder, the first one stays. */
    fun joinSame(folders: List<Folder>): List<Folder> = folders.distinctBy { it.key }

    /**
     * The records after [path] moves [by] places among the folders next to it (-1 up, 1 down). Every folder
     * there gets its place written down, so the order is the same on every phone.
     */
    fun reorder(items: List<Filed>, folders: List<Folder>, space: String, path: String, by: Int, now: Long): List<Folder> {
        val siblings = children(items, folders, parent(path)).toMutableList()
        val i = siblings.indexOfFirst { same(it, path) }
        if (i < 0) return folders
        val j = (i + by).coerceIn(0, siblings.lastIndex)
        if (i == j) return folders
        siblings.add(j, siblings.removeAt(i))
        val out = folders.toMutableList()
        siblings.forEachIndexed { n, sp ->
            val at = out.indexOfFirst { same(it.path, sp) }
            if (at >= 0) out[at] = out[at].copy(order = n + 1L) else out += Folder(space, sp, n + 1L, now)
        }
        return out
    }

    /** "2 folders · 14 articles", or "Empty". */
    fun label(folders: Int, items: Int, noun: String, nouns: String): String = listOfNotNull(
        if (folders > 0) "$folders folder${if (folders == 1) "" else "s"}" else null,
        if (items > 0) "$items ${if (items == 1) noun else nouns}" else null,
    ).joinToString(" · ").ifEmpty { "Empty" }

    // ---- private folders

    /** The id of a folder's private mark. */
    fun markId(space: String, path: String): String = space + "|" + clean(path)

    /** The private folders of [space], from the ids marked private for [KIND]. */
    fun privatePaths(space: String, markIds: Collection<String>): List<String> =
        markIds.filter { it.startsWith("$space|") }.map { it.substringAfter('|') }

    /** True when [path] is a private folder or inside one. */
    fun hiddenBy(path: String, privatePaths: Collection<String>): Boolean = privatePaths.any { isIn(path, it) && clean(it).isNotEmpty() }

    // ---- from lists

    /**
     * Where each item goes when lists become folders. A list's name is its folder ("Work/Research" nests).
     * An item already in a folder ([now] maps every item there is to its folder) stays there. An item in
     * several lists goes in the one made first, the same on every phone; [FromLists.alsoIn] keeps the others.
     * [skip] are lists that stay lists, like Read later. Items not in [now] are gone and are left out.
     */
    fun fromLists(lists: List<Playlist>, now: Map<String, String>, skip: Set<String> = emptySet()): FromLists {
        val items = LinkedHashMap<String, String>()
        val folders = ArrayList<String>()
        val alsoIn = LinkedHashMap<String, MutableList<String>>()
        lists.filter { !it.folder && it.id !in skip }
            .sortedWith(compareBy<Playlist> { it.importedAt }.thenBy { it.id })
            .forEach { list ->
                val path = clean(list.title)
                if (path.isEmpty()) return@forEach
                if (folders.none { same(it, path) }) folders += path
                list.videoIds.distinct().forEach { id ->
                    val was = now[id] ?: return@forEach
                    when {
                        clean(was).isNotEmpty() || items.containsKey(id) -> if (!same(items[id] ?: was, path)) alsoIn.getOrPut(id) { ArrayList() } += path
                        else -> items[id] = folders.first { same(it, path) }
                    }
                }
            }
        return FromLists(items, folders, alsoIn)
    }

    class FromLists(
        /** Each item that moves into a folder, and the folder. */
        val items: Map<String, String>,
        /** Every list's folder, also of the empty lists, so none is lost. */
        val folders: List<String>,
        /** Items that were in more lists than the folder they got: the other lists' names. */
        val alsoIn: Map<String, List<String>>,
    )
}

/**
 * One space's folders as a screen shows them, worked out once per change: what is in each folder, how many,
 * and which pictures stand for it. Items in a private folder are left out everywhere; a private folder is not
 * shown. [all] is every item, in the order its pictures should be picked; [visible] are the ids shown (not
 * private). With [unlocked], counts include private items, so a folder of private items says what it holds.
 */
class FolderView(
    val space: String,
    all: List<Filed>,
    visible: Set<String>,
    private val records: List<Folder>,
    privateMarks: Collection<String>,
    val unlocked: Boolean = false,
) {
    private val privatePaths = FolderTree.privatePaths(space, privateMarks)
    private val canon = FolderTree.canonical(all, records)
    private val folderOfId = HashMap<String, String>()
    private val directIds = HashMap<String, MutableList<String>>()
    private val kids = HashMap<String, MutableList<String>>()
    private val countShown = HashMap<String, Int>()
    private val countAll = HashMap<String, Int>()
    private val covers = HashMap<String, MutableList<String>>()

    /** Every folder you can see, A to Z. */
    val paths: List<String>

    init {
        canon.forEach { (lower, spelled) ->
            if (FolderTree.hiddenBy(spelled, privatePaths)) return@forEach
            kids.getOrPut(lower.substringBeforeLast('/', "")) { ArrayList() } += spelled
        }
        paths = canon.values.filterNot { FolderTree.hiddenBy(it, privatePaths) }.sortedWith(String.CASE_INSENSITIVE_ORDER)
        for (f in all) {
            val lower = FolderTree.clean(f.path).lowercase()
            val spelled = canon[lower] ?: ""
            folderOfId[f.id] = spelled
            val hiddenHere = FolderTree.hiddenBy(spelled, privatePaths)
            val shown = f.id in visible && !hiddenHere
            if (shown) directIds.getOrPut(lower) { ArrayList() } += f.id
            // Every folder above counts it, up to the top.
            var at = lower
            while (true) {
                if (shown) countShown[at] = (countShown[at] ?: 0) + 1
                countAll[at] = (countAll[at] ?: 0) + 1
                if (shown) covers.getOrPut(at) { ArrayList() }.let { if (it.size < 4) it += f.id }
                if (at.isEmpty()) break
                at = at.substringBeforeLast('/', "")
            }
        }
    }

    /** The folder as spelled, for a path typed or kept another way. */
    fun spell(path: String): String = canon[FolderTree.clean(path).lowercase()] ?: FolderTree.clean(path)

    /** True when the folder is there and not private. */
    fun has(path: String): Boolean = FolderTree.clean(path).isEmpty() || FolderTree.clean(path).lowercase().let { it in canon && !FolderTree.hiddenBy(canon.getValue(it), privatePaths) }

    /** The folders right inside [at], in [sort] ("" your order, "az", "size"). */
    fun children(at: String, sort: String = ""): List<String> {
        val list = kids[FolderTree.clean(at).lowercase()].orEmpty()
        return when (sort) {
            "az" -> list.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { FolderTree.name(it) })
            "size" -> list.sortedWith(compareByDescending<String> { count(it) }.thenBy(String.CASE_INSENSITIVE_ORDER) { FolderTree.name(it) })
            else -> FolderTree.ordered(list, records)
        }
    }

    /** The items you can see right in [at]. For the top, those in no folder. */
    fun itemsIn(at: String): List<String> = directIds[FolderTree.clean(at).lowercase()].orEmpty()

    /** The items you can see in [at] and every folder inside it. */
    fun itemsUnder(at: String): List<String> {
        val k = FolderTree.clean(at).lowercase()
        return directIds.filterKeys { key -> k.isEmpty() || key == k || key.startsWith("$k/") }.values.flatten()
    }

    /** The folder [id] lives in, as spelled. "" for the top or an item not known. */
    fun folderOf(id: String): String = folderOfId[id].orEmpty()

    /** True when [id] sits in a private folder, so it is not shown. */
    fun hidden(id: String): Boolean = FolderTree.hiddenBy(folderOf(id), privatePaths)

    /** How many items are in [at] and every folder inside it: all of them once unlocked, else the ones you can see. */
    fun count(at: String): Int {
        val k = FolderTree.clean(at).lowercase()
        return (if (unlocked) countAll[k] else countShown[k]) ?: 0
    }

    /** "2 folders · 14 articles", or "Empty". */
    fun label(at: String, noun: String, nouns: String): String = FolderTree.label(kids[FolderTree.clean(at).lowercase()]?.size ?: 0, count(at), noun, nouns)

    /** Up to four items whose pictures stand for [at]: the first ones in it or in the folders inside. */
    fun coverIds(at: String): List<String> = covers[FolderTree.clean(at).lowercase()].orEmpty()

    /** True when [path] is private itself (not only inside a private folder). */
    fun isPrivate(path: String): Boolean = privatePaths.any { FolderTree.same(it, path) }
}
