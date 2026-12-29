package com.example

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.doubleClick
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
import com.example.data.ProjectRepository
import com.example.imaging.SyntheticPhotoGenerator
import com.example.model.BuiltInPresets
import com.example.model.Look
import com.example.ui.EditorScreenState
import com.example.ui.EditorViewModel
import com.example.ui.components.StudioIntSlider
import com.example.ui.screens.EditorScreen
import com.example.ui.theme.VignetteWallTheme
import com.example.vision.MaskRefiner
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase5SliderInteractionTest {

    @get:Rule
    val composeRule = createComposeRule()

    @After
    fun cleanupProjects() {
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            ProjectRepository(context).deleteAllProjects()
        }
    }

    private fun createSeededProjectId(app: Application): String = runBlocking {
        val repo = ProjectRepository(app)
        repo.deleteAllProjects()
        val (srcBmp, maskBmp) = SyntheticPhotoGenerator.generateDiscAndMask(240, 320, discRadiusPx = 60f)
        val proj = repo.createProjectFromBitmap(srcBmp, Look.CLASSIC_OVAL, BuiltInPresets.CLASSIC_OVAL.id)
        srcBmp.recycle()

        val conf = MaskRefiner.confidenceFromGrayscaleBitmap(maskBmp)
        val rawBmp = MaskRefiner.confidenceToGrayscaleBitmap(conf, maskBmp.width, maskBmp.height)
        FileOutputStream(File(proj.folder, "mask_raw.png")).use {
            rawBmp.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        rawBmp.recycle()
        maskBmp.recycle()

        repo.saveMeta(proj.id, proj.meta.copy(maskAttempted = true, hasMask = true))
        proj.id
    }

    private fun waitForEditorReady(vm: EditorViewModel): EditorScreenState.Ready {
        composeRule.waitUntil(timeoutMillis = 10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            val cur = vm.screenState.value
            if (cur is EditorScreenState.Error) {
                throw AssertionError("EditorViewModel error: ${cur.message}")
            }
            cur is EditorScreenState.Ready
        }
        return vm.screenState.value as EditorScreenState.Ready
    }

    private fun assertTapResetAndLongPressDialogInt(
        tag: String,
        expectedNeutral: Int,
        dialogInputValue: Int,
        readValue: () -> Int
    ) {
        val valueTag = "${tag}_value"
        composeRule.onNodeWithTag(valueTag).performScrollTo()
        composeRule.waitForIdle()

        // Verify >= 48.dp touch target and custom accessibility actions
        val node = composeRule.onNodeWithTag(valueTag).fetchSemanticsNode()
        val density = composeRule.density
        val minPx = with(density) { 48.dp.toPx() } - 0.5f
        assertTrue(
            "$valueTag touch target width=${node.size.width} height=${node.size.height} < $minPx",
            node.size.width >= minPx && node.size.height >= minPx
        )
        val customActionLabels = node.config[SemanticsActions.CustomActions].map { it.label }
        assertTrue("$valueTag missing 'Reset to default' action", "Reset to default" in customActionLabels)
        assertTrue("$valueTag missing 'Enter value' action", "Enter value" in customActionLabels)

        // Tap resets to neutral default
        composeRule.onNodeWithTag(valueTag).performClick()
        composeRule.waitForIdle()
        assertEquals("$tag should reset to neutral default on tap", expectedNeutral, readValue())
        composeRule.onNodeWithTag("numeric_dialog_input").assertDoesNotExist()

        // Long-press opens numeric input dialog and applies value
        composeRule.onNodeWithTag(valueTag).performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("numeric_dialog_input").assertIsDisplayed()
        composeRule.onNodeWithTag("numeric_dialog_input").performTextReplacement(dialogInputValue.toString())
        composeRule.onNodeWithTag("numeric_dialog_confirm").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("numeric_dialog_input").assertDoesNotExist()
        assertEquals("$tag should update from numeric dialog", dialogInputValue, readValue())
    }

    @Test
    fun `every slider value tap resets to neutral default and long-press opens numeric dialog`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val projectId = createSeededProjectId(app)
        val vm = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to projectId)))

        composeRule.setContent {
            VignetteWallTheme(forceDark = true) {
                EditorScreen(onBack = {}, viewModel = vm)
            }
        }
        waitForEditorReady(vm)
        composeRule.waitForIdle()

        fun curParams() = (vm.screenState.value as EditorScreenState.Ready).params

        // --- CROP TAB ---
        vm.setZoomLive(2.4f)
        vm.commitGesture("slider_zoom", true)
        composeRule.waitForIdle()

        // Zoom float slider (at straighten=0 -> minZ=1.0f, resets cleanly to 1.0f)
        composeRule.onNodeWithTag("slider_zoom_value").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(1.0f, curParams().geometry.zoom, 1e-3f)
        composeRule.onNodeWithTag("numeric_dialog_input").assertDoesNotExist()
        // 1 undo step goes back to 2.4f
        composeRule.onNodeWithTag("btn_undo").performClick()
        composeRule.waitForIdle()
        assertEquals(2.4f, curParams().geometry.zoom, 1e-3f)
        composeRule.onNodeWithTag("slider_zoom_value").performScrollTo().performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("numeric_dialog_input").assertIsDisplayed().performTextReplacement("3.25")
        composeRule.onNodeWithTag("numeric_dialog_confirm").performClick()
        composeRule.waitForIdle()
        assertEquals(3.25f, curParams().geometry.zoom, 1e-2f)

        // Straighten float slider
        vm.setStraightenLive(18.0f)
        vm.commitGesture("slider_straighten", true)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("slider_straighten_value").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(0f, curParams().geometry.straighten, 1e-3f)
        composeRule.onNodeWithTag("slider_straighten_value").performScrollTo().performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("numeric_dialog_input").assertIsDisplayed().performTextReplacement("-14.5")
        composeRule.onNodeWithTag("numeric_dialog_confirm").performClick()
        composeRule.waitForIdle()
        assertEquals(-14.5f, curParams().geometry.straighten, 1e-2f)

        // Verify double-tap on label does NOT reset slider (removed conflicting gesture)
        composeRule.onNodeWithText("Straighten").performTouchInput {
            doubleClick()
        }
        composeRule.waitForIdle()
        assertEquals(-14.5f, curParams().geometry.straighten, 1e-2f)

        // --- VIGNETTE TAB ---
        composeRule.onNodeWithTag("tab_vignette").performClick()
        composeRule.waitForIdle()
        vm.setVignetteStrengthLive(75)
        vm.setVignetteSizeLive(20)
        vm.setVignetteFeatherLive(80)
        vm.setVignetteRoundnessLive(40)
        vm.setVignetteStretchLive(55)
        vm.commitGesture("vig_prep", false)
        composeRule.waitForIdle()

        assertTapResetAndLongPressDialogInt("slider_vig_strength", 0, 88) { curParams().look.vignette.strength }
        // Verify 1 undo step after tap reset when reset from non-zero
        vm.setVignetteStrengthLive(60)
        vm.commitGesture("vig_strength", false)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("slider_vig_strength_value").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(0, curParams().look.vignette.strength)
        composeRule.onNodeWithTag("btn_undo").performClick()
        composeRule.waitForIdle()
        assertEquals(60, curParams().look.vignette.strength)

        assertTapResetAndLongPressDialogInt("slider_vig_size", 50, 33) { curParams().look.vignette.size }
        assertTapResetAndLongPressDialogInt("slider_vig_feather", 50, 66) { curParams().look.vignette.feather }
        assertTapResetAndLongPressDialogInt("slider_vig_roundness", 0, 25) { curParams().look.vignette.roundness }
        assertTapResetAndLongPressDialogInt("slider_vig_stretch", 0, -40) { curParams().look.vignette.stretch }

        // Custom color sliders in Vignette: tap does nothing, long-press opens numeric dialog
        vm.setVignetteColorDiscrete(0xFF336699L)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("btn_custom_color").performScrollTo().performClick()
        composeRule.waitForIdle()
        listOf("slider_color_hue" to 120, "slider_color_sat" to 70, "slider_color_val" to 80).forEach { (tag, newVal) ->
            val vTag = "${tag}_value"
            val beforeColor = curParams().look.vignette.colorArgb
            composeRule.onNodeWithTag(vTag).performScrollTo().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("numeric_dialog_input").assertDoesNotExist()
            assertEquals("$tag tap must do nothing", beforeColor, curParams().look.vignette.colorArgb)

            composeRule.onNodeWithTag(vTag).performTouchInput { longClick() }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("numeric_dialog_input").assertIsDisplayed().performTextReplacement(newVal.toString())
            composeRule.onNodeWithTag("numeric_dialog_confirm").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("numeric_dialog_input").assertDoesNotExist()
            assertNotEquals("$tag long-press dialog should update color", beforeColor, curParams().look.vignette.colorArgb)
        }
        // Collapse vignette custom color section so tag names don't collide later
        composeRule.onNodeWithTag("btn_custom_color").performScrollTo().performClick()
        composeRule.waitForIdle()

        // --- BLUR TAB ---
        composeRule.onNodeWithTag("tab_blur").performClick()
        composeRule.waitForIdle()
        vm.setBlurAmountLive(45)
        vm.setBlurLinked(false)
        vm.setBlurSizeLive(15)
        vm.setBlurFeatherLive(85)
        composeRule.waitForIdle()

        assertTapResetAndLongPressDialogInt("slider_blur_amount", 0, 60) { curParams().look.blur.amount }
        assertTapResetAndLongPressDialogInt("slider_blur_size", 50, 72) { curParams().look.blur.size }
        assertTapResetAndLongPressDialogInt("slider_blur_feather", 50, 44) { curParams().look.blur.feather }

        // --- ADJUST TAB ---
        composeRule.onNodeWithTag("tab_adjust").performClick()
        composeRule.waitForIdle()
        vm.setBrightnessLive(35)
        vm.setContrastLive(-40)
        vm.setShadowsLive(-58)
        vm.setHighlightsLive(50)
        vm.setSaturationLive(60)
        vm.setWarmthLive(-45)
        composeRule.waitForIdle()

        assertTapResetAndLongPressDialogInt("slider_adj_brightness", 0, -25) { curParams().look.adjust.image.brightness }
        assertTapResetAndLongPressDialogInt("slider_adj_contrast", 0, 30) { curParams().look.adjust.image.contrast }
        assertTapResetAndLongPressDialogInt("slider_adj_shadows", 0, 45) { curParams().look.adjust.image.shadows }
        assertTapResetAndLongPressDialogInt("slider_adj_highlights", 0, -15) { curParams().look.adjust.image.highlights }
        assertTapResetAndLongPressDialogInt("slider_adj_saturation", 0, -35) { curParams().look.adjust.image.saturation }
        assertTapResetAndLongPressDialogInt("slider_adj_warmth", 0, 20) { curParams().look.adjust.image.warmth }

        // --- SUBJECT / BACKGROUND / EDGE TAB ---
        composeRule.onNodeWithTag("tab_subject").performClick()
        composeRule.waitForIdle()
        vm.setVignetteProtectionLive(40)
        vm.setBlurProtectionLive(55)
        vm.setEdgeShiftLive(-30)
        vm.setEdgeSoftnessLive(75)
        vm.setEdgeCleanupLive(15)
        vm.setBgFillColorDiscrete(0xFF448822L)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("toggle_protect_vignette_expand").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTapResetAndLongPressDialogInt("slider_vignette_protection", 100, 85) { curParams().look.subject.vignetteProtection }
        composeRule.onNodeWithTag("toggle_protect_blur_expand").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTapResetAndLongPressDialogInt("slider_blur_protection", 100, 72) { curParams().look.subject.blurProtection }

        // Custom color sliders in Background fill: tap does nothing, long-press opens numeric dialog
        composeRule.onNodeWithTag("btn_bg_custom_color").performScrollTo().performClick()
        composeRule.waitForIdle()
        listOf("slider_color_hue" to 260, "slider_color_sat" to 85, "slider_color_val" to 90).forEach { (tag, newVal) ->
            val vTag = "${tag}_value"
            val beforeColor = curParams().look.subject.bgFillColorArgb
            composeRule.onNodeWithTag(vTag).performScrollTo().performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("numeric_dialog_input").assertDoesNotExist()
            assertEquals("$tag bg tap must do nothing", beforeColor, curParams().look.subject.bgFillColorArgb)

            composeRule.onNodeWithTag(vTag).performTouchInput { longClick() }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("numeric_dialog_input").assertIsDisplayed().performTextReplacement(newVal.toString())
            composeRule.onNodeWithTag("numeric_dialog_confirm").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("numeric_dialog_input").assertDoesNotExist()
            assertNotEquals("$tag bg long-press should update color", beforeColor, curParams().look.subject.bgFillColorArgb)
        }

        assertTapResetAndLongPressDialogInt("slider_subject_edge_shift", 0, 22) { curParams().look.subject.edgeShift }
        assertTapResetAndLongPressDialogInt("slider_subject_edge", 30, 18) { curParams().look.subject.edgeSoftness }
        assertTapResetAndLongPressDialogInt("slider_subject_edge_cleanup", 60, 90) { curParams().look.subject.edgeCleanup }
    }

    @Test
    fun `long press follows LocalViewConfiguration longPressTimeoutMillis`() {
        var currentVal by mutableIntStateOf(42)
        composeRule.setContent {
            val baseConfig = LocalViewConfiguration.current
            val slowConfig = remember(baseConfig) {
                object : ViewConfiguration {
                    override val longPressTimeoutMillis: Long = 800L
                    override val doubleTapTimeoutMillis: Long = baseConfig.doubleTapTimeoutMillis
                    override val doubleTapMinTimeMillis: Long = baseConfig.doubleTapMinTimeMillis
                    override val touchSlop: Float = baseConfig.touchSlop
                }
            }
            VignetteWallTheme(forceDark = true) {
                CompositionLocalProvider(LocalViewConfiguration provides slowConfig) {
                    var v by remember { mutableIntStateOf(currentVal) }
                    StudioIntSlider(
                        label = "Strength",
                        value = v,
                        min = 0,
                        max = 100,
                        resetValue = 80,
                        neutralResetValue = 0,
                        testTag = "test_slow_slider",
                        onValueChange = {
                            v = it
                            currentVal = it
                        },
                        onValueCommitted = {}
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Holding 450 ms (< 800 ms) and releasing is a tap -> resets to 0, dialog stays closed
        composeRule.onNodeWithTag("test_slow_slider_value").performTouchInput {
            down(center)
            advanceEventTime(450L)
            up()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("numeric_dialog_input").assertDoesNotExist()
        assertEquals(0, currentVal)

        // Holding 850 ms (> 800 ms) triggers long-press -> dialog opens
        composeRule.onNodeWithTag("test_slow_slider_value").performTouchInput {
            down(center)
            advanceEventTime(850L)
            up()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("numeric_dialog_input").assertIsDisplayed()
    }
}
