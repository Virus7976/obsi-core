package app.obsi.core.quick

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import app.obsi.core.ObsiHost
import app.obsi.core.obsidian.GitSync
import app.obsi.core.time.DailyFiles
import app.obsi.core.time.DailyNote
import app.obsi.core.time.PlainFormatter
import app.obsi.core.time.SafTimeIo
import app.obsi.core.time.StoreEnv
import app.obsi.core.time.TimeDates
import app.obsi.core.time.TimeStore
import app.obsi.core.ui.Onboarding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.time.Instant
import java.time.ZoneId

/**
 * Quick note: a line added to today's daily note, from any Obsi app (the app icon's menu, the reader's ⋮) and
 * from ObsiTime's home screen widget and Share.
 *
 * The note goes where Obsidian puts daily notes (Daily notes or Periodic Notes settings, and ObsiTime's own
 * daily note settings when it has any), made from the daily note template when today has none yet. It is added
 * under the Quick note heading of Settings › Obsidian ([QuickNoteText]); nothing else in the note changes, and
 * the write goes through the same safe vault writer as ObsiTime, which asks GitSync to sync afterwards.
 *
 * A note is kept on the phone first ([FILE]) and written from there, so it is never lost: not with no vault
 * linked, not when the vault cannot be reached, not when the app closes half way. Kept notes are written the
 * next time a note is saved or the app starts, into the daily note of the day they were written.
 */
object QuickNote {
    /** Open the sheet with speech input started. Only the app's own widget and menu set it. */
    const val EXTRA_SPEAK = "app.obsi.core.quick.SPEAK"

    private const val FILE = "quick-notes-waiting.json"
    /** Guards the kept-notes file; held only for a quick read or write, never across the vault. */
    private val lock = Any()
    /** One flush at a time. */
    private val flushing = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true }

    /** One note waiting to be written: its words and when it was written (ms). */
    @Serializable
    data class Waiting(val text: String, val at: Long)

    /** What one try to write the waiting notes did. [why] says why some still wait. */
    data class Flushed(val written: Int, val left: Int, val why: String?)

    const val ADDED = "Added to today's note"
    const val NO_VAULT = "Kept on the phone. It goes into your daily note once a vault is linked in Settings."
    const val NOT_REACHED = "Kept on the phone. The vault could not be reached, so it is tried again next time."

    /** Opens the Quick note sheet over whatever is on screen. */
    fun open(context: Context, speak: Boolean = false) {
        val i = Intent(context, QuickNoteActivity::class.java).putExtra(EXTRA_SPEAK, speak)
        if (context !is Activity) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(i) }
    }

    /**
     * Today's daily note, where Obsidian keeps it, made from the daily note template when today has none yet. The
     * path in the vault, without ".md". Null with no vault linked, or when it cannot be reached. Off the main thread.
     */
    fun todayPath(context: Context): String? {
        val c = context.applicationContext
        val s = (c as? ObsiHost)?.settings?.value ?: return null
        val tree = s.vaultFolders[Onboarding.linkedVault(s)]?.let { runCatching { Uri.parse(it) }.getOrNull() } ?: return null
        // With the flush's lock: a Quick note written at the same moment would make today's note too, and two
        // makes at once leave a second copy beside it.
        return synchronized(flushing) {
            runCatching {
                val store = store(SafTimeIo(c) { tree })
                val date = TimeDates.ymd(java.time.LocalDate.now())
                runCatching { GitSync.beforeWrite(c) }
                if (store.makeDaily(date)) runCatching { GitSync.wrote(c) }
                store.dailyPathFor(date).removeSuffix(".md")
            }.getOrNull()
        }
    }

    /** Notes kept on the phone, oldest first. */
    fun waiting(context: Context): List<Waiting> = synchronized(lock) { read(context.applicationContext) }

    /**
     * Saves [text]: kept on the phone at once (so closing the sheet never loses it), then written to the daily
     * note in the background. A short message says where it went.
     */
    fun save(context: Context, text: String, at: Long = System.currentTimeMillis()) {
        val c = context.applicationContext
        val t = text.trim()
        if (t.isEmpty()) return
        synchronized(lock) { write(c, read(c) + Waiting(t, at)) }
        scope.launch {
            val r = flush(c)
            say(c, when {
                r.left == 0 -> ADDED
                r.why == NO_VAULT -> NO_VAULT
                else -> NOT_REACHED
            })
        }
    }

    /** Writes kept notes, when there are any, off the main thread. Called when an app starts. */
    fun start(context: Context) {
        val c = context.applicationContext
        scope.launch { if (waiting(c).isNotEmpty()) flush(c) }
    }

    /**
     * Writes every kept note into its day's daily note, oldest first. Each one written is taken off the list
     * right away; the rest stay for next time. Never throws. Call it off the main thread.
     */
    fun flush(context: Context): Flushed = synchronized(flushing) { flushNow(context.applicationContext) }

    private fun flushNow(c: Context): Flushed {
        val items = waiting(c)
        if (items.isEmpty()) return Flushed(0, 0, null)
        val s = (c as? ObsiHost)?.settings?.value ?: return Flushed(0, items.size, NO_VAULT)
        val tree = s.vaultFolders[Onboarding.linkedVault(s)]?.let { runCatching { Uri.parse(it) }.getOrNull() }
            ?: return Flushed(0, items.size, NO_VAULT)
        val io = SafTimeIo(c) { tree }
        val store = try { store(io) } catch (e: Exception) { return Flushed(0, items.size, e.message ?: NOT_REACHED) }
        // After a long gap with no sync, GitSync pulls first, so this write lands on the computer's latest note
        // instead of making a git conflict in it.
        runCatching { GitSync.beforeWrite(c) }
        var written = 0
        var why: String? = null
        for (w in items) {
            // One note that cannot go in (its day's note is not plain text, say) does not hold up the others.
            try {
                writeOne(store, io, w, s.quickNoteHeading, s.quickNoteTime)
            } catch (e: Exception) {
                why = e.message ?: NOT_REACHED
                continue
            }
            written++
            // Taken off a fresh read, so a note saved while this one was being written stays on the list.
            synchronized(lock) { val now = read(c).toMutableList(); now.remove(w); write(c, now) }
        }
        if (written > 0) runCatching { GitSync.wrote(c) }
        return Flushed(written, waiting(c).size, why)
    }

    private fun writeOne(store: TimeStore, io: SafTimeIo, w: Waiting, heading: String, time: Boolean) {
        val d = Instant.ofEpochMilli(w.at).atZone(ZoneId.systemDefault()).toLocalDateTime()
        val date = TimeDates.ymd(d)
        val line = QuickNoteText.line(w.text, if (time) QuickNoteText.hhmm(d.hour, d.minute) else null)
        if (line.isEmpty()) return
        store.makeDaily(date)
        val path = store.dailyPathFor(date)
        // A git conflict in the time lines is merged first, so this write does not keep its markers.
        runCatching { store.resolveFile(path) }
        io.process(path) { QuickNoteText.add(it, line, heading) }
    }

    /** The daily note settings of the vault, read the way ObsiTime reads them. */
    private fun store(io: SafTimeIo): TimeStore {
        fun r(p: String) = runCatching { io.read(p) }.getOrNull()
        val daily = DailyNote.dailyConfig(DailyFiles(r(DailyNote.DAILY_NOTES_JSON), r(DailyNote.PERIODIC_NOTES_JSON), r(DailyNote.COMMUNITY_PLUGINS_JSON)))
        val formats = r(".obsidian/templates.json")?.let { t ->
            runCatching {
                val o = Json.parseToJsonElement(t).jsonObject
                (o["dateFormat"]?.jsonPrimitive?.contentOrNull.orEmpty()) to (o["timeFormat"]?.jsonPrimitive?.contentOrNull.orEmpty())
            }.getOrNull()
        } ?: ("" to "")
        val store = TimeStore(StoreEnv(io = io, fmt = PlainFormatter, device = { "phone" }, daily = { daily }, templateFormats = { formats }, zone = ZoneId.systemDefault().id))
        // ObsiTime's own daily note settings (folder, name, template), when it has a settings file in the vault.
        runCatching { store.loadShared() }
        return store
    }

    private fun file(c: Context) = File(c.filesDir, FILE)

    private fun read(c: Context): List<Waiting> = runCatching {
        val f = file(c)
        if (!f.exists()) emptyList() else json.decodeFromString(ListSerializer(Waiting.serializer()), f.readText())
    }.getOrDefault(emptyList())

    /** Writes the list through a new file, so a write cut off half way leaves the old list. */
    private fun write(c: Context, items: List<Waiting>) {
        val f = file(c)
        if (items.isEmpty()) { f.delete(); return }
        val tmp = File(c.filesDir, "$FILE.new")
        tmp.writeText(json.encodeToString(ListSerializer(Waiting.serializer()), items))
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
    }

    private fun say(c: Context, msg: String) {
        Handler(Looper.getMainLooper()).post { runCatching { Toast.makeText(c, msg, if (msg == ADDED) Toast.LENGTH_SHORT else Toast.LENGTH_LONG).show() } }
    }
}
