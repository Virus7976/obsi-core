package app.obsi.core.movie

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * Lists of films and series from IMDb, with no key: what is popular, the best rated, a genre, a decade,
 * and "more like this". Discover uses them when there is no TMDB key, so it works for everyone.
 *
 * A film from here has no TMDB number. Its [Tmdb.Film.id] is 0 and [Tmdb.Film.imdb] holds its IMDb id;
 * its poster is a full web address. Each answer also carries the IMDb ratings, so cards show them at once.
 */
object ImdbLists {
    /** One page, and the cursor for the next ("" when there is no next). */
    data class Page(val films: List<Tmdb.Film>, val next: String)

    private val client by lazy { OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).build() }
    private const val FIELDS = "id titleText{text} titleType{id} releaseYear{year} primaryImage{url} ratingsSummary{aggregateRating voteCount}"

    /** What to ask for: IMDb's search constraints and order. Kept as plain values so a row can be described in a test. */
    data class Query(
        val genre: String = "",
        val series: Boolean = false,
        val from: String = "",
        val to: String = "",
        val minRating: Double = 0.0,
        val minVotes: Int = 0,
        val maxVotes: Int = 0,
        /** POPULARITY, USER_RATING, USER_RATING_COUNT or RELEASE_DATE. */
        val sort: String = "POPULARITY",
        /** For more like this: an IMDb id. Then the rest is not used. */
        val like: String = "",
        /** Only titles these people ("nm…") were in or made. */
        val names: List<String> = emptyList(),
    )

    /** The GraphQL for [q] after [cursor]. */
    fun graphql(q: Query, cursor: String = "", first: Int = 24): String {
        if (q.like.isNotBlank()) return "{title(id:\"${q.like}\"){moreLikeThisTitles(first:24){edges{node{$FIELDS}}}}}"
        val c = buildList {
            if (q.genre.isNotBlank()) add("genreConstraint:{allGenreIds:[\"${q.genre}\"]}")
            val nm = q.names.filter { it.startsWith("nm") }.map { it.replace("\"", "") }
            if (nm.isNotEmpty()) add("creditedNameConstraint:{anyNameIds:[" + nm.joinToString(",") { "\"$it\"" } + "]}")
            add("titleTypeConstraint:{anyTitleTypeIds:[${if (q.series) "\"tvSeries\",\"tvMiniSeries\"" else "\"movie\""}]}")
            if (q.from.isNotBlank() || q.to.isNotBlank()) add(
                "releaseDateConstraint:{releaseDateRange:{" + listOfNotNull(
                    q.from.ifBlank { null }?.let { "start:\"$it\"" }, q.to.ifBlank { null }?.let { "end:\"$it\"" },
                ).joinToString(",") + "}}",
            )
            val votes = listOfNotNull(q.minVotes.takeIf { it > 0 }?.let { "min:$it" }, q.maxVotes.takeIf { it > 0 }?.let { "max:$it" })
            val rating = q.minRating.takeIf { it > 0 }?.let { "aggregateRatingRange:{min:$it}" }
            if (rating != null || votes.isNotEmpty()) add(
                "userRatingsConstraint:{" + listOfNotNull(rating, votes.takeIf { it.isNotEmpty() }?.let { "ratingsCountRange:{${it.joinToString(",")}}" }).joinToString(",") + "}",
            )
        }.joinToString(",")
        val order = if (q.sort == "POPULARITY") "ASC" else "DESC"
        val after = if (cursor.isNotBlank()) ",after:\"${cursor.replace("\"", "")}\"" else ""
        return "{advancedTitleSearch(first:$first$after,constraints:{$c},sort:{sortBy:${q.sort},sortOrder:$order})" +
            "{pageInfo{endCursor hasNextPage} edges{node{title{$FIELDS}}}}}"
    }

    suspend fun page(q: Query, cursor: String = "", http: OkHttpClient = client): Page = withContext(Dispatchers.IO) {
        val body = buildJsonObject { put("query", graphql(q, cursor)) }.toString().toRequestBody("application/json".toMediaType())
        val req = Request.Builder().url("https://api.graphql.imdb.com/").post(body)
            .header("Accept", "application/json").header("x-imdb-client-name", "imdb-web-next-localized").build()
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw java.io.IOException("IMDb said ${r.code}")
            val (p, ratings) = parse(r.body?.string().orEmpty())
            if (ratings.isNotEmpty()) ratings.forEach { (id, rt) -> ImdbRatings.seed(id, rt.score, rt.votes, fresh = true) }
            p
        }
    }

    /** IMDb's answer: the films, the next cursor, and their ratings. */
    fun parse(json: String, now: Long = System.currentTimeMillis()): Pair<Page, Map<String, ImdbRatings.Rating>> {
        val root = runCatching { Movies.json.parseToJsonElement(json) }.getOrNull() as? JsonObject
        val data = root?.get("data") as? JsonObject ?: return Page(emptyList(), "") to emptyMap()
        val films = ArrayList<Tmdb.Film>()
        val ratings = HashMap<String, ImdbRatings.Rating>()
        var next = ""
        fun s(o: JsonObject?, k: String) = (o?.get(k) as? JsonPrimitive)?.contentOrNull
        fun node(t: JsonObject) {
            val id = s(t, "id")?.takeIf { it.startsWith("tt") } ?: return
            val title = s(t["titleText"] as? JsonObject, "text")?.takeIf { it.isNotBlank() } ?: return
            val kind = s(t["titleType"] as? JsonObject, "id").orEmpty()
            val year = ((t["releaseYear"] as? JsonObject)?.get("year") as? JsonPrimitive)?.intOrNull ?: 0
            val poster = smaller(s(t["primaryImage"] as? JsonObject, "url").orEmpty())
            val tv = kind == "tvSeries" || kind == "tvMiniSeries"
            if (kind.isNotBlank() && kind !in setOf("movie", "tvMovie", "tvSeries", "tvMiniSeries")) return
            films += Tmdb.Film(0, title, year, poster = poster, tv = tv, imdb = id)
            val rs = t["ratingsSummary"] as? JsonObject
            val score = (rs?.get("aggregateRating") as? JsonPrimitive)?.doubleOrNull
            if (score != null && score > 0) ratings[id] = ImdbRatings.Rating(score, (rs["voteCount"] as? JsonPrimitive)?.intOrNull ?: 0, now)
        }
        fun edges(e: JsonElement?) = (e as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.get("node") as? JsonObject }
        (data["advancedTitleSearch"] as? JsonObject)?.let { a ->
            edges(a["edges"]).forEach { n -> (n["title"] as? JsonObject)?.let(::node) }
            val info = a["pageInfo"] as? JsonObject
            if ((info?.get("hasNextPage") as? JsonPrimitive)?.contentOrNull == "true") next = s(info, "endCursor").orEmpty()
        }
        ((data["title"] as? JsonObject)?.get("moreLikeThisTitles") as? JsonObject)?.let { m -> edges(m["edges"]).forEach(::node) }
        return Page(films, next) to ratings
    }

    /** IMDb's posters are huge; this asks for one about 300 pixels wide. */
    fun smaller(url: String): String =
        if (url.contains("._V1_")) url.substringBefore("._V1_") + "._V1_QL75_UX300_.jpg" else url

    /** A film's page on IMDb, for phones with no TMDB key: story, length, genres, rating, director and cast. */
    fun detailsQuery(imdbId: String) =
        "{title(id:\"$imdbId\"){id titleText{text} titleType{id} releaseYear{year} primaryImage{url} runtime{seconds} " +
            "plot{plotText{plainText}} genres{genres{text}} certificate{rating} ratingsSummary{aggregateRating voteCount} " +
            "directors: credits(first:2,filter:{categories:[\"director\"]}){edges{node{name{id nameText{text}}}}} " +
            "cast: credits(first:10,filter:{categories:[\"actor\",\"actress\"]}){edges{node{name{id nameText{text} primaryImage{url}} ... on Cast{characters{name}}}}}}}"

    suspend fun details(imdbId: String, http: OkHttpClient = client): FilmInfo? = withContext(Dispatchers.IO) {
        if (!imdbId.startsWith("tt")) return@withContext null
        val body = buildJsonObject { put("query", detailsQuery(imdbId)) }.toString().toRequestBody("application/json".toMediaType())
        val req = Request.Builder().url("https://api.graphql.imdb.com/").post(body)
            .header("Accept", "application/json").header("x-imdb-client-name", "imdb-web-next-localized").build()
        runCatching { http.newCall(req).execute().use { r -> if (r.isSuccessful) parseDetails(r.body?.string().orEmpty()) else null } }.getOrNull()
    }

    fun parseDetails(json: String): FilmInfo? {
        val root = runCatching { Movies.json.parseToJsonElement(json) }.getOrNull() as? JsonObject
        val t = (root?.get("data") as? JsonObject)?.get("title") as? JsonObject ?: return null
        fun s(o: JsonObject?, k: String) = (o?.get(k) as? JsonPrimitive)?.contentOrNull
        val id = s(t, "id") ?: return null
        val kind = s(t["titleType"] as? JsonObject, "id").orEmpty()
        fun names(k: String) = ((t[k] as? JsonObject)?.get("edges") as? JsonArray).orEmpty().mapNotNull { e ->
            (((e as? JsonObject)?.get("node") as? JsonObject))
        }
        val cast = names("cast").mapNotNull { n ->
            val nm = n["name"] as? JsonObject
            val name = s(nm?.get("nameText") as? JsonObject, "text")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val role = ((n["characters"] as? JsonArray)?.firstOrNull() as? JsonObject)?.let { s(it, "name") }.orEmpty()
            CastMember(name, role, smaller(s(nm?.get("primaryImage") as? JsonObject, "url").orEmpty()).replace("UX300", "UX185"),
                imdbId = s(nm, "id")?.takeIf { it.startsWith("nm") }.orEmpty())
        }
        val directorPeople = names("directors").mapNotNull { n ->
            val nm = n["name"] as? JsonObject
            s(nm?.get("nameText") as? JsonObject, "text")?.takeIf { it.isNotBlank() }
                ?.let { CastMember(it, "Director", imdbId = s(nm, "id")?.takeIf { id -> id.startsWith("nm") }.orEmpty()) }
        }
        val directors = directorPeople.map { it.name }
        val rs = t["ratingsSummary"] as? JsonObject
        (rs?.get("aggregateRating") as? JsonPrimitive)?.doubleOrNull?.let { ImdbRatings.seed(id, it, (rs["voteCount"] as? JsonPrimitive)?.intOrNull ?: 0, fresh = true) }
        return FilmInfo(
            tmdbId = 0, imdbId = id, title = s(t["titleText"] as? JsonObject, "text").orEmpty(),
            year = ((t["releaseYear"] as? JsonObject)?.get("year") as? JsonPrimitive)?.intOrNull ?: 0,
            runtime = ((((t["runtime"] as? JsonObject)?.get("seconds") as? JsonPrimitive)?.intOrNull ?: 0) / 60),
            overview = s((t["plot"] as? JsonObject)?.get("plotText") as? JsonObject, "plainText").orEmpty(),
            poster = smaller(s(t["primaryImage"] as? JsonObject, "url").orEmpty()),
            cert = s(t["certificate"] as? JsonObject, "rating").orEmpty(),
            genres = (((t["genres"] as? JsonObject)?.get("genres")) as? JsonArray).orEmpty().mapNotNull { s(it as? JsonObject, "text") },
            cast = cast, directors = directors, directorPeople = directorPeople, tv = kind == "tvSeries" || kind == "tvMiniSeries",
        )
    }
}
