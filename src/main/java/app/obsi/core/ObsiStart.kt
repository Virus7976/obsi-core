package app.obsi.core

import android.app.Application
import android.content.Context
import android.content.Intent
import app.obsi.core.data.AppSettings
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
        AutoBackup.later(app)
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
 * A backup of this app into the vault once a day: Obsi/<App>/Backup/<App> backup <date>.zip, the newest 7
 * kept. The file has the same shape as a backup from Settings › Backup, so "Put one back" reads it.
 * Keys, tokens and passwords are left out, because the vault is synced to other places.
 */
object AutoBackup {
    private const val KEEP = 7
    private const val EVERY_MS = 20L * 60 * 60 * 1000
    private const val PREFS = "obsi-core"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** When the last automatic backup was saved, or 0. */
    fun lastAt(context: Context): Long = prefs(context).getLong("autoBackupAt", 0L)

    fun folder(s: AppSettings): String = ObsiFolder.of(s, "Backup")

    /** Saves a backup a little after the app starts, when one is due. */
    fun later(app: Application) {
        Thread {
            runCatching { Thread.sleep(20_000) }
            runCatching { if (due(app)) save(app) }
        }.apply { isDaemon = true; name = "obsi-auto-backup" }.start()
    }

    private fun settings(context: Context): AppSettings? = (context.applicationContext as? ObsiHost)?.settings?.value

    fun due(context: Context): Boolean {
        val s = settings(context) ?: return false
        if (!s.autoBackup || !VaultNotes.hasVault(s)) return false
        return System.currentTimeMillis() - lastAt(context) >= EVERY_MS
    }

    /** Saves one now. Returns the file name, or null when there is no vault folder. */
    fun save(context: Context): String? {
        val s = settings(context) ?: return null
        val dir = VaultNotes.folder(context, s, folder(s), true) ?: return null
        val bytes = zip(context)
        val name = "${Brand.app.title} backup ${java.time.LocalDate.now()}.zip"
        val f = dir.findFile(name) ?: dir.createFile("application/octet-stream", name) ?: return null
        context.contentResolver.openOutputStream(f.uri, "wt")!!.use { it.write(bytes) }
        prefs(context).edit().putLong("autoBackupAt", System.currentTimeMillis()).apply()
        // The newest KEEP stay; older ones go to the vault's trash.
        val mine = dir.listFiles().filter { it.isFile && it.name.orEmpty().startsWith("${Brand.app.title} backup ") && it.name.orEmpty().endsWith(".zip") }
            .sortedByDescending { it.name }
        mine.drop(KEEP).forEach { old -> ObsiFolder.trash(context, s, folder(s), old.name.orEmpty()) }
        return name
    }

    /** The newest automatic backup of this app in the vault, or null. */
    fun newest(context: Context): android.net.Uri? {
        val s = settings(context) ?: return null
        val dir = VaultNotes.folder(context, s, folder(s), false) ?: return null
        return dir.listFiles().filter { it.isFile && it.name.orEmpty().startsWith("${Brand.app.title} backup ") }
            .maxByOrNull { it.name.orEmpty() }?.uri
    }

    /** This app's files as a backup zip, with secrets taken out. */
    internal fun zip(context: Context): ByteArray {
        val own = ByteArrayOutputStream()
        app.obsi.core.share.SharedBackup.exportOwn(context, own)
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            java.util.zip.ZipInputStream(own.toByteArray().inputStream()).use { inner ->
                while (true) {
                    val e = inner.nextEntry ?: break
                    if (e.name.substringAfterLast('/') in SKIP) continue
                    var data = inner.readBytes()
                    if (e.name.endsWith(".json")) data = scrub(String(data, Charsets.UTF_8)).toByteArray(Charsets.UTF_8)
                    z.putNextEntry(ZipEntry(Brand.app.name + "/" + e.name).apply { time = e.time })
                    z.write(data)
                    z.closeEntry()
                }
            }
            z.putNextEntry(ZipEntry("obsi-backup.txt"))
            z.write("Obsi backup\nmade ${java.time.LocalDateTime.now()}\nby ${Brand.app.title} (automatic, no keys)\napps ${Brand.app.name}\n".toByteArray())
            z.closeEntry()
        }
        return out.toByteArray()
    }

    /** Files that hold only keys. */
    private val SKIP = setOf("ai.json", "ai.json.bak")

    private val secret = Regex(
        "\"([A-Za-z]*(?:[Kk]ey|[Tt]oken|[Ss]ecret|[Pp]assword))\"(\\s*:\\s*)\"(?:[^\"\\\\]|\\\\.)*\"",
    )

    /** Blanks the values of fields like apiKey, esvKey, updateToken, secret, password. A plain "key" (an id) stays. */
    fun scrub(json: String): String = secret.replace(json) { m ->
        if (m.groupValues[1] == "key") m.value else "\"${m.groupValues[1]}\"${m.groupValues[2]}\"\""
    }
}
