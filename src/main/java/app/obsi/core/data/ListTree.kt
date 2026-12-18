package app.obsi.core.data

/**
 * Lists and folders that nest by their names, the way folders do: "Work/Research" is Research inside Work.
 * A name can be a list, a folder of lists, or both. Kept apart from the screen so it is easy to test.
 */
object ListTree {
    /** A name with no empty parts and no slashes at the ends: " Work//Research/ " is "Work/Research". */
    fun clean(path: String): String = path.split('/').map { it.trim() }.filter { it.isNotEmpty() }.joinToString("/")

    /** The last part of a name: "Work/Research" is "Research". */
    fun leaf(path: String): String = path.substringAfterLast('/')

    /** The folder a name is in: "Work/Research" is in "Work". The top is "". */
    fun parent(path: String): String = path.substringBeforeLast('/', "")

    /**
     * The names right inside [path], each with every full name at or below it.
     * With "Work/Research", "Work/Ideas/New" and "Home", the top holds Home and Work.
     */
    fun children(names: List<String>, path: String): Map<String, List<String>> {
        val prefix = if (path.isEmpty()) "" else "$path/"
        return names.map { clean(it) }.filter { it.startsWith(prefix) && it.length > prefix.length }
            .groupBy { prefix + it.removePrefix(prefix).substringBefore('/') }
            .toSortedMap(String.CASE_INSENSITIVE_ORDER)
    }

    /** Every name and every folder above one, once each, A to Z. */
    fun allPaths(names: List<String>): List<String> =
        names.map { clean(it) }.filter { it.isNotEmpty() }
            .flatMap { n -> n.split('/').runningReduce { a, c -> "$a/$c" } }
            .distinct().sortedWith(String.CASE_INSENSITIVE_ORDER)

    /** [title] after moving [from] to [to], or null when it is not [from] or inside it. */
    fun moved(title: String, from: String, to: String): String? {
        val t = clean(title)
        return when {
            t == from -> to
            t.startsWith("$from/") -> to + t.removePrefix(from)
            else -> null
        }
    }

    /** True when two names are the same list: the same parts, big or small letters alike. */
    fun same(a: String, b: String): Boolean = clean(a).equals(clean(b), ignoreCase = true)

    /** The list called [title], when there is one. */
    fun find(lists: List<Playlist>, title: String): Playlist? = lists.firstOrNull { same(it.title, title) }

    /**
     * [lists] after [from], and every list inside it, is renamed to [to]. A list that lands on a name another
     * list already has is merged into that list, so no two lists share a name and no article is lost.
     */
    fun renamed(lists: List<Playlist>, from: String, to: String): List<Playlist> {
        val f = clean(from)
        val t = clean(to)
        if (f.isEmpty() || t.isEmpty() || f == t || t.startsWith("$f/")) return lists
        val moving = lists.filter { moved(it.title, f, t) != null }.map { it.id }.toSet()
        val out = lists.map { p -> moved(p.title, f, t)?.let { p.copy(title = it) } ?: p }.toMutableList()
        for (p in out.filter { it.id in moving }) {
            val i = out.indexOfFirst { it.id !in moving && same(it.title, p.title) }
            if (i < 0) continue
            val host = out[i]
            out[i] = host.copy(videoIds = (host.videoIds + p.videoIds).distinct(), removeWhenWatched = host.removeWhenWatched || p.removeWhenWatched)
            out.removeAll { it.id == p.id }
        }
        return out
    }

    /** [lists] without [path] and the lists inside it. */
    fun removed(lists: List<Playlist>, path: String): List<Playlist> {
        val p = clean(path)
        if (p.isEmpty()) return lists
        return lists.filterNot { clean(it.title).let { t -> t.equals(p, true) || t.startsWith("$p/", true) } }
    }
}
