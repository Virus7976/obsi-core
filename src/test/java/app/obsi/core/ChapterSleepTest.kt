package app.obsi.core

import app.obsi.core.speech.ListenDoc
import app.obsi.core.speech.ListenMark
import app.obsi.core.speech.ListenSkip
import org.junit.Assert.assertEquals
import org.junit.Test

class ChapterSleepTest {
    private fun doc(vararg heads: Pair<Int, Int>) = ListenDoc(
        "id", "Title", "", List(40) { "Paragraph $it." },
        marks = heads.map { (p, level) -> ListenMark(p, 0, 5, "heading", level) },
    )

    @Test fun chaptersAreTheLevelUsedMost() {
        // One h1 title, chapters in h2, sections in h3.
        val d = doc(1 to 1, 3 to 2, 5 to 3, 10 to 2, 12 to 3, 20 to 2)
        assertEquals(setOf(1, 3, 10, 20), ListenSkip.chapterStarts(d))
    }

    @Test fun partsAboveChaptersAlsoEndAChapter() {
        val d = doc(2 to 1, 3 to 2, 8 to 2, 15 to 1, 16 to 2)
        assertEquals(setOf(2, 3, 8, 15, 16), ListenSkip.chapterStarts(d))
    }

    @Test fun noChaptersWithoutHeadings() {
        assertEquals(emptySet<Int>(), ListenSkip.chapterStarts(doc()))
        assertEquals(emptySet<Int>(), ListenSkip.chapterStarts(doc(4 to 2)))
    }
}
