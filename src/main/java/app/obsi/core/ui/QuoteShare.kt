package app.obsi.core.ui

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image as Picture
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.FormatAlignLeft
import androidx.compose.material.icons.automirrored.rounded.Notes
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FormatAlignCenter
import androidx.compose.material.icons.rounded.FormatQuote
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Tag
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import app.obsi.core.Brand
import app.obsi.core.ObsiApp
import app.obsi.core.ObsiHost
import app.obsi.core.R as CoreR
import app.obsi.core.data.Highlight
import app.obsi.core.movie.Movie
import app.obsi.core.movie.MovieShelf
import app.obsi.core.movie.Movies
import app.obsi.core.movie.Tmdb
import app.obsi.core.movie.movieTime
import app.obsi.core.obsidian.Sender
import app.obsi.core.source.SourceFinder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * One way to share a quote or a highlight, in every Obsi app. Hold a quote: a sheet with Share as a card,
 * Share as text, Copy, and what else the quote allows (Find the source, Note, Tags, Delete). Share as a
 * card opens the card editor: a large live preview of the exact picture that is sent, and under it rows of
 * swatches for the background, the text, what shows and the shape.
 *
 * Use: `val share = rememberQuoteShare()` once on a screen, then `share.menu(q, actions)` or `share.card(q)`.
 */

/** What a held quote can do besides sharing. Each one left null is not offered. */
class QuoteActions(
    /** The note now, for the Note step. */
    val note: String? = null,
    val onNote: ((String) -> Unit)? = null,
    /** The tags now, for the Tags step. */
    val tags: List<String>? = null,
    val onTags: ((List<String>) -> Unit)? = null,
    /** The item id and highlight for Find the source. */
    val findSource: Pair<String, Highlight>? = null,
    val onDelete: (() -> Unit)? = null,
    /** Puts it back after Delete, from the Undo that shows then. Null: the screen shows its own Undo. */
    val onUndo: (() -> Unit)? = null,
    /** Opens it in its own app, at its place. For a quote shown away from it, like the Highlight widget's. */
    val onOpen: (() -> Unit)? = null,
    /** The Review row's words, like "Review · 4 due", and what it opens. */
    val review: String? = null,
    val onReview: (() -> Unit)? = null,
)

/** Opens the quote sheets of one screen. Made by [rememberQuoteShare]. */
@Stable
class QuoteSharer internal constructor() {
    internal var open by mutableStateOf<QuoteOpen?>(null)
    internal var finding by mutableStateOf<Pair<String, Highlight>?>(null)
    internal var undo by mutableStateOf<QuoteUndo?>(null)

    /** The hold menu for [q]. */
    fun menu(q: QuoteShare, actions: QuoteActions = QuoteActions()) { open = QuoteOpen(q, actions, card = false) }

    /** True while a sheet of this sharer is up. */
    val busy: Boolean get() = open != null || finding != null

    /** Straight to the card editor for [q]. */
    fun card(q: QuoteShare) { open = QuoteOpen(q, QuoteActions(), card = true) }
}

internal class QuoteOpen(val q: QuoteShare, val actions: QuoteActions, val card: Boolean)
internal class QuoteUndo(val stamp: Long, val run: () -> Unit)

/** The quote sheets for this screen. Call once; it shows whatever [QuoteSharer.menu] or [QuoteSharer.card] opened. */
@Composable
fun rememberQuoteShare(): QuoteSharer {
    val s = remember { QuoteSharer() }
    s.open?.let { o ->
        key(o) {
            QuoteSheet(
                o, onDismiss = { if (s.open === o) s.open = null },
                onFind = { f -> s.open = null; s.finding = f },
                onDeleted = { undo -> s.open = null; if (undo != null) s.undo = QuoteUndo(System.nanoTime(), undo) },
            )
        }
    }
    s.finding?.let { (id, h) -> FindSourceSheet(id, h, onDismiss = { s.finding = null }) }
    s.undo?.let { u -> key(u.stamp) { UndoPill(u, onGone = { if (s.undo === u) s.undo = null }) } }
    return s
}

/** Ready-made quotes for the apps' own things. */
object QuoteShares {
    private fun posterUrl(path: String): String = if (path.startsWith("/")) Tmdb.poster(path, "w500") else path

    /** Who said it, when Find the source is sure and it is not just the film or item itself. */
    private fun sureSpeaker(h: Highlight, notThis: String): String =
        h.source?.takeIf { it.certain && it.name.isNotBlank() && !it.name.equals(notThis.trim(), ignoreCase = true) }?.name.orEmpty()

    private fun yearLine(year: Int, m: Movie?): String = listOfNotNull(
        year.takeIf { it > 0 }?.toString(),
        m?.takeIf { it.show && it.season > 0 }?.let { "S${it.season} E${it.episode}" },
    ).joinToString(" \u00B7 ")

    /** A quote saved while watching [m]. */
    fun ofMovie(m: Movie, h: Highlight): QuoteShare = QuoteShare(
        text = h.text, title = m.title, year = yearLine(m.year, m), speaker = sureSpeaker(h, m.title),
        time = if (h.startSec >= 0) movieTime(h.startSec) else "", imageUrl = posterUrl(m.film?.poster.orEmpty()),
    )

    /** A line of [m]'s words that is not saved, from the live words. */
    fun ofLine(m: Movie, text: String, atSec: Double = -1.0): QuoteShare =
        ofMovie(m, Highlight(id = "", startSec = atSec, endSec = atSec, text = text))

    /** A quote on a film's page: the film [i], from the watch [m]. */
    fun ofFilm(i: MovieShelf.Item, m: Movie?, h: Highlight): QuoteShare = QuoteShare(
        text = h.text, title = i.title, year = yearLine(i.year, m), speaker = sureSpeaker(h, i.title),
        time = if (h.startSec >= 0) movieTime(h.startSec) else "",
        imageUrl = posterUrl(i.poster.ifBlank { m?.film?.poster.orEmpty() }),
    )

    /** Note, Tags and Delete (with Undo) for a quote saved in the movie [movieId]. */
    fun movieActions(context: Context, movieId: String, h: Highlight): QuoteActions {
        val c = context.applicationContext
        val st = Movies.store(c)
        fun change(f: (List<Highlight>) -> List<Highlight>) {
            // NoteKeeper sees the change and brings the note up to date, as for any highlight.
            st.edit(movieId) { x -> x.copy(quotes = f(x.quotes)) }
        }
        return QuoteActions(
            note = h.note, onNote = { t -> change { l -> l.map { if (it.id == h.id) it.copy(note = t) else it } } },
            tags = h.tags, onTags = { t -> change { l -> l.map { if (it.id == h.id) it.copy(tags = t) else it } } },
            onDelete = { change { l -> l.filterNot { it.id == h.id } } },
            onUndo = { change { l -> if (l.any { it.id == h.id }) l else l + h } },
        )
    }

    /** A YouTube video's picture, when [id] is a video id. */
    fun youTubePicture(id: String): String =
        if (Regex("[A-Za-z0-9_-]{11}").matches(id)) "https://i.ytimg.com/vi/$id/hqdefault.jpg" else ""

    /**
     * A highlight in a video, article, book or lesson. [title], [author] and [place] are what the screen
     * knows; [itemId] finds the video's picture in ObsiTube.
     */
    fun ofHighlight(h: Highlight, title: String, author: String = "", place: String = "", itemId: String = "", videoId: String = ""): QuoteShare =
        QuoteShare(
            text = h.text.ifBlank { h.note }, title = title,
            speaker = sureSpeaker(h, title).ifBlank { author.trim() },
            time = place,
            imageUrl = youTubePicture(videoId.ifBlank { if (Brand.app == ObsiApp.Tube) itemId else "" }),
        )

    /** A highlight, with its title and author looked up from the app by [itemId]. For screens that only know the id. */
    suspend fun ofHighlight(itemId: String, h: Highlight): QuoteShare = withContext(Dispatchers.IO) {
        val item = runCatching { SourceFinder.host?.items()?.firstOrNull { it.id == itemId } }.getOrNull()
        val timed = if (item != null) item.kind == "video" || item.kind == "lesson" else Brand.app.timed
        ofHighlight(
            h, item?.title.orEmpty(), item?.author.orEmpty(),
            place = if (timed && h.startSec >= 0) movieTime(h.startSec) else "",
            itemId = itemId, videoId = item?.videoId.orEmpty(),
        )
    }
}

/** The last card style, per app. */
object QuoteCardPrefs {
    private fun prefs(c: Context) = c.getSharedPreferences("obsi_quote_card", Context.MODE_PRIVATE)
    fun load(c: Context): CardStyle = CardStyle.decode(runCatching { prefs(c).getString("style", null) }.getOrNull())
    fun save(c: Context, s: CardStyle) { runCatching { prefs(c).edit().putString("style", s.encode()).apply() } }
}

private enum class QuotePage { Card, Note, Tags }

@Composable
private fun QuoteSheet(o: QuoteOpen, onDismiss: () -> Unit, onFind: (Pair<String, Highlight>) -> Unit, onDeleted: ((() -> Unit)?) -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var page by remember { mutableStateOf(if (o.card) QuotePage.Card else null) }
    // Slides away first, then is gone.
    fun close() { scope.launch { runCatching { state.hide() } }.invokeOnCompletion { onDismiss() } }
    SmoothSheet(onDismissRequest = onDismiss, sheetState = state) {
        SheetPages(page, onBack = { if (o.card) close() else page = null }) { p ->
            when (p) {
                null -> QuoteMenu(o, onPage = { page = it }, close = ::close, onFind = onFind, onDeleted = onDeleted)
                QuotePage.Card -> CardEditor(o.q, onBack = if (o.card) null else ({ page = null }))
                QuotePage.Note -> NotePanel(o.actions.note.orEmpty(), onSave = { o.actions.onNote?.invoke(it); close() }, onBack = { page = null })
                QuotePage.Tags -> {
                    val host = LocalContext.current.applicationContext as? ObsiHost
                    TagsPanel(
                        "Tags", o.actions.tags.orEmpty(), host?.recentTags?.value.orEmpty(),
                        onDone = { o.actions.onTags?.invoke(it); close() }, onBack = { page = null },
                    )
                }
            }
        }
    }
}

/** The hold menu: the quote, then what you can do with it. */
@Composable
private fun QuoteMenu(
    o: QuoteOpen, onPage: (QuotePage) -> Unit, close: () -> Unit,
    onFind: (Pair<String, Highlight>) -> Unit, onDeleted: ((() -> Unit)?) -> Unit,
) {
    val ctx = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val q = o.q
    val a = o.actions
    Column(
        Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = Space.gutter).padding(bottom = Space.l),
        verticalArrangement = Arrangement.spacedBy(Space.m),
    ) {
        Column(Modifier.padding(horizontal = Space.xs)) {
            Text(
                "\u201C${q.words}\u201D", style = MaterialTheme.typography.titleMedium.copy(fontStyle = FontStyle.Italic),
                maxLines = 5, overflow = TextOverflow.Ellipsis,
            )
            val from = listOf(q.speaker, q.titleLine, q.time).filter { it.isNotBlank() }.joinToString(" \u00B7 ")
            if (from.isNotBlank()) Text(
                from, Modifier.padding(top = Space.xs), style = MaterialTheme.typography.labelMedium,
                color = scheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        GroupCard {
            ListRow(Icons.Rounded.Image, "Share as a card") { onPage(QuotePage.Card) }
            ListRow(Icons.Rounded.IosShare, "Share as text") { shareText(ctx, q.asText(), q.title); close() }
            ListRow(Icons.Rounded.ContentCopy, "Copy") { Sender.copy(ctx, q.words); close() }
        }
        if (a.onOpen != null || a.onReview != null) GroupCard {
            a.onOpen?.let { go -> ListRow(Icons.AutoMirrored.Rounded.OpenInNew, "Open where it is") { go(); close() } }
            a.onReview?.let { go -> ListRow(Icons.Rounded.Replay, a.review ?: "Review") { go(); close() } }
        }
        val find = a.findSource?.takeIf { SourceFinder.host != null }
        if (find != null || a.onNote != null || a.onTags != null) GroupCard {
            if (find != null) ListRow(Icons.Rounded.TravelExplore, "Find the source") { onFind(find) }
            if (a.onNote != null) ListRow(Icons.AutoMirrored.Rounded.Notes, if (a.note.isNullOrBlank()) "Add a note" else "Edit note") { onPage(QuotePage.Note) }
            if (a.onTags != null) ListRow(Icons.Rounded.Tag, "Tags") { onPage(QuotePage.Tags) }
        }
        a.onDelete?.let { del ->
            GroupCard { ListRow(Icons.Rounded.Delete, "Delete", scheme.error) { del(); onDeleted(a.onUndo) } }
        }
    }
}

/** "Quote deleted · Undo", rising from the bottom for a few seconds after a Delete. */
@Composable
private fun UndoPill(u: QuoteUndo, onGone: () -> Unit) {
    val seen = remember { MutableTransitionState(false).apply { targetState = true } }
    LaunchedEffect(u.stamp) { delay(5000); seen.targetState = false; delay(300); onGone() }
    val lift = with(LocalDensity.current) { 96.dp.roundToPx() }
    Popup(alignment = Alignment.BottomCenter, offset = IntOffset(0, -lift), properties = PopupProperties(focusable = false)) {
        AnimatedVisibility(seen, enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.inverseSurface, contentColor = MaterialTheme.colorScheme.inverseOnSurface) {
                Row(Modifier.padding(start = Space.xl, end = Space.s), verticalAlignment = Alignment.CenterVertically) {
                    Text("Quote deleted", style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.width(Space.m))
                    TextButton(onClick = { u.run(); seen.targetState = false }) {
                        Text("Undo", color = MaterialTheme.colorScheme.inversePrimary)
                    }
                }
            }
        }
    }
}

/**
 * The card editor: the picture as it will be sent, large, and under it the choices as rows of swatches.
 * Every change redraws the preview with the same drawing as the shared picture, only at half size.
 */
@Composable
private fun CardEditor(q: QuoteShare, onBack: (() -> Unit)?) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme
    val theme = scheme.primary.toArgb()
    var style by remember { mutableStateOf(QuoteCardPrefs.load(ctx)) }
    var art by remember(q.imageUrl) { mutableStateOf<CardArt?>(null) }
    LaunchedEffect(q.imageUrl) { art = QuoteCardArt.load(ctx, q.imageUrl) }
    var preview by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(art, style, q, theme) {
        val a = art ?: return@LaunchedEffect
        // While the slider moves, only the last position is drawn.
        if (preview != null) delay(24)
        preview = withContext(Dispatchers.Default) { QuoteCardArt.render(q, style, a, theme, QuoteCardArt.PREVIEW_WIDTH).asImageBitmap() }
    }
    var busy by remember { mutableStateOf(false) }
    var said by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(said) { if (said != null) { delay(2500); said = null } }
    fun change(f: (CardStyle) -> CardStyle) { style = f(style); QuoteCardPrefs.save(ctx, style) }
    // The full-size picture, drawn off the main thread, then handed on.
    fun full(then: suspend (Bitmap) -> Unit) {
        val a = art ?: return
        if (busy) return
        busy = true
        scope.launch {
            try {
                val b = withContext(Dispatchers.Default) { QuoteCardArt.render(q, style, a, theme) }
                then(b)
            } finally { busy = false }
        }
    }

    val screenH = LocalConfiguration.current.screenHeightDp
    Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
        SheetHeader("Share as a card", onBack = onBack)

        // The preview grows up out of the row that opened it, and takes each new shape smoothly.
        val grow = remember { Animatable(0.88f) }
        LaunchedEffect(Unit) { grow.animateTo(1f, spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow)) }
        val ratio by animateFloatAsState(style.shape.ratio, spring(stiffness = Spring.StiffnessMediumLow), label = "card shape")
        Box(
            Modifier.fillMaxWidth().height((screenH * 0.42f).dp).padding(horizontal = Space.gutter, vertical = Space.s),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier.fillMaxHeight().aspectRatio(ratio, matchHeightConstraintsFirst = true)
                    .graphicsLayer {
                        scaleX = grow.value; scaleY = grow.value
                        transformOrigin = TransformOrigin(0.5f, 1f)
                    }
                    .clip(RoundedCornerShape(Radius.thumb))
                    .background(scheme.surfaceContainerHighest),
            ) {
                preview?.let { Picture(it, "Card preview", Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            }
        }

        Column(
            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = Space.gutter),
            verticalArrangement = Arrangement.spacedBy(Space.xs),
        ) {
            GroupLabel("Background")
            BackgroundRow(style, art, theme) { id -> change { it.copy(background = id) } }

            GroupLabel("Text", Modifier.padding(top = Space.s))
            TextRow(style, change = { f -> change(f) }, slide = { f -> style = f(style) }, slideDone = { QuoteCardPrefs.save(ctx, style) })

            // Only what this quote has: no Speaker chip when nobody is known.
            val shows = buildList {
                if (q.titleLine.isNotBlank()) add(ShowChip("Title", style.showTitle) { it.copy(showTitle = !it.showTitle) })
                if (q.speaker.isNotBlank()) add(ShowChip("Speaker", style.showSpeaker) { it.copy(showSpeaker = !it.showSpeaker) })
                if (q.time.isNotBlank()) add(ShowChip(if (q.time.contains(':')) "Time" else "Place", style.showTime) { it.copy(showTime = !it.showTime) })
                add(ShowChip(Brand.name, style.showWordmark) { it.copy(showWordmark = !it.showWordmark) })
            }
            GroupLabel("Show", Modifier.padding(top = Space.s))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                shows.forEach { c -> FilterChip(selected = c.on, onClick = { change(c.flip) }, label = { Text(c.label) }) }
            }

            GroupLabel("Shape", Modifier.padding(top = Space.s))
            Row(horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                CardShape.entries.forEach { sh ->
                    Swatch(style.shape == sh, sh.label, onClick = { change { it.copy(shape = sh) } }) {
                        val w = if (sh.ratio >= 1f) 28.dp else (28 * sh.ratio / (9f / 16f) * 0.75f).dp
                        Box(Modifier.width(w).aspectRatio(sh.ratio).border(2.dp, scheme.onSurfaceVariant, RoundedCornerShape(4.dp)))
                    }
                }
            }
            Spacer(Modifier.height(Space.s))
        }

        Column(Modifier.padding(horizontal = Space.gutter).padding(top = Space.s, bottom = Space.m), verticalArrangement = Arrangement.spacedBy(Space.s)) {
            PillButton("Share", { full { b -> QuoteCardArt.share(ctx, b, q) } }, enabled = art != null && !busy)
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                PillButton("Save to photos", {
                    full { b -> said = if (QuoteCardArt.saveToPhotos(ctx, b, q)) "Saved to Photos." else "Could not save it." }
                }, Modifier.weight(1f), enabled = art != null && !busy, tone = PillTone.Quiet)
                PillButton("Copy image", {
                    full { b -> said = if (QuoteCardArt.copyImage(ctx, b, q)) "Copied." else "Could not copy it." }
                }, Modifier.weight(1f), enabled = art != null && !busy, tone = PillTone.Quiet)
            }
            AnimatedVisibility(said != null) { Caption(said.orEmpty(), Modifier.padding(top = 0.dp)) }
        }
    }
}

/** One chip under Show: its name, whether it is on, and how a tap changes the style. */
private class ShowChip(val label: String, val on: Boolean, val flip: (CardStyle) -> CardStyle)

/** A tile in a row of choices, with its name under it. The picked one has a ring. */
@Composable
private fun Swatch(selected: Boolean, label: String, onClick: () -> Unit, fill: Modifier = Modifier, content: @Composable BoxScope.() -> Unit = {}) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(Radius.tile)
    val ring by animateFloatAsState(if (selected) 1f else 0f, label = "swatch ring")
    Column(Modifier.width(64.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(56.dp)
                .border((1 + ring * 1.5f).dp, if (selected) scheme.onSurface else scheme.outlineVariant, shape)
                .padding(if (selected) 4.dp else 0.dp)
                .clip(RoundedCornerShape(if (selected) Radius.thumb else Radius.tile))
                .then(fill)
                .clickable(onClickLabel = label, onClick = onClick),
            contentAlignment = Alignment.Center, content = content,
        )
        Text(
            label, Modifier.padding(top = Space.xs), style = MaterialTheme.typography.labelSmall,
            color = if (selected) scheme.onSurface else scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun BackgroundRow(style: CardStyle, art: CardArt?, theme: Int, onPick: (String) -> Unit) {
    fun paint(fill: CardFill): Modifier = when (fill) {
        CardFill.Picture -> Modifier
        is CardFill.Paint -> Modifier.background(Brush.linearGradient(listOf(Color(fill.top), Color(fill.bottom))))
    }
    val blurred = remember(art) { art?.blurred?.asImageBitmap() }
    val palette = art?.palette.orEmpty()
    // What is picked, as it will draw: a blur kept from a film shows as the colour it falls back to.
    val ids = buildList {
        if (blurred != null) add(CardBackgrounds.BLUR)
        palette.indices.forEach { add(CardBackgrounds.poster(it)) }
        add(CardBackgrounds.THEME)
        CardBackgrounds.presets.forEach { add(it.id) }
        add(CardBackgrounds.LIGHT)
        add(CardBackgrounds.DARK)
    }
    val picked = style.background.takeIf { it in ids } ?: when {
        palette.isNotEmpty() -> CardBackgrounds.poster(0)
        else -> CardBackgrounds.DARK
    }
    LazyRow(horizontalArrangement = Arrangement.spacedBy(Space.xs), contentPadding = PaddingValues(end = Space.l)) {
        items(ids, key = { it }) { id ->
            val label = when {
                id == CardBackgrounds.BLUR -> "Blur"
                CardBackgrounds.posterIndex(id) != null -> if (Brand.app == ObsiApp.Tube || Brand.app == ObsiApp.Learn) "Picture" else "Poster"
                id == CardBackgrounds.THEME -> "App"
                id == CardBackgrounds.LIGHT -> "Light"
                id == CardBackgrounds.DARK -> "Dark"
                else -> CardBackgrounds.presets.firstOrNull { it.id == id }?.label.orEmpty()
            }
            val fill = CardBackgrounds.resolve(id, blurred != null, palette, theme)
            Swatch(picked == id, label, onClick = { onPick(id) }, fill = paint(fill)) {
                if (fill == CardFill.Picture && blurred != null) {
                    Picture(blurred, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)))
                }
            }
        }
    }
}

@Composable
private fun TextRow(
    style: CardStyle, change: ((CardStyle) -> CardStyle) -> Unit,
    slide: ((CardStyle) -> CardStyle) -> Unit, slideDone: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val families = remember {
        mapOf(
            CardFont.Serif to FontFamily(Font(CoreR.font.newsreader)),
            CardFont.Sans to FontFamily(Font(CoreR.font.atkinson_regular)),
            CardFont.Display to FontFamily(Font(CoreR.font.bricolage)),
            CardFont.Mono to FontFamily.Monospace,
        )
    }
    LazyRow(horizontalArrangement = Arrangement.spacedBy(Space.xs), contentPadding = PaddingValues(end = Space.l)) {
        items(CardFont.entries, key = { it.id }) { f ->
            Swatch(style.font == f, f.label, onClick = { change { it.copy(font = f) } }, fill = Modifier.background(scheme.surfaceContainerHigh)) {
                Text("Aa", style = MaterialTheme.typography.titleLarge.copy(fontFamily = families[f], fontSize = 22.sp))
            }
        }
        item("left") {
            Swatch(!style.centred, "Left", onClick = { change { it.copy(centred = false) } }, fill = Modifier.background(scheme.surfaceContainerHigh)) {
                Icon(Icons.AutoMirrored.Rounded.FormatAlignLeft, null)
            }
        }
        item("centre") {
            Swatch(style.centred, "Centre", onClick = { change { it.copy(centred = true) } }, fill = Modifier.background(scheme.surfaceContainerHigh)) {
                Icon(Icons.Rounded.FormatAlignCenter, null)
            }
        }
        item("marks") {
            Swatch(style.marks, "Marks", onClick = { change { it.copy(marks = !it.marks) } }, fill = Modifier.background(scheme.surfaceContainerHigh)) {
                Icon(Icons.Rounded.FormatQuote, null, tint = if (style.marks) scheme.onSurface else scheme.outline)
            }
        }
    }
    Row(Modifier.fillMaxWidth().padding(top = Space.xs), verticalAlignment = Alignment.CenterVertically) {
        Text("A", style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
        // The preview redraws as it moves; the choice is kept when the finger lifts.
        Slider(
            value = style.size, onValueChange = { v -> slide { it.copy(size = v) } }, onValueChangeFinished = slideDone,
            modifier = Modifier.weight(1f).padding(horizontal = Space.s),
        )
        Text("A", style = MaterialTheme.typography.titleLarge, color = scheme.onSurfaceVariant)
    }
}
