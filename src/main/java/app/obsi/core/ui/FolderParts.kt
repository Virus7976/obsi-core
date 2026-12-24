package app.obsi.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DriveFileMove
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import app.obsi.core.data.Usual
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.obsi.core.folder.FolderSpace
import app.obsi.core.folder.FolderTree
import app.obsi.core.folder.FolderView
import coil3.compose.AsyncImage

/**
 * The picture of a folder: a folder tile when nothing in it has a picture, the first picture with a small
 * folder mark, or up to four pictures in a grid. [pictures] are image models (links or files), first first.
 */
@Composable
fun FolderCover(pictures: List<Any>, modifier: Modifier = Modifier, locked: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    Box(modifier.clip(RoundedCornerShape(Radius.thumb)).background(scheme.secondaryContainer), contentAlignment = Alignment.Center) {
        val shown = pictures.take(4)
        when (shown.size) {
            0 -> Icon(if (locked) Icons.Rounded.Lock else Icons.Rounded.Folder, null, tint = scheme.onSecondaryContainer)
            1 -> AsyncImage(shown[0], null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            2 -> Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(1.dp)) {
                shown.forEach { AsyncImage(it, null, Modifier.weight(1f).fillMaxHeight(), contentScale = ContentScale.Crop) }
            }
            3 -> Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(1.dp)) {
                AsyncImage(shown[0], null, Modifier.weight(1f).fillMaxHeight(), contentScale = ContentScale.Crop)
                Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    AsyncImage(shown[1], null, Modifier.weight(1f).fillMaxWidth(), contentScale = ContentScale.Crop)
                    AsyncImage(shown[2], null, Modifier.weight(1f).fillMaxWidth(), contentScale = ContentScale.Crop)
                }
            }
            else -> Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                listOf(shown.subList(0, 2), shown.subList(2, 4)).forEach { pair ->
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(1.dp)) {
                        pair.forEach { AsyncImage(it, null, Modifier.weight(1f).fillMaxHeight(), contentScale = ContentScale.Crop) }
                    }
                }
            }
        }
        // With pictures, a small folder mark in the corner says it is a folder, not an item.
        if (shown.isNotEmpty()) Box(
            Modifier.align(Alignment.BottomStart).padding(4.dp).size(20.dp).clip(CircleShape).background(scheme.secondaryContainer),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Rounded.Folder, null, Modifier.size(13.dp), tint = scheme.onSecondaryContainer) }
    }
}

/**
 * One folder in a list: its picture, its name, what is in it, and an arrow. A tap opens it, a hold opens its
 * options. While picking, [picked] shows a circle instead of the arrow.
 */
@Composable
fun FolderRow(
    name: String,
    line: String,
    pictures: List<Any>,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
    thumb: Modifier = Modifier.width(72.dp).aspectRatio(16f / 9f),
    picked: Boolean? = null,
) {
    val source = remember { MutableInteractionSource() }
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier.fillMaxWidth().padding(horizontal = 12.dp).clip(RoundedCornerShape(16.dp))
            // combinedClickable gives the hold its own tick.
            .combinedClickable(source, null, onLongClick = onLongClick, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FolderCover(pictures, thumb)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
            Text(line, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        }
        when (picked) {
            true -> Icon(Icons.Rounded.CheckCircle, "Picked", tint = scheme.primary)
            false -> Icon(Icons.Rounded.RadioButtonUnchecked, null, tint = scheme.outline)
            null -> Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = scheme.onSurfaceVariant)
        }
    }
}

/**
 * The top of an open folder: back, its name and what is in it, then where it is ("Library › Work ›
 * Research") when it is two or more folders deep. Each step taps straight back to that folder.
 */
@Composable
fun FolderHeader(
    top: String,
    path: String,
    line: String,
    onBack: () -> Unit,
    onGo: (String) -> Unit,
    trailing: (@Composable () -> Unit)? = null,
) {
    Column(Modifier.fillMaxWidth()) {
        SheetHeader(FolderTree.name(path), line, onBack = onBack, modifier = Modifier.padding(end = 4.dp), trailing = trailing)
        val parts = FolderTree.clean(path).split('/').filter { it.isNotEmpty() }
        if (parts.size >= 2) Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val steps = listOf(top to "") + parts.dropLast(1).mapIndexed { i, p -> p to parts.take(i + 1).joinToString("/") }
            steps.forEach { (label, to) ->
                Text(
                    label,
                    Modifier.clip(CircleShape).clickable { onGo(to) }.padding(horizontal = 8.dp, vertical = 6.dp),
                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, maxLines = 1,
                )
                Text("›", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(
                parts.last(), Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold), maxLines = 1,
            )
        }
    }
}

/**
 * An Obsidian-style picker of folders to move something into. Typing a name no folder has offers to make
 * it, inside [newIn] (the folder you are in); "Fantasy/Tolkien" makes both. [paths] are the folders that
 * can be picked (not private ones). [now] is where the thing is now; [moving] is a folder being moved, so
 * it and the folders inside it are left out. [onPick] gets the folder: "" for the top, or a new path that
 * the caller makes with [FolderSpace.ensure].
 */
@Composable
fun FolderPickPanel(
    title: String,
    paths: List<String>,
    now: String?,
    onPick: (String) -> Unit,
    onBack: (() -> Unit)? = null,
    newIn: String = "",
    moving: String? = null,
    /** A [Usual] key: the folder picked last under it comes first, so the usual one is the first row; a pick is kept under it. */
    usualKey: String? = null,
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val items = remember(paths, now, moving) {
        val last = usualKey?.let { Usual.get(ctx, it) }
        val offered = paths.filter { p ->
            (now == null || !FolderTree.same(p, now)) && (moving == null || !FolderTree.isIn(p, moving))
        }.sortedByDescending { p -> last != null && FolderTree.same(p, last) }
        (if (now != null && FolderTree.clean(now).isNotEmpty()) listOf(PickItem(TOP, "Top", "In no folder")) else emptyList()) +
            offered.map { p -> PickItem(FOLDER + p, FolderTree.name(p), FolderTree.where(FolderTree.parent(p)).ifEmpty { "At the top" }) }
    }
    QuickPickPanel(
        title = title,
        items = items,
        selected = now?.let { if (FolderTree.clean(it).isEmpty()) TOP else FOLDER + it },
        onPick = { pick ->
            val to = when {
                pick.id == TOP -> ""
                pick.id.startsWith(FOLDER) -> pick.id.removePrefix(FOLDER)
                else -> FolderTree.join(newIn, pick.id)
            }
            if (usualKey != null && to.isNotBlank()) Usual.used(ctx, usualKey, to)
            onPick(to)
        },
        placeholder = "Find a folder, or type a new one",
        empty = "No folders yet. Type a name to make one.",
        allowTyped = true,
        onBack = onBack,
        typedTitle = { "New folder \"$it\"" },
        typedSubtitle = if (FolderTree.clean(newIn).isEmpty()) "At the top" else "In ${FolderTree.name(newIn)}",
    )
}

private const val TOP = "\u0001top"
private const val FOLDER = "\u0001f:"

/** [FolderPickPanel] in a sheet of its own: for several picked items, or a Move from a hold menu. */
@Composable
fun FolderPickSheet(
    title: String,
    paths: List<String>,
    now: String?,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit,
    newIn: String = "",
    moving: String? = null,
    usualKey: String? = null,
) {
    SmoothSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)) {
        FolderPickPanel(title, paths, now, onPick = { onPick(it); onDismiss() }, onBack = null, newIn = newIn, moving = moving, usualKey = usualKey)
    }
}

/** Asks for a new folder's name, in a small sheet. [inside] is the folder it goes in ("" for the top). */
@Composable
fun NewFolderSheet(inside: String, onDismiss: () -> Unit, onCreate: (String) -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    SmoothSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        TextStep(
            if (FolderTree.clean(inside).isEmpty()) "New folder" else "New folder in ${FolderTree.name(inside)}",
            placeholder = "Folder name", saveLabel = "Create", onBack = onDismiss,
        ) { name -> onCreate(name); onDismiss() }
    }
}

/**
 * What you can do with one folder, from its hold menu or its Options: open it, make a folder inside it,
 * rename it, move it, put it higher or lower in your order, make it private, delete it. [extra] adds the
 * app's own rows, like Read all aloud, to the first group; it gets a function that closes the sheet.
 * The first page stays short: Open, [extra], then More, which holds the rest and the app's [more] rows.
 *
 * [onMoved] gets the folder's old and new path after a rename or move, so an open screen can follow it.
 * [onDeleted] gets the folder's name and an undo; nothing inside a deleted folder is deleted.
 * [sort] is how the folders are listed now: Move up and down are only for your own order.
 */
@Composable
fun FolderOptionsSheet(
    space: FolderSpace,
    view: FolderView,
    path: String,
    onDismiss: () -> Unit,
    onOpen: (() -> Unit)?,
    onNewInside: () -> Unit,
    onMoved: (from: String, to: String) -> Unit,
    onDeleted: (name: String, undo: () -> Unit) -> Unit,
    sort: String = "",
    extra: @Composable ColumnScope.(close: () -> Unit) -> Unit = {},
    more: @Composable ColumnScope.(close: () -> Unit, go: (String) -> Unit) -> Unit = { _, _ -> },
    /** The app's own steps, opened from its [more] rows with go(key). Back returns to More. */
    steps: @Composable (key: String, back: () -> Unit) -> Unit = { _, _ -> },
) {
    if (!view.has(path)) { LaunchedEffect(Unit) { onDismiss() }; return }
    var step by remember { mutableStateOf<String?>(null) }
    // A step opened from More goes back to More.
    var parent by remember { mutableStateOf<String?>(null) }
    val go: (String) -> Unit = { to -> parent = step; step = to }
    val back = { step = if (step == "more") null else parent.takeIf { it != step } }
    val scheme = MaterialTheme.colorScheme
    val name = FolderTree.name(path)
    val up = FolderTree.parent(path)
    val where = FolderTree.where(up)
    val siblings = view.children(up)
    val at = siblings.indexOfFirst { FolderTree.same(it, path) }
    SmoothSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)) {
        SheetPages(step, onBack = back, depth = { when (it) { null -> 0; "more" -> 1; else -> 2 } }) { page ->
            when (page) {
                null -> Column(
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 20.dp).padding(bottom = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    SheetHeader(name, listOf(view.label(path, space.noun, space.nouns), where).filter { it.isNotEmpty() }.joinToString(" · "))
                    GroupCard {
                        if (onOpen != null) ListRow(Icons.Rounded.FolderOpen, "Open") { onOpen(); onDismiss() }
                        extra(onDismiss)
                        ListRow(Icons.Rounded.MoreHoriz, "More") { go("more") }
                    }
                    GroupCard {
                        ListRow(Icons.Rounded.Delete, "Delete folder", scheme.error) { go("delete") }
                    }
                }
                "more" -> Column(
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(start = 8.dp, end = 20.dp, bottom = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    SheetHeader("More", onBack = { step = null })
                    GroupCard(Modifier.padding(start = 12.dp)) {
                        ListRow(Icons.Rounded.CreateNewFolder, "New folder inside") { onNewInside(); onDismiss() }
                        ListRow(Icons.Rounded.Edit, "Rename") { go("rename") }
                        ListRow(Icons.AutoMirrored.Rounded.DriveFileMove, "Move to a folder", subtitle = where.ifEmpty { "Now at the top" }) { go("move") }
                        // One thumb, no dragging: each tap moves it one place and the sheet stays open.
                        if (sort.isEmpty() && siblings.size > 1 && at >= 0) {
                            if (at > 0) ListRow(Icons.Rounded.ArrowUpward, "Move up", subtitle = "${at + 1} of ${siblings.size}") { space.reorder(path, -1) }
                            if (at < siblings.lastIndex) ListRow(Icons.Rounded.ArrowDownward, "Move down", subtitle = "${at + 1} of ${siblings.size}") { space.reorder(path, 1) }
                        }
                        more(onDismiss, go)
                        PrivateListRow(FolderTree.KIND, FolderTree.markId(space.space, path)) { onDismiss() }
                    }
                }
                "rename" -> TextStep("Rename", name, "Folder name", onBack = back) { n ->
                    space.rename(path, n)?.let { onMoved(path, it) }
                    onDismiss()
                }
                "move" -> FolderPickPanel(
                    "Move $name", view.paths, now = up, onBack = back, newIn = up, moving = path,
                    onPick = { to ->
                        val dest = space.ensure(to)
                        space.move(path, dest)?.let { onMoved(path, it) }
                        onDismiss()
                    },
                )
                "delete" -> {
                    val n = view.count(path)
                    val kids = view.children(path).size
                    val inside = listOfNotNull(
                        if (n > 0) "$n ${if (n == 1) space.noun else space.nouns}" else null,
                        if (kids > 0) "$kids folder${if (kids == 1) "" else "s"}" else null,
                    ).joinToString(" and ")
                    val to = if (up.isEmpty()) space.top else FolderTree.name(up)
                    ConfirmStep(
                        "Delete $name?",
                        if (inside.isEmpty()) "The folder is empty." else "The $inside in it move to $to. Nothing in it is deleted.",
                        "Delete", "Keep", onBack = back,
                    ) {
                        val undo = space.delete(path)
                        onDismiss()
                        onDeleted(name, undo)
                    }
                }
                else -> if (page != null) steps(page) { back() }
            }
        }
    }
}
