package app.obsi.core.ui
import app.obsi.core.data.ColourNames
import app.obsi.core.R as CoreR

import app.obsi.core.*
import app.obsi.core.data.*
import app.obsi.core.obsidian.*
import app.obsi.core.ui.*
import app.obsi.core.update.*
import app.obsi.core.link.*
import app.obsi.core.share.*

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.Style
import androidx.compose.material.icons.rounded.Tag
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.FormatQuote
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Notes
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.obsi.core.data.Highlight
import app.obsi.core.data.HighlightColors
import kotlinx.coroutines.launch

/** A video, article, lesson or chapter, with its highlights, as the Highlights page needs it. */
class HighlightSource(
    val id: String,
    val title: String,
    val author: String,
    /** When it was added, for highlights from before dates were kept. */
    val addedAt: Long,
    val highlights: List<Highlight>,
    /** The web address it came from, for the Web address part of an export. */
    val url: String = "",
)

/** One highlight with the video it belongs to. */
private class Entry(val video: HighlightSource, val h: Highlight) {
    /** Newer first. Highlights from before dates were kept fall back to when the video was added. */
    val stamp: Long get() = maxOf(h.createdAt, video.addedAt)
    val words: String get() = h.text.ifBlank { h.note }
    /** Unique across sources, for selection. */
    val key: String get() = video.id + "\u0000" + h.id
}

/** What the page's sheet is showing. */
private sealed interface LibSheet {
    class Note(val e: Entry) : LibSheet
    /** One highlight: its tags. Many: tags to add to all of them. */
    class Tags(val es: List<Entry>) : LibSheet
    class Colour(val es: List<Entry>) : LibSheet
    data object Books : LibSheet
    data object TagFilter : LibSheet
    /** One highlight held: what can be done to it, with Select first. */
    class Actions(val e: Entry) : LibSheet
}

/**
 * Every highlight you ever made, in one place. Search it, narrow it by colour, by notes, by book or by tag,
 * and read it newest first or video by video. A tap opens the video at that spot. Hold a card to select
 * several, then delete, export, memorize or tag them together.
 */
@Composable
fun HighlightsLibrary(
    onBack: () -> Unit,
    videos: List<HighlightSource>,
    /** Where the highlight is in its source: a time, or a place in the text. */
    place: (HighlightSource, Highlight) -> String,
    /** The page a highlight is on, for exports. Null when its source has no pages. */
    page: (HighlightSource, Highlight) -> Int? = { _, _ -> null },
    onOpen: (sourceId: String, h: Highlight) -> Unit,
    onRemove: (sourceId: String, h: Highlight) -> Unit,
    onRestore: (sourceId: String, h: Highlight) -> Unit,
    /** What to do to make a highlight, said when there is none yet. */
    emptyHint: String,
    /** Shows an Export button that saves or sends the highlights as a file. */
    canExport: Boolean = false,
    /** The words just before and after a highlight, for its Context button. Null: no button. */
    context: (suspend (HighlightSource, Highlight) -> Pair<String, String>?)? = null,
    /** The app's review schedule: Memorize in each menu, Memorize all on each group, and a Memorizing filter. Null hides them. */
    reviews: ReviewCards? = null,
    /** Changes one highlight of a source: its note, tags or colour. Null hides Edit note, Tags and Colour. */
    onEdit: ((sourceId: String, highlightId: String, change: (Highlight) -> Highlight) -> Unit)? = null,
    /** The page's name, like a course's title for the highlights of one course. */
    title: String = "Highlights",
    /**
     * The place of each source in a fixed order, like lessons in a course. When set, the page groups by source
     * from the start, in that order, and the other Obsi apps' highlights are left out.
     */
    order: ((sourceId: String) -> Int)? = null,
    /**
     * Save and share for one highlight: the app's own rows for it, like a clip of that moment or a `.obsi` file that
     * opens at it. Core adds the highlight as Markdown, PDF, a web page and plain text after them, so every card has
     * Save and share even when this is null. Called when the sheet opens, on the main thread: keep it quick and make
     * slow work happen inside the rows.
     */
    saveShare: ((HighlightSource, Highlight) -> List<app.obsi.core.export.ExportOption>)? = null,
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current

    val intSet = androidx.compose.runtime.saveable.listSaver<Set<Int>, Int>({ it.toList() }, { it.toSet() })
    val textSet = androidx.compose.runtime.saveable.listSaver<Set<String>, String>({ it.toList() }, { it.toSet() })
    var query by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var byVideo by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(order != null) }
    var oldest by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var onlyNotes by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var memOnly by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var colors by androidx.compose.runtime.saveable.rememberSaveable(stateSaver = intSet) { mutableStateOf(setOf<Int>()) }
    var tagSel by androidx.compose.runtime.saveable.rememberSaveable(stateSaver = textSet) { mutableStateOf(setOf<String>()) }
    var bookSel by androidx.compose.runtime.saveable.rememberSaveable(stateSaver = textSet) { mutableStateOf(setOf<String>()) }
    var selected by androidx.compose.runtime.saveable.rememberSaveable(stateSaver = textSet) { mutableStateOf(setOf<String>()) }
    var sheet by remember { mutableStateOf<LibSheet?>(null) }
    // The highlight whose source is being looked up, from its menu.
    var finding by remember { mutableStateOf<Entry?>(null) }

    val noReviews = remember { kotlinx.coroutines.flow.MutableStateFlow(emptyMap<String, ReviewCard>()) }
    val cards by (reviews?.cards ?: noReviews).collectAsState()
    fun memorized(h: Highlight) = cards[h.id]?.let { it.chosen && !it.dropped } == true

    val all = remember(videos) {
        videos.flatMap { v -> v.highlights.map { Entry(v, it) } }.filter { it.h.text.isNotBlank() || it.h.note.isNotBlank() }
    }
    // With one video the title on every card says nothing, and sorting by video has nothing to sort.
    val oneVideo = remember(all) { all.map { it.video.id }.distinct().size <= 1 }
    val tokens = remember(query) { query.trim().split(' ').filter { it.isNotEmpty() } }
    // Every tag on a highlight, most used first: for the Tags filter and as ideas when tagging.
    val tagCounts = remember(all) { all.flatMap { it.h.tags }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key to it.value } }
    val host = ctx.applicationContext as? app.obsi.core.ObsiHost
    val noTags = remember { kotlinx.coroutines.flow.MutableStateFlow(emptyList<String>()) }
    val recentTags by (host?.recentTags ?: noTags).collectAsState()
    val knownTags = remember(tagCounts, recentTags) { (tagCounts.map { it.first } + recentTags).distinctBy { it.lowercase() } }
    // A tag matches whatever its case, and any picked tag is enough. The same for every app's highlights.
    fun tagged(tags: List<String>) = tagSel.isEmpty() || tags.any { t -> tagSel.any { it.equals(t, true) } }
    val filtered = remember(all, onlyNotes, colors, tagSel, bookSel, memOnly, cards) {
        all.filter { e ->
            (colors.isEmpty() || e.h.color in colors) &&
                tagged(e.h.tags) &&
                (bookSel.isEmpty() || e.video.id in bookSel) &&
                (!memOnly || memorized(e.h)) &&
                (!onlyNotes || e.h.note.isNotBlank())
        }
    }
    // Highlights from the other Obsi apps, when they are on this phone.
    val others = rememberOtherHighlights().takeIf { order == null }.orEmpty()
    var allApps by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(true) }
    val othersFiltered = remember(others, allApps, onlyNotes, tagSel, colors, bookSel, memOnly) {
        if (!allApps || colors.isNotEmpty() || bookSel.isNotEmpty() || memOnly) emptyList()
        else others.filter { (!onlyNotes || it.note.isNotBlank()) && tagged(it.tags) }
    }
    // Search works as in the Clips plugin: close word matches, AI's finds, close in meaning, loose matches.
    val searching = query.isNotBlank()
    val byKey = remember(filtered, othersFiltered) {
        filtered.associateBy { "o:" + it.video.id + ":" + it.h.id } to othersFiltered.withIndex().associate { (i, h) -> "x:" + h.app.name + ":" + h.key.ifBlank { "$i" } + ":" + i to h }
    }
    val colourWords = LocalSettings.current.colourNames
    val pool = remember(byKey, colourWords) {
        byKey.first.map { (k, e) ->
            // Who first said it counts too: "simpsons" finds a Simpsons line heard in a motivation mix.
            // So does the word you gave its colour: "disagree" finds your red ones.
            app.obsi.core.search.SearchItem(k, e.h.text, e.h.note, listOf(e.h.headline, e.h.about, e.h.source?.name.orEmpty(), ColourNames.own(colourWords, e.h.color).orEmpty()).filter { it.isNotBlank() }.joinToString("\n"), e.video.title, e.h.tags, e.video.author)
        } + byKey.second.map { (k, h) ->
            app.obsi.core.search.SearchItem(k, h.text, h.note, listOf(h.headline, h.about).filter { it.isNotBlank() }.joinToString("\n"), h.itemTitle, h.tags, h.place)
        }
    }
    val view = app.obsi.core.search.rememberClipSearch(query, pool)
    val shown = if (!searching) filtered else (view.strong + view.deep + view.near + view.loose).mapNotNull { byKey.first[it.item.id] }
    val groups = remember(shown, byVideo, oldest) {
        if (!byVideo) emptyList()
        else shown.groupBy { it.video.id }.values
            .let { gs -> if (order != null) gs.sortedBy { g -> order(g.first().video.id) } else gs.sortedByDescending { g -> g.maxOf { it.stamp } } }
            .let { if (oldest) it.reversed() else it }
            .map { g -> g.sortedBy { it.h.startSec } }
    }
    val flat = remember(shown, oldest) {
        val byTime = compareBy<Entry> { it.stamp }
        shown.sortedWith((if (oldest) byTime else byTime.reversed()).thenBy { it.h.startSec })
    }

    val othersShown = if (searching) emptyList() else othersFiltered

    // Selection: hold a card to start, tap cards to add or take away, Back to stop.
    val chosen = remember(all, selected) { all.filter { it.key in selected } }
    val selecting = selected.isNotEmpty()
    androidx.activity.compose.BackHandler(enabled = selecting) { selected = emptySet() }
    // A highlight deleted elsewhere drops out of the selection.
    LaunchedEffect(all) { if (selecting) selected = selected.intersect(all.map { it.key }.toSet()) }

    // A new search or filter starts at the top.
    val list = rememberLazyListState()
    OnChanged("$query|$onlyNotes|$colors|$byVideo|$oldest|$tagSel|$bookSel|$memOnly") { list.scrollToItem(0) }

    fun openAt(e: Entry) = onOpen(e.video.id, e.h)
    // Share as a card: the card editor, with the source's name, author and place.
    val sharer = rememberQuoteShare()
    fun shareCard(e: Entry) = sharer.card(QuoteShares.ofHighlight(e.h, e.video.title, e.video.author, place(e.video, e.h), e.video.id))
    fun quote(e: Entry) = quoteText(e.words, if (oneVideo && e.video.title.isBlank()) "" else e.video.title, place(e.video, e.h))

    fun copyText(text: String, label: String = "Copied.") {
        val cm = ctx.getSystemService(android.content.ClipboardManager::class.java)
        cm?.setPrimaryClip(android.content.ClipData.newPlainText("highlight", text))
        scope.launch { snackbar.showSnackbar(label) }
    }
    fun copy(e: Entry, asQuote: Boolean) = copyText(if (asQuote) quote(e) else e.words)

    fun delete(es: List<Entry>) {
        if (es.isEmpty()) return
        es.forEach { onRemove(it.video.id, it.h) }
        selected = emptySet()
        scope.launch {
            val r = snackbar.showSnackbar(
                if (es.size == 1) "Highlight deleted" else "${es.size} highlights deleted",
                actionLabel = "Undo", duration = androidx.compose.material3.SnackbarDuration.Short,
            )
            if (r == SnackbarResult.ActionPerformed) es.forEach { onRestore(it.video.id, it.h) }
        }
    }

    fun memorize(es: List<Entry>, on: Boolean) {
        val r = reviews ?: return
        if (es.isEmpty()) return
        r.chooseAll(es.map { it.h.id }, on)
        selected = emptySet()
        scope.launch {
            snackbar.showSnackbar(
                if (on) (if (es.size == 1) "Added to Review" else "${es.size} added to Review")
                else (if (es.size == 1) "Taken out of Review" else "${es.size} taken out of Review"),
            )
        }
    }

    fun edit(es: List<Entry>, change: (Highlight) -> Highlight) {
        val f = onEdit ?: return
        es.forEach { e -> f(e.video.id, e.h.id, change) }
    }

    // For: the note you write these highlights are for (WritingFor). The note picker, for one card or the selection.
    val settingsNow = LocalSettings.current
    var forPick by remember { mutableStateOf<List<Entry>?>(null) }
    val forVault = settingsNow.linkedVault(settingsNow.vault) ?: settingsNow.vaultFolders.keys.firstOrNull()
    fun forName(tag: String) = WritingFor.nameFor(tag, settingsNow.writingFor)
    /** Saves [es] For the note at [path], or for none, with Undo that puts each one's For tag back, and only that. */
    fun saveFor(es: List<Entry>, path: String?) {
        val f = onEdit ?: return
        if (es.isEmpty()) return
        val before = es.map { it to WritingFor.of(it.h.tags) }
        val was = es.firstNotNullOfOrNull { WritingFor.of(it.h.tags) }
        edit(es) { h -> h.copy(tags = if (path == null) WritingFor.clear(h.tags) else WritingFor.set(h.tags, path)) }
        if (path != null) host?.settings?.update { s -> s.copy(writingFor = WritingFor.remember(s.writingFor, path)) }
        selected = emptySet()
        scope.launch {
            val said = when {
                path == null -> "Not for ${was?.let(::forName).orEmpty()}"
                es.size == 1 -> "For ${WritingFor.noteName(path)}"
                else -> "${es.size} highlights for ${WritingFor.noteName(path)}"
            }
            val r = snackbar.showSnackbar(said, actionLabel = "Undo", duration = androidx.compose.material3.SnackbarDuration.Short)
            // Against the tags as they are now, so a tag added meanwhile stays.
            if (r == SnackbarResult.ActionPerformed) before.forEach { (e, wasFor) -> f(e.video.id, e.h.id, { h -> h.copy(tags = WritingFor.restore(h.tags, wasFor)) }) }
        }
    }
    if (forVault != null) forPick?.let { es ->
        OmniSheet(
            vault = forVault, title = if (es.size == 1) "For which note?" else "${es.size} highlights for which note?",
            kinds = setOf(OmniKind.Note),
            first = settingsNow.writingFor, outside = settingsNow.obsiFolder,
            onPick = { item -> forPick = null; saveFor(es, item.value) },
            onDismiss = { forPick = null },
        )
    }

    fun toggle(e: Entry) { selected = if (e.key in selected) selected - e.key else selected + e.key }
    fun startSelect(e: Entry) {
        haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
        toggle(e)
    }

    // What the export holds, made once per change and not on every frame: a choice can read a whole PDF for its pages.
    var exporting by remember { mutableStateOf<List<Entry>?>(null) }
    exporting?.let { only ->
        fun sources(list: List<Entry>) = list.groupBy { it.video.id }.values.map { es ->
            val v = es.first().video
            // In reading order, as in the book, not in the order they were made.
            app.obsi.core.data.Export.Source(v.title, v.author, v.url, highlights = es.map { it.h }.sortedBy { it.startSec }, place = { h -> place(v, h) }, page = { h -> page(v, h) })
        }
        val choices = remember(only, shown, all) {
            buildList {
                if (only.isNotEmpty()) add(ExportChoice("sel", "Selected", "Highlights", count = only.size, highlights = { sources(only) }))
                else {
                    if (shown.size != all.size) add(ExportChoice("shown", "These highlights", "Highlights", count = shown.size, highlights = { sources(shown) }))
                    add(ExportChoice("all", "All highlights", "Highlights", count = all.size, highlights = { sources(all) }))
                }
            }
        }
        ExportSheet("Export highlights", choices, onDismiss = { exporting = null })
    }

    finding?.let { f -> FindSourceSheet(f.video.id, f.h, onDismiss = { finding = null }) }

    // Save and share for one highlight, grown from the card's ⋮ that opened it.
    var saving by remember { mutableStateOf<Pair<Entry, SheetOrigin?>?>(null) }
    saving?.let { (e, from) ->
        val placeText = place(e.video, e.h)
        val title = app.obsi.core.export.HighlightExport.title(e.video.title, placeText)
        val options = remember(e.key, e.h) {
            val own = saveShare?.let { f -> runCatching { f(e.video, e.h) }.getOrDefault(emptyList()) }.orEmpty()
            val ids = own.map { it.id }.toSet()
            own + app.obsi.core.export.HighlightExport.options(e.video, e.h, placeText).filter { it.id !in ids }
        }
        app.obsi.core.export.ExportSheet(title = title, options = options, onDismiss = { saving = null }, origin = from)
    }

    sheet?.let { open ->
        val state = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true)
        SmoothSheet(onDismissRequest = { sheet = null }, sheetState = state) {
            when (open) {
                is LibSheet.Note -> NotePanel(open.e.h.note, onSave = { t -> edit(listOf(open.e)) { it.copy(note = t) }; sheet = null })
                is LibSheet.Actions -> Column(
                    Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val e = open.e
                    SheetHeader("Highlight", e.video.title.ifBlank { null })
                    GroupCard {
                        ListRow(Icons.Rounded.CheckCircle, "Select") { sheet = null; toggle(e) }
                    }
                    GroupCard {
                        if (reviews != null) {
                            val on = memorized(e.h)
                            ListRow(Icons.Rounded.Style, if (on) "Stop memorizing" else "Memorize") { sheet = null; memorize(listOf(e), !on) }
                        }
                        if (onEdit != null) {
                            ListRow(Icons.Rounded.Notes, if (e.h.note.isBlank()) "Add a note" else "Edit note") { sheet = LibSheet.Note(e) }
                            ListRow(Icons.Rounded.Tag, "Tags") { sheet = LibSheet.Tags(listOf(e)) }
                            ListRow(Icons.Rounded.Palette, "Colour") { sheet = LibSheet.Colour(listOf(e)) }
                            if (forVault != null) {
                                val forNow = WritingFor.of(e.h.tags)
                                if (forNow != null) ListRow(Icons.Rounded.EditNote, "Not for ${forName(forNow)}") { sheet = null; saveFor(listOf(e), null) }
                                ListRow(Icons.Rounded.EditNote, if (forNow != null) "For another note" else "For a note") { sheet = null; forPick = listOf(e) }
                            }
                        }
                        ListRow(Icons.Rounded.ContentCopy, "Copy") { sheet = null; copy(e, false) }
                        ListRow(Icons.Rounded.FormatQuote, "Copy as a quote") { sheet = null; copy(e, true) }
                        if (e.h.text.isNotBlank()) ListRow(Icons.Rounded.TravelExplore, "Find the source") { sheet = null; finding = e }
                        ListRow(Icons.Rounded.Image, "Share as a card") { sheet = null; shareCard(e) }
                        ListRow(Icons.Rounded.IosShare, "Share as text") { sheet = null; shareText(ctx, quote(e)) }
                        ListRow(Icons.Rounded.Download, "Save and share") { sheet = null; saving = e to null }
                        ListRow(Icons.Rounded.Delete, "Delete", MaterialTheme.colorScheme.error) { sheet = null; delete(listOf(e)) }
                    }
                }
                is LibSheet.Tags -> {
                    val one = open.es.singleOrNull()
                    TagsPanel(
                        if (one != null) "Tags" else "Add tags to ${open.es.size}",
                        initial = one?.h?.tags.orEmpty(), known = knownTags,
                        onDone = { picked ->
                            if (one != null) edit(listOf(one)) { it.copy(tags = picked) }
                            else if (picked.isNotEmpty()) edit(open.es) { h -> h.copy(tags = h.tags + picked.filter { t -> h.tags.none { it.equals(t, true) } }) }
                            if (picked.isNotEmpty()) host?.let { hh -> hh.settings.update { s -> s.copy(recentTags = (picked + s.recentTags).distinct().take(40)) } }
                            if (one == null) selected = emptySet()
                            sheet = null
                        },
                    )
                }
                is LibSheet.Colour -> Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 20.dp, end = 20.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SheetHeader(if (open.es.size == 1) "Colour" else "Colour of ${open.es.size}")
                    val first = open.es.first().h
                    ColourPicker(first.color, first.text, Modifier.fillMaxWidth()) { i ->
                        edit(open.es) { it.copy(color = i) }
                        if (open.es.size > 1) selected = emptySet()
                        sheet = null
                    }
                }
                LibSheet.Books -> MultiPickPanel(
                    "Show ${app.obsi.core.Brand.nouns}",
                    items = remember(all) {
                        all.groupBy { it.video.id }.values.sortedByDescending { g -> g.maxOf { it.stamp } }.map { g ->
                            val v = g.first().video
                            PickItem(v.id, v.title.ifBlank { "Untitled" }, v.author, tag = "${g.size}")
                        }
                    },
                    picked = bookSel, onChange = { bookSel = it }, onDone = { sheet = null },
                    placeholder = "Find a ${app.obsi.core.Brand.noun}",
                )
                LibSheet.TagFilter -> MultiPickPanel(
                    "Show tags",
                    items = tagCounts.map { (t, n) -> PickItem(t, "#$t", "$n") },
                    picked = tagSel, onChange = { tagSel = it }, onDone = { sheet = null },
                    placeholder = "Find a tag",
                )
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            if (selecting) SelectionBar(
                count = chosen.size,
                onClose = { selected = emptySet() },
                onDelete = { delete(chosen) },
                // All and None in the bar, as in Save and share. None leaves one picked, so you stay picking.
                allPicked = chosen.size >= shown.size,
                onAll = {
                    selected = if (chosen.size >= shown.size) chosen.take(1).map { it.key }.toSet() else shown.map { it.key }.toSet()
                },
                menu = { close ->
                    if (reviews != null) {
                        if (chosen.any { !memorized(it.h) }) MenuItem(text = { Text("Memorize") }, onClick = { close(); memorize(chosen, true) })
                        if (chosen.any { memorized(it.h) }) MenuItem(text = { Text("Stop memorizing") }, onClick = { close(); memorize(chosen, false) })
                    }
                    if (onEdit != null) {
                        MenuItem(text = { Text("Add tags") }, onClick = { close(); sheet = LibSheet.Tags(chosen) })
                        if (forVault != null) MenuItem(text = { Text("For a note") }, onClick = { close(); forPick = chosen })
                        MenuItem(text = { Text("Colour") }, onClick = { close(); sheet = LibSheet.Colour(chosen) })
                    }
                    MenuItem(text = { Text("Copy") }, onClick = { close(); copyText(chosen.joinToString("\n\n") { quote(it) }); selected = emptySet() })
                    MenuItem(text = { Text("Share") }, onClick = { close(); shareText(ctx, chosen.joinToString("\n\n") { quote(it) }) })
                    if (canExport) MenuItem(text = { Text("Export") }, onClick = { close(); exporting = chosen })
                },
            ) else Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        when {
                            all.isEmpty() -> "Nothing yet"
                            shown.size == all.size -> "${all.size} in ${app.obsi.core.Brand.count(videos.count { it.highlights.isNotEmpty() })}"
                            else -> "${shown.size} of ${all.size}"
                        },
                        style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant,
                    )
                }
                if (canExport && all.isNotEmpty()) IconButton(onClick = { exporting = emptyList() }) { Icon(Icons.Rounded.IosShare, "Export highlights") }
            }
            SearchField(query, { query = it }, "Search words, notes and " + app.obsi.core.Brand.nouns)

            // How to read, then what to keep. One line, scrolls sideways.
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                // The chip that is on flips the order. The other one switches to it and keeps the order.
                item("n") {
                    FilterChip(
                        selected = !byVideo, onClick = { if (byVideo) byVideo = false else oldest = !oldest },
                        label = { Text(if (oldest) "Oldest" else "Newest") },
                    )
                }
                if (!oneVideo) item("v") {
                    FilterChip(
                        selected = byVideo, onClick = { if (byVideo) oldest = !oldest else byVideo = true },
                        label = { Text(if (byVideo && oldest) "By ${app.obsi.core.Brand.noun}, oldest" else "By ${app.obsi.core.Brand.noun}") },
                    )
                }
                if (!oneVideo) item("book") {
                    val one = bookSel.singleOrNull()?.let { id -> videos.firstOrNull { it.id == id }?.title }
                    FilterChip(
                        selected = bookSel.isNotEmpty(), onClick = { sheet = LibSheet.Books },
                        label = {
                            Text(
                                when {
                                    bookSel.isEmpty() -> app.obsi.core.Brand.noun.replaceFirstChar { it.uppercase() }
                                    one != null -> one
                                    else -> app.obsi.core.Brand.count(bookSel.size)
                                },
                                Modifier.widthIn(max = 180.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        },
                        trailingIcon = { Icon(Icons.Rounded.ArrowDropDown, null, Modifier.size(18.dp)) },
                    )
                }
                if (tagCounts.isNotEmpty() || tagSel.isNotEmpty()) item("tags") {
                    FilterChip(
                        selected = tagSel.isNotEmpty(), onClick = { sheet = LibSheet.TagFilter },
                        label = {
                            Text(
                                when (tagSel.size) {
                                    0 -> "Tags"
                                    1 -> "#" + tagSel.first()
                                    else -> "#" + tagSel.first() + " +" + (tagSel.size - 1)
                                },
                                Modifier.widthIn(max = 180.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        },
                        trailingIcon = { Icon(Icons.Rounded.ArrowDropDown, null, Modifier.size(18.dp)) },
                    )
                }
                if (others.isNotEmpty()) item("apps") {
                    FilterChip(selected = allApps, onClick = { allApps = !allApps }, label = { Text("All apps") })
                }
                item("notes") {
                    FilterChip(
                        selected = onlyNotes, onClick = { onlyNotes = !onlyNotes }, label = { Text("With notes") },
                    )
                }
                if (reviews != null && (memOnly || all.any { memorized(it.h) })) item("mem") {
                    FilterChip(selected = memOnly, onClick = { memOnly = !memOnly }, label = { Text("Memorizing") })
                }
                items(HighlightColors.indices.toList(), key = { "c$it" }) { i ->
                    val on = i in colors
                    val c = Color(HighlightColors[i].ui)
                    val names = LocalSettings.current.colourNames
                    // A colour you named shows its word beside the dot, so "disagree" is one tap away.
                    val own = ColourNames.own(names, i)
                    Row(
                        Modifier.height(36.dp).clip(RoundedCornerShape(18.dp))
                            .clickable(onClickLabel = ColourNames.label(names, i)) { colors = if (on) colors - i else colors + i }
                            .padding(end = if (own != null) 10.dp else 0.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                            Box(
                                Modifier.size(if (on) 24.dp else 18.dp).clip(CircleShape).background(c)
                                    .then(if (on) Modifier.border(2.dp, scheme.onSurface, CircleShape) else Modifier),
                            )
                        }
                        if (own != null) Text(own, style = MaterialTheme.typography.labelLarge, color = if (on) scheme.onSurface else scheme.onSurfaceVariant, maxLines = 1)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))

            @Composable
            fun Card(e: Entry, showSource: Boolean) = HighlightCard(
                e, tokens, showSource = showSource, placeText = place(e.video, e.h),
                onOpen = { if (selecting) toggle(e) else openAt(e) },
                onLongPress = { toggle(e) },
                selecting = selecting, isSelected = e.key in selected,
                onCopy = { copy(e, it) }, onShare = { shareText(ctx, quote(e)) }, onShareCard = { shareCard(e) },
                onDelete = { delete(listOf(e)) },
                memorized = if (reviews != null) memorized(e.h) else null,
                onMemorize = { memorize(listOf(e), !memorized(e.h)) },
                onEditNote = if (onEdit != null) ({ sheet = LibSheet.Note(e) }) else null,
                onTags = if (onEdit != null) ({ sheet = LibSheet.Tags(listOf(e)) }) else null,
                onFor = if (onEdit != null && forVault != null) ({ forPick = listOf(e) }) else null,
                onColour = if (onEdit != null) ({ sheet = LibSheet.Colour(listOf(e)) }) else null,
                onPickColour = if (onEdit != null) ({ i -> edit(listOf(e)) { it.copy(color = i) } }) else null,
                context = context?.let { f -> suspend { f(e.video, e.h) } },
                onFindSource = if (e.h.text.isNotBlank()) ({ finding = e }) else null,
                onSaveShare = { from -> saving = e to from },
            )

            if (searching && view.empty && all.isNotEmpty()) {
                SearchEmpty(view, onClear = { query = "" })
            } else if (searching) LazyColumn(
                Modifier.weight(1f), state = list,
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                searchSections(view, card = { hit ->
                    val e = byKey.first[hit.item.id]
                    val o = byKey.second[hit.item.id]
                    if (e != null) Card(e, !oneVideo)
                    else if (o != null) Surface(shape = RoundedCornerShape(18.dp), color = scheme.surfaceContainer) { OtherHighlightRow(o) }
                })
            } else if (shown.isEmpty() && othersShown.isEmpty()) {
                Text(
                    if (all.isEmpty()) emptyHint
                    else "Nothing matches. Clear the search or a filter.",
                    Modifier.padding(horizontal = 28.dp, vertical = 32.dp),
                    style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant,
                )
                if (all.isNotEmpty() && (query.isNotBlank() || onlyNotes || colors.isNotEmpty() || tagSel.isNotEmpty() || bookSel.isNotEmpty() || memOnly)) TextButton(
                    onClick = { query = ""; onlyNotes = false; colors = emptySet(); tagSel = emptySet(); bookSel = emptySet(); memOnly = false }, modifier = Modifier.padding(horizontal = 16.dp),
                ) { Text("Clear search and filters") }
            } else LazyColumn(
                Modifier.weight(1f), state = list,
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (byVideo) groups.forEach { g ->
                    val v = g.first().video
                    item("g" + v.id) {
                        GroupHeader(
                            v.title, g.size,
                            allMemorized = if (reviews != null) g.all { memorized(it.h) } else null,
                            onMemorizeAll = { on -> memorize(g, on) },
                            onSelectAll = { selected = selected + g.map { it.key } },
                        )
                    }
                    items(g, key = { "h" + it.h.id }) { e -> Card(e, false) }
                } else items(flat, key = { "h" + it.h.id }) { e -> Card(e, !oneVideo) }
                if (!selecting) otherHighlights(othersShown)
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp))
    }
}

/** The top bar while cards are selected: how many, Delete, and the rest in ⋮. */
@Composable
private fun SelectionBar(
    count: Int, onClose: () -> Unit, onDelete: () -> Unit, allPicked: Boolean, onAll: () -> Unit,
    menu: @Composable androidx.compose.foundation.layout.ColumnScope.(close: () -> Unit) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onClose) { Icon(Icons.Rounded.Close, "Stop picking") }
        Text("$count picked", Modifier.weight(1f).padding(start = 4.dp), style = MaterialTheme.typography.titleLarge)
        TextButton(onClick = onAll) { Text(if (allPicked) "None" else "All") }
        IconButton(onClick = onDelete) { Icon(Icons.Rounded.Delete, "Delete") }
        Box {
            IconButton(onClick = { open = true }) { Icon(Icons.Rounded.MoreVert, "More") }
            DrawerMenu(expanded = open, onDismissRequest = { open = false }) { menu { open = false } }
        }
    }
}

/** A source's name over its highlights, when they are shown by source, with Memorize all in its ⋮. */
@Composable
private fun GroupHeader(title: String, count: Int, allMemorized: Boolean?, onMemorizeAll: (Boolean) -> Unit, onSelectAll: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(top = 6.dp, start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.width(12.dp))
        Text("$count", style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
        Box {
            IconButton(onClick = { open = true }, Modifier.size(40.dp)) { Icon(Icons.Rounded.MoreVert, "More for $title", tint = scheme.onSurfaceVariant) }
            DrawerMenu(expanded = open, onDismissRequest = { open = false }) {
                if (allMemorized == false) MenuItem(text = { Text("Memorize all") }, onClick = { open = false; onMemorizeAll(true) })
                if (allMemorized == true) MenuItem(text = { Text("Stop memorizing all") }, onClick = { open = false; onMemorizeAll(false) })
                MenuItem(text = { Text("Select all") }, onClick = { open = false; onSelectAll() })
            }
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun HighlightCard(
    e: Entry,
    tokens: List<String>,
    showSource: Boolean,
    placeText: String,
    onOpen: () -> Unit,
    onLongPress: () -> Unit,
    selecting: Boolean,
    isSelected: Boolean,
    onCopy: (asQuote: Boolean) -> Unit,
    onShare: () -> Unit,
    onShareCard: () -> Unit,
    onDelete: () -> Unit,
    /** Null: no Memorize in the menu. */
    memorized: Boolean?,
    onMemorize: () -> Unit,
    onEditNote: (() -> Unit)?,
    onTags: (() -> Unit)?,
    onColour: (() -> Unit)?,
    /** Picks the note you write that this highlight is For. Null hides it. */
    onFor: (() -> Unit)? = null,
    /** A tap on the colour bar re-colours it at once. Null: the bar is only a bar. */
    onPickColour: ((Int) -> Unit)? = null,
    context: (suspend () -> Pair<String, String>?)? = null,
    /** Looks up who first said it. Null hides Find the source. */
    onFindSource: (() -> Unit)? = null,
    /** Opens Save and share for this highlight, growing from the ⋮ it is given. Null hides it. */
    onSaveShare: ((SheetOrigin) -> Unit)? = null,
) {
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    val scheme = MaterialTheme.colorScheme
    // The words around it, read when Context is tapped. Shown faint above and below the highlight.
    var around by remember(e.h.id) { mutableStateOf<Pair<String, String>?>(null) }
    var aroundOpen by remember(e.h.id) { mutableStateOf(false) }
    var aroundMissing by remember(e.h.id) { mutableStateOf(false) }
    val cardScope = rememberCoroutineScope()
    val tone = HighlightColors.getOrNull(e.h.color)?.ui?.let { Color(it) } ?: scheme.primary
    var expanded by remember(e.h.id) { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val long = e.h.text.length > 240
    val shape = RoundedCornerShape(22.dp)
    Surface(
        // Picked: the one accent tint, no outline (docs/design-system.md, "Picked and on").
        shape = shape, color = if (isSelected) selectedFill() else scheme.surfaceContainer,
        border = if (isSelected) null else BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.5f)),
        // A hold opens the card's options (the same menu as its ⋮), as a hold on a row does everywhere. While
        // picking, a hold ticks it like a tap.
        modifier = Modifier.clip(shape).combinedClickable(
            onClick = onOpen,
            onLongClick = {
                if (selecting) onLongPress()
                else { haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress); menu = true }
            },
            onLongClickLabel = if (selecting) "Select" else "Options",
        ),
    ) {
        Row(Modifier.height(IntrinsicSize.Min)) {
            if (onPickColour != null && !selecting) ColourStrip(e.h.color, onPickColour)
            else Box(Modifier.width(5.dp).fillMaxHeight().background(tone))
            Column(Modifier.weight(1f).padding(start = if (onPickColour != null && !selecting) 5.dp else 16.dp, top = 14.dp, end = 4.dp, bottom = 6.dp)) {
                val faint = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily(Font(CoreR.font.newsreader)), fontSize = 16.sp, lineHeight = 23.sp)
                if (aroundOpen) around?.first?.takeIf { it.isNotBlank() }?.let { b ->
                    Text(b, style = faint, color = scheme.onSurfaceVariant.copy(alpha = 0.75f), modifier = Modifier.padding(end = 12.dp, bottom = 6.dp))
                }
                if (e.h.text.isNotBlank()) Text(
                    found(e.h.text, tokens, scheme.primary),
                    style = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily(Font(CoreR.font.newsreader)), fontSize = 18.sp, lineHeight = 26.sp),
                    maxLines = if (expanded) Int.MAX_VALUE else 6, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(end = 12.dp),
                )
                QuoteSourceLine(e.h, Modifier.padding(top = 4.dp, end = 12.dp))
                if (aroundOpen) around?.second?.takeIf { it.isNotBlank() }?.let { a ->
                    Text(a, style = faint, color = scheme.onSurfaceVariant.copy(alpha = 0.75f), modifier = Modifier.padding(end = 12.dp, top = 6.dp))
                }
                if (!selecting) Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    if (long) TextButton(onClick = { expanded = !expanded }, contentPadding = PaddingValues(0.dp), modifier = Modifier.height(32.dp)) {
                        Text(if (expanded) "Show less" else "Show more", style = MaterialTheme.typography.labelMedium)
                    }
                    if (context != null && e.h.text.isNotBlank() && !aroundMissing) TextButton(
                        onClick = {
                            if (aroundOpen) aroundOpen = false
                            else if (around != null) aroundOpen = true
                            else cardScope.launch {
                                val got = runCatching { context() }.getOrNull()
                                if (got == null) aroundMissing = true else { around = got; aroundOpen = true; expanded = true }
                            }
                        },
                        contentPadding = PaddingValues(0.dp), modifier = Modifier.height(32.dp),
                    ) {
                        Text(if (aroundOpen) "Hide text around" else "Text around", style = MaterialTheme.typography.labelMedium)
                    }
                }
                if (e.h.note.isNotBlank()) Text(
                    found(e.h.note, tokens, scheme.primary),
                    style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = if (e.h.text.isNotBlank()) 8.dp else 0.dp, end = 12.dp),
                )
                HighlightAbout(e.video.id, e.h, Modifier.padding(top = 8.dp, end = 12.dp), all = e.video.highlights, lines = 2, quiet = true)
                // The note it is For reads as "For My essay", not as a tag.
                val recentFor = LocalSettings.current.writingFor
                if (e.h.tags.isNotEmpty()) Text(
                    e.h.tags.joinToString("  ") { if (WritingFor.isForTag(it)) "For " + WritingFor.nameFor(it, recentFor) else "#$it" },
                    style = MaterialTheme.typography.labelMedium, color = scheme.primary,
                    modifier = Modifier.padding(top = 8.dp, end = 12.dp),
                )
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        listOfNotNull(
                            ColourNames.own(LocalSettings.current.colourNames, e.h.color),
                            e.video.title.takeIf { showSource },
                            placeText.takeIf { it.isNotBlank() },
                        ).joinToString("  ·  "),
                        Modifier.weight(1f).padding(vertical = 8.dp),
                        style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    if (memorized == true) Icon(Icons.Rounded.Style, "Memorizing", Modifier.size(16.dp), tint = scheme.onSurfaceVariant)
                    if (selecting) Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                        if (isSelected) Icon(Icons.Rounded.CheckCircle, "Selected", tint = scheme.primary)
                        else Box(Modifier.size(20.dp).border(2.dp, scheme.outline, CircleShape))
                    } else Box {
                        val moreFrom = rememberSheetOrigin()
                        IconButton(onClick = { menu = true }, Modifier.size(40.dp).sheetOrigin(moreFrom)) { Icon(Icons.Rounded.MoreVert, "More", tint = scheme.onSurfaceVariant) }
                        DrawerMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            if (memorized != null) MenuItem(text = { Text(if (memorized) "Stop memorizing" else "Memorize") }, onClick = { menu = false; onMemorize() })
                            onEditNote?.let { f -> MenuItem(text = { Text(if (e.h.note.isBlank()) "Add a note" else "Edit note") }, onClick = { menu = false; f() }) }
                            onTags?.let { f -> MenuItem(text = { Text("Tags") }, onClick = { menu = false; f() }) }
                            onFor?.let { f -> MenuItem(text = { Text(if (WritingFor.of(e.h.tags) != null) "For another note" else "For a note") }, onClick = { menu = false; f() }) }
                            onColour?.let { f -> MenuItem(text = { Text("Colour") }, onClick = { menu = false; f() }) }
                            MenuItem(text = { Text("Copy") }, onClick = { menu = false; onCopy(false) })
                            MenuItem(text = { Text("Copy as a quote") }, onClick = { menu = false; onCopy(true) })
                            onFindSource?.let { f -> MenuItem(text = { Text("Find the source") }, onClick = { menu = false; f() }) }
                            MenuItem(text = { Text("Share as a card") }, onClick = { menu = false; onShareCard() })
                            MenuItem(text = { Text("Share as text") }, onClick = { menu = false; onShare() })
                            onSaveShare?.let { f -> MenuItem(text = { Text("Save and share…") }, onClick = { menu = false; f(moreFrom) }) }
                            MenuItem(text = { Text("Delete", color = scheme.error) }, onClick = { menu = false; onDelete() })
                            MenuDivider()
                            MenuItem(text = { Text("Select several") }, leadingIcon = { Icon(Icons.Rounded.CheckCircle, null) }, onClick = { menu = false; onLongPress() })
                        }
                    }
                }
            }
        }
    }
}

/** [text] with every typed word marked, so you can see why it matched. */
private fun found(text: String, tokens: List<String>, color: Color): AnnotatedString {
    return buildAnnotatedString {
        append(text)
        // [[Note links]] in your notes, in the accent colour.
        var open = text.indexOf("[[")
        while (open >= 0) {
            val close = text.indexOf("]]", open + 2)
            if (close < 0) break
            addStyle(SpanStyle(color = color), open, close + 2)
            open = text.indexOf("[[", close + 2)
        }
        for (t in tokens) {
            var i = text.indexOf(t, 0, ignoreCase = true)
            while (i >= 0) {
                addStyle(SpanStyle(color = color, fontWeight = FontWeight.Bold, background = color.copy(alpha = 0.16f)), i, i + t.length)
                i = text.indexOf(t, i + t.length, ignoreCase = true)
            }
        }
    }
}
