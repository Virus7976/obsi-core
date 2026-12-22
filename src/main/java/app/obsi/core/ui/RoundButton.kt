package app.obsi.core.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.obsi.core.ObsiHost
import app.obsi.core.update.UpdateState

/**
 * A small round button at the top of a page. Work it owns shows on it, not as a card of its own:
 * [ring] draws a thin ring round it, filled to [progress] (0..1; null = whole ring), and [badge] puts a small
 * dot at its top right for "something new here".
 */
@Composable
fun RoundButton(
    icon: ImageVector,
    description: String,
    progress: Float? = null,
    ring: Boolean = false,
    badge: Boolean = false,
    onClick: () -> Unit,
) {
    // The ring traces the button's own edge, so nothing on the bar moves when it shows.
    StateRing(visible = ring, progress = progress, diameter = 40.dp) {
        Box {
            Surface(onClick = onClick, modifier = Modifier.size(40.dp), shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Box(contentAlignment = Alignment.Center) { Icon(icon, description, Modifier.size(22.dp)) }
            }
            AnimatedVisibility(
                badge,
                Modifier.align(Alignment.TopEnd).offset(x = 1.dp, y = (-1).dp),
                enter = fadeIn() + scaleIn(),
                exit = fadeOut() + scaleOut(),
            ) {
                Box(
                    Modifier.size(10.dp)
                        .border(2.dp, MaterialTheme.colorScheme.surface, CircleShape)
                        .background(MaterialTheme.colorScheme.primary, CircleShape),
                )
            }
        }
    }
}

/** What the Settings button shows about an update: a ring while it downloads, a dot when one waits for you. */
data class UpdateMark(val ring: Boolean, val progress: Float?, val badge: Boolean)

/**
 * The update's state as a [UpdateMark] for the Settings button on Home: the ring fills while the update
 * downloads (whole while its size is not known yet), and the dot shows when a new version is out (and not
 * skipped) or is downloaded and waiting to install.
 */
@Composable
fun rememberUpdateMark(): UpdateMark {
    val host = LocalContext.current.applicationContext as? ObsiHost ?: return UpdateMark(false, null, false)
    val st by host.updates.state.collectAsState()
    return when (val u = st) {
        is UpdateState.Downloading -> UpdateMark(true, if (u.total > 0) (u.done.toFloat() / u.total).coerceIn(0f, 1f) else null, false)
        is UpdateState.Available -> UpdateMark(false, null, !u.skipped)
        is UpdateState.Ready -> UpdateMark(false, null, true)
        else -> UpdateMark(false, null, false)
    }
}
