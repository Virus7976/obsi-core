package app.obsi.core.ai

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * A spoken note made tidy: "um so I finished the uh worksheet" → "Finished the worksheet." Your words only:
 * fillers and false starts go, punctuation and capitals come, nothing is added or summarised. The AI answer
 * is checked word by word against what was said, and thrown away when it brings in any word you did not say.
 * Without AI (or when the check fails) the words stay as spoken, with a capital and a full stop.
 */
object NoteTidy {
    private val WORD = Regex("""[\p{L}\p{N}']+""")
    private val FILLERS = setOf("um", "uh", "erm", "er", "uhm", "hmm", "mm", "ah")

    /** The plain tidy, no AI: trimmed, one space between words, a capital first and a full stop at the end. */
    fun plain(said: String): String {
        val t = said.trim().replace(Regex("""\s+"""), " ")
        if (t.isEmpty()) return ""
        val first = t.first().uppercaseChar() + t.substring(1)
        return if (first.last() in ".!?…") first else "$first."
    }

    private fun words(s: String) = WORD.findAll(s.lowercase()).map { it.value.trim('\'') }.filter { it.isNotEmpty() }.toList()

    /**
     * True when [tidy] uses only words from [said] (each no more often than it was said) and keeps most of
     * them, so the AI neither added nor cut away what you meant.
     */
    fun faithful(said: String, tidy: String): Boolean {
        val have = words(said).groupingBy { it }.eachCount().toMutableMap()
        val used = words(tidy)
        if (used.isEmpty()) return false
        for (w in used) {
            val n = have[w] ?: return false
            if (n <= 0) return false
            have[w] = n - 1
        }
        val meant = words(said).count { it !in FILLERS }
        return meant == 0 || used.size * 10 >= meant * 6
    }

    /** The tidy line: the AI's when it passes [faithful], else [plain]. Never throws. */
    suspend fun tidy(context: Context, said: String): String = withContext(Dispatchers.IO) {
        val base = plain(said)
        if (base.isEmpty() || !Ai.readyNow) return@withContext base
        val out = runCatching {
            Ai.jsonObject(
                metered("tidy") { Ai.ask(
                    context,
                    "You clean up one short note a person said out loud about what they just did. " +
                        "Remove filler words (um, uh, like, so, you know), false starts and repeats. Fix punctuation and capitals. " +
                        "Use only their own words: never add, explain, summarise or change the meaning. Keep it in the first person as said, " +
                        "but you may drop a leading \"I\". Keep #tags and [[links]] exactly.\n" +
                        "Example: \"um so I finished the uh the worksheet and got distracted at the end\" → " +
                        "\"Finished the worksheet and got distracted at the end.\"\n" +
                        "Reply with JSON only: {\"note\": \"...\"}.",
                    said.trim().take(600),
                    fast = true, jsonOut = true, maxTokens = 120,
                ) },
            )?.get("note")?.jsonPrimitive?.contentOrNull?.trim()
        }.getOrNull()
        if (out.isNullOrBlank() || !faithful(said, out)) base else out
    }
}
