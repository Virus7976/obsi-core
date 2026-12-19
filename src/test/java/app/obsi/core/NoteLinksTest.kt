package app.obsi.core

import app.obsi.core.link.Links
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NoteLinksTest {
    @Test fun watchRoundTrip() {
        val link = Links.watchLink("dQw4w9WgXcQ", 90.7)
        assertEquals("obsitube://watch?v=dQw4w9WgXcQ&t=90", link)
        assertEquals(Links.OpenLink("obsitube", Links.Kind.Video, "dQw4w9WgXcQ", 90.0), Links.parseOpen(link))
    }

    @Test fun movieRoundTrip() {
        val link = Links.movieLink("a1b2c3d4e5f6", 3725.0)
        assertEquals("obsitube://movie/a1b2c3d4e5f6?t=3725", link)
        assertEquals(Links.OpenLink("obsitube", Links.Kind.Movie, "a1b2c3d4e5f6", 3725.0), Links.parseOpen(link))
        assertEquals(-1.0, Links.parseOpen(Links.movieLink("m1"))!!.at, 0.0)
    }

    @Test fun readRoundTripWithOddId() {
        val id = "book 1/(ä)&x=y#z"
        val link = Links.readLink(id, 1234.0)
        // Nothing in it can break a Markdown link: no spaces, no brackets.
        assertEquals(false, link.any { it == ' ' || it == '(' || it == ')' || it == '[' || it == ']' })
        assertEquals(Links.OpenLink("obsiread", Links.Kind.Item, id, 1234.0), Links.parseOpen(link))
    }

    @Test fun learnRoundTripAndOldLinks() {
        assertEquals(Links.OpenLink("obsilearn", Links.Kind.Item, "les-9", 61.0), Links.parseOpen(Links.learnLink("les-9", 61.0)))
        assertEquals(Links.OpenLink("obsilearn", Links.Kind.Item, "les-9", 61.0), Links.parseOpen("obsilearn://lesson/les-9?t=61"))
        assertEquals(Links.OpenLink("obsilearn", Links.Kind.Item, "f7", 400.0), Links.parseOpen("obsilearn://file/f7?t=400"))
        assertEquals(-1.0, Links.parseOpen(Links.learnLink("les-9"))!!.at, 0.0)
    }

    @Test fun badInputIsIgnored() {
        assertNull(Links.parseOpen(null))
        assertNull(Links.parseOpen(""))
        assertNull(Links.parseOpen("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertNull(Links.parseOpen("obsitube://watch"))
        assertNull(Links.parseOpen("obsitube://watch?v="))
        assertNull(Links.parseOpen("obsitube://watch?v=bad id!"))
        assertNull(Links.parseOpen("obsitube://elsewhere?v=dQw4w9WgXcQ"))
        assertNull(Links.parseOpen("obsitube://movie/"))
        assertNull(Links.parseOpen("obsiread://open"))
        assertNull(Links.parseOpen("obsiread://open?id=%zz"))
        assertNull(Links.parseOpen("obsiread://open?id=%0A"))
        assertNull(Links.parseOpen("obsilearn://nothing/here"))
        assertNull(Links.parseOpen("javascript://open?id=x"))
        // A bad place is "where you left off", not a failure.
        assertEquals(-1.0, Links.parseOpen("obsitube://watch?v=dQw4w9WgXcQ&t=soon")!!.at, 0.0)
    }

    @Test fun placeIsClamped() {
        assertEquals(0.0, Links.parseOpen("obsitube://watch?v=dQw4w9WgXcQ&t=-50")!!.at, 0.0)
        assertEquals(Links.MAX_AT, Links.parseOpen("obsiread://open?id=x&w=99999999999")!!.at, 0.0)
        assertEquals("obsilearn://open?id=x&t=0", Links.learnLink("x", -0.0))
        assertEquals("obsilearn://open?id=x", Links.learnLink("x", Double.NaN))
        assertEquals("obsiread://open?id=x&w=10000000", Links.readLink("x", 1e12))
    }

    @Test fun placeFormats() {
        assertEquals(90.0, Links.parseAt("90"), 0.0)
        assertEquals(90.0, Links.parseAt("90s"), 0.0)
        assertEquals(3723.0, Links.parseAt("1h2m3s"), 0.0)
        assertEquals(120.0, Links.parseAt("2m"), 0.0)
        assertEquals(3723.0, Links.parseAt("1:02:03"), 0.0)
        assertEquals(-1.0, Links.parseAt(""), 0.0)
        assertEquals(-1.0, Links.parseAt("1h2x"), 0.0)
    }

    @Test fun youTubeStart() {
        assertEquals(90.0, Links.youTubeStart("https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=90s"), 0.0)
        assertEquals(83.0, Links.youTubeStart("https://youtu.be/dQw4w9WgXcQ?t=1m23s"), 0.0)
        assertEquals(30.0, Links.youTubeStart("https://www.youtube.com/watch?v=dQw4w9WgXcQ&start=30"), 0.0)
        assertEquals(12.0, Links.youTubeStart("https://music.youtube.com/watch?v=dQw4w9WgXcQ#t=12"), 0.0)
        assertEquals(-1.0, Links.youTubeStart("https://www.youtube.com/watch?v=dQw4w9WgXcQ"), 0.0)
        // "list=..." holds a "t" too, but not as its own parameter.
        assertEquals(-1.0, Links.youTubeStart("https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=PLt=5"), 0.0)
    }
}
