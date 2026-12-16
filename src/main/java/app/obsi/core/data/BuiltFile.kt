package app.obsi.core.data

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest

/**
 * A built page ([ArticleDoc.Built]) saved to a file and read back. Reading a whole Bible back takes a
 * fraction of a second; building it again from its HTML took 20.
 */
internal object BuiltFile {
    private const val MAGIC = 0x4F425046 // "OBPF"
    private const val VER = 1

    /** How many pages are kept. The oldest opened goes first. */
    private const val KEEP = 12

    fun name(key: String): String =
        MessageDigest.getInstance("SHA-1").digest(key.toByteArray()).joinToString("") { "%02x".format(it) } + ".page"

    fun write(file: File, b: ArticleDoc.Built) {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            DataOutputStream(BufferedOutputStream(tmp.outputStream(), 1 shl 16)).use { o ->
                o.writeInt(MAGIC); o.writeInt(VER)
                val d = b.doc
                bytes(o, d.text.toByteArray(Charsets.UTF_8))
                val wb = ByteBuffer.allocate(d.words.size * 17)
                for (w in d.words) { wb.putDouble(w.start); wb.putInt(w.charStart); wb.putInt(w.charEnd); wb.put(if (w.noise) 1 else 0) }
                o.writeInt(d.words.size); o.write(wb.array())
                o.writeInt(d.paras.size)
                for (p in d.paras) { o.writeInt(p.charStart); o.writeInt(p.charEnd); o.writeDouble(p.startSec); o.writeInt(p.firstWord); o.writeInt(p.lastWord) }
                ranges(o, d.headings); ranges(o, d.stamps); ranges(o, d.skip)
                o.writeInt(b.styles.size)
                for (st in b.styles) { o.writeInt(st.range.first); o.writeInt(st.range.last); o.writeUTF(st.kind); o.writeUTF(st.href); o.writeInt(st.level) }
                o.writeInt(b.images.size)
                for ((at, src) in b.images) { o.writeInt(at); o.writeUTF(src) }
                o.writeInt(b.anchors.size)
                for ((k, v) in b.anchors) { o.writeUTF(k); o.writeInt(v) }
                o.writeInt(MAGIC)
            }
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
            file.parentFile?.listFiles { f -> f.name.endsWith(".page") }?.sortedByDescending { it.lastModified() }?.drop(KEEP)?.forEach { it.delete() }
        }
    }

    fun read(file: File): ArticleDoc.Built? {
        if (!file.isFile) return null
        return runCatching {
            DataInputStream(BufferedInputStream(file.inputStream(), 1 shl 16)).use { i ->
                if (i.readInt() != MAGIC || i.readInt() != VER) return null
                val text = String(bytes(i), Charsets.UTF_8)
                val nw = i.readInt()
                val wb = ByteBuffer.wrap(ByteArray(nw * 17).also { i.readFully(it) })
                val words = ArrayList<Word>(nw)
                repeat(nw) { words += Word(wb.getDouble(), wb.getInt(), wb.getInt(), wb.get() == 1.toByte()) }
                val np = i.readInt()
                val paras = ArrayList<Para>(np)
                repeat(np) { paras += Para(i.readInt(), i.readInt(), i.readDouble(), i.readInt(), i.readInt()) }
                val headings = ranges(i); val stamps = ranges(i); val skip = ranges(i)
                val ns = i.readInt()
                val styles = ArrayList<Styled>(ns)
                repeat(ns) { styles += Styled(i.readInt()..i.readInt(), i.readUTF(), i.readUTF(), i.readInt()) }
                val ni = i.readInt()
                val images = ArrayList<Pair<Int, String>>(ni)
                repeat(ni) { images += i.readInt() to i.readUTF() }
                val na = i.readInt()
                val anchors = HashMap<String, Int>(na * 2)
                repeat(na) { anchors[i.readUTF()] = i.readInt() }
                if (i.readInt() != MAGIC) return null
                ArticleDoc.Built(TranscriptDoc(text, words, paras, headings, stamps, skip), styles, images, anchors)
            }
        }.getOrNull()
    }

    private fun bytes(o: DataOutputStream, b: ByteArray) { o.writeInt(b.size); o.write(b) }
    private fun bytes(i: DataInputStream): ByteArray = ByteArray(i.readInt()).also { i.readFully(it) }
    private fun ranges(o: DataOutputStream, r: List<IntRange>) { o.writeInt(r.size); for (x in r) { o.writeInt(x.first); o.writeInt(x.last) } }
    private fun ranges(i: DataInputStream): List<IntRange> { val n = i.readInt(); return List(n) { i.readInt()..i.readInt() } }
}
