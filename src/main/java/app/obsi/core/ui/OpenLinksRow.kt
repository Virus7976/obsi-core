package app.obsi.core.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Link
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import app.obsi.core.link.OpenByDefault

/** The one sentence under the row: what to tap in the system page, and what you get. */
const val OPEN_LINKS_HELP =
    "Lets a video link in a note open here, at its time: tap, turn on Open supported links, then tick every address under Add link."

/**
 * "Open YouTube links here": shows whether it is on, and opens the system page to turn it on. It reads the
 * state again each time you come back from that page.
 */
@Composable
fun OpenLinksRow() {
    val ctx = LocalContext.current
    var label by remember { mutableStateOf(OpenByDefault.label(ctx)) }
    val owner = remember {
        var c: android.content.Context = ctx
        while (c is android.content.ContextWrapper && c !is LifecycleOwner) c = c.baseContext
        c as? LifecycleOwner
    }
    DisposableEffect(owner) {
        val o = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) label = OpenByDefault.label(ctx) }
        owner?.lifecycle?.addObserver(o)
        onDispose { owner?.lifecycle?.removeObserver(o) }
    }
    ListRow("Open YouTube links here", icon = Icons.Rounded.Link, value = label, onClick = { OpenByDefault.open(ctx) })
}
