package app.obsi.core

import app.obsi.core.ai.WordNotes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WordNotesTest {
    private val reply = """Sure: {"pos":"adjective, noun","say":"ˈkɑːdɪnəl","meanings":[{"pos":"adjective","def":"Of the greatest importance.","example":"A cardinal rule.","from":1},{"pos":"noun","def":"A senior priest.","example":"","from":0},{"pos":"noun","def":""}],"use":["Before a noun: a cardinal sin."],"mistakes":[],"like":[{"word":"chief","diff":"plainer"},{"word":""}],"roots":"From Latin cardo, hinge.","rootsFrom":"dictionary","examples":["Rule one is cardinal."]}"""

    @Test fun aReplyIsMadeSafe() {
        val n = WordNotes.parse(reply)!!
        assertEquals(2, n.meanings.size)
        assertEquals(listOf(1, 0), n.meanings.map { it.from })
        assertTrue(n.rootsFromDict)
        assertEquals(listOf("chief"), n.like.map { it.word })
        assertNull(WordNotes.parse("no json"))
        assertNull(WordNotes.parse("""{"meanings":[]}"""))
    }

    /**
     * The file is what the Spaced Writing plugin's own wordNoteText writes for this same answer (with a
     * dictionary page, then without). Made by running the plugin's code. When the plugin changes its note,
     * make the file again from it: this test then fails until the phone writes the same note.
     */
    @Test fun theNoteIsThePluginsNote() {
        val want = javaClass.classLoader!!.getResource("word-note-from-plugin.txt")!!.readText().replace("\r\n", "\n")
        val n = WordNotes.parse(reply)!!
        val got = WordNotes.text("cardinal", "most important", n, "2026-12-09", "deepseek-chat", "https://en.wiktionary.org/wiki/cardinal") +
            "=====\n" + WordNotes.text("cardinal", "", n, "2026-12-09", "deepseek-chat")
        assertEquals(want, got)
    }

    @Test fun theDictionaryIsRead() {
        val json = """[{"word":"cardinal","origin":"From Latin cardo.","sourceUrls":["https://en.wiktionary.org/wiki/cardinal"],
            "meanings":[{"partOfSpeech":"adjective","definitions":[{"definition":"Of fundamental importance."},{"definition":"Of fundamental importance."}]},
            {"partOfSpeech":"noun","definitions":[{"definition":"A senior official of the Church."},{"definition":"A bird."},{"definition":"c"},{"definition":"d"},{"definition":"e"}]}]}]"""
        val d = WordNotes.parseDict(json)!!
        assertEquals(listOf("adjective", "noun"), d.senses.map { it.pos })
        assertEquals(1, d.senses[0].defs.size)
        assertEquals(4, d.senses[1].defs.size)
        assertEquals("https://en.wiktionary.org/wiki/cardinal", d.source)
        assertNull(WordNotes.parseDict("""{"title":"No Definitions Found"}"""))
        val ask = WordNotes.ask("cardinal", "", d)
        assertTrue(ask.contains("Dictionary meanings (Wiktionary):\n1. adjective: Of fundamental importance.\n2. noun: A senior official"))
        assertTrue(ask.endsWith("Dictionary origin: From Latin cardo."))
        assertTrue(WordNotes.ask("zzq", "", null).contains("from 0"))
    }

    @Test fun fileNamesAndFolder() {
        assertEquals("a cardinal sin", WordNotes.fileName("  a cardinal  sin? "))
        assertEquals("Words", WordNotes.folderFrom(null))
        assertEquals("Vocab/Notes", WordNotes.folderFrom("""{"settings":{"wordFolder":"/Vocab/Notes/"}}"""))
        assertEquals("Words", WordNotes.folderFrom("""{"wordFolder":"../x"}"""))
        assertEquals("https://en.wiktionary.org/wiki/a_cardinal_sin", WordNotes.wiktionaryUrl(" a cardinal sin"))
    }
}
