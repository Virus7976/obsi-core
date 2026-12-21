package app.obsi.core.time

import app.obsi.core.ObsiApp
import app.obsi.core.time.AutoDecision.AddTags
import app.obsi.core.time.AutoDecision.CancelGrace
import app.obsi.core.time.AutoDecision.Grace
import app.obsi.core.time.AutoDecision.Hint
import app.obsi.core.time.AutoDecision.Start
import app.obsi.core.time.AutoDecision.StopAt
import app.obsi.core.time.AutoDecision.Switch
import app.obsi.core.time.TrackRule.Field
import org.junit.Assert.assertEquals
import org.junit.Test

/** What Auto track does about each thing it hears: one test per rule of [AutoTrack.decide]. */
class AutoTrackDecideTest {
    private val now = 10_000_000L
    private val min = 60_000L

    private val science = TrackRule(0, ObsiApp.Tube, mapOf(Field.Channel to "Kurzgesagt"), "Learning/Science", listOf("educational"))
    private val physics = TrackRule(1, ObsiApp.Tube, mapOf(Field.TitleHas to "physics"), "Learning/Science/Physics", listOf("physics"))
    private val bible = TrackRule(2, ObsiApp.Read, mapOf(Field.Book to "ESV Bible"), "Faith/Bible", listOf("bible"))
    private val wiki = TrackRule(3, ObsiApp.Read, mapOf(Field.Site to "wikipedia.org"), "", listOf("wikipedia"))

    private fun video(id: String = "v1", active: Boolean = true, at: Long = now) =
        Seen(ObsiApp.Tube, Seen.Kind.Video, id, "A video", "Kurzgesagt", active = active, at = at)
    private fun book(active: Boolean = true) =
        Seen(ObsiApp.Read, Seen.Kind.Book, "b1", "ESV Bible", "Crossway", active = active, at = now)

    private fun decide(seen: Seen, rule: TrackRule?, running: AutoRunning?, auto: AutoRun? = null, others: List<Pair<Seen, TrackRule>> = emptyList()) =
        AutoTrack.decide(seen, rule, running, auto, others, now, graceMin = 5)

    private val autoEntry = AutoRunning("Learning/Science", "e1")
    private val autoRun = AutoRun("e1", science.row, ObsiApp.Tube, Seen.Kind.Video, "v1")
    private val handEntry = AutoRunning("School/Math", "e9")

    private fun follow(r: TrackRule, s: Seen) = AutoFollow(r.row, s.app, s.kind, s.id)

    // ---------------------------------------------------------------- Nothing running

    @Test fun nothingRunningAndARuleWithAPathStarts() {
        assertEquals(Start("Learning/Science", listOf("educational"), follow(science, video())), decide(video(), science, null))
    }

    @Test fun nothingRunningAndATagOnlyRuleDoesNothing() {
        val page = Seen(ObsiApp.Read, Seen.Kind.Article, "a1", "Rome", "Wikipedia", "en.wikipedia.org", active = true, at = now)
        assertEquals(AutoDecision.Nothing, decide(page, wiki, null))
    }

    @Test fun nothingRunningAndNoRuleOrAPauseDoesNothing() {
        assertEquals(AutoDecision.Nothing, decide(video(), null, null))
        assertEquals(AutoDecision.Nothing, decide(video(active = false), science, null))
    }

    @Test fun aRuleTurnedOffDoesNothing() {
        assertEquals(AutoDecision.Nothing, decide(video(), science.copy(on = false), null))
    }

    // ---------------------------------------------------------------- Started by hand

    @Test fun startedByHandOnlyGetsTagsAndAHint() {
        assertEquals(AddTags(listOf("educational"), hint = "Learning/Science"), decide(video(), science, handEntry))
    }

    @Test fun startedByHandOnTheRulesBranchGetsNoHint() {
        val deeper = AutoRunning("Learning/Science/Space", "e9")
        assertEquals(AddTags(listOf("educational")), decide(video(), science, deeper))
        val above = AutoRunning("Learning", "e9")
        assertEquals(AddTags(listOf("educational")), decide(video(), science, above))
    }

    @Test fun startedByHandAndARuleWithNoTagsOnlyHints() {
        assertEquals(Hint("Learning/Science"), decide(video(), science.copy(tags = emptyList()), handEntry))
        assertEquals(AutoDecision.Nothing, decide(video(), science.copy(tags = emptyList()), AutoRunning("Learning/Science", "e9")))
    }

    @Test fun aPauseOnAHandStartedEntryDoesNothing() {
        assertEquals(AutoDecision.Nothing, decide(video(active = false), science, handEntry))
        assertEquals(AutoDecision.Nothing, decide(video(active = false), null, handEntry))
    }

    @Test fun anEntryTakenOverByHandCountsAsHandStarted() {
        // Auto track started e1, but you started e9 since: it is yours now.
        val r = decide(book(), bible, handEntry, autoRun)
        assertEquals(AddTags(listOf("bible"), hint = "Faith/Bible"), r)
        assertEquals(AutoDecision.Nothing, decide(video(active = false), science, handEntry, autoRun))
    }

    // ---------------------------------------------------------------- Started by Auto track

    @Test fun autoEntryAndAnotherPathSwitches() {
        assertEquals(Switch("Faith/Bible", listOf("bible"), follow(bible, book())), decide(book(), bible, autoEntry, autoRun))
    }

    @Test fun autoEntryAndTheSamePathOrOneUnderItAddsTags() {
        val next = video("v2")
        assertEquals(AddTags(listOf("educational"), follow(science, next)), decide(next, science, autoEntry, autoRun))
        val phys = Seen(ObsiApp.Tube, Seen.Kind.Video, "v3", "Physics of it", "Someone", active = true, at = now)
        assertEquals(AddTags(listOf("physics"), follow(physics, phys)), decide(phys, physics, autoEntry, autoRun))
    }

    @Test fun autoEntryAndATagOnlyRuleAddsTagsWithoutFollowing() {
        val page = Seen(ObsiApp.Read, Seen.Kind.Article, "a1", "Rome", "Wikipedia", "en.wikipedia.org", active = true, at = now)
        assertEquals(AddTags(listOf("wikipedia")), decide(page, wiki, autoEntry, autoRun))
    }

    @Test fun theSameItemPlayingAgainDoesNothing() {
        assertEquals(AutoDecision.Nothing, decide(video(), science, autoEntry, autoRun))
    }

    @Test fun anotherAppWithNoRuleLeavesTheAutoEntry() {
        val page = Seen(ObsiApp.Read, Seen.Kind.Article, "a1", "News", "BBC", "bbc.co.uk", active = true, at = now)
        assertEquals(AutoDecision.Nothing, decide(page, null, autoEntry, autoRun))
    }

    @Test fun theAutoItemStoppingStartsTheGraceTime() {
        val at = now - 30_000L
        assertEquals(Grace(at + 5 * min, at), decide(video(active = false, at = at), science, autoEntry, autoRun))
    }

    @Test fun theSameAppMovingToAnItemNoRuleKnowsStartsTheGraceTime() {
        val other = Seen(ObsiApp.Tube, Seen.Kind.Video, "v7", "Cats", "Cat channel", active = true, at = now)
        assertEquals(Grace(now + 5 * min, now), decide(other, null, autoEntry, autoRun))
    }

    @Test fun aStopOfAnotherItemDoesNothing() {
        assertEquals(AutoDecision.Nothing, decide(video("v5", active = false), science, autoEntry, autoRun))
    }

    @Test fun theSameIdOfAnotherKindIsAnotherThing() {
        // Reading article a1 started it; read aloud of a1 stopping does not stop the reading.
        val reading = AutoRun("e1", bible.row, ObsiApp.Read, Seen.Kind.Article, "a1")
        val running = AutoRunning("Faith/Bible", "e1")
        val heard = Seen(ObsiApp.Read, Seen.Kind.Listen, "a1", "John 3", "", book = "ESV Bible", active = false, at = now)
        assertEquals(AutoDecision.Nothing, decide(heard, bible, running, reading))
        assertEquals(Grace(now + 5 * min, now), decide(heard.copy(kind = Seen.Kind.Article), bible, running, reading))
    }

    @Test fun aStopWhileWaitingDoesNotRestartTheGraceTime() {
        val waiting = autoRun.copy(pausedAt = now - min)
        assertEquals(AutoDecision.Nothing, decide(video(active = false), science, autoEntry, waiting))
    }

    @Test fun resumingBeforeTheGraceTimeEndsCancelsIt() {
        val waiting = autoRun.copy(pausedAt = now - min)
        assertEquals(CancelGrace(), decide(video(), science, autoEntry, waiting))
    }

    @Test fun anotherItemOfTheSameRuleBeforeTheGraceTimeEndsCancelsIt() {
        val waiting = autoRun.copy(pausedAt = now - min)
        val next = video("v2")
        assertEquals(CancelGrace(listOf("educational"), follow(science, next)), decide(next, science, autoEntry, waiting))
    }

    @Test fun anotherPathWhileWaitingSwitches() {
        val waiting = autoRun.copy(pausedAt = now - min)
        assertEquals(Switch("Faith/Bible", listOf("bible"), follow(bible, book())), decide(book(), bible, autoEntry, waiting))
    }

    @Test fun aStopFallsBackToAnotherActiveItemWithAnotherPath() {
        val others = AutoTrack.activeMatches(listOf(science, bible), listOf(video(), book()), except = video(active = false))
        assertEquals(listOf(book() to bible), others)
        assertEquals(Switch("Faith/Bible", listOf("bible"), follow(bible, book())), decide(video(active = false), science, autoEntry, autoRun, others))
    }

    @Test fun aStopFallsBackToAnotherActiveItemWithTheSamePathAndKeepsIt() {
        val v2 = video("v2")
        val others = listOf(v2 to science)
        assertEquals(AddTags(listOf("educational"), follow(science, v2)), decide(video(active = false), science, autoEntry, autoRun, others))
    }

    @Test fun theFallbackSkipsTagOnlyRulesAndStoppedItems() {
        val page = Seen(ObsiApp.Read, Seen.Kind.Article, "a1", "Rome", "Wikipedia", "en.wikipedia.org", active = true, at = now)
        assertEquals(emptyList<Pair<Seen, TrackRule>>(), AutoTrack.activeMatches(listOf(wiki, bible), listOf(page, book(active = false))))
        assertEquals(Grace(now + 5 * min, now), decide(video(active = false), science, autoEntry, autoRun, listOf(book(active = false) to bible)))
    }

    // ---------------------------------------------------------------- The grace time's end

    @Test fun theGraceTimeEndingStopsAtThePause() {
        val paused = now - 6 * min
        assertEquals(StopAt(paused), AutoTrack.graceOver(autoRun.copy(pausedAt = paused), autoEntry, now, 5))
    }

    @Test fun theGraceTimeNotOverYetDoesNothing() {
        assertEquals(AutoDecision.Nothing, AutoTrack.graceOver(autoRun.copy(pausedAt = now - 4 * min), autoEntry, now, 5))
    }

    @Test fun theGraceTimeEndingAfterATakeOverDoesNothing() {
        assertEquals(AutoDecision.Nothing, AutoTrack.graceOver(autoRun.copy(pausedAt = now - 6 * min), handEntry, now, 5))
        assertEquals(AutoDecision.Nothing, AutoTrack.graceOver(autoRun.copy(pausedAt = now - 6 * min), null, now, 5))
        assertEquals(AutoDecision.Nothing, AutoTrack.graceOver(autoRun, autoEntry, now, 5))
    }
}
