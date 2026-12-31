package app.obsi.core.notify

import app.obsi.core.ObsiApp
import app.obsi.core.ReviewText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** The varied wording every Obsi app shares, the reminder pools, and the notice ids. */
class NoticeWordsSharedTest {
    private val full = mapOf(
        "title" to "Intro to sourdough", "full" to "Intro to sourdough: the long version of the title", "next" to "Feeding the starter", "cards" to "12 cards", "count" to "12",
        "part" to "morning", "eps" to "3 new episodes", "shows" to "From Hard Fork and 2 more", "show" to "Hard Fork",
    )

    // ------------------------------------------------------------ The shared picker

    @Test fun neverRepeatsOneOfTheLastFew() {
        val pool = (0 until 10).map { Phrase("Title $it {title}") }
        val smith = Wordsmith(MemoryPicks(), { Wording.VARIED }, Random(7), memory = 4)
        val said = (0 until 200).map { smith.say("k", pool, full)!!.title }
        said.windowed(5).forEach { w -> assertEquals("a repeat within 5: $w", 5, w.toSet().size) }
        assertEquals("uses the whole pool", 10, said.toSet().size)
    }

    @Test fun recentPicksSurviveARestart() {
        val pool = (0 until 3).map { Phrase("P$it") }
        val memory = MemoryPicks()
        val first = Wordsmith(memory, { Wording.VARIED }, Random(1)).say("k", pool, emptyMap())!!.title
        // A new smith over the same memory (the app restarted) holds the last pick back.
        repeat(20) { seed ->
            val m2 = MemoryPicks().apply { save("k", memory.recent("k")) }
            assertFalse(Wordsmith(m2, { Wording.VARIED }, Random(seed)).say("k", pool, emptyMap())!!.title == first)
        }
    }

    @Test fun plainIsTheSameEveryTimeAndRemembersNothing() {
        val memory = MemoryPicks()
        val smith = Wordsmith(memory, { Wording.PLAIN }, Random(3))
        val said = (0 until 20).map { smith.say(NoticePools.REVIEW, NoticePools.review, full) }
        assertEquals(1, said.toSet().size)
        assertEquals("12 cards to review", said.first()!!.title)
        assertTrue(memory.recent(NoticePools.REVIEW).isEmpty())
    }

    @Test fun aChangeOfWordingCountsAtOnce() {
        var w = Wording.PLAIN
        val smith = Wordsmith(MemoryPicks(), { w }, Random(5))
        assertEquals("12 cards to review", smith.say(NoticePools.REVIEW, NoticePools.review, full)!!.title)
        w = Wording.VARIED
        val varied = (0 until 10).map { smith.say(NoticePools.REVIEW, NoticePools.review, full)!!.title }.toSet()
        assertTrue(varied.size > 1)
    }

    @Test fun onlyPhrasesWhoseValuesAreThereAreUsed() {
        val pool = listOf(Phrase("A {title}"), Phrase("B {title}", "next {next}"))
        repeat(30) { seed ->
            val p = Wordsmith(MemoryPicks(), { Wording.VARIED }, Random(seed)).say("k", pool, mapOf("title" to "Read", "next" to " "))!!
            assertEquals("A Read", p.title)
        }
        assertNull(VariedWords.choose(pool, emptyMap(), emptyList(), plain = false))
    }

    @Test fun withOneFittingPhraseItIsAlwaysThatOne() {
        assertEquals(0, VariedWords.choose(listOf(Phrase("x")), emptyMap(), listOf(0), plain = false))
    }

    @Test fun wordingReadsBackAndDefaultsToVaried() {
        assertEquals(Wording.PLAIN, Wording.of("plain"))
        assertEquals(Wording.VARIED, Wording.of(null))
        assertEquals(Wording.VARIED, Wording.of("loud"))
        // The shared setting's default is the same choice.
        assertEquals(Wording.VARIED, Wording.of(app.obsi.core.data.AppSettings().noticeWording))
    }

    @Test fun theSummaryCountsChildrenOfItsGroupOnly() {
        val shown = listOf("g" to false, "g" to true, "g" to false, "other" to false, null to false)
        assertEquals(2, NoticeStack.count(shown, "g"))
    }

    // ------------------------------------------------------------ The reminder pools

    @Test fun everyPoolHasEightOrMoreAndFillsCompletely() {
        for ((kind, pool) in NoticePools.ALL) {
            assertTrue("$kind has ${pool.size}", pool.size >= 8)
            for (p in pool) {
                val f = VariedWords.fill(p, full)
                assertFalse("$kind: $f", f.title.contains('{') || f.text.contains('{'))
                assertFalse("$kind uses an em dash: $f", (f.title + f.text).contains('—'))
                assertFalse("$kind shouts: $f", (f.title + f.text).contains('!'))
                assertTrue("$kind title too long: ${f.title}", f.title.length <= 48)
                assertTrue("$kind title is empty: $p", f.title.isNotBlank())
            }
            assertEquals("$kind repeats a phrase", pool.size, pool.toSet().size)
        }
    }

    @Test fun thePlainPhraseNeedsOnlyWhatTheKindAlwaysHas() {
        val always = mapOf(
            NoticePools.REVIEW to setOf("cards", "count", "part"),
            NoticePools.LESSON_DONE to setOf("title", "full"),
            NoticePools.READ_DONE to setOf("title", "full"),
            NoticePools.EPISODES to setOf("eps", "count", "shows", "show", "part"),
            NoticePools.SAVE_ASK to setOf("title", "full"),
        )
        assertEquals(NoticePools.ALL.keys, always.keys)
        for ((kind, keys) in always) assertTrue(kind, keys.containsAll(VariedWords.needs(NoticePools.ALL.getValue(kind).first())))
    }

    @Test fun withoutANextItemNoPhraseMentionsOne() {
        val noNext = full - "next"
        repeat(40) { seed ->
            val smith = Wordsmith(MemoryPicks(), { Wording.VARIED }, Random(seed))
            for (kind in listOf(NoticePools.LESSON_DONE, NoticePools.READ_DONE)) {
                val p = smith.say(kind, NoticePools.ALL.getValue(kind), noNext)!!
                assertFalse("$kind: $p", (p.title + p.text).contains("next", ignoreCase = true))
            }
        }
    }

    @Test fun itemValuesLeaveOutAMissingNext() {
        assertEquals(setOf("title", "full"), NoticePools.item("A", "A whole").keys)
        assertEquals(setOf("title", "full"), NoticePools.item("A", "A whole", " ").keys)
        assertEquals("B", NoticePools.item("A", "A whole", "B")["next"])
    }

    @Test fun countsReadNaturally() {
        assertEquals("1 card", NoticePools.cards(1))
        assertEquals("3 cards", NoticePools.cards(3))
        assertEquals("1 new episode", NoticePools.episodes(1))
        assertEquals("2 new episodes", NoticePools.episodes(2))
        assertEquals(mapOf("count" to "1", "cards" to "1 card", "part" to "evening"), ReviewText.vars(1, 19))
    }

    @Test fun longNamesAreCut() {
        val n = NoticePools.name("A really very long lesson name about sourdough bread")
        assertTrue(n.length <= 26)
        assertTrue(n.endsWith("…"))
        assertEquals("Part 1/2", NoticePools.name("  Part 1/2 "))
    }

    @Test fun partOfTheDay() {
        assertEquals("morning", NoticePools.partOf(7))
        assertEquals("afternoon", NoticePools.partOf(13))
        assertEquals("evening", NoticePools.partOf(20))
        assertEquals("night", NoticePools.partOf(23))
        assertEquals("night", NoticePools.partOf(2))
    }

    // ------------------------------------------------------------ One Review nudge across the apps

    private val today = 20_000L
    private fun armed(vararg apps: ObsiApp, day: Long = today) = apps.associate { it.name to day }

    @Test fun onlyTheFirstArmedAppPostsTheReviewNudge() {
        val all = setOf(ObsiApp.Tube, ObsiApp.Read, ObsiApp.Learn)
        val shares = { _: ObsiApp -> true }
        val beats = armed(ObsiApp.Tube, ObsiApp.Read, ObsiApp.Learn)
        assertEquals(ObsiApp.Tube, ReviewText.poster(ObsiApp.Tube, all - ObsiApp.Tube, beats, today, shares))
        assertEquals(ObsiApp.Tube, ReviewText.poster(ObsiApp.Read, all - ObsiApp.Read, beats, today, shares))
        assertEquals(ObsiApp.Tube, ReviewText.poster(ObsiApp.Learn, all - ObsiApp.Learn, beats, today, shares))
        // Two armed apps: only the first posts.
        val two = armed(ObsiApp.Read, ObsiApp.Learn)
        assertEquals(ObsiApp.Read, ReviewText.poster(ObsiApp.Read, all - ObsiApp.Read, two, today, shares))
        assertEquals(ObsiApp.Read, ReviewText.poster(ObsiApp.Learn, all - ObsiApp.Learn, two, today, shares))
        // Alone on the phone: it posts.
        assertEquals(ObsiApp.Learn, ReviewText.poster(ObsiApp.Learn, emptySet(), emptyMap(), today, shares))
        // Not sharing settings with ObsiTube: this app posts its own.
        assertEquals(ObsiApp.Read, ReviewText.poster(ObsiApp.Read, setOf(ObsiApp.Tube), beats, today, { it != ObsiApp.Tube }))
    }

    @Test fun aNeverOpenedObsiTubeDoesNotBlockTheOthers() {
        val installed = setOf(ObsiApp.Tube, ObsiApp.Learn)
        // ObsiTube is installed but never armed its alarm: no heartbeat.
        assertEquals(ObsiApp.Read, ReviewText.poster(ObsiApp.Read, installed, armed(ObsiApp.Learn), today) { true })
        // Its heartbeat is three days old (stopped or uninstalled alarms): the next app takes over.
        assertEquals(ObsiApp.Read, ReviewText.poster(ObsiApp.Read, installed, armed(ObsiApp.Tube, day = today - 3), today) { true })
        assertEquals(ObsiApp.Tube, ReviewText.poster(ObsiApp.Read, installed, armed(ObsiApp.Tube, day = today - 2), today) { true })
        // Turned off in ObsiTube: the others post.
        assertEquals(ObsiApp.Read, ReviewText.poster(ObsiApp.Read, installed, mapOf(ObsiApp.Tube.name to -today), today) { true })
    }

    @Test fun heartbeatsJoinKeyByKeyAndEachAppOwnsItsOwn() {
        val mine = mapOf("Tube" to 10L, "Read" to 12L)
        val theirs = mapOf("Tube" to 11L, "Read" to 99L, "Learn" to 9L)
        // Newer wins for the others; this app (Read) keeps its own entry.
        assertEquals(mapOf("Tube" to 11L, "Read" to 12L, "Learn" to 9L), app.obsi.core.ReviewArmed.union(mine, theirs, "Read"))
        // Turned off later wins over armed earlier.
        assertEquals(-14L, app.obsi.core.ReviewArmed.union(mapOf("Tube" to 13L), mapOf("Tube" to -14L), "Read")["Tube"])
        assertEquals(today, app.obsi.core.ReviewArmed.mark(true, today))
        assertEquals(-today, app.obsi.core.ReviewArmed.mark(false, today))
    }

    @Test fun mergingSettingsNeverDropsAHeartbeat() {
        val mine = app.obsi.core.data.AppSettings(reviewArmed = mapOf(app.obsi.core.Brand.app.name to today, "X" to 5L))
        val theirs = app.obsi.core.data.AppSettings(reviewArmed = mapOf("Y" to 7L))
        val out = app.obsi.core.share.SharedSettings.merge(mine, app.obsi.core.share.SharedSettings.shared(theirs), 9L)
        assertEquals(mapOf(app.obsi.core.Brand.app.name to today, "X" to 5L, "Y" to 7L), out.reviewArmed)
    }

    // ------------------------------------------------------------ Notice ids

    private fun coreIds(): Map<String, Int> = NoticeIds::class.java.declaredFields
        .filter { java.lang.reflect.Modifier.isStatic(it.modifiers) && it.type == Int::class.javaPrimitiveType }
        .associate { it.isAccessible = true; it.name to it.getInt(null) }

    @Test fun everyCoreNoticeIdIsUnique() {
        val ids = coreIds()
        assertTrue("found ${ids.keys}", ids.size >= 20)
        val dupes = ids.entries.groupBy { it.value }.filter { it.value.size > 1 }
        assertTrue("two notices share an id: $dupes", dupes.isEmpty())
    }

    @Test fun noCoreIdIsInObsiTimesBlock() {
        val inBlock = coreIds().filter { it.value in NoticeIds.OBSITIME_BLOCK }
        assertTrue("in ObsiTime's 7500..7599: $inBlock", inBlock.isEmpty())
    }

    @Test fun theNamedIdsAreTheOnesTheServicesUse() {
        assertEquals(0x7100, NoticeIds.TIME_RUNNING)
        assertEquals(app.obsi.core.time.notify.TimeNotifications.RUNNING_ID, NoticeIds.TIME_RUNNING)
        assertEquals(app.obsi.core.movie.MovieMarker.NOTE_ID, NoticeIds.MOVIE)
    }
}
