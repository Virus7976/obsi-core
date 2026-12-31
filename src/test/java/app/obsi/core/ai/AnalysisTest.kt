package app.obsi.core.ai

import app.obsi.core.export.ExportDoc
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

class AnalysisTest {
    private val day = 1_766_500_000_000L // 2025-12-23, a fixed date for the notes

    private fun words(n: Int, w: String = "word") = List(n) { w }.joinToString(" ")

    private fun video() = ExportDoc(
        title = "Talk: the mind",
        author = "Ada Lovelace",
        url = "https://youtu.be/x",
        kind = "video",
        app = "ObsiTube",
        blocks = listOf(
            ExportDoc.Block.Para("Charles Babbage built the Analytical Engine in London.", at = 0.0),
            ExportDoc.Block.Para("Fear is the mind-killer, said Herbert. It costs 40 percent more.", at = 64.0),
        ),
        highlights = listOf(
            ExportDoc.Mark("fear is the mind-killer", color = 0, at = 64.0, id = "h1", note = "Again"),
            ExportDoc.Mark("Not in the text at all", id = "h2"),
        ),
        timeLink = { "obsitube://watch?v=x&t=${it.toInt()}" },
    )

    // ------------------------------------------------------------------ parts

    @Test fun partsKeepAllTextInOrderAndSize() {
        val doc = ExportDoc("Big", blocks = List(400) { i -> ExportDoc.Block.Para("p$i " + words(98), at = i * 10.0) })
        val ps = Analysis.parts(doc)
        assertEquals(14, ps.size)
        assertTrue(ps.all { it.words <= Analysis.PART_WORDS })
        assertEquals(40_000, ps.sumOf { it.words })
        assertTrue(ps[0].text.startsWith("[0:00] p0 "))
        assertEquals(300.0, ps[1].from!!, 0.0)
        // Order kept: each part starts where the last one stopped.
        assertTrue(ps[1].text.startsWith("[5:00] p30 "))
    }

    @Test fun longParagraphIsSplitBetweenSentences() {
        val s = (1..30).joinToString(" ") { "Sentence $it " + words(8) + "." }
        val out = Analysis.split(s, 25)
        assertTrue(out.size > 1)
        assertTrue(out.all { Analysis.words(it) <= 25 })
        assertTrue(out.all { it.endsWith(".") })
        assertEquals(Analysis.words(s), out.sumOf { Analysis.words(it) })
        // No sentence ends at all: cut between words.
        assertEquals(listOf(words(3), words(3), words(1)), Analysis.split(words(7), 3))
    }

    @Test fun estimateSaysSizePartsAndTime() {
        val doc = ExportDoc("Big", blocks = List(400) { ExportDoc.Block.Para(words(100)) })
        val e = Analysis.estimate(doc, Analysis.Mode.Deep)
        assertEquals(14, e.parts)
        assertEquals(14 + Analysis.joinCalls(14) + 1, e.calls)
        assertTrue(e.said(), e.said().startsWith("About 40k words · 14 parts · about "))
        assertTrue(e.said().endsWith(" min"))
        val small = Analysis.estimate(video(), Analysis.Mode.Highlights)
        assertEquals(1, small.parts)
        assertFalse(small.said().contains("parts"))
        assertEquals("1.5k", Analysis.count(1_520))
        assertEquals("12k", Analysis.count(12_400))
        assertEquals("40 s", Analysis.time(35))
        assertEquals("2 min", Analysis.time(110))
    }

    // ------------------------------------------------------------------ JSON

    @Test fun parseChecksQuotesAgainstTheTextAndFindsTheirTime() {
        val src = Analysis.fullText(video())
        val reply = """```json
            {"summary":"About minds.","key_ideas":["Fear stops thought"],
             "claims":[{"claim":"It costs more","evidence":"40 percent","support":"Moderate","counterpoints":""},{"claim":""}],
             "quotes":[{"text":"fear is the   mind-killer","why":"core"},{"text":"never said this"}],
             "numbers":[{"value":"40 percent","meaning":"extra cost","at":"1:04"}],
             "entities":[{"name":"Charles Babbage","kind":"person","aliases":["Babbage"],"about":"Built it","quotes":["built the Analytical Engine","made up words"]},
                         {"name":"Analytical Engine","kind":"Book"},{"name":"Mind [killer]","kind":"idea"}],
             "sections":[{"title":"Start","at":"0:00","summary":""},{"title":"Bad","at":"soon"}],
             "highlights":[{"id":"h1","take":"It matters."}],"tags":["Mind Science","#x"]}
            ```"""
        val r = Analysis.parse(reply, src)!!
        assertEquals("About minds.", r.summary)
        assertEquals(1, r.claims.size)
        assertEquals("moderate", r.claims[0].support)
        assertEquals(1, r.quotes.size)
        assertEquals("Fear is the mind-killer", r.quotes[0].text)
        assertEquals(64.0, r.quotes[0].at!!, 0.0)
        assertEquals(64.0, r.numbers[0].at!!, 0.0)
        val babbage = r.entities[0]
        assertEquals(listOf("Babbage"), babbage.aliases)
        assertEquals(1, babbage.quotes.size)
        assertEquals(0.0, babbage.quotes[0].at!!, 0.0)
        assertEquals("work", r.entities[1].kind)
        assertEquals("Mind killer", r.entities[2].name)
        assertEquals("concept", r.entities[2].kind)
        assertNull(r.sections[1].at)
        assertEquals("It matters.", r.takes["H1"])
        assertEquals(listOf("mind-science", "x"), r.tags)
    }

    @Test fun parseRefusesNonsense() {
        assertNull(Analysis.parse("Sorry, I cannot."))
        assertNull(Analysis.parse("{}"))
        assertEquals(3723.0, Analysis.seconds("1:02:03")!!, 0.0)
        assertNull(Analysis.seconds("12"))
    }

    @Test fun entitiesMergeAcrossPartsByNameOrAlias() {
        val es = listOf(
            Analysis.Entity("Charles Babbage", "person", "Built it", listOf("Babbage"), listOf(Analysis.Quote("a"))),
            Analysis.Entity("Babbage", "person", "Inventor of the engine, in London", quotes = listOf(Analysis.Quote("b"))),
            Analysis.Entity("Charles Babbage", "concept"),
            Analysis.Entity("London", "place"),
            Analysis.Entity("charles  babbage!", "person"),
        )
        val m = Analysis.mergeEntities(es)
        assertEquals(2, m.size)
        val b = m[0]
        assertEquals("Charles Babbage", b.name)
        assertEquals("person", b.kind)
        assertEquals(4, b.mentions)
        assertEquals("Inventor of the engine, in London", b.about)
        assertTrue(b.aliases.contains("Babbage"))
        assertEquals(2, b.quotes.size)
        assertEquals("London", m[1].name)
    }

    @Test fun mergeKeepsFirstTakeAndJoinsLists() {
        val a = Analysis.Result(summary = "A.", keyIdeas = listOf("One"), takes = mapOf("H1" to "first"))
        val b = Analysis.Result(summary = "B.", keyIdeas = listOf("one", "Two"), takes = mapOf("H1" to "second", "H2" to "x"))
        val m = Analysis.merge(listOf(a, b))
        assertEquals("A. B.", m.summary)
        assertEquals(listOf("One", "Two"), m.keyIdeas)
        assertEquals("first", m.takes["H1"])
        assertEquals("x", m.takes["H2"])
    }

    // ------------------------------------------------------------------ links

    @Test fun linksUseTheVaultsOwnNameOnceEach() {
        val linker = AnalysisPlan.Linker(mapOf("charles babbage" to "Charles Babbage", "babbage" to "Charles Babbage", "london" to "London (city)"))
        assertEquals("[[Charles Babbage]]", linker.link("charles babbage", "Charles Babbage"))
        assertEquals("[[London (city)|London]]", linker.link("London"))
        assertEquals("[[Nobody Here|Nobody: Here]]", linker.link("Nobody: Here"))
        val used = HashSet<String>()
        val t = AnalysisPlan.linkify("Babbage went to London. Babbage *again*.", listOf("Babbage", "London"), linker, used)
        assertEquals("[[Charles Babbage|Babbage]] went to [[London (city)|London]]. Babbage \\*again\\*.", t)
        // Already linked in this note: plain words now.
        assertEquals("London again", AnalysisPlan.linkify("London again", listOf("London"), linker, used))
    }

    // ------------------------------------------------------------------ templates

    @Test fun templateIsFilledAndFrontmatterMerged() {
        val template = "---\ntags: [person, people]\naliases:\n  - X\nrole:\n---\n# {{title}}\nMade {{date:YYYY-MM-DD}} <% tp.file.title %> <%* tR += 'x' %>\n"
        val out = AnalysisPlan.fillTemplate(template, "Ada", day, AnalysisPlan.Front(listOf("ai-made", "person"), listOf("Countess"), listOf("type" to "person", "role" to "AI says")), "## Mentioned\nbody")
        val (fm, body) = AnalysisPlan.splitFront(out)
        assertEquals(listOf("person", "people", "ai-made"), AnalysisPlan.listValues(fm, "tags"))
        assertEquals(listOf("X", "Countess"), AnalysisPlan.listValues(fm, "aliases"))
        assertTrue(fm.contains("type: \"person\""))
        assertTrue(fm.contains("role: \"AI says\""))
        assertTrue(body.startsWith("# Ada\nMade 2025-12-2"))
        assertTrue(body.contains(" Ada \n") || body.contains(" Ada\n"))
        assertFalse(out.contains("<%"))
        assertTrue(body.trimEnd().endsWith("## Mentioned\nbody"))
        // A value the template already has is kept.
        val kept = AnalysisPlan.fillTemplate("---\ntype: human\n---\n", "Ada", day, AnalysisPlan.Front(emptyList(), props = listOf("type" to "person")), "b")
        assertTrue(kept.contains("type: human"))
    }

    @Test fun templatesAreFoundByName() {
        val found = AnalysisPlan.findTemplates(mapOf("Templates/Person Template.md" to "P", "Templates/Location.md" to "L", "Templates/Daily.md" to "D"))
        assertEquals("P", found["person"])
        assertEquals("L", found["place"])
        assertNull(found["work"])
    }

    // ------------------------------------------------------------------ the plan

    private fun result() = Analysis.Result(
        summary = "Charles Babbage and the engine.",
        keyIdeas = listOf("Babbage designed it in London"),
        claims = listOf(Analysis.Claim("Engines think", "none given", "weak", "They do not")),
        entities = listOf(
            Analysis.Entity("Charles Babbage", "person", "The maker", listOf("Babbage"), listOf(Analysis.Quote("built the Analytical Engine", 0.0)), mentions = 3),
            Analysis.Entity("London", "place", "Where it was built"),
            Analysis.Entity("Ada Lovelace", "person", "The speaker"),
        ),
        sections = listOf(Analysis.Section("Start", 0.0, "How it began")),
        takes = mapOf("H1" to "Fear and Babbage."),
        tags = listOf("history"),
    )

    private fun input(notes: List<AnalysisPlan.VaultNote> = emptyList(), answered: Set<String> = emptySet(), templates: Map<String, String> = emptyMap()) = AnalysisPlan.Input(
        doc = video(), result = result(), mode = Analysis.Mode.Deep, model = "DeepSeek deepseek-chat", date = day, appFolder = "Obsi/ObsiTube",
        notes = notes, templates = templates, answered = answered, itemNote = "Talk the mind",
    )

    @Test fun planMakesAWebAndNeverWritesOverANote() {
        val notes = listOf(
            AnalysisPlan.VaultNote("People/Ada Lovelace.md"), // his own note
            AnalysisPlan.VaultNote("Obsi/ObsiTube/Places/London.md"), // made by an earlier analysis
            AnalysisPlan.VaultNote("Obsi/ObsiTube/Analysis/Talk the mind/Talk the mind (analysis).md"),
        )
        val plan = AnalysisPlan.build(input(notes))
        assertEquals("Obsi/ObsiTube/Analysis/Talk the mind/Talk the mind (analysis 2).md", plan.analysisPath)
        assertEquals("Obsi/ObsiTube/Analysis/Talk the mind/Talk the mind (map 2).md", plan.mapPath)
        val byPath = plan.items.associateBy { it.path }
        val babbage = byPath.getValue("Obsi/ObsiTube/People/Charles Babbage.md")
        assertEquals(AnalysisPlan.CREATE, babbage.action)
        assertTrue(babbage.on)
        val london = byPath.getValue("Obsi/ObsiTube/Places/London.md")
        assertEquals(AnalysisPlan.APPEND, london.action)
        assertTrue(london.on)
        assertFalse(london.yours)
        val ada = byPath.getValue("People/Ada Lovelace.md")
        assertEquals(AnalysisPlan.APPEND, ada.action)
        assertTrue(ada.yours)
        assertFalse("his own notes start unticked", ada.on)
        assertTrue(ada.text.startsWith("\n\n## Mentioned in [[Talk the mind (analysis 2)]] (2025-12-2"))

        // Every note the app makes is marked as AI-made.
        plan.items.filter { it.action == AnalysisPlan.CREATE }.forEach { i ->
            val fm = AnalysisPlan.splitFront(i.text).first
            assertTrue(i.path, AnalysisPlan.listValues(fm, "tags").contains("ai-made"))
            assertTrue(i.path, fm.contains("made-by: \"AI\""))
            assertFalse(i.path, i.text.contains("]-"))
        }
        val analysis = byPath.getValue(plan.analysisPath).text
        assertTrue(analysis.contains("[[Charles Babbage]] and the engine."))
        assertTrue(analysis.contains("Map: [[Talk the mind (map 2)]]"))
        assertTrue(analysis.contains("- [[Ada Lovelace]]: The speaker"))
        assertTrue(analysis.contains("[[Talk the mind#^hl-h1|In the note]]"))
        assertTrue(analysis.contains("- [[Charles Babbage|Babbage]] designed it in [[London]]"))
        assertTrue("linked once per note", analysis.contains("Fear and Babbage."))
        assertTrue(analysis.contains("[0:00](obsitube://watch?v=x&t=0) **Start**"))
        assertTrue(analysis.contains("> [!warning] 1. Weakly supported"))
        val map = byPath.getValue(plan.mapPath).text
        assertTrue(map.contains("- [[Talk the mind (analysis 2)]]: the full analysis"))
        assertTrue(map.contains("## People"))
        assertTrue(babbage.text.contains("> [!quote] [0:00](obsitube://watch?v=x&t=0)"))
        assertTrue(babbage.text.contains("  - \"Babbage\""))
    }

    @Test fun planAsksOnceForAMissingTemplate() {
        val asks = AnalysisPlan.build(input()).asks
        assertEquals(listOf("person", "place"), asks.map { it.kind })
        assertEquals("Templates/Person.md", asks[0].path)
        assertFalse("a template is never tagged ai-made", asks[0].text.contains("ai-made"))
        assertTrue(AnalysisPlan.build(input(answered = setOf("person", "place"))).asks.isEmpty())
        val withTemplate = AnalysisPlan.build(input(templates = mapOf("person" to "---\ntags: [human]\n---\n# {{title}}\n## Bio\n")))
        assertEquals(listOf("place"), withTemplate.asks.map { it.kind })
        val made = withTemplate.items.first { it.path.endsWith("Charles Babbage.md") }.text
        assertTrue(made.contains("# Charles Babbage\n## Bio"))
        assertTrue(AnalysisPlan.listValues(AnalysisPlan.splitFront(made).first, "tags").containsAll(listOf("human", "ai-made", "person")))
    }

    // ------------------------------------------------------------------ writing, undo, the journal

    private class MapVault(val files: MutableMap<String, String> = LinkedHashMap()) : AnalysisVault {
        val trashed = ArrayList<String>()
        override val appFolder = "Obsi/ObsiTube"
        override val vaultName = "Vault"
        override suspend fun notes() = files.keys.map { AnalysisPlan.VaultNote(it) }
        override suspend fun read(path: String) = files[path]
        override suspend fun create(path: String, text: String): Boolean { if (path in files) return false; files[path] = text; return true }
        override suspend fun replace(path: String, text: String): Boolean { if (path !in files) return false; files[path] = text; return true }
        override suspend fun delete(path: String) = files.remove(path) != null
        override suspend fun trash(path: String): Boolean { files.remove(path) ?: return false; trashed += path; return true }
        override suspend fun templateFolder(): String? = null
        override suspend fun templates(): Map<String, String> = emptyMap()
    }

    @Test fun unappendTakesBackOnlyAnUnchangedSection() {
        val note = "# London\nMine.\n"
        val section = "\n\n## Mentioned in [[X (analysis)]] (2025-12-23)\n\nA city.\n"
        val after = AnalysisJournal.appended(note, section)
        assertEquals("# London\nMine.\n\n## Mentioned in [[X (analysis)]] (2025-12-23)\n\nA city.\n", after)
        assertEquals(note, AnalysisJournal.unappend(after, section))
        assertEquals("# London\nMine.\nLater line\n", AnalysisJournal.unappend(after + "\nLater line\n", section))
        assertNull(AnalysisJournal.unappend(after.replace("A city.", "A big city."), section))
        assertEquals(note, AnalysisJournal.unappend(after.replace("\n", "\r\n"), section))
    }

    @Test fun writeThenUndoTakesBackExactlyWhatWasWritten() = runBlocking {
        val v = MapVault(mutableMapOf("Obsi/ObsiTube/Places/London.md" to "# London\nMine.\n", "People/Ada Lovelace.md" to "# Ada\n"))
        val plan = AnalysisPlan.build(input(v.notes()))
        val wrote = AnalysisJournal.write(v, plan, listOf(plan.asks.first()))
        assertTrue(wrote.problems.toString(), wrote.problems.isEmpty())
        assertTrue("Templates/Person.md" in v.files)
        assertEquals("# Ada\n", v.files["People/Ada Lovelace.md"]) // unticked: left alone
        assertTrue(v.files.getValue("Obsi/ObsiTube/Places/London.md").contains("## Mentioned in"))
        val made = wrote.done.filter { it.action == AnalysisPlan.CREATE }.map { it.path }
        assertTrue(made.all { it in v.files })

        // You edit the analysis note; then undo.
        v.files[plan.analysisPath] = v.files.getValue(plan.analysisPath) + "\nMy own thought.\n"
        val undone = AnalysisJournal.undo(v, wrote.done)
        assertTrue(undone.done.isEmpty())
        assertEquals(listOf(plan.analysisPath), v.trashed)
        assertEquals("# London\nMine.\n", v.files["Obsi/ObsiTube/Places/London.md"])
        assertEquals(setOf("Obsi/ObsiTube/Places/London.md", "People/Ada Lovelace.md", "Templates/Person.md"), v.files.keys)
        assertEquals(1, undone.problems.size)

        // Write again from the same plan: the same notes, no AI.
        val again = AnalysisJournal.write(v, plan)
        assertEquals(wrote.done.size, again.done.size)
        // A note already there with other words is never written over.
        val creates = plan.items.filter { it.action == AnalysisPlan.CREATE }
        creates.forEach { v.files[it.path] = "# Mine\n" }
        val twice = AnalysisJournal.write(v, plan.copy(items = creates))
        assertTrue(twice.done.isEmpty())
        assertTrue(twice.problems.all { it.contains("already there") })
        assertTrue(creates.all { v.files[it.path] == "# Mine\n" })
    }

    @Test fun aRetryAfterAStopWritesNothingTwiceAndRecordsIt() = runBlocking {
        val v = MapVault(mutableMapOf("Obsi/ObsiTube/Places/London.md" to "# London\nMine.\n", "People/Ada Lovelace.md" to "# Ada\n"))
        val plan = AnalysisPlan.build(input(v.notes()))
        val heard = ArrayList<AnalysisJournal.Done>()
        val first = AnalysisJournal.write(v, plan) { heard += it }
        assertEquals("each thing is heard as it is written", first.done, heard)
        val london = v.files.getValue("Obsi/ObsiTube/Places/London.md")

        // The app was stopped before it kept the run: Create again.
        val again = AnalysisJournal.write(v, plan)
        assertTrue(again.problems.toString(), again.problems.isEmpty())
        assertEquals(first.done, again.done)
        assertEquals("a section is never added twice", london, v.files["Obsi/ObsiTube/Places/London.md"])

        // And Undo still takes it all back, telling each as it goes.
        val taken = ArrayList<AnalysisJournal.Done>()
        val undone = AnalysisJournal.undo(v, again.done) { taken += it }
        assertTrue(undone.done.isEmpty())
        assertEquals(again.done.reversed(), taken)
        assertEquals("# London\nMine.\n", v.files["Obsi/ObsiTube/Places/London.md"])
    }

    @Test fun holdsAndListHelpers() {
        assertTrue(AnalysisJournal.holds("a\r\n\r\n## S\r\nx\r\n", "\n\n## S\nx\n"))
        assertFalse(AnalysisJournal.holds("a\n## S\ny\n", "\n\n## S\nx\n"))
        assertFalse(AnalysisJournal.holds("a", "  \n"))
        val d = AnalysisJournal.Done("a.md", AnalysisPlan.CREATE, "x")
        assertEquals(listOf(d), AnalysisJournal.plus(AnalysisJournal.plus(emptyList(), d), d))
        assertEquals(listOf(d), AnalysisJournal.minus(listOf(d, d), d))
    }

    @Test fun journalRoundTrips() {
        val plan = AnalysisPlan.build(input())
        val run = AnalysisJournal.Run(
            id = "abc", at = day, app = "ObsiTube", itemKey = "vid1", itemTitle = "Talk", itemNote = null, mode = "deep", model = "m",
            state = AnalysisJournal.UNDONE, plan = plan, done = listOf(AnalysisJournal.Done("a.md", AnalysisPlan.CREATE, "x")), problems = listOf("p"),
        )
        val book = AnalysisJournal.Book(listOf(run), mapOf("person" to "Templates/Person.md", "place" to "no"))
        val back = AnalysisJournal.decode(AnalysisJournal.encode(book))
        assertEquals(book, back)
        assertEquals("Undone", back.runs[0].stateWord)
        // An older file with fewer fields still reads.
        assertEquals(0, AnalysisJournal.decode("{\"runs\":[]}").templates.size)
    }

    // ------------------------------------------------------------------ the whole run, with a pretend AI

    @Test fun deepRunMapsJoinsAndCoversEveryHighlight() = runBlocking {
        val doc = ExportDoc(
            "Long", kind = "article",
            blocks = List(30) { i -> ExportDoc.Block.Para("Para $i about Babbage. " + words(296)) },
            highlights = listOf(ExportDoc.Mark("Para 2 about Babbage", id = "a"), ExportDoc.Mark("Nowhere in it", id = "b")),
        )
        val calls = Collections.synchronizedList(ArrayList<String>())
        val ask: AnalysisAsker = { a ->
            AnalysisGot(when {
                a.system.contains("one part of a longer") -> {
                    calls += "part"
                    val hl = if (a.user.contains("H1")) """[{"id":"H1","take":"From the part."}]""" else "[]"
                    Analysis.parse("""{"summary":"Part.","key_ideas":["Idea"],"entities":[{"name":"Charles Babbage","kind":"person","aliases":["Babbage"],"quotes":["about Babbage"]}],"highlights":$hl}""", a.source)!!
                }
                a.system.contains("join study notes") -> { calls += if (a.big) "join-big" else "join"; Analysis.parse("""{"summary":"Whole.","key_ideas":["Big idea"],"highlights":[]}""")!! }
                else -> { calls += "cover"; Analysis.parse("""{"highlights":[{"id":"H2","take":"Covered."}]}""")!! }
            })
        }
        var last = 0f
        val found = Analysis.deep(doc, ask) { last = it }
        assertEquals(3, found.parts)
        assertEquals(listOf("part", "part", "part", "join-big", "cover"), calls.toList())
        assertEquals("Whole.", found.result.summary)
        assertEquals("From the part.", found.result.takes["H1"])
        assertEquals("Covered.", found.result.takes["H2"])
        assertEquals(1, found.result.entities.size)
        assertEquals(3, found.result.entities[0].mentions)
        assertNotNull(found.result.entities[0].quotes.firstOrNull())
        assertEquals(0.9f, last, 0.001f)
    }

    @Test fun aFilteredPartIsReadAgainInHalvesAndOnlyTheBlockedPieceIsLost() = kotlinx.coroutines.runBlocking {
        val text = List(600) { "w$it" }.joinToString(" ") + " TRIGGER " + List(600) { "x$it" }.joinToString(" ")
        val asked = java.util.Collections.synchronizedList(ArrayList<Int>())
        val ask: AnalysisAsker = { a ->
            val src = a.source.orEmpty()
            asked += src.split(" ").size
            if ("TRIGGER" in src) throw AiFiltered("filtered")
            val first = src.split(" ").first()
            AnalysisGot(Analysis.parse("""{"summary":"S.","points":[{"point":"About $first.","topic":"T","quote":"$first"}]}""", src)!!)
        }
        val got = Analysis.readPart(ExportDoc("T"), ask, "sys", 0, 1, text, "", false)
        // The whole part, then its halves, then the half with the blocked words in halves again.
        assertEquals(text.split(" ").size, asked.first())
        assertTrue(asked.size >= 4)
        // The clean pieces came through; the points keep their place in the whole part.
        val pts = got.result.points
        assertTrue(pts.isNotEmpty())
        assertTrue(pts.any { it.point == "About w0." })
        pts.filter { it.start >= 0 }.forEach { pt -> assertTrue(text.substring(pt.start).startsWith(pt.point.removePrefix("About ").removeSuffix("."))) }
    }

    @Test fun aBookKeepsAtMostTenChaptersTheFullestOnes() {
        val ch = List(14) { i -> Analysis.Topic("C$i", "g", sections = List(1 + i % 3) { Analysis.Said("s", List(i) { "p$it" }) }) }
        val kept = Analysis.capChapters(ch + Analysis.Topic("Views as stated", "v", sections = listOf(Analysis.Said("x"))))
        assertEquals(Analysis.MAX_CHAPTERS, kept.size)
        assertTrue(kept.any { it.topic == "Views as stated" })
        assertFalse(kept.any { it.topic == "C0" })
        assertEquals(kept, kept.sortedBy { t -> (ch.map { it.topic } + "Views as stated").indexOf(t.topic) })
    }

    @Test fun bareQuotesInsideATextDoNotLoseThePart() {
        val reply = "{\"summary\": \"A talk.\", \"points\": [{\"point\": \"He wore the \"daddy\" t-shirt to court.\", \"topic\": \"Court\", \"type\": \"fact\"}]}"
        assertEquals("{\"a\": \"x \\\"y\\\" z\"}", Analysis.escapeStrayQuotes("{\"a\": \"x \"y\" z\"}"))
        val r = Analysis.parse(reply)
        assertNotNull(r)
        assertEquals("A talk.", r!!.summary)
    }
}
