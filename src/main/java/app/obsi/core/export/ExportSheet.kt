package app.obsi.core.export

/*
 * One call, in an item's ⋮ menu (or a library row's hold menu, or the highlights screen):
 *
 *     var exporting by remember { mutableStateOf(false) }
 *     val origin = rememberSheetOrigin()                       // on the ⋮ button: Modifier.sheetOrigin(origin)
 *     MenuRow("Save and share…") { exporting = true }
 *     if (exporting) {
 *         val doc = remember(item) { ExportDoc(title = item.title, author = item.author, url = item.url, kind = "article",
 *             app = "ObsiRead", blocks = ExportDoc.blocksFromHtml(item.html, item.url),
 *             highlights = item.highlights.map { ExportDoc.Mark.of(it, place = placeOf(it)) }, tags = item.tags).markBody() }
 *         ExportSheet(
 *             title = item.title,
 *             options = ExportOption.document(doc) +
 *                 ExportOption.document(doc.onlyHighlights(), group = "Highlights only", prefix = "hl-") +
 *                 ExportOption.obsi(ObsiFile.Item(app = ObsiFile.appKey(ObsiApp.Read), kind = "article", id = item.id,
 *                     url = item.url, title = item.title, place = ObsiFile.Place(word = item.word), highlights = item.highlights)) +
 *                 ExportOption.action("obsidian", "Note in Obsidian", "Saves the note to Obsi/ObsiRead", Icons.Rounded.Diamond, group = "Obsi") { ctx ->
 *                     clipToVault(ctx, item); "Saved to Obsidian" },
 *             onDismiss = { exporting = false },
 *             origin = origin,
 *         )
 *     }
 *
 * Tap a row: it saves to Downloads/Obsi/<App> in the background (a ring round its icon shows how far; the sheet may
 * close). Tap the share icon: it makes the file and opens the share sheet. Hold a row: Save as (pick the place).
 * Once saved, a tap opens the file. A running row's share icon turns into Cancel.
 */

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.obsi.core.ui.Section
import app.obsi.core.ui.SheetHeader
import app.obsi.core.ui.SheetOrigin
import app.obsi.core.ui.SmoothSheet
import app.obsi.core.ui.Space
import app.obsi.core.ui.groupGap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The one Save and share sheet of every Obsi app: [options] as rows, grouped by [ExportOption.group], each one tap to
 * save to Downloads/Obsi/<App>, its share icon to send, a hold to Save as. Long jobs run in the background
 * ([ExportJobs]) and show on their row as a ring round the icon, so the sheet can close while a video downloads.
 *
 * Not the older [app.obsi.core.ui.ExportSheet] (the highlights and lists chooser with Include boxes): this is the
 * per-item sheet. Both can live in one app; import this one by its full name or with an alias if both are used in one
 * file.
 *
 * @param title the item's title. The header shows it under [heading], and it names the files of rows with no
 *   [ExportOption.name].
 * @param options the rows. Their [ExportOption.id]s must differ.
 * @param onDismiss closes the sheet. Runs keep going after it closes.
 * @param heading the sheet's name, over the title.
 * @param origin the button the sheet grows from and goes back into (put `Modifier.sheetOrigin(origin)` on it).
 */
@Composable
fun ExportSheet(
    title: String,
    options: List<ExportOption>,
    onDismiss: () -> Unit,
    heading: String = "Save and share",
    origin: SheetOrigin? = null,
) {
    SmoothSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false), origin = origin) {
        ExportPanel(title, options, heading = heading)
    }
}

/**
 * What [ExportSheet] shows, without the sheet round it: for a deeper step inside another sheet (with [onBack], a back
 * arrow in the header), or a page of its own.
 */
@Composable
fun ExportPanel(
    title: String,
    options: List<ExportOption>,
    heading: String = "Save and share",
    onBack: (() -> Unit)? = null,
) {
    val ctx = LocalContext.current
    // The row waiting on the system file picker (hold = Save as), and the picker itself.
    val waiting = remember { mutableStateOf<ExportOption?>(null) }
    val contract = remember { SaveAsFile() }
    val picker = rememberLauncherForActivityResult(contract) { uri ->
        val o = waiting.value ?: return@rememberLauncherForActivityResult
        waiting.value = null
        if (uri != null) ExportJobs.save(ctx, key(title, o), o, o.fileName(title), to = uri)
    }
    val saveAs: (ExportOption) -> Unit = { o ->
        waiting.value = o
        contract.mime = o.mime
        runCatching { picker.launch(o.fileName(title)) }.onFailure {
            waiting.value = null
            Toast.makeText(ctx, "This phone has no app to pick a place.", Toast.LENGTH_SHORT).show()
        }
    }

    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = Space.l),
    ) {
        SheetHeader(heading, subtitle = title.ifBlank { null }, onBack = onBack)
        if (options.isEmpty()) {
            Text(
                "Nothing to save here yet.", Modifier.padding(horizontal = Space.xl, vertical = Space.l),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@Column
        }
        val groups = options.groupBy { it.group }
        groups.entries.forEachIndexed { gi, (group, rows) ->
            val footer = if (gi == groups.size - 1) footerText() else null
            if (group.isBlank()) {
                Column(Modifier.padding(horizontal = Space.gutter, vertical = Space.s)) {
                    app.obsi.core.ui.GroupCard { rows.forEach { ExportRow(title, it, saveAs) } }
                    if (footer != null) FooterLine(footer)
                }
            } else Section(group, footer = footer) { rows.forEach { ExportRow(title, it, saveAs) } }
        }
    }
}

@Composable
private fun FooterLine(text: String) = Text(
    text, Modifier.padding(start = Space.xs, end = Space.xs, top = Space.s),
    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
)

private fun footerText() = if (ExportSave.canSaveToDownloads) "Tap to save in ${ExportSave.shownFolder()}. Hold to pick the place."
    else "Tap to pick where to save it."

/** The key a row's runs go by: the item and the row, so two items' "MP4" rows never mix. */
private fun key(title: String, o: ExportOption) = "$title|${o.id}"

/** One row: icon (with the ring while it runs), name, the line under it, and Share or Cancel at the end. */
@Composable
private fun ExportRow(title: String, o: ExportOption, saveAs: (ExportOption) -> Unit) {
    val ctx = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val k = key(title, o)
    val runs by ExportJobs.runs.collectAsState()
    val run = runs[k]
    val size by produceState(o.size, o.id) {
        if (value != null) return@produceState
        value = withContext(Dispatchers.IO) {
            o.measureLine?.let { m -> runCatching { m() }.getOrNull() }
                ?: o.measure?.let { m -> runCatching { m() }.getOrNull()?.let { ExportNames.size(it) } }
        }
    }
    val running = run?.state == ExportJobs.State.Running
    val opensFile = run?.state == ExportJobs.State.Done && run.uri != null && run.where !is ExportJobs.Where.Share

    val line = when {
        run == null -> listOfNotNull(o.about.takeIf { it.isNotBlank() }, size).joinToString(" · ")
        running -> {
            val verb = when (run.where) { ExportJobs.Where.Share -> "Making"; ExportJobs.Where.Action -> "Working"; else -> "Saving" }
            run.progress?.takeIf { it > 0f }?.let { "$verb ${(it * 100).toInt()}%" } ?: "$verb…"
        }
        run.state == ExportJobs.State.Failed -> "${run.message} Tap to try again."
        opensFile -> "${run.message.trimEnd('.', ' ')}. Tap to open."
        else -> run.message.ifBlank { o.about }
    }

    val click: () -> Unit = {
        when {
            running -> Unit
            opensFile -> if (!ExportSave.open(ctx, run!!.uri!!, o.mime)) {
                Toast.makeText(ctx, "Could not open it. It may have been moved.", Toast.LENGTH_SHORT).show()
                ExportJobs.forget(k)
            }
            o.isAction -> ExportJobs.act(ctx, k, o)
            ExportSave.canSaveToDownloads -> ExportJobs.save(ctx, k, o, o.fileName(title))
            else -> saveAs(o)
        }
    }
    val share: () -> Unit = {
        val made = run?.takeIf { it.state == ExportJobs.State.Done }?.uri
        if (made != null) {
            if (!ExportSave.share(ctx, made, o.mime, o.fileName(title))) ExportJobs.share(ctx, k, o, o.fileName(title))
        } else ExportJobs.share(ctx, k, o, o.fileName(title))
    }

    Row(
        Modifier.fillMaxWidth().groupGap().heightIn(min = 64.dp)
            .combinedClickable(
                onClickLabel = when { opensFile -> "Open"; o.isAction -> o.label; else -> "Save" },
                onLongClickLabel = if (o.isAction || running) null else "Save as",
                onLongClick = if (o.isAction || running) null else ({ saveAs(o) }),
                onClick = click,
            )
            .semantics { if (running) stateDescription = line }
            .padding(start = Space.l, end = if (o.isAction) Space.l else Space.xs, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowIcon(o, run)
        Spacer(Modifier.width(Space.l))
        Column(Modifier.weight(1f)) {
            Text(o.label, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (line.isNotBlank()) Text(
                line, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium,
                color = if (run?.state == ExportJobs.State.Failed) scheme.error else scheme.onSurfaceVariant,
            )
        }
        // Saved, but not all of it (a course with a lesson that could not be fetched): Retry fetches the rest.
        val again = run?.takeIf { it.partial }?.retry
        if (again != null) TextButton(onClick = { if (!ExportJobs.retry(ctx, k)) saveAs(again) }) { Text("Retry") }
        if (!o.isAction) {
            // The one control at the end does double duty: Share, or Cancel while it runs.
            AnimatedContent(
                targetState = running,
                transitionSpec = { (fadeIn() + scaleIn(initialScale = 0.7f)) togetherWith (fadeOut() + scaleOut(targetScale = 0.7f)) },
                label = "share or cancel",
            ) { busy ->
                if (busy) IconButton(onClick = { ExportJobs.cancel(k) }) { Icon(Icons.Rounded.Close, "Cancel ${o.label}") }
                else IconButton(onClick = share) { Icon(Icons.Rounded.Share, "Share ${o.label}") }
            }
        } else if (running) {
            // A long action (an AI analysis) can be stopped from its row too.
            IconButton(onClick = { ExportJobs.cancel(k) }) { Icon(Icons.Rounded.Close, "Cancel ${o.label}") }
        }
    }
}

/** The row's icon: a ring round it while it runs, a tick once done, a warning when it failed. */
@Composable
private fun RowIcon(o: ExportOption, run: ExportJobs.Run?) {
    val scheme = MaterialTheme.colorScheme
    Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
        val state = run?.state
        if (state == ExportJobs.State.Running) {
            val p = run?.progress
            if (p == null || p <= 0f) CircularProgressIndicator(Modifier.size(40.dp), strokeWidth = 2.5.dp)
            else {
                val shown by animateFloatAsState(p, label = "progress")
                CircularProgressIndicator(progress = { shown }, modifier = Modifier.size(40.dp), strokeWidth = 2.5.dp, trackColor = scheme.surfaceContainerHighest)
            }
        }
        AnimatedContent(
            targetState = state,
            transitionSpec = { (fadeIn() + scaleIn(initialScale = 0.6f)) togetherWith (fadeOut() + scaleOut(targetScale = 0.6f)) },
            label = "row icon",
        ) { s ->
            when (s) {
                ExportJobs.State.Done -> Icon(Icons.Rounded.Check, "Done", Modifier.size(24.dp), tint = scheme.primary)
                ExportJobs.State.Failed -> Icon(Icons.Rounded.ErrorOutline, "Failed", Modifier.size(24.dp), tint = scheme.error)
                else -> Icon(o.icon, null, Modifier.size(if (s == ExportJobs.State.Running) 20.dp else 24.dp), tint = scheme.onSurface)
            }
        }
    }
}

/** The system file picker, with the type of the row picked each time (not one type set when the screen opened). */
private class SaveAsFile : ActivityResultContracts.CreateDocument("application/octet-stream") {
    var mime = "application/octet-stream"
    override fun createIntent(context: Context, input: String): Intent = super.createIntent(context, input).setType(mime)
}
