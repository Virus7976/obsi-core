package app.obsi.core.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import org.jsoup.Jsoup
import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * Reads a saved list from another read-later app or a browser, so years of saved pages can come with you:
 * Pocket (CSV, the zip it sends, or the old web page), Instapaper (CSV or web page), Omnivore (its zip of
 * JSON), Readwise Reader (CSV), Raindrop (CSV or web page), any browser's bookmarks file, or any list of links.
 * Nothing here reads the pages themselves: it only says what was saved, its name, tags, when, and if it was read.
 */
object SavedLinks {
    /** What [Found.from] says for a file that is not plainly one app's export. */
    const val UNKNOWN = "a list"

    data class Link(
        val url: String,
        val title: String = "",
        val tags: List<String> = emptyList(),
        /** When it was saved, in milliseconds. 0 when the file does not say. */
        val addedAt: Long = 0L,
        /** True when the other app had it as read or archived. */
        val done: Boolean = false,
    )

    /** What a file held: the links, once each, and the app it came from, like "Pocket". */
    data class Found(val links: List<Link>, val from: String) {
        val toRead: Int get() = links.count { !it.done }
    }

    /** Reads [bytes] of a file called [name]. A zip is opened and every list in it is read. */
    fun read(name: String, bytes: ByteArray): Found {
        if (bytes.size >= 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()) return readZip(bytes.inputStream())
        return readText(name, String(bytes, Charsets.UTF_8))
    }

    /** Every list file inside a zip, read and put together. Pocket and Omnivore both send a zip. */
    fun readZip(stream: InputStream): Found {
        val parts = mutableListOf<Found>()
        ZipInputStream(stream).use { z ->
            var e = z.nextEntry
            while (e != null) {
                val n = e.name.substringAfterLast('/')
                val ext = n.substringAfterLast('.', "").lowercase()
                if (!e.isDirectory && !n.startsWith(".") && ext in setOf("csv", "json", "html", "htm", "txt")) {
                    // A list is small; a stray big file in the zip (Omnivore's saved pages) is skipped.
                    val data = z.readBytes()
                    if (data.size < 8_000_000) {
                        val part = readText(n, String(data, Charsets.UTF_8))
                        // A saved page in the zip (Omnivore keeps each one as a web page) is not a list: its links stay out.
                        if (!(ext == "html" || ext == "htm") || part.from != "a list") parts += part
                    }
                }
                e = z.nextEntry
            }
        }
        val from = parts.filter { it.links.isNotEmpty() }.groupingBy { it.from }.eachCount().maxByOrNull { it.value }?.key ?: "a list"
        return Found(merge(parts.flatMap { it.links }), from)
    }

    /** Reads one list file's text. The kind of file is found from what is in it, not only its name. */
    fun readText(name: String, raw: String): Found {
        val text = raw.trimStart('\uFEFF')
        val head = text.trimStart().take(400).lowercase()
        val ext = name.substringAfterLast('.', "").lowercase()
        val found = when {
            ext == "json" || head.startsWith("[") || head.startsWith("{") -> runCatching { json(text) }.getOrNull()
            ext == "html" || ext == "htm" || head.startsWith("<") -> html(text)
            ext == "csv" || looksLikeCsv(text) -> csv(text)
            else -> null
        } ?: plain(text)
        return found.copy(links = merge(found.links))
    }

    // ----- CSV -----

    /** One CSV file's rows, quotes and line breaks in cells kept. */
    fun csvRows(text: String): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val cell = StringBuilder()
        var quoted = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < text.length && text[i + 1] == '"') { cell.append('"'); i++ } else quoted = false
                } else cell.append(c)
            } else when (c) {
                '"' -> quoted = true
                ',' -> { row += cell.toString(); cell.clear() }
                '\r' -> {}
                '\n' -> { row += cell.toString(); cell.clear(); rows += row; row = mutableListOf() }
                else -> cell.append(c)
            }
            i++
        }
        if (cell.isNotEmpty() || row.isNotEmpty()) { row += cell.toString(); rows += row }
        return rows.filter { r -> r.any { it.isNotBlank() } }
    }

    private fun looksLikeCsv(text: String): Boolean {
        val first = text.lineSequence().firstOrNull()?.lowercase().orEmpty()
        return first.contains(',') && Regex("\\b(url|link|href)\\b").containsMatchIn(first)
    }

    private fun csv(text: String): Found? {
        val rows = csvRows(text)
        if (rows.size < 2) return null
        val head = rows.first().map { it.trim().lowercase() }
        fun col(vararg names: String) = names.firstNotNullOfOrNull { n -> head.indexOf(n).takeIf { it >= 0 } } ?: -1
        val url = col("url", "link", "href", "address")
        if (url < 0) return null
        val title = col("title", "name")
        val tags = col("tags", "document tags", "labels", "tag")
        val date = col("time_added", "timestamp", "saved date", "created", "saved_at", "savedat", "date added", "added", "date")
        val folder = col("folder")
        val status = col("status", "location", "state")
        val read = col("archived", "read", "is_archived")
        val from = when {
            "selection" in head && "folder" in head -> "Instapaper"
            "time_added" in head -> "Pocket"
            "document tags" in head || "location" in head && "reading progress" in head -> "Readwise"
            "excerpt" in head && "cover" in head -> "Raindrop"
            else -> "a list"
        }
        val links = rows.drop(1).mapNotNull { r ->
            fun at(i: Int) = if (i >= 0) r.getOrNull(i)?.trim().orEmpty() else ""
            // Readwise lists feed posts you never saved: they stay behind.
            if (from == "Readwise" && at(status).equals("feed", true)) return@mapNotNull null
            val folderName = at(folder)
            val done = isDone(at(status)) || isDone(folderName) || truthy(at(read))
            val extra = if (from == "Instapaper" && folderName.isNotBlank() && !isDone(folderName) &&
                folderName.lowercase() !in setOf("unread", "starred")) listOf(folderName) else emptyList()
            link(at(url), at(title), splitTags(at(tags)) + extra, date(at(date)), done)
        }
        return Found(links, from)
    }

    // ----- JSON (Omnivore, and other apps' lists) -----

    private fun json(text: String): Found? {
        val root = Json.parseToJsonElement(text)
        val items: List<JsonObject> = when (root) {
            is JsonArray -> root.filterIsInstance<JsonObject>()
            is JsonObject -> listOf("items", "links", "bookmarks", "articles", "list", "data").firstNotNullOfOrNull { k ->
                when (val v = root[k]) {
                    is JsonArray -> v.filterIsInstance<JsonObject>()
                    is JsonObject -> v.values.filterIsInstance<JsonObject>() // Pocket's API: "list": { id: item }
                    else -> null
                }
            } ?: emptyList()
            else -> emptyList()
        }
        if (items.isEmpty()) return null
        fun JsonObject.s(vararg keys: String) = keys.firstNotNullOfOrNull { k -> (this[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } }.orEmpty()
        val omnivore = items.any { it.containsKey("savedAt") && (it.containsKey("labels") || it.containsKey("slug")) }
        val links = items.mapNotNull { o ->
            val tags = listOf("labels", "tags").firstNotNullOfOrNull { k -> o[k] }?.let { tagsOf(it) }.orEmpty()
            val state = o.s("state", "status", "location")
            val progress = o.s("readingProgress", "readingProgressPercent").toDoubleOrNull() ?: 0.0
            val archived = (o["archived"] as? JsonPrimitive)?.booleanOrNull ?: (o["isArchived"] as? JsonPrimitive)?.booleanOrNull ?: false
            link(
                o.s("url", "originalUrl", "link", "href", "given_url", "resolved_url"),
                o.s("title", "resolved_title", "given_title", "name"),
                tags,
                date(o.s("savedAt", "time_added", "created", "createdAt", "addedAt", "date")),
                archived || isDone(state) || state == "1" || progress >= 99.0,
            )
        }
        return Found(links, if (omnivore) "Omnivore" else "a list")
    }

    private fun tagsOf(e: JsonElement): List<String> = when (e) {
        is JsonArray -> e.mapNotNull { t ->
            when (t) {
                is JsonPrimitive -> t.contentOrNull
                is JsonObject -> (t["name"] as? JsonPrimitive)?.contentOrNull ?: (t["tag"] as? JsonPrimitive)?.contentOrNull
                else -> null
            }
        }
        is JsonObject -> e.keys.toList() // Pocket's API: "tags": { "name": {...} }
        is JsonPrimitive -> splitTags(e.contentOrNull.orEmpty())
        else -> emptyList()
    }.map { it.trim() }.filter { it.isNotEmpty() }

    // ----- HTML (bookmarks files, Pocket's and Instapaper's old export) -----

    private fun html(text: String): Found {
        val doc = Jsoup.parse(text)
        val lower = text.take(2000).lowercase()
        val from = when {
            "pocket export" in lower -> "Pocket"
            "instapaper" in lower -> "Instapaper"
            "raindrop" in lower -> "Raindrop"
            "netscape-bookmark-file" in lower -> "your bookmarks"
            else -> "a list"
        }
        // Pocket and Instapaper put read pages under a heading like "Read Archive" or "Archive".
        var done = false
        val links = mutableListOf<Link>()
        for (el in doc.select("h1, h2, a[href]")) {
            if (el.tagName() == "h1" || el.tagName() == "h2") { done = isDone(el.text()) || el.text().trim().lowercase().startsWith("read"); continue }
            val tags = el.attr("tags").ifBlank { el.attr("TAGS") }
            val added = el.attr("time_added").ifBlank { el.attr("add_date") }
            link(el.attr("href"), el.text(), splitTags(tags), date(added), done)?.let { links += it }
        }
        return Found(links, from)
    }

    // ----- Any text with links in it -----

    private val urlPattern = Regex("https?://[^\\s<>\"'`\\]\\)]+", RegexOption.IGNORE_CASE)

    private fun plain(text: String): Found =
        Found(urlPattern.findAll(text).mapNotNull { link(it.value.trimEnd('.', ',', ';', ':', '!', '?')) }.toList(), "a list")

    // ----- Shared rules -----

    private fun link(url: String, title: String = "", tags: List<String> = emptyList(), addedAt: Long = 0L, done: Boolean = false): Link? {
        val u = url.trim()
        if (!u.startsWith("http://", true) && !u.startsWith("https://", true)) return null
        if (u.length > 2000 || u.any { it.isWhitespace() }) return null
        val t = title.trim().takeUnless { it == u }.orEmpty()
        return Link(u, t, tags.map { it.trim().removePrefix("#") }.filter { it.isNotEmpty() }.distinct(), addedAt, done)
    }

    /** One of each address. When the same page is in twice, its tags join and "read" wins. */
    private fun merge(links: List<Link>): List<Link> {
        val byUrl = LinkedHashMap<String, Link>()
        for (l in links) {
            val key = l.url.trimEnd('/').lowercase()
            val had = byUrl[key]
            byUrl[key] = if (had == null) l else had.copy(
                title = had.title.ifBlank { l.title },
                tags = (had.tags + l.tags).distinct(),
                addedAt = listOf(had.addedAt, l.addedAt).filter { it > 0 }.minOrNull() ?: 0L,
                done = had.done || l.done,
            )
        }
        return byUrl.values.toList()
    }

    private fun isDone(s: String): Boolean = s.trim().lowercase() in setOf("archive", "archived", "read", "read archive", "done", "finished")

    private fun truthy(s: String): Boolean = s.trim().lowercase() in setOf("true", "1", "yes", "y")

    /** "a|b", "a, b", "['a', 'b']" and "a;b" all give a and b. */
    fun splitTags(s: String): List<String> {
        val clean = s.trim().removePrefix("[").removeSuffix("]")
        if (clean.isBlank()) return emptyList()
        val sep = when { '|' in clean -> '|'; ',' in clean -> ','; ';' in clean -> ';'; else -> null }
        val parts = if (sep == null) listOf(clean) else clean.split(sep)
        return parts.map { it.trim().trim('\'', '"').trim() }.filter { it.isNotEmpty() }
    }

    /** Seconds or milliseconds since 1970, or a written date and time. 0 when it cannot be read. */
    fun date(s: String): Long {
        val t = s.trim()
        if (t.isEmpty()) return 0L
        t.toLongOrNull()?.let { n -> return if (n > 100_000_000_000L) n else n * 1000 }
        t.toDoubleOrNull()?.let { d -> return (d * 1000).toLong() }
        val iso = t.replace(' ', 'T')
        runCatching { return java.time.OffsetDateTime.parse(iso).toInstant().toEpochMilli() }
        runCatching { return java.time.Instant.parse(iso).toEpochMilli() }
        runCatching { return java.time.OffsetDateTime.parse(iso, java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss[.SSS]XX")).toInstant().toEpochMilli() }
        runCatching { return java.time.LocalDateTime.parse(iso).toInstant(java.time.ZoneOffset.UTC).toEpochMilli() }
        runCatching { return java.time.LocalDate.parse(t.take(10)).atStartOfDay().toInstant(java.time.ZoneOffset.UTC).toEpochMilli() }
        return 0L
    }
}
