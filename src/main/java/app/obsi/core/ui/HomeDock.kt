package app.obsi.core.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.obsi.core.speech.ReadAloud

/**
 * The bottom of every Obsi home screen, the same in each app: what is read aloud, what plays, then the tabs and
 * the search circle, like Apple Music. An app gives only its own media bar and its tabs.
 *
 * [listen] is the read-aloud engine. Apps that read text aloud pass it; others leave it null and get no listen bar.
 */
@Composable
fun BoxScope.HomeDock(
    listen: ReadAloud?,
    onSearch: () -> Unit,
    media: @Composable () -> Unit = {},
    tabs: (@Composable () -> Unit)? = null,
    /** Hold on the search circle: open search with the last words you searched. */
    onSearchHold: (() -> Unit)? = null,
) {
    var showListen by rememberSaveable { mutableStateOf(false) }
    // The list fades out under the dock, so rows never show half-cut between the floating bars.
    val page = MaterialTheme.colorScheme.surface
    Box(
        Modifier.align(Alignment.BottomCenter).fillMaxWidth().height((if (tabs != null) 120.dp else 70.dp) + androidx.compose.foundation.layout.WindowInsets.systemBars.asPaddingValues().calculateBottomPadding())
            .background(androidx.compose.ui.graphics.Brush.verticalGradient(0f to page.copy(alpha = 0f), 0.45f to page.copy(alpha = 0.92f), 1f to page)),
    )
    Column(Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.systemBars).padding(bottom = 8.dp)) {
        if (listen != null) ListenBar(listen, onOpen = { showListen = true }, modifier = Modifier.fillMaxWidth())
        media()
        if (tabs != null) Row(
            Modifier.padding(horizontal = 16.dp, vertical = 4.dp).fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f)) { tabs() }
            // Search is its own circle beside the tabs, as in Apple Music.
            if (onSearchHold == null) Surface(
                onClick = onSearch, modifier = Modifier.size(60.dp),
                shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = 8.dp,
            ) { Box(contentAlignment = Alignment.Center) { Icon(Icons.Rounded.Search, "Search everything", Modifier.size(26.dp)) } }
            else Surface(
                modifier = Modifier.size(60.dp),
                shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = 8.dp,
            ) {
                Box(
                    Modifier.fillMaxSize().combinedClickable(
                        role = androidx.compose.ui.semantics.Role.Button,
                        onLongClickLabel = "Search again",
                        onLongClick = onSearchHold,
                        onClick = onSearch,
                    ),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Rounded.Search, "Search everything", Modifier.size(26.dp)) }
            }
        }
    }
    if (showListen && listen != null) ListenSheet(listen, listen.current, fromPara = { -1 }, onDismiss = { showListen = false })
}

/**
 * The slim capsule for a video or podcast that plays: picture, title, play, close. [art] draws the picture.
 * Hidden while [visible] is false.
 */
@Composable
fun MediaBar(
    visible: Boolean,
    title: String,
    author: String,
    playing: Boolean,
    onOpen: () -> Unit,
    onToggle: () -> Unit,
    onStop: () -> Unit,
    art: @Composable () -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        enter = expandVertically(spring(0.6f, 380f)) + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
    ) {
        Surface(
            onClick = onOpen,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp).fillMaxWidth().height(56.dp),
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shadowElevation = 8.dp,
        ) {
            Row(Modifier.padding(start = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                art()
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
                    Text(author, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = onToggle) {
                    Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (playing) "Pause" else "Play", Modifier.size(28.dp))
                }
                IconButton(onClick = onStop) { Icon(Icons.Rounded.Close, "Stop", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
    }
}
