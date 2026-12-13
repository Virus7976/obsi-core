package app.obsi.core

import app.obsi.core.data.Lookup
import app.obsi.core.ui.focusLetter
import app.obsi.core.ui.speedDelay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LookupTest {
    private val wiktionary = """{"fr":[{"partOfSpeech":"Noun","language":"French","definitions":[{"definition":"quarantaine"}]}],
        "en":[{"partOfSpeech":"Noun","language":"English","definitions":[
          {"definition":"<a rel=\"mw:WikiLink\" href=\"/wiki/plural\">plural</a> of <i>forty</i>"},
          {"definition":"The fifth decade of a century","examples":["My ma was born in the <b>forties</b>."]},
          {"definition":"<span></span>"}]},
          {"partOfSpeech":"Adjective","language":"English","definitions":[{"definition":"From the 1940s."}]}]}"""

    @Test fun englishFirstAndEmptyMeaningsDropped() {
        val parts = Lookup.parseWiktionary(wiktionary, "en")
        assertEquals(listOf("Noun", "Adjective", "Noun"), parts.map { it.name })
        assertEquals("English", parts[0].language)
        assertEquals(2, parts[0].senses.size)
        assertTrue(parts[0].senses[0].html.contains("/wiki/plural"))
        assertEquals(listOf("My ma was born in the <b>forties</b>."), parts[0].senses[1].examples)
        // The book's language comes first when it is not English.
        assertEquals("French", Lookup.parseWiktionary(wiktionary, "fr")[0].language)
    }

    @Test fun symbolsAfterRealWords() {
        val no = """{"en":[{"partOfSpeech":"Symbol","language":"Translingual","definitions":[{"definition":"Code for Norwegian."}]},
            {"partOfSpeech":"Determiner","language":"English","definitions":[{"definition":"Not any."}]}]}"""
        val parts = Lookup.parseWiktionary(no, "en")
        assertEquals(listOf("Determiner", "Symbol"), parts.map { it.name })
    }

    @Test fun vocabMerge() {
        val now = 1_000_000_000_000L
        val a = app.obsi.core.data.VocabWord("Serendipity", "learning", at = now - 10)
        val b = app.obsi.core.data.VocabWord("serendipity", "mastered", at = now)
        val gone = app.obsi.core.data.VocabWord("labyrinth", "learning", at = now, gone = true)
        val old = app.obsi.core.data.VocabWord("labyrinth", "learning", at = now - 5)
        val out = app.obsi.core.data.VocabMerge.merge(listOf(a, old), listOf(b, gone), now)
        // Newest change wins for each word, whatever its case; a newer removal beats an older save.
        assertEquals("mastered", out.first { it.key == "serendipity" }.status)
        assertTrue(out.first { it.key == "labyrinth" }.gone)
    }

    @Test fun wikipedia() {
        val w = Lookup.parseWiki("""{"type":"disambiguation","title":"Forties","extract":"Forties may refer to:","thumbnail":{"source":"https://x/p.jpg"},
            "content_urls":{"mobile":{"page":"https://en.m.wikipedia.org/wiki/Forties"}}}""")!!
        assertEquals("Forties", w.title)
        assertEquals("https://x/p.jpg", w.picture)
        assertTrue(w.list)
        assertNull(Lookup.parseWiki("""{"title":"x","extract":""}"""))
        assertTrue(Lookup.parseWiktionary("not json").isEmpty())
    }

    @Test fun cleanWord() {
        assertEquals("forties", Lookup.clean("  “forties,” "))
        assertEquals("don't", Lookup.clean("don't."))
        assertEquals("cleavage", Lookup.clean("cleavage382383"))
        assertEquals("do", Lookup.clean("do.343379380"))
        assertEquals("brassières", Lookup.clean("brassières,"))
        assertEquals("1943", Lookup.clean("1943"))
        assertEquals("COVID-19", Lookup.clean("COVID-19"))
    }

    @Test fun speedReading() {
        assertEquals(200L, speedDelay("word", 300))
        assertEquals(400L, speedDelay("end.", 300))
        assertEquals(300L, speedDelay("pause,", 300))
        assertEquals(1, focusLetter("word"))
        assertEquals(0, focusLetter("a"))
    }

    @Test fun aSpellingFixIsOnlyARealOtherWord() {
        assertEquals("brassiere", app.obsi.core.ai.Spelling.pick("{\"word\": \"brassiere\"}", "brassier"))
        assertEquals("receive", app.obsi.core.ai.Spelling.pick("```json\n{\"word\": \"receive.\"}\n```", "recieve"))
        assertEquals(null, app.obsi.core.ai.Spelling.pick("{\"word\": \"Brassier\"}", "brassier"))
        assertEquals(null, app.obsi.core.ai.Spelling.pick("{\"word\": \"cleavage 382\"}", "cleavage382"))
        assertEquals(null, app.obsi.core.ai.Spelling.pick("I think you mean brassiere", "brassier"))
        assertEquals(null, app.obsi.core.ai.Spelling.pick("{\"word\": \"a b c d\"}", "x"))
    }

    @Test fun aStyleBlockIsNotPartOfAMeaning() {
        val text = "{\"en\":[{\"partOfSpeech\":\"Noun\",\"language\":\"English\",\"definitions\":[{\"definition\":\"Synonym of <a>bra</a>.<style data-mw-deduplicate=\\\"x\\\">.mw-parser-output .defdate{font-size:smaller}</style>\"}]}]}"
        val sense = Lookup.parseWiktionary(text).single().senses.single()
        assertEquals("Synonym of bra.", Lookup.stripTags(sense.html))
        assertEquals(false, ".mw-parser" in sense.html)
    }
}
