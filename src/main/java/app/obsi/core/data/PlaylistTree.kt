package app.obsi.core.data

/**
 * Playlists in folders, any depth. A folder is a [Playlist] with [Playlist.folder] set; every playlist and
 * folder names the folder it sits in by [Playlist.parent] (its id; empty for the top). The titles are left
 * alone, so a YouTube playlist called "AC/DC" stays one playlist.
 *
 * Pure functions over the whole list, so the screen, sync and tests all use the same rules:
 * - a parent that is gone, or that is not a folder, counts as the top;
 * - nothing can move into itself or into a folder inside it, so the tree never loops;
 * - deleting a folder moves what was in it up one level. Nothing inside is deleted.
 */
object PlaylistTree {
    /** How the videos inside a playlist can be shown. The first is the playlist's own order. */
    val VideoSorts = listOf("" to "Your order", "title" to "Title", "channel" to "Channel", "length" to "Length", "unwatched" to "Not watched first")

    /** How playlists and folders can be listed. The first is the order they were made or moved in. */
    val ListSorts = listOf("" to "Your order", "az" to "A to Z", "size" to "Most videos", "played" to "Last played")

    /** The folder [p] really sits in: its parent when that is a folder that still exists, else the top. */
    fun parentOf(all: List<Playlist>, p: Playlist): String {
        if (p.parent.isEmpty()) return ""
        val up = all.firstOrNull { it.id == p.parent } ?: return ""
        return if (up.folder && up.id != p.id) up.id else ""
    }

    /** What sits right inside [folderId] ("" for the top): folders first, then playlists, each in list order. */
    fun children(all: List<Playlist>, folderId: String): List<Playlist> {
        val here = all.filter { parentOf(all, it) == folderId && it.id != folderId }
        // A loop made by two phones moving at once: those nodes show at the top instead of vanishing.
        val shown = if (folderId.isEmpty()) here + all.filter { it !in here && inLoop(all, it.id) } else here
        return shown.filter { it.folder } + shown.filterNot { it.folder }
    }

    /** The folders from the top down to [id], not counting [id] itself. Stops at a loop. */
    fun path(all: List<Playlist>, id: String): List<Playlist> {
        val out = ArrayList<Playlist>()
        val seen = HashSet<String>()
        var at = all.firstOrNull { it.id == id }?.let { parentOf(all, it) } ?: return emptyList()
        while (at.isNotEmpty() && seen.add(at)) {
            val f = all.firstOrNull { it.id == at } ?: break
            out += f
            at = parentOf(all, f)
        }
        return out.reversed()
    }

    private fun inLoop(all: List<Playlist>, id: String): Boolean {
        val seen = HashSet<String>()
        var at = id
        while (true) {
            val p = all.firstOrNull { it.id == at } ?: return false
            val up = parentOf(all, p)
            if (up.isEmpty()) return false
            if (up == id) return true
            if (!seen.add(up)) return false
            at = up
        }
    }

    /** Every folder and playlist inside [folderId], at any depth. */
    fun below(all: List<Playlist>, folderId: String): List<Playlist> {
        val out = ArrayList<Playlist>()
        val seen = HashSet<String>(listOf(folderId))
        var level = listOf(folderId)
        while (level.isNotEmpty()) {
            val next = level.flatMap { f -> all.filter { parentOf(all, it) == f && seen.add(it.id) } }
            out += next
            level = next.filter { it.folder }.map { it.id }
        }
        return out
    }

    /** True when [id] can go into [to]: [to] is the top or a folder, and is not [id] or inside it. */
    fun canMove(all: List<Playlist>, id: String, to: String): Boolean {
        if (to.isEmpty()) return true
        if (to == id) return false
        val target = all.firstOrNull { it.id == to } ?: return false
        if (!target.folder) return false
        return below(all, id).none { it.id == to }
    }

    /** [ids] moved into [to]. Any that cannot go there stay where they are. */
    fun move(all: List<Playlist>, ids: Collection<String>, to: String): List<Playlist> {
        var out = all
        for (id in ids) if (canMove(out, id, to)) out = out.map { if (it.id == id) it.copy(parent = to) else it }
        return out
    }

    /** [folderId] removed, and everything right inside it moved up to where it was. */
    fun deleteFolder(all: List<Playlist>, folderId: String): List<Playlist> {
        val f = all.firstOrNull { it.id == folderId && it.folder } ?: return all
        val up = parentOf(all, f)
        return all.filter { it.id != folderId }.map { if (it.parent == folderId) it.copy(parent = up) else it }
    }

    /**
     * [id] put away in the top folder called [ListFinish.ARCHIVE], made with [newId] when there is none yet.
     * A folder, or a list that is not there, stays as it is.
     */
    fun archive(all: List<Playlist>, id: String, newId: String, now: Long = 0L): List<Playlist> {
        val p = all.firstOrNull { it.id == id } ?: return all
        if (p.folder) return all
        val box = all.firstOrNull { it.folder && parentOf(all, it).isEmpty() && it.title.trim().equals(ListFinish.ARCHIVE, ignoreCase = true) }
        val withBox = if (box != null) all else all + Playlist(newId, ListFinish.ARCHIVE, importedAt = now, folder = true)
        return move(withBox, listOf(id), box?.id ?: newId)
    }

    /** The folder [id] was put away in by [archive], or null when it is not in one. */
    fun archivedIn(all: List<Playlist>, id: String): Playlist? {
        val p = all.firstOrNull { it.id == id } ?: return null
        return all.firstOrNull { it.folder && it.id == p.parent && it.title.trim().equals(ListFinish.ARCHIVE, ignoreCase = true) }
    }

    /** Every folder you could move [ids] into: not one of them, and not inside one of them. */
    fun targets(all: List<Playlist>, ids: Collection<String>): List<Playlist> =
        all.filter { f -> f.folder && ids.all { canMove(all, it, f.id) } }

    /** "Music › Motivation" for where [id] sits. Empty at the top. */
    fun where(all: List<Playlist>, id: String): String = path(all, id).joinToString(" › ") { it.title }

    /** Every video in [id] and, for a folder, in every playlist inside it, in order, each once. */
    fun videoIds(all: List<Playlist>, id: String): List<String> {
        val p = all.firstOrNull { it.id == id } ?: return emptyList()
        if (!p.folder) return p.videoIds
        return below(all, id).filterNot { it.folder }.flatMap { it.videoIds }.distinct()
    }

    /** "2 folders · 5 playlists", or "Empty". For a folder row. */
    fun countLabel(all: List<Playlist>, folderId: String): String {
        val kids = children(all, folderId)
        val folders = kids.count { it.folder }
        val lists = kids.size - folders
        return listOfNotNull(
            if (folders > 0) "$folders folder${if (folders == 1) "" else "s"}" else null,
            if (lists > 0) "$lists playlist${if (lists == 1) "" else "s"}" else null,
        ).joinToString(" · ").ifEmpty { "Empty" }
    }

    /**
     * [nodes] in the order [sort] asks for. Folders always come before playlists. [playedAt] gives when a
     * video was last played (0 for never), for "played".
     */
    fun sorted(all: List<Playlist>, nodes: List<Playlist>, sort: String, playedAt: (String) -> Long = { 0L }): List<Playlist> {
        fun last(p: Playlist) = videoIds(all, p.id).maxOfOrNull(playedAt) ?: 0L
        fun size(p: Playlist) = if (p.folder) below(all, p.id).count { !it.folder } else p.videoIds.size
        val order: Comparator<Playlist>? = when (sort) {
            "az" -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.title }
            "size" -> compareByDescending<Playlist> { size(it) }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.title }
            "played" -> compareByDescending<Playlist> { last(it) }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.title }
            else -> null
        }
        val folders = nodes.filter { it.folder }
        val lists = nodes.filterNot { it.folder }
        return if (order == null) folders + lists else folders.sortedWith(order) + lists.sortedWith(order)
    }

    /** Playlists only, for every "add to a playlist" picker: folders hold no videos. */
    fun lists(all: List<Playlist>): List<Playlist> = all.filterNot { it.folder }

    /**
     * [id] one place up ([by] = -1) or down (+1) in your order, among what sits beside it of its kind:
     * folders with folders, playlists with playlists. At an end it stays where it is.
     */
    fun moveBy(all: List<Playlist>, id: String, by: Int): List<Playlist> {
        val p = all.firstOrNull { it.id == id } ?: return all
        val row = children(all, parentOf(all, p)).filter { it.folder == p.folder }
        val other = row.getOrNull(row.indexOfFirst { it.id == id } + by) ?: return all
        val a = all.indexOfFirst { it.id == id }
        val b = all.indexOfFirst { it.id == other.id }
        if (a < 0 || b < 0) return all
        return all.toMutableList().also { it[a] = other; it[b] = p }
    }

    /** A new folder's id. */
    fun newFolderId(now: Long = System.currentTimeMillis(), salt: Int = 0): String = "folder-" + now.toString(36) + (if (salt > 0) "-$salt" else "")
}
