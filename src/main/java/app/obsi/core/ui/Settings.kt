package app.obsi.core.ui

import app.obsi.core.data.AppSettings
import app.obsi.core.notify.NoticePools
import app.obsi.core.notify.VariedWords
import app.obsi.core.notify.Wording
import app.obsi.core.widget.ReviewWidget
import androidx.compose.material.icons.rounded.School
import androidx.compose.material.icons.rounded.Nfc
import app.obsi.core.nfc.NfcReader
import app.obsi.core.nfc.NfcStore
import app.obsi.core.nfc.NfcTagsScreen
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.NewReleases
import androidx.compose.material.icons.rounded.Key
import app.obsi.core.*
import app.obsi.core.data.*
import app.obsi.core.obsidian.*
import app.obsi.core.ui.*
import app.obsi.core.update.*
import app.obsi.core.link.*
import app.obsi.core.share.*

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.BorderColor
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.EditNote
import app.obsi.core.quick.QuickNote
import app.obsi.core.quick.QuickNoteText
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.RadioButtonChecked
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.obsi.core.data.ClipTemplate
import app.obsi.core.data.TemplateProperty
import app.obsi.core.data.OmniKind
import app.obsi.core.data.VaultScanner
import app.obsi.core.obsidian.Sender
import app.obsi.core.obsidian.ObsiFolder
import app.obsi.core.CrashLog
import app.obsi.core.obsidian.VaultTemplate
import app.obsi.core.update.AdbInstaller
import app.obsi.core.update.ShizukuInstaller
import kotlinx.coroutines.launch
import java.util.UUID

@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onEditTemplate: (String) -> Unit,
    /** The app's own settings pages, shown first in the menu. */
    appPages: List<SettingsEntry> = emptyList(),
    onAppPage: (String) -> Unit = {},
) {
    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext as ObsiHost
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val s by app.settings.state.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    fun set(block: (app.obsi.core.data.AppSettings) -> app.obsi.core.data.AppSettings) = app.settings.update(block)
    fun say(msg: String) { scope.launch { snackbar.showSnackbar(msg) } }
    // Counts each return to the screen, so what the phone may have changed meanwhile (folder access) is read again.
    var resumed by remember { mutableStateOf(0) }
    val settingsOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(settingsOwner) {
        val o = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) resumed++ }
        settingsOwner.lifecycle.addObserver(o)
        onDispose { settingsOwner.lifecycle.removeObserver(o) }
    }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        // The file is read off the main thread: one on a cloud drive can take seconds to come.
        if (uri != null) scope.launch {
            val before = app.settings.value.templates.map { it.id }.toSet()
            runCatching {
                val text = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ctx.contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() } }
                set { ClipperImport.apply(text, it) }
            }.onSuccess {
                val after = app.settings.value.templates
                val added = after.count { it.id !in before }
                Reports.show(Report.build("Clipper settings imported") {
                    line(added, Report.Kind.Done) { "Added ${Report.count(it, "template")}." }
                    line(after.size - added, Report.Kind.Same) { "${Report.count(it, "template")} already here, now updated." }
                    done("Took in the vault, folder and property settings.")
                })
            }.onFailure {
                Reports.show(Report.build("Nothing imported") { failed("That file is not a clipper settings export.") })
            }
        }
    }
    fun useVaultTemplate(uri: String, path: String, vault: String?) {
        scope.launch {
            val made = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val text = Sender.readText(ctx, uri) ?: return@withContext null
                val tree = vault?.let { s.vaultFolders[it] }?.let(android.net.Uri::parse)
                val types = tree?.let { VaultScanner.config(ctx, it, "types.json") }?.let(VaultTemplate::types).orEmpty()
                VaultTemplate.read(text, path, types, s.templates.firstOrNull { it.source == path })
            }
            if (made == null) { say("Could not read that note."); return@launch }
            set { st ->
                val had = st.templates.any { it.id == made.id }
                st.copy(templates = if (had) st.templates.map { if (it.id == made.id) made else it } else st.templates + made, selectedTemplateId = made.id)
            }
            onEditTemplate(made.id)
        }
    }
    val templateFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            useVaultTemplate(uri.toString(), androidx.documentfile.provider.DocumentFile.fromSingleUri(ctx, uri)?.name ?: "Template.md", null)
        }
    }
    // The vault and its templates folder, while the template search is open.
    var pickTemplate by remember { mutableStateOf<Pair<String, String>?>(null) }
    var pickFor by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    // null is the menu; otherwise the id of the open screen
    var page by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    androidx.activity.compose.BackHandler(enabled = page != null) { page = null; query = "" }
    // every word typed must appear in the section's keyword list
    fun hit(words: String) = query.isBlank() ||
        query.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }.all { words.contains(it) }
    val appHits = if (query.isBlank() || page != null) emptyList() else appPages.filter { hit((it.title + " " + it.hint + " " + it.words).lowercase()) }
    // a screen shows when it is open, or, while searching, when it matches
    // Reading, highlights, words, review cards, a weekly note and private items belong to the apps that save clips.
    // ObsiTime keeps time entries, so its Settings leave them out (Brand.app.clips), in the menu and in search.
    val clips = Brand.app.clips
    val clipOnly = setOf("reading", "highlights", "vocabulary", "review", "weekly", "private", "export")
    fun show(id: String, words: String) = (clips || id !in clipOnly) && (if (query.isBlank()) page == id else hit(words))
    // The player and lock screen are for the apps that play (ObsiTube, ObsiLearn). Caption client versions are ObsiTube's alone.
    val isTube = Brand.app.timed
    val isYouTube = Brand.app == ObsiApp.Tube
    val tubeOnly = setOf("playback", "lock", "advanced")
    // NFC tags only on a phone that has NFC: hidden everywhere else, in the menu and in search.
    val hasNfc = remember { NfcReader.has(ctx) }
    val menu = listOf(
        SettingsEntry("look", "Look", "App icon, theme, home layout", Icons.Rounded.Palette),
        SettingsEntry("reading", "Reading", if (isTube) "Font, text size, the player" else "Font, text size, width", Icons.Rounded.MenuBook),
        SettingsEntry("highlights", "Highlights", "How words are marked and saved", Icons.Rounded.BorderColor),
        SettingsEntry("vocabulary", "Vocabulary", "Words you saved, in every Obsi app", androidx.compose.material.icons.Icons.Rounded.School),
        SettingsEntry("obsidian", "Obsidian", if (clips) "Vaults, templates, what a clip adds" else "Your vault and the Obsi folder", Icons.Rounded.Description),
        SettingsEntry("weekly", "Weekly note", "Your week, written into your own weekly note", Icons.Rounded.DateRange),
        SettingsEntry("review", "Review", "Memorize the quotes you pick", androidx.compose.material.icons.Icons.Rounded.Notifications),
        SettingsEntry("playback", "Playback and captions", "Autoplay, background, muting", Icons.Rounded.PlayCircle),
        SettingsEntry("lock", "Lock screen", "The player when the screen is off", Icons.Rounded.Lock),
        SettingsEntry("gitsync", "Sync", "GitSync: pull and push your vault", Icons.Rounded.Sync),
        SettingsEntry("sync", "Shared settings", "The same settings in every Obsi app", Icons.Rounded.Share),
        SettingsEntry("backup", "Backup", "Save every Obsi app to one file", androidx.compose.material.icons.Icons.Rounded.Backup),
        SettingsEntry("private", "Private", "Things only you can open, with a PIN", Icons.Rounded.Lock),
        SettingsEntry("ai", "AI service", if (clips) "Optional. Tag ideas, fill in fields, word notes" else "Optional. Tag ideas", Icons.Rounded.Key),
        SettingsEntry("notices", "Notifications", "Varied or plain wording, in every Obsi app", androidx.compose.material.icons.Icons.Rounded.Notifications),
        SettingsEntry("permissions", "Permissions", "What Android lets the app do", Icons.Rounded.Lock),
        SettingsEntry("nfc", "NFC tags", "Tap a sticker to start, play or open things", Icons.Rounded.Nfc),
        SettingsEntry("updates", "Updates", "Check for and install new versions", Icons.Rounded.SystemUpdate),
        SettingsEntry("whatsnew", "What's new", "What changed in each version", Icons.Rounded.NewReleases),
        SettingsEntry("advanced", "Advanced", "Caption client versions", Icons.Rounded.Tune),
        SettingsEntry("obsiapps", "Obsi apps and plugins", "ObsiTube, ObsiRead, ObsiLearn, ObsiTime, Hours…", Icons.Rounded.Apps),
    ).filter { (isTube || it.id !in tubeOnly) && (isYouTube || it.id != "advanced") && (clips || it.id !in clipOnly) && (hasNfc || it.id != "nfc") }
    val fontPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                val name = ctx.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: "font.ttf"
                val dir = java.io.File(ctx.filesDir, "fonts").apply { deleteRecursively(); mkdirs() }
                val file = java.io.File(dir, name.replace(Regex("[^A-Za-z0-9._-]"), "_"))
                ctx.contentResolver.openInputStream(uri)!!.use { i -> file.outputStream().use { o -> i.copyTo(o) } }
                // a file that is not a font would silently fall back to the default, so check it loads
                val tf = android.graphics.Typeface.createFromFile(file)
                require(tf != null && file.length() > 1000)
                set { it.copy(customFontPath = file.absolutePath, customFontName = name.substringBeforeLast('.'), readerFont = "custom") }
            }.onSuccess { say("Font added.") }.onFailure { say("That file is not a font. Pick a .ttf or .otf file.") }
        }
    }
    val exporter =rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            runCatching {
                ctx.contentResolver.openOutputStream(uri, "wt")!!.bufferedWriter().use { it.write(ClipperExport.build(app.settings.value)) }
            }.onSuccess { say("Saved your presets.") }.onFailure { say("Could not save the file.") }
        }
    }
    val folderPicker = rememberVaultPicker { uri ->
        run {
            runCatching {
                ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
            // A vault name with no folder yet (for example the one in your template) gets this folder.
            val cur = app.settings.value
            val name = pickFor
                ?: cur.vaults.firstOrNull { !cur.vaultFolders.containsKey(it) }
                ?: android.net.Uri.decode(uri.toString()).substringAfterLast(':').substringAfterLast('/').ifBlank { "Vault" }
            pickFor = null
            // The first vault turns on "Save by itself", unless it was set by hand before (NoteKeeper.firstLink).
            set { NoteKeeper.firstLink(it, it.copy(
                vaults = (it.vaults + name).distinct(),
                vault = it.vault.ifBlank { name },
                vaultFolders = it.vaultFolders + (name to uri.toString()),
                vaultFolderUri = uri.toString(),
            )) }
            app.vaults.refresh(name, force = true)
            // Notes that waited for the vault go now; items with highlights but no note are offered.
            NoteKeeper.vaultPicked()
            say("Added $name. Reading your notes now.")
        }
    }

    if (page == "whatsnew") { WhatsNewScreen { page = null }; return }
    if (page == "private") { PrivatePlace(onBack = { page = null }); return }
    if (page == "vocabulary") { VocabularyScreen(onBack = { page = null }, onOpenUrl = { openInBrowser(ctx, it) }); return }
    if (page == "nfc") { NfcTagsScreen(onBack = { page = null }); return }
    androidx.compose.runtime.CompositionLocalProvider(LocalGroupTitles provides query.isNotBlank()) {
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding(),
                bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 40.dp,
            ),
        ) {
            item {
                // Back as a round button; the menu has its name big under it, an open page next to it.
                val title = (appPages + menu).firstOrNull { it.id == page }?.title
                Row(Modifier.fillMaxWidth().padding(horizontal = Space.gutter, vertical = Space.s), verticalAlignment = Alignment.CenterVertically) {
                    RoundIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "Back", onClick = { if (page != null) { page = null; query = "" } else onBack() })
                    if (title != null) Text(title, Modifier.padding(start = Space.l), style = MaterialTheme.typography.titleLarge, maxLines = 1)
                }
                if (page == null) ScreenTitle("Settings", Modifier.padding(start = Space.gutter, top = Space.s, bottom = Space.s))
            }
            item("search") {
                if (page == null) SearchField(query, { query = it }, "Search settings")
                // The app's own pages are found too ("api" finds Movie quotes, where the keys go).
                if (appHits.isNotEmpty()) Section("Pages") {
                    appHits.forEach { e -> ListRow(e.title, e.hint, icon = e.icon, onClick = { query = ""; onAppPage(e.id) }) }
                }
                if (query.isNotBlank() && !listOf(
                        SettingsKeys.look, SettingsKeys.updates, SettingsKeys.obsidian, SettingsKeys.sync, SettingsKeys.backup, SettingsKeys.ai,
                        SettingsKeys.gitsync, SettingsKeys.obsiApps, SettingsKeys.notices,
                        *(if (hasNfc) arrayOf(NFC_WORDS) else emptyArray()),
                        *(if (clips) arrayOf(SettingsKeys.reading, SettingsKeys.highlights, SettingsKeys.review, SettingsKeys.vocabulary, PRIVATE_WORDS) else emptyArray()),
                        *(if (isTube) arrayOf(SettingsKeys.lock, SettingsKeys.playback, *(if (isYouTube) arrayOf(SettingsKeys.advanced) else emptyArray())) else emptyArray()),
                    ).any { hit(it) } && appHits.isEmpty()
                ) {
                    Text("Nothing matches \"$query\"", Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            // Private is a page of its own too.
            if (clips && query.isNotBlank() && hit(PRIVATE_WORDS)) item("private-hit") {
                Section("Private") { ListRow("Private", "Things only you can open, with a PIN", icon = Icons.Rounded.Lock, onClick = { query = ""; page = "private" }) }
            }
            // The vocabulary is a page of its own; while searching, a match leads to it.
            if (clips && query.isNotBlank() && hit(SettingsKeys.vocabulary)) item("vocab-hit") {
                Section("Vocabulary") { ListRow("Your words", "Words you saved, in every Obsi app", icon = Icons.Rounded.School, onClick = { query = ""; page = "vocabulary" }) }
            }
            // NFC tags are a page of their own too.
            if (hasNfc && query.isNotBlank() && hit(NFC_WORDS)) item("nfc-hit") {
                Section("NFC tags") { ListRow("NFC tags", "Tap a sticker to start, play or open things", icon = Icons.Rounded.Nfc, onClick = { query = ""; page = "nfc" }) }
            }
            // The other Obsi apps and the Obsidian plugins sit behind one row near the end (About), not on top.

            // ---------- the menu ----------
            // Grouped like a phone's own settings: what you keep, how it looks, where it goes, the app.
            // Each row says its state at the right, so you see how things are set without opening them.
            if (query.isBlank() && page == null) {
                val byId = (appPages + menu).associateBy { it.id }
                val groups = listOf(
                    "" to appPages.map { it.id },
                    "Your notes" to listOf("obsidian", "highlights", "vocabulary", "review", "weekly"),
                    "Look and reading" to listOf("look", "reading", "playback", "lock"),
                    "Your data" to listOf("gitsync", "sync", "backup", "private", "ai"),
                    "App" to listOf("updates", "whatsnew", "notices", "permissions", "nfc", "advanced"),
                    "About" to listOf("obsiapps"),
                ).map { (label, ids) -> label to ids.mapNotNull { byId[it] } }.filter { it.second.isNotEmpty() }
                // Every entry shows once, in its group, or at the end if no group names it.
                val placed = groups.flatMap { g -> g.second.map { it.id } }.toSet()
                val rest = (appPages + menu).filter { it.id !in placed }
                val all = groups + (if (rest.isEmpty()) emptyList() else listOf("More" to rest))
                all.forEachIndexed { gi, (label, entries) ->
                    item("group-$gi") {
                        Column(Modifier.fillMaxWidth().padding(horizontal = Space.gutter, vertical = Space.s)) {
                            if (label.isNotEmpty()) GroupLabel(label)
                            GroupCard {
                                entries.forEach { e ->
                                    MenuRow(e, s) { if (appPages.any { it.id == e.id }) onAppPage(e.id) else page = e.id }
                                }
                            }
                        }
                    }
                }
            }

            // ---------- sync with GitSync: first among pages, so a search for "sync" lands on it ----------
            if (show("gitsync", SettingsKeys.gitsync)) item("gitsync") {
                Column {
                    if (query.isNotBlank()) Text("Sync", Modifier.padding(start = 22.dp, top = 12.dp, bottom = 4.dp), style = MaterialTheme.typography.titleLarge)
                    GitSyncSection(s, ::set)
                }
            }
            // ---------- Obsi apps and plugins ----------
            if (show("obsiapps", SettingsKeys.obsiApps)) item("obsiapps") { ObsiAppsSection() }

            // ---------- look ----------
            if (show("look", SettingsKeys.look)) item { Group("Look") {
                app.IconPicker()
                SwitchRow("Centre on wide screens", "On a tablet or a phone on its side, the app stays a comfortable width.", s.centreWide) { v -> set { it.copy(centreWide = v) } }
                // Only with ObsiTime on the phone, and not in ObsiTime itself.
                val timeHere = remember { Brand.app != ObsiApp.Time && ObsiApp.Time.installed(ctx) }
                if (timeHere) SwitchRow("Show the running timer now and then", "A small pill slides out of ⋮ with what ObsiTime is tracking.", s.timePeek) { v -> set { it.copy(timePeek = v) } }
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    androidx.compose.foundation.lazy.LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(horizontal = 2.dp, vertical = 6.dp),
                    ) {
                        val all = allPalettes(s.customPalettes)
                        items(all.size) { i ->
                            val p = all[i]
                            PaletteCard(p, selected = s.themePreset == p.id) { set { it.copy(themePreset = p.id, accentOverride = 0L) } }
                        }
                    }
                    var making by remember { mutableStateOf(false) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = { making = true }, shapes = ButtonDefaults.shapes()) {
                            Icon(Icons.Rounded.Add, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Make a palette")
                        }
                        if (s.customPalettes.any { it.id == s.themePreset }) {
                            TextButton(onClick = {
                                set { st -> st.copy(customPalettes = st.customPalettes.filterNot { it.id == st.themePreset }, themePreset = "obsidian") }
                            }) { Text("Delete this palette") }
                        }
                    }
                    if (making) PaletteMaker(
                        onDismiss = { making = false },
                        onSave = { cp -> set { it.copy(customPalettes = it.customPalettes + cp, themePreset = cp.id, accentOverride = 0L) }; making = false },
                    )
                    Label("Appearance")
                    Choices(listOf("auto" to "Auto") + Modes, s.appearance) { v -> set { it.copy(appearance = v) } }
                    Text(
                        "Dusk is a softer dark. OLED is true black and saves battery on OLED screens.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Label("Accent")
                    Swatches(
                        colors = listOf(0xFFA98BFF, 0xFFFF6A47, 0xFFF2A93B, 0xFFB9D84A, 0xFF3DDC97, 0xFFFF5C93),
                        selected = s.accentOverride,
                        allowReset = true,
                        onPick = { c -> set { it.copy(accentOverride = c) } },
                    )
                    // Home tabs, library layout and pull to refresh are the reading apps' home screen. ObsiTime has its own.
                    if (clips) Label("Home tabs")
                    if (clips) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        HomeTabs.forEach { (id, label) ->
                            val on = if (id == "review") s.reviewTab else id in s.homeTabs
                            FilterChip(
                                selected = on,
                                onClick = {
                                    if (id == "review") set { it.copy(reviewTab = !on) }
                                    else {
                                        // keep at least one tab
                                        val next = if (on) s.homeTabs - id else HomeTabs.keys.filter { it in s.homeTabs || it == id }
                                        if (next.isNotEmpty()) set { it.copy(homeTabs = next) }
                                    }
                                },
                                label = { Text(label) },
                            )
                        }
                    }
                    if (clips) {
                        Label("Library layout")
                        Choices(LibraryLayouts, s.libraryLayout) { v -> set { it.copy(libraryLayout = v) } }
                    }
                    // Covers to hide in the library, by kind. A hidden one shows its letter or the book's name.
                    if (Brand.app == ObsiApp.Read) {
                        Label("Hide covers")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Covers.KINDS.forEach { (id, label) ->
                                FilterChip(
                                    selected = Covers.picked(s.hideCovers, id),
                                    onClick = { set { it.copy(hideCovers = Covers.toggle(it.hideCovers, id)) } },
                                    label = { Text(label) },
                                )
                            }
                        }
                        Text(
                            "A hidden cover shows a letter or the book's name instead, and is not downloaded.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (clips) {
                        Label("Pull to refresh")
                        Choices(PixelChars, s.pixelChar) { v -> set { it.copy(pixelChar = v) } }
                    }
                    Label("Motion")
                    Choices(listOf("calm" to "Calm", "lively" to "Lively", "playful" to "Playful"), s.motion) { v -> set { it.copy(motion = v) } }
                    SliderRow("Corner roundness", s.roundness, 0.4f..1.6f, "%.1fx".format(s.roundness)) { v -> set { it.copy(roundness = v) } }
                }
            } }

            // ---------- reading ----------
            if (show("reading", SettingsKeys.reading)) item { Group("Reading") {
                Label("Font")
                Choices(
                    listOf("serif" to "Serif", "sans" to "Sans", "system" to "System") + (if (s.customFontPath.isNotBlank()) listOf("custom" to s.customFontName.ifBlank { "Mine" }) else emptyList()),
                    s.readerFont,
                ) { v -> set { it.copy(readerFont = v) } }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    FilledTonalButton(onClick = { fontPicker.launch(arrayOf("font/ttf", "font/otf", "application/x-font-ttf", "application/octet-stream", "*/*")) }, shapes = ButtonDefaults.shapes()) {
                        Text(if (s.customFontPath.isBlank()) "Use my own font" else "Change my font")
                    }
                    if (s.customFontPath.isNotBlank()) TextButton(onClick = {
                        set { it.copy(customFontPath = "", customFontName = "", uiFontCustom = false, readerFont = if (it.readerFont == "custom") "serif" else it.readerFont) }
                    }) { Text("Remove") }
                }
                if (s.customFontPath.isNotBlank()) {
                    SwitchRow("Use it everywhere", "Titles and menus too, not only the " + (if (isTube) "transcript." else "article."), s.uiFontCustom) { v -> set { it.copy(uiFontCustom = v) } }
                }
                SliderRow("Text size", s.readerFontSize, 14f..30f, "${s.readerFontSize.toInt()} sp") { v -> set { it.copy(readerFontSize = v) } }
                SliderRow("Line height", s.lineHeight, 1.2f..2.2f, "%.2f".format(s.lineHeight)) { v -> set { it.copy(lineHeight = v) } }
                SliderRow("Reading width", s.maxWidth, 24f..60f, "${s.maxWidth.toInt()}") { v -> set { it.copy(maxWidth = v) } }
                // What new pages open with. One page's own choice, from its ⋮ menu, is kept for that page.
                if (Brand.app == ObsiApp.Read) SwitchRow(
                    "Pictures in articles",
                    if (s.showPictures) "On: pages open with their pictures. Turn them off for one page from its ⋮ menu."
                    else "Off: pages open without pictures and none are downloaded. Turn them on for one page from its ⋮ menu.",
                    s.showPictures,
                ) { v -> set { it.copy(showPictures = v) } }
                if (isTube) {
                Label("Line length")
                Choices(listOf("0" to "Short", "1" to "Medium", "2" to "Long"), s.lineLength.toString()) { v -> set { it.copy(lineLength = v.toInt()) } }
                SwitchRow("Show the video", "Off means listen only. You can switch it on in the reader.", s.pinPlayer) { v -> set { it.copy(pinPlayer = v) } }
                SwitchRow("Mark the current line", "A red bar follows the spoken line.", s.highlightActiveLine) { v -> set { it.copy(highlightActiveLine = v) } }
                SwitchRow("Follow along", "Scroll the transcript as the video plays.", s.autoScroll) { v -> set { it.copy(autoScroll = v) } }
                SwitchRow("Tap a word to play from it", "Off: hold a word, then tap Play here.", s.tapWordToPlay) { v -> set { it.copy(tapWordToPlay = v) } }
                SwitchRow("Show timestamps", null, s.showTimestamps) { v -> set { it.copy(showTimestamps = v) } }
                SwitchRow("Show speaker changes", if (s.showSpeakers) "On: a new voice starts a new paragraph. Hold its mark to name it." else "Off: the text runs on.", s.showSpeakers) { v -> set { it.copy(showSpeakers = v) } }
                SwitchRow("Pictures in word lookup", if (s.lookupPictures) "On: Wikipedia's picture shows when you look up a word." else "Off: look up shows words only.", s.lookupPictures) { v -> set { it.copy(lookupPictures = v) } }
                SwitchRow("Pause while looking up", if (s.lookupPauses) "On: what is playing pauses while you look up a word, and goes on after." else "Off: it keeps playing.", s.lookupPauses) { v -> set { it.copy(lookupPauses = v) } }
                }
            } }

            // ---------- highlights ----------
            if (show("highlights", SettingsKeys.highlights)) item { Group("Highlights") {
                SwitchRow("Highlighter", "Hold a line, drag to take more.", s.highlighterEnabled) { v -> set { it.copy(highlighterEnabled = v) } }
                SwitchRow("Write a note right away", "A new highlight opens its note with the keyboard up. Tap the keyboard's mic to say why.", s.noteAfterHighlight) { v -> set { it.copy(noteAfterHighlight = v) } }
                SwitchRow(
                    "Highlights replace the content",
                    "When on, the note body is your highlights. When off, it is the " + (if (isTube) "transcript." else "article."),
                    s.highlightBehavior == "replace-content",
                ) { v -> set { it.copy(highlightBehavior = if (v) "replace-content" else "keep-content") } }
                Label("Holding a word selects")
                Choices(listOf("word" to "Word", "sentence" to "Sentence", "paragraph" to "Paragraph"), s.holdSelects) { v -> set { it.copy(holdSelects = v) } }
                Text(
                    "Drag the two handles to take exactly the text you want. The toolbar also has Sentence and Paragraph buttons.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Label("In the note")
                Choices(listOf("obsidian" to "Obsidian highlight", "plain" to "Plain text"), s.highlightSyntax) { v -> set { it.copy(highlightSyntax = v) } }
                Text(
                    "Each colour is a coloured circle right after the opening ==. Yellow, red, green, blue, purple and orange.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Label("Layout of each highlight")
                Choices(HighlightLayouts, s.highlightFormat) { v -> set { it.copy(highlightFormat = v) } }
                // Clips reads a quote by its words, place and link: a layout without one of them is flagged.
                val layoutProblem = NoteKit.layoutProblem(s.highlightFormat)
                OutlinedTextField(
                    value = s.highlightFormat,
                    onValueChange = { v -> set { it.copy(highlightFormat = v) } },
                    modifier = Modifier.fillMaxWidth(),
                    isError = layoutProblem != null,
                    supportingText = { Text(layoutProblem ?: if (Brand.app.timed) "Use {text}, {time} and {link}" else "Use {text} and {link}, and {time} if you like") },
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                )
                if (layoutProblem != null) {
                    TextButton(onClick = { set { it.copy(highlightFormat = NoteKit.defaultLayout()) } }) { Text("Reset layout") }
                }
            } }

            if (show("weekly", "weekly note week periodic notes calendar journals templater template summary obsidian")) item { Group("Weekly note") { WeeklyPanel() } }
            if (show("export", "export save share file markdown csv spreadsheet json html opml highlights library feeds print")) item { ExportGroup() }
            if (show("sync", SettingsKeys.sync)) item { Group("Shared settings") { SyncPanel(s, ::set) } }
            if (show("backup", SettingsKeys.backup)) item { BackupPanel() }
            if (show("ai", SettingsKeys.ai)) item { AiPanel() }
            if (show("ai", SettingsKeys.ai)) item { AnalysesSettingsRow() }
            if (show("updates", SettingsKeys.updates)) item { UpdateGroup(s, ::set) }

            // ---------- obsidian ----------
            if (show("obsidian", SettingsKeys.obsidian)) item { Column {
                val scheme = MaterialTheme.colorScheme
                val menuShape = RoundedCornerShape(20.dp)

                // ----- Templates. Used most, so they come first. -----
                var templatesMore by remember { mutableStateOf(false) }
                var addTemplate by remember { mutableStateOf(false) }
                fun fromVault() {
                    val vault = s.linkedVault(s.vault) ?: s.vaultFolders.keys.firstOrNull()
                    if (vault == null) templateFile.launch(arrayOf("text/markdown", "text/plain", "*/*"))
                    else scope.launch {
                        val folder = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            s.vaultFolders[vault]?.let { VaultScanner.config(ctx, android.net.Uri.parse(it), "templates.json") }
                        }?.let(VaultTemplate::folder).orEmpty()
                        pickTemplate = vault to folder
                    }
                }
                fun blankTemplate() {
                    val id = UUID.randomUUID().toString().take(12)
                    set { it.copy(templates = it.templates + ClipTemplate(id = id, name = "New template", path = ObsiFolder.of(it), properties = listOf(
                        TemplateProperty(UUID.randomUUID().toString(), "title", "{{title}}"),
                        TemplateProperty(UUID.randomUUID().toString(), "source", "{{url}}"),
                    )), selectedTemplateId = it.selectedTemplateId.ifBlank { id }) }
                    onEditTemplate(id)
                }
                if (clips) Section("Templates", action = {
                    Box {
                        IconButton(onClick = { templatesMore = true }) { Icon(Icons.Rounded.MoreVert, "More template choices", tint = scheme.onSurfaceVariant) }
                        DrawerMenu(templatesMore, { templatesMore = false }, shape = menuShape, containerColor = scheme.surfaceContainerHigh) {
                            MenuItem(
                                text = { Text("Import a clipper file") }, leadingIcon = { Icon(Icons.Rounded.FileDownload, null) },
                                onClick = { templatesMore = false; importer.launch(arrayOf("application/json", "text/plain", "*/*")) },
                            )
                            MenuItem(
                                text = { Text("Export all") }, leadingIcon = { Icon(Icons.Rounded.FileUpload, null) },
                                onClick = { templatesMore = false; exporter.launch("obsidian-web-clipper-settings.json") },
                            )
                            MenuItem(
                                text = { Text("Reset to the bundled set") }, leadingIcon = { Icon(Icons.Rounded.Restore, null) },
                                onClick = {
                                    templatesMore = false
                                    runCatching {
                                        val text = ctx.assets.open("default_clipper_settings.json").bufferedReader().use { it.readText() }
                                        set { BundledTemplates.apply(text, it.copy(templates = emptyList())) }
                                    }.onSuccess { say("Templates reset to the bundled ones.") }
                                },
                            )
                        }
                    }
                }) {
                    s.templates.forEach { t ->
                        ListRow(
                            t.name,
                            listOf(t.path.ifBlank { "Vault root" }, "${t.properties.size} properties").joinToString(" · "),
                            icon = Icons.Rounded.Description,
                            onClick = { onEditTemplate(t.id) },
                        ) {
                            if (t.id == s.selectedTemplateId) Text("Default", Modifier.padding(end = 4.dp), style = MaterialTheme.typography.labelMedium, color = scheme.primary)
                            Icon(Icons.Rounded.ChevronRight, null, tint = scheme.onSurfaceVariant)
                        }
                    }
                    Box {
                        AddRow("Add a template") { addTemplate = true }
                        DrawerMenu(addTemplate, { addTemplate = false }, shape = menuShape, containerColor = scheme.surfaceContainerHigh) {
                            MenuItem(
                                text = { Text("From my vault") }, leadingIcon = { Icon(Icons.Rounded.Description, null) },
                                onClick = { addTemplate = false; fromVault() },
                            )
                            MenuItem(
                                text = { Text("Blank") }, leadingIcon = { Icon(Icons.Rounded.Add, null) },
                                onClick = { addTemplate = false; blankTemplate() },
                            )
                        }
                    }
                }
                pickTemplate?.let { (vault, folder) ->
                    OmniSheet(
                        vault = vault, title = "Choose a template", kinds = setOf(OmniKind.Note), within = folder,
                        onPick = { item ->
                            pickTemplate = null
                            app.vaults.index(vault)?.notes?.firstOrNull { it.path == item.value }?.let { useVaultTemplate(it.uri, it.path, vault) }
                        },
                        onDismiss = { pickTemplate = null },
                    )
                }

                // ----- Vaults -----
                val indexes by app.vaults.indexes.collectAsState()
                val busy by app.vaults.busy.collectAsState()
                val problems by app.vaults.errors.collectAsState()
                var vaultMenu by remember { mutableStateOf<String?>(null) }
                var addVault by remember { mutableStateOf(false) }
                var nameOnly by remember { mutableStateOf(false) }
                SameSetupCard(
                    needed = s.vaultFolders.isEmpty(),
                    onApply = { setup, folder ->
                        set { st -> NoteKeeper.firstLink(st, SharedSetup.apply(st, setup, folder)) }
                        app.vaults.refresh(setup.vault, force = true)
                        NoteKeeper.vaultPicked()
                    },
                    modifier = Modifier.padding(bottom = 12.dp),
                )
                // The phone can take the app's right to a folder away (a restore, cleared data, a moved folder).
                // Checked again each time the page shows and after a folder is picked.
                val lostVaults = remember(s.vaultFolders, resumed) { s.vaultFolders.filterValues { VaultNotes.lost(ctx, it) }.keys }
                val waitingNotes by NoteKeeper.waiting.collectAsState()
                val missingNotes by NoteKeeper.missing.collectAsState()
                val unclipped by NoteKeeper.offer.collectAsState()
                Section("Vaults", footer = if (clips) "${Brand.name} reads your notes, folders and tags so you can pick them when you save. It writes only when you save a clip." else "${Brand.name} writes your time into this vault, as Storage says.") {
                    // Notes not written yet, in one quiet line: "3 notes waiting: vault access lost".
                    NoteKeeper.summary(waitingNotes)?.let { line ->
                        val pick = NoteKeeper.needsVault(waitingNotes)
                        ListRow(line, icon = Icons.Rounded.Sync, subtitleColor = scheme.onSurfaceVariant) {
                            if (pick) TextButton(onClick = { pickFor = s.linkedVault(s.vault); folderPicker.launch(null) }) { Text("Pick again") }
                            TextButton(onClick = { NoteKeeper.retryNow() }) { Text("Try again") }
                        }
                    }
                    if (missingNotes.isNotEmpty()) {
                        val n = missingNotes.size
                        ListRow(if (n == 1) "Note not found. Save again?" else "$n notes not found. Save again?", icon = Icons.Rounded.Description) {
                            TextButton(onClick = { NoteKeeper.dismissMissing() }) { Text("Not now") }
                            TextButton(onClick = { NoteKeeper.saveMissingAgain() }) { Text("Save") }
                        }
                    }
                    if (clips && unclipped > 0 && s.vaultFolders.isNotEmpty()) {
                        ListRow("Save $unclipped item${if (unclipped == 1) "" else "s"} with highlights but no note", icon = Icons.Rounded.Add) {
                            TextButton(onClick = { NoteKeeper.dismissOffer() }) { Text("Not now") }
                            TextButton(onClick = { NoteKeeper.saveUnclipped() }) { Text("Save") }
                        }
                    }
                    s.linkedVault(s.vault)?.takeIf { it in lostVaults }?.let { lostName ->
                        ListRow(
                            "Vault access lost", "Pick the folder again",
                            icon = Icons.Rounded.Folder, titleColor = scheme.error,
                            onClick = { pickFor = lostName; folderPicker.launch(null) },
                        )
                    }
                    s.vaults.forEach { v ->
                        val linked = s.vaultFolders.containsKey(v)
                        // a name with no folder of its own uses the only folder there is
                        val key = if (linked) v else s.linkedVault(v)
                        val idx = key?.let { indexes[it] }
                        val problem = key?.let { problems[it] }
                        val reading = key?.let { busy[it] }
                        val chosen = v == s.vault
                        ListRow(
                            v,
                            when {
                                reading != null -> "Reading your notes… $reading so far"
                                key != null && key in lostVaults -> "Access lost. Choose its folder again."
                                problem != null -> problem
                                idx != null -> "${idx.notes.size} notes, ${idx.tags.size} tags, ${idx.folders.size} folders"
                                key != null -> "Not read yet"
                                else -> "No folder yet"
                            },
                            icon = if (chosen) Icons.Rounded.RadioButtonChecked else Icons.Rounded.RadioButtonUnchecked,
                            titleColor = if (chosen) scheme.primary else Color.Unspecified,
                            subtitleColor = if ((problem != null || key in lostVaults) && reading == null) scheme.error else Color.Unspecified,
                            onClick = { set { it.copy(vault = v) } },
                        ) {
                            Box {
                                IconButton(onClick = { vaultMenu = v }) { Icon(Icons.Rounded.MoreVert, "Choices for $v", tint = scheme.onSurfaceVariant) }
                                DrawerMenu(vaultMenu == v, { vaultMenu = null }, shape = menuShape, containerColor = scheme.surfaceContainerHigh) {
                                    if (key != null) MenuItem(
                                        text = { Text(if (reading != null) "Start again" else "Reindex") }, leadingIcon = { Icon(Icons.Rounded.Refresh, null) },
                                        onClick = { vaultMenu = null; app.vaults.refresh(key, force = true) },
                                    )
                                    MenuItem(
                                        text = { Text(if (linked) "Choose its folder again" else "Choose its folder") }, leadingIcon = { Icon(Icons.Rounded.Folder, null) },
                                        onClick = { vaultMenu = null; pickFor = v; folderPicker.launch(null) },
                                    )
                                    MenuItem(
                                        text = { Text("Remove") }, leadingIcon = { Icon(Icons.Rounded.Delete, null) },
                                        onClick = {
                                            vaultMenu = null
                                            app.vaults.forget(v)
                                            set { st -> st.copy(
                                                vaults = st.vaults - v,
                                                vaultFolders = st.vaultFolders - v,
                                                vault = if (st.vault == v) st.vaults.firstOrNull { it != v }.orEmpty() else st.vault,
                                            ) }
                                        },
                                    )
                                }
                            }
                        }
                    }
                    Box {
                        AddRow("Add a vault") { addVault = true }
                        DrawerMenu(addVault, { addVault = false }, shape = menuShape, containerColor = scheme.surfaceContainerHigh) {
                            MenuItem(
                                text = { Text("Choose its folder") }, leadingIcon = { Icon(Icons.Rounded.Folder, null) },
                                onClick = { addVault = false; pickFor = null; folderPicker.launch(null) },
                            )
                            MenuItem(
                                text = { Text("Name only") }, leadingIcon = { Icon(Icons.Rounded.Edit, null) },
                                onClick = { addVault = false; nameOnly = true },
                            )
                        }
                    }
                }
                if (nameOnly) TextDialog(
                    "Add a vault by name", "",
                    onDone = { raw ->
                        val n = raw.trim()
                        if (n.isNotEmpty()) set { it.copy(vaults = (it.vaults + n).distinct(), vault = it.vault.ifBlank { n }) }
                    },
                    onDismiss = { nameOnly = false },
                    help = "Type the name Obsidian shows for it.",
                )

                // Git: GitSync has its own page now, Settings › Sync.

                // ----- Clip -----
                var clipMenu by remember { mutableStateOf(false) }
                val clipChoices = listOf("addToObsidian" to "Open Obsidian", "saveFile" to "Save a file", "copyToClipboard" to "Copy it", "share" to "Share it")
                if (clips) Section("Saving a clip") {
                    Box {
                        ListRow(
                            "When I tap Clip", clipChoices.firstOrNull { it.first == s.saveBehavior }?.second ?: "Open Obsidian",
                            onClick = { clipMenu = true },
                        )
                        DrawerMenu(clipMenu, { clipMenu = false }, shape = menuShape, containerColor = scheme.surfaceContainerHigh) {
                            clipChoices.forEach { (k, label) ->
                                MenuItem(
                                    text = { Text(label) },
                                    selected = s.saveBehavior == k,
                                    onClick = { clipMenu = false; set { it.copy(saveBehavior = k) } },
                                )
                            }
                        }
                    }
    ListRow(
                        "Keep clipped notes up to date", "New highlights and notes go into the note a few seconds later.",
                        onClick = { set { it.copy(keepNotesUpdated = !it.keepNotesUpdated) } },
                    ) { Switch(checked = s.keepNotesUpdated, onCheckedChange = { v -> set { it.copy(keepNotesUpdated = v) } }) }
    ListRow(
                        "Save by itself", "Your first highlight makes the note. New highlights go into it after.",
                        onClick = { set { it.copy(autoClip = !it.autoClip, autoClipTouched = true) } },
                    ) { Switch(checked = s.autoClip, onCheckedChange = { v -> set { it.copy(autoClip = v, autoClipTouched = true) } }) }
                    var ctxMenu by remember { mutableStateOf(false) }
                    val ctxChoices = listOf("box" to "In a box", "text" to "As a line", "off" to "Leave it out")
                    Box {
                        ListRow(
                            "Highlight context", ctxChoices.firstOrNull { it.first == s.contextInNote }?.second ?: "In a box",
                            onClick = { ctxMenu = true },
                        )
                        DrawerMenu(ctxMenu, { ctxMenu = false }, shape = menuShape, containerColor = scheme.surfaceContainerHigh) {
                            ctxChoices.forEach { (k, label) ->
                                MenuItem(
                                    text = { Text(label) },
                                    selected = s.contextInNote == k,
                                    onClick = { ctxMenu = false; set { it.copy(contextInNote = k) } },
                                )
                            }
                        }
                    }
                    ListRow(
                        "Fill the sheet from my note", "When the ${Brand.noun} is already in your vault, start from what that note has.",
                        onClick = { set { it.copy(prefillExisting = !it.prefillExisting) } },
                    ) { Switch(checked = s.prefillExisting, onCheckedChange = { v -> set { it.copy(prefillExisting = v) } }) }
                }

                // ----- Links in your notes: a youtube.com link opens ObsiTube on this phone, once Android allows it. -----
                if (isYouTube) Section("Links in your notes", footer = OPEN_LINKS_HELP) { OpenLinksRow() }

                // ----- Every clip -----
                var addTag by remember { mutableStateOf(false) }
                var addProp by remember { mutableStateOf(false) }
                if (clips) Section("Added to every clip", footer = "These go on every clip, whatever the template says. You can still remove one while you save.") {
                    if (s.autoTags.isNotEmpty()) FlowRow(
                        Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        s.autoTags.forEach { t ->
                            androidx.compose.material3.InputChip(
                                selected = false, onClick = { set { it.copy(autoTags = it.autoTags - t) } },
                                label = { Text("#$t") },
                                trailingIcon = { Icon(Icons.Rounded.Close, "Remove $t", Modifier.size(16.dp)) },
                            )
                        }
                    }
                    s.autoProps.forEach { p ->
                        ListRow(p.name, p.value.ifBlank { "(empty)" }, mono = true) {
                            IconButton(onClick = { set { it.copy(autoProps = it.autoProps - p) } }) {
                                Icon(Icons.Rounded.Close, "Remove ${p.name}", tint = scheme.onSurfaceVariant)
                            }
                        }
                    }
                    AddRow("Add a tag") { addTag = true }
                    AddRow("Add a property") { addProp = true }
                }
                if (addTag) TextDialog(
                    "Add a tag", "",
                    onDone = { raw ->
                        val t = raw.trim().removePrefix("#").replace(' ', '-')
                        if (t.isNotEmpty()) set { it.copy(autoTags = (it.autoTags + t).distinct()) }
                    },
                    onDismiss = { addTag = false },
                )
                if (addProp) PropertyDialog(
                    vault = s.linkedVault(s.vault) ?: s.vaultFolders.keys.firstOrNull(),
                    onDone = { n, value ->
                        if (n.isNotEmpty() && !n.equals("tags", true)) set {
                            it.copy(autoProps = it.autoProps.filterNot { x -> x.name.equals(n, true) } + TemplateProperty("auto:$n", n, value, if (value.contains("{{date")) "date" else ""))
                        }
                    },
                    onDismiss = { addProp = false },
                )

                // ----- Note names -----
                var editSubject by remember { mutableStateOf(false) }
                if (clips) Section("Note names") {
                    ListRow(
                        "Name by date, subject and description", "Like 2026-10-28_clipping_how-to-slow-time_v1",
                        onClick = { set { it.copy(nameSchema = !it.nameSchema) } },
                    ) { Switch(checked = s.nameSchema, onCheckedChange = { v -> set { it.copy(nameSchema = v) } }) }
                    if (s.nameSchema) ListRow("Default subject", s.nameSubject.ifBlank { "None" }, onClick = { editSubject = true })
                }
                if (editSubject) TextDialog("Default subject", s.nameSubject, { v -> set { it.copy(nameSubject = v.trim()) } }, { editSubject = false })

                // ----- Quick note: a line in today's daily note, from any Obsi app -----
                var editQuickHeading by remember { mutableStateOf(false) }
                val quickWaiting = remember { QuickNote.waiting(ctx).size }
                Section(
                    "Quick note",
                    footer = (if (Brand.app == ObsiApp.Time) "Long-press the app icon, or add the Quick note widget," else "Long-press the app icon, or use the ⋮ menu while reading,") +
                        " to add a line to today's daily note." +
                        if (quickWaiting > 0) " $quickWaiting kept on the phone, waiting for the vault." else "",
                ) {
                    ListRow(
                        "Add a quick note", "Opens a small box. Save adds it to today's daily note.",
                        icon = Icons.Rounded.EditNote, onClick = { QuickNote.open(ctx) },
                    )
                    ListRow(
                        "Heading", "Notes go at the end of this section. Empty puts them at the end of the note.",
                        value = QuickNoteText.headingOf(s.quickNoteHeading).first.ifEmpty { "End of note" },
                        onClick = { editQuickHeading = true },
                    )
                    ListRow(
                        "Add the time", "Each note starts with the time, like 14:05.",
                        onClick = { set { it.copy(quickNoteTime = !it.quickNoteTime) } },
                        trailing = { Switch(checked = s.quickNoteTime, onCheckedChange = { v -> set { it.copy(quickNoteTime = v) } }) },
                    )
                }
                if (editQuickHeading) TextDialog(
                    "Heading", s.quickNoteHeading,
                    { v -> set { it.copy(quickNoteHeading = v.trim()) } },
                    { editQuickHeading = false },
                    help = "Like Notes or ## Ideas. A heading the note does not have yet is added at the end.",
                )

                // ----- The one folder for all Obsi apps -----
                var editRoot by remember { mutableStateOf(false) }
                Section("Folder") {
                    ListRow(
                        "Obsi folder",
                        "All Obsi apps save in " + ObsiFolder.root(s) + ". This app uses " + ObsiFolder.of(s) + ".",
                        onClick = { editRoot = true },
                    )
                }
                if (editRoot) TextDialog(
                    "Obsi folder", ObsiFolder.root(s),
                    { v -> set { it.copy(obsiFolder = v.trim().trim('/').ifBlank { ObsiFolder.DEFAULT }) } },
                    { editRoot = false },
                    help = "Set it the same in each Obsi app. New notes go there.",
                )
            } }

            // ---------- review ----------
            if (show("review", SettingsKeys.review)) item { Group("Review") {
                // Notifications turned down: the reminder could never show, so it turns off and says why.
                val notif = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                    if (!granted) {
                        set { it.copy(reviewReminder = false) }
                        android.widget.Toast.makeText(ctx, "Notifications are off for this app", android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
                // The Review widget shows today's cards, so it redraws when the limits change.
                fun setReview(change: (AppSettings) -> AppSettings) {
                    set(change)
                    runCatching { ReviewWidget.soon(ctx) }
                }
                SwitchRow("Daily reminder", "A notification when cards are ready to review.", s.reviewReminder) { v ->
                    set { it.copy(reviewReminder = v) }
                    if (v && android.os.Build.VERSION.SDK_INT >= 33) notif.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                }
                Label("Time")
                Choices(
                    listOf("8" to "8 am", "9" to "9 am", "12" to "Noon", "18" to "6 pm", "20" to "8 pm"),
                    s.reviewHour.toString(),
                ) { v -> set { it.copy(reviewHour = v.toInt()) } }
                Label("New highlights a day")
                Choices(
                    listOf("5" to "5", "10" to "10", "20" to "20", "50" to "50"),
                    s.reviewNewPerDay.toString(),
                ) { v -> setReview { it.copy(reviewNewPerDay = v.toInt()) } }
                Label("Reviews a day")
                Choices(
                    listOf("50" to "50", "100" to "100", "200" to "200", "0" to "No limit"),
                    s.reviewMaxPerDay.toString(),
                ) { v -> setReview { it.copy(reviewMaxPerDay = v.toInt()) } }
                SwitchRow("Hide a key word", "Each highlight shows with one word blanked out. Think of it, then tap Show answer.", s.reviewRecall) { v -> setReview { it.copy(reviewRecall = v) } }
            } }

            // ---------- playback ----------
            if (isTube && show("playback", SettingsKeys.playback)) item { Group("Playback and captions") {
                SwitchRow("Start playing when I open a video", null, s.autoPlay) { v -> set { it.copy(autoPlay = v) } }
                SwitchRow("Keep playing in the background","Audio continues with the screen off, with a notification.", s.backgroundPlay) { v -> set { it.copy(backgroundPlay = v) } }
                SwitchRow("Keep the screen on", "Only while a ${Brand.noun} is playing.", s.keepScreenOn) { v -> set { it.copy(keepScreenOn = v) } }
                SwitchRow("Pause while I type a note", "Playback waits while you write a note on a highlight, then carries on.", s.pauseWhileNoting) { v -> set { it.copy(pauseWhileNoting = v) } }
                SwitchRow("Pause when muted", "Turn the volume to zero and it pauses. Turn it up and it plays again.", s.pauseOnMute) { v -> set { it.copy(pauseOnMute = v) } }
                SwitchRow("Skip sponsors", "Jumps over paid ads, self-promos and subscribe reminders that viewers marked, with Undo. Uses SponsorBlock.", s.skipSponsors) { v -> set { it.copy(skipSponsors = v) } }
                if (isYouTube) {
                    Label("Find full videos in the background")
                    Choices(listOf("on" to "On", "wifi" to "Wi-Fi only", "off" to "Off"), s.findFullVideos) { v -> set { it.copy(findFullVideos = v) } }
                    Text(
                        "For compilations and clips, finds the longer video each part was cut from; Off looks only when you tap Find full video.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                OutlinedTextField(
                    value = s.captionLang,
                    onValueChange = { v -> set { it.copy(captionLang = v.trim()) } },
                    label = { Text("Caption language code") },
                    placeholder = { Text("Blank uses your phone language") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            } }

            // ---------- notifications ----------
            if (show("notices", SettingsKeys.notices)) item { Group("Notifications") {
                val wording = Wording.of(s.noticeWording)
                Label("Wording")
                Choices(Wording.CHOICES, wording.key) { v -> set { it.copy(noticeWording = v) } }
                // One real example, so the choice is clear before a notice ever comes.
                val example = if (wording == Wording.PLAIN) ReviewText.title(12)
                    else VariedWords.fill(NoticePools.review[8], ReviewText.vars(12, 9)).title
                Text(
                    (if (wording == Wording.PLAIN) "Reminders say the same thing the same way each time. " else "Reminders say things a new way each time, so they catch your eye. ") +
                        "Every Obsi app follows this. For example: " + example,
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ListRow(
                    "Phone settings", "Sound, and which kinds of notice show.",
                    onClick = {
                        runCatching {
                            ctx.startActivity(
                                android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                    .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, ctx.packageName)
                                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                        }
                    },
                )
            } }

            // ---------- permissions ----------
            if (show("permissions", "permissions permission notifications background battery install updates overlay lock screen allow remind reminder ask")) item { Section("Permissions", footer = "Only what a feature you use needs is asked for, at most once a week.") {
                PermissionList()
                ListRow("Remind me", onClick = { set { it.copy(askPermissions = !it.askPermissions) } }) {
                    androidx.compose.material3.Switch(checked = s.askPermissions, onCheckedChange = { v -> set { it.copy(askPermissions = v) } })
                }
            } }

            // ---------- lock screen ----------
            if (isTube && show("lock", SettingsKeys.lock)) item { Group("Lock screen") {
                val lockCtx = androidx.compose.ui.platform.LocalContext.current
                SwitchRow("Player on the lock screen", "Shows when the screen turns off while audio plays.", s.lockScreen) { v -> set { it.copy(lockScreen = v) } }
                var canDraw by remember { mutableStateOf(android.provider.Settings.canDrawOverlays(lockCtx)) }
                val owner = remember {
                    var c: android.content.Context = lockCtx
                    while (c is android.content.ContextWrapper && c !is androidx.lifecycle.LifecycleOwner) c = c.baseContext
                    c as? androidx.lifecycle.LifecycleOwner
                }
                androidx.compose.runtime.DisposableEffect(owner) {
                    val o = androidx.lifecycle.LifecycleEventObserver { _, e ->
                        if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) canDraw = android.provider.Settings.canDrawOverlays(lockCtx)
                    }
                    owner?.lifecycle?.addObserver(o)
                    onDispose { owner?.lifecycle?.removeObserver(o) }
                }
                if (canDraw) {
                    Text("Display over other apps: allowed.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    Text(
                        "Android needs one more switch. Let ObsiTube display over other apps. Without it, the lock screen may not show up by itself.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FilledTonalButton(onClick = {
                        lockCtx.startActivity(
                            android.content.Intent(
                                android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                android.net.Uri.parse("package:" + lockCtx.packageName),
                            ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }, shapes = ButtonDefaults.shapes()) { Text("Allow display over other apps") }
                }
                Label("Layout")
                Choices(listOf("page" to "Page", "cover" to "Cover and page", "minimal" to "Minimal"), s.lockStyle) { v -> set { it.copy(lockStyle = v) } }
                Text(
                    "Page puts the transcript first, so you can read and highlight. Minimal shows only what is playing.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Label("Background")
                Choices(listOf("black" to "Black", "art" to "Blurred cover", "accent" to "Theme colour"), s.lockBackground) { v -> set { it.copy(lockBackground = v) } }
                Label("Accent")
                Choices(listOf("theme" to "Theme colour", "white" to "White"), s.lockAccent) { v -> set { it.copy(lockAccent = v) } }
                Label("Text size  ${s.lockTextSize.toInt()}")
                androidx.compose.material3.Slider(
                    value = s.lockTextSize, onValueChange = { v -> set { it.copy(lockTextSize = v.toInt().toFloat()) } },
                    valueRange = 14f..34f,
                )
                SwitchRow("Clock", null, s.lockClock) { v -> set { it.copy(lockClock = v) } }
                if (s.lockClock) Choices(listOf("small" to "Small clock", "large" to "Large clock and date"), s.lockClockSize) { v -> set { it.copy(lockClockSize = v) } }
                SwitchRow("Video title", null, s.lockTitle) { v -> set { it.copy(lockTitle = v) } }
                SwitchRow("Seek bar", null, s.lockSeekBar) { v -> set { it.copy(lockSeekBar = v) } }
                SwitchRow("Highlight button", "Marks the sentence you are hearing. You can also select words and highlight them.", s.lockHighlight) { v -> set { it.copy(lockHighlight = v) } }
                SwitchRow("Follow along", "The text scrolls with the audio. Scroll away and a Sync button appears.", s.lockFollow) { v -> set { it.copy(lockFollow = v) } }
                SwitchRow("Start with the controls hidden", "Drag the bar above the controls to show or hide them.", s.lockHideControls) { v -> set { it.copy(lockHideControls = v) } }
                SwitchRow("Keep the screen on", "While the lock screen player is showing. Uses more battery.", s.lockKeepOn) { v -> set { it.copy(lockKeepOn = v) } }
                FilledTonalButton(onClick = { (lockCtx.applicationContext as ObsiHost).previewLockScreen(lockCtx) }, shapes = ButtonDefaults.shapes()) { Text("Preview now") }
            } }

            // ---------- advanced ----------
            if (isYouTube && show("advanced", SettingsKeys.advanced)) item { Group("Advanced") {
                Text(
                    "ObsiTube reads captions the way YouTube's own phone apps do. If captions ever stop loading, a newer client version below usually fixes it.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = s.androidClientVersion, onValueChange = { v -> set { it.copy(androidClientVersion = v.trim()) } },
                    label = { Text("Android client version") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = s.iosClientVersion, onValueChange = { v -> set { it.copy(iosClientVersion = v.trim()) } },
                    label = { Text("iOS client version") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
            } }
        }
        StatusBarScrim()
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp))
    }
    }
}

/** A row in the Settings menu. An app passes its own as [SettingsScreen]'s appPages; they open the app's own screen. */
/** What finds Settings › Private in the search box. */
private const val NFC_WORDS = "nfc tag tags sticker stickers card key fob tap near field shortcut automate automation routine recipe"
private const val PRIVATE_WORDS = "private privacy hide hidden secret lock pin password fingerprint face biometric whole app"

/** One row of the Settings menu. [value] is how it is set now, shown at the right ("Signed in", "3 courses"). */
class SettingsEntry(val id: String, val title: String, val hint: String, val icon: androidx.compose.ui.graphics.vector.ImageVector, val value: String? = null, val words: String = "")

/** Every setting name in each section, so the search box can find a section by what is inside it. */
private object SettingsKeys {
    const val vocabulary = "vocabulary words word dictionary look up lookup meaning define definition learn learning known practise practice"
    const val look = "look app icon logo purple amethyst ruby sapphire emerald amber classic theme palette palettes make colour color appearance auto light dusk dark oled accent home tabs add library layout list grid compact covers cover hide private books files wikipedia thumbnails pull refresh pixel ghost heart star invader motion calm lively playful corner roundness timer obsitime pill tracking"
    const val reading = "reading font serif sans system custom own text size line height width length short medium long pin player mark current line follow along scroll timestamps speaker speakers voice dialogue who picture pictures image images photo look up lookup dictionary articles web pages wikipedia data"
    const val highlights = "highlights highlight highlighter always show replace content holding word selects sentence paragraph in the note obsidian plain text syntax layout each quote callout bullet inline"
    const val updates = "updates update version install installer android shizuku wireless adb pair pairing code port check on its own sources github repo token mirror skip release"
    const val obsidian = "obsidian obsi folder root where when i tap clip open save file copy share vaults vault folder reindex index tags notes search fill prefill existing already saved always every automatic auto properties property templates template new import export presets clipper settings reset quick note idea capture daily heading time"
    const val lock = "lock screen lockscreen player cover minimal words background blurred theme colour black clock date transcript spoken highlight button display over other apps overlay permission"
    const val sync = "shared sync share same settings every all obsi apps one file copy other apps together link"
    const val backup = "backup restore save file new phone export import move automatic daily sync device tablet same library"
    const val ai = "ai what ai did history cost tokens spent analyses analysis ask answers service key model openrouter openai anthropic claude gemini groq mistral deepseek ollama grok transcript meaning find tags which colour color highlight helper coach learn fill fields big idea topics write automatic auto word notes vocab highlight context quote explain"
    const val review = "review round cards limit how many reminder daily notification highlight again remember spaced old quote remind morning evening time"
    const val playback = "playback pause type typing note captions start playing open a video background audio screen off notification keep screen on skip sponsors sponsor ads ad sponsorblock self-promo subscribe reminder full video full videos compilation clip clips original source wi-fi wifi"
    const val advanced = "advanced client version android ios vr youtube innertube"
    const val gitsync = "sync synced syncing git gitsync github push pull merge conflict now notification notifications leave open saving computer desktop repo"
    const val obsiApps = "obsi apps app plugins plugin hours clips reel spaced writing obsitube obsiread obsilearn obsitime switch other install get"
    const val notices = "notifications notification notice notices wording words varied plain same different reminder reminders sound channel"
}

// ---------- sync settings ----------

/** Share settings with the other Obsi apps: on or off, and which apps. */
@Composable
private fun SyncPanel(s: AppSettings, set: ((AppSettings) -> AppSettings) -> Unit) {
    val ctx = LocalContext.current
    val apps = remember { Brand.others.filter { it.installed(ctx) } }
    SwitchRow("Same settings in every Obsi app", "Change a setting here and your other Obsi apps change too.", s.syncSettings) { v -> set { it.copy(syncSettings = v) } }
    if (s.syncSettings) {
        if (apps.isEmpty()) Text("No other Obsi apps on this phone.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp))
        apps.forEach { a ->
            SwitchRow(a.title, null, a.name !in s.syncSkip) { v -> set { it.copy(syncSkip = if (v) it.syncSkip - a.name else (it.syncSkip + a.name).distinct()) } }
        }
        if (apps.isNotEmpty()) FilledTonalButton(
            onClick = { set { it.copy(settingsAt = System.currentTimeMillis()) } },
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        ) { Text("Send these settings to the others now") }
    }
}

// ---------- palette maker ----------

@Composable
private fun PaletteMaker(onDismiss: () -> Unit, onSave: (app.obsi.core.data.CustomPalette) -> Unit) {
    var name by remember { mutableStateOf("") }
    var seed by remember { mutableStateOf(0xFF3DDC97L) }
    var hex by remember { mutableStateOf("3DDC97") }
    var style by remember { mutableStateOf("tonal") }
    val palette = makePalette("preview", name.ifBlank { "Mine" }, Color(seed.toInt()), style)
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Make a palette") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(value = name, onValueChange = { name = it.take(20) }, singleLine = true, label = { Text("Name") }, modifier = Modifier.fillMaxWidth())
                Label("Pick one colour")
                Swatches(
                    colors = listOf(0xFFFF6A47, 0xFFF2A93B, 0xFFFFD84D, 0xFFB9D84A, 0xFF3DDC97, 0xFF4FC3F7, 0xFF8FB3D9, 0xFFE08AC8, 0xFFFF5C93, 0xFFE2554F),
                    selected = seed, allowReset = false,
                    onPick = { c -> seed = c; hex = "%06X".format(c and 0xFFFFFF) },
                )
                OutlinedTextField(
                    value = hex,
                    onValueChange = { v ->
                        hex = v.filter { it.isLetterOrDigit() }.take(6).uppercase()
                        if (hex.length == 6) hex.toLongOrNull(16)?.let { seed = 0xFF000000L or it }
                    },
                    singleLine = true, label = { Text("Or type a hex code") }, modifier = Modifier.fillMaxWidth(),
                )
                Label("Style")
                Choices(PaletteStyles, style) { style = it }
                Label("How it looks")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Modes.forEach { (m, label) ->
                        val bg = backgroundFor(palette, m)
                        val fg = if (m == "light") palette.textLight else palette.textDark
                        val accent = if (m == "light") palette.accentLight else palette.accent
                        Column(
                            Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).background(bg).padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Box(Modifier.size(14.dp).clip(CircleShape).background(accent))
                            Text("Aa", color = fg, fontSize = 18.sp)
                            Text(label, color = fg.copy(alpha = 0.7f), fontSize = 10.sp, maxLines = 1)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(app.obsi.core.data.CustomPalette(UUID.randomUUID().toString().take(8), name.ifBlank { "Mine" }, seed, style))
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

// ---------- updates ----------

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun UpdateGroup(s: app.obsi.core.data.AppSettings, set: ((app.obsi.core.data.AppSettings) -> app.obsi.core.data.AppSettings) -> Unit) {
    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext as ObsiHost
    val up = app.updates
    val state by up.state.collectAsState()
    val scheme = MaterialTheme.colorScheme
    // The notes of the version found, drawn as text in a sheet.
    var notesOf by remember { mutableStateOf<app.obsi.core.update.UpdateState.Available?>(null) }
    // Which update source is being typed: "repo", "token" or "mirror".
    var editing by remember { mutableStateOf<String?>(null) }
    Column {
        Section("Updates", footer = if (!up.canInstall()) "Android must allow ${Brand.name} to install apps. You are asked once, when you tap Install." else null) {
            ListRow("Version", value = up.currentVersion)
            when (val u = state) {
                is app.obsi.core.update.UpdateState.Idle, is app.obsi.core.update.UpdateState.UpToDate -> ListRow(
                    "Check for updates", if (u is app.obsi.core.update.UpdateState.UpToDate) "You have the newest version." else null,
                    onClick = { up.check() },
                )
                is app.obsi.core.update.UpdateState.Checking -> ListRow("Checking…") { androidx.compose.material3.CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp) }
                is app.obsi.core.update.UpdateState.Available -> {
                    ListRow(
                        "Version ${u.info.version} is ready",
                        if (u.skipped) "You skipped it, so it does not pop up. You can still install it." else "See what changed",
                        titleColor = scheme.primary, onClick = { notesOf = u },
                    )
                    if (u.skipped) ListRow("Check again", onClick = { up.check() })
                    else ListRow("Skip this version", onClick = { up.ignore(u.info) })
                }
                is app.obsi.core.update.UpdateState.Downloading -> {
                    val frac = if (u.total > 0) (u.done.toFloat() / u.total).coerceIn(0f, 1f) else 0f
                    ListRow("Downloading ${u.info.version}", value = "${u.done / 1_000_000} of ${if (u.total > 0) "${u.total / 1_000_000}" else "?"} MB")
                    Box(Modifier.fillMaxWidth().groupGap().padding(horizontal = Space.l, vertical = Space.m)) {
                        if (u.total > 0) androidx.compose.material3.LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth())
                        else androidx.compose.material3.LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
                is app.obsi.core.update.UpdateState.Ready -> ListRow(
                    "Version ${u.info.version} is downloaded", "Tap to install", titleColor = scheme.primary, onClick = { up.install(u) },
                ) { RowAction("Install", { up.install(u) }) }
                is app.obsi.core.update.UpdateState.Installing -> {
                    val tap by up.needsTap.collectAsState()
                    if (tap) ListRow("Version ${u.info.version} is ready to install", "Android needs you to approve it.", titleColor = scheme.primary) {
                        RowAction("Install", { up.confirmInstall() })
                    } else ListRow("Installing ${u.info.version}", "Approve the prompt if Android shows one.") {
                        androidx.compose.material3.CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                    }
                }
                is app.obsi.core.update.UpdateState.Failed -> ListRow(u.message, subtitle = null, titleColor = scheme.error) { RowAction("Try again", { up.check() }) }
            }
            val notice by up.notice.collectAsState()
            notice?.let { ListRow(it, titleColor = scheme.error) }
            ListRow("Check on its own", "About twice a day, when you open the app.", onClick = { set { it.copy(autoCheckUpdates = !it.autoCheckUpdates) } }) {
                androidx.compose.material3.Switch(checked = s.autoCheckUpdates, onCheckedChange = { v -> set { it.copy(autoCheckUpdates = v) } })
            }
        }
        // The one action of the page, when there is something to install.
        when (val u = state) {
            is app.obsi.core.update.UpdateState.Available -> {
                PillButton("Install ${u.info.version}", { up.installFlow(u.info) }, Modifier.padding(horizontal = Space.gutter, vertical = Space.s))
                remember(u.info) { up.dataNote(u.info) }?.let { Caption(it) }
            }
            else -> {}
        }

        // The other Obsi apps on this phone: their versions, and one button that updates them all.
        ObsiAppsUpdates()

        // The last crash, when there was one, so it can be sent and fixed.
        val crashCtx = androidx.compose.ui.platform.LocalContext.current
        var crashAt by remember { mutableStateOf(CrashLog.at(crashCtx)) }
        if (crashAt > 0) Section("Last crash") {
            ListRow(
                "The app closed by itself",
                java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(crashAt)),
            ) {
                RowAction("Send", { CrashLog.send(crashCtx) })
                Spacer(Modifier.width(Space.s))
                RowAction("Clear", { CrashLog.clear(crashCtx); crashAt = 0L })
            }
        }

        val ctx = LocalContext.current
        val scope = rememberCoroutineScope()
        Section("Install with") {
            Box(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.m)) {
                Choices(listOf("system" to "Android", "shizuku" to "Shizuku", "adb" to "Wireless ADB"), s.installMethod) { v -> set { it.copy(installMethod = v) } }
            }
            if (s.installMethod == "shizuku") {
                val running = ShizukuInstaller.running()
                ListRow(
                    when {
                        !running -> "Shizuku is not running"
                        ShizukuInstaller.allowed() -> "Shizuku is ready"
                        else -> "Shizuku is running"
                    },
                    when {
                        !running -> "Start it, then come back."
                        ShizukuInstaller.allowed() -> "Updates install without a prompt."
                        else -> "Allow ${Brand.name} once."
                    },
                ) { if (running && !ShizukuInstaller.allowed()) RowAction("Allow", { ShizukuInstaller.askPermission() }) }
            }
            if (s.installMethod == "adb") {
                val adb = remember { AdbInstaller.get(ctx) }
                var paired by remember { mutableStateOf(adb.paired()) }
                var port by remember { mutableStateOf("") }
                var code by remember { mutableStateOf("") }
                var busy by remember { mutableStateOf(false) }
                var msg by remember { mutableStateOf<String?>(null) }
                if (paired) ListRow("Paired", "Updates install on their own through wireless debugging.") {
                    RowAction("Pair again", { java.io.File(ctx.filesDir, "adb_paired").delete(); paired = false })
                } else {
                    ListRow(
                        "Set up once",
                        "Turn on Developer options and Wireless debugging. Tap Pair device with pairing code. Type the port and the code here, and keep that Android dialog open while you tap Pair.",
                    )
                    Row(Modifier.fillMaxWidth().groupGap().padding(horizontal = Space.l, vertical = Space.s), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        ObsiField(
                            port, { port = it.filter(Char::isDigit).take(5) }, "Port", Modifier.weight(1f),
                            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
                        )
                        ObsiField(
                            code, { code = it.filter(Char::isDigit).take(6) }, "Code", Modifier.weight(1f),
                            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
                        )
                    }
                    ListRow(if (busy) "Pairing…" else "Pair", msg, subtitleColor = scheme.error, onClick = {
                        if (busy || port.isEmpty() || code.length != 6) return@ListRow
                        busy = true; msg = null
                        scope.launch {
                            val r = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { adb.pair(port.toInt(), code) }
                            busy = false
                            if (r == null) { paired = true; code = "" } else msg = r
                        }
                    })
                }
            }
        }

        Section("Update sources") {
            ListRow("GitHub repo", value = s.updateRepo.ifBlank { "Built in" }, onClick = { editing = "repo" })
            ListRow("Access token", "Only for a private repo. It stays on this phone.", value = if (s.updateToken.isBlank()) "None" else "Set", onClick = { editing = "token" }) {
                if (s.updateToken.isNotBlank()) RowAction("Remove", { set { it.copy(updateToken = "") } })
            }
            ListRow("Mirror link", "Tried first. JSON with version, notes, url, size.", value = if (s.updateMirror.isBlank()) "None" else "Set", onClick = { editing = "mirror" }) {
                if (s.updateMirror.isNotBlank()) RowAction("Remove", { set { it.copy(updateMirror = "") } })
            }
        }
    }

    notesOf?.let { u ->
        val sheet = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = false)
        SmoothSheet(onDismissRequest = { notesOf = null }, sheetState = sheet) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = Space.l).padding(bottom = Space.l)) {
                SheetHeader("Version ${u.info.version}", subtitle = "What changed")
                Spacer(Modifier.height(Space.s))
                MarkdownText(u.info.notes.trim().ifBlank { "No notes for this version." })
                Spacer(Modifier.height(Space.l))
                PillButton("Install", { notesOf = null; up.installFlow(u.info) })
                Caption(listOfNotNull(remember(u.info) { up.dataNote(u.info) }, "The first update asks for your OK. After that, updates install by themselves.").joinToString(" "))
            }
        }
    }
    editing?.let { what ->
        val sheet = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true)
        SmoothSheet(onDismissRequest = { editing = null }, sheetState = sheet) {
            when (what) {
                "repo" -> TextStep("GitHub repo", s.updateRepo, placeholder = "owner/name", onBack = { editing = null }) { v -> set { it.copy(updateRepo = v.trim()) }; editing = null }
                "token" -> TextStep("Access token", "", placeholder = "Needs read access to releases", onBack = { editing = null }) { v -> set { it.copy(updateToken = v.trim()) }; editing = null }
                else -> TextStep("Mirror link", s.updateMirror, placeholder = "https://…", onBack = { editing = null }) { v -> set { it.copy(updateMirror = v.trim()) }; editing = null }
            }
        }
    }
}

/**
 * "Obsi apps" on the Updates page: each Obsi app on this phone with its version and the newest one, and
 * "Update all Obsi apps", which installs the ones that are behind one after the other. Hidden when no other
 * Obsi app is installed: it never offers an app you do not have.
 */
@Composable
private fun ObsiAppsUpdates() {
    val ctx = LocalContext.current
    // No other Obsi app on the phone: nothing to show, and nothing is checked.
    val anyOther = remember { Brand.others.any { it.installed(ctx) } }
    if (!anyOther) return
    val all = remember { app.obsi.core.update.UpdateAll.get(ctx) }
    val rows by all.rows.collectAsState()
    val checking by all.checking.collectAsState()
    val running by all.running.collectAsState()
    val scheme = MaterialTheme.colorScheme
    androidx.compose.runtime.LaunchedEffect(Unit) { all.checkIfDue() }
    val plan = app.obsi.core.update.UpdateAllPlan
    if (rows.isNotEmpty() && !plan.worthShowing(rows, Brand.app)) return
    // The button shows only when another app is behind: for this app alone, its own Install button above does it.
    val summary = plan.summary(rows, Brand.app)
    val offer = summary != null && !running && plan.order(rows, Brand.app).isNotEmpty()
    Section("Obsi apps", footer = if (!offer) null else "The first update of each app asks once. After that, updates install by themselves." +
        (if (rows.any { it.app == Brand.app && plan.isBehind(it) }) " ${Brand.name} goes last." else "")) {
        if (checking) ListRow("Checking the Obsi apps…") { androidx.compose.material3.CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp) }
        else ListRow(
            // Only this app is behind: say so, never "up to date" over a row with an arrow.
            summary ?: if (rows.any { it.app == Brand.app && plan.isBehind(it) }) "${Brand.name} has an update" else "All Obsi apps are up to date",
            titleColor = if (summary != null) scheme.primary else Color.Unspecified,
        ) { if (!running) RowAction("Check all", { all.checkAll() }) else RowAction("Stop", { all.stop() }) }
        rows.forEach { r ->
            val step = r.step
            val sub: String? = when (step) {
                is app.obsi.core.update.AllStep.Waiting -> "Waiting"
                is app.obsi.core.update.AllStep.Downloading ->
                    "Downloading, ${step.done / 1_000_000} of ${if (step.total > 0) "${step.total / 1_000_000}" else "?"} MB"
                is app.obsi.core.update.AllStep.Installing -> "Installing. Approve the prompt if Android shows one."
                is app.obsi.core.update.AllStep.NeedsTap -> "Android needs you to approve it."
                is app.obsi.core.update.AllStep.Done -> "Updated"
                is app.obsi.core.update.AllStep.HandedToSelf -> "Updating, see above"
                is app.obsi.core.update.AllStep.Failed -> step.message
                is app.obsi.core.update.AllStep.OwnAppOnly -> "Open ${r.app.title} to update it."
                is app.obsi.core.update.AllStep.Idle -> when {
                    plan.isBehind(r) -> null
                    r.newest != null -> "Up to date"
                    else -> null
                }
            }
            ListRow(
                plan.label(r), sub,
                titleColor = if (plan.isBehind(r) && step !is app.obsi.core.update.AllStep.Done) scheme.primary else Color.Unspecified,
                subtitleColor = if (step is app.obsi.core.update.AllStep.Failed) scheme.error else Color.Unspecified,
            ) {
                when (step) {
                    is app.obsi.core.update.AllStep.NeedsTap -> RowAction("Install", { all.confirm(r.app) })
                    is app.obsi.core.update.AllStep.OwnAppOnly -> if (r.app != Brand.app) RowAction("Open", { all.open(r.app) })
                    is app.obsi.core.update.AllStep.Installing, is app.obsi.core.update.AllStep.HandedToSelf ->
                        androidx.compose.material3.CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                    // This app is behind: its own Update button, right on its row.
                    is app.obsi.core.update.AllStep.Idle -> if (r.app == Brand.app && plan.isBehind(r))
                        RowAction("Update", { (ctx.applicationContext as ObsiHost).updates.updateNow() })
                    else -> {}
                }
            }
        }
    }
    if (offer) {
        PillButton("Update all Obsi apps", { all.updateAll() }, Modifier.padding(horizontal = Space.gutter, vertical = Space.s))
    }
}

/**
 * One row of the Settings menu: its icon, its name, and at the right what it is set to now: a word,
 * a count, a ring, or a small dot. Nothing at the right when there is nothing worth knowing.
 */
@Composable
private fun MenuRow(e: SettingsEntry, s: AppSettings, onClick: () -> Unit) {
    val ctx = LocalContext.current
    val host = ctx.applicationContext as ObsiHost
    val onOff = { on: Boolean -> if (on) "On" else "Off" }
    // Sync's state at a glance, "Synced 2 min ago". Looked up only for that row.
    val gitSyncValue = if (e.id == "gitsync") rememberGitSyncInfo(s)?.let { it.short ?: onOff(it.on) } else null
    when (e.id) {
        "review" -> {
            // The ring fills as you get through today's cards; the number is what is left.
            val t = rememberReviewToday()
            ListRow(e.title, icon = e.icon, onClick = onClick, trailing = {
                if (t != null) {
                    if (t.left == 0) RowValue(if (t.done > 0) "Done" else "Nothing due")
                    else ValueRing(t.left.toString(), t.progress, Modifier.padding(start = Space.m, end = Space.s), label = "${t.left} cards left today")
                }
            })
        }
        "vocabulary" -> {
            val words by app.obsi.core.data.Vocabulary.get(ctx.applicationContext).words.collectAsState()
            ListRow(e.title, icon = e.icon, onClick = onClick, value = glanceCount(words.size))
        }
        "weekly" -> {
            // On or off at a glance, like the other rows in Your notes.
            val week by remember { WeeklyNote.store(ctx) }.state.collectAsState()
            ListRow(e.title, icon = e.icon, onClick = onClick, value = onOff(week.on))
        }
        "updates" -> {
            val st by host.updates.state.collectAsState()
            val u = st
            // New: a version is out that you have not skipped, or one is downloaded and waits to install.
            val new = (u as? app.obsi.core.update.UpdateState.Available)?.takeIf { !it.skipped } != null || u is app.obsi.core.update.UpdateState.Ready
            ListRow(e.title, icon = e.icon, onClick = onClick, trailing = {
                if (u is app.obsi.core.update.UpdateState.Downloading) {
                    val p = if (u.total > 0) (u.done.toFloat() / u.total).coerceIn(0f, 1f) else null
                    ValueRing(if (p != null) "${(p * 100).toInt()}" else "", p, Modifier.padding(start = Space.m, end = Space.s), label = "Downloading the update")
                } else if (new) Text(
                    "New", Modifier.padding(start = Space.m, end = Space.s).clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.primary)
                        .padding(horizontal = 10.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onPrimary,
                ) else RowValue(host.updates.currentVersion, Modifier.padding(end = Space.s))
            })
        }
        else -> ListRow(e.title, icon = e.icon, onClick = onClick, value = e.value ?: when (e.id) {
            "obsidian" -> s.vault.ifBlank { "Not set" }
            "look" -> paletteOf(s.themePreset, s.customPalettes).label
            // The layout each highlight is written in, by the name its choice has on the Highlights page.
            "highlights" -> highlightLayoutName(s.highlightFormat)
            "reading" -> when (s.readerFont) { "sans" -> "Sans"; "system" -> "System"; "custom" -> s.customFontName.ifBlank { "Your font" }; else -> "Serif" }
            "lock" -> onOff(s.lockScreen)
            "sync" -> onOff(s.syncSettings)
            "gitsync" -> gitSyncValue
            "backup" -> if (s.autoBackup) "Auto" else "Off"
            "private" -> app.obsi.core.lock.PrivateMarks.count().let { n -> if (!app.obsi.core.lock.PrivateLock.setup.value.isSet) "Off" else if (n == 0) "On" else n.toString() }
            "nfc" -> if (!NfcReader.on(ctx)) "NFC off" else NfcStore.value(ctx).tags.size.takeIf { it > 0 }?.toString()
            "ai" -> app.obsi.core.ai.AiAuto.menuValue(app.obsi.core.ai.AiAuto.flag(ctx), app.obsi.core.ai.Ai.readyNow, worksWithoutAi = !Brand.app.clips)
            "playback" -> if (s.backgroundPlay) "Background on" else "Background off"
            // How many Obsi apps are on this phone, this one too.
            "obsiapps" -> "${Brand.others.count { it.installed(ctx) } + 1} installed"
            else -> null
        })
    }
}

/** The highlight layouts offered on the Highlights page, each with its name. */
private val HighlightLayouts = listOf(
    "> {text}\n> [{time}]({link})" to "Quote",
    "> [!quote] [{time}]({link})\n> {text}" to "Callout",
    "- {text} [{time}]({link})" to "Bullet",
    "{text} [{time}]({link})" to "Inline",
)

/** "Quote", "Callout", "Bullet", "Inline", or "Your own" for a layout typed by hand. The app's default is a quote too. */
private fun highlightLayoutName(format: String): String = HighlightLayouts.firstOrNull { it.first == format }?.second
    ?: if (format == NoteKit.defaultLayout()) "Quote" else "Your own"

// ---------- building blocks ----------

/** A page already has its name at the top. Only search results, from many pages, need one on each group. */
private val LocalGroupTitles = androidx.compose.runtime.compositionLocalOf { true }

@Composable
private fun Group(title: String, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        if (LocalGroupTitles.current) Text(title, Modifier.padding(start = 6.dp, bottom = 8.dp, top = 12.dp), style = MaterialTheme.typography.titleLarge)
        Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
        }
    }
}

@Composable
private fun Label(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
}

@Composable
private fun SwitchRow(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable { onChange(!checked) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun SliderRow(title: String, value: Float, range: ClosedFloatingPointRange<Float>, display: String, onChange: (Float) -> Unit) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Text(display, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
        Slider(value = value, onValueChange = onChange, valueRange = range)
    }
}

@Composable
private fun Choices(options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (key, label) ->
            // A pick is a tinted pill in the accent colour, never an outline (docs/design-system.md).
            val scheme = MaterialTheme.colorScheme
            FilterChip(
                selected = key == selected, onClick = { onSelect(key) }, label = { Text(label) },
                shape = CircleShape, border = null,
                colors = androidx.compose.material3.FilterChipDefaults.filterChipColors(
                    containerColor = scheme.surfaceContainerHighest, labelColor = scheme.onSurface,
                    selectedContainerColor = scheme.primary.copy(alpha = SelectedTint), selectedLabelColor = scheme.primary,
                ),
            )
        }
    }
}

@Composable
private fun Swatches(colors: List<Long>, selected: Long, allowReset: Boolean, onPick: (Long) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (allowReset) {
            Box(
                Modifier.size(40.dp).clip(CircleShape)
                    .border(2.dp, if (selected == 0L) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, CircleShape)
                    .clickable { onPick(0L) },
                contentAlignment = Alignment.Center,
            ) { Text("Auto", fontSize = 10.sp, style = MaterialTheme.typography.labelSmall) }
        }
        colors.forEach { c ->
            val on = selected == c
            val scale by animateFloatAsState(if (on) 1.12f else 1f, LocalSpring.current.spec(), label = "swatch")
            Box(
                Modifier.size(40.dp).scale(scale).clip(CircleShape).background(Color(c.toInt()))
                    .border(if (on) 3.dp else 0.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                    .clickable { onPick(c) },
            )
        }
    }
}

@Composable
private fun PaletteCard(p: Palette, selected: Boolean, onClick: () -> Unit) {
    val scale by animateFloatAsState(if (selected) 1f else 0.94f, LocalSpring.current.spec(), label = "palette")
    val border by animateColorAsState(if (selected) MaterialTheme.colorScheme.primary else Color.Transparent, label = "pborder")
    Column(
        Modifier.width(164.dp).scale(scale)
            .clip(RoundedCornerShape(24.dp))
            .background(p.bgDark)
            .border(BorderStroke(2.5.dp, border), RoundedCornerShape(24.dp))
            .clickable(onClick = onClick)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(22.dp).clip(CircleShape).background(p.accent))
            Box(Modifier.height(6.dp).width(46.dp).clip(CircleShape).background(Color(0xFFF2C14E)))
        }
        Text("Aa", fontFamily = SerifFont, fontSize = 30.sp, color = p.textDark)
        Text(p.label, style = MaterialTheme.typography.titleSmall, color = p.textDark)
        Text(p.blurb, style = MaterialTheme.typography.bodySmall, color = p.textDark.copy(alpha = 0.7f), maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** Adds one property to every clip: a name and what goes in it. */
@Composable
private fun PropertyDialog(vault: String?, onDone: (String, String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var value by remember { mutableStateOf("") }
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    androidx.compose.runtime.LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add a property") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth().focusRequester(focus), label = { Text("Name") }, placeholder = { Text("Type to find one you use") }, singleLine = true, shape = RoundedCornerShape(16.dp))
                // The names your vault already uses, so a typo never makes a second property.
                val known = rememberVaultProperties(vault)
                val names = remember(known, name) { suggestFor(known.keys.filterNot { it.equals("tags", true) }, name, max = 5) }
                if (names.isNotEmpty() && known.keys.none { it.equals(name.trim(), true) }) Column {
                    names.forEach { n ->
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { name = n }.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(n, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                            val type = vaultTypeToApp(known[n].orEmpty())
                            if (type.isNotBlank()) Text(PropertyTypes.firstOrNull { it.id == type }?.label ?: type, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                OutlinedTextField(
                    value, { value = it }, Modifier.fillMaxWidth(), label = { Text("Value") }, singleLine = true, shape = RoundedCornerShape(16.dp),
                    textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                )
                androidx.compose.material3.AssistChip(
                    onClick = { if (name.isBlank()) name = "date added"; value = "{{date|date:\"YYYY-MM-DD\"}}" },
                    label = { Text("Today's date") },
                )
            }
        },
        confirmButton = { TextButton(onClick = { onDone(name.trim(), value.trim()); onDismiss() }, enabled = name.isNotBlank()) { Text("Add") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Settings › Export: highlights, the library and feeds, as files other apps open. Hidden when the app offers none. */
@Composable
private fun ExportGroup() {
    val host = androidx.compose.ui.platform.LocalContext.current.applicationContext as ObsiHost
    var open by remember { mutableStateOf<List<ExportChoice>?>(null) }
    val has = remember { host.exportChoices().isNotEmpty() }
    if (!has) return
    Group("Export") {
        Text(
            "Save your highlights, your library or your feeds as a file, or send them to another app. Markdown, plain text, CSV, JSON or a web page.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FilledTonalButton(onClick = { open = host.exportChoices() }, modifier = Modifier.padding(top = 8.dp)) { Text("Export") }
    }
    open?.let { ExportSheet("Export", it, onDismiss = { open = null }) }
}

/**
 * The look controls on their own, for an app that keeps its own settings page but wants the Obsi
 * theming: palette cards, Make a palette, appearance, accent, and optionally motion and roundness.
 * [set] changes the look the same way the Obsi settings do.
 */
@Composable
fun LookPicker(
    s: app.obsi.core.data.AppSettings,
    set: ((app.obsi.core.data.AppSettings) -> app.obsi.core.data.AppSettings) -> Unit,
    showMotion: Boolean = true,
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        androidx.compose.foundation.lazy.LazyRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(horizontal = 2.dp, vertical = 6.dp),
        ) {
            val all = allPalettes(s.customPalettes)
            items(all.size) { i ->
                val p = all[i]
                PaletteCard(p, selected = s.themePreset == p.id) { set { it.copy(themePreset = p.id, accentOverride = 0L) } }
            }
        }
        var making by remember { mutableStateOf(false) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = { making = true }, shapes = ButtonDefaults.shapes()) {
                Icon(Icons.Rounded.Add, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Make a palette")
            }
            if (s.customPalettes.any { it.id == s.themePreset }) {
                TextButton(onClick = {
                    set { st -> st.copy(customPalettes = st.customPalettes.filterNot { it.id == st.themePreset }, themePreset = "obsidian") }
                }) { Text("Delete this palette") }
            }
        }
        if (making) PaletteMaker(
            onDismiss = { making = false },
            onSave = { cp -> set { it.copy(customPalettes = it.customPalettes + cp, themePreset = cp.id, accentOverride = 0L) }; making = false },
        )
        Label("Appearance")
        Choices(listOf("auto" to "Auto") + Modes, s.appearance) { v -> set { it.copy(appearance = v) } }
        Text(
            "Dusk is a softer dark. OLED is true black and saves battery on OLED screens.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Label("Accent")
        Swatches(
            colors = listOf(0xFFA98BFF, 0xFFFF6A47, 0xFFF2A93B, 0xFFB9D84A, 0xFF3DDC97, 0xFFFF5C93, 0xFF4FC3F7),
            selected = s.accentOverride,
            allowReset = true,
            onPick = { c -> set { it.copy(accentOverride = c) } },
        )
        if (showMotion) Label("Widgets")
        if (showMotion) Choices(listOf("match" to "Match other widgets", "app" to "App colours"), s.widgetLook) { v ->
            set { it.copy(widgetLook = v) }
            app.obsi.core.widget.WidgetLook.redrawAll(ctx)
        }
        if (showMotion) Text(
            "Home screen widgets. Match uses the same grey as the other Obsi widgets. App colours uses this look.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (showMotion) {
            Label("Motion")
            Choices(listOf("calm" to "Calm", "lively" to "Lively", "playful" to "Playful"), s.motion) { v -> set { it.copy(motion = v) } }
            SliderRow("Corner roundness", s.roundness, 0.4f..1.6f, "%.1fx".format(s.roundness)) { v -> set { it.copy(roundness = v) } }
        }
    }
}
