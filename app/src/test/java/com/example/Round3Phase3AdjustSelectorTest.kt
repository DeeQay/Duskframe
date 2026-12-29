package com.example

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.os.Looper
import android.provider.Settings
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasParent
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.example.data.ExportFormat
import com.example.data.ProjectRepository
import com.example.data.SettingsRepository
import com.example.imaging.SyntheticPhotoGenerator
import com.example.model.AdjustTarget
import com.example.model.Look
import com.example.ui.EditorScreenState
import com.example.ui.EditorViewModel
import com.example.ui.components.MaskOverlayAlphaKey
import com.example.ui.components.MaskOverlayBackgroundKey
import com.example.ui.screens.EditorScreen
import com.example.vision.MaskRefiner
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
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h700dp")
class Round3Phase3AdjustSelectorTest {

    @get:Rule
    val composeRule = createComposeRule()

    private var savedAnimScale: Float = 1f

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        savedAnimScale = runCatching {
            Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }.getOrDefault(1f)
        Settings.Global.putFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        resetAppState()
    }

    @After
    fun tearDown() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        Settings.Global.putFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, savedAnimScale)
        resetAppState()
    }

    private fun resetAppState() {
        runBlocking {
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            val settingsRepo = SettingsRepository(ctx)
            settingsRepo.resetDefaultLookToNone()
            settingsRepo.setAutoLookOnImport(true)
            settingsRepo.setSmartCrop(true)
            settingsRepo.setExportFormat(ExportFormat.JPEG_95)
            settingsRepo.setHaptics(false)

            val repo = ProjectRepository(ctx)
            repo.deleteAllProjects()
            repo.loadUserPresets().forEach { repo.deleteUserPreset(it.id) }
        }
    }

    private fun createTestProject(withMask: Boolean): String {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = ProjectRepository(app)
        return runBlocking {
            val bmp = SyntheticPhotoGenerator.generateTestPhoto(400, 500)
            val proj = try {
                repo.createProjectFromBitmap(bmp, Look.NEUTRAL, "builtin_none")
            } finally {
                bmp.recycle()
            }
            if (withMask) {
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
            } else {
                repo.saveMeta(proj.id, proj.meta.copy(maskAttempted = true, hasMask = false))
            }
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
    fun `displayed value follows target, indicator appears iff other non-zero, tap switches, reset and numeric dialog affect only active target, params unchanged on switch`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val projectId = createTestProject(withMask = true)
        val vm = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to projectId)))

        composeRule.setContent {
            EditorScreen(onBack = {}, viewModel = vm)
        }
        waitForEditorReady(vm)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("tab_adjust").performClick()
        composeRule.waitForIdle()

        // Selector accessibility Role.RadioButton and initial selection
        val radioMatcher = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
        composeRule.onNodeWithTag("adjust_target_image").assertIsEnabled().assert(radioMatcher).assertIsSelected()
        composeRule.onNodeWithTag("adjust_target_subject").assertIsEnabled().assert(radioMatcher).assertIsNotSelected()
        composeRule.onNodeWithTag("adjust_target_background").assertIsEnabled().assert(radioMatcher).assertIsNotSelected()

        // Neutral: no indicators on Brightness
        composeRule.onNodeWithTag("adj_indicator_brightness_subject").assertDoesNotExist()
        composeRule.onNodeWithTag("adj_indicator_brightness_background").assertDoesNotExist()

        // Edit Image Brightness via long-press numeric input -> +25
        composeRule.onNodeWithTag("slider_adj_brightness_value").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("numeric_dialog_input").performTextReplacement("25")
        composeRule.onNodeWithTag("numeric_dialog_confirm").performClick()
        composeRule.waitForIdle()
        composeRule.onNode(
            hasParent(hasTestTag("slider_adj_brightness_value")) and hasText("+25"),
            useUnmergedTree = true
        ).assertIsDisplayed()
        assertEquals(25, (vm.screenState.value as EditorScreenState.Ready).params.look.adjust.image.brightness)

        // Switching to Subject does NOT change EditParams, updates displayed value, and shows Image indicator
        val paramsBeforeSwitch = (vm.screenState.value as EditorScreenState.Ready).params
        composeRule.onNodeWithTag("adjust_target_subject").performClick()
        composeRule.waitForIdle()
        val stateOnSubject = vm.screenState.value as EditorScreenState.Ready
        assertEquals(AdjustTarget.SUBJECT, stateOnSubject.activeAdjustTarget)
        assertEquals("Switching target must never alter EditParams", paramsBeforeSwitch, stateOnSubject.params)

        // Subject Brightness displays 0 while Image edited indicator is visible (>=48dp touch target)
        composeRule.onNode(
            hasParent(hasTestTag("slider_adj_brightness_value")) and hasText("0"),
            useUnmergedTree = true
        ).assertIsDisplayed()
        composeRule.onNodeWithTag("adj_indicator_brightness_image")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Image edited. Switch to Image")))
        composeRule.onNodeWithTag("adj_indicator_brightness_background").assertDoesNotExist()

        // Long-press numeric input on Subject Contrast -> -40
        composeRule.onNodeWithTag("slider_adj_contrast_value").performScrollTo().performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("numeric_dialog_input").performTextReplacement("-40")
        composeRule.onNodeWithTag("numeric_dialog_confirm").performClick()
        composeRule.waitForIdle()
        val afterSubjContrast = (vm.screenState.value as EditorScreenState.Ready).params.look.adjust
        assertEquals(-40, afterSubjContrast.subject.contrast)
        assertEquals(0, afterSubjContrast.image.contrast)
        assertEquals(25, afterSubjContrast.image.brightness)

        // Edit Subject Brightness -> 15, then Background Brightness -> -30
        composeRule.onNodeWithTag("slider_adj_brightness_value").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("numeric_dialog_input").performTextReplacement("15")
        composeRule.onNodeWithTag("numeric_dialog_confirm").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("adjust_target_background").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("slider_adj_brightness_value").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("numeric_dialog_input").performTextReplacement("-30")
        composeRule.onNodeWithTag("numeric_dialog_confirm").performClick()
        composeRule.waitForIdle()

        // On Background, BOTH Image and Subject Brightness indicators should show; tapping Subject switches selector to Subject
        composeRule.onNodeWithTag("adj_indicator_brightness_image").assertIsDisplayed()
        composeRule.onNodeWithTag("adj_indicator_brightness_subject").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(AdjustTarget.SUBJECT, (vm.screenState.value as EditorScreenState.Ready).activeAdjustTarget)

        // Tap Subject Brightness value resets ONLY Subject brightness to 0; Image (+25) and Background (-30) stay untouched
        composeRule.onNodeWithTag("slider_adj_brightness_value").performClick()
        composeRule.waitForIdle()
        val afterSubjReset = (vm.screenState.value as EditorScreenState.Ready).params.look.adjust
        assertEquals(0, afterSubjReset.subject.brightness)
        assertEquals(25, afterSubjReset.image.brightness)
        assertEquals(-30, afterSubjReset.background.brightness)
        assertEquals(-40, afterSubjReset.subject.contrast)

        // Subject indicator disappears when viewed from Image now that Subject brightness == 0
        composeRule.onNodeWithTag("adj_indicator_brightness_image").performClick()
        composeRule.waitForIdle()
        assertEquals(AdjustTarget.IMAGE, (vm.screenState.value as EditorScreenState.Ready).activeAdjustTarget)
        composeRule.onNodeWithTag("adj_indicator_brightness_subject").assertDoesNotExist()
        composeRule.onNodeWithTag("adj_indicator_brightness_background").assertIsDisplayed()

        // Scroll slider list to bottom slider (Warmth): pinned selector remains displayed
        composeRule.onNodeWithTag("slider_adj_warmth").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("adjust_target_selector").assertIsDisplayed()
    }

    @Test
    fun `no subject mask disables subject and background segments and shows No subject detected hint once`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val projectId = createTestProject(withMask = false)
        val vm = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to projectId)))

        composeRule.setContent {
            EditorScreen(onBack = {}, viewModel = vm)
        }
        waitForEditorReady(vm)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("tab_adjust").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("adjust_target_image").assertIsEnabled()
        composeRule.onNodeWithTag("adjust_target_subject").assertIsNotEnabled()
        composeRule.onNodeWithTag("adjust_target_background").assertIsNotEnabled()

        // Tap disabled Subject segment -> snackbar shows "No subject detected" once
        composeRule.onNodeWithTag("adjust_target_subject").performTouchInput { click() }
        composeRule.waitUntil(timeoutMillis = 3000) {
            shadowOf(Looper.getMainLooper()).idle()
            vm.snackbarMessage.value == "No subject detected"
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("No subject detected").assertIsDisplayed()
        assertEquals(AdjustTarget.IMAGE, (vm.screenState.value as EditorScreenState.Ready).activeAdjustTarget)

        // Consume snackbar and tap disabled Background segment -> does NOT show again
        vm.consumeSnackbar()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("adjust_target_background").performTouchInput { click() }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("No subject detected").assertDoesNotExist()
    }

    @Test
    fun `switching to Subject or Background flashes mask overlay when animations enabled and skips when scale is zero`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val projectId = createTestProject(withMask = true)
        val vm = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to projectId)))

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            EditorScreen(onBack = {}, viewModel = vm)
        }
        waitForEditorReady(vm)
        composeRule.mainClock.advanceTimeBy(500)
        composeRule.mainClock.advanceTimeByFrame()

        composeRule.onNodeWithTag("tab_adjust").performClick()
        composeRule.mainClock.advanceTimeByFrame()

        // Switch to Subject: midpoint ~200ms should have alpha > 0 and MaskOverlayBackgroundKey == false
        composeRule.onNodeWithTag("adjust_target_subject").performClick()
        composeRule.mainClock.advanceTimeBy(200)
        val subjNode = composeRule.onNodeWithTag("editor_preview_frame").fetchSemanticsNode()
        val subjAlpha = subjNode.config[MaskOverlayAlphaKey]
        val subjBg = subjNode.config[MaskOverlayBackgroundKey]
        assertTrue("Expected Subject flash alpha > 0.5 at 200ms, got $subjAlpha", subjAlpha > 0.5f)
        assertFalse(subjBg)

        // After 150 + 300 + 150 + buffer -> returns to 0
        composeRule.mainClock.advanceTimeBy(600)
        val afterNode = composeRule.onNodeWithTag("editor_preview_frame").fetchSemanticsNode()
        assertEquals(0f, afterNode.config[MaskOverlayAlphaKey], 1e-3f)

        // Switch to Background -> flashes background area (MaskOverlayBackgroundKey == true)
        composeRule.onNodeWithTag("adjust_target_background").performClick()
        composeRule.mainClock.advanceTimeBy(200)
        val bgNode = composeRule.onNodeWithTag("editor_preview_frame").fetchSemanticsNode()
        assertTrue("Expected Background flash alpha > 0.5 at 200ms", bgNode.config[MaskOverlayAlphaKey] > 0.5f)
        assertTrue(bgNode.config[MaskOverlayBackgroundKey])
        composeRule.mainClock.advanceTimeBy(600)

        // Animator duration scale 0 skips the flash completely
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        composeRule.onNodeWithTag("adjust_target_subject").performClick()
        composeRule.mainClock.advanceTimeBy(200)
        val skippedNode = composeRule.onNodeWithTag("editor_preview_frame").fetchSemanticsNode()
        assertEquals("Expected flash to be skipped when animator scale is 0", 0f, skippedNode.config[MaskOverlayAlphaKey], 1e-4f)
    }
}
