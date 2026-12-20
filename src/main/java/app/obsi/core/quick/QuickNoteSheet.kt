package app.obsi.core.quick

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import app.obsi.core.ObsiHost
import app.obsi.core.ui.MarginaliaTheme
import app.obsi.core.ui.MenuItem
import app.obsi.core.ui.ObsiField
import app.obsi.core.ui.SmoothSheet
import app.obsi.core.ui.awaitOpen
import kotlinx.coroutines.launch

/**
 * The Quick note sheet, over whatever is on screen: the home screen (ObsiTime's widget, the app icon's menu,
 * Share) or the app you are in (the reader's ⋮). One box, a mic and Save. The keyboard comes up once the sheet
 * has slid open; with [QuickNote.EXTRA_SPEAK] speech input starts instead, and what you said lands in the box
 * for a look before Save. Text shared from another app arrives in the box the same way: nothing is written
 * until you tap Save.
 */
class QuickNoteActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val host = application as? ObsiHost ?: run { finish(); return }
        val shared = if (intent?.action == Intent.ACTION_SEND) sharedText(intent) else ""
        // Only the app's own widget and menu may start the mic; a shared text never does.
        val speak = shared.isEmpty() && intent?.action != Intent.ACTION_SEND && intent?.getBooleanExtra(QuickNote.EXTRA_SPEAK, false) == true
        setContent {
            val s by host.settings.state.collectAsState()
            MarginaliaTheme(s) {
                QuickNoteSheet(
                    start = shared,
                    speak = speak && savedInstanceState == null,
                    where = QuickNoteText.headingOf(s.quickNoteHeading).first,
                    onDone = { finish() },
                )
            }
        }
    }

    private fun sharedText(i: Intent): String {
        val text = i.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
        val subject = i.getStringExtra(Intent.EXTRA_SUBJECT)?.trim().orEmpty()
        // A shared link often comes with its page title as the subject: keep both, title first.
        return if (subject.isNotEmpty() && text.isNotEmpty() && !text.contains(subject)) "$subject $text" else text.ifEmpty { subject }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuickNoteSheet(start: String, speak: Boolean, where: String, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var value by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue(start, TextRange(start.length))) }
    val focus = remember { FocusRequester() }
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    fun close() { scope.launch { runCatching { state.hide() }; onDone() } }
    fun save() {
        if (value.text.isBlank()) return
        QuickNote.save(ctx, value.text)
        close()
    }

    val listen = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val said = r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim().orEmpty()
        if (said.isNotEmpty()) {
            val t = value.text.trimEnd().let { if (it.isEmpty()) said else "$it $said" }
            value = TextFieldValue(t, TextRange(t.length))
        }
        runCatching { focus.requestFocus() }
    }
    fun speakNow() {
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Say your note")
        try { listen.launch(i) } catch (e: ActivityNotFoundException) {
            Toast.makeText(ctx, "This phone has no speech input. Type the note instead.", Toast.LENGTH_SHORT).show()
            runCatching { focus.requestFocus() }
        }
    }

    var asked by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        state.awaitOpen()
        if (speak && !asked) { asked = true; speakNow() } else runCatching { focus.requestFocus() }
    }

    SmoothSheet(onDismissRequest = onDone, sheetState = state) {
        Column(Modifier.fillMaxWidth().imePadding().padding(start = 20.dp, end = 20.dp, bottom = 20.dp)) {
            Text("Quick note", style = MaterialTheme.typography.titleLarge)
            Text(
                if (where.isEmpty()) "Goes at the end of today's daily note." else "Goes into today's daily note, under $where.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(14.dp))
            ObsiField(
                value = value,
                onValueChange = { value = it },
                label = "Note",
                modifier = Modifier.focusRequester(focus),
                singleLine = false,
                minLines = 2,
                maxLines = 8,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            )
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                FilledTonalIconButton(onClick = { speakNow() }) { Icon(Icons.Rounded.Mic, "Speak") }
                Spacer(Modifier.weight(1f))
                Button(onClick = { save() }, enabled = value.text.isNotBlank()) { Text("Save") }
            }
        }
    }
}

/** "Quick note" in a ⋮ menu: the same row in every Obsi app. [onClose] closes the menu. */
@Composable
fun QuickNoteMenuItem(onClose: () -> Unit) {
    val ctx = LocalContext.current
    MenuItem(
        text = { Text("Quick note") },
        leadingIcon = { Icon(Icons.Rounded.EditNote, null) },
        onClick = { onClose(); QuickNote.open(ctx) },
    )
}
