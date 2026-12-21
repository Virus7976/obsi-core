package app.obsi.core

import app.obsi.core.update.ObsiAppUpdate
import app.obsi.core.update.SelfUpdate
import app.obsi.core.update.UpdateAllPlan
import app.obsi.core.update.UpdateInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Update all Obsi apps": which apps are behind, in what order, and what the Updates screen says. */
class UpdateAllPlanTest {
    private fun info(v: String) = UpdateInfo(v, "", "https://example.invalid/$v.apk", 1L, "$v.apk", false)
    private fun row(app: ObsiApp, installed: String, newest: String? = null) =
        ObsiAppUpdate(app, installed, newest, newest?.let(::info))

    @Test fun behindOnlyWhenTheNewestIsHigher() {
        assertTrue(UpdateAllPlan.isBehind(row(ObsiApp.Read, "0.89.0", "0.90.0")))
        assertFalse("same version", UpdateAllPlan.isBehind(row(ObsiApp.Read, "0.90.0", "0.90.0")))
        assertFalse("phone has a newer test build", UpdateAllPlan.isBehind(row(ObsiApp.Read, "0.91.0", "0.90.0")))
        assertFalse("not checked yet", UpdateAllPlan.isBehind(row(ObsiApp.Read, "0.89.0")))
    }

    @Test fun versionsCompareAsNumbersNotText() {
        assertTrue(SelfUpdate.newer("0.100.0", "0.99.0"))
        assertTrue(SelfUpdate.newer("v2.10.0", "2.9.5"))
        assertFalse(SelfUpdate.newer("1.0", "1.0.0"))
    }

    @Test fun aNewestWithNoApkForThisPhoneIsNotOffered() {
        val noApk = ObsiAppUpdate(ObsiApp.Learn, "0.57.0", "0.58.0", info = null)
        assertFalse(UpdateAllPlan.isBehind(noApk))
    }

    @Test fun theOthersGoFirstAndThisAppGoesLast() {
        val rows = listOf(
            row(ObsiApp.Tube, "2.98.0", "2.99.0"),
            row(ObsiApp.Time, "0.5.0", "0.6.0"),
            row(ObsiApp.Read, "0.89.0", "0.90.0"),
            row(ObsiApp.Learn, "0.57.0", "0.57.0"),
        )
        val order = UpdateAllPlan.order(rows, self = ObsiApp.Read).map { it.app }
        assertEquals(listOf(ObsiApp.Tube, ObsiApp.Time, ObsiApp.Read), order)
    }

    @Test fun upToDateAppsAreLeftOutOfTheQueue() {
        val rows = listOf(row(ObsiApp.Tube, "2.99.0", "2.99.0"), row(ObsiApp.Read, "0.90.0", "0.90.0"))
        assertTrue(UpdateAllPlan.order(rows, ObsiApp.Tube).isEmpty())
    }

    @Test fun summaryCountsTheOtherAppsOnly() {
        val rows = listOf(
            row(ObsiApp.Tube, "2.98.0", "2.99.0"),
            row(ObsiApp.Read, "0.89.0", "0.90.0"),
            row(ObsiApp.Learn, "0.56.0", "0.57.0"),
        )
        assertEquals("2 Obsi apps have updates", UpdateAllPlan.summary(rows, ObsiApp.Tube))
        assertEquals("1 Obsi app has an update", UpdateAllPlan.summary(rows.take(2), ObsiApp.Tube))
        assertNull("only this app is behind", UpdateAllPlan.summary(rows.take(1), ObsiApp.Tube))
    }

    @Test fun labelShowsTheStepOrJustTheVersion() {
        assertEquals("ObsiRead 0.89.0 → 0.90.0", UpdateAllPlan.label(row(ObsiApp.Read, "0.89.0", "0.90.0")))
        assertEquals("ObsiRead 0.90.0", UpdateAllPlan.label(row(ObsiApp.Read, "0.90.0", "0.90.0")))
        assertEquals("ObsiRead 0.90.0", UpdateAllPlan.label(row(ObsiApp.Read, "0.90.0")))
    }

    @Test fun appsNotOnThePhoneAreNotListed() {
        val onPhone = mapOf(ObsiApp.Tube to "2.98.0", ObsiApp.Time to "0.6.0")
        val rows = UpdateAllPlan.rows(listOf(ObsiApp.Tube, ObsiApp.Read, ObsiApp.Learn, ObsiApp.Time)) { onPhone[it] }
        assertEquals(listOf(ObsiApp.Tube, ObsiApp.Time), rows.map { it.app })
        assertEquals("2.98.0", rows.first().installed)
    }

    @Test fun listShowsOnlyWhenAnotherObsiAppIsInstalled() {
        assertFalse(UpdateAllPlan.worthShowing(listOf(row(ObsiApp.Read, "0.90.0")), ObsiApp.Read))
        assertTrue(UpdateAllPlan.worthShowing(listOf(row(ObsiApp.Read, "0.90.0"), row(ObsiApp.Time, "0.6.0")), ObsiApp.Read))
    }

    @Test fun eachAppIsReadFromItsOwnRepoAfterAnyMirror() {
        assertEquals(listOf("https://api.github.com/repos/Virus7976/obsiread/releases/latest"), SelfUpdate.sources("", ObsiApp.Read.repo))
        assertEquals(listOf("https://m.example/x.json", "https://api.github.com/repos/o/r/releases/latest"), SelfUpdate.sources("https://m.example/x.json", "o/r"))
        assertTrue(SelfUpdate.sources("", "").isEmpty())
    }

    @Test fun upFrontApprovalOnlyWhenTheUpdateCannotBeSilent() {
        assertTrue("Android 14, installed from the browser: ask once", SelfUpdate.needsPreapproval(34, ownInstaller = false))
        assertFalse("Android 14, this app installed itself: no dialog", SelfUpdate.needsPreapproval(34, ownInstaller = true))
        assertFalse("Android 13 has no up-front approval", SelfUpdate.needsPreapproval(33, ownInstaller = false))
    }

    @Test fun anOldCheckRunsAgain() {
        assertTrue(UpdateAllPlan.due(lastCheck = 0L, now = UpdateAllPlan.RECHECK_MS + 1))
        assertFalse(UpdateAllPlan.due(lastCheck = 1_000L, now = 1_000L + 60_000L))
    }

    @Test fun installFailuresInWords() {
        val t = UpdateAllPlan.failText(android.content.pm.PackageInstaller.STATUS_FAILURE_CONFLICT, "ObsiTime")
        org.junit.Assert.assertEquals("This ObsiTime was installed from somewhere else. Uninstall it, then install it from GitHub once.", t)
        org.junit.Assert.assertFalse(UpdateAllPlan.failText(-99, "ObsiTime").contains("INSTALL_"))
    }
}
