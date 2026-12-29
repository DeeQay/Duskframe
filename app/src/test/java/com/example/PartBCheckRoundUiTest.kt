package com.example

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Looper
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.example.data.ProjectRepository
import com.example.imaging.SyntheticPhotoGenerator
import com.example.math.GeometryMath
import com.example.model.AdjustParams
import com.example.model.AdjustTarget
import com.example.model.AspectMode
import com.example.model.BuiltInPresets
import com.example.model.EditParams
import com.example.model.Geometry
import com.example.model.Look
import com.example.model.ToneAdjust
import com.example.ui.EditorScreenState
import com.example.ui.EditorTab
import com.example.ui.EditorViewModel
import com.example.ui.screens.EditorScreen
import com.example.ui.theme.VignetteWallTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-xxhdpi")
class PartBCheckRoundUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun createProjectWithMask(
        repo: ProjectRepository,
        width: Int = 240,
        height: Int = 320,
        params: EditParams = EditParams(look = Look.NEUTRAL)
    ) = runBlocking {
        val bmp = SyntheticPhotoGenerator.generateTestPhoto(width, height)
        val mask = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.WHITE)
        }
        val proj = try {
            repo.createProjectFromBitmap(bmp, params.look, BuiltInPresets.NONE.id)
        } finally {
            bmp.recycle()
        }
        try {
            repo.saveMaskBitmap(proj.id, mask)
            java.io.FileOutputStream(java.io.File(proj.folder, "mask_raw.png")).use { out ->
                mask.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        } finally {
            mask.recycle()
        }
        repo.saveParams(proj.id, params)
        repo.saveMeta(proj.id, proj.meta.copy(maskAttempted = true, hasMask = true))
        proj
    }

    private fun waitForReady(vm: EditorViewModel, expectedProjectId: String? = null): EditorScreenState.Ready {
        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            val s = vm.screenState.value
            if (s is EditorScreenState.Ready && (expectedProjectId == null || s.projectId == expectedProjectId)) {
                return s
            }
            Thread.sleep(15L)
        }
        shadowOf(Looper.getMainLooper()).idle()
        val finalState = vm.screenState.value
        assertTrue("Expected EditorScreenState.Ready, got $finalState", finalState is EditorScreenState.Ready)
        return finalState as EditorScreenState.Ready
    }

    private fun currentReady(vm: EditorViewModel): EditorScreenState.Ready =
        vm.screenState.value as EditorScreenState.Ready

    private fun formatSigned(v: Int): String = if (v > 0) "+$v" else "$v"

    private fun assertIntSliderValue(sliderTag: String, expected: Int, signed: Boolean = true) {
        val expectedText = if (signed) formatSigned(expected) else "$expected"
        composeRule.onNodeWithTag("${sliderTag}_value")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(hasAnyDescendant(hasText(expectedText)))
    }

    private fun assertPreviewFrameMatchesGeometry(ready: EditorScreenState.Ready) {
        val g = ready.params.geometry
        val out = GeometryMath.outputSizeForAspect(
            g.aspectMode,
            ready.screenSize.width,
            ready.screenSize.height,
            ready.sourceWidth,
            ready.sourceHeight,
            g.rotation90,
            g.isLandscape
        )
        val expectedAspect = out.width.toFloat() / out.height.toFloat().coerceAtLeast(1f)
        val bounds = composeRule.onNodeWithTag("editor_preview_frame").fetchSemanticsNode().boundsInRoot
        val actualAspect = bounds.width / bounds.height.coerceAtLeast(1f)
        assertTrue(
            "Preview frame aspect mismatch: expected=$expectedAspect ($out), actual=$actualAspect ($bounds), geom=$g",
            abs(expectedAspect - actualAspect) <= 0.08f
        )
    }

    private fun dragSliderByFraction(sliderTag: String, startFrac: Float, endFrac: Float) {
        composeRule.onNodeWithTag(sliderTag)
            .performScrollTo()
            .performTouchInput {
                val startX = width * startFrac
                val endX = width * endFrac
                down(Offset(startX, centerY))
                val steps = 10
                for (i in 1..steps) {
                    val t = i.toFloat() / steps
                    moveTo(Offset(startX + (endX - startX) * t, centerY))
                }
                up()
            }
        composeRule.waitForIdle()
    }

    @Test
    fun adjustTargets_dragImageSubjectBackground_preservesOldValues_andIndicatorsAppearDisappearAndSwitch() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = ProjectRepository(app)
        val proj = createProjectWithMask(repo)
        val vm = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to proj.id)))

        try {
            composeRule.setContent { VignetteWallTheme { EditorScreen(onBack = {}, viewModel = vm) } }
            val ready = waitForReady(vm, proj.id)
            assertTrue("Expected subject mask loaded", ready.hasSubjectMask)
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("tab_adjust").performClick()
            composeRule.waitForIdle()

            // 1. Drag Brightness on Image (positive)
            dragSliderByFraction("slider_adj_brightness", 0.5f, 0.78f)
            val imageVal = currentReady(vm).params.look.adjust.image.brightness
            assertTrue("Expected positive Image brightness after right drag, got $imageVal", imageVal > 10)
            assertEquals(0, currentReady(vm).params.look.adjust.subject.brightness)
            assertEquals(0, currentReady(vm).params.look.adjust.background.brightness)
            assertIntSliderValue("slider_adj_brightness", imageVal)

            // 2. Switch to Subject: shows 0, Image indicator appears
            composeRule.onNodeWithTag("adjust_target_subject").performClick()
            composeRule.waitForIdle()
            assertEquals(AdjustTarget.SUBJECT, currentReady(vm).activeAdjustTarget)
            assertIntSliderValue("slider_adj_brightness", 0)
            composeRule.onNodeWithTag("adj_indicator_brightness_image").assertIsDisplayed()
            composeRule.onNodeWithTag("adj_indicator_brightness_subject").assertDoesNotExist()
            composeRule.onNodeWithTag("adj_indicator_brightness_background").assertDoesNotExist()

            // Drag Brightness on Subject (negative)
            dragSliderByFraction("slider_adj_brightness", 0.5f, 0.25f)
            val subjectVal = currentReady(vm).params.look.adjust.subject.brightness
            assertTrue("Expected negative Subject brightness after left drag, got $subjectVal", subjectVal < -10)
            assertEquals(imageVal, currentReady(vm).params.look.adjust.image.brightness)
            assertEquals(0, currentReady(vm).params.look.adjust.background.brightness)
            assertIntSliderValue("slider_adj_brightness", subjectVal)

            // 3. Switch to Background: shows 0, Image and Subject indicators appear
            composeRule.onNodeWithTag("adjust_target_background").performClick()
            composeRule.waitForIdle()
            assertEquals(AdjustTarget.BACKGROUND, currentReady(vm).activeAdjustTarget)
            assertIntSliderValue("slider_adj_brightness", 0)
            composeRule.onNodeWithTag("adj_indicator_brightness_image").assertIsDisplayed()
            composeRule.onNodeWithTag("adj_indicator_brightness_subject").assertIsDisplayed()
            composeRule.onNodeWithTag("adj_indicator_brightness_background").assertDoesNotExist()

            // Drag Brightness on Background (different positive)
            dragSliderByFraction("slider_adj_brightness", 0.5f, 0.68f)
            val bgVal = currentReady(vm).params.look.adjust.background.brightness
            assertTrue("Expected positive Background brightness after drag, got $bgVal", bgVal > 10)
            assertEquals(imageVal, currentReady(vm).params.look.adjust.image.brightness)
            assertEquals(subjectVal, currentReady(vm).params.look.adjust.subject.brightness)
            assertIntSliderValue("slider_adj_brightness", bgVal)

            // 4. Tap Image indicator -> switches back to Image, shows saved Image value, Image indicator disappears
            composeRule.onNodeWithTag("adj_indicator_brightness_image").performClick()
            composeRule.waitForIdle()
            assertEquals(AdjustTarget.IMAGE, currentReady(vm).activeAdjustTarget)
            assertIntSliderValue("slider_adj_brightness", imageVal)
            composeRule.onNodeWithTag("adj_indicator_brightness_image").assertDoesNotExist()
            composeRule.onNodeWithTag("adj_indicator_brightness_subject").assertIsDisplayed()
            composeRule.onNodeWithTag("adj_indicator_brightness_background").assertIsDisplayed()

            // 5. Reset Image target -> indicator for Image disappears when viewed from Subject
            composeRule.onNodeWithTag("btn_reset_adjust_target").performScrollTo().performClick()
            composeRule.waitForIdle()
            assertEquals(0, currentReady(vm).params.look.adjust.image.brightness)
            composeRule.onNodeWithTag("adj_indicator_brightness_subject").performScrollTo().performClick()
            composeRule.waitForIdle()
            assertEquals(AdjustTarget.SUBJECT, currentReady(vm).activeAdjustTarget)
            assertIntSliderValue("slider_adj_brightness", subjectVal)
            composeRule.onNodeWithTag("adj_indicator_brightness_image").assertDoesNotExist()
            composeRule.onNodeWithTag("adj_indicator_brightness_background").assertIsDisplayed()
        } finally {
            runBlocking { repo.deleteProject(proj.id) }
        }
    }

    @Test
    fun sliderAccessibilityActions_repeatedUseAndDrag_alwaysOperateFromCurrentValue() {
        // Note: StudioIntSlider exposes only "Reset to default" and "Enter value" custom actions;
        // it does not expose an accessibility increase/increment action.
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = ProjectRepository(app)
        val proj = createProjectWithMask(repo)
        val vm = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to proj.id)))

        try {
            composeRule.setContent { VignetteWallTheme { EditorScreen(onBack = {}, viewModel = vm) } }
            waitForReady(vm, proj.id)
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("tab_adjust").performClick()
            composeRule.waitForIdle()

            // Invoke "Reset to default" 3 times from non-zero dragged values
            repeat(3) { i ->
                dragSliderByFraction("slider_adj_brightness", 0.5f, 0.65f + i * 0.08f)
                assertTrue(currentReady(vm).params.look.adjust.image.brightness > 10)
                val actions = composeRule.onNodeWithTag("slider_adj_brightness_value")
                    .fetchSemanticsNode().config[SemanticsActions.CustomActions]
                val reset = actions.first { it.label == "Reset to default" }
                assertTrue(reset.action())
                composeRule.waitForIdle()
                assertEquals(0, currentReady(vm).params.look.adjust.image.brightness)
                assertIntSliderValue("slider_adj_brightness", 0)
            }

            // Drag to a new value, then open "Enter value" accessibility action and verify it starts from current value
            dragSliderByFraction("slider_adj_brightness", 0.5f, 0.75f)
            val draggedVal = currentReady(vm).params.look.adjust.image.brightness
            assertTrue("Expected positive dragged value, got $draggedVal", draggedVal > 15)

            val enterActions = composeRule.onNodeWithTag("slider_adj_brightness_value")
                .fetchSemanticsNode().config[SemanticsActions.CustomActions]
            assertTrue(enterActions.first { it.label == "Enter value" }.action())
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("numeric_dialog_input").assert(hasText(draggedVal.toString()))
            composeRule.onNodeWithTag("numeric_dialog_confirm").performClick()
            composeRule.waitForIdle()
            assertEquals(draggedVal, currentReady(vm).params.look.adjust.image.brightness)
            assertIntSliderValue("slider_adj_brightness", draggedVal)

            // Invoke "Reset to default" again after drag + dialog confirm
            val resetAgainActions = composeRule.onNodeWithTag("slider_adj_brightness_value")
                .fetchSemanticsNode().config[SemanticsActions.CustomActions]
            assertTrue(resetAgainActions.first { it.label == "Reset to default" }.action())
            composeRule.waitForIdle()
            assertEquals(0, currentReady(vm).params.look.adjust.image.brightness)
            assertIntSliderValue("slider_adj_brightness", 0)
        } finally {
            runBlocking { repo.deleteProject(proj.id) }
        }
    }

    @Test
    fun editorActions_updatePreviewParamsFrameSizeAndSlidersAcrossAllControlsAndSecondProject() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = ProjectRepository(app)
        val proj1 = createProjectWithMask(repo, width = 240, height = 320)
        val proj2Params = EditParams(
            geometry = Geometry(aspectMode = AspectMode.RATIO_1_1, flipH = true, zoom = 1.25f),
            look = Look.NEUTRAL.copy(
                adjust = AdjustParams(image = ToneAdjust(brightness = 33))
            )
        )
        val proj2 = createProjectWithMask(repo, width = 300, height = 300, params = proj2Params)
        val vm1 = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to proj1.id)))
        val activeVmState = mutableStateOf(vm1)

        try {
            composeRule.setContent {
                VignetteWallTheme { EditorScreen(onBack = {}, viewModel = activeVmState.value) }
            }
            waitForReady(vm1, proj1.id)
            composeRule.waitForIdle()
            assertPreviewFrameMatchesGeometry(currentReady(vm1))

            // 1. Adjust Brightness on Image -> Undo -> Redo
            composeRule.onNodeWithTag("tab_adjust").performClick()
            composeRule.waitForIdle()
            dragSliderByFraction("slider_adj_brightness", 0.5f, 0.78f)
            val imgBright = currentReady(vm1).params.look.adjust.image.brightness
            assertTrue(imgBright > 10)
            assertIntSliderValue("slider_adj_brightness", imgBright)
            assertPreviewFrameMatchesGeometry(currentReady(vm1))

            composeRule.onNodeWithTag("btn_undo").performClick()
            composeRule.waitForIdle()
            assertEquals(0, currentReady(vm1).params.look.adjust.image.brightness)
            assertIntSliderValue("slider_adj_brightness", 0)
            assertPreviewFrameMatchesGeometry(currentReady(vm1))

            composeRule.onNodeWithTag("btn_redo").performClick()
            composeRule.waitForIdle()
            assertEquals(imgBright, currentReady(vm1).params.look.adjust.image.brightness)
            assertIntSliderValue("slider_adj_brightness", imgBright)
            assertPreviewFrameMatchesGeometry(currentReady(vm1))

            // 2. Subject Brightness -> Reset Subject
            composeRule.onNodeWithTag("adjust_target_subject").performClick()
            composeRule.waitForIdle()
            dragSliderByFraction("slider_adj_brightness", 0.5f, 0.30f)
            assertTrue(currentReady(vm1).params.look.adjust.subject.brightness < -10)
            composeRule.onNodeWithTag("btn_reset_adjust_target").performScrollTo().performClick()
            composeRule.waitForIdle()
            assertEquals(0, currentReady(vm1).params.look.adjust.subject.brightness)
            assertIntSliderValue("slider_adj_brightness", 0)
            assertPreviewFrameMatchesGeometry(currentReady(vm1))

            // 3. Preset tap -> Intensity change -> My edit
            composeRule.onNodeWithTag("tab_presets").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("presets_lazy_row")
                .performScrollToNode(androidx.compose.ui.test.hasTestTag("preset_card_${BuiltInPresets.CLASSIC_OVAL.id}"))
            composeRule.onNodeWithTag("preset_card_${BuiltInPresets.CLASSIC_OVAL.id}").performClick()
            composeRule.waitForIdle()
            assertEquals(BuiltInPresets.CLASSIC_OVAL.id, currentReady(vm1).activePresetId)
            assertEquals(BuiltInPresets.CLASSIC_OVAL.look, currentReady(vm1).params.look)
            assertIntSliderValue("slider_preset_intensity", 100, signed = false)
            assertPreviewFrameMatchesGeometry(currentReady(vm1))

            dragSliderByFraction("slider_preset_intensity", 0.90f, 0.40f)
            val intensity = currentReady(vm1).params.presetIntensity
            assertTrue("Expected intensity < 100 after drag, got $intensity", intensity in 10..90)
            assertIntSliderValue("slider_preset_intensity", intensity, signed = false)
            assertPreviewFrameMatchesGeometry(currentReady(vm1))

            composeRule.onNodeWithTag("presets_lazy_row")
                .performScrollToNode(androidx.compose.ui.test.hasTestTag("preset_card_my_edit"))
            composeRule.onNodeWithTag("preset_card_my_edit").performClick()
            composeRule.waitForIdle()
            assertEquals(imgBright, currentReady(vm1).params.look.adjust.image.brightness)
            assertPreviewFrameMatchesGeometry(currentReady(vm1))

            // 4. Crop tab: pan & zoom gesture, zoom slider, straighten, rotate 90, flip, aspect change
            composeRule.onNodeWithTag("tab_crop").performClick()
            composeRule.waitForIdle()
            val zoomBeforeSlider = currentReady(vm1).params.geometry.zoom
            dragSliderByFraction("slider_zoom", 0.0f, 0.35f)
            val zoomAfterSlider = currentReady(vm1).params.geometry.zoom
            assertTrue("Expected zoom to increase: before=$zoomBeforeSlider after=$zoomAfterSlider", zoomAfterSlider > zoomBeforeSlider)
            assertPreviewFrameMatchesGeometry(currentReady(vm1))

            val panBefore = currentReady(vm1).params.geometry.panX to currentReady(vm1).params.geometry.panY
            composeRule.onNodeWithTag("editor_preview_frame").performTouchInput {
                down(center)
                moveBy(Offset(60f, 40f))
                up()
            }
            composeRule.waitForIdle()
            val panAfter = currentReady(vm1).params.geometry.panX to currentReady(vm1).params.geometry.panY
            assertNotEquals("Expected preview pan gesture to move crop pan", panBefore, panAfter)
            assertPreviewFrameMatchesGeometry(currentReady(vm1))

            dragSliderByFraction("slider_straighten", 0.5f, 0.72f)
            assertTrue("Expected non-zero straighten", abs(currentReady(vm1).params.geometry.straighten) > 0.5f)
            assertPreviewFrameMatchesGeometry(currentReady(vm1))

            val rotBefore = currentReady(vm1).params.geometry.rotation90
            composeRule.onNodeWithTag("btn_rotate_90").performScrollTo().performClick()
            composeRule.waitForIdle()
            assertEquals((rotBefore + 90) % 360, currentReady(vm1).params.geometry.rotation90)
            assertPreviewFrameMatchesGeometry(currentReady(vm1))

            val flipBefore = currentReady(vm1).params.geometry.flipH
            composeRule.onNodeWithTag("btn_flip_h").performScrollTo().performClick()
            composeRule.waitForIdle()
            assertEquals(!flipBefore, currentReady(vm1).params.geometry.flipH)
            assertPreviewFrameMatchesGeometry(currentReady(vm1))

            composeRule.onNodeWithTag("aspect_chip_ratio_1_1").performScrollTo().performClick()
            composeRule.waitForIdle()
            assertEquals(AspectMode.RATIO_1_1, currentReady(vm1).params.geometry.aspectMode)
            assertPreviewFrameMatchesGeometry(currentReady(vm1))

            // 5. Reset all via overflow menu
            composeRule.onNodeWithTag("btn_editor_overflow").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText(app.getString(R.string.reset_all)).performClick()
            composeRule.waitForIdle()
            assertEquals(0, currentReady(vm1).params.look.adjust.image.brightness)
            assertEquals(0, currentReady(vm1).params.geometry.rotation90)
            assertFalse(currentReady(vm1).params.geometry.flipH)
            assertPreviewFrameMatchesGeometry(currentReady(vm1))
            composeRule.onNodeWithTag("tab_adjust").performClick()
            composeRule.waitForIdle()
            assertIntSliderValue("slider_adj_brightness", 0)

            // 6. Open a second project in the same EditorScreen host
            val vm2 = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to proj2.id)))
            activeVmState.value = vm2
            composeRule.waitForIdle()
            val ready2 = waitForReady(vm2, proj2.id)
            composeRule.waitForIdle()
            assertEquals(proj2.id, ready2.projectId)
            assertEquals(AspectMode.RATIO_1_1, ready2.params.geometry.aspectMode)
            assertTrue(ready2.params.geometry.flipH)
            assertEquals(33, ready2.params.look.adjust.image.brightness)
            assertPreviewFrameMatchesGeometry(ready2)
            composeRule.onNodeWithTag("tab_adjust").performClick()
            composeRule.waitForIdle()
            assertIntSliderValue("slider_adj_brightness", 33)
        } finally {
            runBlocking {
                repo.deleteProject(proj1.id)
                repo.deleteProject(proj2.id)
            }
        }
    }

    @Test
    fun previewGestures_afterSliderChange_useCurrentValues() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = ProjectRepository(app)
        val proj = createProjectWithMask(repo)
        val vm = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to proj.id)))

        try {
            composeRule.setContent { VignetteWallTheme { EditorScreen(onBack = {}, viewModel = vm) } }
            waitForReady(vm, proj.id)
            composeRule.waitForIdle()

            // Change Brightness slider first
            composeRule.onNodeWithTag("tab_adjust").performClick()
            composeRule.waitForIdle()
            dragSliderByFraction("slider_adj_brightness", 0.5f, 0.78f)
            val bright = currentReady(vm).params.look.adjust.image.brightness
            assertTrue("Expected positive brightness, got $bright", bright > 10)

            // Crop pan gesture keeps Brightness
            composeRule.onNodeWithTag("tab_crop").performClick()
            composeRule.waitForIdle()
            dragSliderByFraction("slider_zoom", 0.0f, 0.40f)
            val panBefore = currentReady(vm).params.geometry.panX to currentReady(vm).params.geometry.panY
            composeRule.onNodeWithTag("editor_preview_frame").performTouchInput {
                down(center)
                moveBy(Offset(50f, 35f))
                up()
            }
            composeRule.waitForIdle()
            val panAfter = currentReady(vm).params.geometry.panX to currentReady(vm).params.geometry.panY
            assertNotEquals("Expected crop pan gesture to update pan", panBefore, panAfter)
            assertEquals(bright, currentReady(vm).params.look.adjust.image.brightness)

            // Vignette slider + preview center drag keeps Brightness and Vignette strength
            composeRule.onNodeWithTag("tab_vignette").performClick()
            composeRule.waitForIdle()
            dragSliderByFraction("slider_vig_strength", 0.0f, 0.65f)
            val vigStrength = currentReady(vm).params.look.vignette.strength
            assertTrue("Expected positive vignette strength, got $vigStrength", vigStrength > 20)
            val cxBefore = currentReady(vm).params.look.vignette.centerX
            val cyBefore = currentReady(vm).params.look.vignette.centerY
            composeRule.onNodeWithTag("editor_preview_frame").performTouchInput {
                down(center)
                moveBy(Offset(60f, -45f))
                up()
            }
            composeRule.waitForIdle()
            val vigAfter = currentReady(vm).params.look.vignette
            assertTrue(
                "Expected vignette center to move: before=($cxBefore,$cyBefore) after=(${vigAfter.centerX},${vigAfter.centerY})",
                abs(vigAfter.centerX - cxBefore) > 0.02f || abs(vigAfter.centerY - cyBefore) > 0.02f
            )
            assertEquals(bright, currentReady(vm).params.look.adjust.image.brightness)
            assertEquals(vigStrength, vigAfter.strength)

            // Compare hold outside preview frame shows Original badge and leaves current values intact
            val bgBounds = composeRule.onNodeWithTag("preview_background_compare").fetchSemanticsNode().boundsInRoot
            val frameBounds = composeRule.onNodeWithTag("editor_preview_frame").fetchSemanticsNode().boundsInRoot
            val leftLocalPos = Offset(
                x = ((frameBounds.left - bgBounds.left) * 0.5f).coerceAtLeast(2f),
                y = bgBounds.height * 0.5f
            )
            composeRule.onNodeWithTag("preview_background_compare").performTouchInput { down(leftLocalPos) }
            composeRule.mainClock.advanceTimeBy(350L)
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("preview_original_badge").assertIsDisplayed()
            composeRule.onNodeWithTag("preview_background_compare").performTouchInput { up() }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("preview_original_badge").assertDoesNotExist()
            assertEquals(bright, currentReady(vm).params.look.adjust.image.brightness)
            assertEquals(vigStrength, currentReady(vm).params.look.vignette.strength)
        } finally {
            runBlocking { repo.deleteProject(proj.id) }
        }
    }
}
