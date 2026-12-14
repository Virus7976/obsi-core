package app.obsi.core.search

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.Normalizer

/*
 * Meaning vectors on the phone, with no AI: the same small "static" model as the Clips plugin (Model2Vec
 * potion-base-4M, MIT). Each word piece has a fixed list of 128 numbers. A text's vector is the mean of its
 * pieces' lists, made unit length. Texts close in meaning have vectors that point the same way.
 * A copy of src/embed.ts, so the apps and Obsidian find the same things.
 */

/** The model as it is kept: one scale per row and 8-bit numbers, a quarter of the download's size. */
class Packed(val rows: Int, val dim: Int, val scales: FloatArray, val q: ByteArray)

object Embed {
    private const val MAGIC = 0x314d4c43 // "CLM1"

    /** Reads the one F32 table in a .safetensors file: rows, dim and its numbers. */
    fun readSafetensors(buf: ByteArray): Triple<Int, Int, FloatArray> {
        val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
        val headLen = bb.getLong(0).toInt()
        val head = app.obsi.core.ai.Ai.json.parseToJsonElement(String(buf, 8, headLen, Charsets.UTF_8)) as kotlinx.serialization.json.JsonObject
        val t = head.entries.firstOrNull { (k, v) ->
            k != "__metadata__" && (v as? kotlinx.serialization.json.JsonObject)?.get("dtype")?.toString()?.trim('"') == "F32"
        }?.value as? kotlinx.serialization.json.JsonObject ?: error("The model file has no table.")
        val shape = (t["shape"] as kotlinx.serialization.json.JsonArray).map { it.toString().toInt() }
        val offs = (t["data_offsets"] as kotlinx.serialization.json.JsonArray).map { it.toString().toLong() }
        val rows = shape[0]; val dim = shape[1]
        val start = 8 + headLen + offs[0].toInt()
        val data = FloatArray(rows * dim)
        bb.position(start)
        bb.asFloatBuffer().get(data)
        return Triple(rows, dim, data)
    }

    /** Makes the small 8-bit copy, the same bytes Clips makes. */
    fun pack(rows: Int, dim: Int, data: FloatArray): ByteArray {
        val out = ByteBuffer.allocate(12 + rows * 4 + rows * dim).order(ByteOrder.LITTLE_ENDIAN)
        out.putInt(MAGIC); out.putInt(rows); out.putInt(dim)
        val scales = FloatArray(rows)
        val q = ByteArray(rows * dim)
        for (r in 0 until rows) {
            // In doubles, as JavaScript does it, so the bytes are the same as Clips makes.
            var max = 0.0
            for (d in 0 until dim) max = maxOf(max, kotlin.math.abs(data[r * dim + d].toDouble()))
            val s = if (max / 127 == 0.0) 1.0 else max / 127
            scales[r] = s.toFloat()
            for (d in 0 until dim) q[r * dim + d] = jsRound(data[r * dim + d] / s).toByte()
        }
        for (s in scales) out.putFloat(s)
        out.put(q)
        return out.array()
    }

    /** Math.round as JavaScript does it: halves go up. */
    private fun jsRound(x: Double): Int = kotlin.math.floor(x + 0.5).toInt()

    fun unpack(buf: ByteArray): Packed {
        val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
        if (bb.getInt(0) != MAGIC) error("The meaning model file is not right.")
        val rows = bb.getInt(4); val dim = bb.getInt(8)
        if (buf.size != 12 + rows * 4 + rows * dim) error("The meaning model file is cut short.")
        val scales = FloatArray(rows)
        bb.position(12)
        bb.asFloatBuffer().get(scales)
        return Packed(rows, dim, scales, buf.copyOfRange(12 + rows * 4, buf.size))
    }

    /** How close two unit vectors are: 1 is the same meaning, 0 unrelated. */
    fun similarity(a: FloatArray, b: FloatArray): Float {
        var s = 0f
        for (i in a.indices) s += a[i] * b[i]
        return s
    }
}

/** BERT's uncased word pieces, the way the model was made: lowercase, no accents, punctuation on its own. */
class WordPiece(vocab: List<String>) {
    private val ids = HashMap<String, Int>()
    private val unk: Int

    init {
        vocab.forEachIndexed { i, w -> if (w.isNotEmpty() && w !in ids) ids[w] = i }
        unk = ids["[UNK]"] ?: -1
    }

    val size get() = ids.size

    private fun isPunct(c: Int): Boolean {
        if (c in 33..47 || c in 58..64 || c in 91..96 || c in 123..126) return true
        return when (Character.getType(c).toByte()) {
            Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION, Character.START_PUNCTUATION, Character.END_PUNCTUATION,
            Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION, Character.OTHER_PUNCTUATION -> true
            else -> false
        }
    }

    private fun isCjk(c: Int) =
        c in 0x4e00..0x9fff || c in 0x3400..0x4dbf || c in 0x20000..0x2a6df || c in 0x2a700..0x2b81f || c in 0x2b820..0x2ceaf ||
            c in 0xf900..0xfaff || c in 0x2f800..0x2fa1f

    private fun isSpace(c: Int) = c == 0x20 || c in 0x09..0x0d || c == 0xa0 || c == 0x1680 || c in 0x2000..0x200a ||
        c == 0x2028 || c == 0x2029 || c == 0x202f || c == 0x205f || c == 0x3000 || c == 0xfeff

    /** Words of the text, before they are cut into pieces. */
    fun words(text: String): List<String> {
        val clean = StringBuilder()
        var i = 0
        while (i < text.length) {
            val c = text.codePointAt(i)
            i += Character.charCount(c)
            val type = Character.getType(c).toByte()
            if (c == 0 || c == 0xfffd || ((type == Character.CONTROL || type == Character.FORMAT) && c != 9 && c != 10 && c != 13)) continue
            when {
                isSpace(c) -> clean.append(' ')
                isCjk(c) -> clean.append(' ').appendCodePoint(c).append(' ')
                else -> clean.appendCodePoint(c)
            }
        }
        val low = Normalizer.normalize(clean.toString().lowercase(), Normalizer.Form.NFD)
        val noMarks = StringBuilder()
        var j = 0
        while (j < low.length) {
            val c = low.codePointAt(j)
            j += Character.charCount(c)
            if (Character.getType(c).toByte() != Character.NON_SPACING_MARK) noMarks.appendCodePoint(c)
        }
        val out = ArrayList<String>()
        for (part in noMarks.toString().split(' ')) {
            if (part.isEmpty()) continue
            val cur = StringBuilder()
            var k = 0
            while (k < part.length) {
                val c = part.codePointAt(k)
                k += Character.charCount(c)
                if (isPunct(c)) {
                    if (cur.isNotEmpty()) out.add(cur.toString())
                    out.add(String(Character.toChars(c)))
                    cur.setLength(0)
                } else cur.appendCodePoint(c)
            }
            if (cur.isNotEmpty()) out.add(cur.toString())
        }
        return out
    }

    private val digits = Regex("^[0-9]+$")

    /** Piece numbers for the text. Words it cannot cut, and numbers, are left out. */
    fun encode(text: String, max: Int = Int.MAX_VALUE): List<Int> {
        val out = ArrayList<Int>()
        for (w in words(text)) {
            if (out.size >= max) break
            val chars = w.codePoints().toArray()
            // Numbers, like a year or a page, say nothing about meaning.
            if (chars.size > 100 || digits.matches(w)) continue
            val pieces = ArrayList<Int>()
            var start = 0
            var bad = false
            while (start < chars.size) {
                var end = chars.size
                var found = -1
                while (start < end) {
                    val sub = (if (start > 0) "##" else "") + String(chars, start, end - start)
                    val id = ids[sub]
                    if (id != null) { found = id; break }
                    end--
                }
                if (found < 0) { bad = true; break }
                pieces.add(found)
                start = end
            }
            if (!bad) for (p in pieces) if (p != unk) out.add(p)
        }
        return if (out.size > max) out.subList(0, max) else out
    }
}

class StaticModel(private val m: Packed, val pieces: WordPiece) {
    val dim = m.dim

    /** The text's meaning vector, unit length. Null when no word is known. */
    fun embed(text: String, maxPieces: Int = 2048): FloatArray? {
        val ids = pieces.encode(text, maxPieces)
        val v = FloatArray(dim)
        var n = 0
        for (id in ids) {
            if (id >= m.rows) continue
            val s = m.scales[id]
            val o = id * dim
            for (d in 0 until dim) v[d] += m.q[o + d] * s
            n++
        }
        if (n == 0) return null
        var len = 0.0
        for (d in 0 until dim) len += (v[d] * v[d]).toDouble()
        val l = kotlin.math.sqrt(len).toFloat()
        if (l == 0f) return null
        for (d in 0 until dim) v[d] /= l
        return v
    }
}
