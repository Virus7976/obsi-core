package app.obsi.core.ui

import app.obsi.core.Brand
import app.obsi.core.ObsiApp

/** The tabs Home can show, by id. ObsiTube also has the channel feed. ObsiLearn has courses. */
val HomeTabs: Map<String, String>
    get() = if (Brand.app == ObsiApp.Learn) linkedMapOf("library" to "Courses", "files" to "Files", "podcasts" to "Podcasts")
    else if (Brand.app == ObsiApp.Tube) linkedMapOf("library" to "Library", "feed" to "Feed", "review" to "Review", "queue" to "Queue")
    else linkedMapOf("library" to "Library", "books" to "Books", "review" to "Review", "queue" to "Up next")

/** The tabs to show: the ones picked in Settings, with Review unless it was turned off. Review opens a screen, not a tab page. */
fun visibleHomeTabs(s: app.obsi.core.data.AppSettings): List<String> {
    val picked = s.homeTabs.filter { it in HomeTabs.keys && it != "review" }.ifEmpty { listOf("library") }
    val withReview = if (s.reviewTab && "review" in HomeTabs.keys) picked + "review" else picked
    return withReview.sortedBy { HomeTabs.keys.indexOf(it) }
}

val LibraryLayouts = listOf("list" to "List", "grid" to "Grid", "compact" to "Compact")

/** The little figure that runs while Home pulls to refresh. */
val PixelChars = listOf("ghost" to "Ghost", "heart" to "Heart", "star" to "Star", "invader" to "Invader", "off" to "None")
