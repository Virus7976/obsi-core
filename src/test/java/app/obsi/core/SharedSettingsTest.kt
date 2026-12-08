package app.obsi.core

import app.obsi.core.data.AppSettings
import app.obsi.core.share.SharedSettings
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedSettingsTest {
    private val mine = AppSettings(readerFontSize = 18f, homeTabs = listOf("library", "books"), vaultFolders = mapOf("V" to "content://mine"), syncSkip = listOf("Bible"))
    private val theirs = AppSettings(readerFontSize = 24f, appearance = "oled", homeTabs = listOf("library", "feed"), vaultFolders = mapOf("V" to "content://theirs"), syncSettings = false)

    @Test fun sharedSettingsComeOverAndOwnOnesStay() {
        val out = SharedSettings.merge(mine, SharedSettings.shared(theirs), 77L)
        assertEquals(24f, out.readerFontSize)
        assertEquals("oled", out.appearance)
        assertEquals(listOf("library", "books"), out.homeTabs)
        assertEquals(mapOf("V" to "content://mine"), out.vaultFolders)
        // The sync choices are each app's own.
        assertTrue(out.syncSettings)
        assertEquals(listOf("Bible"), out.syncSkip)
        assertEquals(77L, out.settingsAt)
    }

    @Test fun aSettingFromANewerAppIsLeftOut() {
        val extra = JsonObject(SharedSettings.shared(theirs) + ("notASettingYet" to JsonPrimitive(3)))
        assertEquals(24f, SharedSettings.merge(mine, extra, 1L).readerFontSize)
    }

    @Test fun onlySharedChangesCount() {
        assertFalse(SharedSettings.differ(mine, mine.copy(homeTabs = listOf("library"), settingsAt = 5L, syncSkip = emptyList())))
        assertTrue(SharedSettings.differ(mine, mine.copy(readerFontSize = 20f)))
    }

    @Test fun leftOutAppsAndOffAreNotSharedWith() {
        assertFalse(SharedSettings.sharesWith(mine, ObsiApp.Bible))
        assertTrue(SharedSettings.sharesWith(mine, ObsiApp.Tube))
        assertFalse(SharedSettings.sharesWith(theirs, ObsiApp.Tube))
    }
}
