package app.obsi.core.ai

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * When the dictionary finds nothing, or only "plural of ..." or "comparative form of ...", the word is often
 * spelled wrong in the book ("brassier" for "brassiere") or is a form of the word you want. AI reads the word and its
 * sentence and says which word was meant. Only then, only when an AI service is set up, a few words in and one word
 * out, and each answer is kept so a word is asked once.
 */
object Spelling {
    private val kept = HashMap<String, String>()

    /**
     * The dictionary word that was meant, or null when the word is fine, nothing better is known, or there is no AI.
     * [found] is the dictionary's only meaning when that is just "plural of ..." or "comparative form of ...".
     */
    suspend fun fix(context: Context, word: String, sentence: String, found: String = ""): String? = withContext(Dispatchers.IO) {
        if (!Ai.readyNow || word.isBlank() || word.length > 40) return@withContext null
        val key = word.lowercase() + "|" + sentence.take(200).lowercase()
        kept[key]?.let { return@withContext it.ifEmpty { null } }
        val answer = runCatching {
            metered("spelling") { Ai.ask(
                context,
                "A reader looked up a word from a sentence. It may be spelled wrong, joined to a number, or cut, or be a form of another word. " +
                    "Say the dictionary headword the writer meant, in its base form: \"brassières\" is \"brassière\", \"recieve\" is \"receive\". " +
                    "Use the sentence to pick the right word. If the word is already its own headword, give it back. Reply with JSON only: {\"word\": \"...\"}.",
                "Word: $word" + (if (sentence.isNotBlank()) "\nSentence: " + sentence.take(200) else "") +
                    (if (found.isNotBlank()) "\nThe dictionary only says: " + found.take(120) else "\nThe dictionary does not have it."),
                fast = true, jsonOut = true, maxTokens = 40,
            ) }
        }.getOrNull() ?: return@withContext null
        pick(answer, word).also { kept[key] = it.orEmpty() }
    }

    /** The AI answer's word, when it is a real, different word of at most 3 words. */
    internal fun pick(answer: String, word: String): String? {
        val w = runCatching { Ai.jsonObject(answer)?.get("word")?.jsonPrimitive?.contentOrNull }.getOrNull()?.trim()?.trim('.', '"')
            ?: return null
        if (w.isEmpty() || w.length > 40 || w.equals(word, true)) return null
        if (w.split(' ').size > 3 || !w.all { it.isLetter() || it == ' ' || it == '-' || it == '\'' }) return null
        return w
    }
}
