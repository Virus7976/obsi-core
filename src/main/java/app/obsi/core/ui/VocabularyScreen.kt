package app.obsi.core.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.TaskAlt
import androidx.compose.material.icons.rounded.School
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.obsi.core.data.VocabWord
import app.obsi.core.data.Vocabulary
import app.obsi.core.share.SharedVocab

private val VocabSorts = listOf(
    SortChoice("added", "Date added", firstDown = true),
    SortChoice("word", "A to Z", firstDown = false),
    SortChoice("source", "Where from", firstDown = false),
)

/**
 * Every word you saved, from every Obsi app and device. Search them, narrow to Learning or Known, sort,
 * tap one for its full meaning, or practise the ones you are learning.
 */
@Composable
fun VocabularyScreen(onBack: () -> Unit, onOpenUrl: (String) -> Unit) {
    val ctx = LocalContext.current
    val vocab = remember { Vocabulary.get(ctx) }
    val words by vocab.words.collectAsState()
    // The newest words from the other apps, each time the list opens.
    LaunchedEffect(Unit) { runCatching { SharedVocab.pull(ctx) }; runCatching { app.obsi.core.data.CardsNote.pull(ctx) } }
    var adding by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<VocabWord?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var status by rememberSaveable { mutableStateOf("all") }
    var sort by rememberSaveable { mutableStateOf("added") }
    var down by rememberSaveable { mutableStateOf(true) }
    var open by remember { mutableStateOf<VocabWord?>(null) }
    val scheme = MaterialTheme.colorScheme

    val learning = words.count { !it.known }
    val known = words.size - learning
    val shown = words.filter { w ->
        (status == "all" || (status == "known") == w.known) &&
            (query.isBlank() || listOf(w.word, w.meaning, w.source, w.context).any { it.contains(query.trim(), true) })
    }.sortedFor(VocabSorts.firstOrNull { it.id == sort }, down) { list ->
        when (sort) {
            "word" -> list.sortedBy { it.word.lowercase() }
            "source" -> list.sortedWith(compareBy({ it.source.ifBlank { "￿" }.lowercase() }, { it.word.lowercase() }))
            else -> list.sortedByDescending { it.addedAt }
        }
    }

    BackHandler(onBack = onBack)
    Column(Modifier.fillMaxSize().background(scheme.surface).statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            Column(Modifier.weight(1f)) {
                Text("Vocabulary", style = MaterialTheme.typography.titleLarge)
                Text(
                    if (words.isEmpty()) "No words yet" else "${words.size} word${if (words.size == 1) "" else "s"} · $known known · $learning in Review",
                    style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = { adding = true }) { Icon(androidx.compose.material.icons.Icons.Rounded.Add, "Add") }
        }
        if (words.isNotEmpty()) {
            SearchField(query, { query = it }, "Search your words", Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item("status") {
                    MenuChip(
                        listOf(MenuChoice("all", "All words", words.size), MenuChoice("learning", "Learning", learning), MenuChoice("known", "Known", known)),
                        status, { status = it },
                    )
                }
                item("sort") { SortChip(VocabSorts, sort, down, { s, d -> sort = s; down = d }) }
            }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 40.dp)) {
            if (words.isEmpty()) item("empty") {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Rounded.School, null, Modifier.size(40.dp), tint = scheme.primary)
                    Text("Save words as you read", Modifier.padding(top = 14.dp), style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Hold a word, tap Look up, then Save. Or tap + to add a word or a card. They come up in Review, in every Obsi app.",
                        Modifier.padding(top = 6.dp), textAlign = TextAlign.Center, color = scheme.onSurfaceVariant,
                    )
                }
            } else if (shown.isEmpty()) item("none") {
                Text("No word matches.", Modifier.padding(16.dp), color = scheme.onSurfaceVariant)
            }
            items(shown, key = { it.key }) { w -> WordRow(w) { if (w.own) editing = w else open = w } }
        }
    }
    open?.let { w -> LookupSheet(w.word, w.context, w.source, w.sourceId, onOpenUrl = onOpenUrl, onDismiss = { open = null }) }
    if (adding) AddCardSheet(onDismiss = { adding = false }, onOpenUrl = onOpenUrl)
    editing?.let { w -> EditCardDialog(w, onDismiss = { editing = null }) }
}

@Composable
private fun WordRow(w: VocabWord, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(app.obsi.core.data.CardImages.text(w.word).ifBlank { "Picture card" }, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (w.known) Icon(Icons.Rounded.TaskAlt, "Known", Modifier.padding(start = 6.dp).size(16.dp), tint = scheme.primary)
            }
            if (w.meaning.isNotBlank()) Text(w.meaning, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            val from = listOf(w.source, w.app).filter { it.isNotBlank() }.joinToString(" · ")
            if (from.isNotBlank()) Text(from, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
        }
    }
}

