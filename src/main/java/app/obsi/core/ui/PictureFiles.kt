package app.obsi.core.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import app.obsi.core.data.AppSettings
import app.obsi.core.obsidian.ObsiFolder
import app.obsi.core.obsidian.VaultNotes
import java.io.File
import java.io.FileOutputStream

/**
 * What an Obsi app can do with a picture from a page: keep it on the phone, keep it in your vault, send it to
 * another app, or copy it. Every app shares this, so a picture is handled the same way wherever it shows.
 */
object PictureFiles {
    /** The folder in the gallery. */
    const val GALLERY_FOLDER = "Pictures/Obsi"

    /** The folder in the vault, under this app's own folder. */
    const val VAULT_FOLDER = "pictures"

    /** A short file name for the picture, from its address or from the page it was on. */
    fun nameOf(url: String?, title: String): String {
        val fromUrl = url
            ?.substringBefore('?')?.substringBefore('#')
            ?.substringAfterLast('/')
            ?.substringBeforeLast('.', "")
            ?.takeIf { it.length in 2..40 }
        val clean = (fromUrl ?: title).lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
        return clean.ifBlank { "picture" }.take(40)
    }

    /** Saves the picture to the phone's gallery. Null when the phone said no. */
    fun saveToPhone(context: Context, bitmap: Bitmap, name: String): Uri? = runCatching {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "$name.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.DATE_ADDED, System.currentTimeMillis() / 1000)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, GALLERY_FOLDER)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        resolver.openOutputStream(uri)!!.use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        }
        uri
    }.getOrNull()

    /**
     * Saves the picture into the vault, in this app's own folder. Returns where it went, like
     * "Obsi/ObsiRead/pictures/page-name.png", or null when there is no vault or it could not write.
     */
    fun saveToVault(context: Context, s: AppSettings, bitmap: Bitmap, name: String): String? = runCatching {
        val folder = ObsiFolder.of(s, VAULT_FOLDER)
        val dir = VaultNotes.folder(context, s, folder, true) ?: return null
        var file = "$name.png"
        var n = 2
        while (dir.findFile(file) != null) {
            file = "$name $n.png"
            n++
        }
        val doc = dir.createFile("image/png", file) ?: return null
        context.contentResolver.openOutputStream(doc.uri)!!.use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        "$folder/$file"
    }.getOrNull()

    /** Sends the picture to another app. */
    fun share(context: Context, bitmap: Bitmap, name: String, title: String) {
        val uri = fileUri(context, bitmap, name) ?: saveToPhone(context, bitmap, name) ?: return
        val send = Intent(Intent.ACTION_SEND).setType("image/png")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, title)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { context.startActivity(Intent.createChooser(send, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    /** Puts the picture on the clipboard, so it can be pasted into another app. */
    fun copyImage(context: Context, bitmap: Bitmap, name: String): Boolean {
        val uri = fileUri(context, bitmap, name) ?: saveToPhone(context, bitmap, name) ?: return false
        val clip = runCatching { ClipData.newUri(context.contentResolver, "Picture", uri) }.getOrNull() ?: return false
        return runCatching {
            (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip)
            true
        }.getOrDefault(false)
    }

    /** Copies the address of the picture. */
    fun copyAddress(context: Context, url: String) {
        (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
            .setPrimaryClip(ClipData.newPlainText("Picture address", url))
    }

    /**
     * The picture as a file other apps may read. The app has to declare a file provider named
     * `<package>.pictures`; without one, the gallery copy is used instead.
     */
    private fun fileUri(context: Context, bitmap: Bitmap, name: String): Uri? = runCatching {
        val dir = File(context.cacheDir, "pictures").apply { mkdirs() }
        val file = File(dir, "$name.png")
        FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.pictures", file)
    }.getOrNull()
}
