package app.obsi.core.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Looks a word up: its meanings from Wiktionary, and a short summary (sometimes with a picture) from
 * Wikipedia. Both are free and need no key. Only the word is sent, nothing about you or the book.
 */
object Lookup {
    /** One meaning. [html] and each example keep Wiktionary's links and bold words. */
    class Sense(val html: String, val examples: List<String>)

    /** One part of speech, like Noun, in one language. */
    class Part(val name: String, val language: String, val senses: List<Sense>)

    class Wiki(val title: String, val extract: String, val picture: String?, val url: String, val list: Boolean)

    class Result(val word: String, val parts: List<Part>, val wiki: Wiki?)

    private val http by lazy { OkHttpClient.Builder().connectTimeout(12, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build() }
    private val json = Json { ignoreUnknownKeys = true }
    private val cache = HashMap<String, Result>()

    /** Words to look up: punctuation off the ends, at most a few words. */
    fun clean(text: String): String =
        text.trim().trim { !it.isLetterOrDigit() && it != '\'' && it != '-' }.replace(Regex("\\s+"), " ").take(80)
            // Footnote numbers stick to the word before them: "cleavage382383" and "do.343" are "cleavage" and "do".
            .replace(footnote, "")

    private val footnote = Regex("(?<=\\p{Ll}{2})[.,;:!?]?\\d+$")

    private fun enc(s: String) = URLEncoder.encode(s.replace(' ', '_'), "UTF-8").replace("+", "%20")

    internal fun get(url: String): String? = runCatching {
        http.newCall(Request.Builder().url(url).header("User-Agent", "ObsiReader/1.0 (Android; reading app)").build()).execute().use { r ->
            if (r.isSuccessful) r.body?.string() else null
        }
    }.getOrNull()

    /** Looks [word] up. [lang] is the book's language code; its meanings come first. Null parts mean none were found. */
    suspend fun find(word: String, lang: String = "en"): Result = withContext(Dispatchers.IO) {
        val w = clean(word)
        cache[w.lowercase() + "|" + lang]?.let { return@withContext it }
        var parts = get("https://en.wiktionary.org/api/rest_v1/page/definition/${enc(w)}?redirect=true")?.let { parseWiktionary(it, lang) }.orEmpty()
        if (parts.isEmpty() && w != w.lowercase()) parts = get("https://en.wiktionary.org/api/rest_v1/page/definition/${enc(w.lowercase())}?redirect=true")?.let { parseWiktionary(it, lang) }.orEmpty()
        val wiki = get("https://en.wikipedia.org/api/rest_v1/page/summary/${enc(w)}?redirect=true")?.let { parseWiki(it) }
        Result(w, parts, wiki).also { if (parts.isNotEmpty() || wiki != null) cache[w.lowercase() + "|" + lang] = it }
    }

    private val similarCache = HashMap<String, List<String>>()

    /** Words that mean about the same as [word], from Datamuse. Free, no key. Only the word is sent. */
    suspend fun similar(word: String): List<String> = withContext(Dispatchers.IO) {
        val w = clean(word).lowercase()
        if (w.isBlank()) return@withContext emptyList()
        similarCache[w]?.let { return@withContext it }
        val q = URLEncoder.encode(w, "UTF-8")
        var list = get("https://api.datamuse.com/words?rel_syn=$q&max=20")?.let { parseSimilar(it) }
        // Few true synonyms: add words with a close meaning.
        if (list != null && list.size < 6) list = (list + get("https://api.datamuse.com/words?ml=$q&max=12")?.let { parseSimilar(it) }.orEmpty()).distinct().filter { it != w }.take(16)
        list.orEmpty().also { if (list != null) similarCache[w] = it }
    }

    private val plainCache = HashMap<String, String>()

    /**
     * A short plain meaning for a card's back, from Datamuse. Its first meaning is the common one and says what
     * the word means, not "the action of" another word. Empty when there is none or no internet.
     */
    suspend fun plain(word: String): String = withContext(Dispatchers.IO) {
        val w = clean(word).lowercase()
        if (w.isBlank()) return@withContext ""
        plainCache[w]?.let { return@withContext it }
        // Wiktionary says what kind of word it is, and when it is only a form of another word, which one:
        // "ran" is the past of "run", so the card gets the meaning of "run".
        val first = runCatching { find(w) }.getOrNull()?.parts?.firstOrNull()
        val firstMeaning = first?.senses?.firstOrNull()?.html?.let { stripTags(it) }.orEmpty()
        val base = formOf(firstMeaning) ?: w
        val text = get("https://api.datamuse.com/words?sp=${URLEncoder.encode(base, "UTF-8")}&md=d&max=1") ?: return@withContext ""
        val p = parsePlain(text, base, first?.name.orEmpty())
        // "In a didactic manner" says nothing alone: add what "didactic" means.
        val (lead, other) = pointsTo(p) ?: return@withContext p.also { plainCache[w] = it }
        if (other == base) return@withContext p.also { plainCache[w] = it }
        val more = get("https://api.datamuse.com/words?sp=${URLEncoder.encode(other, "UTF-8")}&md=d&max=1")?.let { parsePlain(it, other) }.orEmpty()
        (if (more.isBlank() || pointsTo(more) != null) p else joinMeaning(lead, more)).also { plainCache[w] = it }
    }

    private val pointsToRegex = Regex(
        "(?i)^((?:in an? |the (?:state|quality|condition|fact) of being )([a-z][a-z'-]*)( manner| way| fashion)?)\\s*([.;,].*)?$",
    )

    /**
     * When a meaning only points to another word, like "In a didactic manner." or "The quality of being kind.":
     * the words to keep ("In a didactic way") and the other word ("didactic"). Null for a real meaning.
     */
    fun pointsTo(meaning: String): Pair<String, String>? {
        val m = pointsToRegex.find(meaning.trim()) ?: return null
        // "In a pedagogical manner, like a pedagogue." points; "In a hurry, people forget." does not.
        if (m.groupValues[4].startsWith(",") && m.groupValues[3].isEmpty()) return null
        val lead = m.groupValues[1].replace(Regex("(?i) (manner|fashion)$"), " way")
        return lead to m.groupValues[2].lowercase()
    }

    /** "In a didactic way" and the meaning of "didactic", as one short meaning. */
    fun joinMeaning(lead: String, other: String): String =
        (lead.replaceFirstChar { it.uppercase() } + ": " + other.replaceFirstChar { it.lowercase() }).take(220)

    private val formOfRegex = Regex(
        "(?i)\\b(?:plural|participle|gerund|past|tense|third-person|singular|comparative|superlative|inflection|form|spelling)\\b[^.;]*?\\bof\\s+(\\p{L}[\\p{L}'-]*)\\s*(?:[.;]|:[^.;]*\\.?)?\\s*$",
    )

    /**
     * When every meaning in the word's own language is only a form of one other word ("plural of brassière"),
     * that word. Null when there is any real meaning: "left" is also a direction, so it stays.
     */
    fun onlyFormOf(r: Result): String? {
        val lang = r.parts.firstOrNull()?.language ?: return null
        val senses = r.parts.filter { it.language == lang }.flatMap { it.senses }
        if (senses.isEmpty()) return null
        val bases = senses.map { formOf(stripTags(it.html)) ?: return null }.distinct()
        return bases.singleOrNull()
    }

    /** "simple past of run" is "run". Null when the meaning is a real meaning. */
    fun formOf(meaning: String): String? = formOfRegex.find(meaning.trim())?.groupValues?.get(1)?.lowercase()

    private val datamusePos = mapOf("noun" to "n", "verb" to "v", "adjective" to "adj", "adverb" to "adv")
    private val notAMeaning = Regex("(?i)^(?:an? )?(?:surname|(?:male |female )?given name|initialism|abbreviation|acronym|alternative form|misspelling)\\b|given name")

    /**
     * The first meaning in Datamuse's answer for [word], of the kind [pos] (like Noun) when there is one.
     * Labels like (transitive) off; old and rare meanings, names and abbreviations skipped.
     */
    fun parsePlain(text: String, word: String, pos: String = ""): String = runCatching {
        val o = json.parseToJsonElement(text).jsonArray.firstOrNull { (it as? JsonObject)?.get("word")?.jsonPrimitive?.content.equals(word, true) } as? JsonObject
            ?: return@runCatching ""
        val label = Regex("^\\(([^)]*)\\)\\s*")
        val defs = (o["defs"] as? JsonArray).orEmpty().mapNotNull { e ->
            val raw = e.jsonPrimitive.content
            val tag = raw.substringBefore('\t', "")
            val d = raw.substringAfter('\t').trim()
            val labels = label.find(d)?.groupValues?.get(1).orEmpty().lowercase()
            val clean = d.replace(label, "").trim()
            if (listOf("obsolete", "archaic", "rare", "dated").any { it in labels } || notAMeaning.containsMatchIn(clean) || clean.length < 3) null
            else tag to clean.replaceFirstChar { it.uppercase() }
        }
        val want = datamusePos[pos.lowercase()]
        (defs.firstOrNull { it.first == want } ?: defs.firstOrNull())?.second.orEmpty().take(220)
    }.getOrDefault("")

    /** Datamuse's answer: a list of {"word": ...}. Phrases and the word itself are kept out. */
    fun parseSimilar(text: String): List<String> = runCatching {
        json.parseToJsonElement(text).jsonArray.mapNotNull { (it as? JsonObject)?.get("word")?.jsonPrimitive?.content?.trim() }
            .filter { it.isNotBlank() && it.count { c -> c == ' ' } <= 1 }.distinct().take(20)
    }.getOrDefault(emptyList())

    /** Wiktionary's answer: one list per language code. The book's language first, then English, then the rest. */
    fun parseWiktionary(text: String, lang: String = "en"): List<Part> = runCatching {
        val root = json.parseToJsonElement(text).jsonObject
        val codes = root.keys.sortedBy { if (it == lang) 0 else if (it == "en") 1 else 2 }
        codes.flatMap { code ->
            (root[code] as? JsonArray).orEmpty().mapNotNull { e ->
                val o = e as? JsonObject ?: return@mapNotNull null
                val senses = (o["definitions"] as? JsonArray).orEmpty().mapNotNull { d ->
                    // A dated meaning carries a <style> block: its CSS is not words.
                    val def = (d as? JsonObject)?.get("definition")?.jsonPrimitive?.content?.replace(styleBlock, "")?.trim().orEmpty()
                    if (stripTags(def).isBlank()) return@mapNotNull null
                    val ex = (d.jsonObject["examples"] as? JsonArray).orEmpty().mapNotNull { it.jsonPrimitive.content.trim().takeIf { s -> s.isNotBlank() } }
                    Sense(def, ex.take(3))
                }
                if (senses.isEmpty()) null
                else Part(o["partOfSpeech"]?.jsonPrimitive?.content.orEmpty(), o["language"]?.jsonPrimitive?.content.orEmpty(), senses)
            }.sortedBy { if (it.language == "Translingual") 1 else 0 } // symbols and codes after real words
        }
    }.getOrDefault(emptyList())

    fun parseWiki(text: String): Wiki? = runCatching {
        val o = json.parseToJsonElement(text).jsonObject
        val extract = o["extract"]?.jsonPrimitive?.content?.trim().orEmpty()
        if (extract.isBlank()) return@runCatching null
        val picture = (o["thumbnail"] as? JsonObject)?.get("source")?.jsonPrimitive?.content
        val url = ((o["content_urls"] as? JsonObject)?.get("mobile") as? JsonObject)?.get("page")?.jsonPrimitive?.content
            ?: "https://en.m.wikipedia.org/wiki/" + enc(o["title"]?.jsonPrimitive?.content.orEmpty())
        Wiki(o["title"]?.jsonPrimitive?.content.orEmpty(), extract, picture, url, o["type"]?.jsonPrimitive?.content == "disambiguation")
    }.getOrNull()

    private val styleBlock = Regex("(?is)<style\\b.*?</style>")

    fun stripTags(html: String) = html.replace(styleBlock, "").replace(Regex("<[^>]+>"), "").replace("&nbsp;", " ").trim()

    /** Where "Search the web" goes. */
    fun webSearches(word: String): List<Pair<String, String>> {
        val q = URLEncoder.encode(word, "UTF-8")
        return listOf(
            "Urban Dictionary" to "https://www.urbandictionary.com/define.php?term=$q",
            "Merriam-Webster" to "https://www.merriam-webster.com/dictionary/$q",
            "Goodreads" to "https://www.goodreads.com/search?q=$q",
            "Google" to "https://www.google.com/search?q=$q",
        )
    }

    /** Google Translate in the browser, for when no AI is set up. */
    fun translateUrl(text: String, to: String = java.util.Locale.getDefault().language) =
        "https://translate.google.com/?sl=auto&tl=$to&op=translate&text=" + URLEncoder.encode(text, "UTF-8")
}

/** A word you looked up and saved, to learn. */
@Serializable
data class VocabWord(
    val word: String,
    /** "learning" or "mastered" (shown as Known). */
    val status: String = "learning",
    /** The sentence it was in, so it is remembered in its place. */
    val context: String = "",
    /** The book, article or video it came from. */
    val source: String = "",
    val sourceId: String = "",
    /** A short meaning, kept so the list reads without the internet. */
    val meaning: String = "",
    val addedAt: Long = System.currentTimeMillis(),
    /** The Obsi app it was saved in. */
    val app: String = "",
    /** When it last changed, in any app on any device. The newest change wins. */
    val at: Long = addedAt,
    /** Removed. Kept as a dated mark, so the removal reaches the other apps too. */
    val gone: Boolean = false,
    /** How many times you practised it and knew it. */
    val knewIt: Int = 0,
    /** Where it is in Review. It travels with the word, so every app and device has one schedule. */
    val card: ReviewCard? = null,
    /** "" for a saved word. "card" for a card you wrote: [word] is the front, [meaning] the back. "quote" for a quote you added: [source] is where it is from. */
    val kind: String = "",
) {
    val key get() = word.lowercase()
    /** A card or quote you wrote, not a word from a book. */
    val own get() = kind.isNotBlank()
    val known get() = status == "mastered"
}

/**
 * The words you save to learn. Every Obsi app keeps the same list: an app hands its words to the others
 * through the shared door (provider path "vocab") and takes theirs when it comes to the front; other phones
 * and tablets get them through the vault, like the library. Per word, the newest change wins.
 */
class Vocabulary private constructor(context: Context) : JsonFileStore<List<VocabWord>>(File(context.filesDir, "vocabulary.json")) {
    private val appContext: Context = context.applicationContext ?: context
    private val all = MutableStateFlow(readOrNull() ?: emptyList())

    /** The words you have, newest first. */
    private val _words = MutableStateFlow(visible(all.value))
    val words: StateFlow<List<VocabWord>> = _words.asStateFlow()

    override fun encode(value: List<VocabWord>) = storeJson.encodeToString(ListSerializer(VocabWord.serializer()), value)
    override fun decode(text: String): List<VocabWord> = storeJson.decodeFromString(ListSerializer(VocabWord.serializer()), text)

    /** Every word, with the removed ones, for the other apps. */
    fun everything(): List<VocabWord> = all.value

    fun get(word: String): VocabWord? = words.value.firstOrNull { it.word.equals(word, true) }

    private fun set(next: List<VocabWord>) {
        all.value = next
        _words.value = visible(next)
        persist(next)
        // Saved words are Review cards too: the Review widget shows the next one.
        runCatching { app.obsi.core.widget.ReviewWidget.soon(appContext) }
    }

    /** Saves [w], or changes it when the word is already saved. */
    fun put(w: VocabWord) {
        val now = System.currentTimeMillis()
        set(all.value.filterNot { it.key == w.key } + w.copy(at = now, gone = false))
    }

    fun setStatus(word: String, status: String) {
        val w = get(word) ?: return
        if (w.status != status) put(w.copy(status = status))
    }

    /** Saves where the word is in Review. */
    fun schedule(key: String, card: ReviewCard) {
        val w = words.value.firstOrNull { it.key == key } ?: return
        put(w.copy(card = card))
    }

    /** Puts a word back the way it was. For Undo. */
    fun restore(w: VocabWord) = put(w)

    fun remove(word: String) {
        val now = System.currentTimeMillis()
        set(all.value.map { if (it.word.equals(word, true)) it.copy(gone = true, at = now) else it })
    }

    /** Takes in words from another app or device. True when anything here changed. */
    fun merge(other: List<VocabWord>): Boolean {
        val next = VocabMerge.merge(all.value, other)
        if (next == all.value) return false
        set(next)
        return true
    }

    /** For the vault sync: the list as it should be now. A word left out was removed on another device. */
    internal fun replaceVisible(list: List<VocabWord>) {
        val now = System.currentTimeMillis()
        val keep = list.associateBy { it.key }
        val next = all.value.map { w -> keep[w.key]?.let { VocabMerge.keepCard(it, w) } ?: if (w.gone) w else w.copy(gone = true, at = now) } +
            list.filter { n -> all.value.none { it.key == n.key } }
        if (next != all.value) set(next)
    }

    companion object {
        private fun visible(list: List<VocabWord>) = list.filterNot { it.gone }.sortedByDescending { it.addedAt }

        @Volatile private var one: Vocabulary? = null
        fun get(context: Context): Vocabulary = one ?: synchronized(this) { one ?: Vocabulary(context.applicationContext).also { one = it } }
    }
}

/** The merge of two word lists, with no Android in it, so it can be tested. */
object VocabMerge {
    /** Removed words are forgotten after half a year, once every app and device has had time to see it. */
    private const val KEEP_GONE_MS = 180L * 24 * 60 * 60 * 1000

    fun merge(mine: List<VocabWord>, other: List<VocabWord>, now: Long = System.currentTimeMillis()): List<VocabWord> {
        val out = LinkedHashMap<String, VocabWord>()
        mine.forEach { out[it.key] = it }
        other.forEach { o ->
            val m = out[o.key]
            out[o.key] = when {
                m == null -> o
                o.at > m.at -> keepCard(o, m)
                else -> keepCard(m, o)
            }
        }
        return out.values.filterNot { it.gone && now - it.at > KEEP_GONE_MS }
    }

    /**
     * [winner] with its Review schedule kept. An app on an older version does not know the schedule and
     * passes the word on without it, so its copy must never wipe out the schedule [other] still has.
     */
    fun keepCard(winner: VocabWord, other: VocabWord?): VocabWord =
        (if (winner.card == null && other?.card != null) winner.copy(card = other.card) else winner).let {
            // An older app does not know cards you wrote either: keep what kind it is.
            if (it.kind.isBlank() && other != null && other.kind.isNotBlank()) it.copy(kind = other.kind) else it
        }
}

/** A place you marked to come back to. [word] is the first word on the screen when it was made. */
@Serializable
data class Bookmark(
    val id: String = java.util.UUID.randomUUID().toString(),
    val word: Int,
    /** What it shows in the list: the chapter and the first words there. */
    val label: String = "",
    val createdAt: Long = System.currentTimeMillis(),
)
