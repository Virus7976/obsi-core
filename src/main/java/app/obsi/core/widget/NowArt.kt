package app.obsi.core.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import app.obsi.core.ObsiApp
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.File

/** The cover's sizes and addresses, worked out with no Android, so they are unit tested. */
object NowArtSize {
    /** The cover is sent at most this many pixels on a side: a few KB, far under what one call may carry. */
    const val MAX_PX = 160

    /** A sent cover bigger than this is not taken. A 160 px JPEG is about 10 KB. */
    const val MAX_BYTES = 200_000

    /** The middle square of a [w] by [h] picture: left, top and side, in its pixels. */
    fun square(w: Int, h: Int): IntArray {
        val s = minOf(w, h).coerceAtLeast(0)
        return intArrayOf(((w - s) / 2).coerceAtLeast(0), ((h - s) / 2).coerceAtLeast(0), s)
    }

    /** The side the cover is sent at: the middle square's, never more than [MAX_PX]. 0 for an empty picture. */
    fun side(w: Int, h: Int): Int = minOf(w, h).coerceIn(0, MAX_PX)

    /** The corners, in pixels, for a cover [side] pixels wide: 12dp on a 56dp cover, the same look at every size. */
    fun radius(side: Int): Float = side.coerceAtLeast(0) * 12f / 56f

    /**
     * The picture to load for [uri]. YouTube's "hq" and bigger thumbnails are 4:3 with black bars above and
     * below; its "mq" one is the video's own 16:9 with none, and small, so the middle square is all picture.
     */
    fun address(uri: String): String {
        if ("ytimg.com/vi/" !in uri) return uri
        return Regex("/(hq|sd|maxres)default\\.jpg").replace(uri, "/mqdefault.jpg")
    }

    /** True for an address the cover can be loaded from: a web, file or content link. */
    fun usable(uri: String?): Boolean =
        uri != null && (uri.startsWith("http://") || uri.startsWith("https://") || uri.startsWith("file:") || uri.startsWith("content:"))
}

/**
 * The cover on the "Now playing" widget.
 *
 * **The app that plays** loads the picture for what plays ([WidgetPlayer.artUri]) off the main thread, crops
 * its middle square, makes it [NowArtSize.MAX_PX] px at most and keeps it as a small JPEG ([ownBytes]). It
 * goes along with what plays only to a host that does not have it yet: the host says which one it has in each
 * answer, so a tick every 30 seconds never sends it again.
 *
 * **The host** keeps the last cover of each app, in memory and as a small file in its cache folder, so it
 * survives the host being closed ([take]), and gives it to the widget with round corners drawn in ([bitmap]):
 * a widget cannot round a picture's corners reliably by itself.
 */
internal object NowArt {
    // ---------------------------------------------------------------- the app that plays

    private val lock = Any()
    private var ownKey = ""
    private var ownBytes: ByteArray? = null
    private var loadingKey: String? = null
    /** A picture that would not load is tried again only after this long, not on every send. */
    private const val RETRY_MS = 10 * 60_000L
    private val failed = HashMap<String, Long>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * The cover for [uri], ready to send, or null. When it is not loaded yet, it starts loading it off the main
     * thread and calls [ready] once it is, so what plays is sent again, this time with the cover.
     */
    fun ownBytes(context: Context, uri: String, ready: () -> Unit): ByteArray? {
        if (uri.isBlank()) return null
        val c = context.applicationContext
        synchronized(lock) {
            if (uri == ownKey) return ownBytes
            if (loadingKey == uri) return null
            val f = failed[uri]
            if (f != null && SystemClock.elapsedRealtime() - f < RETRY_MS) return null
            loadingKey = uri
        }
        scope.launch {
            val b = runCatching { load(c, uri) }.getOrNull()
            synchronized(lock) {
                if (loadingKey == uri) loadingKey = null
                if (b != null) { ownKey = uri; ownBytes = b; failed.remove(uri) } else failed[uri] = SystemClock.elapsedRealtime()
            }
            if (b != null) runCatching { ready() }
        }
        return null
    }

    /** Loads [uri], crops its middle square, scales it down and gives it as JPEG bytes. Null when it would not load. */
    private suspend fun load(c: Context, uri: String): ByteArray? {
        val req = ImageRequest.Builder(c).data(NowArtSize.address(uri)).size(NowArtSize.MAX_PX * 2).allowHardware(false).build()
        val image = withTimeoutOrNull(15_000L) { (SingletonImageLoader.get(c).execute(req) as? SuccessResult)?.image } ?: return null
        val src = image.toBitmap()
        val sq = NowArtSize.square(src.width, src.height)
        val side = NowArtSize.side(src.width, src.height)
        if (side <= 0) return null
        val crop = Bitmap.createBitmap(src, sq[0], sq[1], sq[2], sq[2])
        val out = if (sq[2] == side) crop else Bitmap.createScaledBitmap(crop, side, side, true)
        return ByteArrayOutputStream().use { s -> if (out.compress(Bitmap.CompressFormat.JPEG, 85, s)) s.toByteArray() else null }
    }

    // ---------------------------------------------------------------- the host

    /** One app's cover on the host: the address it came from, and the picture with its corners rounded. */
    private class Held(val key: String, val round: Bitmap?)

    private val held = HashMap<ObsiApp, Held>()
    private const val PREFS = "obsi-now-art"

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun dir(c: Context) = File(c.cacheDir, "now-art")
    private fun file(c: Context, app: ObsiApp) = File(dir(c), app.name + ".jpg")

    /** [app]'s cover as last kept, read from the file the first time. Call inside synchronized(held). */
    private fun read(c: Context, app: ObsiApp): Held = held.getOrPut(app) {
        val k = prefs(c).getString(app.name, null).orEmpty()
        val b = if (k.isEmpty()) null else runCatching { BitmapFactory.decodeFile(file(c, app).path) }.getOrNull()
        if (b == null) Held("", null) else Held(k, rounded(b))
    }

    /** The address of the cover this host has for [app], "" for none. It goes back in each answer. */
    fun heldKey(context: Context, app: ObsiApp): String = synchronized(held) { read(context.applicationContext, app).key }

    /**
     * What [app] sent: the address of its cover ([key], "" for none) and the picture when it sent one. Without a
     * picture, a different address means a new item whose cover is still on its way: the old one goes.
     */
    fun take(context: Context, app: ObsiApp, key: String, bytes: ByteArray?) {
        val c = context.applicationContext
        synchronized(held) {
            val now = read(c, app)
            when {
                key.isEmpty() -> if (now.key.isNotEmpty()) clear(c, app)
                bytes != null && key == now.key && now.round != null -> Unit
                bytes != null -> {
                    val b = if (bytes.size > NowArtSize.MAX_BYTES) null else runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
                    if (b == null || b.width > NowArtSize.MAX_PX * 2 || b.height > NowArtSize.MAX_PX * 2) { clear(c, app); return }
                    runCatching {
                        dir(c).mkdirs()
                        val tmp = File(dir(c), app.name + ".tmp")
                        tmp.writeBytes(bytes)
                        if (!tmp.renameTo(file(c, app))) { file(c, app).delete(); tmp.renameTo(file(c, app)) }
                        prefs(c).edit().putString(app.name, key).apply()
                    }
                    held[app] = Held(key, rounded(b))
                }
                key != now.key -> clear(c, app)
            }
        }
    }

    private fun clear(c: Context, app: ObsiApp) {
        held[app] = Held("", null)
        prefs(c).edit().remove(app.name).apply()
        runCatching { file(c, app).delete() }
    }

    /** [app]'s cover for the item with cover address [key], corners rounded, or null to draw the letter instead. */
    fun bitmap(context: Context, app: ObsiApp, key: String): Bitmap? {
        if (key.isBlank()) return null
        return synchronized(held) { read(context.applicationContext, app).takeIf { it.key == key }?.round }
    }

    /** The middle square of [b] with round corners, drawn into a new picture. */
    private fun rounded(b: Bitmap): Bitmap {
        val side = minOf(b.width, b.height).coerceAtLeast(1)
        val out = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val shader = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(Matrix().apply { setTranslate(-(b.width - side) / 2f, -(b.height - side) / 2f) })
        }
        val r = NowArtSize.radius(side)
        Canvas(out).drawRoundRect(RectF(0f, 0f, side.toFloat(), side.toFloat()), r, r, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.shader = shader })
        return out
    }
}
