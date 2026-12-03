package app.obsi.core.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Finds a book's details online: name, author, publisher, date, ISBN, description, subjects and a cover.
 * Open Library first (free, no key). Google Books too, when it answers: with no key it is often over its limit.
 */
object BookLookup {
    /** One book found online. Blank when that source does not know. [cover] is a picture address. */
    data class Match(
        val source: String,
        val title: String,
        val subtitle: String = "",
        val author: String = "",
        val publisher: String = "",
        val published: String = "",
        val language: String = "",
        val isbn: String = "",
        val description: String = "",
        val subjects: List<String> = emptyList(),
        val cover: String = "",
    )

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private const val AGENT = "ObsiRead (Android)"

    /**
     * Books that match [title] and [author] (or [isbn] when known), best first. [language] is a code like "en":
     * editions in it come first. Empty when nothing answers.
     */
    suspend fun search(client: OkHttpClient, title: String, author: String, isbn: String = "", language: String = ""): List<Match> = withContext(Dispatchers.IO) {
        coroutineScope {
            val lang = threeLetter(language.ifBlank { java.util.Locale.getDefault().language })
            val open = async { runCatching { openLibrary(client, title, author, isbn, lang) }.getOrDefault(emptyList()) }
            val google = async { runCatching { googleBooks(client, title, author, isbn) }.getOrDefault(emptyList()) }
            val o = open.await()
            val g = google.await()
            // One from each in turn, so both sources show near the top.
            val out = ArrayList<Match>()
            for (i in 0 until maxOf(o.size, g.size)) { o.getOrNull(i)?.let(out::add); g.getOrNull(i)?.let(out::add) }
            out
        }
    }

    private fun get(client: OkHttpClient, url: String): JsonElement? {
        val req = Request.Builder().url(url).header("User-Agent", AGENT).build()
        client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) return null
            return json.parseToJsonElement(r.body?.string() ?: return null)
        }
    }

    /**
     * Open Library knows a book (a "work") and its many editions. Each match is one real edition in your
     * language, so its publisher, date, ISBN and cover belong together. The best match also shows a few
     * more editions, for a choice of covers.
     */
    private suspend fun openLibrary(client: OkHttpClient, title: String, author: String, isbn: String, lang: String): List<Match> = coroutineScope {
        val ed = "editions,editions.key,editions.title,editions.subtitle,editions.language,editions.cover_i,editions.isbn,editions.publisher,editions.publish_date"
        val fields = "key,title,subtitle,author_name,first_publish_year,language,subject,cover_i,$ed"
        fun url(param: String, value: String) = "https://openlibrary.org/search.json".toHttpUrl().newBuilder()
            .addQueryParameter(param, value).addQueryParameter("lang", lang.take(2).ifBlank { "en" })
            .addQueryParameter("limit", "6").addQueryParameter("fields", fields).build().toString()
        val byIsbn = if (isbn.isNotBlank()) docs(get(client, url("isbn", isbn))) else emptyList()
        val byName = docs(get(client, url("q", "$title $author".trim())))
        val works = (byIsbn + byName).distinctBy { it.str("key") }.take(6)
        works.mapIndexed { i, w ->
            async {
                val key = w.str("key")
                // The search has no description: the book's own page does.
                val about = if (key.startsWith("/works/")) runCatching {
                    get(client, "https://openlibrary.org$key.json")?.jsonObject?.get("description")?.let { e ->
                        (e as? JsonPrimitive)?.contentOrNull ?: (e as? JsonObject)?.str("value")
                    }
                }.getOrNull().orEmpty() else ""
                val best = docs(w["editions"]).firstOrNull()
                val more = if (i == 0 && key.startsWith("/works/")) runCatching {
                    ((get(client, "https://openlibrary.org$key/editions.json?limit=100") as? JsonObject)?.get("entries") as? JsonArray)
                        ?.mapNotNull { it as? JsonObject }.orEmpty()
                        .filter { e -> e.list("covers").any { (it.toLongOrNull() ?: -1) > 0 } && editionLangs(e).let { it.isEmpty() || lang in it } }
                        .sortedByDescending { lang in editionLangs(it) }.take(4)
                }.getOrDefault(emptyList()) else emptyList()
                val one = { e: JsonObject?, fromList: Boolean ->
                    val isbns = if (fromList) e?.list("isbn_13").orEmpty() + e?.list("isbn_10").orEmpty() else e?.list("isbn").orEmpty()
                    val cover = if (fromList) e?.list("covers")?.firstOrNull { (it.toLongOrNull() ?: -1) > 0 } else e?.num("cover_i")
                    val langs = if (fromList) e?.let(::editionLangs).orEmpty() else e?.list("language").orEmpty()
                    Match(
                        source = "Open Library",
                        title = e?.str("title")?.ifBlank { null } ?: w.str("title"),
                        subtitle = e?.str("subtitle").orEmpty(),
                        author = w.list("author_name").take(3).joinToString(", "),
                        publisher = e?.list("publishers")?.firstOrNull() ?: e?.list("publisher")?.firstOrNull().orEmpty(),
                        published = (if (fromList) e?.str("publish_date") else e?.list("publish_date")?.firstOrNull())?.ifBlank { null }
                            ?: w.num("first_publish_year").orEmpty(),
                        language = (langs.firstOrNull { it == lang } ?: langs.firstOrNull())?.let(::twoLetter).orEmpty(),
                        isbn = isbns.firstOrNull { it.length == 13 } ?: isbns.firstOrNull().orEmpty(),
                        description = cleanText(about),
                        subjects = w.list("subject").take(6),
                        cover = (cover ?: w.num("cover_i"))?.let { "https://covers.openlibrary.org/b/id/$it-L.jpg" }.orEmpty(),
                    )
                }
                (listOf(one(best, false)) + more.map { one(it, true) }).distinctBy { it.cover.ifBlank { it.isbn } }
            }
        }.awaitAll().flatten().filter { it.title.isNotBlank() }
    }

    /** An edition's languages, like ["eng"]. */
    private fun editionLangs(e: JsonObject): List<String> =
        (e["languages"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.str("key")?.substringAfterLast('/') }.orEmpty()

    private fun JsonObject.num(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }


    private fun googleBooks(client: OkHttpClient, title: String, author: String, isbn: String): List<Match> {
        val q = if (isbn.isNotBlank()) "isbn:$isbn" else listOfNotNull(
            title.takeIf { it.isNotBlank() }?.let { "intitle:$it" }, author.takeIf { it.isNotBlank() }?.let { "inauthor:$it" },
        ).joinToString(" ")
        val url = "https://www.googleapis.com/books/v1/volumes".toHttpUrl().newBuilder()
            .addQueryParameter("q", q).addQueryParameter("maxResults", "8").addQueryParameter("printType", "books").build().toString()
        val items = (get(client, url) as? JsonObject)?.get("items") as? JsonArray ?: return emptyList()
        return items.mapNotNull { it.jsonObject["volumeInfo"] as? JsonObject }.map { v ->
            val ids = (v["industryIdentifiers"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
            Match(
                source = "Google Books",
                title = v.str("title"),
                subtitle = v.str("subtitle"),
                author = v.list("authors").take(3).joinToString(", "),
                publisher = v.str("publisher"),
                published = v.str("publishedDate"),
                language = v.str("language").take(2),
                isbn = (ids.firstOrNull { it.str("type") == "ISBN_13" } ?: ids.firstOrNull { it.str("type") == "ISBN_10" })?.str("identifier").orEmpty(),
                description = cleanText(v.str("description")),
                subjects = v.list("categories"),
                // The small picture with a page curl drawn on; this asks for it bigger and flat.
                cover = (v["imageLinks"] as? JsonObject)?.let { it.str("thumbnail").ifBlank { it.str("smallThumbnail") } }.orEmpty()
                    .replace("http://", "https://").replace("&edge=curl", ""),
            )
        }.filter { it.title.isNotBlank() }
    }

    private fun docs(e: JsonElement?): List<JsonObject> =
        ((e as? JsonObject)?.get("docs") as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()

    private fun JsonObject.str(k: String): String = (this[k] as? JsonPrimitive)?.contentOrNull.orEmpty()

    private fun JsonObject.list(k: String): List<String> =
        (this[k] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }.orEmpty()

    /** Library codes that differ from the phone's own three-letter codes. */
    private val LIBRARY = mapOf("fra" to "fre", "deu" to "ger", "zho" to "chi", "nld" to "dut", "ces" to "cze", "fas" to "per",
        "ell" to "gre", "ron" to "rum", "slk" to "slo", "sqi" to "alb", "hye" to "arm", "eus" to "baq", "mya" to "bur",
        "kat" to "geo", "isl" to "ice", "mkd" to "mac", "msa" to "may", "mri" to "mao", "bod" to "tib", "cym" to "wel")

    /** "eng" to "en". */
    private fun twoLetter(code: String): String {
        if (code.length != 3) return code
        val iso = LIBRARY.entries.firstOrNull { it.value == code }?.key ?: code
        return java.util.Locale.getAvailableLocales().firstOrNull { runCatching { it.isO3Language }.getOrNull() == iso }?.language ?: code
    }

    /** "en" to "eng", as Open Library names it. */
    private fun threeLetter(code: String): String {
        val iso = runCatching { java.util.Locale(code).isO3Language }.getOrNull()?.ifBlank { null } ?: return code
        return LIBRARY[iso] ?: iso
    }

    /** Plain text: no HTML tags, links as their words only, and &amp; and the like as the character. */
    private fun cleanText(s: String) = s.replace(Regex("<[^>]+>"), " ")
        .replace(Regex("\\[([^\\]]+)]\\([^)]*\\)"), "$1")
        .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&nbsp;", " ")
        .replace("\r\n", "\n").replace(Regex("[ \\t]+"), " ").replace(Regex("\n{3,}"), "\n\n").trim()
}
