package app.obsi.core.phone

import android.content.Context
import androidx.core.content.pm.ShortcutManagerCompat

/**
 * What the person actually opens, and when, kept small on the phone, so the app icon's long-press menu can offer
 * the right thing at the right hour: the book you read in the morning, Review at the hour you usually review.
 * Each use is also reported to the launcher ([ShortcutManagerCompat.reportShortcutUsed]), so launchers that learn
 * (and Android's own suggestions) rank the shortcut too.
 *
 * No AI and nothing in the background: a use is written when it happens, the ranking is [TimeOfDayRank].
 */
object ShortcutRank {
    /** The key of a Review use. */
    const val REVIEW = "review"
    private const val PREFS = "obsi-uses"
    private const val KEY = "uses"
    /** About two months of daily use: older habits count little anyway. */
    const val KEEP = 300
    /** The same thing opened again within this long is one sitting, not a second use. */
    const val SITTING_MS = 30 * 60_000L

    /** The key of an item's use: a video, article, book or lesson id. */
    fun item(id: String) = "item:$id"

    private val lock = Any()

    /** Every use kept, oldest first, as (key, when in ms). */
    fun uses(context: Context): List<Pair<String, Long>> = synchronized(lock) {
        decode(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "").orEmpty())
    }

    /**
     * Writes a use of [key] at [now] (unless it is the same sitting as the last one) and reports [shortcutId] to
     * the launcher when given. Safe from any thread.
     */
    fun use(context: Context, key: String, shortcutId: String? = null, now: Long = System.currentTimeMillis()) {
        val c = context.applicationContext
        synchronized(lock) {
            val p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val all = decode(p.getString(KEY, "").orEmpty())
            val next = add(all, key, now)
            if (next !== all) p.edit().putString(KEY, encode(next)).apply()
        }
        if (shortcutId != null) runCatching { ShortcutManagerCompat.reportShortcutUsed(c, shortcutId) }
    }

    // ---------- the rules, with no Android in them ----------

    /** [all] with a use of [key] at [now] added, the oldest dropped past [KEEP]. The same list when it is one sitting. */
    fun add(all: List<Pair<String, Long>>, key: String, now: Long): List<Pair<String, Long>> {
        if (key.isBlank() || key.contains('\n') || key.contains('\t')) return all
        val last = all.lastOrNull { it.first == key }
        if (last != null && now >= last.second && now - last.second < SITTING_MS) return all
        return (all + (key to now)).takeLast(KEEP)
    }

    /**
     * [candidates] (ids, newest first, as the app lists them) in the order to offer them at [now]: the ones
     * usually opened at this hour and weekday first, then the rest as they came. Never adds an id.
     */
    fun order(candidates: List<String>, uses: List<Pair<String, Long>>, now: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): List<String> {
        if (candidates.size < 2) return candidates
        val want = candidates.map { item(it) }.toSet()
        val ranked = TimeOfDayRank.rankAt(uses.filter { it.first in want }, now, limit = candidates.size, zone = zone)
            .map { it.removePrefix("item:") }
        return (ranked + candidates).distinct().filter { it in candidates }
    }

    fun encode(all: List<Pair<String, Long>>): String = all.joinToString("\n") { "${it.first}\t${it.second}" }

    fun decode(text: String): List<Pair<String, Long>> = text.lineSequence().mapNotNull { line ->
        val tab = line.lastIndexOf('\t')
        if (tab <= 0) null else line.substring(tab + 1).toLongOrNull()?.let { line.substring(0, tab) to it }
    }.toList()
}
