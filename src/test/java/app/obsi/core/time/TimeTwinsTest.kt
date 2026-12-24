package app.obsi.core.time

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/** test/twins.test.ts, case for case: twins after git's union merge, settled against [Before]. */
class TimeTwinsTest {
    private val d = "2026-12-21"
    private val path = "Daily/$d.md"
    private val base = "- 09:00 – 10:00 **A** ★4 #x ^ta"
    private val next = "- 10:00 – 11:00 **B** ^tb"
    private val new = "- 11:00 – 11:30 **C** ^tc"

    private fun note(vararg lines: String) = (listOf("# Time", "%% hours desk %%") + lines + listOf("%% /hours desk %%", "", "# Notes", "mine", "")).joinToString("\n")
    private fun before(b: List<String>, m: List<String>) = Before(b.joinToString("\n"), m.joinToString("\n"))
    private fun linesOf(text: String) = TimeConflict.timeLines(text).split("\n")

    private fun settled(changed: String, b: Before, baseFirst: Boolean): List<String> {
        val union = if (baseFirst) note(base, changed, next, new) else note(changed, base, next, new)
        val r = TimeConflict.resolveConflicts(union, d, b)
        assertNotNull("the twins are merged", r)
        assertTrue(TimeSafety.keepsTheirText(union, r!!.text))
        assertNull("a second run finds nothing", TimeConflict.resolveConflicts(r.text, d, b))
        return linesOf(r.text)
    }

    /** Each change checked from both devices: the one that made it, and the one that kept the base line. */
    private fun both(changed: String) {
        val here = before(listOf(base, next), listOf(changed, next))
        val there = before(listOf(base, next), listOf(base, next, new))
        for (b in listOf(here, there)) for (first in listOf(false, true)) {
            assertEquals("${if (b === here) "this" else "the other"} device, base ${if (first) "first" else "second"}", listOf(changed, next, new), settled(changed, b, first))
        }
    }

    @Test fun aShortenedEndSurvivesTheUnion() = both("- 09:00 – 09:40 **A** ★4 #x ^ta")
    @Test fun aStartMovedEarlierSurvives() = both("- 08:30 – 10:00 **A** ★4 #x ^ta")
    @Test fun aTagTakenOffStaysOff() = both("- 09:00 – 10:00 **A** ★4 ^ta")
    @Test fun aRatingTakenOffStaysOff() = both("- 09:00 – 10:00 **A** #x ^ta")
    @Test fun aPathChangeSurvives() = both("- 09:00 – 10:00 **Z** ★4 #x ^ta")

    @Test fun withoutABaseOrWhenBothChangedTheFullerLineWins() {
        val a = "- 09:00 – 09:40 **A** ★4 #x ^ta"
        val b = "- 09:00 – 09:50 **A** ^ta"
        val union = note(a, b, next)
        for (bf in listOf(null, before(listOf(base, next), listOf(a, next)))) {
            assertEquals(listOf("- 09:00 – 09:50 **A** ★4 #x ^ta", next), linesOf(TimeConflict.resolveConflicts(union, d, bf)!!.text))
        }
    }

    @Test fun aDeleteHereStaysADelete() {
        val union = note(base, next, new)
        val b = before(listOf(base, next), listOf(next))
        val r = TimeConflict.resolveConflicts(union, d, b)
        assertNotNull(r)
        assertEquals(listOf(next, new), linesOf(r!!.text))
        assertNull(TimeConflict.resolveConflicts(r.text, d, b))
        // The other side changed it meanwhile: a change beats a delete.
        assertNull(TimeConflict.resolveConflicts(note("- 09:00 – 10:30 **A** ★4 #x ^ta", next, new), d, b))
        assertNull(TimeConflict.resolveConflicts(union, d, before(listOf(base, next), listOf(base, next))))
    }

    private fun store(v: MemVault) = makeStore(v, TestClock("$d 12:00"), "desk").also { it.loadShared() }

    @Test fun storeAnEndShortenedHereThenAPullKeepsIt() {
        val v = MemVault(mapOf(".obsidian/daily-notes.json" to DAILY_JSON, path to note(base, next)))
        val s = store(v)
        s.day(d)
        s.edit(d, "ta", Edit(end = 9 * 60 + 40))
        val mine = v[path]!!
        val short = linesOf(mine)[0]
        assertTrue(short, short.contains("09:40"))
        v.put(path, mine.replace(short, "$short\n$base").replace(next, "$next\n$new"))
        assertTrue(s.resolveFile(path) >= 0)
        assertEquals(listOf(short, next, new), linesOf(v[path]!!))
    }

    @Test fun storeTheOtherDevicesShortenedEndWins() {
        val v = MemVault(mapOf(".obsidian/daily-notes.json" to DAILY_JSON, path to note(base, next, new)))
        val s = store(v)
        s.day(d)
        val short = "- 09:00 – 09:40 **A** ★4 #x ^ta"
        v.put(path, note(base, short, next, new))
        s.resolveFile(path)
        assertEquals(listOf(short, next, new), linesOf(v[path]!!))
    }

    @Test fun storeAnEntryDeletedHereAndPutBackGoesAgain() {
        val v = MemVault(mapOf(".obsidian/daily-notes.json" to DAILY_JSON, path to note(base, next)))
        val s = store(v)
        s.day(d)
        s.remove(d, "ta")
        v.put(path, note(base, next, new))
        assertEquals(listOf("tb", "tc"), s.day(d).entries.map { it.id })
        s.resolveFile(path)
        assertEquals(listOf(next, new), linesOf(v[path]!!))
    }

    @Test fun timeLinesAreTheSameAsThePlugins() {
        assertEquals("- 09:00 – 10:00 **A** ^ta\n* 7:05 - **B** ^tb", TimeConflict.timeLines("# x\r\n  - 09:00 – 10:00 **A** ^ta  \r\nwords\n* 7:05 - **B** ^tb\n- not a time"))
    }

    @Test fun theMemoOnDiskComesBackAsItWasAndSurvivesARestart() {
        val dir = Files.createTempDirectory("memo").toFile()
        try {
            val b = Before("- 09:00 – 10:00 **A** ^ta\n- 10:00 – **B** ^tb", "")
            FileTimeMemo(dir).set(path, b)
            assertEquals(b, FileTimeMemo(dir).get(path))
            assertNull(FileTimeMemo(dir).get("Daily/other.md"))
            assertEquals(Before("", ""), FileTimeMemo.decode(FileTimeMemo.encode(Before("", ""))))
        } finally { dir.deleteRecursively() }
    }

    @Test fun gitAttributesNameOnlyTheTimeFiles() {
        val rules = TimeConflict.GIT_ATTRIBUTES.split("\n").filter { it.isNotEmpty() && !it.startsWith("#") }
        assertTrue(rules.joinToString("\n"), rules.all { it.startsWith("/") && it.endsWith(" merge=union") })
        assertTrue("*.md merge=union" !in rules)
    }

    @Test fun theOldGeneratedGitAttributesIsBroughtUpToDateOneThePersonChangedIsNot() {
        assertEquals(TimeConflict.GIT_ATTRIBUTES, TimeConflict.attributesUpdate(TimeConflict.OLD_GIT_ATTRIBUTES))
        assertEquals(TimeConflict.GIT_ATTRIBUTES.replace("\n", "\r\n"), TimeConflict.attributesUpdate(TimeConflict.OLD_GIT_ATTRIBUTES.replace("\n", "\r\n")))
        assertNull(TimeConflict.attributesUpdate(TimeConflict.OLD_GIT_ATTRIBUTES + "*.png binary\n"))
        assertNull(TimeConflict.attributesUpdate(TimeConflict.GIT_ATTRIBUTES))
        val attr = "Obsi/ObsiTime/.gitattributes"
        val old = MemVault(mapOf(".obsidian/daily-notes.json" to DAILY_JSON, TimeShared.SHARED_PATH to "---\nstorage: month\n---\n", attr to TimeConflict.OLD_GIT_ATTRIBUTES))
        makeStore(old, TestClock("2026-12-23 10:00"), "desk").loadShared()
        assertEquals(TimeConflict.GIT_ATTRIBUTES, old[attr])
        val edited = TimeConflict.OLD_GIT_ATTRIBUTES + "# mine\n"
        val theirs = MemVault(mapOf(".obsidian/daily-notes.json" to DAILY_JSON, TimeShared.SHARED_PATH to "---\nstorage: month\n---\n", attr to edited))
        makeStore(theirs, TestClock("2026-12-23 10:00"), "desk").loadShared()
        assertEquals(edited, theirs[attr])
    }
}
