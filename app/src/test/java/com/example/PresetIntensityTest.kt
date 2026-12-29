package com.example

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.example.data.ProjectRepository
import com.example.imaging.SyntheticPhotoGenerator
import com.example.model.AdjustParams
import com.example.model.AppJson
import com.example.model.AspectMode
import com.example.model.BlurParams
import com.example.model.BuiltInPresets
import com.example.model.EditParams
import com.example.model.Geometry
import com.example.model.Look
import com.example.model.Preset
import com.example.model.SubjectParams
import com.example.model.ToneAdjust
import com.example.model.VignetteParams
import com.example.model.VignetteShape
import com.example.ui.EditorScreenState
import com.example.ui.EditorViewModel
import com.example.ui.screens.EditorScreen
import com.example.ui.theme.VignetteWallTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp")
class PresetIntensityTest {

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

    private fun createTestProjectId(
        app: Application,
        initialLook: Look = Look.CLASSIC_OVAL,
        appliedPresetId: String? = BuiltInPresets.CLASSIC_OVAL.id
    ): String = runBlocking {
        val repo = ProjectRepository(app)
        repo.deleteAllProjects()
        val bmp = SyntheticPhotoGenerator.generateTestPhoto(240, 320)
        try {
            repo.createProjectFromBitmap(bmp, initialLook, appliedPresetId).id
        } finally {
            bmp.recycle()
        }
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

    private fun waitForVmReady(vm: EditorViewModel): EditorScreenState.Ready {
        runBlocking {
            kotlinx.coroutines.withTimeout(10_000L) {
                while (vm.screenState.value !is EditorScreenState.Ready) {
                    shadowOf(Looper.getMainLooper()).idle()
                    kotlinx.coroutines.delay(10L)
                }
            }
        }
        return vm.screenState.value as EditorScreenState.Ready
    }

    private fun richLook(
        vignetteEnabled: Boolean = true,
        blurEnabled: Boolean = true,
        bgFillColorArgb: Long? = null
    ): Look = Look(
        vignette = VignetteParams(
            enabled = vignetteEnabled,
            shape = VignetteShape.CIRCLE,
            strength = 77,
            size = 42,
            feather = 63,
            roundness = 25,
            stretch = -18,
            centerX = 0.37f,
            centerY = 0.61f,
            colorArgb = 0xFF1A2B3CL
        ),
        blur = BlurParams(
            enabled = blurEnabled,
            amount = 65,
            linked = false,
            size = 38,
            feather = 71
        ),
        adjust = AdjustParams(
            image = ToneAdjust(
                brightness = -33,
                contrast = 41,
                shadows = -59,
                highlights = 27,
                saturation = -15,
                warmth = 49
            ),
            subject = ToneAdjust(
                brightness = 19,
                contrast = -23,
                shadows = 31,
                highlights = -47,
                saturation = 53,
                warmth = -11
            ),
            background = ToneAdjust(
                brightness = -81,
                contrast = 17,
                shadows = -29,
                highlights = -63,
                saturation = -43,
                warmth = 37
            )
        ),
        subject = SubjectParams(
            protectVignette = true,
            protectBlur = false,
            vignetteProtection = 73,
            blurProtection = 44,
            edgeSoftness = 22,
            bgFillColorArgb = bgFillColorArgb,
            edgeShift = -13,
            edgeCleanup = 88
        )
    )

    @Test
    fun `scaledByIntensity at 100 returns stored preset look verbatim and 100 to 30 to 100 has zero drift`() {
        val original = richLook()
        val at100 = original.scaledByIntensity(100)
        assertSame(original, at100)
        assertEquals(original, at100)

        val at30 = original.scaledByIntensity(30)
        assertEquals(23, at30.vignette.strength)
        assertEquals(20, at30.blur.amount)
        assertEquals(-10, at30.adjust.image.brightness)
        assertEquals(12, at30.adjust.image.contrast)
        assertEquals(-18, at30.adjust.image.shadows)
        assertEquals(8, at30.adjust.image.highlights)
        assertEquals(-4, at30.adjust.image.saturation)
        assertEquals(15, at30.adjust.image.warmth)
        assertEquals(6, at30.adjust.subject.brightness)
        assertEquals(-7, at30.adjust.subject.contrast)
        assertEquals(9, at30.adjust.subject.shadows)
        assertEquals(-14, at30.adjust.subject.highlights)
        assertEquals(16, at30.adjust.subject.saturation)
        assertEquals(-3, at30.adjust.subject.warmth)
        assertEquals(-24, at30.adjust.background.brightness)
        assertEquals(5, at30.adjust.background.contrast)
        assertEquals(-9, at30.adjust.background.shadows)
        assertEquals(-19, at30.adjust.background.highlights)
        assertEquals(-13, at30.adjust.background.saturation)
        assertEquals(11, at30.adjust.background.warmth)

        // Scaling always starts from original preset, never from scaled look -> zero drift
        val backTo100 = original.scaledByIntensity(100)
        assertEquals(original, backTo100)

        // Unlisted fields stay identical at 0 and 30
        listOf(original.scaledByIntensity(0), at30).forEach { scaled ->
            assertEquals(original.vignette.enabled, scaled.vignette.enabled)
            assertEquals(original.vignette.shape, scaled.vignette.shape)
            assertEquals(original.vignette.size, scaled.vignette.size)
            assertEquals(original.vignette.feather, scaled.vignette.feather)
            assertEquals(original.vignette.roundness, scaled.vignette.roundness)
            assertEquals(original.vignette.stretch, scaled.vignette.stretch)
            assertEquals(original.vignette.centerX, scaled.vignette.centerX)
            assertEquals(original.vignette.centerY, scaled.vignette.centerY)
            assertEquals(original.vignette.colorArgb, scaled.vignette.colorArgb)
            assertEquals(original.blur.enabled, scaled.blur.enabled)
            assertEquals(original.blur.linked, scaled.blur.linked)
            assertEquals(original.blur.size, scaled.blur.size)
            assertEquals(original.blur.feather, scaled.blur.feather)
            assertEquals(original.subject, scaled.subject)
        }
    }

    @Test
    fun `old params json without presetIntensity loads as 100`() {
        val raw = """
            {
              "schemaVersion": 1,
              "geometry": { "aspectMode": "RATIO_9_20", "zoom": 1.0 },
              "look": {
                "vignette": { "enabled": true, "strength": 80, "size": 50, "feather": 50 }
              }
            }
        """.trimIndent()
        val decoded = AppJson.decodeFromString(EditParams.serializer(), raw)
        assertEquals(100, decoded.presetIntensity)
        assertEquals(80, decoded.look.vignette.strength)
    }

    @Test
    fun `intensity keeps geometry and myEdit untouched does not auto-enable and undoes in one step`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val customLook = richLook(vignetteEnabled = false, blurEnabled = false)
        val preset = runBlocking {
            val repo = ProjectRepository(app)
            repo.saveUserPreset("DisabledFX", customLook)
        }
        val projectId = createTestProjectId(app, initialLook = Look.CLASSIC_OVAL, appliedPresetId = BuiltInPresets.CLASSIC_OVAL.id)
        val vm = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to projectId)))

        composeRule.setContent {
            VignetteWallTheme(forceDark = true) {
                EditorScreen(onBack = {}, viewModel = vm)
            }
        }
        waitForEditorReady(vm)

        // Create a manual edit so myEditLook is populated
        vm.setVignetteStrengthLive(41)
        vm.commitGesture("vig_strength", false)
        vm.setAspectMode(AspectMode.RATIO_4_5)
        composeRule.waitForIdle()
        val beforePreset = vm.screenState.value as EditorScreenState.Ready
        val savedMyEdit = beforePreset.params.myEditLook
        val savedGeom = beforePreset.params.geometry

        // Apply custom preset with disabled vignette & blur
        vm.applyPreset(preset)
        composeRule.waitForIdle()
        val atPreset = vm.screenState.value as EditorScreenState.Ready
        assertEquals(100, atPreset.params.presetIntensity)
        assertEquals(customLook, atPreset.params.look)

        // Drag intensity 100 -> 50 -> 30 and commit once
        vm.setPresetIntensityLive(50)
        vm.setPresetIntensityLive(30)
        vm.commitGesture(null, false)
        composeRule.waitForIdle()

        val scaled = vm.screenState.value as EditorScreenState.Ready
        assertEquals(30, scaled.params.presetIntensity)
        assertEquals(customLook.scaledByIntensity(30), scaled.params.look)
        assertFalse("Intensity must not auto-enable vignette", scaled.params.look.vignette.enabled)
        assertFalse("Intensity must not auto-enable blur", scaled.params.look.blur.enabled)
        assertEquals("Geometry must remain unchanged", savedGeom, scaled.params.geometry)
        assertEquals("My edit must remain untouched", savedMyEdit, scaled.params.myEditLook)

        // One undo restores both look and presetIntensity
        vm.undo()
        composeRule.waitForIdle()
        val undone = vm.screenState.value as EditorScreenState.Ready
        assertEquals(100, undone.params.presetIntensity)
        assertEquals(customLook, undone.params.look)
        assertEquals(savedMyEdit, undone.params.myEditLook)
    }

    @Test
    fun `save and reopen keeps presetIntensity and tapping preset resets it to 100`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val projectId = createTestProjectId(app)

        val store1 = ViewModelStore()
        val vm1 = ViewModelProvider(
            store1,
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
                    return EditorViewModel(app, SavedStateHandle(mapOf("projectId" to projectId))) as T
                }
            }
        ).get("vm1", EditorViewModel::class.java)

        composeRule.setContent {
            VignetteWallTheme(forceDark = true) {
                EditorScreen(onBack = {}, viewModel = vm1)
            }
        }
        waitForEditorReady(vm1)

        vm1.setPresetIntensityLive(30)
        vm1.commitGesture(null, false)
        vm1.saveNow()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            vm1.lastSaveJob?.isCompleted != false
        }
        store1.clear()

        // Verify persisted params.json contains presetIntensity = 30
        val paramsJson = File(ProjectRepository(app).projectFolder(projectId), "params.json").readText()
        assertEquals(30, AppJson.decodeFromString(EditParams.serializer(), paramsJson).presetIntensity)

        val store2 = ViewModelStore()
        try {
            val vm2 = ViewModelProvider(
                store2,
                object : ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
                        return EditorViewModel(app, SavedStateHandle(mapOf("projectId" to projectId))) as T
                    }
                }
            ).get("vm2", EditorViewModel::class.java)
            val reopened = waitForVmReady(vm2)
            assertEquals(30, reopened.params.presetIntensity)
            assertEquals(BuiltInPresets.CLASSIC_OVAL.id, reopened.activePresetId)
            assertEquals(BuiltInPresets.CLASSIC_OVAL.look.scaledByIntensity(30), reopened.params.look)

            // Tapping another preset resets intensity to 100
            vm2.applyPreset(BuiltInPresets.SOFT_FADE)
            shadowOf(Looper.getMainLooper()).idle()
            val afterTap = vm2.screenState.value as EditorScreenState.Ready
            assertEquals(100, afterTap.params.presetIntensity)
            assertEquals(BuiltInPresets.SOFT_FADE.look, afterTap.params.look)
        } finally {
            store2.clear()
        }
    }

    @Test
    fun `intensity slider disabled with reason for none my edit edited look and bg fill and edited badge tracks scaled preset`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val bgPreset = runBlocking {
            ProjectRepository(app).saveUserPreset(
                "BgFill",
                richLook(bgFillColorArgb = 0xFF224466L)
            )
        }
        val projectId = createTestProjectId(app)
        val vm = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to projectId)))

        composeRule.setContent {
            VignetteWallTheme(forceDark = true) {
                EditorScreen(onBack = {}, viewModel = vm)
            }
        }
        waitForEditorReady(vm)

        composeRule.onNodeWithTag("tab_presets").performClick()
        composeRule.waitForIdle()

        // Active Classic Oval: enabled, no reason text, no Edited badge
        composeRule.onNodeWithTag("slider_preset_intensity").assertIsEnabled()
        composeRule.onNodeWithTag("preset_intensity_reason").assertTextEquals("")
        composeRule.onNodeWithTag("preset_edited_badge_${BuiltInPresets.CLASSIC_OVAL.id}", useUnmergedTree = true)
            .assertDoesNotExist()

        // Scaled Classic Oval at 40%: still enabled, still NO Edited badge
        vm.setPresetIntensityLive(40)
        vm.commitGesture(null, false)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("slider_preset_intensity").assertIsEnabled()
        composeRule.onNodeWithTag("preset_edited_badge_${BuiltInPresets.CLASSIC_OVAL.id}", useUnmergedTree = true)
            .assertDoesNotExist()

        // Manual edit diverges from scaled preset -> disabled with reason + Edited badge shown
        vm.setVignetteSizeLive(77)
        vm.commitGesture("vig_size", false)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("slider_preset_intensity").assertIsNotEnabled()
        composeRule.onNodeWithTag("preset_intensity_reason")
            .assertTextEquals(app.getString(R.string.preset_intensity_disabled_edited))
        composeRule.onNodeWithTag("preset_edited_badge_${BuiltInPresets.CLASSIC_OVAL.id}", useUnmergedTree = true)
            .assertIsDisplayed()

        // My edit: disabled with reason
        composeRule.onNodeWithTag("presets_lazy_row").performScrollToKey("__my_edit__")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("preset_card_my_edit").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("slider_preset_intensity").assertIsNotEnabled()
        composeRule.onNodeWithTag("preset_intensity_reason")
            .assertTextEquals(app.getString(R.string.preset_intensity_disabled_my_edit))

        // None: disabled with reason
        composeRule.onNodeWithTag("presets_lazy_row").performScrollToKey(BuiltInPresets.NONE.id)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("preset_card_${BuiltInPresets.NONE.id}").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("slider_preset_intensity").assertIsNotEnabled()
        composeRule.onNodeWithTag("preset_intensity_reason")
            .assertTextEquals(app.getString(R.string.preset_intensity_disabled_none))

        // Preset with bgFillColorArgb != null: disabled with reason and ignores setPresetIntensityLive
        vm.applyPreset(bgPreset)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("slider_preset_intensity").assertIsNotEnabled()
        composeRule.onNodeWithTag("preset_intensity_reason")
            .assertTextEquals(app.getString(R.string.preset_intensity_disabled_bg_fill))
        vm.setPresetIntensityLive(25)
        composeRule.waitForIdle()
        val afterBlocked = vm.screenState.value as EditorScreenState.Ready
        assertEquals(100, afterBlocked.params.presetIntensity)
        assertEquals(bgPreset.look, afterBlocked.params.look)
    }
}
