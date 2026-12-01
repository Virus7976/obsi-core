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
)

/**
 * FSRS 4.5, the scheduler Anki uses, with its default weights. Keep counts as "Good". The wait grows with
 * how well you remember, and a highlight you come back to late grows more.
 */
object Fsrs {
    private val w = doubleArrayOf(0.4872, 1.4003, 3.7145, 13.8206, 5.1618, 1.2298, 0.8975, 0.031, 1.6474, 0.1367, 1.0461, 2.1072, 0.0793, 0.3246, 1.587, 0.2272, 2.8755)
    private const val DECAY = -0.5
    private const val FACTOR = 19.0 / 81.0
    private const val GOOD = 3

    fun retrievability(days: Double, stability: Double): Double = Math.pow(1 + FACTOR * days / stability, DECAY)

    private fun d0(g: Int) = (w[4] - (g - 3) * w[5]).coerceIn(1.0, 10.0)

    /** The card after a "Good" answer [days] after the last one. */
    fun good(stability: Double, difficulty: Double, days: Double): Pair<Double, Double> {
        if (stability <= 0.0) return w[GOOD - 1] to d0(GOOD)
        val r = retrievability(days.coerceAtLeast(0.0), stability)
        val d = (w[7] * d0(4) + (1 - w[7]) * (difficulty - w[6] * (GOOD - 3))).coerceIn(1.0, 10.0)
        val s = stability * (Math.exp(w[8]) * (11 - difficulty) * Math.pow(stability, -w[9]) * (Math.exp(w[10] * (1 - r)) - 1) + 1)
        return s to d
    }

    /** Days to wait for a 90% chance to remember: about the stability. */
    fun interval(stability: Double): Long = Math.round(stability).coerceIn(1L, 3650L)
}

/**
 * The review schedule. A new highlight comes back after a day. Each time you keep it, FSRS picks the next
 * wait (about 4, then 14, then 45 days and on). Dropping it only stops it coming back here. The highlight itself stays.
 */
open class ReviewCards(context: Context) : JsonFileStore<List<ReviewCard>>(File(context.filesDir, "review.json")) {
    private val _state = MutableStateFlow(readOrNull().orEmpty().associateBy { it.id })
    val cards: StateFlow<Map<String, ReviewCard>> = _state.asStateFlow()

    override fun encode(value: List<ReviewCard>) = storeJson.encodeToString(ListSerializer(ReviewCard.serializer()), value)
    override fun decode(text: String) = storeJson.decodeFromString(ListSerializer(ReviewCard.serializer()), text)

    private fun save() = persist(_state.value.values.toList())

    /** Puts in every card at once (another device's changes). */
    fun replaceAll(list: List<ReviewCard>) {
        _state.value = list.associateBy { it.id }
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

    fun keep(id: String, now: Long = System.currentTimeMillis()) = put(next(_state.value[id], id, now))

    /** Puts a card back the way it was. For Undo. A null [previous] means it had no card yet. */
    fun restore(id: String, previous: ReviewCard?) {
        _state.update { if (previous == null) it - id else it + (id to previous) }
        save()
    }

    /** Not now. Comes back tomorrow without counting as kept. */
    fun later(id: String, now: Long = System.currentTimeMillis()) {
        val c = _state.value[id]
        put(ReviewCard(id, now + DAY, c?.step ?: 0, c?.dropped ?: false))
    }

    fun drop(id: String) {
        val c = _state.value[id]
        put(ReviewCard(id, c?.due ?: 0L, c?.step ?: 0, dropped = true))
    }

    /** Does what another app asked: "keep", "later" or "drop". */
    fun act(id: String, action: String) = when (action) {
        "keep" -> keep(id)
        "drop" -> drop(id)
        else -> later(id)
    }

    companion object {
        const val DAY = 24L * 60 * 60 * 1000

        /** The card after you keep it. A card from before FSRS starts from the wait it had. */
        fun next(c: ReviewCard?, id: String, now: Long): ReviewCard {
            val step = c?.step ?: 0
            var s = c?.stability ?: 0.0
            var d = c?.difficulty ?: 0.0
            if (s <= 0.0 && step > 0) { s = DAYS[(step - 1).coerceAtMost(DAYS.lastIndex)].toDouble(); d = 5.0 }
            val last = c?.lastAt?.takeIf { it > 0 } ?: c?.due?.let { due -> due - (s * DAY).toLong() } ?: now
            val days = ((now - last).coerceAtLeast(0L)).toDouble() / DAY
            val (ns, nd) = Fsrs.good(s, d, days)
            return ReviewCard(id, now + Fsrs.interval(ns) * DAY, step + 1, false, ns, nd, now)
        }
        val DAYS = longArrayOf(1, 3, 7, 16, 35, 90, 180)
    }
}
