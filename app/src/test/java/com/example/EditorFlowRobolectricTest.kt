package com.example

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.example.data.ProjectRepository
import com.example.imaging.SyntheticPhotoGenerator
import com.example.model.AspectMode
import com.example.model.BuiltInPresets
import com.example.model.EditParams
import com.example.model.Geometry
import com.example.model.Look
import com.example.ui.EditorScreenState
import com.example.ui.EditorTab
import com.example.ui.EditorViewModel
import com.example.ui.HomeViewModel
import com.example.ui.screens.EditorScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.theme.VignetteWallTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp")
class EditorFlowRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @After
    fun cleanupProjects() {
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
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
                throw AssertionError("EditorViewModel entered Error state: ${cur.message}")
            }
            cur is EditorScreenState.Ready
        }
        return vm.screenState.value as EditorScreenState.Ready
    }

    @Test
    fun `home grid displays created project and supports multi-select duplicate and delete`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = ProjectRepository(app)
        val created = runBlocking {
            repo.deleteAllProjects()
            val bmp = SyntheticPhotoGenerator.generateTestPhoto(300, 400)
            try {
                repo.createProjectFromBitmap(bmp, Look.CLASSIC_OVAL, "builtin_classic_oval")
            } finally {
                bmp.recycle()
            }
        }

        val homeVm = HomeViewModel(app)
        var openedId: String? = null
        composeRule.setContent {
            VignetteWallTheme {
                HomeScreen(
                    viewModel = homeVm,
                    onOpenProject = { openedId = it },
                    onOpenSettings = {}
                )
            }
        }
        composeRule.waitUntil(timeoutMillis = 5000) {
            shadowOf(Looper.getMainLooper()).idle()
            homeVm.projects.value.isNotEmpty()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("project_tile_${created.id}").assertIsDisplayed()
        composeRule.onNodeWithTag("fab_pick_photo").assertIsDisplayed()

        // Tap opens project
        composeRule.onNodeWithTag("project_tile_${created.id}").performClick()
        assertEquals(created.id, openedId)

        // Multi-select duplicate & delete via ViewModel + UI actions
        homeVm.enterMultiSelect(created.id)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("btn_duplicate_selected").assertIsDisplayed().performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            shadowOf(Looper.getMainLooper()).idle()
            homeVm.projects.value.size == 2
        }

        val firstId = homeVm.projects.value.first().id
        homeVm.enterMultiSelect(firstId)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("btn_delete_selected").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("confirm_delete_projects").performClick()
        composeRule.waitUntil(timeoutMillis = 5000) {
            shadowOf(Looper.getMainLooper()).idle()
            homeVm.projects.value.size == 1
        }
    }

    @Test
    fun `editor viewmodel preserves aspect 1_1 crop on reopen, supports all tabs, undo redo, presets, and saves on exit`() {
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
            val savedGeom = Geometry(
                aspectMode = AspectMode.RATIO_1_1,
                zoom = 2.0f,
                panX = 0.05f,
                panY = -0.10f,
                rotation90 = 0,
                straighten = 5f,
                flipH = true
            )
            repo.saveParams(proj.id, EditParams(geometry = savedGeom, look = Look.CLASSIC_OVAL))
            repo.saveMeta(proj.id, proj.meta.copy(maskAttempted = true, hasMask = false))
            proj
        }

        val vm = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to created.id)))

        var backCalled = false
        composeRule.setContent {
            EditorScreen(
                onBack = { backCalled = true },
                viewModel = vm
            )
        }
        val ready = waitForEditorReady(vm)
        assertEquals(AspectMode.RATIO_1_1, ready.params.geometry.aspectMode)
        assertEquals(-0.10f, ready.params.geometry.panY, 1e-3f)
        assertTrue(ready.params.geometry.flipH)
        composeRule.waitForIdle()

        // Verify preview frame and all 6 tabs switch cleanly
        composeRule.onNodeWithTag("editor_preview_frame").assertIsDisplayed()
        composeRule.onNodeWithTag("tab_vignette").performClick()
        composeRule.waitForIdle()
        assertEquals(EditorTab.VIGNETTE, (vm.screenState.value as EditorScreenState.Ready).activeTab)
        composeRule.onNodeWithTag("editor_preview_frame").assertIsDisplayed()

        // Test numeric dialog validation + valid entry on Strength slider (long-press opens dialog)
        composeRule.onNodeWithTag("slider_vig_strength_value").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("numeric_dialog_input").performTextReplacement("999")
        composeRule.onNodeWithTag("numeric_dialog_confirm").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("numeric_dialog_input").performTextReplacement("42")
        composeRule.onNodeWithTag("numeric_dialog_confirm").performClick()
        composeRule.waitForIdle()
        assertEquals(42, (vm.screenState.value as EditorScreenState.Ready).params.look.vignette.strength)

        // Undo & Redo buttons work
        composeRule.onNodeWithTag("btn_undo").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(96, (vm.screenState.value as EditorScreenState.Ready).params.look.vignette.strength)
        composeRule.onNodeWithTag("btn_redo").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(42, (vm.screenState.value as EditorScreenState.Ready).params.look.vignette.strength)

        // Open custom color HSB section and apply hex
        composeRule.onNodeWithTag("btn_custom_color").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hex_color_input").performScrollTo().performTextReplacement("#336699")
        composeRule.waitForIdle()
        assertEquals(0xFF336699L, (vm.screenState.value as EditorScreenState.Ready).params.look.vignette.colorArgb)

        // Switch through Blur, Adjust, Subject, Presets
        composeRule.onNodeWithTag("tab_blur").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("slider_blur_amount").assertIsDisplayed()

        composeRule.onNodeWithTag("tab_adjust").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("slider_adj_brightness").assertIsDisplayed()

        composeRule.onNodeWithTag("tab_subject").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("switch_protect_vignette").assertIsNotEnabled()

        composeRule.onNodeWithTag("tab_presets").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("btn_save_current_preset").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("preset_name_input").performTextReplacement("My Custom Test")
        composeRule.onNodeWithTag("preset_name_confirm").performClick()
        composeRule.waitForIdle()

        // Apply a built-in preset and assert geometry (RATIO_1_1 + flipH) preserved
        vm.applyPreset(BuiltInPresets.SPOTLIGHT)
        composeRule.waitForIdle()
        val afterPreset = vm.screenState.value as EditorScreenState.Ready
        assertEquals(AspectMode.RATIO_1_1, afterPreset.params.geometry.aspectMode)
        assertTrue(afterPreset.params.geometry.flipH)
        assertTrue(afterPreset.params.look.approxEquals(BuiltInPresets.SPOTLIGHT.look))

        // Tapping back saves immediately (NonCancellable)
        composeRule.onNodeWithTag("btn_editor_back").performClick()
        assertTrue(backCalled)
        composeRule.waitUntil(timeoutMillis = 5000) {
            shadowOf(Looper.getMainLooper()).idle()
            runBlocking {
                val r = repo.loadProject(created.id)
                r != null && r.params.look.approxEquals(BuiltInPresets.SPOTLIGHT.look)
            }
        }
        val reloaded = runBlocking { repo.loadProject(created.id) }
        assertNotNull(reloaded)
        assertTrue(reloaded!!.params.look.approxEquals(BuiltInPresets.SPOTLIGHT.look))
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp")
    fun `apply sheet disables wallpaper actions when aspect is not 9_20 portrait and enables them for 9_20 portrait`() {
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
            repo.saveParams(
                proj.id,
                EditParams(geometry = Geometry(aspectMode = AspectMode.RATIO_4_5), look = Look.CLASSIC_OVAL)
            )
            repo.saveMeta(proj.id, proj.meta.copy(maskAttempted = true, hasMask = false))
            proj
        }

        val vm = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to created.id)))
        composeRule.setContent {
            EditorScreen(onBack = {}, viewModel = vm)
        }
        waitForEditorReady(vm)
        composeRule.waitForIdle()

        // Non-wallpaper aspect disables Home/Lock/Both and enables Save to Gallery
        composeRule.onNodeWithTag("btn_apply").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("apply_set_home").assertIsNotEnabled()
        composeRule.onNodeWithTag("apply_set_lock").assertIsNotEnabled()
        composeRule.onNodeWithTag("apply_set_both").assertIsNotEnabled()
        composeRule.onNodeWithTag("apply_save_gallery").performScrollTo().assertIsDisplayed().assertIsEnabled()

        // Switch to 9:20 portrait while state updates -> Home/Lock/Both enable immediately
        val ready = vm.screenState.value as EditorScreenState.Ready
        vm.applyDiscreteEdit(
            ready.params.withGeometry(ready.params.geometry.copy(aspectMode = AspectMode.RATIO_9_20, isLandscape = false)),
            touchedGeometry = true
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("apply_set_home").assertIsEnabled()
        composeRule.onNodeWithTag("apply_set_lock").assertIsEnabled()
        composeRule.onNodeWithTag("apply_set_both").assertIsEnabled()
    }
}
