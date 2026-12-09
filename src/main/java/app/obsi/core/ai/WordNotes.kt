package app.obsi.core.ai

import android.content.Context
import app.obsi.core.Brand
import app.obsi.core.ObsiHost
import app.obsi.core.data.VocabWord
import app.obsi.core.data.Vocabulary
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
    data class Meaning(val pos: String, val def: String, val example: String)
    data class Like(val word: String, val diff: String)
    data class Note(
        val pos: String, val say: String, val meanings: List<Meaning>, val use: List<String>,
        val mistakes: List<String>, val like: List<Like>, val roots: String, val examples: List<String>,
    )

    private fun str(v: Any?, n: Int) = ((v as? JsonPrimitive)?.takeIf { it.isString }?.content ?: "").replace(Regex("""\s+"""), " ").trim().take(n)
    private fun strs(v: Any?, max: Int, n: Int) = (v as? JsonArray)?.map { str(it, n) }?.filter { it.isNotEmpty() }?.take(max).orEmpty()

    /** AI's answer, made safe. Null when it cannot be read or has no meaning. */
    fun parse(text: String): Note? {
        val body = Regex("""\{[\s\S]*\}""").find(text)?.value ?: return null
        val j = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
        val meanings = (j["meanings"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            .map { Meaning(str(it["pos"], 30), str(it["def"], 300), str(it["example"], 200)) }.filter { it.def.isNotEmpty() }.take(8)
        if (meanings.isEmpty()) return null
        val like = (j["like"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            .map { Like(str(it["word"], 40), str(it["diff"], 200)) }.filter { it.word.isNotEmpty() }.take(6)
        return Note(
            str(j["pos"], 60), str(j["say"], 60), meanings, strs(j["use"], 6, 240), strs(j["mistakes"], 5, 240),
            like, str(j["roots"], 400), strs(j["examples"], 5, 220),
        )
    }

    /** A file name for a word: no characters a file name cannot have. The same as the plugin's. */
    fun fileName(word: String): String =
        word.trim().replace(Regex("""[\\/:*?"<>|#^\[\]]"""), "").replace(Regex("""\s+"""), " ").take(80).ifEmpty { "word" }

    private fun yaml(s: String) =
        if (s.isNotEmpty() && s.trim() == s && Regex("""^[\w .,'()-]*$""").matches(s)) s else Json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(s))

    /** The note, in plain Markdown with Obsidian properties and a callout for your own meaning. The same as the plugin's. */
    fun text(word: String, mine: String, n: Note, date: String, model: String): String {
        val out = mutableListOf("---", "tags:", "  - vocab", "word: ${yaml(word)}")
        if (n.pos.isNotEmpty()) out += "pos: ${yaml(n.pos)}"
        if (n.say.isNotEmpty()) out += "say: ${yaml(n.say)}"
        out += listOf("dateCreated: $date", "madeBy: ${yaml(model)}", "---", "")
        if (mine.isNotEmpty()) out += listOf("> [!abstract] The meaning you are learning", "> " + mine.replace(Regex("\n+"), " "), "")
        out += listOf("## Meanings", "")
        n.meanings.forEachIndexed { i, m ->
            out += "${i + 1}. ${if (m.pos.isNotEmpty()) "*${m.pos}*: " else ""}${m.def}"
            if (m.example.isNotEmpty()) out += "    - \"${m.example}\""
        }
        fun list(head: String, items: List<String>) { if (items.isNotEmpty()) { out += listOf("", "## $head", ""); out += items.map { "- $it" } } }
        list("How to use it", n.use)
        list("Common mistakes", n.mistakes)
        list("Close words", n.like.map { "**${it.word}**" + if (it.diff.isNotEmpty()) ": ${it.diff}" else "" })
        if (n.roots.isNotEmpty()) out += listOf("", "## Roots", "", n.roots)
        list("Examples", n.examples)
        return out.joinToString("\n") + "\n"
    }

    // The plugin's own words, so a note made on the phone reads like one made on the computer.
    private const val SYSTEM =
        "You write a reference entry for an English word, for a learner who wants to really understand it and use it well. " +
            "Be accurate: only real, established meanings, the way a good dictionary has them. Plain English, short sentences. " +
            "pos: its parts of speech, like adjective, noun. say: how to say it, in IPA. " +
            "meanings: every common real meaning, most used first, up to 8. Each: pos, def (one clear sentence), example (one natural sentence using the word in that meaning). " +
            "use: up to 5 points on how it is used: the grammar it takes, the prepositions and words it goes with, its tone (formal, old, literary), and fixed phrases (like a cardinal sin). " +
            "mistakes: up to 4 mistakes learners make with it, each with the right way. " +
            "like: up to 5 close words, each with how it differs (diff). " +
            "roots: where it comes from, in one or two sentences, and how that helps to remember it. " +
            "examples: 3 more natural sentences, each using the word well. " +
            "The meaning they are learning may be given: include it, but list the other real meanings too. " +
            "Answer with JSON only: {\"pos\":\"\",\"say\":\"\",\"meanings\":[{\"pos\":\"\",\"def\":\"\",\"example\":\"\"}],\"use\":[\"\"],\"mistakes\":[\"\"],\"like\":[{\"word\":\"\",\"diff\":\"\"}],\"roots\":\"\",\"examples\":[\"\"]}"

    /** The plugin's word folder, from its settings in the vault. "Words" when there are none. */
    internal fun folderFrom(pluginData: String?): String =
        pluginData?.let { Regex("\"wordFolder\"\\s*:\\s*\"([^\"]*)\"").find(it)?.groupValues?.get(1) }
            ?.trim()?.trim('/')?.takeIf { it.isNotEmpty() && !it.contains("..") } ?: "Words"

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
        if (!cfg.wordNotes || !Ai.usable.value) return@withLock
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
        val folder = folderFrom(pluginData)
        val name = fileName(w.word) + ".md"
        if (VaultNotes.folder(context, s, folder, false)?.findFile(name) != null) return true
        val user = "Word: ${w.word.trim().take(80)}" + if (w.meaning.isNotBlank()) "\nMeaning they are learning: ${w.meaning.take(300)}" else ""
        val reply = Ai.ask(context, SYSTEM, user, fast = false, jsonOut = true, maxTokens = 1800)
        val note = parse(reply) ?: return false
        val model = Ai.store(context).state.value.let { c -> c.service?.let { p -> c.model(p) } } ?: "phone"
        val body = text(w.word, w.meaning, note, java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date()), model)
        // Asked again just before writing: the plugin or another device may have made it while AI was busy.
        val dir = VaultNotes.folder(context, s, folder, true) ?: return false
        if (dir.findFile(name) != null) return true
        val f = dir.createFile("application/octet-stream", name) ?: return false
        context.contentResolver.openOutputStream(f.uri, "wt")?.use { it.write(body.toByteArray()) } ?: return false
        return true
    }
}
