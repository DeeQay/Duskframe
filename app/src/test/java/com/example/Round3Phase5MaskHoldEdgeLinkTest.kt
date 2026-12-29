package com.example

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.os.Looper
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.example.data.ExportFormat
import com.example.data.ProjectRepository
import com.example.data.SettingsRepository
import com.example.imaging.SyntheticPhotoGenerator
import com.example.model.Look
import com.example.ui.EditorScreenState
import com.example.ui.EditorTab
import com.example.ui.EditorViewModel
import com.example.ui.components.MaskOverlayAlphaKey
import com.example.ui.components.MaskOverlayBackgroundKey
import com.example.ui.screens.EditorScreen
import com.example.vision.MaskRefiner
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp")
class Round3Phase5MaskHoldEdgeLinkTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun setUp() = resetAppState()

    @After
    fun tearDown() = resetAppState()

    private fun resetAppState() {
        runBlocking {
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            SettingsRepository(ctx).apply {
                resetDefaultLookToNone()
                setAutoLookOnImport(true)
                setSmartCrop(false)
                setExportFormat(ExportFormat.JPEG_95)
                setHaptics(false)
            }
            ProjectRepository(ctx).apply {
                deleteAllProjects()
                loadUserPresets().forEach { deleteUserPreset(it.id) }
            }
        }
    }

    private fun createMaskedProject(): String {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = ProjectRepository(app)
        return runBlocking {
            val bmp = SyntheticPhotoGenerator.generateTestPhoto(400, 500)
            val proj = try {
                repo.createProjectFromBitmap(bmp, Look.NEUTRAL, "builtin_none")
            } finally {
                bmp.recycle()
            }
            val conf = FloatArray(100 * 125) { idx ->
                val x = idx % 100
                val y = idx / 100
                if (x in 25..75 && y in 25..95) 1f else 0f
            }
            val confBmp = MaskRefiner.confidenceToGrayscaleBitmap(conf, 100, 125)
            FileOutputStream(File(proj.folder, "mask_raw.png")).use {
                confBmp.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
            confBmp.recycle()
            repo.saveMeta(proj.id, proj.meta.copy(maskAttempted = true, hasMask = true))
            proj.id
        }
    }

    private fun waitForEditorReady(vm: EditorViewModel): EditorScreenState.Ready {
        composeRule.waitUntil(timeoutMillis = 10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            val cur = vm.screenState.value
            if (cur is EditorScreenState.Error) throw AssertionError(cur.message)
            cur is EditorScreenState.Ready
        }
        return vm.screenState.value as EditorScreenState.Ready
    }

    @Test
    fun `adjust tab image hold shows and releases mask overlay while 250ms compare hold outside frame works`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val projectId = createMaskedProject()
        val vm = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to projectId)))

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            EditorScreen(onBack = {}, viewModel = vm)
        }
        waitForEditorReady(vm)
        composeRule.mainClock.advanceTimeBy(500)
        composeRule.mainClock.advanceTimeByFrame()

        // On Crop tab, holding on image does NOT trigger mask overlay
        composeRule.onNodeWithTag("editor_preview_frame").performTouchInput {
            down(center)
        }
        composeRule.mainClock.advanceTimeBy(100)
        assertEquals(
            0f,
            composeRule.onNodeWithTag("editor_preview_frame").fetchSemanticsNode().config[MaskOverlayAlphaKey],
            1e-4f
        )
        composeRule.onNodeWithTag("editor_preview_frame").performTouchInput { up() }
        composeRule.mainClock.advanceTimeByFrame()

        // Switch to Adjust tab -> hold on image shows mask overlay; release hides it
        composeRule.onNodeWithTag("tab_adjust").performClick()
        composeRule.mainClock.advanceTimeByFrame()

        composeRule.onNodeWithTag("editor_preview_frame").performTouchInput {
            down(center)
        }
        composeRule.mainClock.advanceTimeBy(50)
        val heldNode = composeRule.onNodeWithTag("editor_preview_frame").fetchSemanticsNode()
        assertEquals(1f, heldNode.config[MaskOverlayAlphaKey], 1e-4f)
        assertFalse(heldNode.config[MaskOverlayBackgroundKey])

        composeRule.onNodeWithTag("editor_preview_frame").performTouchInput {
            up()
        }
        shadowOf(Looper.getMainLooper()).idle()
        composeRule.mainClock.advanceTimeBy(50)
        shadowOf(Looper.getMainLooper()).idle()
        val releasedNode = composeRule.onNodeWithTag("editor_preview_frame").fetchSemanticsNode()
        assertEquals(0f, releasedNode.config[MaskOverlayAlphaKey], 1e-4f)

        // Compare hold beside the image (>250ms) still shows Original badge and clears on release
        composeRule.onNodeWithTag("preview_background_compare").performTouchInput {
            down(Offset(4f, 4f))
        }
        composeRule.mainClock.advanceTimeBy(300)
        shadowOf(Looper.getMainLooper()).idle()
        composeRule.onNodeWithTag("preview_original_badge").assertIsDisplayed()
        composeRule.onNodeWithTag("preview_background_compare").performTouchInput {
            up()
        }
        shadowOf(Looper.getMainLooper()).idle()
        composeRule.mainClock.advanceTimeBy(50)
        shadowOf(Looper.getMainLooper()).idle()
        composeRule.onNodeWithTag("preview_original_badge").assertDoesNotExist()
    }

    @Test
    fun `edge settings link at bottom of Adjust opens Subject tab scrolled to edge section`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val projectId = createMaskedProject()
        val vm = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to projectId)))

        composeRule.setContent {
            EditorScreen(onBack = {}, viewModel = vm)
        }
        waitForEditorReady(vm)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("tab_adjust").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("btn_adjust_edge_settings")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        composeRule.waitUntil(timeoutMillis = 5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            (vm.screenState.value as EditorScreenState.Ready).activeTab == EditorTab.SUBJECT
        }
        composeRule.onNodeWithTag("subject_section_edge").assertIsDisplayed()
        composeRule.onNodeWithTag("slider_subject_edge_shift").assertIsDisplayed()
        composeRule.onNodeWithTag("slider_subject_edge").assertIsDisplayed()
        composeRule.onNodeWithTag("slider_subject_edge_cleanup").performScrollTo().assertIsDisplayed()
    }
}
