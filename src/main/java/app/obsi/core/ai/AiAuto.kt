package app.obsi.core.ai

import android.content.Context

/**
 * Auto: one switch at the top of Settings › AI service, shared by every Obsi app (it lives in the shared
 * [AiConfig], so turning it on in one app turns it on in all of them).
 *
 * With it on, the small background jobs just happen, the way the Web Clipper fills a note while you clip:
 * tag ideas are added to the highlight or item (not shown as faint chips to tap), empty fields like Big Idea
 * are filled, word notes are written and highlights get their context. Each place shows what was added,
 * with one Undo. With it off, every job follows its own switch below it, as before.
 *
 * AI jobs still need AI that works ([Ai.usable]). ObsiTime's own tag matching needs none, so it reads [flag].
 */
object AiAuto {
    /** The switch as set, whether or not any AI works right now. */
    fun flag(context: Context): Boolean = Ai.store(context).value.auto

    /** Auto works now: the switch is on and some AI answers. */
    fun on(context: Context): Boolean = flag(context) && Ai.readyNow

    fun set(context: Context, on: Boolean) = Ai.store(context).update { it.copy(auto = on) }

    // ---------- pure: what each job does under [c] ----------

    /** Tag ideas are asked by themselves, without a tap. */
    fun tagsBySelf(c: AiConfig): Boolean = c.auto || c.tagIdeas != "ask"

    /** Tag ideas are added to the item by themselves, with Undo, instead of shown as chips to tap. */
    fun tagsAdded(c: AiConfig): Boolean = c.auto

    /** An empty field like Big Idea is filled by itself. */
    fun fillsBySelf(c: AiConfig): Boolean = c.auto || c.fillIns == "auto"

    /** Highlights get their context and links when you finish a book, video or lesson. */
    fun context(c: AiConfig): Boolean = c.auto || c.highlightContext != "off"

    /** A note in the Words folder for each word you save. */
    fun wordNotes(c: AiConfig): Boolean = c.auto || c.wordNotes

    /**
     * The tags to add by themselves: [ideas] the item does not have yet ([current], any case), at most [max].
     * Tags the person already uses ([known]) come first, as [TagIdeas] gives them.
     */
    fun toAdd(ideas: List<String>, current: List<String>, known: List<String> = emptyList(), max: Int = 4): List<String> {
        val have = current.map { it.trim().removePrefix("#").lowercase() }.toSet()
        val mine = known.map { it.trim().removePrefix("#").lowercase() }.toSet()
        return ideas.map { it.trim().removePrefix("#") }.filter { it.isNotBlank() && it.lowercase() !in have }
            .distinctBy { it.lowercase() }
            .sortedBy { if (it.lowercase() in mine) 0 else 1 }
            .take(max)
    }

    /** The line under the tags after they were added: "Added #a #b". Blank for none. */
    fun addedLine(tags: List<String>): String = if (tags.isEmpty()) "" else "Added " + tags.joinToString(" ") { "#$it" }

    /** The AI service row's value in the Settings menu: "Auto" when it runs by itself, else On or Off. */
    fun menuValue(auto: Boolean, ready: Boolean, worksWithoutAi: Boolean): String = when {
        auto && (ready || worksWithoutAi) -> "Auto"
        ready -> "On"
        else -> "Off"
    }
}
