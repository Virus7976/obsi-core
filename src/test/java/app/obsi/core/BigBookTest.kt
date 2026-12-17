package app.obsi.core

import app.obsi.core.data.ArticleDoc
import app.obsi.core.speech.ListenWindow
import app.obsi.core.speech.SpeechTimings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test

/**
 * A made-up book the size of a whole Bible: about 1,200 chapters, 31,000 verses, 800,000 words.
 * Big books broke the apps again and again: a crash, a hang, choppy scrolling. These checks run before
 * every release, so work that grows faster than the book (a copy per sentence, a search per word) fails
 * here and not on the phone. The time limits are about ten times what this PC takes, so a slow build
 * machine still passes and a real slowdown does not.
 *
 * Not covered here: drawing, spans and layout on the screen. Those need a phone.
 */
class BigBookTest {
    companion object {
        private lateinit var html: String
        private lateinit var built: ArticleDoc.Built

        @BeforeClass @JvmStatic fun makeBook() {
            val syll = listOf("ka", "lo", "mi", "ra", "te", "su", "no", "vi", "da", "pe", "an", "or", "el")
            var seed = 7L
            fun next(n: Int): Int { seed = (seed * 6364136223846793005L + 1442695040888963407L); return ((seed ushr 33) % n).toInt() }
            fun word() = buildString { repeat(1 + next(3)) { append(syll[next(syll.size)]) } }
            val sb = StringBuilder()
            for (ch in 1..1189) {
                sb.append("<h2>Chapter ").append(ch).append("</h2><p>")
                repeat(26) { v ->
                    sb.append("<sup>").append(v + 1).append("</sup>")
                    repeat(24 + next(6)) { i -> if (i > 0) sb.append(' '); sb.append(word()) }
                    sb.append(if (next(5) == 0) "? " else ". ")
                    if (v % 6 == 5) sb.append("</p><p>")
                }
                sb.append("</p>")
            }
            html = sb.toString()
            built = ArticleDoc.build(html, "A whole book")
        }

        private inline fun ms(block: () -> Unit): Long { val t = System.nanoTime(); block(); return (System.nanoTime() - t) / 1_000_000 }
    }

    @Test fun theBookIsReallyBig() {
        assertTrue("words: ${built.doc.words.size}", built.doc.words.size > 700_000)
        assertTrue("letters: ${built.doc.text.length}", built.doc.text.length > 3_000_000)
    }

    @Test fun buildingTheTextIsQuick() {
        val t = ms { ArticleDoc.build(html, "A whole book") }
        assertTrue("Building the text took $t ms", t < 3_000)
    }

    @Test fun cuttingItForReadAloudIsQuick() {
        val text = built.doc.text
        var pieces = 0
        val t = ms { text.split('\n').forEach { p -> pieces += SpeechTimings.pieces(p).size } }
        assertTrue("pieces: $pieces", pieces > 10_000)
        assertTrue("Cutting for read aloud took $t ms", t < 2_000)
    }

    @Test fun findLooksInTheWholeBookQuickly() {
        val text = built.doc.text
        // The last chapter's heading is near the very end, far from any reading place.
        var found = emptyList<IntRange>()
        val t = ms { found = app.obsi.core.data.TextFind.all(text, "chapter 1189") }
        assertEquals(1, found.size)
        assertEquals("Chapter 1189", text.substring(found[0].first, found[0].last + 1))
        assertTrue("Find took $t ms", t < 1_000)
        // A common word: stops at the limit, case ignored.
        val many = app.obsi.core.data.TextFind.all(text, "CHAPTER")
        assertEquals(app.obsi.core.data.TextFind.LIMIT, many.size)
        assertTrue(app.obsi.core.data.TextFind.all(text, "x").isEmpty())
    }

    @Test fun readAloudHoldsOnlyAWindow() {
        val total = 60_000
        for (start in listOf(0, 1, 30_000, total - 1)) {
            val w = ListenWindow.around(start, total)
            assertTrue("window $w", w.count() <= ListenWindow.SIZE)
            assertTrue("start $start is inside $w", start in w)
        }
        // Reading the whole book through: the player never holds more than a window and a step.
        var base = 0
        var held = ListenWindow.around(0, total).count()
        var most = held
        var said = 0
        while (base + held < total || said < held - 1) {
            said++
            ListenWindow.more(base, held, said, total)?.let { held += it.count() }
            val k = ListenWindow.drop(said)
            if (k > 0) { base += k; held -= k; said -= k }
            most = maxOf(most, held)
        }
        assertEquals(total, base + held)
        assertTrue("held at most $most", most <= ListenWindow.SIZE + ListenWindow.STEP)
        assertNull(ListenWindow.more(base, held, said, total))
    }
}
