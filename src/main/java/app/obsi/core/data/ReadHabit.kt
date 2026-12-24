package app.obsi.core.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import java.time.Instant
import java.time.ZoneId

/** One sitting of reading: when it started and ended, and how long you really read in it. */
@Serializable
data class ReadSitting(val start: Long, val end: Long, val ms: Long)

/**
 * How you read, learned from what you did and not a fixed guess: your words a minute over everything you read,
 * and how long you usually read of an evening. No Android in it, so it is tested.
 */
object ReadHabit {
    /** Until there is enough to go on: an everyday adult pace. */
    const val FALLBACK_WPM = 230

    /** A pause longer than this ends a sitting. */
    const val GAP_MS = 10 * 60_000L

    /** Sittings kept. Enough for a month of evenings. */
    const val KEEP = 90

    /** Less reading than this in all and the speed is not learned yet. */
    const val MIN_LEARN_MS = 15 * 60_000L

    /** Evenings start at this hour, and a sitting this short is a glance, not an evening's reading. */
    const val EVENING_HOUR = 17
    const val MIN_SITTING_MS = 5 * 60_000L

    /** How many evenings it takes to know your usual one, and how far back they count. */
    const val MIN_EVENINGS = 3
    const val EVENING_DAYS = 30

    /** "Finish tonight" only for this much left or more (less is just a quick read) and from this hour. */
    const val MIN_TONIGHT_MIN = 10
    const val TONIGHT_FROM_HOUR = 12
    const val TONIGHT_UNTIL_HOUR = 22

    private const val DAY_MS = 86_400_000L

    /**
     * Your words a minute over everything you read: each item as (ms read, words read). An item whose own speed is
     * far from reading (opened in the middle, left open a day) is left out. [fallback] until enough is read.
     */
    fun wpm(read: List<Pair<Long, Int>>, fallback: Int = FALLBACK_WPM): Int {
        var ms = 0L
        var words = 0L
        for ((m, w) in read) {
            if (m < 2 * 60_000L || w <= 0) continue
            val own = w / (m / 60_000.0)
            if (own < 120 || own > 600) continue
            ms += m
            words += w
        }
        if (ms < MIN_LEARN_MS) return fallback
        return (words / (ms / 60_000.0)).toInt().coerceIn(120, 600)
    }

    /** Minutes to read [words] at [wpm], rounded up; at least 1 when there is anything to read. */
    fun minutes(words: Int, wpm: Int): Int = if (words <= 0) 0 else ((words + wpm - 1) / wpm.coerceAtLeast(1)).coerceAtLeast(1)

    /** [log] with [ms] of reading at [at] added: to the last sitting when it ended a moment ago, else a new one. */
    fun add(log: List<ReadSitting>, at: Long, ms: Long): List<ReadSitting> {
        if (ms <= 0) return log
        val last = log.lastOrNull()
        val next = if (last != null && at >= last.end && at - last.end <= GAP_MS) {
            log.dropLast(1) + last.copy(end = at, ms = last.ms + ms)
        } else log + ReadSitting(at - ms, at, ms)
        return next.takeLast(KEEP)
    }

    /**
     * How long you usually read of an evening: the middle one of the evening sittings (started from
     * [EVENING_HOUR]) in the last [EVENING_DAYS] days, one per evening (that evening's reading added up).
     * Null until there are [MIN_EVENINGS] of them.
     */
    fun usualEvening(log: List<ReadSitting>, now: Long, zone: ZoneId = ZoneId.systemDefault()): Long? {
        val byDay = HashMap<java.time.LocalDate, Long>()
        for (s in log) {
            if (now - s.start > EVENING_DAYS * DAY_MS || s.start > now) continue
            val t = Instant.ofEpochMilli(s.start).atZone(zone)
            if (t.hour < EVENING_HOUR) continue
            byDay[t.toLocalDate()] = (byDay[t.toLocalDate()] ?: 0L) + s.ms
        }
        val evenings = byDay.values.filter { it >= MIN_SITTING_MS }.sorted()
        if (evenings.size < MIN_EVENINGS) return null
        return evenings[evenings.size / 2]
    }

    /** True when [leftMinutes] fits in your usual evening ([usualMs]) and it is still the day, so tonight is ahead. */
    fun finishTonight(leftMinutes: Int, usualMs: Long?, now: Long, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        if (usualMs == null || leftMinutes < MIN_TONIGHT_MIN) return false
        val hour = Instant.ofEpochMilli(now).atZone(zone).hour
        if (hour < TONIGHT_FROM_HOUR || hour >= TONIGHT_UNTIL_HOUR) return false
        return leftMinutes * 60_000L <= usualMs
    }

    /** Minutes left of [words] words from word [at], at [wpm]. */
    fun minutesLeft(words: Int, at: Int, wpm: Int): Int = minutes((words - at.coerceAtLeast(0)).coerceAtLeast(0), wpm)
}

/** The reading sittings of this phone, in a small file in the app's own folder. */
class ReadSittings(file: File) : JsonFileStore<List<ReadSitting>>(file) {
    private val _log = MutableStateFlow(runCatching { readOrNull() }.getOrNull().orEmpty())
    val log: StateFlow<List<ReadSitting>> = _log.asStateFlow()

    override fun encode(value: List<ReadSitting>) = storeJson.encodeToString(ListSerializer(ReadSitting.serializer()), value)
    override fun decode(text: String) = storeJson.decodeFromString(ListSerializer(ReadSitting.serializer()), text)

    /** [ms] of reading just now. */
    @Synchronized
    fun add(ms: Long, at: Long = System.currentTimeMillis()) {
        val next = ReadHabit.add(_log.value, at, ms)
        _log.value = next
        persist(next)
    }
}
