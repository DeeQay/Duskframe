package com.example

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
import com.example.ui.screens.EditorScreen
import com.example.vision.MaskRefiner
import com.example.vision.SubjectStatus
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
class Phase7SubjectSwitchesSyncTest {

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

    private fun createProject(hasMask: Boolean): String {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = ProjectRepository(app)
        return runBlocking {
            val bmp = SyntheticPhotoGenerator.generateTestPhoto(400, 500)
            val proj = try {
                repo.createProjectFromBitmap(bmp, Look.CLASSIC_OVAL, "builtin_classic_oval")
            } finally {
                bmp.recycle()
            }
            if (hasMask) {
                val conf = FloatArray(100 * 125) { idx ->
                    val x = idx % 100
                    val y = idx / 100
                    if (x in 25..75 && y in 25..95) 1f else 0f
                }
                val confBmp = MaskRefiner.confidenceToGrayscaleBitmap(conf, 100, 125)
                FileOutputStream(File(proj.folder, "mask_raw.png")).use { confBmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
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
    fun `blur and vignette subject protection switches stay synced with subject tab and mask settings links navigate cleanly`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val projectId = createProject(hasMask = true)
        val vm = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to projectId)))

        composeRule.setContent {
            EditorScreen(onBack = {}, viewModel = vm)
        }
        val ready = waitForEditorReady(vm)
        assertTrue(ready.hasSubjectMask)
        composeRule.waitForIdle()

        // 1. Blur tab: toggle "Keep subject sharp" -> Subject tab matches; toggle in Subject -> Blur tab matches
        composeRule.onNodeWithTag("tab_blur").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Keep subject sharp").assertIsDisplayed()
        composeRule.onNodeWithTag("switch_blur_keep_subject_sharp").assertIsEnabled().assertIsOn()
        composeRule.onNodeWithTag("switch_blur_keep_subject_sharp").performClick()
        composeRule.waitForIdle()
        assertFalse((vm.screenState.value as EditorScreenState.Ready).params.look.subject.protectBlur)
        composeRule.onNodeWithTag("switch_blur_keep_subject_sharp").assertIsOff()

        // Tap "Mask settings" from Blur tab -> switches to Subject tab & reveals Protect from blur
        composeRule.onNodeWithTag("btn_blur_mask_settings").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(EditorTab.SUBJECT, (vm.screenState.value as EditorScreenState.Ready).activeTab)
        composeRule.onNodeWithTag("subject_row_protect_blur").assertIsDisplayed()
        composeRule.onNodeWithTag("switch_protect_blur").assertIsOff()

        // Flip in Subject tab -> back in Blur tab is ON
        composeRule.onNodeWithTag("switch_protect_blur").performClick()
        composeRule.waitForIdle()
        assertTrue((vm.screenState.value as EditorScreenState.Ready).params.look.subject.protectBlur)
        composeRule.onNodeWithTag("switch_protect_blur").assertIsOn()
        composeRule.onNodeWithTag("tab_blur").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("switch_blur_keep_subject_sharp").assertIsOn()

        // 2. Vignette tab: toggle "Keep subject bright" -> Subject tab matches; toggle in Subject -> Vignette tab matches
        composeRule.onNodeWithTag("tab_vignette").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Keep subject bright").assertIsDisplayed()
        composeRule.onNodeWithTag("switch_vignette_keep_subject_bright").assertIsEnabled().assertIsOff()
        composeRule.onNodeWithTag("switch_vignette_keep_subject_bright").performClick()
        composeRule.waitForIdle()
        assertTrue((vm.screenState.value as EditorScreenState.Ready).params.look.subject.protectVignette)
        composeRule.onNodeWithTag("switch_vignette_keep_subject_bright").assertIsOn()

        // Tap "Mask settings" from Vignette tab -> switches to Subject tab & reveals Protect from vignette
        composeRule.onNodeWithTag("btn_vignette_mask_settings").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(EditorTab.SUBJECT, (vm.screenState.value as EditorScreenState.Ready).activeTab)
        composeRule.onNodeWithTag("subject_row_protect_vignette").assertIsDisplayed()
        composeRule.onNodeWithTag("switch_protect_vignette").assertIsOn()

        // Flip in Subject tab -> back in Vignette tab is OFF
        composeRule.onNodeWithTag("switch_protect_vignette").performClick()
        composeRule.waitForIdle()
        assertFalse((vm.screenState.value as EditorScreenState.Ready).params.look.subject.protectVignette)
        composeRule.onNodeWithTag("tab_vignette").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("switch_vignette_keep_subject_bright").assertIsOff()
    }

    @Test
    fun `no subject disables switches, shows No subject found reason, and keeps Mask settings clickable`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val projectId = createProject(hasMask = false)
        val vm = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to projectId)))

        composeRule.setContent {
            EditorScreen(onBack = {}, viewModel = vm)
        }
        val ready = waitForEditorReady(vm)
        assertEquals(SubjectStatus.NO_SUBJECT, ready.subjectStatus)
        assertFalse(ready.hasSubjectMask)
        composeRule.waitForIdle()

        // Blur tab: switch disabled, "No subject found" shown, Mask settings navigates to Subject
        composeRule.onNodeWithTag("tab_blur").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("switch_blur_keep_subject_sharp").assertIsNotEnabled()
        composeRule.onNodeWithTag("blur_subject_status_reason").assertIsDisplayed()
        composeRule.onNodeWithText("No subject found").assertIsDisplayed()
        composeRule.onNodeWithTag("btn_blur_mask_settings").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(EditorTab.SUBJECT, (vm.screenState.value as EditorScreenState.Ready).activeTab)

        // Vignette tab: switch disabled, "No subject found" shown, Mask settings navigates to Subject
        composeRule.onNodeWithTag("tab_vignette").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("switch_vignette_keep_subject_bright").assertIsNotEnabled()
        composeRule.onNodeWithTag("vignette_subject_status_reason").assertIsDisplayed()
        composeRule.onNodeWithText("No subject found").assertIsDisplayed()
        composeRule.onNodeWithTag("btn_vignette_mask_settings").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(EditorTab.SUBJECT, (vm.screenState.value as EditorScreenState.Ready).activeTab)
    }
}
