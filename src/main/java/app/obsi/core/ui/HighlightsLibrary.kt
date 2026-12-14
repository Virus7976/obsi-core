package app.obsi.core.ui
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
import androidx.compose.material.icons.rounded.IosShare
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
)

/** One highlight with the video it belongs to. */
private class Entry(val video: HighlightSource, val h: Highlight) {
    /** Newer first. Highlights from before dates were kept fall back to when the video was added. */
    val stamp: Long get() = maxOf(h.createdAt, video.addedAt)
    val words: String get() = h.text.ifBlank { h.note }
}

/**
 * Every highlight you ever made, in one place. Search it, narrow it by colour or by notes,
 * and read it newest first or video by video. A tap opens the video at that spot.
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
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    val intSet = androidx.compose.runtime.saveable.listSaver<Set<Int>, Int>({ it.toList() }, { it.toSet() })
    val textSet = androidx.compose.runtime.saveable.listSaver<Set<String>, String>({ it.toList() }, { it.toSet() })
    var query by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var byVideo by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var oldest by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var onlyNotes by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var colors by androidx.compose.runtime.saveable.rememberSaveable(stateSaver = intSet) { mutableStateOf(setOf<Int>()) }
    var tagSel by androidx.compose.runtime.saveable.rememberSaveable(stateSaver = textSet) { mutableStateOf(setOf<String>()) }

    val all = remember(videos) {
        videos.flatMap { v -> v.highlights.map { Entry(v, it) } }.filter { it.h.text.isNotBlank() || it.h.note.isNotBlank() }
    }
    // With one video the title on every card says nothing, and sorting by video has nothing to sort.
    val oneVideo = remember(all) { all.map { it.video.id }.distinct().size <= 1 }
    val tokens = remember(query) { query.trim().split(' ').filter { it.isNotEmpty() } }
    val tagCounts = remember(all) { all.flatMap { it.h.tags }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(12).map { it.key } }
    val filtered = remember(all, onlyNotes, colors, tagSel) {
        all.filter { e ->
            (colors.isEmpty() || e.h.color in colors) &&
                (tagSel.isEmpty() || e.h.tags.any { t -> tagSel.any { it.equals(t, true) } }) &&
                (!onlyNotes || e.h.note.isNotBlank())
        }
    }
    // Highlights from ObsiRead and Obsi Bible, when they are on this phone.
    val others = rememberOtherHighlights()
    var allApps by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(true) }
    val othersFiltered = remember(others, allApps, onlyNotes, tagSel, colors) {
        if (!allApps || colors.isNotEmpty()) emptyList()
        else others.filter { (!onlyNotes || it.note.isNotBlank()) && tagSel.all { t -> t in it.tags } }
    }
    // Search works as in the Clips plugin: close word matches, AI's finds, close in meaning, loose matches.
    val searching = query.isNotBlank()
    val byKey = remember(filtered, othersFiltered) {
        filtered.associateBy { "o:" + it.video.id + ":" + it.h.id } to othersFiltered.withIndex().associate { (i, h) -> "x:" + h.app.name + ":" + h.key.ifBlank { "$i" } + ":" + i to h }
    }
    val pool = remember(byKey) {
        byKey.first.map { (k, e) ->
            app.obsi.core.search.SearchItem(k, e.h.text, e.h.note, listOf(e.h.headline, e.h.about).filter { it.isNotBlank() }.joinToString("\n"), e.video.title, e.h.tags, e.video.author)
        } + byKey.second.map { (k, h) ->
            app.obsi.core.search.SearchItem(k, h.text, h.note, listOf(h.headline, h.about).filter { it.isNotBlank() }.joinToString("\n"), h.itemTitle, h.tags, h.place)
        }
    }
    val view = app.obsi.core.search.rememberClipSearch(query, pool)
    val shown = if (!searching) filtered else (view.strong + view.deep + view.near + view.loose).mapNotNull { byKey.first[it.item.id] }
    val groups = remember(shown, byVideo, oldest) {
        if (!byVideo) emptyList()
        else shown.groupBy { it.video.id }.values
            .sortedByDescending { g -> g.maxOf { it.stamp } }
            .let { if (oldest) it.reversed() else it }
            .map { g -> g.sortedBy { it.h.startSec } }
    }
    val flat = remember(shown, oldest) {
        val byTime = compareBy<Entry> { it.stamp }
        shown.sortedWith((if (oldest) byTime else byTime.reversed()).thenBy { it.h.startSec })
    }

    val othersShown = if (searching) emptyList() else othersFiltered

    // A new search or filter starts at the top.
    val list = rememberLazyListState()
    OnChanged("$query|$onlyNotes|$colors|$byVideo|$oldest|$tagSel") { list.scrollToItem(0) }

    fun openAt(e: Entry) = onOpen(e.video.id, e.h)

    fun copy(e: Entry, asQuote: Boolean) {
        val body = if (asQuote) "> ${e.words}\n— ${e.video.title}, ${place(e.video, e.h)}" else e.words
        val cm = ctx.getSystemService(android.content.ClipboardManager::class.java)
        cm?.setPrimaryClip(android.content.ClipData.newPlainText("highlight", body))
        scope.launch { snackbar.showSnackbar("Copied.") }
    }

    fun delete(e: Entry) {
        onRemove(e.video.id, e.h)
        scope.launch {
            val r = snackbar.showSnackbar("Highlight deleted", actionLabel = "Undo", duration = androidx.compose.material3.SnackbarDuration.Short)
            if (r == SnackbarResult.ActionPerformed) onRestore(e.video.id, e.h)
        }
    }

    var exporting by remember { mutableStateOf(false) }
    if (exporting) {
        fun sources(list: List<Entry>) = list.groupBy { it.video.id }.values.map { es ->
            val v = es.first().video
            app.obsi.core.data.Export.Source(v.title, v.author, highlights = es.map { it.h }, place = { h -> place(v, h) }, page = { h -> page(v, h) })
        }
        val choices = buildList {
            if (shown.size != all.size) add(ExportChoice("shown", "These highlights", "Highlights", count = shown.size, highlights = { sources(shown) }))
            add(ExportChoice("all", "All highlights", "Highlights", count = all.size, highlights = { sources(all) }))
        }
        ExportSheet("Export highlights", choices, onDismiss = { exporting = false })
    }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                Column(Modifier.weight(1f)) {
                    Text("Highlights", style = MaterialTheme.typography.titleLarge)
                    Text(
                        when {
                            all.isEmpty() -> "Nothing yet"
                            shown.size == all.size -> "${all.size} in ${app.obsi.core.Brand.count(videos.count { it.highlights.isNotEmpty() })}"
                            else -> "${shown.size} of ${all.size}"
                        },
                        style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant,
                    )
                }
                if (canExport && all.isNotEmpty()) IconButton(onClick = { exporting = true }) { Icon(Icons.Rounded.IosShare, "Export highlights") }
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
                if (others.isNotEmpty()) item("apps") {
                    FilterChip(selected = allApps, onClick = { allApps = !allApps }, label = { Text("All apps") })
                }
                item("notes") {
                    FilterChip(
                        selected = onlyNotes, onClick = { onlyNotes = !onlyNotes }, label = { Text("With notes") },
                    )
                }
                items(tagCounts, key = { "t$it" }) { t ->
                    FilterChip(
                        selected = t in tagSel, onClick = { tagSel = if (t in tagSel) tagSel - t else tagSel + t },
                        label = { Text("#$t") },
                    )
                }
                items(HighlightColors.indices.toList(), key = { "c$it" }) { i ->
                    val on = i in colors
                    val c = Color(HighlightColors[i].ui)
                    Box(
                        Modifier.size(36.dp).clip(CircleShape).clickable { colors = if (on) colors - i else colors + i },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier.size(if (on) 24.dp else 18.dp).clip(CircleShape).background(c)
                                .then(if (on) Modifier.border(2.dp, scheme.onSurface, CircleShape) else Modifier),
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))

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
                    if (e != null) HighlightCard(e, tokens, showSource = !oneVideo, placeText = place(e.video, e.h), onOpen = { openAt(e) }, onCopy = { copy(e, it) }, onDelete = { delete(e) }, context = context?.let { f -> suspend { f(e.video, e.h) } })
                    else if (o != null) Surface(shape = RoundedCornerShape(18.dp), color = scheme.surfaceContainer) { OtherHighlightRow(o) }
                })
            } else if (shown.isEmpty() && othersShown.isEmpty()) {
                Text(
                    if (all.isEmpty()) emptyHint
                    else "Nothing matches. Clear the search or a filter.",
                    Modifier.padding(horizontal = 28.dp, vertical = 32.dp),
                    style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant,
                )
                if (all.isNotEmpty() && (query.isNotBlank() || onlyNotes || colors.isNotEmpty() || tagSel.isNotEmpty())) TextButton(
                    onClick = { query = ""; onlyNotes = false; colors = emptySet(); tagSel = emptySet() }, modifier = Modifier.padding(horizontal = 16.dp),
                ) { Text("Clear search and filters") }
            } else LazyColumn(
                Modifier.weight(1f), state = list,
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (byVideo) groups.forEach { g ->
                    val v = g.first().video
                    item("g" + v.id) {
                        Row(Modifier.fillMaxWidth().padding(top = 14.dp, start = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(v.title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.width(12.dp))
                            Text("${g.size}", style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
                        }
                    }
                    items(g, key = { "h" + it.h.id }) { e ->
                        HighlightCard(e, tokens, showSource = false, placeText = place(e.video, e.h), onOpen = { openAt(e) }, onCopy = { copy(e, it) }, onDelete = { delete(e) }, context = context?.let { f -> suspend { f(e.video, e.h) } })
                    }
                } else items(flat, key = { "h" + it.h.id }) { e ->
                    HighlightCard(e, tokens, showSource = !oneVideo, placeText = place(e.video, e.h), onOpen = { openAt(e) }, onCopy = { copy(e, it) }, onDelete = { delete(e) }, context = context?.let { f -> suspend { f(e.video, e.h) } })
                }
                otherHighlights(othersShown)
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp))
    }
}

@Composable
private fun HighlightCard(
    e: Entry,
    tokens: List<String>,
    showSource: Boolean,
    placeText: String,
    onOpen: () -> Unit,
    onCopy: (asQuote: Boolean) -> Unit,
    onDelete: () -> Unit,
    context: (suspend () -> Pair<String, String>?)? = null,
) {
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
    Surface(
        onClick = onOpen, shape = RoundedCornerShape(22.dp), color = scheme.surfaceContainer,
        border = BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.5f)),
    ) {
        Row(Modifier.height(IntrinsicSize.Min)) {
            Box(Modifier.width(5.dp).fillMaxHeight().background(tone))
            Column(Modifier.weight(1f).padding(start = 16.dp, top = 14.dp, end = 4.dp, bottom = 6.dp)) {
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
                if (aroundOpen) around?.second?.takeIf { it.isNotBlank() }?.let { a ->
                    Text(a, style = faint, color = scheme.onSurfaceVariant.copy(alpha = 0.75f), modifier = Modifier.padding(end = 12.dp, top = 6.dp))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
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
                if (e.h.tags.isNotEmpty()) Text(
                    e.h.tags.joinToString("  ") { "#$it" },
                    style = MaterialTheme.typography.labelMedium, color = scheme.primary,
                    modifier = Modifier.padding(top = 8.dp, end = 12.dp),
                )
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        (if (showSource) e.video.title + "  ·  " else "") + placeText,
                        Modifier.weight(1f).padding(vertical = 8.dp),
                        style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Box {
                        IconButton(onClick = { menu = true }, Modifier.size(40.dp)) { Icon(Icons.Rounded.MoreVert, "More", tint = scheme.onSurfaceVariant) }
                        DrawerMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            MenuItem(text = { Text("Copy") }, onClick = { menu = false; onCopy(false) })
                            MenuItem(text = { Text("Copy as a quote") }, onClick = { menu = false; onCopy(true) })
                            app.obsi.core.link.VerseRefs.find(e.h.text + " " + e.h.note)?.let { v ->
                                val ctx = androidx.compose.ui.platform.LocalContext.current
                                MenuItem(text = { Text("Open $v") }, onClick = { menu = false; app.obsi.core.link.VerseRefs.open(ctx, v) })
                            }
                            MenuItem(text = { Text("Delete", color = scheme.error) }, onClick = { menu = false; onDelete() })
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
