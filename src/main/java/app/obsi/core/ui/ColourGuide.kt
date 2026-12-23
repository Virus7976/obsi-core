package app.obsi.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material3.IconButton
import androidx.compose.material3.TextButton
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.launch
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.obsi.core.ai.ColourCoach
import app.obsi.core.ObsiHost
import app.obsi.core.data.ColourNames
import app.obsi.core.data.HighlightColors
import app.obsi.core.obsidian.ColourKey
import app.obsi.core.obsidian.VaultNotes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization

/**
 * What each highlight colour is for, to look at any time: the colour, its job, the question it answers,
 * what it marks and the words that give it away. Opened from the ⋮ menu of a reader, so you can check
 * without asking AI.
 */
@Composable
fun ColourGuideSheet(onDismiss: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    val host = ctx.applicationContext as? ObsiHost
    val names = LocalSettings.current.colourNames
    val scope = rememberCoroutineScope()
    // The colour whose name is being changed, and the words typed so far.
    var renaming by remember { mutableStateOf(-1) }
    var typed by remember { mutableStateOf("") }
    fun save(i: Int, word: String) {
        val h = host ?: return
        h.settings.update { it.copy(colourNames = ColourNames.set(it.colourNames, i, word)) }
        // The key note in the vault follows, so the words stay with the notes that use the colours.
        val s = h.settings.value
        scope.launch { ColourKey.write(ctx.applicationContext, s) }
    }
    SmoothSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 32.dp)) {
            Text("Colour guide", style = MaterialTheme.typography.titleLarge)
            Text(
                if (host != null) "Each colour is a job the words do. Tap a name to make it your own, like idea or disagree."
                else "Each colour is a job the words do. Ask the question; the colour that answers it is the one.",
                Modifier.padding(top = 4.dp, bottom = 8.dp), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant,
            )
            ColourCoach.jobs.forEachIndexed { i, job ->
                val c = HighlightColors.getOrNull(i) ?: return@forEachIndexed
                val own = ColourNames.own(names, i)
                Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.Top) {
                    Box(Modifier.padding(top = 3.dp).size(18.dp).clip(CircleShape).background(Color(c.ui)))
                    Column(Modifier.weight(1f).padding(start = 14.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        if (renaming == i) {
                            val focus = remember { FocusRequester() }
                            LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
                            fun done() { save(i, typed); renaming = -1 }
                            ObsiField(
                                value = typed,
                                onValueChange = { if (it.length <= ColourNames.MAX) typed = it },
                                label = "${c.name} means",
                                placeholder = job.word,
                                modifier = Modifier.focusRequester(focus),
                                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                                keyboardActions = KeyboardActions(onDone = { done() }),
                                trailing = { IconButton(onClick = { done() }) { Icon(Icons.Rounded.Check, "Done") } },
                            )
                            if (own != null) TextButton(onClick = { save(i, ""); renaming = -1 }) { Text("Use ${job.word} again") }
                        } else {
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                                    .then(if (host != null) Modifier.clickable(onClickLabel = "Rename ${c.name}") { typed = own.orEmpty(); renaming = i } else Modifier),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("${c.name} · ${own ?: job.word}", Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold))
                                if (host != null) Icon(Icons.Rounded.Edit, null, Modifier.padding(start = 8.dp).size(16.dp), tint = scheme.onSurfaceVariant)
                            }
                        }
                        // Your own word keeps the guide's job beside it, so the system is still there to learn from.
                        if (own != null && renaming != i) Text("Guide: ${job.word}", style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
                        Text(job.question, style = MaterialTheme.typography.bodyMedium.copy(fontStyle = FontStyle.Italic), color = scheme.onSurfaceVariant)
                        if (job.marks.isNotBlank()) Text(job.marks, style = MaterialTheme.typography.bodyMedium)
                        if (job.signals.isNotBlank()) Text("Look for: ${job.signals}", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                    }
                }
            }
            Text("Check the other five before Yellow. Yellow is the easy colour and takes over.",
                Modifier.padding(top = 20.dp), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            if (ColourNames.anyOwn(names) && host != null && VaultNotes.hasVault(host.settings.value)) Text(
                "Your words are kept in ${ColourKey.FILE} in your vault. Highlights keep their coloured circles.",
                Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
            )
        }
    }
}

/** Opens the colour guide from anywhere: a menu only calls [show]. Every app draws it once, in its theme. */
object ColourGuide {
    val open = kotlinx.coroutines.flow.MutableStateFlow(false)
    fun show() { open.value = true }
}

/** Draws the colour guide when something asked for it. In [MarginaliaTheme], so every screen of every app has it. */
@Composable
fun ColourGuideHost() {
    val open by ColourGuide.open.collectAsState()
    if (open) ColourGuideSheet { ColourGuide.open.value = false }
}

/** The ⋮ menu row that opens the colour guide. [close] closes the menu first. */
@Composable
fun ColourGuideMenuItem(close: () -> Unit = {}) = MenuItem(
    text = { Text("Colour guide") },
    leadingIcon = { Icon(Icons.Rounded.Palette, null) },
    onClick = { close(); ColourGuide.show() },
)

/**
 * The colour dots where you make a highlight, with ? for the colour guide and, when AI is on, Check: one tap and
 * AI says which colour fits these words and why, right away. [passage] is the highlighted text.
 */
@Composable
fun ColourPicker(picked: Int, passage: String, modifier: Modifier = Modifier, around: String = "", onPick: (Int) -> Unit) {
    val ctx = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var answer by remember(passage) { mutableStateOf(ColourCoach.cached(ctx, passage)) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val canCheck = ColourCoach.shown(ctx) && passage.isNotBlank()
    Column(modifier) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            ColorDots(picked, Modifier.weight(1f), onPick)
            if (canCheck && answer == null) TextButton(onClick = {
                busy = true; error = ""
                scope.launch {
                    runCatching { ColourCoach.ask(ctx, passage, around) }.onSuccess { answer = it }.onFailure { error = it.message ?: "Could not check. Try again." }
                    busy = false
                }
            }, enabled = !busy) { Text(if (busy) "Checking…" else "Check") }
            IconButton(onClick = { ColourGuide.show() }) { Icon(Icons.AutoMirrored.Rounded.HelpOutline, "What each colour is for") }
        }
        // The picked colour's meaning, in your words once you named it. Tap it to change the words.
        val names = LocalSettings.current.colourNames
        if (picked in HighlightColors.indices && ColourNames.anyOwn(names)) Text(
            ColourNames.label(names, picked),
            Modifier.padding(start = 6.dp).clip(RoundedCornerShape(8.dp)).clickable(onClickLabel = "Name the colours") { ColourGuide.show() }.padding(horizontal = 4.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant,
        )
        val a = answer
        if (a != null) {
            val fits = a.colour == picked
            val name = if (a.colour < 0) "No mark" else ColourNames.label(names, a.colour)
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.Top) {
                if (a.colour >= 0) Box(Modifier.padding(top = 4.dp).size(12.dp).clip(CircleShape).background(Color(HighlightColors[a.colour].ui)))
                Column(Modifier.weight(1f).padding(start = 8.dp)) {
                    Text(if (fits) "$name. Your colour fits." else "$name fits better.", style = MaterialTheme.typography.labelLarge)
                    Text(a.why, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
                if (!fits && a.colour >= 0) TextButton(onClick = { onPick(a.colour) }) { Text("Use it") }
            }
        }
        if (error.isNotBlank()) Text(error, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = scheme.error)
    }
}
