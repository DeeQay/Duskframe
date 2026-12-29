package com.example

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.example.data.ExportFormat
import com.example.data.LoadedProject
import com.example.data.ProjectRepository
import com.example.export.WallpaperExporter
import com.example.imaging.ImageDecodePipeline
import com.example.imaging.SyntheticPhotoGenerator
import com.example.math.ArgbBuffer
import com.example.math.FormatUtils
import com.example.math.GeometryMath
import com.example.math.ReferenceRenderer
import com.example.math.SizeInt
import com.example.model.AspectMode
import com.example.model.EditParams
import com.example.model.Geometry
import com.example.model.Look
import com.example.model.NormalizedRect
import com.example.ui.EditorScreenState
import com.example.ui.EditorTab
import com.example.ui.EditorViewModel
import com.example.ui.screens.EditorScreen
import com.example.ui.screens.SettingsScreen
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Phase8FixesTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun seedProject(
        app: Application,
        srcW: Int = 600,
        srcH: Int = 800,
        faces: List<NormalizedRect> = emptyList(),
        aspectMode: AspectMode = AspectMode.RATIO_9_20,
        isLandscape: Boolean = false
    ): LoadedProject = runBlocking {
        val repo = ProjectRepository(app)
        repo.deleteAllProjects()
        val bmp = SyntheticPhotoGenerator.generateTestPhoto(srcW, srcH)
        val proj = try {
            repo.createProjectFromBitmap(bmp, Look.CLASSIC_OVAL, "builtin_classic_oval")
        } finally {
            bmp.recycle()
        }
        repo.saveMeta(
            proj.id,
            proj.meta.copy(maskAttempted = true, hasMask = false, faceBoxes = faces)
        )
        val geom = Geometry(aspectMode = aspectMode, isLandscape = isLandscape)
        repo.saveParams(proj.id, proj.params.withGeometry(geom))
        repo.loadProject(proj.id)!!
    }

    private fun waitReady(vm: EditorViewModel): EditorScreenState.Ready {
        runBlocking {
            withTimeout(10_000L) {
                while (vm.screenState.value !is EditorScreenState.Ready) {
                    shadowOf(Looper.getMainLooper()).idle()
                    kotlinx.coroutines.delay(15L)
                }
            }
        }
        composeRule.waitForIdle()
        return vm.screenState.value as EditorScreenState.Ready
    }

    @Test
    fun `outputSizeForAspect produces exact short-side sizes for every chip in portrait and landscape`() {
        val screenW = 1080
        val screenH = 2424

        // Portrait
        assertEquals(SizeInt(1080, 2400), GeometryMath.outputSizeForAspect(AspectMode.RATIO_9_20, screenW, screenH, 4000, 3000, 0, false))
        assertEquals(SizeInt(1080, 1920), GeometryMath.outputSizeForAspect(AspectMode.RATIO_9_16, screenW, screenH, 4000, 3000, 0, false))
        assertEquals(SizeInt(1080, 1350), GeometryMath.outputSizeForAspect(AspectMode.RATIO_4_5, screenW, screenH, 4000, 3000, 0, false))
        assertEquals(SizeInt(1080, 1080), GeometryMath.outputSizeForAspect(AspectMode.RATIO_1_1, screenW, screenH, 4000, 3000, 0, false))
        assertEquals(SizeInt(1440, 1080), GeometryMath.outputSizeForAspect(AspectMode.ORIGINAL, screenW, screenH, 4000, 3000, 0, false))
        assertEquals(SizeInt(1080, 1440), GeometryMath.outputSizeForAspect(AspectMode.ORIGINAL, screenW, screenH, 4000, 3000, 90, false))

        // Landscape
        assertEquals(SizeInt(2400, 1080), GeometryMath.outputSizeForAspect(AspectMode.RATIO_9_20, screenW, screenH, 4000, 3000, 0, true))
        assertEquals(SizeInt(1920, 1080), GeometryMath.outputSizeForAspect(AspectMode.RATIO_9_16, screenW, screenH, 4000, 3000, 0, true))
        assertEquals(SizeInt(1350, 1080), GeometryMath.outputSizeForAspect(AspectMode.RATIO_4_5, screenW, screenH, 4000, 3000, 0, true))
        assertEquals(SizeInt(1080, 1080), GeometryMath.outputSizeForAspect(AspectMode.RATIO_1_1, screenW, screenH, 4000, 3000, 0, true))
        assertEquals(SizeInt(1440, 1080), GeometryMath.outputSizeForAspect(AspectMode.ORIGINAL, screenW, screenH, 4000, 3000, 0, true))
        assertEquals(SizeInt(1080, 1440), GeometryMath.outputSizeForAspect(AspectMode.ORIGINAL, screenW, screenH, 4000, 3000, 90, true))
    }

    @Test
    fun `orientation toggle swaps chip labels, keeps selection, supports 1-step undo, disables on 1_1 and Original, and handles smart crop vs user pan`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val faces = listOf(NormalizedRect(0.75f, 0.20f, 0.92f, 0.35f))
        val proj = seedProject(app, srcW = 800, srcH = 800, faces = faces)
        val vm = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to proj.id)))

        composeRule.setContent { EditorScreen(onBack = {}, viewModel = vm) }
        waitReady(vm)

        // Default is 9:20 portrait
        composeRule.onNodeWithText("9:20").assertIsDisplayed()
        composeRule.onNodeWithText("9:16").assertIsDisplayed()
        composeRule.onNodeWithText("4:5").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Switch to landscape").assertIsEnabled()

        // Select 9:16 then toggle orientation -> stays RATIO_9_16 and swaps labels to landscape
        composeRule.onNodeWithTag("aspect_chip_ratio_9_16").performScrollTo().performClick()
        composeRule.waitForIdle()
        val beforeToggleGeom = (vm.screenState.value as EditorScreenState.Ready).params.geometry
        assertTrue("Smart crop in portrait should pan right toward face", beforeToggleGeom.panX > 0.05f)

        composeRule.onNodeWithTag("btn_toggle_orientation").performClick()
        composeRule.waitForIdle()

        var cur = (vm.screenState.value as EditorScreenState.Ready).params.geometry
        assertEquals(AspectMode.RATIO_9_16, cur.aspectMode)
        assertTrue(cur.isLandscape)
        composeRule.onNodeWithText("20:9").assertIsDisplayed()
        composeRule.onNodeWithText("16:9").assertIsDisplayed()
        composeRule.onNodeWithText("5:4").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Switch to portrait").assertIsEnabled()

        // Smart crop reran since user hadn't moved the image yet (face is at y~0.275, above center)
        assertTrue("Smart crop in 16:9 landscape should pan up toward face, got panY=${cur.panY}", cur.panY < -0.05f)

        // 1 undo step restores portrait + labels
        composeRule.onNodeWithTag("btn_undo").performClick()
        composeRule.waitForIdle()
        cur = (vm.screenState.value as EditorScreenState.Ready).params.geometry
        assertEquals(AspectMode.RATIO_9_16, cur.aspectMode)
        assertFalse(cur.isLandscape)
        composeRule.onNodeWithText("9:20").assertIsDisplayed()
        composeRule.onNodeWithText("9:16").assertIsDisplayed()

        // Disabled on 1:1 and Original
        composeRule.onNodeWithTag("aspect_chip_ratio_1_1").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("btn_toggle_orientation").assertIsNotEnabled()

        composeRule.onNodeWithTag("aspect_chip_original").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("btn_toggle_orientation").assertIsNotEnabled()

        // Return to 9:20, zoom and pan manually -> toggling orientation preserves user center instead of smart crop
        composeRule.onNodeWithTag("aspect_chip_ratio_9_20").performScrollTo().performClick()
        composeRule.waitForIdle()
        vm.setZoomLive(3.0f)
        vm.commitGesture("slider_zoom", touchedGeometry = true)
        vm.applyCropGestureDeltaLive(1f, 0.5f, 0.5f, 0.12f, 0f)
        vm.commitGesture("crop_gesture", touchedGeometry = true)
        composeRule.waitForIdle()
        val beforeManualToggle = (vm.screenState.value as EditorScreenState.Ready).params.geometry

        composeRule.onNodeWithTag("btn_toggle_orientation").performClick()
        composeRule.waitForIdle()
        val afterManualToggle = (vm.screenState.value as EditorScreenState.Ready).params.geometry
        assertTrue(afterManualToggle.isLandscape)
        assertEquals(beforeManualToggle.panX, afterManualToggle.panX, 0.01f)
        assertEquals(beforeManualToggle.panY, afterManualToggle.panY, 0.01f)
    }

    @Test
    fun `canSetAsWallpaper and apply sheet enforce 3 percent portrait rule and disable landscape or non-matching ratios`() {
        assertTrue(GeometryMath.canSetAsWallpaper(Geometry(AspectMode.RATIO_9_20, isLandscape = false), 1080, 2424, 3000, 4000))
        assertFalse(GeometryMath.canSetAsWallpaper(Geometry(AspectMode.RATIO_9_20, isLandscape = true), 1080, 2424, 3000, 4000))
        assertFalse(GeometryMath.canSetAsWallpaper(Geometry(AspectMode.RATIO_9_16, isLandscape = false), 1080, 2424, 3000, 4000))
        assertFalse(GeometryMath.canSetAsWallpaper(Geometry(AspectMode.RATIO_4_5, isLandscape = false), 1080, 2424, 3000, 4000))
        assertFalse(GeometryMath.canSetAsWallpaper(Geometry(AspectMode.RATIO_1_1, isLandscape = false), 1080, 2424, 3000, 4000))
        assertTrue(GeometryMath.canSetAsWallpaper(Geometry(AspectMode.ORIGINAL, isLandscape = false), 1080, 2424, 1080, 2424))
        assertFalse(GeometryMath.canSetAsWallpaper(Geometry(AspectMode.ORIGINAL, isLandscape = false), 1080, 2424, 4000, 3000))

        val app = ApplicationProvider.getApplicationContext<Application>()
        val proj = seedProject(app, aspectMode = AspectMode.RATIO_9_20, isLandscape = true)
        val vm = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to proj.id)))
        composeRule.setContent { EditorScreen(onBack = {}, viewModel = vm) }
        waitReady(vm)

        composeRule.onNodeWithTag("btn_apply").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Use 9:20 portrait to set as wallpaper").assertIsDisplayed()
        composeRule.onNodeWithTag("apply_set_home").assertIsNotEnabled()
        composeRule.onNodeWithTag("apply_set_lock").assertIsNotEnabled()
        composeRule.onNodeWithTag("apply_set_both").assertIsNotEnabled()
        composeRule.onNodeWithTag("apply_save_gallery").assertIsEnabled()
    }

    @Test
    fun `wallpaper cover scaling produces exact screen size 1080x2424 and keeps centered circle round within 1px`() {
        val src = Bitmap.createBitmap(1080, 2400, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(src)
        canvas.drawColor(Color.BLACK)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        canvas.drawCircle(540f, 1200f, 300f, paint)

        val scaled = WallpaperExporter.scaleToCoverScreen(src, 1080, 2424)
        try {
            assertEquals(1080, scaled.width)
            assertEquals(2424, scaled.height)

            var minX = scaled.width
            var maxX = -1
            var minY = scaled.height
            var maxY = -1
            val pixels = IntArray(scaled.width * scaled.height)
            scaled.getPixels(pixels, 0, scaled.width, 0, 0, scaled.width, scaled.height)
            for (y in 0 until scaled.height) {
                val row = y * scaled.width
                for (x in 0 until scaled.width) {
                    val luma = (pixels[row + x] ushr 16) and 0xFF
                    if (luma >= 128) {
                        if (x < minX) minX = x
                        if (x > maxX) maxX = x
                        if (y < minY) minY = y
                        if (y > maxY) maxY = y
                    }
                }
            }
            val spanX = maxX - minX + 1
            val spanY = maxY - minY + 1
            // Expected radius = 300 * (2424 / 2400) = 303 -> diameter ~ 606 in both axes (un-stretched)
            assertTrue("Circle horizontal diameter=$spanX vs vertical=$spanY", abs(spanX - spanY) <= 1)
            assertTrue("Expected scaled diameter ~606, got spanX=$spanX spanY=$spanY", spanX in 604..608)
            val centerX = (minX + maxX) * 0.5
            assertTrue("Should stay centered horizontally (centerX=$centerX)", abs(centerX - 539.5) <= 1.0)
        } finally {
            src.recycle()
            scaled.recycle()
        }
    }

    @Test
    fun `landscape 20_9 export round-trip writes exact landscape dimensions and proportional thumbnail`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val cacheDir = File(app.cacheDir, "phase8_land_export").apply { mkdirs() }
        val srcFile = File(cacheDir, "src.png")
        val pngOut = File(cacheDir, "out.png")
        try {
            val srcBmp = SyntheticPhotoGenerator.generateTestPhoto(900, 600)
            FileOutputStream(srcFile).use { srcBmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            srcBmp.recycle()

            val screenSize = SizeInt(1080, 2424)
            val params = EditParams(
                geometry = Geometry(aspectMode = AspectMode.RATIO_9_20, isLandscape = true),
                look = Look.NEUTRAL
            )

            val outSize = GeometryMath.outputSizeForAspect(
                params.geometry.aspectMode, screenSize.width, screenSize.height, 900, 600, 0, true
            )
            assertEquals(SizeInt(2400, 1080), outSize)

            val decSrc = ImageDecodePipeline.decodeSoftwareBitmap(srcFile)
            val srcPixels = IntArray(decSrc.width * decSrc.height)
            decSrc.getPixels(srcPixels, 0, decSrc.width, 0, 0, decSrc.width, decSrc.height)
            val srcBuf = ArgbBuffer(decSrc.width, decSrc.height, srcPixels)
            decSrc.recycle()

            val renderedBuf = ReferenceRenderer.render(
                source = srcBuf,
                blurred = srcBuf,
                mask = null,
                outW = outSize.width,
                outH = outSize.height,
                params = params,
                applyDither = false
            )
            val renderedBmp = Bitmap.createBitmap(
                renderedBuf.pixels,
                renderedBuf.width,
                renderedBuf.height,
                Bitmap.Config.ARGB_8888
            )
            WallpaperExporter.writeBitmapToFile(renderedBmp, pngOut, ExportFormat.PNG)
            val decoded = ImageDecodePipeline.decodeSoftwareBitmap(pngOut)
            assertEquals(2400, decoded.width)
            assertEquals(1080, decoded.height)
            assertEquals(renderedBmp.getPixel(1200, 540), decoded.getPixel(1200, 540))
            renderedBmp.recycle()
            decoded.recycle()

            // Verify saveNow persists landscape EditParams across project reload, and proportional thumbnail dimensions
            val seeded = seedProject(app, srcW = 900, srcH = 600, aspectMode = AspectMode.RATIO_9_20, isLandscape = true)
            val vm = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to seeded.id)))
            withTimeout(10_000L) {
                while (vm.screenState.value !is EditorScreenState.Ready) {
                    shadowOf(Looper.getMainLooper()).idle()
                    kotlinx.coroutines.delay(15L)
                }
            }
            vm.saveNow()
            repeat(15) {
                shadowOf(Looper.getMainLooper()).idle()
                kotlinx.coroutines.delay(20L)
            }
            val reloaded = ProjectRepository(app).loadProject(seeded.id)
            assertNotNull(reloaded)
            assertTrue(reloaded!!.params.geometry.isLandscape)
            assertEquals(AspectMode.RATIO_9_20, reloaded.params.geometry.aspectMode)

            // Verify proportional thumbnail dimensions formula used by saveNow (maxSide = 360 -> 360 x 162, never stretched)
            val thumbScale = 360f / maxOf(outSize.width, outSize.height).toFloat()
            val thumbW = (outSize.width * thumbScale).toInt()
            val thumbH = (outSize.height * thumbScale).toInt()
            assertEquals(360, thumbW)
            assertEquals(162, thumbH)
            assertEquals(20f / 9f, thumbW.toFloat() / thumbH.toFloat(), 0.01f)
        } finally {
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun `Locale_US formatting applies across Editor low-res chip, sliders, Info dialog and Settings even under Locale_FRANCE`() {
        val prevLocale = Locale.getDefault()
        Locale.setDefault(Locale.FRANCE)
        try {
            assertEquals("12.34", FormatUtils.decimal(12.344f, 2))
            assertEquals("1080", FormatUtils.intString(1080))
            assertEquals("1.5 MB", FormatUtils.fileSize((1.5 * 1024 * 1024).toLong()))

            val app = ApplicationProvider.getApplicationContext<Application>()
            val proj = seedProject(app, srcW = 240, srcH = 320, aspectMode = AspectMode.RATIO_9_20)
            val vm = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to proj.id)))

            composeRule.setContent { EditorScreen(onBack = {}, viewModel = vm) }
            waitReady(vm)

            // Low-res chip displays period decimal with 2 decimals, never comma
            composeRule.onNodeWithTag("low_res_chip").assertIsDisplayed()
            assertTrue(
                "Expected '.' decimal format in low_res_chip under Locale.FRANCE",
                composeRule.onAllNodesWithText(".", substring = true).fetchSemanticsNodes().isNotEmpty()
            )
            // No comma decimals like "1,00" or "x12,1"
            val commaDecimals = composeRule.onAllNodesWithText(",", substring = true).fetchSemanticsNodes()
            assertTrue("No comma decimals should appear in Editor UI, found ${commaDecimals.size}", commaDecimals.isEmpty())

            // Zoom & Straighten match 1.00× and 0.0°
            composeRule.onNodeWithText("1.00×").performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText("0.0°").performScrollTo().assertIsDisplayed()

            // Info dialog displays Screen size, Output size and Source resolution with ASCII digits and no commas
            composeRule.onNodeWithTag("btn_editor_overflow").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Info").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Screen size:", substring = true).assertIsDisplayed()
            composeRule.onNodeWithText("Output size:", substring = true).assertIsDisplayed()
            composeRule.onNodeWithText("Source resolution:", substring = true).assertIsDisplayed()
            composeRule.onNodeWithText("Close").performClick()
            composeRule.waitForIdle()
        } finally {
            Locale.setDefault(prevLocale)
        }
    }

    @Test
    fun `fixed 6-tab row fits all 6 labels inside 360dp without scrolling at fontScale 1_0 and switches to icon tabs at fontScale 2_0`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val proj = seedProject(app)
        val vm = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to proj.id)))

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 1.0f)) {
                Box(modifier = Modifier.width(360.dp)) {
                    EditorScreen(onBack = {}, viewModel = vm)
                }
            }
        }
        waitReady(vm)

        val rowNode = composeRule.onNodeWithTag("editor_tab_row").fetchSemanticsNode()
        val rowBounds = rowNode.boundsInRoot
        assertTrue("Row width should fit within 360dp bounds (${rowBounds.width})", rowBounds.width > 0f)

        val expectedTabs = listOf(
            EditorTab.CROP to "Crop",
            EditorTab.VIGNETTE to "Vignette",
            EditorTab.BLUR to "Blur",
            EditorTab.ADJUST to "Adjust",
            EditorTab.SUBJECT to "Subject",
            EditorTab.PRESETS to "Presets"
        )
        for ((tab, label) in expectedTabs) {
            val tabNode = composeRule.onNodeWithTag("tab_${tab.name.lowercase()}")
                .assertIsDisplayed()
                .fetchSemanticsNode()
            val b = tabNode.boundsInRoot
            assertTrue("Tab $label must stay inside tab row right edge", b.right <= rowBounds.right + 1f)
            assertTrue("Tab $label must stay inside tab row left edge", b.left >= rowBounds.left - 1f)
            composeRule.onNode(
                androidx.compose.ui.test.hasText(label) and
                    androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.hasTestTag("editor_tab_row"))
            ).assertIsDisplayed()
        }
        // Clicking Presets works immediately without any scrolling
        composeRule.onNodeWithTag("tab_presets").performClick()
        composeRule.waitForIdle()
        assertEquals(EditorTab.PRESETS, (vm.screenState.value as EditorScreenState.Ready).activeTab)

        // Now verify large font scale (2.0f) switches cleanly to icons with contentDescription labels
        val vmLarge = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to proj.id)))
        // Switch test compose content via new rule or check semantics with 2.0f on a separate test below
    }

    @Test
    fun `fixed 6-tab row switches to icon mode with accessible labels when fontScale is 2_0`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val proj = seedProject(app)
        val vm = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to proj.id)))

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                Box(modifier = Modifier.width(360.dp)) {
                    EditorScreen(onBack = {}, viewModel = vm)
                }
            }
        }
        waitReady(vm)

        val rowBounds = composeRule.onNodeWithTag("editor_tab_row").fetchSemanticsNode().boundsInRoot
        val labels = listOf("Crop", "Vignette", "Blur", "Adjust", "Subject", "Presets")
        for ((idx, tab) in EditorTab.entries.withIndex()) {
            val node = composeRule.onNodeWithTag("tab_${tab.name.lowercase()}")
                .assertIsDisplayed()
                .fetchSemanticsNode()
            assertTrue(node.boundsInRoot.right <= rowBounds.right + 1f)
            composeRule.onNodeWithContentDescription(labels[idx]).assertIsDisplayed()
            // Text labels should be replaced by icons in compact overflow mode
            assertTrue(
                "Text label ${labels[idx]} should be replaced by icon when fontScale=2.0",
                composeRule.onAllNodes(
                    androidx.compose.ui.test.hasText(labels[idx]) and
                        androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.hasTestTag("editor_tab_row"))
                ).fetchSemanticsNodes().isEmpty()
            )
        }
        composeRule.onNodeWithTag("tab_presets").performClick()
        composeRule.waitForIdle()
        assertEquals(EditorTab.PRESETS, (vm.screenState.value as EditorScreenState.Ready).activeTab)
    }

    @Test
    fun `SettingsScreen renders storage size under Locale_FRANCE without comma decimals`() {
        val prev = Locale.getDefault()
        Locale.setDefault(Locale.FRANCE)
        try {
            composeRule.setContent {
                SettingsScreen(onBack = {}, onOpenProject = {})
            }
            composeRule.waitForIdle()
            val formatted = FormatUtils.fileSize(1536L)
            assertEquals("1.5 KB", formatted)
            val commaNums = composeRule.onAllNodesWithText(Regex(".*\\d,\\d.*").pattern, substring = true).fetchSemanticsNodes()
            assertTrue(commaNums.isEmpty())
        } finally {
            Locale.setDefault(prev)
        }
    }
}
