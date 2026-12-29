package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import com.example.diagnostics.DiagnosticsModels
import com.example.diagnostics.DiagnosticsRunner
import com.example.diagnostics.SelfTestCheck
import com.example.diagnostics.SelfTestRunner
import com.example.diagnostics.WeightedProgressTracker
import com.example.imaging.ImageDecodePipeline
import com.example.imaging.ImportDecodeException
import com.example.imaging.SyntheticPhotoGenerator
import com.example.math.ArgbBuffer
import com.example.math.GeometryMath
import com.example.math.ReferenceRenderer
import com.example.model.AdjustParams
import com.example.model.AspectMode
import com.example.model.BlurParams
import com.example.model.BuiltInPresets
import com.example.model.EditParams
import com.example.model.Geometry
import com.example.model.Look
import com.example.model.ToneAdjust
import com.example.model.VignetteParams
import com.example.model.VignetteShape
import com.example.renderer.SourceBlurEngine
import com.example.renderer.WallpaperRenderer
import com.example.vision.MaskRefiner
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.max

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PipelineAndRendererTest {

    @Test
    fun `AGSL shader uniform declarations bind cleanly and match renderer uniform setters`() {
        val uniformRegex = Regex("""uniform\s+(?:shader|float\d*(?:x\d+)?)\s+(\w+)\s*;""")
        val declaredUniforms = uniformRegex.findAll(WallpaperRenderer.AGSL_SHADER)
            .map { it.groupValues[1] }
            .toSet()

        assertTrue("Expected at least 30 declared AGSL uniforms", declaredUniforms.size >= 30)

        val expectedUniforms = setOf(
            "uSource", "uBlurred", "uMask", "uBgColor",
            "uResolution", "uSourceSize", "uBlurredSize", "uMaskSize", "uBgColorSize",
            "uSourceMatrix", "uMaskMatrix",
            "uHasMask", "uShowMaskOverlay", "uCompareOriginal", "uHasBlurTexture", "uHasBgTexture",
            "uVigEnabled", "uVigCircle", "uVigStrength", "uVigMid", "uVigFeather",
            "uVigRoundnessN", "uVigStretchFactor", "uVigCenter", "uVigColor",
            "uBlurAmount", "uBlurLinked", "uBlurMid", "uBlurFeather",
            "uBrightness", "uContrast", "uShadows", "uHighlights", "uSaturation", "uWarmth",
            "uProtectVig", "uProtectBlur", "uVigProtection", "uBlurProtection",
            "uSubjBrightness", "uSubjContrast", "uSubjShadows", "uSubjHighlights", "uSubjSaturation", "uSubjWarmth",
            "uBgBrightness", "uBgContrast", "uBgShadows", "uBgHighlights", "uBgSaturation", "uBgWarmth",
            "uHasBgFill", "uBgFillColor", "uEdgeCleanup",
            "uDitherEnabled"
        )
        assertEquals("Declared AGSL uniforms must match WallpaperRenderer uniform contract", expectedUniforms, declaredUniforms)

        val shader = WallpaperRenderer.createRuntimeShader()
        val src = SyntheticPhotoGenerator.generateTestPhoto(120, 160)
        val blur = SyntheticPhotoGenerator.generateFlatGrey(60, 80, 140)
        val mask = SyntheticPhotoGenerator.generateFlatGrey(120, 160, 200)
        val bgEst = SyntheticPhotoGenerator.generateFlatGrey(120, 160, 80)
        val placeholder = WallpaperRenderer.createPlaceholderBitmap()

        val srcShader = WallpaperRenderer.createBitmapShader(src)
        val blurShader = WallpaperRenderer.createBitmapShader(blur)
        val maskShader = WallpaperRenderer.createBitmapShader(mask)
        val bgShader = WallpaperRenderer.createBitmapShader(bgEst)
        val placeholderShader = WallpaperRenderer.createBitmapShader(placeholder)

        // Bind with null optional textures
        WallpaperRenderer.bindTextures(shader, src, srcShader, null, null, null, null, placeholderShader)
        val mats = WallpaperRenderer.previewMatrices(src.width, src.height, 108, 240, EditParams())
        WallpaperRenderer.updateUniforms(
            shader = shader,
            resolutionW = 108f,
            resolutionH = 240f,
            sourceMatrix = mats.first,
            maskMatrix = mats.second,
            params = EditParams(),
            compareOriginal = false,
            showMaskOverlay = false,
            ditherEnabled = true
        )

        // Bind with all textures active
        WallpaperRenderer.bindTextures(shader, src, srcShader, blur, blurShader, mask, maskShader, placeholderShader, bgEst, bgShader)
        WallpaperRenderer.updateUniforms(
            shader = shader,
            resolutionW = 108f,
            resolutionH = 240f,
            sourceMatrix = mats.first,
            maskMatrix = mats.second,
            params = EditParams(look = BuiltInPresets.ISOLATE.look),
            compareOriginal = true,
            showMaskOverlay = true,
            ditherEnabled = false
        )

        src.recycle()
        blur.recycle()
        mask.recycle()
        bgEst.recycle()
        placeholder.recycle()
    }

    @Test
    fun `AGSL shader sources contain no h suffixes, no half types, and no GLSL-only syntax`() {
        val shaderSources = listOf("WallpaperRenderer.AGSL_SHADER" to WallpaperRenderer.AGSL_SHADER)

        val hSuffixRegex = Regex("""\b\d+(\.\d+)?h\b""")
        val halfWordRegex = Regex("""\bhalf\w*\b""", RegexOption.IGNORE_CASE)
        val halfSubstringRegex = Regex("""half""", RegexOption.IGNORE_CASE)
        val glslForbidden = listOf(
            "texture()" to Regex("""\btexture\s*\("""),
            "sampler2D" to Regex("""\bsampler2D\b"""),
            "gl_FragCoord" to Regex("""\bgl_FragCoord\b"""),
            "precision qualifier" to Regex("""\bprecision\s+(?:lowp|mediump|highp)\b"""),
            "#version" to Regex("""#version\b"""),
            "in/out global qualifier" to Regex("""^\s*(?:in|out|varying|attribute)\s+(?:float|int|bool|vec|mat|half|sampler)""", RegexOption.MULTILINE)
        )

        for ((name, source) in shaderSources) {
            val hMatch = hSuffixRegex.find(source)
            assertNull("$name must not contain numeric 'h' suffix (found '${hMatch?.value}')", hMatch)

            val halfWordMatch = halfWordRegex.find(source)
            assertNull("$name must not contain any 'half' type or identifier (found '${halfWordMatch?.value}')", halfWordMatch)

            val halfAnyMatch = halfSubstringRegex.find(source)
            assertNull("$name must not contain the word 'half' (found '${halfAnyMatch?.value}')", halfAnyMatch)

            for ((syntaxName, pattern) in glslForbidden) {
                val bad = pattern.find(source)
                assertNull("$name must not contain GLSL-only $syntaxName (found '${bad?.value}')", bad)
            }

            assertTrue("$name must define float4 main(float2 ...)", Regex("""float4\s+main\s*\(\s*float2\s+\w+\s*\)""").containsMatchIn(source))
            assertTrue("$name must sample textures using uniform shader .eval(...)", source.contains(".eval("))
        }
    }

    @Test
    fun `ReferenceRenderer renders all built-in presets, warmth shift, contrast, unlinked blur, and circle shape`() {
        val w = 108
        val h = 240
        val srcBuf = ArgbBuffer(w, h, IntArray(w * h) { (0xFF shl 24) or (128 shl 16) or (128 shl 8) or 128 })
        val blurBuf = ArgbBuffer(w, h, IntArray(w * h) { (0xFF shl 24) or (20 shl 16) or (220 shl 8) or 20 })

        for (preset in BuiltInPresets.ALL) {
            val out = ReferenceRenderer.render(
                outW = w,
                outH = h,
                source = srcBuf,
                blurred = blurBuf,
                mask = null,
                params = EditParams(look = preset.look),
                applyDither = false
            )
            assertEquals(w * h, out.pixels.size)
            assertTrue("Preset ${preset.name} must output opaque pixels", out.pixels.all { (it ushr 24) == 0xFF })
        }

        // Positive warmth boosts R and lowers B
        val warmParams = EditParams(look = Look.NEUTRAL.copy(adjust = AdjustParams(image = ToneAdjust(warmth = 80))))
        val warmPx = ReferenceRenderer.renderPixel(w / 2, h / 2, w, h, srcBuf, srcBuf, null, warmParams)
        val warmR = (warmPx ushr 16) and 0xFF
        val warmB = warmPx and 0xFF
        assertTrue("Positive warmth must increase R ($warmR) above B ($warmB)", warmR > warmB)

        // Unlinked large blur radius keeps center sharp even when vignette size is tight
        val unlinkedParams = EditParams(
            look = Look.NEUTRAL.copy(
                vignette = VignetteParams(enabled = true, strength = 0, size = 5, feather = 10),
                blur = BlurParams(amount = 80, linked = false, size = 90, feather = 10)
            )
        )
        val centerUnlinked = ReferenceRenderer.renderPixel(w / 2, h / 2, w, h, srcBuf, blurBuf, null, unlinkedParams)
        val centerG = (centerUnlinked ushr 8) and 0xFF
        assertTrue("Unlinked blur size=90 keeps center sharp (~128), got $centerG", abs(centerG - 128) <= 3)

        // Circle shape symmetric at equal pixel offsets along X and Y from center
        val circleParams = EditParams(
            look = Look.NEUTRAL.copy(
                vignette = VignetteParams(enabled = true, shape = VignetteShape.CIRCLE, strength = 100, size = 30, feather = 30, centerX = 0.5f, centerY = 0.5f)
            )
        )
        val dxPx = ReferenceRenderer.renderPixel(w / 2 + 40, h / 2, w, h, srcBuf, srcBuf, null, circleParams)
        val dyPx = ReferenceRenderer.renderPixel(w / 2, h / 2 + 40, w, h, srcBuf, srcBuf, null, circleParams)
        assertEquals((dxPx ushr 8) and 0xFF, (dyPx ushr 8) and 0xFF)
    }

    @Test
    fun `ImageDecodePipeline decodeForExport produces exact crop slice and composite matrix across orientations`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val srcFile = File(context.cacheDir, "quadrant_export_test.png")
        val fullW = 1200
        val fullH = 1600
        val bmp = Bitmap.createBitmap(fullW, fullH, Bitmap.Config.ARGB_8888, false, ColorSpace.get(ColorSpace.Named.SRGB))
        val c = Canvas(bmp)
        val paint = android.graphics.Paint()
        // 4 distinct solid quadrant colors
        paint.color = Color.rgb(240, 40, 40) // Top-Left: Red
        c.drawRect(0f, 0f, fullW / 2f, fullH / 2f, paint)
        paint.color = Color.rgb(40, 230, 40) // Top-Right: Green
        c.drawRect(fullW / 2f, 0f, fullW.toFloat(), fullH / 2f, paint)
        paint.color = Color.rgb(40, 60, 240) // Bottom-Left: Blue
        c.drawRect(0f, fullH / 2f, fullW / 2f, fullH.toFloat(), paint)
        paint.color = Color.rgb(240, 220, 40) // Bottom-Right: Yellow
        c.drawRect(fullW / 2f, fullH / 2f, fullW.toFloat(), fullH.toFloat(), paint)

        FileOutputStream(srcFile).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }

        val outW = 540
        val outH = 1200
        val cases = listOf(
            Geometry() to false,
            Geometry(zoom = 2.4f, panX = 0.14f, panY = -0.10f) to false,
            Geometry(zoom = 1.6f, rotation90 = 90, flipH = true, straighten = 12f) to false,
            Geometry(zoom = 1.8f, rotation90 = 180, flipH = false) to true,
            Geometry(aspectMode = AspectMode.RATIO_4_5, zoom = 2.0f, rotation90 = 270, straighten = -15f) to false
        )

        try {
            for ((rawGeom, halfRes) in cases) {
                val outSize = GeometryMath.outputSizeForAspect(rawGeom.aspectMode, outW, outH, fullW, fullH, rawGeom.rotation90)
                val geom = GeometryMath.constrain(rawGeom, fullW, fullH, outSize.width, outSize.height)
                val slice = ImageDecodePipeline.decodeForExport(
                    sourceFile = srcFile,
                    sourceFullW = fullW,
                    sourceFullH = fullH,
                    outW = outSize.width,
                    outH = outSize.height,
                    geometry = geom,
                    blurRadiusOutputPx = 40f,
                    forceHalfRes = halfRes
                )
                try {
                    assertFalse(slice.bitmap.hasAlpha())
                    assertTrue(max(slice.bitmap.width, slice.bitmap.height) <= ImageDecodePipeline.MAX_GPU_TEXTURE_DIM)

                    val baseMat = GeometryMath.frameToSourceMatrix(fullW, fullH, outSize.width, outSize.height, geom)
                    val sourceMat = slice.fullToSubMatrix * baseMat

                    // Every corner of output frame must sample safely inside [0, 1]^2 of slice.bitmap
                    for ((u, v) in listOf(0f to 0f, 1f to 0f, 0f to 1f, 1f to 1f)) {
                        val pt = sourceMat.map(u, v)
                        assertTrue("Corner ($u,$v) mapped outside slice X=${pt.x} for $geom", pt.x in -1e-2f..1.01f)
                        assertTrue("Corner ($u,$v) mapped outside slice Y=${pt.y} for $geom", pt.y in -1e-2f..1.01f)
                    }

                    // Interior frame points (away from x=0.5/y=0.5 quadrant cross edge) must match original pixel color
                    for ((u, v) in listOf(0.20f to 0.20f, 0.80f to 0.20f, 0.20f to 0.80f, 0.80f to 0.80f)) {
                        val fullUv = baseMat.map(u, v)
                        val origPx = bmp.getPixel(
                            (fullUv.x * fullW).toInt().coerceIn(0, fullW - 1),
                            (fullUv.y * fullH).toInt().coerceIn(0, fullH - 1)
                        )
                        val sliceUv = sourceMat.map(u, v)
                        val slicePx = slice.bitmap.getPixel(
                            (sliceUv.x * slice.bitmap.width).toInt().coerceIn(0, slice.bitmap.width - 1),
                            (sliceUv.y * slice.bitmap.height).toInt().coerceIn(0, slice.bitmap.height - 1)
                        )
                        assertTrue(
                            "Sample ($u,$v) RGB mismatch for $geom: orig=${Integer.toHexString(origPx)} slice=${Integer.toHexString(slicePx)}",
                            abs(((origPx ushr 16) and 0xFF) - ((slicePx ushr 16) and 0xFF)) <= 8 &&
                                abs(((origPx ushr 8) and 0xFF) - ((slicePx ushr 8) and 0xFF)) <= 8 &&
                                abs((origPx and 0xFF) - (slicePx and 0xFF)) <= 8
                        )
                    }
                } finally {
                    slice.bitmap.recycle()
                }
            }
        } finally {
            bmp.recycle()
            srcFile.delete()
        }
    }

    @Test
    fun `ImageDecodePipeline handles EXIF rotation, RGB_565 conversion, corrupt and tiny files`() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        // 1. Empty 0-byte file and zero dimensions throw CorruptOrUnsupported; unrecognized bytes throw ImportDecodeException
        val emptyFile = File(context.cacheDir, "empty_test.jpg").apply { writeBytes(ByteArray(0)) }
        var threwEmptyCorrupt = false
        try {
            ImageDecodePipeline.validateAndNormalizeImportedSource(emptyFile)
        } catch (_: ImportDecodeException.CorruptOrUnsupported) {
            threwEmptyCorrupt = true
        } finally {
            emptyFile.delete()
        }
        assertTrue(threwEmptyCorrupt)

        var threwZeroDims = false
        try {
            ImageDecodePipeline.validateDimensions(0, 500)
        } catch (_: ImportDecodeException.CorruptOrUnsupported) {
            threwZeroDims = true
        }
        assertTrue(threwZeroDims)

        val garbage = File(context.cacheDir, "corrupt_test.jpg").apply { writeText("not an image") }
        var threwImportErr = false
        try {
            ImageDecodePipeline.validateAndNormalizeImportedSource(garbage)
        } catch (_: ImportDecodeException) {
            threwImportErr = true
        } finally {
            garbage.delete()
        }
        assertTrue(threwImportErr)

        // 2. Too small (199x400)
        val tinyFile = File(context.cacheDir, "tiny_199.png")
        val tinyBmp = SyntheticPhotoGenerator.generateTestPhoto(199, 400)
        FileOutputStream(tinyFile).use { tinyBmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        tinyBmp.recycle()
        var caughtTooSmall: ImportDecodeException.TooSmall? = null
        try {
            ImageDecodePipeline.validateAndNormalizeImportedSource(tinyFile)
        } catch (e: ImportDecodeException.TooSmall) {
            caughtTooSmall = e
        } finally {
            tinyFile.delete()
        }
        assertNotNull(caughtTooSmall)
        assertEquals(199, caughtTooSmall!!.shortSide)

        // 3. EXIF Rotate 90 swaps raw 400x300 -> upright 300x400
        val exifJpg = File(context.cacheDir, "exif90.jpg")
        val rawBmp = SyntheticPhotoGenerator.generateTestPhoto(400, 300)
        FileOutputStream(exifJpg).use { rawBmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        rawBmp.recycle()
        ExifInterface(exifJpg.absolutePath).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            saveAttributes()
        }
        val uprightSize = ImageDecodePipeline.validateAndNormalizeImportedSource(exifJpg)
        assertEquals(300, uprightSize.width)
        assertEquals(400, uprightSize.height)
        val boundedExif = ImageDecodePipeline.decodeBounded(exifJpg, 200)
        assertEquals(150, boundedExif.width)
        assertEquals(200, boundedExif.height)
        boundedExif.recycle()
        exifJpg.delete()

        // 4. RGB_565 -> opaque ARGB_8888 sRGB
        val rgb565 = Bitmap.createBitmap(100, 100, Bitmap.Config.RGB_565)
        rgb565.eraseColor(Color.rgb(50, 140, 210))
        val converted = ImageDecodePipeline.ensureOpaqueSrgb(rgb565)
        assertEquals(Bitmap.Config.ARGB_8888, converted.config)
        assertEquals(ColorSpace.get(ColorSpace.Named.SRGB), converted.colorSpace)
        assertFalse(converted.hasAlpha())
        rgb565.recycle()
        converted.recycle()
    }

    @Test
    fun `SourceBlurEngine handles full-white mask fallback, tiny 8x8 bitmap, and 20_1 aspect strip`() = runBlocking {
        // 1. Full white mask with protection=100 forces bw < 0.02 fallback branch
        val src = SyntheticPhotoGenerator.generateTestPhoto(96, 96)
        val fullWhiteMask = SyntheticPhotoGenerator.generateFlatGrey(96, 96, 255)
        val fallbackBlur = SourceBlurEngine.computeBlurredBitmap(
            source = src,
            mask = fullWhiteMask,
            radiusSourcePx = 10f,
            protectBlur = true,
            protection = 100
        )
        assertTrue("Expected working blur width in 8..96, got ${fallbackBlur.width}", fallbackBlur.width in 8..96)
        assertTrue("Expected working blur height in 8..96, got ${fallbackBlur.height}", fallbackBlur.height in 8..96)
        assertFalse(fallbackBlur.hasAlpha())
        src.recycle()
        fullWhiteMask.recycle()
        fallbackBlur.recycle()

        // 2. Tiny 8x8 bitmap
        val tiny = SyntheticPhotoGenerator.generateFlatGrey(8, 8, 180)
        val tinyBlur = SourceBlurEngine.computeBlurredBitmap(tiny, null, 20f, false, 0)
        assertEquals(8, tinyBlur.width)
        assertEquals(8, tinyBlur.height)
        tiny.recycle()
        tinyBlur.recycle()

        // 3. Extreme 20:1 aspect strip
        val strip = SyntheticPhotoGenerator.generateTestPhoto(1600, 80)
        val stripBlur = SourceBlurEngine.computeBlurredBitmap(strip, null, 18f, false, 0)
        assertTrue(stripBlur.width >= 8 && stripBlur.height >= 8)
        strip.recycle()
        stripBlur.recycle()
    }

    @Test
    fun `MaskRefiner handles mismatched sizes, extreme edgeSoftness, coverage boundary, and grayscale round-trip`() = runBlocking {
        val guide = SyntheticPhotoGenerator.generateTestPhoto(64, 64)
        // Raw mask at 8x12 upsampled to 64x64 guide
        val raw = FloatArray(8 * 12) { idx ->
            val x = idx % 8
            val y = idx / 8
            if (x in 2..5 && y in 3..8) 1f else 0f
        }
        val conf = MaskRefiner.guidedFilterConfidence(guide, raw, rawW = 8, rawH = 12)
        assertEquals(64 * 64, conf.size)
        assertTrue(conf.all { !it.isNaN() && it in 0f..1f })

        val hard = MaskRefiner.buildThresholdedMaskBitmap(conf, 64, 64, edgeSoftness = 0)
        val soft = MaskRefiner.buildThresholdedMaskBitmap(conf, 64, 64, edgeSoftness = 100)
        assertNotNull(hard.centroid)
        assertNotNull(soft.centroid)
        hard.maskBitmap.recycle()
        soft.maskBitmap.recycle()

        // Sub-0.005 coverage -> null centroid
        val tinyConf = FloatArray(64 * 64) { i -> if (i < 10) 1f else 0f }
        val tinyRes = MaskRefiner.buildThresholdedMaskBitmap(tinyConf, 64, 64, edgeSoftness = 0)
        assertNull(tinyRes.centroid)
        tinyRes.maskBitmap.recycle()

        // Grayscale bitmap round-trip within 1/255
        val bmpRound = MaskRefiner.confidenceToGrayscaleBitmap(conf, 64, 64)
        val decodedConf = MaskRefiner.confidenceFromGrayscaleBitmap(bmpRound)
        assertEquals(conf.size, decodedConf.size)
        for (i in conf.indices) {
            assertTrue(abs(conf[i] - decodedConf[i]) <= 1f / 255f + 1e-4f)
        }
        bmpRound.recycle()
        guide.recycle()
    }

    @Test
    fun `MaskRefiner edgeShift and edgeSoftness are monotonic and old SubjectParams JSON deserializes safely`() = runBlocking {
        val sz = 128
        val conf = FloatArray(sz * sz) { idx ->
            val dx = (idx % sz) + 0.5f - sz * 0.5f
            val dy = (idx / sz) + 0.5f - sz * 0.5f
            if (kotlin.math.hypot(dx, dy) <= 32f) 1f else 0f
        }
        val eroded = MaskRefiner.buildThresholdedMaskBitmap(conf, sz, sz, edgeSoftness = 0, edgeShift = -60)
        val neutral = MaskRefiner.buildThresholdedMaskBitmap(conf, sz, sz, edgeSoftness = 0, edgeShift = 0)
        val dilated = MaskRefiner.buildThresholdedMaskBitmap(conf, sz, sz, edgeSoftness = 0, edgeShift = 60)
        assertTrue(eroded.coverageFraction < neutral.coverageFraction)
        assertTrue(neutral.coverageFraction < dilated.coverageFraction)
        eroded.maskBitmap.recycle()
        neutral.maskBitmap.recycle()
        dilated.maskBitmap.recycle()

        // Backward JSON compatibility: old SubjectParams missing background fields + legacy protection migration
        val oldJson = """{"schemaVersion":1,"look":{"subject":{"protectVignette":true,"protectBlur":true,"protection":75,"edgeSoftness":40}}}"""
        val decoded = com.example.model.AppJson.decodeFromString(EditParams.serializer(), oldJson)
        assertTrue(decoded.look.subject.protectVignette)
        assertEquals(75, decoded.look.subject.vignetteProtection)
        assertEquals(75, decoded.look.subject.blurProtection)
        assertEquals(0, decoded.look.adjust.background.brightness)
        assertEquals(0, decoded.look.adjust.background.saturation)
        assertNull(decoded.look.subject.bgFillColorArgb)
        assertEquals(60, decoded.look.subject.edgeCleanup)

        // Isolate & Dim Background round-trip
        for (preset in listOf(BuiltInPresets.ISOLATE, BuiltInPresets.DIM_BACKGROUND)) {
            val encoded = com.example.model.AppJson.encodeToString(Look.serializer(), preset.look)
            val rt = com.example.model.AppJson.decodeFromString(Look.serializer(), encoded)
            assertEquals(preset.look, rt)
        }
    }

    @Test
    fun `SelfTestRunner runAll never throws uncaught exceptions even without hardware surface`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val results = SelfTestRunner.runAll(context)
        assertTrue("Expected >= 23 self-test checks, got ${results.size}", results.size >= 23)
        assertTrue(results.all { it.name.isNotBlank() && it.detail.isNotBlank() })
    }

    @Test
    fun `WeightedProgressTracker tracks monotonic time-weighted percentage across all 35 steps`() {
        val steps = DiagnosticsRunner.ALL_WEIGHTED_STEPS
        assertEquals(35, steps.size)
        val tracker = WeightedProgressTracker(steps)

        var prevFrac = 0f
        var prevPct = 0
        steps.forEachIndexed { idx, step ->
            val pStart = tracker.start(step.id)
            assertTrue("Non-monotonic fraction at start of ${step.id}", pStart.fraction >= prevFrac)
            assertTrue("Non-monotonic percent at start of ${step.id}", pStart.percent >= prevPct)
            assertTrue("Premature 100% before completion at ${step.id}", pStart.percent <= 99)
            prevFrac = pStart.fraction
            prevPct = pStart.percent

            if (step.id == "perf_16c") {
                val stressMid = tracker.update(step.id, 0.5f, "16c. Slider stress (1200/2400)")
                assertTrue("Expected 16c start < 65%, got ${pStart.percent}%", pStart.percent in 45..65)
                assertTrue("Expected 16c midpoint > 70% and < 95%, got ${stressMid.percent}%", stressMid.percent in 70..95)
                assertTrue(stressMid.fraction > pStart.fraction)
                prevFrac = stressMid.fraction
                prevPct = stressMid.percent
            }

            val pDone = tracker.complete(step.id)
            assertTrue("Non-monotonic fraction at end of ${step.id}", pDone.fraction >= prevFrac)
            assertTrue("Non-monotonic percent at end of ${step.id}", pDone.percent >= prevPct)
            assertEquals(idx + 1, pDone.completedChecks)
            if (idx < steps.lastIndex) {
                assertTrue("Reached 100% early at step $idx", pDone.percent < 100)
            } else {
                assertEquals(100, pDone.percent)
                assertEquals(1f, pDone.fraction, 1e-6f)
            }
            prevFrac = pDone.fraction
            prevPct = pDone.percent
        }

        // Combined report includes overall summary plus both sections
        val context = ApplicationProvider.getApplicationContext<Context>()
        val report = DiagnosticsModels.formatDiagnosticsReport(
            context = context,
            selfTests = listOf(SelfTestCheck("GPU vs Ref", true, "ok")),
            perfTests = listOf(SelfTestCheck("15b. Export", true, "ok", isAdvisoryOnly = false)),
            screenSize = com.example.math.SizeInt(1080, 2424)
        )
        assertTrue(report.contains("Overall: 2/2 PASS (Functional: 1/1, Performance: 1/1 PASS)"))
        assertTrue(report.contains("=== Functional Self-Tests (1/1 PASS) ==="))
        assertTrue(report.contains("=== Performance Tests (1/1 PASS) ==="))
    }
}
