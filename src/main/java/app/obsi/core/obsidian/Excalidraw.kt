package app.obsi.core.obsidian

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Renders Excalidraw drawings (raw `.excalidraw` JSON, or the Obsidian Excalidraw plugin's
 * `.excalidraw.md`) to a standalone SVG string. Pure Kotlin, no Android APIs, never throws.
 */
object Excalidraw {

    // ---------------------------------------------------------------- names and files

    /** True for `Name.excalidraw` and `Name.excalidraw.md` (an embed's `|300` or `#part` suffix is ignored). */
    fun isDrawingName(name: String): Boolean {
        val n = baseName(name).lowercase()
        return n.endsWith(".excalidraw") || n.endsWith(".excalidraw.md")
    }

    /** True when the note's frontmatter carries `excalidraw-plugin:`. */
    fun isDrawingText(text: String): Boolean {
        val t = text.removePrefix("\uFEFF").replace("\r\n", "\n")
        if (!t.startsWith("---")) return false
        val firstNl = t.indexOf('\n')
        if (firstNl < 0) return false
        val end = t.indexOf("\n---", firstNl)
        if (end < 0) return false
        return t.substring(firstNl, end).contains("excalidraw-plugin:")
    }

    /** Name check, or for a plain `.md` file, a frontmatter check on its text. */
    fun isDrawing(name: String, text: String?): Boolean {
        if (isDrawingName(name)) return true
        return text != null && baseName(name).lowercase().endsWith(".md") && isDrawingText(text)
    }

    private fun baseName(name: String): String {
        var n = name.trim()
        val cut = n.indexOfAny(charArrayOf('|', '#'))
        if (cut >= 0) n = n.substring(0, cut)
        return n.trim()
    }

    private val FENCE = Regex("```(compressed-json|json)[^\\n]*\\n([\\s\\S]*?)\\n?```")
    private val DRAWING_HEAD = Regex("(?m)^#{1,6}[ \\t]*Drawing[ \\t]*$")

    /** The scene JSON from a raw `.excalidraw` file or an `.excalidraw.md` note, or null. */
    fun sceneJson(fileText: String): String? {
        return try {
            val t = fileText.removePrefix("\uFEFF").replace("\r\n", "\n")
            val trimmed = t.trim()
            if (trimmed.startsWith("{")) return trimmed
            val head = DRAWING_HEAD.find(t)
            val from = if (head == null) 0 else head.range.last + 1
            val m = FENCE.find(t, from) ?: return null
            val kind = m.groupValues[1].lowercase()
            val body = m.groupValues[2]
            val json = if (kind == "compressed-json") {
                decompressFromBase64(body.filter { !it.isWhitespace() }) ?: return null
            } else {
                body.trim()
            }
            if (json.trim().startsWith("{")) json.trim() else null
        } catch (e: Throwable) {
            null
        }
    }

    /**
     * [sceneJson] then [toSvg]. Pictures in the drawing come from the scene's own `files` (a raw `.excalidraw`),
     * or from the note's "Embedded Files" list: a `data:` address as it is, and a vault picture (`[[cat.png]]`)
     * from [vaultPicture], which gives the picture's address (a `data:` address) for its name, or null.
     */
    fun svgFor(fileText: String, dark: Boolean = false, vaultPicture: (String) -> String? = { null }): String? {
        val json = sceneJson(fileText) ?: return null
        val hrefs = HashMap<String, String>()
        for ((id, ref) in embeddedFiles(fileText)) {
            when {
                ref.startsWith("data:image/") && !ref.startsWith("data:image/svg") -> hrefs[id] = ref
                ref.startsWith("[[") -> runCatching { vaultPicture(ref.removePrefix("[[").removeSuffix("]]")) }.getOrNull()?.let { hrefs[id] = it }
            }
        }
        return toSvg(json, dark, hrefs)
    }

    private val EMBEDDED_HEAD = Regex("(?im)^#{1,6}[ \\t]*Embedded files[ \\t]*$")
    private val EMBEDDED_LINE = Regex("(?m)^([0-9A-Za-z_-]{8,}):[ \\t]*(.+?)[ \\t]*$")

    /**
     * The "Embedded Files" list of an `.excalidraw.md` note: file id to where the picture is, as `[[name]]` (a vault
     * file, its `|size` and `#part` dropped, the `!` dropped too), a `data:` address or a web address.
     */
    fun embeddedFiles(fileText: String): Map<String, String> = runCatching {
        val t = fileText.replace("\r\n", "\n")
        val head = EMBEDDED_HEAD.find(t) ?: return emptyMap()
        var section = t.substring(head.range.last + 1)
        // Up to the next heading, or the drawing itself.
        Regex("(?m)^(#{1,6}[ \\t]|%%|```)").find(section)?.let { section = section.substring(0, it.range.first) }
        val out = LinkedHashMap<String, String>()
        for (m in EMBEDDED_LINE.findAll(section)) {
            var ref = m.groupValues[2].removePrefix("!")
            val link = Regex("^\\[\\[([^\\]|#]+)[^\\]]*\\]\\]").find(ref)
            if (link != null) ref = "[[" + link.groupValues[1].trim() + "]]"
            out[m.groupValues[1]] = ref
        }
        out
    }.getOrDefault(emptyMap())

    /** The vault pictures a drawing note needs, by name (`cat.png`). */
    fun pictureNames(fileText: String): List<String> =
        embeddedFiles(fileText).values.filter { it.startsWith("[[") }.map { it.removePrefix("[[").removeSuffix("]]") }.distinct()

    // ---------------------------------------------------------------- LZ-String

    private const val KEY64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/="

    /**
     * LZ-String `decompressFromBase64`, ported from pieroxy/lz-string (MIT).
     * Returns null for empty or broken input.
     */
    fun decompressFromBase64(input: String): String? {
        if (input.isEmpty()) return null
        val values = IntArray(input.length) { i ->
            val v = KEY64.indexOf(input[i])
            if (v < 0) 0 else v
        }
        return try {
            decompress(input.length, 32) { i -> if (i < values.size) values[i] else 0 }
        } catch (e: Throwable) {
            null
        }
    }

    private fun decompress(length: Int, resetValue: Int, next: (Int) -> Int): String? {
        val dictionary = ArrayList<String>()
        repeat(3) { dictionary.add("") }
        var enlargeIn = 4
        var numBits = 3
        val result = StringBuilder()
        var dataVal = next(0)
        var dataPosition = resetValue
        var dataIndex = 1

        fun readBits(n: Int): Int {
            var bits = 0
            var power = 1
            val maxPower = 1 shl n
            while (power != maxPower) {
                val resb = dataVal and dataPosition
                dataPosition = dataPosition shr 1
                if (dataPosition == 0) {
                    dataPosition = resetValue
                    dataVal = next(dataIndex++)
                }
                if (resb > 0) bits = bits or power
                power = power shl 1
            }
            return bits
        }

        val first: String = when (readBits(2)) {
            0 -> Char(readBits(8)).toString()
            1 -> Char(readBits(16)).toString()
            2 -> return ""
            else -> return null
        }
        dictionary.add(first)
        var w = first
        result.append(first)
        while (true) {
            if (dataIndex > length) return ""
            var code = readBits(numBits)
            when (code) {
                0 -> {
                    dictionary.add(Char(readBits(8)).toString())
                    code = dictionary.size - 1
                    enlargeIn--
                }
                1 -> {
                    dictionary.add(Char(readBits(16)).toString())
                    code = dictionary.size - 1
                    enlargeIn--
                }
                2 -> return result.toString()
            }
            if (enlargeIn == 0) {
                enlargeIn = 1 shl numBits
                numBits++
            }
            val entry = when {
                code < dictionary.size -> dictionary[code]
                code == dictionary.size -> w + w[0]
                else -> return null
            }
            result.append(entry)
            dictionary.add(w + entry[0])
            enlargeIn--
            w = entry
            if (enlargeIn == 0) {
                enlargeIn = 1 shl numBits
                numBits++
            }
        }
    }

    // ---------------------------------------------------------------- SVG

    private const val PAD = 16.0
    private const val DEFAULT_STROKE = "#1e1e1e"
    private const val FONT_HAND = "Virgil, Excalifont, Segoe Print, Comic Sans MS, cursive"
    private const val FONT_SANS = "Helvetica, Arial, Roboto, sans-serif"
    private const val FONT_MONO = "Cascadia Code, Consolas, Roboto Mono, monospace"

    /** Renders a scene to a standalone SVG fitted to its content, or null for an empty scene or bad JSON. */
    fun toSvg(sceneJson: String, dark: Boolean = false, hrefs: Map<String, String> = emptyMap()): String? {
        return try {
            render(sceneJson, dark, hrefs)
        } catch (e: Throwable) {
            null
        }
    }

    private class Box {
        var minX = Double.POSITIVE_INFINITY
        var minY = Double.POSITIVE_INFINITY
        var maxX = Double.NEGATIVE_INFINITY
        var maxY = Double.NEGATIVE_INFINITY

        fun add(px: Double, py: Double) {
            if (px.isNaN() || py.isNaN() || px.isInfinite() || py.isInfinite()) return
            minX = min(minX, px)
            minY = min(minY, py)
            maxX = max(maxX, px)
            maxY = max(maxY, py)
        }

        val empty: Boolean get() = minX > maxX || minY > maxY
    }

    private fun render(sceneJson: String, dark: Boolean, given: Map<String, String>): String? {
        val root = Json.parseToJsonElement(sceneJson)
        // A raw .excalidraw keeps its pictures in "files": id to { mimeType, dataURL }.
        val hrefs = HashMap<String, String>()
        ((root as? JsonObject)?.get("files") as? JsonObject)?.forEach { (id, v) ->
            val url = ((v as? JsonObject)?.get("dataURL") as? JsonPrimitive)?.contentOrNull
            if (url != null && url.startsWith("data:image/") && !url.startsWith("data:image/svg")) hrefs[id] = url
        }
        hrefs.putAll(given)
        val elements: JsonArray = when (root) {
            is JsonObject -> root["elements"] as? JsonArray ?: return null
            is JsonArray -> root
            else -> return null
        }
        val box = Box()
        val body = StringBuilder()
        for (el in elements) {
            val o = el as? JsonObject ?: continue
            if (bool(o, "isDeleted")) continue
            drawElement(o, dark, body, box, hrefs)
        }
        if (box.empty) return null
        val vx = box.minX - PAD
        val vy = box.minY - PAD
        val vw = (box.maxX - box.minX) + 2 * PAD
        val vh = (box.maxY - box.minY) + 2 * PAD
        val sb = StringBuilder()
        sb.append("<svg xmlns=\"http://www.w3.org/2000/svg\" xmlns:xlink=\"http://www.w3.org/1999/xlink\" viewBox=\"")
            .append(f(vx)).append(' ').append(f(vy)).append(' ').append(f(vw)).append(' ').append(f(vh))
            .append("\" width=\"").append(f(vw)).append("\" height=\"").append(f(vh)).append("\">\n")
        sb.append("<g stroke-linecap=\"round\" stroke-linejoin=\"round\">\n")
        sb.append(body)
        sb.append("</g>\n</svg>\n")
        return sb.toString()
    }

    private fun drawElement(o: JsonObject, dark: Boolean, out: StringBuilder, box: Box, hrefs: Map<String, String> = emptyMap()) {
        val type = str(o, "type") ?: return
        val rawX = num(o, "x")
        val rawY = num(o, "y")
        val rawW = num(o, "width")
        val rawH = num(o, "height")
        val x = min(rawX, rawX + rawW)
        val y = min(rawY, rawY + rawH)
        var w = abs(rawW)
        var h = abs(rawH)
        val angle = num(o, "angle")
        val opacity = num(o, "opacity", 100.0).coerceIn(0.0, 100.0)
        val sw = num(o, "strokeWidth", 1.0).let { if (it < 0) 0.0 else it }
        val stroke = colour(str(o, "strokeColor") ?: DEFAULT_STROKE, dark) ?: "none"
        val fill = colour(str(o, "backgroundColor"), dark)
        val solid = str(o, "fillStyle") == "solid"
        val dash = dashFor(str(o, "strokeStyle"), sw)
        val strokeAttrs = " stroke=\"$stroke\" stroke-width=\"${f(sw)}\"$dash"
        val fillAttrs = when {
            fill == null -> " fill=\"none\""
            solid -> " fill=\"$fill\""
            else -> " fill=\"$fill\" fill-opacity=\"0.35\""
        }

        val shape = StringBuilder()
        val local = Box()
        var cx = x + w / 2
        var cy = y + h / 2
        var extra = sw / 2 + 1

        when (type) {
            "rectangle" -> {
                val r = cornerRadius(o, min(w, h))
                shape.append("<rect x=\"${f(x)}\" y=\"${f(y)}\" width=\"${f(w)}\" height=\"${f(h)}\"")
                if (r > 0) shape.append(" rx=\"${f(r)}\" ry=\"${f(r)}\"")
                shape.append(fillAttrs).append(strokeAttrs).append("/>")
                local.add(x, y); local.add(x + w, y + h)
            }
            "ellipse" -> {
                shape.append("<ellipse cx=\"${f(cx)}\" cy=\"${f(cy)}\" rx=\"${f(w / 2)}\" ry=\"${f(h / 2)}\"")
                shape.append(fillAttrs).append(strokeAttrs).append("/>")
                local.add(x, y); local.add(x + w, y + h)
            }
            "diamond" -> {
                shape.append("<polygon points=\"")
                    .append(f(cx)).append(',').append(f(y)).append(' ')
                    .append(f(x + w)).append(',').append(f(cy)).append(' ')
                    .append(f(cx)).append(',').append(f(y + h)).append(' ')
                    .append(f(x)).append(',').append(f(cy)).append("\"")
                shape.append(fillAttrs).append(strokeAttrs).append("/>")
                local.add(x, y); local.add(x + w, y + h)
            }
            "line", "arrow" -> {
                val pts = points(o, rawX, rawY)
                if (pts.isEmpty()) return
                val pb = Box()
                for (p in pts) pb.add(p[0], p[1])
                cx = (pb.minX + pb.maxX) / 2
                cy = (pb.minY + pb.maxY) / 2
                val curved = o["roundness"] is JsonObject && pts.size > 2
                val path = StringBuilder()
                if (curved) curvePath(pts, path, local) else polyPath(pts, path, local)
                val first = pts.first()
                val last = pts.last()
                val closed = type == "line" && pts.size > 2 &&
                    abs(first[0] - last[0]) < 1.0 && abs(first[1] - last[1]) < 1.0
                if (closed && fill != null) {
                    path.append(" Z")
                    shape.append("<path d=\"$path\"").append(fillAttrs).append(strokeAttrs).append("/>")
                } else {
                    shape.append("<path d=\"$path\" fill=\"none\"").append(strokeAttrs).append("/>")
                }
                if (pts.size >= 2) {
                    val endHead = str(o, "endArrowhead")
                    if (endHead != null) {
                        val from = previousDistinct(pts, pts.size - 1, -1)
                        if (from != null) arrowhead(endHead, last, from, sw, stroke, shape, local)
                    }
                    val startHead = str(o, "startArrowhead")
                    if (startHead != null) {
                        val from = previousDistinct(pts, 0, 1)
                        if (from != null) arrowhead(startHead, first, from, sw, stroke, shape, local)
                    }
                }
            }
            "freedraw" -> {
                val pts = points(o, rawX, rawY)
                if (pts.isEmpty()) return
                val pb = Box()
                for (p in pts) pb.add(p[0], p[1])
                cx = (pb.minX + pb.maxX) / 2
                cy = (pb.minY + pb.maxY) / 2
                val fw = max(1.0, sw * 2.2)
                extra = fw / 2 + 1
                if (pts.size == 1 || (pb.maxX - pb.minX < 0.5 && pb.maxY - pb.minY < 0.5)) {
                    val p = pts[0]
                    shape.append("<circle cx=\"${f(p[0])}\" cy=\"${f(p[1])}\" r=\"${f(fw / 2)}\" fill=\"$stroke\"/>")
                } else {
                    val path = StringBuilder()
                    smoothPath(pts, path)
                    shape.append("<path d=\"$path\" fill=\"none\" stroke=\"$stroke\" stroke-width=\"${f(fw)}\"/>")
                }
                local.add(pb.minX, pb.minY); local.add(pb.maxX, pb.maxY)
            }
            "text" -> {
                val raw = str(o, "text")?.takeIf { it.isNotEmpty() } ?: str(o, "originalText") ?: ""
                if (raw.isBlank()) return
                val fs = num(o, "fontSize", 20.0).let { if (it <= 0) 20.0 else it }
                val lhMul = num(o, "lineHeight", 1.25).let { if (it <= 0) 1.25 else it }
                val lh = fs * lhMul
                val lines = raw.replace("\r\n", "\n").replace('\r', '\n').split('\n')
                val longest = lines.maxOf { it.length }
                val estW = longest * fs * 0.55
                val textH = lines.size * lh
                if (w <= 0) w = estW
                if (h <= 0) h = textH
                cx = x + w / 2
                cy = y + h / 2
                val family = fontFor(num(o, "fontFamily", 1.0).roundToInt())
                val (ax, anchor) = when (str(o, "textAlign")) {
                    "center" -> (x + w / 2) to "middle"
                    "right" -> (x + w) to "end"
                    else -> x to "start"
                }
                val vOff = if (h > textH) {
                    when (str(o, "verticalAlign")) {
                        "middle" -> (h - textH) / 2
                        "bottom" -> h - textH
                        else -> 0.0
                    }
                } else 0.0
                val textFill = if (stroke == "none") (colour(DEFAULT_STROKE, dark) ?: DEFAULT_STROKE) else stroke
                shape.append("<text font-family=\"${esc(family)}\" font-size=\"${f(fs)}\" fill=\"$textFill\"")
                    .append(" text-anchor=\"$anchor\" xml:space=\"preserve\">")
                for ((i, line) in lines.withIndex()) {
                    val by = y + vOff + i * lh + lh / 2 + fs * 0.35
                    shape.append("<tspan x=\"${f(ax)}\" y=\"${f(by)}\">").append(esc(line)).append("</tspan>")
                }
                shape.append("</text>")
                local.add(x, y); local.add(x + w, y + max(h, textH))
                extra = 2.0
            }
            "image", "embeddable", "iframe" -> {
                val picture = if (type == "image") hrefs[str(o, "fileId")] else null
                if (picture != null) {
                    val href = esc(picture)
                    val link = "href=\"$href\" xlink:href=\"$href\""
                    // Flipped pictures carry a scale of -1.
                    val sc = o["scale"] as? JsonArray
                    val sx = (sc?.getOrNull(0) as? JsonPrimitive)?.doubleOrNull ?: 1.0
                    val sy = (sc?.getOrNull(1) as? JsonPrimitive)?.doubleOrNull ?: 1.0
                    val flip = if (sx < 0 || sy < 0) " transform=\"translate(${f(x + w / 2)} ${f(y + h / 2)}) scale(${f(if (sx < 0) -1.0 else 1.0)} ${f(if (sy < 0) -1.0 else 1.0)}) translate(${f(-(x + w / 2))} ${f(-(y + h / 2))})\"" else ""
                    val crop = o["crop"] as? JsonObject
                    if (crop != null && num(crop, "width") > 0 && num(crop, "height") > 0 && num(crop, "naturalWidth") > 0) {
                        // Only the cropped part shows, stretched to the element, as Excalidraw draws it.
                        shape.append("<g$flip><svg x=\"${f(x)}\" y=\"${f(y)}\" width=\"${f(w)}\" height=\"${f(h)}\"")
                            .append(" viewBox=\"${f(num(crop, "x"))} ${f(num(crop, "y"))} ${f(num(crop, "width"))} ${f(num(crop, "height"))}\" preserveAspectRatio=\"none\">")
                            .append("<image x=\"0\" y=\"0\" width=\"${f(num(crop, "naturalWidth"))}\" height=\"${f(num(crop, "naturalHeight"))}\" preserveAspectRatio=\"none\" $link/>")
                            .append("</svg></g>")
                    } else {
                        shape.append("<image x=\"${f(x)}\" y=\"${f(y)}\" width=\"${f(w)}\" height=\"${f(h)}\" preserveAspectRatio=\"none\" $link$flip/>")
                    }
                    local.add(x, y); local.add(x + w, y + h)
                    extra = 0.0
                } else {
                    val pf = if (dark) "#2a2a2e" else "#f1f3f5"
                    val ps = if (dark) "#4a4a50" else "#ced4da"
                    shape.append("<rect x=\"${f(x)}\" y=\"${f(y)}\" width=\"${f(w)}\" height=\"${f(h)}\" rx=\"4\" ry=\"4\"")
                        .append(" fill=\"$pf\" stroke=\"$ps\" stroke-width=\"1\" stroke-dasharray=\"6 6\"/>")
                    local.add(x, y); local.add(x + w, y + h)
                    extra = 1.0
                }
            }
            "frame", "magicframe" -> {
                val fsColour = if (dark) "#55555c" else "#bbbbbb"
                val label = if (dark) "#8a8a90" else "#999999"
                val name = str(o, "name")?.takeIf { it.isNotBlank() } ?: "Frame"
                shape.append("<rect x=\"${f(x)}\" y=\"${f(y)}\" width=\"${f(w)}\" height=\"${f(h)}\" rx=\"8\" ry=\"8\"")
                    .append(" fill=\"none\" stroke=\"$fsColour\" stroke-width=\"1\"/>")
                shape.append("<text x=\"${f(x)}\" y=\"${f(y - 6)}\" font-family=\"${esc(FONT_SANS)}\" font-size=\"14\"")
                    .append(" fill=\"$label\" xml:space=\"preserve\">").append(esc(name)).append("</text>")
                local.add(x, y - 20); local.add(x + w, y + h)
                local.add(x + name.length * 14 * 0.55, y - 20)
                extra = 1.0
            }
            else -> return
        }
        if (local.empty) return

        val attrs = StringBuilder()
        if (opacity < 100) attrs.append(" opacity=\"${f(opacity / 100.0)}\"")
        val rotated = abs(angle) > 1e-9
        if (rotated) {
            attrs.append(" transform=\"rotate(${f(Math.toDegrees(angle))} ${f(cx)} ${f(cy)})\"")
        }
        out.append("<g").append(attrs).append('>').append(shape).append("</g>\n")

        val x0 = local.minX - extra
        val y0 = local.minY - extra
        val x1 = local.maxX + extra
        val y1 = local.maxY + extra
        if (!rotated) {
            box.add(x0, y0); box.add(x1, y1)
        } else {
            val c = cos(angle)
            val s = sin(angle)
            for (p in arrayOf(doubleArrayOf(x0, y0), doubleArrayOf(x1, y0), doubleArrayOf(x1, y1), doubleArrayOf(x0, y1))) {
                val dx = p[0] - cx
                val dy = p[1] - cy
                box.add(cx + dx * c - dy * s, cy + dx * s + dy * c)
            }
        }
    }

    private fun points(o: JsonObject, x: Double, y: Double): List<DoubleArray> {
        val arr = o["points"] as? JsonArray ?: return emptyList()
        val out = ArrayList<DoubleArray>(arr.size)
        for (p in arr) {
            val a = p as? JsonArray ?: continue
            if (a.size < 2) continue
            val px = (a[0] as? JsonPrimitive)?.doubleOrNull ?: continue
            val py = (a[1] as? JsonPrimitive)?.doubleOrNull ?: continue
            if (px.isNaN() || py.isNaN() || px.isInfinite() || py.isInfinite()) continue
            out.add(doubleArrayOf(x + px, y + py))
        }
        return out
    }

    /** The nearest point to [pts][index] walking in [step] direction that is not on top of it. */
    private fun previousDistinct(pts: List<DoubleArray>, index: Int, step: Int): DoubleArray? {
        val tip = pts[index]
        var i = index + step
        while (i >= 0 && i < pts.size) {
            val p = pts[i]
            if (hypot(p[0] - tip[0], p[1] - tip[1]) > 1e-6) return p
            i += step
        }
        return null
    }

    private fun polyPath(pts: List<DoubleArray>, sb: StringBuilder, local: Box) {
        for ((i, p) in pts.withIndex()) {
            if (i > 0) sb.append(' ')
            sb.append(if (i == 0) 'M' else 'L').append(f(p[0])).append(' ').append(f(p[1]))
            local.add(p[0], p[1])
        }
    }

    /** Catmull-Rom through the points, written as cubic Béziers. */
    private fun curvePath(p: List<DoubleArray>, sb: StringBuilder, local: Box) {
        sb.append('M').append(f(p[0][0])).append(' ').append(f(p[0][1]))
        local.add(p[0][0], p[0][1])
        for (i in 0 until p.size - 1) {
            val p0 = p[max(i - 1, 0)]
            val p1 = p[i]
            val p2 = p[i + 1]
            val p3 = p[min(i + 2, p.size - 1)]
            val c1x = p1[0] + (p2[0] - p0[0]) / 6
            val c1y = p1[1] + (p2[1] - p0[1]) / 6
            val c2x = p2[0] - (p3[0] - p1[0]) / 6
            val c2y = p2[1] - (p3[1] - p1[1]) / 6
            sb.append(" C").append(f(c1x)).append(' ').append(f(c1y)).append(' ')
                .append(f(c2x)).append(' ').append(f(c2y)).append(' ')
                .append(f(p2[0])).append(' ').append(f(p2[1]))
            local.add(c1x, c1y); local.add(c2x, c2y); local.add(p2[0], p2[1])
        }
    }

    /** Quadratic curves through midpoints: a smooth pen stroke. */
    private fun smoothPath(p: List<DoubleArray>, sb: StringBuilder) {
        sb.append('M').append(f(p[0][0])).append(' ').append(f(p[0][1]))
        if (p.size == 2) {
            sb.append(" L").append(f(p[1][0])).append(' ').append(f(p[1][1]))
            return
        }
        for (i in 1 until p.size - 1) {
            val mx = (p[i][0] + p[i + 1][0]) / 2
            val my = (p[i][1] + p[i + 1][1]) / 2
            sb.append(" Q").append(f(p[i][0])).append(' ').append(f(p[i][1])).append(' ')
                .append(f(mx)).append(' ').append(f(my))
        }
        val last = p[p.size - 1]
        sb.append(" L").append(f(last[0])).append(' ').append(f(last[1]))
    }

    private fun arrowhead(
        kindRaw: String,
        tip: DoubleArray,
        from: DoubleArray,
        sw: Double,
        stroke: String,
        sb: StringBuilder,
        local: Box,
    ) {
        val dx = tip[0] - from[0]
        val dy = tip[1] - from[1]
        val len = hypot(dx, dy)
        if (len < 1e-6) return
        val ux = dx / len
        val uy = dy / len
        val kind = kindRaw.lowercase()
        val base = if (kind == "arrow") 25.0 else 15.0
        val size = max(4.0, min(base, len * 0.5))
        val sAttr = " stroke=\"$stroke\" stroke-width=\"${f(sw)}\""

        fun side(deg: Double): DoubleArray {
            val a = Math.toRadians(deg)
            val vx = -ux * size
            val vy = -uy * size
            return doubleArrayOf(tip[0] + vx * cos(a) - vy * sin(a), tip[1] + vx * sin(a) + vy * cos(a))
        }

        fun pt(p: DoubleArray): String = f(p[0]) + "," + f(p[1])

        when (kind) {
            "triangle", "triangle_outline" -> {
                val l = side(25.0)
                val r = side(-25.0)
                val fillC = if (kind == "triangle") stroke else "none"
                sb.append("<polygon points=\"${pt(tip)} ${pt(l)} ${pt(r)}\" fill=\"$fillC\"$sAttr/>")
                local.add(l[0], l[1]); local.add(r[0], r[1])
            }
            "dot", "circle", "circle_outline" -> {
                val rad = size * 0.35 + sw * 0.5
                val fillC = if (kind == "circle_outline") "none" else stroke
                sb.append("<circle cx=\"${f(tip[0])}\" cy=\"${f(tip[1])}\" r=\"${f(rad)}\" fill=\"$fillC\"$sAttr/>")
                local.add(tip[0] - rad, tip[1] - rad); local.add(tip[0] + rad, tip[1] + rad)
            }
            "bar" -> {
                val half = size / 2
                val ax = tip[0] - uy * half
                val ay = tip[1] + ux * half
                val bx = tip[0] + uy * half
                val by = tip[1] - ux * half
                sb.append("<path d=\"M${f(ax)} ${f(ay)} L${f(bx)} ${f(by)}\" fill=\"none\"$sAttr/>")
                local.add(ax, ay); local.add(bx, by)
            }
            "diamond", "diamond_outline" -> {
                val back = doubleArrayOf(tip[0] - ux * size, tip[1] - uy * size)
                val mx = tip[0] - ux * size / 2
                val my = tip[1] - uy * size / 2
                val q = size / 4
                val l = doubleArrayOf(mx - uy * q, my + ux * q)
                val r = doubleArrayOf(mx + uy * q, my - ux * q)
                val fillC = if (kind == "diamond") stroke else "none"
                sb.append("<polygon points=\"${pt(tip)} ${pt(l)} ${pt(back)} ${pt(r)}\" fill=\"$fillC\"$sAttr/>")
                local.add(l[0], l[1]); local.add(r[0], r[1]); local.add(back[0], back[1])
            }
            else -> {
                val l = side(20.0)
                val r = side(-20.0)
                sb.append("<path d=\"M${f(l[0])} ${f(l[1])} L${f(tip[0])} ${f(tip[1])} L${f(r[0])} ${f(r[1])}\" fill=\"none\"$sAttr/>")
                local.add(l[0], l[1]); local.add(r[0], r[1])
            }
        }
    }

    private fun cornerRadius(o: JsonObject, size: Double): Double {
        val r = o["roundness"] as? JsonObject ?: return 0.0
        val type = num(r, "type", 3.0).roundToInt()
        return when (type) {
            1, 2 -> size * 0.25
            else -> {
                val fixed = (r["value"] as? JsonPrimitive)?.doubleOrNull ?: 32.0
                if (size <= fixed / 0.25) size * 0.25 else fixed
            }
        }
    }

    private fun dashFor(style: String?, sw: Double): String = when (style) {
        "dashed" -> " stroke-dasharray=\"8 ${f(8 + sw)}\""
        "dotted" -> " stroke-dasharray=\"1.5 ${f(6 + sw)}\""
        else -> ""
    }

    private fun fontFor(family: Int): String = when (family) {
        2, 6, 7, 9 -> FONT_SANS
        3, 8 -> FONT_MONO
        else -> FONT_HAND
    }

    // ---------------------------------------------------------------- colours

    /**
     * The colour to write into the SVG, or null for none. Dark mode follows Excalidraw's own
     * dark theme (invert 93% then hue-rotate 180°), so hues stay and lightness flips; the
     * default near-black stroke becomes a soft near-white.
     */
    internal fun colour(c: String?, dark: Boolean): String? {
        val s = c?.trim()?.lowercase() ?: return null
        if (s.isEmpty() || s == "transparent" || s == "none") return null
        val rgb = parseHex(s) ?: named(s) ?: return esc(s)
        if (!dark) return hex(rgb[0], rgb[1], rgb[2])
        if ((rgb[0] == 0x1e && rgb[1] == 0x1e && rgb[2] == 0x1e) || (rgb[0] == 0 && rgb[1] == 0 && rgb[2] == 0)) {
            return "#e3e3e8"
        }
        val ir = 237.15 - 0.86 * rgb[0]
        val ig = 237.15 - 0.86 * rgb[1]
        val ib = 237.15 - 0.86 * rgb[2]
        val r = -0.574 * ir + 1.430 * ig + 0.144 * ib
        val g = 0.426 * ir + 0.430 * ig + 0.144 * ib
        val b = 0.426 * ir + 1.430 * ig - 0.856 * ib
        return hex(clamp(r), clamp(g), clamp(b))
    }

    private fun clamp(v: Double): Int = v.roundToInt().coerceIn(0, 255)

    private fun parseHex(s: String): IntArray? {
        if (!s.startsWith("#")) return null
        val h = s.substring(1)
        if (h.any { Character.digit(it, 16) < 0 }) return null
        return when (h.length) {
            3, 4 -> IntArray(3) { i -> Character.digit(h[i], 16) * 17 }
            6, 8 -> IntArray(3) { i -> h.substring(i * 2, i * 2 + 2).toInt(16) }
            else -> null
        }
    }

    private fun named(s: String): IntArray? = when (s) {
        "black" -> intArrayOf(0, 0, 0)
        "white" -> intArrayOf(255, 255, 255)
        else -> null
    }

    private fun hex(r: Int, g: Int, b: Int): String {
        val sb = StringBuilder("#")
        for (v in intArrayOf(r, g, b)) sb.append(v.coerceIn(0, 255).toString(16).padStart(2, '0'))
        return sb.toString()
    }

    // ---------------------------------------------------------------- helpers

    private fun num(o: JsonObject, key: String, def: Double = 0.0): Double {
        val v = (o[key] as? JsonPrimitive)?.doubleOrNull ?: return def
        return if (v.isNaN() || v.isInfinite()) def else v
    }

    private fun str(o: JsonObject, key: String): String? = (o[key] as? JsonPrimitive)?.contentOrNull

    private fun bool(o: JsonObject, key: String): Boolean = (o[key] as? JsonPrimitive)?.booleanOrNull ?: false

    private fun f(d: Double): String {
        if (d.isNaN() || d.isInfinite()) return "0"
        val r = Math.round(d * 100.0) / 100.0
        val l = r.toLong()
        if (r == l.toDouble() || abs(r) >= 1e7) return l.toString()
        return r.toString()
    }

    private fun esc(s: String): String {
        val sb = StringBuilder(s.length + 8)
        for (ch in s) {
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&apos;")
                '\t' -> sb.append(ch)
                else -> if (ch.code >= 0x20 && ch != '\uFFFE' && ch != '\uFFFF') sb.append(ch)
            }
        }
        return sb.toString()
    }
}
