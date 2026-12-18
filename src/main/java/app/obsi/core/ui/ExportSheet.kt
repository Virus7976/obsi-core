package app.obsi.core.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import app.obsi.core.data.Export
import app.obsi.core.data.PdfMaker
import app.obsi.core.data.PdfStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * One thing that can be exported. Give [highlights] or [rows], and the sheet offers every format, PDF
 * included, and lets you pick what goes in. [build] is for anything else, like feeds as OPML.
 * [count] is how many things are in it, shown beside its name.
 */
class ExportChoice(
    val id: String,
    val label: String,
    val name: String,
    val formats: List<Export.Format> = Export.Formats,
    val count: Int? = null,
    val title: String = name,
    val highlights: (() -> List<Export.Source>)? = null,
    val rows: (() -> List<Export.Row>)? = null,
    val build: ((Export.Format) -> String)? = null,
) {
    private val drawable get() = highlights != null || rows != null
    val allFormats: List<Export.Format> get() = if (drawable) formats + Export.Format.Pdf else formats

    /** True when [format] is made by [build], not from highlights or rows. */
    private fun custom(format: Export.Format) = build != null && (!drawable || (format != Export.Format.Pdf && format !in Export.Formats))

    /** The parts that can be left out, for [format]. */
    fun groups(format: Export.Format): List<Export.Group> = groups(format, hasPages)

    /** The parts that can be left out, for [format], with [pages] worked out already (see [hasPagesNow]). */
    fun groups(format: Export.Format, pages: Boolean): List<Export.Group> = when {
        custom(format) -> emptyList()
        // "Page number" only where there are pages: a book or a PDF, not a video.
        highlights != null -> if (pages) Export.HighlightGroups
            else Export.HighlightGroups.map { g -> Export.Group(g.label, g.fields - Export.Field.Page, g.formats) }
        rows != null -> Export.RowGroups
        else -> emptyList()
    }.filter { it.formats == null || format in it.formats }

    /** True when some highlight has a page. Can read a whole PDF: call it off the main thread. */
    fun hasPagesNow(): Boolean = hasPages

    private val hasPages by lazy {
        runCatching { highlights?.invoke()?.any { s -> s.highlights.firstOrNull()?.let(s.page) != null } == true }.getOrDefault(false)
    }

    /** Only the highlights in [colors]; all of them when it is empty. Sources left with none drop out. */
    private fun colored(list: List<Export.Source>, colors: Set<Int>) = if (colors.isEmpty()) list else list.map { s ->
        Export.Source(s.title, s.author, s.url, s.highlights.filter { it.color in colors }, s.place, s.page)
    }.filter { it.highlights.isNotEmpty() }

    /** Kept apart for highlights and for lists, so each remembers its own picks. */
    val kind get() = if (highlights != null) "hl" else "rows"

    /** Makes the file: drawn pages for a PDF, text for the rest. Off the main thread. */
    fun bytes(format: Export.Format, pdf: PdfStyle, fields: Set<Export.Field>, colors: Set<Int> = emptySet()): ByteArray {
        val h = highlights?.let { all -> { colored(all(), colors) } }
        val r = rows
        if (custom(format)) return build!!.invoke(format).toByteArray()
        if (format == Export.Format.Pdf) {
            val blocks = if (h != null) Export.highlightBlocks(h(), title, fields) else Export.tableBlocks(r!!(), title, fields)
            return java.io.ByteArrayOutputStream().also { PdfMaker.write(blocks, pdf.copy(pageNumbers = Export.Field.PageNumbers in fields), it) }.toByteArray()
        }
        val text = if (h != null) Export.highlights(h(), format, title, fields) else Export.table(r!!(), format, title, fields)
        return text.toByteArray()
    }
}

/** Makes a file with the type of the format picked, not one type set when the screen opened. */
private class SaveAs : ActivityResultContracts.CreateDocument("text/plain") {
    var mime = "text/plain"
    override fun createIntent(context: Context, input: String): Intent = super.createIntent(context, input).setType(mime)
}

/** What you left out last time, per kind, so the next export starts the same. */
private object ExportPicks {
    private fun prefs(c: Context) = c.getSharedPreferences("obsi_export", Context.MODE_PRIVATE)
    fun off(c: Context, kind: String): Set<Export.Field> =
        prefs(c).getStringSet("off-$kind", emptySet()).orEmpty().mapNotNull { n -> Export.Field.entries.firstOrNull { it.name == n } }.toSet()
    fun save(c: Context, kind: String, off: Set<Export.Field>) = prefs(c).edit().putStringSet("off-$kind", off.map { it.name }.toSet()).apply()
}

/**
 * Pick what to export, in which format, and what goes in it; then save it as a file or send it to
 * another app. The same in every Obsi app.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExportSheet(title: String, choices: List<ExportChoice>, onDismiss: () -> Unit) {
    if (choices.isEmpty()) return
    SmoothSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)) {
        ExportPanel(title, choices, onDone = onDismiss)
    }
}

/**
 * What [ExportSheet] shows, without the sheet around it, so another sheet can slide it in as a deeper step.
 * [onBack] puts a back arrow in the header; [onDone] runs once the file is saved or sent.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExportPanel(title: String, choices: List<ExportChoice>, onDone: () -> Unit, onBack: (() -> Unit)? = null) {
    if (choices.isEmpty()) return
    val onDismiss = onDone
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var what by remember { mutableStateOf(choices.first().id) }
    val choice = choices.firstOrNull { it.id == what } ?: choices.first()
    var format by remember { mutableStateOf(choice.allFormats.first()) }
    if (format !in choice.allFormats) format = choice.allFormats.first()
    var pdf by remember { mutableStateOf(PdfStyle()) }
    var off by remember(choice.kind) { mutableStateOf(ExportPicks.off(ctx, choice.kind)) }
    val fields = Export.All - off
    var colors by remember(choice.id) { mutableStateOf(emptySet<Int>()) }
    val used by androidx.compose.runtime.produceState(emptyList<Int>(), choice.id) {
        value = withContext(Dispatchers.Default) { choice.highlights?.invoke().orEmpty().flatMap { s -> s.highlights.map { it.color } }.distinct().sorted() }
    }
    var busy by remember { mutableStateOf(false) }
    val contract = remember { SaveAs() }
    val saver = rememberLauncherForActivityResult(contract) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            val ok = runCatching {
                val data = withContext(Dispatchers.Default) { choice.bytes(format, pdf, fields, colors) }
                withContext(Dispatchers.IO) { ctx.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(data) } }
            }.isSuccess
            busy = false
            Toast.makeText(ctx, if (ok) "Saved." else "Could not save the file.", Toast.LENGTH_SHORT).show()
            if (ok) onDismiss()
        }
    }
    run {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 24.dp).padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SheetHeader(title, onBack = onBack)
            if (choices.size > 1) {
                Text("What", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    choices.forEach { c ->
                        FilterChip(selected = c.id == what, onClick = { what = c.id }, label = { Text(c.label + (c.count?.let { " · $it" } ?: "")) })
                    }
                }
            }
            Text("File type", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FormatDropdown(choice.allFormats, format) { format = it }
            if (format == Export.Format.Pdf) PdfChoices(pdf) { pdf = it }
            // Finding pages can read a whole PDF, so it is worked out off the main thread.
            val pages by androidx.compose.runtime.produceState(false, choice) { value = withContext(Dispatchers.Default) { choice.hasPagesNow() } }
            val groups = choice.groups(format, pages)
            if (groups.isNotEmpty()) Include(groups, off) { off = it; ExportPicks.save(ctx, choice.kind, it) }
            if (used.size > 1) {
                Text("Colours", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    used.forEach { i ->
                        val c = app.obsi.core.data.HighlightColors.getOrNull(i) ?: return@forEach
                        // Empty means every colour, so each chip starts on.
                        val on = colors.isEmpty() || i in colors
                        FilterChip(selected = on, onClick = {
                            val now = if (colors.isEmpty()) used.toSet() else colors
                            val next = if (i in now) now - i else now + i
                            colors = if (next.size == used.size || next.isEmpty()) emptySet() else next
                        }, label = { Text(c.name) }, leadingIcon = {
                            androidx.compose.foundation.layout.Box(Modifier.size(12.dp).clip(androidx.compose.foundation.shape.CircleShape).background(androidx.compose.ui.graphics.Color(c.ui)))
                        })
                    }
                }
            }
            Preview(choice, format, pdf, fields, colors)
            Spacer(Modifier.size(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FilledTonalButton(enabled = !busy, onClick = { contract.mime = format.mime; saver.launch(Export.fileName(choice.name, format)) }, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Rounded.Save, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Save as a file")
                }
                OutlinedButton(enabled = !busy, onClick = {
                    busy = true
                    scope.launch {
                        val data = runCatching { withContext(Dispatchers.Default) { choice.bytes(format, pdf, fields, colors) } }.getOrNull()
                        busy = false
                        if (data == null) Toast.makeText(ctx, "Could not make the file.", Toast.LENGTH_SHORT).show()
                        else {
                            val name = Export.fileName(choice.name, format)
                            val uri = withContext(Dispatchers.IO) { shareFile(ctx, data, name) }
                            share(ctx, uri, data, name, format); onDismiss()
                        }
                    }
                }, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Rounded.Share, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Send")
                }
            }
        }
    }
}

/**
 * What goes in the file, as nested lists: each part (like "Each highlight") has a box that turns all of
 * it on or off, and opens to show its own boxes.
 */
@Composable
private fun Include(groups: List<Export.Group>, off: Set<Export.Field>, onChange: (Set<Export.Field>) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Text("Include", style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant)
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(scheme.surfaceContainerHigh)) {
        groups.forEachIndexed { gi, g ->
            if (gi > 0) HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.4f))
            val on = g.fields.count { it !in off }
            val state = when (on) { 0 -> ToggleableState.Off; g.fields.size -> ToggleableState.On; else -> ToggleableState.Indeterminate }
            var open by remember(g.label) { mutableStateOf(false) }
            val many = g.fields.size > 1
            fun toggleAll() = onChange(if (state == ToggleableState.On) off + g.fields else off - g.fields.toSet())
            Row(
                Modifier.fillMaxWidth().clickable { if (many) open = !open else toggleAll() }
                    .heightIn(min = 56.dp).padding(start = 4.dp, end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TriStateCheckbox(state = state, onClick = { toggleAll() })
                Column(Modifier.weight(1f)) {
                    Text(if (many) g.label else g.fields.first().label, style = MaterialTheme.typography.bodyLarge)
                    if (many) Text(
                        if (on == g.fields.size) "All" else if (on == 0) "None" else g.fields.filter { it !in off }.joinToString(", ") { it.label.lowercase() },
                        style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = 1,
                    )
                }
                if (many) {
                    val turn by animateFloatAsState(if (open) 180f else 0f, label = "chevron")
                    Icon(Icons.Rounded.ExpandMore, if (open) "Close ${g.label}" else "Open ${g.label}", Modifier.rotate(turn), tint = scheme.onSurfaceVariant)
                }
            }
            AnimatedVisibility(open && many) {
                Column(Modifier.padding(start = 36.dp, bottom = 6.dp)) {
                    g.fields.forEach { f ->
                        Row(
                            Modifier.fillMaxWidth().clickable { onChange(if (f in off) off - f else off + f) }.heightIn(min = 44.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = f !in off, onCheckedChange = { onChange(if (it) off - f else off + f) })
                            Text(f.label, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
    }
}

/** What the file will look like, made again on each change: the text, or the first page of a PDF. */
@Composable
private fun Preview(choice: ExportChoice, format: Export.Format, pdf: PdfStyle, fields: Set<Export.Field>, colors: Set<Int>) {
    val scheme = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    var open by remember { mutableStateOf(true) }
    val made by androidx.compose.runtime.produceState<Any?>(null, choice.id, format, pdf, fields, colors, open) {
        if (!open) return@produceState
        kotlinx.coroutines.delay(150)
        value = withContext(Dispatchers.Default) {
            runCatching {
                val data = choice.bytes(format, pdf, fields, colors)
                if (format == Export.Format.Pdf) firstPage(ctx, data) else String(data).removePrefix("﻿").take(3000)
            }.getOrNull()
        }
    }
    Row(Modifier.fillMaxWidth().clickable { open = !open }.heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Preview", style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        val turn by animateFloatAsState(if (open) 180f else 0f, label = "chevron")
        Icon(Icons.Rounded.ExpandMore, if (open) "Hide the preview" else "Show the preview", Modifier.rotate(turn), tint = scheme.onSurfaceVariant)
    }
    AnimatedVisibility(open) {
        androidx.compose.foundation.layout.Box(
            Modifier.fillMaxWidth().heightIn(max = 360.dp).clip(RoundedCornerShape(16.dp)).background(scheme.surfaceContainerHigh)
                .verticalScroll(rememberScrollState()).padding(12.dp),
        ) {
            when (val m = made) {
                is android.graphics.Bitmap -> androidx.compose.foundation.Image(
                    m.asImageBitmapCompat(), "The first page",
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)),
                )
                is String -> Text(
                    m.ifBlank { "Nothing to export with these choices." },
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace),
                )
                else -> Text("Making the preview…", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            }
        }
    }
}

private fun android.graphics.Bitmap.asImageBitmapCompat() = this.asImageBitmap()

/** The first page of [pdf] as a picture, through the phone's own PDF reader. */
private fun firstPage(ctx: Context, pdf: ByteArray): android.graphics.Bitmap? {
    // A file of its own each time: two previews made at once must not read each other's half-written file.
    val f = File.createTempFile("export-preview", ".pdf", ctx.cacheDir).apply { writeBytes(pdf); deleteOnExit() }
    try { return android.os.ParcelFileDescriptor.open(f, android.os.ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
        android.graphics.pdf.PdfRenderer(fd).use { r ->
            if (r.pageCount == 0) return null
            r.openPage(0).use { p ->
                val w = 900
                val bmp = android.graphics.Bitmap.createBitmap(w, w * p.height / p.width, android.graphics.Bitmap.Config.ARGB_8888)
                bmp.eraseColor(android.graphics.Color.WHITE)
                p.render(bmp, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bmp
            }
        }
    } } finally { f.delete() }
}

private fun hint(f: Export.Format) = when (f) {
    Export.Format.Markdown -> "For Obsidian and other notes apps."
    Export.Format.Text -> "Plain words. Any app opens it."
    Export.Format.Csv -> "Opens in Excel, Google Sheets and Numbers. One row each."
    Export.Format.Json -> "For other apps and scripts."
    Export.Format.Html -> "Opens in a browser. Good to print."
    Export.Format.Opml -> "Every feed reader can take this in."
    Export.Format.Pdf -> "Pages to read, print or send. Pick how they look."
}

/** The look of the PDF: page size, font and text size. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PdfChoices(st: PdfStyle, onChange: (PdfStyle) -> Unit) {
    val label = MaterialTheme.typography.labelLarge
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Page", style = label, color = dim)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PdfStyle.Page.entries.forEach { p -> FilterChip(selected = st.page == p, onClick = { onChange(st.copy(page = p)) }, label = { Text(p.label) }) }
        }
        Text("Font", style = label, color = dim)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PdfStyle.Font.entries.forEach { f -> FilterChip(selected = st.font == f, onClick = { onChange(st.copy(font = f)) }, label = { Text(f.label) }) }
        }
        Text("Text size", style = label, color = dim)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PdfStyle.Size.entries.forEach { z -> FilterChip(selected = st.size == z, onClick = { onChange(st.copy(size = z)) }, label = { Text(z.label) }) }
        }
    }
}

/**
 * Sends the file to another app. It goes as a file when the app has a file provider (`<package>.pictures`
 * with an `exports/` cache path), and as text when it has none.
 */
private fun share(context: Context, uri: Uri?, data: ByteArray, name: String, format: Export.Format) {
    val send = Intent(Intent.ACTION_SEND).apply {
        if (uri != null) {
            type = format.mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } else if (format != Export.Format.Pdf) {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, String(data).take(200_000))
        }
        putExtra(Intent.EXTRA_SUBJECT, name.substringBeforeLast('.'))
    }
    context.startActivity(Intent.createChooser(send, "Send to").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

/** Writes the file to share into the cache, for [share]. Disk: call it off the main thread. Null without a file provider. */
internal fun shareFile(context: Context, data: ByteArray, name: String): Uri? = runCatching {
    val dir = File(context.cacheDir, "exports").apply { mkdirs() }
    dir.listFiles()?.forEach { it.delete() }
    val file = File(dir, name).apply { writeBytes(data) }
    androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.pictures", file)
}.getOrNull()

/**
 * The file type, as one card. Tap it and the list opens out of it like a drawer,
 * pushing what is below down. Each type says what it is for.
 */
@Composable
private fun FormatDropdown(formats: List<Export.Format>, format: Export.Format, onPick: (Export.Format) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val turn by androidx.compose.animation.core.animateFloatAsState(if (open) 180f else 0f, label = "chevron")
    androidx.compose.material3.Surface(
        shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            androidx.compose.foundation.layout.Row(
                Modifier.fillMaxWidth().clickable { open = !open }.padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(format.label, style = MaterialTheme.typography.titleSmall)
                    Text(hint(format), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(
                    Icons.Rounded.ExpandMore,
                    contentDescription = if (open) "Close the file types" else "Choose a file type",
                    modifier = Modifier.graphicsLayer { rotationZ = turn },
                )
            }
            androidx.compose.animation.AnimatedVisibility(
                visible = open,
                enter = androidx.compose.animation.expandVertically(expandFrom = androidx.compose.ui.Alignment.Top) + androidx.compose.animation.fadeIn(),
                exit = androidx.compose.animation.shrinkVertically(shrinkTowards = androidx.compose.ui.Alignment.Top) + androidx.compose.animation.fadeOut(),
            ) {
                Column {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    formats.filter { it != format }.forEach { f ->
                        Column(
                            Modifier.fillMaxWidth().clickable { onPick(f); open = false }.padding(horizontal = 16.dp, vertical = 10.dp),
                        ) {
                            Text(f.label, style = MaterialTheme.typography.titleSmall)
                            Text(hint(f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}
