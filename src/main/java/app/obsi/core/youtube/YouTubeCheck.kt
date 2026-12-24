package app.obsi.core.youtube

import android.content.Context
import android.webkit.CookieManager
import app.obsi.core.data.Secrets
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * The pure parts of "Check with YouTube": telling YouTube's bot check apart from other refusals, building the
 * Cookie header, and what the saved state says. No Android here, so all of it is tested on the JVM.
 */
object BotCheck {
    /** YouTube's own words when it wants to check that the person is not a bot, lower case. */
    private val words = listOf(
        "not a bot", "not a robot", "unusual traffic", "automated queries",
        "potoken", "po token", "po_token", "recaptcha", "captcha",
    )

    /** True when [message] (YouTube's reason, or an extractor's error) is the bot check. */
    fun ofMessage(message: String?): Boolean {
        // Curly and straight apostrophes both appear ("you’re", "you're"); only the words matter.
        val m = message?.lowercase()?.replace('\u2019', '\'') ?: return false
        return words.any { m.contains(it) }
    }

    /**
     * True when a player answer's playabilityStatus is the bot check: LOGIN_REQUIRED, UNPLAYABLE or ERROR with a
     * bot reason. A plain LOGIN_REQUIRED with an age reason is not: that one needs a sign-in, not a check.
     */
    fun needsCheck(status: String?, reason: String?): Boolean {
        if (status == "OK") return false
        return ofMessage(reason)
    }

    /** True for hosts the YouTube cookies belong to. Never googlevideo, never Google's sign-in pages. */
    fun isYouTubeHost(host: String?): Boolean {
        val h = host?.lowercase()?.trimEnd('.') ?: return false
        return h == "youtube.com" || h.endsWith(".youtube.com")
    }

    /**
     * A clean Cookie header from CookieManager's "a=1; b=2" text: empty parts and nameless pairs dropped, each name
     * once (the first wins, as CookieManager lists the most specific path first). Null when nothing is left.
     */
    fun cookieHeader(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val seen = HashSet<String>()
        val parts = raw.split(';').mapNotNull { p ->
            val t = p.trim()
            val name = t.substringBefore('=', "").trim()
            if (name.isEmpty() || !seen.add(name)) null else t
        }
        return parts.joinToString("; ").ifEmpty { null }
    }

    /**
     * [existing] (a Cookie header a request already has, like CONSENT) with the saved cookies added. A name the
     * request already sets keeps its own value. Null when both are empty.
     */
    fun mergeCookies(existing: String?, saved: String?): String? {
        val mine = cookieHeader(existing)
        val add = cookieHeader(saved) ?: return mine
        if (mine == null) return add
        val names = mine.split(';').map { it.trim().substringBefore('=') }.toHashSet()
        val extra = add.split(';').map { it.trim() }.filter { it.substringBefore('=') !in names }
        return (listOf(mine) + extra).joinToString("; ")
    }

    /**
     * The text WebView.evaluateJavascript hands back for a string: JSON, so "\"Cgt…\"" or "null". The plain value,
     * or null when there is none.
     */
    fun jsString(result: String?): String? {
        val r = result?.trim() ?: return null
        if (r.isEmpty() || r == "null" || r == "undefined") return null
        val v = runCatching { (Json.parseToJsonElement(r) as? JsonPrimitive)?.contentOrNull }.getOrNull() ?: r
        return v.trim().takeIf { it.isNotEmpty() && it != "null" && it != "undefined" }
    }

    /** What the watch page's video is doing, from [WATCH_JS]: playing, ready, or not yet. */
    enum class Page { PLAYING, READY, WAITING }

    fun page(result: String?): Page = when (jsString(result)) {
        "playing" -> Page.PLAYING
        "ready" -> Page.READY
        else -> Page.WAITING
    }

    /** Asks the watch page whether its video plays. Answers "playing", "ready" or "no". */
    const val WATCH_JS =
        "(function(){var v=document.querySelector('video');if(!v||v.error)return 'no';" +
            "if(v.currentTime>0.5&&!v.paused)return 'playing';return v.readyState>=2?'ready':'no';})()"

    /** The page's visitor data, which YouTube ties its check to. Blank when the page has none. */
    const val VISITOR_JS =
        "(function(){try{return (window.ytcfg&&ytcfg.get&&ytcfg.get('VISITOR_DATA'))||'';}catch(e){return '';}})()"

    /** Stops the page's own player once the check is done, so the app's player is the one you hear. */
    const val PAUSE_JS = "(function(){var v=document.querySelector('video');if(v)v.pause();})()"

    /** The watch page for [videoId]. A phone's WebView gets YouTube's mobile site from it. */
    fun watchUrl(videoId: String): String = "https://www.youtube.com/watch?v=$videoId"

    /**
     * A player YouTube is asked as with the check's cookies. TV needs no proof-of-origin token, so it goes first;
     * the web player is the same one the check page used.
     */
    enum class Client(val clientName: String, val number: String, val version: String, val userAgent: String) {
        TV("TVHTML5", "7", "7.20250923.13.00", "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version"),
        WEB("WEB", "1", YouTubeAuth.WEB_VERSION, YouTubeAuth.WEB_UA),
    }

    private fun q(s: String): String = JsonPrimitive(s).toString()

    /** The player call for [client], with the check page's [visitorData] when known. */
    fun playerBody(client: Client, videoId: String, signatureTimestamp: Int?, visitorData: String?): String {
        val visitor = visitorData?.takeIf { it.isNotBlank() }?.let { ""","visitorData":${q(it)}""" }.orEmpty()
        val playback = signatureTimestamp?.let { ""","playbackContext":{"contentPlaybackContext":{"signatureTimestamp":$it,"html5Preference":"HTML5_PREF_WANTS"}}""" }.orEmpty()
        return """{"context":{"client":{"clientName":"${client.clientName}","clientVersion":"${client.version}","hl":"en","gl":"US"$visitor}},""" +
            """"videoId":${q(videoId)},"contentCheckOk":true,"racyCheckOk":true$playback}"""
    }

    /**
     * Headers for the player call with the check's [cookies]. A session in them signs the call like youtube.com
     * does (SAPISIDHASH); without one the cookies alone go.
     */
    fun headers(client: Client, cookies: String, visitorData: String?, nowSec: Long): Map<String, String> {
        val h = linkedMapOf(
            "Cookie" to cookies,
            "Origin" to YouTubeAuth.ORIGIN,
            "X-Origin" to YouTubeAuth.ORIGIN,
            "Referer" to "${YouTubeAuth.ORIGIN}/",
            "X-Youtube-Client-Name" to client.number,
            "X-Youtube-Client-Version" to client.version,
            "User-Agent" to client.userAgent,
            "Content-Type" to "application/json",
        )
        visitorData?.takeIf { it.isNotBlank() }?.let { h["X-Goog-Visitor-Id"] = it }
        YouTubeAuth.sapisid(cookies)?.let {
            h["Authorization"] = "SAPISIDHASH ${YouTubeAuth.sapisidHash(it, YouTubeAuth.ORIGIN, nowSec)}"
            h["X-Goog-AuthUser"] = "0"
        }
        return h
    }

    /** What Settings says about a saved check. */
    fun said(saved: Boolean): String = if (saved) "Checked" else "Not checked"
}

/**
 * YouTube's cookies from "Check with YouTube": the person opened the video on YouTube's own page inside the app
 * and passed YouTube's check (or signed in) there themselves. The app never types or solves anything; it only
 * keeps the cookies the page left, locked with the phone's key safe ([Secrets]) in app-private storage, and sends
 * them when it asks YouTube for a video again. Never logged, never in the vault or an export.
 */
class YouTubeCheck private constructor(context: Context) {
    data class State(val saved: Boolean = false, val at: Long = 0L) {
        val said: String get() = BotCheck.said(saved)
    }

    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(read())
    val state: StateFlow<State> = _state.asStateFlow()
    val saved: Boolean get() = _state.value.saved
    @Volatile private var cookieCache: String? = null

    private fun read() = State(saved = prefs.contains(K_COOKIES), at = prefs.getLong(K_AT, 0L))

    /** The saved Cookie header, or null. */
    fun cookies(): String? {
        if (!saved) return null
        cookieCache?.let { return it }
        return prefs.getString(K_COOKIES, null)?.let(Secrets::open)?.let(BotCheck::cookieHeader)?.also { cookieCache = it }
    }

    /** The page's visitor data, or null. */
    fun visitorData(): String? = prefs.getString(K_VISITOR, null)?.takeIf { it.isNotBlank() }

    /**
     * After the check page: keeps youtube.com's cookies and [visitorData]. A page where the person also signed in
     * signs the account in too. True when there was something to keep.
     */
    fun takeFromWebView(visitorData: String?): Boolean {
        val cm = CookieManager.getInstance()
        runCatching { cm.flush() }
        val c = BotCheck.cookieHeader(cm.getCookie(YouTubeAuth.ORIGIN) ?: cm.getCookie("https://m.youtube.com")) ?: return false
        cookieCache = c
        prefs.edit()
            .putString(K_COOKIES, Secrets.seal(c))
            .putString(K_VISITOR, visitorData.orEmpty())
            .putLong(K_AT, System.currentTimeMillis())
            .apply()
        _state.value = read()
        if (YouTubeAuth.hasSession(c)) runCatching { accountOf().takeFromWebView() }
        return true
    }

    /** Forgets the saved check. The page's own cookies go with the account's Sign out. */
    fun clear() {
        cookieCache = null
        prefs.edit().remove(K_COOKIES).remove(K_VISITOR).remove(K_AT).apply()
        _state.value = read()
    }

    private val appContext = context.applicationContext
    private fun accountOf() = YouTubeAccount.get(appContext)

    companion object {
        private const val PREFS = "youtube-check"
        private const val K_COOKIES = "cookies"
        private const val K_VISITOR = "visitorData"
        private const val K_AT = "at"

        @Volatile private var one: YouTubeCheck? = null

        fun get(context: Context): YouTubeCheck = one ?: synchronized(this) { one ?: YouTubeCheck(context).also { one = it } }
    }
}
