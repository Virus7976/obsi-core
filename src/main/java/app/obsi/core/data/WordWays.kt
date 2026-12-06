package app.obsi.core.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * A word card asks in a new way each time it comes back, so you learn the word and not the card.
 * The same front every time teaches the front: you know it in Review and not in a real sentence.
 *
 * While a word is new or being learned, the card is the same each time: the word and the sentence you found
 * it in. Once you know it, each review asks a different way: the word in a new sentence, the word from its
 * meaning, or a sentence of your own with it.
 */
object WordWays {
    enum class Way {
        /** The word and the sentence you found it in. What does it mean? */
        MEANING,
        /** The word in a sentence you have not seen. What does it mean here? */
        NEW_SENTENCE,
        /** The meaning, and your sentence with a gap. Which word is it? */
        WHICH_WORD,
        /** The word alone. Say a sentence with it. */
        USE_IT,
    }

    /**
     * The way to ask about a word this time. [card] is its schedule. Each review moves on to the next way,
     * so two reviews in a row never ask the same way. A way that needs something the word does not have is skipped.
     */
    fun pick(card: ReviewCard?, hasMeaning: Boolean, hasExamples: Boolean): Way {
        if (card == null || card.kind != ReviewCard.REVIEW) return Way.MEANING
        val ways = buildList {
            if (hasExamples) add(Way.NEW_SENTENCE)
            if (hasMeaning) add(Way.WHICH_WORD)
            add(Way.USE_IT)
            add(Way.MEANING)
        }
        return ways[Math.floorMod(card.step, ways.size)]
    }

    /** The line over the card that says what to do. */
    fun ask(way: Way): String = when (way) {
        Way.MEANING -> "What does it mean?"
        Way.NEW_SENTENCE -> "What does it mean here?"
        Way.WHICH_WORD -> "Which word is it?"
        Way.USE_IT -> "Say a sentence with it, out loud"
    }

    /**
     * Where [word], or a form of it, is in [text]: "deceive" finds "deceived" and "deceiving". Each range is the
     * whole word found. Letters on either side make it a different word, so "art" does not find "start".
     */
    fun find(text: String, word: String): List<IntRange> {
        val w = word.trim().lowercase()
        if (w.isBlank() || text.isBlank()) return emptyList()
        val exact = Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(w) + "(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE).findAll(text).map { it.range }.toList()
        if (exact.isNotEmpty() || w.contains(' ')) return exact
        // A form of it: the same start, then a usual ending. Not any letters: "candid" is not "candidate".
        if (w.length < 4) return emptyList()
        val stem = when {
            w.endsWith("ies") -> w.dropLast(3)
            w.endsWith("e") || w.endsWith("y") -> w.dropLast(1)
            w.endsWith("s") && !w.endsWith("ss") -> w.dropLast(1)
            else -> w
        }
        val ends = "(?:e|y|s|es|ed|d|ing|er|ers|est|ly|ily|ies|ied|ying|ness|ment|ments|ance|ence|ion|ions|al|ally)?"
        // A doubled last letter is a form too: "stopped", "running".
        val again = "(?:" + Regex.escape(stem.takeLast(1)) + ")?"
        return Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(stem) + again + ends + "(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE).findAll(text).map { it.range }.toList()
    }

    /** [text] with every [word] in it made a gap, or null when the word is not in it. */
    fun blank(text: String, word: String): String? {
        val at = find(text, word)
        if (at.isEmpty()) return null
        val sb = StringBuilder(text)
        for (r in at.asReversed()) sb.replace(r.first, r.last + 1, "_____")
        return sb.toString()
    }

    /** The example to show for this review: a new one each time, never the sentence the word was saved with. */
    fun exampleFor(examples: List<String>, own: String, card: ReviewCard?): String? {
        val list = examples.filter { !it.equals(own.trim(), true) }
        if (list.isEmpty()) return null
        return list[Math.floorMod((card?.step ?: 0) + (card?.lapses ?: 0), list.size)]
    }

    /**
     * Example sentences from Wiktionary's examples for [parts] and from Tatoeba's answer [tatoeba], with the word
     * in them, one sentence each, 20 to 200 letters and five words or more. Wiktionary's come first: they show the usual meaning.
     */
    fun examples(word: String, parts: List<Lookup.Part>, tatoeba: String?): List<String> {
        val wik = parts.filter { it.language.equals("English", true) || it.language.isBlank() }
            .flatMap { p -> p.senses.flatMap { it.examples } }
            .map { Lookup.stripTags(it).replace("&quot;", "\"").replace("&amp;", "&").replace("&#39;", "'").replace(Regex("\\s+"), " ").trim() }
        val tat = parseTatoeba(tatoeba)
        return (wik + tat)
            .map { it.trim().trim('"', '“', '”').trim() }
            // A real sentence: at least five words, not a bit of one like "showed forbearance".
            .filter { it.length in 20..200 && it.split(' ').size >= 5 && find(it, word).isNotEmpty() }
            .distinctBy { it.lowercase() }
            .take(12)
    }

    /** Tatoeba's search answer: the English sentences in it. */
    fun parseTatoeba(text: String?): List<String> = runCatching {
        if (text.isNullOrBlank()) return emptyList()
        val root = json.parseToJsonElement(text) as JsonObject
        (root["results"] as? JsonArray).orEmpty().mapNotNull { r ->
            val o = r as? JsonObject ?: return@mapNotNull null
            if (o["lang"]?.jsonPrimitive?.content != "eng") return@mapNotNull null
            o["text"]?.jsonPrimitive?.content?.trim()
        }
    }.getOrDefault(emptyList())

    // ---------- getting the sentences ----------

    private val json = Json { ignoreUnknownKeys = true }
    private val http by lazy { OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS).build() }
    private val memory = HashMap<String, List<String>>()
    private fun prefs(c: Context) = c.getSharedPreferences("obsi_examples", Context.MODE_PRIVATE)
    private val listJson = ListSerializer(String.serializer())

    /** Sentences found before, with no internet needed. Null when the word was never looked for. */
    fun kept(context: Context, word: String): List<String>? {
        val k = word.trim().lowercase()
        memory[k]?.let { return it }
        val s = prefs(context).getString(k, null) ?: return null
        // Checked again, so a sentence kept by an older, looser match does not come back.
        return runCatching { json.decodeFromString(listJson, s) }.getOrNull()?.filter { find(it, k).isNotEmpty() }?.also { memory[k] = it }
    }

    /**
     * Example sentences with [word], from Wiktionary and Tatoeba. Both are free and need no key. Only the word is
     * sent. They are kept, so each word is looked for once. Empty when there are none or no internet.
     */
    suspend fun fetch(context: Context, word: String): List<String> = withContext(Dispatchers.IO) {
        kept(context, word)?.let { return@withContext it }
        val w = Lookup.clean(word)
        if (w.isBlank()) return@withContext emptyList()
        val parts = runCatching { Lookup.find(w).parts }.getOrNull()
        val q = URLEncoder.encode(w, "UTF-8")
        val tat = runCatching {
            http.newCall(
                Request.Builder().url("https://tatoeba.org/en/api_v0/search?from=eng&query=$q&orphans=no&unapproved=no")
                    .header("User-Agent", "ObsiReader/1.0 (Android; reading app)").build(),
            ).execute().use { r -> if (r.isSuccessful) r.body?.string() else null }
        }.getOrNull()
        // Nothing came back at all: most likely no internet. Look again next time.
        if (parts.isNullOrEmpty() && tat == null) return@withContext emptyList()
        val list = examples(w, parts.orEmpty(), tat)
        memory[w.lowercase()] = list
        prefs(context).edit().putString(w.lowercase(), json.encodeToString(listJson, list)).apply()
        list
    }
}
