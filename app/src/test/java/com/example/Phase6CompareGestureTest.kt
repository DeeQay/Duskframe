package com.example

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.example.data.ExportFormat
import com.example.data.ProjectRepository
import com.example.data.SettingsRepository
import com.example.imaging.SyntheticPhotoGenerator
import com.example.math.SizeInt
import com.example.model.AspectMode
import com.example.model.EditParams
import com.example.model.Geometry
import com.example.model.Look
import com.example.ui.EditorScreenState
import com.example.ui.EditorTab
import com.example.ui.EditorViewModel
import com.example.ui.PreviewTextures
import com.example.ui.components.PreviewCanvas
import com.example.ui.screens.EditorScreen
import com.example.ui.theme.VignetteWallTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp")
class Phase6CompareGestureTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun resetBefore() {
        resetAppState()
    }

    @After
    fun cleanup() {
        resetAppState()
    }

    private fun resetAppState() {
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val settingsRepo = SettingsRepository(context)
            settingsRepo.resetDefaultLookToNone()
            settingsRepo.setAutoLookOnImport(true)
            settingsRepo.setSmartCrop(false)
            settingsRepo.setExportFormat(ExportFormat.JPEG_95)
            settingsRepo.setHaptics(true)

            val repo = ProjectRepository(context)
            repo.deleteAllProjects()
            repo.loadUserPresets().forEach { repo.deleteUserPreset(it.id) }
        }
    }

    private fun createTestProject(): String {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = ProjectRepository(app)
        return runBlocking {
            val bmp = SyntheticPhotoGenerator.generateTestPhoto(400, 500)
            val proj = try {
                repo.createProjectFromBitmap(bmp, Look.CLASSIC_OVAL, "builtin_classic_oval")
            } finally {
                bmp.recycle()
            }
            repo.saveMeta(proj.id, proj.meta.copy(maskAttempted = true, hasMask = false))
            proj.id
        }
    }

    private fun waitForEditorReady(vm: EditorViewModel): EditorScreenState.Ready {
        composeRule.waitUntil(timeoutMillis = 10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            val cur = vm.screenState.value
            if (cur is EditorScreenState.Error) {
                throw AssertionError("Unexpected Editor Error: ${cur.message}")
            }
            cur is EditorScreenState.Ready
        }
        return vm.screenState.value as EditorScreenState.Ready
    }

    @Test
    fun `background long press 250ms shows original, release restores, 100ms tap and slop drag cancel, image drag keeps crop`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val projectId = createTestProject()
        val vm = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to projectId)))

        var capturedSlop = 24f
        composeRule.setContent {
            capturedSlop = LocalViewConfiguration.current.touchSlop
            EditorScreen(onBack = {}, viewModel = vm)
        }
        waitForEditorReady(vm)
        composeRule.waitForIdle()

        // Top-bar Compare button must not exist
        composeRule.onNodeWithTag("btn_compare").assertDoesNotExist()
        composeRule.onNodeWithTag("preview_original_badge").assertDoesNotExist()

        val bgBounds = composeRule.onNodeWithTag("preview_background_compare").fetchSemanticsNode().boundsInRoot
        val frameBounds = composeRule.onNodeWithTag("editor_preview_frame").fetchSemanticsNode().boundsInRoot

        assertTrue(
            "Expected empty background beside preview frame: bg=$bgBounds, frame=$frameBounds",
            frameBounds.left - bgBounds.left >= 4f && bgBounds.right - frameBounds.right >= 4f
        )

        val leftLocalPos = Offset(
            x = (frameBounds.left - bgBounds.left) * 0.5f,
            y = bgBounds.height * 0.5f
        )
        val rightLocalPos = Offset(
            x = (frameBounds.right - bgBounds.left) + (bgBounds.right - frameBounds.right) * 0.5f,
            y = bgBounds.height * 0.5f
        )

        // 1. 100 ms tap on background does NOT activate compare
        composeRule.onNodeWithTag("preview_background_compare").performTouchInput {
            down(leftLocalPos)
        }
        composeRule.mainClock.advanceTimeBy(100L)
        composeRule.onNodeWithTag("preview_background_compare").performTouchInput {
            up()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("preview_original_badge").assertDoesNotExist()

        // 2. Moving > touchSlop before 250 ms cancels compare
        composeRule.onNodeWithTag("preview_background_compare").performTouchInput {
            down(rightLocalPos)
        }
        composeRule.mainClock.advanceTimeBy(100L)
        composeRule.onNodeWithTag("preview_background_compare").performTouchInput {
            moveBy(Offset(0f, -(capturedSlop + 12f)))
        }
        composeRule.mainClock.advanceTimeBy(200L)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("preview_original_badge").assertDoesNotExist()
        composeRule.onNodeWithTag("preview_background_compare").performTouchInput {
            up()
        }
        composeRule.waitForIdle()

        // 3. 250 ms hold beside image (left) activates compare and shows "Original" badge
        composeRule.onNodeWithTag("preview_background_compare").performTouchInput {
            down(leftLocalPos)
        }
        composeRule.mainClock.advanceTimeBy(260L)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("preview_original_badge").assertIsDisplayed()

        // 4. Release restores edited view
        composeRule.onNodeWithTag("preview_background_compare").performTouchInput {
            up()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("preview_original_badge").assertDoesNotExist()

        // 5. Right side hold also activates compare and releases cleanly
        composeRule.onNodeWithTag("preview_background_compare").performTouchInput {
            down(rightLocalPos)
        }
        composeRule.mainClock.advanceTimeBy(260L)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("preview_original_badge").assertIsDisplayed()
        composeRule.onNodeWithTag("preview_background_compare").performTouchInput {
            up()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("preview_original_badge").assertDoesNotExist()

        // 6. Touching and holding/dragging inside editor_preview_frame keeps Crop gesture, never triggers compare
        vm.setZoomLive(1.8f)
        vm.commitGesture("zoom_setup", touchedGeometry = true)
        composeRule.waitForIdle()
        val panBefore = (vm.screenState.value as EditorScreenState.Ready).params.geometry.panX
        val frameCenter = Offset(frameBounds.width * 0.5f, frameBounds.height * 0.5f)
        composeRule.onNodeWithTag("editor_preview_frame").performTouchInput {
            down(frameCenter)
        }
        composeRule.mainClock.advanceTimeBy(260L)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("preview_original_badge").assertDoesNotExist()
        composeRule.onNodeWithTag("editor_preview_frame").performTouchInput {
            moveBy(Offset(-40f, 0f))
            up()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("preview_original_badge").assertDoesNotExist()
        val panAfter = (vm.screenState.value as EditorScreenState.Ready).params.geometry.panX
        assertTrue("Expected crop pan gesture on image to change panX ($panBefore -> $panAfter)", panAfter != panBefore)
    }

    @Test
    fun `background hold above and below square preview frame also toggles compare`() {
        val src = SyntheticPhotoGenerator.generateTestPhoto(200, 200)
        var compareState by mutableStateOf(false)
        val callbacks = mutableListOf<Boolean>()

        composeRule.setContent {
            VignetteWallTheme(forceDark = true) {
                Box(modifier = Modifier.size(width = 360.dp, height = 540.dp)) {
                    PreviewCanvas(
                        textures = PreviewTextures(sourceBitmap = src),
                        params = EditParams(geometry = Geometry(aspectMode = AspectMode.RATIO_1_1)),
                        sourceWidth = 200,
                        sourceHeight = 200,
                        screenSize = SizeInt(1080, 2400),
                        activeTab = EditorTab.ADJUST,
                        compareOriginal = compareState,
                        showMaskOverlay = false,
                        isAdjustingStraighten = false,
                        onCompareChange = {
                            compareState = it
                            callbacks.add(it)
                        }
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val bgBounds = composeRule.onNodeWithTag("preview_background_compare").fetchSemanticsNode().boundsInRoot
        val frameBounds = composeRule.onNodeWithTag("editor_preview_frame").fetchSemanticsNode().boundsInRoot

        assertTrue(
            "Expected empty background above and below square frame: bg=$bgBounds, frame=$frameBounds",
            frameBounds.top - bgBounds.top > 20f && bgBounds.bottom - frameBounds.bottom > 20f
        )

        val abovePos = Offset(bgBounds.width * 0.5f, (frameBounds.top - bgBounds.top) * 0.5f)
        val belowPos = Offset(bgBounds.width * 0.5f, (frameBounds.bottom - bgBounds.top) + (bgBounds.bottom - frameBounds.bottom) * 0.5f)
        val insideImageOnAdjust = Offset(frameBounds.width * 0.5f, frameBounds.height * 0.5f)

        // Holding ABOVE image -> compare activates and releases
        composeRule.onNodeWithTag("preview_background_compare").performTouchInput {
            down(abovePos)
        }
        composeRule.mainClock.advanceTimeBy(260L)
        composeRule.waitForIdle()
        assertTrue(compareState)
        composeRule.onNodeWithTag("preview_original_badge").assertIsDisplayed()
        composeRule.onNodeWithTag("preview_background_compare").performTouchInput { up() }
        composeRule.waitForIdle()
        assertFalse(compareState)
        assertEquals(listOf(true, false), callbacks)

        // Holding BELOW image -> compare activates and releases
        composeRule.onNodeWithTag("preview_background_compare").performTouchInput {
            down(belowPos)
        }
        composeRule.mainClock.advanceTimeBy(260L)
        composeRule.waitForIdle()
        assertTrue(compareState)
        composeRule.onNodeWithTag("preview_original_badge").assertIsDisplayed()
        composeRule.onNodeWithTag("preview_background_compare").performTouchInput { up() }
        composeRule.waitForIdle()
        assertFalse(compareState)

        // Holding INSIDE image even on Adjust tab must NOT trigger background compare
        composeRule.onNodeWithTag("editor_preview_frame").performTouchInput {
            down(insideImageOnAdjust)
        }
        composeRule.mainClock.advanceTimeBy(300L)
        composeRule.onNodeWithTag("editor_preview_frame").performTouchInput { up() }
        composeRule.waitForIdle()
        assertFalse(compareState)
        composeRule.onNodeWithTag("preview_original_badge").assertDoesNotExist()

        src.recycle()
    }
}
