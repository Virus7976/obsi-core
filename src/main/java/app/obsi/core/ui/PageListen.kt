package app.obsi.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.repeatOnLifecycle
import app.obsi.core.data.ArticleDoc
import app.obsi.core.speech.ListenDoc
import app.obsi.core.speech.ListenSkip
import app.obsi.core.speech.ReadAloud
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Read aloud for one page of text in a [TranscriptView]: an article, a lesson's document, a PDF's text.
 * The page is read out loud, it keeps going with the screen off, the spoken word is lit and followed,
 * and scrolling away shows Sync. Every Obsi app with a page of text uses this one piece.
 *
 * Use: `val listen = rememberPageListen(id, title, source, built)`, call [attach] in the view's update,
 * put a Listen button on [listenHere], and draw [PageListenPlayer] over the page.
 */
class PageListen internal constructor(val engine: ReadAloud) {
    /**
     * What is read, or null while the page is not built. Made the first time it is asked for: for a whole
     * Bible it took seconds, on the screen's thread, every time the book opened.
     */
    val doc: ListenDoc? get() = docSource.value
    internal var docSource: Lazy<ListenDoc?> = lazyOf(null)

    /** [doc] once it is made, else null. Reading it never makes the doc, so it is safe on the screen's thread. */
    var readyDoc by mutableStateOf<ListenDoc?>(null)
        internal set

    /** Where [withDoc] makes the doc. Set to the screen's scope by [rememberPageListen]. */
    internal var scope: kotlinx.coroutines.CoroutineScope = kotlinx.coroutines.MainScope()

    /**
     * Runs [use] with the doc on the screen's thread. When the doc is not made yet, it is made on another
     * thread first: for a whole Bible that takes seconds, and Listen tapped early froze the screen.
     */
    fun withDoc(use: (ListenDoc) -> Unit) {
        val src = docSource
        if (src.isInitialized()) { src.value?.let { readyDoc = it; use(it) }; return }
        scope.launch {
            val d = withContext(Dispatchers.Default) { src.value }
            if (docSource !== src) return@launch
            readyDoc = d
            d?.let(use)
        }
    }

    /** True once the page is built, so it can be read. Does not make [doc]. */
    var hasDoc by mutableStateOf(false)
        internal set

    /** True while the voice is on this page, playing or paused. */
    var hearing by mutableStateOf(false)
        internal set

    /**
     * The small player shows: for this page, or for another page while its voice is playing.
     * Another page that is paused is not shown here, so a new page starts clean with its own Listen.
     */
    var barShown by mutableStateOf(false)
        internal set

    internal var view by mutableStateOf<TranscriptView?>(null)
    internal var paused = false
    internal var para = 0
    private var page: app.obsi.core.data.TranscriptDoc? = null

    /** The controls sheet is open. */
    var showSheet by mutableStateOf(false)

    /** You scrolled away from the spoken word, so the page stopped following. */
    var away by mutableStateOf(false)

    /** The word the voice is on, as a word number on the page; -1 for none. */
    var heardWord by mutableIntStateOf(-1)
        internal set

    /**
     * The word of your reading place, or -1. Listen starts there while the page is still being laid out,
     * because until then the screen says it is at the top, and the start of a book is never where you were.
     */
    var placeWord: () -> Int = { -1 }

    /** The paragraph you are reading: the top of the screen once the page is laid out, else your reading place. */
    fun paraHere(): Int {
        val v = view
        val w = placeWord()
        // At the very top with a place further in: the page has not gone to your place yet.
        if (v != null && v.textReady && (w <= 0 || v.firstVisibleWord() > 0)) return v.paraAtTop()
        val paras = page?.paras ?: return 0
        if (w <= 0) return 0
        return paras.indexOfFirst { w <= it.lastWord }.coerceAtLeast(0)
    }

    /**
     * True when the voice is paused and you read on since: the word it stopped on is off the screen, and
     * you are far from it. Then Play starts where you are, not where the voice stopped.
     */
    private fun readOn(here: Int): Boolean {
        if (!hearing || !paused || kotlin.math.abs(here - para) <= 1) return false
        val v = view ?: return true
        return !v.textReady || heardWord < 0 || !v.isVisible(heardWord)
    }

    /** Play after a pause: where the voice stopped, or where you are when you read on since. */
    fun resume() {
        val here = paraHere()
        if (readOn(here)) withDoc { ld -> followAgain(); engine.play(ld, here) } else engine.toggle()
    }

    /** Listen from where you are reading. When it already reads this page, opens the controls. */
    fun listenHere() = withDoc { ld ->
        val here = paraHere()
        when {
            // Paused, and you read on since: start where you are now, not where the voice stopped.
            readOn(here) -> { followAgain(); engine.play(ld, here) }
            hearing -> showSheet = true
            else -> { followAgain(); engine.play(ld, here) }
        }
    }

    /**
     * Starting to listen on this page follows the voice again. The view stays paused after you scrolled away
     * or picked words, so without this a new start lit words off the screen and showed no Sync.
     */
    private fun followAgain() {
        view?.followAgain()
        away = false
    }

    /** Hooks the page up: scrolling away, and Listen in the menu that shows when words are picked. */
    fun attach(tv: TranscriptView, page: app.obsi.core.data.TranscriptDoc) {
        view = tv
        this.page = page
        tv.onAway = { away = it }
        tv.onListenFrom = { at ->
            val pi = page.paras.indexOfLast { it.charStart <= at }
            if (pi >= 0) withDoc { ld -> followAgain(); engine.play(ld, pi, at - page.paras[pi].charStart) }
        }
    }

    /** Sync is offered: you scrolled away from the spoken word while it follows along. */
    val canSync: Boolean get() = away && hearing && engine.prefs.followAlong && heardWord >= 0

    /** Back to the spoken word. */
    fun sync() {
        view?.resync(heardWord)
        away = false
    }
}

/** Read aloud for the page [id], built as [built]. [title] and [source] are said and shown in the player. */
@Composable
fun rememberPageListen(id: String, title: String, source: String, built: ArticleDoc.Built?): PageListen {
    val ctx = LocalContext.current
    val pl = remember { PageListen(ReadAloud.get(ctx)) }
    pl.scope = rememberCoroutineScope()
    pl.docSource = remember(built, id, title, source) { lazy { built?.let { ListenSkip.ofArticle(id, title, source, it) } } }
    pl.hasDoc = built != null
    // Made on another thread a little after the page opens, so Listen starts at once when tapped.
    LaunchedEffect(pl.docSource) {
        val src = pl.docSource
        pl.readyDoc = if (src.isInitialized()) src.value else null
        if (src.isInitialized()) return@LaunchedEffect
        kotlinx.coroutines.delay(4000)
        val d = withContext(Dispatchers.Default) { src.value }
        if (pl.docSource === src) pl.readyDoc = d
    }
    // The voice's state is read here, in effects, not by the screen that holds the page: it changes with
    // every spoken word, and reading it in composition laid out the whole reader again for each one.
    fun take(heard: app.obsi.core.speech.ListenUi) {
        pl.hearing = heard.active && heard.docId == id
        pl.barShown = heard.active && (pl.hearing || heard.playing)
        pl.paused = !heard.playing
        pl.para = heard.para
    }
    remember(id) { take(pl.engine.ui.value) }
    LaunchedEffect(id) { pl.engine.ui.collect { take(it) } }
    val tv = pl.view
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    LaunchedEffect(id, tv, built, owner) {
        // The word lit now: the page is told only when it changes.
        var lit = -1
        // Only while the page is on screen: while anything collects the word, the voice's place is checked
        // at each word. In the background, or with the screen off, nothing is checked.
        owner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            pl.engine.follow.collect { heard ->
                val view = tv ?: return@collect
                val page = built?.doc ?: return@collect
                val p = page.paras.getOrNull(heard.para)
                val r = heard.word
                // The word carries its document, so a word of another page never lights this one.
                if (heard.docId != id || p == null || r == null) { if (lit != -2) { view.setActive(-1); lit = -2 }; return@collect }
                val w = page.wordAtChar(p.charStart + r.first)
                if (w >= 0 && w != lit) {
                    lit = w
                    pl.heardWord = w
                    view.setActive(if (pl.engine.prefs.highlightWords) w else -1)
                    if (pl.engine.prefs.followAlong) view.follow(w)
                }
            }
        }
    }
    return pl
}

/** The small player over the page, and its controls sheet when open. Put it where the player should sit. */
@Composable
fun PageListenPlayer(listen: PageListen, modifier: Modifier = Modifier, showBar: Boolean = true, noun: String? = null) {
    if (showBar && listen.barShown) ListenBar(
        listen.engine, onOpen = { listen.showSheet = true }, modifier = modifier,
        onSync = if (listen.canSync) ({ listen.sync() }) else null,
        onPlay = if (listen.hearing) ({ listen.resume() }) else null,
    )
    if (listen.showSheet) ListenSheet(
        listen.engine, listen.readyDoc, fromPara = { listen.paraHere() }, onDismiss = { listen.showSheet = false },
        noun = noun, onResume = { listen.resume() },
    )
}
