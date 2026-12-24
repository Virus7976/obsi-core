package app.obsi.core.ui

import android.content.Context
import android.widget.Toast
import app.obsi.core.ObsiApp
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.QuestionAnswer
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.obsi.core.ai.Ai
import app.obsi.core.ai.AiJobDone
import app.obsi.core.ai.AiLedger
import app.obsi.core.ai.Analysis
import app.obsi.core.ai.AnalysisJournal
import app.obsi.core.ai.AutoTags
import app.obsi.core.ai.Knowledge
import app.obsi.core.ai.jobs
import app.obsi.core.ask.About
import app.obsi.core.ask.Ask
import app.obsi.core.ask.AskIndex
import app.obsi.core.ask.KnowledgeSearch
import app.obsi.core.link.Links
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// The screens of what AI did and what it knows, in the Analyze window (AnalysisUi): What AI did (every AI job, its
// cost, what it made, Undo), the answer to a question (Ask), and Everything about one person, place or idea. Also the
// rows each app's search shows for them ([knowledgeResults]).

private fun whenShort(ms: Long): String = if (ms <= 0) "" else SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()).format(Date(ms))

@Composable
private fun TopBar(title: String, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = Space.xs), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
        Spacer(Modifier.width(Space.xs))
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

// ---------------------------------------------------------------------- What AI did

/**
 * Every AI job on this phone for this app, newest first: what it was about, when, the service and model, the
 * tokens and cost, what it made, and Undo where it can be taken back. Filter by kind; with [itemKey], that item only
 * (All shows the rest).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AiDidScreen(itemKey: String?, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val ledger by remember { AiLedger.store(ctx) }.state.collectAsState()
    val book by remember { AnalysisJournal.store(ctx) }.state.collectAsState()
    var kind by remember { mutableStateOf<String?>(null) }
    var onlyItem by remember { mutableStateOf(itemKey != null) }
    val all = remember(ledger) { AiLedger.jobs(ledger.entries) }
    val scoped = all.filter { !onlyItem || it.itemKey == itemKey }
    val kinds = scoped.map { it.kind }.distinct()
    val shown = scoped.filter { kind == null || it.kind == kind }
    val runs = book.runs.filter { !onlyItem || it.itemKey == itemKey }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        TopBar("What AI did", onBack)
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = Space.gutter), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            if (itemKey != null) {
                FilterChip(selected = onlyItem, onClick = { onlyItem = true; kind = null }, label = { Text("This item") })
                FilterChip(selected = !onlyItem, onClick = { onlyItem = false; kind = null }, label = { Text("All") })
            } else if (kinds.size > 1) FilterChip(selected = kind == null, onClick = { kind = null }, label = { Text("All") })
            if (kinds.size > 1) kinds.forEach { k -> FilterChip(selected = kind == k, onClick = { kind = if (kind == k) null else k }, label = { Text(AiLedger.kindWord(k)) }) }
        }
        val spent = shown.filter { it.usd >= 0 }.sumOf { it.usd }
        val tokens = shown.sumOf { it.input + it.output }
        if (shown.isNotEmpty()) Text(
            listOfNotNull(if (shown.size == 1) "1 job" else "${shown.size} jobs", AiLedger.tokens(tokens), AiLedger.money(spent).takeIf { spent > 0 }?.let { "about $it" }).joinToString(" · "),
            Modifier.padding(horizontal = Space.gutter + Space.xs, vertical = Space.s), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (shown.isEmpty() && runs.isEmpty()) EmptyState(
            Icons.Rounded.AutoAwesome, "Nothing yet",
            "Each time AI does something for you (tags, context, an analysis, an answer), it is listed here with what it cost.",
        )
        else LazyColumn(contentPadding = PaddingValues(start = Space.gutter, end = Space.gutter, top = Space.xs, bottom = Space.xxl), modifier = Modifier.navigationBarsPadding()) {
            if (runs.isNotEmpty() && (kind == null || kind == "deep" || kind == "highlights")) item(key = "analyses") {
                GroupCard {
                    ListRow(
                        "Analyses (${runs.size})", "Each one's notes: open, undo or write again", Icons.Rounded.AccountTree,
                        onClick = { AnalysisUi.open(ctx, itemKey.takeIf { onlyItem }) },
                    )
                }
                Spacer(Modifier.padding(top = Space.s))
            }
            item(key = "jobs") {
                if (shown.isNotEmpty()) GroupCard { shown.take(400).forEach { j -> JobRow(j) } }
            }
        }
    }
}

@Composable
private fun JobRow(j: AiJobDone) {
    val ctx = LocalContext.current
    val undone = j.state == "undone"
    val title = j.itemTitle.ifBlank { AiLedger.kindWord(j.kind) }
    val sub = listOf(AiLedger.kindWord(j.kind) + if (undone) " (undone)" else "", whenShort(j.at), j.line).filter { it.isNotBlank() }.joinToString(" · ") +
        (if (j.made.isNotBlank()) "\n" + j.made else "")
    val run = j.undo.removePrefix("run:").takeIf { !undone && j.undo.startsWith("run:") }
    val tags = j.undo.removePrefix("tags:").takeIf { !undone && j.undo.startsWith("tags:") }
    val tap: (() -> Unit)? = if (j.itemKey.isNotBlank()) ({ open(ctx, j.itemKey, "") }) else null
    ListRow(
        title = title, subtitle = sub, onClick = tap,
        trailing = if (run == null && tags == null) null else ({
            if (run != null) TextButton(onClick = { AnalysisUi.openReview(ctx, run) }) { Text("Open") }
            else if (tags != null) TextButton(onClick = {
                if (!AutoTags.undoItem(ctx, tags)) { AiLedger.undone(ctx, j.undo); Toast.makeText(ctx, "Those tags were taken back already.", Toast.LENGTH_SHORT).show() }
            }) { Text("Undo") }
        }),
    )
}

/** Opens [itemKey]'s item at [at] (seconds, or a word number in ObsiRead) in its app. */
private fun open(ctx: Context, itemKey: String, at: String) {
    val to = ObsiApp.entries.firstOrNull { AiLedger.appWord(it) == Knowledge.appOf(itemKey) } ?: return
    Links.openIn(ctx, to, Knowledge.idOf(itemKey), at)
}

// ---------------------------------------------------------------------- Ask

/**
 * The answer to [question], with its numbered sources, each opening its place in the item. Says when it cost
 * nothing (found in your notes, or kept from before). "Save as note" puts it in Obsi/<App>/Asks.
 */
@Composable
internal fun AskScreen(question: String, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var failed by remember { mutableStateOf<String?>(null) }
    var saved by remember { mutableStateOf<String?>(null) }
    val answer by produceState<Ask.Answer?>(null, question) {
        value = runCatching { Ask.answer(ctx, question) }.onFailure { failed = it.message ?: "Could not answer that." }.getOrNull()
    }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        TopBar("Ask", onBack)
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = Space.l)) {
            item {
                Column(Modifier.padding(horizontal = Space.gutter + Space.xs, vertical = Space.s), verticalArrangement = Arrangement.spacedBy(Space.s)) {
                    Text(question.trim(), style = MaterialTheme.typography.titleLarge)
                    val a = answer
                    when {
                        failed != null -> Text(failed.orEmpty(), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                        a == null -> {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                            Text("Looking through what you have read and watched…", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        else -> {
                            SelectionContainer { Text(a.text, style = MaterialTheme.typography.bodyLarge) }
                            Text(
                                when {
                                    a.aiFree && a.sources.isEmpty() -> "Nothing to send, so no AI was used. Analyze a book or video to give Ask more to go on."
                                    a.aiFree -> "Found in what you know. No AI used."
                                    a.cached -> "Asked before. No new cost."
                                    else -> listOf(a.model, if (a.tokens > 0) AiLedger.tokens(a.tokens) else "", AiLedger.money(a.usd)).filter { it.isNotBlank() }.joinToString(" · ")
                                },
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            val a = answer
            if (a != null && a.sources.isNotEmpty()) item {
                Section("Sources") {
                    a.sources.forEach { s ->
                        ListRow(
                            title = "${s.n}. ${s.title}" + if (s.where.isNotBlank()) " · ${s.where}" else "",
                            subtitle = s.text,
                            onClick = { Links.openIn(ctx, Ask.appOf(s), s.itemId, s.at) },
                        )
                    }
                }
            }
        }
        val a = answer
        if (a != null && a.sources.isNotEmpty()) {
            HorizontalDivider()
            Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = Space.gutter, vertical = Space.m), verticalAlignment = Alignment.CenterVertically) {
                saved?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f)) } ?: Spacer(Modifier.weight(1f))
                OutlinedButton(onClick = {
                    scope.launch {
                        val path = withContext(Dispatchers.IO) { runCatching { Ask.save(ctx, a) }.getOrNull() }
                        saved = path?.let { "Saved to ${it.substringBeforeLast('/')}" } ?: "Pick your vault in Settings first."
                    }
                }) { Text("Save as note") }
            }
        }
    }
}

// ---------------------------------------------------------------------- Everything about X

/** Everything about [name]: for each item that names it, what it says about it, and the quotes and claims that name it. */
@Composable
internal fun AboutScreen(name: String, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val groups by produceState<Pair<About.Hub, List<About.Group>>?>(null, name) {
        value = withContext(Dispatchers.Default) {
            val hubs = About.hubs(Ask.records(ctx))
            val hub = hubs.firstOrNull { it.name.equals(name, true) } ?: About.find(hubs, name, 1).firstOrNull()
            hub?.let { it to About.everything(it) }
        }
    }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        TopBar(name, onBack)
        val g = groups
        if (g == null) Text("Nothing kept about $name yet.", Modifier.padding(Space.xl), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        else LazyColumn(contentPadding = PaddingValues(bottom = Space.xxl), modifier = Modifier.navigationBarsPadding()) {
            item {
                Column(Modifier.padding(horizontal = Space.gutter + Space.xs, vertical = Space.s)) {
                    Text(
                        g.first.kind.replaceFirstChar { it.uppercase() } + " · in " + (if (g.second.size == 1) "1 item" else "${g.second.size} items"),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (g.first.about.isNotBlank()) Text(g.first.about, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = Space.xs))
                }
            }
            items(g.second, key = { it.record.id }) { grp ->
                val r = grp.record
                Section(r.source.title.ifBlank { "Untitled" }) {
                    if (grp.about.isNotBlank()) ListRow(grp.about, r.source.author.ifBlank { null }, onClick = { open(ctx, r.itemKey, "") })
                    grp.quotes.forEach { q -> ListRow("\u201C${q.t}\u201D", whereText(r, q.at, q.part).ifBlank { null }, onClick = { open(ctx, r.itemKey, atText(q.at)) }) }
                    grp.claims.forEach { c -> ListRow(c.c, listOf("Claim", c.sup, whereText(r, c.at, c.part)).filter { it.isNotBlank() }.joinToString(" · "), onClick = { open(ctx, r.itemKey, atText(c.at)) }) }
                }
            }
        }
    }
}

private fun atText(a: Knowledge.At): String = a.sec?.toInt()?.toString() ?: a.w?.toString().orEmpty()

private fun whereText(r: Knowledge.Record, a: Knowledge.At, part: Int): String {
    a.sec?.let { s -> val t = s.toInt(); return if (t >= 3600) "%d:%02d:%02d".format(t / 3600, t / 60 % 60, t % 60) else "%d:%02d".format(t / 60, t % 60) }
    r.parts.firstOrNull { it.i == part }?.heads?.firstOrNull()?.let { return it }
    return a.ch?.let { "ch. ${it + 1}" }.orEmpty()
}

// ---------------------------------------------------------------------- the rows in each app's search

/** True when the search rows for [query] show an Ask row of their own, so "Nothing matches" is not said. */
fun knowledgeOffers(context: Context, query: String): Boolean = AskIndex.isQuestion(query) && Analysis.setUp(context)

/**
 * Rows for each app's omni search, where its own rows start: "Ask: …" when the words read like a question and AI is
 * set up; "Everything about X" for a person, place or idea AI found; "AI · …" for AI jobs about what you typed; and
 * what AI found in your items that matches (a claim, a quote, who someone is), each opening its place.
 */
fun LazyListScope.knowledgeResults(query: String) {
    if (query.isBlank()) return
    item(key = "knowledge-results") { KnowledgeRows(query) }
}

private class Found(val hubs: List<About.Hub> = emptyList(), val jobs: List<AiJobDone> = emptyList(), val hits: List<AskIndex.Hit> = emptyList())

@Composable
private fun KnowledgeRows(query: String) {
    val ctx = LocalContext.current
    val config by remember { Ai.store(ctx) }.state.collectAsState()
    val setUp = remember(config) { Analysis.setUp(ctx) }
    val q = query.trim()
    val found by produceState(Found(), q) {
        delay(250)
        value = withContext(Dispatchers.Default) {
            runCatching {
                val idx = Ask.index(ctx)
                val words = AskIndex.tokens(q)
                Found(
                    hubs = About.find(About.hubs(Ask.records(ctx)), q),
                    jobs = if (words.isEmpty()) emptyList() else AiLedger.jobs(AiLedger.store(ctx).value.entries).filter { j ->
                        val hay = AskIndex.tokens(j.itemTitle + " " + AiLedger.kindWord(j.kind) + " ai").toSet()
                        words.all { it in hay }
                    }.take(3),
                    hits = idx.search(q, 4).filter { it.score >= 2.0 && it.doc.kind != "item" },
                )
            }.getOrDefault(Found())
        }
    }
    Column {
        if (setUp && AskIndex.isQuestion(q)) ListRow(
            "Ask: $q", "Answered from what you have read and watched", Icons.Rounded.QuestionAnswer,
            titleColor = MaterialTheme.colorScheme.primary, onClick = { AnalysisUi.openAsk(ctx, q) },
        )
        found.hubs.forEach { h ->
            ListRow(
                "Everything about ${h.name}", h.kind.replaceFirstChar { it.uppercase() } + " · in " + (if (h.mentions.size == 1) "1 item" else "${h.mentions.size} items"),
                Icons.Rounded.Person, onClick = { AnalysisUi.openAbout(ctx, h.name) },
            )
        }
        found.jobs.forEach { j ->
            ListRow(
                "AI · ${AiLedger.kindWord(j.kind)}" + if (j.itemTitle.isNotBlank()) " · ${j.itemTitle}" else "",
                listOf(whenShort(j.at), j.line).filter { it.isNotBlank() }.joinToString(" · "),
                Icons.Rounded.AutoAwesome, onClick = { AnalysisUi.openAiDid(ctx, j.itemKey.ifBlank { null }) },
            )
        }
        found.hits.forEach { h ->
            val d = h.doc
            ListRow(
                d.text, listOf("AI · " + KnowledgeSearch.kindWord(d.kind), d.itemTitle, d.where).filter { it.isNotBlank() }.joinToString(" · "),
                Icons.Rounded.AutoAwesome, onClick = { open(ctx, d.itemKey, d.at) },
            )
        }
    }
}

// ---------------------------------------------------------------------- on an item's sheet

/**
 * What AI did for one item, in a few words for the second line of a "What AI did for this" row ("Tags, context ·
 * 1 analysis · in 2 answers"), or null when it did nothing for it: no AI job, no analysis and no knowledge file. Each
 * app's item sheet shows the row only when this is not null, and a tap opens [AnalysisUi.openAiDid] for the item.
 */
@Composable
fun rememberAiDidFor(itemKey: String): String? {
    val ctx = LocalContext.current
    val ledger by remember { AiLedger.store(ctx) }.state.collectAsState()
    val book by remember { AnalysisJournal.store(ctx) }.state.collectAsState()
    val known by produceState(false, itemKey) { value = withContext(Dispatchers.IO) { Knowledge.read(ctx, itemKey) != null } }
    // Saved answers that quote it. Read once per item, off the main thread.
    val asked by produceState(0, itemKey) {
        value = withContext(Dispatchers.IO) { runCatching { Ask.answers(ctx).count { a -> a.sources.any { s -> s.app + ":" + s.itemId == itemKey } } }.getOrDefault(0) }
    }
    val jobs = remember(ledger, itemKey) { AiLedger.jobs(ledger.entries.filter { it.itemKey == itemKey }) }
    val runs = book.runs.count { it.itemKey == itemKey }
    if (itemKey.isBlank() || (jobs.isEmpty() && runs == 0 && !known)) return null
    val kinds = jobs.map { AiLedger.kindWord(it.kind) }.distinct().take(3).joinToString(", ")
    return RowLines.join(
        kinds.ifBlank { null },
        if (runs == 0) null else if (runs == 1) "1 analysis" else "$runs analyses",
        if (asked == 0) null else if (asked == 1) "in 1 answer" else "in $asked answers",
    ).ifBlank { "What it knows about this" }.replaceFirstChar { it.uppercase() }
}
