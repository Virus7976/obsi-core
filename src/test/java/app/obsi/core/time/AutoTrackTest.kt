package app.obsi.core.time

import app.obsi.core.ObsiApp
import app.obsi.core.time.TrackRule.Field
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Auto track's table in the shared settings note, and which rule matches what. */
class AutoTrackTest {
    private val note = """---
storage: daily-note
tags: [hours-settings]
---
| Path | Colour | Goal | Keywords | Old names |
| ---- | ------ | ---- | -------- | --------- |
| School | #4C7BD9 | | | |
| Learning/Science | | | | |

## Auto track

| When | Track as | Tags | On |
| ---- | -------- | ---- | -- |
| ObsiTube channel: Kurzgesagt | Learning/Science | educational | yes |
| ObsiRead site: wikipedia.org |  | #wikipedia | yes |
| ObsiRead book: ESV Bible | Faith/Bible | bible, faith | yes |
| ObsiTube title has: lecture; channel: MIT OpenCourseWare | School |  | yes |
| ObsiTube channel: Old one | Old | | no |
| this does not read | Nowhere | | yes |
"""

    private fun seen(
        app: ObsiApp = ObsiApp.Tube, kind: Seen.Kind = Seen.Kind.Video, id: String = "v1", title: String = "A video",
        source: String = "", domain: String = "", book: String = "",
    ) = Seen(app, kind, id, title, source, domain, book, active = true, at = 1L)

    // ---------------------------------------------------------------- Reading the table

    @Test fun readsEveryRuleThatReads() {
        val rules = AutoTrackText.readRules(note)
        assertEquals(5, rules.size)
        val k = rules[0]
        assertEquals(ObsiApp.Tube, k.app)
        assertEquals(mapOf(Field.Channel to "Kurzgesagt"), k.match)
        assertEquals("Learning/Science", k.path)
        assertEquals(listOf("educational"), k.tags)
        assertTrue(k.on)
        assertEquals(0, k.row)
        val w = rules[1]
        assertEquals("", w.path)
        assertEquals(listOf("wikipedia"), w.tags)
        assertEquals(listOf("bible", "faith"), rules[2].tags)
        assertEquals(mapOf(Field.TitleHas to "lecture", Field.Channel to "MIT OpenCourseWare"), rules[3].match)
        assertFalse(rules[4].on)
        assertEquals(4, rules[4].row)
    }

    @Test fun thePathTableIsUntouchedByTheRulesTable() {
        val rows = TimeShared.readRows(note)
        assertEquals(listOf("School", "Learning/Science"), rows.map { it.path })
        // And writing a path row keeps the rules where they were.
        val l = Lines(note)
        TimeShared.setRow(l, PathRow("Faith/Bible"))
        assertEquals(listOf("School", "Learning/Science", "Faith/Bible"), TimeShared.readRows(l).map { it.path })
        assertEquals(AutoTrackText.readRules(note), AutoTrackText.readRules(l))
        assertTrue(TimeShared.removeRow(l, "School"))
        assertEquals(5, AutoTrackText.readRules(l).size)
    }

    @Test fun theRulesTableIsUntouchedByAPathRowWhenItComesFirst() {
        val rulesFirst = "## Auto track\n\n| When | Track as | Tags | On |\n| ---- | -------- | ---- | -- |\n| ObsiRead site: x.org | Reading | | yes |\n"
        val l = Lines(rulesFirst)
        assertTrue(TimeShared.readRows(l).isEmpty())
        TimeShared.setRow(l, PathRow("School"))
        assertEquals(listOf("School"), TimeShared.readRows(l).map { it.path })
        assertEquals(listOf("Reading"), AutoTrackText.readRules(l).map { it.path })
    }

    @Test fun parsesTheWhenColumn() {
        assertEquals(ObsiApp.Read to mapOf(Field.Site to "wikipedia.org"), AutoTrackText.parseWhen("ObsiRead site: wikipedia.org"))
        assertEquals(null to mapOf(Field.Kind to "video"), AutoTrackText.parseWhen("kind: video"))
        assertEquals(ObsiApp.Learn to emptyMap<Field, String>(), AutoTrackText.parseWhen("ObsiLearn"))
        assertEquals(null to mapOf(Field.TitleHas to "x y"), AutoTrackText.parseWhen("Title  Has : x y"))
        assertNull(AutoTrackText.parseWhen(""))
        assertNull(AutoTrackText.parseWhen("colour: red"))
        assertNull(AutoTrackText.parseWhen("ObsiTube channel:"))
    }

    @Test fun tagsReadWithOrWithoutHashAndCommas() {
        assertEquals(listOf("a", "b", "c"), AutoTrackText.tagsOf("#a, b  #c,"))
    }

    // ---------------------------------------------------------------- Writing the table

    @Test fun setRuleMakesTheHeadingAndTableWhenMissing() {
        val l = Lines("---\nstorage: daily-note\n---\n| Path | Colour | Goal | Keywords | Old names |\n| ---- | ------ | ---- | -------- | --------- |\n| School | | | | |\n")
        AutoTrackText.setRule(l, TrackRule(0, ObsiApp.Read, mapOf(Field.Book to "ESV Bible"), "Faith/Bible", listOf("bible")))
        val text = l.toString()
        assertTrue(text, text.endsWith("| School | | | | |\n\n## Auto track\n\n| When | Track as | Tags | On |\n| ---- | -------- | ---- | -- |\n| ObsiRead book: ESV Bible | Faith/Bible | bible | yes |\n"))
        assertEquals(listOf("School"), TimeShared.readRows(l).map { it.path })
        assertEquals(1, AutoTrackText.readRules(l).size)
    }

    @Test fun setRuleUsesAnEmptyHeadingThatIsThere() {
        val l = Lines("Notes\n\n## Auto track\n")
        AutoTrackText.setRule(l, TrackRule(0, null, mapOf(Field.Kind to "lesson"), "Learning", emptyList()))
        assertEquals("Notes\n\n## Auto track\n\n| When | Track as | Tags | On |\n| ---- | -------- | ---- | -- |\n| kind: lesson | Learning |  | yes |\n", l.toString())
    }

    @Test fun roundTripKeepsAnEscapedBar() {
        val l = Lines("")
        val r = TrackRule(0, ObsiApp.Tube, mapOf(Field.TitleHas to "a|b"), "Fun|Games", listOf("x"))
        AutoTrackText.setRule(l, r)
        // The path is cleaned like every path ("|" is not allowed in one); the When keeps it, escaped.
        assertTrue(l.toString(), l.toString().contains("| ObsiTube title has: a\\|b | FunGames | x | yes |"))
        val back = AutoTrackText.readRules(l).single()
        assertEquals(mapOf(Field.TitleHas to "a|b"), back.match)
        assertEquals("FunGames", back.path)
        assertTrue(AutoTrackText.readRules(l).single().let { AutoTrack.matches(it, seen(title = "A|B test")) })
    }

    @Test fun setRuleReplacesTheSameWhenAnyCase() {
        val l = Lines(note)
        AutoTrackText.setRule(l, TrackRule(0, ObsiApp.Tube, mapOf(Field.Channel to "kurzgesagt"), "Learning", listOf("edu"), on = false))
        val rules = AutoTrackText.readRules(l)
        assertEquals(5, rules.size)
        assertEquals("Learning", rules[0].path)
        assertFalse(rules[0].on)
        assertTrue(l.toString().contains("| ObsiTube channel: kurzgesagt | Learning | edu | no |"))
    }

    @Test fun setRuleCanChangeTheWhenOfAnotherRule() {
        val l = Lines(note)
        val old = AutoTrackText.readRules(l)[1]
        AutoTrackText.setRule(l, old.copy(match = mapOf(Field.Site to "wikipedia.org", Field.TitleHas to "war")), replacing = old)
        val rules = AutoTrackText.readRules(l)
        assertEquals(5, rules.size)
        assertEquals(mapOf(Field.Site to "wikipedia.org", Field.TitleHas to "war"), rules[1].match)
        assertTrue(l.toString().contains("| ObsiRead site: wikipedia.org; title has: war |  | wikipedia | yes |"))
    }

    @Test fun setRuleAddsANewOneAtTheEnd() {
        val l = Lines(note)
        AutoTrackText.setRule(l, TrackRule(0, ObsiApp.Learn, mapOf(Field.Course to "Swift"), "Learning/Swift", emptyList()))
        val rules = AutoTrackText.readRules(l)
        assertEquals(6, rules.size)
        assertEquals("Learning/Swift", rules.last().path)
        // After the row that does not read, which stays in the note.
        assertEquals(6, rules.last().row)
        assertTrue(l.toString().contains("| this does not read | Nowhere | | yes |\n| ObsiLearn course: Swift | Learning/Swift |  | yes |\n"))
    }

    @Test fun removeRuleTakesOnlyItsRow() {
        val l = Lines(note)
        val r = AutoTrackText.readRules(l)[2]
        assertTrue(AutoTrackText.removeRule(l, r))
        assertFalse(AutoTrackText.removeRule(l, r))
        assertEquals(4, AutoTrackText.readRules(l).size)
        assertEquals(2, TimeShared.readRows(l).size)
        assertFalse(AutoTrackText.removeRule(Lines("no table"), r))
    }

    @Test fun crlfNotesStayCrlf() {
        val l = Lines(note.replace("\n", "\r\n"))
        AutoTrackText.setRule(l, TrackRule(0, null, mapOf(Field.Kind to "book"), "Reading", emptyList()))
        assertFalse(l.toString().replace("\r\n", "").contains("\n"))
    }

    // ---------------------------------------------------------------- Matching

    private val rules = AutoTrackText.readRules(note)

    @Test fun channelMatchesAnyCaseAndSpaces() {
        assertEquals("Learning/Science", AutoTrack.match(rules, seen(source = " KURZGESAGT "))?.path)
        assertNull(AutoTrack.match(rules, seen(source = "Kurzgesagt – In a Nutshell")))
    }

    @Test fun theAppMustMatch() {
        assertNull(AutoTrack.match(rules, seen(app = ObsiApp.Learn, source = "Kurzgesagt")))
    }

    @Test fun siteMatchesTheHostOrASubdomain() {
        fun site(d: String) = AutoTrack.match(rules, seen(app = ObsiApp.Read, kind = Seen.Kind.Article, domain = d))
        assertEquals(listOf("wikipedia"), site("wikipedia.org")?.tags)
        assertEquals(listOf("wikipedia"), site("en.wikipedia.org")?.tags)
        assertEquals(listOf("wikipedia"), site("www.wikipedia.org")?.tags)
        assertNull(site("notwikipedia.org"))
        assertNull(site("wikipedia.org.evil.com"))
        assertNull(site(""))
        val pasted = TrackRule(0, null, mapOf(Field.Site to "https://www.Wikipedia.org/wiki/Main"), "", listOf("w"))
        assertTrue(AutoTrack.matches(pasted, seen(domain = "de.wikipedia.org")))
    }

    @Test fun bookMatchesTheBookOrABooksTitle() {
        val r = rules[2]
        assertTrue(AutoTrack.matches(r, seen(app = ObsiApp.Read, kind = Seen.Kind.Book, title = "esv bible")))
        assertTrue(AutoTrack.matches(r, seen(app = ObsiApp.Read, kind = Seen.Kind.Article, title = "John 3", book = "ESV Bible")))
        assertFalse(AutoTrack.matches(r, seen(app = ObsiApp.Read, kind = Seen.Kind.Article, title = "ESV Bible")))
        assertFalse(AutoTrack.matches(r, seen(app = ObsiApp.Read, kind = Seen.Kind.Book, title = "ESV Bible notes")))
    }

    @Test fun titleHasNeedsEveryWord() {
        val r = TrackRule(0, null, mapOf(Field.TitleHas to "linear  algebra"), "School/Math", emptyList())
        assertTrue(AutoTrack.matches(r, seen(title = "Lecture 3: Linear Algebra basics")))
        assertTrue(AutoTrack.matches(r, seen(title = "Algebra, linear")))
        assertFalse(AutoTrack.matches(r, seen(title = "Linear motion")))
    }

    @Test fun everyFieldOfARuleMustMatch() {
        val mit = seen(title = "Lecture 1", source = "MIT OpenCourseWare")
        assertEquals("School", AutoTrack.match(rules, mit)?.path)
        assertNull(AutoTrack.match(rules, mit.copy(title = "Q&A")))
    }

    @Test fun itemMatchesTheExactId() {
        val r = TrackRule(0, ObsiApp.Tube, mapOf(Field.Item to "abc123"), "Fun", emptyList())
        assertTrue(AutoTrack.matches(r, seen(id = "abc123")))
        assertFalse(AutoTrack.matches(r, seen(id = "ABC123")))
    }

    @Test fun kindMatchesWithOrWithoutAnS() {
        val r = TrackRule(0, null, mapOf(Field.Kind to "Lessons"), "Learning", emptyList())
        assertTrue(AutoTrack.matches(r, seen(kind = Seen.Kind.Lesson)))
        assertFalse(AutoTrack.matches(r, seen(kind = Seen.Kind.Video)))
    }

    @Test fun theMostSpecificRuleWins() {
        val list = listOf(
            TrackRule(0, ObsiApp.Tube, mapOf(Field.Item to "v9"), "Fun/That one", emptyList()),
            TrackRule(1, ObsiApp.Tube, mapOf(Field.Channel to "MIT"), "School", emptyList()),
            TrackRule(2, ObsiApp.Tube, emptyMap(), "Watching", emptyList()),
            TrackRule(3, ObsiApp.Tube, mapOf(Field.Channel to "MIT", Field.TitleHas to "lecture"), "School/Lectures", emptyList()),
        )
        assertEquals("Fun/That one", AutoTrack.match(list, seen(id = "v9", source = "MIT", title = "Lecture"))?.path)
        assertEquals("School/Lectures", AutoTrack.match(list, seen(source = "MIT", title = "Lecture 4"))?.path)
        assertEquals("School", AutoTrack.match(list, seen(source = "MIT", title = "Intro"))?.path)
        assertEquals("Watching", AutoTrack.match(list, seen(source = "Someone"))?.path)
        assertNull(AutoTrack.match(list, seen(app = ObsiApp.Read)))
    }

    @Test fun aTieGoesToTheLaterRow() {
        val list = listOf(
            TrackRule(0, null, mapOf(Field.Channel to "MIT"), "First", emptyList()),
            TrackRule(1, null, mapOf(Field.Site to "mit.edu"), "Second", emptyList()),
        )
        assertEquals("Second", AutoTrack.match(list, seen(source = "MIT", domain = "ocw.mit.edu"))?.path)
    }

    @Test fun aRuleTurnedOffIsSkipped() {
        assertNull(AutoTrack.match(rules, seen(source = "Old one")))
        val off = TrackRule(1, null, mapOf(Field.Channel to "A"), "Off", emptyList(), on = false)
        val on = TrackRule(0, null, mapOf(Field.Kind to "video"), "On", emptyList())
        assertEquals("On", AutoTrack.match(listOf(on, off), seen(source = "A"))?.path)
    }

    @Test fun aRuleWithNoConditionMatchesNothing() {
        assertFalse(AutoTrack.matches(TrackRule(0, null, emptyMap(), "All", emptyList()), seen()))
    }
}
