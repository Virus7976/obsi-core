package app.obsi.core.source

import app.obsi.core.data.Cue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlinx.coroutines.runBlocking
import java.nio.file.Files

class CaptionCacheTest {
    @Test fun keepsCaptionsForThirtyDays() {
        val dir = Files.createTempDirectory("caps").toFile()
        val c = CaptionCache(dir)
        assertNull(c.get("abc"))
        c.put("abc", listOf(Cue(1.5, 2.0, "hello there")))
        assertEquals("hello there", c.get("abc")!!.single().text)
        assertNull(c.get("abc", System.currentTimeMillis() + 31L * 86_400_000L))
        c.put("none", emptyList())
        assertEquals(0, c.get("none")!!.size)
        dir.deleteRecursively()
    }

    @Test fun aFailedFetchIsNotKept() = runBlocking {
        val dir = Files.createTempDirectory("caps").toFile()
        val c = CaptionCache(dir)
        // Offline: nothing comes back, and nothing is kept, so the next try asks again.
        assertNull(c.getOrFetch("v1") { null })
        assertNull(c.get("v1"))
        var asked = 0
        assertEquals("hi", c.getOrFetch("v1") { asked++; listOf(Cue(0.0, 1.0, "hi")) }!!.single().text)
        assertEquals("hi", c.getOrFetch("v1") { asked++; null }!!.single().text)
        assertEquals(1, asked)
        // A video with no captions at all is kept as none.
        assertEquals(0, c.getOrFetch("v2") { emptyList() }!!.size)
        assertEquals(0, c.get("v2")!!.size)
        dir.deleteRecursively()
        Unit
    }
}
