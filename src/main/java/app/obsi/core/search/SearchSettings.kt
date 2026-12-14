package app.obsi.core.search

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** How search finds highlights, the same choices as the Clips plugin. */
data class SearchConfig(
    /** Meaning search on the phone: a small model, no AI. */
    val meaning: Boolean = true,
    /** How close in meaning a highlight must be: "close", "some" or "loose". */
    val near: String = "some",
    /** Search deeper with AI reads "all" highlights (up to 2000) or the 60 "likely" ones. */
    val depth: String = "all",
    /** With no meaning model, AI gives other words for each search, to find more. */
    val aiWords: Boolean = true,
) {
    /** Measured in Clips on a real library: unrelated highlights score about 0.2. */
    val nearCut: Float get() = when (near) { "close" -> 0.5f; "loose" -> 0.33f; else -> 0.41f }
}

object SearchSettings {
    private val flow = MutableStateFlow<SearchConfig?>(null)
    val config: StateFlow<SearchConfig?> = flow.asStateFlow()

    private fun prefs(c: Context) = c.getSharedPreferences("obsi-search", Context.MODE_PRIVATE)

    fun get(c: Context): SearchConfig = flow.value ?: prefs(c).let { p ->
        SearchConfig(p.getBoolean("meaning", true), p.getString("near", "some") ?: "some", p.getString("depth", "all") ?: "all", p.getBoolean("aiWords", true))
    }.also { flow.value = it }

    fun update(c: Context, f: (SearchConfig) -> SearchConfig) {
        val old = get(c)
        val n = f(old)
        prefs(c).edit().putBoolean("meaning", n.meaning).putString("near", n.near).putString("depth", n.depth).putBoolean("aiWords", n.aiWords).apply()
        flow.value = n
        if (n.meaning != old.meaning) MeaningIndex.turned(c, n.meaning)
    }
}
