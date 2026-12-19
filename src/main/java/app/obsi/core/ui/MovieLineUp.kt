@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.obsi.core.ui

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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.obsi.core.data.Cue
import app.obsi.core.movie.MovieClock
import app.obsi.core.movie.MovieLineUp
import app.obsi.core.movie.MovieMarker
import app.obsi.core.movie.Movies
import app.obsi.core.movie.movieTime

/**
 * Lines the words up with the movie. Type a few words of a line you see on screen, tap it, and the
 * words jump there. Or nudge them a little, earlier or later. On a TV the clock can also be set by hand.
 */
@Composable
fun LineUpSheet(movieId: String, cues: List<Cue>, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val st = Movies.store(ctx)
    val movies by st.movies.collectAsState()
    val m = movies.firstOrNull { it.id == movieId } ?: run { onDismiss(); return }
    var query by remember { mutableStateOf("") }
    var setTime by remember { mutableStateOf(false) }
    val hits = remember(query, cues) { MovieLineUp.find(cues, query) }
    val scheme = MaterialTheme.colorScheme
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    fun shown(v: Double) = when {
        kotlin.math.abs(v) < 0.05 -> "Words match the subtitle file"
        v > 0 -> "Words ${"%.1f".format(v)} s later"
        else -> "Words ${"%.1f".format(-v)} s earlier"
    }
    SmoothSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(
            Modifier.imePadding().navigationBarsPadding().padding(horizontal = Space.gutter).padding(bottom = Space.l),
            verticalArrangement = Arrangement.spacedBy(Space.m),
        ) {
            SheetHeader("Line up the words", shown(m.shiftSec))
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalAlignment = Alignment.CenterVertically) {
                PillButton("2 s earlier", onClick = { st.edit(m.id) { MovieLineUp.nudge(it, -2.0) } }, Modifier.weight(1f), tone = PillTone.Quiet)
                PillButton("2 s later", onClick = { st.edit(m.id) { MovieLineUp.nudge(it, 2.0) } }, Modifier.weight(1f), tone = PillTone.Quiet)
            }
            if (m.mode != Movies.PHONE) GroupCard {
                ListRow("Set the time", movieTime(MovieClock.now(m)), onClick = { setTime = true })
            }
            CapsLabel("Find a line you see now")
            SearchField(query, { query = it }, "Type a few words")
            if (query.trim().length >= 2 && hits.isEmpty()) Caption("No line has those words. Try fewer words.")
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                items(hits, key = { it }) { i ->
                    val c = cues[i]
                    Row(
                        Modifier.fillMaxWidth().clickable {
                            val now = MovieClock.now(st.get(m.id) ?: m)
                            st.edit(m.id) { MovieLineUp.seen(it, c.start, now) }
                            MovieMarker.show(ctx)
                            onDismiss()
                        }.padding(vertical = Space.s),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(movieTime(c.start + m.shiftSec), Modifier.width(64.dp), style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = Tabular), color = scheme.onSurfaceVariant)
                        Text(c.text.replace(Regex("<[^>]+>"), "").replace('\n', ' '), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            if (hits.isEmpty() && query.isBlank()) Box(Modifier.fillMaxWidth()) {
                Caption("Tap a line when it is on screen. The words jump to it.")
            }
        }
    }
    if (setTime) TimeSheet(
        "Where is the movie now?", MovieClock.now(m),
        onDismiss = { setTime = false }, onSave = { MovieMarker.setClock(ctx, m.id, it) },
        caption = "Look at the player's time, then turn the wheels to match.",
    )
}
