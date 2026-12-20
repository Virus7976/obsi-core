package app.obsi.core.movie

import app.obsi.core.data.Highlight
import app.obsi.core.data.Highlights

/**
 * Save scene: a picture of the moment you are watching, kept with the line said then, in the movie's note.
 * These are the parts with no Android in them, so they are unit tested. The work is in [SceneSaver]; the
 * screen grab is in SceneActivity and SceneCaptureService.
 *
 * Only the real frame is ever kept (Jake: a stand-in picture is of no use). Where it comes from, best first:
 * 1. [Source.FRAME]: the exact frame, read from the movie's own file or stream at its place, when the player
 *    tells where the movie is (a link in its media session). Works offline for a file.
 * 2. [Source.SCREEN]: one screen grab, when the movie plays on this phone and no link is told. Android asks
 *    each time. Never a recording: one picture, then the grab ends.
 * With neither (a cast to a TV that gives no link, a TV heard by the mic), there is no Save scene at all.
 */
object Scenes {
    enum class Source { FRAME, SCREEN }

    /**
     * The sources to try, best first. [hasUri]: the player told a link the phone can read, and the place is
     * known. [onThisPhone]: the movie plays on this phone's screen, not cast. Empty: no real frame can be had,
     * so Save scene is not offered.
     */
    fun plan(hasUri: Boolean, onThisPhone: Boolean): List<Source> = buildList {
        if (hasUri) add(Source.FRAME)
        if (onThisPhone) add(Source.SCREEN)
    }

    // ---------- the link to the movie ----------

    private val pictureEnd = Regex("""\.(jpe?g|png|webp|gif|bmp|svg)(\?.*)?$""", RegexOption.IGNORE_CASE)
    // Playlists of many small pieces: the frame reader cannot open them.
    private val playlistEnd = Regex("""\.(m3u8?|mpd|ism)(/|\?.*)?$""", RegexOption.IGNORE_CASE)
    private val pictureKey = Regex("art|icon|image|thumb|poster|cover|logo", RegexOption.IGNORE_CASE)

    /**
     * The movie's own file or stream among what a player tells, as (name, value): the first value that is a
     * web, file or content link, not a picture (the cover art) and not a playlist of pieces (HLS, DASH),
     * under a name that is not about art. Null when none is.
     */
    fun pickUri(told: List<Pair<String, String>>): String? = told.firstNotNullOfOrNull { (k, v0) ->
        val v = v0.trim()
        val scheme = v.substringBefore(':', "").lowercase()
        when {
            scheme !in setOf("http", "https", "file", "content") -> null
            pictureKey.containsMatchIn(k) -> null
            pictureEnd.containsMatchIn(v.substringBefore('#')) -> null
            playlistEnd.containsMatchIn(v.substringBefore('#')) -> null
            else -> v
        }
    }

    /** True when the movie plays on this phone: followed from a player here, and that player is not casting. */
    fun onThisPhone(mode: String, remote: Boolean): Boolean = mode == Movies.PHONE && !remote

    // ---------- the picture's size ----------

    /** The longest side a scene is kept at. */
    const val MAX_EDGE = 1280
    /** What a scene should weigh at most: the vault is a git repo, so pictures stay small. */
    const val TARGET_BYTES = 200_000

    /** One try at writing the picture: its longest side and its WebP quality. */
    data class Step(val edge: Int, val quality: Int)

    /** The tries, in order, until one is at most [TARGET_BYTES]: lower quality first, then smaller. */
    val steps = listOf(Step(1280, 75), Step(1280, 65), Step(1280, 55), Step(960, 60), Step(960, 50), Step(720, 50))

    /** [w] x [h] made to fit in [edge] on its longest side, the same shape, never made bigger. At least 1 x 1. */
    fun fit(w: Int, h: Int, edge: Int = MAX_EDGE): Pair<Int, Int> {
        if (w <= 0 || h <= 0) return 1 to 1
        val long = maxOf(w, h)
        if (long <= edge) return w to h
        val k = edge.toDouble() / long
        return maxOf(1, Math.round(w * k).toInt()) to maxOf(1, Math.round(h * k).toInt())
    }

    // ---------- cropping a screen grab ----------

    /**
     * The part of a [w] x [h] screen grab to keep, as left, top, right, bottom (right and bottom not kept).
     * [rowDark] and [colDark] say which rows and columns are black (letterbox bars). Upright ([portrait]), the
     * status bar ([topInset]) and the buttons bar ([bottomInset]) are taken off first: a player shows them
     * there. Then black bars are taken off, but only in pairs of about the same size, as a letterbox has them,
     * so a dark sky at the top of a scene stays. Null when nearly all of it is black: a protected player
     * (Netflix and the like) grabs as black, and that is no scene.
     */
    fun cropRect(w: Int, h: Int, rowDark: BooleanArray, colDark: BooleanArray, topInset: Int, bottomInset: Int, portrait: Boolean): IntArray? {
        if (w <= 0 || h <= 0 || rowDark.size != h || colDark.size != w) return null
        var top = if (portrait) topInset.coerceIn(0, h / 3) else 0
        var bottom = if (portrait) h - bottomInset.coerceIn(0, h / 3) else h
        val lit = (top until bottom).count { !rowDark[it] }
        if (lit < (bottom - top) * 0.03) return null
        // Black bands at the top and bottom of what is left.
        var t = top
        while (t < bottom && rowDark[t]) t++
        var b = bottom
        while (b > t && rowDark[b - 1]) b--
        if (paired(t - top, bottom - b, h)) { top = t; bottom = b }
        var left = 0
        var right = w
        var l = 0
        while (l < w && colDark[l]) l++
        var r = w
        while (r > l && colDark[r - 1]) r--
        if (paired(l, w - r, w)) { left = l; right = r }
        // Too little left: keep it all rather than a sliver.
        if (right - left < w / 4 || bottom - top < h / 4) return intArrayOf(0, if (portrait) topInset.coerceIn(0, h / 3) else 0, w, if (portrait) h - bottomInset.coerceIn(0, h / 3) else h)
        return intArrayOf(left, top, right, bottom)
    }

    /** Two bars that look like a letterbox: both there, and within a tenth of the side of each other. */
    private fun paired(a: Int, b: Int, side: Int): Boolean = a > 0 && b > 0 && kotlin.math.abs(a - b) <= side / 10

    // ---------- the file ----------

    /** The picture's file name: the film, its year, the place in it, like "heat-1995-1-23-45.webp". */
    fun fileName(title: String, year: Int, posSec: Double): String {
        val slug = title.lowercase().replace(Regex("""[^\p{L}\p{N}]+"""), "-").trim('-')
            .let { java.text.Normalizer.normalize(it, java.text.Normalizer.Form.NFD).replace(Regex("""\p{M}+"""), "") }
            .replace(Regex("""[^a-z0-9-]+"""), "").replace(Regex("-+"), "-").trim('-').take(40).trim('-').ifBlank { "movie" }
        val y = if (year > 0) "-$year" else ""
        val at = if (posSec >= 0) "-" + movieTime(posSec).replace(':', '-') else ""
        return "$slug$y$at.webp"
    }

    /** [name], or "name-2.webp", "name-3.webp"… : the first one [taken] says is free. */
    fun freeName(name: String, taken: (String) -> Boolean): String {
        if (!taken(name)) return name
        val base = name.removeSuffix(".webp")
        return (2..999).map { "$base-$it.webp" }.firstOrNull { !taken(it) } ?: "$base-${System.currentTimeMillis()}.webp"
    }

    // ---------- into the quotes ----------

    /**
     * The line said at the moment, ready to keep: its words, start and end in movie time. Null in a quiet
     * part. Made by [SceneSaver] from the subtitles, the way Mark quote finds its line.
     */
    data class Line(val text: String, val startSec: Double, val endSec: Double)

    /** What saving a scene did to the quotes: the new list, the quote with the picture, and that quote before (null: it is new). */
    data class Attached(val quotes: List<Highlight>, val id: String, val before: Highlight?)

    /**
     * [quotes] with the picture [path] kept at the moment [posSec]. With a [line]: on the quote of that line
     * when it is saved already, else on a new quote of it. With no line (a quiet part): a picture alone at
     * [posSec]. [made]: quotes made by this same tap (Quote and scene), so an undo takes them out whole.
     */
    fun attach(
        quotes: List<Highlight>, line: Line?, posSec: Double, path: String, color: Int, now: Long, newId: String,
        made: Set<String> = emptySet(),
    ): Attached {
        if (line != null) {
            val at = quotes.indexOfFirst { !it.picture && kotlin.math.abs(it.startSec - line.startSec) < 0.01 }
            if (at >= 0) {
                val q = quotes[at]
                val next = quotes.toMutableList().also { it[at] = q.copy(pictures = (q.pictures + path).distinct()) }
                return Attached(next, q.id, if (q.id in made) null else q)
            }
            val q = Highlight(id = newId, startSec = line.startSec, endSec = line.endSec, text = line.text, color = color, createdAt = now, pictures = listOf(path))
            return Attached(quotes + q, newId, null)
        }
        val at = posSec.coerceAtLeast(0.0)
        val q = Highlight(id = newId, startSec = at, endSec = at, text = Highlights.PICTURE_TEXT, color = color, createdAt = now, pictures = listOf(path), picture = true)
        return Attached(quotes + q, newId, null)
    }

    /** [quotes] with a scene saved by [a] taken back: the quote as it was, or gone when it was new. */
    fun undo(quotes: List<Highlight>, a: Attached): List<Highlight> =
        if (a.before == null) quotes.filterNot { it.id == a.id } else quotes.map { if (it.id == a.id) a.before else it }

    /** [quotes] without the picture [path] on quote [id]. A picture alone goes with its picture; a quote stays. */
    fun removePicture(quotes: List<Highlight>, id: String, path: String): List<Highlight> = quotes.mapNotNull { h ->
        when {
            h.id != id -> h
            h.picture -> null
            else -> h.copy(pictures = h.pictures - path)
        }
    }

    /** The scenes of a movie, as (quote, picture), in movie order. */
    fun of(quotes: List<Highlight>): List<Pair<Highlight, String>> =
        quotes.sortedBy { quoteOrder(it.startSec) }.flatMap { h -> h.pictures.filter { it.endsWith(".webp") }.map { h to it } }
}
