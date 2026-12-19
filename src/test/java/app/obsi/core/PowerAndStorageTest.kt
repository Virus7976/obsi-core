package app.obsi.core

import app.obsi.core.data.BatteryGate
import app.obsi.core.data.JsonFileStore
import app.obsi.core.data.SavedPlace
import app.obsi.core.data.PlaceStore
import app.obsi.core.data.StoreFiles
import app.obsi.core.data.TimeCounter
import app.obsi.core.share.SharedBackup
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** The battery and storage round: unreadable files are never saved over, places live apart, nothing polls. */
class PowerAndStorageTest {
    private class Nums(f: File) : JsonFileStore<List<Int>>(f) {
        val start: List<Int> = readOrNull().orEmpty()
        override fun encode(value: List<Int>) = value.joinToString(",")
        override fun decode(text: String) = text.split(",").map { it.trim().toInt() }
        fun save(v: List<Int>) = persist(v)
    }

    private fun dir() = Files.createTempDirectory("guard").toFile()

    // ---------- a file that cannot be read is never saved over ----------

    @Test fun anUnreadableFileBlocksSavingAndIsKept(): Unit = runBlocking {
        val d = dir()
        val f = File(d, "library.json")
        f.writeText("1,2,three")
        val s = Nums(f)
        assertTrue("started empty", s.start.isEmpty())
        assertTrue(s.unreadable)
        assertTrue("library.json" in StoreFiles.unreadable.value)
        s.save(listOf(9))
        s.flushNow().join()
        Thread.sleep(200)
        assertEquals("the unreadable file is untouched", "1,2,three", f.readText())
        val copy = d.listFiles()!!.firstOrNull { it.name.startsWith("library.json.broken-") }
        assertNotNull("a copy is kept", copy)
        assertEquals("1,2,three", copy!!.readText())
        d.deleteRecursively()
    }

    @Test fun aBrokenFileWithAGoodBackupIsReadAndNotBlocked() {
        val d = dir()
        val f = File(d, "list.json")
        StoreFiles.write(f, File(f.path + ".bak"), "1,2")
        StoreFiles.write(f, File(f.path + ".bak"), "1,2,3")
        f.writeText("garbage")
        val s = Nums(f)
        assertEquals(listOf(1, 2), s.start)
        assertFalse(s.unreadable)
        assertTrue("the bad file is still copied aside", d.listFiles()!!.any { it.name.startsWith("list.json.broken-") })
        d.deleteRecursively()
    }

    @Test fun nothingSavedIsNotBroken() {
        val d = dir()
        val found = StoreFiles.readChecked(File(d, "none.json"), File(d, "none.json.bak")) { it }
        assertNull(found.value)
        assertFalse(found.broken)
        assertFalse(found.fileBroken)
        d.deleteRecursively()
    }

    @Test fun anEmptyFileIsNotBroken() {
        val d = dir()
        val f = File(d, "e.json").apply { writeText("") }
        val found = StoreFiles.readChecked(f, File(d, "e.json.bak")) { it.toInt() }
        assertNull(found.value)
        assertFalse(found.broken)
        d.deleteRecursively()
    }

    @Test fun theSameBrokenFileIsCopiedOnce() {
        val d = dir()
        val f = File(d, "x.json").apply { writeText("bad") }
        StoreFiles.keepBroken(f)
        StoreFiles.keepBroken(f)
        assertEquals(1, d.listFiles()!!.count { it.name.startsWith("x.json.broken-") })
        d.deleteRecursively()
    }

    @Test fun theBackupCopyIsNotMadeOnEverySave() {
        val d = dir()
        val f = File(d, "b.json"); val bak = File(d, "b.json.bak")
        StoreFiles.write(f, bak, "one")
        StoreFiles.write(f, bak, "two")   // the first copy: there was none
        StoreFiles.write(f, bak, "three") // too soon for another
        assertEquals("one", bak.readText())
        assertEquals("three", f.readText())
        // An old copy is made fresh again.
        bak.setLastModified(System.currentTimeMillis() - StoreFiles.BACKUP_GAP - 1_000)
        StoreFiles.write(f, bak, "four")
        assertEquals("three", bak.readText())
        d.deleteRecursively()
    }

    @Test fun anAtomicWriteLeavesNoTempFile() {
        val d = dir()
        val f = File(d, "t/x.json")
        StoreFiles.writeAtomic(f, "hello")
        StoreFiles.writeAtomic(f, "again")
        assertEquals("again", f.readText())
        assertFalse(File(f.path + ".tmp").exists())
        assertFalse(File(f.path + ".bak").exists())
        d.deleteRecursively()
    }

    // ---------- places in their own file ----------

    private data class V(val id: String, val sec: Double, val at: Long)

    @Test fun aNewerPlaceIsTakenAndAnOlderOneIsNot() {
        val list = listOf(V("a", 10.0, 100), V("b", 20.0, 500))
        val out = PlaceStore.mergeInto(list, mapOf("a" to SavedPlace(99.0, 200), "b" to SavedPlace(1.0, 400)), { it.id }, { it.at }) { v, p -> v.copy(sec = p.sec, at = p.at) }
        assertEquals(V("a", 99.0, 200), out[0])
        assertSame("the library's own place is newer", list[1], out[1])
    }

    @Test fun nothingNewerGivesTheSameList() {
        val list = listOf(V("a", 10.0, 100))
        assertSame(list, PlaceStore.mergeInto(list, mapOf("a" to SavedPlace(5.0, 50)), { it.id }, { it.at }) { v, _ -> v })
        assertSame(list, PlaceStore.mergeInto(list, emptyMap(), { it.id }, { it.at }) { v, _ -> v })
    }

    @Test fun onlyTheNewestPlacesAreKept() {
        val m = (1..10).associate { "i$it" to SavedPlace(it.toDouble(), it * 10L) }
        val kept = PlaceStore.trimmed(m, 3)
        assertEquals(setOf("i8", "i9", "i10"), kept.keys)
    }

    @Test fun placesAreWrittenOnceForManyMovesAndReadBack(): Unit = runBlocking {
        val d = dir()
        val f = File(d, "positions.json")
        val s = PlaceStore(f)
        for (i in 1..40) s.put("v", i.toDouble(), 1_000L + i)
        s.flushNow().join()
        val again = PlaceStore(f)
        assertEquals(SavedPlace(40.0, 1_040L), again.all()["v"])
        again.drop("v")
        again.flushNow().join()
        assertTrue(PlaceStore(f).all().isEmpty())
        d.deleteRecursively()
    }

    // ---------- time spent, from play and pause ----------

    @Test fun anHourOfPlayCountsAnHourWithFewWrites() {
        var sec = 0; var writes = 0
        val c = TimeCounter { s, _ -> sec += s; writes++ }
        val key = Any()
        c.begin(key, "Talk", 0L)
        // Written every five minutes while it plays, then on pause.
        for (t in 1..11) c.count(t * 300_000L)
        c.end(key, 3_600_000L)
        assertEquals(3_600, sec)
        assertEquals(12, writes)
    }

    @Test fun pausedTimeIsNotCounted() {
        var sec = 0
        val c = TimeCounter { s, _ -> sec += s }
        val key = Any()
        c.begin(key, "A", 0L); c.end(key, 60_000L)
        c.begin(key, "A", 600_000L); c.end(key, 630_000L)
        assertEquals(90, sec)
    }

    // ---------- small rules ----------

    @Test fun workWhenOpenedRunsAtMostOncePerGap() {
        assertTrue(WhenOpened.due(0L, 1_000L, 6 * 3_600_000L))
        assertFalse(WhenOpened.due(1_000L, 1_000L + 3_600_000L, 6 * 3_600_000L))
        assertTrue(WhenOpened.due(1_000L, 1_000L + 6 * 3_600_000L, 6 * 3_600_000L))
        assertTrue("a clock set back counts as due", WhenOpened.due(10_000L, 5_000L, 6 * 3_600_000L))
    }

    @Test fun theReviewNumberIsSentOnlyWhenItChanged() {
        assertTrue(OthersDue.shouldSend(null, 0))
        assertTrue(OthersDue.shouldSend(3, 4))
        assertFalse(OthersDue.shouldSend(4, 4))
    }

    @Test fun heavyWorkWaitsForTheChargerOrEnoughBattery() {
        assertTrue(BatteryGate.okToRun(charging = true, level = 5, powerSave = true))
        assertTrue(BatteryGate.okToRun(charging = false, level = 80, powerSave = false))
        assertFalse(BatteryGate.okToRun(charging = false, level = 30, powerSave = false))
        assertFalse(BatteryGate.okToRun(charging = false, level = 90, powerSave = true))
    }

    @Test fun backupsAreCopiedOutOnceAWeek() {
        val week = 7L * 24 * 60 * 60 * 1000
        assertTrue(AutoBackup.copyDueAt(0L, 1_000L))
        assertFalse(AutoBackup.copyDueAt(1_000L, 1_000L + week - 1))
        assertTrue(AutoBackup.copyDueAt(1_000L, 1_000L + week))
    }

    @Test fun aBackupSaysWhatWasTooBig() {
        assertNull(SharedBackup.skippedText(emptyList()))
        assertEquals("1 file was too big and was left out: big.pdf.", SharedBackup.skippedText(listOf("docs/big.pdf")))
        assertEquals(
            "4 files were too big and were left out: a.pdf, b.epub, c.pdf and 1 more.",
            SharedBackup.skippedText(listOf("docs/a.pdf", "docs/b.epub", "c.pdf", "d.pdf")),
        )
        assertTrue("books may be bigger", SharedBackup.maxFor("docs/a.epub") > SharedBackup.maxFor("library.json"))
    }

    @Test fun theUnreadableMessageNamesWhatAndSaysNothingChanged() {
        val t = ObsiStart.unreadableText("library.json")
        assertTrue(t.startsWith("Your library could not be read."))
        assertTrue(t.contains("Nothing was changed"))
        assertTrue(ObsiStart.unreadableText("weird.json").contains("weird.json"))
    }
}
