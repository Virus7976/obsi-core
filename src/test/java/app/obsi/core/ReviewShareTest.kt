package app.obsi.core

import app.obsi.core.data.ReviewCard
import app.obsi.core.data.storeJson
import app.obsi.core.share.ReviewShare
import app.obsi.core.share.SharedHighlight
import app.obsi.core.share.SyncEntry
import app.obsi.core.share.SyncFile
import app.obsi.core.share.WritingTopic
import org.junit.Assert.assertEquals
import org.junit.Test

class ReviewShareTest {
    private fun topic(id: String, title: String, card: ReviewCard? = null) =
        storeJson.encodeToJsonElement(WritingTopic.serializer(), WritingTopic(id, title, "text", "Notes/$title.md", "Vault", card))

    /** A topics file as the plugin writes it, with fields the app does not know. */
    private val pluginFile = """{"v":1,"device":"sw1","name":"Spaced Writing","at":5,"items":{
        "t1":{"at":100,"data":{"id":"t1","title":"Heart","text":"Pumps blood.","path":"Bio/Heart.md","vault":"V","card":{"id":"t1","due":9,"state":2,"step":1,"lastAt":50},"extra":1}},
        "t2":{"at":100,"data":{"id":"t2","title":"Lungs","card":null}},
        "t3":{"at":100,"data":{"id":"t3","title":"Gone one","card":{"id":"t3","lastAt":50}}}},
        "gone":{"t3":200}}"""

    @Test fun theNewestCopyOfATopicWinsAndARemovalAfterItTakesItOut() {
        val plugin = storeJson.decodeFromString(SyncFile.serializer(), pluginFile)
        val phone = SyncFile(device = "p1", items = mapOf("t1" to SyncEntry(300, topic("t1", "Heart", ReviewCard("t1", due = 77, state = 2, step = 2, lastAt = 290)))))
        val all = ReviewShare.newest(listOf(plugin, phone))
        assertEquals(listOf("t1", "t2"), all.map { it.id })
        assertEquals(77L, all.first().card?.due)
        // The same files in the other order give the same answer.
        assertEquals(all, ReviewShare.newest(listOf(phone, plugin)))
    }

    @Test fun onlyTopicsYouStartedComeUp() {
        val plugin = storeJson.decodeFromString(SyncFile.serializer(), pluginFile)
        val dropped = SyncFile(items = mapOf("t9" to SyncEntry(1, topic("t9", "Stopped", ReviewCard("t9", lastAt = 5, dropped = true)))))
        assertEquals(listOf("t1"), ReviewShare.started(ReviewShare.newest(listOf(plugin, dropped))).map { it.id })
    }

    @Test fun aGradeOnThePhoneKeepsTheOtherTopicsInItsFile() {
        val one = ReviewShare.withTopic(null, "p1", WritingTopic("a", "A", card = ReviewCard("a", lastAt = 1)), 10)
        val two = ReviewShare.withTopic(one, "p1", WritingTopic("b", "B", card = ReviewCard("b", lastAt = 2)), 20)
        assertEquals(setOf("a", "b"), two.items.keys)
        assertEquals(10L, two.items["a"]!!.at)
        assertEquals(20L, two.items["b"]!!.at)
        // The plugin reads it back the same way.
        val back = storeJson.decodeFromString(SyncFile.serializer(), storeJson.encodeToString(SyncFile.serializer(), two))
        assertEquals(listOf("a", "b"), ReviewShare.newest(listOf(back)).map { it.id })
    }

    @Test fun onlyPickedHighlightsGoToThePlugin() {
        fun h(key: String, text: String) = SharedHighlight(ObsiApp.Read, "i", "Article", text, "", 0, "", "", 1, key = key)
        val all = listOf(h("a", "Picked"), h("b", "Not picked"), h("c", "Stopped"), h("d", ""), h("e", "No card"))
        val cards = mapOf(
            "a" to ReviewCard("a", chosen = true), "b" to ReviewCard("b"),
            "c" to ReviewCard("c", chosen = true, dropped = true), "d" to ReviewCard("d", chosen = true),
        )
        assertEquals(listOf("a"), ReviewShare.picked(all, cards).map { it.id })
        assertEquals("Article", ReviewShare.picked(all, cards).first().title)
    }

    @Test fun fuzzyKeepsOtherTopicsAndCanBeTakenBack() {
        val one = ReviewShare.withFuzzy(null, "p1", "Heart.md", 100, 100)
        val two = ReviewShare.withFuzzy(one, "p1", "Lungs.md", 200, 200)
        val back = ReviewShare.withFuzzy(two, "p1", "Lungs.md", 0, 300)
        assertEquals(setOf("Heart.md", "Lungs.md"), back.items.keys)
        assertEquals("100", back.items["Heart.md"]!!.data.toString().substringAfter(":").trimEnd('}'))
        assertEquals("0", back.items["Lungs.md"]!!.data.toString().substringAfter(":").trimEnd('}'))
        assertEquals(300L, back.items["Lungs.md"]!!.at)
    }

    @Test fun aTopicFromAnOldFileStillReadsAndPicturesAreKept() {
        val old = storeJson.decodeFromString(WritingTopic.serializer(), """{"id":"a","title":"A"}""")
        assertEquals(emptyList<String>(), old.images)
        val pics = storeJson.decodeFromString(WritingTopic.serializer(), """{"id":"a","images":["Attachments/h.png"]}""")
        assertEquals(listOf("Attachments/h.png"), pics.images)
    }

    @Test fun aTopicWrittenAboutTodayIsNotLookedAtOnThePhone() {
        val now = 100L * 86_400_000L
        val today = WritingTopic("a", card = ReviewCard("a", lastAt = now - 3_600_000L))
        val before = WritingTopic("b", card = ReviewCard("b", lastAt = now - 2 * 86_400_000L))
        val never = WritingTopic("c")
        assertEquals(listOf("b"), ReviewShare.toLook(listOf(today, before, never), now).map { it.id })
    }

    @Test fun theFirstLookIsHalfwayBetweenWritingSessions() {
        val day = 86_400_000L
        val t = WritingTopic("a", card = ReviewCard("a", due = 10 * day, lastAt = 2 * day, state = 2, stability = 8.0, step = 2))
        val c = ReviewShare.firstLook(t, "topic:a")
        assertEquals(6 * day, c.due)
        assertEquals("topic:a", c.id)
        assertEquals(8.0, c.stability, 0.0)
    }
}
