package app.obsi.core.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/**
 * A picture of a movie quote, to post online. It is calm and plain, like the app: paper and ink,
 * the poster small, the words large.
 */
object QuoteCard {
    const val WIDTH = 1080
    const val HEIGHT = 1350

    private const val MARGIN = 96f
    private const val POSTER_W = 220f
    private const val POSTER_H = 330f
    private const val GAP = 40f
    private const val MAX_QUOTE = 72f
    private const val MIN_QUOTE = 40f

    private val PAPER_LIGHT = 0xFFF5F1EB.toInt()
    private val INK_LIGHT = 0xFF1C1917.toInt()
    private val PAPER_DARK = 0xFF171512.toInt()
    private val INK_DARK = 0xFFEDE8E1.toInt()

    /** 1080x1350 picture. */
    @Suppress("UNUSED_PARAMETER") // Kept so a later version can use the app's own fonts.
    fun render(context: Context, quote: String, title: String, detail: String, poster: Bitmap?, dark: Boolean): Bitmap {
        val paper = if (dark) PAPER_DARK else PAPER_LIGHT
        val ink = if (dark) INK_DARK else INK_LIGHT
        val out = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(paper)

        // Top: poster on the left, name and detail beside it. With no poster, the text takes the full width.
        val top = MARGIN
        var textLeft = MARGIN
        var headerBottom = top
        if (poster != null) {
            val box = RectF(MARGIN, top, MARGIN + POSTER_W, top + POSTER_H)
            drawPoster(canvas, poster, box)
            textLeft = box.right + GAP
            headerBottom = box.bottom
        }
        val textWidth = (WIDTH - MARGIN - textLeft).toInt()
        var y = top
        if (title.isNotBlank()) {
            val p = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = ink; textSize = 46f; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            val l = layout(title.trim(), p, textWidth, 1.1f, maxLines = 3)
            y += draw(canvas, l, textLeft, y)
        }
        if (detail.isNotBlank()) {
            if (title.isNotBlank()) y += 14f
            val p = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = faded(ink, 0.6f); textSize = 34f }
            val l = layout(detail.trim(), p, textWidth, 1.15f, maxLines = 2)
            y += draw(canvas, l, textLeft, y)
        }
        headerBottom = maxOf(headerBottom, y)

        // Bottom: the app name, quiet.
        val brand = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = faded(ink, 0.45f); textSize = 28f; typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
            letterSpacing = 0.04f
        }
        val brandBaseline = HEIGHT - MARGIN
        canvas.drawText("ObsiTube", MARGIN, brandBaseline, brand)

        // Middle: the quote, as large as fits.
        val areaTop = headerBottom + 80f
        val areaBottom = brandBaseline - 28f - 72f
        val areaHeight = (areaBottom - areaTop).toInt().coerceAtLeast(1)
        val quoteWidth = (WIDTH - 2 * MARGIN).toInt()
        val serif = Typeface.create(Typeface.SERIF, Typeface.NORMAL)

        // A large, faint opening mark behind the first lines. It shows this is a quote without extra marks in the text.
        val mark = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = faded(ink, 0.08f); textSize = 320f; typeface = serif }
        canvas.drawText("\u201C", MARGIN - 18f, areaTop + 150f, mark)

        val qp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; typeface = serif }
        val text = quote.trim().replace(Regex("\\s+"), " ")
        val fitted = fit(text, qp, quoteWidth, areaHeight)
        // Centre the quote in its space, so a short line does not sit high with empty paper below.
        val qy = areaTop + ((areaHeight - fitted.height).coerceAtLeast(0) / 2f)
        draw(canvas, fitted, MARGIN, qy)
        return out
    }

    /** Loads the poster (may be blank url), renders, saves to cache, opens the Android share sheet with the picture and the quote as text. */
    suspend fun share(context: Context, quote: String, title: String, detail: String, posterUrl: String, dark: Boolean) {
        val app = context.applicationContext
        val poster = withContext(Dispatchers.IO) { loadPoster(app, posterUrl) }
        val picture = withContext(Dispatchers.Default) { render(app, quote, title, detail, poster, dark) }
        val uri = withContext(Dispatchers.IO) { save(app, picture, title) }
        val words = quote.trim().replace(Regex("\\s+"), " ")
        val text = if (title.isBlank()) "\u201C$words\u201D" else "\u201C$words\u201D \u2014 ${title.trim()}"
        val send = Intent(Intent.ACTION_SEND).apply {
            putExtra(Intent.EXTRA_TEXT, text)
            if (title.isNotBlank()) putExtra(Intent.EXTRA_SUBJECT, title.trim())
            if (uri != null) {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, uri)
                // The clip lets the share sheet show the picture, and carries the read grant on newer phones.
                clipData = ClipData.newRawUri("Quote", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } else {
                type = "text/plain"
            }
        }
        withContext(Dispatchers.Main) {
            runCatching {
                context.startActivity(Intent.createChooser(send, "Share quote").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }

    /** The poster, or null. A missing poster must never stop the share. */
    private suspend fun loadPoster(context: Context, url: String): Bitmap? {
        if (url.isBlank()) return null
        return try {
            // Software pixels: a hardware bitmap cannot be drawn on a plain Canvas.
            val req = ImageRequest.Builder(context).data(url).size(POSTER_W.toInt() * 2).allowHardware(false).build()
            (SingletonImageLoader.get(context).execute(req) as? SuccessResult)?.image?.toBitmap()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Writes the picture where the app's file provider (`<package>.pictures`, cache `pictures/`) can hand it out,
     * like [PictureFiles] does. An app with no such provider gets a gallery copy. Null when both fail.
     */
    private fun save(context: Context, picture: Bitmap, title: String): Uri? {
        val name = "quote-" + PictureFiles.nameOf(null, title.ifBlank { "movie" })
        val viaProvider = runCatching {
            val dir = File(context.cacheDir, "pictures").apply { mkdirs() }
            // Old quote pictures are of no use once shared, so they do not pile up in the cache.
            dir.listFiles { f -> f.name.startsWith("quote-") }?.forEach { it.delete() }
            val file = File(dir, "$name.png")
            FileOutputStream(file).use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
            androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.pictures", file)
        }.getOrNull()
        return viaProvider ?: PictureFiles.saveToPhone(context, picture, name)
    }

    /** The quote at the largest size that fits; at the smallest size, cut with "…" if it still does not. */
    private fun fit(text: String, paint: TextPaint, width: Int, height: Int): StaticLayout {
        var size = MAX_QUOTE
        while (size >= MIN_QUOTE) {
            paint.textSize = size
            val l = layout(text, paint, width, 1.18f)
            if (l.height <= height) return l
            size -= 2f
        }
        paint.textSize = MIN_QUOTE
        val line = layout("Ag", paint, width, 1.18f).height
        val lines = (height / line.coerceAtLeast(1)).coerceAtLeast(1)
        return layout(text, paint, width, 1.18f, maxLines = lines)
    }

    private fun layout(text: String, paint: TextPaint, width: Int, spacing: Float, maxLines: Int = Int.MAX_VALUE): StaticLayout =
        StaticLayout.Builder.obtain(text, 0, text.length, paint, width.coerceAtLeast(1))
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(0f, spacing)
            .setIncludePad(false)
            .setMaxLines(maxLines)
            .apply { if (maxLines != Int.MAX_VALUE) setEllipsize(TextUtils.TruncateAt.END) }
            .build()

    /** Draws the layout with its top-left at x, y. Returns its height. */
    private fun draw(canvas: Canvas, layout: StaticLayout, x: Float, y: Float): Float {
        canvas.save()
        canvas.translate(x, y)
        layout.draw(canvas)
        canvas.restore()
        return layout.height.toFloat()
    }

    /** The poster cropped to fill its box, with round corners. */
    private fun drawPoster(canvas: Canvas, poster: Bitmap, box: RectF) {
        val boxRatio = box.width() / box.height()
        val w = poster.width.toFloat()
        val h = poster.height.toFloat()
        val src = if (w / h > boxRatio) {
            val cw = h * boxRatio
            Rect(((w - cw) / 2).toInt(), 0, ((w + cw) / 2).toInt(), h.toInt())
        } else {
            val ch = w / boxRatio
            Rect(0, ((h - ch) / 2).toInt(), w.toInt(), ((h + ch) / 2).toInt())
        }
        val clip = Path().apply { addRoundRect(box, 24f, 24f, Path.Direction.CW) }
        canvas.save()
        canvas.clipPath(clip)
        canvas.drawBitmap(poster, src, box, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        canvas.restore()
    }

    private fun faded(color: Int, a: Float): Int = (color and 0x00FFFFFF) or ((a * 255).toInt().coerceIn(0, 255) shl 24)
}
