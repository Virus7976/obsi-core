package app.obsi.core.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URLEncoder

/**
 * Finds the word you mean while you type, even spelled wrong: your saved words first, then
 * Datamuse's spelling suggestions ("ephemral" finds "ephemeral"). Only what you typed is sent.
 */
object WordSearch {
    /** How close [typed] is to [word]. Lower is closer. Null: not close. */
    fun score(typed: String, word: String): Int? {
        val t = typed.trim().lowercase()
        val w = word.trim().lowercase()
        if (t.isEmpty() || w.isEmpty()) return null
        if (w == t) return 0
        if (w.startsWith(t)) return 1
        if (t.length >= 3 && w.contains(t)) return 2
        val room = if (t.length >= 8) 2 else 1
        if (t.length >= 3 && distance(t, w) <= room) return 3
        // Typed only the start, with a slip in it: "ephem" or "efem" for "ephemeral".
        if (t.length >= 4 && distance(t, w.take(t.length)) <= 1) return 4
        return null
    }

    /** Saved words close to [typed], closest first, then shortest. */
    fun local(typed: String, saved: List<String>, max: Int = 5): List<String> =
        saved.mapNotNull { w -> score(typed, w)?.let { w to it } }
            .sortedWith(compareBy({ it.second }, { it.first.length }, { it.first.lowercase() }))
            .map { it.first }.distinctBy { it.lowercase() }.take(max)

    /** One list: your words, then the dictionary's, no word twice. */
    fun merge(local: List<String>, remote: List<String>, max: Int = 8): List<String> =
        (local + remote).filter { it.isNotBlank() }.distinctBy { it.lowercase() }.take(max)

    /**
     * The word Search (the keyboard's Enter) opens: the dictionary's first guess, which is what you typed
     * when it is a real word and the fix when it is a slip. With no internet, your own closest word.
     */
    fun best(typed: String, local: List<String>, remote: List<String>): String {
        val t = Lookup.clean(typed)
        if (t.isBlank()) return ""
        local.firstOrNull { it.equals(t, true) }?.let { return it }
        return remote.firstOrNull() ?: local.firstOrNull() ?: t
    }

    private val cache = HashMap<String, List<String>>()

    /**
     * Datamuse's guesses for [typed]: first common words that sound like it and are spelled almost the
     * same ("recieve" gives "receive"), then words that start like it. Empty with no internet.
     */
    suspend fun suggest(typed: String): List<String> = withContext(Dispatchers.IO) {
        val t = Lookup.clean(typed).lowercase()
        if (t.length < 2) return@withContext emptyList()
        cache[t]?.let { return@withContext it }
        val q = URLEncoder.encode(t, "UTF-8")
        val sounds = if (t.length >= 4) Lookup.get("https://api.datamuse.com/words?sl=$q&max=10&md=f")?.let { parseSounds(it) } else emptyList()
        val starts = Lookup.get("https://api.datamuse.com/sug?s=$q&max=8")?.let { Lookup.parseSimilar(it) }
        if (sounds == null && starts == null) return@withContext emptyList()
        rankRemote(t, sounds.orEmpty(), starts.orEmpty()).also { cache[t] = it }
    }

    /**
     * Spelling fixes first (close and common), then the words that start like it. A real word you typed stays
     * first: "posterity" is not changed to the more common "prosperity". It is a misspelling only when the fix
     * is used far more (50 times or more), as "receive" is next to "recieve".
     */
    fun rankRemote(typed: String, sounds: List<Pair<String, Double>>, starts: List<String>): List<String> {
        val room = if (typed.length >= 8) 3 else 2
        val close = sounds.filter { (w, f) -> f >= 0.1 && distance(typed, w.lowercase()) <= room }.sortedByDescending { it.second }
        val mine = sounds.firstOrNull { it.first.equals(typed, true) }?.second ?: 0.0
        val top = close.firstOrNull { !it.first.equals(typed, true) }?.second ?: 0.0
        val real = mine > 0 && mine * 50 >= top
        val fixes = (if (real) listOf(sounds.first { it.first.equals(typed, true) }.first) else emptyList()) + close.map { it.first }
        return (fixes + starts).distinctBy { it.lowercase() }.take(8)
    }

    /** Datamuse words with how common they are (uses per million words). */
    fun parseSounds(text: String): List<Pair<String, Double>> = runCatching {
        kotlinx.serialization.json.Json.parseToJsonElement(text).let { it as kotlinx.serialization.json.JsonArray }.mapNotNull { e ->
            val o = e as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
            val w = (o["word"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.trim().orEmpty()
            val f = (o["tags"] as? kotlinx.serialization.json.JsonArray)?.firstNotNullOfOrNull { t ->
                (t as? kotlinx.serialization.json.JsonPrimitive)?.content?.takeIf { it.startsWith("f:") }?.drop(2)?.toDoubleOrNull()
            } ?: 0.0
            if (w.isBlank() || ' ' in w) null else w to f
        }
    }.getOrDefault(emptyList())

    /** The fewest letters to add, drop or change to turn [a] into [b]. Two swapped letters count as one. */
    fun distance(a: String, b: String): Int {
        val d = Array(a.length + 1) { IntArray(b.length + 1) }
        for (i in 0..a.length) d[i][0] = i
        for (j in 0..b.length) d[0][j] = j
        for (i in 1..a.length) for (j in 1..b.length) {
            val cost = if (a[i - 1] == b[j - 1]) 0 else 1
            d[i][j] = minOf(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + cost)
            if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) d[i][j] = minOf(d[i][j], d[i - 2][j - 2] + 1)
        }
        return d[a.length][b.length]
    }
}
