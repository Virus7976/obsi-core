package app.obsi.core.export

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DriveFileRenameOutline
import androidx.compose.material.icons.rounded.RadioButtonChecked
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SaveAs
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.obsi.core.ui.DrawerMenu
import app.obsi.core.ui.MenuDivider
import app.obsi.core.ui.MenuItem
import app.obsi.core.ui.MenuLabel
import app.obsi.core.ui.Space
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/*
 * Picking several rows of one group in the Save and share sheet (every clip, every chapter, every highlight file),
 * and the options of one row. The same in every Obsi app, because every app's sheet is core's ExportPanel:
 * - "Select" on a group with two or more files turns on ticks; "All" picks the whole group.
 * - "Save N" saves the picked files together: one job, one ring, one notification, Cancel while it runs.
 *   "Share" sends them as one zip.
 * - Holding a row opens its options, grown from that row: Save as, Rename, nudge a clip's start and end, Select.
 */

/** One run that saves every row of [rows] to Downloads/Obsi/<App>, one file each, as one job with one ring. */
internal fun batchSave(title: String, group: String, rows: List<ExportOption>): ExportOption =
    ExportOption.action("batch-$group", "$title: ${rows.size} files", "", Icons.Rounded.Download, group) { ctx ->
        val report = currentCoroutineContext()[ExportProgress]?.report ?: { _: Float -> }
        rows.forEachIndexed { i, r ->
            // Cancel stops before the next file, not only inside one that checks.
            currentCoroutineContext().ensureActive()
            ExportSave.toDownloads(ctx, r.fileName(title), r.mime) { out -> r.write(ctx, out) { p -> report((i + p.coerceIn(0f, 1f)) / rows.size) } }
            report((i + 1f) / rows.size)
        }
        "Saved ${rows.size} files to ${ExportSave.shownFolder()}"
    }

/** The picked [rows] as one zip, to share them together or to save them where you pick. */
internal fun batchZip(title: String, group: String, rows: List<ExportOption>): ExportOption =
    ExportOption.zip("batch-$group-zip", "${rows.size} files (zip)", "", name = "$title $group", group = group) { ctx ->
        val used = HashSet<String>()
        rows.map { r ->
            // Two rows with the same file name would overwrite each other in the zip: the second gets "(2)".
            var name = r.fileName(title)
            var n = 2
            while (!used.add(name)) { name = r.fileName(title).replaceFirst(Regex("(\\.[^.]+)?$"), " ($n)$1"); n++ }
            ExportZip.Entry(name) { out -> r.write(ctx, out) { } }
        }
    }

/** The bar under a group while you pick: how many, Share them as a zip, Save them, or Cancel while they save. */
@Composable
internal fun PickBar(
    count: Int, run: ExportJobs.Run?, onSave: () -> Unit, onShare: () -> Unit, onCancel: () -> Unit, onDone: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val running = run?.state == ExportJobs.State.Running
    Row(
        Modifier.fillMaxWidth().padding(start = Space.xs, top = Space.s),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        Text(
            when {
                running -> run?.progress?.takeIf { it > 0f }?.let { "Saving ${(it * 100).toInt()}%" } ?: "Saving…"
                run?.state == ExportJobs.State.Done -> run?.message.orEmpty()
                run?.state == ExportJobs.State.Failed -> run?.message.orEmpty()
                count == 0 -> "Tap the ones you want"
                else -> "$count picked"
            },
            Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
            color = if (run?.state == ExportJobs.State.Failed) scheme.error else scheme.onSurfaceVariant, maxLines = 2,
        )
        if (running) TextButton(onClick = onCancel) { Text("Cancel") }
        else {
            TextButton(onClick = onDone) { Text("Done") }
            IconButton(onClick = onShare, enabled = count > 0) { Icon(Icons.Rounded.Share, "Share the picked ones") }
            FilledTonalButton(onClick = onSave, enabled = count > 0) {
                Icon(Icons.Rounded.Download, null)
                Spacer(Modifier.width(6.dp))
                Text(if (count > 0) "Save $count" else "Save")
            }
        }
    }
}

/**
 * The options of one row, in a menu grown from the row you held. [onSaveAs] picks the place, [onRename] asks for a
 * name, [onRetime] moves a clip's start or end ([ExportOption.span]), [onSelect] starts picking in its group.
 * [qualities] (the ones the source offers, [quality] ticked) come first: picking one remakes the row in it and
 * makes it the default next time ([onQuality]).
 */
@Composable
internal fun RowOptions(
    o: ExportOption, open: Boolean, onClose: () -> Unit,
    onSaveAs: (() -> Unit)?, onRename: (() -> Unit)?, onRetime: ((Double, Double) -> Unit)?, onSelect: (() -> Unit)?,
    qualities: List<String> = emptyList(), quality: String? = null, onQuality: (String) -> Unit = {},
) {
    DrawerMenu(expanded = open, onDismissRequest = onClose) {
        if (qualities.size >= 2) {
            MenuLabel("Quality")
            qualities.forEach { q ->
                MenuItem(
                    text = { Text(q) },
                    leadingIcon = { Icon(if (q == quality) Icons.Rounded.RadioButtonChecked else Icons.Rounded.RadioButtonUnchecked, null) },
                    onClick = { onClose(); if (q != quality) onQuality(q) },
                )
            }
            MenuDivider()
        }
        if (onSaveAs != null) MenuItem(text = { Text("Save as…") }, leadingIcon = { Icon(Icons.Rounded.SaveAs, null) }, onClick = { onClose(); onSaveAs() })
        if (onRename != null) MenuItem(text = { Text("Rename…") }, leadingIcon = { Icon(Icons.Rounded.DriveFileRenameOutline, null) }, onClick = { onClose(); onRename() })
        val span = o.span
        if (span != null && onRetime != null) {
            val (from, to) = span
            MenuDivider()
            MenuLabel("${ExportNames.clock(from)} to ${ExportNames.clock(to)}")
            // The menu stays open, so a few taps nudge it a few seconds.
            MenuItem(text = { Text("Start 1 s earlier") }, leadingIcon = { Icon(Icons.Rounded.SkipPrevious, null) }, enabled = from > 0.0, onClick = { onRetime((from - 1).coerceAtLeast(0.0), to) })
            MenuItem(text = { Text("Start 1 s later") }, leadingIcon = { Icon(Icons.Rounded.SkipNext, null) }, enabled = to - from > 2.0, onClick = { onRetime(from + 1, to) })
            MenuItem(text = { Text("End 1 s earlier") }, leadingIcon = { Icon(Icons.Rounded.SkipPrevious, null) }, enabled = to - from > 2.0, onClick = { onRetime(from, to - 1) })
            MenuItem(text = { Text("End 1 s later") }, leadingIcon = { Icon(Icons.Rounded.SkipNext, null) }, onClick = { onRetime(from, to + 1) })
        }
        if (onSelect != null) {
            MenuDivider()
            MenuItem(text = { Text("Select several") }, leadingIcon = { Icon(Icons.Rounded.CheckCircle, null) }, onClick = { onClose(); onSelect() })
        }
    }
}

/**
 * Asks for a file name, starting from [start] (the last rename's pattern applied, so one tap repeats it) or else
 * [current]. Empty or unchanged keeps the old one.
 */
@Composable
internal fun RenameDialog(current: String, onDismiss: () -> Unit, start: String? = null, onName: (String) -> Unit) {
    var text by remember { mutableStateOf(start ?: current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Name the file") },
        text = {
            OutlinedTextField(
                text, { text = it.take(120) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            )
        },
        confirmButton = { TextButton(onClick = { val t = text.trim(); if (t.isNotEmpty() && t != current) onName(t); onDismiss() }) { Text("Use this name") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
