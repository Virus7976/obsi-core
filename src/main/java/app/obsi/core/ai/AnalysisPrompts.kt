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

    private const val RULES = """
Rules:
- Answer with one JSON object and nothing else. No Markdown, no code fence.
- Write plain sentences. No Markdown marks, no [[links]], no hashtags inside the text.
- Use only what is in the text. Never invent facts, names, numbers, times or quotes.
- A quote is one or two sentences, written short: its first 5 to 8 words, then " ... ", then its last 3 to 5 words, each copied exactly. The app fills in the middle from the text. A quote of 12 words or fewer is copied whole.
- Names in "entities" are written exactly as a note about them should be titled, with no extra words.
- Times must be copied from the [m:ss] marks in the text. Never make one up.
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

    fun joinSystem(kind: String) = """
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

    fun joinAsk(title: String, author: String, notes: String, unplaced: String) = buildString {
        append(head(title, author)).append("\n\nNotes on each part, in order, as JSON:\n").append(notes)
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
