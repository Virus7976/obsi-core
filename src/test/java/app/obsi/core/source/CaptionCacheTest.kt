package app.obsi.core.source

import app.obsi.core.data.Cue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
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
}
