package app.obsi.core

import app.obsi.core.search.SearchHints
import app.obsi.core.search.SearchHistory
import app.obsi.core.search.SearchOpen
import app.obsi.core.search.SearchQuery
import app.obsi.core.search.SearchRank
import app.obsi.core.search.Words
import app.obsi.core.search.HintKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

class SearchQueryTest {
    private val utc: ZoneId = ZoneOffset.UTC
    /** 2026-12-23, a Wednesday, at noon. */
    private val now = LocalDate.of(2026, 12, 23).atStartOfDay(utc).toInstant().toEpochMilli() + 12 * 3600_000L
    private fun q(s: String, keys: Set<String> = SearchQuery.ALL_KEYS) = SearchQuery.parse(s, keys, now, utc)
    private fun day(y: Int, m: Int, d: Int) = LocalDate.of(y, m, d).atStartOfDay(utc).toInstant().toEpochMilli()

    // ---- reading the box

    @Test fun aHugeLengthIsNoLengthAndNeverCrashes() {
        assertNull(SearchQuery.lengthOf(">11111111111m"))
        assertNull(SearchQuery.lengthOf(">99999999999999999999h"))
        assertNull(SearchQuery.lengthOf("<9999999:00:00"))
        assertNull(SearchQuery.lengthOf(">10001h"))
        assertEquals(">" to 36_000_000, SearchQuery.lengthOf(">10000h"))
        assertEquals("<" to 5400, SearchQuery.lengthOf("<1:30"))
        assertEquals(">" to 1200, SearchQuery.lengthOf(">20"))
        // As a filter in a whole query too: no crash.
        SearchQuery.parse("talk length:>11111111111m")
    }

    @Test fun filtersComeOutAndWordsStay() {
        val s = q("sleep by:huberman is:new >20m")
        assertEquals("sleep", s.text)
        assertEquals(listOf("by", "is", "len"), s.filters.map { it.key })
        assertEquals(listOf("huberman"), s.values(SearchQuery.BY))
        assertTrue(s.hasFilters)
    }

    @Test fun onlyKnownKeysAreFilters() {
        val s = q("ratio: 3:2 at 10:30 note:x")
        assertEquals("ratio: 3:2 at 10:30 note:x", s.text)
        assertFalse(s.hasFilters)
        // A box that does not know by: leaves it as words.
        assertEquals("by:x", q("by:x", setOf(SearchQuery.TAG)).text)
    }

    @Test fun quotesKeepWordsTogether() {
        val s = q("by:\"jordan peterson\" meaning")
        assertEquals(listOf("jordan peterson"), s.values(SearchQuery.BY))
        assertEquals("meaning", s.text)
    }

    @Test fun aKeyWithNoValueNarrowsNothing() {
        val s = q("stoic by:")
        assertFalse(s.hasFilters)
        assertEquals("stoic", s.text)
        assertTrue(s.byOk("Anyone"))
    }

    @Test fun rangesPointAtTheFilterInTheBox() {
        val raw = "a by:x b"
        val f = q(raw).filters.single()
        assertEquals("by:x", raw.substring(f.range.first, f.range.last + 1))
        assertEquals("a b", q(raw).without(f))
    }

    @Test fun minusWordsAndMinusFilters() {
        val s = q("rice -fried -is:done")
        assertEquals("rice", s.text)
        assertEquals(listOf("fried"), s.notWords)
        assertTrue(s.notWordsOk("Boiled rice"))
        assertFalse(s.notWordsOk("Fried rice"))
        assertTrue(s.isOk(mapOf(SearchQuery.DONE to false)))
        assertFalse(s.isOk(mapOf(SearchQuery.DONE to true)))
        // A lone minus is a word.
        assertEquals("rock - roll", q("rock - roll").text)
    }

    // ---- each filter

    @Test fun byMatchesWordStartsInitialsAndAccents() {
        assertTrue(q("by:hub").byOk("Andrew Huberman"))
        assertTrue(q("by:jbp").byOk("Jordan B Peterson"))
        assertTrue(q("by:\"jordan pet\"").byOk("Jordan B Peterson"))
        assertTrue(q("by:cafe").byOk("Café Society"))
        assertFalse(q("by:huberman").byOk("Lex Fridman"))
        assertTrue(q("-by:lex").byOk("Andrew Huberman"))
        assertFalse(q("-by:lex").byOk("Lex Fridman"))
        // One of several names is enough: the channel or the author.
        assertTrue(q("by:bygone").byOk("", "Bygone Philosophy"))
    }

    @Test fun tagsMatchFromTheStartOfAWord() {
        assertTrue(q("tag:prod").tagsOk(listOf("productivity")))
        assertTrue(q("tag:#deep").tagsOk(listOf("#deep-work")))
        assertFalse(q("tag:duct").tagsOk(listOf("productivity")))
        assertFalse(q("-tag:sleep").tagsOk(listOf("sleep")))
    }

    @Test fun isAndHasKnowOtherWords() {
        assertTrue(q("is:watched").isOk(mapOf(SearchQuery.DONE to true)))
        assertTrue(q("is:unwatched").isOk(mapOf(SearchQuery.UNREAD to true)))
        assertTrue(q("has:hl").hasOk(mapOf(SearchQuery.HIGHLIGHTS to true)))
        assertFalse(q("has:notes").hasOk(mapOf(SearchQuery.NOTES to false)))
        // A state the app does not know finds nothing, not everything.
        assertFalse(q("is:sparkly").isOk(mapOf(SearchQuery.DONE to true)))
    }

    @Test fun keepsRunsEveryFilterAtOnce() {
        val s = q("by:hub is:new >20m tag:sleep")
        fun keep(by: String = "Andrew Huberman", opened: Boolean = false, len: Int = 3600, tags: List<String> = listOf("sleep")) =
            s.keeps(listOf(by), tags, done = false, opened = opened, pinned = false, highlights = false, notes = false, time = now, lengthSec = len, words = listOf("x"))
        assertTrue(keep())
        assertFalse(keep(by = "Lex"))
        assertFalse(keep(opened = true))
        assertFalse(keep(len = 600))
        assertFalse(keep(tags = emptyList()))
        assertTrue(q("").keeps(emptyList(), emptyList(), true, true, true, true, true, 0, 0, emptyList()))
    }

    @Test fun datesInManyShapes() {
        assertEquals(LocalDate.of(2024, 1, 1), SearchQuery.parseDate("2024", now, utc))
        assertEquals(LocalDate.of(2024, 3, 1), SearchQuery.parseDate("2024-03", now, utc))
        assertEquals(LocalDate.of(2024, 3, 5), SearchQuery.parseDate("2024/03/05", now, utc))
        assertEquals(LocalDate.of(2026, 12, 16), SearchQuery.parseDate("7d", now, utc))
        assertEquals(LocalDate.of(2026, 12, 9), SearchQuery.parseDate("2w", now, utc))
        assertEquals(LocalDate.of(2026, 6, 23), SearchQuery.parseDate("6mo", now, utc))
        assertEquals(LocalDate.of(2026, 12, 21), SearchQuery.parseDate("week", now, utc)) // the Monday
        assertEquals(LocalDate.of(2026, 12, 1), SearchQuery.parseDate("month", now, utc))
        assertEquals(LocalDate.of(2025, 1, 1), SearchQuery.parseDate("lastyear", now, utc))
        assertNull(SearchQuery.parseDate("soon", now, utc))
        assertNull(SearchQuery.parseDate("24-03", now, utc))
        assertNull(SearchQuery.parseDate("2024-13", now, utc))
    }

    @Test fun afterIsFromTheStartOfThatDayAndBeforeIsUpToIt() {
        val s = q("after:2026-12-01 before:2026-12-20")
        assertTrue(s.timeOk(day(2026, 12, 1)))
        assertTrue(s.timeOk(day(2026, 12, 19) + 3600_000))
        assertFalse(s.timeOk(day(2026, 11, 30)))
        assertFalse(s.timeOk(day(2026, 12, 20)))
        // Something with no date is not "after" anything.
        assertFalse(s.timeOk(0))
        assertTrue(q("x").timeOk(0))
        assertEquals(listOf("soon"), q("after:soon").badDates.map { it.value })
    }

    @Test fun lengthsReadAsTyped() {
        assertEquals(">" to 1200, SearchQuery.lengthOf(">20m"))
        assertEquals("<" to 5400, SearchQuery.lengthOf("<1h30m"))
        assertEquals(">=" to 90, SearchQuery.lengthOf(">=90s"))
        assertEquals(">" to 600, SearchQuery.lengthOf(">10"))
        assertEquals("<" to 5400, SearchQuery.lengthOf("<1:30"))
        assertEquals("<" to 5400, SearchQuery.lengthOf("<1:30:00"))
        assertEquals(">" to 1200, SearchQuery.lengthOf(">20min"))
        assertNull(SearchQuery.lengthOf(">"))
        assertNull(SearchQuery.lengthOf(">abc"))
        val s = q(">20m <1h")
        assertTrue(s.lengthOk(1800))
        assertFalse(s.lengthOk(1200))
        assertFalse(s.lengthOk(3600))
        assertFalse(s.lengthOk(0))
        // "<3" in a sentence is a length only when it reads as one.
        assertEquals("i <3 this", q("i <3 this", setOf(SearchQuery.TAG)).text)
    }

    @Test fun inPicksKinds() {
        val s = q("in:highlights")
        assertTrue(s.inOk("highlights"))
        assertFalse(s.inOk("videos"))
        assertTrue(q("in:hl").inOk("highlights"))
        assertTrue(q("in:book").inOk("books"))
        assertFalse(q("-in:videos").inOk("videos"))
        assertTrue(q("x").inOk("anything"))
        assertTrue(s.onlyKinds)
        assertFalse(q("in:videos is:new").onlyKinds)
    }

    // ---- names: initials, accents, typos

    @Test fun initialsFindANameFirst() {
        val f = Words.fuzzyName("Jordan B Peterson", "jbp")
        assertNotNull(f)
        assertEquals("JBP", f!!.at.map { "Jordan B Peterson"[it] }.joinToString(""))
        assertNotNull(Words.fuzzyName("Huberman Lab", "hl"))
        val names = listOf("Jobs at Apple", "Jordan B Peterson")
        // Initials beat the same letters scattered through a name.
        val best = names.maxByOrNull { Words.fuzzyName(it, "jbp")?.score ?: -1.0 }
        assertEquals("Jordan B Peterson", best)
    }

    @Test fun aSmallSlipInALongWordIsForgiven() {
        assertNotNull(Words.fuzzyName("Jordan Peterson", "petersen"))
        assertNotNull(Words.fuzzyName("Marcus Aurelius", "aurelious"))
        // Short words are never "close": rest is not best.
        assertNull(Words.fuzzyName("The best of", "rest"))
        // A real match always beats a slip.
        assertTrue(Words.fuzzyName("Peterson", "peterson")!!.score > Words.fuzzyName("Petersen", "peterson")!!.score)
    }

    @Test fun accentsAndCaseDoNotCount() {
        assertNotNull(Words.fuzzyName("Café Society", "CAFE"))
        assertNotNull(Words.fuzzyName("Éloïse", "eloise"))
    }

    // ---- hints

    private val keys = SearchHints.standard(
        byLabel = "Channel",
        byValues = listOf("Andrew Huberman", "Lex Fridman", "Jordan B Peterson"),
        tags = listOf("sleep", "focus"),
        inValues = listOf("videos", "highlights"),
    )

    @Test fun noHintsUntilAColon() {
        assertTrue(SearchHints.hints("", keys).isEmpty())
        assertTrue(SearchHints.hints("sleep", keys).isEmpty())
        assertTrue(SearchHints.hints("by:x ", keys).isEmpty()) // a space ends the filter
    }

    @Test fun aColonOffersTheKeys() {
        val h = SearchHints.hints("sleep :", keys)
        assertTrue(h.any { it.label == "by:" && it.query == "sleep by:" })
        assertTrue(h.any { it.label == "is:" })
        assertTrue(h.any { it.label == ">20m" })
        // A key begun: only the keys that start that way.
        assertEquals(listOf("before:", "by:"), SearchHints.hints("b:", keys).map { it.label }.sorted())
    }

    @Test fun aKeyOffersItsValuesBestFirst() {
        val h = SearchHints.hints("sleep by:hub", keys)
        assertEquals("Andrew Huberman", h.first().label)
        assertEquals("sleep by:\"Andrew Huberman\" ", h.first().query)
        assertEquals("Jordan B Peterson", SearchHints.hints("by:jbp", keys).first().label)
        assertEquals(3, SearchHints.hints("by:", keys).size)
        // A minus stays on.
        assertEquals("-is:done ", SearchHints.hints("-is:do", keys).first { it.label == "done" }.query)
    }

    @Test fun datesAndLengthsSayWhatTheyMean() {
        val h = SearchHints.hints("after:7", keys)
        assertEquals("7d", h.first().label)
        assertEquals("7 days ago", h.first().detail)
        val l = SearchHints.hints(">", keys)
        assertTrue(l.any { it.label == ">20m" && it.detail == "Over 20 min" })
        assertTrue(l.none { it.label.startsWith("<") })
        assertEquals("Under 1 h 30 min", SearchHints.lengthWords("<1h30m"))
    }

    @Test fun mostUsedFirst() {
        assertEquals(listOf("b", "a"), SearchHints.byCount(listOf("a", "b", "B", " ", "#b")))
    }

    // ---- history

    @Test fun recentSearchesStayTidy() {
        var list = emptyList<String>()
        list = SearchHistory.addSearch(list, "hub")
        list = SearchHistory.addSearch(list, "huberman  sleep")
        list = SearchHistory.addSearch(list, "stoic")
        list = SearchHistory.addSearch(list, "Huberman sleep")
        // The longer search replaces the start of it; the same words in other case are one.
        assertEquals(listOf("Huberman sleep", "stoic"), list)
        assertEquals(list, SearchHistory.addSearch(list, "x"))
        assertEquals(3, (1..10).fold(emptyList<String>()) { acc, i -> SearchHistory.addSearch(acc, "search $i", keep = 3) }.size)
    }

    @Test fun aSearchThatFoundSomethingIsKeptOnClose() {
        val list = listOf("stoic")
        assertEquals(listOf("sleep", "stoic"), SearchHistory.keepOnClose(list, " sleep ", found = true))
        assertEquals(list, SearchHistory.keepOnClose(list, "zzzz", found = false))
        assertEquals(list, SearchHistory.keepOnClose(list, "  ", found = true))
        assertTrue(SearchHistory.SHOWN in 1..SearchHistory.KEEP)
    }

    @Test fun anOpenAgainMovesToTheTop() {
        val a = SearchOpen("Video", "a", "A")
        val b = SearchOpen("Highlight", "b", "B", sec = 60.0, id = "h1")
        var list = SearchHistory.add(emptyList(), a)
        list = SearchHistory.add(list, b)
        list = SearchHistory.add(list, a.copy(title = "A again"))
        assertEquals(listOf("A again", "B"), list.map { it.title })
        assertEquals(SearchHistory.KEEP, (1..30).fold(emptyList<SearchOpen>()) { acc, i -> SearchHistory.add(acc, SearchOpen("Video", "$i", "$i")) }.size)
    }

    // ---- ranking

    @Test fun recentIsATiebreakNotAWinner() {
        val fresh = SearchRank.recency(now - 3600_000, now)
        val old = SearchRank.recency(now - 90L * 86_400_000, now)
        assertTrue(fresh > old)
        assertTrue(fresh <= 12.0)
        assertEquals(0.0, SearchRank.recency(0, now), 0.0)
        // Far under the gap between a title match and an author match (hundreds of points).
        assertTrue(fresh < 20)
    }

    @Test fun hintKeyCarriesItsLabel() {
        assertEquals("Channel", keys.first { it.key == SearchQuery.BY }.label)
        assertTrue(keys.none { it.key == SearchQuery.BY && it.values.isEmpty() })
        assertFalse(SearchHints.standard("Author", emptyList(), emptyList()).any { it.key == SearchQuery.BY })
        assertEquals(HintKey("x", "X"), HintKey("x", "X"))
    }
}
