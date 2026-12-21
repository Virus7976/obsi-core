package app.obsi.core.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.obsi.core.Brand
import app.obsi.core.ObsiApp
import app.obsi.core.ai.Ai
import app.obsi.core.ai.AiModel
import app.obsi.core.ai.AiProvider
import app.obsi.core.ai.AiJob
import androidx.compose.material3.TextButton
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.launch

/**
 * Set up AI once for every Obsi app, laid out like the rest of Settings: grouped cards of rows, each row a name
 * with its value under it, a tap opens the one thing that changes it.
 *
 * Services: each one you add, with its own key. Use for: which service and model does each job, so a cheap
 * model does the small jobs and a stronger one the few big ones. Then what AI does, and the model on the phone.
 */
@Composable
fun AiPanel() {
    val ctx = LocalContext.current
    val store = remember { Ai.store(ctx) }
    val c by store.state.collectAsState()
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme
    LaunchedEffect(Unit) { Ai.pullFromOthers(ctx) }
    val phone by app.obsi.core.ai.OnPhone.state.collectAsState()
    val usable by Ai.usable.collectAsState()

    val lists = remember { mutableStateMapOf<String, List<AiModel>>() }
    val loading = remember { mutableStateMapOf<String, Boolean>() }
    val listErrors = remember { mutableStateMapOf<String, String>() }
    fun loadModels(prov: AiProvider, force: Boolean = false) {
        if (!force && lists[prov.id] != null) return
        if (prov.needsKey && store.value.key(prov).isBlank()) return
        if (prov.needsUrl && store.value.url(prov).isBlank()) return
        loading[prov.id] = true; listErrors.remove(prov.id)
        scope.launch {
            runCatching { Ai.models(store.value, prov) }
                .onSuccess { list ->
                    lists[prov.id] = list
                    // A model the service does not have any more is swapped for its default.
                    val cur = store.value.models[prov.id]
                    if ((cur.isNullOrBlank() || list.none { it.id == cur }) && list.isNotEmpty()) {
                        Ai.pickDefault(prov, list)?.let { m -> store.update { it.copy(models = it.models + (prov.id to m)) } }
                    }
                }
                .onFailure { listErrors[prov.id] = it.message ?: "Could not load the models." }
            loading[prov.id] = false
        }
    }

    // The services you added: a key, an address, or one a job uses.
    val added = AiProvider.entries.filter { pr ->
        c.keys[pr.id].orEmpty().isNotBlank() || (pr.needsUrl && c.urls[pr.id].orEmpty().isNotBlank()) || pr.id == c.provider || pr.id in c.jobServices.values
    }
    LaunchedEffect(added.map { it.id }, c.keys, c.urls) { added.forEach { loadModels(it) } }

    var editing by remember { mutableStateOf<AiProvider?>(null) }
    var adding by remember { mutableStateOf(false) }
    // A job being set: first its service, then that service's model.
    var jobService by remember { mutableStateOf<AiJob?>(null) }
    var jobModel by remember { mutableStateOf<Pair<AiJob, AiProvider>?>(null) }
    var pickSpeech by remember { mutableStateOf(false) }
    var test by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var testing by remember { mutableStateOf(false) }

    Column {
        // ---- Auto: one tap, and every small job runs by itself in every Obsi app, with Undo where it shows.
        // ObsiTime's tags work from your own tags with no AI, so there it never waits for a service.
        // No label over it: the row's own name says it.
        Column(Modifier.fillMaxWidth().padding(horizontal = Space.gutter, vertical = Space.s)) { GroupCard {
            SwitchListRow(
                "Auto",
                if (c.auto && !usable && Brand.app.clips) "Starts once an AI service below works." else "Fills in tags and fields in the background. You see what it added, with Undo.",
                c.auto,
            ) { v -> store.update { it.copy(auto = v) } }
        } }

        // ---- where it stands
        val using = remember(c, phone, usable) { Ai.using(ctx) }
        val everyday = c.route(AiJob.Everyday)
        val phoneName = when {
            phone.builtInReady -> "Gemini Nano"
            phone.file != null -> app.obsi.core.ai.PhoneModel.ofFile(phone.file!!)?.title ?: "The model on this phone"
            else -> ""
        }
        val (title, about) = when {
            using == "service" && everyday != null -> "Working" to "${everyday.first.title}, ${modelName(everyday.second, lists[everyday.first.id])}"
            using == "phone" -> "Working on this phone" to "$phoneName answers. Nothing leaves the phone."
            c.ready || phone.ready -> "Off right now" to "No internet, and no model on this phone."
            else -> "Not set up" to "Optional. Add a service below."
        }
        Section("AI", footer = "Set up once: ${app.obsi.core.Brand.live.joinToString(", ") { it.title }} all use this setup.") {
            ListRow(
                title, test?.second ?: about,
                icon = if (using.isNotEmpty()) Icons.Rounded.CheckCircle else Icons.Rounded.Key,
                titleColor = if (using.isNotEmpty()) scheme.primary else Color.Unspecified,
                subtitleColor = when (test?.first) { true -> scheme.primary; false -> scheme.error; null -> Color.Unspecified },
            ) {
                if (testing) CircularProgressIndicator(Modifier.size(20.dp).padding(end = 4.dp), strokeWidth = 2.dp)
                else if (everyday != null) TextButton(onClick = {
                    testing = true; test = null
                    scope.launch {
                        test = runCatching { Ai.test(ctx, everyday.first) }.fold({ true to "It works: \"${it.take(60)}\"" }, { false to (it.message ?: "It did not work.") })
                        testing = false
                    }
                }) { Text("Test") }
            }
        }

        // ---- services, each with its own key
        Section("Services", footer = "Keys stay on this phone. Each goes only to its own service.") {
            added.forEachIndexed { i, pr ->
                if (i > 0) RowDivider()
                val ok = c.usableService(pr)
                ListRow(
                    pr.title,
                    when {
                        !ok && pr.needsUrl && c.url(pr).isBlank() -> "Needs its address"
                        !ok && pr.needsKey -> "Needs a key"
                        listErrors[pr.id] != null -> listErrors[pr.id]
                        else -> "Key added"
                    },
                    subtitleColor = if (!ok || listErrors[pr.id] != null) scheme.error else Color.Unspecified,
                    onClick = { editing = pr },
                ) { Icon(Icons.Rounded.ChevronRight, null, tint = scheme.onSurfaceVariant) }
            }
            if (added.isNotEmpty()) RowDivider()
            AddRow("Add a service") { adding = true }
        }

        // ---- which service and model does each job
        if (added.isNotEmpty()) Section("Use for", footer = "Small jobs use a cheap, fast model. Big jobs are few, so a stronger model costs little and makes fewer mistakes.") {
            AiJob.entries.forEachIndexed { i, job ->
                if (i > 0) RowDivider()
                val r = c.route(job)
                ListRow(
                    job.title,
                    if (r == null) "Pick a service" else "${r.first.title} · ${modelName(r.second, lists[r.first.id])}",
                    onClick = { jobService = job },
                ) { Icon(Icons.Rounded.ChevronRight, null, tint = scheme.onSurfaceVariant) }
            }
            // Thinking: only a service that can be told to think or not.
            if (c.route(AiJob.Big)?.first == AiProvider.DeepSeek) {
                RowDivider()
                SwitchListRow("Think on big jobs", "It thinks before it writes context. Better links, more tokens. Small jobs never think.", c.thinkBig) { v ->
                    store.update { it.copy(thinkBig = v) }
                }
            }
            // Transcripts: only the app that makes them (ObsiTube gets YouTube's own).
            if (Brand.app == ObsiApp.Learn) {
                RowDivider()
                val sp = c.speech
                ListRow("Transcripts", sp?.let { "${it.title} · ${it.speechModel}" } ?: "Add an OpenRouter, Groq or OpenAI key", onClick = { pickSpeech = true }) {
                    Icon(Icons.Rounded.ChevronRight, null, tint = scheme.onSurfaceVariant)
                }
            }
        }

        // ---- what AI does
        // ObsiTime has only the tags row, which Auto covers: no empty group then.
        if ((c.ready || phone.ready) && (!c.auto || Brand.app.clips)) Section("What it does") {
            // With Auto on, tags, fields, word notes and context run by themselves: their own switches step aside.
            if (!c.auto) SwitchListRow("Suggest tags by themselves", if (c.tagIdeas == "ask") "Off: a Suggest tags button waits for a tap." else "A few tags appear once you finish a note.", c.tagIdeas != "ask") { v ->
                store.update { it.copy(tagIdeas = if (v) "auto" else "ask") }
            }
            // Fields, colours, words and highlights belong to the apps that save clips (Brand.app.clips).
            if (app.obsi.core.Brand.app.clips) {
            if (!c.auto) {
                RowDivider()
                SwitchListRow("Fill in fields by themselves", if (c.fillIns == "ask") "Off: a Write it for me button waits for a tap." else "Empty fields like Big Idea are filled when you save.", c.fillIns != "ask") { v ->
                    store.update { it.copy(fillIns = if (v) "auto" else "ask") }
                }
                RowDivider()
            }
            SwitchListRow("Which colour?", "In the text menu: you guess the colour, then it says which and why.", c.coach) { v -> store.update { it.copy(coach = v) } }
            if (!c.auto) {
                RowDivider()
                SwitchListRow("Word notes", "A note in your Words folder for each word you save.", c.wordNotes) { v -> store.update { it.copy(wordNotes = v) } }
                RowDivider()
                SwitchListRow("Highlight context", "When you finish a book, video or lesson, each highlight gets its context and links. Uses Big jobs.", c.highlightContext != "off") { v ->
                    store.update { it.copy(highlightContext = if (v) "full" else "off") }
                }
            }
            if (app.obsi.core.ai.AiAuto.context(c)) {
                RowDivider()
                ListRow(
                    "Highlight colours",
                    when (c.colourFix) {
                        "fix" -> "AI changes a wrong colour by itself. Undo is under the highlight."
                        "off" -> "AI leaves your colours alone."
                        else -> "AI shows a better colour under the highlight. One tap takes it."
                    },
                ) {
                    MenuChip(
                        listOf(MenuChoice("suggest", "Suggest"), MenuChoice("fix", "Fix by itself"), MenuChoice("off", "Off")),
                        c.colourFix,
                        { v -> store.update { it.copy(colourFix = v) } },
                    )
                }
            }
            if (app.obsi.core.ai.AiAuto.context(c)) {
                val running by app.obsi.core.ai.HighlightContext.past.collectAsState()
                val result by app.obsi.core.ai.HighlightContext.pastResult.collectAsState()
                val webs by app.obsi.core.ai.HighlightContext.webs.collectAsState()
                val left = remember(webs, running) { app.obsi.core.ai.HighlightContext.missing().size }
                val r = running
                if (r != null) {
                    RowDivider()
                    ListRow("Linking", "${r.done + r.failed} of ${r.total}") { CircularProgressIndicator(Modifier.size(20.dp).padding(end = 8.dp), strokeWidth = 2.dp) }
                } else if (left > 0 || result.isNotBlank()) {
                    RowDivider()
                    ListRow(
                        if (left > 0) (if (left == 1) "Link up 1 past item" else "Link up $left past items") else "Past items",
                        result.ifBlank { "Everything with highlights that has no context yet." },
                        titleColor = if (left > 0) scheme.primary else Color.Unspecified,
                        onClick = if (left > 0) ({ app.obsi.core.ai.HighlightContext.addPast(ctx) }) else null,
                    )
                }
            }
            // Tags for the library's untagged items, in the background.
            AutoTagsRows()
            }
        }

        // ---- search, as in the Clips plugin
        SearchSetup()

        // ---- the model on the phone
        OnPhoneSection()
    }

    // ---- a service: its key, its address, where to get a key, remove
    editing?.let { pr ->
        var key by remember(pr) { mutableStateOf(c.keys[pr.id].orEmpty()) }
        var url by remember(pr) { mutableStateOf(c.urls[pr.id].orEmpty()) }
        var showKey by remember(pr) { mutableStateOf(false) }
        val uri = LocalUriHandler.current
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(pr.title) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(pr.blurb, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
                    if (pr.needsUrl) OutlinedTextField(
                        value = url, onValueChange = { url = it.trim() }, label = { Text("Address") },
                        placeholder = { Text(if (pr == AiProvider.Ollama) "http://192.168.1.10:11434/v1" else "https://example.com/v1") },
                        singleLine = true, modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    )
                    if (pr.needsKey || pr == AiProvider.Custom) OutlinedTextField(
                        value = key, onValueChange = { key = it.trim() },
                        label = { Text(if (pr.needsKey) "Key" else "Key, if it needs one") },
                        placeholder = { if (pr.keyHint.isNotBlank()) Text(pr.keyHint) },
                        singleLine = true, modifier = Modifier.fillMaxWidth(),
                        visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { showKey = !showKey }) {
                                Icon(if (showKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, if (showKey) "Hide the key" else "Show the key")
                            }
                        },
                    )
                    if (pr.keyPage.isNotBlank()) Text(
                        if (pr == AiProvider.Ollama) "Get Ollama" else "Get a key from ${pr.title}",
                        style = MaterialTheme.typography.bodyMedium, color = scheme.primary,
                        modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { runCatching { uri.openUri(pr.keyPage) } }.padding(vertical = 4.dp),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    store.update { it.copy(keys = it.keys + (pr.id to key), urls = it.urls + (pr.id to url), provider = it.provider.ifBlank { pr.id }) }
                    lists.remove(pr.id); editing = null
                }) { Text("Save") }
            },
            dismissButton = {
                if (pr !in added) TextButton(onClick = { editing = null }) { Text("Cancel") }
                else TextButton(onClick = {
                    store.update { cfg ->
                        cfg.copy(
                            keys = cfg.keys - pr.id, urls = cfg.urls - pr.id,
                            provider = if (cfg.provider == pr.id) "" else cfg.provider,
                            jobServices = cfg.jobServices.filterValues { it != pr.id },
                        )
                    }
                    editing = null
                }) { Text("Remove", color = scheme.error) }
            },
        )
    }

    if (adding) QuickPick(
        title = "Add a service",
        items = AiProvider.entries.filter { it !in added }.map { PickItem(it.id, it.title, it.blurb) },
        selected = null,
        onPick = { item -> adding = false; editing = AiProvider.of(item.id) },
        onDismiss = { adding = false },
        placeholder = "Find a service",
    )

    jobService?.let { job ->
        val ready = added.filter { c.usableService(it) }
        QuickPick(
            title = "${job.title}: service",
            items = ready.map { PickItem(it.id, it.title, job.blurb) },
            selected = c.route(job)?.first?.id,
            onPick = { item ->
                val pr = AiProvider.of(item.id)!!
                store.update { cfg ->
                    if (job == AiJob.Everyday) cfg.copy(provider = pr.id) else cfg.copy(jobServices = cfg.jobServices + (job.id to pr.id))
                }
                jobService = null
                loadModels(pr)
                jobModel = job to pr
            },
            onDismiss = { jobService = null },
            placeholder = "Find a service",
            empty = "Add a service with its key first.",
        )
    }

    jobModel?.let { (job, pr) ->
        QuickPick(
            title = "${job.title}: model",
            items = lists[pr.id].orEmpty().map { PickItem(it.id, it.name, if (it.name != it.id) it.id else "", it.note) },
            selected = if (job == AiJob.Big) c.bigModel(pr) else c.model(pr),
            onPick = { m ->
                store.update { cfg -> if (job == AiJob.Big) cfg.copy(bigModels = cfg.bigModels + (pr.id to m.id)) else cfg.copy(models = cfg.models + (pr.id to m.id)) }
                jobModel = null
            },
            onDismiss = { jobModel = null },
            placeholder = "Find a model",
            empty = if (loading[pr.id] == true) "Loading the models…" else listErrors[pr.id] ?: "No models found.",
            allowTyped = true,
        )
    }

    if (pickSpeech) QuickPick(
        title = "Make transcripts with",
        items = AiProvider.entries.filter { it.makesTranscripts }.map { prov ->
            PickItem(prov.id, prov.title, if (prov.needsKey && c.key(prov).isBlank()) "Needs a ${prov.title} key: add it under Services" else prov.speechModel)
        },
        selected = c.speech?.id,
        onPick = { sp -> store.update { it.copy(speechProvider = sp.id) }; pickSpeech = false },
        onDismiss = { pickSpeech = false },
    )
}

/** A row with a switch at its end. The whole row toggles it. */
@Composable
internal fun SwitchListRow(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) =
    ListRow(title, subtitle, onClick = { onChange(!checked) }) { androidx.compose.material3.Switch(checked = checked, onCheckedChange = onChange) }

/** A model's own name from the list, else its id. */
private fun modelName(id: String, list: List<AiModel>?): String = list?.firstOrNull { it.id == id }?.name ?: id
