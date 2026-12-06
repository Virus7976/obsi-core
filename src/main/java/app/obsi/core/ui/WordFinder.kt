package app.obsi.core.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import app.obsi.core.ObsiHost
import app.obsi.core.data.Vocabulary
import app.obsi.core.data.WordSearch
import kotlinx.coroutines.delay

/**
 * A box to type a word in, with the words you may mean under it as you type: your saved words first,
 * then the dictionary's guesses, spelling slips fixed. A tap or the keyboard's Search picks one.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WordPicker(
    query: String,
    onQuery: (String) -> Unit,
    onPick: (String) -> Unit,
    modifier: Modifier = Modifier,
    focus: FocusRequester = remember { FocusRequester() },
) {
    val ctx = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val vocab = remember { Vocabulary.get(ctx) }
    val words by vocab.words.collectAsState()
    val savedKeys = remember(words) { words.map { it.word.lowercase() }.toSet() }
    val local = remember(query, words) { WordSearch.local(query, words.filter { it.kind == "word" || it.kind.isBlank() }.map { it.word }) }
    var remote by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(query) {
        if (query.isBlank()) { remote = emptyList(); return@LaunchedEffect }
        delay(250)
        remote = WordSearch.suggest(query)
    }
    val list = WordSearch.merge(local, remote)
    fun go() { WordSearch.best(query, local, remote).takeIf { it.isNotBlank() }?.let(onPick) }

    Column(modifier) {
        OutlinedTextField(
            query, onQuery, Modifier.fillMaxWidth().focusRequester(focus),
            placeholder = { Text("Type a word") },
            leadingIcon = { Icon(Icons.Rounded.Search, null) },
            trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { onQuery("") }) { Icon(Icons.Rounded.Close, "Clear") } },
            singleLine = true,
            shape = RoundedCornerShape(28.dp),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, imeAction = ImeAction.Search, autoCorrectEnabled = false),
            keyboardActions = KeyboardActions(onSearch = { go() }),
        )
        if (query.isNotBlank()) Column(Modifier.padding(top = 6.dp)) {
            list.forEach { w ->
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { onPick(w) }.padding(horizontal = 16.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(w, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (w.lowercase() in savedKeys) Text("Saved", style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
                }
            }
        }
    }
}

/**
 * Look up any word: type it (spelled however), pick it, read its meanings and save it. The meanings open
 * in place of this sheet, and Back comes back to the word you typed.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DictionarySheet(onDismiss: () -> Unit, onOpenUrl: (String) -> Unit, start: String = "") {
    var query by rememberSaveable { mutableStateOf(start) }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }
    val shown = open
    if (shown != null) {
        LookupSheet(shown, onOpenUrl = onOpenUrl, onDismiss = { open = null })
        return
    }
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    LaunchedEffect(Unit) { state.awaitOpen(); runCatching { focus.requestFocus() } }
    SmoothSheet(onDismissRequest = onDismiss, sheetState = state) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding().padding(start = 20.dp, end = 20.dp, bottom = 28.dp)) {
            Text("Look up a word", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(12.dp))
            WordPicker(query, { query = it }, onPick = { open = it }, focus = focus)
        }
    }
}

/** The dictionary on its own, over whatever is on screen. Opened from the app icon's "Look up a word". */
class DictionaryActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val host = application as? ObsiHost ?: run { finish(); return }
        setContent {
            val s by host.settings.state.collectAsState()
            MarginaliaTheme(s) {
                DictionarySheet(onDismiss = { finish() }, onOpenUrl = { openInBrowser(this, it) })
            }
        }
    }
}

/**
 * In search: one row that looks the words up in the dictionary, spelling slips fixed ("ephemral" shows
 * "ephemeral"). Only for one or two words. A tap opens the meaning; Back comes back to search.
 */
fun androidx.compose.foundation.lazy.LazyListScope.lookUpWord(query: String, onOpenUrl: ((String) -> Unit)? = null) {
    if (!Dictionary.isWord(query)) return
    item(key = "look-up-word") { LookUpRow(query, onOpenUrl) }
}

@Composable
private fun LookUpRow(query: String, onOpenUrl: ((String) -> Unit)?) {
    val scheme = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    var guess by remember(query) { mutableStateOf(app.obsi.core.data.Lookup.clean(query)) }
    LaunchedEffect(query) {
        delay(250)
        val remote = WordSearch.suggest(query)
        guess = WordSearch.best(query, emptyList(), remote)
    }
    var open by remember { mutableStateOf<String?>(null) }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).clip(RoundedCornerShape(22.dp))
            .background(scheme.surfaceContainer).clickable { open = guess }.padding(horizontal = 18.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Search, null, Modifier.size(20.dp), tint = scheme.primary)
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(guess, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("Look up in the dictionary", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        }
    }
    open?.let { w -> LookupSheet(w, onOpenUrl = onOpenUrl ?: { openInBrowser(ctx, it) }, onDismiss = { open = null }) }
}

object Dictionary {
    /** One or two words of letters: worth a dictionary row in search. */
    fun isWord(query: String): Boolean {
        val q = query.trim()
        return q.length >= 2 && q.length <= 40 && q.split(Regex("\\s+")).size <= 2 && q.all { it.isLetter() || it == ' ' || it == '-' || it == '\'' }
    }

    /** Puts "Look up a word" on the app icon's long-press menu. */
    fun start(context: Context) {
        runCatching {
            val c = context.applicationContext
            val intent = Intent(c, DictionaryActivity::class.java).setAction(Intent.ACTION_VIEW)
            val shortcut = ShortcutInfoCompat.Builder(c, "obsi-lookup")
                .setShortLabel("Look up a word")
                .setLongLabel("Look up a word")
                .setIcon(IconCompat.createWithResource(c, app.obsi.core.R.drawable.obsi_ic_lookup))
                .setIntent(intent)
                .build()
            ShortcutManagerCompat.pushDynamicShortcut(c, shortcut)
        }
    }
}
