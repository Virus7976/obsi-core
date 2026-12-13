package app.obsi.core.ui

import android.Manifest
import android.content.Context
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.obsi.core.Jobs

/**
 * The app's card for long jobs, over every screen: what it is doing and how far, then what it did.
 * Each app draws it once, last inside its root, so it sits on top. The same jobs show as notifications.
 */
@Composable
fun JobsBar(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val jobs by Jobs.all.collectAsState()
    // A card you closed stays closed until its job changes state: closed while running, it comes back to say it is done.
    val hidden = remember { mutableStateMapOf<String, Jobs.State>() }
    val shown = jobs.filter { hidden[it.tag] != it.state }.takeLast(2)
    val more = jobs.count { it.state == Jobs.State.Running && hidden[it.tag] != it.state } - shown.count { it.state == Jobs.State.Running }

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

    AnimatedVisibility(
        visible = shown.isNotEmpty(),
        enter = slideInVertically { -it } + fadeIn(),
        exit = slideOutVertically { -it } + fadeOut(),
        modifier = modifier.statusBarsPadding().padding(horizontal = 12.dp, vertical = 6.dp).widthIn(max = 560.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            shown.forEach { job ->
                JobCard(job) {
                    hidden[job.tag] = job.state
                    if (job.state != Jobs.State.Running) Jobs.dismiss(job.tag)
                }
            }
            if (more > 0) Text(
                if (more == 1) "1 more job running" else "$more more jobs running",
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp),
            )
        }
    }
}

@Composable
private fun JobCard(job: Jobs.Job, onClose: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = scheme.surfaceContainerHighest,
        shadowElevation = 6.dp,
        modifier = Modifier.fillMaxWidth().animateContentSize(),
    ) {
        Column(Modifier.padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                    when (job.state) {
                        Jobs.State.Running -> {
                            val f = job.fraction
                            if (f != null) CircularProgressIndicator(progress = { f }, modifier = Modifier.size(20.dp), strokeWidth = 2.5.dp)
                            else CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.5.dp)
                        }
                        Jobs.State.Done -> Icon(Icons.Rounded.CheckCircle, "Done", tint = scheme.primary)
                        Jobs.State.Failed -> Icon(Icons.Rounded.ErrorOutline, "Did not work", tint = scheme.error)
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        job.title, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        job.step, style = MaterialTheme.typography.bodySmall,
                        color = if (job.state == Jobs.State.Failed) scheme.error else scheme.onSurfaceVariant,
                        maxLines = if (job.state == Jobs.State.Running) 2 else 4, overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = onClose) {
                    Icon(Icons.Rounded.Close, if (job.state == Jobs.State.Running) "Hide. It keeps going." else "Close", tint = scheme.onSurfaceVariant)
                }
            }
            if (job.state == Jobs.State.Running) {
                val f = job.fraction
                Spacer(Modifier.size(6.dp))
                Box(Modifier.padding(end = 12.dp)) {
                    if (f != null) LinearProgressIndicator(progress = { f }, modifier = Modifier.fillMaxWidth())
                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
        }
    }
}
