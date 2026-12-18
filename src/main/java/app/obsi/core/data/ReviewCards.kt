package app.obsi.core.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.io.File

/** Where one highlight is in its review schedule. A highlight with no card yet is new. */
@Serializable
data class ReviewCard(
    val id: String,
    val due: Long = 0L,
    /** How many times you kept it. The wait grows with each one. */
    val step: Int = 0,
    val dropped: Boolean = false,
    /** FSRS memory: about how many days until the chance to remember falls to 90%. 0 = not set yet. */
    val stability: Double = 0.0,
    /** FSRS: how hard this one is, 1 to 10. */
    val difficulty: Double = 0.0,
    /** When it was last kept. */
    val lastAt: Long = 0L,
    /** Like Anki: 0 new, 1 learning, 2 review, 3 relearning (failed, learning it again). */
    val state: Int = 0,
    /** Which learning step it is on: 0 is 1 minute, 1 is 10 minutes. */
    val learnStep: Int = 0,
    /** How many times you failed it after you knew it. */
    val lapses: Int = 0,
    /** When you first studied it. 0 = never. New cards a day count by this. */
    val firstAt: Long = 0L,
    /** Skipped until this time: buried. 0 = not skipped. */
    val buriedUntil: Long = 0L,
    /** You picked this highlight to memorize. Only picked ones come up in Review. */
    val chosen: Boolean = false,
) {
    /** A card from before states counts as a review card when it was ever kept. */
    val kind: Int get() = if (state == 0 && step > 0) REVIEW else state

    companion object {
        const val NEW = 0
        const val LEARNING = 1
        const val REVIEW = 2
        const val RELEARNING = 3
    }
}

/**
 * FSRS-6, the scheduler in Anki, with its default parameters (from open-spaced-repetition/py-fsrs).
 * Grades: 1 Again, 2 Hard, 3 Good, 4 Easy. Stability is about the days until the chance to remember
 * falls to 90%; difficulty is 1 to 10.
 */
object Fsrs {
    private val w = doubleArrayOf(
        0.212, 1.2931, 2.3065, 8.2956, 6.4133, 0.8334, 3.0194, 0.001, 1.8722, 0.1666,
        0.796, 1.4835, 0.0614, 0.2629, 1.6483, 0.6014, 1.8729, 0.5425, 0.0912, 0.0658, 0.1542,
    )
    private val DECAY = -w[20]
    private val FACTOR = Math.pow(0.9, 1 / DECAY) - 1
    /** Anki's default: a 90% chance to remember when a card comes back. */
    const val RETENTION = 0.9
    const val MAX_DAYS = 36500L
    private const val S_MIN = 0.001

    fun retrievability(days: Double, stability: Double): Double =
        if (stability <= 0) 0.0 else Math.pow(1 + FACTOR * days.coerceAtLeast(0.0) / stability, DECAY)

    private fun d0raw(g: Int) = w[4] - Math.exp(w[5] * (g - 1)) + 1
    private fun d0(g: Int) = d0raw(g).coerceIn(1.0, 10.0)

    /** The first memory of a card, from its first answer. */
    fun first(grade: Int): Pair<Double, Double> = w[grade - 1].coerceAtLeast(S_MIN) to d0(grade)

    /** Difficulty after an answer: a step down for Good or Easy, up for Again or Hard, slowing near 10, then a pull toward Easy's start. */
    fun nextDifficulty(d: Double, grade: Int): Double {
        val delta = -(w[6] * (grade - 3))
        val damped = d + (10.0 - d) * delta / 9.0
        return (w[7] * d0raw(4) + (1 - w[7]) * damped).coerceIn(1.0, 10.0)
    }

    /** A second answer the same day. */
    fun shortTerm(s: Double, grade: Int): Double {
        var inc = Math.exp(w[17] * (grade - 3 + w[18])) * Math.pow(s, -w[19])
        if (grade >= 2) inc = maxOf(inc, 1.0)
        return (s * inc).coerceAtLeast(S_MIN)
    }

    /** Stability after you remembered it ([grade] 2 to 4) with chance [r]. */
    fun recall(s: Double, d: Double, r: Double, grade: Int): Double {
        val hard = if (grade == 2) w[15] else 1.0
        val easy = if (grade == 4) w[16] else 1.0
        return (s * (1 + Math.exp(w[8]) * (11 - d) * Math.pow(s, -w[9]) * (Math.exp((1 - r) * w[10]) - 1) * hard * easy)).coerceAtLeast(S_MIN)
    }

    /** Stability after you forgot it. */
    fun forget(s: Double, d: Double, r: Double): Double {
        val long = w[11] * Math.pow(d, -w[12]) * (Math.pow(s + 1, w[13]) - 1) * Math.exp((1 - r) * w[14])
        val short = s / Math.exp(w[17] * w[18])
        return minOf(long, short).coerceAtLeast(S_MIN)
    }

    /** New stability and difficulty after [grade], [days] whole days after the last answer. */
    fun step(s: Double, d: Double, days: Double, grade: Int): Pair<Double, Double> {
        if (s <= 0) return first(grade)
        val nd = nextDifficulty(d, grade)
        val ns = when {
            days < 1 -> shortTerm(s, grade)
            grade == 1 -> forget(s, d, retrievability(days, s))
            else -> recall(s, d, retrievability(days, s), grade)
        }
        return ns to nd
    }

    /** Days to wait for a 90% chance to remember. */
    fun interval(stability: Double): Long {
        val days = stability / FACTOR * (Math.pow(RETENTION, 1 / DECAY) - 1)
        return Math.round(days).coerceIn(1L, MAX_DAYS)
    }

    /** Anki's fuzz: a review interval of 2.5 days or more moves a little, so cards made together spread out. [rnd] is 0 to 1. */
    fun fuzz(days: Long, rnd: Double): Long {
        if (days < 2.5) return days
        val ranges = arrayOf(doubleArrayOf(2.5, 7.0, 0.15), doubleArrayOf(7.0, 20.0, 0.1), doubleArrayOf(20.0, Double.MAX_VALUE, 0.05))
        val delta = 1.0 + ranges.sumOf { (start, end, f) -> f * maxOf(minOf(days.toDouble(), end) - start, 0.0) }
        var lo = Math.round(days - delta)
        val hi = minOf(Math.round(days + delta), MAX_DAYS)
        lo = minOf(maxOf(2L, lo), hi)
        return minOf(Math.floor(rnd * (hi - lo + 1) + lo).toLong(), MAX_DAYS)
    }

    /** Kept for old callers: the card after a Good answer. */
    fun good(stability: Double, difficulty: Double, days: Double): Pair<Double, Double> = step(stability, difficulty, days, 3)
}

/**
 * The review schedule, like Anki. A new highlight is ready a day after you make it, then goes through
 * learning steps, then FSRS-6 picks each wait. Dropping it only stops it coming back here. The highlight itself stays.
 */
open class ReviewCards(context: Context) : JsonFileStore<List<ReviewCard>>(File(context.filesDir, "review.json")) {
    private val appContext: Context? = context.applicationContext
    private val _state = MutableStateFlow(readOrNull().orEmpty().associateBy { it.id })
    val cards: StateFlow<Map<String, ReviewCard>> = _state.asStateFlow()

    override fun encode(value: List<ReviewCard>) = storeJson.encodeToString(ListSerializer(ReviewCard.serializer()), value)
    override fun decode(text: String) = storeJson.decodeFromString(ListSerializer(ReviewCard.serializer()), text)

    init {
        // The "picked" answer the other apps read is built from this schedule (SharedReview.picked).
        current = this
    }

    private fun save() {
        persist(_state.value.values.toList())
        // The Review widget shows the next card: a moment later, and only when there is one.
        appContext?.let { runCatching { app.obsi.core.widget.ReviewWidget.soon(it) } }
    }

    /** Puts in every card at once (another device's changes). */
    fun replaceAll(list: List<ReviewCard>) {
        _state.value = list.associateBy { it.id }
        save()
    }

    /** Changes every card in one step, from the cards as they are now. For DeviceSync.Collection's edit. */
    fun editAll(change: (List<ReviewCard>) -> List<ReviewCard>) {
        _state.update { m -> change(m.values.toList()).associateBy { it.id } }
        save()
    }

    private fun put(card: ReviewCard) {
        _state.update { it + (card.id to card) }
        save()
    }

    /** When [id] is next due, or null when it was dropped. A new one waits a day from [createdAt]. */
    fun dueAt(id: String, createdAt: Long): Long? {
        val c = _state.value[id]
        if (c?.dropped == true) return null
        return c?.due ?: (createdAt + DAY)
    }

    fun keep(id: String, now: Long = System.currentTimeMillis()) = put(answer(_state.value[id], id, GOOD, now))

    /** Your answer for [id]: [AGAIN] (forgot it) or [GOOD] (remembered it). */
    fun answer(id: String, grade: Int, now: Long = System.currentTimeMillis()) = put(answer(_state.value[id], id, grade, now))

    /** Picks a highlight to memorize, or takes it out of Review. Its schedule is kept either way. */
    fun choose(id: String, on: Boolean) {
        val c = _state.value[id] ?: ReviewCard(id)
        put(c.copy(chosen = on, dropped = if (on) false else c.dropped))
    }

    /** Picks many highlights to memorize at once, or takes them all out of Review, with one save. */
    fun chooseAll(ids: Collection<String>, on: Boolean) {
        if (ids.isEmpty()) return
        _state.update { m -> m + ids.associateWith { id -> (m[id] ?: ReviewCard(id)).let { c -> c.copy(chosen = on, dropped = if (on) false else c.dropped) } } }
        save()
    }

    /** Skip until tomorrow. Its schedule does not change. */
    fun bury(id: String, now: Long = System.currentTimeMillis()) {
        val c = _state.value[id] ?: ReviewCard(id)
        put(c.copy(buriedUntil = nextDayStart(now)))
    }

    /** Puts a card back the way it was. For Undo. A null [previous] means it had no card yet. */
    fun restore(id: String, previous: ReviewCard?) {
        _state.update { if (previous == null) it - id else it + (id to previous) }
        save()
    }

    /** Not now. Comes back tomorrow without counting as kept. */
    fun later(id: String, now: Long = System.currentTimeMillis()) = bury(id, now)

    /** Stop reviewing it. The highlight itself stays. */
    fun drop(id: String) {
        val c = _state.value[id] ?: ReviewCard(id)
        put(c.copy(dropped = true, chosen = false))
    }

    /** Does what another app asked: "keep" (Good), "again", "later" or "drop". */
    fun act(id: String, action: String) = when (action) {
        "keep" -> keep(id)
        "again" -> answer(id, AGAIN)
        "drop" -> drop(id)
        else -> later(id)
    }

    companion object {
        /** The app's review schedule, once it is made. Core reads it to know which highlights you picked. */
        @Volatile
        var current: ReviewCards? = null
            private set

        const val DAY = 24L * 60 * 60 * 1000
        const val MINUTE = 60_000L
        const val AGAIN = 1
        const val GOOD = 3
        /** Learning steps, like Anki's default: 1 minute, then 10 minutes. */
        val LEARN_STEPS = longArrayOf(1 * MINUTE, 10 * MINUTE)
        /** A failed card is learned again after 10 minutes. */
        const val RELEARN = 10 * MINUTE

        /** A new day starts at 4 am, like Anki, so a late night still counts as the same day. */
        fun dayStart(now: Long): Long {
            val c = java.util.Calendar.getInstance().apply { timeInMillis = now }
            if (c.get(java.util.Calendar.HOUR_OF_DAY) < 4) c.add(java.util.Calendar.DAY_OF_YEAR, -1)
            c.set(java.util.Calendar.HOUR_OF_DAY, 4); c.set(java.util.Calendar.MINUTE, 0); c.set(java.util.Calendar.SECOND, 0); c.set(java.util.Calendar.MILLISECOND, 0)
            return c.timeInMillis
        }
        fun nextDayStart(now: Long): Long = dayStart(now) + DAY

        /**
         * The card after an answer, the way Anki does it with FSRS-6 (py-fsrs flow).
         * New and learning: steps of 1 and 10 minutes; Good on the last step graduates to review.
         * Review: Good waits the FSRS days with Anki's fuzz; Again counts a lapse and relearns in 10 minutes.
         * Every answer updates the memory; a second answer the same day uses the short-term rule.
         */
        fun answer(c: ReviewCard?, id: String, grade: Int, now: Long): ReviewCard {
            val card = c ?: ReviewCard(id)
            val kind = card.kind
            val first = if (card.firstAt > 0) card.firstAt else now
            // A card from before FSRS gets a memory from the wait it had.
            var s0 = card.stability
            var d0 = card.difficulty
            if (s0 <= 0 && kind != ReviewCard.NEW) { s0 = DAYS[(card.step - 1).coerceIn(0, DAYS.lastIndex)].toDouble(); d0 = 5.0 }
            val (s, d) = if (kind == ReviewCard.NEW) Fsrs.first(grade) else Fsrs.step(s0, d0, wholeDays(card, s0, now), grade)
            val base = card.copy(stability = s, difficulty = d, lastAt = now, firstAt = first, buriedUntil = 0L)
            fun review(): ReviewCard {
                val rnd = java.util.Random(id.hashCode() * 31L + now / DAY).nextDouble()
                val days = Fsrs.fuzz(Fsrs.interval(s), rnd)
                return base.copy(state = ReviewCard.REVIEW, learnStep = 0, step = card.step + 1, due = now + days * DAY)
            }
            return when (kind) {
                ReviewCard.NEW, ReviewCard.LEARNING -> {
                    val at = if (kind == ReviewCard.NEW) 0 else card.learnStep
                    when {
                        grade == AGAIN -> base.copy(state = ReviewCard.LEARNING, learnStep = 0, due = now + LEARN_STEPS[0])
                        at + 1 >= LEARN_STEPS.size -> review()
                        else -> base.copy(state = ReviewCard.LEARNING, learnStep = at + 1, due = now + LEARN_STEPS[at + 1])
                    }
                }
                ReviewCard.RELEARNING ->
                    if (grade == AGAIN) base.copy(learnStep = 0, due = now + RELEARN) else review()
                else ->
                    if (grade == AGAIN) base.copy(state = ReviewCard.RELEARNING, learnStep = 0, lapses = card.lapses + 1, due = now + RELEARN)
                    else review()
            }
        }

        /** Whole days since the last answer, as FSRS counts them. */
        private fun wholeDays(c: ReviewCard, s: Double, now: Long): Double {
            val last = c.lastAt.takeIf { it > 0 } ?: (c.due - (s * DAY).toLong())
            return Math.floor((now - last).coerceAtLeast(0L).toDouble() / DAY)
        }

        /** When an answer would bring the card back, as Anki shows it over the button: "<1m", "<10m", "4d", "1.5mo". */
        fun preview(c: ReviewCard?, id: String, grade: Int, now: Long): String = waitLabel(answer(c, id, grade, now).due - now)

        fun waitLabel(ms: Long): String {
            val min = ms / MINUTE.toDouble()
            val days = ms / DAY.toDouble()
            fun one(x: Double) = if (x < 10) String.format(java.util.Locale.US, "%.1f", x).removeSuffix(".0") else Math.round(x).toString()
            return when {
                min <= 1.0 -> "<1m"
                min < 60 -> "<${Math.round(min)}m"
                days < 1 -> "${Math.round(min / 60)}h"
                days < 30 -> "${Math.round(days)}d"
                days < 365 -> "${one(days / 30)}mo"
                else -> "${one(days / 365)}y"
            }
        }

        /** The card after you keep it: a Good answer. */
        fun next(c: ReviewCard?, id: String, now: Long): ReviewCard = answer(c, id, GOOD, now)
        val DAYS = longArrayOf(1, 3, 7, 16, 35, 90, 180)
    }
}
