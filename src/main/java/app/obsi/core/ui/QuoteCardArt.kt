package app.obsi.core.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.content.FileProvider
import androidx.core.content.res.ResourcesCompat
import app.obsi.core.Brand
import app.obsi.core.R as CoreR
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

/** What a card is drawn with, loaded once per quote: a soft copy of the picture, its colours, and the fonts. */
class CardArt(
    /** The picture made small and smooth: drawn large, it is the blur. Null when there is no picture. */
    val blurred: Bitmap?,
    val palette: List<Int>,
    private val faces: Map<CardFont, Typeface>,
    val sans: Typeface,
    val sansBold: Typeface,
) {
    fun face(f: CardFont): Typeface = faces[f] ?: Typeface.SERIF
}

/**
 * Draws a quote card. The preview and the shared picture both come from [render], only at different widths,
 * so what you see is what is sent. Every size is in pixels on a card 1080 wide and scales with the width.
 */
object QuoteCardArt {
    /** The preview's width: half size, quick to draw on every change. */
    const val PREVIEW_WIDTH = 540

    /** Loads the picture (if any) and the fonts. Never fails: a missing picture only means no blur. */
    suspend fun load(context: Context, imageUrl: String): CardArt = withContext(Dispatchers.IO) {
        val c = context.applicationContext
        fun font(id: Int, fallback: Typeface) = runCatching { ResourcesCompat.getFont(c, id) }.getOrNull() ?: fallback
        val faces = mapOf(
            CardFont.Serif to font(CoreR.font.newsreader, Typeface.SERIF),
            CardFont.Sans to font(CoreR.font.atkinson_regular, Typeface.SANS_SERIF),
            CardFont.Display to font(CoreR.font.bricolage, Typeface.DEFAULT_BOLD),
            CardFont.Mono to Typeface.MONOSPACE,
        )
        val sans = faces.getValue(CardFont.Sans)
        val bold = font(CoreR.font.atkinson_bold, Typeface.create(sans, Typeface.BOLD))
        val picture = loadPicture(c, imageUrl)
        var blurred: Bitmap? = null
        var palette = emptyList<Int>()
        if (picture != null) withContext(Dispatchers.Default) {
            runCatching {
                // Down to a few pixels, then up again with smoothing: a soft blur that costs almost nothing.
                val w = 24
                val h = (w * picture.height / picture.width.coerceAtLeast(1)).coerceAtLeast(1)
                val tiny = Bitmap.createScaledBitmap(picture, w, h, true)
                blurred = Bitmap.createScaledBitmap(tiny, w * 12, h * 12, true)
                val probe = Bitmap.createScaledBitmap(picture, 32, 32, true)
                val px = IntArray(32 * 32)
                probe.getPixels(px, 0, 32, 0, 0, 32, 32)
                palette = CardColors.palette(px, 3)
            }
        }
        CardArt(blurred, palette, faces, sans, bold)
    }

    private suspend fun loadPicture(context: Context, url: String): Bitmap? {
        if (url.isBlank()) return null
        return try {
            // Software pixels: a hardware bitmap cannot be read or drawn on a plain Canvas.
            val req = ImageRequest.Builder(context).data(url).size(600).allowHardware(false).build()
            (SingletonImageLoader.get(context).execute(req) as? SuccessResult)?.image?.toBitmap()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    /** The card as a picture [width] wide, its height from the shape. [theme] is the app's accent colour. */
    fun render(q: QuoteShare, s: CardStyle, art: CardArt, theme: Int, width: Int = s.shape.width): Bitmap {
        val w = width.coerceAtLeast(1)
        val h = s.shape.heightFor(w).coerceAtLeast(1)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        draw(Canvas(out), w, h, q, s, art, theme)
        return out
    }

    fun draw(canvas: Canvas, w: Int, h: Int, q: QuoteShare, s: CardStyle, art: CardArt, theme: Int) {
        val u = w / 1080f
        val fill = CardBackgrounds.resolve(s.background, art.blurred != null, art.palette, theme)

        // The background, and the ink that reads on it.
        val ink: Int
        when (fill) {
            CardFill.Picture -> {
                drawCovering(canvas, art.blurred!!, RectF(0f, 0f, w.toFloat(), h.toFloat()))
                // Darker at the bottom, where the names sit, so white words read on any poster.
                val shade = Paint().apply {
                    shader = LinearGradient(0f, 0f, 0f, h.toFloat(), 0x8C000000.toInt(), 0xB8000000.toInt(), Shader.TileMode.CLAMP)
                }
                canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), shade)
                ink = 0xFFF5F1EB.toInt()
            }
            is CardFill.Paint -> {
                if (fill.top == fill.bottom) canvas.drawColor(fill.top)
                else canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), Paint().apply {
                    shader = LinearGradient(0f, 0f, w * 0.3f, h.toFloat(), fill.top, fill.bottom, Shader.TileMode.CLAMP)
                })
                ink = CardColors.inkOn(CardColors.mix(fill.top, fill.bottom, 0.5f))
            }
        }

        val story = s.shape == CardShape.Story
        val padX = 96f * u
        val padTop = (if (story) 200f else 104f) * u
        val padBottom = (if (story) 180f else 96f) * u
        val contentW = (w - 2 * padX).toInt().coerceAtLeast(1)
        val align = if (s.centred) Layout.Alignment.ALIGN_CENTER else Layout.Alignment.ALIGN_NORMAL

        // The app's name, quiet, at the foot.
        var bottom = h - padBottom
        if (s.showWordmark) {
            val brand = textPaint().apply {
                color = CardColors.faded(ink, 0.5f); textSize = 28f * u; typeface = art.sansBold; letterSpacing = 0.08f
                textAlign = if (s.centred) Paint.Align.CENTER else Paint.Align.LEFT
            }
            canvas.drawText(Brand.name, if (s.centred) w / 2f else padX, h - padBottom * 0.55f, brand)
            bottom -= 40f * u
        }

        // Under the words: who says it, the title and year, the time.
        val meta = mutableListOf<StaticLayout>()
        val speaker = q.speaker.trim()
        if (s.showSpeaker && speaker.isNotBlank()) meta += layout("\u2014 $speaker", textPaint().apply {
            color = CardColors.faded(ink, 0.92f); textSize = 40f * u; typeface = metaFace(s, art, false)
        }, contentW, align, 1.15f, 2)
        val titleLine = q.titleLine
        if (s.showTitle && titleLine.isNotBlank()) meta += layout(titleLine, textPaint().apply {
            color = CardColors.faded(ink, 0.78f); textSize = 36f * u; typeface = metaFace(s, art, true)
        }, contentW, align, 1.15f, 2)
        if (s.showTime && q.time.isNotBlank()) meta += layout(q.time.trim(), textPaint().apply {
            color = CardColors.faded(ink, 0.6f); textSize = 32f * u; typeface = metaFace(s, art, false)
        }, contentW, align, 1.15f, 1)
        val metaGap = 10f * u
        val ruleGap = 44f * u
        val metaH = if (meta.isEmpty()) 0f else ruleGap * 2 + meta.sumOf { it.height }.toFloat() + metaGap * (meta.size - 1)

        // A large opening mark over the words, when wanted.
        val face = art.face(s.font)
        val markPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = CardColors.faded(ink, 0.42f); textSize = 220f * u; typeface = face
            textAlign = if (s.centred) Paint.Align.CENTER else Paint.Align.LEFT
        }
        val markBounds = Rect().also { markPaint.getTextBounds("\u201C", 0, 1, it) }
        val markH = if (s.marks) markBounds.height() + 36f * u else 0f

        // The words: as large as the slider allows and the space holds, never cut off.
        val text = q.words.ifBlank { " " }
        val qp = textPaint().apply { color = ink; typeface = face }
        val spacing = if (s.font == CardFont.Mono) 1.3f else 1.2f
        val room = (bottom - padTop - markH - metaH).coerceAtLeast(40f * u)
        val size = CardFit.size(CardFit.maxFor(s.size) * u, CardFit.MIN * u, CardFit.FLOOR * u, 2f * u) { sz ->
            qp.textSize = sz
            layout(text, qp, contentW, align, spacing).height <= room
        }
        qp.textSize = size
        val quote = layout(text, qp, contentW, align, spacing)

        // All of it together, in the middle of the space.
        val block = markH + quote.height + metaH
        var y = padTop + ((bottom - padTop - block) / 2f).coerceAtLeast(0f)
        if (s.marks) {
            canvas.drawText("\u201C", if (s.centred) w / 2f else padX - markBounds.left, y - markBounds.top, markPaint)
            y += markH
        }
        y += drawAt(canvas, quote, padX, y)
        if (meta.isNotEmpty()) {
            y += ruleGap
            val rule = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = CardColors.faded(ink, 0.4f) }
            val rw = 64f * u
            val rx = if (s.centred) (w - rw) / 2f else padX
            canvas.drawRoundRect(RectF(rx, y - 2f * u, rx + rw, y + 2f * u), 2f * u, 2f * u, rule)
            y += ruleGap
            meta.forEachIndexed { i, l ->
                if (i > 0) y += metaGap
                y += drawAt(canvas, l, padX, y)
            }
        }
    }

    /** Text that scales evenly, so the half-size preview breaks its lines where the full picture does. */
    private fun textPaint() = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG)

    private fun metaFace(s: CardStyle, art: CardArt, bold: Boolean): Typeface = when {
        s.font == CardFont.Mono -> if (bold) Typeface.create(Typeface.MONOSPACE, Typeface.BOLD) else Typeface.MONOSPACE
        bold -> art.sansBold
        else -> art.sans
    }

    private fun layout(text: String, paint: TextPaint, width: Int, align: Layout.Alignment, spacing: Float, maxLines: Int = Int.MAX_VALUE): StaticLayout =
        StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
            .setAlignment(align)
            .setLineSpacing(0f, spacing)
            .setIncludePad(false)
            .setMaxLines(maxLines)
            .apply { if (maxLines != Int.MAX_VALUE) setEllipsize(TextUtils.TruncateAt.END) }
            .build()

    private fun drawAt(canvas: Canvas, l: StaticLayout, x: Float, y: Float): Float {
        canvas.save()
        canvas.translate(x, y)
        l.draw(canvas)
        canvas.restore()
        return l.height.toFloat()
    }

    /** The picture cropped to fill [box]. */
    private fun drawCovering(canvas: Canvas, b: Bitmap, box: RectF) {
        val boxRatio = box.width() / box.height()
        val bw = b.width.toFloat(); val bh = b.height.toFloat()
        val src = if (bw / bh > boxRatio) {
            val cw = bh * boxRatio
            Rect(((bw - cw) / 2).toInt(), 0, ((bw + cw) / 2).toInt(), bh.toInt())
        } else {
            val chh = bw / boxRatio
            Rect(0, ((bh - chh) / 2).toInt(), bw.toInt(), ((bh + chh) / 2).toInt())
        }
        canvas.drawBitmap(b, src, box, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
    }

    private fun nameOf(q: QuoteShare) = "quote-card-" + PictureFiles.nameOf(null, q.title.ifBlank { "quote" })

    /**
     * Writes the card where the app's file provider can hand it out: `<package>.pictures` (cache `pictures/`),
     * or ObsiLearn's `<package>.files` (cache `open/`). Null when the app has neither.
     */
    private fun cacheUri(context: Context, bitmap: Bitmap, name: String): Uri? {
        for ((authority, folder) in listOf(".pictures" to "pictures", ".files" to "open")) {
            val uri = runCatching {
                val dir = File(context.cacheDir, folder).apply { mkdirs() }
                // An old card is of no use once shared, so they do not pile up.
                dir.listFiles { f -> f.name.startsWith("quote-card-") }?.forEach { it.delete() }
                val file = File(dir, "$name.png")
                FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                FileProvider.getUriForFile(context, context.packageName + authority, file)
            }.getOrNull()
            if (uri != null) return uri
        }
        return null
    }

    /** Opens the share sheet with the card and the quote as text. */
    suspend fun share(context: Context, bitmap: Bitmap, q: QuoteShare) {
        val c = context.applicationContext
        val name = nameOf(q)
        val uri = withContext(Dispatchers.IO) { cacheUri(c, bitmap, name) ?: PictureFiles.saveToPhone(c, bitmap, name) }
        val send = Intent(Intent.ACTION_SEND).apply {
            putExtra(Intent.EXTRA_TEXT, q.asText())
            if (q.title.isNotBlank()) putExtra(Intent.EXTRA_SUBJECT, q.title.trim())
            if (uri != null) {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, uri)
                // The clip lets the share sheet show the picture, and carries the read grant on newer phones.
                clipData = ClipData.newRawUri("Quote", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } else type = "text/plain"
        }
        withContext(Dispatchers.Main) {
            runCatching { context.startActivity(Intent.createChooser(send, "Share").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }

    /** Saves the card to the phone's pictures (Pictures/Obsi). False when the phone said no. */
    suspend fun saveToPhotos(context: Context, bitmap: Bitmap, q: QuoteShare): Boolean = withContext(Dispatchers.IO) {
        PictureFiles.saveToPhone(context.applicationContext, bitmap, nameOf(q)) != null
    }

    /** Puts the card on the clipboard, to paste into another app. */
    suspend fun copyImage(context: Context, bitmap: Bitmap, q: QuoteShare): Boolean {
        val c = context.applicationContext
        val uri = withContext(Dispatchers.IO) { cacheUri(c, bitmap, nameOf(q)) } ?: return false
        return withContext(Dispatchers.Main) {
            runCatching {
                c.getSystemService(ClipboardManager::class.java)!!.setPrimaryClip(ClipData.newUri(c.contentResolver, "Quote", uri))
                true
            }.getOrDefault(false)
        }
    }
}
