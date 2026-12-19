package app.obsi.core.movie

import app.obsi.core.notify.ObsiNotify
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import app.obsi.core.ObsiHost
import app.obsi.core.R
import app.obsi.core.data.Cue
import app.obsi.core.data.Highlight
import app.obsi.core.data.Secrets
import app.obsi.core.data.Transcripts
import app.obsi.core.obsidian.ObsiFolder
import app.obsi.core.obsidian.VaultNotes
import app.obsi.core.speech.Pcm
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Everything that happens when you tap Mark quote, wherever you tapped it: the notification, the
 * Quick Settings tile, or the movie screen. Also starts and ends movies and keeps the notification.
 */
object MovieMarker {
    const val NOTE_ID = 7301
    private const val ASK_ID = 7302
    private const val RATE_ID = 7303
    // A quiet channel: the ongoing movie notification never makes a sound or lights the screen.
    private const val CHANNEL = "obsi-movie-quiet"
    private const val OLD_CHANNEL = "obsi-movie"

    const val MARK = "app.obsi.movie.MARK"
    const val PAUSE = "app.obsi.movie.PAUSE"
    const val RESUME = "app.obsi.movie.RESUME"
    const val END = "app.obsi.movie.END"
    const val DISMISS = "app.obsi.movie.DISMISS"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // ---------- starting and ending ----------

    /** Starts a movie and makes it the one you are watching. [atSec] is the movie time now, when you know it. */
    fun start(
        context: Context, title: String, year: Int, mode: String, player: MediaNow.Playing? = null, atSec: Double? = null, tmdbId: Int = 0, film: FilmInfo? = null,
        show: Boolean = false, season: Int = 0, episode: Int = 0, episodeName: String = "", imdbId: String = "",
    ): Movie {
        val st = Movies.store(context)
        val now = System.currentTimeMillis()
        // The same movie again within a few hours carries on with it, even from another player or
        // way of marking, so its quotes stay in one note.
        val again = st.movies.value.lastOrNull { m ->
            m.title.equals(title.trim(), true) && (year == 0 || m.year == 0 || m.year == year) &&
                m.show == show && m.season == season && m.episode == episode &&
                (m.active || now - m.endedAt < 6 * 3600_000L)
        }
        if (again != null) st.movies.value.filter { it.active && it.id != again.id }.forEach { o -> st.edit(o.id) { it.copy(endedAt = now) } }
        val base = again ?: Movie(
            id = Movies.newId(), title = title.trim().ifBlank { "Movie" }, year = year, startedAt = now, mode = mode, lang = st.settings.value.lang,
            show = show, season = season, episode = episode, episodeName = episodeName, imdbId = imdbId,
            // Not a viewing yet: it becomes one once most of it is watched (WatchRule), or you say so.
            counted = false,
        )
        // On a TV, the phone may still play it (cast, or a site): its pause and play are followed.
        val link = player ?: if (mode != Movies.PHONE) MediaNow.anyPlayer(context) else null
        var m = base.copy(endedAt = 0L, player = link?.pkg ?: "", playerName = link?.appName ?: "", mode = mode, tmdbId = if (tmdbId > 0) tmdbId else base.tmdbId)
        if (film != null && film.tmdbId == m.tmdbId) m = m.copy(film = film)
        m = when {
            player != null && player.givesPlace -> m.copy(clockBase = player.posSec, clockSince = if (player.playing) now else 0L, clockKnown = true)
            atSec != null -> m.copy(clockBase = atSec, clockSince = if (link == null || link.playing) now else 0L, clockKnown = true)
            player != null -> m.copy(clockBase = 0.0, clockSince = if (player.playing) now else 0L, clockKnown = true)
            // Listening with no time given: the clock runs from now and is lined up by the first line found.
            else -> m.copy(clockBase = 0.0, clockSince = now, clockKnown = mode == Movies.CLOCK)
        }
        if (again != null) st.edit(m.id) { m } else st.add(m)
        if (m.subs.isBlank()) fetchSubs(context, m.id) else learn(context, m.id)
        cancel(context, ASK_ID)
        if (mode == Movies.LISTEN) MovieListenService.start(context) else MovieListenService.stop(context)
        show(context)
        refreshTile(context)
        return st.get(m.id) ?: m
    }

    /**
     * Fills in what the movie is and its parents guide, in the background, once its TMDB number is known.
     * Safe to call often: it asks only for what is missing, and a guide IMDb did not give is asked again a day later.
     */
    fun learn(context: Context, id: String) {
        val app = context.applicationContext
        scope.launch(Dispatchers.IO) { learnNow(app, id) }
    }

    suspend fun learnNow(context: Context, id: String) {
        val st = Movies.store(context)
        val m0 = st.get(id) ?: return
        val tmdb = if (m0.tmdbId > 0) m0.tmdbId else SubtitleSources.tmdbId(context, m0)
        if (tmdb <= 0) {
            // Found without TMDB: the parents guide still comes from IMDb.
            val imdb = m0.imdbId.ifBlank { return }
            val f0 = m0.film ?: FilmInfo(tmdbId = 0, imdbId = imdb, title = m0.title, year = m0.year, tv = m0.show)
            if (f0.guide.isEmpty() && f0.guideAt < System.currentTimeMillis() - 24 * 3600_000L) {
                val guide = ParentsGuide.fetch(imdb)
                st.edit(id) { it.copy(film = f0.copy(guide = guide, guideAt = System.currentTimeMillis())) }
            }
            if (st.get(id)?.notePath?.isNotBlank() == true) writeNote(context, id)
            return
        }
        var film = st.get(id)?.film?.takeIf { it.tmdbId == tmdb }
        if (film == null) {
            val key = SubtitleSources.keys(context).tmdb.ifBlank { return }
            film = runCatching { if (m0.show) Tmdb(key).tvDetails(tmdb) else Tmdb(key).details(tmdb) }.getOrNull() ?: return
            st.edit(id) { it.copy(film = film, year = if (it.year == 0) film.year else it.year) }
        }
        val dayAgo = System.currentTimeMillis() - 24 * 3600_000L
        if (film.guide.isEmpty() && film.imdbId.isNotBlank() && film.guideAt < dayAgo) {
            val guide = ParentsGuide.fetch(film.imdbId)
            st.edit(id) { x -> x.copy(film = x.film?.copy(guide = guide, guideAt = System.currentTimeMillis())) }
        }
        if (st.get(id)?.notePath?.isNotBlank() == true) writeNote(context, id)
    }

    /**
     * Ends the movie. It counts as a viewing (history, Reel) only when most of it was watched: then true.
     * A few minutes in keeps its quotes and its place, and is not logged; [logAnyway] logs it all the same.
     */
    fun end(context: Context, id: String, askRating: Boolean = true, logAnyway: Boolean = false): Boolean {
        val st = Movies.store(context)
        // Ended while it still plays: do not offer it again straight away.
        st.get(id)?.let { quiet(context, it.title) }
        val now = System.currentTimeMillis()
        st.edit(id) { x ->
            val done = x.counted || logAnyway || WatchRule.finished(x, now)
            MovieClock.pause(x, now).copy(endedAt = now, counted = done)
        }
        MovieListenService.stop(context)
        cancel(context, NOTE_ID)
        refreshTile(context)
        val m = st.get(id)
        if (m != null && m.notePath.isNotBlank()) { val app = context.applicationContext; scope.launch(Dispatchers.IO) { writeNote(app, id) } }
        if (askRating && m != null && m.counted && m.rating == 0.0) askRate(context, m)
        return m?.counted == true
    }

    /** Counts an ended movie as watched after all ([yes]), or takes it out of the history: Reel gets the note again. */
    fun setCounted(context: Context, id: String, yes: Boolean) {
        Movies.store(context).edit(id) { it.copy(counted = yes) }
        val app = context.applicationContext
        scope.launch(Dispatchers.IO) { writeNote(app, id) }
    }

    /** After a movie: one quiet notification that opens it, where the stars are. */
    private fun askRate(context: Context, m: Movie) {
        if (!canNotify(context)) return
        val n = NotificationCompat.Builder(context, CHANNEL.also { channel(context) })
            .setSmallIcon(R.drawable.obsi_ic_quote)
            .setColor(ObsiNotify.accent(context))
            .setContentTitle("How was ${m.label}?")
            .setContentText("Tap to rate it.")
            .setSilent(true)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openIntent(context, m.id))
            .build()
        runCatching { channel(context).notify(RATE_ID, n) }
    }

    /** Adds a film to the watchlist, here at once and in Reel through the watchlist note. */
    fun want(context: Context, w: Want) {
        Movies.store(context).want(w)
        saveWatchlist(context)
    }

    /** Takes a film off the watchlist. [inReel]: Reel has it, so Reel must be told. */
    fun drop(context: Context, tmdbId: Int, inReel: Boolean) {
        Movies.store(context).drop(tmdbId, inReel)
        saveWatchlist(context)
    }

    fun saveWatchlist(context: Context) {
        val app = context.applicationContext
        scope.launch(Dispatchers.IO) { writeWatchlist(app) }
    }

    fun writeWatchlist(context: Context): String? {
        val host = context.applicationContext as? ObsiHost ?: return "No vault."
        val s = host.settings.value
        if (!VaultNotes.hasVault(s)) return "Pick your vault folder in Settings first."
        val st = Movies.store(context)
        val dir = VaultNotes.folder(context, s, ObsiFolder.of(s, "Movies"), true) ?: return "Could not open the vault folder."
        val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
        val text = WatchlistNote.markdown(st.wants.value, st.dropped.value, day)
        return runCatching {
            val f = dir.findFile(WatchlistNote.NAME) ?: dir.createFile("application/octet-stream", WatchlistNote.NAME) ?: error("no file")
            context.contentResolver.openOutputStream(f.uri, "wt")!!.bufferedWriter().use { it.write(text) }
            null
        }.getOrElse { "Could not write the watchlist note." }
    }

    /** Saves your stars, Liked and review, then the note, so Reel gets them. */
    fun rate(context: Context, id: String, change: (Movie) -> Movie) {
        val st = Movies.store(context)
        st.edit(id, change)
        if (st.get(id)?.rating != 0.0) cancel(context, RATE_ID)
        val app = context.applicationContext
        scope.launch(Dispatchers.IO) { writeNote(app, id) }
    }

    fun pause(context: Context, id: String) { Movies.store(context).edit(id) { MovieClock.pause(it) }; show(context) }
    fun resume(context: Context, id: String) { Movies.store(context).edit(id) { MovieClock.resume(it) }; show(context) }

    /**
     * With a subtitle key, gets the movie's subtitles by itself, so its marks have words without a trip
     * to Find subtitles. It tries each source in turn. Quietly does nothing when none has them.
     */
    fun fetchSubs(context: Context, movieId: String) {
        val appCtx = context.applicationContext
        val st = Movies.store(appCtx)
        scope.launch {
            // The movie page says how it went: still looking, none found, or a key is needed.
            if (!SubtitleSources.any(appCtx)) st.edit(movieId) { it.copy(subsNote = Movies.SUBS_NOKEY) }
            else {
                st.edit(movieId) { it.copy(subsNote = Movies.SUBS_FINDING) }
                val got = runCatching {
                    val m = st.get(movieId) ?: return@runCatching false
                    SubtitleSources.fetch(appCtx, m) { text, label -> st.get(movieId)?.subs.isNullOrBlank() && setSubs(appCtx, movieId, text, label) }
                }.getOrDefault(false)
                st.edit(movieId) { it.copy(subsNote = if (got || it.subs.isNotBlank()) "" else Movies.SUBS_NONE) }
            }
            // The subtitle search may have found the TMDB number: fill in the film and its guide.
            runCatching { learnNow(appCtx, movieId) }
        }
    }

    /**
     * A quote was picked at [lineEnd] (movie time) for [mark], away from where the mark was placed: the
     * clock was off. Moves a running clock so later marks land right. True when it moved.
     */
    fun lineUp(context: Context, movieId: String, mark: MovieMark, lineEnd: Double): Boolean {
        val st = Movies.store(context)
        val m = st.get(movieId) ?: return false
        if (!m.active || m.mode == Movies.PHONE || m.clockSince == 0L) return false
        val now = System.currentTimeMillis()
        val target = lineEnd + (now - mark.at) / 1000.0
        if (Math.abs(target - MovieClock.now(m, now)) < 10) return false
        st.edit(movieId) { it.copy(clockBase = target, clockSince = now, clockKnown = true) }
        show(context)
        return true
    }

    /** Sets where the movie is now, for the clock. */
    /** No subtitles came: the movie listens for lines instead, and finds them from what it hears. */
    fun listenInstead(context: Context, id: String) {
        Movies.store(context).edit(id) { it.copy(mode = Movies.LISTEN, clockKnown = false, clockSince = System.currentTimeMillis(), clockBase = 0.0) }
        MovieListenService.start(context)
        show(context)
    }

    fun setClock(context: Context, id: String, sec: Double) { Movies.store(context).edit(id) { MovieClock.set(it, sec) }; show(context) }

    /** Follows what plays on the phone now, as the movie: the one already on, or a new one. Null when nothing plays. */
    fun follow(context: Context): Movie? = Movies.store(context).active ?: MediaNow.movie(context)?.let { p ->
        val (t, y) = MovieTitle.clean(MovieTitle.name(p.title, p.appName))
        start(context, t, y, Movies.PHONE, p)
    }

    // A movie you put away, by its title: not offered again for a few hours.
    private fun quietPrefs(context: Context) = context.getSharedPreferences("obsi-movie", Context.MODE_PRIVATE)
    fun quiet(context: Context, title: String) {
        quietPrefs(context).edit().putString("quietTitle", title.lowercase()).putLong("quietAt", System.currentTimeMillis()).apply()
    }
    private fun isQuiet(context: Context, title: String): Boolean {
        val p = quietPrefs(context)
        return p.getString("quietTitle", null) == title.lowercase() && System.currentTimeMillis() - p.getLong("quietAt", 0) < 6 * 3600_000L
    }

    // ---------- marking ----------

    /** Marks this moment. Null when there is no movie and nothing playing to start one from. Says what happened. */
    fun mark(context: Context): String? {
        val st = Movies.store(context)
        val m = follow(context) ?: return null
        val now = System.currentTimeMillis()
        saveLine(context, m, now)?.let { said ->
            buzz(context)
            show(context, said)
            refreshTile(context, said)
            return said
        }
        val id = Movies.newId()
        val said: String
        when (m.mode) {
            Movies.PHONE -> {
                val p = MediaNow.place(context, m.player)
                val pos = p?.posSec ?: if (m.clockKnown) MovieClock.now(m, now) else -1.0
                st.edit(m.id) { x ->
                    val withMark = x.copy(marks = x.marks + MovieMark(id, now, pos, state = if (pos >= 0) MovieMark.PLACED else MovieMark.LOST))
                    if (p != null) MovieClock.follow(withMark, true, p.playing, p.posSec, now) else withMark
                }
                said = if (pos >= 0) "Marked at ${movieTime(pos)}" else "Marked"
            }
            Movies.LISTEN -> {
                val pcm = MovieListenService.mic.snapshot()
                val wav = st.soundFile(id)
                val ok = pcm.size > Pcm.RATE && runCatching { wav.writeBytes(Pcm.wavHeader(pcm.size) + pcm); true }.getOrDefault(false)
                val fallback = if (m.clockKnown) MovieClock.at(m, now) else -1.0
                st.edit(m.id) { x ->
                    x.copy(marks = x.marks + MovieMark(id, now, if (ok) -1.0 else fallback, state = when { ok -> MovieMark.HEARING; fallback >= 0 -> MovieMark.PLACED; else -> MovieMark.LOST }))
                }
                if (ok) scope.launch { hear(context.applicationContext, m.id, id) }
                said = when { ok -> "Marked. Finding the words…"; fallback >= 0 -> "Marked at ${movieTime(fallback)}"; else -> "Marked" }
            }
            else -> {
                val pos = MovieClock.now(m, now)
                st.edit(m.id) { x -> x.copy(marks = x.marks + MovieMark(id, now, pos)) }
                said = "Marked at ${movieTime(pos)}"
            }
        }
        buzz(context)
        show(context, said)
        refreshTile(context, said)
        return said
    }

    private val hearLock = Mutex()

    /** Turns a listening mark's sound into words, then finds its place. The sound is deleted after. */
    private suspend fun hear(context: Context, movieId: String, markId: String) = hearLock.withLock {
        val st = Movies.store(context)
        val wav = st.soundFile(markId)
        val m = st.get(movieId) ?: return@withLock
        val heard = runCatching { Hearing.words(context, wav, m.label) }.getOrDefault("")
        wav.delete()
        st.editMark(movieId, markId) { it.copy(heard = heard) }
        placeHeard(context, movieId)
        show(context)
    }

    /** Finds a place for every mark that has words but no place yet, and lines the clock up from the newest one found. */
    fun placeHeard(context: Context, movieId: String) {
        val st = Movies.store(context)
        val m = st.get(movieId) ?: return
        val cues = cues(context, movieId)
        var clockFrom: Pair<Double, Long>? = null
        val marks = m.marks.map { k ->
            if (k.done || (k.state != MovieMark.HEARING && k.state != MovieMark.HEARD && k.state != MovieMark.LOST)) return@map k
            // Still being heard: its words are not in yet.
            if (k.state == MovieMark.HEARING && k.heard.isBlank() && st.soundFile(k.id).exists()) return@map k
            val found = if (k.heard.isNotBlank()) QuoteFinder.place(k.heard, cues, m.shiftSec) else null
            when {
                found != null -> { if (clockFrom == null || k.at > clockFrom!!.second) clockFrom = found to k.at; k.copy(posSec = found, state = MovieMark.PLACED) }
                m.clockKnown && m.clockSince > 0 -> k.copy(posSec = MovieClock.at(m, k.at), state = MovieMark.PLACED)
                k.heard.isNotBlank() -> k.copy(state = MovieMark.HEARD)
                else -> k.copy(state = MovieMark.LOST)
            }
        }
        st.edit(movieId) { x ->
            var y = x.copy(marks = marks)
            clockFrom?.let { (pos, at) ->
                if (y.active && y.mode != Movies.PHONE) y = y.copy(clockBase = pos + (System.currentTimeMillis() - at) / 1000.0, clockSince = System.currentTimeMillis(), clockKnown = true)
            }
            // Marks placed by an unknown clock before it was lined up: place them again now that it is known.
            if (clockFrom != null && !x.clockKnown) y = y.copy(marks = y.marks.map { k ->
                if (!k.done && k.state == MovieMark.LOST) k.copy(posSec = MovieClock.at(y, k.at), state = MovieMark.PLACED) else k
            })
            y
        }
    }

    /** Where the movie is now, in seconds, or -1 when that is not known. Asks the player itself when it is on this phone. */
    /**
     * [m] after its player [p] changed. A player that gives its place sets the clock; one that gives none
     * (many sites and casting apps) only pauses and starts it, so the clock keeps the time you set.
     */
    fun follow(m: Movie, p: MediaNow.Playing, now: Long = System.currentTimeMillis()): Movie = MovieClock.follow(m, p.givesPlace, p.playing, p.posSec, now)

    fun posNow(context: Context, m: Movie, now: Long = System.currentTimeMillis()): Double = when {
        m.mode == Movies.PHONE -> MediaNow.place(context, m.player)?.takeIf { it.givesPlace }?.posSec ?: if (m.clockKnown) MovieClock.now(m, now) else -1.0
        m.clockKnown -> MovieClock.now(m, now)
        else -> -1.0
    }

    /** True when Mark quote would save a line itself: a line was just said, and the movie's place is known. Listening still uses the ears. */
    fun knowsLine(context: Context, m: Movie, now: Long = System.currentTimeMillis()): Boolean =
        !MovieSync.usesEars(m) && m.clockKnown && QuoteFinder.lineAt(cues(context, m.id), MovieClock.now(m, now), m.shiftSec) != null

    /**
     * Saves the line you just heard as a quote, straight away. Null when it cannot tell which line that was:
     * then a mark is made, to finish later.
     */
    fun saveLine(context: Context, m: Movie, now: Long = System.currentTimeMillis()): String? {
        if (MovieSync.usesEars(m)) return null
        val cues = cues(context, m.id).takeIf { it.isNotEmpty() } ?: return null
        val pos = posNow(context, m, now).takeIf { it >= 0 } ?: return null
        val i = QuoteFinder.lineAt(cues, pos, m.shiftSec) ?: return null
        return keepLine(context, m, cues, i, now)
    }

    /** Saves subtitle line [i] as a quote: a line you tapped on the live words page. Says what happened. */
    fun saveCue(context: Context, m: Movie, i: Int, now: Long = System.currentTimeMillis()): String? {
        val cues = cues(context, m.id)
        if (i !in cues.indices) return null
        return keepLine(context, m, cues, i, now)
    }

    private fun keepLine(context: Context, m: Movie, cues: List<Cue>, i: Int, now: Long): String? {
        // Song marks stay out of the quote: "♪ I was made for lovin' you ♪" is kept as the words.
        val text = LiveWords.cleanLine(QuoteFinder.lineText(cues, i)).takeIf { it.isNotBlank() } ?: return null
        val start = cues[i].start + m.shiftSec
        if (m.quotes.any { kotlin.math.abs(it.startSec - start) < 0.01 }) return "Already saved"
        val color = (context.applicationContext as? ObsiHost)?.settings?.value?.highlightColor ?: 0
        val q = Highlight(id = Movies.newId(), startSec = start, endSec = start + cues[i].dur, text = text, color = color, createdAt = now)
        Movies.store(context).edit(m.id) { it.copy(quotes = it.quotes + q) }
        val appCtx = context.applicationContext
        scope.launch(Dispatchers.IO) { writeNote(appCtx, m.id) }
        return "Saved: " + text.take(80)
    }

    // ---------- subtitles ----------

    @Volatile private var cueCache: Pair<String, List<Cue>>? = null

    /**
     * The movie's subtitle lines, or empty when it has none, with their times run at the movie's
     * [Movie.subRate]. Kept in memory by movie, subtitles and speed, so a check every few seconds does not
     * ask the disk each time; [setSubs] is the only writer and clears it.
     */
    fun cues(context: Context, movieId: String): List<Cue> {
        val st = Movies.store(context)
        val m = st.get(movieId)
        val rate = m?.subRate?.takeIf { it > 0 } ?: 1.0
        val key = "$movieId|${m?.subs}|$rate"
        cueCache?.let { (k, c) -> if (k == key) return c }
        val f = st.subsFile(movieId)
        val raw = if (f.isFile) runCatching { Transcripts.parseSubtitles(f.readText()).cues }.getOrDefault(emptyList()) else emptyList()
        val c = if (rate == 1.0) raw else raw.map { it.copy(start = it.start * rate, dur = it.dur * rate, offs = it.offs?.map { o -> o * rate }) }
        cueCache = key to c
        return c
    }

    /** Keeps [text] as the movie's subtitles. False when it holds no subtitle lines. */
    fun setSubs(context: Context, movieId: String, text: String, label: String): Boolean {
        val cues = runCatching { Transcripts.parseSubtitles(text).cues }.getOrDefault(emptyList())
        if (cues.size < 5) return false
        val st = Movies.store(context)
        st.subsFile(movieId).writeText(text)
        cueCache = null
        st.edit(movieId) { MovieSync.fresh(it).copy(subs = label, shiftSec = 0.0, subsNote = "") }
        placeHeard(context, movieId)
        return true
    }

    fun readUri(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.openInputStream(uri)?.use { OpenSubtitles.text(it.readBytes()) }
    }.getOrNull()

    // ---------- the note ----------

    private val noteLock = Any()
    private val noteJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** What the app last wrote into the movie's note, kept beside its subtitles. */
    private fun writtenFile(context: Context, movieId: String) = File(Movies.store(context).subsFile(movieId).parentFile, "note-$movieId.json")

    private fun readWritten(f: File): MovieNoteWritten? = runCatching {
        if (f.isFile) noteJson.decodeFromString(MovieNoteWritten.serializer(), f.readText()) else null
    }.getOrNull()

    private fun keepWritten(f: File, w: MovieNoteWritten) {
        runCatching {
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(noteJson.encodeToString(MovieNoteWritten.serializer(), w))
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }
    }

    private fun readText(context: Context, f: DocumentFile): String? =
        runCatching { context.contentResolver.openInputStream(f.uri)?.use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull()

    /**
     * Writes the movie's note into the vault. Says why when it cannot. The note is merged, never written over:
     * what you wrote in Obsidian stays (see [MovieNote.merge]). The note is read again just before the write,
     * so a change Obsidian or Sync made meanwhile is merged too. One write at a time.
     */
    fun writeNote(context: Context, movieId: String): String? = synchronized(noteLock) { writeNoteNow(context, movieId) }

    private fun writeNoteNow(context: Context, movieId: String): String? {
        val host = context.applicationContext as? ObsiHost ?: return "No vault."
        val s = host.settings.value
        val st = Movies.store(context)
        val m = st.get(movieId) ?: return "That movie is gone."
        if (!VaultNotes.hasVault(s)) return "Pick your vault folder in Settings first."
        val ms = st.settings.value
        val folder = ObsiFolder.of(s, ms.noteFolder.trim().trim('/').ifBlank { "Movies" })
        val dir = VaultNotes.folder(context, s, folder, true) ?: return "Could not open the vault folder."
        val name = MovieNote.fileName(m, ms.noteName) + ".md"
        val path = "$folder/$name"
        // Named another way before (the name setting or the folder changed): the old note moves, so there is one note per movie.
        val old = m.notePath.takeIf { it.isNotBlank() && it != path }
        val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
        val watched = day.format(java.util.Date(m.startedAt))
        val today = day.format(java.util.Date())
        val record = writtenFile(context, movieId)
        return runCatching {
            var f = dir.findFile(name)?.takeIf { it.isFile }
            var base: String? = null
            var trashOld: Pair<String, String>? = null
            if (old != null) {
                val oldFolder = old.substringBeforeLast('/', "")
                val oldName = old.substringAfterLast('/')
                val oldFile = VaultNotes.folder(context, s, oldFolder, false)?.findFile(oldName)?.takeIf { it.isFile }
                if (oldFile != null) {
                    // Same folder: a rename keeps the file and everything in it.
                    if (f == null && oldFolder == folder && oldFile.renameTo(name)) f = dir.findFile(name)?.takeIf { it.isFile }
                    else {
                        // Another folder, or the rename failed: its text goes into the new note, and the old one to Obsidian's trash.
                        if (f == null) base = readText(context, oldFile) ?: error("unreadable")
                        trashOld = oldFolder to oldName
                    }
                }
            }
            val last = readWritten(record)
            var current = if (f != null) readText(context, f) ?: error("unreadable") else base
            var merged = MovieNote.merge(current, m, watched, today, last, s.contextInNote)
            val file = f ?: dir.createFile("application/octet-stream", name) ?: error("no file")
            if (f != null) {
                // Obsidian or Sync may have changed the note while this ran: read it again and merge again.
                for (attempt in 0 until 3) {
                    val again = readText(context, file) ?: error("unreadable")
                    if (again == current) break
                    current = again
                    merged = MovieNote.merge(current, m, watched, today, last, s.contextInNote)
                }
            }
            if (merged.text != current) {
                context.contentResolver.openOutputStream(file.uri, "wt")!!.use { it.write(merged.text.toByteArray(Charsets.UTF_8)) }
            }
            keepWritten(record, merged.written)
            if (m.notePath != path) st.edit(movieId) { it.copy(notePath = path) }
            // Never deleted for good: Obsidian's trash keeps it, and you can put it back.
            trashOld?.let { (fo, n) -> ObsiFolder.trash(context, s, fo, n) }
            null
        }.getOrElse { "Could not write the note." }
    }

    /**
     * Asks Reel to change its folders. Reel's own settings file is not written here: Obsidian would write
     * over it. Reel reads this note when it opens and makes the change itself.
     */
    fun writeReelSettings(context: Context, changes: Map<String, String>): String? {
        val host = context.applicationContext as? ObsiHost ?: return "No vault."
        val s = host.settings.value
        if (!VaultNotes.hasVault(s)) return "Pick your vault folder in Settings first."
        val dir = VaultNotes.folder(context, s, ObsiFolder.of(s), true) ?: return "Could not open the vault folder."
        val stamp = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US).format(java.util.Date())
        // Every ask Reel has not made yet goes in the note, so a second change does not drop the first.
        val st = Movies.store(context)
        val all = st.settings.value.reelAsk + changes.mapValues { it.value.trim().trim('/') }
        val text = ReelSettingsNote.markdown(all["filmFolder"], all["seriesFolder"], all["posterFolder"], stamp)
        return runCatching {
            val f = dir.findFile(ReelSettingsNote.NAME) ?: dir.createFile("application/octet-stream", ReelSettingsNote.NAME) ?: error("no file")
            context.contentResolver.openOutputStream(f.uri, "wt")!!.bufferedWriter().use { it.write(text) }
            st.setSettings { it.copy(reelAsk = all) }
            null
        }.getOrElse { "Could not write the note for Reel." }
    }

    // ---------- what other apps play ----------

    /** Another app started, paused or stopped playing. Offer Mark quote for a movie; end a movie whose player is gone. */
    fun playersChanged(context: Context) {
        val st = Movies.store(context)
        val active = st.active
        if (active != null && active.mode == Movies.PHONE) {
            if (!MediaNow.alive(context, active.player)) end(context, active.id) else {
                MediaNow.place(context, active.player)?.let { p -> st.edit(active.id) { follow(it, p) } }
                show(context)
            }
        } else if (active != null && active.player.isNotBlank()) {
            // On a TV with the phone casting or playing it: pause and play follow the player. Its place does too, when it gives one.
            MediaNow.place(context, active.player)?.let { p -> st.edit(active.id) { follow(it, p) }; show(context) }
        }
        val now = st.active
        // The Obsi apps have their own highlighting, and their long podcasts are not movies.
        val playing = if (now == null && st.settings.value.suggest) MediaNow.movie(context)?.takeIf {
            !it.pkg.startsWith("app.obsi") && it.pkg != "app.marginalia" && !isQuiet(context, MovieTitle.clean(it.title.ifBlank { it.appName }).first)
        } else null
        if (playing == null) cancel(context, ASK_ID) else ask(context, playing)
    }

    // ---------- notifications ----------

    private fun channel(context: Context): NotificationManager {
        val nm = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Movie quotes", NotificationManager.IMPORTANCE_LOW).apply {
                description = "The Mark quote button and the line being said while you watch a movie."
                setShowBadge(false)
            })
            // The old channel made the phone treat every new line as news. A channel's importance cannot change, so it goes.
            runCatching { nm.deleteNotificationChannel(OLD_CHANNEL) }
        }
        return nm
    }

    private fun action(context: Context, what: String, code: Int): PendingIntent =
        PendingIntent.getBroadcast(context, code, Intent(context, MovieActions::class.java).setAction(what), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** Opens the app on a movie, or on the start sheet for [Movies.NEW]. */
    fun openIntent(context: Context, movieId: String): PendingIntent {
        val i = context.packageManager.getLaunchIntentForPackage(context.packageName)!!
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(Movies.EXTRA_MOVIE, movieId)
        return PendingIntent.getActivity(context, movieId.hashCode(), i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    fun notification(context: Context, m: Movie, said: String? = null, line: String? = null): Notification {
        channel(context)
        val open = m.open.size
        val text = said ?: line?.let { "\u201C$it\u201D" } ?: when {
            m.mode == Movies.LISTEN && m.subs.isBlank() -> "Listening. Tap Mark quote when you hear a line."
            m.mode == Movies.LISTEN && !m.clockKnown -> "Listening for a moment to find the place in the movie."
            m.mode == Movies.CLOCK && m.clockSince == 0L -> "Clock paused at ${movieTime(m.clockBase)}"
            open > 0 -> if (open == 1) "1 mark" else "$open marks"
            else -> "Tap Mark quote when you hear a line."
        }
        val b = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.obsi_ic_quote)
            .setColor(ObsiNotify.accent(context))
            .setContentTitle(m.label)
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openIntent(context, m.id))
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .addAction(0, if (knowsLine(context, m)) "Save line" else "Mark quote", action(context, MARK, 1))
        if (m.mode != Movies.PHONE) {
            if (m.clockSince > 0) b.addAction(0, "Pause", action(context, PAUSE, 2)) else b.addAction(0, "Play", action(context, RESUME, 3))
        }
        b.addAction(0, "End", action(context, END, 4))
        return b.build()
    }

    /** Puts the movie's notification up, or takes it down when no movie is on. */
    fun show(context: Context, said: String? = null) {
        val m = Movies.store(context).active
        if (m == null) { cancel(context, NOTE_ID); shownFor = null; return }
        // A movie just started: the player watcher must be up to follow its pauses and jumps.
        if (shownFor != m.id) { shownFor = m.id; MediaNow.wake(context) }
        // Listening on a TV: the service looks again when the movie plays, pauses or gets subtitles.
        val listenKey = if (m.mode == Movies.LISTEN) "${m.id}|${m.clockSince > 0}|${m.subs}" else null
        if (listenKey != null && listenKey != pokedFor) MovieListenService.poke()
        pokedFor = listenKey
        if (!canNotify(context)) return
        if (said != null) { saidText = said; saidUntil = System.currentTimeMillis() + SAID_MS }
        val now = System.currentTimeMillis()
        val keep = saidText.takeIf { now < saidUntil }
        val line = if (keep == null) lineNow(context, m, now) else null
        shownLine = line
        shownSave = knowsLine(context, m, now)
        runCatching { channel(context).notify(NOTE_ID, notification(context, m, keep, line)) }
        keepLine(context.applicationContext, m)
    }

    // What you did shows for a few seconds; then the line being said comes back.
    private const val SAID_MS = 4000L
    @Volatile private var saidText: String? = null
    @Volatile private var saidUntil = 0L
    @Volatile private var shownLine: String? = null
    @Volatile private var shownSave = false
    @Volatile private var shownFor: String? = null
    @Volatile private var pokedFor: String? = null
    private var ticker: Job? = null

    /** The line being said now, or null in quiet parts and when it is not known. */
    private fun lineNow(context: Context, m: Movie, now: Long): String? {
        if (MovieSync.usesEars(m) || !m.clockKnown) return null
        val cues = cues(context, m.id).takeIf { it.isNotEmpty() } ?: return null
        val pos = MovieClock.now(m, now)
        val i = cues.indexOfLast { it.start + m.shiftSec <= pos }.takeIf { it >= 0 } ?: return null
        return if (pos <= cues[i].start + m.shiftSec + cues[i].dur + 1.0) QuoteFinder.lineText(cues, i) else null
    }

    /**
     * Seconds from movie time [pos] until the notification's line or button could change: the next start or
     * end of a line near now, with the margins [lineNow] and [QuoteFinder.lineAt] use. At most 30.
     */
    internal fun nextChange(cues: List<Cue>, pos: Double, shift: Double): Double {
        var best = 30.0
        var lo = 0; var hi = cues.lastIndex; var i = -1
        while (lo <= hi) { val mid = (lo + hi) ushr 1; if (cues[mid].start + shift <= pos) { i = mid; lo = mid + 1 } else hi = mid - 1 }
        for (k in (i - 1).coerceAtLeast(0)..(i + 2).coerceAtMost(cues.lastIndex)) {
            val a = cues[k].start + shift
            val e = a + cues[k].dur
            for (b in doubleArrayOf(a, a + QuoteFinder.LATE, e, e + 1.0, e + QuoteFinder.GAP)) if (b > pos + 0.01 && b - pos < best) best = b - pos
        }
        return best
    }

    /**
     * While a movie with words plays, keeps the notification on the line being said. It wakes only when a
     * line starts or ends, not every second, and not at all while the screen is off: nobody sees it then.
     * Turning the screen on shows the line now once. Paused, it stops; playing again shows the line and
     * starts it again.
     */
    private fun keepLine(appCtx: Context, m: Movie) {
        if (ticker?.isActive == true || MovieSync.usesEars(m) || m.subs.isBlank()) return
        if (m.clockSince == 0L && saidText == null) return
        val screen = Screen.watch(appCtx)
        ticker = scope.launch {
            while (isActive) {
                val cur = Movies.store(appCtx).active ?: break
                if (cur.subs.isBlank() || MovieSync.usesEars(cur)) break
                val running = cur.clockSince > 0
                if (!running && saidText == null) break
                if (!screen.value) {
                    screen.first { it }
                    saidText = null
                    show(appCtx)
                    continue
                }
                val now = System.currentTimeMillis()
                val wait = when {
                    saidText != null && now < saidUntil -> saidUntil - now
                    running && cur.clockKnown -> (nextChange(cues(appCtx, cur.id), MovieClock.now(cur, now), cur.shiftSec) * 1000).toLong() + 30
                    running -> 30_000L
                    else -> 0L
                }
                delay(wait.coerceIn(150L, 30_000L))
                val after = Movies.store(appCtx).active ?: break
                val t = System.currentTimeMillis()
                val due = saidText != null && t >= saidUntil
                if (due) saidText = null
                if (due || (t >= saidUntil && (lineNow(appCtx, after, t) != shownLine || knowsLine(appCtx, after, t) != shownSave))) show(appCtx)
            }
        }
    }

    /** Whether the screen is on, told by the phone when it changes. Watched once for the life of the app. */
    private object Screen {
        private val on = MutableStateFlow(true)
        @Volatile private var watching = false
        private val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) { on.value = intent.action != Intent.ACTION_SCREEN_OFF }
        }

        fun watch(appCtx: Context): MutableStateFlow<Boolean> {
            if (!watching) synchronized(this) {
                if (!watching) {
                    watching = true
                    on.value = appCtx.getSystemService(PowerManager::class.java)?.isInteractive ?: true
                    val f = IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(Intent.ACTION_SCREEN_OFF) }
                    runCatching { ContextCompat.registerReceiver(appCtx, receiver, f, ContextCompat.RECEIVER_NOT_EXPORTED) }
                        .onFailure { watching = false }
                }
            }
            return on
        }
    }

    private fun ask(context: Context, p: MediaNow.Playing) {
        if (!canNotify(context)) return
        val (t, _) = MovieTitle.clean(p.title.ifBlank { p.appName })
        // A web player often shows the website's name, not the movie's. Then say what plays, and ask which movie.
        val site = MovieTitle.isSite(p.title, p.appName)
        val n = NotificationCompat.Builder(context, CHANNEL.also { channel(context) })
            .setSmallIcon(R.drawable.obsi_ic_quote)
            .setColor(ObsiNotify.accent(context))
            .setContentTitle(if (site) "A movie is playing in ${p.appName}" else t)
            .setContentText(if (site) "Tap to pick the movie and follow its words." else "Playing in ${p.appName}. Tap to follow the words.")
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openIntent(context, Movies.FOLLOW))
            .setDeleteIntent(PendingIntent.getBroadcast(context, 6, Intent(context, MovieActions::class.java).setAction(DISMISS).putExtra("title", t), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .addAction(0, "Mark quote", action(context, MARK, 5))
            .build()
        runCatching { channel(context).notify(ASK_ID, n) }
    }

    private fun canNotify(context: Context) = Build.VERSION.SDK_INT < 33 ||
        context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun cancel(context: Context, id: Int) = runCatching { context.getSystemService(NotificationManager::class.java).cancel(id) }

    private fun buzz(context: Context) = runCatching {
        val v = context.getSystemService(Vibrator::class.java) ?: return@runCatching
        if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createOneShot(40, VibrationEffect.DEFAULT_AMPLITUDE))
    }

    // ---------- the tile ----------

    @Volatile internal var tileSaid: String? = null

    fun refreshTile(context: Context, said: String? = null) {
        tileSaid = said
        runCatching { TileService.requestListeningState(context, ComponentName(context, MarkTile::class.java)) }
    }
}

/** The buttons on the movie notification. */
class MovieActions : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = Movies.store(context).active?.id
        when (intent.action) {
            MovieMarker.MARK -> if (MovieMarker.mark(context) == null) {
                android.widget.Toast.makeText(context, "Nothing is playing.", android.widget.Toast.LENGTH_SHORT).show()
            }
            MovieMarker.PAUSE -> id?.let { MovieMarker.pause(context, it) }
            MovieMarker.RESUME -> id?.let { MovieMarker.resume(context, it) }
            MovieMarker.END -> id?.let { MovieMarker.end(context, it) }
            MovieMarker.DISMISS -> intent.getStringExtra("title")?.let { MovieMarker.quiet(context, it) }
        }
    }
}

/** Mark quote in Quick Settings. With no movie on and nothing playing, it opens the app to start one. */
class MarkTile : TileService() {
    override fun onStartListening() {
        val t = qsTile ?: return
        val m = Movies.store(this).active
        t.state = if (m != null) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.label = "Mark quote"
        if (Build.VERSION.SDK_INT >= 29) t.subtitle = MovieMarker.tileSaid ?: m?.title ?: ""
        t.updateTile()
    }

    override fun onClick() {
        if (MovieMarker.mark(this) != null) { onStartListening(); return }
        val pi = MovieMarker.openIntent(this, Movies.NEW)
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(pi)
        else @Suppress("DEPRECATION") startActivityAndCollapse(
            packageManager.getLaunchIntentForPackage(packageName)!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(Movies.EXTRA_MOVIE, Movies.NEW),
        )
    }
}
