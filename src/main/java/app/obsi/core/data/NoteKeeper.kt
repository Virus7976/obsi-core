package app.obsi.core.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import java.io.File

/**
 * Keeps Obsidian notes in step with your highlights, the same in every Obsi app:
 * - "Save by itself" on: the first highlight of a book, article, video or lesson makes its note a few seconds later.
 * - "Keep clipped notes up to date" on: a clipped item's new highlights and notes go into its note a few seconds later.
 * Only changes made while the app runs count, so turning it on never saves a whole library at once.
 */
object NoteKeeper {
    /** How long a note edit waits before the Obsidian note is updated. */
    const val NOTE_WAIT = 20_000L

    /** What the keeper needs to know about one item. */
    class Item(val id: String, val highlights: List<Highlight>, val clippedAt: Long)

    fun watch(
        scope: CoroutineScope,
        items: Flow<List<Item>>,
        settings: () -> AppSettings,
        /** Adds what is missing to the item's note. Never makes a new note. */
        update: suspend (String) -> Unit,
        /** Makes the item's first note, as "Save by itself" does. */
        first: (String) -> Unit,
        /** A file that says the one-time catch-up is done. Null: no catch-up. */
        caughtUp: File? = null,
    ) {
        scope.launch {
            val seen = HashMap<String, Int>()
            val seenShape = HashMap<String, Int>()
            val waiting = HashMap<String, Job>()
            var catchUp = caughtUp != null && !caughtUp.exists()
            items.collect { list ->
                var queued = 0
                for (a in list) {
                    val sig = a.highlights.map { listOf(it.id, it.text, it.note, it.tags.joinToString(","), it.about, it.links.hashCode(), it.color) }.hashCode()
                    val before = seen.put(a.id, sig)
                    // The same highlights, only a note typed: wait longer, so a note is written once it is finished.
                    val shape = a.highlights.map { listOf(it.id, it.text, it.tags.joinToString(","), it.about, it.links.hashCode(), it.color) }.hashCode()
                    val noteOnly = seenShape.put(a.id, shape) == shape && before != null && before != sig
                    val s = settings()
                    if (a.clippedAt > 0) {
                        // At start: only items with highlights made after the last save, or all of them the first time.
                        val due = if (before == null) catchUp && a.highlights.isNotEmpty() || a.highlights.any { it.createdAt > a.clippedAt } else before != sig
                        if (!due || !s.keepNotesUpdated) continue
                        val wait = (if (noteOnly) NOTE_WAIT else 6_000L) + (if (before == null) 2_000L * queued++ else 0L)
                        waiting[a.id]?.cancel()
                        waiting[a.id] = scope.launch { delay(wait); runCatching { update(a.id) } }
                    } else if (s.autoClip && before != null && before != sig && a.highlights.isNotEmpty()) {
                        // The first highlight of an item that has no note yet: make its note.
                        waiting[a.id]?.cancel()
                        waiting[a.id] = scope.launch { delay(6_000L); first(a.id) }
                    }
                }
                if (catchUp && list.isNotEmpty()) { catchUp = false; runCatching { caughtUp?.writeText("1") } }
            }
        }
    }
}
