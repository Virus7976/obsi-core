package app.obsi.core.ui

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import app.obsi.core.Brand
import app.obsi.core.ObsiHost
import app.obsi.core.data.AppSettings
import app.obsi.core.data.NoteKeeper
import app.obsi.core.share.ObsiSetup
import app.obsi.core.share.SharedSetup
import kotlinx.coroutines.launch

/** One page of an app's own first-run steps. [ready] false greys out Next until the step is done; most steps can be skipped. */
class OnboardingStep(
    val title: String,
    val ready: () -> Boolean = { true },
    val content: @Composable () -> Unit,
)

object Onboarding {
    /** First run: no vault folder yet and the walk-through not finished. A phone already set up never sees it. */
    fun needed(s: AppSettings): Boolean = !s.onboarded && s.vaultFolders.isEmpty()

    /** The vault that has a folder: the chosen one, or else the first linked one. Blank when none is linked. */
    fun linkedVault(s: AppSettings): String = s.vault.takeIf { it in s.vaultFolders } ?: s.vaultFolders.keys.firstOrNull().orEmpty()

    /** The name of the folder behind the linked vault, as you see it in the file picker. Blank when none is linked. */
    fun folderName(s: AppSettings): String = s.vaultFolders[linkedVault(s)]?.let {
        android.net.Uri.decode(it).substringAfterLast(':').substringAfterLast('/')
    }.orEmpty()

    /**
     * True when the folder at [uri] is an Obsidian vault: it has the hidden .obsidian folder Obsidian makes in
     * every vault. True too when the folder cannot be read, so a slow or odd phone never blocks the pick. Reads
     * the folder, so call it off the main thread.
     */
    fun isVault(context: android.content.Context, uri: android.net.Uri): Boolean = runCatching {
        val root = androidx.documentfile.provider.DocumentFile.fromTreeUri(context, uri) ?: return@runCatching true
        root.findFile(".obsidian")?.isDirectory == true
    }.getOrDefault(true)
}

/** Opens the vault folder picker. See [rememberVaultPicker]. */
class VaultPicker(val launch: (start: android.net.Uri?) -> Unit)

/**
 * The vault folder picker every screen uses: Android's folder picker, then a check that the folder is an Obsidian
 * vault. A folder inside the vault (or a folder that holds the vault) is an easy mistake, and notes would go to
 * the wrong place, so when the folder is not a vault it asks: Pick again, or Use anyway. [onPicked] gets the
 * folder you keep, with access to it already kept.
 */
@Composable
fun rememberVaultPicker(onPicked: (android.net.Uri) -> Unit): VaultPicker {
    val context = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val picked = androidx.compose.runtime.rememberUpdatedState(onPicked)
    var doubt by remember { mutableStateOf<android.net.Uri?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        scope.launch {
            val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Onboarding.isVault(context, uri) }
            if (ok) picked.value(uri) else { doubt = uri }
        }
    }
    doubt?.let { uri ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { doubt = null },
            title = { Text("This folder is not a vault") },
            text = { Text("Pick the vault's top folder. It is the one with your notes in it, named like the vault in Obsidian.") },
            confirmButton = { TextButton(onClick = { doubt = null; launcher.launch(uri) }) { Text("Pick again") } },
            dismissButton = { TextButton(onClick = { doubt = null; picked.value(uri) }) { Text("Use anyway") } },
        )
    }
    return remember(launcher) { VaultPicker { start -> launcher.launch(start) } }
}

/**
 * The first-run walk-through every Obsi app shares: what the app is, your vault, then the app's own steps.
 * When another Obsi app is set up, the vault step is one tap, and the app says so.
 */
@Composable
fun OnboardingScreen(pitch: String, steps: List<OnboardingStep>, onDone: () -> Unit) {
    val context = LocalContext.current
    val host = context.applicationContext as ObsiHost
    val scheme = MaterialTheme.colorScheme
    val settings by host.settings.state.collectAsState()
    var others by remember { mutableStateOf(emptyList<ObsiSetup>()) }
    val installed = remember { Brand.others.filter { it.installed(context) } }
    var locked by remember { mutableStateOf(emptyList<app.obsi.core.ObsiApp>()) }
    LaunchedEffect(Unit) {
        others = SharedSetup.fromOthers(context)
        locked = SharedSetup.lockedOut(context)
        // Take the look you already chose in another Obsi app, before you see a single page.
        app.obsi.core.share.SharedSettings.pull(context, host.settings)
        app.obsi.core.share.SharedStyle.pull(context, host.settings)
    }

    val titles = listOf("Welcome", "Your vault", "Permissions") + steps.map { it.title } + "Ready"
    var page by remember { mutableIntStateOf(0) }
    val last = titles.lastIndex
    fun finish() { host.settings.update { it.copy(onboarded = true) }; onDone() }
    BackHandler(enabled = page > 0) { page-- }

    Column(Modifier.fillMaxSize().background(scheme.surface).statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                titles.indices.forEach { i ->
                    Box(Modifier.size(width = if (i == page) 22.dp else 8.dp, height = 8.dp).clip(CircleShape)
                        .background(if (i <= page) scheme.primary else scheme.outlineVariant))
                }
            }
            if (page < last) RowAction("Skip", { finish() })
        }
        AnimatedContent(targetState = page, modifier = Modifier.weight(1f), label = "onboarding") { p ->
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Spacer(Modifier.height(12.dp))
                when (p) {
                    0 -> Welcome(pitch, installed.map { it.title })
                    1 -> VaultStep(settings, others, locked)
                    2 -> {
                        Text("Permissions", style = MaterialTheme.typography.headlineMedium)
                        Text("Turn these on so ${Brand.name} works when the app is closed. Tap Allow, then come back.", style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant)
                        StartPermissions()
                    }
                    last -> {
                        Text("You are set", style = MaterialTheme.typography.headlineMedium)
                        Text("Everything here is in Settings too, so you can change it later.", style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant)
                    }
                    else -> {
                        val s = steps[p - 3]
                        Text(s.title, style = MaterialTheme.typography.headlineMedium)
                        s.content()
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (page > 0) PillButton("Back", { page-- }, Modifier.weight(1f), tone = PillTone.Quiet)
            else Spacer(Modifier.weight(1f))
            val stepReady = page !in 3 until last || steps[page - 3].ready()
            PillButton(
                when (page) { 0 -> "Start"; last -> "Open ${Brand.name}"; else -> "Next" },
                { if (page == last) finish() else page++ },
                Modifier.weight(1f), enabled = stepReady,
            )
        }
    }
}

@Composable
private fun Welcome(pitch: String, others: List<String>) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val icon = remember { runCatching { context.packageManager.getApplicationIcon(context.packageName).toBitmap(192, 192).asImageBitmap() }.getOrNull() }
    icon?.let { Image(it, null, Modifier.size(96.dp).clip(RoundedCornerShape(24.dp))) }
    Text("Welcome to ${Brand.name}", style = MaterialTheme.typography.headlineMedium)
    Text(pitch, style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant)
    if (others.isNotEmpty()) GroupCard {
        ListRow(
            "You have " + (if (others.size > 1) others.dropLast(1).joinToString(", ") + " and " + others.last() else others.single()),
            "${Brand.name} uses the same vault, tags and highlights. This takes a few taps.",
            Icons.Rounded.CheckCircle,
        )
    }
}

@Composable
private fun VaultStep(settings: AppSettings, others: List<ObsiSetup>, locked: List<app.obsi.core.ObsiApp> = emptyList()) {
    val context = LocalContext.current
    val host = context.applicationContext as ObsiHost
    val scheme = MaterialTheme.colorScheme
    var from by remember { mutableStateOf<ObsiSetup?>(null) }
    val picker = rememberVaultPicker { uri ->
        val setup = from
        from = null
        if (setup != null) host.settings.update { NoteKeeper.firstLink(it, SharedSetup.apply(it, setup, uri.toString())) }
        else {
            val name = android.net.Uri.decode(uri.toString()).substringAfterLast(':').substringAfterLast('/').ifBlank { "Vault" }
            // The folder you picked is the vault now, even if a template named another one first. Picking again
            // replaces the folder you linked before, so the old one is not left selected under its own name.
            host.settings.update {
                val old = Onboarding.linkedVault(it).takeIf { o -> o.isNotBlank() && o != name }
                NoteKeeper.firstLink(it, it.copy(
                    vaults = (it.vaults - listOfNotNull(old).toSet() + name).distinct(),
                    vault = name,
                    vaultFolders = it.vaultFolders - listOfNotNull(old).toSet() + (name to uri.toString()),
                    vaultFolderUri = uri.toString(),
                ))
            }
        }
        val name = host.settings.value.vault
        if (name.isNotBlank()) host.vaults.refresh(name, force = true)
        NoteKeeper.vaultPicked()
    }
    Text("Your vault", style = MaterialTheme.typography.headlineMedium)
    Text("${Brand.name} saves notes into your Obsidian vault folder. Pick it once.", style = MaterialTheme.typography.bodyLarge, color = scheme.onSurfaceVariant)
    val linked = Onboarding.folderName(settings).ifBlank { Onboarding.linkedVault(settings) }.ifBlank { null }
    if (linked != null) {
        GroupCard {
            ListRow("Linked: $linked", icon = Icons.Rounded.CheckCircle)
            ListRow(Icons.Rounded.Folder, "Pick a different folder") { from = null; picker.launch(null) }
            if (Brand.app == app.obsi.core.ObsiApp.Tube) OpenLinksRow()
        }
        return
    }
    if (others.isEmpty() && locked.isNotEmpty()) GroupCard {
        ListRow(
            "${locked.joinToString(" and ") { it.title }} cannot share yet",
            "${Brand.name} was put on this phone before ${if (locked.size > 1) "they were" else "it was"} updated, so Android keeps them apart. " +
                "Install ${Brand.name} again (its newest version), and your vault, look and highlights carry over.",
            titleColor = scheme.error,
        )
    }
    others.firstOrNull()?.let { o ->
        PillButton("Use “${o.vault.ifBlank { "your vault" }}”, like ${o.app.title}", { from = o; picker.launch(android.net.Uri.parse(o.folder)) }, Modifier.fillMaxWidth())
        Text("Android shows the folder picker at that vault. Tap Use this folder.", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
    }
    PillButton(
        if (others.isEmpty()) "Pick the vault folder" else "Pick another folder",
        { from = null; picker.launch(null) }, Modifier.fillMaxWidth(),
        tone = if (others.isEmpty()) PillTone.Main else PillTone.Quiet,
    )
    Text("No vault yet? Skip this. You can pick it later in Settings, then Obsidian.", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
    Text(
        "No Obsidian? You don't need it. Your highlights stay in ${Brand.name}, and you can share or export them any time.",
        style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
    )
    TextButton(onClick = { openInBrowser(context, "https://obsidian.md") }) { Text("Get Obsidian") }
}

/**
 * Only what the app needs from the start: notifications, and staying on in the background. Showing on the
 * lock screen is asked in Settings when you turn that on, and installing updates when the first one is ready.
 */
@Composable
private fun StartPermissions() {
    val ctx = LocalContext.current
    var asked by remember { mutableIntStateOf(0) }
    // Each time you come back from Android's settings page, what you turned on shows at once.
    var resumed by remember { mutableIntStateOf(0) }
    val owner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(owner) {
        val o = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) resumed++ }
        owner.lifecycle.addObserver(o)
        onDispose { owner.lifecycle.removeObserver(o) }
    }
    val needs = remember(asked, resumed) { AppPermissions.all(ctx).filter { it.key == "notifications" || it.key == "background" } }
    var pending by remember { mutableStateOf<AppPermissions.Need?>(null) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        // Android stops showing its pop-up after you say no twice. Then its settings page opens instead.
        if (!ok) pending?.let { AppPermissions.open(ctx, it) }
        asked++
    }
    if (needs.isEmpty()) {
        Text("Nothing to turn on. Tap Next.", style = MaterialTheme.typography.bodyLarge)
        return
    }
    GroupCard {
        needs.forEach { n ->
            val on = n.granted(ctx)
            ListRow(n.title, n.why, trailing = {
                if (on) Icon(Icons.Rounded.CheckCircle, "Allowed", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(end = 8.dp).size(28.dp))
                else RowAction("Allow", {
                    val r = n.runtime
                    if (r != null) { pending = n; ask.launch(r) } else AppPermissions.open(ctx, n)
                })
            })
        }
    }
}
