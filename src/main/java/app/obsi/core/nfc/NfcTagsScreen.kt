package app.obsi.core.nfc

import android.content.Intent
import android.nfc.Tag
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Article
import androidx.compose.material.icons.automirrored.rounded.DirectionsRun
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.FitnessCenter
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Hotel
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Kitchen
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.LocalCafe
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MeetingRoom
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Nfc
import androidx.compose.material.icons.rounded.NightsStay
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.School
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.Work
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.obsi.core.Brand
import app.obsi.core.ObsiApp
import app.obsi.core.ui.AddRow
import app.obsi.core.ui.ConfirmStep
import app.obsi.core.ui.DrawerMenu
import app.obsi.core.ui.GroupCard
import app.obsi.core.ui.ListRow
import app.obsi.core.ui.MenuDivider
import app.obsi.core.ui.MenuItem
import app.obsi.core.ui.ObsiSnackbar
import app.obsi.core.ui.PickItem
import app.obsi.core.ui.PillButton
import app.obsi.core.ui.PillTone
import app.obsi.core.ui.QuickPick
import app.obsi.core.ui.SearchField
import app.obsi.core.ui.Section
import app.obsi.core.ui.SheetHeader
import app.obsi.core.ui.SmoothSheet
import app.obsi.core.ui.Space
import app.obsi.core.ui.SwipeAction
import app.obsi.core.ui.SwipeRow
import app.obsi.core.ui.TextDialog
import app.obsi.core.ui.reduceMotion
import app.obsi.core.ui.undoNotice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/*
 * Settings › NFC tags, the same screen in every Obsi app: the tags, what each one does, and adding one by holding the
 * phone to it. Every action of every Obsi app on the phone can go in a recipe; each step shows which app runs it.
 */

private fun now() = System.currentTimeMillis()

private fun iconOf(id: String): ImageVector = when (id) {
    "desk" -> Icons.Rounded.Computer
    "home" -> Icons.Rounded.Home
    "bed" -> Icons.Rounded.Hotel
    "car" -> Icons.Rounded.DirectionsCar
    "book" -> Icons.AutoMirrored.Rounded.MenuBook
    "run" -> Icons.AutoMirrored.Rounded.DirectionsRun
    "coffee" -> Icons.Rounded.LocalCafe
    "music" -> Icons.Rounded.MusicNote
    "school" -> Icons.Rounded.School
    "work" -> Icons.Rounded.Work
    "kitchen" -> Icons.Rounded.Kitchen
    "gym" -> Icons.Rounded.FitnessCenter
    "door" -> Icons.Rounded.MeetingRoom
    "tv" -> Icons.Rounded.Tv
    "moon" -> Icons.Rounded.NightsStay
    else -> Icons.Rounded.Nfc
}

private fun appOf(name: String): ObsiApp? = ObsiApp.entries.firstOrNull { it.name == name }

private fun appTitle(name: String): String = appOf(name)?.title ?: "Any app"

private fun appIcon(name: String): ImageVector = when (appOf(name)) {
    ObsiApp.Tube -> Icons.Rounded.PlayCircle
    ObsiApp.Read, ObsiApp.Bible -> Icons.AutoMirrored.Rounded.Article
    ObsiApp.Learn -> Icons.Rounded.School
    ObsiApp.Time -> Icons.Rounded.Timer
    null -> Icons.Rounded.Tune
}

/** This app first, then the ones any app runs, then the others in their usual order. */
private fun appOrder(name: String): Int = when (name) {
    Brand.app.name -> 0
    "" -> 1
    else -> 2 + (appOf(name)?.ordinal ?: 9)
}

@Composable
fun NfcTagsScreen(onBack: () -> Unit, found: TagRead? = null) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val doc by NfcStore.doc.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    var catalog by remember { mutableStateOf<List<NfcActionDef>>(emptyList()) }
    var openId by rememberSaveable { mutableStateOf<String?>(null) }
    var finding by remember { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    var nfcOn by remember { mutableStateOf(NfcReader.on(ctx)) }
    // Starter tags: the ones this phone can run, from every Obsi app's actions.
    val plans = remember(catalog) { NfcStarters.available(catalog.map { it.key }.toSet()) }
    var starter by remember { mutableStateOf<StarterPlan?>(null) }
    var pickingIdea by remember { mutableStateOf(false) }
    fun say(text: String) { scope.launch { snackbar.currentSnackbarData?.dismiss(); snackbar.showSnackbar(text) } }

    LaunchedEffect(Unit) {
        NfcStore.load(ctx)
        runCatching { NfcStore.pull(ctx) }
        catalog = runCatching { NfcActions.catalog(ctx) }.getOrDefault(NfcActions.own().map { it.def })
    }
    // NFC can be turned on in the phone's settings and back: read it again on each return.
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val o = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) nfcOn = NfcReader.on(ctx) }
        owner.lifecycle.addObserver(o)
        onDispose { owner.lifecycle.removeObserver(o) }
    }

    fun handleFound(read: TagRead) {
        val d = NfcStore.value(ctx)
        val had = NfcModel.find(d, read.obsiId, read.uid)
        if (had != null) { openId = had.id; say("${had.name} is already set up."); return }
        val t = NfcTag(
            id = read.obsiId ?: NfcModel.newId(), name = NfcModel.nextName(d),
            uids = listOfNotNull(read.uid.takeIf { it.isNotBlank() }), written = read.obsiId != null,
            recipes = listOf(NfcRecipe(NfcModel.newId())),
        )
        NfcStore.edit(ctx) { NfcModel.put(it, t, now()) }
        openId = t.id
    }
    LaunchedEffect(found) { found?.let { handleFound(it) } }

    // Hold the phone to a tag: the next read finds it instead of running it.
    DisposableEffect(finding) {
        if (!finding) return@DisposableEffect onDispose {}
        val l: (TagRead, Tag) -> Unit = { read, _ -> scope.launch { finding = false; handleFound(read) } }
        NfcReader.listen(l)
        onDispose { NfcReader.stopListening(l) }
    }

    val exportFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch { say(if (NfcFile.writeTo(ctx, uri)) "Saved ${doc.tags.size} tags." else "Could not save the file.") }
    }
    val importFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch { say(NfcFile.readFrom(ctx, uri)?.let { NfcFile.said(it) } ?: "That file has no tags in it.") }
    }

    val open = openId?.let { id -> doc.tags.firstOrNull { it.id == id } }
    AnimatedContent(targetState = open?.id, label = "nfc page") { id ->
        val tag = id?.let { k -> doc.tags.firstOrNull { it.id == k } }
        if (tag != null) {
            TagEditor(tag, doc, catalog, plans, snackbar, scope, onBack = { openId = null }, onGone = { openId = null })
            return@AnimatedContent
        }
        BackHandler(onBack = onBack)
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).statusBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                    Column(Modifier.weight(1f)) {
                        Text("NFC tags", style = MaterialTheme.typography.titleLarge)
                        val lastTap = doc.tags.maxByOrNull { doc.taps[it.id]?.lastAt ?: 0L }?.takeIf { (doc.taps[it.id]?.lastAt ?: 0L) > 0L }
                        Text(
                            when {
                                doc.tags.isEmpty() -> "Tap a sticker to do things in your apps"
                                lastTap != null -> "${tagCount(doc.tags.size)} · ${lastTap.name} ${NfcModel.ago(doc.taps[lastTap.id]?.lastAt ?: 0L, now()).lowercase()}"
                                else -> tagCount(doc.tags.size)
                            },
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "More") }
                        DrawerMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            MenuItem(text = { Text("Make a tag to write later") }, leadingIcon = { Icon(Icons.Rounded.Add, null) }, onClick = {
                                menu = false
                                val d = NfcStore.value(ctx)
                                val t = NfcTag(NfcModel.newId(), NfcModel.nextName(d), recipes = listOf(NfcRecipe(NfcModel.newId())))
                                NfcStore.edit(ctx) { NfcModel.put(it, t, now()) }
                                openId = t.id
                            })
                            if (plans.isNotEmpty()) MenuItem(text = { Text("Start from an idea") }, leadingIcon = { Icon(Icons.Rounded.Lightbulb, null) }, onClick = {
                                menu = false; pickingIdea = true
                            })
                            MenuDivider()
                            MenuItem(text = { Text("Save to the vault") }, leadingIcon = { Icon(Icons.Rounded.FileUpload, null) }, onClick = {
                                menu = false
                                scope.launch { say(NfcFile.saveToVault(ctx)?.let { "Saved to $it" } ?: "Link a vault in Settings, Obsidian first.") }
                            })
                            MenuItem(text = { Text("Load from the vault") }, leadingIcon = { Icon(Icons.Rounded.FileDownload, null) }, onClick = {
                                menu = false
                                scope.launch { say(NfcFile.loadFromVault(ctx)?.let { NfcFile.said(it) } ?: "No ${NfcFile.NAME} in your Obsi folders.") }
                            })
                            MenuItem(text = { Text("Export a file") }, leadingIcon = { Icon(Icons.Rounded.FileUpload, null) }, onClick = {
                                menu = false; exportFile.launch(NfcFile.NAME)
                            })
                            MenuItem(text = { Text("Import a file") }, leadingIcon = { Icon(Icons.Rounded.FileDownload, null) }, onClick = {
                                menu = false; importFile.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                            })
                        }
                    }
                }
                val shown = doc.tags.sortedBy { it.createdAt }.filter { t ->
                    val q = query.trim()
                    q.isEmpty() || q.split(' ').filter { it.isNotBlank() }.all { w -> t.name.contains(w, true) || NfcModel.summary(t).contains(w, true) }
                }
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
                    if (!nfcOn) item("off") {
                        Section("NFC is off") {
                            ListRow(
                                "Turn on NFC", "Tags work once NFC is on in your phone's settings.", Icons.Rounded.Nfc,
                                onClick = { runCatching { ctx.startActivity(Intent(Settings.ACTION_NFC_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } },
                            )
                        }
                    }
                    item("add") {
                        Column(Modifier.padding(horizontal = Space.gutter, vertical = Space.s)) {
                            GroupCard {
                                ListRow(
                                    if (finding) "Hold your phone to a tag" else "Add a tag",
                                    if (finding) "Near the top of the back, for a second. Tap here to stop." else "Any NFC sticker, card or key fob",
                                    onClick = { finding = !finding },
                                    trailing = { ListenRing(finding) },
                                )
                            }
                        }
                    }
                    if (doc.tags.size > 6) item("search") {
                        SearchField(query, { query = it }, "Search tags", Modifier.padding(horizontal = Space.gutter, vertical = 6.dp))
                    }
                    if (doc.tags.isEmpty()) item("ideas") { Ideas(plans) { starter = it } }
                    else if (shown.isEmpty()) item("none") { Text("No tag matches.", Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    items(shown, key = { it.id }) { t ->
                        val tap = doc.taps[t.id]
                        SwipeRow(
                            start = SwipeAction("Run it now", Icons.Rounded.PlayArrow) {
                                scope.launch {
                                    val out = NfcRunner.runTag(ctx, t, test = true, feedback = false)
                                    say(listOf(t.name, out.said).filter { it.isNotBlank() }.joinToString(": "))
                                }
                            },
                            end = SwipeAction("Delete", Icons.Rounded.Delete) { deleteWithUndo(ctx, scope, snackbar, t) },
                        ) {
                            ListRow(
                                t.name,
                                (if (t.paused) "Paused · " else "") + NfcModel.summary(t),
                                iconOf(t.icon),
                                onClick = { openId = t.id },
                                value = NfcModel.ago(tap?.lastAt ?: 0L, now()),
                            )
                        }
                    }
                    if (doc.tags.isNotEmpty()) item("switches") {
                        Section("Reading tags", footer = "Tags and what they do stay on this phone and in your vault. Nothing is sent anywhere.") {
                            SwitchRow("Read tags while an app is open", "The open Obsi app runs the tag, with no app chooser.", doc.catchWhileOpen) { v ->
                                NfcStore.edit(ctx) { it.copy(catchWhileOpen = v, settingsAt = now()) }
                            }
                            SwitchRow("Ask about new tags", "A tap on a tag that is not set up offers to set it up.", doc.answerUnknown) { v ->
                                NfcStore.edit(ctx) { it.copy(answerUnknown = v, settingsAt = now()) }
                            }
                        }
                    }
                }
            }
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding()) { ObsiSnackbar(it) }
        }
    }
    if (pickingIdea) QuickPick(
        "Start from an idea", plans.map { PickItem(it.starter.id, it.starter.name, it.starter.about) }, null,
        onPick = { p -> pickingIdea = false; starter = plans.firstOrNull { it.starter.id == p.id } },
        onDismiss = { pickingIdea = false },
        placeholder = "Desk, Bed, Car…",
    )
    starter?.let { p ->
        StarterFlow(
            p, catalog, base = null,
            onMade = { t -> starter = null; openId = t.id; say("Made ${t.name}. Change anything here.") },
            onDismiss = { starter = null },
        )
    }
}

private fun tagCount(n: Int) = if (n == 1) "1 tag" else "$n tags"

private fun deleteWithUndo(ctx: android.content.Context, scope: kotlinx.coroutines.CoroutineScope, snackbar: SnackbarHostState, t: NfcTag) {
    val taps = NfcStore.value(ctx).taps[t.id]
    NfcStore.edit(ctx) { NfcModel.remove(it, t.id, now()) }
    scope.undoNotice(snackbar, "Deleted ${t.name}") {
        NfcStore.edit(ctx) { d -> NfcModel.put(d, t, now()).let { if (taps != null) it.copy(taps = it.taps + (t.id to taps)) else it } }
    }
}

/** The ring that pulses while the phone listens for a tag. Still when animations are off. */
@Composable
private fun ListenRing(active: Boolean, dim: Int = 40) {
    val scheme = MaterialTheme.colorScheme
    val still = reduceMotion()
    val pulse = if (active && !still) {
        val t = rememberInfiniteTransition(label = "listen")
        t.animateFloat(0.85f, 1.15f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "ring").value
    } else 1f
    Box(Modifier.padding(end = Space.s).size(dim.dp), contentAlignment = Alignment.Center) {
        if (active) Box(Modifier.size(dim.dp).scale(pulse).alpha(if (still) 1f else 0.9f).border(2.dp, scheme.primary, CircleShape))
        Icon(if (active) Icons.Rounded.Nfc else Icons.Rounded.Add, null, tint = scheme.primary)
    }
}

@Composable
private fun SwitchRow(title: String, subtitle: String, on: Boolean, onChange: (Boolean) -> Unit) {
    ListRow(title, subtitle, onClick = { onChange(!on) }, trailing = { Switch(checked = on, onCheckedChange = onChange) })
}

@Composable
private fun Ideas(plans: List<StarterPlan>, onPick: (StarterPlan) -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        IdeasIntro()
        if (plans.isNotEmpty()) Section("Ideas", footer = "Each one uses only what your apps can do. Change anything after.") {
            plans.forEach { p -> ListRow(p.starter.name, p.starter.about, iconOf(p.starter.icon), onClick = { onPick(p) }) }
        }
    }
}

@Composable
private fun IdeasIntro() {
    Column(Modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(Icons.Rounded.Nfc, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.primary)
        Text("One tap, anything your apps do", Modifier.padding(top = 14.dp), style = MaterialTheme.typography.titleMedium)
        Text(
            "A sticker on your desk starts Work in ObsiTime, and the next tap stops it. One by the bed starts a podcast with a sleep timer. " +
                "A tag can do many steps, in any Obsi app, and take turns or follow the time of day.",
            Modifier.padding(top = 6.dp), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// ---------------------------------------------------------------------------------------------- one tag

/** What the editor has open over it. */
private sealed interface Ask {
    data class AddStep(val recipe: Int) : Ask
    data class Step(val recipe: Int, val step: String) : Ask
    data class RecipeWhen(val recipe: Int) : Ask
    data object Icon : Ask
    data object Rename : Ask
    data object OpensIn : Ask
    data object Reset : Ask
    data class Write(val lock: Boolean) : Ask
    data object ConfirmLock : Ask
    data object Link : Ask
    data class Starter(val id: String) : Ask
}

@Composable
private fun TagEditor(tag: NfcTag, doc: NfcDoc, catalog: List<NfcActionDef>, plans: List<StarterPlan>, snackbar: SnackbarHostState, outer: kotlinx.coroutines.CoroutineScope, onBack: () -> Unit, onGone: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var ask by remember { mutableStateOf<Ask?>(null) }
    var menu by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    val tap = doc.taps[tag.id]
    fun save(t: NfcTag) { NfcStore.edit(ctx) { NfcModel.put(it, t, now()) } }
    fun say(text: String) { scope.launch { snackbar.currentSnackbarData?.dismiss(); snackbar.showSnackbar(text) } }
    fun recipe(i: Int, change: (NfcRecipe) -> NfcRecipe) = save(tag.copy(recipes = tag.recipes.mapIndexed { k, r -> if (k == i) change(r) else r }))
    fun runNow() = scope.launch {
        val out = NfcRunner.runTag(ctx, tag, test = true, feedback = false)
        say(out.said.ifBlank { if (out.ok) "Ran ${tag.name}" else "Could not run ${tag.name}" })
    }
    val fresh = tag.recipes.all { it.steps.isEmpty() }
    // A fresh tag asks for its name first, unless it offers ideas: picking one names it.
    LaunchedEffect(tag.id) { if (fresh && plans.isEmpty() && Regex("^Tag \\d+$").matches(tag.name) && tap == null) ask = Ask.Rename }
    // Moving a recipe moves the turn with it, so the next tap still does what it would have.
    // Read from the saved tag, so the recipes and the turn always move together.
    fun moveRecipe(ri: Int, by: Int) = NfcStore.edit(ctx) { d -> NfcModel.moveRecipeIn(d, tag.id, tag.recipes.getOrNull(ri)?.id.orEmpty(), ri, by, now()) }

    BackHandler(onBack = onBack)
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().background(scheme.surface).statusBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                IconButton(onClick = { ask = Ask.Icon }) { Icon(iconOf(tag.icon), "Icon: ${NfcIcons.label(tag.icon)}", tint = scheme.primary) }
                Column(Modifier.weight(1f).padding(start = 2.dp)) {
                    Text(tag.name, style = MaterialTheme.typography.titleLarge, maxLines = 1, modifier = Modifier.padding(end = 4.dp))
                    Text(
                        when {
                            tag.paused -> "Paused"
                            tap == null || tap.lastAt == 0L -> "Not tapped yet"
                            else -> "Tapped ${NfcModel.ago(tap.lastAt, now()).lowercase()} · ${if (tap.count == 1) "1 tap" else "${tap.count} taps"}"
                        },
                        style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = { runNow() }) { Icon(Icons.Rounded.PlayArrow, "Run it now") }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "More") }
                    DrawerMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        MenuItem(text = { Text("Rename") }, leadingIcon = { Icon(Icons.Rounded.Edit, null) }, onClick = { menu = false; ask = Ask.Rename })
                        if (!tag.locked) MenuItem(text = { Text(if (tag.written) "Write it again" else "Write to a tag") }, leadingIcon = { Icon(Icons.Rounded.Nfc, null) }, onClick = { menu = false; ask = Ask.Write(false) })
                        MenuItem(text = { Text("Duplicate") }, leadingIcon = { Icon(Icons.Rounded.ContentCopy, null) }, onClick = {
                            menu = false
                            val copy = NfcModel.duplicate(tag, now())
                            NfcStore.edit(ctx) { NfcModel.put(it, copy, now()) }
                            say("Made ${copy.name}. Hold it to a new tag with Link a tag.")
                        })
                        MenuItem(text = { Text(if (tag.paused) "Resume" else "Pause") }, leadingIcon = { Icon(if (tag.paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, null) }, onClick = {
                            menu = false; save(tag.copy(paused = !tag.paused))
                        })
                        MenuDivider()
                        MenuItem(text = { Text("Delete", color = scheme.error) }, leadingIcon = { Icon(Icons.Rounded.Delete, null, tint = scheme.error) }, onClick = {
                            menu = false
                            onGone()
                            // The page's scope: this editor closes now, and the notice must outlive it.
                            deleteWithUndo(ctx, outer, snackbar, tag)
                        })
                    }
                }
            }
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
                if (fresh && plans.isNotEmpty()) item("ideas") {
                    Section("Start from an idea", footer = "One tap sets it up. Change anything after.") {
                        plans.forEach { p -> ListRow(p.starter.name, p.starter.about, iconOf(p.starter.icon), onClick = { ask = Ask.Starter(p.starter.id) }) }
                        ListRow("Start empty", "Name it, then add steps", Icons.Rounded.Edit, onClick = { ask = Ask.Rename })
                    }
                }
                val many = tag.recipes.size > 1
                tag.recipes.forEachIndexed { ri, r ->
                    item("recipe-${r.id}-$ri") {
                        Section(
                            title = when {
                                !many -> "When tapped"
                                tag.mode == TagMode.Turns -> "Tap ${ri + 1}"
                                else -> "Choice ${ri + 1}"
                            },
                            action = {
                                if (many) Row(verticalAlignment = Alignment.CenterVertically) {
                                    val word = if (tag.mode == TagMode.Turns) "tap ${ri + 1}" else "choice ${ri + 1}"
                                    if (ri > 0) IconButton(onClick = { moveRecipe(ri, -1) }) { Icon(Icons.Rounded.KeyboardArrowUp, "Move $word up") }
                                    if (ri < tag.recipes.lastIndex) IconButton(onClick = { moveRecipe(ri, 1) }) { Icon(Icons.Rounded.KeyboardArrowDown, "Move $word down") }
                                    IconButton(onClick = {
                                        val before = tag
                                        save(tag.copy(recipes = tag.recipes.filterIndexed { k, _ -> k != ri }))
                                        scope.undoNotice(snackbar, "Removed $word") { save(before) }
                                    }) { Icon(Icons.Rounded.Close, "Remove $word") }
                                }
                            },
                        ) {
                            if (many || r.conditions.isNotEmpty()) ListRow(
                                "Only when", if (r.conditions.isEmpty()) "Always" else NfcModel.conditionsText(r.conditions), Icons.Rounded.Schedule,
                                onClick = { ask = Ask.RecipeWhen(ri) },
                            )
                            r.steps.forEach { s ->
                                ListRow(
                                    NfcModel.stepText(s),
                                    listOf(appTitle(s.app), if (s.off) "Off" else null, NfcModel.conditionsText(s.conditions).ifBlank { null }).filterNotNull().joinToString(" · "),
                                    appIcon(s.app),
                                    titleColor = if (s.off) scheme.onSurfaceVariant else Color.Unspecified,
                                    onClick = { ask = Ask.Step(ri, s.id) },
                                )
                            }
                            AddRow(if (r.steps.isEmpty()) "Add what a tap does" else "Add a step") { ask = Ask.AddStep(ri) }
                        }
                    }
                }
                item("more") {
                    Column(Modifier.padding(horizontal = Space.gutter, vertical = Space.s)) {
                        GroupCard {
                            ListRow(
                                if (many) "Add another" else "Do something else on the next tap",
                                if (many) null else "Take turns, or pick by time of day",
                                Icons.Rounded.Repeat,
                                onClick = {
                                    save(tag.copy(recipes = tag.recipes + NfcRecipe(NfcModel.newId()), mode = if (many) tag.mode else TagMode.Turns))
                                    ask = Ask.AddStep(tag.recipes.size)
                                },
                            )
                            if (!many && tag.recipes.firstOrNull()?.conditions.isNullOrEmpty()) ListRow(
                                "Only at some times", "Like weekdays from 9:00 to 17:00", Icons.Rounded.Schedule,
                                onClick = { ask = Ask.RecipeWhen(0) },
                            )
                        }
                    }
                }
                if (many) item("mode") {
                    Section("With more than one") {
                        ListRow(
                            "Take turns", "Tap 1 does the first, tap 2 the next, then round again", Icons.Rounded.Repeat,
                            onClick = { save(tag.copy(mode = TagMode.Turns)) },
                            trailing = { if (tag.mode == TagMode.Turns) Icon(Icons.Rounded.Check, "Chosen", tint = scheme.primary, modifier = Modifier.padding(end = Space.s)) },
                        )
                        ListRow(
                            "First that fits", "Runs the first one whose times and days fit", Icons.Rounded.Schedule,
                            onClick = { save(tag.copy(mode = TagMode.First)) },
                            trailing = { if (tag.mode == TagMode.First) Icon(Icons.Rounded.Check, "Chosen", tint = scheme.primary, modifier = Modifier.padding(end = Space.s)) },
                        )
                        if (tag.mode == TagMode.Turns) ListRow(
                            "Start over after", "After a long gap the next tap is tap 1 again", Icons.Rounded.DateRange,
                            value = if (tag.resetHours <= 0) "Never" else "${tag.resetHours} h",
                            onClick = { ask = Ask.Reset },
                        )
                    }
                }
                item("tag") {
                    Section("The tag", footer = if (tag.written) null else "A written tag opens the app with no chooser, even when no Obsi app is open. Without it, a tap works while an Obsi app is open, and in the app that answers for all tags.") {
                        ListRow(
                            if (tag.uids.isEmpty()) "Link a tag" else "Tag id",
                            if (tag.uids.isEmpty()) "Hold a sticker or card to use it for this" else tag.uids.joinToString(", ") { NdefCodec.pretty(it) },
                            Icons.Rounded.Nfc, mono = tag.uids.isNotEmpty(),
                            onClick = { ask = Ask.Link },
                        )
                        if (!tag.locked) ListRow(
                            if (tag.written) "Written" else "Write to a tag",
                            if (tag.written) "Opens ${NfcFile.ownerOf(ctx, tag).title}. Tap to write it again." else "So a tap works even with every app closed",
                            Icons.Rounded.Edit,
                            onClick = { ask = Ask.Write(false) },
                        )
                        if (tag.written && !tag.locked) ListRow("Opens in", null, Icons.Rounded.Apps, value = NfcFile.ownerOf(ctx, tag).title, onClick = { ask = Ask.OpensIn })
                        SwitchRow("Quiet", "Only a buzz after a tap, no notice", tag.quiet) { save(tag.copy(quiet = it)) }
                        if (tag.locked) ListRow("Locked", "Opens ${NfcFile.ownerOf(ctx, tag).title}. It can never be written again.", Icons.Rounded.Lock)
                        else if (tag.written) ListRow("Lock the tag", "So nothing can change it. It keeps working.", Icons.Rounded.Lock, onClick = { ask = Ask.Write(true) })
                    }
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding()) { ObsiSnackbar(it) }
    }

    when (val a = ask) {
        null -> {}
        is Ask.AddStep -> {
            val items = catalog.sortedBy { appOrder(it.app) }.map { PickItem(it.key, it.title, it.about, appTitle(it.app)) }
            QuickPick(
                "Add a step", items, null,
                onPick = { p ->
                    val def = catalog.firstOrNull { it.key == p.id }
                    if (def == null) { ask = null; return@QuickPick }
                    val step = NfcStep(
                        NfcModel.newId(), def.app, def.id, def.title,
                        args = def.params.filter { it.default.isNotBlank() }.associate { it.key to it.default },
                        front = def.front,
                    )
                    val ri = a.recipe.coerceIn(0, (tag.recipes.size - 1).coerceAtLeast(0))
                    if (tag.recipes.isEmpty()) save(tag.copy(recipes = listOf(NfcRecipe(NfcModel.newId(), listOf(step)))))
                    else recipe(ri) { it.copy(steps = it.steps + step) }
                    ask = if (def.params.any { !it.optional && it.default.isBlank() }) Ask.Step(ri, step.id) else null
                },
                onDismiss = { ask = null },
                placeholder = "Start Work, Sleep timer, Open a lesson…",
                empty = "Loading what your apps can do…",
            )
        }
        is Ask.Step -> {
            val r = tag.recipes.getOrNull(a.recipe)
            val s = r?.steps?.firstOrNull { it.id == a.step }
            if (r == null || s == null) ask = null
            else StepSheet(
                s, catalog.firstOrNull { it.app == s.app && it.id == s.action },
                index = r.steps.indexOf(s), count = r.steps.size,
                onChange = { n -> recipe(a.recipe) { rr -> rr.copy(steps = rr.steps.map { if (it.id == n.id) n else it }) } },
                onMove = { by ->
                    recipe(a.recipe) { rr ->
                        val list = rr.steps.toMutableList()
                        val i = list.indexOfFirst { it.id == s.id }
                        val j = (i + by).coerceIn(0, list.lastIndex)
                        if (i >= 0 && i != j) { val x = list.removeAt(i); list.add(j, x) }
                        rr.copy(steps = list)
                    }
                },
                onRemove = {
                    val before = tag
                    ask = null
                    recipe(a.recipe) { rr -> rr.copy(steps = rr.steps.filterNot { it.id == s.id }) }
                    scope.undoNotice(snackbar, "Removed ${NfcModel.stepText(s)}") { save(before) }
                },
                onDismiss = { ask = null },
            )
        }
        is Ask.RecipeWhen -> {
            val r = tag.recipes.getOrNull(a.recipe)
            if (r == null) ask = null
            else {
                val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                SmoothSheet(onDismissRequest = { ask = null }, sheetState = sheet) {
                    Column(Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 20.dp)) {
                        SheetHeader("Only when", subtitle = "All of these must fit")
                        ConditionsBlock(r.conditions) { list -> recipe(a.recipe) { it.copy(conditions = list) } }
                    }
                }
            }
        }
        Ask.Icon -> QuickPick(
            "Icon", NfcIcons.all.map { (id, label) -> PickItem(id, label) }, tag.icon,
            onPick = { p -> save(tag.copy(icon = p.id)); ask = null }, onDismiss = { ask = null },
        )
        Ask.Rename -> TextDialog("Name", tag.name, onDone = { v -> if (v.isNotBlank()) save(tag.copy(name = v.trim().take(60))) }, onDismiss = { ask = null }, help = "Like Desk, Bed or Car.")
        Ask.OpensIn -> QuickPick(
            "Opens in", Brand.live.filter { it == Brand.app || it.installed(ctx) }.map { PickItem(it.name, it.title, it.about) }, NfcFile.ownerOf(ctx, tag).name,
            onPick = { p -> save(tag.copy(opensIn = p.id)); ask = Ask.Write(false) },
            onDismiss = { ask = null },
        )
        Ask.Reset -> QuickPick(
            "Start over after", listOf(1, 2, 4, 8, 12, 24, 48, 0).map { h -> PickItem(h.toString(), if (h == 0) "Never" else "$h hours", if (h == 0) "Turns go on from where they were" else "") },
            tag.resetHours.toString(),
            onPick = { p -> save(tag.copy(resetHours = p.id.toIntOrNull() ?: 12)); ask = null },
            onDismiss = { ask = null },
        )
        is Ask.Write -> WriteSheet(tag, a.lock, onDismiss = { ask = null })
        Ask.ConfirmLock -> {
            val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            SmoothSheet(onDismissRequest = { ask = null }, sheetState = sheet) {
                ConfirmStep(
                    "Lock this tag?",
                    "After this, no app can change what is written on it, ever. It keeps opening ${NfcFile.ownerOf(ctx, tag).title}, and you can still change what a tap does here.",
                    "Lock it", onBack = { ask = null }, yes = { ask = Ask.Write(true) },
                )
            }
        }
        Ask.Link -> LinkSheet(tag, onDismiss = { ask = null })
        is Ask.Starter -> {
            val p = plans.firstOrNull { it.starter.id == a.id }
            if (p == null) ask = null
            else StarterFlow(
                p, catalog, base = tag,
                onMade = { t -> ask = null; say("Set up as ${t.name}. Change anything here.") },
                onDismiss = { ask = null },
            )
        }
    }
}

// ---------------------------------------------------------------------------------------------- one step

@Composable
private fun StepSheet(
    step: NfcStep,
    def: NfcActionDef?,
    index: Int,
    count: Int,
    onChange: (NfcStep) -> Unit,
    onMove: (Int) -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var editing by remember { mutableStateOf<NfcParam?>(null) }
    SmoothSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SheetHeader(step.title.ifBlank { step.action }, subtitle = def?.about?.ifBlank { null } ?: appTitle(step.app))
            if (def == null) Text(
                "This step is from ${appTitle(step.app)}, which is not on this phone or is older. It runs once that app is here.",
                Modifier.padding(horizontal = 6.dp), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant,
            )
            if (def != null && def.params.isNotEmpty()) GroupCard {
                def.params.forEach { p ->
                    val v = step.args[p.key].orEmpty()
                    if (p.kind == ParamKind.Switch) SwitchRow(p.label, p.hint, v == "true") { on -> onChange(step.copy(args = step.args + (p.key to on.toString()))) }
                    else ListRow(
                        p.label,
                        if (v.isBlank()) p.hint.ifBlank { null } else null,
                        onClick = { editing = p },
                        value = if (v.isBlank()) (if (p.optional) "None" else "Not set") else (step.args["${p.key}.label"] ?: v).take(28),
                    )
                }
            }
            Text("Only when", Modifier.padding(start = 6.dp, top = 4.dp), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
            ConditionsBlock(step.conditions) { onChange(step.copy(conditions = it)) }
            GroupCard {
                SwitchRow("On", "Turn off to skip this step for now", !step.off) { onChange(step.copy(off = !it)) }
                if (index > 0) ListRow(Icons.Rounded.KeyboardArrowUp, "Move up") { onMove(-1) }
                if (index < count - 1) ListRow(Icons.Rounded.KeyboardArrowDown, "Move down") { onMove(1) }
                ListRow(Icons.Rounded.Delete, "Remove this step", tint = scheme.error) { onRemove() }
            }
        }
    }
    val p = editing
    if (p != null && def != null) {
        when (p.kind) {
            ParamKind.Pick -> {
                var options by remember(p.key) { mutableStateOf<List<NfcOption>?>(null) }
                LaunchedEffect(p.key) { options = NfcActions.options(ctx, def, p.key) }
                QuickPick(
                    p.label, options.orEmpty().map { PickItem(it.id, it.title, it.subtitle) }, step.args[p.key],
                    onPick = { item ->
                        val known = options.orEmpty().any { it.id == item.id }
                        onChange(step.copy(args = step.args + (p.key to item.id) + ("${p.key}.label" to if (known) item.title else item.id)))
                        editing = null
                    },
                    onDismiss = { editing = null },
                    empty = if (options == null) "Loading…" else "Nothing to pick yet.",
                    allowTyped = p.typed,
                )
            }
            else -> TextDialog(
                p.label, step.args[p.key].orEmpty(),
                onDone = { v -> onChange(step.copy(args = (step.args - "${p.key}.label") + (p.key to v.trim()))) },
                onDismiss = { editing = null },
                help = p.hint.ifBlank { null },
            )
        }
    }
}

// ---------------------------------------------------------------------------------------------- conditions

private val condKinds = listOf(
    PickItem("time", "Between two times", "Like 9:00 to 17:00"),
    PickItem("days", "On some days", "Like weekdays"),
    PickItem("timer", "While a timer runs", "In ObsiTime"),
    PickItem("idle", "When no timer runs", "In ObsiTime"),
    PickItem("first", "First tap of the day"),
    PickItem("later", "After the first tap of the day"),
)

private fun condIcon(c: NfcCondition): ImageVector = when (c.kind) {
    CondKind.Time -> Icons.Rounded.Schedule
    CondKind.Days -> Icons.Rounded.DateRange
    CondKind.Timer -> Icons.Rounded.Timer
    CondKind.FirstToday -> Icons.Rounded.Repeat
}

/** The conditions of a step or a recipe: tap one to change it, × to take it off, and Add. */
@Composable
private fun ConditionsBlock(list: List<NfcCondition>, onChange: (List<NfcCondition>) -> Unit) {
    var adding by remember { mutableStateOf(false) }
    var timeAt by remember { mutableStateOf<Pair<Int, Boolean>?>(null) }
    var daysAt by remember { mutableStateOf<Int?>(null) }
    var pathAt by remember { mutableStateOf<Int?>(null) }
    fun replace(i: Int, c: NfcCondition) = onChange(list.mapIndexed { k, o -> if (k == i) c else o })
    GroupCard {
        list.forEachIndexed { i, c ->
            ListRow(
                NfcModel.conditionText(c), null, condIcon(c),
                onClick = {
                    when (c.kind) {
                        CondKind.Time -> timeAt = i to false
                        CondKind.Days -> daysAt = i
                        CondKind.Timer -> pathAt = i
                        CondKind.FirstToday -> replace(i, c.copy(on = !c.on))
                    }
                },
                trailing = { IconButton(onClick = { onChange(list.filterIndexed { k, _ -> k != i }) }) { Icon(Icons.Rounded.Close, "Remove") } },
            )
        }
        AddRow(if (list.isEmpty()) "Add a condition" else "Add another") { adding = true }
    }
    if (adding) QuickPick(
        "Only when", condKinds, null,
        onPick = { p ->
            adding = false
            val c = when (p.id) {
                "time" -> NfcCondition(CondKind.Time, from = 9 * 60, to = 17 * 60)
                "days" -> NfcCondition(CondKind.Days, days = listOf(1, 2, 3, 4, 5))
                "timer" -> NfcCondition(CondKind.Timer, on = true)
                "idle" -> NfcCondition(CondKind.Timer, on = false)
                "first" -> NfcCondition(CondKind.FirstToday, on = true)
                else -> NfcCondition(CondKind.FirstToday, on = false)
            }
            onChange(list + c)
            when (c.kind) {
                CondKind.Time -> timeAt = list.size to false
                CondKind.Days -> daysAt = list.size
                else -> {}
            }
        },
        onDismiss = { adding = false },
    )
    timeAt?.let { (i, to) ->
        val c = list.getOrNull(i)
        if (c == null) timeAt = null
        else ClockPick(if (to) "Until" else "From", if (to) c.to else c.from) { m ->
            if (m == null) timeAt = null
            else if (!to) { replace(i, c.copy(from = m)); timeAt = i to true }
            else { replace(i, c.copy(to = m)); timeAt = null }
        }
    }
    daysAt?.let { i ->
        val c = list.getOrNull(i)
        if (c == null) daysAt = null
        else DaysSheet(c.days, onDone = { d -> replace(i, c.copy(days = d)); daysAt = null }, onDismiss = { daysAt = null })
    }
    pathAt?.let { i ->
        val c = list.getOrNull(i)
        if (c == null) pathAt = null
        else TextDialog(
            if (c.on) "While this runs" else "Unless this runs", c.path,
            onDone = { v -> replace(i, c.copy(path = v.trim().trim('/'))) },
            onDismiss = { pathAt = null },
            help = "A path in ObsiTime, like Work or Work/Email. Empty: any timer.",
        )
    }
}

/** A time of day, as a quick switcher of half hours. Type any time, like 7:45 or 7pm. Null when closed. */
@Composable
private fun ClockPick(title: String, current: Int, onPick: (Int?) -> Unit) {
    val items = remember { (0 until 48).map { PickItem((it * 30).toString(), NfcModel.clock(it * 30)) } }
    QuickPick(
        title, items, current.toString(),
        onPick = { p -> onPick(if (items.any { it.id == p.id }) p.id.toIntOrNull() else NfcModel.parseClock(p.id)) },
        onDismiss = { onPick(null) },
        placeholder = "Type a time, like 7:45",
        allowTyped = true,
        typedTitle = { t -> NfcModel.parseClock(t)?.let { "Use ${NfcModel.clock(it)}" } ?: "Not a time" },
    )
}

@Composable
private fun DaysSheet(days: List<Int>, onDone: (List<Int>) -> Unit, onDismiss: () -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var picked by remember { mutableStateOf(days.toSet()) }
    val names = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
    SmoothSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 20.dp, end = 20.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SheetHeader("On these days", subtitle = NfcModel.daysText(picked.toList()))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                names.forEachIndexed { i, n ->
                    val d = i + 1
                    FilterChip(selected = d in picked, onClick = { picked = if (d in picked) picked - d else picked + d }, label = { Text(n) })
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = picked == setOf(1, 2, 3, 4, 5), onClick = { picked = setOf(1, 2, 3, 4, 5) }, label = { Text("Weekdays") })
                FilterChip(selected = picked == setOf(6, 7), onClick = { picked = setOf(6, 7) }, label = { Text("Weekends") })
            }
            PillButton("Save", { onDone(picked.sorted()) }, Modifier.fillMaxWidth(), enabled = picked.isNotEmpty())
        }
    }
}

// ---------------------------------------------------------------------------------------------- the tag itself

/** A tag read while writing that needs a yes first: it holds something else ([foreign]), or it is about to be locked. */
private class WriteAsk(val read: TagRead, val tag: Tag, val foreign: Boolean)

/**
 * Writes the tag's link (and locks it with [lock]). Listens until one tag is written, then stops, so a second tag
 * held to the phone is left alone. A tag that holds something else (not an Obsi id this phone knows) is written over
 * only after a yes, and in lock mode each tag is locked only after a yes for that tag.
 */
@Composable
private fun WriteSheet(tag: NfcTag, lock: Boolean, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var said by remember { mutableStateOf<String?>(null) }
    var done by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf<WriteAsk?>(null) }
    val owner = remember(tag.opensIn) { NfcFile.ownerOf(ctx, tag) }
    // Read on the reader's thread too: written once, then every later read is ignored.
    val finished = remember(tag.id, lock) { AtomicBoolean(false) }
    val writing = remember(tag.id, lock) { AtomicBoolean(false) }
    // The hardware id the yes was given for. Only that tag is written over or locked without asking again.
    val approved = remember(tag.id, lock) { AtomicReference<String?>(null) }
    val listener = remember(tag.id, lock) { AtomicReference<((TagRead, Tag) -> Unit)?>(null) }
    DisposableEffect(tag.id, lock) {
        val l: (TagRead, Tag) -> Unit = l@{ read, t ->
            if (finished.get()) return@l
            val doc = NfcStore.value(ctx)
            val other = NfcModel.find(doc, read.obsiId, read.uid)?.takeIf { it.id != tag.id }
            if (other != null) { scope.launch { said = "That tag runs ${other.name}. Use another tag, or delete ${other.name} first." }; return@l }
            val foreign = NfcRules.holdsOther(read, tag.id, doc)
            val yes = approved.get()?.equals(read.uid, true) == true
            if ((foreign || lock) && !yes) { scope.launch { if (!finished.get()) asking = WriteAsk(read, t, foreign) }; return@l }
            if (!writing.compareAndSet(false, true)) return@l
            val w = try { NfcWriter.write(t, NdefCodec.obsiMessage(tag.id, owner.pkg), lock) } finally { writing.set(false) }
            val wrote = w.ok || w is Written.CannotLock
            if (wrote) finished.set(true)
            scope.launch {
                said = w.text
                if (wrote) {
                    done = true
                    asking = null
                    listener.get()?.let { NfcReader.stopListening(it) }
                    val cur = NfcStore.value(ctx).tags.firstOrNull { it.id == tag.id } ?: tag
                    withContext(Dispatchers.IO) {
                        NfcStore.edit(ctx) {
                            NfcModel.put(it, cur.copy(
                                written = true, locked = cur.locked || w is Written.Locked, opensIn = owner.name,
                                uids = (cur.uids + read.uid).filter { u -> u.isNotBlank() }.distinctBy { u -> u.uppercase() },
                            ), now())
                        }
                    }
                }
            }
        }
        listener.set(l)
        NfcReader.listen(l)
        onDispose { NfcReader.stopListening(l) }
    }
    SmoothSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        val a = asking
        if (a != null && !done) {
            val where = if (a.read.uid.isNotBlank()) "tag ${NdefCodec.pretty(a.read.uid)}" else "this tag"
            val whereCap = where.replaceFirstChar { it.uppercase() }
            ConfirmStep(
                if (a.foreign) "This tag holds something else. Write over it?" else "Lock this tag?",
                listOfNotNull(
                    if (a.foreign) "$whereCap has a link or another app's data on it. Writing replaces it with ${tag.name}." else null,
                    if (lock) "After this, no app can change what is written on $where, ever. It keeps opening ${owner.title}, and you can still change what a tap does here." else null,
                ).joinToString(" "),
                if (lock) (if (a.foreign) "Write over and lock" else "Lock it") else "Write over it",
                noLabel = if (a.foreign) "Keep it" else "Not now",
                onBack = { asking = null },
                yes = {
                    asking = null
                    approved.set(a.read.uid)
                    // The tag is usually still against the phone: write now. If it moved, holding it again writes.
                    scope.launch(Dispatchers.IO) { listener.get()?.invoke(a.read, a.tag) }
                },
            )
        } else Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 20.dp, end = 20.dp, bottom = 20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
            SheetHeader(if (lock) "Write and lock" else "Write to a tag", subtitle = "${tag.name} · opens ${owner.title}")
            ListenRing(!done, dim = 72)
            Text(
                said ?: "Hold your phone to the tag and keep it still.",
                textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge,
                color = if (said != null && !done) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            )
            PillButton(if (done) "Done" else "Cancel", onDismiss, Modifier.fillMaxWidth(), tone = if (done) PillTone.Main else PillTone.Quiet)
        }
    }
}

/** Links a sticker or card to this tag by its hardware id, with nothing written on it. */
@Composable
private fun LinkSheet(tag: NfcTag, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var said by remember { mutableStateOf<String?>(null) }
    var linked by remember { mutableIntStateOf(0) }
    DisposableEffect(tag.id) {
        val l: (TagRead, Tag) -> Unit = { read, _ ->
            scope.launch {
                val d = NfcStore.value(ctx)
                val other = NfcModel.find(d, read.obsiId, read.uid)?.takeIf { it.id != tag.id }
                val cur = d.tags.firstOrNull { it.id == tag.id } ?: tag
                when {
                    read.uid.isBlank() -> said = "This tag has no id the phone can read. Write to it instead."
                    other != null -> said = "That tag runs ${other.name}. Use another tag, or delete ${other.name} first."
                    cur.uids.any { it.equals(read.uid, true) } -> said = "This tag is already linked."
                    else -> {
                        NfcStore.edit(ctx) { NfcModel.put(it, cur.copy(uids = cur.uids + read.uid), now()) }
                        linked++
                        said = "Linked ${NdefCodec.pretty(read.uid)}. Hold another to link it too."
                    }
                }
            }
        }
        NfcReader.listen(l)
        onDispose { NfcReader.stopListening(l) }
    }
    SmoothSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 20.dp, end = 20.dp, bottom = 20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
            SheetHeader("Link a tag", subtitle = tag.name)
            ListenRing(true, dim = 72)
            Text(said ?: "Hold a sticker, card or key fob to the phone. Nothing is written on it.", textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
            PillButton(if (linked > 0) "Done" else "Cancel", onDismiss, Modifier.fillMaxWidth(), tone = if (linked > 0) PillTone.Main else PillTone.Quiet)
        }
    }
}

// ---------------------------------------------------------------------------------------------- starter tags

/** The one question of a starter, in plain words. */
private fun askTitle(plan: StarterPlan, q: StarterAct, param: NfcParam?): String = when {
    q.app == ObsiApp.Time.name && q.ask == "path" -> "What does ${plan.starter.name} track?"
    q.ask == "playlist" -> "Which playlist?"
    q.ask == "course" -> "Which course?"
    else -> param?.label ?: "Pick one"
}

/**
 * Makes a tag from [plan], or sets [base] up as it: asks the starter's one question (when it has one) with the best
 * guess first, guesses every other setting, saves, then calls [onMade]. A question with nothing to pick from is
 * skipped and left for the editor.
 */
@Composable
private fun StarterFlow(plan: StarterPlan, catalog: List<NfcActionDef>, base: NfcTag?, onMade: (NfcTag) -> Unit, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val defs = remember(catalog) { catalog.associateBy { it.key } }
    val q = plan.question
    var made by remember(plan.starter.id) { mutableStateOf(false) }
    fun finish(first: StarterAnswer?) {
        if (made) return
        made = true
        scope.launch { onMade(makeFromStarter(ctx, plan, defs, base, first)) }
    }
    if (q == null) {
        LaunchedEffect(plan.starter.id) { finish(null) }
        return
    }
    val def = defs[q.key]
    val param = def?.params?.firstOrNull { it.key == q.ask }
    var options by remember(plan.starter.id) { mutableStateOf<List<NfcOption>?>(null) }
    LaunchedEffect(plan.starter.id) {
        options = if (def == null) emptyList() else NfcStarters.withGuessFirst(runCatching { NfcActions.options(ctx, def, q.ask) }.getOrDefault(emptyList()), q.words)
    }
    LaunchedEffect(options) { if (options?.isEmpty() == true && param?.typed != true) finish(null) }
    if (made) return
    val guess = options?.let { NfcStarters.guess(it, q.words, orFirst = false) }
    QuickPick(
        askTitle(plan, q, param),
        options.orEmpty().map { o -> PickItem(o.id, o.title, if (o.id == guess?.id) "Best fit" else o.subtitle) },
        guess?.id ?: options?.firstOrNull()?.id,
        onPick = { p ->
            val known = options.orEmpty().firstOrNull { it.id == p.id }
            finish(StarterAnswer(q.key, q.ask, p.id.trim(), known?.title ?: p.id.trim()))
        },
        onDismiss = onDismiss,
        empty = if (options == null) "Loading…" else "Nothing yet. Type one.",
        allowTyped = param?.typed == true,
    )
}

/**
 * Fills every other setting of [plan] with its best guess, builds the tag and saves it. An action with nothing to
 * pick (Play a playlist with no playlists, Play a podcast with none followed) gives way to its step's next action,
 * or its optional step is left out, so the tag never gets a step that fails on every tap.
 */
private suspend fun makeFromStarter(ctx: android.content.Context, plan: StarterPlan, defs: Map<String, NfcActionDef>, base: NfcTag?, first: StarterAnswer?): NfcTag {
    val answers = listOfNotNull(first).toMutableList()
    val empty = HashSet<String>()
    for (a in NfcStarters.needsChoices(plan)) {
        if (a.ask.isNotBlank() && answers.any { it.key == a.key && it.ask == a.ask }) continue
        val def = defs[a.key] ?: continue
        val options = runCatching { NfcActions.options(ctx, def, a.ask.ifBlank { a.probe }) }.getOrDefault(emptyList())
        if (options.isEmpty()) { empty += a.key; continue }
        if (a.ask.isBlank()) continue
        val o = NfcStarters.guess(options, a.words) ?: continue
        answers += StarterAnswer(a.key, a.ask, o.id, o.title)
    }
    val made = NfcStarters.without(plan, defs.keys, empty)
    return withContext(Dispatchers.IO) {
        val doc = NfcStore.value(ctx)
        val start = base?.let { b -> doc.tags.firstOrNull { it.id == b.id } ?: b } ?: NfcTag(NfcModel.newId(), "")
        val tag = NfcStarters.apply(start, doc, made, answers, defs) { NfcModel.newId() }
        NfcStore.edit(ctx) { NfcModel.put(it, tag, now()) }
        tag
    }
}
