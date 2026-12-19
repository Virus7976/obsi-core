package app.obsi.core.time

import app.obsi.core.time.DayBuild.buildDays
import app.obsi.core.time.DayBuild.keyValues
import app.obsi.core.time.DayBuild.pathKey
import app.obsi.core.time.DayBuild.resolveEnds
import app.obsi.core.time.DayBuild.staleKeys
import app.obsi.core.time.DayBuild.sumDays
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** test/day.test.ts, case for case. */
class DayBuildTest {
    private fun entries(text: String, date: String) = TimeDoc.parseDoc(text, date).entries
    private val K = KeyName.entries.associateBy { it.id }

    @Test fun theDesignNote() {
        val es = entries(DESIGN_NOTE, "2026-12-19")
        val d = buildDays(listOf("2026-12-19"), BuildInput(es, now = Now("2026-12-19", 21 * 60)))[0]
        val phys = d.entries.first { it.id == "t7k2m9" }
        assertEquals(19 * 60 + 30, phys.until)
        assertFalse(phys.running)
        assertEquals(456 + 17 + 118 + 22 + 320 + 45, d.total)
        assertEquals(118 + 320, d.rolled["school"])
        assertEquals(118, d.rolled["school/math"])
        assertEquals(456 + 17, d.rolled["body"])
        assertEquals("School/Math/Homework", d.names["school/math/homework"])
        assertEquals(118 + 45, d.good)
        assertEquals(17 + 118 + 22 + 45, d.rated)
        assertEquals(4.2, d.rating!!, 0.0)
        assertEquals(listOf(Gap(9 * 60 + 25, 14 * 60 + 10), Gap(20 * 60 + 15, 23 * 60 + 12)), d.gaps)
        assertEquals(285 + 177, d.untracked)
    }

    @Test fun newestOpenRunsUntilNow() {
        val es = entries("%% hours phone %%\n- 14:10 – **A** ^a\n%% /hours phone %%\n", "2026-12-19")
        val d = buildDays(listOf("2026-12-19"), BuildInput(es, now = Now("2026-12-19", 15 * 60)))[0]
        assertTrue(d.entries[0].running)
        assertEquals(50, d.total)
        val z = buildDays(listOf("2026-12-19"), BuildInput(es))[0]
        assertEquals(0, z.total)
    }

    @Test fun runningSinceYesterday() {
        val y = entries("%% hours phone %%\n- 22:00 – **Body/Sleep** ^s\n%% /hours phone %%\n", "2026-12-18")
        val t = entries("%% hours phone %%\n- 07:00 – 08:00 **Eat** ^e\n%% /hours phone %%\n", "2026-12-19")
        val (dy, dt) = buildDays(listOf("2026-12-18", "2026-12-19"), BuildInput(y + t, now = Now("2026-12-19", 9 * 60)))
        assertEquals("22:00 to 07:00 next day", 9 * 60, dy.total)
        assertEquals(60, dt.total)
        assertEquals("the night is covered", listOf(Gap(8 * 60, 9 * 60)), dt.gaps)
    }

    @Test fun twoDevicesOpen() {
        val phone = entries("%% hours phone %%\n- 09:00 – **A** ^a\n%% /hours phone %%\n", "2026-12-19")
        val desk = entries("%% hours desk %%\n- 10:00 – **B** ^b\n%% /hours desk %%\n", "2026-12-19")
        val ends = resolveEnds(BuildInput(desk + phone, now = Now("2026-12-19", 11 * 60)))
        assertEquals(listOf(Triple("a", 600, false), Triple("b", 660, true)), ends.map { Triple(it.id, it.until, it.running) })
    }

    @Test fun openClosedByNextDayStart() {
        val a = entries("%% hours phone %%\n- 23:00 – **A** ^a\n%% /hours phone %%\n", "2026-12-18")
        val b = entries("%% hours desk %%\n- 01:00 – 02:00 **B** ^b\n%% /hours desk %%\n", "2026-12-19")
        assertEquals(1440 + 60, resolveEnds(BuildInput(a + b))[0].until)
    }

    @Test fun aliasesCountUnderNewPath() {
        val es = entries("%% hours phone %%\n- 08:00 – 09:00 **Mix eating ect** ^a\n- 09:00 – 09:30 **Old/Sub** ^b\n%% /hours phone %%\n", "d")
        val al = Aliases(listOf(PathRow("Body/Eating", aliases = listOf("Mix eating ect")), PathRow("New", aliases = listOf("Old"))))
        val d = buildDays(listOf("d"), BuildInput(es, al))[0]
        assertEquals(60, d.rolled["body/eating"])
        assertEquals(60, d.rolled["body"])
        assertEquals(30, d.rolled["new/sub"])
        assertEquals("the text stays as written", "Mix eating ect", d.entries[0].path)
        assertEquals("Body/Eating", d.entries[0].shown)
    }

    @Test fun emptyDay() {
        val d = buildDays(listOf("2026-12-19"), BuildInput(emptyList()))[0]
        assertEquals(0, d.total)
        assertNull(d.rating)
        assertEquals(emptyList<Gap>(), d.gaps)
    }

    @Test fun overlappingBothCount() {
        val es = entries("%% hours phone %%\n- 09:00 – 10:00 **A** ^a\n%% /hours phone %%\n", "d") +
            entries("%% hours desk %%\n- 09:30 – 10:30 **B** ^b\n- 11:00 – 11:10 **C** ^c\n%% /hours desk %%\n", "d")
        val d = buildDays(listOf("d"), BuildInput(es))[0]
        assertEquals(130, d.total)
        assertEquals(listOf(Gap(630, 660)), d.gaps)
    }

    @Test fun summingDays() {
        val es = entries("%% hours p %%\n- 09:00 – 10:00 **School** ★5 ^a\n%% /hours p %%\n", "2026-12-18") +
            entries("%% hours p %%\n- 09:00 – 11:00 **School/Math** ★2 ^b\n- 12:00 – 12:30 **Phone** ^c\n%% /hours p %%\n", "2026-12-19")
        val s = sumDays(buildDays(listOf("2026-12-18", "2026-12-19"), BuildInput(es)))
        assertEquals(210, s.total)
        assertEquals(180, s.rolled["school"])
        val r = s.ratings["school"]!!
        assertEquals(3.0, Math.round(r.sum / r.min * 10) / 10.0, 0.0)
        assertEquals(60, s.good)
        assertEquals(3.0, s.rating!!, 0.0)
    }

    @Test fun frontMatterValues() {
        val es = entries("%% hours p %%\n- 09:00 – 10:07 **School/Math** ★5 ^a\n- 10:07 – 10:20 **Total** ^b\n%% /hours p %%\n", "d")
        val d = buildDays(listOf("d"), BuildInput(es))[0]
        val keys = listOf("total", "untracked", "good", "rating", "paths").map { K.getValue(it) }
        val v = keyValues(d, KeyOptions("time-", keys, 1, 5))
        assertEquals(listOf("time-total" to 80, "time-untracked" to 0, "time-good" to 65, "time-rating" to 5, "time-school" to 65, "time-total-path" to 15), v.entries.map { it.key to it.value?.toInt() })
        val v2 = keyValues(d, KeyOptions("t_", listOf(KeyName.Paths), 2, 1))
        assertEquals(listOf("t_school" to 67, "t_school-math" to 67, "t_total-path" to 13), v2.entries.map { it.key to it.value?.toInt() })
        val none = keyValues(buildDays(listOf("d"), BuildInput(emptyList()))[0], KeyOptions("time-", listOf(KeyName.Rating), 1, 1))
        assertEquals(listOf<Pair<String, Number?>>("time-rating" to null), none.entries.map { it.key to it.value })
    }

    @Test fun staleKeysOnlyOurs() {
        val fresh = linkedMapOf<String, Number?>("time-total" to 10, "time-school" to 10)
        val st = staleKeys(listOf("time-total", "time-school", "time-phone", "time-zone", "m_log"), fresh, listOf("School", "Phone"), KeyOptions("time-", listOf(KeyName.Paths), 1, 1))
        assertEquals(listOf("time-phone"), st)
        assertEquals("time-body-care-eat", pathKey("Body Care/Eat", "time-"))
    }
}
