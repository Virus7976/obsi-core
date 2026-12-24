package app.obsi.core.time

import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** What the store knew of each time file before a git merge, by vault path (see [Before]). */
interface TimeMemo {
    fun get(path: String): Before?
    fun set(path: String, b: Before)
}

/** A [TimeMemo] kept in memory: forgotten when the app goes. */
class MapTimeMemo : TimeMemo {
    private val map = ConcurrentHashMap<String, Before>()
    override fun get(path: String): Before? = map[path]
    override fun set(path: String, b: Before) { map[path] = b }
}

/**
 * A [TimeMemo] kept in files in [dir] (the app's own storage, never the vault), so a pull that GitSync makes
 * while the app is closed is still settled against what the phone had before it. One small file per time file,
 * named by a hash of its path: the base lines, a line holding only SEP, then the mine lines. Written through a
 * temporary file and a rename, so a half-written memo is never read. Any trouble reading means no memo (the
 * merge then falls back to the fuller line), never an error.
 */
class FileTimeMemo(private val dir: File) : TimeMemo {
    private val cache = ConcurrentHashMap<String, Before>()

    private fun fileOf(path: String): File {
        val hash = MessageDigest.getInstance("SHA-1").digest(path.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        return File(dir, "$hash.txt")
    }

    override fun get(path: String): Before? {
        cache[path]?.let { return it }
        val text = runCatching { fileOf(path).takeIf { it.isFile }?.readText(Charsets.UTF_8) }.getOrNull() ?: return null
        val b = decode(text) ?: return null
        cache[path] = b
        return b
    }

    override fun set(path: String, b: Before) {
        if (cache[path] == b) return
        cache[path] = b
        runCatching {
            dir.mkdirs()
            val f = fileOf(path)
            val tmp = File(dir, f.name + ".tmp")
            tmp.writeText(encode(b), Charsets.UTF_8)
            if (!tmp.renameTo(f)) {
                f.delete()
                tmp.renameTo(f)
            }
        }
    }

    companion object {
        /** The line between base and mine. A time line never is this (they start with "-", "*" or "+"). */
        const val SEP = "\u0001"

        fun encode(b: Before): String = b.base + "\n" + SEP + "\n" + b.mine

        fun decode(text: String): Before? {
            val mark = "\n$SEP\n"
            val at = text.indexOf(mark)
            if (at < 0) return null
            return Before(text.substring(0, at), text.substring(at + mark.length))
        }
    }
}
