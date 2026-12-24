package app.obsi.core.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset

class ReadHabitTest {
    private val zone = ZoneOffset.UTC
    private val min = 60_000L
    private fun at(day: Int, hour: Int, minute: Int = 0) = LocalDateTime.of(2026, 12, day, hour, minute).toInstant(zone).toEpochMilli()

    @Test fun speedIsTheFallbackUntilEnoughIsRead() {
        assertEquals(ReadHabit.FALLBACK_WPM, ReadHabit.wpm(emptyList()))
        assertEquals(ReadHabit.FALLBACK_WPM, ReadHabit.wpm(listOf(5 * min to 1500)))
    }

    @Test fun speedIsLearnedFromEverythingRead() {
        // 20 minutes at 300 a minute, and 10 at 150: 7500 words in 30 minutes.
        assertEquals(250, ReadHabit.wpm(listOf(20 * min to 6000, 10 * min to 1500)))
    }

    @Test fun anItemFarFromReadingSpeedIsLeftOut() {
        // A book opened in the middle: 50,000 words "read" in 3 minutes says nothing about you.
        assertEquals(300, ReadHabit.wpm(listOf(20 * min to 6000, 3 * min to 50_000, 600 * min to 100)))
    }

    @Test fun readingAMomentAfterJoinsTheSitting() {
        val one = ReadHabit.add(emptyList(), at(1, 20), 15_000)
        val two = ReadHabit.add(one, at(1, 20, 5), 15_000)
        assertEquals(1, two.size)
        assertEquals(30_000, two[0].ms)
        val three = ReadHabit.add(two, at(1, 21), 15_000)
        assertEquals(2, three.size)
    }

    @Test fun theUsualEveningIsTheMiddleOne() {
        val log = listOf(
            ReadSitting(at(1, 20), at(1, 20, 30), 30 * min),
            ReadSitting(at(2, 21), at(2, 21, 20), 20 * min),
            ReadSitting(at(3, 19), at(3, 19, 45), 45 * min),
            // Mornings are not evenings.
            ReadSitting(at(4, 8), at(4, 9), 60 * min),
        )
        assertEquals(30 * min, ReadHabit.usualEvening(log, at(5, 12), zone))
        assertNull(ReadHabit.usualEvening(log.take(2), at(5, 12), zone))
    }

    @Test fun finishTonightWhenWhatIsLeftFits() {
        val usual = 40 * min
        assertTrue(ReadHabit.finishTonight(35, usual, at(5, 18), zone))
        assertFalse(ReadHabit.finishTonight(55, usual, at(5, 18), zone))
        // Too little left to be worth saying, and too late for tonight.
        assertFalse(ReadHabit.finishTonight(4, usual, at(5, 18), zone))
        assertFalse(ReadHabit.finishTonight(35, usual, at(5, 23), zone))
        assertFalse(ReadHabit.finishTonight(35, null, at(5, 18), zone))
    }

    @Test fun minutesLeftRoundUp() {
        assertEquals(2, ReadHabit.minutesLeft(1000, 600, 250))
        assertEquals(0, ReadHabit.minutesLeft(1000, 1000, 250))
    }
}
