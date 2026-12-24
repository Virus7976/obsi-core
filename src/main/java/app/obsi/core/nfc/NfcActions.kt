package app.obsi.core.nfc

import android.app.Application
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import app.obsi.core.Brand
import app.obsi.core.ObsiApp
import app.obsi.core.ObsiHost
import app.obsi.core.ReviewReminders
import app.obsi.core.link.Links
import app.obsi.core.player.PlayerApp
import app.obsi.core.player.PlayerHost
import app.obsi.core.quick.QuickNote
import app.obsi.core.quick.QuickNoteActivity
import app.obsi.core.share.SharedHighlights
import app.obsi.core.widget.PlayerWidget
import app.obsi.core.widget.WidgetActions
import app.obsi.core.widget.WidgetPlayerApp
import app.obsi.core.widget.WidgetSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

/** What kind of value a step setting holds. */
@Serializable
enum class ParamKind { Text, Number, Pick, Switch }

/**
 * One setting of an action. A [ParamKind.Pick] asks its app for the choices (a path, a book, a course) and shows
 * them in a quick switcher; [typed] lets you use what you typed when it is not in the list.
 */
@Serializable
data class NfcParam(
    val key: String,
    val label: String,
    val kind: ParamKind = ParamKind.Text,
    val hint: String = "",
    val default: String = "",
    val optional: Boolean = false,
    val typed: Boolean = false,
)

/** An action as the Tags screen lists it. [app] blank: any Obsi app runs it itself. */
@Serializable
data class NfcActionDef(
    val app: String,
    val id: String,
    val title: String,
    val about: String = "",
    val params: List<NfcParam> = emptyList(),
    /** Needs its app on screen: it opens something or starts playing. */
    val front: Boolean = false,
) {
    val key: String get() = "$app:$id"
}

/** One choice for a [ParamKind.Pick] setting. */
@Serializable
data class NfcOption(val id: String, val title: String, val subtitle: String = "")

/** What an action is run with. [context] is an activity when the tap came while one was on screen. */
class NfcCall(val context: Context, val args: Map<String, String>, val tag: NfcTag?, val test: Boolean, internal val depth: Int = 0) {
    fun arg(key: String): String = args[key].orEmpty().trim()
    fun label(key: String): String = args["$key.label"]?.takeIf { it.isNotBlank() } ?: arg(key)
    fun int(key: String, default: Int): Int = arg(key).filter { it.isDigit() || it == '-' }.toIntOrNull() ?: default
}

/** How a step went, in a few words for the notice after the tap. */
data class NfcResult(val ok: Boolean, val said: String = "") {
    companion object {
        fun done(said: String = "") = NfcResult(true, said)
        fun fail(said: String) = NfcResult(false, said)
    }
}

/** An action and the code that runs it. */
class NfcAction(
    val def: NfcActionDef,
    val options: (suspend (context: Context, param: String) -> List<NfcOption>)? = null,
    val run: suspend (NfcCall) -> NfcResult,
)

/**
 * Every action a tag can run. Each Obsi app registers its own in Application.onCreate (core adds the ones every app
 * has: Continue, Open, Play or pause, Sleep timer, Review…). The Tags screen lists this app's actions and asks the
 * other apps for theirs through the share provider, so one screen shows them all, grouped by app.
 */
object NfcActions {
    /** The share provider path that lists this app's actions. */
    const val PATH = "nfc.actions"
    /** The share provider call for the choices of a setting: arg "<action id>\u001f<setting key>". */
    const val OPTIONS = "nfc.options"
    /** The share provider call that runs steps for another app: arg the steps as JSON. */
    const val RUN = "nfc.run"

    private val own = LinkedHashMap<String, NfcAction>()

    /** Adds an action of this app, or replaces one with the same id. */
    fun register(action: NfcAction) { synchronized(own) { own[action.def.key] = action } }

    /** Adds an action of this app. [anyApp] true: an action any Obsi app runs, like Show a notice. */
    fun register(
        id: String,
        title: String,
        about: String = "",
        params: List<NfcParam> = emptyList(),
        front: Boolean = false,
        anyApp: Boolean = false,
        options: (suspend (Context, String) -> List<NfcOption>)? = null,
        run: suspend (NfcCall) -> NfcResult,
    ) = register(NfcAction(NfcActionDef(if (anyApp) "" else Brand.app.name, id, title, about, params, front), options, run))

    fun own(): List<NfcAction> = synchronized(own) { own.values.toList() }

    /** The action a step names, when this app runs it. */
    fun find(app: String, id: String): NfcAction? = synchronized(own) { own["$app:$id"] }

    private val defsSerializer = ListSerializer(NfcActionDef.serializer())
    private val optionsSerializer = ListSerializer(NfcOption.serializer())

    /** This app's own actions, for another app's Tags screen. The ones any app runs are left out: it has them. */
    internal fun cursor(): Cursor = MatrixCursor(arrayOf("json"), 1).apply {
        // A cold start: the app's own actions are registered at the end of its onCreate.
        Nfc.awaitReady()
        val mine = own().map { it.def }.filter { it.app == Brand.app.name }
        addRow(arrayOf<Any>(NfcModel.json.encodeToString(defsSerializer, mine)))
    }

    /** Every action on this phone: this app's, the ones any app runs, and the other Obsi apps'. Off the main thread. */
    suspend fun catalog(context: Context): List<NfcActionDef> = withContext(Dispatchers.IO) {
        val out = own().map { it.def }.toMutableList()
        for (other in Brand.others) {
            if (!other.installed(context)) continue
            val defs = runCatching {
                context.contentResolver.query(Uri.parse("content://${SharedHighlights.authority(other)}/$PATH"), null, null, null, null)?.use { c ->
                    if (c.moveToFirst()) NfcModel.json.decodeFromString(defsSerializer, c.getString(0).orEmpty()) else null
                }
            }.getOrNull().orEmpty()
            out += defs.filter { it.app == other.name }
        }
        out
    }

    /** The choices of [param] of [def], from whichever app owns it. Empty when it cannot be asked. */
    suspend fun options(context: Context, def: NfcActionDef, param: String): List<NfcOption> = withContext(Dispatchers.IO) {
        find(def.app, def.id)?.options?.let { return@withContext runCatching { it(context, param) }.getOrDefault(emptyList()) }
        val other = ObsiApp.entries.firstOrNull { it.name == def.app } ?: return@withContext emptyList()
        runCatching {
            val b = context.contentResolver.call(Uri.parse("content://${SharedHighlights.authority(other)}/nfc"), OPTIONS, def.id + "\u001f" + param, null)
            b?.getString("json")?.let { NfcModel.json.decodeFromString(optionsSerializer, it) }
        }.getOrNull().orEmpty()
    }

    /** The share provider's [OPTIONS] and [RUN] calls. Null for any other call. */
    internal fun call(context: Context, method: String, arg: String?): Bundle? {
        // A tap in another app can start this one with the call: wait until its onCreate registered its actions.
        if (method == OPTIONS || method == RUN) Nfc.awaitReady()
        if (method == OPTIONS) {
            val id = arg?.substringBefore('\u001f').orEmpty()
            val param = arg?.substringAfter('\u001f', "").orEmpty()
            val list = find(Brand.app.name, id)?.options?.let { o -> runCatching { kotlinx.coroutines.runBlocking { o(context, param) } }.getOrNull() }.orEmpty()
            return Bundle().apply { putString("json", NfcModel.json.encodeToString(optionsSerializer, list)) }
        }
        if (method == RUN) {
            val steps = arg?.let { runCatching { NfcModel.json.decodeFromString(ListSerializer(NfcStep.serializer()), it) }.getOrNull() }.orEmpty()
            val results = kotlinx.coroutines.runBlocking { NfcRunner.runHere(context, steps, null, test = false, depth = 1) }
            return Bundle().apply {
                putBoolean("ok", results.all { it.ok })
                putString("said", results.mapNotNull { it.said.takeIf { s -> s.isNotBlank() } }.joinToString(" · "))
            }
        }
        return null
    }
}

/** Screens of an app a tag can open ("Liked", "Podcasts"). Each app offers its own and opens what [ask] names. */
object NfcScreens {
    /** The screen a tag asked for, by key. The app's root screen opens it and sets this back to null. */
    val ask = MutableStateFlow<String?>(null)
    private val offered = LinkedHashMap<String, String>()

    /** Offers screens: key to name, like "liked" to "Liked videos". */
    fun offer(vararg screens: Pair<String, String>) {
        synchronized(offered) { screens.forEach { (k, v) -> offered[k] = v } }
        NfcActions.register(
            "screen", "Open a screen", "Opens one place in ${Brand.name}.",
            params = listOf(NfcParam("screen", "Screen", ParamKind.Pick)),
            front = true,
            options = { _, _ -> synchronized(offered) { offered.map { (k, v) -> NfcOption(k, v) } } },
        ) { call ->
            val key = call.arg("screen")
            if (synchronized(offered) { key !in offered }) return@register NfcResult.fail("No such screen in ${Brand.name}.")
            ask.value = key
            NfcDefaults.openApp(call.context)
            NfcResult.done("Opened ${call.label("screen")}")
        }
    }
}

/** The actions every Obsi app has, from what the app already is (a player, a library, a reader). */
object NfcDefaults {
    /** Brings this app to the front, with [extras]. */
    fun openApp(context: Context, extras: Intent.() -> Unit = {}): Boolean {
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return false
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP).extras()
        return runCatching { context.startActivity(open) }.isSuccess
    }

    /** The choices of Sleep timer, in minutes. */
    private val sleepChoices = listOf(10, 15, 20, 30, 45, 60, 90)

    fun register(host: Application) {
        registerAnyApp()
        val noun = Brand.noun
        val source = host as? WidgetSource
        if (source != null) {
            NfcActions.register("continue", "Continue", "Opens the $noun you had open last, at your place.", front = true) { call ->
                val item = source.recent(call.context.applicationContext, 1).firstOrNull() ?: return@register NfcResult.fail("Nothing to continue yet.")
                Links.openIn(call.context, Brand.app, item.id)
                NfcResult.done("Opened ${item.title.take(40)}")
            }
            NfcActions.register(
                "open", "Open a $noun", "Opens one $noun, at your place or at a time you set.",
                params = listOf(
                    NfcParam("item", noun.replaceFirstChar { it.uppercase() }, ParamKind.Pick),
                    NfcParam("at", "Start at", hint = if (Brand.app.timed) "A time, like 1:30. Empty: where you left off." else "Empty: where you left off.", optional = true),
                ),
                front = true,
                options = { ctx, _ -> source.recent(ctx.applicationContext, 120).map { NfcOption(it.id, it.title, it.subtitle) } },
            ) { call ->
                val id = call.arg("item").ifBlank { return@register NfcResult.fail("Pick a $noun first.") }
                val at = Links.parseAt(call.arg("at"))
                Links.openIn(call.context, Brand.app, id, if (at >= 0) at.toString() else "")
                NfcResult.done("Opened ${call.label("item").take(40)}")
            }
        }
        if (Brand.app.clips) {
            NfcActions.register("review", "Review", "Opens Review with the cards due today.", front = true) { call ->
                openApp(call.context) { putExtra(ReviewReminders.EXTRA_REVIEW, true) }
                NfcResult.done("Opened Review")
            }
            NfcActions.register("add", "Add something", "Opens Add.", front = true) { call ->
                openApp(call.context) { putExtra(WidgetActions.EXTRA, WidgetActions.ADD) }
                NfcResult.done("Opened Add")
            }
            NfcActions.register("search", "Search", "Opens Search.", front = true) { call ->
                openApp(call.context) { putExtra(WidgetActions.EXTRA, WidgetActions.SEARCH) }
                NfcResult.done("Opened Search")
            }
        }
        NfcActions.register("quicknote", "Quick note", "Opens a box for a line in today's daily note.", front = true) { call ->
            val ok = runCatching {
                call.context.startActivity(Intent(call.context, QuickNoteActivity::class.java).setAction(Intent.ACTION_VIEW).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.isSuccess
            if (ok) NfcResult.done("Quick note") else NfcResult.fail("Could not open Quick note.")
        }
        if (host is WidgetPlayerApp || host is PlayerApp) {
            NfcActions.register("playpause", "Play or pause", "Plays what you played last, or pauses it.", front = true) { call ->
                val p = PlayerWidget.playerOf(call.context) ?: return@register NfcResult.fail("Nothing to play.")
                val playing = withContext(Dispatchers.Main) { p.now().playing.also { p.toggle(call.context.applicationContext) } }
                if (!playing) waitForPlay(call.context)
                NfcResult.done(if (playing) "Paused" else "Playing")
            }
            NfcActions.register("play", "Play", "Plays what you played last. Does nothing when it already plays.", front = true) { call ->
                val p = PlayerWidget.playerOf(call.context) ?: return@register NfcResult.fail("Nothing to play.")
                val started = withContext(Dispatchers.Main) { if (!p.now().playing) { p.toggle(call.context.applicationContext); true } else false }
                if (started) waitForPlay(call.context)
                NfcResult.done("Playing")
            }
            NfcActions.register("pause", "Pause", "Pauses. Does nothing when nothing plays.", front = false) { call ->
                val p = PlayerWidget.playerOf(call.context) ?: return@register NfcResult.done()
                withContext(Dispatchers.Main) { if (p.now().playing) p.toggle(call.context.applicationContext) }
                NfcResult.done("Paused")
            }
            if (Brand.app.timed) {
                NfcActions.register("next", "Next", "Skips to what comes next.", front = true) { call ->
                    val p = PlayerWidget.playerOf(call.context) ?: return@register NfcResult.fail("Nothing plays.")
                    withContext(Dispatchers.Main) { p.next() }
                    NfcResult.done("Next")
                }
            }
        }
        if (host is PlayerApp) {
            NfcActions.register(
                "sleep", "Sleep timer", "Pauses after a while. Starts playing first when nothing plays.",
                params = listOf(NfcParam("minutes", "Minutes", ParamKind.Pick, default = "30", typed = true)),
                front = true,
                options = { _, _ -> sleepChoices.map { NfcOption(it.toString(), if (it < 60) "$it min" else if (it == 60) "1 hour" else "${it / 60} h ${it % 60} min") } +
                    NfcOption("end", "At the end of this $noun") },
            ) { call ->
                val atEnd = call.arg("minutes") == "end"
                val min = if (atEnd) PlayerHost.SLEEP_AT_END else call.int("minutes", 30).coerceIn(1, 600)
                val p = PlayerWidget.playerOf(call.context)
                val wasPlaying = withContext(Dispatchers.Main) { p?.now()?.playing == true }
                if (!wasPlaying && p != null) { withContext(Dispatchers.Main) { p.toggle(call.context.applicationContext) }; waitForPlay(call.context) }
                withContext(Dispatchers.Main) { host.player.setSleep(min) }
                NfcResult.done(if (atEnd) "Sleep at the end" else "Sleep in $min min")
            }
        }
    }

    /** Waits up to 8 seconds for the player to start, so a closed app is not frozen before it plays. */
    private suspend fun waitForPlay(context: Context) {
        val p = PlayerWidget.playerOf(context) ?: return
        withTimeoutOrNull(8_000L) {
            while (true) {
                val n = withContext(Dispatchers.Main) { p.now() }
                if (n.playing || n.error != null) break
                delay(200)
            }
        }
    }

    /** Actions any Obsi app runs itself, whichever app the tap reached. */
    private fun registerAnyApp() {
        NfcActions.register(
            "notice", "Show a notice", "Shows a short line of your own.",
            params = listOf(NfcParam("text", "Words", hint = "Like: Phone on silent. Deep work.")), anyApp = true,
        ) { call -> NfcResult.done(call.arg("text").ifBlank { "Tapped" }) }
        NfcActions.register(
            "link", "Open a link", "Opens a web page or any app link.",
            params = listOf(NfcParam("url", "Link", hint = "https://…, obsidian://…, or any app link")), front = true, anyApp = true,
        ) { call ->
            val url = call.arg("url")
            val uri = runCatching { Uri.parse(if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(url)) url else "https://$url") }.getOrNull()
            if (uri == null || url.isBlank() || uri.scheme.equals("intent", true) || uri.scheme.equals("javascript", true)) return@register NfcResult.fail("That is not a link.")
            val ok = runCatching { call.context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
            if (ok) NfcResult.done("Opened ${uri.host ?: uri.scheme}") else NfcResult.fail("No app opens that link.")
        }
        NfcActions.register(
            "note", "Open an Obsidian note", "Opens a note in your vault.",
            params = listOf(
                NfcParam("file", "Note", hint = "A path like Daily/{date}. {date} becomes today."),
                NfcParam("vault", "Vault", ParamKind.Pick, optional = true, typed = true),
            ),
            front = true, anyApp = true,
            options = { ctx, _ -> (ctx.applicationContext as? ObsiHost)?.settings?.value?.vaults.orEmpty().map { NfcOption(it, it) } },
        ) { call ->
            val vault = call.arg("vault").ifBlank { (call.context.applicationContext as? ObsiHost)?.settings?.value?.vault.orEmpty() }
            val file = NfcText.fillDate(call.arg("file"), java.time.LocalDate.now()).removeSuffix(".md")
            if (file.isBlank()) return@register NfcResult.fail("Name a note first.")
            val link = "obsidian://open?" + (if (vault.isNotBlank()) "vault=${Uri.encode(vault)}&" else "") + "file=${Uri.encode(file)}"
            val ok = runCatching { call.context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
            if (ok) NfcResult.done("Opened ${file.substringAfterLast('/')}") else NfcResult.fail("Obsidian is not on this phone.")
        }
        NfcActions.register(
            "daily", "Open today's daily note", "Opens today's note in Obsidian. Makes it from your template when it is not there yet.",
            front = true, anyApp = true,
        ) { call ->
            val path = withContext(Dispatchers.IO) { QuickNote.todayPath(call.context) }
                ?: return@register NfcResult.fail("Link a vault in Settings first.")
            val vault = (call.context.applicationContext as? ObsiHost)?.settings?.value?.vault.orEmpty()
            val link = "obsidian://open?" + (if (vault.isNotBlank()) "vault=${Uri.encode(vault)}&" else "") + "file=${Uri.encode(path)}"
            val ok = runCatching { call.context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
            if (ok) NfcResult.done("Opened ${path.substringAfterLast('/')}") else NfcResult.fail("Obsidian is not on this phone.")
        }
        NfcActions.register(
            "tag", "Run another tag", "Runs what another tag does, as if you tapped it.",
            params = listOf(NfcParam("tag", "Tag", ParamKind.Pick)), anyApp = true,
            options = { ctx, _ -> NfcStore.value(ctx).tags.map { NfcOption(it.id, it.name, NfcModel.summary(it)) } },
        ) { call ->
            if (call.depth >= 3) return@register NfcResult.fail("Tags call each other in a loop.")
            val t = NfcStore.value(call.context).tags.firstOrNull { it.id == call.arg("tag") } ?: return@register NfcResult.fail("That tag is gone.")
            val out = NfcRunner.runTag(call.context, t, test = call.test, depth = call.depth + 1, feedback = false)
            if (out.ok) NfcResult.done(out.said) else NfcResult.fail(out.said)
        }
        NfcActions.register(
            "wait", "Wait", "Waits a few seconds before the next step.",
            params = listOf(NfcParam("seconds", "Seconds", ParamKind.Number, default = "3")), anyApp = true,
        ) { call ->
            delay(call.int("seconds", 3).coerceIn(1, 30) * 1000L)
            NfcResult.done()
        }
    }
}

/** Small text helpers, with no Android in them. */
object NfcText {
    /** "Daily/{date}" with today's date, "Daily/2026-12-23". */
    fun fillDate(s: String, today: java.time.LocalDate): String = s.replace("{date}", today.toString())
}
