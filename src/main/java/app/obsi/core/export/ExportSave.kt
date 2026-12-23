package app.obsi.core.export

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import app.obsi.core.Brand
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicLong

/**
 * Where exported files go, and how they are handed on. The plumbing under [ExportSheet] and [ExportJobs]; call it
 * directly only for something the sheet does not cover.
 *
 * - [toDownloads]: the phone's Downloads, in `Download/Obsi/<App>/`, through MediaStore (Android 10 and up), so the
 *   file shows in Files and every file manager without any permission. Older phones use [toUri] with a picked place.
 * - [toUri]: a place the person picked (Save as, the system file picker).
 * - [toCache] + [uriFor]: a copy only another app may read, for Share.
 * - [share], [open]: hand a file to another app.
 *
 * Big files never go into the vault (the vault is a Git repo; GitHub refuses files over 100 MB). Notes for Obsidian
 * go through the app's own clip path into `Obsi/<App>/`, as an [ExportOption.action].
 */
object ExportSave {
    /** The FileProvider authority suffix: `<package>.obsiexport`, declared in core's manifest. */
    const val AUTHORITY_SUFFIX = ".obsiexport"

    /** The FileProvider authority for this app. */
    fun authority(context: Context) = context.packageName + AUTHORITY_SUFFIX

    /** True on phones where [toDownloads] works (Android 10 and up). Older ones save through Save as. */
    val canSaveToDownloads: Boolean get() = Build.VERSION.SDK_INT >= 29

    /** The folder files are saved in, as people say it: "Downloads/Obsi/ObsiTube". */
    fun shownFolder(): String = "Downloads/Obsi/${Brand.app.title}"

    /**
     * Writes a file named [name] into `Download/Obsi/<App>/` with [write], and returns its address. A file of the same
     * name already there is kept: the phone names the new one "name (1).ext". While it is written the file is hidden
     * (pending), so a half-made file never shows; on any failure or cancel it is removed. Android 10 and up only:
     * check [canSaveToDownloads].
     */
    suspend fun toDownloads(context: Context, name: String, mime: String, write: suspend (OutputStream) -> Unit): Uri = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < 29) throw IOException("This phone saves through Save as.")
        val cr = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, storeMime(name, mime))
            put(MediaStore.MediaColumns.RELATIVE_PATH, ExportNames.downloadsFolder(Brand.app.title))
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw IOException("The phone would not make the file in Downloads.")
        var ok = false
        try {
            (cr.openOutputStream(uri, "w") ?: throw IOException("Could not write to Downloads.")).buffered(256 * 1024).use { write(it) }
            cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            ok = true
            uri
        } finally {
            if (!ok) runCatching { cr.delete(uri, null, null) }
        }
    }

    /**
     * The type to give MediaStore: the phone's own type for the file's ending when it has one, so the phone keeps the
     * ending as given (it renames a file whose type and ending disagree), else [mime].
     */
    private fun storeMime(name: String, mime: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: mime.ifBlank { "application/octet-stream" }
    }

    /** Writes into a place the person picked with the system file picker ([uri] from ACTION_CREATE_DOCUMENT). */
    suspend fun toUri(context: Context, uri: Uri, write: suspend (OutputStream) -> Unit): Uri = withContext(Dispatchers.IO) {
        (context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("Could not write the file there.")).buffered(256 * 1024).use { write(it) }
        uri
    }

    /**
     * Writes a file named [name] into this app's share folder in the cache, for Share. Old share files (over a day)
     * are cleared first. Returns the file; give it to [uriFor] to hand it on.
     */
    suspend fun toCache(context: Context, name: String, write: suspend (OutputStream) -> Unit): File = withContext(Dispatchers.IO) {
        sweep(context)
        val dir = File(context.cacheDir, "obsi-export/share/" + System.nanoTime().toString(36)).apply { mkdirs() }
        val f = File(dir, name)
        try {
            f.outputStream().buffered(256 * 1024).use { write(it) }
        } catch (e: Throwable) {
            f.delete(); dir.delete()
            throw e
        }
        f
    }

    /** A file in this app's cache for work in progress (downloads, joins). The folder is cleared of day-old files. */
    fun workFile(context: Context, name: String): File =
        File(File(context.cacheDir, "obsi-export/work").apply { mkdirs() }, ExportNames.fileName(name.substringBeforeLast('.'), name.substringAfterLast('.', "")))

    private val jobs = AtomicLong()

    /**
     * A [workFile] for one job alone: [name] with a suffix no other job has, so two exports of the same clip at
     * once never write into one file. Delete it when the job ends (the day-old sweep catches the rest).
     */
    fun jobFile(context: Context, name: String): File {
        val ext = name.substringAfterLast('.', "")
        val base = if (ext.isEmpty()) name else name.substringBeforeLast('.')
        val tag = (System.currentTimeMillis() % 1_000_000_000L).toString(36) + "-" + jobs.incrementAndGet()
        return workFile(context, if (ext.isEmpty()) "$base-$tag" else "$base-$tag.$ext")
    }

    /** Deletes share and work files older than a day. Kept pieces of a stopped download count as work. */
    fun sweep(context: Context) {
        val old = System.currentTimeMillis() - 24 * 60 * 60_000L
        File(context.cacheDir, "obsi-export").walkBottomUp().forEach { f ->
            if (f.isFile && f.lastModified() < old) f.delete()
            else if (f.isDirectory && f.list().isNullOrEmpty() && f.name != "obsi-export") f.delete()
        }
    }

    /** A `content://` address another app may read for [file] (in this app's cache, made by [toCache] or [workFile]). */
    fun uriFor(context: Context, file: File): Uri = FileProvider.getUriForFile(context, authority(context), file)

    /** The intent that shares [uri] as [mime], named [name], with the right to read it. Already a chooser. */
    fun shareIntent(uri: Uri, mime: String, name: String): Intent {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mime.ifBlank { "application/octet-stream" }
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, name.substringBeforeLast('.'))
            putExtra(Intent.EXTRA_TITLE, name)
            clipData = ClipData.newRawUri(name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    /** The intent that opens [uri] in an app that shows [mime], with the right to read it. */
    fun openIntent(uri: Uri, mime: String): Intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, mime.ifBlank { "*/*" })
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Shares [uri] through the phone's share sheet. False when it could not open. */
    fun share(context: Context, uri: Uri, mime: String, name: String): Boolean =
        runCatching { context.startActivity(shareIntent(uri, mime, name)) }.isSuccess

    /** Shares a file from this app's cache ([toCache], [workFile]). */
    fun share(context: Context, file: File, mime: String = ExportNames.mime(file.extension)): Boolean =
        runCatching { share(context, uriFor(context, file), mime, file.name) }.getOrDefault(false)

    /** Opens [uri] in an app that shows it. False when no app on the phone opens this kind of file. */
    fun open(context: Context, uri: Uri, mime: String): Boolean = try {
        context.startActivity(openIntent(uri, mime)); true
    } catch (e: ActivityNotFoundException) {
        // No app for that exact type: let the person pick from any app.
        runCatching { context.startActivity(Intent.createChooser(openIntent(uri, "*/*"), null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
    } catch (e: SecurityException) {
        false
    }
}

/**
 * The file provider for exports: `<package>.obsiexport`, serving only `cache/obsi-export/`. Its own class, so it never
 * clashes with an app's own FileProvider in the merged manifest.
 */
class ExportFiles : FileProvider()
