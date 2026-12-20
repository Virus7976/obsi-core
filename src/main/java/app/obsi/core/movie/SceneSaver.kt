package app.obsi.core.movie

import app.obsi.core.obsidian.GitSync
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.MediaMetadataRetriever
import android.media.session.MediaController
import android.net.Uri
import android.os.Build
import android.util.Log
import app.obsi.core.ObsiHost
import app.obsi.core.data.AppSettings
import app.obsi.core.obsidian.ObsiFolder
import app.obsi.core.obsidian.VaultNotes
import app.obsi.core.ui.PrivateMovies
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Save scene: keeps a small picture of the moment you are watching in the movie's note, with the line said
 * then as its quote (see [Scenes] for where the picture comes from, best first).
 *
 * The picture is a WebP, at most 1280 px on its longest side and about 200 KB (the vault is a git repo), kept
 * in two places: on the phone (the Scenes grid, and a note written later) and in the vault, next to the movie
 * notes in "Attachments" (Obsi/ObsiTube/Movies/Attachments). A private movie's scene stays on the phone only,
 * as nothing new goes to a private movie's note. The quote is a highlight like any other, so NoteKeeper writes
 * the note, and the picture sits under the quote in the shared highlight shape, before your note and context.
 *
 * A tap goes through [SceneActivity] wherever it was made (live words page, movie page, notification): only an
 * activity may ask Android for the screen grab. It finds the moment at once ([begin]), so a slow grab still
 * keeps the frame and the line of the moment you tapped.
 */
object SceneSaver {
    private const val TAG = "ObsiScene"
    const val EXTRA_QUOTE = "app.obsi.scene.QUOTE"
    const val EXTRA_FROM_APP = "app.obsi.scene.FROM_APP"

    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** The moment a tap asked for: the movie, its place, the line said then, and the sources to try. */
    class Moment(
        val token: String, val movieId: String, val posSec: Double, val at: Long, val line: Scenes.Line?,
        val made: Set<String>, val uri: String?, val plan: List<Scenes.Source>, val quote: Boolean,
    )

    /** A scene just saved: what the live page shows, with Undo. */
    class Saved(val movieId: String, val attached: Scenes.Attached, val path: String, val said: String)

    private val _events = MutableSharedFlow<Saved>(extraBufferCapacity = 4)
    /** Each scene saved, for the screen that is open to say so with Undo. */
    val events: SharedFlow<Saved> = _events

    /** Moments waiting on Android's question about the screen grab, by token. */
    private val pending = ConcurrentHashMap<String, Moment>()
    internal fun moment(token: String): Moment? = pending[token]

    // ---------- starting ----------

    /** Saves the scene now: [quote] also saves the line, like Mark quote (Hold Mark quote = Quote and scene). */
    fun start(context: Context, quote: Boolean) {
        val activity = context.activity()
        val i = Intent(context, SceneActivity::class.java).putExtra(EXTRA_QUOTE, quote).putExtra(EXTRA_FROM_APP, activity != null)
        if (activity == null) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { (activity ?: context).startActivity(i) }
    }

    private tailrec fun Context.activity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.activity()
        else -> null
    }

    @Volatile private var known: Boolean? = null
    /** True when this app has the Save scene screen (ObsiTube declares it). */
    fun available(context: Context): Boolean = known ?: runCatching {
        context.packageManager.queryIntentActivities(Intent(context, SceneActivity::class.java), 0).isNotEmpty()
    }.getOrDefault(false).also { known = it }

    /**
     * True when a real frame of [m] can be had now: its player gives a link to the movie (and its place is
     * known), or it plays on this phone's screen. Save scene (and Quote and scene) is offered only then: a
     * movie cast to a TV that gives no link, or one heard by the mic, has no Save scene at all.
     */
    fun possible(context: Context, m: Movie?): Boolean {
        if (m == null || !m.active || !available(context)) return false
        val p = probe(context.applicationContext, m, log = false)
        return Scenes.plan(p.uri != null && MovieMarker.posNow(context, m) >= 0, p.onThisPhone).isNotEmpty()
    }

    /**
     * The moment of a tap: the movie, its place, the line said then. [quote]: Mark quote first, so the line is
     * saved even when no picture can be had. Null when no movie is on.
     */
    fun begin(context: Context, quote: Boolean): Moment? {
        val app = context.applicationContext
        val st = Movies.store(app)
        val m0 = st.active ?: return null
        val before = (st.get(m0.id) ?: m0).quotes.map { it.id }.toSet()
        if (quote) MovieMarker.mark(app)
        val m = st.get(m0.id) ?: m0
        val made = m.quotes.map { it.id }.toSet() - before
        val now = System.currentTimeMillis()
        val pos = MovieMarker.posNow(app, m, now)
        val p = probe(app, m)
        val plan = Scenes.plan(p.uri != null && pos >= 0, p.onThisPhone)
        Log.i(TAG, "moment at ${if (pos >= 0) movieTime(pos) else "?"} plan=$plan")
        val mo = Moment(Movies.newId(), m.id, pos, now, lineAt(app, m, pos), made, p.uri, plan, quote)
        pending[mo.token] = mo
        return mo
    }

    /** What a try came to: saved (or nothing could be had), or the screen grab is next and needs Android's yes. */
    class Try(val said: String, val needScreen: Boolean = false)

    /** Reads the exact frame from the movie's link when it has one; else the screen grab is next. */
    suspend fun quiet(context: Context, mo: Moment): Try {
        for (src in mo.plan) when (src) {
            Scenes.Source.FRAME -> frame(context, mo.uri ?: continue, mo.posSec)?.let { return Try(keep(context, mo, it)) }
            Scenes.Source.SCREEN -> return Try("", needScreen = true)
        }
        pending.remove(mo.token)
        return Try(nothing(mo))
    }

    /** After the screen grab: keeps [grabbed]. With none (no yes, or all black), nothing is kept. */
    suspend fun afterScreen(context: Context, token: String, grabbed: Bitmap?): String {
        val mo = pending[token] ?: return "Not saved."
        if (grabbed != null) return keep(context, mo, grabbed)
        pending.remove(token)
        return nothing(mo)
    }

    /** Forgets a moment you cancelled. */
    fun drop(token: String) { pending.remove(token) }

    private fun nothing(mo: Moment) = if (mo.made.isNotEmpty()) "Quote saved. The frame could not be grabbed." else "The frame could not be grabbed."

    // ---------- where the picture comes from ----------

    /** What the movie's player tells: a link to the movie, and whether it plays here or is cast. */
    class Probe(val uri: String?, val onThisPhone: Boolean)

    /**
     * Reads the movie's player as the lock screen sees it. Players seldom give a link to what they play; when one
     * does (MediaMetadata's MEDIA_URI, its description's media link, or a link in its extras), that is the frame
     * source. The log says which names a player gives, never their values, so a phone check can see what Web
     * Video Caster and others really tell (logcat tag ObsiScene).
     */
    fun probe(context: Context, m: Movie, log: Boolean = true): Probe {
        if (m.mode != Movies.PHONE) return Probe(null, false)
        // No player session to read (it closed, or no Notification access): no frame can be promised.
        val c = MediaNow.controller(context, m.player) ?: return Probe(null, false)
        val remote = runCatching { c.playbackInfo?.playbackType == MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE }.getOrDefault(false)
        val told = ArrayList<Pair<String, String>>()
        runCatching {
            c.metadata?.let { md ->
                md.description?.mediaUri?.let { told += "description.mediaUri" to it.toString() }
                md.getString(MediaMetadata.METADATA_KEY_MEDIA_URI)?.let { told += MediaMetadata.METADATA_KEY_MEDIA_URI to it }
                for (k in md.keySet()) runCatching { md.getString(k) }.getOrNull()?.let { told += k to it }
            }
        }
        for (b in listOf({ c.extras }, { c.playbackState?.extras })) runCatching {
            val bundle = b() ?: return@runCatching
            for (k in bundle.keySet()) (runCatching { @Suppress("DEPRECATION") bundle.get(k) }.getOrNull() as? String)?.let { told += k to it }
        }
        val uri = Scenes.pickUri(told)
        if (log) Log.i(TAG, "player ${m.player} remote=$remote tells " + told.joinToString { (k, v) -> k + "=" + v.substringBefore(':', "text").take(8) } + " -> " + (uri?.substringBefore(':') ?: "no link"))
        return Probe(uri, Scenes.onThisPhone(m.mode, remote))
    }

    /** The exact frame at [posSec] from the movie's own file or stream. Null when it cannot be read in 9 seconds. */
    suspend fun frame(context: Context, uri: String, posSec: Double): Bitmap? {
        if (posSec < 0) return null
        val work = scope.async(Dispatchers.IO) {
            val r = MediaMetadataRetriever()
            try {
                if (uri.startsWith("http", ignoreCase = true)) r.setDataSource(uri, mapOf("User-Agent" to "Mozilla/5.0"))
                else r.setDataSource(context.applicationContext, Uri.parse(uri))
                val us = (posSec * 1_000_000).toLong()
                if (Build.VERSION.SDK_INT >= 27) r.getScaledFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST, Scenes.MAX_EDGE, Scenes.MAX_EDGE)
                else r.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST)
            } catch (e: Exception) {
                Log.i(TAG, "frame: ${e.javaClass.simpleName}")
                null
            } finally {
                runCatching { r.release() }
            }
        }
        // The reader cannot be stopped: past the wait it is left to finish by itself, and its picture is not used.
        return withTimeoutOrNull(9_000) { work.await() }
    }

    /** The line said at [pos], the way Mark quote finds it. Null in a quiet part, or with no subtitles. */
    private fun lineAt(context: Context, m: Movie, pos: Double): Scenes.Line? {
        if (pos < 0 || MovieSync.usesEars(m)) return null
        val cues = MovieMarker.cues(context, m.id).takeIf { it.isNotEmpty() } ?: return null
        val i = QuoteFinder.lineAt(cues, pos, m.shiftSec) ?: return null
        val text = LiveWords.cleanLine(QuoteFinder.lineText(cues, i)).takeIf { it.isNotBlank() } ?: return null
        val start = cues[i].start + m.shiftSec
        return Scenes.Line(text, start, start + cues[i].dur)
    }

    // ---------- keeping it ----------

    /** Where scenes are kept on the phone. */
    private fun localDir(context: Context) = File(context.applicationContext.filesDir, "movies/scenes").apply { mkdirs() }

    /** The phone's copy of the scene at [path] (its place in the vault). */
    fun localFile(context: Context, path: String) = File(localDir(context), path.substringAfterLast('/'))

    /** The vault folder scenes go in: "Attachments" in the movie notes' folder. */
    fun folder(s: AppSettings, ms: MovieSettings): String = MovieNotes.folder(s, ms) + "/Attachments"

    /** The picture as a small WebP: lower quality first, then smaller, until it is about 200 KB at most. */
    internal fun webp(bmp: Bitmap): ByteArray {
        @Suppress("DEPRECATION")
        val format = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
        var best: ByteArray? = null
        for (step in Scenes.steps) {
            val (w, h) = Scenes.fit(bmp.width, bmp.height, step.edge)
            val b = if (w == bmp.width && h == bmp.height) bmp else Bitmap.createScaledBitmap(bmp, w, h, true)
            val bytes = ByteArrayOutputStream().also { b.compress(format, step.quality, it) }.toByteArray()
            if (b !== bmp) b.recycle()
            if (bytes.size <= Scenes.TARGET_BYTES) return bytes
            if (best == null || bytes.size < best.size) best = bytes
        }
        return best ?: ByteArray(0)
    }

    private fun isPrivate(context: Context, movieId: String): Boolean =
        MovieNote.watchesOf(Movies.store(context).movies.value, movieId).any { PrivateMovies.isPrivate(it) }

    /** Keeps [bmp] as the scene of [mo]: the file on the phone and in the vault, the quote, the news. Says what happened. */
    private suspend fun keep(context: Context, mo: Moment, bmp: Bitmap): String = withContext(Dispatchers.IO) {
        pending.remove(mo.token)
        val app = context.applicationContext
        val host = app as? ObsiHost ?: return@withContext "Not saved."
        val st = Movies.store(app)
        val m = st.get(mo.movieId) ?: return@withContext "Not saved."
        val s = host.settings.value
        val bytes = webp(bmp)
        if (bytes.isEmpty()) return@withContext "Not saved."
        val folder = folder(s, st.settings.value)
        val vaultDir = if (!isPrivate(app, m.id) && VaultNotes.hasVault(s)) runCatching { VaultNotes.folder(app, s, folder, true) }.getOrNull() else null
        val names = runCatching { vaultDir?.listFiles()?.mapNotNull { it.name }?.toHashSet() }.getOrNull() ?: emptySet<String>()
        val dir = localDir(app)
        val name = Scenes.freeName(Scenes.fileName(m.title, m.year, mo.posSec)) { it in names || File(dir, it).exists() }
        if (runCatching { File(dir, name).writeBytes(bytes) }.isFailure) return@withContext "Not saved: the phone is full."
        // A vault that cannot be written now gets it when the note is next written (see toVault).
        vaultDir?.let { d -> runCatching { d.createFile("application/octet-stream", name)?.let { f -> app.contentResolver.openOutputStream(f.uri, "w")!!.use { it.write(bytes) } } } }
        GitSync.wrote(app)
        val path = "$folder/$name"
        val color = s.highlightColor
        var attached: Scenes.Attached? = null
        // NoteKeeper sees the quote change and writes the note, as for any highlight.
        st.edit(m.id) { x -> Scenes.attach(x.quotes, mo.line, mo.posSec, path, color, System.currentTimeMillis(), Movies.newId(), mo.made).also { attached = it }.let { x.copy(quotes = it.quotes) } }
        val a = attached ?: return@withContext "Not saved."
        val at = if (mo.posSec >= 0) " at " + movieTime(mo.posSec) else ""
        val said = if (mo.quote && mo.line != null) "Quote and scene saved$at" else "Scene saved$at"
        _events.tryEmit(Saved(m.id, a, path, said))
        MovieMarker.show(app, said)
        said
    }

    /** Takes back a scene just saved: the quote as it was, the picture gone from the phone and the vault. */
    fun undo(context: Context, saved: Saved) {
        val app = context.applicationContext
        Movies.store(app).edit(saved.movieId) { x -> x.copy(quotes = Scenes.undo(x.quotes, saved.attached)) }
        scope.launch(Dispatchers.IO) { deleteFiles(app, saved.path, trash = false) }
    }

    /** Removes a saved scene: the picture leaves the quote (a picture alone leaves with it) and goes to the vault's trash. */
    fun remove(context: Context, movieId: String, quoteId: String, path: String) {
        val app = context.applicationContext
        val st = Movies.store(app)
        for (w in MovieNote.watchesOf(st.movies.value, movieId)) {
            if (w.quotes.any { it.id == quoteId }) st.edit(w.id) { x -> x.copy(quotes = Scenes.removePicture(x.quotes, quoteId, path)) }
        }
        scope.launch(Dispatchers.IO) { deleteFiles(app, path, trash = true) }
    }

    private fun deleteFiles(app: Context, path: String, trash: Boolean) {
        val stillUsed = Movies.store(app).movies.value.any { m -> m.quotes.any { path in it.pictures } }
        if (stillUsed) return
        localFile(app, path).delete()
        val s = (app as? ObsiHost)?.settings?.value ?: return
        val folder = path.substringBeforeLast('/', "")
        val name = path.substringAfterLast('/')
        runCatching {
            // Just made and taken back: it can go. Kept a while: it goes to Obsidian's trash, where it can be brought back.
            if (trash) ObsiFolder.trash(app, s, folder, name)
            else VaultNotes.folder(app, s, folder, false)?.findFile(name)?.delete()
        }
    }

    /** Sends a saved scene to another app. */
    fun share(context: Context, path: String, title: String) {
        val app = context.applicationContext
        val src = localFile(app, path).takeIf { it.isFile } ?: return
        runCatching {
            val out = File(File(app.cacheDir, "pictures").apply { mkdirs() }, src.name)
            src.copyTo(out, overwrite = true)
            val uri = androidx.core.content.FileProvider.getUriForFile(app, "${app.packageName}.pictures", out)
            val send = Intent(Intent.ACTION_SEND).setType("image/webp").putExtra(Intent.EXTRA_STREAM, uri)
                .putExtra(Intent.EXTRA_SUBJECT, title).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            context.startActivity(Intent.createChooser(send, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    /**
     * Puts the film's scenes into the vault when they are not there yet: saved with no vault, offline, or while
     * the vault could not be reached. Called before the film's note is written, so the note never shows a picture
     * the vault lacks. Never writes over a file.
     */
    fun toVault(context: Context, s: AppSettings, watches: List<Movie>) {
        val paths = watches.flatMap { w -> w.quotes.flatMap { it.pictures } }.filter { it.endsWith(".webp") }.distinct()
        if (paths.isEmpty() || !VaultNotes.hasVault(s)) return
        val app = context.applicationContext
        for ((folder, ps) in paths.groupBy { it.substringBeforeLast('/', "") }) {
            val local = ps.map { localFile(app, it) }.filter { it.isFile }
            if (local.isEmpty()) continue
            val dir = VaultNotes.folder(app, s, folder, true) ?: continue
            val have = dir.listFiles().mapNotNull { it.name }.toHashSet()
            for (f in local) if (f.name !in have) runCatching {
                dir.createFile("application/octet-stream", f.name)?.let { out -> app.contentResolver.openOutputStream(out.uri, "w")!!.use { o -> f.inputStream().use { it.copyTo(o) } } }
                GitSync.wrote(app)
            }
        }
    }
}
