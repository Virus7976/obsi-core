package app.obsi.core

import app.obsi.core.data.ArticleDoc
import app.obsi.core.data.BuiltFile
import app.obsi.core.data.Cue
import app.obsi.core.data.Line
import app.obsi.core.data.TranscriptDoc
import app.obsi.core.data.TranscriptTurns
import app.obsi.core.export.Captions
import app.obsi.core.export.ExportDoc
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SpeakerTurnsTest {
    /** The opening of a real two-person podcast, as YouTube gives it: ">>" where the voice changes. */
    private val podcast = """
        [0:00] Gary the Numbers Guy, GG 33. Welcome
        [0:03] back to the Jagnut podcast.
        [0:04] >> Appreciate you having me on again,
        [0:05] brother. How you been?
        [0:06] >> I'm doing all right. Yeah, it's good to
        [0:08] see you. All right. Gary, for people who
        [0:10] don't
        [0:11] know you, how do you use numbers?
        [0:30] >> Well, people are born, they are
        [0:32] imprinted with energy.
    """.trimIndent().lines().map { l ->
        val t = l.substringAfter('[').substringBefore(']').split(':')
        Pair(t[0].toDouble() * 60 + t[1].toDouble(), l.substringAfter("] "))
    }
    private val cues = podcast.mapIndexed { i, (t, text) -> Cue(t, (podcast.getOrNull(i + 1)?.first ?: t + 2) - t, text) }
    private fun doc(c: List<Cue> = cues, speakers: Boolean = true) = TranscriptDoc.build(c, emptyList(), 1, false, speakers = speakers)
    private fun one(text: String) = doc(listOf(Cue(0.0, 3.0, text)))
    private fun word(d: TranscriptDoc, i: Int) = d.text.substring(d.words[i].charStart, d.words[i].charEnd)

    // ---------- turns from ">>"

    @Test fun eachMarkStartsATurnAndAParagraph() {
        val d = doc()
        // The opening voice (the host, before any mark), then one turn per ">>".
        assertEquals(4, d.turns.size)
        assertEquals(0, d.turns[0].word)
        assertTrue(d.turns[0].mark.isEmpty())
        for (t in d.turns.drop(1)) {
            assertEquals(">>", word(d, t.word))
            assertTrue("a turn starts a paragraph", d.paras.any { it.firstWord == t.word })
            assertEquals(">> ", d.text.substring(t.mark.first, t.mark.last + 1))
        }
        assertEquals(listOf("v0", "v1", "v0", "v1"), TranscriptTurns.voices(d.turns).toList())
    }

    @Test fun savedHighlightsKeepTheirPlace() {
        val on = doc()
        val off = doc(speakers = false)
        assertTrue(off.turns.isEmpty())
        assertEquals(off.words.size, on.words.size)
        for (i in on.words.indices) assertEquals(word(off, i), word(on, i))
        assertEquals(off.plainText(0, off.words.lastIndex), on.plainText(0, on.words.lastIndex))
    }

    // ---------- dialogue dashes

    @Test fun dashesAtALineStartAreTwoVoices() {
        val d = one("- Where are you going? - Out.")
        assertEquals(listOf(0, 5), d.turns.map { it.word })
        assertEquals("Where are you going? Out.", d.plainText(0, d.words.lastIndex))
        assertEquals(listOf("v0", "v1"), TranscriptTurns.voices(d.turns).toList())
    }

    @Test fun aDashStuckToTheWordIsLeftOutOfACopy() {
        val d = one("-Hi there. -Hello.")
        assertEquals(listOf(0, 2), d.turns.map { it.word })
        assertEquals("Hi there. Hello.", d.plainText(0, d.words.lastIndex))
        assertEquals("-", d.text.substring(d.turns[1].mark.first, d.turns[1].mark.last + 1))
    }

    @Test fun aDashInsideASentenceIsNoTurn() {
        assertTrue(one("It was - you know - fine.").turns.isEmpty())
        // A caption that starts with a dash in the middle of a sentence is no turn either.
        val d = doc(listOf(Cue(0.0, 2.0, "and then"), Cue(2.0, 2.0, "- you know - it")))
        assertTrue(d.turns.isEmpty())
    }

    // ---------- names for the hard of hearing

    @Test fun namesInManyStyles() {
        assertEquals("John", one("JOHN: Hello there.").turns.single().speaker)
        assertEquals("Mary", one("[Mary] Hi.").turns.single().speaker)
        assertEquals("Mary", one("(MARY) Hi.").turns.single().speaker)
        assertEquals("Mary", one("[MARY]: Hi.").turns.single().speaker)
        assertEquals("Dr. Smith", one("DR. SMITH: Sit down.").turns.single().speaker)
        assertEquals("John", one("- JOHN: Hi.").turns.single().speaker)
        assertEquals("John", one("-JOHN: Hi.").turns.single().speaker)
        assertEquals("Gary", one(">> Gary: thanks for having me").turns.single().speaker)
        // Two people in one subtitle.
        val two = one("- JOHN: Ready? - MARY: Yes.")
        assertEquals(listOf("John", "Mary"), two.turns.map { it.speaker })
        assertEquals("Ready? Yes.", two.plainText(0, two.words.lastIndex))
    }

    @Test fun soundsAndNotesAreNotNames() {
        assertTrue(one("[LAUGHS] okay then.").turns.isEmpty())
        assertTrue(one("[music] la la").turns.isEmpty())
        assertTrue(one("(laughs) okay").turns.isEmpty())
        assertTrue(one("[Applause] Thank you.").turns.isEmpty())
        assertTrue(one("OK: here we go.").turns.isEmpty())
        // "Look:" in Title Case at a sentence start is speech, not a name.
        assertTrue(one("Look: it works.").turns.isEmpty())
        // ">>" before a sound: a turn with no name.
        assertNull(one("Yes. >> [music] okay").turns.last().speaker)
    }

    // ---------- names you give

    @Test fun aNameGoesToEveryTurnOfThatVoice() {
        val d = doc()
        val voices = TranscriptTurns.voices(d.turns)
        var names = TranscriptTurns.rename(emptyMap(), d.turns, 1, "Gary", onlyThis = false)
        assertEquals(mapOf("v1" to "Gary"), names)
        assertEquals("Gary", TranscriptTurns.who(d.turns, voices, 1, names).name)
        assertEquals("Gary", TranscriptTurns.who(d.turns, voices, 3, names).name)
        assertNull(TranscriptTurns.who(d.turns, voices, 2, names).name)
        assertEquals("Speaker 1", TranscriptTurns.who(d.turns, voices, 2, names).label)
        // Fixing one turn leaves the rest of the voice alone.
        names = TranscriptTurns.rename(names, d.turns, 3, "Ann", onlyThis = true)
        assertEquals("Ann", TranscriptTurns.who(d.turns, voices, 3, names).name)
        assertEquals("Gary", TranscriptTurns.who(d.turns, voices, 1, names).name)
        // A blank name takes it away.
        names = TranscriptTurns.rename(names, d.turns, 1, " ", onlyThis = false)
        assertNull(TranscriptTurns.who(d.turns, voices, 1, names).name)
    }

    @Test fun captionNamesShowUntilRenamed() {
        val d = one("- JOHN: Ready? - Yes.")
        val voices = TranscriptTurns.voices(d.turns)
        assertEquals("John", TranscriptTurns.who(d.turns, voices, 0, emptyMap()).label)
        assertEquals("Speaker 1", TranscriptTurns.who(d.turns, voices, 1, emptyMap()).label)
        assertEquals("Johnny", TranscriptTurns.who(d.turns, voices, 0, mapOf("n:john" to "Johnny")).name)
    }

    // ---------- copy, export and AI text

    @Test fun aCopyAcrossATurnKeepsTheTurns() {
        val d = doc()
        val names = mapOf("v1" to "Gary")
        val from = 4 // "Jagnut"... the host's last words
        val to = d.turns[1].word + 4
        val text = TranscriptTurns.text(d, from, to, names)
        val lines = text.lines()
        assertEquals(2, lines.size)
        assertFalse(lines[0].contains(":"))
        assertTrue(lines[1], lines[1].startsWith("Gary: Appreciate you having"))
        // Inside one turn it is the plain words.
        assertEquals(d.plainText(0, 3), TranscriptTurns.text(d, 0, 3, names))
    }

    @Test fun labelledTextSaysWhoSpeaks() {
        val t = TranscriptTurns.labelled(doc(), mapOf("v1" to "Gary"))
        val paras = t.split("\n\n")
        assertEquals(4, paras.size)
        assertTrue(paras[0].startsWith("[Speaker 1] Gary the Numbers Guy"))
        assertTrue(paras[1].startsWith("[Gary] Appreciate"))
        assertTrue(paras[2].startsWith("[Speaker 1] I'm doing"))
        assertFalse(t.contains(">>"))
    }

    @Test fun exportWritesTurnsAsParagraphsWithNames() {
        val lines = cues.map { Captions.Line(it.start, it.start + it.dur, it.text) }
        val paras = ExportDoc.timedParagraphs(lines, names = mapOf("v1" to "Gary"))
        assertEquals(4, paras.size)
        assertEquals("Gary", paras[1].who)
        assertTrue(paras[1].named)
        assertEquals("Speaker 1", paras[2].who)
        assertFalse(paras[2].named)
        val md = ExportDoc("T", blocks = paras).markdown()
        assertTrue(md, md.contains("**Gary:** Appreciate you having me on again"))
        assertFalse(md, md.contains(">>"))
        assertFalse(md, md.contains("**Speaker"))
        // Lines with no marks come out as before.
        val plain = ExportDoc.timedParagraphs(listOf(Captions.Line(0.0, 2.0, "Just one voice.")))
        assertNull(plain.single().who)
    }

    @Test fun noteLinesSplitAtATurn() {
        val out = TranscriptTurns.noteLines(listOf(Line(0.0, 5.0, "Welcome back. >> Thanks for having me.")), mapOf("v1" to "Gary"))
        assertEquals(listOf("Welcome back.", "Thanks for having me."), out.map { it.first.text })
        assertEquals(listOf(null, "Gary"), out.map { it.second })
        val same = listOf(Line(0.0, 1.0, "No marks here."))
        assertEquals(same, TranscriptTurns.noteLines(same).map { it.first })
    }

    @Test fun nameIdeasPutTheLikelyOnesFirst() {
        val ideas = TranscriptTurns.nameIdeas(
            author = "Gary Numbers", channel = "Jagnut Podcast", title = "Gary the Numbers Guy predicts 2027 with Jordan Peterson",
            description = "Guest @JaneDoe joins Mike Tyson.", given = listOf("Gary Numbers", "Ann"),
        ).map { it.first }
        assertEquals("Gary Numbers", ideas.first())
        assertTrue(ideas.toString(), "Jordan Peterson" in ideas)
        assertTrue(ideas.toString(), "Jagnut Podcast" in ideas)
        assertTrue(ideas.toString(), "Mike Tyson" in ideas)
        assertTrue(ideas.toString(), "Jane Doe" in ideas)
        assertEquals(1, ideas.count { it == "Gary Numbers" })
        assertEquals("Ann", ideas.last())
    }

    // ---------- old files

    @Test fun oldBuiltPagesStillLoad() {
        val b = ArticleDoc.build("<p>One. Two.</p>", "Title", "By me")
        val f = File.createTempFile("page", ".page")
        BuiltFile.write(f, b)
        val r = BuiltFile.read(f)!!
        assertEquals(b.doc.words, r.doc.words)
        assertTrue(r.doc.turns.isEmpty())
        f.delete()
        // A doc made the old way, with no turns, reads as no speaker changes.
        val old = TranscriptDoc("hi", emptyList(), emptyList(), emptyList(), emptyList())
        assertTrue(old.turns.isEmpty())
        assertEquals("", TranscriptTurns.labelled(old))
    }
}
