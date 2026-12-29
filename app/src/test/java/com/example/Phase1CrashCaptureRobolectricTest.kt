package com.example

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.diagnostics.CrashReporter
import com.example.model.AdjustParams
import com.example.model.EditParams
import com.example.model.Look
import com.example.model.ToneAdjust
import com.example.ui.SettingsViewModel
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.VignetteWallTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase1CrashCaptureRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: Application

    @Before
    fun setup() {
        app = ApplicationProvider.getApplicationContext()
        CrashReporter.clearLastCrash(app)
        CrashReporter.setCurrentEditParams(null, null)
    }

    @After
    fun teardown() {
        CrashReporter.clearLastCrash(app)
        CrashReporter.setCurrentEditParams(null, null)
    }

    @Test
    fun `uncaught exception writes crash file with stack trace, metadata, and EditParams JSON and chains previous handler`() {
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        var chainedThread: Thread? = null
        var chainedThrowable: Throwable? = null
        val sentinelPrevious = Thread.UncaughtExceptionHandler { t, e ->
            chainedThread = t
            chainedThrowable = e
        }
        try {
            Thread.setDefaultUncaughtExceptionHandler(sentinelPrevious)
            CrashReporter.install(app)

            val editParams = EditParams(
                look = Look(adjust = AdjustParams(image = ToneAdjust(brightness = 42, contrast = -17)))
            )
            CrashReporter.setCurrentEditParams("proj_crash_123", editParams)

            val handler = Thread.getDefaultUncaughtExceptionHandler()
            assertNotNull(handler)
            val boom = IllegalStateException("Simulated blur boom")
            val workerThread = Thread("VW-CrashTestWorker")
            handler!!.uncaughtException(workerThread, boom)

            val crashFile = CrashReporter.crashFile(app)
            assertTrue("Expected crash file at ${crashFile.absolutePath}", crashFile.exists())
            val text = crashFile.readText()

            assertTrue(text.contains("Time:"))
            assertTrue(text.contains("Exception: java.lang.IllegalStateException: Simulated blur boom"))
            assertTrue(text.contains("Thread: VW-CrashTestWorker"))
            assertTrue(text.contains("App version:"))
            assertTrue(text.contains("Device:"))
            assertTrue(text.contains("Project: proj_crash_123"))
            assertTrue(text.contains("EditParams:"))
            assertTrue(text.contains("\"brightness\":42"))
            assertTrue(text.contains("\"contrast\":-17"))
            assertTrue(text.contains("java.lang.IllegalStateException: Simulated blur boom"))

            assertEquals(workerThread, chainedThread)
            assertEquals(boom, chainedThrowable)
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(previousHandler)
        }
    }

    @Test
    fun `diagnostics shows last crash card when present, copies, clears, hides when absent, and shows debug test crash`() {
        val crashFile = CrashReporter.crashFile(app)
        assertFalse(crashFile.exists())

        val vmNoCrash = SettingsViewModel(app)
        composeRule.setContent {
            VignetteWallTheme {
                SettingsScreen(onBack = {}, onOpenProject = {}, viewModel = vmNoCrash)
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("last_crash_card").assertDoesNotExist()
        composeRule.onNodeWithTag("btn_test_crash").performScrollTo().assertIsDisplayed()

        // Simulate a saved crash log and refresh ViewModel as on restart
        CrashReporter.writeCrashReport(
            context = app,
            thread = Thread.currentThread(),
            throwable = RuntimeException("Restart check crash")
        )
        assertTrue(crashFile.exists())
        vmNoCrash.refreshLastCrash()
        composeRule.waitUntil(2_000L) {
            shadowOf(Looper.getMainLooper()).idle()
            vmNoCrash.lastCrash.value != null
        }
        shadowOf(Looper.getMainLooper()).idle()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("last_crash_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Last crash").assertIsDisplayed()

        // Copy crash log copies full report to clipboard
        composeRule.onNodeWithTag("btn_copy_crash_log").performScrollTo().performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val clipboard = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val copied = clipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
        assertTrue(copied.contains("RuntimeException: Restart check crash"))
        assertTrue(copied.contains("--- Stack trace ---"))

        // Dismiss copy snackbar cleanly on compact viewport, then Clear removes file and hides card
        composeRule.mainClock.advanceTimeBy(5000L)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("btn_clear_crash_log").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.waitUntil(2_000L) {
            shadowOf(Looper.getMainLooper()).idle()
            !crashFile.exists()
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Expected lastCrash in ViewModel to be cleared after click", null, vmNoCrash.lastCrash.value)
        assertFalse(crashFile.exists())
        composeRule.onNodeWithTag("last_crash_card").assertDoesNotExist()
    }
}
