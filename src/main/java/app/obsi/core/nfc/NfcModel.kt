package app.obsi.core.nfc

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.random.Random

/*
 * NFC tags, the way every Obsi app sees them. A tag is a sticker, card or key fob. Each one runs a recipe: an
 * ordered list of steps, each step one action some Obsi app offers ("Start Work" in ObsiTime, "Sleep in 30 min"
 * in ObsiTube). A tag can hold more than one recipe: they take turns (tap 1 starts, tap 2 stops), or the first one
 * whose conditions fit runs (mornings one thing, evenings another). Steps and recipes can have conditions.
 *
 * No Android in this file, so all of it is unit tested.
 */

/** How a tag with more than one recipe picks the one to run. */
@Serializable
enum class TagMode {
    /** The first recipe whose conditions fit. With one recipe: that one. */
    First,
    /** Tap 1 runs the first recipe, tap 2 the next, then round again. */
    Turns,
}

/** What a condition looks at. */
@Serializable
enum class CondKind { Time, Days, Timer, FirstToday }

/**
 * One condition. Flat, so the JSON is plain and travels between app versions.
 *  - [CondKind.Time]: from [from] to [to], minutes of the day. Wraps past midnight when [to] is before [from].
 *  - [CondKind.Days]: on these weekdays, 1 Monday to 7 Sunday.
 *  - [CondKind.Timer]: [on] true while ObsiTime tracks something ([path] set: that path or one under it); false
 *    while it does not.
 *  - [CondKind.FirstToday]: [on] true only on the first tap of the day; false on every tap after it.
 */
@Serializable
data class NfcCondition(
    val kind: CondKind,
    val from: Int = 0,
    val to: Int = 0,
    val days: List<Int> = emptyList(),
    val on: Boolean = true,
    val path: String = "",
)

/**
 * One step: action [action] of app [app] (an [app.obsi.core.ObsiApp] name; blank for actions any Obsi app runs, like
 * Show a notice). [title] is the action's name when it was picked, kept so the step still reads well on a phone
 * without that app. [args] are the action's settings; a picked value keeps its label in "<key>.label".
 * [front]: the action needs its app on screen (it opens something, or starts playing).
 */
@Serializable
data class NfcStep(
    val id: String,
    val app: String = "",
    val action: String,
    val title: String = "",
    val args: Map<String, String> = emptyMap(),
    val conditions: List<NfcCondition> = emptyList(),
    val front: Boolean = false,
    /** Turned off for now, without losing it. */
    val off: Boolean = false,
)

/** An ordered list of steps, with conditions for the whole of it. */
@Serializable
data class NfcRecipe(
    val id: String = "",
    val steps: List<NfcStep> = emptyList(),
    val conditions: List<NfcCondition> = emptyList(),
)

/** One tag and what it does. */
@Serializable
data class NfcTag(
    val id: String,
    val name: String,
    /** One of [NfcIcons]. */
    val icon: String = "nfc",
    /** The hardware ids this tag answers to, as hex. A tag you never wrote is known by these alone. */
    val uids: List<String> = emptyList(),
    /** Written with this tag's Obsi link, so a tap opens an Obsi app even when none is open. */
    val written: Boolean = false,
    /** Made read only. It can never be written again. */
    val locked: Boolean = false,
    /** The app the written tag opens ([app.obsi.core.ObsiApp] name). */
    val opensIn: String = "",
    val mode: TagMode = TagMode.First,
    /** With [TagMode.Turns]: start again from the first recipe when the last tap is older than this. 0: never. */
    val resetHours: Int = 12,
    val recipes: List<NfcRecipe> = listOf(NfcRecipe()),
    /** Taps do nothing for now. */
    val paused: Boolean = false,
    /** No notice after a tap, only the buzz. */
    val quiet: Boolean = false,
    val createdAt: Long = 0L,
    val editedAt: Long = 0L,
)

/** What this phone remembers about the taps of one tag. */
@Serializable
data class NfcTapState(
    val lastAt: Long = 0L,
    val count: Int = 0,
    /** With [TagMode.Turns]: the recipe the next tap tries first. */
    val next: Int = 0,
    val lastRecipe: Int = -1,
    /** The day of the last tap, "2026-12-23", and how many taps that day. */
    val day: String = "",
    val todayCount: Int = 0,
)

/** Everything kept: the tags, their taps, deleted tags (so a delete reaches the other apps), two switches. */
@Serializable
data class NfcDoc(
    val version: Int = 1,
    val tags: List<NfcTag> = emptyList(),
    val taps: Map<String, NfcTapState> = emptyMap(),
    /** Deleted tag id to when it was deleted. */
    val gone: Map<String, Long> = emptyMap(),
    /** A tap on a tag that is not set up asks to set it up. */
    val answerUnknown: Boolean = true,
    /** While an Obsi app is open, it reads every tag itself, so no app chooser comes up. */
    val catchWhileOpen: Boolean = true,
    val settingsAt: Long = 0L,
)

/** The file a set of tags moves in, to the vault or another phone. Taps stay behind. */
@Serializable
data class NfcExport(
    val obsiNfc: Int = 1,
    val from: String = "",
    val at: Long = 0L,
    val tags: List<NfcTag> = emptyList(),
)

/** What a tap knows about the moment. */
data class NfcFacts(
    /** Minute of the day, 0 to 1439. */
    val minute: Int,
    /** 1 Monday to 7 Sunday. */
    val weekday: Int,
    /** What ObsiTime tracks now, or null. */
    val timer: String?,
    /** No tap of this tag yet today. */
    val firstToday: Boolean,
)

/** The recipe a tap runs, and the steps of it that pass their conditions. */
data class NfcPick(val recipe: Int, val steps: List<NfcStep>)

/** The icons a tag can have. Names only: the screen maps them to pictures. */
object NfcIcons {
    val all = listOf(
        "nfc" to "Tag", "desk" to "Desk", "home" to "Home", "bed" to "Bed", "car" to "Car", "book" to "Book",
        "run" to "Run", "coffee" to "Coffee", "music" to "Music", "school" to "School", "work" to "Work",
        "kitchen" to "Kitchen", "gym" to "Gym", "door" to "Door", "tv" to "TV", "moon" to "Night",
    )

    fun label(id: String): String = all.firstOrNull { it.first == id }?.second ?: "Tag"
}

object NfcModel {
    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        explicitNulls = false
        coerceInputValues = true
    }

    private const val ID_CHARS = "abcdefghijkmnpqrstuvwxyz23456789"

    /** A short id: 10 letters and digits, no look-alikes. Short, so a written tag holds it with room to spare. */
    fun newId(random: Random = Random.Default): String = buildString { repeat(10) { append(ID_CHARS[random.nextInt(ID_CHARS.length)]) } }

    // ------------------------------------------------------------------ conditions

    /** True when [path] is [under] or a path inside it, case and spaces aside. */
    fun isUnder(path: String, under: String): Boolean {
        fun key(s: String) = s.trim().trim('/').lowercase().replace(Regex("\\s*/\\s*"), "/")
        val p = key(path)
        val u = key(under)
        if (u.isEmpty()) return p.isNotEmpty()
        return p == u || p.startsWith("$u/")
    }

    fun passes(c: NfcCondition, f: NfcFacts): Boolean = when (c.kind) {
        CondKind.Time -> {
            val from = c.from.coerceIn(0, 1439)
            val to = c.to.coerceIn(0, 1440)
            when {
                from == to -> true
                from < to -> f.minute in from until to
                else -> f.minute >= from || f.minute < to
            }
        }
        CondKind.Days -> c.days.isEmpty() || f.weekday in c.days
        CondKind.Timer -> {
            val runs = f.timer != null && (c.path.isBlank() || isUnder(f.timer, c.path))
            if (c.on) runs else !runs
        }
        CondKind.FirstToday -> if (c.on) f.firstToday else !f.firstToday
    }

    fun passesAll(list: List<NfcCondition>, f: NfcFacts): Boolean = list.all { passes(it, f) }

    // ------------------------------------------------------------------ which recipe a tap runs

    /** The turn order starts over: the last tap is older than [NfcTag.resetHours]. */
    fun stale(tag: NfcTag, state: NfcTapState, now: Long): Boolean =
        tag.resetHours > 0 && state.lastAt > 0 && now - state.lastAt > tag.resetHours * 3_600_000L

    /** True when no tap of the tag was counted on [day] yet. */
    fun firstToday(state: NfcTapState, day: String): Boolean = state.day != day || state.todayCount == 0

    /** The recipe a tap runs now, with its steps that pass. Null when no recipe fits. */
    fun pick(tag: NfcTag, state: NfcTapState, f: NfcFacts, now: Long): NfcPick? {
        val n = tag.recipes.size
        if (n == 0) return null
        fun fits(i: Int) = passesAll(tag.recipes[i].conditions, f)
        val index = when (tag.mode) {
            TagMode.First -> (0 until n).firstOrNull(::fits)
            TagMode.Turns -> {
                val start = if (stale(tag, state, now)) 0 else Math.floorMod(state.next, n)
                (0 until n).map { (start + it) % n }.firstOrNull(::fits)
            }
        } ?: return null
        val steps = tag.recipes[index].steps.filter { !it.off && passesAll(it.conditions, f) }
        return NfcPick(index, steps)
    }

    /** The tap state after a tap on [day] that ran [pick] (null: nothing fit, the turn stays). */
    fun tapped(tag: NfcTag, state: NfcTapState, pick: NfcPick?, now: Long, day: String): NfcTapState {
        val n = tag.recipes.size.coerceAtLeast(1)
        return state.copy(
            lastAt = now,
            count = state.count + 1,
            next = if (pick != null && tag.mode == TagMode.Turns) (pick.recipe + 1) % n else state.next,
            lastRecipe = pick?.recipe ?: state.lastRecipe,
            day = day,
            todayCount = if (state.day == day) state.todayCount + 1 else 1,
        )
    }

    // ------------------------------------------------------------------ finding a tag

    /** The tag a read belongs to: by its written Obsi id first, else by its hardware id. */
    fun find(doc: NfcDoc, obsiId: String?, uid: String?): NfcTag? {
        if (!obsiId.isNullOrBlank()) doc.tags.firstOrNull { it.id == obsiId }?.let { return it }
        val u = uid?.uppercase()?.takeIf { it.isNotBlank() } ?: return null
        return doc.tags.firstOrNull { t -> t.uids.any { it.equals(u, true) } }
    }

    // ------------------------------------------------------------------ changes

    /** [doc] with [tag] put in (new or changed), stamped [now]. */
    fun put(doc: NfcDoc, tag: NfcTag, now: Long): NfcDoc {
        val t = tag.copy(editedAt = maxOf(now, tag.editedAt + 1), createdAt = if (tag.createdAt == 0L) now else tag.createdAt)
        val i = doc.tags.indexOfFirst { it.id == t.id }
        val tags = if (i < 0) doc.tags + t else doc.tags.toMutableList().also { it[i] = t }
        // A hardware id belongs to one tag: taken off any other that had it.
        val cleaned = tags.map { o -> if (o.id != t.id && o.uids.any { u -> t.uids.any { it.equals(u, true) } }) o.copy(uids = o.uids.filterNot { u -> t.uids.any { it.equals(u, true) } }, editedAt = maxOf(now, o.editedAt + 1)) else o }
        return doc.copy(tags = cleaned, gone = doc.gone - t.id)
    }

    /** [doc] without the tag [id]. The deletion is remembered, so it reaches the other apps. */
    fun remove(doc: NfcDoc, id: String, now: Long): NfcDoc =
        doc.copy(tags = doc.tags.filterNot { it.id == id }, taps = doc.taps - id, gone = doc.gone + (id to now))

    /** A copy of [tag] with a new id, no hardware ids and not written: a physical tag runs one recipe. */
    fun duplicate(tag: NfcTag, now: Long, random: Random = Random.Default): NfcTag = tag.copy(
        id = newId(random),
        name = copyName(tag.name),
        uids = emptyList(), written = false, locked = false,
        recipes = tag.recipes.map { r -> r.copy(id = newId(random), steps = r.steps.map { it.copy(id = newId(random)) }) },
        createdAt = now, editedAt = now,
    )

    /** [tag] with recipe [index] moved [by] places (−1 up, 1 down), kept inside the list. */
    fun moveRecipe(tag: NfcTag, index: Int, by: Int): NfcTag {
        if (index !in tag.recipes.indices) return tag
        val j = (index + by).coerceIn(0, tag.recipes.lastIndex)
        if (j == index) return tag
        val list = tag.recipes.toMutableList()
        list.add(j, list.removeAt(index))
        return tag.copy(recipes = list)
    }

    /**
     * The turn the next tap tries after recipe [index] moved [by]: it follows the recipe it pointed at, so moving
     * tap 2 above tap 1 does not change what the next tap does.
     */
    fun movedNext(state: NfcTapState, size: Int, index: Int, by: Int): NfcTapState {
        if (size <= 1 || index !in 0 until size) return state
        val j = (index + by).coerceIn(0, size - 1)
        if (j == index) return state
        val order = (0 until size).toMutableList()
        order.add(j, order.removeAt(index))
        val next = order.indexOf(Math.floorMod(state.next, size))
        val last = if (state.lastRecipe in 0 until size) order.indexOf(state.lastRecipe) else state.lastRecipe
        return state.copy(next = next, lastRecipe = last)
    }

    /**
     * [doc] with recipe [recipeId] of tag [tagId] moved [by] places, and its turn moved with it ([movedNext]). Both
     * come from [doc] itself, so a second tap on an arrow before the screen caught up still keeps them together.
     * [at] is where the screen showed the recipe; when that is stale the recipe is found by its id.
     */
    fun moveRecipeIn(doc: NfcDoc, tagId: String, recipeId: String, at: Int, by: Int, now: Long): NfcDoc {
        val tag = doc.tags.firstOrNull { it.id == tagId } ?: return doc
        val index = if (tag.recipes.getOrNull(at)?.id == recipeId) at else tag.recipes.indexOfFirst { it.id == recipeId }
        if (index < 0) return doc
        val moved = moveRecipe(tag, index, by)
        if (moved === tag) return doc
        val out = put(doc, moved, now)
        val st = out.taps[tagId] ?: return out
        return out.copy(taps = out.taps + (tagId to movedNext(st, tag.recipes.size, index, by)))
    }

    /** "Desk" to "Desk copy", "Desk copy" to "Desk copy 2". */
    fun copyName(name: String): String {
        val m = Regex("^(.*) copy(?: (\\d+))?$").find(name.trim()) ?: return "${name.trim()} copy"
        val n = m.groupValues[2].toIntOrNull() ?: 1
        return "${m.groupValues[1]} copy ${n + 1}"
    }

    /** A name for a new tag: "Tag 1", or the next number free. */
    fun nextName(doc: NfcDoc): String {
        val used = doc.tags.map { it.name.trim().lowercase() }.toSet()
        var i = doc.tags.size + 1
        while ("tag $i" in used) i++
        return "Tag $i"
    }

    // ------------------------------------------------------------------ between apps and phones

    /**
     * Two copies made one: per tag the newest edit wins, a deletion newer than a tag's last edit removes it, per tag
     * the newest tap state wins, and the switches go with the newest settings stamp. [a]'s order first.
     */
    fun merge(a: NfcDoc, b: NfcDoc): NfcDoc {
        val gone = (a.gone.keys + b.gone.keys).associateWith { maxOf(a.gone[it] ?: 0L, b.gone[it] ?: 0L) }
        val ids = LinkedHashSet<String>().apply { a.tags.forEach { add(it.id) }; b.tags.forEach { add(it.id) } }
        val tags = ids.mapNotNull { id ->
            val x = a.tags.firstOrNull { it.id == id }
            val y = b.tags.firstOrNull { it.id == id }
            val t = when {
                x == null -> y
                y == null -> x
                y.editedAt > x.editedAt -> y
                else -> x
            } ?: return@mapNotNull null
            if ((gone[id] ?: -1L) >= t.editedAt) null else t
        }
        val alive = tags.map { it.id }.toSet()
        val taps = (a.taps.keys + b.taps.keys).filter { it in alive }.associateWith { k ->
            val x = a.taps[k]
            val y = b.taps[k]
            if (x == null) y!! else if (y == null) x else if (y.lastAt > x.lastAt) y else x
        }
        val s = if (b.settingsAt > a.settingsAt) b else a
        return a.copy(tags = tags, taps = taps, gone = gone, answerUnknown = s.answerUnknown, catchWhileOpen = s.catchWhileOpen, settingsAt = s.settingsAt)
    }

    /** How an import went. */
    data class Imported(val doc: NfcDoc, val added: Int, val updated: Int, val same: Int)

    /** Takes [incoming] tags in: new ones are added, newer edits replace, older ones are left. */
    fun import(doc: NfcDoc, incoming: List<NfcTag>, now: Long): Imported {
        var d = doc
        var added = 0
        var updated = 0
        var same = 0
        for (t in incoming) {
            if (t.id.isBlank() || t.name.isBlank()) continue
            val had = d.tags.firstOrNull { it.id == t.id }
            when {
                had == null -> { d = put(d, t.copy(editedAt = maxOf(t.editedAt, 1L)), maxOf(now, t.editedAt)); added++ }
                t.editedAt > had.editedAt -> { d = put(d, t, t.editedAt); updated++ }
                else -> same++
            }
        }
        return Imported(d, added, updated, same)
    }

    fun exportText(doc: NfcDoc, from: String, now: Long): String =
        json.encodeToString(NfcExport.serializer(), NfcExport(1, from, now, doc.tags))

    /** The tags in an export file. Null when it is not one. */
    fun readExport(text: String): List<NfcTag>? = runCatching {
        val e = json.decodeFromString(NfcExport.serializer(), text)
        e.tags.takeIf { e.obsiNfc >= 1 }
    }.getOrNull()

    fun encode(doc: NfcDoc): String = json.encodeToString(NfcDoc.serializer(), doc)

    fun decode(text: String): NfcDoc? = runCatching { json.decodeFromString(NfcDoc.serializer(), text) }.getOrNull()

    // ------------------------------------------------------------------ words

    /** "9:00" for a minute of the day. */
    fun clock(minute: Int): String {
        val m = Math.floorMod(minute, 1440)
        return "${m / 60}:${(m % 60).toString().padStart(2, '0')}"
    }

    /** A typed time as a minute of the day: "7", "7:45", "745", "19:30", "7pm", "7:30 am". Null when it is not one. */
    fun parseClock(text: String): Int? {
        val t = text.trim().lowercase().replace(" ", "").replace(".", ":")
        val m = Regex("^(\\d{1,2})(?::?(\\d{2}))?(am|pm|a|p)?$").find(t) ?: return null
        var h = m.groupValues[1].toInt()
        val min = m.groupValues[2].ifEmpty { "0" }.toInt()
        val half = m.groupValues[3]
        if (min > 59) return null
        if (half.isNotEmpty()) {
            if (h !in 1..12) return null
            if (half.startsWith("p") && h != 12) h += 12
            if (half.startsWith("a") && h == 12) h = 0
        }
        if (h > 23) return null
        return h * 60 + min
    }

    private val dayNames = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")

    /** "Weekdays", "Weekends", "Mon, Wed". */
    fun daysText(days: List<Int>): String {
        val d = days.filter { it in 1..7 }.distinct().sorted()
        return when {
            d.isEmpty() || d.size == 7 -> "Every day"
            d == listOf(1, 2, 3, 4, 5) -> "Weekdays"
            d == listOf(6, 7) -> "Weekends"
            else -> d.joinToString(", ") { dayNames[it - 1] }
        }
    }

    /** A condition in a few words. */
    fun conditionText(c: NfcCondition): String = when (c.kind) {
        CondKind.Time -> "${clock(c.from)} to ${clock(c.to)}"
        CondKind.Days -> daysText(c.days)
        CondKind.Timer -> when {
            c.path.isNotBlank() && c.on -> "While ${c.path} runs"
            c.path.isNotBlank() -> "Unless ${c.path} runs"
            c.on -> "While a timer runs"
            else -> "When no timer runs"
        }
        CondKind.FirstToday -> if (c.on) "First tap today" else "After the first tap today"
    }

    fun conditionsText(list: List<NfcCondition>): String = list.joinToString(" · ") { conditionText(it) }

    /** A step in a few words: "Start: Work", "Sleep timer: 30 min". */
    fun stepText(s: NfcStep): String {
        val main = s.args.entries.firstOrNull { !it.key.endsWith(".label") && it.value.isNotBlank() }
        val shown = main?.let { s.args[it.key + ".label"] ?: it.value }
        val title = s.title.ifBlank { s.action }
        return if (shown.isNullOrBlank()) title else "$title: $shown"
    }

    /** What a tag does, in one line, for its row. */
    fun summary(tag: NfcTag): String {
        if (tag.recipes.all { it.steps.isEmpty() }) return "Does nothing yet"
        val first = tag.recipes.first { it.steps.isNotEmpty() }
        val line = first.steps.filter { !it.off }.joinToString(" · ") { stepText(it) }.ifBlank { "Steps turned off" }
        return when {
            tag.recipes.size > 1 && tag.mode == TagMode.Turns -> "Takes turns: $line, then ${tag.recipes.size - 1} more"
            tag.recipes.size > 1 -> "$line, or ${tag.recipes.size - 1} more"
            else -> line
        }
    }

    /** "Just now", "5 min ago", "3 h ago", "2 days ago", "Never". */
    fun ago(at: Long, now: Long): String {
        if (at <= 0L) return "Never"
        val min = (now - at) / 60_000L
        return when {
            min < 1 -> "Just now"
            min < 60 -> "$min min ago"
            min < 60 * 24 -> "${min / 60} h ago"
            min < 60 * 24 * 2 -> "Yesterday"
            else -> "${min / (60 * 24)} days ago"
        }
    }
}
