package app.obsi.core

import app.obsi.core.nfc.Nfc
import app.obsi.core.ask.KnowledgeSearch
import app.obsi.core.obsidian.GitSync
import app.obsi.core.data.StoreFiles
import app.obsi.core.lock.PrivateLock
import app.obsi.core.lock.PrivateMarks
import app.obsi.core.folder.FolderShelf
import android.app.Application
import android.content.Context
import android.content.Intent
import app.obsi.core.data.AppSettings
import app.obsi.core.share.SharedVocab
import app.obsi.core.obsidian.ObsiFolder
import app.obsi.core.obsidian.VaultNotes
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * What every Obsi app does when it starts, after Brand.init: keep a crash log, and save a backup into
 * the vault once a day. Call [onCreate] from the Application's onCreate.
 */
object ObsiStart {
    fun onCreate(app: Application) {
        CrashLog.install(app)
        // One vocabulary in every Obsi app and on every device.
        SharedVocab.start(app)
        // What is marked private, and the lock that guards it (Settings › Private).
        PrivateMarks.init(app)
        PrivateLock.init(app)
        // Folders you make, in every space of the app (articles, books, courses), kept and synced.
        FolderShelf.init(app)
        AutoBackup.later(app)
        // The vault in step with git: GitSync pulls when the app comes to the front and pushes after it writes.
        GitSync.start(app)
        // NFC tags: the actions every app has, and reading tags while the app is open. Nothing on a phone without NFC.
        Nfc.start(app)
        // What AI found in this app's items, in every Obsi app's search.
        KnowledgeSearch.start(app)
        warnWhenSavesFail(app)
    }

    /** A save that fails says so, at most once a minute, instead of losing changes in silence. */
    private fun warnWhenSavesFail(app: Application) {
        var last = 0L
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        StoreFiles.onFail = {
            val now = System.currentTimeMillis()
            if (now - last > 60_000) {
                last = now
                main.post { android.widget.Toast.makeText(app, "Could not save. Your phone may be full.", android.widget.Toast.LENGTH_LONG).show() }
            }
        }
        // A file that could not be read says so once the app is on screen, every time it starts, until it is fixed.
        StoreFiles.onBroken = { name -> main.post { brokenSoon(app, name) } }
        // Stores opened before this line (private marks, folders) told no one yet.
        StoreFiles.unreadable.value.forEach { name -> main.post { brokenSoon(app, name) } }
    }

    /** Shows "Your library could not be read" when the app comes to the front (now, if it is already there). */
    private fun brokenSoon(app: Application, name: String) {
        val life = androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle
        val show = { android.widget.Toast.makeText(app, unreadableText(name), android.widget.Toast.LENGTH_LONG).show() }
        if (life.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) { show(); return }
        life.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onStart(owner: androidx.lifecycle.LifecycleOwner) { life.removeObserver(this); show() }
        })
    }

    /** The message for a store file that could not be read. Pure, for the tests. */
    fun unreadableText(name: String): String {
        val what = when (name.substringBefore('.')) {
            "library" -> "Your library"
            "settings" -> "Your settings"
            "playlists" -> "Your playlists"
            "review" -> "Your review cards"
            else -> "Some of your data ($name)"
        }
        return "$what could not be read. Nothing was changed, and a copy was kept. To get it back, use Put one back in Settings › Backup."
    }
}

/** Writes the last crash to a file, so it can be read and sent after the app starts again. */
object CrashLog {
    private fun file(context: Context) = File(context.filesDir, "crash/last.txt")

    fun install(context: Context) {
        val app = context.applicationContext
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching { write(app, thread, e) }
            before?.uncaughtException(thread, e)
        }
    }

    internal fun write(context: Context, thread: Thread, e: Throwable) {
        val f = file(context)
        f.parentFile?.mkdirs()
        val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
        val text = buildString {
            append(Brand.app.title).append(' ').append(version.orEmpty()).append('\n')
            append("Android ").append(android.os.Build.VERSION.RELEASE).append(" (SDK ").append(android.os.Build.VERSION.SDK_INT).append("), ")
            append(android.os.Build.MANUFACTURER).append(' ').append(android.os.Build.MODEL).append('\n')
            append(java.time.LocalDateTime.now().withNano(0)).append(", thread ").append(thread.name).append("\n\n")
            append(e.stackTraceToString().take(60_000))
        }
        f.writeText(text)
    }

    /** The last crash, or null when there is none. */
    fun last(context: Context): String? = file(context).takeIf { it.exists() }?.readText()

    fun at(context: Context): Long = file(context).takeIf { it.exists() }?.lastModified() ?: 0L

    fun clear(context: Context) { file(context).delete() }

    private fun askedFile(context: Context) = File(context.filesDir, "crash/asked.txt")

    /** True once per crash: the app asks one time whether to send it. */
    fun unasked(context: Context): Boolean {
        val at = at(context)
        return at > 0 && runCatching { askedFile(context).readText().trim().toLong() }.getOrDefault(0L) != at
    }

    fun markAsked(context: Context) {
        runCatching { askedFile(context).apply { parentFile?.mkdirs() }.writeText(at(context).toString()) }
    }

    /** Opens the phone's share sheet with the crash text. */
    fun send(context: Context) {
        val text = last(context) ?: return
        val send = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, "${Brand.app.title} crash")
            .putExtra(Intent.EXTRA_TEXT, text)
        context.startActivity(Intent.createChooser(send, "Send the crash").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

/**
 * A backup of this app once a day, on this phone in Documents/Obsi Backups/<App> backup <date>.zip, the
 * newest [KEEP] kept, without book files (a backup from Settings has them). Never in the vault: a backup holds your books and can be hundreds of MB, and a vault
 * synced with Git or a cloud must not carry it (GitHub refuses any file over 100 MB). The file has the same
 * shape as a backup from Settings › Backup, so "Put one back" reads it. Keys, tokens and passwords are left out.
 */
object AutoBackup {
    private const val KEEP = 3
    private const val EVERY_MS = 20L * 60 * 60 * 1000
    private const val PREFS = "obsi-core"
    /** Where the backups go, for people. */
    const val PLACE = "Documents/Obsi Backups"
    private const val REL = "Documents/Obsi Backups/"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** When the last automatic backup was saved, or 0. */
    fun lastAt(context: Context): Long = prefs(context).getLong("autoBackupAt", 0L)

    /** The vault folder older versions saved backups into. */
    fun oldFolder(s: AppSettings): String = ObsiFolder.of(s, "Backup")

    /** Saves a backup a little after the app starts, when one is due, and moves old ones out of the vault. */
    fun later(app: Application) {
        Thread {
            runCatching { Thread.sleep(20_000) }
            runCatching { moveOutOfVault(app) }.onFailure { android.util.Log.w("ObsiBackup", "moving old backups failed", it) }
            runCatching { if (due(app)) save(app) }.onFailure { android.util.Log.w("ObsiBackup", "automatic backup failed", it) }
        }.apply { isDaemon = true; name = "obsi-auto-backup" }.start()
    }

    private fun settings(context: Context): AppSettings? = (context.applicationContext as? ObsiHost)?.settings?.value

    fun due(context: Context): Boolean {
        val s = settings(context) ?: return false
        if (!s.autoBackup) return false
        // A store that could not be read started empty. A backup now would push out the good ones before it.
        if (StoreFiles.unreadable.value.isNotEmpty()) return false
        return System.currentTimeMillis() - lastAt(context) >= EVERY_MS
    }

    private fun prefix() = "${Brand.app.title} backup "

    /** One saved backup of this app. */
    class Saved(val name: String, val uri: android.net.Uri)

    /** This app's backups on the phone, newest first. */
    fun list(context: Context): List<Saved> {
        if (android.os.Build.VERSION.SDK_INT < 29) {
            val dir = oldPhoneDir(context) ?: return emptyList()
            return dir.listFiles().orEmpty().filter { it.isFile && it.name.startsWith(prefix()) && it.name.endsWith(".zip") }
                .sortedByDescending { it.name }.map { Saved(it.name, android.net.Uri.fromFile(it)) }
        }
        val files = android.provider.MediaStore.Files.getContentUri("external")
        val out = ArrayList<Saved>()
        context.contentResolver.query(
            files, arrayOf(android.provider.MediaStore.MediaColumns._ID, android.provider.MediaStore.MediaColumns.DISPLAY_NAME),
            "${android.provider.MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${android.provider.MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?",
            arrayOf(REL, prefix() + "%.zip"), null,
        )?.use { c ->
            while (c.moveToNext()) out += Saved(c.getString(1), android.content.ContentUris.withAppendedId(files, c.getLong(0)))
        }
        return out.sortedByDescending { it.name }
    }

    /** Before Android 10 there is no shared Documents folder without a permission: the app's own folder. */
    private fun oldPhoneDir(context: Context): File? = context.getExternalFilesDir("Obsi Backups")?.apply { mkdirs() }

    /** A file on the phone to write [name] into: the one there, or a new one. */
    private fun target(context: Context, name: String): android.net.Uri? {
        list(context).firstOrNull { it.name == name }?.let { return it.uri }
        if (android.os.Build.VERSION.SDK_INT < 29) return oldPhoneDir(context)?.let { android.net.Uri.fromFile(File(it, name)) }
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "application/zip")
            put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, REL)
        }
        return context.contentResolver.insert(android.provider.MediaStore.Files.getContentUri("external"), values)
    }

    private fun open(context: Context, uri: android.net.Uri): java.io.OutputStream =
        if (uri.scheme == "file") java.io.FileOutputStream(uri.path!!) else context.contentResolver.openOutputStream(uri, "wt")!!

    private fun remove(context: Context, saved: Saved) {
        runCatching { if (saved.uri.scheme == "file") File(saved.uri.path!!).delete() else context.contentResolver.delete(saved.uri, null, null) }
    }

    /** Saves one now. Returns the file name, or null when it could not. */
    fun save(context: Context): String? {
        val name = "${prefix()}${java.time.LocalDate.now()}.zip"
        val uri = target(context, name) ?: return null
        open(context, uri).use { zip(context, it) }
        prefs(context).edit().putLong("autoBackupAt", System.currentTimeMillis()).apply()
        // The newest KEEP stay.
        list(context).drop(KEEP).forEach { remove(context, it) }
        // Once a week a copy also goes to the folder you picked (an SD card, a cloud folder), off this phone.
        runCatching { if (copyDue(context)) copyOut(context, name, uri) }.onFailure { android.util.Log.w("ObsiBackup", "copy to your folder failed", it) }
        return name
    }

    /** How often a backup is also copied to your own folder. */
    private const val COPY_EVERY_MS = 7L * 24 * 60 * 60 * 1000

    /** The folder backups are also copied to, picked with the phone's folder picker, or null. */
    fun copyFolder(context: Context): android.net.Uri? = prefs(context).getString("copyTo", null)?.let(android.net.Uri::parse)

    /** Its name, for the settings row. */
    fun copyFolderName(context: Context): String? = copyFolder(context)?.let { u ->
        runCatching { androidx.documentfile.provider.DocumentFile.fromTreeUri(context, u)?.name }.getOrNull() ?: u.lastPathSegment?.substringAfterLast(':')
    }

    /** Sets (or with null, stops) the folder backups are also copied to. Keeps the right to write there across restarts. */
    fun setCopyFolder(context: Context, tree: android.net.Uri?) {
        val cr = context.contentResolver
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        copyFolder(context)?.let { old -> if (old != tree) runCatching { cr.releasePersistableUriPermission(old, flags) } }
        if (tree == null) { prefs(context).edit().remove("copyTo").remove("copiedAt").apply(); return }
        runCatching { cr.takePersistableUriPermission(tree, flags) }
        // A new folder gets a copy with the next backup.
        prefs(context).edit().putString("copyTo", tree.toString()).remove("copiedAt").apply()
    }

    /** True when a folder is set and its last copy is a week old. Pure part in [copyDueAt], for the tests. */
    private fun copyDue(context: Context): Boolean =
        copyFolder(context) != null && copyDueAt(prefs(context).getLong("copiedAt", 0L), System.currentTimeMillis())

    fun copyDueAt(last: Long, now: Long): Boolean = last <= 0L || now < last || now - last >= COPY_EVERY_MS

    /** Copies the backup [from] into your folder as [name], and keeps only the newest [KEEP] there too. */
    private fun copyOut(context: Context, name: String, from: android.net.Uri) {
        val tree = copyFolder(context) ?: return
        val dir = androidx.documentfile.provider.DocumentFile.fromTreeUri(context, tree) ?: return
        if (!dir.canWrite()) error("cannot write to the backup folder")
        val target = dir.findFile(name) ?: dir.createFile("application/zip", name) ?: error("cannot make the copy")
        context.contentResolver.openInputStream(from)!!.use { input -> context.contentResolver.openOutputStream(target.uri, "wt")!!.use { input.copyTo(it) } }
        prefs(context).edit().putLong("copiedAt", System.currentTimeMillis()).apply()
        dir.listFiles().filter { it.isFile && it.name.orEmpty().startsWith(prefix()) && it.name.orEmpty().endsWith(".zip") }
            .sortedByDescending { it.name }.drop(KEEP).forEach { runCatching { it.delete() } }
    }

    /** The newest automatic backup of this app, or null. */
    fun newest(context: Context): android.net.Uri? = list(context).firstOrNull()?.uri

    /**
     * Older versions saved backups into the vault. Each one moves to the phone (a copy first, then the vault
     * file goes), also from the vault's .trash, so a Git or cloud sync never carries them again.
     */
    fun moveOutOfVault(context: Context): Int {
        val s = settings(context) ?: return 0
        if (!VaultNotes.hasVault(s)) return 0
        var moved = 0
        val have = list(context).map { it.name }.toSet()
        for (folder in listOf(oldFolder(s), ".trash")) {
            val dir = VaultNotes.folder(context, s, folder, false) ?: continue
            dir.listFiles().filter { it.isFile && it.name.orEmpty().startsWith(prefix()) && it.name.orEmpty().endsWith(".zip") }.forEach { f ->
                val name = f.name.orEmpty()
                val copied = name in have || runCatching {
                    val to = target(context, name) ?: error("no place on the phone")
                    context.contentResolver.openInputStream(f.uri)!!.use { input -> open(context, to).use { input.copyTo(it) } }
                    true
                }.getOrDefault(false)
                if (copied && f.delete()) moved++
            }
            if (folder != ".trash" && dir.listFiles().isEmpty()) dir.delete()
        }
        if (moved > 0) list(context).drop(KEEP).forEach { remove(context, it) }
        return moved
    }

    /** Writes this app's files as a backup zip into [out], file by file, with secrets taken out. */
    internal fun zip(context: Context, out: java.io.OutputStream) {
        ZipOutputStream(out).use { z ->
            app.obsi.core.share.SharedBackup.files(context).forEach { (name, f) ->
                if (name.substringAfterLast('/') in SKIP) return@forEach
                // Book files and their pictures are the big part, and they come back from your book folder.
                if (BIG_DIRS.any { name.startsWith("$it/") }) return@forEach
                z.putNextEntry(ZipEntry(Brand.app.name + "/" + name).apply { time = f.lastModified() })
                if (name.endsWith(".json")) z.write(scrub(f.readText()).toByteArray(Charsets.UTF_8))
                else f.inputStream().use { it.copyTo(z) }
                z.closeEntry()
            }
            z.putNextEntry(ZipEntry("obsi-backup.txt"))
            z.write("Obsi backup\nmade ${java.time.LocalDateTime.now()}\nby ${Brand.app.title} (automatic, no keys)\napps ${Brand.app.name}\n".toByteArray())
            z.closeEntry()
        }
    }

    /** Folders an automatic backup leaves out: book files (EPUB, PDF) and the pictures from them. */
    private val BIG_DIRS = setOf("docs", "doc-pictures")

    /** Files that hold only keys. */
    private val SKIP = setOf("ai.json", "ai.json.bak", "ai.json.day")

    private val secret = Regex(
        "\"([A-Za-z]*(?:[Kk]ey|[Tt]oken|[Ss]ecret|[Pp]assword))\"(\\s*:\\s*)\"(?:[^\"\\\\]|\\\\.)*\"",
    )

    /** Blanks the values of fields like apiKey, esvKey, updateToken, secret, password. A plain "key" (an id) stays. */
    fun scrub(json: String): String = secret.replace(json) { m ->
        if (m.groupValues[1] == "key") m.value else "\"${m.groupValues[1]}\"${m.groupValues[2]}\"\""
    }
}
