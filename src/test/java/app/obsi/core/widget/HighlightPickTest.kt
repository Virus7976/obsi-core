package app.obsi.core.widget

import app.obsi.core.ObsiApp
import app.obsi.core.share.SharedHighlight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.time.LocalDate

/** New highlight on the widget: each tap shows the next one, and the day's own pick is unchanged without a tap. */
class HighlightPickTest {
    private fun h(n: Int) = SharedHighlight(ObsiApp.entries.first(), "item$n", "Book", "A highlight long enough number $n", "", 0L, "", "", 0L)
    private val all = (1..5).map(::h)
    private val day = LocalDate.of(2026, 12, 22)

    @Test fun noTapKeepsTheDaysPick() {
        assertEquals(HighlightWidget.pick(all, day), HighlightWidget.pick(all, day, 0))
    }

    @Test fun eachTapShowsAnother() {
        val seen = (0 until 5).map { HighlightWidget.pick(all, day, it) }
        assertEquals(5, seen.toSet().size)
        assertNotEquals(seen[0], seen[1])
    }

    @Test fun tapsGoRoundTheList() {
        assertEquals(HighlightWidget.pick(all, day, 0), HighlightWidget.pick(all, day, 5))
    }
}

/** Widgets follow the phone: light by day always, and the app's own dark choice by night. */
class WidgetDarkModeTest {
    @Test fun lightAppStillGoesDarkAtNight() = assertEquals("dark", WidgetLook.darkMode("light"))
    @Test fun systemGoesDark() = assertEquals("dark", WidgetLook.darkMode("system"))
    @Test fun oledStaysOled() = assertEquals("oled", WidgetLook.darkMode("oled"))
    @Test fun duskStaysDusk() = assertEquals("dusk", WidgetLook.darkMode("dusk"))
}

/** Match: every Obsi widget shares one grey; only the accent is the app's own. */
class WidgetMatchTest {
    @Test fun darkMatchIsTheSharedGreyNotBlack() =
        assertEquals(WidgetColors.SHARED_DARK_SURFACE, WidgetColors.matched(0xFFA98BFF.toInt(), true).surface)
    @Test fun lightMatchIsTheSharedLight() =
        assertEquals(WidgetColors.SHARED_LIGHT_SURFACE, WidgetColors.matched(0xFFA98BFF.toInt(), false).surface)
    @Test fun accentStaysTheApps() =
        assertEquals(0xFFA98BFF.toInt(), WidgetColors.matched(0xFFA98BFF.toInt(), true).accent)
}
