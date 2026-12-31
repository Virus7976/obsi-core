@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package app.obsi.core.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.NoteAdd
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.obsi.core.Jobs
import app.obsi.core.ObsiHost
import app.obsi.core.link.ReelLink
import app.obsi.core.ai.HighlightContext
import app.obsi.core.data.Highlight
import app.obsi.core.data.HighlightColors
import app.obsi.core.movie.Movie
import app.obsi.core.movie.MovieMarker
import app.obsi.core.movie.MovieNote
import app.obsi.core.movie.MovieNotes
import app.obsi.core.movie.Movies
import app.obsi.core.movie.QuoteContext
import app.obsi.core.movie.movieTime
import app.obsi.core.obsidian.Sender
import app.obsi.core.obsidian.VaultNotes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * Film quotes, the same everywhere they show (a watch's page, the film's page, Home): one row shape with its
 * context under the words, a ⋮ menu and two swipes, and a quote page with the quote big, your note and tags, its
 * context as the vault note has it, and the lines around it in the film. The film's context state sits on the ⋮
 * that makes it (a ring while it runs), never on a pill of its own.
 */

// ---------- the film's context, live ----------

/** Where one film's context stands now, and how to make it. */
class FilmContext(
    val filmId: String,
    val stage: QuoteContext.Stage,
    /** What the job is doing now, like "Reading part 2". Empty when nothing runs. */
    val step: String,
    val progress: Float?,
    /** Why the last run failed. Empty unless [stage] is FAILED. */
    val error: String,
    /** "How these fit together" for the film, as markdown. Empty when none. */
    val overview: String,
    /** The context layout of the vault note ("box" or "text"), so the screen shows what the note has. */
    val style: String,
    private val run: () -> Unit,
) {
    /** What a tap on Make context says, or null when there is nothing to do. */
    val action: String? get() = QuoteContext.action(stage)
    val busy: Boolean get() = stage == QuoteContext.Stage.WORKING
    fun make() { if (action != null) run() }
}

/** The context of the film [movieId] is a watch of, followed live. [quotes]: all its quotes, so a change shows. */
@Composable
fun rememberFilmContext(movieId: String, quotes: List<Highlight>, hidden: Boolean = false): FilmContext {
    val ctx = LocalContext.current
    val filmId = remember(movieId, quotes.size) { MovieNotes.filmItemId(ctx, movieId) }
    val webs by HighlightContext.webs.collectAsState()
    val working by HighlightContext.working.collectAsState()
    val jobs by Jobs.all.collectAsState()
    val job = jobs.firstOrNull { it.tag == "web:$filmId" }
    // Read each time: AI can be set up in Settings and the screen comes back.
    // A private film gets no context: nothing of it goes to AI.
    val allowed = !hidden && HighlightContext.allowed(ctx)
    val status = remember(filmId, webs, working, quotes) { HighlightContext.status(filmId) }
    val failed = job?.state == Jobs.State.Failed
    val stage = if (job?.state == Jobs.State.Running) QuoteContext.Stage.WORKING else QuoteContext.stage(allowed, status, failed)
    val overview = remember(filmId, webs, quotes) { QuoteContext.overview(filmId, quotes) }
    val style = (ctx.applicationContext as? ObsiHost)?.settings?.value?.contextInNote?.takeIf { it != "off" } ?: "box"
    return FilmContext(
        filmId, stage,
        step = if (job?.state == Jobs.State.Running) job?.step.orEmpty() else "",
        progress = if (job?.state == Jobs.State.Running) job?.fraction else null,
        error = if (stage == QuoteContext.Stage.FAILED) job?.step.orEmpty() else "",
        overview = overview, style = style,
    ) {
        Jobs.dismiss("web:$filmId")
        HighlightContext.makeNow(ctx, filmId)
    }
}

// ---------- what a quote can do ----------

/** The things a quote's menu, swipes and page do, made once per screen. */
class QuoteHandlers internal constructor(
    val open: (Movie, Highlight) -> Unit,
    val edit: (Movie, Highlight) -> Unit,
    val note: (Movie, Highlight) -> Unit,
    val card: (Movie, Highlight) -> Unit,
    val copy: (Movie, Highlight) -> Unit,
    val delete: (Movie, Highlight) -> Unit,
    val openNote: (Movie) -> Unit,
    val say: (String) -> Unit,
)

/**
 * The quote actions for a screen. Notices (with Undo) go to [notices], drawn with [ObsiSnackbar]. [onOpen] opens
 * the quote page; [onDeleted] is told after a delete, so an open quote page can step away from it.
 */
@Composable
fun rememberQuoteHandlers(
    notices: SnackbarHostState,
    onOpen: (Movie, Highlight) -> Unit,
    onDeleted: (Movie, Highlight) -> Unit = { _, _ -> },
    noticeScope: CoroutineScope? = null,
): QuoteHandlers {
    val ctx = LocalContext.current
    // Notices run in the host's scope when given: a page that closes (a delete steps away) keeps its Undo.
    val own = rememberCoroutineScope()
    val scope = noticeScope ?: own
    val share = rememberQuoteShare(notices)
    // The latest callbacks: a page that steps to another quote keeps these handlers.
    val opener by androidx.compose.runtime.rememberUpdatedState(onOpen)
    val deleted by androidx.compose.runtime.rememberUpdatedState(onDeleted)
    var noting by remember { mutableStateOf<Pair<Movie, Highlight>?>(null) }
    noting?.let { (m, h) ->
        TextDialog("Note", h.note, onDone = { t -> editQuote(ctx, m.id, h.id) { it.copy(note = t.trim()) } }, onDismiss = { noting = null }, help = "Why this line?", lines = 3)
    }
    return remember(notices, share, scope) {
        QuoteHandlers(
            open = { m, h -> opener(m, h) },
            edit = { m, h -> share.menu(QuoteShares.ofMovie(m, h), QuoteShares.movieActions(ctx, m.id, h)) },
            note = { m, h -> noting = m to h },
            card = { m, h -> share.card(QuoteShares.ofMovie(m, h)) },
            copy = { m, h ->
                val all = MovieNote.watchesOf(Movies.store(ctx).movies.value, m.id).flatMap { it.quotes }
                Sender.copy(ctx, QuoteContext.shareText(h, filmLine(m, h), all))
                scope.launch { notices.currentSnackbarData?.dismiss(); notices.showSnackbar("Copied the quote") }
            },
            delete = { m, h ->
                val st = Movies.store(ctx)
                st.edit(m.id) { x -> x.copy(quotes = x.quotes.filterNot { it.id == h.id }) }
                deleted(m, h)
                scope.undoNotice(notices, "Quote deleted") {
                    st.edit(m.id) { x -> if (x.quotes.any { it.id == h.id }) x else x.copy(quotes = x.quotes + h) }
                }
            },
            openNote = { m -> openFilmNote(ctx, scope, m) { t -> scope.launch { notices.showSnackbar(t) } } },
            say = { t -> scope.launch { notices.currentSnackbarData?.dismiss(); notices.showSnackbar(t) } },
        )
    }
}

/** "Casablanca (1942) · 1:02:03", for a quote copied with its film. */
internal fun filmLine(m: Movie, h: Highlight): String = listOfNotNull(
    m.label.ifBlank { null }?.let { t -> if (m.year > 0 && !t.contains("(${m.year})")) "$t (${m.year})" else t },
    h.startSec.takeIf { it >= 0 }?.let { movieTime(it) },
).joinToString(" · ")

/** Changes one quote of the watch [movieId]. NoteKeeper sees it and brings the vault note up to date. */
internal fun editQuote(context: Context, movieId: String, quoteId: String, change: (Highlight) -> Highlight) {
    Movies.store(context).edit(movieId) { x -> x.copy(quotes = x.quotes.map { if (it.id == quoteId) change(it) else it }) }
}

/** The film's IMDb page, or null when its IMDb number is not known. */
internal fun imdbUrl(m: Movie): String? = (m.film?.imdbId?.ifBlank { null } ?: m.imdbId.ifBlank { null })?.let { "https://www.imdb.com/title/$it/" }

/**
 * Opens the film's one note in Obsidian, writing it first so it has every quote. With no vault linked, copies the
 * note instead. [say] gets what to tell you.
 */
internal fun openFilmNote(ctx: Context, scope: CoroutineScope, m: Movie, say: (String) -> Unit) {
    val s = (ctx.applicationContext as ObsiHost).settings.value
    if (VaultNotes.hasVault(s)) scope.launch {
        val err = withContext(Dispatchers.IO) { MovieMarker.writeNote(ctx, m.id) }
        if (err != null) { say(err); return@launch }
        val path = MovieNotes.notePath(ctx, m.id)
        if (path.isBlank()) say("This film has no note yet.")
        else if (!Sender.openNote(ctx, VaultNotes.vaultName(s), path)) say("Obsidian is not installed.")
    } else {
        val st = Movies.store(ctx)
        val film = MovieNote.combine(MovieNote.watchesOf(st.movies.value, m.id).ifEmpty { listOf(m) })
        val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(film.startedAt))
        Sender.copy(ctx, MovieNote.markdown(film, day, settings = s))
        say("No vault linked. Copied the note.")
    }
}

/**
 * Opens [m] in Reel, the Obsidian plugin, on its quotes tab when [quotes]. Sends every way Reel can find it:
 * its TMDB number, its IMDb number and its name with the year. Says so when Obsidian is not on the phone.
 */
internal fun openInReel(ctx: Context, m: Movie, quotes: Boolean = false) {
    val s = (ctx.applicationContext as ObsiHost).settings.value
    val link = ReelLink.build(
        vault = m.noteVault.ifBlank { VaultNotes.vaultName(s) },
        tmdbId = m.tmdbId, tv = m.show,
        imdbId = m.film?.imdbId?.ifBlank { null } ?: m.imdbId,
        title = m.title, year = m.year,
        tab = if (quotes) ReelLink.TAB_QUOTES else "",
    )
    if (!ReelLink.open(ctx, link)) android.widget.Toast.makeText(ctx, "Obsidian is not installed.", android.widget.Toast.LENGTH_SHORT).show()
}

// ---------- the ⋮ that carries the film's context state ----------

/**
 * A ⋮ button with its menu unrolling out of it. While [ring] is on, a thin ring round the button shows work it
 * started (filled to [progress] when known), so the state sits on the control, not on a badge.
 */
@Composable
fun RingMenuButton(
    ring: Boolean,
    progress: Float?,
    description: String = "More",
    content: @Composable ColumnScope.(close: () -> Unit) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        StateRing(visible = ring, progress = progress, diameter = 40.dp) {
            IconButton(onClick = { open = true }) { Icon(Icons.Rounded.MoreVert, if (ring) "$description. Making context" else description) }
        }
        DrawerMenu(open, { open = false }) { this.content { open = false } }
    }
}

/** The film rows of a menu: Make context (when it can), and the note. */
@Composable
fun ColumnScope.FilmContextItems(film: FilmContext, m: Movie, handlers: QuoteHandlers, close: () -> Unit) {
    film.action?.let { a ->
        MenuItem({ Text(a) }, { close(); film.make() }, leadingIcon = { Icon(Icons.Rounded.Hub, null) })
    }
    MenuItem({ Text("Open note in Obsidian") }, { close(); handlers.openNote(m) }, leadingIcon = { Icon(Icons.AutoMirrored.Rounded.OpenInNew, null) })
    val ctx = LocalContext.current
    MenuItem({ Text("Open in Reel") }, { close(); openInReel(ctx, m) }, leadingIcon = { Icon(Icons.Rounded.Movie, null) })
    MenuItem({ Text("Open quotes in Reel") }, { close(); openInReel(ctx, m, quotes = true) }, leadingIcon = { Icon(Icons.Rounded.Movie, null) })
}

// ---------- one quote in a list ----------

/**
 * One film quote: the words, its time and tags, your note, and its context headline and first lines once made.
 * Tap opens the quote page; ⋮ or a hold opens its menu. Pull right to make context (or write a note without AI),
 * pull left to delete, with Undo.
 */
@Composable
fun MovieQuoteRow(
    m: Movie,
    h: Highlight,
    film: FilmContext,
    handlers: QuoteHandlers,
    modifier: Modifier = Modifier,
) {
    val ctx = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    var menu by remember { mutableStateOf(false) }
    val canMake = film.action != null && h.text.isNotBlank()
    SwipeRow(
        start = if (canMake) SwipeAction(film.action!!, Icons.Rounded.Hub) { film.make() }
        else SwipeAction(if (h.note.isBlank()) "Add a note" else "Edit note", Icons.Rounded.NoteAdd) { handlers.note(m, h) },
        end = SwipeAction("Delete", Icons.Rounded.Delete) { handlers.delete(m, h) },
        modifier = modifier,
    ) {
        Surface(
            shape = RoundedCornerShape(Radius.group), color = scheme.surfaceContainer,
            modifier = Modifier.fillMaxWidth().padding(horizontal = Space.gutter, vertical = Space.xs),
        ) {
            Row(Modifier.holdable({ menu = true }) { handlers.open(m, h) }.padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 12.dp)) {
                Box(Modifier.padding(top = 7.dp).size(10.dp).clip(RoundedCornerShape(5.dp)).background(Color(HighlightColors.getOrElse(h.color) { HighlightColors[0] }.ui)))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f).animateContentSize()) {
                    if (h.text.isBlank()) Text(if (h.startSec >= 0) movieTime(h.startSec) else "Moment", style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = Tabular))
                    else Text(h.text, style = MaterialTheme.typography.bodyLarge, maxLines = 6, overflow = TextOverflow.Ellipsis)
                    val meta = listOfNotNull(
                        h.startSec.takeIf { it >= 0 && h.text.isNotBlank() }?.let { movieTime(it) },
                        QuoteContext.tagLine(h.tags).ifBlank { null },
                    ).joinToString("  ")
                    if (meta.isNotEmpty()) Text(meta, style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = Tabular), color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (h.note.isNotBlank()) Text(h.note, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    else if (h.text.isBlank()) Text("Tap to say why", Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
                    if (h.about.isNotBlank()) ContextPeek(h)
                    else if (film.busy && h.text.isNotBlank()) Text("Making context…", Modifier.padding(top = 6.dp), style = MaterialTheme.typography.labelMedium, color = scheme.primary)
                }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "Quote actions") }
                    DrawerMenu(menu, { menu = false }) {
                        QuoteMenuItems(m, h, film, handlers) { menu = false }
                    }
                }
            }
        }
    }
}

/** The menu of one quote. */
@Composable
fun ColumnScope.QuoteMenuItems(m: Movie, h: Highlight, film: FilmContext, handlers: QuoteHandlers, close: () -> Unit) {
    val ctx = LocalContext.current
    val vault = (ctx.applicationContext as ObsiHost).settings.value
    if (h.text.isNotBlank()) film.action?.let { a ->
        MenuItem({ Text(a) }, { close(); film.make() }, leadingIcon = { Icon(Icons.Rounded.Hub, null) })
    }
    MenuItem({ Text("Edit note and tags") }, { close(); handlers.edit(m, h) }, leadingIcon = { Icon(Icons.Rounded.Edit, null) })
    if (h.text.isNotBlank()) MenuItem({ Text("Share as a card") }, { close(); handlers.card(m, h) }, leadingIcon = { Icon(Icons.Rounded.Image, null) })
    MenuItem({ Text(if (h.about.isNotBlank()) "Copy with context" else "Copy") }, { close(); handlers.copy(m, h) }, leadingIcon = { Icon(Icons.Rounded.ContentCopy, null) })
    MenuItem(
        { Text(if (VaultNotes.hasVault(vault)) "Open in Obsidian" else "Copy the film's note") }, { close(); handlers.openNote(m) },
        leadingIcon = { Icon(Icons.AutoMirrored.Rounded.OpenInNew, null) },
    )
    MenuItem({ Text("Open quotes in Reel") }, { close(); openInReel(ctx, m, quotes = true) }, leadingIcon = { Icon(Icons.Rounded.Movie, null) })
    imdbUrl(m)?.let { u -> MenuItem({ Text("IMDb") }, { close(); openLink(ctx, u) }, leadingIcon = { Icon(Icons.Rounded.Movie, null) }) }
    MenuDivider()
    MenuItem(
        { Text("Delete", color = MaterialTheme.colorScheme.error) }, { close(); handlers.delete(m, h) },
        leadingIcon = { Icon(Icons.Rounded.Delete, null, tint = MaterialTheme.colorScheme.error) },
    )
}

/** The context of a quote in a list: its headline, then its first two lines, behind a thin line. */
@Composable
private fun ContextPeek(h: Highlight) {
    val scheme = MaterialTheme.colorScheme
    val (words, points) = remember(h.about) {
        val lines = h.about.trim().split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        lines.filterNot { it.startsWith("- ") || it.startsWith("• ") }.joinToString(" ") to lines.count { it.startsWith("- ") || it.startsWith("• ") }
    }
    Row(Modifier.padding(top = 8.dp).height(IntrinsicSize.Min)) {
        Box(Modifier.width(2.dp).fillMaxHeight().clip(RoundedCornerShape(1.dp)).background(scheme.secondary.copy(alpha = 0.5f)))
        Column(Modifier.padding(start = 10.dp)) {
            if (h.headline.isNotBlank()) Text(h.headline, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                words.ifBlank { if (points > 0) "$points points" else "" }, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Over the quotes of a film: the film's context state in the label's corner (tap to try again after a failure),
 * and "How these fit together" once made.
 */
@Composable
fun FilmQuotesHeader(count: Int, film: FilmContext, quotes: List<Highlight>, modifier: Modifier = Modifier) {
    val line = QuoteContext.line(film.stage, quotes)
    Column(modifier) {
        GroupLabel(
            if (count == 1) "1 quote" else "$count quotes",
            Modifier.padding(start = Space.gutter, end = Space.gutter, top = Space.m),
            trailing = when (film.stage) {
                QuoteContext.Stage.FAILED -> "Try context again"
                QuoteContext.Stage.CHANGED -> "Update context"
                else -> line.ifBlank { null }
            },
            onTrailing = if (film.stage == QuoteContext.Stage.FAILED || film.stage == QuoteContext.Stage.CHANGED) ({ film.make() }) else null,
        )
        if (film.busy) {
            val p = film.progress
            if (p != null) LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth().padding(horizontal = Space.gutter * 2, vertical = Space.xs))
            else LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = Space.gutter * 2, vertical = Space.xs))
        }
        if (film.overview.isNotBlank()) MarkdownText(film.overview, Modifier.padding(horizontal = Space.gutter, vertical = Space.s))
    }
}

// ---------- the quote page ----------

/** "movieId\nquoteId": which quote page is open, kept as one string so it lives through a turn of the phone. */
fun quoteKey(movieId: String, quoteId: String): String = movieId + "\n" + quoteId

/**
 * The quote page over a screen, when [open] (see [quoteKey]) names one. It slides in from the side, or appears
 * at once with "Remove animations" on. [onOpen] changes it: another quote, or null to close. [noticeScope] is the
 * host's scope (where [notices] is drawn): Undo notices run there, so they outlive the page that made them.
 */
@Composable
fun MovieQuoteLayer(open: String?, onOpen: (String?) -> Unit, notices: SnackbarHostState, noticeScope: CoroutineScope? = null) {
    val still = reduceMotion()
    if (open != null) BackHandler { onOpen(null) }
    AnimatedContent(
        targetState = open,
        contentKey = { it?.substringBefore('\n') },
        transitionSpec = {
            if (still) (fadeIn(snap()) togetherWith fadeOut(snap()))
            else {
                val move = tween<androidx.compose.ui.unit.IntOffset>(320, easing = CubicBezierEasing(0.2f, 0.9f, 0.1f, 1f))
                when {
                    initialState == null -> slideInHorizontally(move) { it } togetherWith fadeOut(tween(160))
                    targetState == null -> fadeIn(tween(160)) togetherWith slideOutHorizontally(move) { it }
                    else -> fadeIn(tween(160)) togetherWith fadeOut(tween(160))
                }.apply { targetContentZIndex = if (targetState == null) -1f else 1f }
            }
        },
        label = "quote",
    ) { key ->
        if (key != null) Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            MovieQuotePage(key.substringBefore('\n'), key.substringAfter('\n'), onOpen, notices, noticeScope)
        }
    }
}

/**
 * One quote, big, with all that is known about it: the film and the time, your note and tags, its context as the
 * vault note has it, and the lines around it in the film. Step to the quote before or after with the arrows or a
 * sideways swipe on the quote.
 */
@Composable
fun MovieQuotePage(movieId: String, quoteId: String, onOpen: (String?) -> Unit, notices: SnackbarHostState, noticeScope: CoroutineScope? = null) {
    val ctx = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val movies by Movies.store(ctx).movies.collectAsState()
    val watches = remember(movies, movieId) { MovieNote.watchesOf(movies, movieId).ifEmpty { movies.filter { it.id == movieId } } }
    // Every quote of the film, each with the watch that holds it.
    val pool = remember(watches) { watches.flatMap { w -> w.quotes.map { w to it } }.distinctBy { it.second.id } }
    val all = remember(pool) { pool.map { it.second } }
    val here = pool.firstOrNull { it.second.id == quoteId }
    if (here == null) {
        // Deleted, here or elsewhere: back to the list.
        androidx.compose.runtime.LaunchedEffect(Unit) { onOpen(null) }
        return
    }
    val (m, h) = here
    val hidden = watches.any { PrivateMovies.isPrivate(it) }
    val film = rememberFilmContext(m.id, all, hidden)
    val (prev, next) = remember(all, quoteId) { QuoteContext.neighbours(all, quoteId) }
    fun go(id: String?) { val w = pool.firstOrNull { it.second.id == id }?.first ?: return; onOpen(quoteKey(w.id, id!!)) }
    val handlers = rememberQuoteHandlers(
        notices, onOpen = { w, q -> onOpen(quoteKey(w.id, q.id)) },
        onDeleted = { _, _ -> if (next != null) go(next) else if (prev != null) go(prev) else onOpen(null) },
        noticeScope = noticeScope,
    )
    val order = remember(all) { all.filterNot { it.picture && it.text.isBlank() }.sortedBy { app.obsi.core.movie.quoteOrder(it.startSec) } }
    val place = order.indexOfFirst { it.id == quoteId }
    val cues by produceState(emptyList<app.obsi.core.data.Cue>(), m.id, m.subs, m.shiftSec) {
        value = withContext(Dispatchers.IO) { runCatching { MovieMarker.cues(ctx, m.id) }.getOrDefault(emptyList()) }
    }
    // Undo of a reshaped line runs in the host's scope: closing the page must not take the notice with it.
    val ownScope = rememberCoroutineScope()
    val pageScope = noticeScope ?: ownScope
    var wider by remember(quoteId) { mutableIntStateOf(0) }
    val scene = remember(cues, h, m.shiftSec, wider) { QuoteContext.scene(cues, h, m.shiftSec, before = 3 + wider, after = 3 + wider) }

    // On a tablet or a phone on its side, the page keeps a reading width in the middle.
    Column(Modifier.fillMaxSize().statusBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        SheetHeader(
            m.label, if (place >= 0 && order.size > 1) "Quote ${place + 1} of ${order.size}" else null,
            onBack = { onOpen(null) }, modifier = Modifier.padding(end = Space.xs),
            trailing = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { go(prev) }, enabled = prev != null) { Icon(Icons.Rounded.ChevronLeft, "Quote before") }
                    IconButton(onClick = { go(next) }, enabled = next != null) { Icon(Icons.Rounded.ChevronRight, "Quote after") }
                    RingMenuButton(film.busy, film.progress, "Quote actions") { close -> QuoteMenuItems(m, h, film, handlers, close) }
                }
            },
        )
        LazyColumn(Modifier.fillMaxHeight().widthIn(max = 720.dp).fillMaxWidth(), contentPadding = PaddingValues(start = Space.gutter, end = Space.gutter, bottom = Space.xxl)) {
            item("card") {
                QuoteCard(
                    m, h,
                    Modifier.swipeStep(
                        back = prev?.let { p -> StepAction("Quote before") { go(p) } },
                        next = next?.let { n -> StepAction("Quote after") { go(n) } },
                    ),
                    onClick = { if (h.text.isNotBlank()) handlers.card(m, h) },
                )
            }
            item("note") {
                Column(Modifier.padding(top = Space.l), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                    GroupLabel("Your note", trailing = if (h.note.isNotBlank()) "Edit" else null, onTrailing = { handlers.note(m, h) })
                    if (h.note.isBlank()) GroupCard { ListRow(Icons.Rounded.NoteAdd, "Add a note") { handlers.note(m, h) } }
                    else Text(
                        h.note, Modifier.fillMaxWidth().clip(RoundedCornerShape(Radius.tile)).clickable(onClickLabel = "Edit note") { handlers.note(m, h) }.padding(Space.xs),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    val tags = QuoteContext.tagLine(h.tags)
                    Text(
                        tags.ifBlank { "Add tags" },
                        Modifier.clip(RoundedCornerShape(50)).clickable(onClickLabel = "Edit tags") { handlers.edit(m, h) }.padding(horizontal = Space.xs, vertical = Space.xs),
                        style = MaterialTheme.typography.labelLarge, color = if (tags.isBlank()) scheme.onSurfaceVariant else scheme.primary,
                    )
                }
            }
            item("context") { QuoteContextBlock(m, h, all, film, onLink = { q -> go(q.id) }) }
            if (scene.isNotEmpty()) item("scene") {
                Column(Modifier.padding(top = Space.l)) {
                    GroupLabel("In the film", trailing = if (wider < 12 && (scene.first().atSec > 0 || scene.size >= 7)) "Show more" else null, onTrailing = { wider += 6 })
                    if (h.text.isNotBlank()) Text(
                        "Tap the line before or after to add it to the quote.", Modifier.padding(start = Space.xs, bottom = Space.xs),
                        style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
                    )
                    GroupCard {
                        Column(Modifier.padding(vertical = Space.s)) {
                            scene.forEachIndexed { k, l ->
                                // Caught mid-sentence: tap the line before or after to take it in, or an end line to let it go.
                                val label = if (h.text.isBlank()) null else QuoteContext.reshapeLabel(scene, k)
                                val tap = if (label == null) Modifier else Modifier.clickable(onClickLabel = label) {
                                    val changed = QuoteContext.reshape(scene, h, k)
                                    if (changed == null) handlers.say("This quote has your own words, so it stays as it is.")
                                    else {
                                        editQuote(ctx, m.id, h.id) { changed }
                                        pageScope.undoNotice(notices, if (label == "Add to the quote") "Line added" else "Line taken out") {
                                            editQuote(ctx, m.id, h.id) { h }
                                        }
                                    }
                                }
                                Row(Modifier.fillMaxWidth().then(tap).padding(horizontal = Space.l, vertical = 6.dp)) {
                                    Text(movieTime(l.atSec), Modifier.widthIn(min = 64.dp), style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = Tabular), color = scheme.onSurfaceVariant)
                                    Text(
                                        l.text, Modifier.weight(1f),
                                        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = if (l.inQuote) FontWeight.SemiBold else FontWeight.Normal),
                                        color = if (l.inQuote) scheme.onSurface else scheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The quote, big: a colour edge, the words, and the film with its poster and the time. Tap for a card to share. */
@Composable
private fun QuoteCard(m: Movie, h: Highlight, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val colour = Color(HighlightColors.getOrElse(h.color) { HighlightColors[0] }.ui)
    Surface(shape = RoundedCornerShape(Radius.group), color = scheme.surfaceContainer, modifier = modifier.fillMaxWidth().padding(top = Space.s)) {
        Column(Modifier.clickable(onClickLabel = "Share as a card", onClick = onClick).padding(Space.l)) {
            Row(Modifier.height(IntrinsicSize.Min)) {
                Box(Modifier.width(4.dp).fillMaxHeight().clip(RoundedCornerShape(2.dp)).background(colour))
                Spacer(Modifier.width(14.dp))
                Text(
                    if (h.text.isNotBlank()) "\u201C${h.text.trim()}\u201D" else if (h.startSec >= 0) "A moment at ${movieTime(h.startSec)}" else "A moment",
                    style = MaterialTheme.typography.headlineSmall.copy(fontStyle = if (h.text.isNotBlank()) FontStyle.Italic else FontStyle.Normal, lineHeight = 32.sp),
                )
            }
            Spacer(Modifier.height(Space.l))
            Row(verticalAlignment = Alignment.CenterVertically) {
                val poster = m.film?.poster.orEmpty()
                if (poster.isNotBlank()) { Poster(poster, Modifier.width(40.dp).height(60.dp)); Spacer(Modifier.width(Space.m)) }
                Column(Modifier.weight(1f)) {
                    Text(m.label, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val sub = listOfNotNull(
                        m.year.takeIf { it > 0 && !m.label.contains("($it)") }?.toString(),
                        h.startSec.takeIf { it >= 0 && h.text.isNotBlank() }?.let { movieTime(it) },
                        h.source?.takeIf { it.certain && it.name.isNotBlank() }?.name?.let { "Said by $it" },
                    ).joinToString(" · ")
                    if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = Tabular), color = scheme.onSurfaceVariant)
                }
            }
        }
    }
}

/**
 * The quote's context, as the vault note has it: the `[!context]` callout drawn as markdown. While it is made, a
 * wait with the step; after a failure, why, and Try again; with none yet, Make context when AI is set up. The
 * quotes it links to are listed under it, and a tap goes to one.
 */
@Composable
private fun QuoteContextBlock(m: Movie, h: Highlight, all: List<Highlight>, film: FilmContext, onLink: (Highlight) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    if (h.text.isBlank()) return
    val callout = remember(h, all, film.style) { QuoteContext.callout(h.copy(links = emptyList()), all, film.style) }
    val showMake = callout.isBlank() && film.action != null
    if (callout.isBlank() && !film.busy && film.stage != QuoteContext.Stage.FAILED && !showMake) return
    Column(Modifier.padding(top = Space.l).animateContentSize(), verticalArrangement = Arrangement.spacedBy(Space.s)) {
        GroupLabel(
            "Context",
            trailing = if (callout.isNotBlank()) film.action?.let { if (film.stage == QuoteContext.Stage.CHANGED) "Update" else "Make again" } else null,
            onTrailing = { film.make() },
        )
        when {
            film.busy && callout.isBlank() -> Surface(shape = RoundedCornerShape(Radius.tile), color = scheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(Space.l), verticalAlignment = Alignment.CenterVertically) {
                    LoadingIndicator(Modifier.size(36.dp))
                    Spacer(Modifier.width(Space.m))
                    Column(Modifier.weight(1f)) {
                        Text("Making context", style = MaterialTheme.typography.titleSmall)
                        Text(film.step.ifBlank { "Reading the film's words" }, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
                        film.progress?.let { p -> LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth().padding(top = Space.s)) }
                    }
                }
            }
            film.stage == QuoteContext.Stage.FAILED && callout.isBlank() -> Surface(shape = RoundedCornerShape(Radius.tile), color = scheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(Space.l)) {
                    Text("Context did not work", style = MaterialTheme.typography.titleSmall, color = scheme.onErrorContainer)
                    if (film.error.isNotBlank()) Text(film.error, style = MaterialTheme.typography.bodyMedium, color = scheme.onErrorContainer)
                    TextButton(onClick = { film.make() }, modifier = Modifier.align(Alignment.End)) { Text("Try again") }
                }
            }
            showMake -> {
                PillButton(film.action ?: "Make context", onClick = { film.make() }, tone = PillTone.Quiet)
                Text("What the line means, how it fits the film, and links between your quotes. It goes into the film's note too.", style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            }
            else -> {
                if (film.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                MarkdownText(callout)
                HighlightColourLine(film.filmId, h)
                if (h.links.isNotEmpty()) {
                    GroupLabel("Linked quotes")
                    GroupCard {
                        h.links.forEach { l ->
                            val to = all.firstOrNull { it.id == l.id } ?: return@forEach
                            ListRow(
                                to.headline.ifBlank { "\u201C" + to.text.trim().take(80) + (if (to.text.trim().length > 80) "…" else "") + "\u201D" },
                                l.why.ifBlank { null }, onClick = { onLink(to) },
                            )
                        }
                    }
                }
            }
        }
    }
}

// ---------- every quote, from every film ----------

/**
 * Every quote you kept, film by film (newest watch first), or, while [query] has words, the quotes that match it
 * best first, searched in their words, your notes and tags, their context and the film's name. Private films are
 * left out unless [showPrivate].
 */
@Composable
fun AllQuotesList(
    query: String,
    handlers: QuoteHandlers,
    modifier: Modifier = Modifier,
    top: @Composable () -> Unit = {},
    showPrivate: Boolean = false,
    /** The Movies filter: only the quotes of films it keeps. */
    keepMovie: ((app.obsi.core.movie.Movie) -> Boolean)? = null,
    onOpenMovie: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val movies by Movies.store(ctx).movies.collectAsState()
    // One entry per film: its watches' quotes with the watch that holds each.
    val films = remember(movies, showPrivate, keepMovie) {
        MovieNote.films(movies)
            .filter { w -> showPrivate || w.none { PrivateMovies.isPrivate(it) } }
            .filter { w -> keepMovie == null || w.any(keepMovie) }
            .map { w -> w to w.flatMap { m -> m.quotes.filter { it.text.isNotBlank() || it.note.isNotBlank() }.map { m to it } }.distinctBy { it.second.id } }
            .filter { it.second.isNotEmpty() }
            .sortedByDescending { (w, _) -> w.maxOf { it.startedAt } }
    }
    val q = query.trim()
    val hits = remember(films, q) {
        if (q.isEmpty()) emptyList()
        else QuoteContext.search(q, films.flatMap { (_, qs) -> qs }, { it.first.label }, { it.second })
    }
    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(top = Space.xs, bottom = Space.xxl)) {
        item("top") { top() }
        if (films.isEmpty()) item("none") {
            EmptyState(Icons.Rounded.Movie, "No quotes yet", "Mark a quote while a film plays. It shows here with its context.")
        } else if (q.isNotEmpty()) {
            if (hits.isEmpty()) item("nohits") { EmptyState(Icons.Rounded.Movie, "No quote has those words", "It looks in the quotes, your notes and tags, their context and the film's name.") }
            items(hits.size, key = { "h" + hits[it].second.id }) { n ->
                val (m, h) = hits[n]
                val filmQuotes = remember(movies, m.id) { MovieNote.watchesOf(movies, m.id).flatMap { it.quotes } }
                val film = rememberFilmContext(m.id, filmQuotes, PrivateMovies.isPrivate(m))
                Column {
                    Text(m.label, Modifier.padding(start = Space.gutter + Space.l, top = Space.s), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    MovieQuoteRow(m, h, film, handlers)
                }
            }
        } else films.forEach { (watches, qs) ->
            val first = watches.first()
            item("f" + first.id) {
                val all = remember(qs) { qs.map { it.second } }
                val film = rememberFilmContext(first.id, all, watches.any { PrivateMovies.isPrivate(it) })
                Column {
                    Row(
                        Modifier.fillMaxWidth().clickable(onClickLabel = "Open the film") { onOpenMovie(watches.last().id) }
                            .padding(start = Space.gutter, end = Space.s, top = Space.l, bottom = Space.xs),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val poster = watches.firstNotNullOfOrNull { it.film?.poster?.ifBlank { null } }.orEmpty()
                        if (poster.isNotBlank()) { Poster(poster, Modifier.width(32.dp).height(48.dp)); Spacer(Modifier.width(Space.m)) }
                        Column(Modifier.weight(1f)) {
                            Text(first.label, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val line = listOfNotNull(if (qs.size == 1) "1 quote" else "${qs.size} quotes", QuoteContext.line(film.stage, all).ifBlank { null }).joinToString(" · ")
                            Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        RingMenuButton(film.busy, film.progress, "Film actions") { close -> FilmContextItems(film, first, handlers, close) }
                    }
                    qs.sortedBy { app.obsi.core.movie.quoteOrder(it.second.startSec) }.forEach { (m, h) ->
                        androidx.compose.runtime.key(h.id) { MovieQuoteRow(m, h, film, handlers) }
                    }
                }
            }
        }
    }
}
