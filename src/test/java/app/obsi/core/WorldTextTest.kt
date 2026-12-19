package app.obsi.core

import app.obsi.core.data.ArticleDoc
import app.obsi.core.data.Cue
import app.obsi.core.data.Epub
import app.obsi.core.data.Highlights
import app.obsi.core.data.TranscriptData
import app.obsi.core.data.Transcripts
import app.obsi.core.search.ClipSearch
import app.obsi.core.search.SearchItem
import app.obsi.core.search.Words
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** Text from anywhere in the world: digits Clips can read, Chinese/Japanese/Thai words, and search that ignores accents. */
class WorldTextTest {
    // ---- times in notes and links

    @Test fun timesUsePlainDigitsInAnyLanguage() {
        val before = Locale.getDefault()
        try {
            for (tag in listOf("ar", "fa", "bn", "hi-IN", "ar-EG")) {
                Locale.setDefault(Locale.forLanguageTag(tag))
                assertEquals("1:05", Transcripts.formatTime(65.0))
                assertEquals("1:01:01", Transcripts.formatTime(3661.0))
                val vtt = Transcripts.toVtt(TranscriptData(cues = listOf(Cue(1.5, 2.0, "hi"))))
                assertTrue(vtt, vtt.contains("00:00:01.500 --> 00:00:03.500"))
            }
        } finally {
            Locale.setDefault(before)
        }
    }

    // ---- words in Chinese, Japanese and Thai

    private fun wordsOf(b: ArticleDoc.Built) = b.doc.words.map { b.doc.text.substring(it.charStart, it.charEnd) }

    @Test fun latinTextSplitsExactlyAsBefore() {
        val html = "<p>The <b>quick</b>brown fox—jumps over “the” lazy dog. <a href=\"#x\">Link</a>ed words, e.g. U.S.A. 3.14 don’t</p>" +
            "<p>Second <em>para</em>graph, with <sup><a href=\"#n1\">1</a></sup> a note.</p>"
        val old = ArticleDoc.build(html)
        val new = ArticleDoc.build(html, splitRuns = true)
        assertEquals(old.doc.text, new.doc.text)
        assertEquals(old.doc.words, new.doc.words)
        assertEquals(old.doc.paras, new.doc.paras)
        assertEquals(
            listOf("The", "quickbrown", "fox—jumps", "over", "“the”", "lazy", "dog.", "Linked", "words,", "e.g.", "U.S.A.", "3.14", "don’t"),
            wordsOf(ArticleDoc.build(html.substringBefore("<p>Second"), splitRuns = true)),
        )
    }

    @Test fun japaneseIsCutIntoWords() {
        val html = "<p>私は東京に住んでいます。毎日、電車で会社に行きます。</p>"
        assertEquals(1, ArticleDoc.build(html).doc.words.size)
        val b = ArticleDoc.build(html, splitRuns = true)
        val words = wordsOf(b)
        // Android cuts by a dictionary; the desktop Java these tests run on at least where the script changes.
        assertTrue(words.toString(), words.size > 2)
        // Every word has a letter; marks like 。 and 、 go with the word before them.
        assertTrue(words.toString(), words.all { w -> w.any { it.isLetterOrDigit() } })
        assertTrue(words.toString(), words.any { it.endsWith("。") })
        assertEquals("私は東京に住んでいます。毎日、電車で会社に行きます。", words.joinToString(""))
        // Numbered one after another, with no gap or overlap.
        b.doc.words.zipWithNext().forEach { (a, c) -> assertEquals(a.charEnd, c.charStart) }
        b.doc.words.forEachIndexed { i, w -> assertEquals(i.toDouble(), w.start, 0.0) }
    }

    @Test fun chineseAndThaiCoverTheirText() {
        for (t in listOf("我们今天去公园散步。", "สวัสดีครับวันนี้อากาศดี")) {
            val b = ArticleDoc.build("<p>$t</p>", splitRuns = true)
            assertEquals(t, wordsOf(b).joinToString(""))
            assertTrue(b.doc.words.isNotEmpty())
        }
    }

    @Test fun latinWordsBesideJapaneseStayWhole() {
        val words = wordsOf(ArticleDoc.build("<p>Hello 東京タワー world, iPhoneを買った。</p>", splitRuns = true))
        assertEquals("Hello", words.first())
        assertTrue(words.toString(), "world," in words)
        assertTrue(words.toString(), words.any { it == "iPhone" || it.startsWith("iPhone") })
    }

    @Test fun pagesKeepTheOldCutUntilTheAppSaysWhichAreOld() {
        val html = "<p>私は東京に住んでいます。</p>"
        val dir = kotlin.io.path.createTempDirectory("cut").toFile()
        val list = java.io.File(dir, "old-cut.txt")
        try {
            // Nothing set yet: every page keeps the old cut, so no saved highlight moves.
            assertEquals(1, ArticleDoc.cached("cutA", html).doc.words.size)
            ArticleDoc.keepOldCut(list) { listOf("cutA") }
            assertEquals(1, ArticleDoc.cached("cutA", html).doc.words.size)
            assertTrue(ArticleDoc.cached("cutB", html).doc.words.size > 1)
            // Read back later, not written again: a page added since keeps its real words.
            ArticleDoc.keepOldCut(list) { listOf("cutA", "cutB") }
            assertTrue(ArticleDoc.cached("cutB", html).doc.words.size > 1)
            // A page with no such text is the same either way.
            assertEquals(ArticleDoc.cached("cutA", "<p>Plain words.</p>").doc.words, ArticleDoc.cached("cutB", "<p>Plain words.</p>").doc.words)
        } finally {
            ArticleDoc.keepWholeRuns = { true }
            dir.deleteRecursively()
        }
    }

    // ---- sentence ends

    @Test fun japaneseFullStopsEndSentences() {
        assertTrue(Highlights.endsSentence("今日は。明日", 2))
        assertTrue(Highlights.endsSentence("本当？", 2))
        assertFalse(Highlights.endsSentence("e.g., this", 1))
        assertTrue(Highlights.wordEndsSentence("です。」"))
        assertTrue(Highlights.wordEndsSentence("end.\""))
        assertFalse(Highlights.wordEndsSentence("words,"))
        val t = "最初の文です。二番目の文です。三番目の文です。"
        val s = t.indexOf("二")
        val e = t.indexOf("三")
        val (before, after) = Highlights.aroundText(t, s, e, chars = 3)
        assertEquals("", before)
        assertEquals("三番目", after)
    }

    // ---- search that ignores accents and apostrophes

    @Test fun foldedSearchFindsAccentsAndApostrophes() {
        val text = "I don’t like the Café."
        val m = Words.fuzzyMatch("dont", text)
        assertNotNull(m)
        assertEquals("don’t", text.substring(m!!.ranges[0].first, m.ranges[0].last + 1))
        val c = Words.fuzzyMatch("cafe", text)!!
        assertEquals("Café", text.substring(c.ranges[0].first, c.ranges[0].last + 1))
        assertEquals(12, c.score)
        // An accent written as its own mark is part of the letter.
        val d = "Cafe\u0301 au lait"
        val r = Words.fuzzyMatch("cafe", d)!!.ranges[0]
        assertEquals("Cafe\u0301", d.substring(r.first, r.last + 1))
        assertNotNull(Words.fuzzyMatch("don't", "I dont know"))
        assertNotNull(Words.fuzzyMatch("rock and roll", "rock-and-roll"))
        assertNotNull(Words.fuzzyMatch("東京", "私は東京に住んでいます"))
        assertNull(Words.fuzzyMatch("tea", "I don’t like the Café."))
    }

    @Test fun clipSearchUsesTheFold() {
        val pool = listOf(SearchItem("a", "Naïve café owners don’t panic."), SearchItem("b", "Nothing here."))
        val hits = ClipSearch.typed("naive cafe dont", pool)
        assertEquals(listOf("a"), hits.map { it.item.id })
        assertEquals(listOf("a"), ClipSearch.strong(hits, "naive cafe dont").map { it.item.id })
    }

    @Test fun normalizeMatchesClips() {
        assertEquals("dont cafe 東 京 привет", Words.normalize("Don’t  Café, 東京! Привет"))
        assertEquals("dont cafe", Words.legacyNormalize("Don’t  Café, 東京!"))
        val f = Words.fold("Ünïcode ’quotes’")
        assertEquals("unicode quotes", f.text)
        assertTrue(f.has("quotes"))
        assertTrue(f.startsWord("quo"))
        assertFalse(f.startsWord("uotes"))
        assertEquals(1, f.count("unicode"))
        assertTrue(Words.fold("Hello,   world").has("hello world"))
        assertEquals("Café", Words.fuzzyName("Café Society", "cafe")!!.at.map { "Café Society"[it] }.joinToString(""))
    }

    // ---- too-big books

    @Test fun aHugePageIsTooBigNotBroken() {
        val big = ByteArray(2048)
        try {
            Epub.readCapped(big.inputStream(), -1, max = 1024)
            throw AssertionError("should be too big")
        } catch (e: Epub.TooBig) {
            assertEquals("This book is too big to open.", e.message)
        }
        // The size the zip claims is checked first.
        try { Epub.readCapped(ByteArray(0).inputStream(), 4096, max = 1024); throw AssertionError("should be too big") } catch (e: Epub.TooBig) {}
        assertEquals(1000, Epub.readCapped(ByteArray(1000).inputStream(), 1000, max = 1024).size)
    }
}
