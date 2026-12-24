package app.obsi.core.export

import android.content.Context

/**
 * What you did last time in Save and share, so one tap does it again. Kept per app (each app has its own prefs):
 * - the quality you last picked for a kind of row ("720p" for MP4 clips): new rows of that kind start in it;
 * - the kind you last saved in each group ("mp4" in Clips): "All" in that group picks that kind first;
 * - the words you last put round a file name when renaming ("Lecture " before it, " notes" after it): the next
 *   Rename starts with them, so Use this name does the same again.
 */
object ExportPrefs {
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("obsi_export_prefs1", Context.MODE_PRIVATE)

    /** The quality last picked for rows ending in [ext], or null. */
    fun quality(c: Context, ext: String): String? = prefs(c).getString("q:$ext", null)

    fun setQuality(c: Context, ext: String, quality: String) = prefs(c).edit().putString("q:$ext", quality).apply()

    /** The file ending last saved in [group], or null. */
    fun lastKind(c: Context, group: String): String? = prefs(c).getString("k:$group", null)

    fun setLastKind(c: Context, group: String, ext: String) {
        if (group.isNotBlank() && ext.isNotBlank()) prefs(c).edit().putString("k:$group", ext).apply()
    }

    /** The name [current] would get from the last rename's added words, or null when there were none. */
    fun namedLikeLast(c: Context, current: String): String? {
        val p = prefs(c)
        val before = p.getString("n:before", "").orEmpty()
        val after = p.getString("n:after", "").orEmpty()
        if (before.isEmpty() && after.isEmpty()) return null
        if (current.startsWith(before) && current.endsWith(after)) return null
        return (before + current + after).take(120)
    }

    /**
     * Learns from a rename of [old] to [new]: the words put before and after the old name, when the old name is
     * still inside the new one. A wholly new name forgets the pattern.
     */
    fun learnName(c: Context, old: String, new: String) {
        val at = new.indexOf(old)
        val e = prefs(c).edit()
        if (old.isNotBlank() && at >= 0) e.putString("n:before", new.substring(0, at)).putString("n:after", new.substring(at + old.length))
        else e.remove("n:before").remove("n:after")
        e.apply()
    }
}
