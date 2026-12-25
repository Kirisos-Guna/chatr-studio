package com.chatr.studio

import android.accessibilityservice.AccessibilityService
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.chatr.studio.update.AppUpdater
import com.chatr.studio.update.UpdateState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class UpdaterInstrumentedTest {

    private val ctx: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun newerReleaseDetectedFromLocalMockApi() = runBlocking {
        val updater = AppUpdater(ctx, apiLatestReleaseUrl = "http://10.0.2.2:8787/mock-good")
        val result = updater.checkForUpdate(manual = true)
        assertTrue("Expected Available, got $result", result is UpdateState.Available)
        val info = (result as UpdateState.Available).info
        assertEquals("99.0.0", info.latestVersion)
        assertTrue(info.sizeBytes > 1000L)
        assertTrue(info.checksumUrl != null)
    }

    @Test
    fun upToDateReturnedWhenServerVersionNotNewer() = runBlocking {
        val updater = AppUpdater(ctx, apiLatestReleaseUrl = "http://10.0.2.2:8787/mock-samever")
        val result = updater.checkForUpdate(manual = true)
        assertTrue("Expected UpToDate, got $result", result is UpdateState.UpToDate)
    }

    @Test
    fun corruptedChecksumIsRejectedAndFileDeleted() = runBlocking {
        val updater = AppUpdater(ctx, apiLatestReleaseUrl = "http://10.0.2.2:8787/mock-badsha")
        val state = updater.checkForUpdate(manual = true) as UpdateState.Available
        val path = updater.downloadAndVerify(state.info)
        assertNull("Corrupted checksum download must not return a file path", path)
        val err = updater.state.value
        assertTrue(err is UpdateState.Error)
        assertTrue((err as UpdateState.Error).message.contains("Checksum", ignoreCase = true))
        // Verify no leftover apk sitting in updates folder
        val dir = File(ctx.filesDir, "updates")
        val leftovers = dir.listFiles()?.filter { it.extension == "apk" } ?: emptyList()
        assertTrue("Corrupted APK file must be deleted", leftovers.isEmpty())
    }

    @Test
    fun realApkDownloadVerifiedAndSystemInstallerOpens() = runBlocking {
        val updater = AppUpdater(ctx, apiLatestReleaseUrl = "http://10.0.2.2:8787/mock-good")
        val state = updater.checkForUpdate(manual = true) as UpdateState.Available
        val path = updater.downloadAndVerify(state.info)
        assertNotNull("Valid APK download should succeed", path)
        assertTrue(updater.state.value is UpdateState.ReadyToInstall)
        assertTrue(File(path!!).length() == state.info.sizeBytes)

        // Grant unknown-sources install appop via shell for deterministic installer launch on emulator.
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        ui.executeShellCommand("appops set ${ctx.packageName} REQUEST_INSTALL_PACKAGES allow").close()
        Thread.sleep(500)

        val launched = updater.launchInstall(path)
        assertTrue("launchInstall should return true", launched)
        Thread.sleep(2000)

        // Verify Android package installer activity is actually open on screen.
        val proc = ui.executeShellCommand("dumpsys activity activities | grep -i packageinstaller")
        val text = java.io.FileInputStream(proc.fileDescriptor).bufferedReader().use { it.readText() }
        proc.close()
        assertTrue("Expected packageinstaller activity in dumpsys, got: ${text.take(300)}", text.contains("packageinstaller"))

        // Dismiss installer cleanly so emulator returns to app.
        ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        Thread.sleep(500)
    }
}
