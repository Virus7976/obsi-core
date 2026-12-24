package app.obsi.core

import app.obsi.core.nfc.CondKind
import app.obsi.core.nfc.NfcActionDef
import app.obsi.core.nfc.NfcDoc
import app.obsi.core.nfc.NfcFacts
import app.obsi.core.nfc.NfcModel
import app.obsi.core.nfc.NfcOption
import app.obsi.core.nfc.NfcParam
import app.obsi.core.nfc.NfcRecipe
import app.obsi.core.nfc.NfcStarters
import app.obsi.core.nfc.NfcStep
import app.obsi.core.nfc.NfcTag
import app.obsi.core.nfc.NfcTapState
import app.obsi.core.nfc.StarterAnswer
import app.obsi.core.nfc.TagMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Starter tags: which ones a phone can run, the guess of a path or playlist, and the tag they make. */
class NfcStartersTest {
    private val time = setOf("Time:toggle", "Time:start", "Time:stop", "Time:note")
    private val tube = setOf("Tube:queue", "Tube:playlist", "Tube:sleep", "Tube:play", "Tube:playpause", "Tube:pause")
    private val learn = setOf("Learn:course", "Learn:nextlesson", "Learn:queue", "Learn:podcast", "Learn:sleep", "Learn:play", "Learn:playpause")
    private val read = setOf("Read:continue", "Read:listen", "Read:upnext", "Read:play", "Read:playpause")
    private val any = setOf(":daily", ":notice", ":link")

    private fun ids(have: Set<String>) = NfcStarters.available(have).map { it.starter.id }

    private fun opts(vararg titles: String) = titles.map { NfcOption(it, it) }

    private var n = 0
    private fun id() = "id${n++}"

    @Test fun onlyStartersThisPhoneCanRun() {
        // ObsiTime alone: the timer starters, nothing that plays.
        val t = ids(time + any)
        assertTrue("desk" in t)
        assertTrue("gym" in t)
        assertTrue("study" in t)
        assertFalse("car" in t)
        assertFalse("bed" in t)
        assertFalse("book" in t)
        assertFalse("kitchen" in t)
        // Morning needs only the daily note; the player step is left out.
        assertTrue("morning" in ids(any))
        assertFalse("morning" in ids(time))
        // Nothing at all: no starter.
        assertTrue(ids(emptySet()).isEmpty())
        // Every app: every starter.
        assertEquals(NfcStarters.all.map { it.id }, ids(time + tube + learn + read + any))
    }

    @Test fun anOptionalStepIsLeftOutWhenItsAppIsMissing() {
        val gym = NfcStarters.available(time).first { it.starter.id == "gym" }
        assertEquals(listOf("start"), gym.recipes[0].second.map { it.act.action })
        assertEquals(listOf("stop"), gym.recipes[1].second.map { it.act.action })
        val full = NfcStarters.available(time + tube).first { it.starter.id == "gym" }
        assertEquals(listOf("start", "playlist"), full.recipes[0].second.map { it.act.action })
        assertEquals(listOf("stop", "pause"), full.recipes[1].second.map { it.act.action })
    }

    @Test fun aStepUsesTheFirstAppThatIsHere() {
        fun car(have: Set<String>) = NfcStarters.available(have).first { it.starter.id == "car" }.recipes[0].second.single().act.key
        assertEquals("Tube:queue", car(tube + learn))
        assertEquals("Learn:nextlesson", car(learn))
        assertEquals("Learn:podcast", NfcStarters.available(learn + read).first { it.starter.id == "kitchen" }.recipes[0].second.single().act.key)
        assertEquals("Read:upnext", NfcStarters.available(read).first { it.starter.id == "kitchen" }.recipes[0].second.single().act.key)
    }

    @Test fun aStarterAsksOneThingAtMost() {
        val plans = NfcStarters.available(time + tube + learn + read + any).associateBy { it.starter.id }
        assertEquals("path", plans.getValue("desk").question?.ask)
        // Gym asks the path; the playlist is guessed.
        assertEquals("path", plans.getValue("gym").question?.ask)
        assertEquals(listOf("path", "playlist"), plans.getValue("gym").asks.map { it.ask })
        assertEquals(listOf("path", "course"), plans.getValue("study").asks.map { it.ask })
        assertNull(plans.getValue("car").question)
        assertNull(plans.getValue("morning").question)
    }

    @Test fun guessesThePathFromYourOwn() {
        val paths = opts("School/Math", "Work/Email", "Personal", "Work", "Gym time")
        assertEquals("Work", NfcStarters.guess(paths, NfcStarters.work)?.id)
        assertEquals("School/Math", NfcStarters.guess(paths, NfcStarters.study)?.id)
        assertEquals("Gym time", NfcStarters.guess(paths, NfcStarters.gym)?.id)
        // Another word for it.
        assertEquals("Office", NfcStarters.guess(opts("Chores", "Office"), NfcStarters.work)?.id)
        // A word that starts it: "Studying".
        assertEquals("Studying", NfcStarters.guess(opts("Chores", "Studying"), NfcStarters.study)?.id)
        // Case and stray characters do not count.
        assertEquals("  WORK  ", NfcStarters.guess(opts("Chores", "  WORK  "), NfcStarters.work)?.id)
    }

    @Test fun noFitFallsBackToTheMostRecent() {
        val paths = opts("Chores", "Hobby")
        assertEquals("Chores", NfcStarters.guess(paths, NfcStarters.work)?.id)
        assertNull(NfcStarters.guess(paths, NfcStarters.work, orFirst = false))
        assertEquals("Chores", NfcStarters.guess(paths, emptyList())?.id)
        assertNull(NfcStarters.guess(emptyList(), NfcStarters.work))
    }

    @Test fun aTieGoesToTheMoreRecent() {
        assertEquals("Work A", NfcStarters.guess(opts("Work A", "Work B"), NfcStarters.work)?.id)
    }

    @Test fun aWordInsideAnotherDoesNotCount() {
        // "run" is a gym word; "Brunch" holds it but is not about it.
        assertNull(NfcStarters.guess(opts("Brunch", "Truncate"), NfcStarters.gym, orFirst = false))
        assertEquals(0, NfcStarters.score("Network", listOf("work")))
        // A short form does: "wrk".
        assertEquals("Wrk", NfcStarters.guess(opts("Chores", "Wrk"), NfcStarters.work, orFirst = false)?.id)
    }

    @Test fun theGuessComesFirstInThePicker() {
        val shown = NfcStarters.withGuessFirst(opts("Chores", "Hobby", "Work"), NfcStarters.work)
        assertEquals(listOf("Work", "Chores", "Hobby"), shown.map { it.id })
        // No fit: the order stays.
        assertEquals(listOf("Chores", "Hobby"), NfcStarters.withGuessFirst(opts("Chores", "Hobby"), NfcStarters.work).map { it.id })
    }

    @Test fun deskTakesTurnsOnThePathYouPicked() {
        val plan = NfcStarters.available(time).first { it.starter.id == "desk" }
        val defs = mapOf("Time:start" to NfcActionDef("Time", "start", "Start", params = listOf(NfcParam("path", "What"))), "Time:stop" to NfcActionDef("Time", "stop", "Stop"))
        val base = NfcTag("t1", "Tag 3", uids = listOf("04AB"), written = true, recipes = listOf(NfcRecipe("r")))
        val tag = NfcStarters.apply(base, NfcDoc(tags = listOf(base)), plan, listOf(StarterAnswer("Time:start", "path", "Work", "Work")), defs, ::id)
        assertEquals("t1", tag.id)
        assertEquals("Desk", tag.name)
        assertEquals("desk", tag.icon)
        assertEquals(listOf("04AB"), tag.uids)
        assertTrue(tag.written)
        assertEquals(TagMode.Turns, tag.mode)
        assertEquals(2, tag.recipes.size)
        val start = tag.recipes[0].steps.single()
        assertEquals("Start", start.title)
        assertEquals("Work", start.args["path"])
        assertEquals("Work", start.args["path.label"])
        assertEquals("Start: Work", NfcModel.stepText(start))
        // The turns look at the path: tap 1 runs unless Work runs, tap 2 while it does.
        assertEquals(CondKind.Timer, tag.recipes[0].conditions.single().kind)
        assertEquals("Unless Work runs", NfcModel.conditionsText(tag.recipes[0].conditions))
        assertEquals("While Work runs", NfcModel.conditionsText(tag.recipes[1].conditions))
        // Every step and recipe has its own id.
        val all = tag.recipes.map { it.id } + tag.recipes.flatMap { r -> r.steps.map { it.id } }
        assertEquals(all.size, all.toSet().size)
    }

    @Test fun deskTurnsCorrectThemselves() {
        val plan = NfcStarters.available(time).first { it.starter.id == "desk" }
        val tag = NfcStarters.apply(NfcTag("t", ""), NfcDoc(), plan, listOf(StarterAnswer("Time:start", "path", "Work", "Work")), emptyMap(), ::id)
        // Next turn is "stop", but nothing runs: the tap starts Work instead.
        val pick = NfcModel.pick(tag, NfcTapState(next = 1), NfcFacts(600, 3, null, false), 0L)
        assertEquals(0, pick?.recipe)
        // Next turn is "start", but Work runs: the tap stops it.
        val pick2 = NfcModel.pick(tag, NfcTapState(next = 0), NfcFacts(600, 3, "Work/Email", false), 0L)
        assertEquals(1, pick2?.recipe)
    }

    @Test fun settingsKeepTheirDefaultsAndTheStarterWins() {
        val plan = NfcStarters.available(tube).first { it.starter.id == "bed" }
        val defs = mapOf("Tube:sleep" to NfcActionDef("Tube", "sleep", "Sleep timer", params = listOf(NfcParam("minutes", "Minutes", default = "45"), NfcParam("x", "X", default = "1")), front = true))
        val step = NfcStarters.recipes(plan, emptyList(), defs, ::id).single().steps.single()
        assertEquals("30", step.args["minutes"])
        assertEquals("1", step.args["x"])
        assertTrue(step.front)
        assertEquals("Sleep timer", step.title)
        // Only at night.
        assertEquals("20:00 to 5:00", NfcModel.conditionsText(NfcStarters.recipes(plan, emptyList(), defs, ::id).single().conditions))
    }

    @Test fun aTagYouNamedKeepsItsName() {
        val plan = NfcStarters.available(tube).first { it.starter.id == "car" }
        val t = NfcStarters.apply(NfcTag("t", "My van", icon = "door"), NfcDoc(), plan, emptyList(), emptyMap(), ::id)
        assertEquals("My van", t.name)
        assertEquals("door", t.icon)
    }

    @Test fun aSecondDeskIsDesk2() {
        val doc = NfcDoc(tags = listOf(NfcTag("a", "Desk"), NfcTag("b", "desk 2")))
        assertEquals("Desk 3", NfcStarters.freeName(doc, "Desk"))
        assertEquals("Bed", NfcStarters.freeName(doc, "Bed"))
        val plan = NfcStarters.available(time).first { it.starter.id == "desk" }
        assertEquals("Desk 3", NfcStarters.apply(NfcTag("c", ""), doc, plan, emptyList(), emptyMap(), ::id).name)
    }

    @Test fun studyIsQuiet() {
        val plan = NfcStarters.available(time + learn).first { it.starter.id == "study" }
        val t = NfcStarters.apply(NfcTag("t", ""), NfcDoc(), plan, listOf(StarterAnswer("Learn:course", "course", "c1", "Spanish")), emptyMap(), ::id)
        assertTrue(t.quiet)
        assertEquals("Spanish", t.recipes[0].steps[1].args["course.label"])
    }

    @Test fun recipesMoveUpAndDown() {
        val step = NfcStep("s", "Time", "start")
        val tag = NfcTag("t", "T", recipes = listOf(NfcRecipe("a", listOf(step)), NfcRecipe("b"), NfcRecipe("c")))
        assertEquals(listOf("b", "a", "c"), NfcModel.moveRecipe(tag, 0, 1).recipes.map { it.id })
        assertEquals(listOf("a", "c", "b"), NfcModel.moveRecipe(tag, 2, -1).recipes.map { it.id })
        // Off either end: nothing moves.
        assertEquals(tag, NfcModel.moveRecipe(tag, 0, -1))
        assertEquals(tag, NfcModel.moveRecipe(tag, 2, 1))
        assertEquals(tag, NfcModel.moveRecipe(tag, 5, 1))
    }

    @Test fun theNextTurnFollowsItsRecipe() {
        // Next was "b" (index 1). Moving "b" up to 0: next is 0, still "b".
        assertEquals(0, NfcModel.movedNext(NfcTapState(next = 1, lastRecipe = 0), 3, 1, -1).next)
        assertEquals(1, NfcModel.movedNext(NfcTapState(next = 1, lastRecipe = 0), 3, 1, -1).lastRecipe)
        // Next was "c" (2); moving "a" down past "b": "c" stays at 2.
        assertEquals(2, NfcModel.movedNext(NfcTapState(next = 2), 3, 0, 1).next)
        // Next was "a" (0); moving "a" down: next is 1.
        assertEquals(1, NfcModel.movedNext(NfcTapState(next = 0), 3, 0, 1).next)
        // No move: same state.
        val s = NfcTapState(next = 1)
        assertEquals(s, NfcModel.movedNext(s, 3, 0, -1))
    }

    @Test fun anActionWithNothingToPickGivesWayToTheNext() {
        // Gym on a phone with no playlists: the queue plays instead of a step that fails every tap.
        val gym = NfcStarters.available(time + tube).first { it.starter.id == "gym" }
        val g = NfcStarters.without(gym, time + tube, setOf("Tube:playlist"))
        assertEquals(listOf("start", "queue"), g.recipes[0].second.map { it.act.action })
        assertEquals(listOf("stop", "pause"), g.recipes[1].second.map { it.act.action })
        // Study with no courses: the course step is left out, both turns stay.
        val study = NfcStarters.available(time + learn).first { it.starter.id == "study" }
        val s = NfcStarters.without(study, time + learn, setOf("Learn:course"))
        assertEquals(2, s.recipes.size)
        assertEquals(listOf("start"), s.recipes[0].second.map { it.act.action })
        // Desk with no paths: its needed step stays, for the editor to ask.
        val desk = NfcStarters.available(time).first { it.starter.id == "desk" }
        assertEquals(desk, NfcStarters.without(desk, time, setOf("Time:start")))
        // Nothing empty: the same plan.
        assertEquals(gym, NfcStarters.without(gym, time + tube, emptySet()))
    }

    @Test fun kitchenLooksForPodcastsFirst() {
        val kitchen = NfcStarters.available(learn + read).first { it.starter.id == "kitchen" }
        val probe = NfcStarters.needsChoices(kitchen).single()
        assertEquals("Learn:podcast", probe.key)
        assertEquals("show", probe.probe)
        // It is looked at, never asked or filled.
        assertNull(kitchen.question)
        // No podcasts followed: Up next reads aloud instead.
        val k = NfcStarters.without(kitchen, learn + read, setOf("Learn:podcast"))
        assertEquals("Read:upnext", k.recipes[0].second.single().act.key)
        val tag = NfcStarters.apply(NfcTag("t", ""), NfcDoc(), k, emptyList(), emptyMap(), ::id)
        assertEquals("listen", tag.recipes[0].steps.single().args["how"])
        assertFalse(tag.recipes[0].steps.single().args.containsKey("show"))
    }

    @Test fun aMoveKeepsTheRecipesAndTheTurnTogether() {
        val tag = NfcTag("t", "T", mode = TagMode.Turns, recipes = listOf(NfcRecipe("a"), NfcRecipe("b"), NfcRecipe("c")))
        val doc = NfcDoc(tags = listOf(tag), taps = mapOf("t" to NfcTapState(next = 1)))
        // Move "b" up: next follows it to 0.
        val once = NfcModel.moveRecipeIn(doc, "t", "b", 1, -1, 10L)
        assertEquals(listOf("b", "a", "c"), once.tags.single().recipes.map { it.id })
        assertEquals(0, once.taps.getValue("t").next)
        // The same tap again from a screen that has not caught up (it still shows "b" at 1): "b" is found at 0
        // and stays top, and the turn still points at it.
        val twice = NfcModel.moveRecipeIn(once, "t", "b", 1, -1, 20L)
        assertEquals(listOf("b", "a", "c"), twice.tags.single().recipes.map { it.id })
        assertEquals(0, twice.taps.getValue("t").next)
        // A tag never tapped has no turn to move.
        val fresh = NfcModel.moveRecipeIn(NfcDoc(tags = listOf(tag)), "t", "c", 2, -1, 10L)
        assertEquals(listOf("a", "c", "b"), fresh.tags.single().recipes.map { it.id })
        assertTrue(fresh.taps.isEmpty())
        // A recipe or tag that is gone: nothing changes.
        assertEquals(doc, NfcModel.moveRecipeIn(doc, "t", "zz", 1, -1, 10L))
        assertEquals(doc, NfcModel.moveRecipeIn(doc, "nope", "b", 1, -1, 10L))
    }
}
