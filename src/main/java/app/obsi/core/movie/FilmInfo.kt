package app.obsi.core.movie

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/** What a movie is: from TMDB, plus IMDb's parents guide. Kept on the [Movie], so it shows offline. */
@Serializable
data class FilmInfo(
    val tmdbId: Int,
    val imdbId: String = "",
    val title: String = "",
    val year: Int = 0,
    /** Minutes. */
    val runtime: Int = 0,
    val overview: String = "",
    /** TMDB image paths, like "/abc.jpg". */
    val poster: String = "",
    val backdrop: String = "",
    /** The US rating, like "PG-13". Empty when not known. */
    val cert: String = "",
    val genres: List<String> = emptyList(),
    /** IMDb's parents guide. Empty until read, or when IMDb has none. */
    val guide: List<GuideTopic> = emptyList(),
    /** When the guide was last asked for, so a failed read is tried again later and not on every open. */
    val guideAt: Long = 0L,
    /** The first billed actors, with their photos. */
    val cast: List<CastMember> = emptyList(),
    /** The trailer on YouTube: its video id, or "". */
    val trailer: String = "",
    /** True for a series: [tmdbId] is then a TV number. */
    val tv: Boolean = false,
    /** Who directed it (or created it, for a series). Filled from IMDb when there is no TMDB key. */
    val directors: List<String> = emptyList(),
    /** The same people as [directors], with their TMDB or IMDb ids when known, so a tap opens their page. */
    val directorPeople: List<CastMember> = emptyList(),
)

/** One actor: their name, who they play, a TMDB photo path (may be ""), and their TMDB or IMDb id when known. */
@Serializable
data class CastMember(val name: String, val character: String = "", val photo: String = "", val tmdbId: Int = 0, val imdbId: String = "") {
    val person: PersonRef get() = PersonRef(name, tmdbId, imdbId)
}

/** One topic of a parents guide, like "Violence & Gore", with how strong it is and what viewers wrote. */
@Serializable
data class GuideTopic(val title: String, val level: String = "", val notes: List<String> = emptyList()) {
    /** 0 none, 1 mild, 2 moderate, 3 severe, -1 not rated. */
    val rank: Int get() = ParentsGuide.rank(level)
    /** A short name that fits in a chip. */
    val short: String get() = ParentsGuide.short(title)
}

/**
 * IMDb's parents guide. IMDb has no public API for it, so this asks the endpoint IMDb's own site uses,
 * then reads the page the way a reader mode does. If both change, the guide is empty and the film page
 * says so with a link; nothing else breaks.
 */
object ParentsGuide {
    private val client by lazy { OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).build() }
    private const val QUERY =
        "query(\$id:ID!){title(id:\$id){parentsGuide{categories{category{id text} severity{text} guideItems(first:12){edges{node{text{plainText}}}}}}}}"

    /** The page on IMDb, for "See it on IMDb". */
    fun page(imdbId: String) = "https://www.imdb.com/title/$imdbId/parentalguide/"

    /** Reads the guide. Empty when IMDb has none or could not be read. */
    suspend fun fetch(imdbId: String, http: OkHttpClient = client): List<GuideTopic> = withContext(Dispatchers.IO) {
        if (!imdbId.startsWith("tt")) return@withContext emptyList()
        val viaData = runCatching {
            val body = buildJsonObject {
                put("query", QUERY)
                putJsonObject("variables") { put("id", imdbId) }
            }.toString().toRequestBody("application/json".toMediaType())
            val req = Request.Builder().url("https://api.graphql.imdb.com/").post(body)
                .header("Accept", "application/json").header("x-imdb-client-name", "imdb-web-next-localized").build()
            http.newCall(req).execute().use { r -> if (r.isSuccessful) parse(r.body?.string().orEmpty()) else emptyList() }
        }.getOrDefault(emptyList())
        if (viaData.isNotEmpty()) return@withContext viaData
        runCatching {
            val req = Request.Builder().url(page(imdbId)).header("Accept-Language", "en-US,en;q=0.9")
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126 Mobile Safari/537.36").build()
            http.newCall(req).execute().use { r -> if (r.isSuccessful) fromPage(r.body?.string().orEmpty()) else emptyList() }
        }.getOrDefault(emptyList())
    }

    /** The guide inside the page's embedded data. */
    fun fromPage(html: String): List<GuideTopic> {
        val m = Regex("""<script id="__NEXT_DATA__"[^>]*>(.*?)</script>""", RegexOption.DOT_MATCHES_ALL).find(html) ?: return emptyList()
        return parse(m.groupValues[1])
    }

    /** Finds guide topics anywhere in IMDb's JSON, the API answer or the page's data. */
    fun parse(json: String): List<GuideTopic> {
        val root = runCatching { Movies.json.parseToJsonElement(json) }.getOrNull() ?: return emptyList()
        val out = LinkedHashMap<String, GuideTopic>()
        fun text(e: JsonElement?): String = when (e) {
            is JsonPrimitive -> e.contentOrNull.orEmpty()
            is JsonObject -> text(e["plainText"] ?: e["text"] ?: e["value"])
            else -> ""
        }
        fun walk(e: JsonElement?, depth: Int) {
            if (e == null || depth > 16) return
            when (e) {
                is JsonArray -> e.forEach { walk(it, depth + 1) }
                is JsonObject -> {
                    val cat = e["category"] as? JsonObject
                    val title = cat?.let { text(it["text"] ?: it["id"]) }.orEmpty().trim()
                    val items = (e["guideItems"] ?: e["items"]) as? JsonObject
                    if (title.isNotBlank() && (items != null || e["severity"] != null)) {
                        val notes = (items?.get("edges") as? JsonArray).orEmpty().mapNotNull { edge ->
                            text(((edge as? JsonObject)?.get("node") as? JsonObject)?.get("text")).trim().takeIf { it.isNotBlank() }
                        }
                        val level = text((e["severity"] as? JsonObject)?.get("text") ?: e["severity"]).trim()
                        val nice = nice(title)
                        if (nice !in out && (notes.isNotEmpty() || level.isNotBlank())) out[nice] = GuideTopic(nice, cap(level), notes)
                        return
                    }
                    e.values.forEach { walk(it, depth + 1) }
                }
                else -> Unit
            }
        }
        walk(root, 0)
        return out.values.toList()
    }

    /** IMDb's ids, like "VIOLENCE_GORE", turned into words. */
    private fun nice(t: String): String = when (t.uppercase().replace(' ', '_')) {
        "NUDITY", "SEX_NUDITY" -> "Sex & Nudity"
        "VIOLENCE", "VIOLENCE_GORE" -> "Violence & Gore"
        "PROFANITY" -> "Profanity"
        "ALCOHOL", "ALCOHOL_DRUGS_SMOKING" -> "Alcohol, Drugs & Smoking"
        "FRIGHTENING", "FRIGHTENING_INTENSE_SCENES" -> "Frightening & Intense Scenes"
        else -> t
    }

    private fun cap(s: String) = s.lowercase().replaceFirstChar { it.uppercase() }

    /** The guide as note lines, "Violence: Severe", in IMDb's order. Topics not rated are left out. */
    fun frontmatter(guide: List<GuideTopic>): List<String> =
        guide.filter { it.rank >= 0 }.map { "${it.short}: ${it.level.trim().lowercase().replaceFirstChar { c -> c.uppercase() }}" }

    /** Note lines back into a guide: what [frontmatter] wrote, or Reel's own copy. */
    fun fromFrontmatter(lines: List<String>): List<GuideTopic> = lines.mapNotNull { l ->
        val (t, v) = l.split(':', limit = 2).map { it.trim() }.takeIf { it.size == 2 } ?: return@mapNotNull null
        GuideTopic(t, v).takeIf { it.rank >= 0 }
    }

    fun rank(level: String): Int = when (level.trim().lowercase()) {
        "none" -> 0; "mild" -> 1; "moderate" -> 2; "severe" -> 3; else -> -1
    }

    fun short(title: String): String {
        val t = title.lowercase()
        return when {
            "sex" in t || "nudity" in t -> "Sex"
            "violence" in t -> "Violence"
            "profan" in t || "language" in t -> "Language"
            "alcohol" in t || "drug" in t -> "Drugs"
            "frighten" in t || "intense" in t -> "Scary"
            else -> title.substringBefore(' ')
        }
    }

    /** What a US rating means, in one line. */
    fun certNote(cert: String): String = when (cert.uppercase()) {
        "G" -> "For all ages."
        "PG" -> "Some parts may not suit young children."
        "PG-13" -> "Some parts may not suit children under 13."
        "R" -> "Under 17 needs a parent. Strong language, violence or sex likely."
        "NC-17" -> "Adults only."
        "NR", "UNRATED" -> "Not rated."
        else -> ""
    }
}

/** A trailer's YouTube video id, from an id, a watch link, a youtu.be link or an embed link. Null when there is none. */
object Trailer {
    private val bare = Regex("^[A-Za-z0-9_-]{11}$")
    private val inLink = Regex("(?:[?&]v=|youtu\\.be/|/embed/|/shorts/)([A-Za-z0-9_-]{11})")

    fun id(s: String): String? {
        val t = s.trim()
        if (t.isEmpty()) return null
        if (bare.matches(t)) return t
        return inLink.find(t)?.groupValues?.get(1)
    }
}
