package app.obsi.core.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.obsi.core.youtube.BotCheck
import app.obsi.core.youtube.YouTubeCheck
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** Runs [js] in the page and hands back its answer (JSON text), or null when the page is gone. */
private suspend fun WebView.ask(js: String): String? = suspendCancellableCoroutine { c ->
    runCatching { evaluateJavascript(js) { r -> if (c.isActive) c.resume(r) } }.onFailure { if (c.isActive) c.resume(null) }
}

/**
 * "Check with YouTube": the video's own page on YouTube, in a sheet that grows out of the button that opened it.
 * The person plays the video there, and passes YouTube's check or signs in if YouTube asks. The app fills in
 * nothing and solves nothing. Once the page's video plays (or Done is tapped) the page's cookies are kept
 * ([YouTubeCheck]) and [onChecked] runs, so the app can ask YouTube again with them.
 */
@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun YouTubeCheckSheet(videoId: String, origin: SheetOrigin?, onDismiss: () -> Unit, onChecked: () -> Unit) {
    val ctx = LocalContext.current
    val check = remember { YouTubeCheck.get(ctx) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var web by remember { mutableStateOf<WebView?>(null) }
    var loading by remember { mutableStateOf(true) }
    var done by remember { mutableStateOf(false) }
    val tall = (LocalConfiguration.current.screenHeightDp * 0.72f).dp
    DisposableEffect(Unit) { onDispose { web?.apply { stopLoading(); destroy() } } }

    fun finish() {
        if (done) return
        done = true
        val w = web
        scope.launch {
            val visitor = w?.let { BotCheck.jsString(it.ask(BotCheck.VISITOR_JS)) }
            w?.ask(BotCheck.PAUSE_JS)
            check.takeFromWebView(visitor)
            // Closed first, then the app asks again: the sheet goes back into its button either way.
            try { sheetState.hide() } finally { onDismiss(); onChecked() }
        }
    }

    // Watches the page: once its video really plays, YouTube is satisfied, and the app takes over.
    LaunchedEffect(web) {
        val w = web ?: return@LaunchedEffect
        while (!done) {
            delay(1_500L)
            if (BotCheck.page(w.ask(BotCheck.WATCH_JS)) == BotCheck.Page.PLAYING) finish()
        }
    }

    SmoothSheet(onDismissRequest = onDismiss, sheetState = sheetState, origin = origin) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Check with YouTube", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Play the video here. If YouTube asks, do its check or sign in. Then tap Done.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = { finish() }, enabled = !done) { Text("Done") }
        }
        Box(Modifier.fillMaxWidth().padding(top = 8.dp).height(4.dp)) {
            if (loading || done) LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.Center))
        }
        AndroidView(
            modifier = Modifier.fillMaxWidth().height(tall),
            factory = { c ->
                WebView(c).apply {
                    web = this
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    CookieManager.getInstance().setAcceptCookie(true)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    webViewClient = object : WebViewClient() {
                        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) { loading = true }
                        override fun onPageFinished(view: WebView?, url: String?) { loading = false }

                        // Web pages stay here; "open in the app" links (intent:, vnd.youtube:) go nowhere.
                        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                            val scheme = request?.url?.scheme?.lowercase()
                            return scheme != "http" && scheme != "https"
                        }
                    }
                    loadUrl(BotCheck.watchUrl(videoId))
                }
            },
        )
    }
}
