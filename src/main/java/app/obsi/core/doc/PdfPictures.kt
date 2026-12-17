package app.obsi.core.doc

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import java.io.File
import java.security.MessageDigest

/**
 * Finds the pictures on the pages of a PDF, so a text view can show them too.
 *
 * Where each picture is comes from the PDF itself ([PdfImageBoxes]), and the picture is cut from the
 * drawn page, so marks drawn over it show too. Logos on every page and small icons are left out.
 *
 * When the PDF cannot be read that way, a guess is used: each page is drawn, its text is painted over
 * in white, and big, solid areas of ink that are left are taken for pictures.
 *
 * Works wherever [PdfTextDoc] does: Android 15 and up, and 12 to 14 with a recent system update.
 * The pictures are kept in a folder, so a PDF is only searched once.
 */
object PdfPictures {
    /** A picture: its page, the line of that page it goes before, and the saved file. */
    class Picture(val page: Int, val line: Int, val file: File)

    /**
     * Where each line is on the page, in page points. Android gives a page's text without its place,
     * so each line is searched for, and the match nearest to where the line is in the text is used.
     */
    private fun boxes(p: PdfTextDoc.Page, lines: List<String>): List<List<RectF>> {
        var at = 0
        return lines.map { line ->
            val start = at
            at += line.length + 1
            val q = line.trim().take(60)
            if (q.length < 2) return@map emptyList()
            fun near(s: String) = runCatching { p.search(s) }.getOrNull().orEmpty()
                .minByOrNull { kotlin.math.abs(it.first - start) }?.second.orEmpty()
            near(q).ifEmpty {
                // Not found whole (odd letters, or a long line): find its first and last words, and cover between.
                val words = q.split(' ').filter { it.isNotBlank() }
                val ends = near(words.take(3).joinToString(" ")) + near(words.takeLast(3).joinToString(" "))
                // Both ends must be on one line, or the box could cover a picture.
                val tall = ends.maxOfOrNull { it.height() } ?: 0f
                if (ends.isEmpty() || ends.maxOf { it.bottom } - ends.minOf { it.top } > tall * 2) ends
                else listOf(RectF(ends.minOf { it.left }, ends.minOf { it.top }, ends.maxOf { it.right }, ends.maxOf { it.bottom }))
            }
        }
    }

    private const val WIDTH = 1000
    private const val BLOCK = 8

    /** The folder name ObsiRead has always used for a PDF's pictures. */
    fun folderFor(pdf: File): String = id(pdf.path + "\n" + pdf.length() + "\n" + pdf.lastModified()).take(16)

    /**
     * The pictures of [pdf], kept under [root] in a folder called [folder]. Empty when this phone cannot
     * read where a PDF's text is.
     */
    fun find(pdf: File, root: File, folder: String = folderFor(pdf)): List<Picture> {
        if (!PdfTextDoc.available) return emptyList()
        val dir = File(root, folder)
        val list = File(dir, "pictures.txt")
        if (list.exists()) return read(list, dir)
        val out = ArrayList<Picture>()
        val doc = PdfTextDoc.open(pdf) ?: return emptyList()
        dir.mkdirs()
        doc.use { d ->
            val sizes = d.sizes().map { (w, h) -> w.toFloat() to h.toFloat() }
            val real = PdfImageBoxes.find(pdf)?.takeIf { it.size == d.pageCount }
                ?.let { PdfImageBoxes.keep(it, sizes.map { s -> s.first }, sizes.map { s -> s.second }) }
            for (i in 0 until d.pageCount) d.page(i) { p -> out += page(p, i, dir, real?.get(i)) }
        }
        list.writeText(out.joinToString("\n") { "${it.page}\t${it.line}\t${it.file.name}" })
        return out
    }

    private fun read(list: File, dir: File) = list.readLines().mapNotNull { l ->
        val parts = l.split('\t')
        if (parts.size != 3) return@mapNotNull null
        Picture(parts[0].toIntOrNull() ?: return@mapNotNull null, parts[1].toIntOrNull() ?: 0, File(dir, parts[2])).takeIf { it.file.exists() }
    }

    /** The pictures of one page. [given] are their boxes in page points, read from the PDF; null to guess. */
    private fun page(p: PdfTextDoc.Page, index: Int, dir: File, given: List<RectF>?): List<Picture> {
        val scale = WIDTH / p.width.toFloat().coerceAtLeast(1f)
        val w = WIDTH
        val h = (p.height * scale).toInt().coerceIn(1, WIDTH * 4)
        val page = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        page.eraseColor(android.graphics.Color.WHITE)
        p.render(page)

        val lines = p.lines
        val where = boxes(p, lines)
        // The top of each line, for placing pictures between lines. A line not found takes the one before it.
        var last = 0f
        val tops = where.map { b -> (b.minOfOrNull { it.top }?.times(scale) ?: last).also { last = it } }
        val boxes = if (given != null) given.mapNotNull { r ->
            val x0 = (r.left * scale).toInt().coerceIn(0, w - 1); val y0 = (r.top * scale).toInt().coerceIn(0, h - 1)
            val x1 = (r.right * scale).toInt().coerceIn(x0 + 1, w); val y1 = (r.bottom * scale).toInt().coerceIn(y0 + 1, h)
            intArrayOf(x0, y0, x1, y1).takeIf { x1 - x0 > 4 && y1 - y0 > 4 }
        } else guess(page, where, scale, w, h)

        val out = boxes.sortedBy { it[1] }.mapIndexed { n, b ->
            val crop = Bitmap.createBitmap(page, b[0], b[1], b[2] - b[0], b[3] - b[1])
            val f = File(dir, "p${index + 1}-${n + 1}.jpg")
            f.outputStream().use { crop.compress(Bitmap.CompressFormat.JPEG, 88, it) }
            crop.recycle()
            // Before the first line that starts below the picture's top.
            val line = tops.indexOfFirst { it > b[1] }.let { if (it < 0) lines.size else it }
            Picture(index, line, f)
        }
        page.recycle()
        return out
    }

    /** The old guess: ink that is left once the text is painted out. Boxes in pixels: left, top, right, bottom. */
    private fun guess(page: Bitmap, where: List<List<RectF>>, scale: Float, w: Int, h: Int): List<IntArray> {
        // A copy with the text painted out.
        val bare = page.copy(Bitmap.Config.ARGB_8888, true)
        val white = Paint().apply { color = android.graphics.Color.WHITE }
        Canvas(bare).apply {
            where.forEach { line -> line.forEach { r -> drawRect(r.left * scale - 3, r.top * scale - 3, r.right * scale + 3, r.bottom * scale + 3, white) } }
        }
        val px = IntArray(w * h)
        bare.getPixels(px, 0, w, 0, 0, w, h)
        bare.recycle()

        // Which blocks of the page have ink, and how much.
        val gw = (w + BLOCK - 1) / BLOCK
        val gh = (h + BLOCK - 1) / BLOCK
        val ink = IntArray(gw * gh)
        for (y in 0 until h) for (x in 0 until w) {
            val c = px[y * w + x]
            val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
            if (r < 230 || g < 230 || b < 230) ink[(y / BLOCK) * gw + x / BLOCK]++
        }

        // Join blocks with ink that touch, or nearly touch, into areas.
        val seen = BooleanArray(gw * gh)
        val boxes = ArrayList<IntArray>()
        val stack = ArrayDeque<Int>()
        for (start in 0 until gw * gh) {
            if (ink[start] == 0 || seen[start]) continue
            var x0 = gw; var y0 = gh; var x1 = -1; var y1 = -1
            var inked = 0L
            seen[start] = true
            stack.addLast(start)
            while (stack.isNotEmpty()) {
                val at = stack.removeLast()
                val ax = at % gw; val ay = at / gw
                x0 = minOf(x0, ax); y0 = minOf(y0, ay); x1 = maxOf(x1, ax); y1 = maxOf(y1, ay)
                inked += ink[at]
                for (dy in -2..2) for (dx in -2..2) {
                    val nx = ax + dx; val ny = ay + dy
                    if (nx < 0 || ny < 0 || nx >= gw || ny >= gh) continue
                    val n = ny * gw + nx
                    if (ink[n] > 0 && !seen[n]) { seen[n] = true; stack.addLast(n) }
                }
            }
            val bw = (x1 - x0 + 1) * BLOCK
            val bh = (y1 - y0 + 1) * BLOCK
            val fill = inked.toFloat() / (bw.toLong() * bh)
            // A picture is big enough to see, not a thin line, mostly filled, and not the whole page (a background).
            if (bw >= w * 0.12f && bh >= w * 0.08f && fill >= 0.12f && bw * bh.toLong() < w * h.toLong() * 0.85f) {
                boxes += intArrayOf(x0 * BLOCK, y0 * BLOCK, minOf(w, (x1 + 1) * BLOCK), minOf(h, (y1 + 1) * BLOCK))
            }
        }

        return boxes
    }

    /** A short name for a PDF's pictures, so one PDF keeps one folder. */
    private fun id(s: String): String = MessageDigest.getInstance("SHA-1").digest(s.toByteArray())
        .take(8).joinToString("") { "%02x".format(it) }
}
