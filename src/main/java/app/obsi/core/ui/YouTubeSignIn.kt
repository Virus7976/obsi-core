package app.obsi.core.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.obsi.core.Brand
import app.obsi.core.youtube.YouTubeAccount
import app.obsi.core.youtube.YouTubeCheck
import coil3.compose.AsyncImage
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

/**
 * Settings › YouTube account. Signed out: what signing in gives, and Sign in. Signed in: who, and Sign out.
 * [startSignIn] opens YouTube's sign-in page at once (from a notice's Sign in); after it signs in the page
 * closes by itself through [onBack], so you are back where you were, like the video that needed it.
 * [gives] is the app's own line about what signing in does. [extra] adds the app's own rows under the account.
 */
@Composable
fun YouTubeAccountPage(
    onBack: () -> Unit,
    startSignIn: Boolean = false,
    gives: String = "Like and dislike videos on your YouTube account, see your Liked videos, and play videos YouTube shows only to signed-in people.",
    onSignedIn: () -> Unit = {},
    extra: @Composable () -> Unit = {},
) {
    val ctx = LocalContext.current
    val account = remember { YouTubeAccount.get(ctx) }
    val st by account.state.collectAsState()
    val check = remember { YouTubeCheck.get(ctx) }
    val checked by check.state.collectAsState()
    var signing by remember { mutableStateOf(startSignIn && !account.signedIn) }
    val scope = rememberCoroutineScope()
    // Who it is, read once the page opens signed in and nothing is known yet.
    LaunchedEffect(st.signedIn) { if (st.signedIn && st.name.isBlank() && st.handle.isBlank()) runCatching { account.refreshWho() } }
    if (signing) {
        androidx.activity.compose.BackHandler { signing = false; if (startSignIn) onBack() }
        YouTubeSignInPage(
            onCancel = { signing = false; if (startSignIn) onBack() },
            onSignedIn = {
                signing = false
                scope.launch { runCatching { account.refreshWho() } }
                onSignedIn()
                // Opened for something (a video, a like): go straight back to it.
                if (startSignIn) onBack()
            },
        )
        return
    }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding(),
            bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 24.dp,
        ),
    ) {
        item("head") { BackRow("YouTube account", onBack) }
        if (st.signedIn) {
            item("who") {
                Section("Account") {
                    ListRow(
                        st.name.ifBlank { "Signed in" },
                        subtitle = st.handle.takeIf { it.isNotBlank() && it != st.name },
                        trailing = if (st.photo.isNotBlank()) ({
                            AsyncImage(st.photo, null, contentScale = ContentScale.Crop, modifier = Modifier.size(36.dp).clip(CircleShape))
                        }) else null,
                        icon = if (st.photo.isBlank()) Icons.Rounded.AccountCircle else null,
                    )
                    ListRow("Sign out", icon = Icons.AutoMirrored.Rounded.Logout, titleColor = MaterialTheme.colorScheme.error, onClick = { account.signOut() })
                }
            }
        } else {
            item("out") {
                Section("Account", footer = "You sign in on YouTube's own page. ${Brand.name} never sees your password.") {
                    ListRow(
                        "Sign in to YouTube",
                        subtitle = if (st.lost) "You were signed out. Sign in again." else gives,
                        icon = Icons.AutoMirrored.Rounded.Login,
                        onClick = { signing = true },
                    )
                }
            }
        }
        // Cookies from "Check with YouTube" (YouTube's bot check, passed on its own page). Sign out forgets them too.
        if (checked.saved) item("check") {
            Section("YouTube check", footer = "Kept from Check with YouTube, so videos YouTube held back can play.") {
                ListRow("Forget the check", subtitle = checked.said, icon = Icons.Rounded.Shield, onClick = { check.clear() })
            }
        }
        item("extra") { extra() }
    }
}

/**
 * YouTube's own sign-in page, inside the app. The person signs in themselves; once youtube.com opens with a
 * session, the cookies are kept ([YouTubeAccount.takeFromWebView]) and [onSignedIn] runs.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun YouTubeSignInPage(onCancel: () -> Unit, onSignedIn: () -> Unit) {
    val ctx = LocalContext.current
    val account = remember { YouTubeAccount.get(ctx) }
    var loading by remember { mutableStateOf(true) }
    var done by remember { mutableStateOf(false) }
    var web by remember { mutableStateOf<WebView?>(null) }
    DisposableEffect(Unit) { onDispose { web?.apply { stopLoading(); destroy() } } }
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        BackRow("Sign in to YouTube", onCancel)
        Box(Modifier.fillMaxWidth().padding(horizontal = 0.dp)) {
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter))
        }
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { c ->
                // A fresh start: an old or someone else's session must not count as this sign-in.
                account.clearWebView()
                WebView(c).apply {
                    web = this
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    CookieManager.getInstance().setAcceptCookie(true)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    webViewClient = object : WebViewClient() {
                        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) { loading = true }
                        override fun onPageFinished(view: WebView?, url: String?) {
                            loading = false
                            val host = runCatching { android.net.Uri.parse(url).host }.getOrNull().orEmpty()
                            if (!done && (host == "youtube.com" || host.endsWith(".youtube.com"))) {
                                CookieManager.getInstance().flush()
                                if (account.takeFromWebView()) { done = true; onSignedIn() }
                            }
                        }
                    }
                    loadUrl(YouTubeAccount.SIGN_IN_URL)
                }
            },
        )
    }
}

/**
 * Shows the account's notices ("You were signed out of YouTube") on [host], with Sign in. Put it on every screen
 * with a notice line; [onSignIn] opens the sign-in page.
 */
@Composable
fun YouTubeNotices(host: SnackbarHostState, onSignIn: () -> Unit) {
    val ctx = LocalContext.current
    val account = remember { YouTubeAccount.get(ctx) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(account) {
        account.notice.filterNotNull().collect { said ->
            // Taken by one screen only, even with two on the way in and out.
            if (!account.notice.compareAndSet(said, null)) return@collect
            scope.actionNotice(host, said, YouTubeAccount.SIGN_IN, ms = 6_000L, onAction = onSignIn)
        }
    }
}
