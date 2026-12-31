package app.obsi.core.obsidian

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExcalidrawTest {

    /** LZ-String compressToBase64, ported from pieroxy/lz-string (MIT), for building fixtures. */
    private object Lz {
        private const val KEY = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/="

        fun compressToBase64(input: String): String {
            val res = compress(input, 6) { KEY[it] }
            return when (res.length % 4) {
                1 -> "$res==="
                2 -> "$res=="
                3 -> "$res="
                else -> res
            }
        }

        private fun compress(src: String, bitsPerChar: Int, charOf: (Int) -> Char): String {
            val dict = HashMap<String, Int>()
            val toCreate = HashSet<String>()
            var w = ""
            var enlargeIn = 2
            var dictSize = 3
            var numBits = 2
            val out = StringBuilder()
            var dataVal = 0
            var dataPos = 0

            fun bit(b: Int) {
                dataVal = (dataVal shl 1) or b
                if (dataPos == bitsPerChar - 1) {
                    dataPos = 0
                    out.append(charOf(dataVal))
                    dataVal = 0
                } else {
                    dataPos++
                }
            }

            fun bits(value: Int, n: Int) {
                var v = value
                repeat(n) {
                    bit(v and 1)
                    v = v shr 1
                }
            }

            fun grow() {
                enlargeIn--
                if (enlargeIn == 0) {
                    enlargeIn = 1 shl numBits
                    numBits++
                }
            }

            fun emitW() {
                if (w in toCreate) {
                    val code = w[0].code
                    if (code < 256) {
                        bits(0, numBits)
                        bits(code, 8)
                    } else {
                        bits(1, numBits)
                        bits(code, 16)
                    }
                    grow()
                    toCreate.remove(w)
                } else {
                    bits(dict.getValue(w), numBits)
                }
            }

            for (ch in src) {
                val c = ch.toString()
                if (!dict.containsKey(c)) {
                    dict[c] = dictSize++
                    toCreate.add(c)
                }
                val wc = w + c
                if (dict.containsKey(wc)) {
                    w = wc
                } else {
                    emitW()
                    grow()
                    dict[wc] = dictSize++
                    w = c
                }
            }
            if (w.isNotEmpty()) {
                emitW()
                grow()
            }
            bits(2, numBits)
            while (true) {
                dataVal = dataVal shl 1
                if (dataPos == bitsPerChar - 1) {
                    out.append(charOf(dataVal))
                    break
                } else {
                    dataPos++
                }
            }
            return out.toString()
        }
    }

    private val scene = """
        {
          "type": "excalidraw",
          "version": 2,
          "elements": [
            {"id": "r1", "type": "rectangle", "x": 10, "y": 20, "width": 200, "height": 100,
             "angle": 0, "strokeColor": "#1e1e1e", "backgroundColor": "#ffc9c9", "fillStyle": "solid",
             "strokeWidth": 2, "strokeStyle": "solid", "opacity": 100, "roundness": {"type": 3},
             "isDeleted": false},
            {"id": "e1", "type": "ellipse", "x": 300, "y": 40, "width": 120, "height": 80,
             "angle": 0.5, "strokeColor": "#1971c2", "backgroundColor": "transparent", "fillStyle": "hachure",
             "strokeWidth": 1, "strokeStyle": "dashed", "opacity": 60, "isDeleted": false},
            {"id": "a1", "type": "arrow", "x": 220, "y": 70, "width": 70, "height": 0,
             "strokeColor": "#e03131", "backgroundColor": "transparent", "strokeWidth": 2,
             "points": [[0, 0], [70, 0]], "startArrowhead": null, "endArrowhead": "arrow", "isDeleted": false},
            {"id": "t1", "type": "text", "x": 20, "y": 200, "width": 180, "height": 50,
             "strokeColor": "#1e1e1e", "fontSize": 20, "fontFamily": 1, "textAlign": "left",
             "verticalAlign": "top", "text": "Fish & <chips>\nsecond line", "originalText": "Fish & <chips>\nsecond line",
             "isDeleted": false},
            {"id": "gone", "type": "rectangle", "x": 5000, "y": 5000, "width": 10, "height": 10,
             "strokeColor": "#abcdef", "backgroundColor": "transparent", "isDeleted": true}
          ],
          "appState": {"viewBackgroundColor": "#ffffff"}
        }
    """.trimIndent()

    private fun viewBox(svg: String): DoubleArray {
        val m = Regex("viewBox=\"([^\"]+)\"").find(svg)!!
        return m.groupValues[1].trim().split(' ').map { it.toDouble() }.toDoubleArray()
    }

    @Test
    fun lzStringRoundTrips() {
        val samples = listOf(
            "a",
            "hello hello hello hello",
            "{\"type\":\"excalidraw\",\"elements\":[]}",
            "Unicode: héllo wörld ✓ 日本語 😀 — done",
            (1..300).joinToString(",") { "item$it" },
        )
        for (s in samples) {
            val c = Lz.compressToBase64(s)
            assertEquals(s, Excalidraw.decompressFromBase64(c))
        }
    }

    @Test
    fun lzStringIgnoresBrokenInput() {
        assertNull(Excalidraw.decompressFromBase64(""))
        // Garbage must never throw.
        Excalidraw.decompressFromBase64("!!!not base64 at all###")
        Excalidraw.decompressFromBase64("AAAAAAAAAAAAAAAA")
    }

    @Test
    fun rawSceneRendersShapesTextAndSkipsDeleted() {
        val svg = Excalidraw.svgFor(scene)
        assertNotNull(svg)
        svg!!
        assertTrue(svg.startsWith("<svg xmlns=\"http://www.w3.org/2000/svg\""))
        assertTrue(svg.contains("<rect"))
        assertTrue(svg.contains("<ellipse"))
        assertTrue(svg.contains("<path"))
        assertTrue(svg.contains("<text"))
        assertTrue(svg.contains("Fish &amp; &lt;chips&gt;"))
        assertTrue(svg.contains("second line"))
        assertTrue(svg.contains("stroke-dasharray"))
        assertTrue(svg.contains("fill-opacity=\"0.35\"").not()) // hachure ellipse has no fill
        assertTrue(svg.contains("opacity=\"0.6\""))
        assertTrue(svg.contains("rotate("))
        assertTrue(svg.contains("Virgil"))
        assertFalse(svg.contains("#abcdef"))
        assertFalse(svg.contains("5000"))

        val vb = viewBox(svg)
        val minX = vb[0]
        val minY = vb[1]
        val maxX = vb[0] + vb[2]
        val maxY = vb[1] + vb[3]
        assertTrue(minX <= 10 - 1 && minY <= 20 - 1)
        // Ellipse spans to x=420 before rotation; the arrow tip sits at 290; text reaches y=250.
        assertTrue(maxX >= 420)
        assertTrue(maxY >= 250)
        assertTrue(maxX < 1000 && maxY < 1000)
    }

    @Test
    fun compressedMarkdownMatchesRawJson() {
        val compressed = Lz.compressToBase64(scene)
        val wrapped = compressed.chunked(64).joinToString("\n\n")
        val md = """
            |---
            |
            |excalidraw-plugin: parsed
            |tags: [excalidraw]
            |
            |---
            |==⚠  Switch to EXCALIDRAW VIEW in the MORE OPTIONS menu of this document. ⚠==
            |
            |
            |# Excalidraw Data
            |
            |## Text Elements
            |Fish & <chips>
            |second line ^t1
            |
            |%%
            |## Drawing
            |```compressed-json
            |$wrapped
            |```
            |%%
        """.trimMargin()
        assertTrue(Excalidraw.isDrawingText(md))
        assertEquals(scene, Excalidraw.sceneJson(md))
        assertEquals(Excalidraw.svgFor(scene), Excalidraw.svgFor(md))
        assertEquals(Excalidraw.svgFor(scene, dark = true), Excalidraw.svgFor(md, dark = true))

        val plain = md.replace("```compressed-json\n$wrapped\n```", "```json\n$scene\n```")
        assertEquals(Excalidraw.svgFor(scene), Excalidraw.svgFor(plain))
    }

    @Test
    fun darkModeLightensDefaultStroke() {
        val light = Excalidraw.svgFor(scene)!!
        val dark = Excalidraw.svgFor(scene, dark = true)!!
        assertTrue(light.contains("#1e1e1e"))
        assertFalse(dark.contains("#1e1e1e"))
        assertTrue(dark.contains("#e3e3e8"))
        assertEquals("#e3e3e8", Excalidraw.colour("#000000", true))
        // Very dark grey becomes light; a light pastel fill becomes dark; blue stays blue.
        val grey = Excalidraw.colour("#222222", true)!!
        assertTrue(grey.substring(1, 3).toInt(16) > 0xb0)
        val pink = Excalidraw.colour("#ffc9c9", true)!!
        assertTrue(pink.substring(1, 3).toInt(16) < 0x80)
        val blue = Excalidraw.colour("#1971c2", true)!!
        assertTrue(blue.substring(5, 7).toInt(16) > blue.substring(1, 3).toInt(16))
        assertNull(Excalidraw.colour("transparent", true))
    }

    @Test
    fun namesAndFrontmatter() {
        assertTrue(Excalidraw.isDrawingName("Drawing.excalidraw"))
        assertTrue(Excalidraw.isDrawingName("Drawing.excalidraw.md"))
        assertTrue(Excalidraw.isDrawingName("Folder/My Drawing.excalidraw|400"))
        assertTrue(Excalidraw.isDrawingName("Drawing.excalidraw.md#area"))
        assertFalse(Excalidraw.isDrawingName("Notes.md"))
        assertFalse(Excalidraw.isDrawingName("photo.png"))
        assertTrue(Excalidraw.isDrawing("Sketch.md", "---\nexcalidraw-plugin: parsed\n---\nbody"))
        assertFalse(Excalidraw.isDrawing("Sketch.md", "---\ntags: [x]\n---\nexcalidraw-plugin: no"))
        assertFalse(Excalidraw.isDrawingText("no frontmatter excalidraw-plugin: parsed"))
    }

    @Test
    fun badInputGivesNull() {
        assertNull(Excalidraw.toSvg("not json"))
        assertNull(Excalidraw.toSvg("{\"elements\": []}"))
        assertNull(Excalidraw.toSvg("{\"elements\": [{\"type\": \"rectangle\", \"isDeleted\": true}]}"))
        assertNull(Excalidraw.toSvg("{\"elements\": \"nope\"}"))
        assertNull(Excalidraw.toSvg("{\"elements\": [1, \"x\", null, {\"type\": 5}]}"))
        assertNull(Excalidraw.svgFor("just a note with no drawing"))
        assertNull(Excalidraw.svgFor("## Drawing\n```compressed-json\n@@@@\n```"))
        assertNull(Excalidraw.svgFor(""))
    }

    @Test
    fun freedrawFrameAndArrowheadsRender() {
        val json = """
            {"elements": [
              {"type": "freedraw", "x": 0, "y": 0, "width": 30, "height": 30, "strokeColor": "#2f9e44",
               "strokeWidth": 1, "points": [[0,0],[10,5],[20,15],[30,30]]},
              {"type": "frame", "x": -20, "y": -20, "width": 100, "height": 100, "name": "Ideas"},
              {"type": "line", "x": 0, "y": 50, "width": 40, "height": 0, "points": [[0,0],[20,10],[40,0]],
               "roundness": {"type": 2}, "startArrowhead": "dot", "endArrowhead": "triangle"},
              {"type": "image", "x": 100, "y": 100, "width": 50, "height": 50}
            ]}
        """.trimIndent()
        val svg = Excalidraw.toSvg(json)!!
        assertTrue(svg.contains(" Q"))
        assertTrue(svg.contains(" C"))
        assertTrue(svg.contains("<circle"))
        assertTrue(svg.contains("<polygon"))
        assertTrue(svg.contains(">Ideas</text>"))
        val vb = viewBox(svg)
        assertTrue(vb[1] <= -40) // frame label above the frame
        assertTrue(vb[0] + vb[2] >= 150)
    }

    // A drawing note as the Obsidian plugin writes it, with a pasted vault picture and one kept inline.
    private val pictureNote = """---
excalidraw-plugin: parsed
---
# Excalidraw Data

## Text Elements
%%
## Embedded Files
a1b2c3d4e5f6a7b8c9d0: [[Attachments/cat photo.png|300]]

ffeeddccbbaa99887766: data:image/png;base64,iVBORw0KGgo=

%%
## Drawing
```json
{"type":"excalidraw","elements":[
 {"type":"image","x":10,"y":20,"width":200,"height":100,"fileId":"a1b2c3d4e5f6a7b8c9d0","scale":[1,1]},
 {"type":"image","x":300,"y":20,"width":50,"height":50,"fileId":"ffeeddccbbaa99887766","scale":[-1,1]},
 {"type":"image","x":400,"y":20,"width":50,"height":50,"fileId":"missing00000000000000"}
],"files":{}}
```
%%"""

    @Test fun embeddedFilesReadsTheList() {
        val files = Excalidraw.embeddedFiles(pictureNote)
        assertEquals("[[Attachments/cat photo.png]]", files["a1b2c3d4e5f6a7b8c9d0"])
        assertTrue(files["ffeeddccbbaa99887766"]!!.startsWith("data:image/png"))
        assertEquals(listOf("Attachments/cat photo.png"), Excalidraw.pictureNames(pictureNote))
    }

    @Test fun picturesAreDrawnFromTheVaultAndInline() {
        val asked = ArrayList<String>()
        val svg = Excalidraw.svgFor(pictureNote) { asked += it; "data:image/webp;base64,AAAA" }!!
        assertEquals(listOf("Attachments/cat photo.png"), asked)
        assertTrue(svg.contains("xlink:href=\"data:image/webp;base64,AAAA\""))
        assertTrue(svg.contains("href=\"data:image/png;base64,iVBORw0KGgo=\""))
        // The flipped one is mirrored; the one with no picture stays a dashed box.
        assertTrue(svg.contains("scale(-1 1)"))
        assertTrue(svg.contains("stroke-dasharray=\"6 6\""))
        assertEquals(2, Regex("<image ").findAll(svg).count())
    }

    @Test fun noVaultPictureKeepsTheBox() {
        val svg = Excalidraw.svgFor(pictureNote)!!
        assertEquals(1, Regex("<image ").findAll(svg).count())
    }

    @Test fun rawFileKeepsItsOwnPicturesAndCrop() {
        val json = """{"elements":[{"type":"image","x":0,"y":0,"width":100,"height":50,"fileId":"f1",
            "crop":{"x":10,"y":5,"width":80,"height":40,"naturalWidth":400,"naturalHeight":200}}],
            "files":{"f1":{"mimeType":"image/jpeg","dataURL":"data:image/jpeg;base64,/9j/"}}}"""
        val svg = Excalidraw.toSvg(json)!!
        assertTrue(svg.contains("href=\"data:image/jpeg;base64,/9j/\""))
        assertTrue(svg.contains("viewBox=\"10 5 80 40\""))
        assertTrue(svg.contains("width=\"400\" height=\"200\""))
    }
}
