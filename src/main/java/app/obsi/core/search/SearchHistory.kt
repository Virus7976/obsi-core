package app.obsi.core.search

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Something opened from a search, kept so an empty search box can offer it again. [kind] and [ref] are the
 * app's own (a video id, a playlist id); [sec] is where in it, for a highlight or a line of a transcript.
 */
data class SearchOpen(
    val kind: String,
    val ref: String,
    val title: String,
    val subtitle: String = "",
    val sec: Double = 0.0,
    /** A second id when [ref] is not enough, like a highlight's own id. */
    val id: String = "",
    val at: Long = 0L,
) {
    /** Two opens of the same thing are one: the newer stays. */
    val key: String get() = "$kind|$ref|$id|${if (id.isEmpty()) sec.toLong().toString() else ""}"
}

/**
 * What you opened from search lately, newest first, on this phone only. Searches you typed are kept by each
 * app's settings (they sync); these are the things themselves, so a second visit is one tap.
 */
object SearchHistory {
    const val KEEP = 12
    /** How many of your last searches an empty search box shows. */
    const val SHOWN = 5
    private val flow = MutableStateFlow<List<SearchOpen>?>(null)
    val opens: StateFlow<List<SearchOpen>?> = flow.asStateFlow()

    private fun prefs(c: Context) = c.getSharedPreferences("obsi-search", Context.MODE_PRIVATE)

    fun load(c: Context): List<SearchOpen> = flow.value ?: read(prefs(c).getString("opens", null)).also { flow.value = it }

    fun opened(c: Context, o: SearchOpen) = save(c, add(load(c), o.copy(at = if (o.at > 0) o.at else System.currentTimeMillis())))

    fun forget(c: Context, o: SearchOpen) = save(c, load(c).filter { it.key != o.key })

    /** Puts one back where it was, for Undo. */
    fun restore(c: Context, o: SearchOpen, index: Int) {
        val now = load(c).filter { it.key != o.key }.toMutableList()
        now.add(index.coerceIn(0, now.size), o)
        save(c, now.take(KEEP))
    }

    fun clear(c: Context) = save(c, emptyList())

    private fun save(c: Context, list: List<SearchOpen>) {
        flow.value = list
        prefs(c).edit().putString("opens", write(list)).apply()
    }

    /** [o] first, any older copy of it gone, at most [KEEP]. */
    fun add(list: List<SearchOpen>, o: SearchOpen): List<SearchOpen> = (listOf(o) + list.filter { it.key != o.key }).take(KEEP)

    /**
     * The searches to keep when the search sheet closes with [q] still typed: kept like an opened one when it
     * [found] something, so a search you only read the results of comes back too. A search that found nothing
     * is not kept.
     */
    fun keepOnClose(list: List<String>, q: String, found: Boolean): List<String> = if (found) addSearch(list, q) else list

    /** Searches typed: [q] first, the same words in any case once, at most [keep]. Blank or one letter is not kept. */
    fun addSearch(list: List<String>, q: String, keep: Int = KEEP): List<String> {
        val t = q.trim().replace(Regex("\\s+"), " ")
        if (t.length < 2) return list
        return (listOf(t) + list.filter { !it.trim().equals(t, ignoreCase = true) && !t.startsWith(it.trim(), ignoreCase = true) }).take(keep)
    }

    private fun write(list: List<SearchOpen>): String = JSONArray().apply {
        list.forEach { o ->
            put(JSONObject().put("k", o.kind).put("r", o.ref).put("t", o.title).put("s", o.subtitle).put("sec", o.sec).put("id", o.id).put("at", o.at))
        }
    }.toString()

    private fun read(s: String?): List<SearchOpen> = runCatching {
        if (s.isNullOrBlank()) return@runCatching emptyList()
        val a = JSONArray(s)
        (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            SearchOpen(o.optString("k"), o.optString("r"), o.optString("t"), o.optString("s"), o.optDouble("sec", 0.0), o.optString("id"), o.optLong("at"))
        }.filter { it.kind.isNotEmpty() && it.title.isNotEmpty() }
    }.getOrDefault(emptyList())
}
