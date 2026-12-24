package app.obsi.core.ai

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
 * What people write about a film, show or book, for its context: its Wikipedia page, cut to the parts that help
 * read a quote (the start, the plot, themes, interpretation, reception, the making of it). The AI service the
 * person uses cannot search the web itself, so the app reads the page and sends it along.
 *
 * Only the work's title (and the book's author) leave the phone. Kept on the phone for [KEEP_DAYS] days.
 */
object WebLore {
    /** Kinds that have a page worth reading. Videos, articles and lessons do not. */
    val KINDS = setOf("film", "show", "book")
    private const val KEEP_DAYS = 30
    /** The most text sent. About 4,000 tokens. */
    internal const val MAX = 16_000
    private const val PLOT_MAX = 6_000

    private val http by lazy { OkHttpClient.Builder().connectTimeout(12, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build() }

    /** The page for [title], cut down, or "" when none was found. Never throws. */
    suspend fun about(context: Context, title: String, author: String, kind: String): String = withContext(Dispatchers.IO) {
        if (kind !in KINDS || title.isBlank()) return@withContext ""
        // Kept under a SHA-1 of the work (hashCode() could give two works one file); an old file is moved over once.
        val file = HighlightContext.keyedFile(File(context.filesDir, "highlight-context"), "$kind|$title|$author", ".txt", prefix = "lore-")
        if (file.exists() && System.currentTimeMillis() - file.lastModified() < KEEP_DAYS * 86_400_000L) return@withContext file.readText()
        val found = runCatching { fetch(title, author, kind) }.getOrDefault("")
        // An empty answer is kept too, so a work with no page is not asked for again each time.
        runCatching { file.writeText(found) }
        found
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun get(url: String): String? = runCatching {
        http.newCall(Request.Builder().url(url).header("User-Agent", "ObsiApps/1.0 (Android; reading app)").build()).execute().use { r ->
            if (r.isSuccessful) r.body?.string() else null
        }
    }.getOrNull()

    /** "Breach (2007)" → "Breach" and 2007. */
    internal fun split(title: String): Pair<String, String> {
        val m = Regex("""^(.*?)\s*\((\d{4})\)\s*$""").find(title.trim()) ?: return title.trim() to ""
        return m.groupValues[1] to m.groupValues[2]
    }

    internal fun query(title: String, author: String, kind: String): String {
        val (name, year) = split(title)
        return when (kind) {
            "film" -> "$name $year film"
            "show" -> "$name television series"
            else -> "$name ${author.trim()} novel book"
        }.replace(Regex("""\s+"""), " ").trim()
    }

    private fun fetch(title: String, author: String, kind: String): String {
        val search = get("https://en.wikipedia.org/w/api.php?action=query&list=search&srlimit=5&format=json&utf8=1&srsearch=" + enc(query(title, author, kind))) ?: return ""
        val hits = runCatching {
            Ai.json.parseToJsonElement(search).jsonObject["query"]!!.jsonObject["search"]!!.jsonArray.map { (it as JsonObject)["title"]!!.jsonPrimitive.content }
        }.getOrDefault(emptyList())
        val (name, _) = split(title)
        val page = pick(hits, name) ?: return ""
        val raw = get("https://en.wikipedia.org/w/api.php?action=query&prop=extracts&explaintext=1&exsectionformat=wiki&redirects=1&format=json&utf8=1&titles=" + enc(page)) ?: return ""
        val text = runCatching {
            Ai.json.parseToJsonElement(raw).jsonObject["query"]!!.jsonObject["pages"]!!.jsonObject.values.first().jsonObject["extract"]!!.jsonPrimitive.content
        }.getOrDefault("")
        return cut(text)
    }

    /** The first hit that names the work, not a list or a disambiguation page. */
    internal fun pick(hits: List<String>, name: String): String? {
        val n = name.lowercase().filter { it.isLetterOrDigit() }
        val ok = hits.filterNot { it.contains("disambiguation", true) || it.startsWith("List of", true) }
        return ok.firstOrNull { it.lowercase().filter { c -> c.isLetterOrDigit() }.startsWith(n) } ?: ok.firstOrNull()?.takeIf { n.isEmpty() }
    }

    private val WANT = Regex("""plot|synopsis|summary|theme|interpret|analysis|meaning|symbol|motif|style|reception|critical|response|legacy|influence|accuracy|historical|background|production|writing|development|ending|character""", RegexOption.IGNORE_CASE)
    private val SKIP = Regex("""cast|box office|home media|release|accolade|award|soundtrack|see also|references|notes|external|further reading|bibliography""", RegexOption.IGNORE_CASE)

    /** The start of the page, then the sections that help read a quote, at most [MAX] characters. */
    internal fun cut(text: String): String {
        if (text.isBlank()) return ""
        val parts = Regex("""(?m)^(=={1,3})\s*(.+?)\s*\1\s*$""").split(text)
        val heads = Regex("""(?m)^(=={1,3})\s*(.+?)\s*\1\s*$""").findAll(text).map { it.groupValues[2] }.toList()
        val out = StringBuilder(parts.first().trim().take(2_000))
        for ((i, head) in heads.withIndex()) {
            val body = parts.getOrNull(i + 1)?.trim().orEmpty()
            if (body.isBlank() || SKIP.containsMatchIn(head) || !WANT.containsMatchIn(head)) continue
            val room = MAX - out.length
            if (room < 300) break
            val limit = if (Regex("plot|synopsis|summary", RegexOption.IGNORE_CASE).containsMatchIn(head)) PLOT_MAX else 3_000
            out.append("\n\n").append(head).append(":\n").append(body.take(minOf(limit, room)))
        }
        return out.toString().trim()
    }
}
