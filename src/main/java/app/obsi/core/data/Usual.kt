package app.obsi.core.data

import android.content.Context

/**
 * What you picked last time, so the next time starts there: the list you added to last, the folder you moved to
 * last, the speed you use for one channel or podcast, the sleep timer you set last. Each app keeps its own (the
 * prefs are per app). A guess is only a starting point: it is always one tap to change, and an Undo follows a
 * one-tap action that used it.
 */
object Usual {
    /** The playlist or list an item was last added to (its id). */
    const val LIST = "list"
    /** The folder an item was last moved to (its path). */
    const val FOLDER = "folder"
    /** The last sleep timer set: its minutes, or the player's "end of this one" value. */
    const val SLEEP = "sleep"

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("obsi_usual1", Context.MODE_PRIVATE)

    fun get(c: Context, key: String): String? = prefs(c).getString(key, null)?.takeIf { it.isNotEmpty() }

    fun set(c: Context, key: String, value: String) { prefs(c).edit().putString(key, value).apply() }

    fun forget(c: Context, key: String) { prefs(c).edit().remove(key).apply() }

    /** How many times [value] was picked for [key]: the most-used list wins when the last one is gone. */
    fun count(c: Context, key: String, value: String): Int = prefs(c).getInt("n:$key:$value", 0)

    /** Remembers [value] as the last pick for [key], and counts it. */
    fun used(c: Context, key: String, value: String) {
        if (value.isEmpty()) return
        val p = prefs(c)
        p.edit().putString(key, value).putInt("n:$key:$value", p.getInt("n:$key:$value", 0) + 1).apply()
    }

    /**
     * The best guess for [key] among [choices]: the last pick when it is still there, else the one picked most,
     * else the only one there is. Null when there are several and none was ever picked.
     */
    fun guess(c: Context, key: String, choices: List<String>): String? {
        if (choices.isEmpty()) return null
        forgetGone(c, key, choices)
        return pick(get(c, key), choices.associateWith { count(c, key, it) }, choices)
    }

    /**
     * [guess] without the prefs: [last] when it is among [choices], else the one with the most [counts], else the
     * only choice. With one choice there is nothing to ask, so a menu can offer it in one tap.
     */
    fun pick(last: String?, counts: Map<String, Int>, choices: List<String>): String? {
        if (choices.isEmpty()) return null
        last?.takeIf { it in choices }?.let { return it }
        choices.map { it to (counts[it] ?: 0) }.filter { it.second > 0 }.maxByOrNull { it.second }?.let { return it.first }
        return choices.distinct().singleOrNull()
    }

    /** Drops the counts of picks no longer among [choices] (a deleted list), once there are a few, so the prefs do not grow for ever. */
    private fun forgetGone(c: Context, key: String, choices: List<String>) {
        val p = prefs(c)
        val prefix = "n:$key:"
        val have = choices.toHashSet()
        val gone = p.all.keys.filter { it.startsWith(prefix) && it.removePrefix(prefix) !in have }
        if (gone.size < 20) return
        val e = p.edit()
        gone.forEach { e.remove(it) }
        e.apply()
    }

    /** The speed last used for [who] (a channel, a podcast, a course), or null. */
    fun speed(c: Context, who: String): Float? =
        if (who.isBlank()) null else prefs(c).getFloat("speed:" + who.lowercase(), 0f).takeIf { it > 0f }

    fun setSpeed(c: Context, who: String, speed: Float) {
        // 1x is kept too: it tells the next video of [who] to go back to normal speed.
        if (who.isBlank() || speed <= 0f) return
        prefs(c).edit().putFloat("speed:" + who.lowercase(), speed).apply()
    }
}
