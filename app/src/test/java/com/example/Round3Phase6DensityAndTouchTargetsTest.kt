package com.example

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.example.data.ExportFormat
import com.example.data.ProjectRepository
import com.example.data.SettingsRepository
import com.example.imaging.SyntheticPhotoGenerator
import com.example.model.Look
import com.example.ui.EditorScreenState
import com.example.ui.EditorViewModel
import com.example.ui.screens.EditorScreen
import com.example.vision.MaskRefiner
import kotlinx.coroutines.runBlocking
import org.junit.After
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
@Config(sdk = [36], qualifiers = "w412dp-h915dp")
class Round3Phase6DensityAndTouchTargetsTest {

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
                repo.createProjectFromBitmap(bmp, Look.CLASSIC_OVAL, "builtin_classic_oval")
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

    private fun assertTagAtLeast48dp(tag: String): String? {
        val semanticsNode = composeRule.onNodeWithTag(tag).fetchSemanticsNode()
        val density = semanticsNode.layoutInfo.density.density
        val touchRect = semanticsNode.touchBoundsInRoot
        val layoutW = semanticsNode.size.width / density
        val layoutH = semanticsNode.size.height / density
        val touchW = touchRect.width / density
        val touchH = touchRect.height / density
        return if (touchW < 47.5f || touchH < 47.5f) {
            "$tag: touch=${touchW}x${touchH}dp (layout=${layoutW}x${layoutH}dp)"
        } else {
            null
        }
    }

    private fun assertTagsAtLeast48dp(contextLabel: String, tags: List<String>, scroll: Boolean = false) {
        val failures = tags.mapNotNull { tag ->
            if (scroll) composeRule.onNodeWithTag(tag).performScrollTo()
            assertTagAtLeast48dp(tag)
        }
        assertTrue("Controls < 48dp in $contextLabel: $failures", failures.isEmpty())
    }

    private fun assertAllInteractiveNodesInTreeAtLeast48dp(contextLabel: String) {
        val root = composeRule.onAllNodes(androidx.compose.ui.test.isRoot()).fetchSemanticsNodes().first()
        val failures = mutableListOf<String>()

        fun visit(n: SemanticsNode) {
            val hasClick = n.config.contains(SemanticsActions.OnClick)
            val tag = n.config.getOrNull(SemanticsProperties.TestTag)
            // Skip full-screen/background containers or tiny internal descendants; check tagged interactive nodes and clickable Material controls
            if (hasClick && tag != null && !n.touchBoundsInRoot.isEmpty) {
                val bounds = n.boundsInRoot
                val isVerticallyClipped = bounds.height < n.size.height - 1f
                if (!isVerticallyClipped) {
                    val density = n.layoutInfo.density.density
                    val wDp = n.touchBoundsInRoot.width / density
                    val hDp = n.touchBoundsInRoot.height / density
                    if (wDp < 47.5f || hDp < 47.5f) {
                        failures += "$contextLabel[$tag]: ${wDp}x${hDp}dp"
                    }
                }
            }
            n.children.forEach { visit(it) }
        }

        visit(root)
        assertTrue("Interactive elements smaller than 48dp in $contextLabel: $failures", failures.isEmpty())
    }

    private fun <T> androidx.compose.ui.semantics.SemanticsConfiguration.getOrNull(
        key: androidx.compose.ui.semantics.SemanticsPropertyKey<T>
    ): T? = if (contains(key)) get(key) else null

    @Test
    fun `every interactive element across all 6 tabs meets 48dp minimum touch target and slider labels sit close to tracks`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val projectId = createMaskedProject()
        val vm = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to projectId)))

        composeRule.setContent {
            EditorScreen(onBack = {}, viewModel = vm)
        }
        waitForEditorReady(vm)
        composeRule.waitForIdle()

        // Pre-set subject brightness non-zero so Adjust indicator renders too
        vm.setBrightnessLive(25, com.example.model.AdjustTarget.SUBJECT)
        composeRule.waitForIdle()

        // Top bar + Tab row
        assertTagsAtLeast48dp(
            "TopBarAndTabs",
            listOf(
                "btn_editor_back", "btn_undo", "btn_redo", "btn_fullscreen", "btn_editor_overflow", "btn_apply",
                "tab_crop", "tab_vignette", "tab_blur", "tab_adjust", "tab_subject", "tab_presets"
            )
        )

        // 1. Crop tab
        assertTagsAtLeast48dp(
            "Crop",
            listOf(
                "aspect_chip_ratio_9_20", "aspect_chip_ratio_9_16", "aspect_chip_ratio_4_5",
                "aspect_chip_ratio_1_1", "aspect_chip_original", "btn_toggle_orientation",
                "slider_zoom", "slider_zoom_value", "slider_straighten", "slider_straighten_value",
                "btn_rotate_90", "btn_flip_h", "btn_smart_fit", "btn_center_crop"
            ),
            scroll = true
        )
        assertAllInteractiveNodesInTreeAtLeast48dp("CropTab")

        // Verify slider label sits close above its slider track (Zoom label bottom -> slider_zoom top <= 4dp)
        composeRule.onNodeWithTag("slider_zoom_value").performScrollTo()
        composeRule.onNodeWithTag("slider_zoom").performScrollTo()
        val zoomLabelNode = composeRule.onNodeWithTag("slider_zoom_value").fetchSemanticsNode()
        val zoomTrackNode = composeRule.onNodeWithTag("slider_zoom").fetchSemanticsNode()
        val density = zoomTrackNode.layoutInfo.density.density
        val gapBetweenRowAndTrackDp = (zoomTrackNode.boundsInRoot.top - zoomLabelNode.boundsInRoot.bottom) / density
        assertTrue(
            "Expected slider label row to sit right above slider track, gap=$gapBetweenRowAndTrackDp dp",
            gapBetweenRowAndTrackDp in -1f..4f
        )

        // 2. Vignette tab (+ expanded custom color HSB sliders)
        composeRule.onNodeWithTag("tab_vignette").performClick()
        composeRule.waitForIdle()
        assertTagsAtLeast48dp(
            "Vignette",
            listOf(
                "btn_quick_toggle_vignette", "chip_shape_oval", "chip_shape_circle",
                "slider_vig_strength", "slider_vig_strength_value",
                "btn_vignette_mask_settings", "switch_vignette_keep_subject_bright",
                "slider_vig_size", "slider_vig_size_value",
                "slider_vig_feather", "slider_vig_feather_value",
                "slider_vig_roundness", "slider_vig_roundness_value",
                "slider_vig_stretch", "slider_vig_stretch_value",
                "btn_vig_center", "btn_vig_on_face", "btn_custom_color",
                "swatch_0", "swatch_1"
            ),
            scroll = true
        )
        composeRule.onNodeWithTag("btn_custom_color").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTagsAtLeast48dp(
            "VignetteCustomColor",
            listOf("slider_color_hue", "slider_color_hue_value", "slider_color_sat", "slider_color_val", "hex_color_input"),
            scroll = true
        )
        assertAllInteractiveNodesInTreeAtLeast48dp("VignetteTab")

        // 3. Blur tab (unlinked so blur size & feather visible too)
        composeRule.onNodeWithTag("tab_blur").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("switch_blur_linked").performClick()
        composeRule.waitForIdle()
        assertTagsAtLeast48dp(
            "Blur",
            listOf(
                "btn_quick_toggle_blur",
                "slider_blur_amount", "slider_blur_amount_value",
                "switch_blur_linked", "btn_blur_mask_settings", "switch_blur_keep_subject_sharp",
                "slider_blur_size", "slider_blur_size_value",
                "slider_blur_feather", "slider_blur_feather_value"
            ),
            scroll = true
        )
        assertAllInteractiveNodesInTreeAtLeast48dp("BlurTab")

        // 4. Adjust tab (including target buttons, other-target indicator, and Edge settings link)
        composeRule.onNodeWithTag("tab_adjust").performClick()
        composeRule.waitForIdle()
        assertTagsAtLeast48dp(
            "AdjustTargets",
            listOf("adjust_target_image", "adjust_target_subject", "adjust_target_background")
        )
        assertTagsAtLeast48dp(
            "AdjustControls",
            listOf(
                "adj_indicator_brightness_subject",
                "slider_adj_brightness", "slider_adj_brightness_value",
                "slider_adj_contrast", "slider_adj_shadows", "slider_adj_highlights",
                "slider_adj_saturation", "slider_adj_warmth",
                "btn_adjust_edge_settings"
            ),
            scroll = true
        )
        assertAllInteractiveNodesInTreeAtLeast48dp("AdjustTab")

        // 5. Subject tab (expand both protection sliders + background swatches + edge sliders + Show mask)
        composeRule.onNodeWithTag("tab_subject").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("toggle_protect_vignette_expand").performClick()
        composeRule.onNodeWithTag("toggle_protect_blur_expand").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTagsAtLeast48dp(
            "Subject",
            listOf(
                "toggle_protect_vignette_expand", "switch_protect_vignette", "slider_vignette_protection",
                "toggle_protect_blur_expand", "switch_protect_blur", "slider_blur_protection",
                "chip_bg_fill_none", "btn_bg_custom_color", "bg_swatch_0",
                "slider_subject_edge_shift", "slider_subject_edge", "slider_subject_edge_cleanup",
                "btn_hold_show_mask"
            ),
            scroll = true
        )
        assertAllInteractiveNodesInTreeAtLeast48dp("SubjectTab")

        // 6. Presets tab
        composeRule.onNodeWithTag("tab_presets").performClick()
        composeRule.waitForIdle()
        assertTagsAtLeast48dp(
            "Presets",
            listOf(
                "preset_card_my_edit",
                "slider_preset_intensity",
                "slider_preset_intensity_value",
                "btn_save_current_preset",
                "btn_share_preset",
                "btn_import_preset"
            ),
            scroll = true
        )
        assertAllInteractiveNodesInTreeAtLeast48dp("PresetsTab")
    }
}
