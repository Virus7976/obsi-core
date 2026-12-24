package app.obsi.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Style as StyleOutlined
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Sell
import androidx.compose.material.icons.rounded.Style
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.obsi.core.ObsiHost
import app.obsi.core.data.Highlight
import app.obsi.core.data.HighlightColors
import app.obsi.core.data.OmniKind
import app.obsi.core.data.ReviewCards
import app.obsi.core.data.WritingFor
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Note editor for one highlight, the same in every Obsi app. It sits on the keyboard and pushes the text up,
 * so the words you marked stay in view. One slim field, then one row of same-size round buttons. The colours open only
 * when you ask. No button in the row takes the keyboard away from the note box (the More menu keeps the focus too).
 * [reviews] shows the Memorize button: only highlights you pick come up in Review. Null hides it.
 * [emptyLabel] stands in for the words of a note with no words, like "Note at 3:12". Null [onPlay] hides Play.
 */
@Composable
fun HighlightNoteBar(
    itemId: String,
    h: Highlight,
    focusNow: Boolean = false,
    onNote: (String) -> Unit,
    tags: List<String>,
    onTags: (List<String>) -> Unit,
    vault: String?,
    suggestTags: List<String>,
    onTyping: (Boolean) -> Unit,
    onColor: (Int) -> Unit,
    onStyle: (Int) -> Unit,
    onDelete: () -> Unit,
    onPlay: (() -> Unit)?,
    onClose: () -> Unit,
    reviews: ReviewCards?,
    emptyLabel: String = "Note",
    /** What Share offers, when the screen knows more than the item id (a film's poster). Null looks it up by [itemId]. */
    share: QuoteShare? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val sharer = rememberQuoteShare()
    val shareScope = androidx.compose.runtime.rememberCoroutineScope()
    var text by remember(h.id) { mutableStateOf(h.note) }
    var tagMode by remember(h.id) { mutableStateOf(false) }
    var colorOpen by remember(h.id) { mutableStateOf(false) }
    var newTag by remember(h.id) { mutableStateOf("") }
    var linking by remember(h.id) { mutableStateOf(false) }
    var noteFocus by remember(h.id) { mutableStateOf(false) }
    var finding by remember(h.id) { mutableStateOf(false) }
    var more by remember(h.id) { mutableStateOf(false) }
    // The menu keeps the focus, so a tap on ⋮ while it is open closes it first (a tap outside) and would open it again.
    var moreShut by remember(h.id) { mutableStateOf(0L) }
    var tagFocus by remember(h.id) { mutableStateOf(false) }
    // For: the note you write this highlight is for (WritingFor). The picker, and the last change with its Undo.
    var forPicking by remember(h.id) { mutableStateOf(false) }
    // What the Undo line says, and the For tag before the change (null: saved for none).
    var forUndo by remember(h.id) { mutableStateOf<Pair<String, String?>?>(null) }
    val settings = LocalSettings.current
    val host = LocalContext.current.applicationContext as? ObsiHost
    // Playback stays paused for the whole note: the box, the tag entry and the pickers. Only leaving all of them lets it go on.
    LaunchedEffect(noteFocus, tagMode, linking, forPicking) { onTyping(noteFocus || tagMode || linking || forPicking) }
    // True when the picker was opened by typing [[, so the typed brackets are replaced and not doubled.
    var linkTyped by remember(h.id) { mutableStateOf(false) }
    fun addTag(raw: String) {
        val t = raw.trim().removePrefix("#").replace(' ', '-')
        if (t.isNotEmpty() && tags.none { it.equals(t, true) }) onTags(tags + t)
        newTag = ""
    }
    fun forName(tag: String) = WritingFor.nameFor(tag, settings.writingFor)
    // A note's For tag is set from ⋮, so it is never offered as a tag idea.
    val tagIdeas = remember(suggestTags) { suggestTags.filterNot(WritingFor::isForTag) }
    /** Saves the highlight For the note at [path], or for none, remembers the note for next time, and offers Undo. */
    fun saveFor(path: String?) {
        val now = WritingFor.of(tags)
        val next = if (path == null) WritingFor.clear(tags) else WritingFor.set(tags, path)
        if (path != null) host?.settings?.update { s -> s.copy(writingFor = WritingFor.remember(s.writingFor, path)) }
        if (next == tags) return
        onTags(next)
        forUndo = (if (path == null) "Not for ${now?.let(::forName).orEmpty()}" else "For ${WritingFor.noteName(path)}") to now
    }
    // The Undo line goes after a few seconds, as a notice would.
    LaunchedEffect(forUndo) { if (forUndo != null) { delay(6000); forUndo = null } }
    key(h.id) { NoteSaveWhenIdle(text, h.note, onNote) }
    // Closed some other way (back, a tap outside): a tag typed but not yet added is kept.
    val pendingTag by rememberUpdatedState(newTag)
    val keepTag by rememberUpdatedState<(String) -> Unit> { addTag(it) }
    DisposableEffect(h.id) { onDispose { if (pendingTag.isNotBlank()) keepTag(pendingTag) } }
    val tone = HighlightColors.getOrNull(h.color)?.ui?.let { Color(it) } ?: scheme.primary
    val circle = CircleShape
    // Like a notes app: roomy by default. With the keyboard up the box still leaves a few lines of the text above it.
    val screenDp = LocalConfiguration.current.screenHeightDp
    val imeUp = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val fieldMax = (screenDp * (if (imeUp) 0.2f else 0.36f)).dp
    val noteFocusReq = remember(h.id) { FocusRequester() }
    val tagFocusReq = remember(h.id) { FocusRequester() }

    Column(
        Modifier.fillMaxWidth().background(scheme.surfaceContainer)
            .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars)),
    ) {
        HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.6f))
        Column(Modifier.padding(horizontal = 12.dp).padding(top = 2.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.padding(start = 4.dp).width(3.dp).height(20.dp).clip(RoundedCornerShape(2.dp)).background(tone))
                Text(
                    h.text.ifBlank { emptyLabel },
                    Modifier.weight(1f).padding(horizontal = 10.dp),
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant,
                )
                // A tag typed but not yet added is kept too.
                IconButton(onClick = { if (newTag.isNotBlank()) addTag(newTag); onNote(text); onClose() }) { Icon(Icons.Rounded.Check, "Done", tint = scheme.primary) }
            }
            HighlightAbout(itemId, h)
            QuoteSourceLine(h, Modifier.padding(horizontal = 4.dp))
            val keys = LocalSoftwareKeyboardController.current
            // A new highlight with "Write a note right away" on: the note box takes the keyboard, so the keyboard's mic is one tap away.
            LaunchedEffect(h.id, focusNow) {
                if (focusNow) { delay(300); runCatching { noteFocusReq.requestFocus() }; keys?.show() }
            }
            BasicTextField(
                value = text,
                onValueChange = { v ->
                    // Typing [[ opens the note picker, like in Obsidian.
                    if (vault != null && v.endsWith("[[") && !text.endsWith("[[")) { linkTyped = true; linking = true }
                    text = v
                },
                modifier = Modifier.fillMaxWidth().heightIn(max = fieldMax).focusRequester(noteFocusReq).onFocusChanged { noteFocus = it.isFocused },
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = scheme.onSurface),
                cursorBrush = SolidColor(scheme.primary),
                // Two lines while the keyboard is up, so more of the video stays in view; it still grows as you type.
                minLines = if (imeUp) 2 else 3,
                maxLines = 12,
                decorationBox = { inner ->
                    Box(Modifier.fillMaxWidth().background(scheme.surfaceContainerHighest, RoundedCornerShape(14.dp)).padding(horizontal = 14.dp, vertical = if (imeUp) 10.dp else 12.dp)) {
                        if (text.isEmpty()) Text(
                            if (vault != null) "Add a note. Type [[ to link" else "Add a note",
                            style = MaterialTheme.typography.bodyLarge, color = scheme.outline,
                        )
                        inner()
                    }
                },
            )
            if (tags.isNotEmpty()) FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                tags.forEach { t ->
                    // The note it is For reads as a name, not as a tag. Taking it off has Undo.
                    if (WritingFor.isForTag(t)) InputChip(
                        selected = false, onClick = { saveFor(null) },
                        label = { Text("For ${forName(t)}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        leadingIcon = { Icon(Icons.Rounded.EditNote, null, Modifier.size(16.dp)) },
                        trailingIcon = { Icon(Icons.Rounded.Close, "Not for ${forName(t)}", Modifier.size(16.dp)) },
                    ) else InputChip(
                        selected = false, onClick = { onTags(tags - t) },
                        label = { Text("#$t") }, trailingIcon = { Icon(Icons.Rounded.Close, "Remove $t", Modifier.size(16.dp)) },
                    )
                }
            }
            forUndo?.let { (said, wasFor) ->
                Row(Modifier.fillMaxWidth().padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(said, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                    // Only the For tag goes back: a tag added since stays.
                    TextButton(onClick = { onTags(WritingFor.restore(tags, wasFor)); forUndo = null }) { Text("Undo") }
                }
            }
            if (tagMode) {
                // Opening Tags puts the cursor in the tag box, so you can type the tag straight away.
                LaunchedEffect(Unit) { delay(60); runCatching { tagFocusReq.requestFocus() } }
                TagField(
                    newTag, { newTag = it }, "Add a tag", onDone = { addTag(newTag) },
                    modifier = Modifier.focusRequester(tagFocusReq).onFocusChanged { tagFocus = it.isFocused },
                    trailing = { if (newTag.isNotBlank()) IconButton(onClick = { addTag(newTag) }) { Icon(Icons.Rounded.Check, "Add tag") } },
                )
                // Fuzzy, like the quick switcher: "mtl" finds #mental-models.
                val near = suggestFor(tagIdeas.filter { s -> tags.none { it.equals(s, true) } }, newTag.trim().removePrefix("#"), 8)
                if (near.isNotEmpty()) LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(near, key = { "nt$it" }) { s -> FilterChip(selected = false, onClick = { addTag(s) }, label = { Text("#$s") }) }
                }
            }
            TagIdeasRow(
                h.text, tagIdeas, tags, { addTag(it) }, open = tagMode, note = text, writing = (noteFocus && imeUp) || linking,
                onAutoAdd = { more -> onTags((tags + more).distinctBy { it.lowercase() }) },
                onUndo = { back -> onTags(tags.filterNot { t -> back.any { it.equals(t, true) } }) },
            )
            if (colorOpen) {
                ColourPicker(h.color, h.text, Modifier.fillMaxWidth()) { onColor(it); colorOpen = false }
                // Fill, underline or a wavy line, like a pen on paper.
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                    listOf("Fill", "Underline", "Wavy").forEachIndexed { i, label ->
                        FilterChip(h.style == i, { onStyle(i) }, { Text(label) })
                    }
                }
            }
            // One row of round buttons, all the same size: 48dp, or smaller only when a narrow phone has no room for them all.
            val canShare = h.text.isNotBlank() || h.note.isNotBlank()
            val canFind = h.text.isNotBlank() && itemId.isNotBlank() && app.obsi.core.source.SourceFinder.host != null
            val count = NoteBarLayout.buttons(link = vault != null, share = canShare, memorize = reviews != null, play = onPlay != null)
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val btn = NoteBarLayout.buttonDp(maxWidth.value, count).dp
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    BarButton(btn, "Change the colour", { colorOpen = !colorOpen }) {
                        Box(Modifier.size(22.dp).clip(circle).background(tone).border(2.dp, scheme.onSurface.copy(alpha = if (colorOpen) 0.9f else 0.35f), circle))
                    }
                    BarButton(btn, "Tags", {
                        // Closing Tags while typing a tag hands the cursor back to the note, so the keyboard stays up.
                        if (tagMode && tagFocus) runCatching { noteFocusReq.requestFocus() }
                        tagMode = !tagMode
                    }) {
                        Icon(Icons.Rounded.Sell, null, tint = if (tagMode || tags.isNotEmpty()) scheme.primary else scheme.onSurfaceVariant)
                    }
                    if (vault != null) BarButton(btn, "Link a note", { linkTyped = false; linking = true }) {
                        Icon(Icons.Rounded.Link, null, tint = scheme.onSurfaceVariant)
                    }
                    // Share as a card, Share as text or Copy.
                    if (canShare) BarButton(btn, "Share", { shareScope.launch { sharer.menu(share ?: QuoteShares.ofHighlight(itemId, h)) } }) {
                        Icon(Icons.Rounded.IosShare, null, tint = scheme.onSurfaceVariant)
                    }
                    Spacer(Modifier.weight(1f))
                    // Only highlights you pick come up in Review.
                    if (reviews != null) MemorizeButton(reviews, h.id, btn)
                    if (onPlay != null) BarButton(btn, "Play from here", onPlay) {
                        Icon(Icons.Rounded.PlayArrow, null, tint = scheme.onSurfaceVariant)
                    }
                    // The rare ones (Find the source, Remove highlight) sit in one menu that unrolls out of ⋮.
                    // It keeps the focus, so the keyboard stays up under it.
                    Box {
                        val forNow = WritingFor.of(tags)
                        // Saved For a note: the ⋮ it is set from takes the accent, so the state sits on the button.
                        BarButton(btn, if (forNow != null) "More, for ${forName(forNow)}" else "More", { if (System.currentTimeMillis() - moreShut > 300) more = !more }) {
                            Icon(Icons.Rounded.MoreVert, null, tint = if (forNow != null) scheme.primary else scheme.onSurfaceVariant)
                        }
                        DrawerMenu(expanded = more, onDismissRequest = { more = false; moreShut = System.currentTimeMillis() }, keepFocus = true) {
                            // For: the note you write that this highlight is for. The last note picked is one tap.
                            if (vault != null) {
                                val last = settings.writingFor.firstOrNull { WritingFor.tagFor(it) != null }
                                when {
                                    forNow != null -> MenuItem(
                                        text = { Text("Not for ${forName(forNow)}") },
                                        onClick = { more = false; saveFor(null) },
                                        leadingIcon = { Icon(Icons.Rounded.EditNote, null) },
                                    )
                                    last != null -> MenuItem(
                                        text = { Text("For ${WritingFor.noteName(last)}") },
                                        onClick = { more = false; saveFor(last) },
                                        leadingIcon = { Icon(Icons.Rounded.EditNote, null) },
                                    )
                                }
                                MenuItem(
                                    text = { Text(if (forNow != null || last != null) "For another note" else "For a note") },
                                    onClick = { more = false; forPicking = true },
                                    leadingIcon = { Icon(Icons.Rounded.EditNote, null) },
                                )
                            }
                            // Who first said it: the person, show or film, not the mix it was heard in.
                            if (canFind) MenuItem(
                                text = { Text(if (h.source != null) "Source" else "Find the source") },
                                onClick = { more = false; finding = true },
                                leadingIcon = { Icon(Icons.Rounded.TravelExplore, null) },
                            )
                            MenuItem(
                                text = { Text("Remove highlight") },
                                onClick = { more = false; onDelete() },
                                leadingIcon = { Icon(Icons.Rounded.Delete, null) },
                            )
                        }
                    }
                }
            }
        }
    }

    if (finding) FindSourceSheet(itemId, h, onDismiss = { finding = false })

    // The notes you saved for lately come first; the apps' own clip notes are left out, as they are not writing.
    if (forPicking && vault != null) OmniSheet(
        vault = vault, title = "For which note?",
        kinds = setOf(OmniKind.Note),
        first = settings.writingFor, outside = settings.obsiFolder,
        onPick = { item -> forPicking = false; saveFor(item.value) },
        onDismiss = { forPicking = false },
    )

    if (linking && vault != null) OmniSheet(
        vault = vault, title = "Link a note",
        kinds = setOf(OmniKind.Note),
        onPick = { item ->
            val name = item.title
            text = (if (linkTyped && text.endsWith("[[")) text.removeSuffix("[[") else text.trimEnd() + (if (text.isBlank()) "" else " ")) + "[[$name]]"
            linking = false
        },
        onDismiss = { linking = false },
    )
}

/** Picks a highlight to memorize, or takes it out of Review. Only picked highlights come up in Review. */
@Composable
fun MemorizeChip(reviews: ReviewCards, id: String) {
    val picked = reviews.cards.collectAsState().value[id]?.let { it.chosen && !it.dropped } == true
    FilterChip(
        selected = picked, onClick = { reviews.choose(id, !picked) },
        label = { Text(if (picked) "Memorizing" else "Memorize") },
        leadingIcon = { Icon(if (picked) Icons.Rounded.Check else Icons.Rounded.Style, null, Modifier.size(18.dp)) },
    )
}

/** Memorize as a round button the size of the others: filled and tinted when this highlight is picked for Review. */
@Composable
private fun MemorizeButton(reviews: ReviewCards, id: String, size: Dp) {
    val scheme = MaterialTheme.colorScheme
    val picked = reviews.cards.collectAsState().value[id]?.let { it.chosen && !it.dropped } == true
    BarButton(size, "Memorize", { reviews.choose(id, !picked) }, checked = picked) {
        Icon(if (picked) Icons.Rounded.Style else Icons.Outlined.StyleOutlined, null, tint = if (picked) scheme.primary else scheme.onSurfaceVariant)
    }
}

/**
 * One round button of the note bar. A plain clickable never takes the focus on a tap, so the keyboard stays up.
 * [checked] makes it an on/off switch (read out as checked or not); on, it gets a soft tinted circle.
 */
@Composable
private fun BarButton(size: Dp, label: String, onClick: () -> Unit, checked: Boolean? = null, content: @Composable () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val act = if (checked != null) Modifier.toggleable(value = checked, role = Role.Checkbox, onValueChange = { onClick() })
    else Modifier.clickable(role = Role.Button, onClick = onClick)
    Box(
        Modifier.size(size).clip(CircleShape).then(act).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(minOf(size, 40.dp)).clip(CircleShape)
                .then(if (checked == true) Modifier.background(scheme.primary.copy(alpha = 0.16f)) else Modifier),
            contentAlignment = Alignment.Center,
        ) { content() }
    }
}

/** Pure sizes for the note bar's button row, kept apart so they can be tested. */
internal object NoteBarLayout {
    /** Colour, Tags and More are always there; the rest only when the screen has them. */
    fun buttons(link: Boolean, share: Boolean, memorize: Boolean, play: Boolean): Int =
        3 + listOf(link, share, memorize, play).count { it }

    /** Each button's size in dp: a full 48dp touch target, shrunk evenly only when [widthDp] cannot hold [count] of them. */
    fun buttonDp(widthDp: Float, count: Int): Float = if (count <= 0) 48f else minOf(48f, widthDp / count).coerceAtLeast(0f)
}

/** Saves typed text shortly after typing stops, and once more when the box goes away. */
@Composable
private fun NoteSaveWhenIdle(text: String, saved: String, onSave: (String) -> Unit) {
    LaunchedEffect(text) { if (text != saved) { delay(450); onSave(text) } }
    val latest by rememberUpdatedState(text)
    val stored by rememberUpdatedState(saved)
    val save by rememberUpdatedState(onSave)
    DisposableEffect(Unit) { onDispose { if (latest != stored) save(latest) } }
}

/** A slim one-line text field for a new tag. */
@Composable
private fun TagField(
    value: String,
    onChange: (String) -> Unit,
    placeholder: String,
    onDone: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    BasicTextField(
        value = value, onValueChange = onChange, singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = scheme.onSurface),
        cursorBrush = SolidColor(scheme.primary),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onDone?.invoke() }),
        modifier = modifier.fillMaxWidth(),
        decorationBox = { inner ->
            Row(
                Modifier.fillMaxWidth().height(44.dp).background(scheme.surfaceContainerHighest, RoundedCornerShape(14.dp)).padding(start = 14.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.weight(1f)) {
                    if (value.isEmpty()) Text(placeholder, style = MaterialTheme.typography.bodyLarge, color = scheme.outline)
                    inner()
                }
                trailing?.invoke()
            }
        },
    )
}
