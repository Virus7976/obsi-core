package app.obsi.core.ui
import app.obsi.core.R as CoreR

import app.obsi.core.*
import app.obsi.core.data.*
import app.obsi.core.obsidian.*
import app.obsi.core.ui.*
import app.obsi.core.update.*
import app.obsi.core.link.*
import app.obsi.core.share.*

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Add
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Share
import androidx.compose.foundation.clickable
import androidx.compose.ui.text.withStyle
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.obsi.core.data.HighlightColors
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** One answer, so Undo can put it back. [external] is another app's card: Undo shows it again to answer again. */
internal class Undo(
    val id: String, val previous: app.obsi.core.data.ReviewCard?, val word: VocabWord? = null, val topic: WritingTopic? = null, val fuzzy: Boolean = false,
    val external: app.obsi.core.data.ReviewQueue.Item<ReviewEntry>? = null,
)

/**
 * Where a Review session is: the card on screen, what was answered (for Undo) and how many. Hold one above the
 * screens ([rememberReviewSession] there), and the session goes on after you open a card's source and come back.
 */
class ReviewSessionState {
    internal var current by mutableStateOf<Pair<app.obsi.core.data.ReviewQueue.Item<ReviewEntry>, Int>?>(null)
    internal var revealed by mutableStateOf(false)
    internal val undo = androidx.compose.runtime.mutableStateListOf<Undo>()
    internal var studied by mutableIntStateOf(0)
    /** Words answered in this session, and if you knew them, so the end can name one to use today. */
    internal var practised by mutableStateOf(emptyList<Pair<VocabWord, Boolean>>())
    /** Answered here, so a card from another app does not come back in this session. */
    internal var doneOthers by mutableStateOf(emptySet<String>())
    internal var extraNew by mutableIntStateOf(0)
    /** Notes changed here, shown at once. */
    internal var notes by mutableStateOf(emptyMap<String, String>())
}

/** A Review session that lasts as long as the caller: remember it above the screen switch. */
@Composable
fun rememberReviewSession(): ReviewSessionState = remember { ReviewSessionState() }

/** One highlight to review, with what the card shows about where it came from. */
class ReviewEntry(
    val highlight: app.obsi.core.data.Highlight,
    /** The id of the video, article or lesson, so the app can open it. */
    val itemId: String,
    /** The video, article, lesson or chapter it is from. */
    val itemTitle: String,
    /** Where in it: a time like 3:12, or a place like "12% in". */
    val place: String,
    /** Set when the highlight is from another Obsi app. Keep and Drop then go back to that app. */
    val from: SharedHighlight? = null,
    /** Set when the card is a saved word, not a highlight. */
    val word: VocabWord? = null,
    /** Set when the card is a note you write about in the Spaced Writing plugin. */
    val topic: WritingTopic? = null,
    /** Set when the highlight is a quote saved in a film: the movie's id. Core opens, edits and deletes it. */
    val movieId: String? = null,
) {
    companion object {
        /** A saved word, as a card. */
        fun of(w: VocabWord) = ReviewEntry(
            Highlight(id = VocabReview.id(w), startSec = 0.0, endSec = 0.0, text = w.word, note = w.meaning, createdAt = w.addedAt),
            w.sourceId, w.source, "", word = w,
        )

        /** A note you write about in Obsidian, as a card to explain out loud. */
        fun of(t: WritingTopic) = ReviewEntry(
            Highlight(id = TOPIC + t.id, startSec = 0.0, endSec = 0.0, text = t.title, note = t.text, createdAt = t.card?.firstAt ?: 0L),
            t.path, t.title, "", topic = t,
        )

        /** Review ids of writing topics start with this. */
        const val TOPIC = "topic:"

        /** Another app's due highlight, as a card. */
        fun of(h: SharedHighlight) = ReviewEntry(
            Highlight(id = h.app.name + ":" + h.key, startSec = 0.0, endSec = 0.0, text = h.text, note = h.note, createdAt = h.created, tags = h.tags, about = h.about, headline = h.headline),
            h.itemId, h.itemTitle, h.place, h,
        )
    }
}

/** Anki's colours for the three piles: new, learning and due. */
internal val NewBlue = Color(0xFF4F8FE0)
internal val LearnRed = Color(0xFFE0605A)
internal val DueGreen = Color(0xFF5DAE62)

/**
 * Review mode, the same in every Obsi app, built like Anki. The top shows how many new (blue), learning (red)
 * and due (green) cards are left today. Think of the hidden word, tap Show answer, then tap Again if you
 * forgot it or Good if you remembered it. Over each button is when the card comes back.
 * [due] lists every highlight that can be reviewed; the schedule and the daily limits pick what shows.
 * [changes] is anything that changes when that list does.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ReviewSession(
    onBack: () -> Unit,
    cards: app.obsi.core.data.ReviewCards,
    @Suppress("UNUSED_PARAMETER") batchSize: Int,
    changes: Any?,
    due: () -> List<ReviewEntry>,
    onOpen: (ReviewEntry) -> Unit,
    /** Changes the note of one of this app's highlights. Null hides Edit note. */
    onEditNote: ((ReviewEntry, String) -> Unit)? = null,
    /** Deletes one of this app's highlights. Null hides Delete. */
    onDelete: ((ReviewEntry) -> Unit)? = null,
    /** Puts a deleted highlight back. Given, Delete needs no asking and shows Undo instead. */
    onRestore: ((ReviewEntry) -> Unit)? = null,
    /** The session: pass one remembered above the screens so it lives on while a source is open. */
    state: ReviewSessionState = rememberReviewSession(),
) {
    val scheme = MaterialTheme.colorScheme
    val snackbar = remember { androidx.compose.material3.SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val sharer = rememberQuoteShare()
    val host = context.applicationContext as ObsiHost
    val settings by remember { host.settings.state }.collectAsState()
    val recall = settings.reviewRecall
    val highlightCards by cards.cards.collectAsState()
    // Saved words come up too. Their schedule is on the word, shared by every app.
    val vocab = remember { Vocabulary.get(context) }
    val words by vocab.words.collectAsState()
    var clock by remember { mutableStateOf(System.currentTimeMillis()) }
    // Read straight from the stores, not from the collected copies: those arrive a frame late, so right after
    // an answer the counts were worked out from the old schedule and jumped, and the same card could come back.
    // Notes you write about in Obsidian, the ones you started. Their schedule is in the vault, shared with the plugin.
    var topics by remember { mutableStateOf<List<WritingTopic>>(emptyList()) }
    // A topic here is a quick look, with its own small schedule on this phone. The writing date in Obsidian never changes.
    // Read in the LaunchedEffect below, not here: the first read of the file blocks.
    var glances by remember { mutableStateOf<Map<String, app.obsi.core.data.ReviewCard>>(emptyMap()) }
    val cardMap = remember(highlightCards, words, clock, topics, glances) {
        cards.cards.value + VocabReview.cards(vocab.words.value) + topics.associate { t ->
            val id = ReviewEntry.TOPIC + t.id
            id to (glances[t.id] ?: ReviewShare.firstLook(t, id)).copy(id = id, chosen = true)
        }
    }
    val wordItems = remember(words, clock) { VocabReview.items(vocab.words.value) { ReviewEntry.of(it) } }
    var editing by remember { mutableStateOf<ReviewEntry?>(null) }
    var deleting by remember { mutableStateOf<ReviewEntry?>(null) }
    var lookUp by remember { mutableStateOf<VocabWord?>(null) }

    // Every highlight that can be reviewed: this app's, and the other apps' due ones (their app keeps their schedule).
    var others by remember { mutableStateOf<List<ReviewEntry>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        // The newest words and schedules from the other apps, so a word done there is done here too.
        runCatching { SharedVocab.pull(context) }
        // Cards written on a computer, in the Cards note of the vault.
        runCatching { CardsNote.pull(context) }
        glances = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ReviewShare.glances(context) }
        topics = ReviewShare.toLook(ReviewShare.topics(context), System.currentTimeMillis())
        others = SharedReview.fromOthers(context).map { ReviewEntry.of(it) }; loaded = true
    }
    val own = remember(changes) { due() }
    val items = remember(own, others, state.doneOthers, wordItems, topics) {
        wordItems + topics.map { app.obsi.core.data.ReviewQueue.Item(ReviewEntry.TOPIC + it.id, it.card?.firstAt ?: 0L, ReviewEntry.of(it)) } + own.map { app.obsi.core.data.ReviewQueue.Item(it.highlight.id, it.highlight.createdAt, it) } +
            others.filter { it.highlight.id !in state.doneOthers }.map { app.obsi.core.data.ReviewQueue.Item(it.highlight.id, it.highlight.createdAt, it, external = true) }
    }
    val piles = remember(items, cardMap, clock, state.extraNew, settings.reviewNewPerDay, settings.reviewMaxPerDay) {
        app.obsi.core.data.ReviewQueue.build(items, cardMap, clock, settings.reviewNewPerDay, settings.reviewMaxPerDay, state.extraNew)
    }
    // The card on screen stays until you answer it, even when the piles change under it.
    // Nothing shows until every app's cards are in, so the counts do not change under you.
    if (state.current == null && loaded) state.current = piles.next()
    val undo = state.undo
    var menu by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var editCard by remember { mutableStateOf<VocabWord?>(null) }

    // A learning card that is not due yet: wake up when it is.
    androidx.compose.runtime.LaunchedEffect(piles.learningLater, state.current) {
        val at = piles.learningLater ?: return@LaunchedEffect
        if (state.current != null) return@LaunchedEffect
        kotlinx.coroutines.delay((at - app.obsi.core.data.ReviewQueue.LEARN_AHEAD - System.currentTimeMillis()).coerceAtLeast(1000))
        clock = System.currentTimeMillis()
    }
    // With an AI service set up, better words to hide are picked quietly for the cards to come.
    androidx.compose.runtime.LaunchedEffect(piles.total, recall) {
        if (recall) Cloze.improve(context, (piles.learning + piles.due + piles.new).take(20).filter { it.value.word == null }.map { it.value.highlight.id to it.value.highlight.text })
    }
    // New sentences for the words to come, found before they show, so the card does not change under you.
    androidx.compose.runtime.LaunchedEffect(piles.total) {
        (piles.due + piles.learning).take(15).mapNotNull { it.value.word }.filter { !it.own }.forEach { runCatching { WordWays.fetch(context, it.word) } }
    }

    fun move() { state.current = null; state.revealed = false; clock = System.currentTimeMillis() }
    /** A topic's new schedule: kept here at once, and written to the vault for the plugin and other devices. */
    fun saveTopic(t: WritingTopic, card: app.obsi.core.data.ReviewCard?) {
        ReviewShare.setGlance(context, t.id, card)
        glances = ReviewShare.glances(context)
    }
    fun answer(grade: Int) {
        val (item, _) = state.current ?: return
        haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.ContextClick)
        val other = item.value.from
        if (other != null) {
            scope.launch { SharedReview.act(context, other, if (grade == app.obsi.core.data.ReviewCards.AGAIN) "again" else "keep") }
            state.doneOthers = state.doneOthers + item.id
            // Its app keeps its schedule, so Undo brings the card back to answer again.
            undo += Undo(item.id, null, external = item)
        } else if (item.value.topic != null) {
            val t = item.value.topic
            val now = System.currentTimeMillis()
            val fuzzy = grade == app.obsi.core.data.ReviewCards.AGAIN
            undo += Undo(item.id, glances[t.id], topic = t, fuzzy = fuzzy)
            saveTopic(t, app.obsi.core.data.ReviewCards.answer(cardMap[item.id], item.id, grade, now))
            // Fuzzy: the plugin puts it first in your next writing list, to write about on the computer.
            if (fuzzy) scope.launch { ReviewShare.fuzzy(context, t.id, now) }
        } else if (item.value.word != null) {
            val w = vocab.get(item.value.word.word) ?: item.value.word
            undo += Undo(item.id, null, w)
            vocab.schedule(w.key, app.obsi.core.data.ReviewCards.answer(cardMap[item.id], item.id, grade, System.currentTimeMillis()))
            if (!w.own) state.practised = state.practised.filter { it.first.key != w.key } + (w to (grade != app.obsi.core.data.ReviewCards.AGAIN))
        } else {
            undo += Undo(item.id, cards.cards.value[item.id])
            cards.answer(item.id, grade)
        }
        state.studied++
        move()
    }
    fun skip(stop: Boolean) {
        val (item, _) = state.current ?: return
        menu = false
        val other = item.value.from
        if (other != null) {
            scope.launch { SharedReview.act(context, other, if (stop) "drop" else "later") }
            state.doneOthers = state.doneOthers + item.id
            undo += Undo(item.id, null, external = item)
        } else if (item.value.topic != null) {
            val t = item.value.topic
            undo += Undo(item.id, glances[t.id], topic = t)
            val c = cardMap[item.id] ?: ReviewCard(item.id)
            // Stop takes it out of the quick look here. Obsidian still asks you to write about it.
            saveTopic(t, if (stop) c.copy(dropped = true) else c.copy(buriedUntil = app.obsi.core.data.ReviewCards.nextDayStart(System.currentTimeMillis())))
        } else if (item.value.word != null) {
            val w = vocab.get(item.value.word.word) ?: item.value.word
            undo += Undo(item.id, null, w)
            // Stop on a word marks it Known.
            if (stop) vocab.setStatus(w.word, "mastered")
            else vocab.schedule(w.key, (cardMap[item.id] ?: ReviewCard(item.id)).copy(buriedUntil = app.obsi.core.data.ReviewCards.nextDayStart(System.currentTimeMillis())))
        } else {
            undo += Undo(item.id, cards.cards.value[item.id])
            if (stop) cards.drop(item.id) else cards.bury(item.id)
        }
        move()
    }

    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        // The top: back, the three counts, undo and the menu.
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            val pile = state.current?.second
            val counts = androidx.compose.ui.text.buildAnnotatedString {
                fun n(v: Int, c: Color, on: Boolean) = withStyle(androidx.compose.ui.text.SpanStyle(color = c, textDecoration = if (on) androidx.compose.ui.text.style.TextDecoration.Underline else null, fontWeight = if (on) androidx.compose.ui.text.font.FontWeight.SemiBold else null)) { append(v.toString()) }
                n(piles.new.size, NewBlue, pile == app.obsi.core.data.ReviewQueue.NEW); append("  ")
                n(piles.learning.size, LearnRed, pile == app.obsi.core.data.ReviewQueue.LEARN); append("  ")
                n(piles.due.size, DueGreen, pile == app.obsi.core.data.ReviewQueue.DUE)
            }
            if (loaded) Text(counts, Modifier.padding(start = 8.dp).semantics { contentDescription = "${piles.new.size} new, ${piles.learning.size} learning, ${piles.due.size} due" }, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { adding = true }) { Icon(Icons.Rounded.Add, "Add") }
            IconButton(enabled = undo.isNotEmpty(), onClick = {
                val u = undo.removeAt(undo.lastIndex)
                if (u.external != null) {
                    state.doneOthers = state.doneOthers - u.id
                    state.current = u.external to app.obsi.core.data.ReviewQueue.DUE
                    state.revealed = false
                    state.studied = (state.studied - 1).coerceAtLeast(0)
                    return@IconButton
                }
                if (u.topic != null) { saveTopic(u.topic, u.previous); if (u.fuzzy) scope.launch { ReviewShare.fuzzy(context, u.topic.id, 0L) } }
                else if (u.word != null) vocab.restore(u.word) else cards.restore(u.id, u.previous)
                val back = items.firstOrNull { it.id == u.id }
                state.current = back?.let { it to ((if (u.word != null) u.word.card else u.previous)?.kind?.let { k -> if (k == app.obsi.core.data.ReviewCard.NEW) app.obsi.core.data.ReviewQueue.NEW else if (k == app.obsi.core.data.ReviewCard.REVIEW) app.obsi.core.data.ReviewQueue.DUE else app.obsi.core.data.ReviewQueue.LEARN } ?: app.obsi.core.data.ReviewQueue.NEW) }
                state.revealed = false
                state.studied = (state.studied - 1).coerceAtLeast(0)
            }) { Icon(Icons.AutoMirrored.Rounded.Undo, "Undo") }
            Box {
                IconButton(enabled = state.current != null, onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "More") }
                DrawerMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    val item = state.current?.first?.value
                    val isWord = item?.word != null
                    val ownCard = item?.word?.own == true
                    val isTopic = item?.topic != null
                    val mine = item != null && item.from == null && !isWord && !isTopic
                    if (!isWord) MenuItem(
                        text = { MenuText(if (isTopic) "Open in Obsidian" else "Open where it is from", null) },
                        leadingIcon = { Icon(Icons.Rounded.OpenInNew, null) },
                        onClick = { menu = false; item?.let { e -> e.topic?.let { openTopic(context, it) } ?: e.from?.let { Links.openIn(context, it.app, it.itemId, it.at) } ?: onOpen(e) } },
                    )
                    if (ownCard) MenuItem(
                        text = { MenuText(if (item?.word?.kind == "quote") "Edit quote" else "Edit card", null) },
                        leadingIcon = { Icon(Icons.Rounded.Edit, null) },
                        onClick = { menu = false; item?.word?.let { w -> editCard = vocab.get(w.word) ?: w } },
                    )
                    if (isWord && !ownCard) MenuItem(
                        text = { MenuText("Full meaning", null) },
                        leadingIcon = { Icon(Icons.Rounded.Search, null) },
                        onClick = { menu = false; lookUp = item?.word },
                    )
                    // A highlight or a quote: copy it or send it on, with where it is from.
                    val quotable = item != null && !isTopic && (!isWord || item.word?.kind == "quote")
                    if (quotable) MenuItem(
                        text = { MenuText("Copy", null) },
                        leadingIcon = { Icon(Icons.Rounded.ContentCopy, null) },
                        onClick = {
                            menu = false
                            item?.let { e ->
                                val cm = context.getSystemService(android.content.ClipboardManager::class.java)
                                cm?.setPrimaryClip(android.content.ClipData.newPlainText("highlight", quoteText(e.highlight.text.ifBlank { e.highlight.note }, e.itemTitle, e.place)))
                                scope.launch { snackbar.showSnackbar("Copied.") }
                            }
                        },
                    )
                    if (quotable) MenuItem(
                        text = { MenuText("Share", null) },
                        leadingIcon = { Icon(Icons.Rounded.Share, null) },
                        onClick = { menu = false; item?.let { e -> sharer.menu(QuoteShares.ofHighlight(e.highlight, e.itemTitle, place = e.place, itemId = e.itemId)) } },
                    )
                    if (mine && onEditNote != null) MenuItem(
                        text = { MenuText("Edit note", null) },
                        leadingIcon = { Icon(Icons.Rounded.Edit, null) },
                        onClick = { menu = false; editing = item },
                    )
                    MenuItem(
                        text = { MenuText("Skip until tomorrow", "It comes back tomorrow. Its schedule does not change.") },
                        leadingIcon = { Icon(Icons.Rounded.Schedule, null) },
                        onClick = { skip(stop = false) },
                    )
                    MenuItem(
                        text = { if (isTopic) MenuText("Stop reviewing this one", "It stops coming up here. Obsidian still asks you to write about it.") else if (isWord && !ownCard) MenuText("I know this word", "It moves to Known and stops coming up.") else if (ownCard) MenuText("I know this one", "It stops coming up. It stays in Vocabulary.") else MenuText("Stop reviewing this one", "It never comes back to Review. The highlight stays.") },
                        leadingIcon = { Icon(if (isWord) Icons.Rounded.Check else Icons.Rounded.Block, null) },
                        onClick = { skip(stop = true) },
                    )
                    if (isWord) MenuItem(
                        text = { MenuText(if (ownCard) "Delete card" else "Delete word", null) },
                        leadingIcon = { Icon(Icons.Rounded.Delete, null) },
                        onClick = {
                            menu = false
                            item?.word?.let { w0 -> val w = vocab.get(w0.word) ?: w0; undo += Undo(item.highlight.id, null, w); vocab.remove(w.word); move() }
                        },
                    )
                    if (mine && onDelete != null) MenuItem(
                        text = { MenuText("Delete highlight", null) },
                        leadingIcon = { Icon(Icons.Rounded.Delete, null) },
                        onClick = {
                            menu = false
                            val e = item
                            if (e != null && onRestore != null) {
                                // Gone at once, with Undo, like everywhere else.
                                onDelete(e); move()
                                scope.launch {
                                    val r = snackbar.showSnackbar("Highlight deleted", actionLabel = "Undo", duration = androidx.compose.material3.SnackbarDuration.Short)
                                    if (r == androidx.compose.material3.SnackbarResult.ActionPerformed) { onRestore(e); clock = System.currentTimeMillis() }
                                }
                            } else deleting = item
                        },
                    )
                }
            }
        }

        val cur = state.current
        if (cur == null) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (loaded) {
                    val more = remember(items, cardMap, clock) {
                        app.obsi.core.data.ReviewQueue.build(items, cardMap, clock, settings.reviewNewPerDay, settings.reviewMaxPerDay, state.extraNew + 10_000).new.size
                    }
                    val anyPicked = items.any { it.external || VocabReview.isWord(it.id) || cardMap[it.id]?.let { c -> c.chosen && !c.dropped } == true }
                    // One word to use today: one you forgot first, as it needs it most, or else the last one.
                    val useToday = (state.practised.firstOrNull { !it.second } ?: state.practised.lastOrNull())?.first?.word
                    // Due reviews held back by the daily limit, so the end says so instead of "tomorrow" alone.
                    val capped = remember(items, cardMap, clock) {
                        settings.reviewMaxPerDay > 0 &&
                            app.obsi.core.data.ReviewQueue.build(items, cardMap, clock, settings.reviewNewPerDay, 0, state.extraNew).due.isNotEmpty()
                    }
                    Done(state.studied, piles.learningLater, more, anyPicked, useToday, onMore = { state.extraNew += 10 }, onAdd = { adding = true }, onBack = onBack, cap = if (capped) settings.reviewMaxPerDay else 0)
                }
            }
        } else {
            val item = cur.first.value
            val h = item.highlight
            val word = item.word
            // "" a saved word, "card" a front and back you wrote, "quote" a quote you added (shown like a highlight).
            val ownKind = word?.kind.orEmpty()
            val topic = item.topic
            val asQuote = topic == null && (word == null || ownKind == "quote")
            val note = state.notes[h.id] ?: h.note
            // A saved word gets a short plain meaning, not "the action of" another word. Kept on the word once found.
            val meaning by androidx.compose.runtime.produceState(word?.meaning.orEmpty(), word?.key) {
                val w = word ?: return@produceState
                if (w.own) return@produceState
                val p = runCatching { app.obsi.core.data.Lookup.plain(w.word) }.getOrDefault("")
                if (p.isBlank()) return@produceState
                value = p
                val now = vocab.everything().firstOrNull { it.key == w.key }
                if (now != null && !now.gone && now.meaning != p) vocab.put(now.copy(meaning = p))
            }
            val card = cardMap[cur.first.id]
            // Each review hides a different key word, so you remember the whole highlight, not one gap.
            val turn = if (card?.kind == app.obsi.core.data.ReviewCard.REVIEW) card.step else 0
            val gap = remember(h.id, recall, turn) { if (asQuote && recall && h.text.isNotBlank()) Cloze.turn(h.text, Cloze.saved(context, h.id, h.text), turn) else null }
            // A word asks a new way each review. Picked once for the card on screen, so it does not change while you think.
            val way = remember(h.id, card?.step, card?.kind) {
                if (word == null || asQuote || ownKind == "card") null
                else WordWays.pick(card, word.meaning.isNotBlank(), !WordWays.kept(context, word.word).isNullOrEmpty())
            }
            val example = remember(h.id, way, card?.step) {
                if (word == null || way == null) null else WordWays.exampleFor(WordWays.kept(context, word.word).orEmpty(), word.context, card)
            }
            val ask = when {
                topic != null -> "What do you remember?"
                way != null -> WordWays.ask(if (way == WordWays.Way.NEW_SENTENCE && example == null) WordWays.Way.MEANING else way)
                gap != null -> "Which word is missing?"
                else -> null
            }
            val tone = item.from?.let { Color(it.color) } ?: HighlightColors.getOrNull(h.color)?.ui?.let { Color(it) } ?: scheme.primary
            val quote = h.text.ifBlank { note }
            val long = quote.length > 220
            val shownQuote = remember(quote, gap, state.revealed, scheme) {
                androidx.compose.ui.text.buildAnnotatedString {
                    if (gap == null) { append(quote); return@buildAnnotatedString }
                    append(quote.substring(0, gap.start))
                    val word = quote.substring(gap.start, gap.end)
                    if (state.revealed) withStyle(androidx.compose.ui.text.SpanStyle(color = scheme.primary, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)) { append(word) }
                    // The blank keeps the word's width, so nothing moves when it shows.
                    else withStyle(androidx.compose.ui.text.SpanStyle(color = Color.Transparent, background = scheme.primary.copy(alpha = 0.18f))) { append(word) }
                    append(quote.substring(gap.end))
                }
            }
            // The card: tap it to show the answer, like Anki.
            Surface(
                onClick = { state.revealed = true }, enabled = !state.revealed,
                shape = RoundedCornerShape(20.dp), color = scheme.surfaceContainer,
                modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
              // The front sits a little above the middle and stays there, like Anki: the answer opens under it
              // and fades in, so nothing you are reading moves.
              val fade by androidx.compose.animation.core.animateFloatAsState(if (state.revealed) 1f else 0f, androidx.compose.animation.core.tween(220), label = "answer")
              androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
                val lift = if (long) 28.dp else maxHeight * 0.3f
                Column(
                    Modifier.fillMaxSize().verticalScroll(remember(h.id) { androidx.compose.foundation.ScrollState(0) }).padding(start = 24.dp, end = 24.dp, top = lift, bottom = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Top,
                ) {
                    // What to do with this card, so each one is a small task and not only something to look at.
                    if (ask != null) {
                        Text(ask, style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                        Spacer(Modifier.height(18.dp))
                    }
                    if (topic != null) Text(
                        topic.title, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        style = MaterialTheme.typography.headlineMedium.copy(fontFamily = FontFamily(Font(CoreR.font.newsreader)), fontSize = 30.sp, lineHeight = 38.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
                    ) else if (word != null && ownKind == "card") {
                        // Pictures in the card ("![[heron.png]]") show above its words.
                        CardPictures(h.text)
                        Text(
                            app.obsi.core.data.CardImages.text(h.text), textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            style = MaterialTheme.typography.headlineSmall.copy(
                                fontFamily = FontFamily(Font(CoreR.font.newsreader)),
                                fontSize = if (long) 21.sp else 26.sp, lineHeight = if (long) 31.sp else 37.sp,
                            ),
                        )
                    } else if (word != null && !asQuote) WordFront(word, way ?: WordWays.Way.MEANING, example, word.meaning.ifBlank { meaning }, scheme.primary) else Text(
                        shownQuote, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        style = MaterialTheme.typography.headlineSmall.copy(
                            fontFamily = FontFamily(Font(CoreR.font.newsreader)),
                            fontSize = if (long) 21.sp else 26.sp, lineHeight = if (long) 31.sp else 37.sp,
                        ),
                    )
                  Column(Modifier.graphicsLayer { alpha = fade }, horizontalAlignment = Alignment.CenterHorizontally) {
                    if (state.revealed && topic != null) {
                        Spacer(Modifier.height(24.dp))
                        Box(Modifier.width(48.dp).height(1.dp).background(scheme.outlineVariant))
                        Spacer(Modifier.height(20.dp))
                        // The note's pictures, then what it says.
                        if (topic.images.isNotEmpty()) CardPictures(topic.images.joinToString(" ") { "![[" + it + "]]" })
                        if (topic.text.isNotBlank()) Text(topic.text, style = MaterialTheme.typography.bodyLarge, color = scheme.onSurface, textAlign = androidx.compose.ui.text.style.TextAlign.Start)
                        if (topic.vault.isNotBlank() && topic.path.isNotBlank()) TextButton(onClick = { openTopic(context, topic) }) { Text("Open in Obsidian") }
                    } else if (state.revealed && word != null && ownKind == "card") {
                        Spacer(Modifier.height(24.dp))
                        Box(Modifier.fillMaxWidth().height(1.dp).background(scheme.outlineVariant))
                        Spacer(Modifier.height(20.dp))
                        CardPictures(word.meaning)
                        Text(app.obsi.core.data.CardImages.text(word.meaning), style = MaterialTheme.typography.titleMedium.copy(lineHeight = 28.sp), color = scheme.onSurface, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                        // A cloze card: the whole sentence, with nothing hidden.
                        if (word.context.isNotBlank()) {
                            Spacer(Modifier.height(12.dp))
                            Text(word.context, style = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily(Font(CoreR.font.newsreader)), fontStyle = androidx.compose.ui.text.font.FontStyle.Italic, lineHeight = 26.sp), color = scheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                        }
                    } else if (state.revealed && word != null && !asQuote) {
                        Spacer(Modifier.height(24.dp))
                        Box(Modifier.width(48.dp).height(1.dp).background(scheme.outlineVariant))
                        Spacer(Modifier.height(20.dp))
                        // From the meaning: the answer is the word, in the sentence it was in.
                        if (way == WordWays.Way.WHICH_WORD) {
                            Text(word.word, style = MaterialTheme.typography.headlineMedium.copy(fontFamily = FontFamily(Font(CoreR.font.newsreader)), fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), color = scheme.primary, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                            if (word.context.isNotBlank()) {
                                Spacer(Modifier.height(12.dp))
                                Text(markForms(word.context, word.word, scheme.primary), style = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily(Font(CoreR.font.newsreader)), fontStyle = androidx.compose.ui.text.font.FontStyle.Italic, lineHeight = 26.sp), color = scheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                            }
                        } else if (meaning.isNotBlank()) Text(meaning, style = MaterialTheme.typography.titleMedium, color = scheme.onSurface, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                        // Your own sentence, said out loud: here is one to check it against.
                        if (way == WordWays.Way.USE_IT) (example ?: word.context.takeIf { it.isNotBlank() })?.let { ex ->
                            Spacer(Modifier.height(14.dp))
                            Text(markForms(ex, word.word, scheme.primary), style = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily(Font(CoreR.font.newsreader)), fontStyle = androidx.compose.ui.text.font.FontStyle.Italic, lineHeight = 26.sp), color = scheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                        }
                        TextButton(onClick = { lookUp = word }) { Text("Full meaning") }
                        val from = listOf(word.source, word.app).filter { it.isNotBlank() }.joinToString(" · ")
                        if (from.isNotBlank()) Text(from, style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    } else if (state.revealed) {
                        Spacer(Modifier.height(24.dp))
                        Box(Modifier.width(48.dp).height(1.dp).background(scheme.outlineVariant))
                        Spacer(Modifier.height(20.dp))
                        if (h.text.isNotBlank() && note.isNotBlank()) {
                            Text(note, style = MaterialTheme.typography.bodyLarge, color = scheme.onSurface, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                            Spacer(Modifier.height(16.dp))
                        }
                        val fromLine = listOfNotNull(item.itemTitle.takeIf { it.isNotBlank() }, item.place.takeIf { it.isNotBlank() }).joinToString(" · ")
                        if (fromLine.isNotBlank()) Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(8.dp).clip(androidx.compose.foundation.shape.CircleShape).background(tone))
                            Spacer(Modifier.width(8.dp))
                            item.from?.let { o -> Icon(o.app.icon, null, Modifier.size(16.dp), tint = scheme.onSurfaceVariant); Spacer(Modifier.width(6.dp)) }
                            Text(
                                fromLine,
                                style = MaterialTheme.typography.labelLarge, color = scheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            )
                        }
                        if (h.about.isNotBlank()) {
                            Spacer(Modifier.height(20.dp))
                            HighlightAbout(item.itemId, h, lines = 4, quiet = true)
                        }
                    }
                  }
                }
              }
            }
            // The bottom: Show answer, then Again and Good with when each brings the card back.
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp).height(64.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (!state.revealed) {
                    FilledTonalButton(onClick = { state.revealed = true }, modifier = Modifier.fillMaxSize(), shape = RoundedCornerShape(16.dp)) {
                        Text(if (topic != null) "Show note" else "Show answer", style = MaterialTheme.typography.titleMedium)
                    }
                } else {
                    val now = clock
                    val c = cardMap[cur.first.id]
                    val externalCard = item.from != null
                    AnswerButton(if (topic != null) "Fuzzy" else "Again", if (externalCard) "" else app.obsi.core.data.ReviewCards.preview(c, cur.first.id, app.obsi.core.data.ReviewCards.AGAIN, now), LearnRed, Modifier.weight(1f)) { answer(app.obsi.core.data.ReviewCards.AGAIN) }
                    AnswerButton(if (topic != null) "Got it" else "Good", if (externalCard) "" else app.obsi.core.data.ReviewCards.preview(c, cur.first.id, app.obsi.core.data.ReviewCards.GOOD, now), DueGreen, Modifier.weight(1f)) { answer(app.obsi.core.data.ReviewCards.GOOD) }
                }
            }
        }
    }

    androidx.compose.material3.SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(start = 16.dp, end = 16.dp, bottom = 88.dp))
    }

    editing?.let { e ->
        var text by remember(e.highlight.id) { mutableStateOf(state.notes[e.highlight.id] ?: e.highlight.note) }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text("Edit note") },
            text = { androidx.compose.material3.OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), minLines = 3) },
            confirmButton = { TextButton(onClick = { onEditNote?.invoke(e, text); state.notes = state.notes + (e.highlight.id to text); editing = null }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancel") } },
        )
    }
    deleting?.let { e ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete highlight?") },
            text = { Text("It is removed from where it is from too. You cannot undo this.") },
            confirmButton = { TextButton(onClick = { onDelete?.invoke(e); deleting = null; move() }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
    if (adding) AddCardSheet(onDismiss = { adding = false; clock = System.currentTimeMillis() }, onOpenUrl = { url ->
        runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
    })
    editCard?.let { w -> EditCardDialog(w, onDismiss = { editCard = null; move() }) }
    lookUp?.let { w ->
        LookupSheet(w.word, w.context, w.source, w.sourceId, onOpenUrl = { url ->
            runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }, onDismiss = { lookUp = null })
    }
}

/** Opens a writing topic's note in Obsidian. */
private fun openTopic(context: android.content.Context, t: WritingTopic) {
    val uri = "obsidian://open?vault=" + android.net.Uri.encode(t.vault) + "&file=" + android.net.Uri.encode(t.path)
    runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(uri)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

/**
 * The front of a word card, asked the [way] picked for this review: the word and its sentence, the word in a new
 * [example] sentence, the [meaning] with a gap where the word goes, or the word alone.
 */
@Composable
private fun WordFront(w: VocabWord, way: WordWays.Way, example: String?, meaning: String, mark: Color) {
    val serif = FontFamily(Font(CoreR.font.newsreader))
    val sentence = MaterialTheme.typography.bodyLarge.copy(fontFamily = serif, fontStyle = androidx.compose.ui.text.font.FontStyle.Italic, fontSize = 19.sp, lineHeight = 28.sp)
    val center = androidx.compose.ui.text.style.TextAlign.Center
    if (way == WordWays.Way.WHICH_WORD && meaning.isNotBlank()) {
        Text(meaning, textAlign = center, style = MaterialTheme.typography.headlineSmall.copy(fontFamily = serif, fontSize = 24.sp, lineHeight = 33.sp))
        val gapped = WordWays.blank(w.context, w.word)
        if (gapped != null) {
            Spacer(Modifier.height(16.dp))
            Text(gapped, textAlign = center, style = sentence, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    Text(w.word, textAlign = center, style = MaterialTheme.typography.headlineMedium.copy(fontFamily = serif, fontSize = 34.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold))
    val shown = when (way) {
        WordWays.Way.USE_IT -> null
        WordWays.Way.NEW_SENTENCE -> example ?: w.context
        else -> w.context
    }
    if (!shown.isNullOrBlank()) {
        Spacer(Modifier.height(16.dp))
        Text(markForms(shown, w.word, mark), textAlign = center, style = sentence, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** [text] with [word] and its forms ("deceived" for "deceive") in bold, in [color]. */
private fun markForms(text: String, word: String, color: Color) = androidx.compose.ui.text.buildAnnotatedString {
    var at = 0
    for (r in WordWays.find(text, word)) {
        append(text.substring(at, r.first))
        withStyle(androidx.compose.ui.text.SpanStyle(color = color, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, fontStyle = androidx.compose.ui.text.font.FontStyle.Normal)) { append(text.substring(r.first, r.last + 1)) }
        at = r.last + 1
    }
    append(text.substring(at))
}

@Composable
private fun MenuText(title: String, detail: String?) {
    Column(Modifier.padding(vertical = 4.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Anki's answer button: when it comes back on top, the answer under it, in the answer's colour. */
@Composable
private fun AnswerButton(label: String, wait: String, tone: Color, modifier: Modifier, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(16.dp), color = tone.copy(alpha = 0.14f), modifier = modifier.fillMaxHeight()) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            if (wait.isNotBlank()) Text(wait, style = MaterialTheme.typography.labelMedium, color = tone)
            Text(label, style = MaterialTheme.typography.titleMedium, color = tone)
        }
    }
}

@Composable
private fun Done(studied: Int, learningLater: Long?, moreNew: Int, anyPicked: Boolean, useToday: String?, onMore: () -> Unit, onAdd: () -> Unit, onBack: () -> Unit, cap: Int = 0) {
    Column(
        Modifier.fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        if (!anyPicked) {
            Text("Nothing to memorize yet", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(8.dp))
            Text(
                "Tap a highlight, then tap Memorize. Words and cards you add come here too.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            Spacer(Modifier.height(24.dp))
            FilledTonalButton(onClick = onAdd) { Text("Add a card") }
            TextButton(onClick = onBack) { Text("Done") }
            return@Column
        }
        Text("Done for now", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(8.dp))
        val mins = learningLater?.let { ((it - System.currentTimeMillis()) / 60_000).coerceAtLeast(1) }
        Text(
            listOfNotNull(
                if (studied > 0) "You studied $studied ${if (studied == 1) "card" else "cards"}." else null,
                if (mins != null && mins < 24 * 60) "Cards you are learning come back in about ${if (mins < 60) "$mins min" else "${mins / 60} h"}." else null,
                if (cap > 0) "That is today's $cap reviews. The rest come back tomorrow." else "New cards and reviews come back tomorrow.",
            ).joinToString(" "),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        // Review keeps a word. Using it is what makes it come to you in real life.
        if (useToday != null) {
            Spacer(Modifier.height(24.dp))
            Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Use one today", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(6.dp))
                    Text(useToday, style = MaterialTheme.typography.headlineSmall.copy(fontFamily = FontFamily(Font(CoreR.font.newsreader)), fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold))
                    Spacer(Modifier.height(6.dp))
                    Text("Say it or write it in a sentence of your own today.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                }
            }
        }
        Spacer(Modifier.height(24.dp))
        if (moreNew > 0) FilledTonalButton(onClick = onMore) { Text("Study ${minOf(moreNew, 10)} more new") }
        TextButton(onClick = onAdd) { Text("Add a card") }
        TextButton(onClick = onBack) { Text("Done") }
    }
}
