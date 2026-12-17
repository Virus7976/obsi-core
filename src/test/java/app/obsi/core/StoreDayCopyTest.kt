package app.obsi.core

import app.obsi.core.data.StoreFiles
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files

class StoreDayCopyTest {
    @Test fun aDayOldCopySavesTheDataWhenTheFileAndTheLastCopyAreBothBad() {
        val dir = Files.createTempDirectory("store").toFile()
        val f = File(dir, "lib.json"); val bak = File(dir, "lib.json.bak")
        StoreFiles.write(f, bak, "one")
        StoreFiles.write(f, bak, "two")   // the day copy is made now, from "one"
        StoreFiles.write(f, bak, "three") // too soon: the day copy stays "one"
        assertEquals("one", StoreFiles.day(f).readText())
        f.writeText(""); bak.writeText("")
        assertEquals("one", StoreFiles.read(f, bak) { it })
        dir.deleteRecursively()
    }
}
