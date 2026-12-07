package app.obsi.core

import app.obsi.core.data.CardImages
import app.obsi.core.data.CardsNote
import org.junit.Assert.assertEquals
import org.junit.Test

class CardImagesTest {
    @Test fun aPictureInACardStaysInItsNameAsInThePlugin() {
        val got = CardsNote.parse("![[Card image 20261207.png]] What is this? :: A [[heron]]\n![](Pictures/my%20owl.png) Which bird? ::: An owl")
        // The plugin names these cards the same way: the embed stays, a plain link becomes its text.
        assertEquals(
            listOf(
                "![[Card image 20261207.png]] What is this?" to "A heron",
                "![](Pictures/my%20owl.png) Which bird?" to "An owl",
                "An owl" to "![](Pictures/my%20owl.png) Which bird?",
            ),
            got.map { it.word to it.meaning },
        )
    }

    @Test fun thePicturesAndTheWordsAreSplit() {
        assertEquals(listOf("Card image 20261207.png") to "What is this?", CardImages.split("![[Card image 20261207.png]] What is this?"))
        assertEquals(listOf("heron.png") to "Look", CardImages.split("Look ![[heron.png|300]]"))
        assertEquals(listOf("Pictures/my owl.png") to "Which bird?", CardImages.split("![](Pictures/my%20owl.png) Which bird?"))
        assertEquals(emptyList<String>() to "No picture [[here]]", CardImages.split("No picture [[here]]"))
    }

    @Test fun thePictureIsLookedForWhereObsidianPutsIt() {
        assertEquals("Attachments", CardImages.attachmentFolder("""{"attachmentFolderPath": "Attachments/", "x": 1}"""))
        assertEquals("", CardImages.attachmentFolder("""{"attachmentFolderPath": "/"}"""))
        assertEquals("", CardImages.attachmentFolder(null))
        assertEquals(listOf("Attachments/a.png", "Obsi/a.png", "a.png"), CardImages.places("a.png", "Attachments", "Obsi"))
        // "./files": a folder next to the note, and Cards.md is in the Obsi folder.
        assertEquals(listOf("Obsi/files/a.png", "Obsi/a.png", "a.png"), CardImages.places("a.png", "./files", "Obsi"))
        assertEquals(listOf("Pictures/a.png"), CardImages.places("Pictures/a.png", "Attachments", "Obsi"))
    }
}
