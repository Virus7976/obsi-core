package app.obsi.core.ai

import android.content.Context
import app.obsi.core.data.RealAuthor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * The backup for [RealAuthor]: AI reads the title, the description, the first minute of the
 * transcript and what the rules found, and says who really made the video. It also uses what it
 * knows: a famous talk, a known quote, a way of speaking that is one person's.
 *
 * Asked once per video and kept on the phone. Used only when AI is set up; with AI off, the app
 * keeps the rules' answer.
 */
object AuthorAi {
    // "1": change the number when the question changes, so old answers are asked again.
    private fun prefs(c: Context) = c.getSharedPreferences("obsi_author_ai1", Context.MODE_PRIVATE)

    data class Clues(
        val id: String,
        val title: String,
        val channel: String,
        val description: String = "",
        /** The first minute or so of what is said. */
        val opening: String = "",
        /** What the rules and the look-up found, for the AI to weigh. */
        val hints: List<RealAuthor.Guess> = emptyList(),
    )

    /** Null when AI is not sure. A cached answer comes back with no new ask. */
    suspend fun guess(context: Context, c: Clues): RealAuthor.Guess? = withContext(Dispatchers.IO) {
        val p = prefs(context)
        p.getString(c.id, null)?.let { return@withContext decode(it) }
        val body = buildString {
            append("Channel that uploaded it: ").append(c.channel.ifBlank { "(unknown)" }).append('\n')
            append("Title: ").append(c.title).append('\n')
            if (c.description.isNotBlank()) append("Description: ").append(c.description.take(1500)).append('\n')
            if (c.opening.isNotBlank()) append("First minute of the transcript: ").append(c.opening.take(1200)).append('\n')
            if (c.hints.isNotEmpty()) append("Clues found so far: ")
                .append(c.hints.joinToString("; ") { "${it.name} (from ${it.from.label})" }).append('\n')
        }
        val raw = metered("author", Knowledge.keyOf(c.id), c.title) { Ai.ask(
            context,
            "You find who really made a YouTube video: the speaker of a talk, the artist of a song, the host or guest who " +
                "does most of the talking, or the show it comes from. Often the channel only re-uploaded it. " +
                "Use every clue: names in the title and description, someone saying their name, and what you know " +
                "(a famous talk, a known quote, a speaker's well-known ideas or way of speaking). " +
                "If the channel itself made it, give the channel's name. Give a person's usual full name, " +
                "for a group or show its usual name. Say how sure you are, 0 to 100; under 60 means you are guessing. " +
                "Never invent a name you have no reason for.\n" +
                "Reply with JSON only: {\"author\": \"...\", \"sure\": 0}.",
            body,
            fast = true, jsonOut = true, maxTokens = 120,
        ) }
        val o = Ai.jsonObject(raw) ?: return@withContext null
        val name = o["author"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val sure = o["sure"]?.jsonPrimitive?.intOrNull ?: o["sure"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()?.toInt() ?: 0
        p.edit().putString(c.id, "$sure\u0000$name").apply()
        if (name.isBlank()) null else RealAuthor.Guess(name, RealAuthor.From.Ai, sure.coerceIn(0, 100))
    }

    private fun decode(s: String): RealAuthor.Guess? {
        val (sure, name) = s.split('\u0000', limit = 2).let { (it.getOrNull(0)?.toIntOrNull() ?: 0) to it.getOrNull(1).orEmpty() }
        return if (name.isBlank()) null else RealAuthor.Guess(name, RealAuthor.From.Ai, sure)
    }

    /** Forgets the answer for [id], so the next look asks again. */
    fun forget(context: Context, id: String) = prefs(context).edit().remove(id).apply()
}
