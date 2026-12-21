package app.obsi.core.widget

import android.content.Context
import android.content.Intent
import android.widget.Toast
import app.obsi.core.link.Links
import app.obsi.core.speech.ListenDoc
import app.obsi.core.speech.ReadAloud
import app.obsi.core.speech.ReadAloudService
import app.obsi.core.time.Seen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import app.obsi.core.lock.PrivateRules

/**
 * The "Now playing" widget on read aloud ([ReadAloud]): ObsiRead's Listen. Back and Forward step one
 * sentence. There is no Highlight button: read aloud has no quick highlight yet.
 *
 * [resume] gives the document with [id] to read again, and the paragraph to start at, or null when it
 * is gone. Play uses it when nothing is being read: the last document goes on where you stopped.
 *
 * [describe] gives the document with [id] as Auto track should hear it (its site, its book, its title and
 * author), or null for one made from what the widget shows. Called on the main thread on play, pause and a new document: keep it
 * to what is already in memory.
 */
class ListenWidgetPlayer(
    context: Context,
    private val describe: ((id: String) -> Seen?)? = null,
    private val resume: suspend (id: String) -> Pair<ListenDoc, Int>?,
) : WidgetPlayer {
    private val app = context.applicationContext
    private val engine get() = ReadAloud.get(app)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var starting = false

    override val step = WidgetStep.SENTENCE
    override val canHighlight = false

    override fun now(): NowPlaying {
        val e = engine
        val u = e.ui.value
        // A private one says "Private": a widget shows outside the app, where the lock never reaches.
        if (u.active) return NowPlaying(
            title = PrivateRules.outsideTitle(u.title, e.privateDoc(u.docId)), source = if (e.privateDoc(u.docId)) "" else u.source, playing = u.playing, loading = u.loading || starting, loaded = true,
            positionSec = e.wholePositionMs() / 1000.0, durationSec = e.wholeDurationMs() / 1000.0, error = u.error,
            id = u.docId,
        )
        val (id, title, source) = e.prefs.lastDoc
        if (id.isBlank()) return NowPlaying()
        val hide = e.privateDoc(id)
        return NowPlaying(title = PrivateRules.outsideTitle(title, hide), source = if (hide) "" else source, resumable = true, loading = starting, id = id)
    }

    private data class Key(val active: Boolean, val doc: String, val title: String, val playing: Boolean, val loading: Boolean, val error: String?)

    override fun changes(): Flow<Any> =
        engine.ui.map { Key(it.active, it.docId, it.title, it.playing, it.loading, it.error) }.distinctUntilChanged()

    override fun toggle(context: Context) {
        val e = engine
        if (e.ui.value.active) { e.toggle(); return }
        val id = e.prefs.lastDoc.first
        if (id.isBlank() || starting) return
        starting = true
        scope.launch {
            try {
                val got = runCatching { resume(id) }.getOrNull()
                if (got == null) {
                    // It was removed: forget it, so the widget stops offering it.
                    e.prefs.forgetLast()
                    Toast.makeText(app, "That one is gone. Open the app to pick another.", Toast.LENGTH_SHORT).show()
                    PlayerWidget.refresh(app)
                    return@launch
                }
                // Right after the app starts, the voice list is still loading; without it the wrong voice reads.
                withTimeoutOrNull(8_000) { e.voices.first { it.isNotEmpty() } }
                e.play(got.first, got.second)
            } finally {
                starting = false
            }
        }
    }

    /**
     * Always of kind Listen, whatever [describe] says: reading a page and hearing it read aloud are two things to
     * Auto track, each with its own play and pause (see [Seen.same]).
     */
    override fun seen(): Seen? {
        val n = now()
        val plain = WidgetPlayer.seenOf(n, Seen.Kind.Listen) ?: return null
        val d = describe?.let { f -> runCatching { f(n.id) }.getOrNull() } ?: return plain
        return d.copy(app = plain.app, kind = Seen.Kind.Listen, id = plain.id, active = plain.active, at = plain.at)
    }

    override fun back() = engine.previous()
    override fun forward() = engine.next()

    /** The picture the notification shows while it reads. None for the last one: the widget draws its letter. */
    override fun artUri(): String? = runCatching {
        val e = engine
        val id = e.ui.value.docId.takeIf { e.ui.value.active } ?: e.prefs.lastDoc.first
        if (e.privateDoc(id)) null else e.coverUri()
    }.getOrNull()

    override fun openIntent(context: Context): Intent? {
        val i = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return null
        i.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val e = engine
        if (e.ui.value.active) return i.putExtra(ReadAloudService.EXTRA_OPEN, true)
        val id = e.prefs.lastDoc.first
        if (id.isNotBlank()) i.putExtra(Links.EXTRA_OPEN_ID, id)
        return i
    }
}
