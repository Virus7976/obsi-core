package app.obsi.core

import app.obsi.core.data.TextIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import kotlin.random.Random

class TextIndexTest {
    private fun index(body: String) = TextIndex(Files.createTempDirectory("ti").toFile(), { null }, { 0L }, { body })

    @Test fun theFastFindGivesWhatIndexOfGives() {
        val idx = index("")
        val r = Random(3)
        val letters = "aAbBcC .Éé"
        repeat(3000) {
            val body = String(CharArray(r.nextInt(0, 60)) { letters[r.nextInt(letters.length)] })
            val q = String(CharArray(r.nextInt(1, 4)) { letters[r.nextInt(letters.length)] })
            val from = r.nextInt(0, body.length + 1)
            assertEquals("'$q' in '$body' from $from", body.indexOf(q, from, ignoreCase = true), idx.find(body, q, from))
        }
    }

    @Test fun eachMatchSaysWhichWordItIsAt() {
        val r = Random(5)
        val words = List(500) { if (r.nextInt(40) == 0) "Posterity" else listOf("one", "two", "three", "posterity.")[r.nextInt(4)] }
        val body = words.joinToString(" ")
        val found = index(body).search("posterity", listOf(TextIndex.Item("b", true)), perItem = 50, limit = 50)
        assertTrue(found.size > 3)
        // The matches in order are the posterity words in order: the same word numbers, counted the long way.
        val expected = words.indices.filter { words[it].startsWith("posterity", ignoreCase = true) }.take(found.size).map { it.toDouble() }
        assertEquals(expected, found.map { it.at })
    }

    @Test fun aStoppedSearchStops() {
        val found = index("posterity posterity").search("posterity", listOf(TextIndex.Item("b", true)), alive = { false })
        assertEquals(0, found.size)
    }
}
