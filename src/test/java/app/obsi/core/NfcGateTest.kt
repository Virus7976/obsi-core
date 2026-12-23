package app.obsi.core

import app.obsi.core.nfc.NfcDoc
import app.obsi.core.nfc.NfcRules
import app.obsi.core.nfc.NfcTag
import app.obsi.core.nfc.ReadGate
import app.obsi.core.nfc.TagRead
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A tag still in the field is not a second tap; the unknown-tag sheet and the write-over question. */
class NfcGateTest {
    @Test fun firstReadPasses() {
        assertTrue(ReadGate().pass("04AB", 10_000))
    }

    @Test fun sameTagFoundAgainRightAfterReadingRestartsIsDropped() {
        val g = ReadGate()
        assertTrue(g.pass("04AB", 10_000))
        // The sheet stayed up for a while; the screen came back and reading started over.
        g.armed(30_000)
        assertFalse(g.pass("04ab", 30_200))
    }

    @Test fun sameTagHeldStillIsDroppedWhileItKeepsBeingRead() {
        val g = ReadGate()
        assertTrue(g.pass("04AB", 10_000))
        assertFalse(g.pass("04AB", 11_000))
        assertFalse(g.pass("04AB", 13_000))
    }

    @Test fun sameTagTappedAgainLaterRuns() {
        val g = ReadGate()
        g.armed(0)
        assertTrue(g.pass("04AB", 10_000))
        assertTrue(g.pass("04AB", 20_000))
    }

    @Test fun anotherTagRightAfterRestartRuns() {
        val g = ReadGate()
        assertTrue(g.pass("04AB", 10_000))
        g.armed(10_500)
        assertTrue(g.pass("0499", 10_600))
    }

    @Test fun aWrittenTagStillInTheFieldIsNotRunWhenTheScreenStopsWriting() {
        val g = ReadGate()
        g.saw("04AB", 50_000)
        g.armed(54_000)
        assertFalse(g.pass("04AB", 54_100))
    }

    @Test fun blankIdAlwaysPasses() {
        val g = ReadGate()
        assertTrue(g.pass("", 1))
        assertTrue(g.pass("", 2))
    }

    private val desk = NfcTag(id = "desk", name = "Desk")

    @Test fun unknownSheetOnlyOnceATagIsSetUp() {
        assertFalse(NfcRules.askUnknown(NfcDoc()))
        assertTrue(NfcRules.askUnknown(NfcDoc(tags = listOf(desk))))
        assertFalse(NfcRules.askUnknown(NfcDoc(tags = listOf(desk), answerUnknown = false)))
    }

    @Test fun writingOverOtherDataAsksFirst() {
        val doc = NfcDoc(tags = listOf(desk, NfcTag(id = "bed", name = "Bed")))
        assertFalse(NfcRules.holdsOther(TagRead("04AB"), "desk", doc))
        assertFalse(NfcRules.holdsOther(TagRead("04AB", obsiId = "desk", empty = false), "desk", doc))
        assertFalse(NfcRules.holdsOther(TagRead("04AB", obsiId = "bed", empty = false), "desk", doc))
        assertTrue(NfcRules.holdsOther(TagRead("04AB", link = "https://example.com", empty = false), "desk", doc))
        assertTrue(NfcRules.holdsOther(TagRead("04AB", obsiId = "from-another-phone", empty = false), "desk", doc))
    }
}
