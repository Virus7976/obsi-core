package app.obsi.core.ai

import app.obsi.core.export.ExportDoc
import app.obsi.core.export.ExportNames
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Collections
import kotlin.math.ceil
import kotlin.random.Random

/** Deep analysis spends as few tokens as it can, and finds the same things. */
class AnalysisEfficiencyTest {
    // ------------------------------------------------------------------ caption repeats

    @Test fun rollingCaptionRepeatsAreReadOnce() {
        assertEquals(
            "I've recreated every single set for this film.",
            Analysis.dropRepeats("I've recreated every single set - I've recreated every single set for this film."),
        )
        // The start of a paragraph that only says the end of the one before again.
        assertEquals("and then we built the castle.", Analysis.dropRepeats("we went to the old studio and then we built the castle.", "So we went to the old studio"))
        // Short repeats, one word over and over, and plain text are left alone.
        assertEquals("no no no no no no no no", Analysis.dropRepeats("no no no no no no no no"))
        assertEquals("it is what it is what it is", Analysis.dropRepeats("it is what it is what it is"))
        assertEquals("A plain sentence - with a dash.", Analysis.dropRepeats("A plain sentence - with a dash."))
    }

    @Test fun aTranscriptLosesItsRepeatsButKeepsItsHighlights() {
        val doc = ExportDoc(
            "Sets", kind = "video",
            blocks = listOf(
                ExportDoc.Block.Para("I've recreated every single set - I've recreated every single set from the first film.", at = 0.0),
                ExportDoc.Block.Para("from the first film. Then the lights went up over the whole stage.", at = 30.0),
            ),
            // Made on the words as the captions had them, repeat and all.
            highlights = listOf(ExportDoc.Mark("every single set - I've recreated every single set from", at = 1.0)),
        )
        val text = Analysis.fullText(doc)
        assertEquals("[0:00] I've recreated every single set from the first film.\n\n[0:30] Then the lights went up over the whole stage.", text)
        val ps = Analysis.parts(doc)
        assertEquals(mapOf(0 to 0), Analysis.placeHighlights(doc, ps))
        // An article is never touched.
        val article = ExportDoc("A", blocks = listOf(ExportDoc.Block.Para("Say it twice twice. Say it twice twice.")))
        assertEquals("Say it twice twice. Say it twice twice.", Analysis.fullText(article))
    }

    // ------------------------------------------------------------------ answers cut off, quotes written short

    @Test fun anAnswerCutOffKeepsEveryWholeItem() {
        val cut = """{"summary":"About sets.","key_ideas":["One","Two"],"entities":[{"name":"Ridley Scott","kind":"person"},{"name":"Pinewood St"""
        val r = Analysis.parse(cut)!!
        assertEquals("About sets.", r.summary)
        assertEquals(listOf("One", "Two"), r.keyIdeas)
        assertEquals(listOf("Ridley Scott"), r.entities.map { it.name })
        assertNull(Analysis.repairJson("no json here"))
        // A whole answer comes back as it is.
        assertEquals("""{"a":[1,2]}""", Analysis.repairJson("""{"a":[1,2]} trailing"""))
        // A cut inside a string with an escaped quote.
        assertEquals("One", Analysis.parse("""{"key_ideas":["One","He said \"hi"""")!!.keyIdeas.single())
    }

    @Test fun aQuoteWrittenShortIsFilledInFromTheText() {
        val src = "[0:00] Intro words here.\n\n[1:04] Nothing is more important than the story, because if it does not make somebody feel something they forget it. After that we stop."
        val q = "Nothing is more important than the story, ... feel something they forget it."
        val r = Analysis.locate(src, q)!!
        assertEquals("Nothing is more important than the story, because if it does not make somebody feel something they forget it.", src.substring(r.first, r.last + 1))
        val parsed = Analysis.parse("""{"quotes":[{"text":"${q.replace("\"", "\\\"")}","why":"core"}],"entities":[{"name":"Story","kind":"concept","quotes":["Nothing is more important … the story"]}]}""", src)!!
        val quote = parsed.quotes.single()
        assertEquals(64.0, quote.at!!, 0.0)
        assertEquals(quote.text, src.substring(quote.start, quote.end))
        assertEquals("Nothing is more important than the story", parsed.entities.single().quotes.single().text)
        // Words not in the text are still dropped.
        assertNull(Analysis.locate(src, "Nothing is more important ... never said"))
    }

    @Test fun aQuoteWithVeryLongFirstWordsDoesNotCrash() {
        // First words longer than a short quote may cover left the window backwards, and parse threw.
        val head = List(200) { "word$it" }.joinToString(" ")
        val src = "$head and then the end of it all."
        assertNull(Analysis.locate(src, "$head ... the end of it all."))
        assertNull(Analysis.parse("""{"quotes":[{"text":"$head ... the end of it all.","why":"x"}],"summary":"s"}""", src)!!.quotes.firstOrNull())
    }

    @Test fun aBigJobsServiceAloneAlsoAnswersTheSmallAsks() {
        // DeepSeek set up only for big jobs: Analyze said AI was there, yet highlights and Ask failed with "Set up AI".
        val bigOnly = AiConfig(keys = mapOf("deepseek" to "k"), jobServices = mapOf("big" to "deepseek"))
        assertTrue(Analysis.bigOnly(bigOnly, phone = false))
        assertFalse(Analysis.bigOnly(bigOnly, phone = true))
        assertFalse(Analysis.bigOnly(AiConfig(provider = "deepseek", keys = mapOf("deepseek" to "k")), phone = false))
        assertFalse(Analysis.bigOnly(AiConfig(), phone = false))
    }

    @Test fun aPartWithOnlyMusicIsNotSent() {
        assertFalse(Analysis.hasSignal("[0:00] [Music]\n\n[0:30] [Music] [Applause]\n\n[1:00] [Music]"))
        assertTrue(Analysis.hasSignal("[0:00] " + List(25) { "word$it" }.joinToString(" ")))
    }

    // ------------------------------------------------------------------ requests: DeepSeek direct, caching, usage

    private fun JsonObject.int(k: String) = (this[k] as JsonPrimitive).int

    @Test fun deepSeekDirectRequestsStayInsideItsLimits() {
        // A part: the Big-jobs model, no thinking, within deepseek-chat's 8K.
        val part = Ai.openAiBody(AiProvider.DeepSeek, "sys", "user", jsonOut = true, maxTokens = Analysis.PART_TOKENS, model = "deepseek-chat", think = false, cache = true)
        assertEquals("deepseek-chat", part["model"]!!.jsonPrimitive.content)
        assertEquals(Analysis.PART_TOKENS, part.int("max_tokens"))
        assertEquals("disabled", ((part["thinking"] as JsonObject)["type"] as JsonPrimitive).content)
        assertEquals("json_object", ((part["response_format"] as JsonObject)["type"] as JsonPrimitive).content)
        // The system prompt is plain text first, so DeepSeek's own prefix cache matches it on every part.
        val first = (part["messages"] as JsonArray)[0] as JsonObject
        assertEquals("sys", (first["content"] as JsonPrimitive).content)
        assertNull("no OpenRouter-only fields", part["usage"])

        // The join thinks: room for the thinking on top, within the thinking limit.
        val join = Ai.openAiBody(AiProvider.DeepSeek, "sys", "user", jsonOut = true, maxTokens = 12000, model = "deepseek-chat", think = true)
        assertEquals("enabled", ((join["thinking"] as JsonObject)["type"] as JsonPrimitive).content)
        assertEquals(28000, join.int("max_tokens"))
        // Thinking off in Settings: a big answer is held to 8K, which DeepSeek takes (it refuses more).
        assertEquals(Ai.DEEPSEEK_MAX, Ai.openAiBody(AiProvider.DeepSeek, "s", "u", true, 12000, "deepseek-chat", think = false).int("max_tokens"))
        // deepseek-reasoner always thinks and is not told; its limit is the thinking one.
        val reasoner = Ai.openAiBody(AiProvider.DeepSeek, "s", "u", true, 60000, "deepseek-reasoner")
        assertNull(reasoner["thinking"])
        assertEquals(Ai.DEEPSEEK_THINK_MAX, reasoner.int("max_tokens"))
        assertTrue(Ai.longAnswer(Analysis.PART_TOKENS, false))
    }

    @Test fun theSharedSystemPromptIsMarkedForCachingWhereThatNeedsMarking() {
        val claude = Ai.openAiBody(AiProvider.OpenRouter, "sys", "u", true, 6000, "anthropic/claude-haiku-5.5", cache = true)
        val content = ((claude["messages"] as JsonArray)[0] as JsonObject)["content"] as JsonArray
        assertEquals("ephemeral", (((content[0] as JsonObject)["cache_control"] as JsonObject)["type"] as JsonPrimitive).content)
        assertNotNull(claude["usage"])
        // Not asked, or not Claude: plain text, nothing extra.
        val plain = Ai.openAiBody(AiProvider.OpenRouter, "sys", "u", true, 6000, "anthropic/claude-haiku-5.5")
        assertTrue(((plain["messages"] as JsonArray)[0] as JsonObject)["content"] is JsonPrimitive)
        val gpt = Ai.openAiBody(AiProvider.OpenAi, "sys", "u", true, 6000, "gpt-5", cache = true)
        assertTrue(((gpt["messages"] as JsonArray)[0] as JsonObject)["content"] is JsonPrimitive)
        assertEquals(6000, gpt.int("max_completion_tokens"))
        // Anthropic direct.
        val a = Ai.anthropicBody("sys", "u", fast = false, maxTokens = 6000, model = "claude-opus-5-5", cache = true)
        assertTrue(a["system"] is JsonArray)
        assertTrue(Ai.anthropicBody("sys", "u", false, 6000, "claude-opus-5-5")["system"] is JsonPrimitive)
    }

    @Test fun usageCountsCachedTokensFromEveryService() {
        fun obj(s: String) = Ai.json.parseToJsonElement(s) as JsonObject
        assertEquals(Ai.Usage(5000, 1200, 900), Ai.usage(obj("""{"usage":{"prompt_tokens":5000,"completion_tokens":900,"prompt_cache_hit_tokens":1200,"prompt_cache_miss_tokens":3800}}""")))
        assertEquals(Ai.Usage(5000, 1024, 900), Ai.usage(obj("""{"usage":{"prompt_tokens":5000,"completion_tokens":900,"prompt_tokens_details":{"cached_tokens":1024}}}""")))
        assertEquals(Ai.Usage(5100, 4000, 700), Ai.usage(obj("""{"usage":{"input_tokens":100,"cache_read_input_tokens":4000,"cache_creation_input_tokens":1000,"output_tokens":700}}""")))
        assertEquals(Ai.Usage(), Ai.usage(obj("""{"choices":[]}""")))
        assertEquals(1200, Ai.reply("""{"choices":[{"message":{"content":"{}"},"finish_reason":"stop"}],"usage":{"prompt_tokens":10,"completion_tokens":2,"prompt_cache_hit_tokens":1200}}""").usage.cached)
    }

    // ------------------------------------------------------------------ saved once, never paid for twice

    private fun tempBook(): AnalysisMemory.Book = AnalysisMemory.Book(Files.createTempDirectory("analysis-memory").toFile())

    private fun longDoc() = ExportDoc(
        "Long", kind = "video", app = "ObsiTube",
        blocks = List(30) { i -> ExportDoc.Block.Para("Para $i about Babbage. " + List(296) { j -> "w${(i * 7 + j) % 50}" }.joinToString(" "), at = i * 30.0) },
        highlights = listOf(ExportDoc.Mark("Para 2 about Babbage", id = "a", at = 60.0)),
    )

    private fun fakeAi(calls: MutableList<String>): AnalysisAsker = { a ->
        when {
            a.system.contains("one part of a longer") -> {
                calls += "part"
                val r = Analysis.parse("""{"summary":"Part.","key_ideas":["Idea"],"quotes":[{"text":"about Babbage","why":"x"}],"entities":[{"name":"Charles Babbage","kind":"person","aliases":["Babbage"],"quotes":["about Babbage"]}],"highlights":[]}""", a.source)!!
                AnalysisGot(r, """{"summary":"Part.","key_ideas":["Idea"],"quotes":[{"text":"about Babbage","why":"x"}],"entities":[{"name":"Charles Babbage","kind":"person","aliases":["Babbage"],"quotes":["about Babbage"]}],"highlights":[]}""", Ai.Usage(4000, 900, 1500), "DeepSeek deepseek-chat")
            }
            a.system.contains("join study notes") -> { calls += "join"; AnalysisGot(Analysis.parse("""{"summary":"Whole.","highlights":[{"id":"H1","take":"Joined."}]}""")!!) }
            else -> { calls += "cover"; AnalysisGot(Analysis.parse("""{"highlights":[{"id":"H1","take":"Covered."}]}""")!!) }
        }
    }

    @Test fun aSecondRunPaysOnlyForTheJoinAndFindsTheSameThings() = runBlocking {
        val book = tempBook()
        val doc = longDoc()
        val calls = Collections.synchronizedList(ArrayList<String>())
        val first = Analysis.deep(doc, fakeAi(calls), book, "DeepSeek deepseek-chat", "vid1")
        val n = calls.count { it == "part" }
        assertTrue("a long text is read in several parts", n >= 2)
        assertEquals(List(n) { "part" } + "join", calls.toList())
        assertEquals(0, first.reused)
        assertEquals(n, first.records.size)
        assertEquals(Ai.Usage(4000 * n, 900 * n, 1500 * n), first.usage)
        // Each record is complete and points into its own words.
        val rec = book.parts().first()
        assertEquals("vid1", rec.itemKey)
        assertEquals(0, rec.index)
        assertEquals(listOf("H1"), rec.highlights)
        assertEquals("Part.", rec.digest)
        val q = rec.result.quotes.single()
        assertEquals("about Babbage", rec.text.substring(q.start, q.end))
        assertEquals(rec.start, Analysis.fullText(doc).indexOf(rec.text.take(80)))

        calls.clear()
        val again = Analysis.deep(doc, fakeAi(calls), book, "DeepSeek deepseek-chat", "vid1")
        assertEquals("only the join is asked again", listOf("join"), calls.toList())
        assertEquals(n, again.reused)
        assertEquals(first.result.entities, again.result.entities)
        assertEquals(first.result.quotes, again.result.quotes)
        assertEquals(first.result.keyIdeas, again.result.keyIdeas)

        // Another model reads again.
        calls.clear()
        Analysis.deep(doc, fakeAi(calls), book, "OpenRouter anthropic/claude-sonnet-5.5", "vid1")
        assertEquals(List(n) { "part" } + "join", calls.toList())
    }

    @Test fun itemRecordsKeepTheLatestRunAndTidyOldParts() {
        val book = tempBook()
        val old = AnalysisMemory.PartRecord(key = "aaa", index = 0, text = "old")
        val now = AnalysisMemory.PartRecord(key = "bbb", index = 0, text = "new", digest = "d", result = Analysis.Result(summary = "S"))
        book.keep(old); book.keep(now)
        assertEquals(now, book.find("bbb"))
        book.keepItem(AnalysisMemory.ItemRecord(itemKey = "vid1", partKeys = listOf("bbb"), result = Analysis.Result(summary = "Whole")))
        assertNull(book.find("aaa"))
        assertEquals("Whole", book.item()!!.result.summary)
        assertEquals(listOf("bbb"), book.parts().map { it.key })
        // The format reads back field for field, and an older file with fewer fields still reads.
        val back = AnalysisMemory.json.decodeFromString(AnalysisMemory.PartRecord.serializer(), AnalysisMemory.json.encodeToString(AnalysisMemory.PartRecord.serializer(), now))
        assertEquals(now, back)
        assertEquals(1, AnalysisMemory.json.decodeFromString(AnalysisMemory.PartRecord.serializer(), """{"key":"x"}""").version)
        assertEquals(64, AnalysisMemory.hash("x").length)
        assertFalse(AnalysisMemory.key("m", "s", "u", 1) == AnalysisMemory.key("m2", "s", "u", 1))
        assertTrue(File(book.dir, "item.json").isFile)
    }

    // ------------------------------------------------------------------ the token estimate, before and after

    /** About four characters a token: the usual rule for English with these tokenizers. The code has no tokenizer of its own. */
    private fun tok(s: String) = ceil(s.length / 4.0).toInt()

    private val vocab = ("the a and of to in that it is was for on with as by this at from but not they we you he she film set story " +
        "camera light scene actor director studio movie sequel remake budget screen green blue practical effect shot audience feel " +
        "remember forget craft intention money market box office year decade people because really think know like just very").split(" ")

    /**
     * A 40k-word talk as ObsiTube saves it: 30-second paragraphs with times, cut from ~9-word caption cues; one cue in
     * five is a rolling repeat of the cue before ("... set - I've recreated every single set"), as automatic captions do.
     */
    private fun talk(): ExportDoc {
        val rnd = Random(7)
        val cues = ArrayList<String>()
        var words = 0
        while (words < 40_000) {
            val cue = List(9) { vocab[rnd.nextInt(vocab.size)] }.joinToString(" ").let { if (rnd.nextInt(3) == 0) "$it." else it }
            if (cues.isNotEmpty() && rnd.nextInt(5) == 0) { val prev = cues.last(); cues[cues.size - 1] = "$prev - $prev" ; words += 9 }
            cues += cue; words += 9
        }
        val paras = cues.chunked(8).mapIndexed { i, c -> ExportDoc.Block.Para(c.joinToString(" "), at = i * 30.0) }
        val hs = (0 until 30).map { k ->
            val p = paras[k * paras.size / 30].text.split(" ")
            ExportDoc.Mark(p.drop(20).take(14).joinToString(" "), at = k * paras.size / 30 * 30.0, id = "h$k", note = if (k % 3 == 0) "Remember this" else "")
        }
        return ExportDoc("Why do modern movies feel so forgettable", author = "A Critic", kind = "video", app = "ObsiTube", blocks = paras, highlights = hs)
    }

    /** How the part ask was written before: the part number first, highlights with 45 words each side. */
    private fun oldAsk(doc: ExportDoc, part: Int, parts: Int, text: String, hl: String) = buildString {
        append("Work: ").append(doc.shownTitle).append(" by ").append(doc.author).append("\nPart ").append(part).append(" of ").append(parts).append(".\n\n")
        if (hl.isNotBlank()) append("Highlights the reader made in this part:\n").append(hl).append("\n\n")
        append("Text of this part:\n\"\"\"\n").append(text).append("\n\"\"\"")
    }

    /** One representative part answer: 25 entities with 3 quotes each, 6 quotes, the rest as the prompt asks. */
    private fun answer(short: Boolean): String {
        val sentence = "nothing is more important than the story because if it does not make somebody feel something they will forget it by morning"
        fun q() = if (short) "nothing is more important than the ... forget it by morning" else sentence
        val ents = (1..25).joinToString(",") { """{"name":"Person Number $it","kind":"person","aliases":["Number $it"],"about":"A director the speaker returns to when talking about sets.","quotes":["${q()}","${q()}","${q()}"]}""" }
        val quotes = (1..6).joinToString(",") { """{"text":"${q()}","why":"the main point"}""" }
        val ideas = (1..8).joinToString(",") { "\"Movies made with practical sets are remembered longer than ones made on green screens.\"" }
        val claims = (1..6).joinToString(",") { """{"claim":"Eighty percent of top films are sequels.","evidence":"Box office lists for 25 years.","support":"moderate","counterpoints":"Adaptations are counted too."}""" }
        return """{"summary":"${List(5) { "The speaker argues that films feel forgettable because studios chase sequels." }.joinToString(" ")}","key_ideas":[$ideas],"claims":[$claims],"quotes":[$quotes],"entities":[$ents],"highlights":[]}"""
    }

    @Test fun deepAnalysisOfA40kWordTalkCostsFarFewerTokens() {
        val doc = talk()
        val labels = Analysis.label(doc)
        val sys = AnalysisPrompts.partSystem(doc.kind)
        val sysT = tok(sys)

        // Before: every caption repeat sent, highlights with the words around them, no reuse.
        val rawDoc = doc.copy(blocks = doc.blocks.map { b -> (b as ExportDoc.Block.Para).let { ExportDoc.Block.Para("[${ExportNames.clock(it.at!!)}] " + it.text) } })
        val rawParts = Analysis.parts(rawDoc)
        val rawFull = Analysis.fullText(rawDoc)
        val rawPlaced = Analysis.placeHighlights(rawDoc, rawParts)
        val beforeIn = rawParts.sumOf { p ->
            val hl = rawPlaced.filterValues { it == p.index }.keys.sorted().joinToString("\n\n") { Analysis.highlightLine(doc.highlights[it], labels.getValue(it), rawFull) }
            sysT + tok(oldAsk(doc, p.index + 1, rawParts.size, p.text, hl))
        }
        val beforeOut = rawParts.size * tok(answer(short = false))

        // After.
        val ps = Analysis.parts(doc)
        val placed = Analysis.placeHighlights(doc, ps)
        assertEquals("every highlight still found in its part", 30, placed.size)
        val asks = ps.map { p ->
            val hl = placed.filterValues { it == p.index }.keys.sorted().joinToString("\n\n") { Analysis.highlightLine(doc.highlights[it], labels.getValue(it), "") }
            AnalysisPrompts.partAsk(doc.shownTitle, doc.author, p.index + 1, ps.size, p.text, hl)
        }
        val afterIn = asks.sumOf { sysT + tok(it) }
        val afterOut = ps.size * tok(answer(short = true))
        // DeepSeek caches the shared start (system prompt and the work's name) from the second part on.
        val shared = sysT + tok("Work: ${doc.shownTitle} by ${doc.author}\n\nText of part ")
        val cachedShare = shared * (ps.size - 1) * 100 / afterIn

        val est = Analysis.estimate(doc, Analysis.Mode.Deep)
        println(
            """
            |Deep analysis, 40k-word talk, 30 highlights (tokens, ~4 chars each)
            |                    before    after
            |parts               ${rawParts.size.toString().padStart(6)}   ${ps.size.toString().padStart(6)}
            |words read          ${rawParts.sumOf { it.words }.toString().padStart(6)}   ${ps.sumOf { it.words }.toString().padStart(6)}
            |part input          ${beforeIn.toString().padStart(6)}   ${afterIn.toString().padStart(6)}
            |part output         ${beforeOut.toString().padStart(6)}   ${afterOut.toString().padStart(6)}
            |cached input share       0%   ${cachedShare.toString().padStart(5)}%
            |run again (parts)   ${(beforeIn + beforeOut).toString().padStart(6)}   ${"0".padStart(6)}
            |estimate line: ${est.said()}
            """.trimMargin(),
        )
        assertTrue(afterIn < beforeIn * 0.9)
        assertTrue(afterOut < beforeOut * 0.8)
        assertTrue(est.said(), est.said().startsWith("About "))
        assertEquals(ps.size, est.parts)
    }
}
