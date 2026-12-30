package app.obsi.core.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.Book
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import app.obsi.core.ai.AiLedger
import app.obsi.core.ai.Analysis
import app.obsi.core.ai.AnalysisBooks
import app.obsi.core.ai.AnalysisJournal
import app.obsi.core.ai.AnalysisPlan
import app.obsi.core.ai.SafVault
import app.obsi.core.obsidian.Sender
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The screens of the Analyze feature, in their own window so every app gets them with no wiring:
 * the review of a plan (every note, ticked, before anything is written), each analysis (open, undo, write again,
 * delete), the list of analyses (newest first, this item or all), and AI setup.
 *
 * Opened from the Save and share rows (`app.obsi.core.export.analyzeOptions`) and Settings › AI ([AnalysesSettingsRow]).
 * An app can put its own theme round them once, at start: `AnalysisUi.theme = { content -> AppTheme { content() } }`.
 */
object AnalysisUi {
    /** The theme round the screens. The phone's own colours unless the app sets its theme. */
    var theme: @Composable (@Composable () -> Unit) -> Unit = { content -> PhoneTheme(content) }

    /** Every analysis; with [itemKey], that item's first. */
    fun open(context: Context, itemKey: String? = null) = start(context) { putExtra(EXTRA_ITEM, itemKey) }

    /** The review of a run waiting for it, or the run itself. Opens only while the app is on screen (Android stops it otherwise). */
    fun openReview(context: Context, runId: String) {
        if (!inFront()) return
        start(context) { putExtra(EXTRA_RUN, runId) }
    }

    /** Settings › AI, inside this window. */
    fun openSetup(context: Context) = start(context) { putExtra(EXTRA_SETUP, true) }

    /** What AI did: every AI job, with what it cost and what it made; with [itemKey], that item's first. */
    fun openAiDid(context: Context, itemKey: String? = null) = start(context) { putExtra(EXTRA_AIDID, true); putExtra(EXTRA_ITEM, itemKey) }

    /** The answer to [question], from what the apps already know (see app.obsi.core.ask.Ask). */
    fun openAsk(context: Context, question: String) = start(context) { putExtra(EXTRA_ASK, question) }

    /** Everything about one person, place, work or idea, across every item AI looked at. */
    fun openAbout(context: Context, name: String) = start(context) { putExtra(EXTRA_ABOUT, name) }

    private fun start(context: Context, extras: Intent.() -> Unit) {
        runCatching {
            context.startActivity(Intent(context, AnalysisActivity::class.java).apply(extras).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    private fun inFront(): Boolean = runCatching { ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) }.getOrDefault(false)

    internal const val EXTRA_ITEM = "item"
    internal const val EXTRA_RUN = "run"
    internal const val EXTRA_SETUP = "setup"
    internal const val EXTRA_AIDID = "aidid"
    internal const val EXTRA_ASK = "ask"
    internal const val EXTRA_ABOUT = "about"
}

@Composable
private fun PhoneTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val ctx = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= 31 && dark -> dynamicDarkColorScheme(ctx)
        Build.VERSION.SDK_INT >= 31 -> dynamicLightColorScheme(ctx)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = scheme) { Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxSize()) { content() } }
}

/** The window for the Analyze screens. */
class AnalysisActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val item = intent?.getStringExtra(AnalysisUi.EXTRA_ITEM)
        val runId = intent?.getStringExtra(AnalysisUi.EXTRA_RUN)
        val setup = intent?.getBooleanExtra(AnalysisUi.EXTRA_SETUP, false) == true
        val aiDid = intent?.getBooleanExtra(AnalysisUi.EXTRA_AIDID, false) == true
        val ask = intent?.getStringExtra(AnalysisUi.EXTRA_ASK)
        val about = intent?.getStringExtra(AnalysisUi.EXTRA_ABOUT)
        setContent {
            AnalysisUi.theme {
                when {
                    setup -> SetupScreen(onBack = ::finish)
                    aiDid -> AiDidScreen(item, onBack = ::finish)
                    ask != null -> AskScreen(ask, onBack = ::finish)
                    about != null -> AboutScreen(about, onBack = ::finish)
                    else -> AnalysesScreen(item, runId, onClose = ::finish)
                }
            }
        }
    }
}

// ---------------------------------------------------------------------- the list, and one run

@Composable
private fun AnalysesScreen(itemKey: String?, startRun: String?, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val store = remember { AnalysisJournal.store(ctx) }
    val book by store.state.collectAsState()
    var open by remember { mutableStateOf(startRun) }
    var onlyItem by remember { mutableStateOf(itemKey != null) }
    val run = open?.let { id -> book.runs.firstOrNull { it.id == id } }
    val working by AnalysisJournal.working.collectAsState()

    // While a run is being written or taken back, Back stays here (the work goes on regardless) and says so.
    fun back(id: String?) {
        when {
            id != null && id in working -> Toast.makeText(ctx, "Writing notes\u2026", Toast.LENGTH_SHORT).show()
            id != null && startRun == null -> open = null
            else -> onClose()
        }
    }
    BackHandler { back(run?.id) }

    AnimatedContent(targetState = run?.id, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "analysis screen") { id ->
        val shown = id?.let { k -> book.runs.firstOrNull { it.id == k } }
        if (shown != null) RunScreen(shown, busy = shown.id in working, onBack = { back(shown.id) })
        else Column(Modifier.fillMaxSize().statusBarsPadding()) {
            Header("Analyses", onBack = onClose)
            val list = book.runs.filter { !onlyItem || it.itemKey == itemKey }
            if (itemKey != null) Row(Modifier.padding(horizontal = Space.gutter), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                FilterChip(selected = onlyItem, onClick = { onlyItem = true }, label = { Text("This item") })
                FilterChip(selected = !onlyItem, onClick = { onlyItem = false }, label = { Text("All") })
            }
            // Everything else AI did for this item (tags, context, fields), one tap away.
            val others = remember(itemKey) { if (itemKey == null) 0 else AiLedger.store(ctx).forItem(itemKey).count { it.kind != "deep" && it.kind != "highlights" } }
            if (itemKey != null && others > 0) Column(Modifier.padding(horizontal = Space.gutter, vertical = Space.xs)) {
                GroupCard { ListRow("Everything AI did for it", "$others more AI jobs: context, tags, fields", Icons.Rounded.AccountTree, onClick = { AnalysisUi.openAiDid(ctx, itemKey) }) }
            }
            if (list.isEmpty()) EmptyState(
                Icons.Rounded.AccountTree, "No analyses yet",
                "Open an article, book, video or lesson and tap ⋮ › Analyze. Each one is kept here, to open, undo or write again.",
            )
            else LazyColumn(contentPadding = PaddingValues(start = Space.gutter, end = Space.gutter, top = Space.s, bottom = Space.xxl), modifier = Modifier.navigationBarsPadding()) {
                item {
                    GroupCard {
                        list.forEach { r ->
                            ListRow(
                                title = r.itemTitle,
                                subtitle = listOf(Analysis.Mode.of(r.mode).title, r.stateWord, whenText(r.at), notesText(r)).joinToString(" · "),
                                onClick = { open = r.id },
                                trailing = {
                                    StateDot(r.state)
                                    if (AnalysisBooks.has(r)) BookMenu(r)
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RunScreen(run: AnalysisJournal.Run, busy: Boolean, onBack: () -> Unit) {
    when (run.state) {
        AnalysisJournal.PLANNED -> ReviewScreen(run, busy, onBack)
        else -> DoneScreen(run, busy, onBack)
    }
}

/** The review: every note it will make and every note it will add to, each ticked; nothing is written before "Create". */
@Composable
private fun ReviewScreen(run: AnalysisJournal.Run, writing: Boolean, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val plan = run.plan
    // What to save, remembered from last time: the analysis note on, one note per person, place and idea off, the book off.
    val saved = remember { ctx.getSharedPreferences("analysis-save", 0) }
    val isMain = { i: AnalysisPlan.Item -> i.role == "analysis" }
    val isEach = { i: AnalysisPlan.Item -> !isMain(i) && !i.yours }
    var each by remember(run.id) { mutableStateOf(saved.getBoolean("each", false)) }
    var toBook by remember(run.id) { mutableStateOf(AnalysisBooks.has(run) && saved.getBoolean("book", false)) }
    var pickEach by remember(run.id) { mutableStateOf(false) }
    val ticks = remember(run.id) {
        mutableStateMapOf<String, Boolean>().apply {
            plan.items.forEach { put(it.id, when { isMain(it) -> saved.getBoolean("note", true); isEach(it) -> each; else -> false }) }
        }
    }
    val scope = rememberCoroutineScope()
    val eachRows = plan.items.filter(isEach)
    val eachCreates = eachRows.count { it.action == AnalysisPlan.CREATE && it.role != "map" }
    val asks = remember(run.id) { mutableStateMapOf<String, Boolean>().apply { plan.asks.forEach { put(it.kind, false) } } }
    var peek by remember { mutableStateOf<AnalysisPlan.Item?>(null) }
    var peekAsk by remember { mutableStateOf<AnalysisPlan.TemplateAsk?>(null) }
    var failed by remember { mutableStateOf<String?>(null) }
    val count = plan.items.count { ticks[it.id] == true }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Header("Review", onBack = onBack)
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(start = Space.gutter, end = Space.gutter, bottom = Space.l)) {
            item {
                Column(Modifier.padding(horizontal = Space.xs, vertical = Space.s), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                    Text(run.itemTitle, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOf(Analysis.Mode.of(run.mode).title, run.model, whenText(run.at)).filter { it.isNotBlank() }.joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val creates = plan.items.count { ticks[it.id] == true && it.action == AnalysisPlan.CREATE }
                    val adds = plan.items.count { ticks[it.id] == true && it.action == AnalysisPlan.APPEND }
                    Text(
                        "It will make $creates ${if (creates == 1) "note" else "notes"}" + (if (adds > 0) " and add a section to $adds" else "") +
                            ". Nothing is written until you tap Save. You can undo it all later.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text("In ${plan.folder}", style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            item(key = "save") {
                Section("What to save") {
                    plan.items.firstOrNull(isMain)?.let { m ->
                        ListRow(
                            "Analysis note", "Everything in one note, with links to every place", Icons.Rounded.Description,
                            onClick = { peek = m },
                            trailing = { Switch(checked = ticks[m.id] == true, onCheckedChange = { v -> ticks[m.id] = v }) },
                        )
                    }
                    if (eachRows.isNotEmpty()) ListRow(
                        "A note for each person, place and idea",
                        "$eachCreates notes and a map that links them" + if (each) ". Tap to pick which" else "",
                        Icons.Rounded.AccountTree,
                        onClick = { if (each) pickEach = !pickEach else { each = true; eachRows.forEach { ticks[it.id] = true } } },
                        trailing = { Switch(checked = each, onCheckedChange = { v -> each = v; if (!v) pickEach = false; eachRows.forEach { ticks[it.id] = v } }) },
                    )
                    if (AnalysisBooks.has(run)) ListRow(
                        AnalysisBooks.label(ctx), "The analysis as a book, every point linked to its place", Icons.Rounded.Book,
                        onClick = { toBook = !toBook },
                        trailing = { Switch(checked = toBook, onCheckedChange = { v -> toBook = v }) },
                    )
                }
            }
            foundItems(plan.found) { openPlace(ctx, it) }
            if (plan.asks.isNotEmpty()) item {
                Section("Templates", footer = "Saved once in your templates folder, then used for every new note of that kind. Off: the plain layout is used, and you are not asked again.") {
                    plan.asks.forEach { a ->
                        ListRow(
                            title = "No ${kindWord(a.kind)} template found. Make one?",
                            subtitle = a.path,
                            mono = true,
                            onClick = { peekAsk = a },
                            trailing = { Switch(checked = asks[a.kind] == true, onCheckedChange = { v -> asks[a.kind] = v }) },
                        )
                    }
                }
            }
            // The single notes show only when asked for: the switch above stands for them all.
            val groups = (if (each && pickEach) listOf("Map" to plan.items.filter { it.role == "map" }) +
                Analysis.KINDS.map { k -> AnalysisPlan.headOf(k) to plan.items.filter { it.role == k && !it.yours } } else emptyList()) +
                listOf("Your own notes" to plan.items.filter { it.yours })
            groups.filter { it.second.isNotEmpty() }.forEach { (title, rows) ->
                item(key = title) {
                    val all = rows.all { ticks[it.id] == true }
                    Section(
                        "$title (${rows.count { ticks[it.id] == true }} of ${rows.size})",
                        footer = if (title == "Your own notes") "Notes you made. Each gets a short dated \"Mentioned in\" section at its end, only when ticked. Nothing in them is changed." else null,
                        action = { TextButton(onClick = { rows.forEach { ticks[it.id] = !all } }) { Text(if (all) "None" else "All") } },
                    ) {
                        rows.forEach { p -> PlanRow(p, ticks[p.id] == true, onTick = { v -> ticks[p.id] = v }, onPeek = { peek = p }) }
                    }
                }
            }
        }
        HorizontalDivider()
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = Space.gutter, vertical = Space.m)) {
            failed?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = Space.s)) }
            if (writing) WritingNow()
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = onBack, enabled = !writing) { Text("Not now") }
                Spacer(Modifier.weight(1f))
                Button(
                    enabled = (count > 0 || toBook) && !writing,
                    onClick = {
                        failed = null
                        saved.edit().putBoolean("each", each).putBoolean("book", toBook)
                            .putBoolean("note", plan.items.firstOrNull(isMain)?.let { ticks[it.id] == true } ?: true).apply()
                        if (toBook) scope.launch { AnalysisBooks.send(ctx, run) }
                        val vault = if (count == 0) null else SafVault.of(ctx)
                        if (count == 0) onBack()
                        else if (vault == null) { failed = "Pick your Obsidian vault in Settings first." }
                        else {
                            val app = ctx.applicationContext
                            val st = AnalysisJournal.store(app)
                            st.change(run.id) { r -> r.copy(plan = r.plan.copy(items = r.plan.items.map { it.copy(on = ticks[it.id] == true) })) }
                            val yes = plan.asks.filter { asks[it.kind] == true }
                            val no = plan.asks.filter { asks[it.kind] != true }.map { it.kind }
                            AnalysisJournal.work(run.id) {
                                val fresh = st.run(run.id) ?: return@work
                                AnalysisJournal.apply(app, vault, fresh, yes, no)
                            }
                        }
                    },
                ) {
                    val notes = if (count == 1) "1 note" else "$count notes"
                    Text(when { count == 0 -> "Add the book"; toBook -> "Save $notes and book"; else -> "Save $notes" })
                }
            }
        }
    }

    peek?.let { p -> TextDialog(p.title, p.path, p.text) { peek = null } }
    peekAsk?.let { a -> TextDialog("${kindWord(a.kind).replaceFirstChar { it.uppercase() }} template", a.path, a.text) { peekAsk = null } }
}

@Composable
private fun PlanRow(item: AnalysisPlan.Item, on: Boolean, onTick: (Boolean) -> Unit, onPeek: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().groupGap().heightIn(min = 56.dp).clickable { onTick(!on) }.padding(start = Space.xs, end = Space.xs, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = on, onCheckedChange = onTick)
        Column(Modifier.weight(1f)) {
            Text(item.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val line = (if (item.action == AnalysisPlan.APPEND) "Adds a section · " else "New · ") + item.preview
            Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = onPeek) { Icon(Icons.Rounded.Visibility, "See ${item.title}") }
    }
}

/** A run that was written or undone: what it made, and Open, Undo, Write again, Delete. */
@Composable
private fun DoneScreen(run: AnalysisJournal.Run, busy: Boolean, onBack: () -> Unit) {
    val ctx = LocalContext.current
    var askDelete by remember { mutableStateOf(false) }
    val written = run.state == AnalysisJournal.WRITTEN

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Header(run.stateWord, onBack = onBack)
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(start = Space.gutter, end = Space.gutter, bottom = Space.l)) {
            item {
                Column(Modifier.padding(horizontal = Space.xs, vertical = Space.s), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                    Text(run.itemTitle, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOf(Analysis.Mode.of(run.mode).title, run.model, whenText(run.at)).filter { it.isNotBlank() }.joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        if (written) "${notesText(run)}. Undo takes back exactly these; the analysis stays here."
                        else "Undone ${whenText(run.undoneAt)}. Write again makes the same notes from the saved plan, with no AI cost.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            if (run.problems.isNotEmpty()) item {
                Section("Said when it ran") { run.problems.forEach { ListRow(it) } }
            }
            foundItems(run.plan.found) { openPlace(ctx, it) }
            if (AnalysisBooks.has(run)) item {
                val scope = rememberCoroutineScope()
                Section("Book") {
                    ListRow(
                        AnalysisBooks.label(ctx), "Every topic with its links, as a book to read in ObsiRead.", Icons.Rounded.Book,
                        onClick = { scope.launch { AnalysisBooks.send(ctx, run) } },
                    )
                }
            }
            if (written && run.done.isNotEmpty()) item {
                Section("Written") {
                    run.done.forEach { d ->
                        ListRow(
                            title = d.path.substringAfterLast('/').removeSuffix(".md"),
                            subtitle = (if (d.action == AnalysisPlan.APPEND) "Added a section · " else "Made · ") + d.path.substringBeforeLast('/'),
                            onClick = { openNote(ctx, run, d.path) },
                        )
                    }
                }
            }
        }
        HorizontalDivider()
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = Space.gutter, vertical = Space.m)) {
            if (busy) WritingNow()
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { askDelete = true }, enabled = !busy) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                Spacer(Modifier.weight(1f))
                if (written) {
                    OutlinedButton(enabled = !busy, onClick = {
                        val app = ctx.applicationContext
                        SafVault.of(app)?.let { vault -> AnalysisJournal.work(run.id) { AnalysisJournal.undo(app, vault, run) } }
                    }) { Text("Undo") }
                    // The map is only there when the notes for each were written; else the analysis note opens.
                    val hasMap = run.done.any { it.path == run.plan.mapPath }
                    Button(enabled = !busy, onClick = { openNote(ctx, run, if (hasMap) run.plan.mapPath else run.plan.analysisPath) }) { Text(if (hasMap) "Open map" else "Open note") }
                } else {
                    Button(enabled = !busy, onClick = {
                        val app = ctx.applicationContext
                        SafVault.of(app)?.let { vault ->
                            AnalysisJournal.work(run.id) {
                                val fresh = AnalysisJournal.store(app).run(run.id) ?: return@work
                                AnalysisJournal.apply(app, vault, fresh, emptyList(), emptyList())
                            }
                        }
                    }) { Text("Write again") }
                }
            }
        }
    }

    if (askDelete) AlertDialog(
        onDismissRequest = { askDelete = false },
        title = { Text("Delete this analysis?") },
        text = { Text("It goes from the app for good, with its saved plan. Notes already in your vault stay as they are.") },
        confirmButton = { TextButton(onClick = { askDelete = false; AnalysisJournal.store(ctx).delete(run.id); onBack() }) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { askDelete = false }) { Text("Keep") } },
    )
}

// ---------------------------------------------------------------------- what it found, by topic

/**
 * The topics of a deep analysis, as the note has them: each topic's gist, then each thing said on it with a link to
 * every place it is said (a time in a video or lesson, a place in a text). A tap opens the item there.
 */
private fun LazyListScope.foundItems(c: AnalysisPlan.Compiled, onOpen: (String) -> Unit) {
    val sections = c.sections.ifEmpty { if (c.topics.isEmpty()) emptyList() else listOf(AnalysisPlan.SectionView(c.title, c.topics)) }
    sections.forEachIndexed { s, sec ->
        item(key = "found:$s") {
            Column(Modifier.padding(start = Space.xs, end = Space.xs, top = Space.m, bottom = Space.xs)) {
                Text(sec.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
                if (s == 0) Text(
                    "Everything said on each topic, from every place it comes up. Tap a time or place to go there.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        items(sec.topics.size, key = { "found:$s:$it" }) { i -> TopicCard(sec.topics[i], onOpen) }
    }
}

@Composable
private fun TopicCard(t: AnalysisPlan.TopicView, onOpen: (String) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    GroupCard(Modifier.padding(vertical = Space.xs)) {
        Column(Modifier.padding(horizontal = Space.m, vertical = Space.s), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
            if (t.topic.isNotBlank()) Text(t.topic, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            if (t.gist.isNotBlank()) Text(t.gist, style = MaterialTheme.typography.bodyMedium)
            t.lines.forEach { l ->
                Column(Modifier.padding(top = Space.xs)) {
                    Text(
                        (if (l.example) "Example: " else "\u2022 ") + (if (l.lead.isNotBlank()) l.lead.trimEnd('.') + ": " else "") + l.text +
                            if (l.lesson.isNotBlank()) "\nUsed to show: " + l.lesson else "",
                        style = MaterialTheme.typography.bodyMedium, color = if (l.example) scheme.onSurfaceVariant else scheme.onSurface,
                    )
                    if (l.places.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                        l.places.forEach { p ->
                            when {
                                p.open.isNotBlank() -> TextButton(onClick = { onOpen(p.open) }, contentPadding = PaddingValues(horizontal = Space.s)) { Text(p.label) }
                                p.label.isNotBlank() -> Text(p.label, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = Space.s))
                                else -> Text("\u201c${p.quote}\u201d", style = MaterialTheme.typography.bodySmall, fontStyle = FontStyle.Italic, color = scheme.onSurfaceVariant, modifier = Modifier.padding(end = Space.s))
                            }
                        }
                        if (l.more > 0) Text("+${l.more}", style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = Space.xs))
                    }
                }
            }
        }
    }
}

/** Opens a place in its app: the player at a second, the reader at a word. */
private fun openPlace(context: Context, link: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        .onFailure { Toast.makeText(context, "Could not open that place.", Toast.LENGTH_SHORT).show() }
}

/** The bar shown while notes are written or taken back: Back waits for it. */
@Composable
private fun WritingNow() {
    LinearProgressIndicator(Modifier.fillMaxWidth().padding(bottom = Space.xs))
    Text("Writing notes\u2026", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = Space.s))
}

/** Opens a note in Obsidian. Right after writing, only the vault: Obsidian has not seen the file yet. */
private fun openNote(context: Context, run: AnalysisJournal.Run, path: String) {
    if (run.vault.isBlank()) return
    if (System.currentTimeMillis() - run.writtenAt < 5_000) Sender.openVault(context, run.vault)
    else Sender.openNote(context, run.vault, path)
}

// ---------------------------------------------------------------------- setup, and the Settings row

@Composable
private fun SetupScreen(onBack: () -> Unit) {
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Header("Set up AI", onBack = onBack)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).navigationBarsPadding()) { AiPanel() }
    }
}

/** For Settings › AI: "What AI did", every AI job with what it made and cost. Analyses are kept there too. */
@Composable
fun AnalysesSettingsRow() {
    val ctx = LocalContext.current
    val book by remember { AnalysisJournal.store(ctx) }.state.collectAsState()
    val ledger by remember { AiLedger.store(ctx) }.state.collectAsState()
    Section("What AI did") {
        ListRow(
            title = "What AI did",
            subtitle = when {
                ledger.entries.isEmpty() && book.runs.isEmpty() -> "Every AI job is kept here: what it was about, what it cost, what it made"
                else -> "${ledger.entries.size} AI calls, ${book.runs.size} analyses. See each one, undo it"
            },
            icon = Icons.Rounded.AccountTree,
            onClick = { AnalysisUi.openAiDid(ctx) },
        )
    }
}

// ---------------------------------------------------------------------- small parts

@Composable
private fun Header(title: String, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = Space.xs), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
        Spacer(Modifier.width(Space.xs))
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** The ⋮ on an analysis in the list: its book, for ObsiRead Books. */
@Composable
private fun BookMenu(run: AnalysisJournal.Run) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Rounded.MoreVert, "More") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text(AnalysisBooks.label(ctx)) }, leadingIcon = { Icon(Icons.Rounded.Book, null) },
                onClick = { open = false; scope.launch { AnalysisBooks.send(ctx, run) } },
            )
        }
    }
}

@Composable
private fun StateDot(state: String) {
    val scheme = MaterialTheme.colorScheme
    val c = when (state) { AnalysisJournal.PLANNED -> scheme.primary; AnalysisJournal.WRITTEN -> scheme.tertiary; else -> scheme.outline }
    Box(Modifier.padding(end = Space.s).size(10.dp)) {
        Surface(shape = RoundedCornerShape(50), color = c, modifier = Modifier.fillMaxSize()) {}
    }
}

@Composable
private fun TextDialog(title: String, path: String, text: String, onDismiss: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
    text = {
        Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
            Text(path, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.padding(top = Space.s))
            SelectionContainer { Text(text, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)) }
        }
    },
    confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
)

private fun kindWord(kind: String) = when (kind) { "organisation" -> "organisation"; else -> kind }

private fun whenText(ms: Long): String =
    if (ms <= 0) "" else SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()).format(Date(ms))

private fun notesText(r: AnalysisJournal.Run): String = when (r.state) {
    AnalysisJournal.PLANNED -> { val n = r.plan.items.count { it.on }; "$n ${if (n == 1) "note" else "notes"} planned" }
    else -> {
        val made = r.done.count { it.action == AnalysisPlan.CREATE }
        val added = r.done.count { it.action == AnalysisPlan.APPEND }
        if (r.state == AnalysisJournal.UNDONE) "${r.plan.items.count { it.on }} notes in the plan"
        else "$made made" + if (added > 0) ", $added added to" else ""
    }
}
