package app.obsi.core.ai

import app.obsi.core.export.ExportDoc
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.util.Collections

/** Deep analysis compiles everything critical by topic, from every place it is said, with links back. */
class AnalysisTopicsTest {
    // ------------------------------------------------------------------ the part answer's points

    @Test fun pointsFromAVideoKeepOnlyRealTimes() {
        val src = "[0:00] Intro words here.\n\n[1:02:03] The cash goes digital in 33 days, he says."
        val r = Analysis.parse(
            """{"points":[
              {"point":"Cash has to be turned in within 33 days.","topic":"Digital dollar","type":"prediction","at":"1:02:05"},
              {"point":"He paid a clipping team of six.","topic":"AI and jobs","type":"anecdote","lesson":"AI replaces paid editing work.","at":"[1:02:03]"},
              {"point":"A made up time.","topic":"Digital dollar","type":"fact","at":"9:59:59"}
            ],"sponsors":[{"name":"Chime","at":"0:00"}]}""",
            src,
        )!!
        val (a, b, c) = r.points
        assertEquals("fact", a.type)
        // A time between marks goes back to the mark before it; the place is that mark.
        assertEquals(3723.0, a.at!!, 0.0)
        assertEquals(src.indexOf("[1:02:03]"), a.start)
        assertEquals("story", b.type)
        assertEquals("AI replaces paid editing work.", b.lesson)
        assertEquals(3723.0, b.at!!, 0.0)
        // A time far from any mark in the part is not kept.
        assertNull(c.at)
        assertEquals(-1, c.start)
        assertEquals(listOf(Analysis.Sponsor("Chime", 0.0)), r.sponsors)
        // Hour marks read.
        assertEquals(4522.0, Analysis.seconds("1:15:22")!!, 0.0)
        assertEquals(3723.0, Analysis.timeBefore(src, src.length)!!, 0.0)
    }

    @Test fun aTextPointIsPlacedByItsAnchor() {
        val src = "Chapter one.\n\nThe engine weaves algebraic patterns just as the loom weaves flowers. The end."
        val r = Analysis.parse("""{"points":[{"point":"The engine works like a loom.","topic":"The engine","type":"principle","anchor":"weaves algebraic patterns just as the loom"},{"point":"Not placed.","anchor":"words that are not there"}]}""", src)!!
        assertEquals(src.indexOf("weaves algebraic"), r.points[0].start)
        assertNull(r.points[0].at)
        assertEquals(-1, r.points[1].start)
        assertEquals("fact", r.points[1].type)
    }

    // ------------------------------------------------------------------ numbering and places across the whole work

    @Test fun pointsAreNumberedAcrossPartsAndPlacedInTheWholeText() {
        val full = List(200) { "w" }.joinToString(" ")
        val a = Analysis.Result(points = listOf(Analysis.Point("one", start = 5), Analysis.Point("two")))
        val b = Analysis.Result(points = listOf(Analysis.Point("three", start = 3)))
        // Part 1 failed: part 2's points come right after part 0's.
        val ps = Analysis.number(listOf(0 to a, 2 to b), listOf(0, 50, 100), full)
        assertEquals(listOf("p1", "p2", "p3"), ps.map { it.id })
        assertEquals(listOf(0, 0, 2), ps.map { it.part })
        assertEquals(listOf(5, -1, 103), ps.map { it.pos })
        assertEquals(Analysis.words(full.substring(0, 5)), ps[0].w)
        assertEquals(-1, ps[1].w)
        assertEquals(Analysis.words(full.substring(0, 103)), ps[2].w)
    }

    // ------------------------------------------------------------------ the join: compact lines in, ids out

    private fun pts() = listOf(
        Analysis.Point("Cash has to be turned in within 33 days.", "Digital dollar", "fact", at = 3355.0, id = "p1", part = 0),
        Analysis.Point("He cut his clipping team from six to two.", "AI and jobs", "story", "AI replaces paid editing work.", at = 2002.0, id = "p2", part = 0),
        Analysis.Point("Cash has to be turned in within 33 days.", "Digital dollar", "fact", at = 6100.0, id = "p3", part = 1),
        Analysis.Point("Zcash was called early.", "Crypto calls", "fact", at = 4531.0, id = "p4", part = 1),
    )

    @Test fun theJoinReadsOneShortLinePerPointAndRepeatsOnlyOnce() {
        val (lines, dupes) = Analysis.pointLines(pts())
        assertEquals(
            "p1 [Digital dollar] fact: Cash has to be turned in within 33 days.\n" +
                "p2 [AI and jobs] story: He cut his clipping team from six to two. | AI replaces paid editing work.\n" +
                "p4 [Crypto calls] fact: Zcash was called early.",
            lines,
        )
        assertEquals(mapOf("p1" to listOf("p3")), dupes)
        val sys = AnalysisPrompts.joinSystem("video", points = true)
        assertTrue(sys.contains("\"topics\"") && sys.contains("\"shape\"") && !sys.contains("\"key_ideas\""))
        assertTrue(sys.contains("play-by-play"))
        assertTrue(AnalysisPrompts.joinAsk("T", "", "notes", "", lines).contains("p4 [Crypto calls]"))
        val part = AnalysisPrompts.partSystem("video")
        assertTrue(part.contains("\"points\"") && part.contains("\"sponsors\""))
        // Highlights only still uses the plain join.
        assertTrue(AnalysisPrompts.joinSystem("video").contains("\"key_ideas\""))
    }

    @Test fun refsThatDoNotExistAreDroppedAndRepeatsLinkEveryPlace() {
        val reply = """{"shape":"podcast","topics":[{"topic":"Digital dollar","gist":"Cash is swapped for a digital dollar.","points":[{"lead":"Window","text":"33 days to hand in cash.","refs":["p1","p9","P2"]}],"examples":[{"example":"Clipping team cut","lesson":"AI takes paid work.","refs":["2"]}]}],"claims":[{"claim":"Cash goes.","support":"none","refs":["p1"]}]}"""
        val r = Analysis.parse(reply)!!
        assertEquals("talk", r.shape)
        assertEquals("Window", r.topics[0].points[0].lead)
        assertEquals(listOf("p1"), r.claims[0].refs)
        val (_, dupes) = Analysis.pointLines(pts())
        val topics = Analysis.cleanTopics(r.topics, pts(), dupes)
        assertEquals(listOf("p1", "p2", "p3"), topics[0].points.single().refs)
        assertEquals(listOf("p2"), topics[0].examples.single().refs)
        // p4 was cited nowhere and no topic has its name: it is kept, last.
        assertEquals("More points", topics.last().topic)
        assertEquals(listOf("p4"), topics.last().points.single().refs)
        // With no topics from AI, the points are grouped by their own topic names.
        val plain = Analysis.topicsFrom(pts(), dupes)
        assertEquals(listOf("Digital dollar", "AI and jobs", "Crypto calls"), plain.map { it.topic })
        assertEquals(listOf("p1", "p3"), plain[0].points.single().refs)
        assertEquals("AI replaces paid editing work.", plain[1].examples.single().lesson)
    }

    @Test fun eachShapeHasItsOwnHeading() {
        assertEquals("Steps", Analysis.shapeTitle("how-to"))
        assertEquals("The argument", Analysis.shapeTitle("argument"))
        assertEquals("Lessons", Analysis.shapeTitle("lessons"))
        assertEquals("Claims by topic", Analysis.shapeTitle("talk"))
        assertEquals("What happened", Analysis.shapeTitle("news"))
        assertEquals("The story", Analysis.shapeTitle("story"))
        assertEquals("Terms", Analysis.shapeTitle("reference"))
        assertEquals("What it covers", Analysis.shapeTitle(""))
        assertEquals("how-to", Analysis.shapeOf("Tutorial"))
        assertEquals("short", Analysis.shapeOf("poem"))
        assertEquals("lecture", Analysis.shapeOf("Explainer"))
        assertEquals("", Analysis.shapeOf("xyz"))
        // AI's order stands for every shape (a count of points is not importance); views and leftovers always go last.
        fun t(name: String, vararg refs: String) = Analysis.Topic(name, points = listOf(Analysis.Said(name, refs.toList())))
        val ts = listOf(t("More points", "p1"), t("Views as stated", "p1", "p2", "p3", "p4"), t("A", "p1"), t("B", "p1", "p2", "p3"))
        assertEquals(listOf("A", "B", "Views as stated", "More points"), Analysis.order(ts, "talk").map { it.topic })
        assertEquals(listOf("A", "B", "Views as stated", "More points"), Analysis.order(ts, "how-to").map { it.topic })
    }

    // ------------------------------------------------------------------ the note

    private fun videoDoc() = ExportDoc(
        "Cash talk", author = "A Host", kind = "video", app = "ObsiTube",
        blocks = listOf(ExportDoc.Block.Para("Some words.", at = 0.0)),
        timeLink = { t -> "https://y.example/v?t=${t.toLong()}" },
        openAt = { t -> "obsitube://watch?v=v&t=${t.toLong()}" },
    )

    private fun videoResult(): Analysis.Result {
        val ps = (1..6).map { Analysis.Point("Cash goes digital.", "Digital dollar", at = 600.0 * it, id = "p$it") } +
            Analysis.Point("He cut his clipping team.", "AI and jobs", "story", "AI takes paid work.", at = 2002.0, id = "p7")
        return Analysis.Result(
            summary = "A talk about cash.", keyIdeas = listOf("Old idea"), shape = "talk", points = ps,
            topics = listOf(
                Analysis.Topic(
                    "Digital dollar", "Cash is swapped for a digital dollar after a bank crisis.",
                    listOf(Analysis.Said("You get 33 days to hand in cash.", (1..6).map { "p$it" }, lead = "Window")),
                    listOf(Analysis.Example("Clipping team cut from six to two", "AI takes paid work.", listOf("p7"))),
                ),
            ),
            claims = listOf(Analysis.Claim("A bank crisis is coming.", "Anonymous insiders", support = "none", refs = listOf("p1"))),
            sponsors = listOf(Analysis.Sponsor("Chime", 851.0)),
        )
    }

    @Test fun aVideoNoteListsEachTopicWithTimeLinksToEveryPlace() {
        val plan = AnalysisPlan.build(AnalysisPlan.Input(videoDoc(), videoResult(), Analysis.Mode.Deep, "m", 0L, "Obsi/ObsiTube"))
        val note = plan.items.first { it.role == "analysis" }.text
        assertTrue(note, note.contains("## Claims by topic\n\n### 1. Digital dollar\n\nCash is swapped for a digital dollar after a bank crisis.\n\n"))
        // Four links, then how many more.
        assertTrue(note, note.contains("- **Window.** You get 33 days to hand in cash. [10:00](https://y.example/v?t=600) [20:00](https://y.example/v?t=1200) [30:00](https://y.example/v?t=1800) [40:00](https://y.example/v?t=2400) +2 more\n"))
        assertTrue(note, note.contains("Examples:\n- Clipping team cut from six to two: used to show AI takes paid work. [33:22](https://y.example/v?t=2002)\n"))
        assertTrue(note, note.contains("Sponsor segments (skip): Chime [14:11](https://y.example/v?t=851)"))
        // Topics take the place of Key ideas; claims stay, in a table with where each is said.
        assertFalse(note.contains("## Key ideas"))
        assertTrue(note, note.contains("| A bank crisis is coming. [10:00](https://y.example/v?t=600) | Anonymous insiders | None |"))
        assertTrue(note, note.contains("> [!summary]\n> A talk about cash.\n\n"))
        assertTrue(note.indexOf("> [!summary]") < note.indexOf("## Claims by topic"))
        // The app shows the same, and a tap opens the player there.
        val line = plan.found.topics.single().lines.first()
        assertEquals("obsitube://watch?v=v&t=600", line.places.first().open)
        assertEquals(2, line.more)
        assertEquals("Claims by topic", plan.found.title)
    }

    /**
     * The locked layout (docs/deep-analysis-target.md), from canned topics for the target video (a 3-hour podcast):
     * frontmatter, the summary callout, one skipped-ads line, numbered topics with bold labels and every place,
     * examples saying what they show, then claims and support, numbers and dates, names and questions, in that order.
     */
    @Test fun thePodcastNoteHasTheTargetLayout() {
        val id = "8xHGLT0pQF0"
        val doc = ExportDoc(
            "You'll Have 33 Days! Numerologist Exposes The Plan to Replace Your Cash", author = "Jack Neel", kind = "video", app = "ObsiTube",
            blocks = listOf(ExportDoc.Block.Para("Gary the Numbers Guy.", at = 0.0)), properties = mapOf("video" to id),
            timeLink = { t -> "https://youtu.be/$id?t=${t.toLong()}" }, openAt = { t -> "obsitube://watch?v=$id&t=${t.toLong()}" },
        )
        val times = listOf(142.0, 1429.0, 3122.0, 1442.0, 1561.0, 10538.0, 842.0, 934.0, 3355.0, 3402.0, 10403.0, 10545.0, 3181.0, 10619.0)
        val ps = times.mapIndexed { i, t -> Analysis.Point("point $i", at = t, id = "p${i + 1}") }
        val r = Analysis.Result(
            summary = "Gary the Numbers Guy predicts a crash in 2027.", shape = "talk", points = ps,
            sponsors = listOf(Analysis.Sponsor("Chime", 851.0), Analysis.Sponsor("Base44", 2052.0)),
            topics = listOf(
                Analysis.Topic(
                    "The 2027 crash: timing, trigger and size", "His central prediction: a global crash in 2027.",
                    listOf(
                        Analysis.Said("Around May next year.", listOf("p1", "p2", "p3"), lead = "Timing"),
                        Analysis.Said("Japan first, maybe February; collapse 60 to 90 days later.", listOf("p4", "p5", "p6"), lead = "Trigger is Japan"),
                        Analysis.Said("At least 40%, worst since 1929.", listOf("p12", "p11", "p13", "p14", "p2"), lead = "Size"),
                    ),
                    listOf(Analysis.Example("1931, a goat year, was Wall Street's worst year", "goat years hit money", listOf("p7", "p8"))),
                ),
                Analysis.Topic("The end of the dollar and the 33-day cash swap", "A tokenized dollar replaces cash.", listOf(Analysis.Said("33 days in the tweet, 30 said.", listOf("p9", "p10"), lead = "Window"))),
            ),
            claims = listOf(Analysis.Claim("2027 brings the worst crash since 1929", "Goat year vs ox institutions", "weak", refs = listOf("p11", "p12"))),
            numbers = listOf(Analysis.Figure("40%", "Minimum stock market fall", 10545.0)),
            dates = listOf(Analysis.Dated("1931", "Worst Wall Street year")),
            entities = listOf(Analysis.Entity("Barack Obama", "person", "Ox; alleged hidden power", quotes = listOf(Analysis.Quote("Obama", at = 3806.0)))),
            questions = listOf("Is 2027 a goat year?"),
        )
        val note = AnalysisPlan.build(AnalysisPlan.Input(doc, r, Analysis.Mode.Deep, "DeepSeek deepseek-chat", 0L, "Obsi/ObsiTube")).items.first { it.role == "analysis" }.text
        assertTrue(note.startsWith("---\n"))
        assertTrue(note, note.contains("tags:\n  - ai-made\n"))
        assertTrue(note, note.contains("> [!summary]\n> Gary the Numbers Guy predicts a crash in 2027.\n"))
        assertTrue(note, note.contains("Sponsor segments (skip): Chime [14:11](https://youtu.be/$id?t=851) · Base44 [34:12](https://youtu.be/$id?t=2052)\n"))
        assertTrue(note, note.contains("## Claims by topic\n\n### 1. The 2027 crash: timing, trigger and size\n\nHis central prediction: a global crash in 2027.\n\n"))
        assertTrue(note, note.contains("- **Timing.** Around May next year. [2:22](https://youtu.be/$id?t=142) [23:49](https://youtu.be/$id?t=1429) [52:02](https://youtu.be/$id?t=3122)\n"))
        // Up to four places, then how many more.
        assertTrue(note, note.contains("- **Size.** At least 40%, worst since 1929. [2:55:45](https://youtu.be/$id?t=10545) [2:53:23](https://youtu.be/$id?t=10403) [53:01](https://youtu.be/$id?t=3181) [2:56:59](https://youtu.be/$id?t=10619) +1 more\n"))
        assertTrue(note, note.contains("\nExamples:\n- 1931, a goat year, was Wall Street's worst year: used to show goat years hit money. [14:02](https://youtu.be/$id?t=842) [15:34](https://youtu.be/$id?t=934)\n"))
        assertTrue(note, note.contains("### 2. The end of the dollar and the 33-day cash swap"))
        assertTrue(note, note.contains("| Claim | What it offers as evidence | Support |\n|---|---|---|\n| 2027 brings the worst crash since 1929 [2:53:23](https://youtu.be/$id?t=10403) [2:55:45](https://youtu.be/$id?t=10545) | Goat year vs ox institutions | Weak |"))
        assertTrue(note, note.contains("| 40% | Minimum stock market fall | [2:55:45](https://youtu.be/$id?t=10545) |"))
        assertTrue(note, note.contains("- **[[Barack Obama]]:** Ox; alleged hidden power. [1:03:26](https://youtu.be/$id?t=3806)"))
        assertTrue(note, note.contains("## Questions worth checking\n\n- Is 2027 a goat year?"))
        // In this order, with nothing from the older layout.
        val order = listOf("> [!summary]", "Sponsor segments (skip):", "## Claims by topic", "### 1. ", "### 2. ", "## Claims and support", "## Numbers and dates", "## People, works and organisations named", "## Questions worth checking")
        assertEquals(order, order.sortedBy { note.indexOf(it) })
        assertTrue(order.all { note.contains(it) })
        assertFalse(note.contains("## Summary") || note.contains("## Key ideas") || note.contains("[!success]"))
    }

    /** Every shape in the catalog: its own sections, in the shared style; sections with nothing are left out. */
    @Test fun eachShapeWritesItsOwnSectionsAndLeavesEmptyOnesOut() {
        Analysis.CATALOG.forEach { spec ->
            val extras = spec.before + spec.after
            val r = Analysis.Result(
                summary = "About it.", shape = spec.id,
                points = listOf(Analysis.Point("x", at = 60.0, id = "p1")),
                topics = listOf(Analysis.Topic("First", "Gist.", listOf(Analysis.Said("Point.", listOf("p1"), lead = "Label")))),
                // Only the first extra section is filled.
                extras = extras.take(1).map { Analysis.Extra(it, listOf(Analysis.Said("Item.", listOf("p1"), lead = "Thing"))) },
                claims = listOf(Analysis.Claim("A claim.", "Some", "weak", refs = listOf("p1"))),
                definitions = listOf(Analysis.Definition("Term", "What it means")),
                questions = listOf("A question?"),
            )
            val note = AnalysisPlan.build(AnalysisPlan.Input(videoDoc(), r, Analysis.Mode.Deep, "m", 0L, "Obsi/ObsiTube")).items.first { it.role == "analysis" }.text
            val id = spec.id
            assertTrue("$id\n$note", note.contains("> [!summary]\n> About it.\n\n## ") || note.contains("> [!summary]\n> About it.\n\n"))
            assertTrue("$id\n$note", note.contains("## ${spec.title}\n\n### 1. First\n\nGist.\n\n- **Label.** Point. [1:00](https://y.example/v?t=60)\n"))
            extras.firstOrNull()?.let { assertTrue("$id\n$note", note.contains("## $it\n\n- **Thing.** Item. [1:00](https://y.example/v?t=60)\n")) }
            extras.drop(1).forEach { assertFalse("$id: $it should be left out", note.contains("## $it")) }
            assertEquals(id, spec.claims, note.contains("## Claims and support"))
            assertTrue("$id\n$note", note.contains("## ${spec.ask}\n\n- A question?"))
            assertTrue("$id\n$note", note.contains("## ${spec.terms}\n\n- **Term:** What it means"))
        }
        // A recipe lists its ingredients before the method.
        val recipe = Analysis.Result(
            summary = "Bread.", shape = "recipe", points = listOf(Analysis.Point("x", at = 5.0, id = "p1")),
            topics = listOf(Analysis.Topic("Knead", "Ten minutes.", listOf(Analysis.Said("Knead 10 minutes.", listOf("p1"))))),
            extras = listOf(Analysis.Extra("Ingredients", listOf(Analysis.Said("500 g flour.", listOf("p1"), lead = "Flour")))),
        )
        val bread = AnalysisPlan.build(AnalysisPlan.Input(videoDoc(), recipe, Analysis.Mode.Deep, "m", 0L, "Obsi/ObsiTube")).items.first { it.role == "analysis" }.text
        assertTrue(bread, bread.indexOf("## Ingredients") in 0 until bread.indexOf("## Method"))
        assertFalse(bread.contains("## Tips"))
    }

    @Test fun aMixedWorkGetsBothShapesAndOnlyTheirExtras() {
        val ps = listOf(Analysis.Point("x", at = 60.0, id = "p1"))
        val r = Analysis.Result(
            summary = "Explains, then shows how.", shape = "lecture", shape2 = "how-to", points = ps,
            topics = listOf(
                Analysis.Topic("Voltage", "What it is.", listOf(Analysis.Said("Push of charge.", listOf("p1")))),
                Analysis.Topic("Wire the plug", "Steps.", listOf(Analysis.Said("Strip 5 mm.", listOf("p1"))), shape = "how-to"),
            ),
            extras = listOf(Analysis.Extra("Common mistakes", listOf(Analysis.Said("Loose screws.", listOf("p1"))))),
        )
        val note = AnalysisPlan.build(AnalysisPlan.Input(videoDoc(), r, Analysis.Mode.Deep, "m", 0L, "Obsi/ObsiTube")).items.first { it.role == "analysis" }.text
        assertTrue(note, note.contains("## Concepts\n\n### 1. Voltage\n"))
        assertTrue(note, note.contains("## Steps\n\n### 1. Wire the plug\n"))
        assertTrue(note, note.indexOf("## Concepts") < note.indexOf("## Steps") && note.indexOf("## Steps") < note.indexOf("## Common mistakes"))
        // Extras a shape does not have are dropped, and the names are the catalog's.
        val kept = Analysis.cleanExtras(
            listOf(Analysis.Extra("ingredients", listOf(Analysis.Said("x"))), Analysis.Extra("common MISTAKES", listOf(Analysis.Said("Loose screws.", listOf("p1"))))),
            "lecture", "how-to", ps, emptyMap(),
        )
        assertEquals(listOf("Common mistakes"), kept.map { it.section })
        assertEquals(listOf("p1"), kept.single().items.single().refs)
    }

    @Test fun aSpeakerLabelFollowsTheTimeAndStartsATurn() {
        val doc = ExportDoc("t", kind = "video", blocks = listOf(
            ExportDoc.Block.Para("So when does it crash?", at = 60.0, who = "Jack", named = true),
            ExportDoc.Block.Para("Around May.", at = 64.0, who = "Speaker 2"),
            ExportDoc.Block.Para("And then?", at = 70.0),
        ))
        assertEquals(listOf("[1:00] [Jack] So when does it crash?", "[1:04] [Speaker 2] Around May.", "[1:10] And then?"), Analysis.lines(doc).map { it.first })
        assertTrue(Analysis.isTurn("[1:04] [Speaker 2] Around May."))
        assertFalse(Analysis.isTurn("[1:10] And then?"))
    }

    @Test fun aBookNoteLinksToThePlaceInTheReaderOrQuotesIt() {
        val doc = ExportDoc(
            "Engines", kind = "book", app = "ObsiRead", blocks = listOf(ExportDoc.Block.Para(List(100) { "word" }.joinToString(" "))),
            openAt = { w -> "obsiread://open?id=b1&w=${w.toLong()}" },
        )
        val r = Analysis.Result(
            summary = "How to build an engine.", shape = "how-to",
            points = listOf(Analysis.Point("Cut the gears first.", "Gears", "step", w = 40, pos = 200, id = "p1"), Analysis.Point("Oil them.", "Gears", "step", anchor = "the loom weaves", id = "p2")),
            topics = listOf(Analysis.Topic("Gears", "Cut, then oil.", listOf(Analysis.Said("Cut the gears first.", listOf("p1")), Analysis.Said("Oil them.", listOf("p2"))))),
        )
        val note = AnalysisPlan.build(AnalysisPlan.Input(doc, r, Analysis.Mode.Deep, "m", 0L, "Obsi/ObsiRead")).items.first { it.role == "analysis" }.text
        assertTrue(note, note.contains("## Steps\n\n### 1. Gears\n\nCut, then oil.\n\n"))
        assertTrue(note, note.contains("- Cut the gears first. [40%](obsiread://open?id=b1&w=40)\n"))
        assertTrue(note, note.contains("- Oil them. \u201cthe loom weaves\u201d\n"))
    }

    // ------------------------------------------------------------------ the item's knowledge keeps the places

    @Test fun knowledgeKeepsTopicsWithTheirPlacesAndStaysSmall() {
        val rec = Knowledge.build(Knowledge.Input("tube:v", Knowledge.Source(), 1L, videoResult(), "deep"), null)
        assertEquals("talk", rec.shape)
        val pt = rec.topics.single().pts.first()
        assertEquals("Window: You get 33 days to hand in cash.", pt.t)
        assertEquals(6, pt.at.size)
        assertEquals(600.0, pt.at.first().sec!!, 0.0)
        assertTrue(rec.topics.single().pts.last().ex)
        assertEquals(600.0, rec.claims.single().at.sec!!, 0.0)
        // A huge record still fits the vault copy.
        val big = rec.copy(topics = List(300) { i -> Knowledge.Topic("Topic $i " + "x".repeat(60), "g".repeat(900), List(40) { Knowledge.TopicPt("p".repeat(400), List(6) { Knowledge.At(sec = it.toDouble()) }) }) })
        assertTrue(Knowledge.mirror(big).toByteArray().size <= Knowledge.MIRROR_MAX)
    }

    // ------------------------------------------------------------------ a real conversation: turns and hour marks

    @Test fun aConversationIsCutWhereASpeakerStarts() {
        val doc = TranscriptFixture.doc(TranscriptFixture.sample())
        val full = Analysis.fullText(doc)
        assertTrue(full.contains("[1:15:22] >> years of emails with Mark Cuban"))
        assertTrue(full.contains("[33:09] I had to pay these clippers mad money"))
        val ps = Analysis.parts(doc, maxWords = 100)
        // Without turns the first part would run on into the next speaker's lines.
        assertFalse(ps[0].text, ps[0].text.contains(">>"))
        assertTrue(ps[1].text, ps[1].text.startsWith("[33:38] >>"))
        ps.drop(1).forEach { assertTrue(it.text, Analysis.isTurn(it.text)) }
        assertEquals(4522.0, ps.last().from!!, 0.0)
        // All the text is still there, in order.
        assertEquals(full, ps.joinToString("\n\n") { it.text })
        // Labelled turns count too; sounds do not.
        assertTrue(Analysis.isTurn("[1:02:03] [Speaker 2] Yes."))
        assertTrue(Analysis.isTurn("[Gary] Correct."))
        assertFalse(Analysis.isTurn("[0:10] [Music] la la"))
        // A turn moves a cut only when it is near the end of a part (here 26 of 60 words back, over the 18 allowed: too far).
        val far = ExportDoc("A", blocks = listOf(ExportDoc.Block.Para(List(30) { "a" }.joinToString(" ")), ExportDoc.Block.Para(">> " + List(25) { "b" }.joinToString(" ")), ExportDoc.Block.Para(List(16) { "c" }.joinToString(" "))))
        assertEquals(listOf(56, 16), Analysis.parts(far, 60).map { it.words })
        // Near the end (15 words back), the part ends before the turn.
        val near = ExportDoc("A", blocks = listOf(ExportDoc.Block.Para(List(46) { "a" }.joinToString(" ")), ExportDoc.Block.Para(">> " + List(5) { "b" }.joinToString(" ")), ExportDoc.Block.Para(List(9) { "c" }.joinToString(" "))))
        assertEquals(listOf(46, 15), Analysis.parts(near, 60).map { it.words })
    }

    // ------------------------------------------------------------------ never paid for twice, one part joined too

    private fun fakeAi(calls: MutableList<String>): AnalysisAsker = { a ->
        when {
            a.system.contains("one part of a longer") -> {
                calls += "part"
                val at = Regex("\\[(\\d{1,3}(?::\\d{2}){1,2})\\]").find(a.source.orEmpty())?.groupValues?.get(1).orEmpty()
                val reply = """{"summary":"Part.","points":[{"point":"Cash goes digital.","topic":"Digital dollar","type":"fact","at":"$at"},{"point":"Team cut.","topic":"AI and jobs","type":"story","lesson":"AI takes paid work.","at":"$at"}]}"""
                AnalysisGot(Analysis.parse(reply, a.source)!!, reply, Ai.Usage(100, 0, 50), "DeepSeek deepseek-chat")
            }
            a.system.contains("join study notes") -> {
                calls += "join"
                AnalysisGot(Analysis.parse("""{"summary":"Whole.","shape":"talk","topics":[{"topic":"Digital dollar","gist":"Cash goes.","points":[{"text":"Cash goes digital.","refs":["p1","p3","p99"]}]}]}""")!!)
            }
            else -> { calls += "cover"; AnalysisGot(Analysis.Result(summary = "x")) }
        }
    }

    private fun longTalk() = ExportDoc(
        "Talk", kind = "video", app = "ObsiTube",
        blocks = List(30) { i -> ExportDoc.Block.Para(">> Speaker $i. " + List(296) { j -> "w${(i * 7 + j) % 50}" }.joinToString(" "), at = i * 30.0) },
    )

    @Test fun cachedPartsKeepTheirPointsAndOnlyTheJoinIsAskedAgain() = runBlocking {
        val book = AnalysisMemory.Book(Files.createTempDirectory("topics").toFile())
        val calls = Collections.synchronizedList(ArrayList<String>())
        val first = Analysis.deep(longTalk(), fakeAi(calls), book, "DeepSeek deepseek-chat", "tube:v")
        val n = calls.count { it == "part" }
        assertTrue(n >= 2)
        assertEquals(List(n) { "part" } + "join", calls.toList())
        assertEquals(List(2 * n) { "p${it + 1}" }, first.result.points.map { it.id })
        assertTrue(first.result.points.all { it.at != null && it.pos >= 0 && it.w >= 0 })
        // The same words in every part are one point linked to every place; p99 does not exist.
        assertEquals((0 until n).map { "p${2 * it + 1}" }, first.result.topics.first().points.single().refs)
        assertEquals("talk", first.result.shape)
        // The part records keep the points.
        assertEquals(2, book.parts().first().result.points.size)

        calls.clear()
        val again = Analysis.deep(longTalk(), fakeAi(calls), book, "DeepSeek deepseek-chat", "tube:v")
        assertEquals(listOf("join"), calls.toList())
        assertEquals(first.result.points, again.result.points)
        assertEquals(first.result.topics, again.result.topics)
    }

    @Test fun oneShortPartIsStillCompiledByTopic() = runBlocking {
        val calls = Collections.synchronizedList(ArrayList<String>())
        val doc = ExportDoc("Short", kind = "video", blocks = listOf(ExportDoc.Block.Para(List(60) { "word$it" }.joinToString(" "), at = 0.0)))
        val found = Analysis.deep(doc, fakeAi(calls))
        assertEquals(listOf("part", "join"), calls.toList())
        assertEquals("Digital dollar", found.result.topics.first().topic)
        assertEquals(listOf("p1"), found.result.topics.first().points.single().refs)
        // The point no topic cited is kept, under its own topic name or at the end.
        assertTrue(found.result.topics.any { t -> t.examples.any { it.refs == listOf("p2") } })
    }

    // ------------------------------------------------------------------ written like a book

    @Test fun pointsReadLikeABookNotAReportAboutTheSpeaker() {
        val gary = listOf("Gary")
        assertEquals("The crash is 90 to 180 days away.", Analysis.bookVoice("Gary says the crash is 90 to 180 days away.", gary))
        assertEquals("The timing is around May next year.", Analysis.bookVoice("He says that the timing is around May next year.", gary))
        assertEquals("Cash goes digital in 33 days.", Analysis.bookVoice("According to Gary, cash goes digital in 33 days.", gary))
        // A gist keeps its other sentences; each one is cleaned on its own.
        assertEquals("AI stocks fall first. It could slip to 2033.", Analysis.bookVoice("AI stocks fall first. He admits it could slip to 2033.", gary))
    }

    @Test fun aSourceThatIsNotTheSpeakerIsKept() {
        val gary = listOf("Gary")
        assertEquals("The Fed says rates will rise.", Analysis.bookVoice("The Fed says rates will rise.", gary))
        assertEquals("Moody's says debt is too high.", Analysis.bookVoice("Moody's says debt is too high.", gary))
        // Not a clause after the verb: dropping the name would leave half a sentence.
        assertEquals("He explains how the reset works.", Analysis.bookVoice("He explains how the reset works.", gary))
        assertEquals("Gary predicts the worst crash since 1929.", Analysis.bookVoice("Gary predicts the worst crash since 1929.", gary))
        assertEquals("Banks close in May.", Analysis.bookVoice("Gary predicts that banks close in May.", gary))
    }

    @Test fun theSpeakerIsFoundFromHowOftenTheyAreQuoted() {
        val lines = listOf("Gary says a.", "Gary says b.", "Gary argues c.", "The Fed says d.")
        assertEquals(setOf("Gary"), Analysis.speakersIn(lines))
        val topics = listOf(Analysis.Topic("Crash", "Gary says a. Gary says b.", listOf(Analysis.Said("Gary argues c."), Analysis.Said("The Fed says d."))))
        val out = Analysis.bookTopics(topics).single()
        assertEquals("A. B.", out.gist)
        assertEquals(listOf("C.", "The Fed says d."), out.points.map { it.text })
    }

    @Test fun aFilmIsAStoryNotNews() {
        assertEquals("story", Analysis.shapeOf("film"))
        assertEquals("story", Analysis.shapeOf("novel"))
        assertEquals("news", Analysis.shapeOf("documentary"))
        assertEquals("The story", Analysis.shapeTitle("story"))
    }

    @Test fun aTypedDoubleApostropheIsOneInNames() {
        assertEquals("You'll Have 33 Days!", Analysis.cleanName("You''ll Have 33 Days!"))
        assertEquals("Cash Gary", Analysis.cleanName("Cash \u2502 Gary"))
    }

    private fun chapterResult(): Analysis.Result {
        val ps = (1..4).map { Analysis.Point("Point $it", "Crash", at = it * 600.0, id = "p$it") }
        return Analysis.Result(
            summary = "A talk about a crash.", shape = "talk", points = ps,
            topics = listOf(
                Analysis.Topic(
                    "The 2027 crash", "A crash comes in 2027, starting in Japan.",
                    sections = listOf(
                        Analysis.Said("It comes by about May. For example, the puts expire then.", listOf("p1", "p2"), lead = "When it comes"),
                        Analysis.Said("Stocks fall at least 40%.", listOf("p3"), lead = "How big."),
                    ),
                    remember = listOf("By about May"), watch = listOf("The only support is anonymous insiders"), todo = listOf("Hold some cash"),
                ),
                Analysis.Topic("Copper", "Copper beats gold within 10 years.", refsless(), chapter = true),
            ),
        )
    }

    private fun refsless() = emptyList<Analysis.Said>()

    @Test fun aSentenceTheSummaryGaveIsNotSaidAgainInAChapter() {
        val r = chapterResult().copy(summary = "A crash comes in 2027, starting in Japan. It is a talk.")
        val note = AnalysisPlan.build(AnalysisPlan.Input(videoDoc(), r, Analysis.Mode.Deep, "m", 0L, "Obsi/ObsiTube")).items.first { it.role == "analysis" }.text
        assertEquals(note, 1, Regex("A crash comes in 2027").findAll(note).count())
        assertTrue(note, note.contains("## 1. The 2027 crash\n\n"))
    }

    @Test fun aShortWorkIsAFewPlainParagraphsWithoutTheBookScaffolding() {
        val note = AnalysisPlan.build(AnalysisPlan.Input(videoDoc(), chapterResult(), Analysis.Mode.Deep, "m", 0L, "Obsi/ObsiTube")).items.first { it.role == "analysis" }.text
        assertFalse(note, note.contains("## What this covers"))
        assertFalse(note, note.contains("\n### "))
        assertFalse(note, note.contains("## Where it is said"))
        assertTrue(note, note.contains("## 1. The 2027 crash\n\nA crash comes in 2027, starting in Japan.\n"))
        assertFalse(note, note.contains("For example, the puts expire then."))
    }

    @Test fun aChapterAnalysisReadsLikeABookWithOnlyTheListsItHas() {
        // A long talk: the full book layout. (Under 2,000 words it is a few plain paragraphs: see the test below.)
        val long = videoDoc().copy(blocks = listOf(ExportDoc.Block.Para(List(2500) { "word" }.joinToString(" "), at = 0.0)))
        val plan = AnalysisPlan.build(AnalysisPlan.Input(long, chapterResult(), Analysis.Mode.Deep, "m", 0L, "Obsi/ObsiTube"))
        val note = plan.items.first { it.role == "analysis" }.text
        assertTrue(note, note.contains("## What this covers\n\n1. The 2027 crash\n2. Copper\n\n"))
        assertTrue(note, note.contains("## 1. The 2027 crash\n\nA crash comes in 2027, starting in Japan.\n\n### 1.1 When it comes\n\nIt comes by about May. For example, the puts expire then.\n\n### 1.2 How big\n\n"))
        // Only action steps stay in the chapter; the warnings make one list and the places one list, at the end.
        assertTrue(note, note.contains("#### Things to do\n\n- Hold some cash.\n"))
        assertFalse(note, note.contains("Things to remember"))
        assertTrue(note, note.contains("## Things to watch out for\n\n- The only support is anonymous insiders.\n"))
        // One line per chapter, starting with the first place of its first section; never a line per section.
        assertTrue(note, note.contains("## Where it is said\n\n- The 2027 crash: [10:00](https://y.example/v?t=600) [20:00](https://y.example/v?t=1200) [30:00](https://y.example/v?t=1800)\n"))
        assertFalse(note, note.contains("- 1.1 When it comes:"))
        assertTrue(note, note.indexOf("## Where it is said") > note.indexOf("## 2. Copper"))
        // A small idea is one paragraph: no sections and no empty lists.
        assertTrue(note, note.contains("## 2. Copper\n\nCopper beats gold within 10 years.\n"))
        assertFalse(note, note.contains("## Claims by topic"))
        assertFalse(note, note.contains("Examples:"))

        val book = AnalysisBook.from(videoDoc(), chapterResult(), "k")
        val ch = book.chapters.first { it.title == "1. The 2027 crash" }
        assertEquals(listOf("p", "h", "p", "h", "p", "h", "li"), ch.bits.map { it.kind })
        assertEquals("1.1 When it comes", ch.bits[1].text)
        assertTrue(book.chapters.any { it.title == "What this covers" })
        assertEquals("Where it is said", book.chapters.last().title)
    }

    @Test fun anExampleLessonNeverSaysUsedToShowTwice() {
        assertEquals("goat years hit money.", AnalysisPlan.lessonOf("used to show goat years hit money."))
        assertEquals("that AI takes work", AnalysisPlan.lessonOf("that AI takes work"))
        assertEquals("AI takes work", AnalysisPlan.lessonOf("Used to show that AI takes work"))
    }

    @Test fun withNoMapWrittenTheNoteDoesNotLinkToIt() {
        val text = "---\ntitle: \"X (analysis)\"\nmap: \"[[X (map)]]\"\nmade-by: AI\n---\n\n# X\n\nFrom [[X]] · Map: [[X (map)]]\n\nBody\n"
        val out = AnalysisPlan.withoutMap(text, "X (map)")
        assertFalse(out, out.contains("(map)"))
        assertTrue(out, out.startsWith("---\ntitle: \"X (analysis)\"\nmade-by: AI\n---\n\n# X\n\nFrom [[X]]\n\nBody\n"))
    }
}
