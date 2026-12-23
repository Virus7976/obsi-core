package app.obsi.core.export

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.widget.Toast
import app.obsi.core.Brand
import app.obsi.core.ObsiApp
import app.obsi.core.data.Highlight
import app.obsi.core.link.Links
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * The `.obsi` file: one item from an Obsi app (a video, article, book, lesson) with its place and every highlight,
 * in one small file you can send to anyone. Opened on a phone with the Obsi apps, the item opens in the right app at
 * the same place with all the highlights. A zip (`application/vnd.obsi+zip`) holding `obsi.json` ([Item]) and any
 * assets (a cover, a book file, a thumbnail).
 *
 * Writing, in an app's export sheet:
 * ```
 * val item = ObsiFile.Item(app = ObsiFile.appKey(ObsiApp.Tube), kind = "video", id = videoId, url = url, title = title,
 *     place = ObsiFile.Place(sec = player.position), highlights = highlights, tags = tags)
 * ExportOption.obsi(item)                       // the sheet row, or by hand:
 * ObsiFile.write(out, item, listOf(ObsiFile.Asset.bytes("cover.jpg", thumb)))
 * ```
 *
 * Opening, once per app:
 * ```
 * // Application.onCreate
 * ObsiFile.onOpen { context, pack -> importAndOpen(pack.item, pack.assets); true }
 * // MainActivity, first thing in onCreate and onNewIntent
 * if (ObsiFile.open(this, intent)) return
 * ```
 * and in the app's manifest, on the main activity (the mime filter, plus a name filter for file managers that send
 * `.obsi` as `application/octet-stream`):
 * ```
 * <intent-filter>
 *     <action android:name="android.intent.action.VIEW" />
 *     <action android:name="android.intent.action.SEND" />
 *     <category android:name="android.intent.category.DEFAULT" />
 *     <category android:name="android.intent.category.BROWSABLE" />
 *     <data android:mimeType="application/vnd.obsi+zip" />
 * </intent-filter>
 * <intent-filter>
 *     <action android:name="android.intent.action.VIEW" />
 *     <category android:name="android.intent.category.DEFAULT" />
 *     <category android:name="android.intent.category.BROWSABLE" />
 *     <data android:scheme="content" android:host="*" android:mimeType="application/octet-stream" android:pathPattern=".*\\.obsi" />
 *     <data android:scheme="file" android:host="*" android:pathPattern=".*\\.obsi" />
 * </intent-filter>
 * ```
 */
object ObsiFile {
    /** The file type. */
    const val MIME = "application/vnd.obsi+zip"

    /** The file ending, without the dot. */
    const val EXT = "obsi"

    /** The version this core writes. A reader takes any version; fields it does not know are skipped. */
    const val VERSION = 1

    /** The name of the item inside the zip. */
    const val ITEM_ENTRY = "obsi.json"

    /** The most `obsi.json` may be. More is a broken or hostile file. */
    const val MAX_ITEM = 16L * 1024 * 1024

    /** The most one asset may be. A bigger one is skipped and the item still opens. */
    const val MAX_ASSET = 512L * 1024 * 1024

    /** The most assets read from one file. */
    const val MAX_ASSETS = 200

    /**
     * Where to open the item. Give what the app knows: [sec] for a video or lesson, [word] for an article (its word
     * number), [page] for a PDF or book page, [at] for anything else (an EPUB CFI, a chapter id).
     */
    @Serializable
    data class Place(val sec: Double? = null, val word: Int? = null, val page: Int? = null, val at: String? = null)

    /**
     * What a `.obsi` file holds. [app] is the app that opens it ([appKey]); [kind] what it is ("video", "article",
     * "book", "lesson", "movie", "course"); [id] the item's id in that app (a YouTube video id, an article id). [url]
     * lets an app that does not have the item yet fetch it. [notes] is a free note on the whole item. [extra] holds
     * anything app-specific (keep it small). [assets] names the other files in the zip; [write] fills it in.
     */
    @Serializable
    data class Item(
        val app: String,
        val kind: String,
        val id: String,
        val url: String = "",
        val title: String = "",
        val author: String = "",
        val place: Place? = null,
        val highlights: List<Highlight> = emptyList(),
        val notes: String = "",
        val tags: List<String> = emptyList(),
        val made: Long = 0L,
        val from: String = "",
        val extra: JsonObject? = null,
        val assets: List<String> = emptyList(),
        val format: String = "obsi",
        val version: Int = VERSION,
    ) {
        /** The Obsi app that opens this item, or null when the key is not one this core knows. */
        val target: ObsiApp? get() = appOf(app)
    }

    /** A file to put in the zip beside `obsi.json`: from memory or from a file on the phone. */
    class Asset private constructor(val name: String, val bytes: ByteArray?, val file: File?) {
        companion object {
            /** An asset held in memory (a thumbnail, a cover). */
            fun bytes(name: String, bytes: ByteArray) = Asset(name, bytes, null)
            /** An asset in a file (a book, a PDF). It is read when the zip is written. */
            fun file(name: String, file: File) = Asset(name, null, file)
        }
    }

    /** A `.obsi` file read back: its [item], and its assets as files (empty when no folder was given to [read]). */
    class Pack(val item: Item, val assets: Map<String, File>)

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false; explicitNulls = false; prettyPrint = true; isLenient = true }

    /** The key an app is named by in `.obsi` files: "obsitube", "obsiread", "obsilearn", "obsitime". */
    fun appKey(app: ObsiApp): String = app.title.lowercase().replace(" ", "")

    /** The app for a key from a file, or null. Also takes the package name and the app's title. */
    fun appOf(key: String): ObsiApp? {
        val k = key.trim().lowercase().replace(" ", "")
        return ObsiApp.entries.firstOrNull { appKey(it) == k || it.pkg == k || it.name.lowercase() == k }
    }

    /** `obsi.json` for [item], as written into the zip. */
    fun toJson(item: Item): String = json.encodeToString(Item.serializer(), item)

    /** An [Item] from `obsi.json` text. Null when it is not one (no app, kind or id). */
    fun fromJson(text: String): Item? = runCatching { json.decodeFromString(Item.serializer(), text) }.getOrNull()
        ?.takeIf { it.app.isNotBlank() && it.kind.isNotBlank() && it.id.isNotBlank() }

    /**
     * Writes a `.obsi` file to [out] (left open): `obsi.json` first, then [assets]. [Item.assets] is set to the names
     * written, [Item.made] to now when it was 0, and [Item.from] to this app when blank. Asset names are cleaned to a
     * plain file name and made unique.
     */
    fun write(out: OutputStream, item: Item, assets: List<Asset> = emptyList()) {
        val names = LinkedHashMap<Asset, String>()
        val taken = HashSet<String>().apply { add(ITEM_ENTRY) }
        assets.forEach { a ->
            val n = ExportNames.unique(safeName(a.name), taken)
            taken += n
            names[a] = n
        }
        val full = item.copy(
            assets = names.values.toList(),
            made = item.made.takeIf { it > 0 } ?: System.currentTimeMillis(),
            from = item.from.ifBlank { appKey(Brand.app) },
            version = VERSION,
            format = "obsi",
        )
        val zip = ZipOutputStream(out)
        zip.putNextEntry(ZipEntry(ITEM_ENTRY))
        zip.write(toJson(full).toByteArray(Charsets.UTF_8))
        zip.closeEntry()
        names.forEach { (a, n) ->
            zip.putNextEntry(ZipEntry(n))
            when {
                a.bytes != null -> zip.write(a.bytes)
                a.file != null -> a.file.inputStream().use { it.copyTo(zip) }
            }
            zip.closeEntry()
        }
        zip.finish()
    }

    /**
     * Reads a `.obsi` file from [input] (left open). With [assetsDir], assets are copied into it (made when needed)
     * under their clean names; without it they are skipped. Null when the file holds no valid `obsi.json`. Safe with
     * a hostile file: names cannot leave [assetsDir], and sizes are capped ([MAX_ITEM], [MAX_ASSET], [MAX_ASSETS]).
     */
    fun read(input: InputStream, assetsDir: File? = null): Pack? {
        var item: Item? = null
        val assets = LinkedHashMap<String, File>()
        val zip = ZipInputStream(input)
        var count = 0
        while (true) {
            val e = runCatching { zip.nextEntry }.getOrNull() ?: break
            if (e.isDirectory) continue
            if ((e.name == ITEM_ENTRY || e.name.endsWith("/$ITEM_ENTRY")) && item == null) {
                val bytes = capped(zip, MAX_ITEM) ?: return null
                item = fromJson(String(bytes, Charsets.UTF_8)) ?: return null
                // No assets wanted: the rest of the zip need not be read (it can be large).
                if (assetsDir == null) break
            } else if (assetsDir != null && count < MAX_ASSETS) {
                count++
                val name = safeName(e.name)
                assetsDir.mkdirs()
                val f = File(assetsDir, name)
                // Belt and braces: the cleaned name has no slashes, but the final path must still sit inside the folder.
                if (f.canonicalFile.parentFile != assetsDir.canonicalFile) continue
                if (copyCapped(zip, f, MAX_ASSET)) assets[name] = f else f.delete()
            }
        }
        return item?.let { Pack(it, assets) }
    }

    /** Reads a `.obsi` file the phone gave as [uri]. Null when it cannot be read or is not one. */
    fun read(context: Context, uri: Uri, assetsDir: File? = null): Pack? = runCatching {
        context.contentResolver.openInputStream(uri)?.use { read(it.buffered(), assetsDir) }
    }.getOrNull()

    // ---------------------------------------------------------------- opening

    @Volatile
    private var handler: ((Context, Pack) -> Boolean)? = null

    /**
     * Sets what this app does with a `.obsi` file meant for it: import the item (or find it), apply the highlights
     * and place, and open it. Return true when it opened. Call once in Application.onCreate. The assets in the pack
     * sit in a fresh folder in the cache; move what you keep.
     */
    fun onOpen(handle: (Context, Pack) -> Boolean) { handler = handle }

    /** True when [intent] carries a `.obsi` file (by type, or by a name ending in `.obsi`). */
    fun isObsi(context: Context, intent: Intent?): Boolean {
        val uri = uriOf(intent) ?: return false
        val type = intent?.type ?: runCatching { context.contentResolver.getType(uri) }.getOrNull()
        if (type == MIME) return true
        val name = Links.fileName(context, uri) ?: uri.lastPathSegment.orEmpty()
        return name.lowercase().endsWith(".$EXT")
    }

    /**
     * Opens the `.obsi` file in [intent], if it carries one: in this app when the item is for it (through [onOpen]),
     * else handed to the right Obsi app with the right to read it, or a note saying which app to get. Returns true
     * when [intent] was a `.obsi` file, whatever happened next: the caller should then do nothing more with it.
     * Reads the file on the calling thread (a small zip); assets are copied too, so call it off the main thread when
     * files may carry big assets.
     */
    fun open(context: Context, intent: Intent?): Boolean {
        if (!isObsi(context, intent)) return false
        val uri = uriOf(intent)!!
        val dir = File(context.cacheDir, "obsi-open/" + System.currentTimeMillis()).apply { mkdirs() }
        // First the item alone, to see which app it is for. Assets only once we know it is ours.
        val peek = read(context, uri, null)
        if (peek == null) {
            toast(context, "This Obsi file could not be read.")
            return true
        }
        val to = peek.item.target
        if (to == null) {
            toast(context, "This Obsi file is for an app this version does not know. Update your Obsi apps.")
            return true
        }
        if (to != Brand.app) {
            handOff(context, to, uri, intent)
            return true
        }
        val pack = read(context, uri, dir) ?: peek
        val ok = runCatching { handler?.invoke(context, pack) ?: false }.getOrDefault(false)
        if (!ok) toast(context, "Could not open this ${to.noun}.")
        return true
    }

    /**
     * [open], off the main thread: true at once when [intent] is a `.obsi` file (the caller then does nothing more
     * with it), and the file is read on a thread of its own with a looper, so a big asset never holds up the screen
     * and the notes it shows ("Opened in ObsiTube") still show.
     */
    fun openInBackground(context: Context, intent: Intent?): Boolean {
        if (!runCatching { isObsi(context, intent) }.getOrDefault(false)) return false
        val ctx = context.applicationContext
        val thread = HandlerThread("obsi-open").apply { start() }
        val handler = Handler(thread.looper)
        handler.post {
            runCatching { open(ctx, intent) }
            // Kept a little longer, so a note shown from it has its looper.
            handler.postDelayed({ thread.quitSafely() }, 10_000)
        }
        return true
    }

    private fun handOff(context: Context, to: ObsiApp, uri: Uri, from: Intent?) {
        val view = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, MIME)
            .setPackage(to.pkg)
            .putExtra(Links.EXTRA_FROM, Brand.app.pkg)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        view.clipData = ClipData.newRawUri("", uri)
        try {
            context.startActivity(view)
            toast(context, "Opened in ${to.title}.")
        } catch (e: ActivityNotFoundException) {
            toast(context, "This is a ${to.noun}. Get ${to.title} to open it.")
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(to.downloadPage)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        } catch (e: SecurityException) {
            toast(context, "Could not hand this file to ${to.title}.")
        }
    }

    private fun uriOf(intent: Intent?): Uri? {
        intent ?: return null
        return when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> streamOf(intent)
            else -> null
        }
    }

    @Suppress("DEPRECATION")
    private fun streamOf(intent: Intent): Uri? =
        runCatching { intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM) }.getOrNull()
            ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri

    private fun toast(context: Context, text: String) = runCatching { Toast.makeText(context, text, Toast.LENGTH_LONG).show() }

    // ---------------------------------------------------------------- zip safety

    /** A plain file name: the last part of [name], with marks a phone refuses taken out. Never "." or "..". */
    internal fun safeName(name: String): String {
        val last = name.replace('\\', '/').substringAfterLast('/')
        val clean = last.replace(Regex("[\\u0000-\\u001F:*?\"<>|]"), "_").trim().trim('.')
        return clean.ifEmpty { "asset" }.take(120)
    }

    private fun capped(input: InputStream, max: Long): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > max) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun copyCapped(input: InputStream, f: File, max: Long): Boolean = runCatching {
        f.outputStream().use { o ->
            val buf = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > max) return@runCatching false
                o.write(buf, 0, n)
            }
        }
        true
    }.getOrDefault(false)
}
