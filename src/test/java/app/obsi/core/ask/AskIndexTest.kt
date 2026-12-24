package app.obsi.core.ask

import app.obsi.core.ai.Knowledge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AskIndexTest {
    private fun rec(key: String, title: String, vararg ents: Knowledge.Entity, quotes: List<Knowledge.Quote> = emptyList(), claims: List<Knowledge.Claim> = emptyList()) =
        Knowledge.Record(1, Knowledge.recordId(key), key.substringBefore(':'), key, 1L, Knowledge.Source(title = title), entities = ents.toList(), quotes = quotes, claims = claims)

    private val dune = rec(
        "read:dune", "Dune",
        Knowledge.Entity("Paul Atreides", "person", listOf("Muad'Dib", "Usul"), "The heir of House Atreides", listOf(0, 2)),
        quotes = listOf(Knowledge.Quote("Fear is the mind-killer", part = 0)),
        claims = listOf(Knowledge.Claim("Spice extends life", part = 1)),
    )
    private val talk = rec("tube:v1", "A talk on fear", Knowledge.Entity("Seneca", "person", about = "A Stoic writer"), quotes = listOf(Knowledge.Quote("We suffer more in imagination than in reality")))

    @Test fun ranksTheRightRecordFirst() {
        val idx = AskIndex.index(listOf(dune, talk))
        assertEquals("read:dune", idx.search("mind-killer fear", 5).first().doc.itemKey)
        assertEquals("tube:v1", idx.search("imagination reality", 5).first().doc.itemKey)
    }

    @Test fun aliasesFindTheEntity() {
        val idx = AskIndex.index(listOf(dune, talk))
        val top = idx.search("Muad'Dib", 3).first().doc
        assertEquals("read:dune", top.itemKey)
    }

    @Test fun whoNeedsNoAi() {
        val l = AskIndex.lookup("Who is Usul?", listOf(dune, talk))
        assertNotNull(l)
        assertTrue(l!!.text, l.text.contains("heir"))
    }

    @Test fun questionsAreQuestions() {
        assertTrue(AskIndex.isQuestion("who is Seneca?"))
        assertTrue(AskIndex.isQuestion("what does Dune say about fear"))
        assertFalse(AskIndex.isQuestion("dune"))
    }

    @Test fun cacheKeyChangesWithTheRecords() {
        val idx = AskIndex.index(listOf(dune))
        val docs = AskIndex.snippets(idx.search("fear", 4))
        val a = AskIndex.cacheKey("What about fear?", docs)
        assertEquals(a, AskIndex.cacheKey("what about  fear", docs))
        val newer = AskIndex.snippets(AskIndex.index(listOf(dune.copy(updatedAt = 2L))).search("fear", 4))
        assertNotEquals(a, AskIndex.cacheKey("What about fear?", newer))
    }

    @Test fun snippetsStayShort() {
        val long = rec("read:x", "Long", quotes = List(30) { Knowledge.Quote("fear " + "word ".repeat(200)) })
        val docs = AskIndex.snippets(AskIndex.index(listOf(long)).search("fear", 30))
        assertTrue(docs.size <= 6)
        assertTrue(docs.sumOf { it.text.split(' ').size } <= 1300)
    }

    @Test fun everythingAboutJoinsAliases() {
        val other = rec("tube:v2", "Dune review", Knowledge.Entity("Muad'Dib", "person", about = "Paul's other name"), quotes = listOf(Knowledge.Quote("Muad'Dib rides the worm")))
        val hubs = About.hubs(listOf(dune, other, talk))
        val paul = About.find(hubs, "paul atreides").single()
        assertEquals(2, paul.mentions.size)
        val groups = About.everything(paul)
        assertEquals(2, groups.size)
        assertTrue(groups.any { g -> g.quotes.any { it.t.contains("worm") } })
    }

    @Test fun whoCitesTheItemItQuotes() {
        // The longest line came from the second item, yet [1] pointed at the first.
        val short = rec("tube:v2", "A short clip", Knowledge.Entity("Paul Atreides", "person", about = "A boy"))
        val l = AskIndex.lookup("Who is Paul Atreides?", listOf(short, dune))!!
        assertTrue(l.text, l.text.startsWith("Paul Atreides: The heir of House Atreides [1]"))
        assertEquals("read:dune", l.sources.first().itemKey)
        assertEquals("tube:v2", l.sources[1].itemKey)
        assertTrue(l.text, l.text.contains("A short clip [2]"))
    }

    @Test fun aSavedAnswerKeepsItsPropertiesReadable() {
        // A backslash or a "quote" in the question broke the note's YAML (Obsidian showed no properties).
        val a = Ask.Answer("Is C:\\Users a \"path\"?\nreally", "Yes [1].", listOf(Ask.Source(1, "read", "b1", "Dune", "", "words")), model = "DeepSeek deepseek-chat")
        val note = Ask.noteText(a, 0L)
        val q = note.lines().first { it.startsWith("question: ") }
        assertEquals("question: \"Is C:\\\\Users a \\\"path\\\"? really\"", q)
        assertTrue(note.contains("\n# Is C:\\Users a \"path\"? really\n"))
        assertTrue(note.contains("  - ai-made\n"))
    }
}
