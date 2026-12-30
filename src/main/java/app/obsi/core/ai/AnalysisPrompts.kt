package app.obsi.core.ai

/**
 * Every prompt the Analyze feature ([Analysis]) sends, in one place. Each asks for JSON only; [Analysis] checks the
 * JSON and writes the Markdown itself, so the notes' formatting and links are always right whatever the model does.
 *
 * Nothing personal goes in: only the item's own words, its title and author, and your highlights and their notes.
 * Never the names of your vault's notes.
 */
internal object AnalysisPrompts {
    private const val SUMMARY = """"summary": a plain summary, 3 to 6 sentences."""
    private const val IDEAS = """"key_ideas": the main ideas, each one sentence that stands alone."""
    private const val ARGUMENTS = """"arguments": the lines of reasoning, each {"point": what is argued, "reasoning": how the work gets there, step by step, in one or two sentences}."""
    private const val CLAIMS = """"claims": the important claims, each {"claim": what is asserted, "evidence": what the work gives to back it, "support": one of "strong", "moderate", "weak", "none", "counterpoints": the best objection or what is missing, or ""}."""
    private const val NUMBERS = """"numbers": every figure that matters (amounts, percentages, counts, measurements), each {"value": the figure with its unit, "meaning": what it measures or shows, "at": its time mark or ""}."""
    private const val DATES = """"dates": every date or period that matters, each {"date": as written, "event": what happened or is due then}."""
    private const val QUOTES = """"quotes": the most telling sentences from the text, each {"text": the quote written short, "why": why it matters, in a few words}."""
    private const val DEFINITIONS = """"definitions": terms the work defines or uses in a special way, each {"term": the term, "meaning": what it means here}."""
    private const val ENTITIES = """"entities": EVERY person, place, work (book, film, paper, study, song, law), organisation and key concept named or clearly meant, each {"name": the usual full name, title case for concepts, "kind": one of "person", "place", "work", "organisation", "concept", "aliases": other names the text uses for it (short names, nicknames), "about": one line on who or what it is in this work, "quotes": up to three short passages where it is talked about, each written short}."""
    private const val SECTIONS = """"sections": the parts in order, each {"title": a short title, "at": the time where it starts, copied from a [m:ss] mark, or "" when the text has no marks, "summary": one or two sentences}."""
    private const val HIGHLIGHTS = """"highlights": for each highlight given, {"id": its id as given, like "H3", "take": two or three sentences on what it means in the whole work, why the reader may have picked it, and how it links to the rest}."""
    private const val QUESTIONS = """"questions": 3 to 6 open questions worth thinking about after this."""
    private const val TAGS = """"tags": 3 to 5 topic tags, lowercase, words joined with dashes."""
    private const val POINTS = """"points": EVERY piece of critical information in this part, so nothing that matters is lost, each {"point": the information itself in one or two plain sentences, no fluff, "topic": a short topic name of 2 to 5 words (the same name every time the same topic comes up), "type": one of "fact", "principle", "step", "example", "warning", "definition", "number", "story", "lesson": for an example or story, the critical information it teaches, worded to follow "used to show" (start lower case unless it begins with a name), "at": the time mark just before where it is said, copied from the text, "anchor": only when the text has no time marks, 5 to 10 words copied exactly from where it is said}. Leave out "lesson", "at" and "anchor" when they have nothing. The same thing said twice in this part is one point, at its first place. For each example or story, give the example as one point and the critical information it teaches in "lesson". Skip filler: greetings, thanks, jokes, small talk, restated questions, and a host's own asides. Keep exact numbers, ranges, dates, names and hedges ("around May", "at least 40%"); when the speaker gives two versions, give both. Write like a book on the subject, not a report about the speaker: each point is the information itself ("2027 brings the worst crash since 1929, starting with AI stocks."), never "Gary says", "he predicts", "the speaker argues" or any other saying word. A doubt or hedge the speaker gives stays in the claim ("The crash could slip to around 2033."). A label like "[Gary]" after the time names who starts speaking there: use it only to tell speakers apart. Name a person in a point only when two speakers disagree on it, as "(Gary)" at the end. A claim the host states and the guest confirms is the guest's, at the confirmation. ">>" alone and the labels can be wrong at a quick exchange: check against what is said. Fix a caption error only when the context makes it certain; mark a guess as (captions: "x"; inferred). Describe; never endorse, rebut or moralise; strong views are given as said."""
    private const val SPONSORS = """"sponsors": ad reads in this part, including a host read for the guest's own product, each {"name": what is advertised, "at": the time mark where the read starts}. Nothing from an ad read is a point."""
    private const val SHAPE = """"shape": the form of the work, one of "talk" (interview, podcast or talk making claims), "how-to" (tutorial), "recipe", "lecture" (lesson, course or explainer), "argument" (essay, opinion), "debate", "story" (film, TV episode, novel or other fiction), "news" (news, documentary or true story), "review" (review or comparison), "lessons" (motivational, sermon, self-help), "short" (music, poem, sketch, short entertainment), "reference". "shape2": a second form when the work is clearly mixed, else "".
Topics by shape: talk: claims, the one returned to most first; how-to: one topic per step in doing order, with what you need, exact settings and values, warnings and fixes; recipe: one per stage of the method, with times and temperatures; lecture: one per concept: what it is, how it works, worked examples with the principle lifted out; argument: the thesis, then each reason with its evidence and objections; debate: one per side, named for who holds it; news: events in time order; review: the verdict first, then each aspect judged; lessons: one lesson per topic with the stories that carry it; short: 1 to 4 themes, no fake depth. Add a topic outside this when the work needs it. With "shape2", give each topic "shape": the form it belongs to. The note's length follows the work: a few minutes gets a short note.
"extras": only these sections, only when the work has them, each {"section": its name, "items": [{"lead": a short label, "text": one line, "refs": ids}]}: how-to "Tools and materials", "Common mistakes"; recipe "Ingredients" (exact amounts), "Tips"; news "What is disputed"; review "Pros and cons", "Compared with"; short "Notable lines"; story "Key lines" (the lines that matter most, word for word, lead: who says it, text: the line and what it does in the story)."""
    private const val TOPICS = """"topics": every topic the points cover, in the order that suits the shape (a how-to in doing order, an argument in reasoning order, a story or news in time order, lessons and talks most important first), each {"topic": a short name, "gist": the critical information on it compiled from every place it comes up, merged, no repeats, no fluff, 1 to 4 sentences, "points": each distinct claim once, as {"lead": 1 to 4 words naming it, like "Timing", "text": one plain sentence merged from every point that says it, "refs": the ids of all those points, like ["p3","p40"]}, "examples": the examples and stories on it, as {"example": what happens, in a few words, "lesson": the point it is used to prove, worded to follow "used to show" (lower case start unless a name), "refs": ["p7"]}}. Write every gist and point like a book: the information itself, never who said it ("Gary predicts", "he says", "he admits" are never written); a speaker's own doubt stays as part of the claim. Group by topic, never by time: a topic never appears twice, and a claim is never repeated in other words. Each example's point is also one of the topic's points. Keep exact numbers and hedges, and both versions where the speaker contradicts himself. In a talk, the claim the speaker returns to most comes first, not the title's claim. In a story, each topic is one part of the plot (a scene or an act, named by what happens), in time order, saying who does what and why; what the story means goes in one last topic, "Themes", only when the work clearly shows it. Strongly stated social, religious or political views go in one topic, "Views as stated", as said, without comment, kept short: at most 8 points, each one line. In every topic, merge hard: one point per distinct claim, at most 12 points and 3 examples; a detail that only repeats a point goes in that point's refs, not a new line. Put every point id in at least one place. Cite only ids from the list. Never write times or links."""
    private const val CLAIMS_CITED = """"claims": the most important claims of the whole work, merged (at most 15), each {"claim": what is asserted, "evidence": what the work itself offers for it, in a few words, "support": "strong" (data, documents, named checkable sources), "moderate" (a specific checkable event), "weak" (a pattern, an anecdote, self-report) or "none" (assertion or an anonymous source), "counterpoints": what is missing, or "", "refs": the ids of the points where it is said}."""
    private const val CHECKS = """"questions": 3 to 12 things worth checking: claims to verify, numbers that do not add up, versions that contradict. Fact checks go here only."""

    private const val RULES = """
Rules:
- Answer with one JSON object and nothing else. No Markdown, no code fence.
- Write plain sentences. No Markdown marks, no [[links]], no hashtags inside the text.
- Use only what is in the text. Never invent facts, names, numbers, times or quotes.
- A quote is one or two sentences, written short: its first 5 to 8 words, then " ... ", then its last 3 to 5 words, each copied exactly. The app fills in the middle from the text. A quote of 12 words or fewer is copied whole.
- Names in "entities" are written exactly as a note about them should be titled, with no extra words.
- Times must be copied from the [m:ss] or [h:mm:ss] marks in the text. Never make one up.
- Use [] for a list with nothing in it. Be thorough: miss nothing that matters."""

    private fun what(kind: String) = when (kind.lowercase()) {
        "video", "transcript" -> "video transcript"
        "lesson", "course" -> "lesson transcript"
        "book" -> "book"
        "" -> "text"
        else -> kind.lowercase()
    }

    private fun head(title: String, author: String) = buildString {
        append("Work: ").append(title.ifBlank { "Untitled" })
        if (author.isNotBlank()) append(" by ").append(author)
    }

    // ------------------------------------------------------------------ one part of a long text (map)

    fun partSystem(kind: String) = """
You extract everything that matters from one part of a longer ${what(kind)}, for thorough study notes. Another step joins the parts later, so cover only this part, completely.
Return JSON with these fields:
$SUMMARY
$POINTS
$SPONSORS
$IDEAS
$ARGUMENTS
$CLAIMS
$NUMBERS
$DATES
$QUOTES
$DEFINITIONS
$ENTITIES
$SECTIONS
$HIGHLIGHTS Give "highlights" only for the highlights listed with this part; [] when none are listed.
$RULES""".trim()

    /**
     * One part. What is the same for every part comes first (the system prompt, then the work's name), what changes
     * after, so the service's prompt cache (DeepSeek, OpenAI and Gemini by themselves; Anthropic when marked) reads the
     * shared start once at the cheap rate. The part's own text holds each highlight, so highlights come without the
     * words around them.
     */
    fun partAsk(title: String, author: String, part: Int, parts: Int, text: String, highlights: String) = buildString {
        append(head(title, author)).append("\n\nText of part ").append(part).append(" of ").append(parts).append(":\n\"\"\"\n").append(text).append("\n\"\"\"")
        if (highlights.isNotBlank()) append("\n\nHighlights the reader made in this part:\n").append(highlights)
    }

    // ------------------------------------------------------------------ joining the parts (reduce)

    /**
     * The join. With [points] (a deep analysis), it compiles the numbered points by topic instead of listing ideas:
     * the same thing said in many places becomes one line citing every place, and it only ever cites ids, so the app
     * writes every time and link itself.
     */
    fun joinSystem(kind: String, points: Boolean = false) = if (points) """
You join study notes made part by part from one ${what(kind)} into notes on the whole work. The numbered points are every piece of critical information found, in reading order. Compile them: put everything said on one topic together, wherever it was said, with the fluff removed.
Return JSON with these fields:
$SUMMARY It covers the whole work.
$SHAPE
$TOPICS
$ARGUMENTS The main lines of reasoning of the whole work (at most 10).
$CLAIMS_CITED
$CHECKS
$TAGS
$HIGHLIGHTS Give "highlights" only for the highlights listed under "Highlights not yet explained"; [] when there are none.
$RULES""".trim() else """
You join study notes made part by part from one ${what(kind)} into notes on the whole work.
Return JSON with these fields:
$SUMMARY It covers the whole work.
$IDEAS The ideas of the whole work, merged, never repeated (at most 15).
$ARGUMENTS The main lines of reasoning of the whole work (at most 10).
$CLAIMS The most important of the whole work, merged where parts say the same thing (at most 12).
$QUESTIONS
$TAGS
$HIGHLIGHTS Give "highlights" only for the highlights listed under "Highlights not yet explained"; [] when there are none.
$RULES""".trim()

    fun joinAsk(title: String, author: String, notes: String, unplaced: String, points: String = "") = buildString {
        append(head(title, author)).append("\n\nNotes on each part, in order, as JSON:\n").append(notes)
        if (points.isNotBlank()) append("\n\nEvery point found, one a line as id [topic] type: point | lesson:\n").append(points)
        if (unplaced.isNotBlank()) append("\n\nHighlights not yet explained:\n").append(unplaced)
    }

    // ------------------------------------------------------------------ highlights only, and the last check

    fun highlightsSystem(kind: String) = """
You study the highlights a reader made in a ${what(kind)}, each with the words around it, and make thorough notes from them.
Base everything on the highlights and their surrounding words; the notes are about what the reader picked out.
Return JSON with these fields:
$SUMMARY
$IDEAS
$ARGUMENTS
$CLAIMS
$NUMBERS
$DATES
$DEFINITIONS
$ENTITIES
$SECTIONS [] when the highlights do not show the work's parts.
$HIGHLIGHTS Give one for every highlight listed.
$QUESTIONS
$TAGS
$RULES""".trim()

    fun highlightsAsk(title: String, author: String, listing: String) = buildString {
        append(head(title, author)).append("\n\nThe reader's highlights, in order:\n").append(listing)
    }

    /** The last pass: highlights that still have no take after the join. */
    fun coverSystem(kind: String) = """
A reader made these highlights in a ${what(kind)}. Notes on the whole work are given. Explain each highlight.
Return JSON with one field:
$HIGHLIGHTS Give one for every highlight listed.
$RULES""".trim()

    fun coverAsk(title: String, author: String, summary: String, listing: String) = buildString {
        append(head(title, author)).append("\n\nWhat the work is about:\n").append(summary.ifBlank { "(not known)" })
        append("\n\nHighlights to explain:\n").append(listing)
    }
}
