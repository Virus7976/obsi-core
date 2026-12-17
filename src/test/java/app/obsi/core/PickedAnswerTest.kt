package app.obsi.core

import app.obsi.core.data.ReviewCard
import app.obsi.core.share.SharedHighlight
import app.obsi.core.share.SharedReview
import org.junit.Assert.assertEquals
import org.junit.Test

/** The "picked" answer other apps read holds only highlights picked to memorize, whatever the app lists as due. */
class PickedAnswerTest {
    private fun h(key: String) = SharedHighlight(ObsiApp.Learn, "v", "Video", "text $key", "", 0L, "0", "0:00", 0L, key = key)

    @Test fun onlyPickedNotStoppedNotSkippedGoOut() {
        val due = listOf(h("picked"), h("never"), h("noCard"), h("dropped"), h("skipped"), h(""))
        val cards = mapOf(
            "picked" to ReviewCard("picked", chosen = true),
            "never" to ReviewCard("never", chosen = false),
            "dropped" to ReviewCard("dropped", chosen = true, dropped = true),
            "skipped" to ReviewCard("skipped", chosen = true, buriedUntil = 2_000L),
        )
        assertEquals(listOf("picked"), SharedReview.pickedFrom(due, cards, now = 1_000L).map { it.key })
        assertEquals(listOf("picked", "skipped"), SharedReview.pickedFrom(due, cards, now = 3_000L).map { it.key })
    }
}
