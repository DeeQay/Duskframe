package com.example

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.data.ExportFormat
import com.example.data.ProjectRepository
import com.example.data.SettingsRepository
import com.example.imaging.ImageDecodePipeline
import com.example.imaging.ImportDecodeException
import com.example.imaging.SyntheticPhotoGenerator
import com.example.model.BuiltInPresets
import com.example.model.Look
import com.example.renderer.SourceBlurEngine
import com.example.ui.HomeViewModel
import com.example.ui.SettingsViewModel
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.VignetteWallTheme
import com.example.vision.MaskRefiner
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AppFlowRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @After
    fun resetAppDefaults() {
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val settingsRepo = SettingsRepository(context)
            settingsRepo.resetDefaultLookToNone()
            settingsRepo.setAutoLookOnImport(true)
            settingsRepo.setSmartCrop(true)
            settingsRepo.setExportFormat(ExportFormat.AUTO)
            settingsRepo.setHaptics(true)
            val projectRepo = ProjectRepository(context)
            projectRepo.deleteAllProjects()
            projectRepo.loadUserPresets().forEach { projectRepo.deleteUserPreset(it.id) }
        }
    }

    @Test
    fun `manifest requests only SET_WALLPAPER and no forbidden permissions`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pkgInfo = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS
        )
        val perms = pkgInfo.requestedPermissions?.toList() ?: emptyList()
        assertTrue("SET_WALLPAPER must be declared", Manifest.permission.SET_WALLPAPER in perms)
        assertFalse("INTERNET must not be declared", Manifest.permission.INTERNET in perms)
        assertFalse("READ_EXTERNAL_STORAGE must not be declared", Manifest.permission.READ_EXTERNAL_STORAGE in perms)
        assertFalse("READ_MEDIA_IMAGES must not be declared", Manifest.permission.READ_MEDIA_IMAGES in perms)
    }

    @Test
    fun `project repository create duplicate corrupt resilience and delete`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = ProjectRepository(context)
        repo.deleteAllProjects()

        val bmp = SyntheticPhotoGenerator.generateTestPhoto(300, 400)
        val created = repo.createProjectFromBitmap(bmp, Look.CLASSIC_OVAL, "builtin_classic_oval")
        bmp.recycle()

        val list1 = repo.listProjects()
        assertEquals(1, list1.size)
        assertFalse(list1.first().isCorrupt)

        // Duplicate and modify copy without affecting original
        val dupId = repo.duplicateProject(created.id)
        assertNotNull(dupId)
        val dupLoaded = repo.loadProject(dupId!!)!!
        repo.saveParams(dupId, dupLoaded.params.withLook(BuiltInPresets.SPOTLIGHT.look))

        val origReloaded = repo.loadProject(created.id)!!
        assertTrue(origReloaded.params.look.approxEquals(Look.CLASSIC_OVAL))

        // Corrupt folder does not crash listProjects
        val corruptDir = repo.projectFolder("corrupt_test_id").apply { mkdirs() }
        File(corruptDir, "params.json").writeText("{invalid json")
        val listWithCorrupt = repo.listProjects()
        val corruptEntry = listWithCorrupt.firstOrNull { it.id == "corrupt_test_id" }
        assertNotNull(corruptEntry)
        assertTrue(corruptEntry!!.isCorrupt)

        repo.deleteAllProjects()
        assertTrue(repo.listProjects().isEmpty())
    }

    @Test
    fun `settings repository stores default look by value and resets cleanly`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = SettingsRepository(context)

        repo.setDefaultLook("Custom Spotlight", BuiltInPresets.SPOTLIGHT.look)
        repo.setExportFormat(ExportFormat.PNG)
        repo.setAutoLookOnImport(false)
        repo.setSmartCrop(false)
        repo.setHaptics(false)

        val saved = repo.currentSettings()
        assertEquals("Custom Spotlight", saved.defaultLookName)
        assertTrue(saved.defaultLook.approxEquals(BuiltInPresets.SPOTLIGHT.look))
        assertEquals(ExportFormat.PNG, saved.exportFormat)
        assertFalse(saved.autoLookOnImport)
        assertFalse(saved.smartCrop)
        assertFalse(saved.haptics)

        repo.resetDefaultLookToNone()
        val reset = repo.currentSettings()
        assertEquals("None", reset.defaultLookName)
        assertTrue(reset.defaultLook.approxEquals(Look.NEUTRAL))
    }

    @Test
    fun `image decode pipeline rejects tiny images and composites alpha over black`() {
        var caughtTooSmall = false
        try {
            ImageDecodePipeline.validateDimensions(150, 400)
        } catch (_: ImportDecodeException.TooSmall) {
            caughtTooSmall = true
        }
        assertTrue(caughtTooSmall)

        // Transparent bitmap composited over black
        val alphaBmp = Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888, true, ColorSpace.get(ColorSpace.Named.SRGB))
        val c = Canvas(alphaBmp)
        c.drawColor(Color.TRANSPARENT)
        val opaque = ImageDecodePipeline.ensureOpaqueSrgb(alphaBmp)
        assertFalse(opaque.hasAlpha())
        assertEquals(Color.BLACK, opaque.getPixel(150, 150))
        alphaBmp.recycle()
        opaque.recycle()
    }

    @Test
    fun `halo-free blur stops subject colors smearing into dark background`() = runTest {
        val w = 128
        val h = 128
        val src = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888, false, ColorSpace.get(ColorSpace.Named.SRGB))
        val mask = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888, false, ColorSpace.get(ColorSpace.Named.SRGB))

        // Left half bright red subject (mask = 255), right half pure black background (mask = 0)
        for (y in 0 until h) {
            for (x in 0 until w) {
                if (x < w / 2) {
                    src.setPixel(x, y, Color.rgb(255, 20, 20))
                    mask.setPixel(x, y, Color.WHITE)
                } else {
                    src.setPixel(x, y, Color.BLACK)
                    mask.setPixel(x, y, Color.BLACK)
                }
            }
        }

        val haloFree = SourceBlurEngine.computeBlurredBitmap(
            source = src,
            mask = mask,
            radiusSourcePx = 12f,
            protectBlur = true,
            protection = 100
        )
        // Pixel just outside subject (x = w/2 + 2) should remain near-black (no red halo!)
        val bgPixel = haloFree.getPixel(w / 2 + 2, h / 2)
        val redBleed = (bgPixel ushr 16) and 0xFF
        assertTrue("Expected zero red halo bleed on background, got $redBleed", redBleed < 15)

        src.recycle()
        mask.recycle()
        haloFree.recycle()
    }

    @Test
    fun `mask refiner guided filter produces valid mask and handles sub-threshold coverage`() = runTest {
        val w = 128
        val h = 128
        val guide = SyntheticPhotoGenerator.generateTestPhoto(w, h)
        val emptyRaw = FloatArray(w * h) { 0f }
        val zeroResult = MaskRefiner.buildThresholdedMaskBitmap(emptyRaw, w, h, edgeSoftness = 30)
        assertTrue(zeroResult.coverageFraction < 0.005f)
        zeroResult.maskBitmap.recycle()

        val centerRaw = FloatArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            if (x in 32..96 && y in 32..96) 1f else 0f
        }
        val conf = MaskRefiner.guidedFilterConfidence(guide, centerRaw, w, h)
        val refined = MaskRefiner.buildThresholdedMaskBitmap(conf, w, h, edgeSoftness = 30)
        assertTrue(refined.coverageFraction > 0.1f)
        assertNotNull(refined.centroid)
        guide.recycle()
        refined.maskBitmap.recycle()
    }

    @Test
    fun `home empty state and settings screen render cleanly`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = context as android.app.Application
        val homeVm = HomeViewModel(app)

        composeRule.setContent {
            VignetteWallTheme {
                HomeScreen(
                    viewModel = homeVm,
                    onOpenProject = {},
                    onOpenSettings = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("btn_pick_photo_empty").assertIsDisplayed()
        composeRule.onNodeWithTag("btn_settings").assertIsDisplayed()
    }

    @Test
    fun `settings screen shows diagnostics and preferences`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = context as android.app.Application
        val settingsVm = SettingsViewModel(app)

        composeRule.setContent {
            VignetteWallTheme {
                SettingsScreen(
                    onBack = {},
                    onOpenProject = {},
                    viewModel = settingsVm
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("None").assertIsDisplayed()
        composeRule.onNodeWithTag("btn_run_diagnostics").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("btn_run_self_test").assertDoesNotExist()
        composeRule.onNodeWithTag("btn_run_perf_tests").assertDoesNotExist()
        composeRule.onNodeWithTag("btn_load_synthetic").assertDoesNotExist()
        composeRule.onNodeWithTag("btn_test_crash").assertDoesNotExist()
    }

    @Test
    fun `user presets save rename delete and built-in ordering persist`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = ProjectRepository(context)
        repo.loadUserPresets().forEach { repo.deleteUserPreset(it.id) }

        val initialAll = repo.getAllPresets()
        assertEquals(BuiltInPresets.ALL.size, initialAll.size)

        val saved = repo.saveUserPreset("  Moody Sunset ", BuiltInPresets.SPOTLIGHT.look)
        assertEquals("Moody Sunset", saved.name)
        assertFalse(saved.isBuiltIn)

        repo.renameUserPreset(saved.id, "Deep Twilight")
        val afterRename = repo.getAllPresets()
        assertEquals(BuiltInPresets.ALL.size + 1, afterRename.size)
        assertEquals("Deep Twilight", afterRename.last().name)
        assertTrue(afterRename.last().look.approxEquals(BuiltInPresets.SPOTLIGHT.look))

        repo.deleteUserPreset(saved.id)
        assertTrue(repo.loadUserPresets().isEmpty())
    }

    @Test
    fun `source blur key threshold, mask cap, and semi-transparent alpha compositing work accurately`() {
        // BlurKey threshold (>10%) and protection flag checks
        val k1 = SourceBlurEngine.BlurKey(radiusSourcePx = 10f, protectBlur = true, maskVersion = 1)
        val kSmallDelta = SourceBlurEngine.BlurKey(radiusSourcePx = 10.5f, protectBlur = true, maskVersion = 1)
        val kLargeDelta = SourceBlurEngine.BlurKey(radiusSourcePx = 12f, protectBlur = true, maskVersion = 1)
        val kProtDiff = SourceBlurEngine.BlurKey(radiusSourcePx = 10f, protectBlur = false, maskVersion = 1)
        assertFalse(kSmallDelta.needsRecompute(k1, amount = 50))
        assertTrue(kLargeDelta.needsRecompute(k1, amount = 50))
        assertTrue(kProtDiff.needsRecompute(k1, amount = 50))
        assertFalse(kLargeDelta.needsRecompute(k1, amount = 0))

        // Semi-transparent red (alpha 128) composited over opaque black
        val bmp = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888, true, ColorSpace.get(ColorSpace.Named.SRGB))
        val pixels = IntArray(100 * 100)
        for (i in pixels.indices) {
            pixels[i] = if (i < 5000) Color.argb(128, 255, 0, 0) else Color.TRANSPARENT
        }
        bmp.setPixels(pixels, 0, 100, 0, 0, 100, 100)
        val opaque = ImageDecodePipeline.ensureOpaqueSrgb(bmp)
        assertFalse(opaque.hasAlpha())
        val semiPixel = opaque.getPixel(10, 10)
        val semiRed = (semiPixel ushr 16) and 0xFF
        assertTrue("Expected ~128 red on 50% alpha over black, got $semiRed", semiRed in 125..131)
        assertEquals(Color.BLACK, opaque.getPixel(10, 80))

        // ensureMaxLongSide preserves aspect ratio and respects cap
        val capped = ImageDecodePipeline.ensureMaxLongSide(bmp, 40)
        assertEquals(40, capped.width)
        assertEquals(40, capped.height)
        bmp.recycle()
        opaque.recycle()
        capped.recycle()
    }

    @Test
    fun `palette extractor produces vignette swatches from synthetic test photo`() = runTest {
        val bmp = SyntheticPhotoGenerator.generateTestPhoto(300, 400)
        val swatches = com.example.vision.PaletteExtractor.extractVignetteSwatches(bmp)
        val centerPx = bmp.getPixel(bmp.width / 2, bmp.height / 2)
        val rawPal = androidx.palette.graphics.Palette.from(bmp).maximumColorCount(16).clearFilters().generate()
        assertTrue(
            "Expected at least 1 palette swatch (centerPx=${Integer.toHexString(centerPx)}, rawSwatches=${rawPal.swatches.size})",
            swatches.isNotEmpty()
        )
        assertTrue(swatches.all { (it ushr 24) == 0xFFL })
        bmp.recycle()
    }

    @Test
    fun `settings toggles update datastore preferences`() {
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val repo = SettingsRepository(context)
            repo.setAutoLookOnImport(true)
            repo.setSmartCrop(true)
            repo.setExportFormat(ExportFormat.JPEG_95)
            repo.setHaptics(true)

            val settingsVm = SettingsViewModel(context as android.app.Application)
            settingsVm.setExportFormat(ExportFormat.PNG)
            settingsVm.setAutoLookOnImport(false)
            settingsVm.setSmartCrop(false)
            settingsVm.setHaptics(false)

            composeRule.waitUntil(timeoutMillis = 5000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                runBlocking {
                    val s = repo.currentSettings()
                    s.exportFormat == ExportFormat.PNG &&
                        !s.autoLookOnImport &&
                        !s.smartCrop &&
                        !s.haptics
                }
            }

            val current = repo.currentSettings()
            assertEquals(ExportFormat.PNG, current.exportFormat)
            assertFalse(current.autoLookOnImport)
            assertFalse(current.smartCrop)
            assertFalse(current.haptics)
        }
    }
}
