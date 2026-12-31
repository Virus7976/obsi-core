package app.obsi.core.notify

import kotlin.random.Random

/*
 * Varied notice wording, shared by every Obsi app (first made in ObsiTime, now here so every app uses one copy).
 *
 * A notice kind has a pool of [Phrase]s: a title and a text with {name} placeholders. Each time the app posts that
 * kind it asks a [Wordsmith] for one, with the real values (task name, time left, the next block). The smith:
 *  - uses only phrases whose every placeholder has a value, so no "{next}" or empty gap ever shows,
 *  - never repeats one of the last few it used for that kind (remembered across restarts by a [PickMemory]),
 *  - in [Wording.PLAIN] always gives the first phrase that fits, so the wording is the same every time.
 * Templates, never generated text.
 */

/** One wording of a notice. [title] and [text] may hold {name} placeholders. The first of a pool is the plain one. */
data class Phrase(val title: String, val text: String = "")

/** Settings › Notifications › Wording, one choice for every Obsi app (AppSettings.noticeWording). */
enum class Wording(val key: String, val label: String) {
    VARIED("varied", "Varied"),
    PLAIN("plain", "Plain");

    companion object {
        /** The stored [key] back to a choice; anything unknown is [VARIED], the default. */
        fun of(key: String?): Wording = entries.firstOrNull { it.key == key } ?: VARIED
        /** (key, label) pairs for a choice row. */
        val CHOICES: List<Pair<String, String>> get() = entries.map { it.key to it.label }
    }
}

object VariedWords {
    private val SLOT = Regex("""\{(\w+)\}""") // the closing brace escaped: Android's ICU regex refuses a bare one

    /** The placeholder names in [p]. */
    fun needs(p: Phrase): Set<String> = (SLOT.findAll(p.title) + SLOT.findAll(p.text)).map { it.groupValues[1] }.toSet()

    /** True when every placeholder of [p] has a value that is not blank. */
    fun fits(p: Phrase, vars: Map<String, String>): Boolean = needs(p).all { !vars[it].isNullOrBlank() }

    /** [template] with each {name} replaced by its value; an unknown one is left out. Spaces are tidied. */
    fun fill(template: String, vars: Map<String, String>): String =
        SLOT.replace(template) { m -> vars[m.groupValues[1]].orEmpty() }.replace(Regex(" {2,}"), " ").trim()

    fun fill(p: Phrase, vars: Map<String, String>): Phrase = Phrase(fill(p.title, vars), fill(p.text, vars))

    /**
     * The index in [pool] to use, or null when no phrase fits [vars]. [plain]: the first that fits, always.
     * Else a random fitting one that is not among [recent] (latest last), as far as there are enough to choose from:
     * with n fitting phrases, at most n - 1 recent ones are held back, so there is always a choice.
     */
    fun choose(pool: List<Phrase>, vars: Map<String, String>, recent: List<Int>, plain: Boolean, random: Random = Random.Default): Int? {
        val fit = pool.indices.filter { fits(pool[it], vars) }
        if (fit.isEmpty()) return null
        if (plain) return fit.first()
        val hold = recent.filter { it in fit }.takeLast(fit.size - 1).toSet()
        val open = fit.filter { it !in hold }
        return open[random.nextInt(open.size)]
    }

    /** [recent] with [picked] added at the end, keeping the last [size]. */
    fun remember(recent: List<Int>, picked: Int, size: Int): List<Int> = (recent.filter { it != picked } + picked).takeLast(size)

    /** "3,7,1" to a list and back, for storage. */
    fun decode(s: String?): List<Int> = s.orEmpty().split(',').mapNotNull { it.trim().toIntOrNull() }
    fun encode(l: List<Int>): String = l.joinToString(",")
}

/** Where the last picks of each kind are kept, so a restart does not repeat them. */
interface PickMemory {
    fun recent(kind: String): List<Int>
    fun save(kind: String, recent: List<Int>)
}

/** A [PickMemory] in memory only: for tests and previews. */
class MemoryPicks : PickMemory {
    private val map = HashMap<String, List<Int>>()
    override fun recent(kind: String): List<Int> = map[kind].orEmpty()
    override fun save(kind: String, recent: List<Int>) { map[kind] = recent }
}

/**
 * Picks and fills wording. [wording] is read on every pick, so a change in Settings counts at once.
 * [memory]: how many recent picks of a kind are held back (4 by default: with 10 phrases, the same one comes back
 * at the soonest after 5 notices).
 */
class Wordsmith(
    private val picks: PickMemory,
    private val wording: () -> Wording,
    private val random: Random = Random.Default,
    private val memory: Int = 4,
) {
    /** The filled phrase for [kind] from [pool], or null when none fits [vars]. Plain picks are not remembered. */
    fun say(kind: String, pool: List<Phrase>, vars: Map<String, String>): Phrase? {
        val plain = wording() == Wording.PLAIN
        val recent = picks.recent(kind)
        val i = VariedWords.choose(pool, vars, recent, plain, random) ?: return null
        if (!plain) picks.save(kind, VariedWords.remember(recent, i, memory))
        return VariedWords.fill(pool[i], vars)
    }
}
