package app.obsi.core.youtube

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.Locale

/** How a signed-in person rated a video on YouTube. [path] is the InnerTube call that sets it. */
enum class Rating(val path: String, val word: String) {
    LIKE("like/like", "LIKE"),
    DISLIKE("like/dislike", "DISLIKE"),
    NONE("like/removelike", "INDIFFERENT");

    companion object {
        /** YouTube's own word ("LIKE", "DISLIKE", "INDIFFERENT"), or null for anything else. */
        fun of(word: String?): Rating? = entries.firstOrNull { it.word == word }
    }
}

/**
 * Talking to YouTube as the signed-in person, the way youtube.com itself does: the session cookies, and an
 * Authorization header made from the SAPISID cookie. Plain functions only, so all of it is tested on the JVM.
 * The app never sees a password: the cookies come from YouTube's own sign-in page (see [YouTubeAccount]).
 */
object YouTubeAuth {
    const val ORIGIN = "https://www.youtube.com"
    const val API = "https://www.youtube.com/youtubei/v1/"
    const val WEB_VERSION = "2.20251210.01.00"
    const val WEB_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    /** "LL": the Liked videos list of the signed-in person. Browsed with a "VL" in front. */
    const val LIKED_BROWSE_ID = "VLLL"

    fun sha1Hex(text: String): String =
        MessageDigest.getInstance("SHA-1").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(Locale.ROOT, it) }

    /** `<seconds>_<sha1("<seconds> <SAPISID> <origin>")>`, what follows "SAPISIDHASH " in the Authorization header. */
    fun sapisidHash(sapisid: String, origin: String, nowSec: Long): String = "${nowSec}_${sha1Hex("$nowSec $sapisid $origin")}"

    /** One cookie's value out of a Cookie header ("a=1; b=2"). Null when it is not there or empty. */
    fun cookie(cookies: String?, name: String): String? =
        cookies?.split(';')?.map { it.trim() }?.firstOrNull { it.startsWith("$name=") }?.substringAfter('=')?.takeIf { it.isNotEmpty() }

    /** The cookie the Authorization header is made from. Newer sessions may carry only the __Secure- one. */
    fun sapisid(cookies: String?): String? = cookie(cookies, "SAPISID") ?: cookie(cookies, "__Secure-3PAPISID")

    /** True when [cookies] hold a YouTube session that can sign requests. */
    fun hasSession(cookies: String?): Boolean = sapisid(cookies) != null

    /** Every header a signed-in InnerTube call needs. Null when [cookies] hold no session. */
    fun headers(cookies: String, origin: String = ORIGIN, nowSec: Long): Map<String, String>? {
        val sid = sapisid(cookies) ?: return null
        return linkedMapOf(
            "Authorization" to "SAPISIDHASH ${sapisidHash(sid, origin, nowSec)}",
            "Cookie" to cookies,
            "Origin" to origin,
            "X-Origin" to origin,
            "Referer" to "$origin/",
            "X-Goog-AuthUser" to "0",
            "X-Youtube-Client-Name" to "1",
            "X-Youtube-Client-Version" to WEB_VERSION,
            "User-Agent" to WEB_UA,
            "Content-Type" to "application/json",
        )
    }

    private fun q(s: String): String = JsonPrimitive(s).toString()

    /** The web player's "context", which every InnerTube call starts with. */
    fun context(): String =
        """{"client":{"clientName":"WEB","clientVersion":"$WEB_VERSION","hl":"en","gl":"US","platform":"DESKTOP"},"user":{"lockedSafetyMode":false}}"""

    /** like/like, like/dislike and like/removelike all take the same body. */
    fun likeBody(videoId: String): String = """{"context":${context()},"target":{"videoId":${q(videoId)}}}"""

    /** The watch page's data: its like button says how the signed-in person rated the video. */
    fun nextBody(videoId: String): String = """{"context":${context()},"videoId":${q(videoId)}}"""

    fun browseBody(browseId: String): String = """{"context":${context()},"browseId":${q(browseId)}}"""

    fun continuationBody(token: String): String = """{"context":${context()},"continuation":${q(token)}}"""

    fun accountMenuBody(): String = """{"context":${context()}}"""

    /**
     * The player call as the signed-in person. [signatureTimestamp] tells YouTube which version of its player
     * script will unscramble the links; without it, scrambled links may not match the script.
     */
    fun playerBody(videoId: String, signatureTimestamp: Int?): String {
        val playback = signatureTimestamp?.let { ""","playbackContext":{"contentPlaybackContext":{"signatureTimestamp":$it,"html5Preference":"HTML5_PREF_WANTS"}}""" }.orEmpty()
        return """{"context":${context()},"videoId":${q(videoId)},"contentCheckOk":true,"racyCheckOk":true$playback}"""
    }

    /**
     * True when an answer says the session is gone: 401, or YouTube answered as if no one were signed in although
     * cookies were sent (responseContext … "loggedOut": true, or a LOGIN_REQUIRED status). A bare 403 is not enough:
     * YouTube also says 403 for a video it will not rate or a busy check; [maybeLost] tells those apart from a sign-out
     * (the caller asks who is signed in before it signs anyone out).
     */
    fun sessionLost(code: Int, body: String?): Boolean {
        if (code == 401) return true
        if (body.isNullOrBlank()) return false
        if (code == 403 && body.contains("LOGIN_REQUIRED")) return true
        return loggedOut(YtJson.parse(body))
    }

    /** A 403 that does not say why: maybe the session ended, maybe not. Check with the account menu before signing out. */
    fun maybeLost(code: Int, body: String?): Boolean = code == 403 && !sessionLost(code, body)

    /** The "loggedOut" flag in an answer's responseContext. */
    fun loggedOut(e: JsonElement?): Boolean {
        val ctx = YtJson.first(e, "mainAppWebResponseContext") ?: YtJson.first(e, "responseContext") ?: return false
        return (YtJson.first(ctx, "loggedOut") as? JsonPrimitive)?.booleanOrNull == true
    }

    /** How the signed-in person rated the video, from the `next` answer's like button. Null when it does not say. */
    fun likeStatus(next: JsonElement?): Rating? {
        // The new like button keeps it in likeStatusEntity; the old one right on likeButtonRenderer.
        val entity = YtJson.first(next, "likeStatusEntity")
        val word = (YtJson.first(entity ?: next, "likeStatus") as? JsonPrimitive)?.contentOrNull
        return Rating.of(word)
    }

    /** Who is signed in, from account/account_menu. */
    data class Who(val name: String, val handle: String, val photo: String) {
        /** What tells one account from another. */
        val key: String get() = handle.ifBlank { name }
    }

    fun who(menu: JsonElement?): Who? {
        val header = YtJson.first(menu, "activeAccountHeaderRenderer") ?: menu
        val name = YtJson.text(YtJson.first(header, "accountName")).orEmpty()
        val handle = YtJson.text(YtJson.first(header, "channelHandle")).orEmpty()
        val photo = ((YtJson.first(YtJson.first(header, "accountPhoto"), "thumbnails") as? JsonArray)?.lastOrNull() as? JsonObject)
            ?.let { (it["url"] as? JsonPrimitive)?.contentOrNull }.orEmpty()
        if (name.isBlank() && handle.isBlank()) return null
        return Who(name, handle, photo)
    }

    /** One video from a list YouTube sent. */
    data class Video(val id: String, val title: String, val author: String, val durationSec: Int)

    /** A page of a list, and the token for the next page (null at the end). */
    data class Page(val videos: List<Video>, val next: String?)

    /** A page of the Liked list (browse "VLLL", or one of its continuations). */
    fun likedPage(e: JsonElement?): Page {
        val videos = YtJson.all(e, "playlistVideoRenderer").mapNotNull { r ->
            val o = r as? JsonObject ?: return@mapNotNull null
            val id = (o["videoId"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            // A video taken down or made private stays in the list with no title; it cannot play, so it is left out.
            if ((o["isPlayable"] as? JsonPrimitive)?.booleanOrNull == false) return@mapNotNull null
            Video(
                id = id,
                title = YtJson.text(o["title"]).orEmpty(),
                author = YtJson.text(o["shortBylineText"]).orEmpty(),
                durationSec = (o["lengthSeconds"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0,
            )
        }.distinctBy { it.id }
        val next = (YtJson.first(YtJson.first(e, "continuationCommand"), "token") as? JsonPrimitive)?.contentOrNull
            ?: (YtJson.first(YtJson.first(e, "nextContinuationData"), "continuation") as? JsonPrimitive)?.contentOrNull
        return Page(videos, next)
    }

    /** A scrambled link's parts: the link, the scrambled signature, and the name it goes back under. */
    data class Cipher(val url: String, val s: String?, val sp: String)

    /** Reads a format's signatureCipher ("s=…&sp=sig&url=…"). Null when it has no link. */
    fun cipher(signatureCipher: String): Cipher? {
        val parts = signatureCipher.split('&').mapNotNull { p ->
            val k = p.substringBefore('=', "")
            if (k.isEmpty()) null else k to URLDecoder.decode(p.substringAfter('='), "UTF-8")
        }.toMap()
        val url = parts["url"] ?: return null
        return Cipher(url, parts["s"], parts["sp"] ?: "signature")
    }
}

/**
 * Why a video will not play without a signed-in YouTube account: age checks, "sign in to confirm", members only.
 * Read from the player answer, or from the words NewPipe or YouTube gave.
 */
object Restricted {
    private val statuses = setOf("LOGIN_REQUIRED", "AGE_VERIFICATION_REQUIRED", "AGE_CHECK_REQUIRED")
    private val words = listOf("sign in", "signed in", "your age", "age-restricted", "age restricted", "inappropriate for some users", "members-only", "members only", "join this channel")

    fun needsSignIn(status: String?, reason: String?): Boolean =
        status in statuses || ofMessage(reason)

    fun ofMessage(message: String?): Boolean {
        val m = message?.lowercase() ?: return false
        return words.any { m.contains(it) }
    }

    /** From a player answer's playabilityStatus. */
    fun ofPlayer(e: JsonElement?): Boolean {
        val p = (e as? JsonObject)?.get("playabilityStatus") as? JsonObject ?: return false
        val status = (p["status"] as? JsonPrimitive)?.contentOrNull
        if (status == "OK") return false
        return needsSignIn(status, reasonOf(e))
    }

    /** What the player answer says is wrong, in YouTube's words. */
    fun reasonOf(e: JsonElement?): String? {
        val p = (e as? JsonObject)?.get("playabilityStatus") as? JsonObject ?: return null
        return (p["reason"] as? JsonPrimitive)?.contentOrNull
            ?: YtJson.text(YtJson.first(YtJson.first(p, "playerErrorMessageRenderer"), "reason"))
    }

    /** True when the player answer says the video plays. */
    fun playable(e: JsonElement?): Boolean =
        (((e as? JsonObject)?.get("playabilityStatus") as? JsonObject)?.get("status") as? JsonPrimitive)?.contentOrNull == "OK"
}

/**
 * When to say "You were signed out of YouTube": at most once per app start when the session is found gone,
 * and again only when something that needs the account is used (and not twice within [gapMs]).
 */
class SignInPrompt(private val now: () -> Long = System::currentTimeMillis, private val gapMs: Long = 60_000L) {
    private var shown = false
    private var lastAt = Long.MIN_VALUE / 2

    /** The session was found gone (the start check, or a call that failed). True the first time per app start. */
    @Synchronized
    fun onLost(): Boolean {
        if (shown) return false
        shown = true
        lastAt = now()
        return true
    }

    /** Something that needs the account was used while signed out. True when it should say so now. */
    @Synchronized
    fun onNeeded(): Boolean {
        val t = now()
        if (shown && t - lastAt < gapMs) return false
        shown = true
        lastAt = t
        return true
    }

    companion object {
        /** True when the quiet check at app start is due: every [everyMs], or when the clock went back. */
        fun checkDue(lastCheck: Long, now: Long, everyMs: Long = 6L * 60 * 60 * 1000): Boolean =
            lastCheck <= 0L || now < lastCheck || now - lastCheck >= everyMs
    }
}

/** Small helpers for YouTube's deep JSON answers. */
object YtJson {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parse(text: String): JsonElement? = runCatching { json.parseToJsonElement(text) }.getOrNull()

    /** The first value under [key], anywhere inside [e], depth first. */
    fun first(e: JsonElement?, key: String): JsonElement? {
        when (e) {
            is JsonObject -> {
                e[key]?.let { return it }
                for (v in e.values) first(v, key)?.let { return it }
            }
            is JsonArray -> for (v in e) first(v, key)?.let { return it }
            else -> {}
        }
        return null
    }

    /** Every value under [key], anywhere inside [e], in order. A match is not searched inside again. */
    fun all(e: JsonElement?, key: String, out: MutableList<JsonElement> = ArrayList()): List<JsonElement> {
        when (e) {
            is JsonObject -> for ((k, v) in e) { if (k == key) out += v else all(v, key, out) }
            is JsonArray -> for (v in e) all(v, key, out)
            else -> {}
        }
        return out
    }

    /** A YouTube text: {"simpleText": …}, {"runs": [{"text": …}]} or {"content": …}. */
    fun text(e: JsonElement?): String? {
        val o = e as? JsonObject ?: return (e as? JsonPrimitive)?.contentOrNull
        (o["simpleText"] as? JsonPrimitive)?.contentOrNull?.let { return it }
        (o["runs"] as? JsonArray)?.let { runs -> return runs.joinToString("") { ((it as? JsonObject)?.get("text") as? JsonPrimitive)?.contentOrNull.orEmpty() } }
        return (o["content"] as? JsonPrimitive)?.contentOrNull
    }
}
