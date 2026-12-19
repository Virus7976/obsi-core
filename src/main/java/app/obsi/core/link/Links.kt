package app.obsi.core.link

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import app.obsi.core.Brand
import app.obsi.core.ObsiApp

/**
 * Sends a shared link to the app that reads it. A YouTube link goes to ObsiTube, a video file to
 * ObsiLearn, any other web page to ObsiRead. So it does not matter which app you pick in the
 * share menu.
 */
object Links {
    /** Put on a link that one Obsi app hands to another, so it is never sent back. */
    const val EXTRA_FROM = "app.obsi.FROM"

    /** Opens one saved thing in a sibling app: its id, and a place in it (seconds, word or verse). */
    const val EXTRA_OPEN_ID = "app.obsi.OPEN_ID"
    const val EXTRA_OPEN_AT = "app.obsi.OPEN_AT"

    private val youTubeHosts = setOf("youtube.com", "m.youtube.com", "music.youtube.com", "youtu.be", "youtube-nocookie.com")

    private val videoFile = Regex("""\.(mp4|m4v|mkv|webm|mov|m3u8|mpd|mp3|m4a)$""")

    private val url = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)

    /** The first link in a shared text, or null. */
    fun firstLink(text: String): String? = url.find(text)?.value?.trimEnd('.', ',', ')', ']', '!', '?')

    /** Which app reads [text]. Null when it has no link: the app that got it keeps it. */
    fun target(text: String): ObsiApp? {
        val link = firstLink(text) ?: return null
        val host = runCatching { Uri.parse(link).host.orEmpty() }.getOrDefault("").lowercase().removePrefix("www.")
        if (host.isBlank()) return null
        // A link straight to a video file is a lesson.
        val path = runCatching { Uri.parse(link).path.orEmpty() }.getOrDefault("").lowercase()
        if (videoFile.containsMatchIn(path)) return ObsiApp.Learn
        return when {
            youTubeHosts.any { host == it || host.endsWith(".$it") } -> ObsiApp.Tube
            else -> ObsiApp.Read
        }
    }

    /**
     * Call this with every shared or opened text. Returns true when the text went to another app,
     * and this app should do nothing more with it.
     */
    fun route(context: Context, intent: Intent?, text: String?): Boolean {
        if (text.isNullOrBlank()) return false
        // A link one Obsi app sent here stays here, even if it looks like it belongs elsewhere.
        if (intent?.getStringExtra(EXTRA_FROM) != null) return false
        val to = target(text) ?: return false
        if (to == Brand.app) return false
        // Handed on only to an app that is on the phone. Otherwise the app that got it keeps it (and says
        // plainly when it cannot use it), instead of sending you to a download page.
        if (!to.installed(context)) return false
        handOff(context, to, text)
        return true
    }

    /** Gives [text] to [to]. When that app is not on the phone, opens the page to get it. */
    fun handOff(context: Context, to: ObsiApp, text: String) {
        val send = Intent(Intent.ACTION_SEND)
            .setPackage(to.pkg)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, text)
            .putExtra(EXTRA_FROM, Brand.app.pkg)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(send)
            Toast.makeText(context, "Opened in ${to.title}.", Toast.LENGTH_SHORT).show()
        } catch (e: ActivityNotFoundException) {
            getApp(context, to, "This is a ${to.noun}. Get ${to.title} to open it.")
        }
    }

    /** Opens a sibling app, or the page to get it. */
    fun launch(context: Context, to: ObsiApp) {
        val open = context.packageManager.getLaunchIntentForPackage(to.pkg)
        if (open == null) { getApp(context, to, "Get ${to.title} from its download page."); return }
        context.startActivity(open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Opens one saved thing in a sibling app. */
    fun openIn(context: Context, to: ObsiApp, id: String, at: String = "") {
        val open = context.packageManager.getLaunchIntentForPackage(to.pkg)
        if (open == null) { getApp(context, to, "Get ${to.title} to open this."); return }
        context.startActivity(
            open.putExtra(EXTRA_OPEN_ID, id).putExtra(EXTRA_OPEN_AT, at).putExtra(EXTRA_FROM, Brand.app.pkg)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        )
    }

    // ---------- Links in a note that open one thing in an Obsi app, at its place ----------

    const val TUBE = "obsitube"
    const val READ = "obsiread"
    const val LEARN = "obsilearn"

    /** The furthest place a link may ask for: about 115 days in seconds, or ten million words. */
    const val MAX_AT = 10_000_000.0

    /** What a note link points at. */
    enum class Kind { Video, Movie, Item }

    /** A note link, read. [at] is seconds (a word in ObsiRead), or -1 for "where you left off". */
    data class OpenLink(val scheme: String, val kind: Kind, val id: String, val at: Double)

    /** ObsiTube: a YouTube video at a second. obsitube://watch?v=<id>&t=<sec> */
    fun watchLink(videoId: String, sec: Double = -1.0): String = "$TUBE://watch?v=${enc(videoId)}" + atPart("&", "t", sec)

    /** ObsiTube: a film or episode page in Movies. obsitube://movie/<id>?t=<sec> */
    fun movieLink(movieId: String, sec: Double = -1.0): String = "$TUBE://movie/${enc(movieId)}" + atPart("?", "t", sec)

    /** ObsiRead: a book, file, picture or saved page at a word. obsiread://open?id=<id>&w=<word> */
    fun readLink(itemId: String, word: Double = -1.0): String = "$READ://open?id=${enc(itemId)}" + atPart("&", "w", word)

    /** ObsiLearn: a lesson or file at a second. obsilearn://open?id=<id>&t=<sec> */
    fun learnLink(itemId: String, sec: Double = -1.0): String = "$LEARN://open?id=${enc(itemId)}" + atPart("&", "t", sec)

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private fun atPart(sep: String, key: String, at: Double): String =
        if (at.isNaN() || at < 0) "" else "$sep$key=${clampAt(at).toLong()}"

    private fun clampAt(at: Double) = at.coerceIn(0.0, MAX_AT)

    private val videoId = Regex("[A-Za-z0-9_-]{1,64}")

    /** An id from a link: not blank, not huge, no control characters. */
    private fun cleanId(s: String?): String? {
        val t = s?.trim() ?: return null
        if (t.isEmpty() || t.length > 512 || t.any { it.isISOControl() }) return null
        return t
    }

    private fun dec(s: String): String? = runCatching { java.net.URLDecoder.decode(s, "UTF-8") }.getOrNull()

    /**
     * Reads a note link (obsitube://, obsiread://, obsilearn://). Null for anything else or a link with no
     * usable id. Also reads ObsiLearn's older obsilearn://lesson/<id>?t= and obsilearn://file/<id>?t=.
     */
    fun parseOpen(link: String?): OpenLink? {
        val m = Regex("""^([A-Za-z][A-Za-z0-9+.-]*)://([^?#]*)(?:\?([^#]*))?""").find(link?.trim() ?: return null) ?: return null
        val scheme = m.groupValues[1].lowercase()
        if (scheme != TUBE && scheme != READ && scheme != LEARN) return null
        val segs = m.groupValues[2].split('/').filter { it.isNotEmpty() }.map { dec(it) ?: return null }
        val q = HashMap<String, String>()
        for (pair in m.groupValues[3].split('&')) {
            if (pair.isEmpty()) continue
            val k = dec(pair.substringBefore('=')) ?: continue
            val v = dec(pair.substringAfter('=', "")) ?: continue
            q.putIfAbsent(k, v)
        }
        val first = segs.firstOrNull()?.lowercase()
        return when (scheme) {
            TUBE -> when (first) {
                "watch" -> q["v"]?.trim()?.takeIf { videoId.matches(it) }?.let { OpenLink(scheme, Kind.Video, it, parseAt(q["t"])) }
                "movie" -> cleanId(segs.getOrNull(1) ?: q["id"])?.let { OpenLink(scheme, Kind.Movie, it, parseAt(q["t"])) }
                else -> null
            }
            READ -> if (first == "open") cleanId(q["id"])?.let { OpenLink(scheme, Kind.Item, it, parseAt(q["w"] ?: q["t"])) } else null
            else -> when (first) {
                "open" -> cleanId(q["id"])
                "lesson", "file" -> cleanId(segs.getOrNull(1))
                else -> null
            }?.let { OpenLink(scheme, Kind.Item, it, parseAt(q["t"])) }
        }
    }

    /**
     * A place in a link: "90", "90.5", "90s", "1h2m3s", "2m", "1:02:03". Clamped to 0..[MAX_AT].
     * -1 when it is missing or not a place.
     */
    fun parseAt(s: String?): Double {
        val t = s?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return -1.0
        val v: Double? = when {
            Regex("""-?\d+(\.\d+)?s?""").matches(t) -> t.removeSuffix("s").toDoubleOrNull()
            Regex("""(\d+h)?(\d+m)?(\d+s)?""").matches(t) -> {
                val g = Regex("""(?:(\d+)h)?(?:(\d+)m)?(?:(\d+)s)?""").matchEntire(t)!!.groupValues
                g[1].toLongOrZero() * 3600.0 + g[2].toLongOrZero() * 60.0 + g[3].toLongOrZero()
            }
            Regex("""\d{1,9}(:\d{1,2}){1,2}""").matches(t) -> t.split(':').fold(0.0) { a, b -> a * 60 + b.toDouble() }
            else -> null
        }
        if (v == null || v.isNaN() || v.isInfinite()) return -1.0
        return clampAt(v)
    }

    private fun String.toLongOrZero() = toLongOrNull() ?: 0L

    /** The start second of a YouTube link (t=, start= or #t=), or -1 when it has none. */
    fun youTubeStart(link: String?): Double {
        val m = Regex("""[?&#](?:t|start|time_continue)=([0-9hms:.]+)""", RegexOption.IGNORE_CASE).find(link ?: return -1.0) ?: return -1.0
        return parseAt(m.groupValues[1])
    }

    private fun getApp(context: Context, to: ObsiApp, message: String) {
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(to.downloadPage)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
