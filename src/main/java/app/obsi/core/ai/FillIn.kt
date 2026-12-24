package app.obsi.core.ai

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Writes one field you fill in by hand when you save, like "Big Idea", when you ask for it.
 * It reads your highlights first (what you cared about), then the start of the text.
 * Short on purpose: the input is cut, the answer is one or two sentences, and each answer is kept
 * on the phone so the same field for the same page is never asked twice.
 */
object FillIn {
    private fun prefs(c: Context) = c.getSharedPreferences("obsi_fill_in1", Context.MODE_PRIVATE)
    private fun squash(s: String) = s.replace(Regex("""\s+"""), " ").trim()

    /** The kept answer's key. [itemId] (the page's link) keeps two items with the same title and no highlights apart. */
    internal fun key(field: String, title: String, highlights: String, itemId: String = "") = java.security.MessageDigest.getInstance("SHA-256")
        .digest((field.lowercase().trim() + "\u0000" + squash(title) + "\u0000" + squash(highlights) + (if (itemId.isBlank()) "" else "\u0000id:" + itemId.trim())).toByteArray())
        .joinToString("") { "%02x".format(it) }.take(32)

    fun cached(context: Context, field: String, title: String, highlights: String, itemId: String = ""): String? =
        prefs(context).getString(key(field, title, highlights, itemId), null)

    /** What is sent: the title, your highlights, then the text, all cut short. */
    internal fun input(title: String, author: String, highlights: String, text: String): String = buildString {
        append("Title: ").append(squash(title).take(200))
        if (author.isNotBlank()) append("\nBy: ").append(squash(author).take(80))
        val h = squash(highlights.replace(Regex("""(?m)^\s*>\s?"""), "")).take(2500)
        if (h.isNotBlank()) append("\n\nTheir highlights: ").append(h)
        val room = (4000 - length).coerceAtLeast(800)
        val t = squash(text).take(room)
        if (t.isNotBlank()) append("\n\nText: ").append(t)
    }

    /** A reply is plain text: no quotes around it, no "Big Idea:" in front. */
    internal fun tidy(reply: String, field: String): String {
        var s = reply.trim().removeSurrounding("\"").removeSurrounding("“", "”").trim()
        s = s.replace(Regex("^\\**" + Regex.escape(field) + "\\**\\s*:\\s*", RegexOption.IGNORE_CASE), "")
        return s.replace(Regex("""\s+"""), " ").trim()
    }

    /** A list field is kept apart from a text field of the same name. */
    fun keyField(field: String, list: Boolean) = if (list) "list:$field" else field

    /** A list reply as the field holds it: up to 4 short items, joined with commas. */
    internal fun tidyList(reply: String, field: String): String =
        tidy(reply.replace(Regex("""[\r\n]+"""), ","), field).split(',', ';')
            .map { it.trim().removePrefix("-").removePrefix("#").trim().trim('"', '.') }
            .filter { it.isNotEmpty() && it.length <= 40 }
            .distinctBy { it.lowercase() }.take(4).joinToString(",")

    suspend fun write(
        context: Context, field: String, title: String, author: String, highlights: String, text: String, list: Boolean = false, itemId: String = "",
    ): String = withContext(Dispatchers.IO) {
        cached(context, keyField(field, list), title, highlights, itemId)?.let { return@withContext it }
        if (list) {
            val reply = metered("fillin", itemTitle = title) { Ai.ask(
                context,
                "You fill in one list field of a person's note about something they read or watched. The field is \"$field\". " +
                    "Give 2 to 4 short items for it, one to three words each, lower case unless a name. " +
                    "Their highlights show what they cared about; lean on them. " +
                    "Reply with the items only, separated by commas: no label, no numbers, no #.",
                input(title, author, highlights, text),
                fast = true, maxTokens = 60,
            ) }
            val out = tidyList(reply, field)
            if (out.isBlank()) throw AiException("Nothing came back. Try again.")
            prefs(context).edit().putString(key(keyField(field, true), title, highlights, itemId), out).apply()
            return@withContext out
        }
        val reply = metered("fillin", itemTitle = title) { Ai.ask(
            context,
            "You fill in one field of a person's note about something they read or watched. The field is \"$field\". " +
                "Write it in one or two short plain sentences, in their voice, as they would jot it down. " +
                "Say the main point, not what the piece is (never start with \"This video\" or \"The article\"). " +
                "Their highlights show what they cared about; lean on them. " +
                "Reply with the text only: no quotes, no label, no list.",
            input(title, author, highlights, text),
            fast = true, maxTokens = 120,
        ) }
        val out = tidy(reply, field)
        if (out.isBlank()) throw AiException("Nothing came back. Try again.")
        prefs(context).edit().putString(key(field, title, highlights, itemId), out).apply()
        out
    }
}
