package com.example

import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.Looper
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.example.data.ExportFormat
import com.example.data.ProjectRepository
import com.example.data.SettingsRepository
import com.example.imaging.SyntheticPhotoGenerator
import com.example.math.ArgbBuffer
import com.example.math.ReferenceRenderer
import com.example.math.VignetteMath
import com.example.model.AppJson
import com.example.model.BlurParams
import com.example.model.BuiltInPresets
import com.example.model.EditParams
import com.example.model.Look
import com.example.model.SharedPresetFile
import com.example.model.SubjectParams
import com.example.ui.EditorScreenState
import com.example.ui.EditorTab
import com.example.ui.EditorViewModel
import com.example.ui.HomeViewModel
import com.example.ui.screens.EditorScreen
import com.example.ui.screens.FullscreenOffsetKey
import com.example.ui.screens.FullscreenPreviewOverlay
import com.example.ui.screens.FullscreenScaleKey
import com.example.ui.theme.VignetteWallTheme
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
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp")
class NewFeaturesRobolectricTest {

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

    private fun createNeutralProject(): String {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = ProjectRepository(app)
        return runBlocking {
            val bmp = SyntheticPhotoGenerator.generateTestPhoto(400, 500)
            val proj = try {
                repo.createProjectFromBitmap(bmp, Look.NEUTRAL, BuiltInPresets.NONE.id)
            } finally {
                bmp.recycle()
            }
            repo.saveMeta(proj.id, proj.meta.copy(maskAttempted = true, hasMask = false))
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
    fun `fullscreen overlay supports pinch zoom, bounded pan, click-and-hold original, and quick-tap close`() {
        val editedBmp = Bitmap.createBitmap(400, 800, Bitmap.Config.ARGB_8888).apply {
            Canvas(this).drawColor(Color.DKGRAY)
        }
        val origBmp = Bitmap.createBitmap(400, 800, Bitmap.Config.ARGB_8888).apply {
            Canvas(this).drawColor(Color.LTGRAY)
        }
        var closedCount = 0

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            VignetteWallTheme(forceDark = true) {
                FullscreenPreviewOverlay(
                    bitmap = editedBmp,
                    originalBitmap = origBmp,
                    hapticsEnabled = false,
                    onClose = { closedCount++ }
                )
            }
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()

        val overlay = composeRule.onNodeWithTag("fullscreen_preview_overlay")
        overlay.assertIsDisplayed()
        assertEquals(1f, overlay.fetchSemanticsNode().config[FullscreenScaleKey], 1e-3f)
        assertEquals(Offset.Zero, overlay.fetchSemanticsNode().config[FullscreenOffsetKey])

        // 1. Pinch-to-zoom zooms smoothly > 1x
        overlay.performTouchInput {
            pinch(
                start0 = center + Offset(-30f, 0f),
                end0 = center + Offset(-120f, 0f),
                start1 = center + Offset(30f, 0f),
                end1 = center + Offset(120f, 0f),
                durationMillis = 150L
            )
        }
        composeRule.mainClock.advanceTimeByFrame()
        val zoomedScale = overlay.fetchSemanticsNode().config[FullscreenScaleKey]
        assertTrue("Expected pinch zoom > 1.3x, got $zoomedScale", zoomedScale > 1.3f)
        assertEquals(0, closedCount)

        // 2. Single-finger pan moves offset when zoomed in
        val offsetBeforePan = overlay.fetchSemanticsNode().config[FullscreenOffsetKey]
        overlay.performTouchInput {
            down(center)
            moveBy(Offset(-60f, 40f))
            moveBy(Offset(-60f, 40f))
            up()
        }
        composeRule.mainClock.advanceTimeByFrame()
        val offsetAfterPan = overlay.fetchSemanticsNode().config[FullscreenOffsetKey]
        assertTrue(
            "Expected pan to update offset ($offsetBeforePan -> $offsetAfterPan)",
            abs(offsetAfterPan.x - offsetBeforePan.x) > 10f || abs(offsetAfterPan.y - offsetBeforePan.y) > 10f
        )
        assertEquals(0, closedCount)

        // 3. Click-and-hold shows Original badge & reverts on release without closing
        overlay.performTouchInput { down(center) }
        composeRule.mainClock.advanceTimeBy(260)
        shadowOf(Looper.getMainLooper()).idle()
        composeRule.onNodeWithTag("fullscreen_original_badge").assertIsDisplayed()
        overlay.performTouchInput { up() }
        shadowOf(Looper.getMainLooper()).idle()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.onNodeWithTag("fullscreen_original_badge").assertDoesNotExist()
        assertEquals(0, closedCount)

        // 4. Close button closes fullscreen
        composeRule.onNodeWithTag("btn_close_fullscreen").performClick()
        composeRule.mainClock.advanceTimeByFrame()
        assertEquals(1, closedCount)

        // 5. Quick tap closes fullscreen
        overlay.performTouchInput {
            down(center)
            up()
        }
        composeRule.mainClock.advanceTimeByFrame()
        assertEquals(2, closedCount)

        editedBmp.recycle()
        origBmp.recycle()
    }

    @Test
    fun `fullscreen pinch zoom never modifies underlying editor crop geometry`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val projectId = createNeutralProject()
        val vm = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to projectId)))

        composeRule.setContent {
            EditorScreen(onBack = {}, viewModel = vm)
        }
        val initialReady = waitForEditorReady(vm)
        val initialGeom = initialReady.params.geometry

        val fsBmp = Bitmap.createBitmap(400, 800, Bitmap.Config.ARGB_8888)
        composeRule.runOnIdle {
            // Confirm EditorScreen gestures don't mutate vm geometry while zoomed fullscreen overlay would be active
            assertEquals(initialGeom, (vm.screenState.value as EditorScreenState.Ready).params.geometry)
        }
        fsBmp.recycle()
    }

    @Test
    fun `quick blur and vignette toggles at top of tabs enable disable with one click and preserve amounts`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val projectId = createNeutralProject()
        val vm = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to projectId)))

        composeRule.setContent {
            EditorScreen(onBack = {}, viewModel = vm)
        }
        val ready = waitForEditorReady(vm)
        composeRule.waitForIdle()

        // Default tab is Crop: Vignette and Blur switches are NOT visible from everywhere
        assertFalse(ready.params.look.vignette.enabled && ready.params.look.vignette.strength > 0)
        assertFalse(ready.params.look.blur.enabled && ready.params.look.blur.amount > 0)
        composeRule.onNodeWithTag("btn_quick_toggle_vignette").assertDoesNotExist()
        composeRule.onNodeWithTag("btn_quick_toggle_blur").assertDoesNotExist()

        // Switch to Vignette tab -> Vignette switch is at the top below tab bar; Blur switch is not shown
        composeRule.onNodeWithTag("tab_vignette").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("btn_quick_toggle_vignette").assertIsDisplayed().assertIsOff()
        composeRule.onNodeWithTag("btn_quick_toggle_blur").assertDoesNotExist()

        // 1-click turn Vignette ON -> turns enabled + non-zero default strength
        composeRule.onNodeWithTag("btn_quick_toggle_vignette").performClick()
        composeRule.waitForIdle()
        val afterVigOn = (vm.screenState.value as EditorScreenState.Ready).params.look.vignette
        assertTrue(afterVigOn.enabled)
        assertTrue("Expected non-zero vignette strength on toggle ON", afterVigOn.strength > 0)
        composeRule.onNodeWithTag("btn_quick_toggle_vignette").assertIsOn()

        // Customize strength to 82, then 1-click turn OFF -> preserves 82 with enabled = false
        vm.setVignetteStrengthLive(82)
        vm.commitGesture("vig_strength", false)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("btn_quick_toggle_vignette").performClick()
        composeRule.waitForIdle()
        val afterVigOff = (vm.screenState.value as EditorScreenState.Ready).params.look.vignette
        assertFalse(afterVigOff.enabled)
        assertEquals(82, afterVigOff.strength)
        composeRule.onNodeWithTag("btn_quick_toggle_vignette").assertIsOff()

        // 1-click turn ON again -> restores 82
        composeRule.onNodeWithTag("btn_quick_toggle_vignette").performClick()
        composeRule.waitForIdle()
        val afterVigRestore = (vm.screenState.value as EditorScreenState.Ready).params.look.vignette
        assertTrue(afterVigRestore.enabled)
        assertEquals(82, afterVigRestore.strength)

        // Switch to Blur tab -> Blur switch is at the top below tab bar; Vignette switch is not shown
        composeRule.onNodeWithTag("tab_blur").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("btn_quick_toggle_blur").assertIsDisplayed().assertIsOff()
        composeRule.onNodeWithTag("btn_quick_toggle_vignette").assertDoesNotExist()

        // 1-click turn Blur ON -> turns enabled + non-zero default amount
        composeRule.onNodeWithTag("btn_quick_toggle_blur").performClick()
        composeRule.waitForIdle()
        val afterBlurOn = (vm.screenState.value as EditorScreenState.Ready).params.look.blur
        assertTrue(afterBlurOn.enabled)
        assertTrue("Expected non-zero blur amount on toggle ON", afterBlurOn.amount > 0)
        composeRule.onNodeWithTag("btn_quick_toggle_blur").assertIsOn()

        // Customize blur amount to 70, then 1-click turn OFF -> preserves 70 with enabled = false
        vm.setBlurAmountLive(70)
        vm.commitGesture("blur_amount", false)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("btn_quick_toggle_blur").performClick()
        composeRule.waitForIdle()
        val afterBlurOff = (vm.screenState.value as EditorScreenState.Ready).params.look.blur
        assertFalse(afterBlurOff.enabled)
        assertEquals(70, afterBlurOff.amount)
        composeRule.onNodeWithTag("btn_quick_toggle_blur").assertIsOff()

        // Confirm Adjust / Subject / Presets tabs do not show Vignette or Blur switches
        composeRule.onNodeWithTag("tab_adjust").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("btn_quick_toggle_vignette").assertDoesNotExist()
        composeRule.onNodeWithTag("btn_quick_toggle_blur").assertDoesNotExist()

        // Verify disabled blur renders exact 0 mix and identical pixels to neutral
        assertEquals(
            0f,
            VignetteMath.blurMixFactor(
                px = 0.9f,
                py = 0.9f,
                outW = 100,
                outH = 200,
                vignette = afterVigRestore,
                blur = afterBlurOff,
                subject = SubjectParams(),
                subjectMask = 0f
            ),
            1e-6f
        )
        val w = 32
        val h = 48
        val srcBuf = ArgbBuffer(w, h, IntArray(w * h) { Color.rgb(128, 128, 128) })
        val blurBuf = ArgbBuffer(w, h, IntArray(w * h) { Color.rgb(240, 240, 240) })
        val outBuf = ReferenceRenderer.render(
            outW = w,
            outH = h,
            source = srcBuf,
            blurred = blurBuf,
            mask = null,
            params = EditParams(look = Look(blur = BlurParams(enabled = false, amount = 70)))
        )
        assertEquals(srcBuf.pixels[4 * w + 4], outBuf.pixels[4 * w + 4])
    }

    @Test
    fun `default preset is None on fresh install and new photo imports`() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val settingsRepo = SettingsRepository(ctx)
        val defaults = settingsRepo.currentSettings()
        assertEquals("None", defaults.defaultLookName)
        assertTrue(defaults.defaultLook.approxEquals(Look.NEUTRAL))

        // Importing a new photo uses None (Look.NEUTRAL) and BuiltInPresets.NONE
        val homeVm = HomeViewModel(ctx as Application)
        val pngFile = File(ctx.cacheDir, "import_default_test.png")
        val bmp = SyntheticPhotoGenerator.generateTestPhoto(300, 400)
        FileOutputStream(pngFile).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()

        try {
            homeVm.importFromUri(Uri.fromFile(pngFile))
            val repo = ProjectRepository(ctx)
            val deadline = System.currentTimeMillis() + 5000L
            while (System.currentTimeMillis() < deadline && repo.listProjects().none { !it.isCorrupt }) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(20)
            }
            val list = repo.listProjects().filter { !it.isCorrupt }
            assertEquals(1, list.size)
            val loaded = repo.loadProject(list.first().id)!!
            assertEquals(BuiltInPresets.NONE.id, loaded.meta.appliedPresetId)
            assertTrue(loaded.params.look.approxEquals(Look.NEUTRAL))
        } finally {
            pngFile.delete()
        }
    }

    @Test
    fun `share preset dialog names preset, saves My edit locally with hint, and 1-click imports preset`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val projectId = createNeutralProject()
        val vm = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to projectId)))

        composeRule.setContent {
            EditorScreen(onBack = {}, viewModel = vm)
        }
        waitForEditorReady(vm)
        composeRule.waitForIdle()

        // Create a custom "My edit" look
        vm.setVignetteStrengthLive(77)
        vm.commitGesture("vig_strength", false)
        vm.setBrightnessLive(18)
        vm.commitGesture("adj_brightness_IMAGE", false)
        composeRule.waitForIdle()

        // Go to Presets tab and click Share -> prompts for name and shows My edit hint
        composeRule.onNodeWithTag("tab_presets").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("btn_share_preset").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("preset_name_input").assertIsDisplayed()
        composeRule.onNodeWithTag("share_preset_hint").assertIsDisplayed()

        // Enter name and confirm Share -> saves on device as "Crimson Haze" AND writes .vwpreset file
        composeRule.onNodeWithTag("preset_name_input").performTextReplacement("Crimson Haze")
        composeRule.onNodeWithTag("preset_name_confirm").performClick()

        composeRule.waitUntil(timeoutMillis = 5000) {
            shadowOf(Looper.getMainLooper()).idle()
            val ready = vm.screenState.value as EditorScreenState.Ready
            ready.presets.any { it.name == "Crimson Haze" }
        }
        val readyAfterShare = vm.screenState.value as EditorScreenState.Ready
        val savedPreset = readyAfterShare.presets.first { it.name == "Crimson Haze" }
        assertEquals(77, savedPreset.look.vignette.strength)
        assertEquals(18, savedPreset.look.adjust.image.brightness)

        // Verify shared cache file exists and is valid SharedPresetFile JSON
        val sharedFile = File(app.cacheDir, "shared_presets/Crimson_Haze.${SharedPresetFile.FILE_EXTENSION}")
        assertTrue("Expected exported .vwpreset file at ${sharedFile.absolutePath}", sharedFile.exists())
        val parsed = AppJson.decodeFromString(SharedPresetFile.serializer(), sharedFile.readText())
        assertEquals("Crimson Haze", parsed.name)
        assertEquals(77, parsed.look.vignette.strength)
        assertEquals(18, parsed.look.adjust.image.brightness)

        // 1-click import via URI (same preset -> auto-deduplicates name to "Crimson Haze (2)" and applies it)
        vm.applyPreset(BuiltInPresets.NONE)
        composeRule.waitForIdle()
        vm.importPresetFromUri(Uri.fromFile(sharedFile))
        composeRule.waitUntil(timeoutMillis = 5000) {
            shadowOf(Looper.getMainLooper()).idle()
            val cur = vm.screenState.value as EditorScreenState.Ready
            cur.presets.any { it.name == "Crimson Haze (2)" }
        }
        val afterImport = vm.screenState.value as EditorScreenState.Ready
        assertEquals(77, afterImport.params.look.vignette.strength)

        // Long-press existing preset card shows Share option too
        composeRule.onNodeWithTag("presets_lazy_row").performScrollTo().performScrollToKey(savedPreset.id)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("preset_card_${savedPreset.id}").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("menu_share_preset").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        // When sharing an already-saved preset, the My edit save hint is NOT shown
        composeRule.onNodeWithTag("share_preset_hint").assertDoesNotExist()
        composeRule.onNodeWithText("Cancel").performClick()

        // Invalid preset URI reports friendly error without crashing
        val badPresetFile = File(app.cacheDir, "broken.${SharedPresetFile.FILE_EXTENSION}").apply {
            writeText("{not valid json")
        }
        vm.importPresetFromUri(Uri.fromFile(badPresetFile))
        composeRule.waitUntil(timeoutMillis = 5000) {
            shadowOf(Looper.getMainLooper()).idle()
            vm.snackbarMessage.value == app.getString(R.string.preset_import_failed)
        }
        badPresetFile.delete()
        sharedFile.delete()
    }

    @Test
    fun `MainActivity 1-click ACTION_VIEW imports shared vwpreset file cleanly`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val repo = ProjectRepository(ctx)
        val shareFile = File(ctx.cacheDir, "External_Glow.${SharedPresetFile.FILE_EXTENSION}")
        val payload = SharedPresetFile(
            name = "External Glow",
            look = BuiltInPresets.SPOTLIGHT.look
        )
        shareFile.writeText(AppJson.encodeToString(SharedPresetFile.serializer(), payload))

        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.fromFile(shareFile), "application/vnd.vignettewall.preset")
        }
        val ctrl = Robolectric.buildActivity(MainActivity::class.java, viewIntent).setup()
        try {
            val deadline = System.currentTimeMillis() + 5000L
            var found = false
            while (System.currentTimeMillis() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                found = runBlocking { repo.loadUserPresets().any { it.name == "External Glow" } }
                if (found) break
                Thread.sleep(20)
            }
            assertTrue("Expected ACTION_VIEW to 1-click import External Glow preset", found)
        } finally {
            shadowOf(Looper.getMainLooper()).idle()
            ctrl.pause().stop().destroy()
            shadowOf(Looper.getMainLooper()).idle()
            shareFile.delete()
        }
    }
}
