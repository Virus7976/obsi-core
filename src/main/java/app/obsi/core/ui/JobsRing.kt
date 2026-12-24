package app.obsi.core.ui

import android.Manifest
import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.obsi.core.Jobs

/*
 * Long jobs (making context, linking past items) show on the reader's ⋮, not as a card over the page:
 * a ring round ⋮ fills as they go ([JobsRing]), and the menu it opens says what they are ([JobsMenuRows]).
 * The same jobs also show as notifications.
 */

/** The jobs running now. */
@Composable
private fun runningJobs(): List<Jobs.Job> {
    val jobs by Jobs.all.collectAsState()
    return jobs.filter { it.state == Jobs.State.Running }
}

/** How far the running jobs are, all together, 0..1. Null when any of them cannot say. */
private fun overall(running: List<Jobs.Job>): Float? {
    val parts = running.map { if (it.total > 0) (it.done.toFloat() / it.total).coerceIn(0f, 1f) else null }
    if (parts.isEmpty() || parts.any { it == null }) return null
    return parts.sumOf { it!!.toDouble() }.toFloat() / parts.size
}

/** What a button shows about the running jobs: [ring] while any run, filled to [progress] (null = whole ring). */
data class JobsMark(val ring: Boolean, val progress: Float?, val said: String)

/** The running jobs as a [JobsMark], for a button that is not the reader's ⋮, like Settings on Home. */
@Composable
fun rememberJobsMark(): JobsMark {
    val running = runningJobs()
    return JobsMark(running.isNotEmpty(), overall(running), jobsText(running))
}

/** The job running now, or how many. Empty when none run. */
private fun jobsText(running: List<Jobs.Job>): String = when (running.size) {
    0 -> ""
    1 -> running[0].step.ifBlank { running[0].title }
    else -> "${running.size} jobs running"
}

/**
 * A ring round a button (the reader's ⋮) while a long job runs, filling as it goes; a whole ring when it cannot
 * say how far. [diameter] is a little wider than the time ring (34dp), so both can show at once.
 * [ready]: something is waiting for you behind the button (an analysis to review): a whole ring with no job running.
 */
@Composable
fun JobsRing(
    modifier: Modifier = Modifier,
    diameter: Dp = 40.dp,
    color: Color = MaterialTheme.colorScheme.primary,
    ready: Boolean = false,
    content: @Composable () -> Unit,
) {
    val running = runningJobs()
    val text = jobsText(running).ifEmpty { if (ready) "Ready to review" else "" }
    StateRing(
        visible = running.isNotEmpty() || ready,
        progress = if (running.isNotEmpty()) overall(running) else null,
        modifier = modifier.semantics { if (text.isNotEmpty()) stateDescription = text },
        color = color,
        diameter = diameter,
        content = content,
    )
}

/** Rows at the top of the ⋮ menu for the jobs running now, so the ring on ⋮ says what it is. Nothing when none run. */
@Composable
fun JobsMenuRows() {
    val running = runningJobs()
    if (running.isEmpty()) return
    val scheme = MaterialTheme.colorScheme
    running.takeLast(3).forEach { job ->
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = Space.s).padding(horizontal = 16.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(22.dp), contentAlignment = Alignment.Center) {
                val f = if (job.total > 0) (job.done.toFloat() / job.total).coerceIn(0f, 1f) else null
                if (f != null) CircularProgressIndicator(progress = { f }, modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                else CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    job.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp, letterSpacing = 0.sp, lineHeight = 20.sp),
                )
                if (job.step.isNotBlank()) Text(
                    job.step, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
                )
            }
        }
    }
    val more = running.size - 3
    if (more > 0) Text(
        if (more == 1) "1 more running" else "$more more running",
        Modifier.padding(start = Space.xl, end = Space.xl, bottom = Space.xs),
        style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
    )
    MenuDivider()
}

/**
 * Drawn once at each app's root; it shows nothing on the page. It asks for the notification permission the first
 * time a job you started needs it, and says once, in a short toast, when a job did not work.
 */
@Composable
fun JobsWatch() {
    val ctx = LocalContext.current
    // The notification needs a yes on Android 13 and up. Asked once, the first time a job you started needs it.
    val ask by Jobs.askPermission.collectAsState()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(ask) {
        if (!ask) return@LaunchedEffect
        Jobs.askPermission.value = false
        val p = ctx.getSharedPreferences("obsi_jobs", Context.MODE_PRIVATE)
        if (Build.VERSION.SDK_INT >= 33 && !p.getBoolean("asked", false)) {
            p.edit().putBoolean("asked", true).apply()
            launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    // A failed job is said once, then left to its notification. Keyed by tag and time so a retry that fails says it again.
    val told = remember { HashSet<Pair<String, Long>>() }
    LaunchedEffect(Unit) {
        Jobs.all.collect { list ->
            list.filter { it.state == Jobs.State.Failed && told.add(it.tag to it.at) }.forEach { job ->
                val why = job.step.ifBlank { "It did not work." }
                Toast.makeText(ctx, "${job.title}: $why", Toast.LENGTH_LONG).show()
            }
        }
    }
}
