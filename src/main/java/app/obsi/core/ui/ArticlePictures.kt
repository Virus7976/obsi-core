package app.obsi.core.ui

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import app.obsi.core.data.ArticleDoc
import coil3.toBitmap
import coil3.request.allowHardware
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * An article's pictures, by their place in the text. Null until the first set is ready: the page waits for it
 * (a short time at most), so it is laid out once with its pictures in. Every picture that comes in later is
 * added in one more step at the end. On a long page each step costs the phone a lot, so there are at most two.
 * A picture that fails is left out, so it leaves no empty box. A picture still loading is a grey box.
 * With [load] false nothing is downloaded and the page gets no pictures at once; turned on, they load then.
 */
@Composable
fun rememberPicturesReady(built: ArticleDoc.Built?, imageWidth: Int, waitMs: Long = 900, load: Boolean = true): Map<Int, Bitmap?>? {
    val ctx = LocalContext.current
    // A drawing from the vault has a dark version: it shows on a dark page, so its lines stay readable.
    val dark = androidx.compose.material3.MaterialTheme.colorScheme.background.luminance() < 0.5f
    var pictures by remember(built, dark) {
        mutableStateOf<Map<Int, Bitmap?>?>(if (built != null && built.images.isEmpty()) emptyMap() else null)
    }
    LaunchedEffect(built, dark, load) {
        val list = built?.images ?: return@LaunchedEffect
        if (list.isEmpty()) return@LaunchedEffect
        // Pictures off: the page is laid out now without them, and none are downloaded.
        if (!load) { if (pictures == null) pictures = emptyMap(); return@LaunchedEffect }
        // Turned back on with every picture already here: nothing to load again.
        if (pictures?.let { p -> list.all { p[it.first] != null } } == true) return@LaunchedEffect
        val loader = coil3.SingletonImageLoader.get(ctx)
        val got = java.util.concurrent.ConcurrentHashMap<Int, Bitmap>()
        val failed = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()
        fun now() = list.filter { it.first !in failed }.associate { it.first to got[it.first] }
        coroutineScope {
            list.forEach { (at, url) ->
                launch(Dispatchers.IO) {
                    // A picture that cannot load, or is too big for the phone's memory, is left out. It never stops the app.
                    val bmp = try {
                        val req = coil3.request.ImageRequest.Builder(ctx).data(app.obsi.core.obsidian.VaultFiles.themed(url, dark)).size(imageWidth).allowHardware(false).build()
                        (loader.execute(req) as? coil3.request.SuccessResult)?.image?.toBitmap()
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        null
                    }
                    if (bmp != null) got[at] = bmp else failed += at
                }
            }
            launch {
                // Saved pictures come off the phone in a moment. Wait for them, but not for a slow network.
                withTimeoutOrNull(waitMs) { while (got.size + failed.size < list.size) delay(25) }
                val first = now()
                pictures = first
                while (got.size + failed.size < list.size) delay(250)
                val last = now()
                if (last.keys != first.keys || last.any { (k, v) -> first[k] !== v }) pictures = last
            }
        }
    }
    return pictures
}

/** [rememberPicturesReady] for a page that does not wait: grey boxes until the pictures are in. */
@Composable
fun rememberPictures(built: ArticleDoc.Built?, imageWidth: Int, load: Boolean = true): Map<Int, Bitmap?> =
    rememberPicturesReady(built, imageWidth, waitMs = 0, load = load) ?: built?.images?.associate { it.first to null }.orEmpty()
