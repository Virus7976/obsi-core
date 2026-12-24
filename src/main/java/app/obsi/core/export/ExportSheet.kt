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
import androidx.compose.material3.Checkbox
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.obsi.core.ui.GroupCard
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
 * @param groupHeaders false for a sheet of one kind of row (the Analyze sheet), where a group name under the
 *   heading would only say the heading again.
 */
@Composable
fun ExportSheet(
    title: String,
    options: List<ExportOption>,
    onDismiss: () -> Unit,
    heading: String = "Save and share",
    origin: SheetOrigin? = null,
    groupHeaders: Boolean = true,
) {
    SmoothSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false), origin = origin) {
        ExportPanel(title, options, heading = heading, groupHeaders = groupHeaders)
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
    groupHeaders: Boolean = true,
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
        // A row's own options, kept while the sheet is open: another quality, a clip nudged to other times, a name
        // you typed. A row that comes in several qualities starts in the one you picked last time for its kind.
        // Keyed by the item, so a sheet that stays open while the item changes never carries one item's choices to
        // another's rows of the same id.
        val spans = remember(title) { mutableStateMapOf<String, Pair<Double, Double>>() }
        val names = remember(title) { mutableStateMapOf<String, String>() }
        val picks = remember(title) { mutableStateMapOf<String, String>() }
        val qualityOf: (ExportOption) -> String? = { o ->
            picks[o.id] ?: ExportPrefs.quality(ctx, o.ext)?.takeIf { it in o.qualities } ?: o.quality
        }
        val shown = options.map { o ->
            var r = qualityOf(o)?.takeIf { it != o.quality }?.let { q -> o.requality?.invoke(q) } ?: o
            spans[o.id]?.let { (f, t) -> r = r.retime?.invoke(f, t) ?: r }
            names[o.id]?.let { r.withName(it) } ?: r
        }
        val base = options.associateBy { it.id }
        // Picking several rows of one group, and the row whose options are open.
        var selecting by remember(title) { mutableStateOf<String?>(null) }
        val picked = remember(title) { mutableStateListOf<String>() }
        var holding by remember(title) { mutableStateOf<String?>(null) }
        var naming by remember(title) { mutableStateOf<ExportOption?>(null) }
        // A row made again (other times, quality or name) is not the file saved before: its Done and Open are let go,
        // so the next tap saves the new one instead of opening the old.
        val changed: (String) -> Unit = { id -> ExportJobs.forget("$title|$id") }
        val runs by ExportJobs.runs.collectAsState()

        val groups = shown.groupBy { it.group }
        groups.entries.forEachIndexed { gi, (group, rows) ->
            // "Tap to save in Downloads" says nothing about rows that only do something, like the Analyze sheet's.
            val footer = if (gi == groups.size - 1 && options.any { !it.isAction }) footerText() else null
            val files = rows.filter { !it.isAction }
            val canPick = group.isNotBlank() && files.size >= 2
            val picking = canPick && selecting == group
            val row: @Composable (ExportOption) -> Unit = { o ->
                val pickable = picking && !o.isAction
                ExportRow(
                    title, o, saveAs,
                    pick = if (pickable) RowPick(o.id in picked) { if (o.id in picked) picked.remove(o.id) else picked.add(o.id) } else null,
                    // An action row (Analyze, Note in Obsidian) has no options yet, so a hold there opens nothing.
                    onHold = if (picking || (o.isAction && o.retime == null)) null else ({ holding = o.id }),
                    nudged = o.id in spans,
                    onUsed = { ExportPrefs.setLastKind(ctx, group, o.ext) },
                ) {
                    val first = base[o.id] ?: o
                    RowOptions(
                        o, open = holding == o.id, onClose = { holding = null },
                        onSaveAs = if (o.isAction) null else ({ saveAs(o) }),
                        onRename = if (o.isAction) null else ({ naming = o }),
                        onRetime = o.retime?.let { { f: Double, t: Double -> spans[o.id] = f to t; changed(o.id) } },
                        onSelect = if (canPick && !o.isAction) ({ selecting = group; picked.clear(); picked.add(o.id); Unit }) else null,
                        qualities = if (first.requality != null) first.qualities else emptyList(),
                        quality = qualityOf(first),
                        onQuality = { q -> picks[o.id] = q; ExportPrefs.setQuality(ctx, first.ext, q); changed(o.id) },
                    )
                }
            }
            val bar: @Composable () -> Unit = {
                val k = "$title|batch-$group"
                val chosen = files.filter { it.id in picked }
                PickBar(
                    chosen.size, runs[k],
                    onSave = {
                        chosen.firstOrNull()?.let { ExportPrefs.setLastKind(ctx, group, it.ext) }
                        if (ExportSave.canSaveToDownloads) ExportJobs.act(ctx, k, batchSave(title, group, chosen))
                        else saveAs(batchZip(title, group, chosen))
                    },
                    onShare = { batchZip(title, group, chosen).let { z -> ExportJobs.share(ctx, "$title|${z.id}", z, z.fileName(title)) } },
                    onCancel = { ExportJobs.cancel(k) },
                    onDone = { selecting = null; picked.clear(); ExportJobs.forget(k) },
                )
            }
            val pickAction: (@Composable () -> Unit)? = if (!canPick) null else ({
                if (!picking) TextButton(onClick = { selecting = group; picked.clear() }) { Text("Select") }
                else {
                    // "All" keeps to the kind you started with: tick one MP4 clip, and All picks every MP4, not the M4As too.
                    // With nothing ticked it picks the kind you saved last time in this group ("All MP4").
                    val kinds = files.filter { it.id in picked }.map { it.ext }.toSet()
                    val usual = if (kinds.isEmpty()) ExportPrefs.lastKind(ctx, group)?.takeIf { k -> files.any { it.ext == k } && files.any { it.ext != k } } else null
                    val pool = when {
                        kinds.isNotEmpty() -> files.filter { it.ext in kinds }
                        usual != null -> files.filter { it.ext == usual }
                        else -> files
                    }
                    val all = pool.all { it.id in picked }
                    TextButton(onClick = { if (all) picked.clear() else picked.addAll(pool.map { it.id }.filter { it !in picked }) }) {
                        Text(if (all) "None" else if (usual != null) "All ${usual.uppercase()}" else "All")
                    }
                }
            })
            if (group.isBlank() || !groupHeaders) {
                Column(Modifier.padding(horizontal = Space.gutter, vertical = Space.s)) {
                    GroupCard { rows.forEach { row(it) } }
                    if (footer != null) FooterLine(footer)
                }
            } else Section(group, footer = footer, action = pickAction) {
                if (picking) Box(Modifier.padding(horizontal = Space.l, vertical = Space.xs)) { bar() }
                rows.forEach { row(it) }
            }
        }
        naming?.let { o ->
            val old = o.name ?: title
            RenameDialog(old, onDismiss = { naming = null }, start = ExportPrefs.namedLikeLast(ctx, old)) {
                names[o.id] = it
                changed(o.id)
                ExportPrefs.learnName(ctx, old, it)
            }
        }
    }
}

@Composable
private fun FooterLine(text: String) = Text(
    text, Modifier.padding(start = Space.xs, end = Space.xs, top = Space.s),
    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
)

private fun footerText() = if (ExportSave.canSaveToDownloads) "Tap to save in ${ExportSave.shownFolder()}. Hold a row for its options."
    else "Tap to pick where to save it. Hold a row for its options."

/** A row whose id starts with this only says something (how to make what it would use): a tap does nothing. */
const val INFO_ROW = "info-"

/** The key a row's runs go by: the item and the row, so two items' "MP4" rows never mix. */
private fun key(title: String, o: ExportOption) = "$title|${o.id}"

/** A row being picked: whether it is ticked, and what a tap does. */
private class RowPick(val on: Boolean, val toggle: () -> Unit)

/**
 * One row: icon (with the ring while it runs), name, the line under it, and Share or Cancel at the end. While its
 * group is being picked ([pick]) a tap ticks it. A hold runs [onHold] (its options, drawn by [menu] from the row).
 */
@Composable
private fun ExportRow(
    title: String, o: ExportOption, saveAs: (ExportOption) -> Unit,
    pick: RowPick? = null, onHold: (() -> Unit)? = null, nudged: Boolean = false, onUsed: () -> Unit = {},
    menu: @Composable () -> Unit = {},
) {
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

    // A clip you nudged says its new times, so the change shows on the row.
    val about = o.span?.takeIf { nudged }?.let { (f, t) -> listOf("Now ${ExportNames.clock(f)} to ${ExportNames.clock(t)}", o.about).filter { it.isNotBlank() }.joinToString(" · ") } ?: o.about
    val line = when {
        run == null -> listOfNotNull(about.takeIf { it.isNotBlank() }, size).joinToString(" · ")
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
            running || o.id.startsWith(INFO_ROW) -> Unit
            opensFile -> if (!ExportSave.open(ctx, run!!.uri!!, o.mime)) {
                Toast.makeText(ctx, "Could not open it. It may have been moved.", Toast.LENGTH_SHORT).show()
                ExportJobs.forget(k)
            }
            o.isAction -> ExportJobs.act(ctx, k, o)
            ExportSave.canSaveToDownloads -> { onUsed(); ExportJobs.save(ctx, k, o, o.fileName(title)) }
            else -> { onUsed(); saveAs(o) }
        }
    }
    val share: () -> Unit = {
        val made = run?.takeIf { it.state == ExportJobs.State.Done }?.uri
        if (made != null) {
            if (!ExportSave.share(ctx, made, o.mime, o.fileName(title))) ExportJobs.share(ctx, k, o, o.fileName(title))
        } else ExportJobs.share(ctx, k, o, o.fileName(title))
    }

    Box { menu()
    Row(
        Modifier.fillMaxWidth().groupGap().heightIn(min = 64.dp)
            .combinedClickable(
                onClickLabel = when { pick != null -> if (pick.on) "Untick" else "Tick"; opensFile -> "Open"; o.isAction -> o.label; else -> "Save" },
                onLongClickLabel = if (pick != null || onHold == null) null else "Options",
                onLongClick = if (pick != null) null else onHold,
                onClick = pick?.toggle ?: click,
            )
            .semantics {
                if (running) stateDescription = line
                // While picking, the row says it is a tick box and whether it is ticked (the box itself is not a stop).
                if (pick != null) { role = Role.Checkbox; toggleableState = ToggleableState(pick.on) }
            }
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
        if (pick != null) Checkbox(pick.on, onCheckedChange = null)
        else if (!o.isAction) {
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
