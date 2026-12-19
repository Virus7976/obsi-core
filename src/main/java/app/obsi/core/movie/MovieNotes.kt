package app.obsi.core.movie

import android.content.Context
import app.obsi.core.ObsiHost
import app.obsi.core.ai.HighlightContext
import app.obsi.core.data.AppSettings
import app.obsi.core.data.ClipMemo
import app.obsi.core.data.ClipTemplate
import app.obsi.core.data.NoteKeeper
import app.obsi.core.data.TranscriptDoc
import app.obsi.core.obsidian.AutoSave
import app.obsi.core.obsidian.BuiltNote
import app.obsi.core.obsidian.ObsiFolder
import app.obsi.core.ui.PrivateMovies
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/**
 * A movie's note and its AI context, the same way as every other Obsi item's:
 * - the note is saved by [AutoSave]: found again by its obsi_id (so you can move or rename it in Obsidian), read
 *   again just before the write, merged by the shared merge (see [MovieNote]), never copied to "Title 1";
 * - a note that could not be written waits on [NoteKeeper]'s list and is tried again, like a video's;
 * - its quotes get AI context ([HighlightContext]) like a video's highlights, from its subtitles, once you are done
 *   with it, and the context goes into the note in its `[!context]` callout.
 *
 * The app watches [keeperItems] with NoteKeeper and lists [contextItems] for HighlightContext; that is all it adds.
 * Private movies are left out of both: nothing new is written to their note.
 */
object MovieNotes {
    /** The folder movie notes go in: Movies, or the one set in Movies › Settings, always inside the app's own folder. */
    fun folder(s: AppSettings, ms: MovieSettings): String = ObsiFolder.of(s, ms.noteFolder.trim().trim('/').ifBlank { "Movies" })

    /** When the movie's note was last written, for NoteKeeper. A note written by an older version counts as written. */
    internal fun clippedAt(m: Movie): Long = if (m.clippedAt > 0) m.clippedAt else if (m.notePath.isNotBlank()) 1L else 0L

    /** What NoteKeeper watches for the movies: each one that is not private, with its quotes. */
    fun keeperItems(movies: List<Movie>): List<NoteKeeper.Item> =
        movies.filterNot { PrivateMovies.isPrivate(it) }.map { NoteKeeper.Item(MovieNote.itemId(it), it.quotes, clippedAt(it)) }

    private val lock = Mutex()

    /**
     * Writes the movie's note now, as AutoSave writes every note, and gives back AutoSave's sentence (null when there
     * was nothing to do). [onlyExisting]: add to the note it has, never make one.
     */
    suspend fun run(context: Context, movieId: String, onlyExisting: Boolean = false): String? {
        val app = context.applicationContext
        val host = app as? ObsiHost ?: return AutoSave.NOT_SAVED + "no vault."
        val m = Movies.store(app).get(movieId) ?: return null
        if (PrivateMovies.isPrivate(m)) return null
        // One movie note at a time, so two quick changes never both make a new note.
        return lock.withLock {
            val now = Movies.store(app).get(movieId) ?: return@withLock null
            val s = host.settings.value
            AutoSave.run(app, s, host.vaults, Item(app, now, s), onlyExisting)
        }
    }

    /**
     * [run], with the result on NoteKeeper's list: a note that was not written waits there ("2 notes waiting") and is
     * tried again. Null when it worked, else the reason, to show.
     */
    suspend fun save(context: Context, movieId: String, onlyExisting: Boolean = false): String? {
        val message = runCatching { run(context, movieId, onlyExisting) }.getOrElse { AutoSave.NOT_SAVED + (it.message ?: "something went wrong.") }
        NoteKeeper.report(MovieNote.itemId(movieId), message)
        return if (AutoSave.worked(message)) null else message
    }

    /** The template movie notes are made with: their own, so a note Reel reads never depends on your video template. */
    private val TEMPLATE = ClipTemplate(id = "obsi:movie", name = "Movie")

    private class Item(private val context: Context, private val m: Movie, private val s: AppSettings) : AutoSave.Item {
        private val ms = Movies.store(context).settings.value
        private val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
        private val watched = day.format(java.util.Date(m.startedAt))
        private val today = day.format(java.util.Date())

        override val highlights get() = m.quotes
        override val lastClip: ClipMemo? get() = null
        override val notePath get() = m.notePath
        override val noteVault get() = m.noteVault
        override val url get() = ""
        override val title get() = m.label
        override val itemId get() = MovieNote.itemId(m)
        override val ownTemplate get() = TEMPLATE
        override val noteWithoutHighlights get() = true

        override fun build(template: ClipTemplate, overrides: Map<String, String>, name: String?, folder: String?, vault: String?): BuiltNote =
            MovieNote.build(m, s, watched, today, folder ?: MovieNotes.folder(s, ms), name ?: MovieNote.fileName(m, ms.noteName), vault ?: s.vault)

        override fun merge(old: String, note: BuiltNote) = MovieNote.merge(old, m, s, note, lastReview(context, m))

        override fun touched() {
            Movies.store(context).edit(m.id) { it.copy(clippedAt = System.currentTimeMillis(), noteReview = m.review.trim()) }
            oldRecord(context, m.id).delete()
        }

        override fun saved(vault: String, notePath: String, memo: ClipMemo) {
            Movies.store(context).edit(m.id) {
                it.copy(noteVault = vault, notePath = notePath, clippedAt = System.currentTimeMillis(), noteReview = m.review.trim())
            }
            oldRecord(context, m.id).delete()
        }
    }

    /** What the version before kept beside the subtitles about the note it wrote. Only its review is still used, once. */
    private fun oldRecord(context: Context, movieId: String) = File(Movies.store(context).subsFile(movieId).parentFile, "note-$movieId.json")

    /** The review the app last wrote into the movie's note. */
    private fun lastReview(context: Context, m: Movie): String {
        if (m.clippedAt > 0) return m.noteReview
        return runCatching {
            Json.parseToJsonElement(oldRecord(context, m.id).readText()).jsonObject["review"]?.jsonPrimitive?.contentOrNull
        }.getOrNull().orEmpty()
    }

    // ---------- AI context ----------

    /**
     * The movies as HighlightContext items: "film" or "show", their quotes as highlights. A movie you ended counts as
     * done, so its quotes get context an hour after, the way a finished video's do.
     */
    fun contextItems(context: Context): List<HighlightContext.Item> =
        Movies.store(context).movies.value.filter { it.quotes.isNotEmpty() && !PrivateMovies.isPrivate(it) }.map { m ->
            HighlightContext.Item(
                MovieNote.itemId(m), m.label, "", if (m.show) "show" else "film", m.quotes,
                done = !m.active, opened = if (m.endedAt > 0) m.endedAt else m.startedAt,
            )
        }

    /** The movie's words, for AI: its subtitles at movie time, the times its quotes have. Null when it has none. */
    fun contextDoc(context: Context, itemId: String, lineLength: Int): TranscriptDoc? {
        val m = Movies.store(context).get(MovieNote.movieId(itemId)) ?: return null
        if (PrivateMovies.isPrivate(m)) return null
        val cues = MovieMarker.cues(context, m.id).takeIf { it.isNotEmpty() } ?: return null
        val shifted = if (m.shiftSec == 0.0) cues else cues.map { it.copy(start = it.start + m.shiftSec) }
        return TranscriptDoc.build(shifted, emptyList(), lineLength, false)
    }

    /** What AI made, put into the movie's quotes. NoteKeeper sees the change and brings the note up to date. */
    fun saveContext(context: Context, itemId: String, made: Map<String, HighlightContext.Made>) {
        val mode = HighlightContext.colourMode(context)
        Movies.store(context).edit(MovieNote.movieId(itemId)) { x ->
            x.copy(quotes = x.quotes.map { h -> made[h.id]?.let { HighlightContext.apply(h, it, mode) } ?: h })
        }
    }

    /** Colours AI fixed, put into the movie's quotes. */
    fun recolour(context: Context, itemId: String, colours: Map<String, Int>) {
        Movies.store(context).edit(MovieNote.movieId(itemId)) { x ->
            x.copy(quotes = x.quotes.map { h -> colours[h.id]?.let { c -> h.copy(color = c, colourIdea = -1, colourWas = -1) } ?: h })
        }
    }

    /** The tags on movie quotes, for AI to pick from. */
    fun tags(context: Context): List<String> = Movies.store(context).movies.value.filterNot { PrivateMovies.isPrivate(it) }.flatMap { m -> m.quotes.flatMap { it.tags } }
}
