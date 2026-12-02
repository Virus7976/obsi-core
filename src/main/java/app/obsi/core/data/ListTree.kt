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
}
