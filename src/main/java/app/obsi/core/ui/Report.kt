package app.obsi.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PriorityHigh
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What an import, restore or other big job did, line by line, so you can see if it worked.
 * Show one with [Reports.show] from anywhere; every Obsi app draws it from its theme.
 */
data class Report(val title: String, val lines: List<Line>, val summary: String = "") {
    enum class Kind { Done, Same, Warn, Failed }

    /** One fact: what happened to some of the things. */
    data class Line(val text: String, val kind: Kind = Kind.Done)

    /** How it went over all: failed if anything failed, a warning if anything was missed. */
    val outcome: Kind get() = when {
        lines.any { it.kind == Kind.Failed } -> if (lines.any { it.kind == Kind.Done }) Kind.Warn else Kind.Failed
        lines.any { it.kind == Kind.Warn } -> Kind.Warn
        lines.all { it.kind == Kind.Same } && lines.isNotEmpty() -> Kind.Same
        else -> Kind.Done
    }

    /** Builds a report a line at a time. Lines with a count of 0 are left out. */
    class Builder(private val title: String) {
        private val lines = ArrayList<Line>()
        var summary = ""
        fun done(text: String) = apply { lines += Line(text, Kind.Done) }
        fun same(text: String) = apply { lines += Line(text, Kind.Same) }
        fun warn(text: String) = apply { lines += Line(text, Kind.Warn) }
        fun failed(text: String) = apply { lines += Line(text, Kind.Failed) }
        fun line(n: Int, kind: Kind, text: (Int) -> String) = apply { if (n > 0) lines += Line(text(n), kind) }
        fun build() = Report(title, lines, summary)
    }

    companion object {
        fun build(title: String, block: Builder.() -> Unit) = Builder(title).apply(block).build()

        /** "1 book", "3 books". */
        fun count(n: Int, one: String, many: String = one + "s") = "$n ${if (n == 1) one else many}"
    }
}

/** The report showing now. One at a time; a new one takes the place of the old. */
object Reports {
    private val _now = MutableStateFlow<Report?>(null)
    val now: StateFlow<Report?> = _now.asStateFlow()
    fun show(r: Report) { _now.value = r }
    fun dismiss() { _now.value = null }
}

/** Draws [Reports.now]. Each app's theme has one, so no screen needs its own. */
@Composable
fun ReportHost() {
    val r by Reports.now.collectAsState()
    r?.let { ReportDialog(it) { Reports.dismiss() } }
}

@Composable
fun ReportDialog(report: Report, onDismiss: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val (icon, tint, wash) = look(report.outcome)
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Box(Modifier.size(48.dp).clip(CircleShape).background(wash), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = tint)
            }
        },
        title = { Text(report.title) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (report.summary.isNotBlank()) Text(report.summary, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(scheme.surfaceContainerHighest).padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    report.lines.forEach { l ->
                        val (i, t, w) = look(l.kind)
                        Row(verticalAlignment = Alignment.Top) {
                            Box(Modifier.padding(top = 1.dp).size(20.dp).clip(CircleShape).background(w), contentAlignment = Alignment.Center) {
                                Icon(i, null, Modifier.size(14.dp), tint = t)
                            }
                            Spacer(Modifier.width(10.dp))
                            Text(l.text, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    if (report.lines.isEmpty()) Text("Nothing to do.", style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("OK") } },
    )
}

@Composable
private fun look(k: Report.Kind): Triple<androidx.compose.ui.graphics.vector.ImageVector, Color, Color> {
    val s = MaterialTheme.colorScheme
    return when (k) {
        Report.Kind.Done -> Triple(Icons.Rounded.Check, s.primary, s.primary.copy(alpha = 0.14f))
        Report.Kind.Same -> Triple(Icons.Rounded.Remove, s.onSurfaceVariant, s.onSurfaceVariant.copy(alpha = 0.14f))
        Report.Kind.Warn -> Triple(Icons.Rounded.PriorityHigh, s.tertiary, s.tertiary.copy(alpha = 0.16f))
        Report.Kind.Failed -> Triple(Icons.Rounded.Close, s.error, s.error.copy(alpha = 0.14f))
    }
}

