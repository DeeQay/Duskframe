package com.example

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Looper
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.core.content.FileProvider
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.example.data.ExportFormat
import com.example.data.ProjectRepository
import com.example.data.SettingsRepository
import com.example.export.WallpaperExporter
import com.example.imaging.SyntheticPhotoGenerator
import com.example.math.ArgbBuffer
import com.example.math.GeometryMath
import com.example.math.ReferenceRenderer
import com.example.model.AdjustTarget
import com.example.model.AspectMode
import com.example.model.BuiltInPresets
import com.example.model.EditParams
import com.example.model.Geometry
import com.example.model.Look
import com.example.model.ToneAdjust
import com.example.renderer.SourceBlurEngine
import com.example.renderer.WallpaperRenderer
import com.example.ui.EditorScreenState
import com.example.ui.EditorTab
import com.example.ui.EditorViewModel
import com.example.ui.components.PreviewMatrixCache
import com.example.ui.components.PreviewTextureBindCache
import com.example.ui.components.SliderAlphaKey
import com.example.ui.screens.EditorScreen
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp")
class PlanUxSharePerfRegressionTest {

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
            File(ctx.cacheDir, "shared_images").deleteRecursively()
            runCatching {
                val field = FileProvider::class.java.getDeclaredField("sCache")
                field.isAccessible = true
                @Suppress("UNCHECKED_CAST")
                (field.get(null) as? MutableMap<*, *>)?.clear()
            }
        }
    }

    private fun createTestProject(withSubjectMask: Boolean = false): String {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = ProjectRepository(app)
        return runBlocking {
            val bmp = SyntheticPhotoGenerator.generateTestPhoto(400, 500)
            val proj = try {
                repo.createProjectFromBitmap(bmp, Look.NEUTRAL, BuiltInPresets.NONE.id)
            } finally {
                bmp.recycle()
            }
            if (withSubjectMask) {
                val mask = Bitmap.createBitmap(100, 125, Bitmap.Config.ARGB_8888)
                val px = IntArray(100 * 125) { i ->
                    val x = i % 100
                    val y = i / 100
                    val v = if (x in 25..75 && y in 25..100) 255 else 0
                    Color.rgb(v, v, v)
                }
                mask.setPixels(px, 0, 100, 0, 0, 100, 125)
                val rawFile = File(proj.folder, "mask_raw.png")
                java.io.FileOutputStream(rawFile).use { mask.compress(Bitmap.CompressFormat.PNG, 100, it) }
                repo.saveMaskBitmap(proj.id, mask)
                mask.recycle()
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
            if (cur is EditorScreenState.Error) throw AssertionError(cur.message)
            cur is EditorScreenState.Ready
        }
        return vm.screenState.value as EditorScreenState.Ready
    }

    @Test
    fun `vignette and blur sliders dim when off, re-enable on any slider change, and ignore tap-reset`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val projectId = createTestProject()
        val vm = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to projectId)))

        composeRule.setContent { EditorScreen(onBack = {}, viewModel = vm) }
        waitForEditorReady(vm)
        composeRule.waitForIdle()

        // Vignette tab starts neutral -> off -> sliders dimmed to 0.5f
        composeRule.onNodeWithTag("tab_vignette").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("btn_quick_toggle_vignette").assertIsOff()
        for (tag in listOf("slider_vig_strength", "slider_vig_size", "slider_vig_feather", "slider_vig_roundness", "slider_vig_stretch")) {
            assertEquals(
                "Expected $tag dimmed to 0.5f when Vignette is off",
                0.5f,
                composeRule.onNodeWithTag(tag).fetchSemanticsNode().config[SliderAlphaKey],
                1e-3f
            )
        }

        // Adjust Size to 80 first, toggle off, then tap-reset Size -> must stay OFF (never re-enables on tap-reset)
        composeRule.onNodeWithTag("slider_vig_size").performScrollTo().performTouchInput { swipeRight() }
        composeRule.waitForIdle()
        var vig = (vm.screenState.value as EditorScreenState.Ready).params.look.vignette
        assertTrue("Expected dragging slider_vig_size to auto-enable vignette", vig.enabled && vig.strength > 0)
        assertEquals(1f, composeRule.onNodeWithTag("slider_vig_size").fetchSemanticsNode().config[SliderAlphaKey], 1e-3f)

        // Toggle off -> preserves non-default size/strength, dims sliders to 0.5f
        composeRule.onNodeWithTag("btn_quick_toggle_vignette").performScrollTo().performClick()
        composeRule.waitForIdle()
        vig = (vm.screenState.value as EditorScreenState.Ready).params.look.vignette
        assertFalse(vig.enabled)
        assertEquals(0.5f, composeRule.onNodeWithTag("slider_vig_feather").fetchSemanticsNode().config[SliderAlphaKey], 1e-3f)

        // Tap-reset Size value label -> resets size to 50, does NOT re-enable Vignette
        composeRule.onNodeWithTag("slider_vig_size_value").performScrollTo().performClick()
        composeRule.waitForIdle()
        vig = (vm.screenState.value as EditorScreenState.Ready).params.look.vignette
        assertEquals(50, vig.size)
        assertFalse("Tap-reset must not turn Vignette back on", vig.enabled)
        composeRule.onNodeWithTag("btn_quick_toggle_vignette").performScrollTo().assertIsOff()

        // Any other Vignette slider change (e.g., Feather, Roundness, Stretch) turns Vignette back ON
        composeRule.onNodeWithTag("slider_vig_feather").performScrollTo().performTouchInput { swipeRight() }
        composeRule.waitForIdle()
        vig = (vm.screenState.value as EditorScreenState.Ready).params.look.vignette
        assertTrue("Expected slider_vig_feather change to turn Vignette back on", vig.enabled && vig.strength > 0)
        composeRule.onNodeWithTag("btn_quick_toggle_vignette").performScrollTo().assertIsOn()

        composeRule.onNodeWithTag("btn_quick_toggle_vignette").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("slider_vig_roundness").performScrollTo().performTouchInput { swipeRight() }
        composeRule.waitForIdle()
        vig = (vm.screenState.value as EditorScreenState.Ready).params.look.vignette
        assertTrue("Expected slider_vig_roundness change to turn Vignette back on", vig.enabled && vig.strength > 0)

        // Blur tab: unlink so Size & Feather show, verify dimming & tap-reset & auto re-enable
        composeRule.onNodeWithTag("tab_blur").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("switch_blur_linked").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("btn_quick_toggle_blur").performScrollTo().assertIsOff()
        for (tag in listOf("slider_blur_amount", "slider_blur_size", "slider_blur_feather")) {
            assertEquals(
                "Expected $tag dimmed to 0.5f when Blur is off",
                0.5f,
                composeRule.onNodeWithTag(tag).fetchSemanticsNode().config[SliderAlphaKey],
                1e-3f
            )
        }

        // Moving blur size while Blur is off re-enables Blur
        composeRule.onNodeWithTag("slider_blur_size").performScrollTo().performTouchInput { swipeRight() }
        composeRule.waitForIdle()
        var blur = (vm.screenState.value as EditorScreenState.Ready).params.look.blur
        assertTrue("Expected slider_blur_size to turn Blur back on", blur.enabled && blur.amount > 0)
        assertEquals(1f, composeRule.onNodeWithTag("slider_blur_feather").fetchSemanticsNode().config[SliderAlphaKey], 1e-3f)

        // Toggle Blur off -> dimmed, tap-reset blur size must stay OFF
        composeRule.onNodeWithTag("btn_quick_toggle_blur").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("slider_blur_size_value").performScrollTo().performClick()
        composeRule.waitForIdle()
        blur = (vm.screenState.value as EditorScreenState.Ready).params.look.blur
        assertEquals(50, blur.size)
        assertFalse("Tap-reset must not turn Blur back on", blur.enabled)

        // Moving blur feather while off turns Blur back ON
        composeRule.onNodeWithTag("slider_blur_feather").performScrollTo().performTouchInput { swipeRight() }
        composeRule.waitForIdle()
        blur = (vm.screenState.value as EditorScreenState.Ready).params.look.blur
        assertTrue("Expected slider_blur_feather to turn Blur back on", blur.enabled && blur.amount > 0)
    }

    @Test
    fun `resetAll preserves myEditLook and Reset Target resets only active target in one undo step`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val projectId = createTestProject(withSubjectMask = true)
        val vm = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to projectId)))

        composeRule.setContent { EditorScreen(onBack = {}, viewModel = vm) }
        waitForEditorReady(vm)
        composeRule.waitForIdle()

        // Edit Image, Subject, and Background channels
        vm.setBrightnessLive(25, AdjustTarget.IMAGE)
        vm.commitGesture("adj_b_img", false)
        vm.setBrightnessLive(35, AdjustTarget.SUBJECT)
        vm.setContrastLive(-20, AdjustTarget.SUBJECT)
        vm.commitGesture("adj_subj", false)
        vm.setSaturationLive(-40, AdjustTarget.BACKGROUND)
        vm.commitGesture("adj_bg", false)
        composeRule.waitForIdle()

        val savedMyEdit = (vm.screenState.value as EditorScreenState.Ready).params.myEditLook
        assertNotNull(savedMyEdit)
        assertEquals(35, savedMyEdit!!.adjust.subject.brightness)

        // Switch to Adjust -> Subject target -> Reset Subject button appears
        composeRule.onNodeWithTag("tab_adjust").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("adjust_target_subject").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("btn_reset_adjust_target").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Reset Subject").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        val afterResetSubject = (vm.screenState.value as EditorScreenState.Ready).params
        assertEquals(ToneAdjust.NEUTRAL, afterResetSubject.look.adjust.subject)
        assertEquals(25, afterResetSubject.look.adjust.image.brightness)
        assertEquals(-40, afterResetSubject.look.adjust.background.saturation)
        composeRule.onNodeWithTag("btn_reset_adjust_target").assertDoesNotExist()

        // One single undo step restores both Subject brightness and contrast
        vm.undo()
        composeRule.waitForIdle()
        val afterUndo = (vm.screenState.value as EditorScreenState.Ready).params
        assertEquals(35, afterUndo.look.adjust.subject.brightness)
        assertEquals(-20, afterUndo.look.adjust.subject.contrast)

        // resetAll preserves myEditLook
        val myEditBeforeResetAll = afterUndo.myEditLook
        assertNotNull(myEditBeforeResetAll)
        vm.resetAll()
        composeRule.waitForIdle()
        val afterResetAll = (vm.screenState.value as EditorScreenState.Ready).params
        assertTrue(afterResetAll.look.approxEquals(Look.NEUTRAL))
        assertNotNull("resetAll() must preserve myEditLook", afterResetAll.myEditLook)
        assertEquals(myEditBeforeResetAll, afterResetAll.myEditLook)
    }

    @Test
    fun `share image cleans stale cache files, writes single image file, and resolves valid FileProvider URI`() {
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            val projectId = createTestProject()
            val vm = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to projectId)))

            val shareDir = File(app.cacheDir, "shared_images").apply { mkdirs() }
            File(shareDir, "stale_old_1.jpg").writeText("old1")
            File(shareDir, "stale_old_2.png").writeText("old2")

            val bmp = SyntheticPhotoGenerator.generateTestPhoto(200, 300)
            try {
                val (outFile, mime) = EditorViewModel.prepareSharedImageTarget(app.cacheDir, ExportFormat.JPEG_95)
                assertEquals("image/jpeg", mime)
                WallpaperExporter.writeBitmapToFile(bmp, outFile, ExportFormat.JPEG_95)

                val remaining = shareDir.listFiles()?.toList().orEmpty()
                assertEquals("Expected exactly 1 file in shared_images cache dir", 1, remaining.size)
                assertEquals(outFile.absolutePath, remaining.single().absolutePath)
                assertTrue(outFile.length() > 0L)

                val uri = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", outFile)
                assertEquals("content", uri.scheme)
                app.contentResolver.openInputStream(uri).use { stream ->
                    assertNotNull("Expected readable FileProvider stream for shared image URI", stream)
                    assertTrue(stream!!.readBytes().isNotEmpty())
                }
            } finally {
                bmp.recycle()
            }

            // Verify Apply sheet shows Share image entry
            composeRule.setContent { EditorScreen(onBack = {}, viewModel = vm) }
            waitForEditorReady(vm)
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("btn_apply").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("apply_share_image").performScrollTo().assertIsDisplayed()
        }
    }

    @Test
    fun `preset thumbnails pre-scaled to 384px reuse single background color bitmap and match full-res within 3 per 255 mean`() {
        runBlocking {
        val fullW = 720
        val fullH = 1280
        val srcFull = SyntheticPhotoGenerator.generateTestPhoto(fullW, fullH)
        val maskFull = Bitmap.createBitmap(fullW, fullH, Bitmap.Config.ARGB_8888)
        val cx = fullW * 0.5f
        val cy = fullH * 0.48f
        val rad = fullW * 0.30f
        val maskPx = IntArray(fullW * fullH)
        for (y in 0 until fullH) {
            for (x in 0 until fullW) {
                val dx = x - cx
                val dy = (y - cy) * 0.7f
                val dist = sqrt(dx * dx + dy * dy)
                val t = ((rad + 18f - dist) / 36f).coerceIn(0f, 1f)
                val v = (t * 255f).roundToInt().coerceIn(0, 255)
                maskPx[y * fullW + x] = Color.rgb(v, v, v)
            }
        }
        maskFull.setPixels(maskPx, 0, fullW, 0, 0, fullW, fullH)

        try {
            val allLooks = BuiltInPresets.ALL.map { it.look }
            val inputs = EditorViewModel.preparePresetThumbnailInputs(
                sourceBitmap = srcFull,
                maskBitmap = maskFull,
                bgColorBitmap = null,
                looks = allLooks
            )
            try {
                assertTrue(max(inputs.sourceBitmap.width, inputs.sourceBitmap.height) <= 384)
                val smallMask = requireNotNull(inputs.maskBitmap)
                assertTrue(max(smallMask.width, smallMask.height) <= 384)
                assertEquals("Expected background color bitmap computed once across all presets", 1, inputs.bgColorComputedCount)
                val smallBg = requireNotNull(inputs.bgColorBitmap)

                val fullBg = SourceBlurEngine.computeBackgroundColorBitmap(srcFull, maskFull)
                try {
                    val cardW = 86
                    val cardH = 192
                    val geom = Geometry(aspectMode = AspectMode.RATIO_9_20)

                    fun bitmapToBuffer(b: Bitmap): ArgbBuffer {
                        val arr = IntArray(b.width * b.height)
                        b.getPixels(arr, 0, b.width, 0, 0, b.width, b.height)
                        return ArgbBuffer(b.width, b.height, arr)
                    }

                    val fullSrcBuf = bitmapToBuffer(srcFull)
                    val fullMaskBuf = bitmapToBuffer(maskFull)
                    val fullBgBuf = bitmapToBuffer(fullBg)

                    val smallSrcBuf = bitmapToBuffer(inputs.sourceBitmap)
                    val smallMaskBuf = bitmapToBuffer(smallMask)
                    val smallBgBuf = bitmapToBuffer(smallBg)

                    val presetsToCompare = listOf(
                        BuiltInPresets.CLASSIC_OVAL,
                        BuiltInPresets.DREAMY,
                        BuiltInPresets.ISOLATE,
                        BuiltInPresets.DIM_BACKGROUND
                    )
                    for (preset in presetsToCompare) {
                        val params = EditParams(geometry = geom, look = preset.look)
                        val blurFullBmp = if (preset.look.blur.enabled && preset.look.blur.amount > 0) {
                            val rFull = SourceBlurEngine.computeRadiusSourcePx(srcFull.width, srcFull.height, cardW, cardH, params)
                            SourceBlurEngine.computeBlurredBitmap(srcFull, maskFull, rFull, preset.look.subject.protectBlur, preset.look.subject.blurProtection)
                        } else null
                        val blurSmallBmp = if (preset.look.blur.enabled && preset.look.blur.amount > 0) {
                            val rSmall = SourceBlurEngine.computeRadiusSourcePx(inputs.sourceBitmap.width, inputs.sourceBitmap.height, cardW, cardH, params)
                            SourceBlurEngine.computeBlurredBitmap(inputs.sourceBitmap, inputs.maskBitmap, rSmall, preset.look.subject.protectBlur, preset.look.subject.blurProtection)
                        } else null

                        try {
                            val fullRender = ReferenceRenderer.render(
                                outW = cardW,
                                outH = cardH,
                                source = fullSrcBuf,
                                blurred = blurFullBmp?.let { bitmapToBuffer(it) } ?: fullSrcBuf,
                                mask = fullMaskBuf,
                                params = params,
                                applyDither = false,
                                bgEst = fullBgBuf
                            )
                            val smallRender = ReferenceRenderer.render(
                                outW = cardW,
                                outH = cardH,
                                source = smallSrcBuf,
                                blurred = blurSmallBmp?.let { bitmapToBuffer(it) } ?: smallSrcBuf,
                                mask = smallMaskBuf,
                                params = params,
                                applyDither = false,
                                bgEst = smallBgBuf
                            )
                            var diffSum = 0L
                            val count = fullRender.pixels.size
                            for (i in 0 until count) {
                                val p1 = fullRender.pixels[i]
                                val p2 = smallRender.pixels[i]
                                diffSum += abs(Color.red(p1) - Color.red(p2))
                                diffSum += abs(Color.green(p1) - Color.green(p2))
                                diffSum += abs(Color.blue(p1) - Color.blue(p2))
                            }
                            val meanChannelDiff = diffSum.toDouble() / (count * 3.0)
                            assertTrue(
                                "Preset ${preset.name} pre-scaled diff $meanChannelDiff exceeded 3.0 / 255",
                                meanChannelDiff <= 3.0
                            )
                        } finally {
                            blurFullBmp?.recycle()
                            blurSmallBmp?.recycle()
                        }
                    }
                } finally {
                    fullBg.recycle()
                }
            } finally {
                inputs.bgColorBitmap?.recycle()
                if (inputs.maskBitmap != null && inputs.maskBitmap !== maskFull) inputs.maskBitmap.recycle()
                if (inputs.sourceBitmap !== srcFull) inputs.sourceBitmap.recycle()
            }
        } finally {
            maskFull.recycle()
            srcFull.recycle()
        }
        }
    }

    @Test
    fun `preview matrix cache and bind cache match uncached render uniforms cleanly`() {
        val cache = PreviewMatrixCache()
        val geom1 = Geometry(aspectMode = AspectMode.RATIO_9_20, zoom = 1.4f, panX = 0.08f, panY = -0.05f, rotation90 = 90, straighten = 4.2f)
        val params1 = EditParams(geometry = geom1, look = BuiltInPresets.CLASSIC_OVAL.look)
        val params2SameGeomDifferentLook = EditParams(geometry = geom1, look = BuiltInPresets.DREAMY.look)

        val (srcArr1, maskArr1) = cache.resolve(1080, 1920, 1080, 2400, params1)
        val expected1 = WallpaperRenderer.previewMatrices(1080, 1920, 1080, 2400, params1)
        assertArrayEquals(expected1.first.toColumnMajorArray(), srcArr1, 1e-6f)
        assertArrayEquals(expected1.second.toColumnMajorArray(), maskArr1, 1e-6f)

        // Look-only change reuses exact cached FloatArrays
        val (srcArrCached, maskArrCached) = cache.resolve(1080, 1920, 1080, 2400, params2SameGeomDifferentLook)
        assertSame(srcArr1, srcArrCached)
        assertSame(maskArr1, maskArrCached)

        // Geometry change recomputes accurately
        val params3GeomChanged = params1.withGeometry(geom1.copy(zoom = 1.9f))
        val (srcArr3, maskArr3) = cache.resolve(1080, 1920, 1080, 2400, params3GeomChanged)
        val expected3 = WallpaperRenderer.previewMatrices(1080, 1920, 1080, 2400, params3GeomChanged)
        assertArrayEquals(expected3.first.toColumnMajorArray(), srcArr3, 1e-6f)
        assertArrayEquals(expected3.second.toColumnMajorArray(), maskArr3, 1e-6f)

        // Bind cache binds once for unchanged textures and rebinds only on change
        val shader = WallpaperRenderer.createRuntimeShader()
        val src = SyntheticPhotoGenerator.generateFlatGrey(64, 64, 128)
        val blur = SyntheticPhotoGenerator.generateFlatGrey(64, 64, 90)
        val placeholder = WallpaperRenderer.createPlaceholderBitmap()
        val srcShader = WallpaperRenderer.createBitmapShader(src)
        val blurShader = WallpaperRenderer.createBitmapShader(blur)
        val placeholderShader = WallpaperRenderer.createBitmapShader(placeholder)
        try {
            val bindCache = PreviewTextureBindCache()
            assertTrue(bindCache.bindIfChanged(shader, src, srcShader, null, null, null, null, placeholderShader, null, null))
            assertFalse(bindCache.bindIfChanged(shader, src, srcShader, null, null, null, null, placeholderShader, null, null))
            WallpaperRenderer.updateUniforms(shader, 108f, 240f, srcArr1, maskArr1, params1)
            assertTrue(bindCache.bindIfChanged(shader, src, srcShader, blur, blurShader, null, null, placeholderShader, null, null))
            assertFalse(bindCache.bindIfChanged(shader, src, srcShader, blur, blurShader, null, null, placeholderShader, null, null))
        } finally {
            placeholder.recycle()
            blur.recycle()
            src.recycle()
        }
    }
}
