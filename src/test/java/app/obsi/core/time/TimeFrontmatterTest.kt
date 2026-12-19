package app.obsi.core.time

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** test/frontmatter.test.ts, case for case. */
class TimeFrontmatterTest {
    private val JAKE = "---\ntags:\n  - daily\nm_log:\nb_log:\n---\n# My Thoughts\n...his writing...\n"

    @Test fun linesKeepEveryLineEnding() {
        for (t in listOf("a\nb\n", "a\r\nb\r\n", "a\nb", "a\r\nb\nc\r\n", "", "\n", "x")) assertEquals(t, Lines(t).toString())
        val l = Lines("a\r\nb\r\n")
        assertEquals("\r\n", l.eol)
        l.insert(1, "new")
        assertEquals("a\r\nnew\r\nb\r\n", l.toString())
        val m = Lines("a\nb")
        m.insert(2, "c")
        assertEquals("a note with no final break keeps none", "a\nb\nc", m.toString())
        m.remove(2)
        assertEquals("a\nb", m.toString())
    }

    @Test fun newKeysAtTheEnd() {
        val l = Lines(JAKE)
        TimeFrontmatter.setKey(l, "time-total", "412")
        TimeFrontmatter.setKey(l, "time-school", "238")
        assertEquals("---\ntags:\n  - daily\nm_log:\nb_log:\ntime-total: 412\ntime-school: 238\n---\n# My Thoughts\n...his writing...\n", l.toString())
    }

    @Test fun changingAKeyKeepsComment() {
        val l = Lines("---\na: 1\ntime-total: 5   # mine\nz:\n---\nbody\n")
        assertTrue(TimeFrontmatter.setKey(l, "time-total", "7"))
        assertEquals("---\na: 1\ntime-total: 7 # mine\nz:\n---\nbody\n", l.toString())
        assertFalse(TimeFrontmatter.setKey(l, "time-total", "7"))
        val m = Lines("---\nx: 1\n---\n")
        assertFalse(TimeFrontmatter.setKey(m, "x", "1"))
    }

    @Test fun blockValueReplacedWhole() {
        val l = Lines("---\ntime-total:\n  - 1\n  - 2\nnext: a\n---\n")
        TimeFrontmatter.setKey(l, "time-total", "9")
        assertEquals("---\ntime-total: 9\nnext: a\n---\n", l.toString())
    }

    @Test fun noFrontMatterGetsOne() {
        val l = Lines("# Title\ntext\n")
        TimeFrontmatter.setKey(l, "time-total", "3")
        assertEquals("---\ntime-total: 3\n---\n# Title\ntext\n", l.toString())
        val e = Lines("")
        TimeFrontmatter.setKey(e, "k", "1")
        assertEquals("---\nk: 1\n---\n", e.toString())
    }

    @Test fun crlfFrontMatter() {
        val l = Lines("---\r\ntags: [daily]\r\n---\r\nbody\r\n")
        TimeFrontmatter.setKey(l, "time-total", "60")
        assertEquals("---\r\ntags: [daily]\r\ntime-total: 60\r\n---\r\nbody\r\n", l.toString())
    }

    @Test fun removingAKey() {
        val l = Lines("---\na: 1\ntime-phone: 42\nb:\n  - x\n---\n")
        assertTrue(TimeFrontmatter.removeKey(l, "time-phone"))
        assertFalse(TimeFrontmatter.removeKey(l, "nope"))
        assertEquals("---\na: 1\nb:\n  - x\n---\n", l.toString())
        TimeFrontmatter.removeKey(l, "b")
        assertEquals("---\na: 1\n---\n", l.toString())
    }

    @Test fun readingValues() {
        val f = TimeFrontmatter.read("---\nstorage: daily-note          # daily-note | month\nawake: \"06:30-22:30\"\nkeys: [total, untracked, \"good\"]\ndevices: { phone: America/Edmonton, desk: Europe/Paris }\ndays:\n  - 2026-12-25\n  - 2026-12-26\nempty:\nq: 'it''s'\n---\n")
        assertEquals("daily-note", f["storage"])
        assertEquals("06:30-22:30", f["awake"])
        assertEquals(listOf("total", "untracked", "good"), f["keys"])
        assertEquals(mapOf("phone" to "America/Edmonton", "desk" to "Europe/Paris"), f["devices"])
        assertEquals(listOf("2026-12-25", "2026-12-26"), f["days"])
        assertEquals("", f["empty"])
        assertEquals("it's", f["q"])
        assertEquals(listOf("a", "b", "c"), TimeFrontmatter.keysOf(Lines("---\na: 1\nb:\n  - x\nc: 2\n---\n")))
    }

    @Test fun listAtKeysOwnIndent() {
        val f = TimeFrontmatter.read("---\ntags:\n- daily\n- log\nnext: 1\n---\n")
        assertEquals(listOf("daily", "log"), f["tags"])
        assertEquals("1", f["next"])
    }

    @Test fun noneUnclosedAndBom() {
        assertNull(TimeFrontmatter.fmRange(Lines("text")))
        assertNull(TimeFrontmatter.fmRange(Lines("---\na: 1\nno close")))
        assertArrayEquals(intArrayOf(0, 2), TimeFrontmatter.fmRange(Lines("\uFEFF---\na: 1\n---\n")))
    }

    @Test fun yamlTextQuotesOnlyWhenItMust() {
        assertEquals("412", TimeFrontmatter.yamlText(412))
        assertEquals("3.6", TimeFrontmatter.yamlText(3.64))
        assertEquals("daily-note", TimeFrontmatter.yamlText("daily-note"))
        assertEquals("06:30-22:30", TimeFrontmatter.yamlText("06:30-22:30"))
        assertEquals("\"a: b\"", TimeFrontmatter.yamlText("a: b"))
        assertEquals("\"true\"", TimeFrontmatter.yamlText("true"))
        assertEquals("\"#x\"", TimeFrontmatter.yamlText("#x"))
        assertEquals("\"\"", TimeFrontmatter.yamlText(""))
        assertEquals("[total, paths]", TimeFrontmatter.yamlText(listOf("total", "paths")))
        assertEquals("{ phone: America/Edmonton }", TimeFrontmatter.yamlText(mapOf("phone" to "America/Edmonton")))
        assertEquals("\"a # b\"" to "# c", TimeFrontmatter.splitComment("\"a # b\" # c"))
    }
}
