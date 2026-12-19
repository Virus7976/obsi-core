package app.obsi.core.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DriveFileMove
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Category
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FileDownloadOff
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.RemoveDone
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Sell
import androidx.compose.material.icons.rounded.WatchLater
import androidx.compose.ui.graphics.vector.ImageVector
import app.obsi.core.lock.PrivateMarks
import app.obsi.core.lock.PrivateUi

/*
 * The many-picked bar, the same in every Obsi app. Whatever the single hold menu does that makes sense for many
 * items is here too: each app fills one [BulkActions] with what it can do, and the bar lays it out the same way.
 * At most three icons on top (Done, Queue, Move); the rest in ⋮, in the order of the single menu. Each action
 * shows the one-line notice with Undo ("10 made private · Undo").
 */

/** A place in the many-picked bar, in the order of the single hold menu. */
enum class BulkSlot { DONE, QUEUE, MOVE, LATER, NOT_DONE, PIN, UNPIN, TAG, CATEGORY, EXPORT, DOWNLOAD, REMOVE_DOWNLOAD, MOVE_TO_LIBRARY, PRIVATE, NOT_PRIVATE, EXTRA, SELECT_ALL, REMOVE }

/** The bar's rules, apart from the screen, so tests can run them. */
object BulkRules {
    /** The most icons on top of the bar. More makes it busy; the rest go in ⋮. */
    const val MAX_TOP = 3

    /** The only actions that may sit on top, in this order. */
    val TOP = listOf(BulkSlot.DONE, BulkSlot.QUEUE, BulkSlot.MOVE)

    /** What goes on top and what goes in ⋮, for the actions an app offers. Both keep the single menu's order. */
    fun layout(present: Collection<BulkSlot>): Pair<List<BulkSlot>, List<BulkSlot>> {
        val have = present.toSet()
        val top = TOP.filter { it in have }.take(MAX_TOP)
        val menu = BulkSlot.entries.filter { it in have && it !in top }
        return top to menu
    }

    /** True when the action that turns [on] on is worth offering: one picked item is still off. */
    fun <T> offerOn(items: Collection<T>, on: (T) -> Boolean): Boolean = items.any { !on(it) }

    /** True when the action that turns [on] off is worth offering: one picked item is on. */
    fun <T> offerOff(items: Collection<T>, on: (T) -> Boolean): Boolean = items.any(on)

    /** The picked items a change to [wantOn] really changes, so Undo puts back only those. */
    fun <T> changing(items: Collection<T>, wantOn: Boolean, on: (T) -> Boolean): List<T> = items.filter { on(it) != wantOn }

    /** The picked ids in the order they were picked, without repeats: Play next keeps that order. */
    fun inPickedOrder(picked: List<String>): List<String> = picked.distinct()
}

/** The words of the one-line notice after a bulk action. One item reads like the single menu's notice. */
object BulkWords {
    private fun said(n: Int, one: String, many: String) = if (n == 1) one else "$n $many"
    fun madePrivate(n: Int) = said(n, "Made private", "made private")
    fun madeNotPrivate(n: Int) = said(n, "Not private any more", "not private any more")
    fun done(n: Int) = said(n, "Marked as done", "marked as done")
    fun notDone(n: Int) = said(n, "Marked as not done", "marked as not done")
    fun pinned(n: Int) = said(n, "Pinned", "pinned")
    fun unpinned(n: Int) = said(n, "Unpinned", "unpinned")
    fun tagged(n: Int, tag: String) = said(n, "Tagged #$tag", "tagged #$tag")
    fun category(n: Int, category: String) = if (category.isBlank()) said(n, "Category cleared", "with no category") else said(n, "Category set to $category", "set to $category")
    fun later(n: Int, list: String) = said(n, "Added to $list", "added to $list")
    fun toLibrary(n: Int) = said(n, "Moved to the library", "moved to the library")
    fun removed(n: Int) = said(n, "Removed", "removed")
    fun downloading(n: Int) = said(n, "Saving for offline", "saving for offline")
    fun downloadsRemoved(n: Int) = said(n, "Download deleted", "downloads deleted")
}

/**
 * What an app's many-picked bar can do with what is picked. Leave an action null and it is not offered.
 * [playNext] and [addToQueue] together make the Queue icon, which unrolls Play next and Add to queue.
 * [extra] is for this app only (like "Make transcripts"); it sits in ⋮ before Select all.
 */
class BulkActions(
    val done: (() -> Unit)? = null,
    val playNext: (() -> Unit)? = null,
    val addToQueue: (() -> Unit)? = null,
    val move: (() -> Unit)? = null,
    val moveLabel: String = "Move to a folder",
    val moveIcon: ImageVector = Icons.AutoMirrored.Rounded.DriveFileMove,
    val later: (() -> Unit)? = null,
    val laterLabel: String = "Watch later",
    val notDone: (() -> Unit)? = null,
    val pin: (() -> Unit)? = null,
    val unpin: (() -> Unit)? = null,
    val tag: (() -> Unit)? = null,
    val category: (() -> Unit)? = null,
    val export: (() -> Unit)? = null,
    val exportLabel: String = "Export highlights",
    val download: (() -> Unit)? = null,
    val downloadLabel: String = "Save for offline",
    val removeDownload: (() -> Unit)? = null,
    val removeDownloadLabel: String = "Delete the download",
    val moveToLibrary: (() -> Unit)? = null,
    val makePrivate: (() -> Unit)? = null,
    val makeNotPrivate: (() -> Unit)? = null,
    val extra: List<SelectAction> = emptyList(),
    val selectAll: (() -> Unit)? = null,
    val remove: (() -> Unit)? = null,
    val removeLabel: String = "Remove",
) {
    /** The places this app fills. */
    fun slots(): Set<BulkSlot> = buildSet {
        if (done != null) add(BulkSlot.DONE)
        if (addToQueue != null) add(BulkSlot.QUEUE)
        if (move != null) add(BulkSlot.MOVE)
        if (later != null) add(BulkSlot.LATER)
        if (notDone != null) add(BulkSlot.NOT_DONE)
        if (pin != null) add(BulkSlot.PIN)
        if (unpin != null) add(BulkSlot.UNPIN)
        if (tag != null) add(BulkSlot.TAG)
        if (category != null) add(BulkSlot.CATEGORY)
        if (export != null) add(BulkSlot.EXPORT)
        if (download != null) add(BulkSlot.DOWNLOAD)
        if (removeDownload != null) add(BulkSlot.REMOVE_DOWNLOAD)
        if (moveToLibrary != null) add(BulkSlot.MOVE_TO_LIBRARY)
        if (makePrivate != null) add(BulkSlot.PRIVATE)
        if (makeNotPrivate != null) add(BulkSlot.NOT_PRIVATE)
        if (extra.isNotEmpty()) add(BulkSlot.EXTRA)
        if (selectAll != null) add(BulkSlot.SELECT_ALL)
        if (remove != null) add(BulkSlot.REMOVE)
    }

    private fun actionsFor(slot: BulkSlot, main: Boolean): List<SelectAction> {
        fun one(icon: ImageVector, label: String, run: (() -> Unit)?) = run?.let { listOf(SelectAction(icon, label, main = main, onClick = it)) }.orEmpty()
        return when (slot) {
            BulkSlot.DONE -> one(Icons.Rounded.CheckCircle, "Mark as done", done)
            BulkSlot.QUEUE -> addToQueue?.let { listOf(SelectAction(Icons.AutoMirrored.Rounded.QueueMusic, QueueWords.add, main = main, playNext = playNext, onClick = it)) }.orEmpty()
            BulkSlot.MOVE -> one(moveIcon, moveLabel, move)
            BulkSlot.LATER -> one(Icons.Rounded.WatchLater, laterLabel, later)
            BulkSlot.NOT_DONE -> one(Icons.Rounded.RemoveDone, "Mark as not done", notDone)
            BulkSlot.PIN -> one(Icons.Rounded.PushPin, "Pin to the top", pin)
            BulkSlot.UNPIN -> one(Icons.Rounded.PushPin, "Unpin", unpin)
            BulkSlot.TAG -> one(Icons.Rounded.Sell, "Add a tag", tag)
            BulkSlot.CATEGORY -> one(Icons.Rounded.Category, "Set the category", category)
            BulkSlot.EXPORT -> one(Icons.Rounded.IosShare, exportLabel, export)
            BulkSlot.DOWNLOAD -> one(Icons.Rounded.Download, downloadLabel, download)
            BulkSlot.REMOVE_DOWNLOAD -> one(Icons.Rounded.FileDownloadOff, removeDownloadLabel, removeDownload)
            BulkSlot.MOVE_TO_LIBRARY -> one(Icons.Rounded.LibraryAdd, "Move to library", moveToLibrary)
            BulkSlot.PRIVATE -> one(Icons.Rounded.Lock, "Make private", makePrivate)
            BulkSlot.NOT_PRIVATE -> one(Icons.Rounded.LockOpen, "Make not private", makeNotPrivate)
            BulkSlot.EXTRA -> extra.map { it.copy(main = false) }
            BulkSlot.SELECT_ALL -> one(Icons.Rounded.SelectAll, "Select all", selectAll)
            BulkSlot.REMOVE -> one(Icons.Rounded.Delete, removeLabel, remove)
        }
    }

    /** Everything, for a [SelectBar]: the top icons first (main), then ⋮ in the single menu's order. */
    fun toSelectActions(): List<SelectAction> {
        val (top, menu) = BulkRules.layout(slots())
        return top.flatMap { actionsFor(it, main = true) } + menu.flatMap { actionsFor(it, main = false) }
    }

    /**
     * For a [PickBar], which has its own Queue and Play: the top icons without Queue, and the ⋮ list. Queue
     * still counts as one of the three on top.
     */
    fun forPickBar(): Pair<List<SelectAction>, List<SelectAction>> {
        val (top, menu) = BulkRules.layout(slots() + BulkSlot.QUEUE)
        return top.filter { it != BulkSlot.QUEUE }.flatMap { actionsFor(it, main = true) } to menu.flatMap { actionsFor(it, main = false) }
    }
}

/**
 * Make private for many picked items at once. With a lock set up they are marked now and [notice] gets the
 * line and its Undo; without one the lock setup opens first (like the single Make private), marks them all
 * when it is done and says so itself. Items already private are left as they are.
 */
fun bulkMakePrivate(kind: String, ids: Collection<String>, notice: (String, () -> Unit) -> Unit) {
    val changing = BulkRules.changing(ids.distinct(), wantOn = true) { PrivateMarks.isPrivate(kind, it) }
    if (changing.isEmpty()) return
    // Without a lock, the setup opens (AppLockGate) and says "Made private" itself once they are marked.
    if (PrivateUi.makePrivateAll(kind, changing)) notice(BulkWords.madePrivate(changing.size)) { PrivateMarks.setMany(kind, changing, false) }
}

/** Make not private for many, with the notice and its Undo. */
fun bulkMakeNotPrivate(kind: String, ids: Collection<String>, notice: (String, () -> Unit) -> Unit) {
    val changing = BulkRules.changing(ids.distinct(), wantOn = false) { PrivateMarks.isPrivate(kind, it) }
    if (changing.isEmpty()) return
    PrivateMarks.setMany(kind, changing, false)
    notice(BulkWords.madeNotPrivate(changing.size)) { PrivateMarks.setMany(kind, changing, true) }
}
