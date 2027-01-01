package app.obsi.core.time

/** `one-thing-done`: yes | partly | no. */
enum class OneThingDone(val id: String) {
    Yes("yes"), Partly("partly"), No("no");

    companion object {
        fun of(v: String?): OneThingDone? = v?.jsTrim()?.lowercase()?.let { s -> entries.firstOrNull { it.id == s } }
    }
}

/** `in-the-way`: what stopped the one thing. The label is what the Review chip says. */
enum class InTheWay(val id: String, val label: String) {
    Distracted("distracted", "Distracted"),
    Tired("tired", "Tired"),
    Avoided("avoided", "Avoided it"),
    Urgent("urgent", "Something urgent"),
    PlanOff("plan-off", "Plan was off");

    companion object {
        private val NOT_WORD = Regex("""[^a-z]+""")

        /** An id or a chip label in any case ("Avoided it", "plan was off"); null for free text. */
        fun of(v: String?): InTheWay? {
            val s = v?.jsTrim()?.lowercase()?.replace(NOT_WORD, "") ?: return null
            if (s.isEmpty()) return null
            return entries.firstOrNull { it.id.replace(NOT_WORD, "") == s || it.label.lowercase().replace(NOT_WORD, "") == s }
        }
    }
}

/** `tried`: whether yesterday's "Try next" line was kept. */
enum class Tried(val id: String) {
    Kept("kept"), Drop("drop");

    companion object {
        fun of(v: String?): Tried? = v?.jsTrim()?.lowercase()?.let { s -> entries.firstOrNull { it.id == s } }
    }
}

/**
 * The day's one thing: "If I got one thing done today, what would make it a good day?" Kept in the daily note's
 * front matter:
 *
 *   one-thing: Finish the physics lab
 *   one-thing-path: School/Physics
 *   one-thing-done: partly
 *   in-the-way: tired
 *   tried: kept
 *
 * [inTheWay] is kept as written, so free text survives; [inTheWayKind] reads one of the five chips from it.
 * The one thing links to a daily task when [text] is that task's name.
 */
data class OneThing(
    val text: String = "",
    val path: String = "",
    val done: OneThingDone? = null,
    val inTheWay: String = "",
    val tried: Tried? = null,
) {
    val inTheWayKind: InTheWay? get() = InTheWay.of(inTheWay)
    val isSet: Boolean get() = text.isNotBlank()
}

object OneThings {
    const val KEY = "one-thing"
    const val KEY_PATH = "one-thing-path"
    const val KEY_DONE = "one-thing-done"
    const val KEY_IN_THE_WAY = "in-the-way"
    const val KEY_TRIED = "tried"
    val KEYS = listOf(KEY, KEY_PATH, KEY_DONE, KEY_IN_THE_WAY, KEY_TRIED)

    /** Share of a critical block kept that counts the one thing as done. */
    const val KEPT_SHARE = 0.5

    private fun str(v: Any?): String = (v as? String)?.jsTrim().orEmpty()

    /** The one thing from a daily note's text; every field empty when the note has none. */
    fun read(text: String): OneThing {
        val f = TimeFrontmatter.read(text)
        return OneThing(
            text = str(f[KEY]),
            path = TimePaths.cleanPath(str(f[KEY_PATH])),
            done = OneThingDone.of(str(f[KEY_DONE])),
            inTheWay = str(f[KEY_IN_THE_WAY]),
            tried = Tried.of(str(f[KEY_TRIED])),
        )
    }

    /**
     * The note with its one thing set to [o], by line: each key that changed is set, an empty one is taken out, and
     * every other key and line stays byte for byte. The same text when nothing changed. Never adds front matter for
     * an empty one thing.
     */
    fun write(text: String, o: OneThing): String {
        val l = Lines(text)
        val values = listOf(
            KEY to o.text.jsTrim().takeIf { it.isNotEmpty() }?.let { TimeFrontmatter.yamlText(it) },
            KEY_PATH to TimePaths.cleanPath(o.path).takeIf { it.isNotEmpty() }?.let { TimeFrontmatter.yamlText(it) },
            // Plain words on purpose: yamlText would quote "yes" and "no".
            KEY_DONE to o.done?.id,
            KEY_IN_THE_WAY to o.inTheWay.jsTrim().takeIf { it.isNotEmpty() }?.let { TimeFrontmatter.yamlText(it) },
            KEY_TRIED to o.tried?.id,
        )
        val have = TimeFrontmatter.read(l)
        var changed = false
        for ((k, v) in values) {
            if (v == null) {
                if (have.containsKey(k) && TimeFrontmatter.removeKey(l, k)) changed = true
            } else if (TimeFrontmatter.setKey(l, k, v)) changed = true
        }
        return if (changed) l.toString() else text
    }

    /**
     * Whether the one thing counts as done without asking, else null (ask in Review: Done / Partly / No).
     * The answer already given wins. Otherwise done when its daily task was ticked ([tickedTasks] holds
     * [DailyTasks.key]s of the day's ticked tasks), when its critical block was kept at least half
     * ([criticalKeptShare], 0..1, null when there is none), or when its path's count target was reached.
     */
    fun autoDone(oneThing: OneThing, tickedTasks: Set<String>, criticalKeptShare: Double?, countReached: Boolean): OneThingDone? {
        oneThing.done?.let { return it }
        if (!oneThing.isSet && oneThing.path.isEmpty()) return null
        if (oneThing.isSet && DailyTasks.key(oneThing.text) in tickedTasks) return OneThingDone.Yes
        if (criticalKeptShare != null && criticalKeptShare >= KEPT_SHARE) return OneThingDone.Yes
        if (countReached) return OneThingDone.Yes
        return null
    }
}
