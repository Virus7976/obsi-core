package app.obsi.core.ui

/**
 * The reader's top line, worked out the same way when the page jumps to a word and when it saves where
 * you are. A jump leaves a little [ROOM_DP] above the line; the saved place looks just below that room,
 * so it finds the same line again. Before, it found the line above, and each open started a line higher.
 */
object TopLine {
    /** Room above the top line after a jump, in dp. */
    const val ROOM_DP = 12

    /** The scroll that puts a line whose top is at [lineTop] (padding included) [room] pixels from the top. */
    fun scrollFor(lineTop: Int, room: Int): Int = (lineTop - room).coerceAtLeast(0)

    /** Where to look in the text's own layout for the top line, at scroll [scrollY]. */
    fun probe(scrollY: Int, padTop: Int, room: Int): Int = (scrollY - padTop + room + 1).coerceAtLeast(0)
}
