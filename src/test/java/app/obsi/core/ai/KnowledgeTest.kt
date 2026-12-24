package app.obsi.core.ai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class KnowledgeTest {
    private val now = 1_766_500_000_000L

    private fun part(i: Int, text: String, r: Analysis.Result) = AnalysisMemory.PartRecord(
        key = "k$i", textHash = "h$i", itemKey = "read:b1", index = i, parts = 2, start = i * 1000, words = Analysis.words(text), text = text, result = r, at = now,
    )

    private val result = Analysis.Result(
        summary = "A book about engines.",
        keyIdeas = listOf("Machines can weave patterns"),
        claims = listOf(Analysis.Claim("The engine could compute any table", "Notes G", "strong")),
        quotes = listOf(Analysis.Quote("weaves algebraic patterns", why = "the famous line")),
        entities = listOf(Analysis.Entity("Ada Lovelace", "person", "Wrote the notes", listOf("Ada"), mentions = 4)),
        sections = listOf(Analysis.Section("Two", summary = "The second chapter")),
        takes = mapOf("H1" to "She sees beyond numbers"),
    )

    private val parts = listOf(
        part(0, "## One\nCharles Babbage drew the engine.", Analysis.Result(summary = "Babbage")),
        part(1, "## Two\nAda Lovelace says it weaves algebraic patterns.", Analysis.Result(
            claims = listOf(Analysis.Claim("The engine could compute any table")),
            entities = listOf(Analysis.Entity("Ada Lovelace", "person")),
        )),
    )

    private fun input() = Knowledge.Input(
        itemKey = "read:b1",
        source = Knowledge.Source(kind = "book", title = "The Engine", author = "A. Writer", isbn = "9780000000001"),
        now = now, result = result, mode = "deep", parts = parts,
        labels = mapOf("H1" to "abc-123"), highlights = mapOf("abc-123" to "Ada says it weaves algebraic patterns"),
        run = Knowledge.Run("r1", now, "deep", "DeepSeek", "deepseek-chat", 1000, 200),
    )

    @Test fun buildsTheRecordWithPlaces() {
        val r = Knowledge.build(input(), null)
        assertEquals(1, r.v)
        assertEquals(Knowledge.recordId("read:b1"), r.id)
        assertTrue(r.id.matches(Regex("kr_[0-9a-f]{12}")))
        assertEquals("deep", r.basis)
        assertEquals("9780000000001", r.source.isbn)
        val q = r.quotes.single()
        assertEquals(1, q.part)
        assertEquals(1, q.at.ch) // the second chapter, counted from 0
        assertEquals(1, r.claims.single().part)
        assertEquals(listOf(1), r.entities.single().parts)
        assertEquals("She sees beyond numbers", r.hl["hl-abc123"]?.take)
        assertEquals(listOf("Ada Lovelace"), r.hl["hl-abc123"]?.ents)
        assertEquals(1, r.runs.size)
    }

    @Test fun highlightsNeverReplaceDeep() {
        val deep = Knowledge.build(input(), null)
        val hl = Knowledge.build(
            Knowledge.Input("read:b1", Knowledge.Source(), now + 1, Analysis.Result(summary = "short", takes = mapOf("H1" to "new take")), "highlights",
                labels = mapOf("H1" to "abc-123")),
            deep,
        )
        assertEquals("A book about engines.", hl.summary)
        assertEquals("new take", hl.hl["hl-abc123"]?.take)
        assertEquals("deep", hl.basis)
        assertEquals("9780000000001", hl.source.isbn)
    }

    @Test fun fieldNamesMatchTheClipsReader() {
        val o = Json.parseToJsonElement(Knowledge.mirror(Knowledge.build(input(), null))).jsonObject
        assertEquals(1, o["v"]!!.jsonPrimitive.int)
        for (k in listOf("id", "app", "itemKey", "updatedAt", "source", "runs", "parts", "summary", "claims", "quotes", "entities", "hl")) assertTrue(k, k in o)
        val run = o["runs"]!!.jsonArray[0].jsonObject
        assertTrue("in" in run && "out" in run)
        val e = o["entities"]!!.jsonArray[0].jsonObject
        assertTrue("n" in e && "k" in e && "al" in e)
        val q = o["quotes"]!!.jsonArray[0].jsonObject
        assertTrue("t" in q && "at" in q)
        assertTrue((o["hl"] as JsonObject).keys.all { it.startsWith("hl-") })
        assertFalse("basis" in o) // the master's own field stays off the vault copy
    }

    @Test fun mirrorStaysUnderTheCapOnABigBook() {
        val big = "word ".repeat(120)
        val r = Knowledge.build(input(), null).copy(
            parts = List(300) { Knowledge.Part(it, "h$it", digest = big, heads = listOf("Chapter $it")) },
            claims = List(200) { Knowledge.Claim("claim $it $big", big) },
            quotes = List(200) { Knowledge.Quote("quote $it $big", big) },
            entities = List(500) { Knowledge.Entity("Name $it", about = big, al = List(20) { a -> "alias$a" }) },
            hl = (0 until 2000).associate { "hl-$it" to Knowledge.Take(big, context = big) },
        )
        val m = Knowledge.mirror(r)
        assertTrue(m.toByteArray().size <= Knowledge.MIRROR_MAX)
        val o = Json.parseToJsonElement(m).jsonObject
        assertTrue(o["entities"]!!.jsonArray.size <= Knowledge.ENTITIES)
        assertTrue(o["quotes"]!!.jsonArray.size <= Knowledge.QUOTES)
        assertTrue(o["claims"]!!.jsonArray.size <= Knowledge.CLAIMS)
    }

    @Test fun trimCapsDigests() {
        val r = Knowledge.build(input(), null).copy(parts = listOf(Knowledge.Part(0, digest = "w ".repeat(300))))
        val t = Knowledge.trimmed(r, 0)
        assertTrue(t.parts[0].digest.split(' ').size <= Knowledge.DIGEST_WORDS + 1)
    }

    @Test fun mirrorPathIsWhereClipsLooks() {
        val p = Knowledge.mirrorPath("Obsi/ObsiRead", "The Engine: a story?", "read:b1")
        assertTrue(p, p.matches(Regex("Obsi/[^/]+/Knowledge/[^/]+\\.json")))
    }

    @Test fun keyedFileMovesTheOldFile() {
        val dir = Files.createTempDirectory("keyed").toFile()
        val name = "book|The Engine|Ada"
        File(dir, "lore-" + name.hashCode().toString(16) + ".txt").writeText("kept")
        val f = HighlightContext.keyedFile(dir, name, ".txt", prefix = "lore-")
        assertEquals("kept", f.readText())
        assertTrue(f.name.matches(Regex("lore-[0-9a-f]{24}\\.txt")))
        assertEquals(1, dir.listFiles()!!.size)
        dir.deleteRecursively()
    }

    @Test fun mirrorNeverGoesOverTheCapEvenWithHugeLines() {
        // Long questions, tags, numbers and a long title were never cut: the copy grew past what Clips reads.
        val huge = "x".repeat(20_000)
        val r = Knowledge.build(input(), null).copy(
            source = Knowledge.Source(title = huge, url = huge, author = huge),
            questions = List(10) { huge }, tags = List(30) { huge },
            numbers = List(60) { Knowledge.Figure(huge, huge) }, dates = List(60) { Knowledge.Dated(huge, huge) },
            hl = (0 until 2000).associate { "hl-$it" to Knowledge.Take(huge, context = huge, title = huge) },
        )
        val m = Knowledge.mirror(r)
        assertTrue(m.toByteArray().size.toString(), m.toByteArray().size <= Knowledge.MIRROR_MAX)
        assertEquals("read:b1", Json.parseToJsonElement(m).jsonObject["itemKey"]!!.jsonPrimitive.content)
        // A tiny cap still gives a file that reads.
        val small = Knowledge.mirror(r, 4_000)
        assertTrue(small.toByteArray().size <= 4_000)
        assertEquals(1, Json.parseToJsonElement(small).jsonObject["v"]!!.jsonPrimitive.int)
    }

    @Test fun theVaultCopyKeepsItsFirstName() {
        val first = "Obsi/ObsiRead/Knowledge/The Engine 1a2b3c.json"
        val deep = Knowledge.build(input().let { Knowledge.Input(it.itemKey, it.source, it.now, it.result, it.mode, it.parts, it.labels, it.highlights, run = it.run, mirror = first) }, null)
        assertEquals(first, deep.mirror)
        // The highlight context names the item by the app's own title, which can differ: it used to move the copy,
        // leaving the old file behind as a second record of the same item.
        val ctx = Knowledge.build(Knowledge.Input("read:b1", Knowledge.Source(), now + 5, context = mapOf("hl-abc123" to Knowledge.Take("t")), mirror = "Obsi/ObsiRead/Knowledge/Engine 1a2b3c.json"), deep)
        assertEquals(first, ctx.mirror)
        val again = Knowledge.build(Knowledge.Input("read:b1", Knowledge.Source(), now + 9, result, "deep", parts, mirror = "Obsi/ObsiRead/Knowledge/Engine 2 1a2b3c.json"), ctx)
        assertEquals(first, again.mirror)
        assertFalse("mirror" in Json.parseToJsonElement(Knowledge.mirror(again)).jsonObject)
    }
}
