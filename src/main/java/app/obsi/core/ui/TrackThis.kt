package app.obsi.core.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import app.obsi.core.time.Seen
import app.obsi.core.time.TimeClient

/**
 * "Track this as…" in a ⋮ menu: opens ObsiTime's screen to make an Auto track rule for [seen] (this channel,
 * this site, this book). Shows nothing when ObsiTime is not on the phone. [onDone] closes the menu.
 */
@Composable
fun TrackThisMenuItem(seen: Seen, onDone: () -> Unit, label: String = "Track this as…") {
    val context = LocalContext.current
    val installed by TimeClient.installed.collectAsState()
    // Finds out once whether ObsiTime is on the phone; a screen with the time peek has asked already.
    LaunchedEffect(Unit) { TimeClient.watch(context) }
    if (!installed) return
    MenuItem(
        text = { Text(label) },
        leadingIcon = { Icon(Icons.Rounded.Timer, null) },
        onClick = { onDone(); TimeClient.trackAs(context, seen) },
    )
}
