package app.obsi.core.ai

import android.content.Context
import app.obsi.core.data.HighlightColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Helps you learn to highlight by function: what job a passage does, so which colour it gets.
 * It explains why, so you learn the system; it never paints for you. Six jobs, one per colour:
 * Point, Peril, Proof, Precise, Path, Ponder. Each answer is kept on the phone, so a passage is asked once.
 */
object ColourCoach {
    /** The six jobs, in the order of [HighlightColors]: the word, the question it answers, what it marks, and words that give it away. */
    class Job(val word: String, val question: String, val marks: String = "", val signals: String = "")

    val jobs = listOf(
        Job("Point", "What is the author trying to teach me?",
            "The main idea. One sentence you could put on a flashcard, never a whole paragraph.", "in short, therefore, this means"),
        Job("Peril", "What should I be careful about?",
            "A warning, a limit, an exception or a common mistake. Not just \"important\".", "however, but, unless, except, myth"),
        Job("Proof", "How do I know this? What does it look like?",
            "An example, a study, a story or numbers that show an idea at work.", "for example, a study found, consider, dates"),
        Job("Precise", "What does this mean, exactly?",
            "A word and its meaning, or how two look-alike ideas differ.", "is defined as, refers to, known as, unlike"),
        Job("Path", "How does this connect to something else?",
            "Cause and effect, a comparison, or a link to another idea. Can you say \"A causes B\" or \"A is like B\"?", "because, leads to, as a result, similar to"),
        Job("Ponder", "What does this make me think or wonder?",
            "About you, not the author: where you are confused, disagree, want to look it up or use it. Add a short note.", "your own question or idea"),
    )

    /** An answer: the colour (an index into [HighlightColors]; -1 means leave it blank) and why. */
    data class Answer(val colour: Int, val why: String)

    /** On in the text menu: AI works and the helper is not turned off. */
    fun shown(context: Context): Boolean = Ai.usable.value && Ai.store(context).state.value.coach

    private fun prefs(c: Context) = c.getSharedPreferences("obsi_colour_coach1", Context.MODE_PRIVATE)
    private fun squash(s: String) = s.replace(Regex("""\s+"""), " ").trim()

    internal fun key(passage: String) = java.security.MessageDigest.getInstance("SHA-256")
        .digest(squash(passage).lowercase().toByteArray()).joinToString("") { "%02x".format(it) }.take(32)

    private const val SYSTEM =
        "You coach someone who is learning to highlight by function: each colour is a job the passage does for their mind.\n" +
            "Yellow = Point: the core idea the author teaches. One flashcard sentence, never a whole paragraph. Signals: in short, therefore, this means, topic and summary sentences.\n" +
            "Red = Peril: a warning, exception, limit, contradiction or common mistake. Never just 'important'. Signals: however, but, unless, except, caution, myth.\n" +
            "Green = Proof: an example, experiment, case, story or data that shows an idea at work. Signals: for example, a study found, consider, dates, numbers.\n" +
            "Blue = Precise: a term together with its meaning, or a distinction between two look-alike ideas. Signals: is defined as, refers to, known as, unlike.\n" +
            "Purple = Path: cause and effect, a comparison, or a link to another idea. Test: can you say 'A causes B' or 'A is like B'? Signals: because, leads to, as a result, similar to, in contrast.\n" +
            "Orange = Ponder: about the reader, not the author: where they might be confused, disagree, want to look something up, or apply it. Always needs a short note.\n" +
            "Check the other five before Yellow; Yellow is the easy colour and takes over.\n" +
            "Pick the one colour that fits the picked words best. If they do no job worth a mark, answer None.\n" +
            "Reply like this. Line 1: only the colour name (Yellow, Red, Green, Blue, Purple, Orange or None). " +
            "Then two or three short plain sentences that teach: the job these words do and the words in them that show it. Do not repeat the colour's question; the app shows it. " +
            "If only part deserves the mark, say which words. If Orange, suggest the few words to write as the note. " +
            "Talk to them as 'you'. No lists, no headings, no praise."

    /** What is sent: the picked words, and a little of the text around them. */
    internal fun input(passage: String, around: String): String = buildString {
        append("Picked: ").append(squash(passage).take(900))
        val a = squash(around)
        if (a.isNotBlank() && a != squash(passage)) append("\n\nAround it: ").append(a.take(600))
    }

    /** Reads a reply: the colour on the first line, the rest is the reason. */
    internal fun parse(reply: String): Answer? {
        val lines = reply.trim().lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) return null
        val head = lines.first().replace(Regex("""[*#:._\-]"""), " ").trim()
        val word = head.split(Regex("""\s+""")).firstOrNull().orEmpty()
        val colour = when {
            word.equals("none", true) -> -1
            else -> HighlightColors.indexOfFirst { it.name.equals(word, true) }.takeIf { it >= 0 }
                ?: jobs.indexOfFirst { it.word.equals(word, true) }.takeIf { it >= 0 }
                ?: return null
        }
        // A reply that put the reason on line 1 too, like "Red: because ...", keeps it.
        val rest = lines.first().substringAfter(word, "").trimStart(' ', ':', '.', '*', '-', '—').trim()
        val why = squash((listOf(rest) + lines.drop(1)).filter { it.isNotBlank() }.joinToString(" ").replace("**", ""))
            // The app shows the colour's question under the answer, so a reply that ends with it drops it.
            .replace(Regex("""\s*Ask(\s+yourself)?:[^.!?]*\?\s*$""", RegexOption.IGNORE_CASE), "").trim()
        if (why.isBlank()) return null
        return Answer(colour, why)
    }

    fun cached(context: Context, passage: String): Answer? =
        prefs(context).getString(key(passage), null)?.let { parse(it) }

    suspend fun ask(context: Context, passage: String, around: String): Answer = withContext(Dispatchers.IO) {
        cached(context, passage)?.let { return@withContext it }
        val reply = metered("colour") { Ai.ask(context, SYSTEM, input(passage, around), fast = true, maxTokens = 220) }
        val answer = parse(reply) ?: throw AiException("No clear answer came back. Try again.")
        prefs(context).edit().putString(key(passage), reply.trim()).apply()
        answer
    }
}
