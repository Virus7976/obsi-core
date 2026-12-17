package app.obsi.core.doc

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Point
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.graphics.pdf.PdfRendererPreV
import android.graphics.pdf.RenderParams
import android.graphics.pdf.models.selection.PageSelection
import android.graphics.pdf.models.selection.SelectionBoundary
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.ext.SdkExtensions
import java.io.Closeable
import java.io.File

/**
 * The text of a PDF and where it sits on each page, on every phone that can read it: Android 15 and up
 * (PdfRenderer), and Android 12 to 14 with a recent system update (PdfRendererPreV, the same reader
 * shipped as a system part). Older phones get null from [open] and show the pages as pictures.
 *
 * One page is open at a time; callers keep their own lock, as with PdfRenderer.
 */
@SuppressLint("NewApi")
class PdfTextDoc private constructor(private val fd: ParcelFileDescriptor, old: Boolean) : Closeable {
    /** One page's text: its blocks, and a selection between two places. */
    interface Page {
        val blocks: List<String>
        fun select(from: SelectionBoundary, to: SelectionBoundary): PageSelection?

        /** The page's size in points. */
        val width: Int
        val height: Int

        /** Where [query] is on the page: each match's first letter and its boxes, in page points. */
        fun search(query: String): List<Pair<Int, List<RectF>>>

        /** Draws the page over the whole of [into]. */
        fun render(into: Bitmap)

        /** The page's text, block after block. */
        val text: String get() = blocks.joinToString("\n")

        /** The page's lines of text. */
        val lines: List<String> get() = blocks.flatMap { it.split('\n') }

        /** The boxes around letters [from] to [to], in page points. */
        fun boxes(from: Int, to: Int): List<RectF> =
            runCatching { select(SelectionBoundary(from), SelectionBoundary(to)) }.getOrNull()
                ?.selectedTextContents?.flatMap { it.bounds }.orEmpty()

        /**
         * The letter under a point. Android gives no letter number for a selection made from a point, so
         * select from the page start to the point and count the letters, the one under it included.
         */
        fun letterAt(pt: Point): Int? =
            runCatching { select(SelectionBoundary(0), SelectionBoundary(pt)) }.getOrNull()
                ?.selectedTextContents?.sumOf { it.text.length }?.takeIf { it > 0 }
    }

    private val newer: PdfRenderer? = if (!old) PdfRenderer(fd) else null
    private val older: PdfRendererPreV? = if (old) PdfRendererPreV(fd) else null

    val pageCount: Int get() = newer?.pageCount ?: older!!.pageCount

    fun <T> page(i: Int, block: (Page) -> T): T {
        newer?.let { r ->
            return r.openPage(i).use { p ->
                block(object : Page {
                    override val blocks by lazy(LazyThreadSafetyMode.NONE) { p.textContents.map { it.text } }
                    override fun select(from: SelectionBoundary, to: SelectionBoundary) = p.selectContent(from, to)
                    override val width get() = p.width
                    override val height get() = p.height
                    override fun search(query: String) = p.searchText(query).map { it.textStartIndex to it.bounds }
                    override fun render(into: Bitmap) = p.render(into, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                })
            }
        }
        return older!!.openPage(i).use { p ->
            block(object : Page {
                override val blocks by lazy(LazyThreadSafetyMode.NONE) { p.textContents.map { it.text } }
                override fun select(from: SelectionBoundary, to: SelectionBoundary) = p.selectContent(from, to)
                override val width get() = p.width
                override val height get() = p.height
                override fun search(query: String) = p.searchText(query).map { it.textStartIndex to it.bounds }
                override fun render(into: Bitmap) = p.render(into, null, null, RenderParams.Builder(RenderParams.RENDER_MODE_FOR_DISPLAY).build())
            })
        }
    }

    /** Every page's size in points. */
    fun sizes(): List<Pair<Int, Int>> = (0 until pageCount).map { i -> page(i) { it.width to it.height } }

    /** Every page's lines of text. */
    fun allLines(): List<List<String>> = (0 until pageCount).map { i -> page(i) { it.lines } }

    /** Every page's text. */
    fun allText(): List<String> = (0 until pageCount).map { i -> page(i) { it.text } }

    override fun close() {
        runCatching { newer?.close() }
        runCatching { older?.close() }
        runCatching { fd.close() }
    }

    companion object {
        /** For a test only: use the Android 12 to 14 reader on a newer phone. */
        @Volatile var useOlderReader = false

        private val olderReader: Boolean
            get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                runCatching { SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 13 }.getOrDefault(false)

        /** Can this phone read text out of a PDF? */
        val available: Boolean get() = Build.VERSION.SDK_INT >= 35 || olderReader

        /** The PDF's text reader, or null when this phone cannot read PDF text or the file will not open. */
        fun open(file: File): PdfTextDoc? {
            if (!available) return null
            val old = Build.VERSION.SDK_INT < 35 || (useOlderReader && olderReader)
            val fd = runCatching { ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY) }.getOrNull() ?: return null
            return runCatching { PdfTextDoc(fd, old) }.getOrElse { runCatching { fd.close() }; null }
        }

        /** Every page's lines, or null when the phone cannot read them. */
        fun lines(file: File): List<List<String>>? = runCatching { open(file)?.use { it.allLines() } }.getOrNull()

        /** Every page's text, or null when the phone cannot read it. */
        fun pages(file: File): List<String>? = runCatching { open(file)?.use { it.allText() } }.getOrNull()
    }
}
