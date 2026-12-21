package app.obsi.core.ui

import androidx.lifecycle.repeatOnLifecycle
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.speech.tts.TextToSpeech
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.TaskAlt
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.School
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.fromHtml
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.obsi.core.ai.Ai
import app.obsi.core.data.Bookmark
import app.obsi.core.data.Highlight
import app.obsi.core.data.HighlightColors
import app.obsi.core.data.Lookup
import app.obsi.core.data.VocabWord
import app.obsi.core.data.Vocabulary
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/*
 * The parts a real reader has, shared by every Obsi app that shows long text: look up a word, translate,
 * bookmarks and notes, jump anywhere, brightness, page turns with the volume keys, speed reading,
 * one paragraph at a time, reading stats and the words you are learning.
 */

// ---------- look up ----------

/** The first meaning of [word], small, under a meaning that only points to it. A tap opens the word. */
@Composable
private fun OtherMeaning(word: String, lang: String, onOpen: () -> Unit) {
    val meaning by androidx.compose.runtime.produceState("", word) {
        value = runCatching { Lookup.find(word, lang) }.getOrNull()?.parts?.firstOrNull()?.senses?.firstOrNull()?.html?.let { Lookup.stripTags(it) }.orEmpty()
    }
    if (meaning.isBlank()) return
    val scheme = MaterialTheme.colorScheme
    Text(
        buildAnnotatedString {
            withStyle(SpanStyle(color = scheme.primary, fontWeight = FontWeight.SemiBold)) { append(word) }
            append(": "); append(meaning)
        },
        Modifier.padding(top = 6.dp).clip(RoundedCornerShape(8.dp)).clickable(onClick = onOpen).padding(vertical = 2.dp),
        style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant,
    )
}

/**
 * A word's meanings, right where you read: hear it, save it to your vocabulary, its meanings from
 * Wiktionary with their examples, a Wikipedia summary (with a picture when there is one), and quick
 * searches on the web. A link inside a meaning looks that word up in place; Back steps back.
 *
 * @param context the sentence the word was in, kept with the word when you save it.
 */
@Composable
fun LookupSheet(
    word: String,
    context: String = "",
    source: String = "",
    sourceId: String = "",
    lang: String = "en",
    onOpenUrl: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val vocab = remember { Vocabulary.get(ctx) }
    val kept by vocab.words.collectAsState()
    var current by remember { mutableStateOf(Lookup.clean(word)) }
    val trail = remember { androidx.compose.runtime.mutableStateListOf<String>() }
    var result by remember { mutableStateOf<Lookup.Result?>(null) }
    var loading by remember { mutableStateOf(true) }
    LaunchedEffect(current) {
        loading = true
        result = runCatching { Lookup.find(current, lang) }.getOrNull()
        loading = false
    }
    // Only when nothing is found: the words the spelling may have meant.
    var guesses by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(current, loading) {
        guesses = emptyList()
        val r = result
        if (loading || r == null || trail.isNotEmpty()) return@LaunchedEffect
        // You always get a real meaning. When the dictionary has nothing, or only "plural of brassière" or
        // "comparative form of brassy", AI reads the sentence and says the word that was meant ("brassier" in a book
        // means "brassiere"). Without AI, a form opens its base word. Back goes to the word as written.
        val only = Lookup.onlyFormOf(r)
        if (r.parts.isEmpty() && r.wiki == null || only != null) {
            val firstMeaning = r.parts.firstOrNull()?.senses?.firstOrNull()?.html?.let { Lookup.stripTags(it) }.orEmpty()
            val fixed = runCatching { app.obsi.core.ai.Spelling.fix(ctx, current, context, if (only != null) firstMeaning else "") }.getOrNull()
                ?: only?.takeIf { !it.equals(current, true) }
            if (fixed != null) { trail += current; current = fixed; return@LaunchedEffect }
        }
        if (r.parts.isEmpty() && r.wiki == null) guesses = runCatching { app.obsi.core.data.WordSearch.suggest(current) }.getOrDefault(emptyList())
    }
    var similar by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(current) { similar = emptyList(); similar = runCatching { Lookup.similar(current) }.getOrDefault(emptyList()) }
    // The short plain meaning that goes on the card when you save the word.
    var plain by remember { mutableStateOf("") }
    LaunchedEffect(current) { plain = ""; plain = runCatching { Lookup.plain(current) }.getOrDefault("") }
    val speaker = remember { mutableStateOf<TextToSpeech?>(null) }
    DisposableEffect(Unit) {
        var t: TextToSpeech? = null
        t = TextToSpeech(ctx) { ok -> if (ok == TextToSpeech.SUCCESS) speaker.value = t }
        onDispose { runCatching { t.stop(); t.shutdown() } }
    }
    val here = kept.firstOrNull { it.word.equals(current, true) }
    // The sentence goes with the word you held, not with a word reached through a link.
    val sentence = if (trail.isEmpty()) context else ""
    fun save() {
        val meaning = plain.ifBlank { result?.parts?.firstOrNull()?.senses?.firstOrNull()?.html?.let { Lookup.stripTags(it) }.orEmpty().take(200) }
        vocab.put(VocabWord(current, "learning", sentence.take(400), if (trail.isEmpty()) source else "", if (trail.isEmpty()) sourceId else "",
            meaning, System.currentTimeMillis(), app.obsi.core.Brand.app.title))
    }
    // Linked words are only coloured: underlined, almost every word of a meaning is a line.
    val links = TextLinkStyles(SpanStyle(color = scheme.primary))
    val more = remember { androidx.compose.runtime.mutableStateMapOf<Int, Boolean>() }
    LaunchedEffect(current) { more.clear() }
    val onLink = LinkInteractionListener { link ->
        val url = (link as? LinkAnnotation.Url)?.url ?: return@LinkInteractionListener
        // A Wiktionary link to another word opens it here. Anything else opens in the browser.
        val wiki = Regex("^(?:https?://en\\.wiktionary\\.org)?/wiki/([^#?]+)").find(url)?.groupValues?.get(1)
        if (wiki != null && ':' !in wiki) { trail += current; current = android.net.Uri.decode(wiki).replace('_', ' ') }
        else onOpenUrl(if (url.startsWith("/")) "https://en.wiktionary.org$url" else url)
    }

    SmoothSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)) {
        // Inside the sheet: the sheet takes Back before anything outside it. Back steps back to the last word.
        BackHandler(enabled = trail.isNotEmpty()) { current = trail.removeAt(trail.lastIndex) }
        LazyColumn(Modifier.fillMaxWidth().heightIn(min = 320.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 32.dp)) {
            item("head") {
                Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        if (trail.isNotEmpty()) Text(
                            "← " + trail.last(), Modifier.clip(RoundedCornerShape(8.dp)).clickable { current = trail.removeAt(trail.lastIndex) }.padding(vertical = 2.dp),
                            style = MaterialTheme.typography.labelLarge, color = scheme.primary,
                        )
                        Text(current, style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        val kinds = result?.parts?.map { it.name.lowercase() }?.filter { it.isNotBlank() }?.distinct().orEmpty()
                        if (kinds.isNotEmpty()) Text(kinds.joinToString(" · "), style = MaterialTheme.typography.bodyMedium.copy(fontStyle = FontStyle.Italic), color = scheme.onSurfaceVariant)
                    }
                    IconButton(onClick = { speaker.value?.speak(current, TextToSpeech.QUEUE_FLUSH, null, "word") }, enabled = speaker.value != null) {
                        Icon(Icons.AutoMirrored.Rounded.VolumeUp, "Say it")
                    }
                    WordStatusButton(here, onSave = ::save, onStatus = { vocab.setStatus(current, it) }, onRemove = { vocab.remove(current) })
                }
                // Where you met it, once it is saved.
                val seen = here?.context?.takeIf { it.isNotBlank() }
                if (seen != null) Surface(shape = RoundedCornerShape(18.dp), color = scheme.surfaceContainer, modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 10.dp)) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                        Text(markWord(seen, here.word, scheme.primary), style = MaterialTheme.typography.bodyMedium.copy(fontStyle = FontStyle.Italic))
                        val from = listOf(here.source, here.app).filter { it.isNotBlank() }.joinToString(" · ")
                        if (from.isNotBlank()) Text(from, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            if (loading) item("loading") {
                Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { androidx.compose.material3.LoadingIndicator() }
            }
            val r = result
            if (!loading && (r == null || (r.parts.isEmpty() && r.wiki == null))) item("none") {
                Column(Modifier.padding(horizontal = 24.dp, vertical = 24.dp)) {
                    Text(if (r == null) "Could not reach the dictionary. Check the internet." else "No meaning found for \"$current\".", color = scheme.onSurfaceVariant)
                    // A slip in the spelling: the words you may have meant. A tap looks one up here.
                    val meant = guesses.filter { !it.equals(current, true) }.take(5)
                    if (r != null && meant.isNotEmpty()) {
                        Text("Did you mean", Modifier.padding(top = 16.dp, bottom = 8.dp), style = MaterialTheme.typography.titleSmall, color = scheme.primary)
                        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            meant.forEach { g -> androidx.compose.material3.SuggestionChip(onClick = { trail += current; current = g }, label = { Text(g) }) }
                        }
                    }
                }
            }
            // Words with about the same meaning, under the first group of meanings. A tap looks one up here.
            fun similarItem() {
                if (similar.isNotEmpty()) item("similar") {
                    Column(Modifier.padding(top = 4.dp)) {
                        Text("Similar words", Modifier.padding(start = 28.dp, top = 8.dp, bottom = 4.dp), style = MaterialTheme.typography.titleSmall, color = scheme.primary)
                        androidx.compose.foundation.lazy.LazyRow(contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(similar) { s ->
                                androidx.compose.material3.SuggestionChip(onClick = { trail += current; current = s }, label = { Text(s) }, shape = CircleShape)
                            }
                        }
                    }
                }
            }
            if (!loading && r != null) {
                r.parts.forEachIndexed { pi, part ->
                    item("p$pi") {
                        val title = part.name.ifBlank { "Meaning" } + if (part.language.isNotBlank() && part.language != "English") " · ${part.language}" else ""
                        Card(title) {
                            // The first three meanings; the rest wait behind a tap, so a common word is not a wall of text.
                            val all = more[pi] == true || part.senses.size <= 4
                            (if (all) part.senses else part.senses.take(3)).forEachIndexed { i, sense ->
                                Row(Modifier.padding(top = if (i == 0) 0.dp else 10.dp)) {
                                    Text("${i + 1}", Modifier.width(22.dp), style = MaterialTheme.typography.bodyLarge, color = scheme.primary)
                                    Column(Modifier.weight(1f)) {
                                        Text(AnnotatedString.fromHtml(sense.html, links, onLink), style = MaterialTheme.typography.bodyLarge)
                                        // "In a didactic manner" or "past of run": what that other word means, right here.
                                        val bare = Lookup.stripTags(sense.html)
                                        val other = (Lookup.pointsTo(bare)?.second ?: Lookup.formOf(bare))?.takeIf { !it.equals(current, true) }
                                        if (other != null) OtherMeaning(other, lang) { trail += current; current = other }
                                        sense.examples.forEach { ex ->
                                            Text(AnnotatedString.fromHtml(ex, links, onLink), Modifier.padding(top = 4.dp),
                                                style = MaterialTheme.typography.bodyMedium.copy(fontStyle = FontStyle.Italic), color = scheme.onSurfaceVariant)
                                        }
                                    }
                                }
                            }
                            if (!all) TextButton(onClick = { more[pi] = true }, Modifier.padding(start = 12.dp, top = 4.dp)) {
                                val n = part.senses.size - 3
                                Text("Show $n more meaning${if (n == 1) "" else "s"}")
                            }
                        }
                    }
                    if (pi == 0) similarItem()
                }
                if (r.parts.isEmpty()) similarItem()
                val wiki = r.wiki
                if (wiki != null) item("wiki") {
                    Card("Wikipedia", inset = false) {
                        wiki.picture?.let { pic ->
                            coil3.compose.AsyncImage(
                                model = pic, contentDescription = wiki.title, contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxWidth().aspectRatio(16 / 10f),
                            )
                        }
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                            Text(buildAnnotatedString {
                                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(wiki.title) }
                                append(if (wiki.extract.startsWith(wiki.title)) wiki.extract.removePrefix(wiki.title) else "\n" + wiki.extract)
                            }, style = MaterialTheme.typography.bodyLarge)
                        }
                        ListRow("Read on Wikipedia", icon = Icons.AutoMirrored.Rounded.OpenInNew, titleColor = scheme.primary, onClick = { onOpenUrl(wiki.url) })
                    }
                }
            }
            if (!loading) item("web") {
                Column(Modifier.padding(top = 8.dp)) {
                    Text("Search the web", Modifier.padding(start = 28.dp, top = 8.dp, bottom = 4.dp), style = MaterialTheme.typography.titleSmall, color = scheme.primary)
                    androidx.compose.foundation.lazy.LazyRow(contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(Lookup.webSearches(current)) { (name, url) ->
                            androidx.compose.material3.SuggestionChip(onClick = { onOpenUrl(url) }, label = { Text(name) }, shape = CircleShape)
                        }
                    }
                    if (r != null && (r.parts.isNotEmpty() || r.wiki != null)) Text(
                        "Meanings: Wiktionary. Summary: Wikipedia. Both CC BY-SA." + if (similar.isNotEmpty()) " Similar words: Datamuse." else "", Modifier.padding(start = 28.dp, end = 28.dp, top = 14.dp),
                        style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/**
 * One button for a word in your vocabulary. Not saved: Save. Saved: it shows Learning or Known, and a tap
 * opens the choice to switch, or to remove it.
 */
@Composable
fun WordStatusButton(word: VocabWord?, onSave: () -> Unit, onStatus: (String) -> Unit, onRemove: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        if (word == null) {
            androidx.compose.material3.OutlinedButton(onClick = onSave, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp)) {
                Icon(Icons.Rounded.Add, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Save")
            }
        } else {
            FilledTonalButton(onClick = { open = true }, contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 14.dp, end = 8.dp)) {
                Icon(if (word.known) Icons.Rounded.TaskAlt else Icons.Rounded.School, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
                Text(if (word.known) "Known" else "Learning")
                Icon(Icons.Rounded.ArrowDropDown, null)
            }
        }
        DrawerMenu(open, { open = false }) {
            MenuItem({ Text("Learning") }, { onStatus("learning"); open = false },
                leadingIcon = { Icon(Icons.Rounded.School, null) }, trailingIcon = { if (word?.known == false) Icon(Icons.Rounded.Check, "Picked") })
            MenuItem({ Text("Known") }, { onStatus("mastered"); open = false },
                leadingIcon = { Icon(Icons.Rounded.TaskAlt, null) }, trailingIcon = { if (word?.known == true) Icon(Icons.Rounded.Check, "Picked") })
            HorizontalDivider()
            MenuItem({ Text("Remove from vocabulary") }, { onRemove(); open = false },
                leadingIcon = { Icon(Icons.Rounded.Delete, null) })
        }
    }
}

/** A titled rounded card, as in Settings: the title small and coloured above it. */
@Composable
private fun Card(title: String, inset: Boolean = true, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Text(title, Modifier.padding(start = 12.dp, top = 8.dp, bottom = 6.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
            Column(if (inset) Modifier.padding(16.dp) else Modifier, content = content)
        }
    }
}

/** [text] with [word] bold and coloured wherever it stands as a whole word. */
internal fun markWord(text: String, word: String, color: Color) = buildAnnotatedString {
    var at = 0
    if (word.isNotBlank()) Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(word) + "(?![\\p{L}\\p{N}])",RegexOption.IGNORE_CASE).findAll(text).forEach { m ->
        append(text.substring(at, m.range.first))
        withStyle(SpanStyle(color = color, fontWeight = FontWeight.Bold, fontStyle = FontStyle.Normal)) { append(m.value) }
        at = m.range.last + 1
    }
    append(text.substring(at))
}

// ---------- look up, translate and search, in one place for every reader ----------

/** The sheets that picked words open. Each app keeps one per screen and calls [attach] on its text view. */
class TextTools {
    var lookup by mutableStateOf<Pair<String, String>?>(null)
    var translate by mutableStateOf<String?>(null)
    var coach by mutableStateOf<CoachAsk?>(null)
    internal var paint: (Int, Int, Int) -> Unit = { _, _, _ -> }

    /** Offers Look up, Translate, Search and Which colour? on picked words. [onFind] finds words in the whole text. */
    fun attach(tv: TranscriptView, onFind: ((String) -> Unit)? = null) {
        tv.onLookUp = { word, sentence -> lookup = word to sentence }
        tv.onTranslate = { translate = it }
        tv.onFindText = onFind
        tv.onCoach = { a, b, text, around -> paint = { f, l, c -> tv.onPaint(f, l, c) }; coach = CoachAsk(a, b, text, around) }
    }
}

@Composable
fun rememberTextTools() = remember { TextTools() }

/** The Look up and Translate sheets of [tools], when one is open. */
@Composable
fun TextToolsSheets(tools: TextTools, source: String, sourceId: String, lang: String = "en", onOpenUrl: (String) -> Unit) {
    tools.lookup?.let { (word, sentence) ->
        LookupSheet(word, sentence, source, sourceId, lang.ifBlank { "en" }, onOpenUrl = { tools.lookup = null; onOpenUrl(it) }, onDismiss = { tools.lookup = null })
    }
    tools.translate?.let { t -> TranslateSheet(t, onOpenUrl = { tools.translate = null; onOpenUrl(it) }, onDismiss = { tools.translate = null }) }
    tools.coach?.let { c -> ColourCoachSheet(c, onPaint = tools.paint, onDismiss = { tools.coach = null }) }
}

/** Opens a link in the phone's browser. */
fun openInBrowser(context: Context, url: String) {
    runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

// ---------- translate ----------

/**
 * Translates picked words into the phone's language. With an AI set up it answers here; without one it
 * offers Google Translate in the browser. The AI gets only the picked words.
 */
@Composable
fun TranslateSheet(text: String, onOpenUrl: (String) -> Unit, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val language = remember { java.util.Locale.getDefault().getDisplayLanguage(java.util.Locale.ENGLISH).ifBlank { "English" } }
    val canAi = remember { runCatching { Ai.store(ctx); Ai.readyNow }.getOrDefault(false) }
    var answer by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(text) {
        if (!canAi) return@LaunchedEffect
        runCatching {
            Ai.ask(ctx, "Translate the text into $language. Reply with the translation only. If it is already in $language, explain it in plain words in one sentence.",
                text.take(1500), fast = true, maxTokens = 600).trim()
        }.onSuccess { answer = it }.onFailure { failed = it.message ?: "Could not translate." }
    }
    SmoothSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SheetHeader("Translate")
            Text(text, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, maxLines = 6, overflow = TextOverflow.Ellipsis)
            when {
                !canAi -> Text("Set up AI in Settings to translate here.", color = scheme.onSurfaceVariant)
                answer != null -> {
                    Surface(shape = RoundedCornerShape(18.dp), color = scheme.surfaceContainerHigh) {
                        Text(answer!!, Modifier.padding(16.dp), style = MaterialTheme.typography.bodyLarge)
                    }
                    TextButton(onClick = {
                        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Translation", answer))
                    }) { Icon(Icons.Rounded.ContentCopy, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Copy") }
                }
                failed != null -> Text(failed!!, color = scheme.error)
                else -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { androidx.compose.material3.LoadingIndicator() }
            }
            FilledTonalButton(onClick = { onOpenUrl(Lookup.translateUrl(text)) }) { Text("Open Google Translate") }
        }
    }
}

// ---------- bookmarks and notes ----------

/**
 * Your marks in this text, in two lists: bookmarks (add one for where you are) and highlights with notes.
 * Both can be searched; highlights can also be narrowed by colour or to the ones with a note.
 * Tapping one goes there. [place] says where a highlight is, like "23% in".
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun MarksSheet(
    bookmarks: List<Bookmark>,
    highlights: List<Highlight>,
    hereMarked: Boolean,
    onAddHere: () -> Unit,
    onGoWord: (Int) -> Unit,
    onRemoveBookmark: (Bookmark) -> Unit,
    onDismiss: () -> Unit,
    startOnNotes: Boolean = false,
    place: (Highlight) -> String = { "" },
    /** The auto bookmark: where you were really reading. Shown first. */
    autoMark: Bookmark? = null,
    /** Your reading place before each big move, newest first. Tapping one goes there and makes it your place. */
    earlier: List<Bookmark> = emptyList(),
    onUseEarlier: (Bookmark) -> Unit = {},
    /** The item these are from, so a colour AI picked can be taken here. */
    itemId: String = "",
) {
    val scheme = MaterialTheme.colorScheme
    var notes by remember { mutableStateOf(startOnNotes) }
    var query by remember { mutableStateOf("") }
    var colors by remember { mutableStateOf(emptySet<Int>()) }
    var onlyNotes by remember { mutableStateOf(false) }
    val tokens = query.trim().lowercase().split(' ').filter { it.isNotEmpty() }
    fun hit(vararg fields: String) = tokens.all { t -> fields.any { it.lowercase().contains(t) } }
    val allMarks = highlights.filter { it.w0 >= 0 }.sortedBy { it.w0 }
    val used = allMarks.map { it.color }.distinct().sorted()
    val shownMarks = allMarks.filter { (colors.isEmpty() || it.color in colors) && (!onlyNotes || it.note.isNotBlank()) && hit(it.text, it.note, it.tags.joinToString(" "), it.headline, it.about, it.source?.name.orEmpty()) }
    val shownBooks = bookmarks.sortedBy { it.word }.filter { hit(it.label) }
    SmoothSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!notes, { notes = false }, { Text("Bookmarks · ${bookmarks.size}") })
                FilterChip(notes, { notes = true }, { Text("Highlights · ${allMarks.size}") })
            }
        }
        val count = if (notes) allMarks.size else bookmarks.size
        if (count > 0) SearchField(query, { query = it }, if (notes) "Search highlights and notes" else "Search bookmarks")
        if (notes && allMarks.isNotEmpty() && (used.size > 1 || allMarks.any { it.note.isNotBlank() })) {
            androidx.compose.foundation.layout.FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (used.size > 1) used.forEach { i ->
                    val c = HighlightColors.getOrNull(i) ?: return@forEach
                    FilterChip(i in colors, { colors = if (i in colors) colors - i else colors + i }, { Text(c.name) },
                        leadingIcon = { Box(Modifier.size(12.dp).clip(CircleShape).background(Color(c.ui))) })
                }
                if (allMarks.any { it.note.isNotBlank() }) FilterChip(onlyNotes, { onlyNotes = !onlyNotes }, { Text("With notes") })
            }
        }
        // Colours AI thinks fit better: take them all with one tap. Each one also has its own Use it.
        val ideas = allMarks.filter { it.colourIdea in HighlightColors.indices && it.colourIdea != it.color }
        val host = app.obsi.core.ai.HighlightContext.host
        if (notes && ideas.isNotEmpty() && host != null && itemId.isNotBlank()) {
            TextButton(onClick = { host.recolour(itemId, ideas.associate { it.id to it.colourIdea }) }, Modifier.padding(horizontal = 12.dp)) {
                Text(if (ideas.size == 1) "Use 1 better colour" else "Use ${ideas.size} better colours")
            }
        }
        LazyColumn(Modifier.fillMaxWidth().heightIn(min = 240.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 32.dp)) {
            val filtering = tokens.isNotEmpty() || colors.isNotEmpty() || onlyNotes
            if (!notes) {
                item("add") {
                    TextButton(onClick = onAddHere, enabled = !hereMarked, modifier = Modifier.padding(horizontal = 4.dp)) {
                        Icon(Icons.Rounded.BookmarkAdd, null, Modifier.size(20.dp)); Spacer(Modifier.width(8.dp))
                        Text(if (hereMarked) "This place is bookmarked" else "Bookmark this place")
                    }
                }
                if (autoMark != null && tokens.isEmpty()) item("auto") {
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { onGoWord(autoMark.word) }.padding(horizontal = 8.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.History, null, tint = scheme.primary)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Where you were reading", style = MaterialTheme.typography.titleSmall, color = scheme.primary)
                            Text(autoMark.label.ifBlank { "A place" }, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                if (earlier.isNotEmpty() && tokens.isEmpty()) {
                    item("earlierhead") {
                        Text("Earlier places", Modifier.padding(start = 8.dp, top = 12.dp, bottom = 2.dp), style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant)
                    }
                    items(earlier, key = { "e" + it.id }) { e ->
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { onUseEarlier(e) }.padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.History, null, tint = scheme.onSurfaceVariant)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(e.label.ifBlank { "A place" }, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                                Text(if (System.currentTimeMillis() - e.createdAt < 60_000) "Just now" else android.text.format.DateUtils.getRelativeTimeSpanString(e.createdAt).toString(), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                            }
                        }
                    }
                }
                if (bookmarks.isEmpty() && autoMark == null) item("none") { Text("No bookmarks yet.", Modifier.padding(12.dp), color = scheme.onSurfaceVariant) }
                else if (shownBooks.isEmpty()) item("nomatch") { Text("No bookmark matches.", Modifier.padding(12.dp), color = scheme.onSurfaceVariant) }
                items(shownBooks, key = { "b" + it.id }) { b ->
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { onGoWord(b.word) }.padding(horizontal = 8.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Bookmark, null, tint = scheme.primary)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(marks(b.label.ifBlank { "A place" }, tokens, scheme.primary), maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                            Text(java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(b.createdAt)), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                        }
                        IconButton(onClick = { onRemoveBookmark(b) }) { Icon(Icons.Rounded.Delete, "Remove bookmark", tint = scheme.onSurfaceVariant) }
                    }
                }
            } else {
                if (allMarks.isEmpty()) item("none") { Text("No highlights yet. Hold a word, then tap Highlight.", Modifier.padding(12.dp), color = scheme.onSurfaceVariant) }
                else if (shownMarks.isEmpty() && filtering) item("nomatch") {
                    Column(Modifier.padding(12.dp)) {
                        Text("Nothing matches.", color = scheme.onSurfaceVariant)
                        TextButton(onClick = { query = ""; colors = emptySet(); onlyNotes = false }) { Text("Clear search and filters") }
                    }
                }
                items(shownMarks, key = { "h" + it.id }) { h ->
                    val accent = Color(HighlightColors[h.color.coerceIn(HighlightColors.indices)].ui)
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(18.dp)).background(scheme.surfaceContainer)
                            .clickable(onClickLabel = "Go to this highlight") { onGoWord(h.w0) }.height(androidx.compose.foundation.layout.IntrinsicSize.Min),
                    ) {
                        Box(Modifier.width(4.dp).fillMaxHeight().background(accent))
                        Column(Modifier.weight(1f).padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (h.text.isNotBlank()) Text(marks(h.text, tokens, scheme.primary), maxLines = 6, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                            QuoteSourceLine(h)
                            if (h.note.isNotBlank()) Text(
                                marks(h.note, tokens, scheme.primary),
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(scheme.surfaceContainerHighest).padding(horizontal = 10.dp, vertical = 6.dp),
                                style = MaterialTheme.typography.bodyMedium.copy(fontStyle = FontStyle.Italic),
                            )
                            HighlightAbout(itemId, h, all = highlights, lines = 2, quiet = true, onLink = { onGoWord(it.w0) })
                            val meta = listOf(place(h), h.tags.joinToString(" ") { "#$it" },
                                if (h.createdAt > 0) java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(h.createdAt)) else "")
                                .filter { it.isNotBlank() }
                            if (meta.isNotEmpty()) Text(meta.joinToString(" · "), style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

/** [text] with each searched word marked, so you can see why it matched. */
private fun marks(text: String, tokens: List<String>, color: Color): androidx.compose.ui.text.AnnotatedString =
    androidx.compose.ui.text.buildAnnotatedString {
        append(text)
        for (t in tokens) {
            var i = text.indexOf(t, 0, ignoreCase = true)
            while (i >= 0) {
                addStyle(androidx.compose.ui.text.SpanStyle(color = color, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, background = color.copy(alpha = 0.16f)), i, i + t.length)
                i = text.indexOf(t, i + t.length, ignoreCase = true)
            }
        }
    }

// ---------- jump anywhere ----------

/** A chapter for the jump slider: its name and where it starts, from 0 to 1. */
class ChapterMark(val title: String, val at: Float)

/**
 * A slider over the whole text, like a book's progress bar. While you drag, it shows the chapter there.
 * The arrows go to the chapter before or after.
 */
@Composable
fun JumpSheet(
    at: Float,
    chapters: List<ChapterMark>,
    pageLabel: (Float) -> String,
    onJump: (Float) -> Unit,
    onDismiss: () -> Unit,
    pages: Int = 0,
    pageFraction: ((Int) -> Float)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    var value by remember { mutableFloatStateOf(at) }
    var typed by remember { mutableStateOf("") }
    val byPage = pages > 1 && pageFraction != null
    fun go() {
        val f = goToFraction(typed, if (byPage) pages else 0) { p -> pageFraction?.invoke(p) ?: 0f } ?: return
        value = f
        onJump(f)
        typed = ""
    }
    val chapter = chapters.lastOrNull { it.at <= value + 0.0001f }
    SmoothSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp)) {
            Text(chapter?.title ?: "The beginning", style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${(value * 100).toInt()}% · ${pageLabel(value)}", style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                // A page or a % typed in: the slider is too coarse for one page of a long book.
                androidx.compose.material3.OutlinedTextField(
                    value = typed,
                    onValueChange = { t -> typed = t.filter { it.isDigit() || it == '%' || it == '.' }.take(6) },
                    modifier = Modifier.width(112.dp),
                    singleLine = true,
                    placeholder = { Text(if (byPage) "Page" else "%") },
                    shape = RoundedCornerShape(50),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.Number,
                        imeAction = androidx.compose.ui.text.input.ImeAction.Go,
                    ),
                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(onGo = { go() }),
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = {
                    val prev = chapters.lastOrNull { it.at < value - 0.002f }?.let { c -> if (value - c.at < 0.004f) chapters.lastOrNull { it.at < c.at } ?: c else c }
                    value = prev?.at ?: 0f; onJump(value)
                }) { Icon(Icons.Rounded.SkipPrevious, "Chapter before") }
                Slider(value = value, onValueChange = { value = it }, onValueChangeFinished = { onJump(value) }, modifier = Modifier.weight(1f))
                IconButton(onClick = {
                    chapters.firstOrNull { it.at > value + 0.002f }?.let { value = it.at; onJump(value) }
                }, enabled = chapters.any { it.at > value + 0.002f }) { Icon(Icons.Rounded.SkipNext, "Next chapter") }
            }
        }
    }
}

/**
 * Where a typed "Go to" lands, from 0 to 1, or null when it is not a place. "45%" is a percent. A plain
 * number is a page when the text has [pages] pages (more than one), else a percent.
 */
fun goToFraction(text: String, pages: Int, pageFraction: (Int) -> Float): Float? {
    val t = text.trim()
    if (t.isEmpty()) return null
    val percent = t.endsWith("%") || pages <= 1
    val n = t.trimEnd('%').trim().toDoubleOrNull() ?: return null
    if (percent) return (n / 100.0).toFloat().coerceIn(0f, 1f)
    val p = n.toInt().coerceIn(1, pages)
    return pageFraction(p).coerceIn(0f, 1f)
}

/** "Back to 34%" after a jump, so a jump is never a way to lose your place. */
@Composable
fun BackToChip(label: String, onBack: () -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier) {
    Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.inverseSurface, shadowElevation = 6.dp, modifier = modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.clickable(onClick = onBack).padding(start = 16.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
                color = MaterialTheme.colorScheme.inverseOnSurface, style = MaterialTheme.typography.labelLarge)
            IconButton(onClick = onClose, modifier = Modifier.size(36.dp)) { Icon(Icons.Rounded.Close, "Hide", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.inverseOnSurface) }
        }
    }
}

// ---------- brightness ----------

/** Sets the screen brightness while this is on screen. Below 0 follows the phone. */
@Composable
fun ReaderBrightness(value: Float) {
    val activity = LocalContext.current as? Activity ?: return
    DisposableEffect(value) {
        val w = activity.window
        w.attributes = w.attributes.apply { screenBrightness = if (value < 0f) WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE else value.coerceIn(0.01f, 1f) }
        onDispose { w.attributes = w.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE } }
    }
}

@Composable
fun BrightnessSheet(value: Float, onChange: (Float) -> Unit, onDismiss: () -> Unit) {
    val follow = value < 0f
    SmoothSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp)) {
            Text("Brightness", style = MaterialTheme.typography.titleMedium)
            Slider(value = if (follow) 0.5f else value, onValueChange = { onChange(it.coerceAtLeast(0.01f)) }, valueRange = 0.01f..1f)
            Row(Modifier.fillMaxWidth().clickable { onChange(if (follow) 0.5f else -1f) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Follow the phone", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                Switch(checked = follow, onCheckedChange = { onChange(if (it) -1f else 0.5f) })
            }
            // The phone's media volume, for read aloud. The volume keys may be turning pages.
            val ctx = LocalContext.current
            val am = remember { ctx.getSystemService(android.content.Context.AUDIO_SERVICE) as? android.media.AudioManager }
            if (am != null) {
                val max = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                var vol by remember { mutableStateOf(am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC).toFloat()) }
                Spacer(Modifier.height(12.dp))
                Text("Volume", style = MaterialTheme.typography.titleMedium)
                Slider(
                    value = vol, valueRange = 0f..max.toFloat(), steps = (max - 1).coerceAtLeast(0),
                    onValueChange = { vol = it; am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, it.toInt(), 0) },
                )
            }
        }
    }
}

// ---------- volume keys ----------

/** The volume keys turn pages while a reader is open. The app's Activity passes its key presses to [handle]. */
object ReaderKeys {
    @Volatile var onTurn: ((forward: Boolean) -> Unit)? = null

    /** Set while a reader is open. When sound is playing, the volume keys change the volume as usual. */
    @Volatile var audio: android.media.AudioManager? = null

    /** Call from Activity.dispatchKeyEvent. Returns true when the key turned a page. */
    fun handle(event: KeyEvent): Boolean {
        val turn = onTurn ?: return false
        if (audio?.isMusicActive == true) return false
        val forward = when (event.keyCode) {
            KeyEvent.KEYCODE_VOLUME_DOWN -> true
            KeyEvent.KEYCODE_VOLUME_UP -> false
            else -> return false
        }
        if (event.action == KeyEvent.ACTION_DOWN) turn(forward)
        return true
    }
}

/** While this is on screen and [enabled], the volume keys call [onTurn]. */
@Composable
fun VolumePageTurns(enabled: Boolean, onTurn: (forward: Boolean) -> Unit) {
    val latest by rememberUpdatedState(onTurn)
    val ctx = LocalContext.current
    DisposableEffect(Unit) {
        ReaderKeys.audio = ctx.getSystemService(android.content.Context.AUDIO_SERVICE) as? android.media.AudioManager
        onDispose { ReaderKeys.audio = null }
    }
    DisposableEffect(enabled) {
        val mine: (Boolean) -> Unit = { latest(it) }
        if (enabled) ReaderKeys.onTurn = mine
        onDispose { if (ReaderKeys.onTurn === mine) ReaderKeys.onTurn = null }
    }
}

// ---------- reading time ----------

/**
 * Counts the time you spend reading: [onAdd] gets the milliseconds every 15 seconds while the screen is
 * open and you moved in the last 3 minutes. A phone left open on a page does not count.
 *
 * With [seen] (what is read, for Auto track in ObsiTime), ObsiTime hears "reading" on the first counted tick and
 * "stopped" when you go idle or leave the screen. Only on those edges: the ticks in between send nothing.
 */
@Composable
fun ReadTimer(lastMoveAt: () -> Long, seen: app.obsi.core.time.Seen? = null, onAdd: (Long) -> Unit) {
    val move by rememberUpdatedState(lastMoveAt)
    val add by rememberUpdatedState(onAdd)
    val item by rememberUpdatedState(seen)
    val ctx = LocalContext.current
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    // Ticks only while the screen is in front: nothing wakes up for a reader left behind another app.
    LaunchedEffect(owner) {
        owner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            // The item ObsiTime was told is being read, or null when it was told nothing (or "stopped").
            var told: app.obsi.core.time.Seen? = null
            fun tell(s: app.obsi.core.time.Seen, active: Boolean) =
                app.obsi.core.time.TimeClient.seen(ctx, s.copy(active = active, at = System.currentTimeMillis()))
            try {
                var last = System.currentTimeMillis()
                while (true) {
                    delay(15_000)
                    val now = System.currentTimeMillis()
                    if (now - move() < 180_000) {
                        add((now - last).coerceAtMost(30_000))
                        val s = item
                        if (s != null && (told?.id != s.id)) {
                            told?.let { tell(it, false) }
                            tell(s, true)
                            told = s
                        }
                    } else told?.let { tell(it, false); told = null }
                    last = now
                }
            } finally {
                // Leaving the screen (or the app going behind another) stops it.
                told?.let { tell(it, false) }
            }
        }
    }
}

/** How long after the last move of the page a reader lets the screen turn off. */
const val SCREEN_IDLE_MS = 5 * 60_000L

/** "1 h 5 min", "12 min", "under a minute". */
fun readTimeLabel(ms: Long): String {
    val min = ms / 60_000
    return when {
        min < 1 -> "under a minute"
        min < 60 -> "$min min"
        else -> "${min / 60} h ${min % 60} min"
    }
}

/** Facts about one book or article, as rows of a name and a value. */
@Composable
fun StatsSheet(title: String, rows: List<Pair<String, String>>, onDismiss: () -> Unit) {
    SmoothSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 28.dp)) {
            SheetHeader(title)
            Spacer(Modifier.height(8.dp))
            rows.forEach { (k, v) ->
                Row(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                    Text(k, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(v, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.End)
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            }
        }
    }
}

// ---------- speed reading ----------

/** How long a word stays: longer after a comma or the end of a sentence, and for long words. */
internal fun speedDelay(word: String, wpm: Int): Long {
    val base = 60_000L / wpm.coerceIn(60, 2000)
    val tail = word.trimEnd('"', '\'', '”', '’', ')')
    return when {
        tail.endsWith('.') || tail.endsWith('!') || tail.endsWith('?') -> base * 2
        tail.endsWith(',') || tail.endsWith(';') || tail.endsWith(':') -> base * 3 / 2
        word.length > 9 -> base * 13 / 10
        else -> base
    }
}

/** The letter the eye rests on: a little left of the middle. */
internal fun focusLetter(word: String): Int = when (val n = word.length) {
    0, 1 -> 0
    in 2..5 -> 1
    in 6..9 -> 2
    in 10..13 -> 3
    else -> (n * 0.3f).toInt()
}

/**
 * Speed reading: one word at a time in the middle of the screen, its focus letter in colour and always in
 * the same place, so the eye does not move. Tap to pause. [onClose] gets the word you stopped at.
 */
@Composable
fun SpeedReader(words: List<String>, start: Int, wpm: Int, onWpm: (Int) -> Unit, onClose: (Int) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    var i by remember { mutableIntStateOf(start.coerceIn(0, (words.size - 1).coerceAtLeast(0))) }
    var playing by remember { mutableStateOf(true) }
    BackHandler { onClose(i) }
    LaunchedEffect(playing, wpm) {
        while (playing && i < words.lastIndex) {
            delay(speedDelay(words[i], wpm))
            i++
        }
        if (i >= words.lastIndex) playing = false
    }
    Surface(Modifier.fillMaxSize(), color = scheme.background) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { onClose(i) }) { Icon(Icons.Rounded.Close, "Close speed reading") }
                Text("Speed reading", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Text("${words.size - i} words left", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, modifier = Modifier.padding(end = 12.dp))
            }
            Box(Modifier.weight(1f).fillMaxWidth().clickable { playing = !playing }, contentAlignment = Alignment.Center) {
                val w = words.getOrNull(i).orEmpty()
                val f = focusLetter(w)
                // The word is split at its focus letter, which sits on the middle line.
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(w.take(f), Modifier.weight(1f), textAlign = TextAlign.End, fontSize = 40.sp, fontFamily = FontFamily.Serif, maxLines = 1)
                    Text(w.getOrNull(f)?.toString().orEmpty(), color = scheme.primary, fontSize = 40.sp, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold)
                    Text(if (w.length > f + 1) w.substring(f + 1) else "", Modifier.weight(1f), fontSize = 40.sp, fontFamily = FontFamily.Serif, maxLines = 1)
                }
                Box(Modifier.align(Alignment.Center).padding(top = 90.dp).width(2.dp).height(14.dp).background(scheme.primary.copy(alpha = 0.5f)))
                if (!playing) Text("Paused. Tap to go on.", Modifier.align(Alignment.BottomCenter).padding(bottom = 40.dp), color = scheme.onSurfaceVariant)
            }
            Slider(value = if (words.size <= 1) 0f else i.toFloat() / words.lastIndex, onValueChange = { i = (it * words.lastIndex).toInt() }, modifier = Modifier.padding(horizontal = 20.dp))
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                FilledTonalButton(onClick = { onWpm((wpm - 25).coerceAtLeast(100)) }) { Text("Slower") }
                FilledTonalIconButton(onClick = { playing = !playing }, modifier = Modifier.size(56.dp)) {
                    Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (playing) "Pause" else "Play")
                }
                FilledTonalButton(onClick = { onWpm((wpm + 25).coerceAtMost(1000)) }) { Text("Faster") }
            }
            Text("$wpm words a minute", Modifier.fillMaxWidth().padding(bottom = 12.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        }
    }
}

// ---------- one paragraph at a time ----------

/**
 * Paragraph mode: one paragraph at a time, large, with nothing else on the screen. Tap the right side or
 * swipe left for the next one. [onClose] gets the paragraph you stopped at.
 */
@Composable
fun ParagraphReader(paragraphs: List<String>, start: Int, onClose: (Int) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    var i by remember { mutableIntStateOf(start.coerceIn(0, (paragraphs.size - 1).coerceAtLeast(0))) }
    BackHandler { onClose(i) }
    val scope = rememberCoroutineScope()
    Surface(Modifier.fillMaxSize(), color = scheme.background) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { onClose(i) }) { Icon(Icons.Rounded.Close, "Close paragraph mode") }
                Text("Paragraph ${i + 1} of ${paragraphs.size}", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            }
            var drag by remember { mutableFloatStateOf(0f) }
            Box(
                Modifier.weight(1f).fillMaxWidth()
                    .pointerInput(paragraphs.size) {
                        detectHorizontalDragGestures(
                            onDragEnd = {
                                if (drag < -80) i = (i + 1).coerceAtMost(paragraphs.lastIndex)
                                else if (drag > 80) i = (i - 1).coerceAtLeast(0)
                                drag = 0f
                            },
                        ) { _, dx -> drag += dx }
                    }
                    .pointerInput(paragraphs.size) {
                        detectTapGestures { o ->
                            scope.launch { if (o.x > size.width * 0.35f) i = (i + 1).coerceAtMost(paragraphs.lastIndex) else i = (i - 1).coerceAtLeast(0) }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    paragraphs.getOrNull(i).orEmpty(),
                    Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 28.dp),
                    fontSize = 24.sp, lineHeight = 36.sp, fontFamily = FontFamily.Serif,
                )
            }
            Text("Tap the right side or swipe for the next one.", Modifier.fillMaxWidth().padding(12.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        }
    }
}
