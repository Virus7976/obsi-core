@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.obsi.core.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Hearing
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.obsi.core.data.Cue
import app.obsi.core.movie.Hearing
import app.obsi.core.movie.MediaNow
import app.obsi.core.movie.MovieClock
import app.obsi.core.movie.MovieListenService
import app.obsi.core.movie.MovieLineUp
import app.obsi.core.movie.MovieMarker
import app.obsi.core.movie.MovieSync
import app.obsi.core.movie.Movies
import app.obsi.core.movie.SyncListen
import app.obsi.core.movie.movieTime

/**
 * Syncing the words with the movie. A player on this phone keeps them in time by itself. On a TV, Sync
 * now listens for a few seconds and finds the line being said. By hand: Words too early / too late moves
 * them half a second, and a line you just heard, found by a few of its words, becomes now.
 */
@Composable
fun LineUpSheet(movieId: String, cues: List<Cue>, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val st = Movies.store(ctx)
    val movies by st.movies.collectAsState()
    val m = movies.firstOrNull { it.id == movieId } ?: run { onDismiss(); return }
    var query by remember { mutableStateOf("") }
    var setTime by remember { mutableStateOf(false) }
    var said by remember { mutableStateOf<String?>(null) }
    val hits = remember(query, cues) { MovieLineUp.find(cues, query) }
    val scheme = MaterialTheme.colorScheme
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val resumed = rememberResumeTick()
    val playerPlace = remember(resumed, m.player, m.mode) {
        m.mode == Movies.PHONE && m.player.isNotBlank() && MediaNow.place(ctx, m.player)?.givesPlace == true
    }
    val listening by SyncListen.busy.collectAsState()
    val syncNow = rememberSyncNow(movieId) { said = it }
    fun move(by: Double) { st.edit(m.id) { MovieSync.nudge(it, by) }; MovieMarker.show(ctx) }
    val moved = MovieSync.movedWords(m)
    SmoothSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(
            Modifier.imePadding().navigationBarsPadding().padding(horizontal = Space.gutter).padding(bottom = Space.l),
            verticalArrangement = Arrangement.spacedBy(Space.m),
        ) {
            SheetHeader("Sync the words", if (listening) "Listening…" else said ?: MovieSync.status(m, playerPlace, System.currentTimeMillis()))
            if (syncNow != null) GroupCard {
                ListRow(
                    if (listening) "Listening…" else "Sync now",
                    "Listens for ${MovieSync.CLIP_SEC} seconds, then the mic goes off",
                    Icons.Rounded.Hearing, onClick = if (listening) null else syncNow,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalAlignment = Alignment.CenterVertically) {
                // Words too early: they wait a little longer. Too late: they come a little sooner.
                PillButton("Words too early", onClick = { move(MovieSync.STEP) }, Modifier.weight(1f), tone = PillTone.Quiet)
                PillButton("Words too late", onClick = { move(-MovieSync.STEP) }, Modifier.weight(1f), tone = PillTone.Quiet)
            }
            if (moved.isBlank()) Text(
                "Each tap moves the words half a second.", Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
            ) else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                Text(moved, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                Text(
                    "Undo",
                    Modifier.clickable(onClickLabel = "Undo the moves") {
                        st.edit(m.id) { MovieSync.nudge(it, (if (it.syncedAt > 0) it.syncShift else 0.0) - it.shiftSec) }
                        MovieMarker.show(ctx)
                    }.padding(horizontal = Space.m, vertical = Space.s),
                    style = MaterialTheme.typography.labelLarge, color = scheme.primary,
                )
            }
            if (kotlin.math.abs(m.subRate - 1.0) > 0.0005) Caption("These subtitles were made for another frame rate. Their speed is fixed to match.")
            if (m.mode != Movies.PHONE) GroupCard {
                ListRow("Set the time", movieTime(MovieClock.now(m)), Icons.Rounded.Schedule, onClick = { setTime = true })
            }
            CapsLabel("Find a line you just heard")
            SearchField(query, { query = it }, "Type a few words")
            if (query.trim().length >= 2 && hits.isEmpty()) Caption("No line has those words. Try fewer words.")
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                items(hits, key = { it }) { i ->
                    val c = cues[i]
                    Row(
                        Modifier.fillMaxWidth().clickable {
                            st.edit(m.id) { MovieSync.tapped(it, c.start, System.currentTimeMillis()) }
                            MovieMarker.show(ctx)
                            onDismiss()
                        }.padding(vertical = Space.s),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(movieTime((c.start + m.shiftSec).coerceAtLeast(0.0)), Modifier.width(64.dp), style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = Tabular), color = scheme.onSurfaceVariant)
                        Text(c.text.replace(Regex("<[^>]+>"), "").replace('\n', ' '), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            if (hits.isEmpty() && query.isBlank()) Box(Modifier.fillMaxWidth()) {
                Caption("Or tap any line on the words page right after you hear it. That line becomes now.")
            }
        }
    }
    if (setTime) TimeSheet(
        "Where is the movie now?", MovieClock.now(m),
        onDismiss = { setTime = false },
        onSave = {
            MovieMarker.setClock(ctx, m.id, it)
            st.edit(m.id) { x -> MovieSync.timeSet(x, System.currentTimeMillis()) }
        },
        caption = "Look at the player's time, then turn the wheels to match.",
    )
}

/**
 * Sync now, ready to tap: asks for the microphone first, saying once in plain words what it is for. Null
 * when this phone cannot turn speech into words or the movie has no subtitles. [say] hears how it went.
 */
@Composable
internal fun rememberSyncNow(movieId: String, say: (String) -> Unit): (() -> Unit)? {
    val ctx = LocalContext.current
    val resumed = rememberResumeTick()
    val can = remember(resumed, movieId) { Hearing.ready(ctx) && MovieMarker.cues(ctx, movieId).isNotEmpty() }
    var asking by remember { mutableStateOf(false) }
    val prefs = remember { ctx.getSharedPreferences("obsi-movie", android.content.Context.MODE_PRIVATE) }
    fun go() = SyncListen.start(ctx, movieId) { say(SyncListen.said(it)) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) go() else say("The mic is off for this app. You can still tap a line you just heard.")
    }
    if (asking) MicAskSheet(
        onDismiss = { asking = false },
        onAllow = {
            asking = false
            prefs.edit().putBoolean("micTold", true).apply()
            ask.launch(Manifest.permission.RECORD_AUDIO)
        },
    )
    if (!can) return null
    return {
        when {
            MovieListenService.canListen(ctx) -> go()
            prefs.getBoolean("micTold", false) -> ask.launch(Manifest.permission.RECORD_AUDIO)
            else -> { asking = true }
        }
    }
}

/** Said once, before the phone asks for the microphone: what listening does, and what it never does. */
@Composable
private fun MicAskSheet(onDismiss: () -> Unit, onAllow: () -> Unit) {
    SmoothSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        ChoiceStep(
            "Sync by listening",
            "To find the line being said, the app listens for ${MovieSync.CLIP_SEC} seconds, then turns the mic off. " +
                "The words are worked out on this phone when it can, and the sound is never kept.",
            onDismiss,
            "Allow the mic" to onAllow,
            "Not now" to onDismiss,
        )
    }
}
