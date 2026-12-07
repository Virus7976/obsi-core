package app.obsi.core.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Hands a file the app keeps (a book, a PDF) to the phone as it is: saved where you pick, or sent to another app. */
object FileExport {
    /** A name the phone takes: no slashes or other marks a folder cannot hold, and the file's own type at the end. */
    fun name(title: String, ext: String): String {
        val base = title.replace(Regex("[\\\\/:*?\"<>|\\n\\r\\t]+"), " ").replace(Regex(" +"), " ").trim().take(80).ifBlank { "file" }
        return if (ext.isBlank()) base else "$base.${ext.lowercase()}"
    }

    /** The type other apps know the file by. */
    fun mime(ext: String): String = when (ext.lowercase()) {
        "epub" -> "application/epub+zip"
        "pdf" -> "application/pdf"
        "md", "markdown" -> "text/markdown"
        "txt" -> "text/plain"
        "html", "htm" -> "text/html"
        else -> android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.lowercase()) ?: "application/octet-stream"
    }

    /** Sends [file] to another app as [name]. The app needs the `<package>.pictures` file provider with an `exports/` cache path. */
    suspend fun send(context: Context, file: File, name: String, mime: String): Boolean = runCatching {
        val uri = withContext(Dispatchers.IO) { copyOut(context, file, name) }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, name.substringBeforeLast('.'))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, "Send to").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.isSuccess

    /** A copy in the cache that another app may read, under the name it is sent with. */
    private fun copyOut(context: Context, file: File, name: String): Uri {
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val copy = File(dir, name)
        file.copyTo(copy, overwrite = true)
        return androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.pictures", copy)
    }
}

/** Makes a file of the type given each time, not one type set when the screen opened. */
private class SaveFileAs : ActivityResultContracts.CreateDocument("application/octet-stream") {
    var mime = "application/octet-stream"
    override fun createIntent(context: Context, input: String): Intent = super.createIntent(context, input).setType(mime)
}

/**
 * Save or send one file as it is, inside a sheet as a deeper step. [above] goes over the two buttons, for
 * other things to export from the same place (like the highlights of a book). [onDone] runs once it is saved or sent.
 */
@Composable
fun FileExportPanel(
    title: String,
    file: File?,
    name: String,
    mime: String,
    onDone: () -> Unit,
    onBack: (() -> Unit)? = null,
    label: String = "The file",
    above: @Composable ColumnScope.() -> Unit = {},
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    val contract = remember { SaveFileAs() }
    val saver = rememberLauncherForActivityResult(contract) { uri: Uri? ->
        if (uri == null || file == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            val ok = runCatching {
                withContext(Dispatchers.IO) { ctx.contentResolver.openOutputStream(uri, "wt")!!.use { out -> file.inputStream().use { it.copyTo(out) } } }
            }.isSuccess
            busy = false
            Toast.makeText(ctx, if (ok) "Saved." else "Could not save the file.", Toast.LENGTH_SHORT).show()
            if (ok) onDone()
        }
    }
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 24.dp).padding(bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SheetHeader(title, onBack = onBack)
        above()
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (file == null || !file.isFile) {
            Text("The file is not on this phone any more.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            return@Column
        }
        Text(name, style = MaterialTheme.typography.bodyMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FilledTonalButton(enabled = !busy, onClick = { contract.mime = mime; saver.launch(name) }, modifier = Modifier.weight(1f)) {
                Icon(Icons.Rounded.Save, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Save as a file")
            }
            OutlinedButton(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    val ok = FileExport.send(ctx, file, name, mime)
                    busy = false
                    if (ok) onDone() else Toast.makeText(ctx, "Could not send the file.", Toast.LENGTH_SHORT).show()
                }
            }, modifier = Modifier.weight(1f)) {
                Icon(Icons.Rounded.Share, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Send")
            }
        }
    }
}
