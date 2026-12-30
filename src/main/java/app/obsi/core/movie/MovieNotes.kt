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
 * A film's note and its AI context, the same way as every other Obsi item's:
 * - one note per film (per episode for a series): every watch of it writes into the same note, named by its first
 *   watch, with the quotes of every watch in movie order and every watch day (see [MovieNote.combine]);
 * - the note is saved by [AutoSave]: found again by its obsi_id (so you can move or rename it in Obsidian), read
 *   again just before the write, merged by the shared merge (see [MovieNote]), never copied to "Title 1";
 * - a note that could not be written waits on [NoteKeeper]'s list and is tried again, like a video's;
 * - its quotes get AI context ([HighlightContext]) like a video's highlights, from its subtitles, once you are done
 *   with it, and the context goes into the note in its `[!context]` callout.
 *
 * The app watches [keeperItems] with NoteKeeper and lists [contextItems] for HighlightContext; that is all it adds.
 * Item ids are "movie:<id of the film's first watch>". Private movies are left out: nothing new goes to their note.
 */
object MovieNotes {
    /** The folder movie notes go in: Movies, or the one set in Movies › Settings, always inside the app's own folder. */
    fun folder(s: AppSettings, ms: MovieSettings): String = ObsiFolder.of(s, ms.noteFolder.trim().trim('/').ifBlank { "Movies" })

    /** When the film's note was last written, for NoteKeeper. A note written by an older version counts as written. */
    internal fun clippedAt(film: Movie): Long = if (film.clippedAt > 0) film.clippedAt else if (film.notePath.isNotBlank()) 1L else 0L

    /** The films that are not private, each as its watches. */
    private fun films(movies: List<Movie>): List<List<Movie>> = MovieNote.films(movies).filterNot { f -> f.any { PrivateMovies.isPrivate(it) } }

    /** What NoteKeeper watches for the movies: one item per film, with the quotes of every watch. */
    fun keeperItems(movies: List<Movie>): List<NoteKeeper.Item> = films(movies).map { w ->
        val film = MovieNote.combine(w)
        NoteKeeper.Item(MovieNote.itemId(film), film.quotes, clippedAt(film))
    }

    /** The film's item id for any of its watches: "movie:<first watch's id>". */
    fun filmItemId(context: Context, movieId: String): String =
        MovieNote.itemId(MovieNote.watchesOf(Movies.store(context).movies.value, movieId).firstOrNull()?.id ?: movieId)

    /** Where the note of the film [movieId] is a watch of is, or "" when it has none yet. */
    fun notePath(context: Context, movieId: String): String =
        MovieNote.watchesOf(Movies.store(context).movies.value, movieId).firstOrNull { it.notePath.isNotBlank() }?.notePath.orEmpty()

    /** True when the film [movieId] is a watch of has its note already (made on any watch of it). */
    fun hasNote(context: Context, movieId: String): Boolean = notePath(context, movieId).isNotBlank()

    private val lock = Mutex()

    /**
     * Writes the note of the film [movieId] is a watch of, as AutoSave writes every note, and gives back AutoSave's
     * sentence (null when there was nothing to do). [onlyExisting]: add to the note it has, never make one.
     */
    suspend fun run(context: Context, movieId: String, onlyExisting: Boolean = false): String? {
        val app = context.applicationContext
        val host = app as? ObsiHost ?: return AutoSave.NOT_SAVED + "no vault."
        // One movie note at a time, so two quick changes never both make a new note.
        return lock.withLock {
            val watches = MovieNote.watchesOf(Movies.store(app).movies.value, movieId)
            if (watches.isEmpty() || watches.any { PrivateMovies.isPrivate(it) }) return@withLock null
            val s = host.settings.value
            // Saved scenes go into the vault before the note that shows them (one saved with no vault, or offline).
            runCatching { SceneSaver.toVault(app, s, watches) }
            AutoSave.run(app, s, host.vaults, Item(app, watches, s), onlyExisting)
        }
    }

    /**
     * [run], with the result on NoteKeeper's list: a note that was not written waits there ("2 notes waiting") and is
     * tried again. Null when it worked, else the reason, to show.
     */
    suspend fun save(context: Context, movieId: String, onlyExisting: Boolean = false): String? {
        val message = runCatching { run(context, movieId, onlyExisting) }.getOrElse { AutoSave.NOT_SAVED + (it.message ?: "something went wrong.") }
        NoteKeeper.report(filmItemId(context, movieId), message)
        return if (AutoSave.worked(message)) null else message
    }

    /** The template movie notes are made with: their own, so a note Reel reads never depends on your video template. */
    private val TEMPLATE = ClipTemplate(id = "obsi:movie", name = "Movie")

    private class Item(private val context: Context, private val watches: List<Movie>, private val s: AppSettings) : AutoSave.Item {
        private val m = MovieNote.combine(watches)
        private val ms = Movies.store(context).settings.value
        private val dayFormat = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
        private fun day(at: Long) = dayFormat.format(java.util.Date(at))
        private val watched = day(m.startedAt)
        private val days = MovieNote.watchDays(watches) { day(it) }
        private val today = day(System.currentTimeMillis())

        override val highlights get() = m.quotes
        override val lastClip: ClipMemo? get() = null
        override val notePath get() = m.notePath
        override val noteVault get() = m.noteVault
        override val url get() = ""
        override val title get() = m.label
        override val itemId get() = MovieNote.itemId(m)
        override val ownTemplate get() = TEMPLATE
        override val noteWithoutHighlights get() = true
        override fun owns(text: String) = MovieNote.owns(text, m, watches.map { it.id })

        override fun build(template: ClipTemplate, overrides: Map<String, String>, name: String?, folder: String?, vault: String?): BuiltNote =
            MovieNote.build(m, s, watched, today, folder ?: MovieNotes.folder(s, ms), name ?: MovieNote.fileName(m, ms.noteName), vault ?: s.vault, days)

        override fun merge(old: String, note: BuiltNote) = MovieNote.merge(old, m, s, note, lastReview(context, m, watches))

        /** Every watch of the film knows its note now. */
        private fun mark(change: (Movie) -> Movie) {
            val st = Movies.store(context)
            for (w in watches) { st.edit(w.id, change); oldRecord(context, w.id).delete() }
        }

        override fun touched() = mark { it.copy(clippedAt = System.currentTimeMillis(), noteReview = m.review.trim()) }

        override fun saved(vault: String, notePath: String, memo: ClipMemo) =
            mark { it.copy(noteVault = vault, notePath = notePath, clippedAt = System.currentTimeMillis(), noteReview = m.review.trim()) }
    }

    /** What the version before kept beside the subtitles about the note it wrote. Only its review is still used, once. */
    private fun oldRecord(context: Context, movieId: String) = File(Movies.store(context).subsFile(movieId).parentFile, "note-$movieId.json")

    /** The review the app last wrote into the film's note. */
    private fun lastReview(context: Context, film: Movie, watches: List<Movie>): String {
        if (film.clippedAt > 0) return film.noteReview
        return watches.firstNotNullOfOrNull { w ->
            runCatching { Json.parseToJsonElement(oldRecord(context, w.id).readText()).jsonObject["review"]?.jsonPrimitive?.contentOrNull }.getOrNull()
        }.orEmpty()
    }

    // ---------- AI context ----------

    /**
     * The films as HighlightContext items: "film" or "show", the quotes of every watch as highlights. A film whose
     * last watch ended counts as done, so its quotes get context an hour after, the way a finished video's do.
     */
    fun contextItems(context: Context): List<HighlightContext.Item> =
        films(Movies.store(context).movies.value).mapNotNull { w ->
            val film = MovieNote.combine(w)
            // A scene with no line, or a moment marked by time alone, has no words to give context to.
            val quotes = film.quotes.filterNot { it.picture || it.text.isBlank() }
            if (quotes.isEmpty()) return@mapNotNull null
            val last = w.last()
            HighlightContext.Item(
                MovieNote.itemId(film), film.label, "", if (film.show) "show" else "film", quotes,
                done = !last.active, opened = if (last.endedAt > 0) last.endedAt else last.startedAt,
            )
        }

    /**
     * Who plays whom, one "Actor as Character" a line, for AI: subtitles never name the speaker. From the cast kept with
     * the film, else IMDb's (no key). "" when none is known.
     */
    suspend fun contextCast(context: Context, itemId: String, max: Int = 20): String {
        val watches = MovieNote.watchesOf(Movies.store(context).movies.value, MovieNote.movieId(itemId))
        var cast = watches.asReversed().firstNotNullOfOrNull { w -> w.film?.cast?.takeIf { it.isNotEmpty() } }.orEmpty()
        if (cast.isEmpty()) {
            val imdb = watches.asReversed().firstNotNullOfOrNull { w -> w.imdbId.ifBlank { w.film?.imdbId.orEmpty() }.takeIf { it.startsWith("tt") } }
            if (imdb != null) cast = runCatching { ImdbLists.details(imdb)?.cast }.getOrNull().orEmpty()
        }
        return cast.take(max).filter { it.name.isNotBlank() }
            .joinToString("\n") { c -> if (c.character.isNotBlank()) "${c.name} as ${c.character}" else c.name }
    }

    /** The film's words, for AI: the subtitles of a watch that has them, at movie time. Null when none has. */
    fun contextDoc(context: Context, itemId: String, lineLength: Int): TranscriptDoc? {
        val watches = MovieNote.watchesOf(Movies.store(context).movies.value, MovieNote.movieId(itemId))
        if (watches.isEmpty() || watches.any { PrivateMovies.isPrivate(it) }) return null
        for (m in watches.reversed()) {
            val cues = MovieMarker.cues(context, m.id).takeIf { it.isNotEmpty() } ?: continue
            val shifted = if (m.shiftSec == 0.0) cues else cues.map { it.copy(start = it.start + m.shiftSec) }
            return TranscriptDoc.build(shifted, emptyList(), lineLength, false)
        }
        return null
    }

    /** Changes the quotes with these ids, in whichever watch of the film holds them. */
    private fun editQuotes(context: Context, itemId: String, change: (app.obsi.core.data.Highlight) -> app.obsi.core.data.Highlight?) {
        val st = Movies.store(context)
        for (w in MovieNote.watchesOf(st.movies.value, MovieNote.movieId(itemId))) {
            if (w.quotes.none { change(it) != null }) continue
            st.edit(w.id) { x -> x.copy(quotes = x.quotes.map { h -> change(h) ?: h }) }
        }
    }

    /** What AI made, put into the film's quotes. NoteKeeper sees the change and brings the note up to date. */
    fun saveContext(context: Context, itemId: String, made: Map<String, HighlightContext.Made>) {
        val mode = HighlightContext.colourMode(context)
        editQuotes(context, itemId) { h -> made[h.id]?.let { HighlightContext.apply(h, it, mode) } }
    }

    /** Colours AI fixed, put into the film's quotes. */
    fun recolour(context: Context, itemId: String, colours: Map<String, Int>) {
        editQuotes(context, itemId) { h -> colours[h.id]?.let { c -> h.copy(color = c, colourIdea = -1, colourWas = -1) } }
    }

    /** The tags on movie quotes, for AI to pick from. */
    fun tags(context: Context): List<String> = films(Movies.store(context).movies.value).flatMap { w -> w.flatMap { m -> m.quotes.flatMap { it.tags } } }
}
