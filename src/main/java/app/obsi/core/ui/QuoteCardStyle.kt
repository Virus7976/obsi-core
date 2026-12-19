package app.obsi.core.ui

import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/*
 * The plain parts of a quote card: what is shared, how it looks, how big the words are and which colours a
 * picture gives. Nothing here touches Android, so the tests can check it. The drawing is in QuoteCardArt.
 */

/** One quote or highlight to share: the words and where they come from. Empty fields are left off the card. */
data class QuoteShare(
    val text: String,
    /** The film, video, article, book or lesson. */
    val title: String = "",
    /** "2024", or "2024 · S1 E2" for an episode. */
    val year: String = "",
    /** Who says it: a character, the author, or the person Find the source named. */
    val speaker: String = "",
    /** Where it is: "1:02:13" in a film or video, "p. 12" in a book. */
    val time: String = "",
    /** The poster or thumbnail, as a web address. "" when there is none. */
    val imageUrl: String = "",
    /** The web address of the source, added under the text when shared as text. */
    val link: String = "",
) {
    /** The words on one line, without the gaps a transcript leaves. */
    val words: String get() = text.trim().replace(Regex("\\s+"), " ")

    /** The title and year as one line: "The Fall Guy (2024)". */
    val titleLine: String get() = when {
        title.isBlank() -> year.trim()
        year.isBlank() -> title.trim()
        else -> "${title.trim()} (${year.trim()})"
    }

    /** What Share as text sends, and what goes with the picture: “words” — speaker, Title (year), then the link. */
    fun asText(): String {
        val from = listOf(speaker.trim(), titleLine).filter { it.isNotBlank() }.joinToString(", ")
        val line = "\u201C$words\u201D" + if (from.isBlank()) "" else " \u2014 $from"
        return if (link.isBlank()) line else "$line\n${link.trim()}"
    }
}

/** The card's shape, at the size it is shared. */
enum class CardShape(val id: String, val label: String, val width: Int, val height: Int) {
    Story("story", "Story", 1080, 1920),
    Square("square", "Square", 1080, 1080),
    Portrait("portrait", "Portrait", 1080, 1350);

    /** Width over height. */
    val ratio: Float get() = width.toFloat() / height

    /** The height for a card [w] wide, for the preview. */
    fun heightFor(w: Int): Int = (w / ratio).roundToInt()

    companion object {
        fun of(id: String?): CardShape = entries.firstOrNull { it.id == id } ?: Story
    }
}

/** The faces already in the apps: Newsreader, Atkinson, Bricolage, and the phone's own mono. */
enum class CardFont(val id: String, val label: String) {
    Serif("serif", "Serif"),
    Sans("sans", "Sans"),
    Display("display", "Display"),
    Mono("mono", "Mono");

    companion object {
        fun of(id: String?): CardFont = entries.firstOrNull { it.id == id } ?: Serif
    }
}

/** A calm background: two colours from top to bottom. The same colour twice is a plain fill. */
data class CardPreset(val id: String, val label: String, val top: Int, val bottom: Int)

/** What the background really is once the picture and its colours are known. */
sealed interface CardFill {
    /** The picture, blurred and darkened. */
    data object Picture : CardFill
    data class Paint(val top: Int, val bottom: Int) : CardFill
}

/** The background choices, by id: "blur", "poster:0", "preset:ink", "light", "dark". */
object CardBackgrounds {
    const val BLUR = "blur"
    const val LIGHT = "light"
    const val DARK = "dark"
    /** The app's own colours, worked out from its theme when the card is drawn. */
    const val THEME = "preset:theme"

    const val PAPER = 0xFFF5F1EB.toInt()
    const val NIGHT = 0xFF171512.toInt()

    val presets: List<CardPreset> = listOf(
        CardPreset("preset:ink", "Ink", 0xFF1E1B18.toInt(), 0xFF3A342D.toInt()),
        CardPreset("preset:plum", "Plum", 0xFF221A2B.toInt(), 0xFF4A3A5C.toInt()),
        CardPreset("preset:moss", "Moss", 0xFF19231D.toInt(), 0xFF35493C.toInt()),
        CardPreset("preset:clay", "Clay", 0xFF34241D.toInt(), 0xFF6B4B3B.toInt()),
        CardPreset("preset:sand", "Sand", 0xFFF3ECE0.toInt(), 0xFFE1D2BA.toInt()),
    )

    fun poster(i: Int) = "poster:$i"

    fun posterIndex(id: String): Int? = if (id.startsWith("poster:")) id.removePrefix("poster:").toIntOrNull() else null

    /**
     * What [id] draws as. A choice that needs a picture falls back when there is none, so a style kept from a
     * film still works on a book: the blur becomes the first picture colour, or the dark plain.
     * [theme] is the app's colour for [THEME].
     */
    fun resolve(id: String, hasPicture: Boolean, palette: List<Int>, theme: Int): CardFill {
        fun fromColour(c: Int) = CardFill.Paint(CardColors.mix(c, 0xFF000000.toInt(), 0.30f), CardColors.mix(c, 0xFF000000.toInt(), 0.62f))
        val dark = CardFill.Paint(NIGHT, NIGHT)
        return when {
            id == BLUR -> when {
                hasPicture -> CardFill.Picture
                palette.isNotEmpty() -> fromColour(palette[0])
                else -> dark
            }
            id == LIGHT -> CardFill.Paint(PAPER, PAPER)
            id == DARK -> dark
            id == THEME -> fromColour(theme)
            posterIndex(id) != null -> palette.getOrNull(posterIndex(id)!!)?.let(::fromColour) ?: palette.firstOrNull()?.let(::fromColour) ?: dark
            else -> presets.firstOrNull { it.id == id }?.let { CardFill.Paint(it.top, it.bottom) } ?: dark
        }
    }
}

/** How a card looks. Kept per app, so the next card starts where the last one ended. */
data class CardStyle(
    val background: String = CardBackgrounds.BLUR,
    val font: CardFont = CardFont.Serif,
    /** 0 to 1: how large the words may grow. Long quotes still shrink to fit. */
    val size: Float = 0.6f,
    val centred: Boolean = true,
    val marks: Boolean = true,
    val showTitle: Boolean = true,
    val showSpeaker: Boolean = true,
    val showTime: Boolean = false,
    val showWordmark: Boolean = true,
    val shape: CardShape = CardShape.Story,
) {
    /** One line for the app's settings: "bg=blur;font=serif;size=60;…". */
    fun encode(): String = listOf(
        "bg" to background,
        "font" to font.id,
        "size" to (size.coerceIn(0f, 1f) * 100).roundToInt().toString(),
        "align" to if (centred) "centre" else "left",
        "marks" to bit(marks),
        "title" to bit(showTitle),
        "speaker" to bit(showSpeaker),
        "time" to bit(showTime),
        "brand" to bit(showWordmark),
        "shape" to shape.id,
    ).joinToString(";") { (k, v) -> "$k=$v" }

    companion object {
        private fun bit(b: Boolean) = if (b) "1" else "0"

        /** The style [encode] wrote. Anything missing or not understood keeps its usual value. */
        fun decode(s: String?): CardStyle {
            if (s.isNullOrBlank()) return CardStyle()
            val m = s.split(';').mapNotNull { part ->
                val i = part.indexOf('=')
                if (i <= 0) null else part.substring(0, i).trim() to part.substring(i + 1).trim()
            }.toMap()
            val d = CardStyle()
            fun flag(k: String, def: Boolean) = when (m[k]) { "1" -> true; "0" -> false; else -> def }
            return CardStyle(
                background = m["bg"]?.takeIf { it.isNotBlank() && ';' !in it } ?: d.background,
                font = CardFont.of(m["font"]),
                size = m["size"]?.toIntOrNull()?.let { (it / 100f).coerceIn(0f, 1f) } ?: d.size,
                centred = when (m["align"]) { "left" -> false; "centre" -> true; else -> d.centred },
                marks = flag("marks", d.marks),
                showTitle = flag("title", d.showTitle),
                showSpeaker = flag("speaker", d.showSpeaker),
                showTime = flag("time", d.showTime),
                showWordmark = flag("brand", d.showWordmark),
                shape = CardShape.of(m["shape"]),
            )
        }
    }
}

/** The size of the words. Sizes are pixels on a card 1080 wide; the drawing scales them for other widths. */
object CardFit {
    /** The smallest and largest the slider allows. */
    const val SMALLEST_MAX = 56f
    const val LARGEST_MAX = 132f
    /** Under this the words are hard to read, so they only go smaller when they would not fit at all. */
    const val MIN = 36f
    /** The very least: a quote this long fills the card in small type, but is never cut off. */
    const val FLOOR = 16f

    /** The largest size the slider at [slider] (0 to 1) allows. */
    fun maxFor(slider: Float): Float = SMALLEST_MAX + (LARGEST_MAX - SMALLEST_MAX) * slider.coerceIn(0f, 1f)

    /**
     * The largest size from [max] down, in steps of [step], that [fits]. Under [min] it keeps going down to
     * [floor], so a long quote gets small rather than cut. At [floor] it stops, whether it fits or not.
     */
    fun size(max: Float, min: Float = MIN, floor: Float = FLOOR, step: Float = 2f, fits: (Float) -> Boolean): Float {
        val top = maxOf(max, floor)
        var s = top
        while (s >= minOf(min, top)) {
            if (fits(s)) return s
            s -= step
        }
        // Finer steps down here, where each step is a bigger share of the size.
        val fine = step / 2f
        s = minOf(min, top) - fine
        while (s > floor) {
            if (fits(s)) return s
            s -= fine
        }
        return floor
    }
}

/** Colour arithmetic on ARGB ints, with no Android in it. */
object CardColors {
    private fun ch(c: Int, shift: Int) = (c shr shift) and 0xFF

    /** [a] moved [t] (0 to 1) of the way to [b]. Opaque. */
    fun mix(a: Int, b: Int, t: Float): Int {
        val k = t.coerceIn(0f, 1f)
        fun one(shift: Int) = (ch(a, shift) + (ch(b, shift) - ch(a, shift)) * k).roundToInt().coerceIn(0, 255)
        return (0xFF shl 24) or (one(16) shl 16) or (one(8) shl 8) or one(0)
    }

    /** How light a colour looks, 0 (black) to 1 (white). */
    fun luminance(c: Int): Float {
        fun lin(v: Int): Double { val x = v / 255.0; return if (x <= 0.03928) x / 12.92 else ((x + 0.055) / 1.055).pow(2.4) }
        return (0.2126 * lin(ch(c, 16)) + 0.7152 * lin(ch(c, 8)) + 0.0722 * lin(ch(c, 0))).toFloat()
    }

    /** Ink for words on [bg]: near black on a light background, near white on a dark one. */
    fun inkOn(bg: Int): Int = if (luminance(bg) > 0.36f) 0xFF1C1917.toInt() else 0xFFF5F1EB.toInt()

    /** [c] at [alpha] (0 to 1). */
    fun faded(c: Int, alpha: Float): Int = (c and 0x00FFFFFF) or ((alpha.coerceIn(0f, 1f) * 255).roundToInt() shl 24)

    private fun saturation(c: Int): Float {
        val r = ch(c, 16); val g = ch(c, 8); val b = ch(c, 0)
        val mx = maxOf(r, g, b); val mn = minOf(r, g, b)
        return if (mx == 0) 0f else (mx - mn) / mx.toFloat()
    }

    private fun distance(a: Int, b: Int): Double {
        val dr = (ch(a, 16) - ch(b, 16)).toDouble(); val dg = (ch(a, 8) - ch(b, 8)).toDouble(); val db = (ch(a, 0) - ch(b, 0)).toDouble()
        return sqrt(dr * dr + dg * dg + db * db)
    }

    /**
     * Up to [max] colours a picture is made of, the main one first, then the most colourful ones that look
     * clearly different. [pixels] is a small copy of the picture (32 by 32 is plenty).
     */
    fun palette(pixels: IntArray, max: Int = 3): List<Int> {
        if (pixels.isEmpty() || max <= 0) return emptyList()
        // Buckets of similar colour, 4 bits a channel. Each keeps its count and the sum of its pixels.
        val count = IntArray(4096); val sr = LongArray(4096); val sg = LongArray(4096); val sb = LongArray(4096)
        for (p in pixels) {
            if ((p ushr 24) < 128) continue
            val r = ch(p, 16); val g = ch(p, 8); val b = ch(p, 0)
            val k = ((r shr 4) shl 8) or ((g shr 4) shl 4) or (b shr 4)
            count[k]++; sr[k] += r.toLong(); sg[k] += g.toLong(); sb[k] += b.toLong()
        }
        val buckets = (0 until 4096).filter { count[it] > 0 }.map { k ->
            val n = count[k]
            val c = (0xFF shl 24) or ((sr[k] / n).toInt() shl 16) or ((sg[k] / n).toInt() shl 8) or (sb[k] / n).toInt()
            c to n
        }
        if (buckets.isEmpty()) return emptyList()
        val out = mutableListOf(buckets.maxByOrNull { it.second }!!.first)
        // Then colour counts more than size, so a small red title beats a big grey sky.
        val rest = buckets.sortedByDescending { (c, n) -> n * (0.25 + saturation(c)) }
        for ((c, _) in rest) {
            if (out.size >= max) break
            if (out.all { distance(it, c) > 64.0 }) out += c
        }
        return out
    }
}
