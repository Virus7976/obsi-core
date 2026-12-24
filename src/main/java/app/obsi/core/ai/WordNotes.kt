package app.obsi.core.ai

import app.obsi.core.obsidian.GitSync
import android.content.Context
import app.obsi.core.Brand
import app.obsi.core.ObsiHost
import app.obsi.core.data.VocabWord
import app.obsi.core.data.Vocabulary
import app.obsi.core.obsidian.ObsiFolder
import app.obsi.core.obsidian.VaultNotes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * Word notes, as the Spaced Writing plugin makes them: one note per saved word in the vault's Words folder,
 * with every real meaning, how it is used, common mistakes, close words and roots. Written once by AI, in the
 * same form as the plugin, so the plugin reads a note made here and the other way round.
 *
 * Safe by design: a phone only makes a note that is not there yet, only in the word folder, and only for a word
 * saved in this app (so two apps never write the same note). It never changes a note, yours or the plugin's.
 */
object WordNotes {
    /** from: the number of the dictionary meaning it is, or 0 when AI wrote it from what it knows. */
    data class Meaning(val pos: String, val def: String, val example: String, val from: Int = 0)
    data class Like(val word: String, val diff: String)
    data class Note(
        val pos: String, val say: String, val meanings: List<Meaning>, val use: List<String>,
        val mistakes: List<String>, val like: List<Like>, val roots: String, val examples: List<String>,
        /** The roots are from the dictionary, not only from AI. */
        val rootsFromDict: Boolean = false,
    )

    /** The tag on every note AI writes, so AI notes can be found or filtered out (tag:#ai-made). The plugin's. */
    const val AI_TAG = "ai-made"

    private fun str(v: Any?, n: Int) = ((v as? JsonPrimitive)?.takeIf { it.isString }?.content ?: "").replace(Regex("""\s+"""), " ").trim().take(n)
    private fun strs(v: Any?, max: Int, n: Int) = (v as? JsonArray)?.map { str(it, n) }?.filter { it.isNotEmpty() }?.take(max).orEmpty()
    private fun num(v: Any?): Int = (v as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toDoubleOrNull()?.takeIf { it > 0 }?.let { kotlin.math.floor(it).toInt() } ?: 0

    /** AI's answer, made safe. Null when it cannot be read or has no meaning. */
    fun parse(text: String): Note? {
        val body = Regex("""\{[\s\S]*\}""").find(text)?.value ?: return null
        val j = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
        val meanings = (j["meanings"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            .map { Meaning(str(it["pos"], 30), str(it["def"], 300), str(it["example"], 200), num(it["from"])) }.filter { it.def.isNotEmpty() }.take(8)
        if (meanings.isEmpty()) return null
        val like = (j["like"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            .map { Like(str(it["word"], 40), str(it["diff"], 200)) }.filter { it.word.isNotEmpty() }.take(6)
        return Note(
            str(j["pos"], 60), str(j["say"], 60), meanings, strs(j["use"], 6, 240), strs(j["mistakes"], 5, 240),
            like, str(j["roots"], 400), strs(j["examples"], 5, 220),
            rootsFromDict = (j["rootsFrom"] as? JsonPrimitive)?.takeIf { it.isString }?.content == "dictionary",
        )
    }

    /** A file name for a word: no characters a file name cannot have. The same as the plugin's. */
    fun fileName(word: String): String =
        word.trim().replace(Regex("""[\\/:*?"<>|#^\[\]]"""), "").replace(Regex("""\s+"""), " ").take(80).ifEmpty { "word" }

    private fun yaml(s: String) =
        if (s.isNotEmpty() && s.trim() == s && Regex("""^[\w .,'()-]*$""").matches(s)) s else Json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(s))

    /** Like JavaScript's encodeURIComponent, so a link is the same as the plugin's. */
    private fun uriPart(s: String) = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")
        .replace("%21", "!").replace("%27", "'").replace("%28", "(").replace("%29", ")").replace("%7E", "~")

    /** Where a word's page is on Wiktionary. */
    fun wiktionaryUrl(word: String) = "https://en.wiktionary.org/wiki/" + uriPart(word.trim().replace(Regex("""\s+"""), "_"))

    /**
     * The note, in plain Markdown with Obsidian properties and a callout for your own meaning. Each meaning says
     * where it is from: the dictionary ([^dict], with a link) or AI ([^ai]). [dict] is the dictionary page, when the
     * dictionary had the word. The same as the plugin's.
     */
    fun text(word: String, mine: String, n: Note, date: String, model: String, dict: String? = null): String {
        fun mark(fromDict: Boolean) = if (fromDict && !dict.isNullOrEmpty()) " [^dict]" else " [^ai]"
        val out = mutableListOf("---", "tags:", "  - vocab", "  - $AI_TAG", "word: ${yaml(word)}")
        if (n.pos.isNotEmpty()) out += "pos: ${yaml(n.pos)}"
        if (n.say.isNotEmpty()) out += "say: ${yaml(n.say)}"
        out += listOf("dateCreated: $date", "madeBy: ${yaml(model)}", "---", "")
        if (mine.isNotEmpty()) out += listOf("> [!abstract] The meaning you are learning", "> " + mine.replace(Regex("\n+"), " "), "")
        out += listOf("## Meanings", "")
        n.meanings.forEachIndexed { i, m ->
            out += "${i + 1}. ${if (m.pos.isNotEmpty()) "*${m.pos}*: " else ""}${m.def}${mark(m.from > 0)}"
            if (m.example.isNotEmpty()) out += "    - \"${m.example}\""
        }
        fun list(head: String, items: List<String>) { if (items.isNotEmpty()) { out += listOf("", "## $head", ""); out += items.map { "- $it" } } }
        list("How to use it", n.use)
        list("Common mistakes", n.mistakes)
        list("Close words", n.like.map { "**${it.word}**" + if (it.diff.isNotEmpty()) ": ${it.diff}" else "" })
        if (n.roots.isNotEmpty()) out += listOf("", "## Roots", "", n.roots + mark(n.rootsFromDict))
        list("Examples", n.examples)
        out += listOf("", "## Sources", "")
        if (!dict.isNullOrEmpty()) out += "[^dict]: From the dictionary: [Wiktionary, \"$word\"]($dict), read through dictionaryapi.dev on $date. AI may have put it in plainer words. The example under each meaning is from AI."
        out += "[^ai]: Written by AI ($model) on $date, from what it knows, not from a source it can point to. How to use it, Common mistakes, Close words and Examples are all from AI. Check anything that matters."
        return out.joinToString("\n") + "\n"
    }

    // ---------- the dictionary: the source the meanings point to ----------

    data class DictSense(val pos: String, val defs: List<String>)
    data class Dict(val senses: List<DictSense>, val origin: String?, val source: String?)

    /** The whole entry from dictionaryapi.dev: every part of speech, up to 4 meanings each. The plugin's parseDictEntry. */
    fun parseDict(text: String): Dict? = runCatching {
        val list = Json.parseToJsonElement(text) as? JsonArray ?: return null
        if (list.isEmpty()) return null
        fun s(v: Any?) = ((v as? JsonPrimitive)?.takeIf { it.isString }?.content ?: "").trim()
        var origin: String? = null
        var source: String? = null
        val senses = mutableListOf<Pair<String, MutableList<String>>>()
        for (e in list.mapNotNull { it as? JsonObject }) {
            if (origin == null && s(e["origin"]).isNotEmpty()) origin = s(e["origin"])
            if (source == null) source = (e["sourceUrls"] as? JsonArray)?.map { s(it) }?.firstOrNull { it.startsWith("https://") }
            for (m in (e["meanings"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }) {
                val pos = s(m["partOfSpeech"])
                val sense = senses.firstOrNull { it.first == pos } ?: (pos to mutableListOf<String>()).also { senses += it }
                for (d in (m["definitions"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }) {
                    val def = s(d["definition"])
                    if (def.isNotEmpty() && sense.second.size < 4 && def !in sense.second) sense.second += def
                }
            }
        }
        val out = senses.filter { it.second.isNotEmpty() }.map { DictSense(it.first, it.second) }
        if (out.isEmpty()) null else Dict(out, origin, source)
    }.getOrNull()

    private fun fetchDict(word: String): Dict? =
        app.obsi.core.data.Lookup.get("https://api.dictionaryapi.dev/api/v2/entries/en/" + uriPart(word.trim().lowercase()))?.let(::parseDict)

    /** The plugin's cut: at most [max] letters, ended at a sentence or a word, with "…". */
    internal fun cut(text: String, max: Int): String {
        if (text.length <= max) return text
        val part = text.take(max)
        val dot = maxOf(part.lastIndexOf(". "), part.lastIndexOf(".\n"))
        val sp = part.lastIndexOf(" ")
        val at = if (dot > max * 0.6) dot + 1 else if (sp > max * 0.6) sp else max
        return part.take(at).trimEnd() + "…"
    }

    /** What AI is sent: the word, your meaning, and the dictionary's meanings, numbered. The plugin's. */
    internal fun ask(word: String, meaning: String, dict: Dict?): String {
        var n = 0
        val senses = dict?.senses?.flatMap { s -> s.defs.map { d -> "${++n}. ${s.pos}: ${cut(d, 200)}" } }.orEmpty()
        return "Word: ${cut(word.trim(), 80)}" + (if (meaning.isNotEmpty()) "\nMeaning they are learning: ${cut(meaning, 300)}" else "") +
            (if (senses.isNotEmpty()) "\nDictionary meanings (Wiktionary):\n" + senses.joinToString("\n") else "\nThe dictionary does not have this word: every meaning is from what you know (from 0).") +
            (dict?.origin?.let { "\nDictionary origin: ${cut(it, 400)}" } ?: "")
    }

    // The plugin's own words, so a note made on the phone reads like one made on the computer.
    private const val SYSTEM =
        "You write a reference entry for an English word, for a learner who wants to really understand it and use it well. " +
            "Be accurate: only real, established meanings, the way a good dictionary has them. Plain English, short sentences. " +
            "pos: its parts of speech, like adjective, noun. say: how to say it, in IPA. " +
            "meanings: every common real meaning, most used first, up to 8. Each: pos, def (one clear sentence), example (one natural sentence using the word in that meaning). " +
            "use: up to 5 points on how it is used: the grammar it takes, the prepositions and words it goes with, its tone (formal, old, literary), and fixed phrases (like a cardinal sin). " +
            "mistakes: up to 4 mistakes learners really make with it, each with the right way. Fewer is fine: never a made-up form no one writes. " +
            "like: up to 5 close words, each with how it differs (diff). " +
            "roots: where it comes from, in one or two sentences, and how that helps to remember it. " +
            "examples: 3 more natural sentences, each using the word well. " +
            "The meaning they are learning may be given: include it, but list the other real meanings too. " +
            "Dictionary meanings may be given, numbered, from Wiktionary. Use them: they are the source. For each meaning you write, from is the number of the dictionary meaning it is (you may say it in plainer words), or 0 when it is not in the dictionary list and comes from what you know. Never give a number for a meaning that is not that dictionary meaning. " +
            "rootsFrom: \"dictionary\" when the roots come from the dictionary origin given, else \"ai\". " +
            "Answer with JSON only: {\"pos\":\"\",\"say\":\"\",\"meanings\":[{\"pos\":\"\",\"def\":\"\",\"example\":\"\",\"from\":0}],\"use\":[\"\"],\"mistakes\":[\"\"],\"like\":[{\"word\":\"\",\"diff\":\"\"}],\"roots\":\"\",\"rootsFrom\":\"ai\",\"examples\":[\"\"]}"

    /** The plugin's word folder, from its settings in the vault. "Words" when there are none. */
    internal fun folderFrom(pluginData: String?): String =
        pluginData?.let { Regex("\"wordFolder\"\\s*:\\s*\"([^\"]*)\"").find(it)?.groupValues?.get(1) }
            ?.trim()?.trim('/')?.takeIf { it.isNotEmpty() && !it.contains("..") } ?: "Words"

    /** Where word notes go: the plugin's folder when its data.json is there, else Obsi/Words. */
    internal fun wordFolder(s: app.obsi.core.data.AppSettings, pluginData: String?): String =
        if (pluginData != null) folderFrom(pluginData) else ObsiFolder.shared(s, "Words")

    // ---------- making them ----------

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private var started = false
    private fun prefs(c: Context) = c.getSharedPreferences("obsi_word_notes1", Context.MODE_PRIVATE)

    /** Made, or found already there: not asked again. */
    private fun done(c: Context) = prefs(c).getStringSet("done", emptySet()).orEmpty()

    /** Makes the missing notes for words saved in this app, a few at a time, when they change. Called once by the app. */
    @OptIn(FlowPreview::class)
    fun start(context: Context) {
        if (started) return
        started = true
        val app = context.applicationContext
        scope.launch { Vocabulary.get(app).words.debounce(5000).collect { runCatching { makeMissing(app, 10) } } }
    }

    /** Words saved in this app with no note yet, made one by one, at most [max]. */
    suspend fun makeMissing(context: Context, max: Int) = lock.withLock {
        val cfg = Ai.store(context).state.value
        if (!AiAuto.wordNotes(cfg) || !Ai.usable.value) return@withLock
        val seen = done(context)
        val todo = Vocabulary.get(context).words.value
            .filter { !it.own && !it.gone && it.app == Brand.app.title && it.key !in seen }
            .sortedByDescending { it.addedAt }.take(max)
        for (w in todo) {
            val ok = runCatching { make(context, w) }.getOrDefault(false)
            if (ok) prefs(context).edit().putStringSet("done", done(context) + w.key).apply()
        }
    }

    /** Makes [w]'s note if it is not there. True when it is there now (made here or before). */
    private suspend fun make(context: Context, w: VocabWord): Boolean {
        val s = (context.applicationContext as? ObsiHost)?.settings?.value ?: return false
        val root = VaultNotes.folder(context, s, "", false) ?: return false
        val pluginData = root.findFile(".obsidian")?.findFile("plugins")?.findFile("spaced-writing")?.findFile("data.json")
            ?.let { f -> runCatching { context.contentResolver.openInputStream(f.uri)?.bufferedReader()?.use { it.readText() } }.getOrNull() }
        // The Spaced Writing plugin's word folder when the plugin is in this vault; else the shared Obsi folder,
        // never a new "Words" folder at the top of the vault.
        val folder = wordFolder(s, pluginData)
        val name = fileName(w.word) + ".md"
        if (VaultNotes.folder(context, s, folder, false)?.findFile(name) != null) return true
        // The dictionary first: it is the source the meanings point to.
        val dict = runCatching { fetchDict(w.word) }.getOrNull()
        val reply = metered("words", itemTitle = w.word) { Ai.ask(context, SYSTEM, ask(w.word, w.meaning, dict), fast = false, jsonOut = true, maxTokens = 1800) }
        val note = parse(reply) ?: return false
        val model = Ai.store(context).state.value.let { c -> c.service?.let { p -> c.model(p) } } ?: "phone"
        val body = text(w.word, w.meaning, note, java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date()), model, dict?.let { it.source ?: wiktionaryUrl(w.word) })
        // Asked again just before writing: the plugin or another device may have made it while AI was busy.
        val dir = VaultNotes.folder(context, s, folder, true) ?: return false
        if (dir.findFile(name) != null) return true
        val f = dir.createFile("application/octet-stream", name) ?: return false
        context.contentResolver.openOutputStream(f.uri, "wt")?.use { it.write(body.toByteArray()) } ?: return false
        GitSync.wrote(context)
        return true
    }
}
