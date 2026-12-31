package app.obsi.core

import app.obsi.core.update.SelfUpdate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** When GitHub's hourly API limit is used up, the update is read from the public release pages. */
class UpdatePageTest {
    private val page = """
        <a href="/Virus7976/Obsitime/releases/download/v2.0.1/ObsiTime-v2.0.1-arm64-v8a.apk" rel="nofollow">
        <a href="/Virus7976/Obsitime/releases/download/v2.0.1/ObsiTime-v2.0.1-x86_64.apk" rel="nofollow">
        <a href="/Virus7976/Obsitime/releases/download/v2.0.1/mapping.txt" rel="nofollow">
        <a href="/Virus7976/Obsitime/archive/refs/tags/v2.0.1.zip" rel="nofollow">
    """.trimIndent()

    @Test fun theTagComesFromTheRedirect() {
        assertEquals("v2.0.1", SelfUpdate.tagFromUrl("https://github.com/Virus7976/Obsitime/releases/tag/v2.0.1"))
        assertNull(SelfUpdate.tagFromUrl("https://github.com/Virus7976/Obsitime/releases"))
    }

    @Test fun picksThePhonesApk() {
        val u = SelfUpdate.fromAssetsPage("Virus7976", "Obsitime", "v2.0.1", page, listOf("arm64-v8a"))!!
        assertEquals("2.0.1", u.version)
        assertEquals("ObsiTime-v2.0.1-arm64-v8a.apk", u.assetName)
        assertEquals("https://github.com/Virus7976/Obsitime/releases/download/v2.0.1/ObsiTime-v2.0.1-arm64-v8a.apk", u.url)
    }

    @Test fun aSingleUniversalApk() {
        val one = """<a href="/Virus7976/Obsitime/releases/download/v1.12.0/ObsiTime-v1.12.0.apk" rel="nofollow">"""
        assertEquals("ObsiTime-v1.12.0.apk", SelfUpdate.fromAssetsPage("Virus7976", "Obsitime", "v1.12.0", one, listOf("arm64-v8a"))!!.assetName)
    }

    @Test fun noApkIsNoUpdate() {
        assertNull(SelfUpdate.fromAssetsPage("a", "b", "v1", "<p>nothing</p>", listOf("arm64-v8a")))
    }
}
