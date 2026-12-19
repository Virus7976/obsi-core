package app.obsi.core.movie

import android.content.Context
import app.obsi.core.data.Highlight
import app.obsi.core.data.JsonFileStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * A movie you watched, or are watching now, and the moments you marked in it.
 *
 * Every time in here is movie time: seconds from the start of the movie. Subtitle times move by
 * [shiftSec] to line up with it.
 */
@Serializable
data class Movie(
    val id: String,
    val title: String,
    val year: Int = 0,
    val startedAt: Long,
    /** When you ended it. 0 while you are still watching. */
    val endedAt: Long = 0L,
    /** How marks find their place: [Movies.PHONE], [Movies.LISTEN] or [Movies.CLOCK]. */
    val mode: String = Movies.PHONE,
    /** The app playing it, for [Movies.PHONE]: its package and its name. */
    val player: String = "",
    val playerName: String = "",
    /** The movie's number at TMDB, 0 when not known. It lets subtitle sources find the exact movie. */
    val tmdbId: Int = 0,
    /** What the subtitles are, like "OpenSubtitles · Movie.2008.1080p" or a file name. Empty when there are none. */
    val subs: String = "",
    val lang: String = "en",
    /** Seconds added to every subtitle time so it lines up with the movie. */
    val shiftSec: Double = 0.0,
    /** The movie clock: its time at [clockSince], running while [clockSince] > 0. */
    val clockBase: Double = 0.0,
    val clockSince: Long = 0L,
    /** True once the clock is known to match the movie. A listening clock is not, until a line is found. */
    val clockKnown: Boolean = false,
    val marks: List<MovieMark> = emptyList(),
    val quotes: List<Highlight> = emptyList(),
    /** Your stars, 0.5 to 5 in halves, like Reel. 0 = not rated. */
    val rating: Double = 0.0,
    val liked: Boolean = false,
    /** True once you took Liked off here: the note then says liked: false, so Reel takes it off too. */
    val unliked: Boolean = false,
    /** What you thought, in your words. */
    val review: String = "",
    /** What the movie is, with its parents guide, once its TMDB number is known. */
    val film: FilmInfo? = null,
    /** Where its note is in the vault, once written. */
    val notePath: String = "",
    /** The vault its note is in, once written. Blank: the vault in Settings. */
    val noteVault: String = "",
    /** When its note was last written or found up to date, as every Obsi item keeps it. 0 when it has none yet. */
    val clippedAt: Long = 0L,
    /** The review as the app last wrote it into the note, so a Review you changed in Obsidian is kept. */
    val noteReview: String = "",
    /** The IMDb number, like "tt0312172": the series' for an episode. Found without any key, so it is there when [tmdbId] is not. */
    val imdbId: String = "",
    /** How finding subtitles went: "" not tried or found, [Movies.SUBS_FINDING], [Movies.SUBS_NONE], [Movies.SUBS_NOKEY]. */
    val subsNote: String = "",
    /** True for an episode of a series: [tmdbId] is then the series' TV number at TMDB. */
    val show: Boolean = false,
    val season: Int = 0,
    val episode: Int = 0,
    val episodeName: String = "",
    val updatedAt: Long = 0L,
    /**
     * True when this counts as a viewing: in the history, and logged in Reel. A movie followed here only
     * counts once most of it was watched (see [WatchRule]) or you said so. Older movies and watches logged
     * by hand count.
     */
    val counted: Boolean = true,
    /** How long the movie really played while followed, in milliseconds. Time paused is left out. */
    val playedMs: Long = 0L,
    /** The furthest place in the movie it was followed to, in seconds. */
    val reachedSec: Double = 0.0,
    /**
     * How fast the subtitles run against the movie: 1.0, or about 1.043 / 0.959 for subtitles made for
     * 23.976 or 25 frames a second. Subtitle times are multiplied by it before [shiftSec] is added.
     */
    val subRate: Double = 1.0,
    /** How the words were last synced: [MovieSync.HEARD], [MovieSync.TAP], [MovieSync.TIME], or "" not yet. */
    val syncHow: String = "",
    /** When the words were last synced, 0 for never. */
    val syncedAt: Long = 0L,
    /** The first good sync: a subtitle time (before [subRate]) and the movie time it was said at. -1 for none. */
    val syncSub: Double = -1.0,
    val syncMovie: Double = 0.0,
    /** [shiftSec] as the last sync left it, so a move by hand since then can be told in plain words. */
    val syncShift: Double = 0.0,
) {
    val active: Boolean get() = endedAt == 0L
    val label: String get() = when {
        show && season > 0 && episode > 0 -> "$title · S$season E$episode"
        year > 0 -> "$title ($year)"
        else -> title
    }
    /** The marks you have not turned into a quote or put away. */
    val open: List<MovieMark> get() = marks.filter { !it.done }
}

/** One tap of Mark quote. */
@Serializable
data class MovieMark(
    val id: String,
    /** When you tapped, in milliseconds. */
    val at: Long,
    /** Its place in the movie. -1 while it is not known. */
    val posSec: Double = -1.0,
    /** The words heard in the 30 seconds before the tap, when the phone listened. */
    val heard: String = "",
    val state: String = PLACED,
    /** True once it became a quote or you put it away. */
    val done: Boolean = false,
) {
    val placed: Boolean get() = posSec >= 0

    companion object {
        const val PLACED = "placed"
        /** The heard words are being turned into text. */
        const val HEARING = "hearing"
        /** Words are known but no place yet: there are no subtitles, or none matched. */
        const val HEARD = "heard"
        /** Nothing is known but the tap. */
        const val LOST = "lost"
    }
}

/** The movie choices that are not about one movie. */
@Serializable
data class MovieSettings(
    /** Your OpenSubtitles API key, locked. */
    val apiKey: String = "",
    val lang: String = "en",
    /** Show a quiet Mark quote button in the notifications while another app plays a long video. */
    val suggest: Boolean = true,
    /** Your TMDB key, locked: finds the movie's real name and number. */
    val tmdbKey: String = "",
    /** Your Wyzie Subs key, locked: 1,000 subtitle requests a day. */
    val wyzieKey: String = "",
    /** Your OpenSubtitles account, the password locked: 20 downloads a day instead of 5. */
    val osUser: String = "",
    val osPass: String = "",
    /** The apps whose playing counts as a movie, by package. Null: the usual video apps. */
    val players: List<String>? = null,
    /** Also any other app, while it plays something longer than 40 minutes that is not music. */
    val anyLong: Boolean = true,
    /** The folder for quote notes, inside this app's own folder (Obsi/ObsiTube). */
    val noteFolder: String = "Movies",
    /** How a note is named: {title}, {year}, {season}, {episode}, {episode_title}. Blank: "Title (2024)", or "Show · S3 E4". */
    val noteName: String = "",
    /** Folders asked of Reel from here ("filmFolder" → "Film notes"), used until Reel has made the change. */
    val reelAsk: Map<String, String> = emptyMap(),
    /** Changes to viewings in the history, by "film key|day" (see [MovieShelf.filmKey]): kept here until Reel can take them. */
    val viewingEdits: Map<String, ViewingEdit> = emptyMap(),
)

/** A viewing changed here: moved to [date], Rewatch set, or taken out of the history ([removed]). */
@Serializable
data class ViewingEdit(val date: String, val rewatch: Boolean = false, val removed: Boolean = false)

/** A film you want to watch, added here. It waits until Reel has it, then Reel's note is the one that counts. */
@Serializable
data class Want(val tmdbId: Int, val title: String, val year: Int = 0, val poster: String = "", val addedAt: Long = 0L)

/** What movies.json holds. */
@Serializable
data class MovieFile(
    val movies: List<Movie> = emptyList(),
    val settings: MovieSettings = MovieSettings(),
    /** Films to add to the watchlist, until Reel has them. */
    val wants: List<Want> = emptyList(),
    /** TMDB numbers to take off the watchlist, until Reel has let them go. */
    val dropped: List<Int> = emptyList(),
)

/** Every movie, kept on the phone. */
class MovieStore internal constructor(private val dir: File) : JsonFileStore<MovieFile>(File(dir, "movies.json")) {
    private val all = readOrNull() ?: MovieFile()
    private val _movies = MutableStateFlow(all.movies)
    private val _settings = MutableStateFlow(all.settings)
    private val _wants = MutableStateFlow(all.wants)
    private val _dropped = MutableStateFlow(all.dropped)
    val movies: StateFlow<List<Movie>> = _movies.asStateFlow()
    val settings: StateFlow<MovieSettings> = _settings.asStateFlow()
    val wants: StateFlow<List<Want>> = _wants.asStateFlow()
    val dropped: StateFlow<List<Int>> = _dropped.asStateFlow()

    /** Put a film on the watchlist. */
    fun want(w: Want) {
        _dropped.update { it - w.tmdbId }
        _wants.update { l -> l.filterNot { it.tmdbId == w.tmdbId } + w.copy(addedAt = System.currentTimeMillis()) }
        save()
    }

    /** Take a film off the watchlist. */
    fun drop(tmdbId: Int, inReel: Boolean) {
        _wants.update { l -> l.filterNot { it.tmdbId == tmdbId } }
        if (inReel) _dropped.update { (it - tmdbId) + tmdbId }
        save()
    }

    /** Reel caught up: wants it has, and drops it let go, are done. */
    fun settle(reelWatchlist: Set<Int>, reelAll: Set<Int>): Boolean {
        if (reelAll.isEmpty()) return false  // Reel not read (yet): nothing is known to be done.
        val w = _wants.value.filterNot { it.tmdbId in reelAll }
        val d = _dropped.value.filter { it in reelWatchlist }
        if (w == _wants.value && d == _dropped.value) return false
        _wants.value = w; _dropped.value = d; save()
        return true
    }

    override fun encode(value: MovieFile) = Movies.json.encodeToString(MovieFile.serializer(), value)
    override fun decode(text: String) = Movies.json.decodeFromString(MovieFile.serializer(), text)

    private fun save() = persist(MovieFile(_movies.value, _settings.value, _wants.value, _dropped.value))

    fun get(id: String): Movie? = _movies.value.firstOrNull { it.id == id }

    /** The movie you are watching now. */
    val active: Movie? get() = _movies.value.firstOrNull { it.active }

    fun add(m: Movie) {
        _movies.update { list -> list.map { if (it.active) it.copy(endedAt = System.currentTimeMillis()) else it } + m }
        save()
    }

    fun edit(id: String, block: (Movie) -> Movie): Movie? {
        var out: Movie? = null
        _movies.update { list -> list.map { if (it.id == id) block(it).copy(updatedAt = System.currentTimeMillis()).also { n -> out = n } else it } }
        if (out != null) save()
        return out
    }

    fun editMark(movieId: String, markId: String, block: (MovieMark) -> MovieMark) =
        edit(movieId) { m -> m.copy(marks = m.marks.map { if (it.id == markId) block(it) else it }) }

    fun remove(id: String) {
        _movies.update { list -> list.filterNot { it.id == id } }
        save()
        subsFile(id).delete()
    }

    fun setSettings(block: (MovieSettings) -> MovieSettings) {
        _settings.update(block)
        save()
    }

    /** The movie's subtitles, as the .srt or .vtt text they came in. */
    fun subsFile(id: String) = File(dir, "subs-$id.txt")

    /** Sound kept for one mark until it is turned into words. */
    fun soundFile(markId: String) = File(dir, "sound-$markId.wav")
}

object Movies {
    const val PHONE = "phone"
    const val LISTEN = "listen"
    const val CLOCK = "clock"

    const val SUBS_FINDING = "finding"
    const val SUBS_NONE = "none"
    const val SUBS_NOKEY = "nokey"

    internal val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

    @Volatile private var store: MovieStore? = null

    fun store(context: Context): MovieStore = store ?: synchronized(this) {
        store ?: MovieStore(File(context.applicationContext.filesDir, "movies").apply { mkdirs() }).also { store = it }
    }

    /** A movie to open, asked for by a notification or the tile: an id, or [NEW] for the start sheet. Screens clear it. */
    val openRequest = MutableStateFlow<String?>(null)
    const val NEW = "new"
    /** Asks the app to follow what plays now and open it. */
    const val FOLLOW = "follow"

    /** The intent extra that carries [openRequest] into the app. */
    const val EXTRA_MOVIE = "app.obsi.MOVIE"

    fun newId() = java.util.UUID.randomUUID().toString().take(12)
}
