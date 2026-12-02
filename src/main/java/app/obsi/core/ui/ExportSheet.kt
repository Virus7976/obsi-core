package app.obsi.core.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.obsi.core.data.Export
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * One thing that can be exported. [build] makes the file's text in the picked format, off the main thread.
 * [count] is how many things are in it, shown beside its name.
 */
class ExportChoice(
    val id: String,
    val label: String,
    val name: String,
    val formats: List<Export.Format> = Export.Formats,
    val count: Int? = null,
    /** The same content as page pieces. When set, PDF is offered too. */
    val blocks: (() -> List<Export.Block>)? = null,
    val build: (Export.Format) -> String,
) {
    val allFormats: List<Export.Format> get() = if (blocks != null) formats + Export.Format.Pdf else formats
}

/** Makes the file for [format]: drawn pages for a PDF, text for the rest. Off the main thread. */
private fun ExportChoice.bytes(format: Export.Format, pdf: app.obsi.core.data.PdfStyle): ByteArray =
    if (format == Export.Format.Pdf) java.io.ByteArrayOutputStream().also { app.obsi.core.data.PdfMaker.write(blocks!!.invoke(), pdf, it) }.toByteArray()
    else build(format).toByteArray()

/** Makes a file with the type of the format picked, not one type set when the screen opened. */
private class SaveAs : ActivityResultContracts.CreateDocument("text/plain") {
    var mime = "text/plain"
    override fun createIntent(context: Context, input: String): Intent = super.createIntent(context, input).setType(mime)
}

/**
 * Pick what to export and in which format, then save it as a file or send it to another app.
 * The same in every Obsi app.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExportSheet(title: String, choices: List<ExportChoice>, onDismiss: () -> Unit) {
    if (choices.isEmpty()) return
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var what by remember { mutableStateOf(choices.first().id) }
    val choice = choices.firstOrNull { it.id == what } ?: choices.first()
    var format by remember { mutableStateOf(choice.allFormats.first()) }
    if (format !in choice.allFormats) format = choice.allFormats.first()
    var pdf by remember { mutableStateOf(app.obsi.core.data.PdfStyle()) }
    var busy by remember { mutableStateOf(false) }
    val contract = remember { SaveAs() }
    val saver = rememberLauncherForActivityResult(contract) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            val ok = runCatching {
                val data = withContext(Dispatchers.Default) { choice.bytes(format, pdf) }
                withContext(Dispatchers.IO) { ctx.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(data) } }
            }.isSuccess
            busy = false
            Toast.makeText(ctx, if (ok) "Saved." else "Could not save the file.", Toast.LENGTH_SHORT).show()
            if (ok) onDismiss()
        }
    }
    SmoothSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 24.dp).padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            if (choices.size > 1) {
                Text("What", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    choices.forEach { c ->
                        FilterChip(selected = c.id == what, onClick = { what = c.id }, label = { Text(c.label + (c.count?.let { " · $it" } ?: "")) })
                    }
                }
            }
            Text("Format", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                choice.allFormats.forEach { f -> FilterChip(selected = f == format, onClick = { format = f }, label = { Text(f.label) }) }
            }
            Text(hint(format), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (format == Export.Format.Pdf) PdfChoices(pdf) { pdf = it }
            Spacer(Modifier.size(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FilledTonalButton(enabled = !busy, onClick = { contract.mime = format.mime; saver.launch(Export.fileName(choice.name, format)) }, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Rounded.Save, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Save as a file")
                }
                OutlinedButton(enabled = !busy, onClick = {
                    busy = true
                    scope.launch {
                        val data = runCatching { withContext(Dispatchers.Default) { choice.bytes(format, pdf) } }.getOrNull()
                        busy = false
                        if (data == null) Toast.makeText(ctx, "Could not make the file.", Toast.LENGTH_SHORT).show()
                        else { share(ctx, data, Export.fileName(choice.name, format), format); onDismiss() }
                    }
                }, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Rounded.Share, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Send")
                }
            }
        }
    }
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

/** The look of the PDF: page size, font, text size and colour marks. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PdfChoices(st: app.obsi.core.data.PdfStyle, onChange: (app.obsi.core.data.PdfStyle) -> Unit) {
    val label = MaterialTheme.typography.labelLarge
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Page", style = label, color = dim)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            app.obsi.core.data.PdfStyle.Page.entries.forEach { p -> FilterChip(selected = st.page == p, onClick = { onChange(st.copy(page = p)) }, label = { Text(p.label) }) }
        }
        Text("Font", style = label, color = dim)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            app.obsi.core.data.PdfStyle.Font.entries.forEach { f -> FilterChip(selected = st.font == f, onClick = { onChange(st.copy(font = f)) }, label = { Text(f.label) }) }
        }
        Text("Text size", style = label, color = dim)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            app.obsi.core.data.PdfStyle.Size.entries.forEach { z -> FilterChip(selected = st.size == z, onClick = { onChange(st.copy(size = z)) }, label = { Text(z.label) }) }
            FilterChip(selected = st.colours, onClick = { onChange(st.copy(colours = !st.colours)) }, label = { Text("Colour marks") })
        }
    }
}

/**
 * Sends the file to another app. It goes as a file when the app has a file provider (`<package>.pictures`
 * with an `exports/` cache path), and as text when it has none.
 */
private fun share(context: Context, data: ByteArray, name: String, format: Export.Format) {
    val uri = runCatching {
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val file = File(dir, name).apply { writeBytes(data) }
        androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.pictures", file)
    }.getOrNull()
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
