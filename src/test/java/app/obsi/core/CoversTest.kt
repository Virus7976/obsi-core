package app.obsi.core

import app.obsi.core.data.AppSettings
import app.obsi.core.data.Covers
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Settings › Look › Hide covers: which covers hide, and what a tap on a kind does. */
class CoversTest {
    @Test fun nothingHiddenByDefault() {
        val s = AppSettings()
        assertTrue(s.hideCovers.isEmpty())
        assertFalse(Covers.hidden(s.hideCovers, Covers.BOOKS, private = true))
    }

    @Test fun oldSettingsWithoutTheFieldStillRead() {
        val s = Json { ignoreUnknownKeys = true }.decodeFromString(AppSettings.serializer(), """{"showPictures":false}""")
        assertTrue(s.hideCovers.isEmpty())
        assertFalse(s.showPictures)
    }

    @Test fun allHidesEveryKind() {
        val hide = listOf(Covers.ALL)
        for ((kind, _) in Covers.KINDS) assertTrue(kind, Covers.hidden(hide, kind, private = false))
    }

    @Test fun oneKindHidesOnlyThatKind() {
        val hide = listOf(Covers.WIKIPEDIA)
        assertTrue(Covers.hidden(hide, Covers.WIKIPEDIA, private = false))
        assertFalse(Covers.hidden(hide, Covers.PAGES, private = false))
        assertFalse(Covers.hidden(hide, Covers.BOOKS, private = true))
    }

    @Test fun privateHidesPrivateItemsOfAnyKind() {
        val hide = listOf(Covers.PRIVATE)
        assertTrue(Covers.hidden(hide, Covers.BOOKS, private = true))
        assertTrue(Covers.hidden(hide, Covers.PAGES, private = true))
        assertFalse(Covers.hidden(hide, Covers.BOOKS, private = false))
    }

    @Test fun tapAllPicksAllThenNone() {
        assertEquals(listOf(Covers.ALL), Covers.toggle(emptyList(), Covers.ALL))
        assertEquals(emptyList<String>(), Covers.toggle(listOf(Covers.ALL), Covers.ALL))
        assertEquals(listOf(Covers.ALL), Covers.toggle(listOf(Covers.BOOKS), Covers.ALL))
    }

    @Test fun takingOneOffAllKeepsTheRest() {
        val next = Covers.toggle(listOf(Covers.ALL), Covers.BOOKS)
        assertFalse(Covers.ALL in next)
        assertFalse(Covers.BOOKS in next)
        assertTrue(Covers.PRIVATE in next && Covers.FILES in next && Covers.PAGES in next && Covers.WIKIPEDIA in next)
        assertFalse(Covers.hidden(next, Covers.BOOKS, private = false))
        assertTrue(Covers.hidden(next, Covers.PAGES, private = false))
    }

    @Test fun kindsToggleOnAndOff() {
        val on = Covers.toggle(emptyList(), Covers.BOOKS)
        assertEquals(listOf(Covers.BOOKS), on)
        assertEquals(emptyList<String>(), Covers.toggle(on, Covers.BOOKS))
    }

    @Test fun everyKindPickedOneByOneIsAll() {
        var hide = emptyList<String>()
        for ((kind, _) in Covers.KINDS) if (kind != Covers.ALL) hide = Covers.toggle(hide, kind)
        assertEquals(listOf(Covers.ALL), hide)
    }

    @Test fun pickedShowsEveryChipWhileAllIsOn() {
        for ((kind, _) in Covers.KINDS) assertTrue(Covers.picked(listOf(Covers.ALL), kind))
        assertFalse(Covers.picked(listOf(Covers.BOOKS), Covers.FILES))
    }
}
