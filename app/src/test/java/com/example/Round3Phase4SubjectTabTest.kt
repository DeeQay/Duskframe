package com.example

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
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
@Config(sdk = [36], qualifiers = "w412dp-h915dp")
class Round3Phase4SubjectTabTest {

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
    fun `protection expanders and strengths are independent and switches map to their respective protection values`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val projectId = createMaskedProject()
        val vm = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to projectId)))

        composeRule.setContent {
            EditorScreen(onBack = {}, viewModel = vm)
        }
        waitForEditorReady(vm)
        composeRule.waitForIdle()

        // Go to Subject tab: both Strength sliders collapsed by default, old removed controls absent
        composeRule.onNodeWithTag("tab_subject").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("slider_vignette_protection").assertDoesNotExist()
        composeRule.onNodeWithTag("slider_blur_protection").assertDoesNotExist()
        composeRule.onNodeWithTag("slider_subject_brightness").assertDoesNotExist()
        composeRule.onNodeWithTag("slider_bg_brightness").assertDoesNotExist()
        composeRule.onNodeWithTag("slider_bg_saturation").assertDoesNotExist()

        // Toggling switch does not expand the row
        composeRule.onNodeWithTag("switch_protect_vignette").assertIsOff().performClick()
        composeRule.waitForIdle()
        assertTrue((vm.screenState.value as EditorScreenState.Ready).params.look.subject.protectVignette)
        composeRule.onNodeWithTag("slider_vignette_protection").assertDoesNotExist()

        // Expand Vignette row only -> Vignette Strength visible, Blur Strength still collapsed
        composeRule.onNodeWithTag("toggle_protect_vignette_expand").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("slider_vignette_protection").assertIsDisplayed()
        composeRule.onNodeWithTag("slider_blur_protection").assertDoesNotExist()

        // Edit Vignette Strength -> 35, Blur Strength stays 100
        composeRule.onNodeWithTag("slider_vignette_protection_value").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("numeric_dialog_input").performTextReplacement("35")
        composeRule.onNodeWithTag("numeric_dialog_confirm").performClick()
        composeRule.waitForIdle()
        val afterVig = (vm.screenState.value as EditorScreenState.Ready).params.look.subject
        assertEquals(35, afterVig.vignetteProtection)
        assertEquals(100, afterVig.blurProtection)

        // Expand Blur row -> both visible; edit Blur Strength -> 62, Vignette stays 35
        composeRule.onNodeWithTag("toggle_protect_blur_expand").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("slider_blur_protection").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("slider_blur_protection_value").performScrollTo().performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("numeric_dialog_input").performTextReplacement("62")
        composeRule.onNodeWithTag("numeric_dialog_confirm").performClick()
        composeRule.waitForIdle()
        val afterBlur = (vm.screenState.value as EditorScreenState.Ready).params.look.subject
        assertEquals(35, afterBlur.vignetteProtection)
        assertEquals(62, afterBlur.blurProtection)

        // Collapse Vignette row -> Vignette disappears while Blur stays expanded
        composeRule.onNodeWithTag("toggle_protect_vignette_expand").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("slider_vignette_protection").assertDoesNotExist()
        composeRule.onNodeWithTag("slider_blur_protection").assertIsDisplayed()

        // Inline switches in Vignette & Blur map strictly to their own protection flags and leave the other unchanged
        composeRule.onNodeWithTag("tab_vignette").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("switch_vignette_keep_subject_bright").assertIsOn().performClick()
        composeRule.waitForIdle()
        val afterInlineVig = (vm.screenState.value as EditorScreenState.Ready).params.look.subject
        assertFalse(afterInlineVig.protectVignette)
        assertTrue(afterInlineVig.protectBlur)

        composeRule.onNodeWithTag("tab_blur").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("switch_blur_keep_subject_sharp").assertIsOn().performClick()
        composeRule.waitForIdle()
        val afterInlineBlur = (vm.screenState.value as EditorScreenState.Ready).params.look.subject
        assertFalse(afterInlineBlur.protectVignette)
        assertFalse(afterInlineBlur.protectBlur)
    }
}
