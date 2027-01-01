package app.obsi.core.data

/**
 * Which library covers to hide, by kind. The list is [AppSettings.hideCovers]. A hidden cover shows the app's
 * own made tile (a letter, or the book's name), never an empty hole.
 */
object Covers {
    const val ALL = "all"
    /** Anything marked private, or in a private folder. */
    const val PRIVATE = "private"
    const val BOOKS = "books"
    /** Files that are not books: a PDF, a Word file. */
    const val FILES = "files"
    const val PAGES = "pages"
    const val WIKIPEDIA = "wikipedia"

    /** The kinds as the setting lists them, in order. */
    val KINDS: List<Pair<String, String>> = listOf(
        ALL to "All",
        PRIVATE to "Private",
        BOOKS to "Books",
        FILES to "Files",
        PAGES to "Web pages",
        WIKIPEDIA to "Wikipedia",
    )

    /** True when a cover of [kind] is hidden by [hide]. [private] says the item is private. */
    fun hidden(hide: Collection<String>, kind: String, private: Boolean): Boolean =
        hide.isNotEmpty() && (ALL in hide || kind in hide || (private && PRIVATE in hide))

    /** Whether [key] shows as picked in the setting: every kind is picked while All is. */
    fun picked(hide: Collection<String>, key: String): Boolean = ALL in hide || key in hide

    /**
     * [hide] after a tap on [key]. All picks everything or nothing. Taking one kind off while All is picked
     * leaves every other kind picked.
     */
    fun toggle(hide: List<String>, key: String): List<String> {
        val kinds = KINDS.map { it.first }.filter { it != ALL }
        if (key == ALL) return if (ALL in hide) emptyList() else listOf(ALL)
        if (ALL in hide) return kinds - key
        val next = if (key in hide) hide - key else hide + key
        // Every kind picked one by one is the same as All.
        return if (kinds.all { it in next }) listOf(ALL) else kinds.filter { it in next }
    }
}
