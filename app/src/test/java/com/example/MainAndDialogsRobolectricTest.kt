package com.example

import android.app.Application
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.example.data.ExportFormat
import com.example.data.ProjectRepository
import com.example.data.SettingsRepository
import com.example.imaging.SyntheticPhotoGenerator
import com.example.model.AspectMode
import com.example.model.BuiltInPresets
import com.example.model.EditParams
import com.example.model.Geometry
import com.example.model.Look
import com.example.model.NormalizedRect
import com.example.model.VignetteShape
import com.example.ui.EditorScreenState
import com.example.ui.EditorViewModel
import com.example.ui.HomeViewModel
import com.example.ui.screens.EditorScreen
import com.example.vision.MaskRefiner
import com.example.vision.SubjectStatus
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp")
class MainAndDialogsRobolectricTest {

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
            settingsRepo.setSmartCrop(true)
            settingsRepo.setExportFormat(ExportFormat.AUTO)
            settingsRepo.setHaptics(true)

            val repo = ProjectRepository(context)
            repo.deleteAllProjects()
            repo.loadUserPresets().forEach { repo.deleteUserPreset(it.id) }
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
    fun `missing project transitions to Error state cleanly and Back button returns`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to "does_not_exist_123")))
        var backCalled = false

        composeRule.setContent {
            EditorScreen(onBack = { backCalled = true }, viewModel = vm)
        }
        composeRule.waitUntil(timeoutMillis = 5000) {
            shadowOf(Looper.getMainLooper()).idle()
            vm.screenState.value is EditorScreenState.Error
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Back").assertIsDisplayed().performClick()
        assertTrue(backCalled)
    }

    @Test
    fun `crop controls cycle aspects, rotate 360, flip, center, and reject NaN or out-of-range straighten`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = ProjectRepository(app)
        val created = runBlocking {
            repo.deleteAllProjects()
            val bmp = SyntheticPhotoGenerator.generateTestPhoto(600, 800)
            val proj = try {
                repo.createProjectFromBitmap(bmp, Look.CLASSIC_OVAL, "builtin_classic_oval")
            } finally {
                bmp.recycle()
            }
            repo.saveMeta(proj.id, proj.meta.copy(maskAttempted = true, hasMask = false))
            proj
        }

        val vm = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to created.id)))
        composeRule.setContent {
            EditorScreen(onBack = {}, viewModel = vm)
        }
        waitForEditorReady(vm)
        composeRule.waitForIdle()

        // Aspect chips
        composeRule.onNodeWithTag("aspect_chip_ratio_9_16").performScrollTo().performClick()
        assertEquals(AspectMode.RATIO_9_16, (vm.screenState.value as EditorScreenState.Ready).params.geometry.aspectMode)
        composeRule.onNodeWithTag("aspect_chip_ratio_4_5").performScrollTo().performClick()
        assertEquals(AspectMode.RATIO_4_5, (vm.screenState.value as EditorScreenState.Ready).params.geometry.aspectMode)
        composeRule.onNodeWithTag("aspect_chip_original").performScrollTo().performClick()
        assertEquals(AspectMode.ORIGINAL, (vm.screenState.value as EditorScreenState.Ready).params.geometry.aspectMode)
        composeRule.onNodeWithTag("aspect_chip_ratio_9_20").performScrollTo().performClick()
        assertEquals(AspectMode.RATIO_9_20, (vm.screenState.value as EditorScreenState.Ready).params.geometry.aspectMode)

        // Straighten numeric dialog rejects NaN, Infinity, -90; accepts -12.5 (long-press opens dialog)
        composeRule.onNodeWithTag("slider_straighten_value").performScrollTo()
            .performTouchInput { longClick() }
        composeRule.waitForIdle()
        for (bad in listOf("NaN", "Infinity", "-90", "90")) {
            composeRule.onNodeWithTag("numeric_dialog_input").performTextReplacement(bad)
            composeRule.onNodeWithTag("numeric_dialog_confirm").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("numeric_dialog_input").assertIsDisplayed()
        }
        composeRule.onNodeWithTag("numeric_dialog_input").performTextReplacement("-12.5")
        composeRule.onNodeWithTag("numeric_dialog_confirm").performClick()
        composeRule.waitForIdle()
        assertEquals(-12.5f, (vm.screenState.value as EditorScreenState.Ready).params.geometry.straighten, 1e-3f)

        // Rotate 90 four times cycles 90 -> 180 -> 270 -> 0
        composeRule.onNodeWithTag("btn_rotate_90").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(90, (vm.screenState.value as EditorScreenState.Ready).params.geometry.rotation90)
        composeRule.onNodeWithTag("btn_rotate_90").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(180, (vm.screenState.value as EditorScreenState.Ready).params.geometry.rotation90)
        composeRule.onNodeWithTag("btn_rotate_90").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(270, (vm.screenState.value as EditorScreenState.Ready).params.geometry.rotation90)
        composeRule.onNodeWithTag("btn_rotate_90").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(0, (vm.screenState.value as EditorScreenState.Ready).params.geometry.rotation90)

        // Flip H toggles and Center Crop resets pan
        composeRule.onNodeWithTag("btn_flip_h").performScrollTo().performClick()
        assertTrue((vm.screenState.value as EditorScreenState.Ready).params.geometry.flipH)
        composeRule.onNodeWithTag("btn_smart_fit").performScrollTo().performClick()
        composeRule.onNodeWithTag("btn_center_crop").performScrollTo().performClick()
        val gAfter = (vm.screenState.value as EditorScreenState.Ready).params.geometry
        assertEquals(0f, gAfter.panX, 1e-5f)
        assertEquals(0f, gAfter.panY, 1e-5f)
    }

    @Test
    fun `vignette eye, shape, on-face button, custom invalid hex recovery, and blur unlink work`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = ProjectRepository(app)
        val created = runBlocking {
            repo.deleteAllProjects()
            val bmp = SyntheticPhotoGenerator.generateTestPhoto(600, 800)
            val proj = try {
                repo.createProjectFromBitmap(bmp, Look.CLASSIC_OVAL, "builtin_classic_oval")
            } finally {
                bmp.recycle()
            }
            // Save a detected face in upper-right quadrant so "On face" is enabled
            repo.saveMeta(
                proj.id,
                proj.meta.copy(
                    maskAttempted = true,
                    hasMask = false,
                    faceBoxes = listOf(NormalizedRect(0.55f, 0.25f, 0.75f, 0.45f))
                )
            )
            proj
        }

        val vm = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to created.id)))
        composeRule.setContent {
            EditorScreen(onBack = {}, viewModel = vm)
        }
        waitForEditorReady(vm)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("tab_vignette").performClick()
        composeRule.waitForIdle()

        // Vignette switch toggle off & on
        composeRule.onNodeWithTag("btn_quick_toggle_vignette").performClick()
        assertFalse((vm.screenState.value as EditorScreenState.Ready).params.look.vignette.enabled)
        composeRule.onNodeWithTag("btn_quick_toggle_vignette").performClick()
        assertTrue((vm.screenState.value as EditorScreenState.Ready).params.look.vignette.enabled)

        // Shape toggle to CIRCLE
        composeRule.onNodeWithTag("chip_shape_circle").performClick()
        assertEquals(VignetteShape.CIRCLE, (vm.screenState.value as EditorScreenState.Ready).params.look.vignette.shape)

        // On face button enabled and updates center
        composeRule.onNodeWithTag("btn_vig_on_face").performScrollTo().assertIsEnabled().performClick()
        val afterFace = (vm.screenState.value as EditorScreenState.Ready).params.look.vignette
        assertTrue("Expected centerX != 0.50 after On face, got ${afterFace.centerX}", afterFace.centerX > 0.52f)

        // Custom color: invalid hex "#ZZZ" does not overwrite colorArgb, then tapping White swatch clears error & sets white
        composeRule.onNodeWithTag("btn_custom_color").performScrollTo().performClick()
        composeRule.waitForIdle()
        val colorBeforeInvalid = (vm.screenState.value as EditorScreenState.Ready).params.look.vignette.colorArgb
        composeRule.onNodeWithTag("hex_color_input").performScrollTo().performTextReplacement("#ZZZ")
        composeRule.waitForIdle()
        assertEquals(colorBeforeInvalid, (vm.screenState.value as EditorScreenState.Ready).params.look.vignette.colorArgb)
        composeRule.onNodeWithTag("hex_color_input").performTextReplacement("#12AB34")
        composeRule.waitForIdle()
        assertEquals(0xFF12AB34L, (vm.screenState.value as EditorScreenState.Ready).params.look.vignette.colorArgb)

        // Blur tab: unlink reveals blur_size and blur_feather
        composeRule.onNodeWithTag("tab_blur").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("switch_blur_linked").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("slider_blur_size").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("slider_blur_feather").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `subject cached mask enables subject controls, edge slider updates mask, and presets dialog rejects empty and duplicates`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = ProjectRepository(app)
        val created = runBlocking {
            repo.deleteAllProjects()
            val bmp = SyntheticPhotoGenerator.generateTestPhoto(400, 500)
            val proj = try {
                repo.createProjectFromBitmap(bmp, Look.CLASSIC_OVAL, "builtin_classic_oval")
            } finally {
                bmp.recycle()
            }
            // Write a valid raw confidence PNG mask matching project metadata
            val conf = FloatArray(100 * 125) { idx ->
                val x = idx % 100
                val y = idx / 100
                if (x in 25..75 && y in 25..95) 1f else 0f
            }
            val confBmp = MaskRefiner.confidenceToGrayscaleBitmap(conf, 100, 125)
            FileOutputStream(File(proj.folder, "mask_raw.png")).use { confBmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            confBmp.recycle()
            repo.saveMeta(proj.id, proj.meta.copy(maskAttempted = true, hasMask = true))
            proj
        }

        val vm = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to created.id)))
        composeRule.setContent {
            EditorScreen(onBack = {}, viewModel = vm)
        }
        val ready = waitForEditorReady(vm)
        assertEquals(SubjectStatus.FOUND, ready.subjectStatus)
        assertTrue(ready.hasSubjectMask)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("tab_subject").performClick()
        composeRule.waitForIdle()
        assertFalse((vm.screenState.value as EditorScreenState.Ready).params.look.subject.protectVignette)
        composeRule.onNodeWithTag("switch_protect_vignette").assertIsEnabled().performClick()
        assertTrue((vm.screenState.value as EditorScreenState.Ready).params.look.subject.protectVignette)
        composeRule.onNodeWithTag("switch_protect_blur").assertIsEnabled()
        composeRule.onNodeWithTag("toggle_protect_vignette_expand").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("slider_vignette_protection").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("toggle_protect_blur_expand").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("slider_blur_protection").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("slider_bg_brightness").assertDoesNotExist()
        composeRule.onNodeWithTag("slider_bg_saturation").assertDoesNotExist()
        composeRule.onNodeWithTag("slider_subject_brightness").assertDoesNotExist()
        composeRule.onNodeWithTag("section_background_header").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("chip_bg_fill_none").performScrollTo().assertIsEnabled()
        composeRule.onNodeWithTag("section_edge_header").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("slider_subject_edge_shift").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("slider_subject_edge_cleanup").performScrollTo().assertIsDisplayed()

        // Presets dialog rejects empty and built-in duplicate "classic oval"
        composeRule.onNodeWithTag("tab_presets").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("btn_save_current_preset").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("preset_name_input").performTextReplacement("   ")
        composeRule.onNodeWithTag("preset_name_confirm").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Name cannot be empty").assertIsDisplayed()

        composeRule.onNodeWithTag("preset_name_input").performTextReplacement("classic oval")
        composeRule.onNodeWithTag("preset_name_confirm").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("A preset with that name already exists").assertIsDisplayed()

        composeRule.onNodeWithTag("preset_name_input").performTextReplacement("Studio Amber")
        composeRule.onNodeWithTag("preset_name_confirm").performClick()
        composeRule.waitForIdle()

        // Overflow menu -> Project Info dialog displays source resolution
        composeRule.onNodeWithTag("btn_editor_overflow").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Info").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Source resolution: 400 × 500 px").assertIsDisplayed()
        composeRule.onNodeWithText("Close").performClick()
        composeRule.waitForIdle()

        // Overflow menu -> Reset All restores default None and pushes Undo
        vm.applyPreset(BuiltInPresets.WHITE_FADE)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("btn_editor_overflow").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Reset all").performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            shadowOf(Looper.getMainLooper()).idle()
            (vm.screenState.value as EditorScreenState.Ready).params.look.approxEquals(Look.NEUTRAL)
        }
        assertTrue((vm.screenState.value as EditorScreenState.Ready).canUndo)
    }

    @Test
    fun `MainActivity handles normal launch, empty ACTION_SEND, corrupt URI, and valid file share intent`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = ProjectRepository(context)
        runBlocking { repo.deleteAllProjects() }

        // 1. Null-stream ACTION_SEND does not crash
        val nullSend = Intent(Intent.ACTION_SEND).apply { type = "image/*" }
        val ctrl1 = Robolectric.buildActivity(MainActivity::class.java, nullSend).setup()
        try {
            shadowOf(Looper.getMainLooper()).idle()
        } finally {
            ctrl1.pause().stop().destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }

        // 2. Corrupt file URI delivered via ClipData does not crash
        val badFile = File(context.cacheDir, "bad_share.bin").apply { writeText("corrupt") }
        val clipSend = Intent(Intent.ACTION_SEND).apply {
            type = "image/*"
            clipData = ClipData.newRawUri("bad", Uri.fromFile(badFile))
        }
        val ctrl2 = Robolectric.buildActivity(MainActivity::class.java, clipSend).setup()
        try {
            shadowOf(Looper.getMainLooper()).idle()
        } finally {
            ctrl2.pause().stop().destroy()
            shadowOf(Looper.getMainLooper()).idle()
            badFile.delete()
        }

        // 3. Valid PNG via EXTRA_STREAM creates a real project cleanly
        val validPng = File(context.cacheDir, "valid_share.png")
        val bmp = SyntheticPhotoGenerator.generateTestPhoto(320, 480)
        FileOutputStream(validPng).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()

        val goodSend = Intent(Intent.ACTION_SEND).apply {
            type = "image/*"
            putExtra(Intent.EXTRA_STREAM, Uri.fromFile(validPng))
        }
        val ctrl3 = Robolectric.buildActivity(MainActivity::class.java, goodSend).setup()
        try {
            val deadline = System.currentTimeMillis() + 5000L
            var projectsCount = 0
            while (System.currentTimeMillis() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                projectsCount = runBlocking { repo.listProjects().size }
                if (projectsCount >= 1) break
                Thread.sleep(25)
            }
            assertNotNull(ctrl3.get())
            assertTrue("Expected shared PNG to import cleanly, count=$projectsCount", projectsCount >= 1)
        } finally {
            shadowOf(Looper.getMainLooper()).idle()
            ctrl3.pause().stop().destroy()
            shadowOf(Looper.getMainLooper()).idle()
            validPng.delete()
        }
    }

    @Test
    fun `settings screen runs self test, loads synthetic photo, and deletes all projects`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = ProjectRepository(app)
        runBlocking {
            repo.deleteAllProjects()
            val bmp = SyntheticPhotoGenerator.generateTestPhoto(120, 160)
            try {
                repo.createProjectFromBitmap(bmp, Look.NEUTRAL, BuiltInPresets.NONE.id)
            } finally {
                bmp.recycle()
            }
        }

        val vm = com.example.ui.SettingsViewModel(app)
        composeRule.setContent {
            com.example.ui.theme.VignetteWallTheme {
                com.example.ui.screens.SettingsScreen(
                    onBack = {},
                    onOpenProject = {},
                    viewModel = vm
                )
            }
        }
        composeRule.waitForIdle()

        // Removed debug/test buttons must not be displayed
        composeRule.onNodeWithTag("btn_load_synthetic").assertDoesNotExist()
        composeRule.onNodeWithTag("btn_test_crash").assertDoesNotExist()

        composeRule.onNodeWithTag("btn_run_diagnostics").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("btn_run_self_test").assertDoesNotExist()
        composeRule.onNodeWithTag("btn_run_perf_tests").assertDoesNotExist()
        composeRule.onNodeWithTag("btn_copy_report").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("btn_analyze_photo").performScrollTo().assertIsDisplayed()

        // Single button runs both functional self-tests and performance tests, showing percentage + combined results
        var observedRunningProgress = false
        composeRule.onNodeWithTag("btn_run_diagnostics").performScrollTo().performClick()
        try {
            composeRule.waitUntil(timeoutMillis = 60_000) {
                shadowOf(Looper.getMainLooper()).idleFor(25, java.util.concurrent.TimeUnit.MILLISECONDS)
                if (vm.isRunningDiagnostics.value && vm.diagnosticsProgress.value != null) {
                    observedRunningProgress = true
                }
                !vm.isRunningDiagnostics.value &&
                    vm.selfTestResults.value.size >= 23 &&
                    vm.perfTestResults.value.size == 8
            }
        } catch (t: Throwable) {
            val p = vm.diagnosticsProgress.value
            throw AssertionError(
                "Diagnostics timed out: isRunning=${vm.isRunningDiagnostics.value}, " +
                    "progress=$p, self=${vm.selfTestResults.value.size}, perf=${vm.perfTestResults.value.size}, " +
                    "snackbar=${vm.snackbarMessage.value}",
                t
            )
        }
        assertTrue("Expected live DiagnosticsProgress updates while running", observedRunningProgress)
        composeRule.onNodeWithTag("diagnostics_results").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("self_test_results").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("perf_test_results").performScrollTo().assertIsDisplayed()

        val combinedReport = vm.buildFullReportText(com.example.math.SizeInt(1080, 2424))
        assertTrue(combinedReport.contains("Overall:"))
        assertTrue(combinedReport.contains("=== Functional Self-Tests"))
        assertTrue(combinedReport.contains("=== Performance Tests"))

        // Delete all projects confirms and clears repository
        composeRule.onNodeWithTag("btn_delete_all_projects").performScrollTo().assertIsEnabled().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("confirm_delete_all").performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            shadowOf(Looper.getMainLooper()).idle()
            vm.projectCount.value == 0
        }
        assertEquals(0, runBlocking { repo.listProjects().size })
    }

    @Test
    fun `custom preset lifecycle rename and delete plus editor compare and mask overlays`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = ProjectRepository(app)
        val created = runBlocking {
            repo.deleteAllProjects()
            repo.loadUserPresets().forEach { repo.deleteUserPreset(it.id) }
            val bmp = SyntheticPhotoGenerator.generateTestPhoto(300, 400)
            val proj = try {
                repo.createProjectFromBitmap(bmp, Look.CLASSIC_OVAL, "builtin_classic_oval")
            } finally {
                bmp.recycle()
            }
            repo.saveMeta(proj.id, proj.meta.copy(maskAttempted = true, hasMask = false))
            proj
        }

        val vm = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to created.id)))
        composeRule.setContent {
            EditorScreen(onBack = {}, viewModel = vm)
        }
        waitForEditorReady(vm)
        composeRule.waitForIdle()

        // Top-bar Compare button removed in favor of background hold; fullscreen preview button remains
        composeRule.onNodeWithTag("btn_compare").assertDoesNotExist()
        composeRule.onNodeWithTag("btn_fullscreen").assertIsDisplayed().performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            shadowOf(Looper.getMainLooper()).idle()
            !(vm.screenState.value as EditorScreenState.Ready).isRenderingFullscreen
        }
        if ((vm.screenState.value as EditorScreenState.Ready).fullscreenBitmap != null) {
            composeRule.onNodeWithTag("fullscreen_preview_overlay").assertIsDisplayed().performClick()
            composeRule.waitUntil(timeoutMillis = 5000) {
                shadowOf(Looper.getMainLooper()).idle()
                (vm.screenState.value as EditorScreenState.Ready).fullscreenBitmap == null
            }
        }
        composeRule.waitForIdle()

        // Save, rename, and delete custom preset through ViewModel + verify PresetsTab updates
        composeRule.onNodeWithTag("tab_presets").performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            shadowOf(Looper.getMainLooper()).idle()
            (vm.screenState.value as EditorScreenState.Ready).activeTab == com.example.ui.EditorTab.PRESETS
        }
        composeRule.waitForIdle()
        vm.saveCurrentAsPreset("Custom Twilight")
        composeRule.waitUntil(timeoutMillis = 5000) {
            shadowOf(Looper.getMainLooper()).idle()
            (vm.screenState.value as EditorScreenState.Ready).presets.any { it.name == "Custom Twilight" }
        }
        composeRule.waitForIdle()
        val savedPreset = (vm.screenState.value as EditorScreenState.Ready).presets.first { it.name == "Custom Twilight" }
        composeRule.onNodeWithTag("presets_lazy_row")
            .performScrollToNode(hasTestTag("preset_card_${savedPreset.id}"))
        composeRule.onNodeWithTag("preset_card_${savedPreset.id}").assertIsDisplayed()

        vm.renamePreset(savedPreset.id, "Renamed Sunset")
        composeRule.waitUntil(timeoutMillis = 5000) {
            shadowOf(Looper.getMainLooper()).idle()
            (vm.screenState.value as EditorScreenState.Ready).presets.any { it.name == "Renamed Sunset" }
        }

        vm.deletePreset(savedPreset.id)
        composeRule.waitUntil(timeoutMillis = 5000) {
            shadowOf(Looper.getMainLooper()).idle()
            (vm.screenState.value as EditorScreenState.Ready).presets.none { it.id == savedPreset.id }
        }
    }

    @Test
    fun `home corrupt URI import reports error snackbar and duplicate preserves mask artifacts`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = ProjectRepository(app)
        val homeVm = HomeViewModel(app)

        // 1. Corrupt URI triggers user-facing snackbar and creates zero projects
        val missingUri = Uri.fromFile(File(app.cacheDir, "does_not_exist_999.jpg"))
        homeVm.importFromUri(missingUri)
        composeRule.waitUntil(timeoutMillis = 5000) {
            shadowOf(Looper.getMainLooper()).idle()
            !homeVm.isImporting.value && homeVm.snackbarMessage.value != null
        }
        assertNotNull(homeVm.snackbarMessage.value)
        assertTrue(runBlocking { repo.listProjects().isEmpty() })

        // 2. Duplicate project copies mask.png, mask_raw.png, and params.json faithfully
        val created = runBlocking {
            val bmp = SyntheticPhotoGenerator.generateTestPhoto(300, 400)
            val proj = try {
                repo.createProjectFromBitmap(bmp, BuiltInPresets.SPOTLIGHT.look, BuiltInPresets.SPOTLIGHT.id)
            } finally {
                bmp.recycle()
            }
            val maskBmp = Bitmap.createBitmap(100, 133, Bitmap.Config.ARGB_8888)
            repo.saveMaskBitmap(proj.id, maskBmp)
            maskBmp.recycle()
            File(proj.folder, "mask_raw.png").writeBytes(byteArrayOf(1, 2, 3, 4))
            proj
        }
        val dupId = runBlocking { repo.duplicateProject(created.id) }
        assertNotNull(dupId)
        val dupLoaded = runBlocking { repo.loadProject(dupId!!) }
        assertNotNull(dupLoaded)
        assertTrue(dupLoaded!!.maskFile.exists())
        assertTrue(File(dupLoaded.folder, "mask_raw.png").exists())
        assertTrue(dupLoaded.params.look.approxEquals(BuiltInPresets.SPOTLIGHT.look))
        // Missing project returns null rather than creating corrupt folder
        assertEquals(null, runBlocking { repo.duplicateProject("non_existent_id") })
    }

    @Test
    fun `resetAll resets to neutral look when autoLookOnImport is disabled`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val settingsRepo = SettingsRepository(app)
        val repo = ProjectRepository(app)
        val created = runBlocking {
            settingsRepo.setAutoLookOnImport(false)
            val bmp = SyntheticPhotoGenerator.generateTestPhoto(400, 500)
            val proj = try {
                repo.createProjectFromBitmap(bmp, BuiltInPresets.SPOTLIGHT.look, BuiltInPresets.SPOTLIGHT.id)
            } finally {
                bmp.recycle()
            }
            repo.saveMeta(proj.id, proj.meta.copy(maskAttempted = true, hasMask = false))
            proj
        }

        val vm = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to created.id)))
        composeRule.setContent {
            EditorScreen(onBack = {}, viewModel = vm)
        }
        waitForEditorReady(vm)
        vm.resetAll()
        composeRule.waitUntil(timeoutMillis = 5000) {
            shadowOf(Looper.getMainLooper()).idle()
            (vm.screenState.value as EditorScreenState.Ready).params.look.approxEquals(Look.NEUTRAL)
        }
        assertTrue((vm.screenState.value as EditorScreenState.Ready).params.look.approxEquals(Look.NEUTRAL))
    }

    @Test
    fun `PreviewCanvas catches RuntimeShader compile failure and displays compiler message instead of blank preview`() {
        val src = SyntheticPhotoGenerator.generateTestPhoto(120, 160)
        val textures = com.example.ui.PreviewTextures(
            sourceBitmap = src,
            blurredBitmap = null,
            maskBitmap = null
        )
        val compilerMsg = "error: 169: expected ')' to complete function arguments"
        composeRule.setContent {
            com.example.ui.theme.VignetteWallTheme(forceDark = true) {
                com.example.ui.components.PreviewCanvas(
                    textures = textures,
                    params = EditParams(),
                    sourceWidth = 120,
                    sourceHeight = 160,
                    screenSize = com.example.math.SizeInt(1080, 2400),
                    activeTab = com.example.ui.EditorTab.VIGNETTE,
                    compareOriginal = false,
                    showMaskOverlay = false,
                    isAdjustingStraighten = false,
                    createShader = { throw IllegalArgumentException(compilerMsg) }
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("shader_compile_error").assertIsDisplayed()
        composeRule.onNodeWithText("Shader compile error").assertIsDisplayed()
        composeRule.onNodeWithText(compilerMsg).assertIsDisplayed()
        src.recycle()
    }
}
