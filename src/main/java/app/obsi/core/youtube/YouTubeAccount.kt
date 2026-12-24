package app.obsi.core.youtube

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebStorage
import app.obsi.core.data.Secrets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * The person's own YouTube account, signed in on YouTube's own page inside the app (see YouTubeSignInPage).
 * The app never sees or types a password: after sign-in it keeps YouTube's session cookies, locked with the
 * phone's key safe ([Secrets]) in the app's private storage, and signs each call with them ([YouTubeAuth]).
 *
 * When YouTube stops taking the cookies (they expired, or the person signed out on another device) the account
 * goes to "lost": signed out here too, with one notice "You were signed out of YouTube" and a Sign in button.
 */
class YouTubeAccount private constructor(context: Context) {
    data class State(
        val signedIn: Boolean = false,
        val name: String = "",
        val handle: String = "",
        val photo: String = "",
        /** The session ended by itself (not by Sign out). Cleared by signing in again or by Sign out. */
        val lost: Boolean = false,
    ) {
        /** "Signed in as Sam (@sam)", or "Signed in" when YouTube did not say who. */
        val said: String get() = when {
            !signedIn -> if (lost) "Signed out. Sign in again" else "Not signed in"
            name.isNotBlank() && handle.isNotBlank() && handle != name -> "Signed in as $name ($handle)"
            name.isNotBlank() || handle.isNotBlank() -> "Signed in as ${name.ifBlank { handle }}"
            else -> "Signed in"
        }
    }

    /** Thrown by [post] when no one is signed in, or the session just ended. */
    class SignedOut : IOException("Signed out of YouTube")

    /** Thrown by [post] when YouTube asks to slow down (429). */
    class Busy : IOException("YouTube is busy. Try again in a minute.")

    /** Thrown by [post] when YouTube refused the call itself (not the network, not the session). */
    class Refused(val code: Int) : IOException("YouTube said no ($code)")

    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(read())
    val state: StateFlow<State> = _state.asStateFlow()
    val signedIn: Boolean get() = _state.value.signedIn

    /** YouTube's key for the account last seen signed in (kept after sign-out). Blank until [refreshWho] has read it. */
    val accountKey: String get() = prefs.getString(K_KEY, "").orEmpty()

    /** A notice for whatever screen is on top, like "You were signed out of YouTube". Taken (set to null) when shown. */
    val notice = MutableStateFlow<String?>(null)

    /** Set to open the sign-in page from anywhere (a notice's Sign in). The app opens it and clears it. */
    val openSignIn = MutableStateFlow(false)

    /** Goes up by one at each new sign-in, so a player error or a list can try again. */
    val signIns = MutableStateFlow(0)

    /** A different account signed in than the last one: its key. Lists kept for the old account listen to it. */
    val switched = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 1)

    private val prompt = SignInPrompt()
    @Volatile private var cookieCache: String? = null

    val http: OkHttpClient by lazy {
        OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS).build()
    }

    private fun read() = State(
        signedIn = prefs.getBoolean(K_IN, false),
        name = prefs.getString(K_NAME, "").orEmpty(),
        handle = prefs.getString(K_HANDLE, "").orEmpty(),
        photo = prefs.getString(K_PHOTO, "").orEmpty(),
        lost = prefs.getBoolean(K_LOST, false),
    )

    /** The session cookies, or null when signed out. Never logged, never shown. */
    fun cookies(): String? {
        if (!signedIn) return null
        cookieCache?.let { return it }
        return prefs.getString(K_COOKIES, null)?.let(Secrets::open)?.takeIf { it.isNotBlank() }?.also { cookieCache = it }
    }

    /** Headers for one signed-in call, or null. Cookies with no session in them count as signed out. */
    fun headers(origin: String = YouTubeAuth.ORIGIN): Map<String, String>? {
        if (!signedIn) return null
        // Kept cookies that cannot be read (the app's data came from another phone) or hold no session: gone.
        val h = cookies()?.let { YouTubeAuth.headers(it, origin, System.currentTimeMillis() / 1000) }
        if (h == null) markLost()
        return h
    }

    /**
     * After YouTube's sign-in page: keeps the session if the WebView has one. True when signed in now.
     * Signing in as someone else than last time shows in [switched].
     */
    fun takeFromWebView(): Boolean {
        val cm = CookieManager.getInstance()
        val c = cm.getCookie(YouTubeAuth.ORIGIN) ?: return false
        if (!YouTubeAuth.hasSession(c)) return false
        cookieCache = c
        prefs.edit()
            .putString(K_COOKIES, Secrets.seal(c))
            .putBoolean(K_IN, true)
            .putBoolean(K_LOST, false)
            .putLong(K_CHECKED, 0L)
            .apply()
        _state.value = read()
        signIns.value = signIns.value + 1
        return true
    }

    /** Signs out here: the kept cookies and the sign-in page's own cookies and storage go. */
    fun signOut() {
        cookieCache = null
        // The account key stays, so signing in as someone else later is noticed.
        prefs.edit().remove(K_COOKIES).remove(K_NAME).remove(K_HANDLE).remove(K_PHOTO)
            .putBoolean(K_IN, false).putBoolean(K_LOST, false).apply()
        // The cookies kept from "Check with YouTube" go too: they may hold the same session.
        YouTubeCheck.get(app).clear()
        clearWebView()
        _state.value = read()
    }

    /** Clears the sign-in page's cookies and storage, so the next sign-in starts fresh. */
    fun clearWebView() {
        runCatching {
            val cm = CookieManager.getInstance()
            cm.removeAllCookies(null)
            cm.flush()
            WebStorage.getInstance().deleteAllData()
        }
    }

    /** YouTube no longer takes the session: signed out, with one notice per app start. */
    fun markLost() {
        if (!prefs.getBoolean(K_IN, false)) return
        cookieCache = null
        prefs.edit().remove(K_COOKIES).putBoolean(K_IN, false).putBoolean(K_LOST, true).apply()
        _state.value = read()
        if (prompt.onLost()) notice.value = LOST
    }

    /**
     * Something that needs the account was used while signed out. After a lost session this says "You were
     * signed out of YouTube" again (not twice in a minute). True when it said so.
     */
    fun needed(): Boolean {
        if (signedIn || !_state.value.lost) return false
        if (!prompt.onNeeded()) return false
        notice.value = LOST
        return true
    }

    /**
     * One signed-in InnerTube call: [endpoint] like "like/like", [body] from [YouTubeAuth]. Throws [SignedOut] when
     * no one is signed in or the session just ended (the account goes to lost), [Busy] on 429, [Refused] on
     * another refusal, and IOException when the network fails.
     */
    suspend fun post(endpoint: String, body: String, client: OkHttpClient = http): JsonElement = withContext(Dispatchers.IO) {
        val h = headers() ?: throw SignedOut()
        val req = Request.Builder()
            .url(YouTubeAuth.API + endpoint + "?prettyPrint=false")
            .post(body.toRequestBody(JSON))
            .apply { h.forEach { (k, v) -> header(k, v) } }
            .build()
        client.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (r.code == 429) throw Busy()
            if (YouTubeAuth.sessionLost(r.code, text)) { markLost(); throw SignedOut() }
            // A 403 that does not say "signed out": ask who is signed in before signing anyone out.
            if (YouTubeAuth.maybeLost(r.code, text) && endpoint != MENU && stillSignedIn(h, client) == false) { markLost(); throw SignedOut() }
            if (!r.isSuccessful) throw Refused(r.code)
            YtJson.parse(text) ?: throw IOException("YouTube sent nothing readable")
        }
    }

    /**
     * Asks the account menu whether the session in [h] still works: false when YouTube says no one is signed in,
     * true when it answers as signed in, null when it cannot tell (network, busy). Called on the IO thread.
     */
    private fun stillSignedIn(h: Map<String, String>, client: OkHttpClient): Boolean? = runCatching {
        val req = Request.Builder()
            .url(YouTubeAuth.API + MENU + "?prettyPrint=false")
            .post(YouTubeAuth.accountMenuBody().toRequestBody(JSON))
            .apply { h.forEach { (k, v) -> header(k, v) } }
            .build()
        client.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            when {
                YouTubeAuth.sessionLost(r.code, text) -> false
                r.isSuccessful -> if (YouTubeAuth.who(YtJson.parse(text)) != null) true else null
                else -> null
            }
        }
    }.getOrNull()

    /** Reads who is signed in (name, handle, picture) and keeps it. Also finds a session that ended. */
    suspend fun refreshWho(): YouTubeAuth.Who? {
        val who = YouTubeAuth.who(post(MENU, YouTubeAuth.accountMenuBody())) ?: return null
        val old = prefs.getString(K_KEY, "").orEmpty()
        prefs.edit().putString(K_NAME, who.name).putString(K_HANDLE, who.handle).putString(K_PHOTO, who.photo)
            .putString(K_KEY, who.key).putLong(K_CHECKED, System.currentTimeMillis()).apply()
        _state.value = read()
        if (old.isNotBlank() && who.key.isNotBlank() && old != who.key) switched.tryEmit(who.key)
        return who
    }

    /**
     * At app start: a session that ended last time says so once; a signed-in one is checked quietly, at most
     * every few hours, so an expired session is found before something fails on it.
     */
    fun checkSoon(scope: CoroutineScope) {
        if (!signedIn) {
            if (_state.value.lost && prompt.onLost()) notice.value = LOST
            return
        }
        if (!SignInPrompt.checkDue(prefs.getLong(K_CHECKED, 0L), System.currentTimeMillis())) return
        scope.launch { runCatching { refreshWho() } }
    }

    companion object {
        const val LOST = "You were signed out of YouTube"
        const val SIGN_IN = "Sign in"
        private const val MENU = "account/account_menu"

        /** The YouTube sign-in page. After it, Google sends the browser on to youtube.com. */
        const val SIGN_IN_URL = "https://accounts.google.com/ServiceLogin?service=youtube&passive=true&continue=https%3A%2F%2Fwww.youtube.com%2Fsignin%3Faction_handle_signin%3Dtrue%26app%3Ddesktop%26next%3Dhttps%253A%252F%252Fwww.youtube.com%252F"

        private const val PREFS = "youtube-account"
        private const val K_COOKIES = "cookies"
        private const val K_IN = "signedIn"
        private const val K_LOST = "lost"
        private const val K_NAME = "name"
        private const val K_HANDLE = "handle"
        private const val K_PHOTO = "photo"
        private const val K_KEY = "accountKey"
        private const val K_CHECKED = "checkedAt"
        private val JSON = "application/json".toMediaType()

        @Volatile private var one: YouTubeAccount? = null

        fun get(context: Context): YouTubeAccount = one ?: synchronized(this) { one ?: YouTubeAccount(context).also { one = it } }
    }
}
