package com.example

import android.app.Application
import android.os.Looper
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.example.data.ProjectRepository
import com.example.diagnostics.SweepInstrumentationCounters
import com.example.imaging.SyntheticPhotoGenerator
import com.example.model.AdjustTarget
import com.example.model.BuiltInPresets
import com.example.model.Look
import com.example.ui.EditorScreenState
import com.example.ui.EditorTab
import com.example.ui.EditorViewModel
import com.example.ui.screens.EditorScreen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SliderDragRecompositionTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun adjustBrightness120LiveChanges_keepsUnrelatedSlidersAndTabsAtZero_andPreservesFinalValueUndoAndSave() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = ProjectRepository(app)
        val created = runBlocking {
            val bmp = SyntheticPhotoGenerator.generateTestPhoto(240, 320)
            val proj = try {
                repo.createProjectFromBitmap(bmp, Look.NEUTRAL, BuiltInPresets.NONE.id)
            } finally {
                bmp.recycle()
            }
            repo.saveMeta(proj.id, proj.meta.copy(maskAttempted = true, hasMask = true))
            proj
        }

        val vm = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to created.id)))
        composeRule.setContent {
            EditorScreen(onBack = {}, viewModel = vm)
        }
        waitUntil { vm.screenState.value is EditorScreenState.Ready }
        composeRule.waitForIdle()

        // Switch to Adjust tab
        composeRule.onNodeWithTag("tab_adjust").performClick()
        composeRule.waitForIdle()
        assertEquals(EditorTab.ADJUST, (vm.screenState.value as EditorScreenState.Ready).activeTab)

        // Start counting after initial composition settles
        SweepInstrumentationCounters.reset()
        SweepInstrumentationCounters.active = true
        try {
            val changes = 120
            var lastBrightness = 0
            for (i in 1..changes) {
                lastBrightness = ((i * 3) % 201) - 100
                vm.setBrightnessLive(lastBrightness, AdjustTarget.IMAGE)
                composeRule.waitForIdle()
            }
            val editorCount = SweepInstrumentationCounters.editorScreenRecompositions.get()
            val previewCount = SweepInstrumentationCounters.previewCanvasRecompositions.get()
            val tabRowCount = SweepInstrumentationCounters.tabRowRecompositions.get()
            val targetRowCount = SweepInstrumentationCounters.adjustTargetRowRecompositions.get()
            val activeSliderCount = SweepInstrumentationCounters.sliderCount("slider_adj_brightness")
            val contrastCount = SweepInstrumentationCounters.sliderCount("slider_adj_contrast")
            val shadowsCount = SweepInstrumentationCounters.sliderCount("slider_adj_shadows")
            val highlightsCount = SweepInstrumentationCounters.sliderCount("slider_adj_highlights")
            val saturationCount = SweepInstrumentationCounters.sliderCount("slider_adj_saturation")
            val warmthCount = SweepInstrumentationCounters.sliderCount("slider_adj_warmth")

            val otherIndicatorsCount = SweepInstrumentationCounters.otherTargetIndicatorsRecompositions.get()

            println(
                "RECOMPOSE_120: editor=$editorCount preview=$previewCount tabRow=$tabRowCount targetRow=$targetRowCount " +
                    "otherIndicators=$otherIndicatorsCount brightness=$activeSliderCount contrast=$contrastCount shadows=$shadowsCount " +
                    "highlights=$highlightsCount saturation=$saturationCount warmth=$warmthCount"
            )

            // Final value check (UI + state)
            val expectedText = if (lastBrightness > 0) "+$lastBrightness" else "$lastBrightness"
            composeRule.onNodeWithTag("slider_adj_brightness_value")
                .assertIsDisplayed()
                .assert(androidx.compose.ui.test.hasAnyDescendant(androidx.compose.ui.test.hasText(expectedText)))
            assertEquals(
                lastBrightness,
                (vm.screenState.value as EditorScreenState.Ready).params.look.adjust.image.brightness
            )

            // Commit gesture -> single undo step -> saveNow persists final value before undo
            vm.commitGesture("adj_brightness_IMAGE", false)
            vm.saveNow()
            composeRule.waitForIdle()

            // Verify saved state on disk matches final brightness
            val savedParams = runBlocking {
                // Wait briefly for IO save triggered by saveNow
                var loaded = repo.loadProject(created.id)?.params
                val deadline = System.currentTimeMillis() + 3_000L
                while (loaded?.look?.adjust?.image?.brightness != lastBrightness && System.currentTimeMillis() < deadline) {
                    shadowOf(Looper.getMainLooper()).idle()
                    Thread.sleep(15L)
                    loaded = repo.loadProject(created.id)?.params
                }
                loaded
            }
            assertEquals(lastBrightness, savedParams?.look?.adjust?.image?.brightness)

            // Verify one Undo restores the pre-drag value (0)
            assertTrue((vm.screenState.value as EditorScreenState.Ready).canUndo)
            vm.undo()
            composeRule.waitForIdle()
            assertEquals(
                0,
                (vm.screenState.value as EditorScreenState.Ready).params.look.adjust.image.brightness
            )

            // Assertions for zero unrelated recompositions (verified after optimization)
            assertEquals("Tab row must not recompose during slider drag", 0, tabRowCount)
            assertEquals("Adjust target selector must not recompose during slider drag", 0, targetRowCount)
            assertEquals("Other target indicators must not recompose during slider drag", 0, otherIndicatorsCount)
            assertEquals("Contrast slider must not recompose during Brightness drag", 0, contrastCount)
            assertEquals("Shadows slider must not recompose during Brightness drag", 0, shadowsCount)
            assertEquals("Highlights slider must not recompose during Brightness drag", 0, highlightsCount)
            assertEquals("Saturation slider must not recompose during Brightness drag", 0, saturationCount)
            assertEquals("Warmth slider must not recompose during Brightness drag", 0, warmthCount)
            assertEquals("PreviewCanvas must not recompose during Adjust slider drag", 0, previewCount)
        } finally {
            SweepInstrumentationCounters.active = false
            SweepInstrumentationCounters.reset()
            runBlocking { repo.deleteProject(created.id) }
        }
    }

    private fun waitUntil(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(15L)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Timed out waiting for condition", predicate())
    }
}
