@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.obsi.core.ui

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FormatQuote
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.obsi.core.data.Highlight
import app.obsi.core.movie.Movie
import app.obsi.core.movie.MovieNote
import app.obsi.core.movie.Movies
import app.obsi.core.movie.SceneSaver
import app.obsi.core.movie.Scenes
import app.obsi.core.movie.movieTime
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Save scene: the round camera button beside Mark quote. */
@Composable
internal fun SceneButton(onClick: () -> Unit) {
    Surface(onClick = onClick, shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHighest, modifier = Modifier.size(52.dp)) {
        Box(contentAlignment = Alignment.Center) { Icon(Icons.Rounded.PhotoCamera, "Save scene") }
    }
}

/**
 * The main pill, looking like [PillButton], that also does something on a hold: Mark quote, held, saves the
 * quote and the scene. With no [onHold] a hold does nothing.
 */
@Composable
internal fun HoldPill(text: String, onClick: () -> Unit, onHold: (() -> Unit)?, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Surface(shape = CircleShape, color = scheme.onSurface, contentColor = scheme.surface, modifier = modifier.fillMaxWidth().heightIn(min = 52.dp)) {
        Box(Modifier.holdable(onHold, onClick).heightIn(min = 52.dp).padding(horizontal = Space.xl, vertical = Space.m), contentAlignment = Alignment.Center) {
            Text(text, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium))
        }
    }
}

/**
 * True while a real frame of [m] can be had (see [SceneSaver.possible]): Save scene and Quote and scene show
 * only then, never as a greyed button. Looked at again every few seconds while the screen is open, since the
 * player can start casting or close.
 */
@Composable
internal fun rememberScenePossible(m: Movie): Boolean {
    val ctx = LocalContext.current
    val can by produceState(false, m.id, m.player, m.mode, m.active) {
        while (true) {
            value = withContext(Dispatchers.Default) { runCatching { SceneSaver.possible(ctx, Movies.store(ctx).get(m.id)) }.getOrDefault(false) }
            delay(3_000)
        }
    }
    return can
}

/**
 * What a hold on Mark quote offers: "Just this moment" (its time alone, for your note, even while a line is
 * said), and, only while the real frame can be grabbed, "Quote and scene" and "Scene only".
 */
@Composable
internal fun MarkHoldSheet(canScene: Boolean, onDismiss: () -> Unit, onMoment: () -> Unit) {
    val ctx = LocalContext.current
    SmoothSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.navigationBarsPadding().padding(horizontal = Space.gutter).padding(bottom = Space.l)) {
            SheetHeader("Mark")
            GroupCard {
                if (canScene) ListRow(Icons.Rounded.FormatQuote, "Quote and scene") { onDismiss(); SceneSaver.start(ctx, quote = true) }
                ListRow(Icons.Rounded.Schedule, "Just this moment") { onDismiss(); onMoment() }
                if (canScene) ListRow(Icons.Rounded.PhotoCamera, "Scene only") { onDismiss(); SceneSaver.start(ctx, quote = false) }
            }
        }
    }
}

/** Says each scene saved for movie [movieId] (any watch of the same film) in [snack], with Undo. */
@Composable
internal fun SceneNews(movieId: String, snack: SnackbarHostState) {
    val ctx = LocalContext.current
    LaunchedEffect(movieId) {
        SceneSaver.events.collect { e ->
            val film = MovieNote.watchesOf(Movies.store(ctx).movies.value, movieId).map { it.id }.ifEmpty { listOf(movieId) }
            if (e.movieId !in film) return@collect
            launch {
                snack.currentSnackbarData?.dismiss()
                val r = snack.showSnackbar(e.said, actionLabel = "Undo", duration = SnackbarDuration.Short)
                if (r == SnackbarResult.ActionPerformed) SceneSaver.undo(ctx, e)
            }
        }
    }
}

/** The picture of a saved scene on the phone, for Coil. */
private fun sceneModel(ctx: android.content.Context, path: String): String = Uri.fromFile(SceneSaver.localFile(ctx, path)).toString()

/**
 * The movie's saved scenes as a grid, two across, in movie order. Tap one to see it whole; hold one to share
 * or remove it. Nothing when it has none.
 */
@Composable
internal fun SceneGrid(m: Movie, onSay: (String) -> Unit) {
    val ctx = LocalContext.current
    val scenes = remember(m.quotes) { Scenes.of(m.quotes) }
    if (scenes.isEmpty()) return
    var open by remember { mutableStateOf<Pair<Highlight, String>?>(null) }
    var held by remember { mutableStateOf<Pair<Highlight, String>?>(null) }
    Column(Modifier.fillMaxWidth().padding(horizontal = Space.gutter)) {
        GroupLabel("Scenes", Modifier.padding(top = Space.m), trailing = "Hold one for more")
        for (row in scenes.chunked(2)) {
            Row(Modifier.fillMaxWidth().padding(vertical = Space.xs), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                for (sc in row) SceneTile(sc.first, sc.second, Modifier.weight(1f), onOpen = { open = sc }, onHold = { held = sc })
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
    open?.let { (h, p) -> SceneViewer(h, p, onDismiss = { open = null }) }
    held?.let { (h, p) ->
        SmoothSheet(onDismissRequest = { held = null }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(Modifier.navigationBarsPadding().padding(horizontal = Space.gutter).padding(bottom = Space.l)) {
                SheetHeader(if (h.startSec >= 0) "Scene at ${movieTime(h.startSec)}" else "Scene", m.label)
                GroupCard {
                    ListRow(Icons.Rounded.IosShare, "Share") { held = null; SceneSaver.share(ctx, p, m.label) }
                    ListRow(Icons.Rounded.DeleteOutline, "Remove") {
                        held = null
                        SceneSaver.remove(ctx, m.id, h.id, p)
                        onSay("Scene removed")
                    }
                }
            }
        }
    }
}

@Composable
private fun SceneTile(h: Highlight, path: String, modifier: Modifier, onOpen: () -> Unit, onHold: () -> Unit) {
    val ctx = LocalContext.current
    val label = if (h.startSec >= 0) movieTime(h.startSec) else ""
    Box(
        modifier.aspectRatio(16f / 9f).clip(RoundedCornerShape(Radius.thumb))
            .background(MaterialTheme.colorScheme.surfaceContainer).holdable(onHold, onOpen),
    ) {
        AsyncImage(sceneModel(ctx, path), if (h.picture) "Scene at $label" else h.text, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        if (label.isNotEmpty()) Text(
            label,
            Modifier.align(Alignment.BottomStart).padding(Space.xs).clip(CircleShape).background(Color.Black.copy(alpha = 0.55f))
                .padding(horizontal = Space.s, vertical = 2.dp),
            color = Color.White, style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = Tabular),
        )
    }
}

/** One scene, whole, on black, with its line and time under it. A tap anywhere closes it. */
@Composable
private fun SceneViewer(h: Highlight, path: String, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black).clickable(onClick = onDismiss), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                AsyncImage(sceneModel(ctx, path), if (h.picture) "Scene" else h.text, Modifier.fillMaxWidth(), contentScale = ContentScale.Fit)
                        val words = listOfNotNull(
                    h.text.takeIf { !h.picture && it.isNotBlank() }?.let { "\u201C$it\u201D" },
                    h.startSec.takeIf { it >= 0 }?.let { movieTime(it) },
                )
                for ((i, w) in words.withIndex()) Text(
                    w, Modifier.fillMaxWidth().padding(horizontal = Space.gutter).padding(top = if (i == 0) Space.l else Space.xs),
                    color = if (i == 0 && !h.picture) Color.White else Color.White.copy(alpha = 0.7f), textAlign = TextAlign.Center,
                    style = if (i == 0 && !h.picture) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}
