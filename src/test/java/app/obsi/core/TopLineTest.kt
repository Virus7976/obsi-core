package app.obsi.core

import app.obsi.core.ui.TopLine
import org.junit.Assert.assertEquals
import org.junit.Test

class TopLineTest {
    // A page of lines, each [h] pixels tall, like Android's Layout: the line holding a y.
    private fun lineAt(y: Int, h: Int) = y / h

    @Test fun aJumpAndTheSavedPlaceFindTheSameLine() {
        val pad = 157 // the room for the top bar, in pixels
        val room = 32 // 12 dp at a dense screen
        for (h in listOf(40, 48, 66, 90)) {
            for (line in 0..200) {
                val top = line * h + pad
                val scroll = TopLine.scrollFor(top, room)
                val found = lineAt(TopLine.probe(scroll, pad, room), h)
                assertEquals("line height $h, line $line", line, found)
            }
        }
    }

    @Test fun openingAgainAndAgainNeverCreepsUp() {
        val pad = 157; val room = 32; val h = 50
        var line = 120
        repeat(20) {
            val scroll = TopLine.scrollFor(line * h + pad, room)
            line = lineAt(TopLine.probe(scroll, pad, room), h)
        }
        assertEquals(120, line)
    }

    @Test fun aLineMostlyOutOfSightIsNotTheTopOne() {
        // Scrolled by hand so only 10 px of line 4 still shows: you read line 5.
        val pad = 0; val room = 32; val h = 50
        val scroll = 5 * h - 10
        assertEquals(5, lineAt(TopLine.probe(scroll, pad, room), h))
    }

    @Test fun theTopOfTheTextIsTheFirstLine() {
        assertEquals(0, TopLine.probe(0, 157, 32).let { lineAt(it, 50) })
        assertEquals(0, TopLine.scrollFor(10, 32))
    }
}
