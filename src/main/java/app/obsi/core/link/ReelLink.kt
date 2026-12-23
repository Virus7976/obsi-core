package app.obsi.core.link

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * Links that open a film in Reel, the Obsidian plugin:
 * obsidian://reel?vault=<name>&tmdb=<id>&type=movie|tv&imdb=<tt…>&title=<t>&year=<y>&tab=quotes
 *
 * Every part is optional. Reel tries tmdb (with type) first, then imdb, then title (with year), so all that is
 * known is sent. Spaces are %20, never +: Obsidian reads a + as a plus.
 */
object ReelLink {
    /** Reel's quotes tab. */
    const val TAB_QUOTES = "quotes"

    fun build(
        vault: String = "",
        tmdbId: Int = 0,
        tv: Boolean = false,
        imdbId: String = "",
        title: String = "",
        year: Int = 0,
        tab: String = "",
    ): String {
        val parts = ArrayList<String>()
        if (vault.isNotBlank()) parts += "vault=" + encode(vault)
        if (tmdbId > 0) { parts += "tmdb=$tmdbId"; parts += "type=" + if (tv) "tv" else "movie" }
        val imdb = imdbId.trim()
        if (Regex("tt\\d+").matches(imdb)) parts += "imdb=$imdb"
        if (title.isNotBlank()) parts += "title=" + encode(title.trim())
        if (year in 1800..3000) parts += "year=$year"
        if (tab.isNotBlank()) parts += "tab=" + encode(tab)
        return "obsidian://reel" + if (parts.isEmpty()) "" else "?" + parts.joinToString("&")
    }

    /** Percent-encodes like android.net.Uri.encode: letters, digits and -_.~ stay, a space is %20. */
    fun encode(s: String): String {
        val out = StringBuilder()
        for (b in s.toByteArray(Charsets.UTF_8)) {
            val c = b.toInt() and 0xff
            val ch = c.toChar()
            if (ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '-' || ch == '_' || ch == '.' || ch == '~') out.append(ch)
            else out.append('%').append("0123456789ABCDEF"[c shr 4]).append("0123456789ABCDEF"[c and 15])
        }
        return out.toString()
    }

    /** Opens [link] in Obsidian. False when Obsidian is not on the phone. */
    fun open(context: Context, link: String): Boolean = try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: ActivityNotFoundException) {
        false
    }
}
