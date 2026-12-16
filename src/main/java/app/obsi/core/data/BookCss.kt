package app.obsi.core.data

import org.jsoup.nodes.Element

/**
 * The part of a book's CSS that changes how its words read: italic, bold, raised or lowered (verse and
 * note numbers), big (a chapter number), and hidden. Many books put these in a class, like
 * `<span class="verse-num">`, and not in a tag, so without this a verse number read as a plain word.
 * Only simple rules are used: `.name` and `tag.name`. A rule inside `@media` is left out, since it may
 * be for another screen.
 */
internal class BookCss private constructor(private val rules: List<Pair<Set<String>, Look>>) {
    data class Look(
        val italic: Boolean? = null,
        val bold: Boolean? = null,
        /** "super" or "sub", or null. */
        val raise: String? = null,
        val hidden: Boolean = false,
        val big: Boolean = false,
        /** No space above or below: one line of a poem, with the next line right under it. */
        val tight: Boolean? = null,
        /** How far in it starts, in em. */
        val indent: Double? = null,
    ) {
        operator fun plus(o: Look) = Look(o.italic ?: italic, o.bold ?: bold, o.raise ?: raise, hidden || o.hidden, big || o.big, o.tight ?: tight, o.indent ?: indent)
        val isEmpty get() = italic == null && bold == null && raise == null && !hidden && !big && tight == null && indent == null
    }

    val isEmpty get() = rules.isEmpty()

    /** What the classes of [e] and its own style="" give it. */
    fun lookOf(e: Element): Look {
        var look = Look()
        val names = e.classNames()
        if (names.isNotEmpty()) for ((need, l) in rules) if (names.containsAll(need)) look += l
        val inline = e.attr("style")
        if (inline.isNotBlank()) look += parseDecls(inline)
        return look
    }

    companion object {
        val NONE = BookCss(emptyList())

        fun parse(css: String): BookCss {
            if (css.isBlank()) return NONE
            val text = dropAtBlocks(css.replace(Regex("(?s)/\\*.*?\\*/"), ""))
            val out = ArrayList<Pair<Set<String>, Look>>()
            for (m in Regex("([^{}]+)\\{([^{}]*)\\}").findAll(text)) {
                val look = parseDecls(m.groupValues[2])
                if (look.isEmpty) continue
                for (sel in m.groupValues[1].split(',')) {
                    val s = sel.trim()
                    // Only "tag.name" and ".name.other": no ids, no "a b" or "a > b", no ":hover".
                    val mm = Regex("^[a-zA-Z0-9]*((?:\\.[A-Za-z0-9_-]+)+)$").find(s) ?: continue
                    out += mm.groupValues[1].split('.').filter { it.isNotEmpty() }.toSet() to look
                }
            }
            return BookCss(out)
        }

        /** Removes `@media { ... }` and other at-blocks with rules inside them. */
        private fun dropAtBlocks(css: String): String {
            val sb = StringBuilder()
            var i = 0
            while (i < css.length) {
                val at = css.indexOf('@', i)
                if (at < 0) { sb.append(css, i, css.length); break }
                sb.append(css, i, at)
                val brace = css.indexOf('{', at)
                val semi = css.indexOf(';', at)
                if (brace < 0 || (semi in 0 until brace)) { i = if (semi < 0) css.length else semi + 1; continue }
                var depth = 0
                var j = brace
                while (j < css.length) {
                    if (css[j] == '{') depth++ else if (css[j] == '}') { depth--; if (depth == 0) break }
                    j++
                }
                i = j + 1
            }
            return sb.toString()
        }

        internal fun parseDecls(block: String): Look {
            var look = Look()
            var top: Double? = null
            var bottom: Double? = null
            var firstLine = 0.0
            for (d in block.split(';')) {
                val k = d.substringBefore(':', "").trim().lowercase()
                val v = d.substringAfter(':', "").replace("!important", "").trim().lowercase()
                if (k.isEmpty() || v.isEmpty()) continue
                when (k) {
                    "font-style" -> look = look.copy(italic = v == "italic" || v == "oblique")
                    "font-weight" -> look = look.copy(bold = v == "bold" || v == "bolder" || (v.toIntOrNull() ?: 0) >= 600)
                    "vertical-align" -> when (v) {
                        "super", "top", "text-top" -> look = look.copy(raise = "super")
                        "sub", "bottom", "text-bottom" -> look = look.copy(raise = "sub")
                    }
                    "display" -> if (v == "none") look = look.copy(hidden = true)
                    "visibility" -> if (v == "hidden") look = look.copy(hidden = true)
                    "font-size" -> if (isBig(v)) look = look.copy(big = true)
                    "margin" -> {
                        val p = v.split(Regex("\\s+")).map(::length)
                        top = p.getOrNull(0); bottom = p.getOrNull(2) ?: top
                        val left = p.getOrNull(3) ?: p.getOrNull(1) ?: top
                        if (left != null) look = look.copy(indent = left)
                    }
                    "text-indent" -> firstLine = length(v) ?: 0.0
                    "margin-top" -> top = length(v)
                    "margin-bottom" -> bottom = length(v)
                    "margin-left", "padding-left" -> length(v)?.let { look = look.copy(indent = it) }
                }
            }
            // A paragraph set in on its first line is prose: its gap stays, or paragraphs would run together.
            if (top != null && bottom != null) look = look.copy(tight = top <= 0.2 && bottom <= 0.2 && firstLine <= 0.0)
            return look
        }

        /** A length in em: "0", "1.5em", "12px" (16px to an em), "5%" (of a line, near 2em a 10%). Null if unknown. */
        private fun length(v: String): Double? {
            if (v == "0" || v == "auto") return 0.0
            val m = Regex("^(-?[0-9.]+)(em|rem|px|pt|%)$").find(v) ?: return null
            val x = m.groupValues[1].toDoubleOrNull() ?: return null
            return when (m.groupValues[2]) { "px" -> x / 16; "pt" -> x / 12; "%" -> x / 5; else -> x }
        }

        private fun isBig(v: String): Boolean {
            if (v == "x-large" || v == "xx-large" || v == "xxx-large") return true
            val n = Regex("^([0-9.]+)(em|rem|%)$").find(v) ?: return false
            val x = n.groupValues[1].toDoubleOrNull() ?: return false
            return if (n.groupValues[2] == "%") x >= 150 else x >= 1.5
        }
    }
}
