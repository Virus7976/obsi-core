package app.obsi.core.nfc

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.nfc.NdefMessage
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.obsi.core.ObsiHost
import app.obsi.core.ui.MarginaliaTheme
import app.obsi.core.ui.PillButton
import app.obsi.core.ui.PillTone
import app.obsi.core.ui.SheetHeader
import app.obsi.core.ui.SmoothSheet
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Starts NFC for the app: the reader for open screens, and the actions every app has. From ObsiStart. */
object Nfc {
    /** Longest a share-provider call waits for the app to finish starting. */
    private const val READY_WAIT_MS = 3_000L

    /**
     * Done once the app's Application.onCreate has finished, so every app action is registered. A tap in another app
     * can start this one through the share provider, and Android serves provider calls before (and while)
     * Application.onCreate runs; a step that arrived then would say "needs a newer app".
     */
    val ready = CompletableDeferred<Unit>()

    fun start(app: Application) {
        runCatching { NfcDefaults.register(app) }
        runCatching { NfcReader.start(app) }
        // ObsiStart runs early in each app's onCreate; the main thread gets to this only once that onCreate returned.
        Handler(Looper.getMainLooper()).post { ready.complete(Unit) }
    }

    /** For share-provider calls (a binder thread): waits up to [READY_WAIT_MS] for [ready]. Never waits on the main thread. */
    internal fun awaitReady() {
        if (ready.isCompleted || Looper.myLooper() == Looper.getMainLooper()) return
        runCatching { runBlocking { withTimeoutOrNull(READY_WAIT_MS) { ready.await() } } }
    }
}

/** A read in an intent's extras, so a screen can be opened about a tag. */
internal object TagExtras {
    const val UID = "app.obsi.nfc.UID"
    const val ID = "app.obsi.nfc.ID"
    const val LINK = "app.obsi.nfc.LINK"
    const val WRITABLE = "app.obsi.nfc.WRITABLE"

    fun put(i: Intent, r: TagRead): Intent = i.putExtra(UID, r.uid).putExtra(ID, r.obsiId).putExtra(LINK, r.link).putExtra(WRITABLE, r.writable)

    fun get(i: Intent?): TagRead? {
        val uid = i?.getStringExtra(UID) ?: return null
        return TagRead(uid, i.getStringExtra(ID), i.getStringExtra(LINK), writable = i.getBooleanExtra(WRITABLE, false))
    }
}

/**
 * What Android opens for a tap on a tag while no Obsi app is on screen: an Obsi tag (by its link), or, in the app
 * that answers for all of them, any sticker or card. Shows nothing while it runs the tag, then closes. A tag that is
 * not set up gets a small sheet ([NfcAskActivity]): Set it up, open the link it holds, or Not now. Exported for
 * Android's NFC dispatch, so it runs only an intent that carries a real tag: an obsi://nfc link sent by another app
 * does nothing.
 */
class NfcTapActivity : ComponentActivity() {
    private val scope = MainScope()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handle(intent, savedInstanceState != null)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handle(intent, false)
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    private fun handle(intent: Intent?, restored: Boolean) {
        val read = readOf(intent)
        if (read == null) { finish(); return }
        // Turned while it ran: the tap was already run.
        if (restored) { finish(); return }
        // The same tag found again a moment later is not a second tap.
        if (!NfcReader.fresh(read.uid)) { finish(); return }
        scope.launch {
            val out = NfcRunner.tap(this@NfcTapActivity, read)
            val doc = withContext(Dispatchers.IO) { NfcStore.value(this@NfcTapActivity) }
            if (out.unknown && NfcRules.askUnknown(doc)) NfcAskActivity.ask(this@NfcTapActivity, read)
            finish()
        }
    }

    private fun readOf(intent: Intent?): TagRead? {
        intent ?: return null
        val nfc = intent.action == NfcAdapter.ACTION_NDEF_DISCOVERED || intent.action == NfcAdapter.ACTION_TECH_DISCOVERED || intent.action == NfcAdapter.ACTION_TAG_DISCOVERED
        if (!nfc) return null
        // Only Android's NFC service puts a Tag in: a bare obsi://nfc intent from another app is ignored.
        val tag: Tag = NfcReader.tagOf(intent) ?: return null
        @Suppress("DEPRECATION")
        val messages = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableArrayExtra(NfcAdapter.EXTRA_NDEF_MESSAGES, NdefMessage::class.java)?.toList()
            else intent.getParcelableArrayExtra(NfcAdapter.EXTRA_NDEF_MESSAGES)?.mapNotNull { it as? NdefMessage }
        val bytes = messages?.firstOrNull()?.let { runCatching { it.toByteArray() }.getOrNull() }
        val fromTag = NfcReader.readOf(tag)
        val fromIntent = TagRead.of(tag.id, bytes)
        val byLink = NdefCodec.idOf(intent.dataString)
        return fromTag.copy(obsiId = fromTag.obsiId ?: fromIntent.obsiId ?: byLink, link = fromTag.link ?: fromIntent.link)
    }

    companion object {
        /** Opens the "not set up" sheet over whatever is on screen. Kept for older callers: see [NfcAskActivity.ask]. */
        fun ask(context: Context, read: TagRead) = NfcAskActivity.ask(context, read)
    }
}

/**
 * The "not set up" sheet for a tag: Set it up, open the link it holds, Not now, or stop asking. Not exported: only
 * this app opens it, from a tap it read itself, so no other app can open the Tags screen with a made-up tag.
 */
class NfcAskActivity : ComponentActivity() {
    private val scope = MainScope()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        show(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        show(intent)
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    private fun show(intent: Intent?) {
        val read = TagExtras.get(intent) ?: run { finish(); return }
        val host = application as? ObsiHost ?: run { finish(); return }
        setContent {
            val s by host.settings.state.collectAsState()
            MarginaliaTheme(s) {
                UnknownTagSheet(
                    read,
                    onSetUp = { NfcTagsActivity.open(this, read); finish() },
                    onOpenLink = { link ->
                        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        finish()
                    },
                    onStopAsking = {
                        val ctx = applicationContext
                        scope.launch {
                            withContext(Dispatchers.IO) { NfcStore.edit(ctx) { it.copy(answerUnknown = false, settingsAt = System.currentTimeMillis()) } }
                            Toast.makeText(ctx, "New tags are left alone now. Turn it back on in Settings, NFC tags.", Toast.LENGTH_LONG).show()
                            finish()
                        }
                    },
                    onDismiss = { finish() },
                )
            }
        }
    }

    companion object {
        /** Opens the "not set up" sheet over whatever is on screen. */
        fun ask(context: Context, read: TagRead) {
            val i = TagExtras.put(Intent(context, NfcAskActivity::class.java), read).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(i) }
        }
    }
}

@Composable
private fun UnknownTagSheet(read: TagRead, onSetUp: () -> Unit, onOpenLink: (String) -> Unit, onStopAsking: () -> Unit, onDismiss: () -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    SmoothSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SheetHeader("This tag is not set up", subtitle = if (read.uid.isNotBlank()) "Tag ${NdefCodec.pretty(read.uid)}" else null)
            Text(
                "Set it up to choose what a tap does. It works in every Obsi app on this phone.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            PillButton("Set it up", onSetUp, Modifier.fillMaxWidth())
            read.link?.let { link ->
                val where = runCatching { Uri.parse(link).host }.getOrNull() ?: link.take(30)
                PillButton("Open $where", { onOpenLink(link) }, Modifier.fillMaxWidth(), tone = PillTone.Quiet)
            }
            PillButton("Not now", onDismiss, Modifier.fillMaxWidth(), tone = PillTone.Quiet)
            TextButton(onClick = onStopAsking, modifier = Modifier.fillMaxWidth()) { Text("Stop asking about new tags") }
        }
    }
}

/**
 * Another Obsi app hands this one the steps of a tag that need it on screen (open a lesson, start playing). Only the
 * Obsi apps may open it (the share permission). Shows nothing, runs the steps, says what failed, and closes.
 */
class NfcRunActivity : ComponentActivity() {
    private val scope = MainScope()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) { finish(); return }
        val text = intent?.getStringExtra(NfcRunner.EXTRA_STEPS)
        val steps = text?.let { runCatching { NfcModel.json.decodeFromString(kotlinx.serialization.builtins.ListSerializer(NfcStep.serializer()), it) }.getOrNull() }.orEmpty()
        if (steps.isEmpty()) { finish(); return }
        val tagName = intent?.getStringExtra(NfcRunner.EXTRA_TAG_NAME).orEmpty()
        scope.launch {
            val results = NfcRunner.runHere(this@NfcRunActivity, steps, null, test = false, depth = 1)
            val failed = results.filter { !it.ok }.joinToString(" · ") { it.said }
            if (failed.isNotBlank()) Toast.makeText(applicationContext, listOf(tagName, failed).filter { it.isNotBlank() }.joinToString(": "), Toast.LENGTH_LONG).show()
            finish()
        }
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }
}

/** The Tags screen on its own, for "Set it up" from a tap. Settings shows the same screen in place. */
class NfcTagsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val host = application as? ObsiHost ?: run { finish(); return }
        val read = TagExtras.get(intent)
        setContent {
            val s by host.settings.state.collectAsState()
            MarginaliaTheme(s) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    NfcTagsScreen(onBack = { finish() }, found = read)
                }
            }
        }
    }

    companion object {
        fun open(context: Context, read: TagRead?) {
            val i = Intent(context, NfcTagsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (read != null) TagExtras.put(i, read)
            runCatching { context.startActivity(i) }
        }
    }
}
