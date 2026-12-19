package app.obsi.core

import app.obsi.core.ui.CardBackgrounds
import app.obsi.core.ui.CardColors
import app.obsi.core.ui.CardFill
import app.obsi.core.ui.CardFit
import app.obsi.core.ui.CardFont
import app.obsi.core.ui.CardShape
import app.obsi.core.ui.CardStyle
import app.obsi.core.ui.QuoteShare
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QuoteCardStyleTest {
    /**
     * A stand-in for the real text layout: [chars] letters, each about half the size wide, wrapped into
     * lines [width] wide, each line 1.2 times the size high.
     */
    private fun height(chars: Int, size: Float, width: Float): Float {
        val perLine = (width / (size * 0.5f)).toInt().coerceAtLeast(1)
        val lines = (chars + perLine - 1) / perLine
        return lines * size * 1.2f
    }

    private fun fitted(chars: Int, max: Float, width: Float = 888f, room: Float = 1100f) =
        CardFit.size(max) { s -> height(chars, s, width) <= room }

    @Test fun aShortQuoteGetsTheLargestSizeTheSliderAllows() {
        assertEquals(CardFit.maxFor(1f), fitted("It's like Mr. Potato Head.".length, CardFit.maxFor(1f)), 0.01f)
        assertEquals(CardFit.maxFor(0f), fitted(10, CardFit.maxFor(0f)), 0.01f)
    }

    @Test fun aLongerQuoteGetsSmallerAndStillFits() {
        val short = fitted(60, CardFit.maxFor(1f))
        val long = fitted(600, CardFit.maxFor(1f))
        assertTrue("long $long should be under short $short", long < short)
        assertTrue(height(600, long, 888f) <= 1100f)
        assertTrue(long >= CardFit.MIN)
    }

    @Test fun aVeryLongQuoteGoesUnderTheReadableSizeRatherThanBeingCut() {
        val s = fitted(4000, CardFit.maxFor(0.6f))
        assertTrue("size $s", s < CardFit.MIN)
        assertTrue(height(4000, s, 888f) <= 1100f)
    }

    @Test fun whenNothingFitsItStopsAtTheFloor() {
        assertEquals(CardFit.FLOOR, CardFit.size(100f) { false }, 0.01f)
    }

    @Test fun theSizeNeverGoesAboveTheSlider() {
        var biggest = 0f
        CardFit.size(80f) { s -> biggest = maxOf(biggest, s); true }
        assertEquals(80f, biggest, 0.01f)
    }

    @Test fun aStyleComesBackAsItWasSaved() {
        val s = CardStyle(
            background = "preset:moss", font = CardFont.Mono, size = 0.25f, centred = false, marks = false,
            showTitle = false, showSpeaker = true, showTime = true, showWordmark = false, shape = CardShape.Portrait,
        )
        assertEquals(s, CardStyle.decode(s.encode()))
        assertEquals(CardStyle(), CardStyle.decode(CardStyle().encode()))
        assertEquals("poster:2", CardStyle.decode(CardStyle(background = "poster:2").encode()).background)
    }

    @Test fun aBrokenOrOldStyleFallsBackToTheUsualValues() {
        assertEquals(CardStyle(), CardStyle.decode(null))
        assertEquals(CardStyle(), CardStyle.decode(""))
        assertEquals(CardStyle(), CardStyle.decode("nonsense;;=x;font=comic;shape=round;size=abc"))
        val partial = CardStyle.decode("font=display;size=250")
        assertEquals(CardFont.Display, partial.font)
        assertEquals(1f, partial.size, 0.001f)
        assertEquals(CardShape.Story, partial.shape)
    }

    @Test fun theShapesAreTheSizesAppsExpect() {
        assertEquals(1080 to 1920, CardShape.Story.width to CardShape.Story.height)
        assertEquals(1080 to 1080, CardShape.Square.width to CardShape.Square.height)
        assertEquals(1080 to 1350, CardShape.Portrait.width to CardShape.Portrait.height)
        assertEquals(960, CardShape.Story.heightFor(540))
        assertEquals(540, CardShape.Square.heightFor(540))
        assertEquals(675, CardShape.Portrait.heightFor(540))
    }

    @Test fun aBlurWithNoPictureFallsBackToAColour() {
        val palette = listOf(0xFF336699.toInt())
        assertEquals(CardFill.Picture, CardBackgrounds.resolve(CardBackgrounds.BLUR, true, palette, 0))
        assertTrue(CardBackgrounds.resolve(CardBackgrounds.BLUR, false, palette, 0) is CardFill.Paint)
        val dark = CardBackgrounds.resolve(CardBackgrounds.BLUR, false, emptyList(), 0) as CardFill.Paint
        assertEquals(CardBackgrounds.NIGHT, dark.top)
        // A picture colour that is gone (a book has none) is not an error.
        assertEquals(dark, CardBackgrounds.resolve("poster:2", false, emptyList(), 0))
        assertEquals(CardFill.Paint(CardBackgrounds.PAPER, CardBackgrounds.PAPER), CardBackgrounds.resolve(CardBackgrounds.LIGHT, false, emptyList(), 0))
    }

    @Test fun inkReadsOnItsBackground() {
        assertEquals(0xFF1C1917.toInt(), CardColors.inkOn(CardBackgrounds.PAPER))
        assertEquals(0xFFF5F1EB.toInt(), CardColors.inkOn(CardBackgrounds.NIGHT))
    }

    @Test fun thePaletteFindsTheMainColourThenADifferentOne() {
        val red = 0xFFD02020.toInt(); val grey = 0xFF808080.toInt()
        val px = IntArray(1024) { if (it < 900) grey else red }
        val p = CardColors.palette(px, 3)
        assertEquals(2, p.size)
        assertEquals(grey, p[0])
        assertEquals(red, p[1])
        assertEquals(emptyList<Int>(), CardColors.palette(IntArray(0)))
    }

    @Test fun theSharedTextSaysWhoAndWhere() {
        val q = QuoteShare("  It's like\n Mr. Potato Head. ", title = "The Fall Guy", year = "2024", speaker = "Colt")
        assertEquals("\u201CIt's like Mr. Potato Head.\u201D \u2014 Colt, The Fall Guy (2024)", q.asText())
        assertEquals("\u201CWords\u201D", QuoteShare("Words").asText())
        assertEquals("\u201CWords\u201D \u2014 Page\nhttps://x.org/a", QuoteShare("Words", title = "Page", link = "https://x.org/a").asText())
    }
}
