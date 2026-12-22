package app.obsi.core.time

import app.obsi.core.time.notify.TimeActions
import org.junit.Assert.assertEquals
import org.junit.Test

/** The card after a rating says the face you picked, in the words the buttons use, then offers a note. */
class NoticeWordsTest {
    @Test fun savedTitleUsesTheFaceWords() {
        assertEquals("Bad · Add a note?", TimeActions.savedTitle(1))
        assertEquals("Bad · Add a note?", TimeActions.savedTitle(2))
        assertEquals("OK · Add a note?", TimeActions.savedTitle(3))
        assertEquals("Good · Add a note?", TimeActions.savedTitle(4))
        assertEquals("Good · Add a note?", TimeActions.savedTitle(5))
    }
}
