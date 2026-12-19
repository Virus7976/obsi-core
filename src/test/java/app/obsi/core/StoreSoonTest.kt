package app.obsi.core

import app.obsi.core.data.JsonFileStore
import app.obsi.core.data.StoreFiles
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

/** Frequent edits (the playing place) are written at most once per gap, and flushNow writes at once. */
class StoreSoonTest {
    private class Place(val f: File, gap: Long) : JsonFileStore<Int>(f) {
        val writes = AtomicInteger()
        override val soonMillis = gap
        override fun encode(value: Int): String { writes.incrementAndGet(); return value.toString() }
        override fun decode(text: String) = text.toInt()
        fun soon(v: Int) = persistSoon(v)
        fun now(v: Int) = persist(v)
    }

    private fun waitFor(ms: Long, ok: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { if (ok()) return true; Thread.sleep(10) }
        return ok()
    }

    @Test fun manyQuickEditsMakeOneWrite() {
        val dir = Files.createTempDirectory("soon").toFile()
        val s = Place(File(dir, "p.json"), 300)
        for (i in 1..50) s.soon(i)
        Thread.sleep(100)
        assertFalse("nothing written before the gap", s.f.exists())
        assertTrue(waitFor(3000) { s.f.exists() && s.f.readText() == "50" })
        Thread.sleep(400)
        assertEquals(1, s.writes.get())
        dir.deleteRecursively()
    }

    @Test fun flushNowWritesWhatWaits(): Unit = runBlocking {
        val dir = Files.createTempDirectory("soon").toFile()
        val s = Place(File(dir, "p.json"), 60_000)
        s.soon(7)
        s.flushNow().join()
        assertEquals("7", s.f.readText())
        s.flushNow().join() // nothing waits: no second write
        assertEquals(1, s.writes.get())
        dir.deleteRecursively()
    }

    @Test fun aNormalSaveStillWritesAtOnceAndTakesTheWaitingEdit() {
        val dir = Files.createTempDirectory("soon").toFile()
        val s = Place(File(dir, "p.json"), 300)
        s.soon(1)
        s.now(2)
        assertTrue(waitFor(2000) { s.f.exists() && s.f.readText() == "2" })
        Thread.sleep(600)
        assertEquals("the waiting write found nothing left", 1, s.writes.get())
        assertEquals("2", s.f.readText())
        dir.deleteRecursively()
    }

    @Test fun nothingIsWrittenWhileARestoreSwapsFilesIn(): Unit = runBlocking {
        val dir = Files.createTempDirectory("soon").toFile()
        val s = Place(File(dir, "p.json"), 60_000)
        try {
            StoreFiles.pauseWrites()
            s.soon(3)
            s.flushNow().join()
            s.now(4)
            Thread.sleep(200)
            assertFalse("no save lands during the swap", s.f.exists())
            assertEquals(0, s.writes.get())
        } finally {
            StoreFiles.resumeWrites()
        }
        // The restore did not go ahead: the newest value is still waiting and the next save writes it.
        s.flushNow().join()
        assertEquals("4", s.f.readText())
        dir.deleteRecursively()
    }

    @Test fun pauseWaitsForASaveAlreadyRunning() {
        val dir = Files.createTempDirectory("soon").toFile()
        val f = File(dir, "p.json")
        val started = java.util.concurrent.CountDownLatch(1)
        val slow = object : JsonFileStore<Int>(f) {
            override fun encode(value: Int): String { started.countDown(); Thread.sleep(300); return value.toString() }
            override fun decode(text: String) = text.toInt()
            fun now(v: Int) = persist(v)
        }
        try {
            slow.now(9)
            assertTrue(started.await(2, java.util.concurrent.TimeUnit.SECONDS))
            StoreFiles.pauseWrites()
            assertEquals("the running save finished before the pause returned", "9", f.readText())
        } finally {
            StoreFiles.resumeWrites()
        }
        dir.deleteRecursively()
    }
}
