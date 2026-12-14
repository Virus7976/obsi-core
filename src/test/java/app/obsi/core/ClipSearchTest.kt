package app.obsi.core

import app.obsi.core.search.ClipSearch
import app.obsi.core.search.DeepSearch
import app.obsi.core.search.Embed
import app.obsi.core.search.SearchItem
import app.obsi.core.search.StaticModel
import app.obsi.core.search.WordPiece
import app.obsi.core.search.Words
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** The search must find what the Clips plugin finds: same word matches, same meaning numbers. */
class ClipSearchTest {
    @Test fun wordMatchesScoreAsInClips() {
        assertEquals(12, Words.fuzzyMatch("women", "The women of 1984")!!.score)
        assertEquals(8, Words.fuzzyMatch("omen", "The women of 1984")!!.score)
        assertEquals(5, Words.fuzzyMatch("woman", "The women of 1984 were watched.")!!.score)
        assertEquals(2, Words.fuzzyMatch("tmrw", "see you tomorrow")!!.score)
        assertNull(Words.fuzzyMatch("recieve", "you will receive it"))
        assertEquals(24, Words.fuzzyMatch("habit run", "Running habits form slowly")!!.score)
        assertNull(Words.fuzzyMatch("rest", "the best day"))
        assertNull(Words.fuzzyMatch("habit zebra", "Running habits form slowly"))
    }

    @Test fun closeMatchesComeBeforeLooseOnes() {
        val pool = listOf(SearchItem("a", "Women in 1984 were watched."), SearchItem("b", "A woman alone."), SearchItem("c", "Nothing here."))
        val hits = ClipSearch.typed("women", pool)
        assertEquals(listOf("a", "b"), hits.map { it.item.id })
        assertEquals(listOf("a"), ClipSearch.strong(hits, "women").map { it.item.id })
    }

    @Test fun aiGetsEvenPartsAndEachTextOnce() {
        assertEquals(listOf(45, 45), DeepSearch.evenParts((1..90).toList(), 80).map { it.size })
        val a = SearchItem("1", "Same words"); val b = SearchItem("2", "same  words"); val c = SearchItem("3", "Other")
        assertEquals(listOf("1", "3"), DeepSearch.onceEach(listOf(listOf(a, b), listOf(c)), 10).map { it.id })
        assertEquals("1. Same words (Book) [note: mine]", DeepSearch.numbered(listOf(a.copy(source = "Book", note = "mine")), 110, 60, emptyList()))
    }

    @Test fun piecesAsInBert() {
        val wp = WordPiece(listOf("[PAD]", "[UNK]", "the", "cafe", "'", "s", "naive", "don", "t", "!", "\"", ":", ",", "panic", "##s"))
        assertEquals(listOf("the", "cafe", "'", "s", "naive", "\"", "don", "'", "t", "panic", "!", "\""), wp.words("The café's naïve \"Don't panic!\""))
    }

    /** Needs the model Clips keeps; made with scratchpad meaning/ref.mjs. Skipped where the files are not. */
    @Test fun sameMeaningNumbersAsClips() {
        val dir = File(System.getenv("OBSI_MEANING_DIR") ?: "C:/Users/jakeg/AppData/Local/Temp/claude/d38ec8f849479dc8/c15be898-3ea5-4e05-9ab0-44073c9b64dd/scratchpad/meaning")
        assumeTrue(File(dir, "ref.json").exists() && File(dir, "potion-base-4M.bin").exists())
        val m = StaticModel(Embed.unpack(File(dir, "potion-base-4M.bin").readBytes()), WordPiece(File(dir, "vocab.txt").readText().split(Regex("\r?\n"))))
        val ref = app.obsi.core.ai.Ai.json.parseToJsonElement(File(dir, "ref.json").readText()) as JsonObject
        for (o in ref["out"] as JsonArray) {
            o as JsonObject
            val t = o["t"]!!.jsonPrimitive.content
            assertEquals(t, (o["ids"] as JsonArray).map { it.jsonPrimitive.content.toInt() }, m.pieces.encode(t))
            val v = m.embed(t)
            assertNotNull(v)
            (o["v"] as JsonArray).forEachIndexed { i, x -> assertEquals(t, x.jsonPrimitive.content.toFloat(), v!![i], 1e-5f) }
        }
        val sim = Embed.similarity(m.embed("Women should lead.")!!, m.embed("Leadership by women")!!)
        assertEquals(ref["sim"]!!.jsonPrimitive.content.toFloat(), sim, 1e-5f)
    }
}
