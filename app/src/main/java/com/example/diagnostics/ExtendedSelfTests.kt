package com.example.diagnostics

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.Paint
import android.media.ExifInterface
import android.os.Debug
import android.os.SystemClock
import com.example.data.ExportFormat
import com.example.data.LoadedProject
import com.example.data.ProjectRepository
import com.example.export.WallpaperExporter
import com.example.imaging.ImageDecodePipeline
import com.example.imaging.ImportDecodeException
import com.example.imaging.SyntheticPhotoGenerator
import com.example.math.GeometryMath
import com.example.math.ReferenceRenderer
import com.example.math.RgbFloat
import com.example.math.SizeInt
import com.example.math.SliderMath
import com.example.math.ToneMath
import com.example.model.AdjustParams
import com.example.model.AppJson
import com.example.model.AspectMode
import com.example.model.BlurParams
import com.example.model.BuiltInPresets
import com.example.model.EditParams
import com.example.model.Geometry
import com.example.model.Look
import com.example.model.ProjectMeta
import com.example.model.SubjectParams
import com.example.model.ToneAdjust
import com.example.model.VignetteParams
import com.example.renderer.OffscreenRenderQueue
import com.example.renderer.RenderKind
import com.example.renderer.SourceBlurEngine
import com.example.ui.PreviewTextures
import com.example.vision.MaskRefiner
import com.example.vision.MlVisionPipeline
import com.example.vision.SubjectStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Diagnostics tests 7..14 plus the 4 Background Isolation self-tests.
 */
object ExtendedSelfTests {

    suspend fun runAll(
        context: Context,
        screenSize: SizeInt,
        previewCaptureHost: PreviewCaptureHost?,
        callbacks: DiagnosticRunCallbacks? = null
    ): List<SelfTestCheck> {
        val out = mutableListOf<SelfTestCheck>()
        suspend fun record(stepId: String, block: suspend () -> SelfTestCheck) {
            callbacks?.onStepStart(stepId)
            val c = block()
            out += c
            callbacks?.onFunctionalCheckCompleted(stepId, c)
        }
        record("prev_eq_exp") { runPreviewEqualsExportTest(context, previewCaptureHost, callbacks) }
        record("blur_corr") { runBlurCorrectnessTest() }
        record("halo_blur") { runHaloFreeBlurTest() }
        record("dither_det") { runDitherAndDeterminismTest() }
        record("export_pipe") { runExportPipelineTest(context, screenSize, callbacks) }
        record("import_pipe") { runImportPipelineTest(context, callbacks) }
        record("proj_persist") { runProjectPersistenceTest(context) }
        record("vision_status") { runVisionPipelineStatusTest(context) }
        // 4 Background Isolation tests
        record("bg_black") { runPureBlackBackgroundTest() }
        record("bg_fringe") { runFringeRemovalTest() }
        record("bg_shift") { runEdgeShiftTest() }
        record("bg_prev_exp") { runBackgroundPreviewEqualsExportTest(previewCaptureHost) }
        // Round 3 Phase 2 rendering & target tests
        record("adj_isolation") { runTargetIsolationSelfTest() }
        record("adj_neutral") { runTargetNeutralIdentitySelfTest() }
        record("bri_curve") { runBrightnessCurveSelfTest() }
        record("mig_render") { runMigratedProjectRenderSelfTest() }
        return out
    }

    private suspend fun runPreviewEqualsExportTest(
        context: Context,
        host: PreviewCaptureHost?,
        callbacks: DiagnosticRunCallbacks? = null
    ): SelfTestCheck {
        if (host == null) {
            return SelfTestCheck("7. Preview equals export", false, "FAIL: PreviewCaptureHost unavailable (expected GPU preview surface, actual null)")
        }
        val testSize = SizeInt(270, 600)
        val src = SyntheticPhotoGenerator.generateTestPhoto(360, 480)
        val tmpFile = File(context.cacheDir, "diag_prev_exp_src.png")
        return try {
            withContext(Dispatchers.IO) {
                FileOutputStream(tmpFile).use { src.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            val proj = LoadedProject(
                id = "diag_pe",
                folder = context.cacheDir,
                sourceFile = tmpFile,
                maskFile = File(context.cacheDir, "none.png"),
                thumbFile = File(context.cacheDir, "none.jpg"),
                params = EditParams(),
                meta = ProjectMeta(id = "diag_pe", createdAt = 0L, updatedAt = 0L, sourceWidth = src.width, sourceHeight = src.height)
            )
            val cases = listOf(
                "Classic Oval" to EditParams(look = BuiltInPresets.CLASSIC_OVAL.look),
                "Dreamy" to EditParams(look = BuiltInPresets.DREAMY.look),
                "Straighten +20" to EditParams(
                    geometry = GeometryMath.constrain(Geometry(straighten = 20f), src.width, src.height, testSize.width, testSize.height),
                    look = BuiltInPresets.SPOTLIGHT.look
                )
            )

            var worstMean = 0.0
            var worstMax = 0
            cases.forEachIndexed { idx, (label, params) ->
                callbacks?.onStepProgress(
                    "prev_eq_exp",
                    idx.toFloat() / cases.size,
                    "7. Preview equals export (${idx + 1}/${cases.size}: $label)"
                )
                val blurred = if (params.look.blur.amount > 0) {
                    val rad = SourceBlurEngine.computeRadiusSourcePx(src.width, src.height, testSize.width, testSize.height, params)
                    SourceBlurEngine.computeBlurredBitmap(src, null, rad, false, 0)
                } else null
                val previewBmp = host.renderAndCapturePreview(
                    textures = PreviewTextures(src, blurred, null),
                    params = params,
                    sourceW = src.width,
                    sourceH = src.height,
                    screenSize = testSize,
                    ditherEnabled = false
                )
                val exportBmp = WallpaperExporter.renderExportBitmap(proj, params, testSize, maskBitmap = null, ditherEnabled = false)
                try {
                    val diff = compareBitmaps(previewBmp, exportBmp)
                    worstMean = max(worstMean, diff.first)
                    worstMax = max(worstMax, diff.second)
                    if (diff.first > 2.0 || diff.second > 12) {
                        return SelfTestCheck(
                            "7. Preview equals export",
                            false,
                            String.format(Locale.US, "Case %s failed: expected mean<=2.0/max<=12, actual mean=%.2f max=%d", label, diff.first, diff.second)
                        )
                    }
                } finally {
                    blurred?.recycle()
                    previewBmp.recycle()
                    exportBmp.recycle()
                }
            }
            SelfTestCheck(
                "7. Preview equals export",
                true,
                String.format(Locale.US, "3 cases (Classic Oval, Dreamy, +20°): worst mean=%.2f max=%d / 255 (limit ≤2.0 / ≤12)", worstMean, worstMax)
            )
        } catch (t: Throwable) {
            SelfTestCheck("7. Preview equals export", false, "Error: ${t.message}")
        } finally {
            src.recycle()
            tmpFile.delete()
        }
    }

    private suspend fun runBlurCorrectnessTest(): SelfTestCheck {
        val checker = SyntheticPhotoGenerator.generateCheckerboard(320, 400, cellPx = 8)
        return try {
            val outW = 160
            val outH = 200
            val sharpBmp = OffscreenRenderQueue.render(
                RenderKind.SELF_TEST, "ST_BLUR_SHARP", outW, outH, checker,
                params = EditParams(geometry = Geometry(aspectMode = AspectMode.ORIGINAL), look = Look.NEUTRAL),
                ditherEnabled = false
            )
            val rad = SourceBlurEngine.computeRadiusSourcePx(
                checker.width, checker.height, outW, outH,
                EditParams(look = Look.NEUTRAL.copy(blur = BlurParams(amount = 100)))
            )
            val blurredTex = SourceBlurEngine.computeBlurredBitmap(checker, null, rad, false, 0)

            val unlinkedParams = EditParams(
                geometry = Geometry(aspectMode = AspectMode.ORIGINAL),
                look = Look.NEUTRAL.copy(
                    vignette = VignetteParams(enabled = true, strength = 0, size = 10, feather = 5),
                    blur = BlurParams(amount = 100, linked = false, size = 90, feather = 5)
                )
            )
            val linkedParams = EditParams(
                geometry = Geometry(aspectMode = AspectMode.ORIGINAL),
                look = Look.NEUTRAL.copy(
                    vignette = VignetteParams(enabled = true, strength = 0, size = 90, feather = 5),
                    blur = BlurParams(amount = 100, linked = true)
                )
            )
            // Negative control: unlinked blur size 0 must blur center
            val negParams = EditParams(
                geometry = Geometry(aspectMode = AspectMode.ORIGINAL),
                look = Look.NEUTRAL.copy(
                    vignette = VignetteParams(enabled = true, strength = 0, size = 90, feather = 5),
                    blur = BlurParams(amount = 100, linked = false, size = 0, feather = 5)
                )
            )

            val unlinkedBmp = OffscreenRenderQueue.render(RenderKind.SELF_TEST, "ST_BLUR_U", outW, outH, checker, blurredTex, params = unlinkedParams, ditherEnabled = false)
            val linkedBmp = OffscreenRenderQueue.render(RenderKind.SELF_TEST, "ST_BLUR_L", outW, outH, checker, blurredTex, params = linkedParams, ditherEnabled = false)
            val negBmp = OffscreenRenderQueue.render(RenderKind.SELF_TEST, "ST_BLUR_NEG", outW, outH, checker, blurredTex, params = negParams, ditherEnabled = false)
            try {
                // Full-frame edge energy contrast reduction test (size=0 blurred across whole frame = negBmp!)
                val sharpEdge = edgeContrastMean(sharpBmp)
                val blurEdge = edgeContrastMean(negBmp)
                val reductionPct = if (sharpEdge > 1e-4) (1.0 - blurEdge / sharpEdge) * 100.0 else 0.0

                // Center sharpness for unlinked size=90, plus mid-ring sharpness (r=0.35..0.55)
                // which stays 100% sharp at blur size=90 (m=1.46) yet 100% blurred at size=0 (edge1=0.247)
                val cx = outW / 2
                val cy = outH / 2
                var centerDiffMax = 0
                var ringUnlinkedDiffMax = 0
                var negRingDiffMax = 0
                for (dy in -6..6) for (dx in -6..6) {
                    val s = sharpBmp.getPixel(cx + dx, cy + dy) and 0xFF
                    val u = unlinkedBmp.getPixel(cx + dx, cy + dy) and 0xFF
                    centerDiffMax = max(centerDiffMax, abs(s - u))
                }
                for (dy in -6..6) for (dx in 28..44) {
                    val s = sharpBmp.getPixel(cx + dx, cy + dy) and 0xFF
                    val u = unlinkedBmp.getPixel(cx + dx, cy + dy) and 0xFF
                    val neg = negBmp.getPixel(cx + dx, cy + dy) and 0xFF
                    ringUnlinkedDiffMax = max(ringUnlinkedDiffMax, abs(s - u))
                    negRingDiffMax = max(negRingDiffMax, abs(s - neg))
                }
                val linkDiff = compareBitmaps(unlinkedBmp, linkedBmp).first

                // BlurKey unnecessary recompute count == 0 for 5% change or Protection change
                val k0 = SourceBlurEngine.BlurKey(20f, false, 1)
                val kSmall = SourceBlurEngine.BlurKey(21f, false, 1)
                val unnecessaryRecomputes = if (kSmall.needsRecompute(k0, 100)) 1 else 0

                if (negRingDiffMax <= 2) {
                    return SelfTestCheck("8. Blur correctness [S]", false, "FAIL: test not sensitive (size=0 ring diff=$negRingDiffMax <= 2)")
                }
                val ok = reductionPct >= 60.0 && centerDiffMax <= 2 && ringUnlinkedDiffMax <= 2 && linkDiff <= 1.5 && unnecessaryRecomputes == 0
                SelfTestCheck(
                    "8. Blur correctness [S]",
                    ok,
                    String.format(
                        Locale.US,
                        "Contrast drop=%.1f%% (≥60%%), unlinked center=%d/ring=%d (≤2), linked diff=%.2f (≤1.5), extra recomputes=%d, negRingDiff=%d",
                        reductionPct, centerDiffMax, ringUnlinkedDiffMax, linkDiff, unnecessaryRecomputes, negRingDiffMax
                    )
                )
            } finally {
                sharpBmp.recycle()
                blurredTex.recycle()
                unlinkedBmp.recycle()
                linkedBmp.recycle()
                negBmp.recycle()
            }
        } catch (t: Throwable) {
            SelfTestCheck("8. Blur correctness [S]", false, "Error: ${t.message}")
        } finally {
            checker.recycle()
        }
    }

    private suspend fun runHaloFreeBlurTest(): SelfTestCheck {
        val (src, mask) = SyntheticPhotoGenerator.generateDiscAndMask(320, 320, discRadiusPx = 68f)
        return try {
            val blurredProt = SourceBlurEngine.computeBlurredBitmap(src, mask, 18f, protectBlur = true, protection = 100)
            val blurredUnprot = SourceBlurEngine.computeBlurredBitmap(src, mask, 18f, protectBlur = false, protection = 0)
            val protParams = EditParams(
                geometry = Geometry(aspectMode = AspectMode.ORIGINAL),
                look = Look.NEUTRAL.copy(
                    vignette = VignetteParams(enabled = false, strength = 0),
                    blur = BlurParams(amount = 100, linked = false, size = 0, feather = 5),
                    subject = SubjectParams(protectBlur = true, blurProtection = 100)
                )
            )
            val unprotParams = protParams.copy(look = protParams.look.copy(subject = SubjectParams(protectBlur = false, blurProtection = 0)))
            val gpuProt = OffscreenRenderQueue.render(RenderKind.SELF_TEST, "ST_HALO_PROT", 320, 320, src, blurredProt, mask, params = protParams, ditherEnabled = false)
            val gpuNeg = OffscreenRenderQueue.render(RenderKind.SELF_TEST, "ST_HALO_NEG", 320, 320, src, blurredUnprot, mask, params = unprotParams, ditherEnabled = false)
            try {
                var maxRingBleed = 0
                var maxNegBleed = 0
                var maxInteriorDiff = 0
                val cx = 160f
                val cy = 160f
                for (y in 0 until 320) {
                    for (x in 0 until 320) {
                        val d = hypot(x + 0.5f - cx, y + 0.5f - cy)
                        if (d in 72f..80f) {
                            val pr = (gpuProt.getPixel(x, y) ushr 16) and 0xFF
                            val nr = (gpuNeg.getPixel(x, y) ushr 16) and 0xFF
                            maxRingBleed = max(maxRingBleed, abs(pr - 20))
                            maxNegBleed = max(maxNegBleed, abs(nr - 20))
                        } else if (d <= 62f) {
                            val p = gpuProt.getPixel(x, y)
                            val dr = abs(((p ushr 16) and 0xFF) - 245)
                            val dg = abs(((p ushr 8) and 0xFF) - 20)
                            val db = abs((p and 0xFF) - 20)
                            maxInteriorDiff = max(maxInteriorDiff, max(dr, max(dg, db)))
                        }
                    }
                }
                if (maxNegBleed <= 20) {
                    return SelfTestCheck("9. Halo-free subject blur [S]", false, "FAIL: test not sensitive (unprotected bleed=$maxNegBleed <= 20)")
                }
                val ok = maxRingBleed <= 3 && maxInteriorDiff <= 2
                SelfTestCheck(
                    "9. Halo-free subject blur [S]",
                    ok,
                    "Ring bleed=$maxRingBleed/255 (≤3), interior diff=$maxInteriorDiff (≤2), neg bleed=$maxNegBleed (>20)"
                )
            } finally {
                blurredProt.recycle()
                blurredUnprot.recycle()
                gpuProt.recycle()
                gpuNeg.recycle()
            }
        } catch (t: Throwable) {
            SelfTestCheck("9. Halo-free subject blur [S]", false, "Error: ${t.message}")
        } finally {
            src.recycle()
            mask.recycle()
        }
    }

    private suspend fun runDitherAndDeterminismTest(): SelfTestCheck {
        val flat = SyntheticPhotoGenerator.generateFlatGrey(270, 600, lumaByte = 140)
        return try {
            val params = EditParams(look = Look.CLASSIC_OVAL)
            val r1 = OffscreenRenderQueue.render(RenderKind.SELF_TEST, "ST_DET_1", 270, 600, flat, params = params, ditherEnabled = true)
            val r2 = OffscreenRenderQueue.render(RenderKind.SELF_TEST, "ST_DET_2", 270, 600, flat, params = params, ditherEnabled = true)
            try {
                val n = 270 * 600
                val p1 = IntArray(n)
                val p2 = IntArray(n)
                r1.getPixels(p1, 0, 270, 0, 0, 270, 600)
                r2.getPixels(p2, 0, 270, 0, 0, 270, 600)
                val identical = p1.contentEquals(p2)

                var maxFlatRun = 0
                val residuals = mutableListOf<Double>()
                for (lineIdx in 0 until 20) {
                    val angle = (lineIdx / 20.0) * 2.0 * PI
                    val lineVals = mutableListOf<Int>()
                    for (step in 55..120) {
                        val px = (135 + cos(angle) * step).roundToInt().coerceIn(0, 269)
                        val py = (288 + sin(angle) * step * 2.1).roundToInt().coerceIn(0, 599)
                        lineVals += ((p1[py * 270 + px] ushr 8) and 0xFF)
                    }
                    var curRun = 1
                    for (i in 1 until lineVals.size) {
                        if (lineVals[i] == lineVals[i - 1]) {
                            curRun++
                            maxFlatRun = max(maxFlatRun, curRun)
                        } else {
                            curRun = 1
                        }
                    }
                    for (i in 2 until lineVals.size - 2) {
                        val smooth = (lineVals[i - 2] + lineVals[i - 1] + lineVals[i] + lineVals[i + 1] + lineVals[i + 2]) / 5.0
                        residuals += (lineVals[i] - smooth)
                    }
                }
                val meanRes = residuals.average()
                val stdRes = sqrt(residuals.sumOf { (it - meanRes) * (it - meanRes) } / residuals.size.coerceAtLeast(1))
                val ok = identical && maxFlatRun <= 24 && stdRes in 0.3..1.0
                SelfTestCheck(
                    "10. Dither & determinism",
                    ok,
                    String.format(
                        Locale.US,
                        "Deterministic=%s, maxFlatRun=%d px (≤24), noise std=%.3f LSB (0.30..1.00)",
                        identical, maxFlatRun, stdRes
                    )
                )
            } finally {
                r1.recycle()
                r2.recycle()
            }
        } catch (t: Throwable) {
            SelfTestCheck("10. Dither & determinism", false, "Error: ${t.message}")
        } finally {
            flat.recycle()
        }
    }

    private suspend fun runExportPipelineTest(
        context: Context,
        screenSize: SizeInt,
        callbacks: DiagnosticRunCallbacks? = null
    ): SelfTestCheck {
        val srcFile = File(context.cacheDir, "st_exp_src.png")
        val jpgFile = File(context.cacheDir, "st_exp_out.jpg")
        val pngFile = File(context.cacheDir, "st_exp_out.png")
        val bigFile = File(context.cacheDir, "st_exp_6k.jpg")
        return try {
            val src = SyntheticPhotoGenerator.generateTestPhoto(900, 1200)
            withContext(Dispatchers.IO) { FileOutputStream(srcFile).use { src.compress(Bitmap.CompressFormat.PNG, 100, it) } }
            src.recycle()

            val proj = LoadedProject(
                id = "st_exp",
                folder = context.cacheDir,
                sourceFile = srcFile,
                maskFile = File(context.cacheDir, "none.png"),
                thumbFile = File(context.cacheDir, "none.jpg"),
                params = EditParams(look = BuiltInPresets.CLASSIC_OVAL.look),
                meta = ProjectMeta(id = "st_exp", createdAt = 0L, updatedAt = 0L, sourceWidth = 900, sourceHeight = 1200)
            )
            val expectedOut = GeometryMath.outputSizeForAspect(
                proj.params.geometry.aspectMode,
                screenSize.width,
                screenSize.height,
                900,
                1200,
                proj.params.geometry.rotation90,
                proj.params.geometry.isLandscape
            )
            val rendered = WallpaperExporter.renderExportBitmap(proj, proj.params, screenSize, maskBitmap = null, ditherEnabled = false)
            WallpaperExporter.writeBitmapToFile(rendered, jpgFile, ExportFormat.JPEG_95)
            WallpaperExporter.writeBitmapToFile(rendered, pngFile, ExportFormat.PNG)

            val jpgDec = withContext(Dispatchers.IO) { ImageDecodePipeline.decodeSoftwareBitmap(jpgFile) }
            val pngDec = withContext(Dispatchers.IO) { ImageDecodePipeline.decodeSoftwareBitmap(pngFile) }
            val srgb = ColorSpace.get(ColorSpace.Named.SRGB)
            val exif = ExifInterface(jpgFile.absolutePath)
            val zeroGps = exif.getAttribute(ExifInterface.TAG_GPS_LATITUDE) == null &&
                exif.getAttribute(ExifInterface.TAG_GPS_LONGITUDE) == null

            val pngDiff = compareBitmaps(rendered, pngDec).second
            val jpgMean = compareBitmaps(rendered, jpgDec).first
            val sizeOk = pngDec.width == expectedOut.width && pngDec.height == expectedOut.height &&
                jpgDec.width == expectedOut.width && jpgDec.height == expectedOut.height
            val colorOk = pngDec.colorSpace == srgb && jpgDec.colorSpace == srgb

            rendered.recycle()
            jpgDec.recycle()
            pngDec.recycle()

            callbacks?.onStepProgress("export_pipe", 0.5f, "11. Export pipeline (6000×4000 +30°)")
            // Large 6000x4000 straighten +30 test
            val bigBmp = SyntheticPhotoGenerator.generateFlatGrey(6000, 4000, 220)
            withContext(Dispatchers.IO) { FileOutputStream(bigFile).use { bigBmp.compress(Bitmap.CompressFormat.JPEG, 88, it) } }
            bigBmp.recycle()
            val bigProj = proj.copy(sourceFile = bigFile, meta = ProjectMeta(id = "st_big", createdAt = 0L, updatedAt = 0L, sourceWidth = 6000, sourceHeight = 4000))
            val bigOutSize = GeometryMath.outputSizeForAspect(AspectMode.RATIO_9_20, screenSize.width, screenSize.height, 6000, 4000, 0, false)
            val bigGeom = GeometryMath.constrain(Geometry(straighten = 30f), 6000, 4000, bigOutSize.width, bigOutSize.height)
            val bigOut = WallpaperExporter.renderExportBitmap(bigProj, EditParams(geometry = bigGeom, look = Look.NEUTRAL), screenSize, null, false)
            val bigOk = bigOut.width == bigOutSize.width && bigOut.height == bigOutSize.height &&
                ((bigOut.getPixel(0, 0) ushr 8) and 0xFF) > 180
            bigOut.recycle()

            val ok = sizeOk && colorOk && zeroGps && pngDiff <= 1 && jpgMean <= 2.0 && bigOk
            SelfTestCheck(
                "11. Export pipeline",
                ok,
                String.format(
                    Locale.US,
                    "Size=%s sRGB=%s noGPS=%s PNGmax=%d (≤1) JPGmean=%.2f (≤2.0) 6k+30°=%s",
                    sizeOk, colorOk, zeroGps, pngDiff, jpgMean, bigOk
                )
            )
        } catch (t: Throwable) {
            SelfTestCheck("11. Export pipeline", false, "Error: ${t.message}")
        } finally {
            srcFile.delete()
            jpgFile.delete()
            pngFile.delete()
            bigFile.delete()
        }
    }

    private suspend fun runImportPipelineTest(
        context: Context,
        callbacks: DiagnosticRunCallbacks? = null
    ): SelfTestCheck {
        val files = mutableListOf<File>()
        return try {
            // 1. EXIF 1, 3, 6, 8 upright red top-left check
            val exifCases = listOf(
                ExifInterface.ORIENTATION_NORMAL to Pair(0.15f, 0.15f),
                ExifInterface.ORIENTATION_ROTATE_180 to Pair(0.85f, 0.85f),
                ExifInterface.ORIENTATION_ROTATE_90 to Pair(0.15f, 0.85f),
                ExifInterface.ORIENTATION_ROTATE_270 to Pair(0.85f, 0.15f)
            )
            var exifOk = true
            for ((orient, markerFrac) in exifCases) {
                val f = File(context.cacheDir, "st_exif_$orient.jpg").also { files += it }
                val raw = Bitmap.createBitmap(400, 300, Bitmap.Config.ARGB_8888, false, ColorSpace.get(ColorSpace.Named.SRGB))
                raw.eraseColor(Color.rgb(20, 40, 200))
                val c = Canvas(raw)
                val p = Paint().apply { color = Color.rgb(250, 20, 20) }
                c.drawCircle(400f * markerFrac.first, 300f * markerFrac.second, 30f, p)
                withContext(Dispatchers.IO) { FileOutputStream(f).use { raw.compress(Bitmap.CompressFormat.JPEG, 95, it) } }
                raw.recycle()
                ExifInterface(f.absolutePath).apply {
                    setAttribute(ExifInterface.TAG_ORIENTATION, orient.toString())
                    saveAttributes()
                }
                val upright = ImageDecodePipeline.validateAndNormalizeImportedSource(f)
                val dec = ImageDecodePipeline.decodeBounded(f, 400)
                val px = dec.getPixel((dec.width * 0.15f).toInt(), (dec.height * 0.15f).toInt())
                val isRedTopLeft = ((px ushr 16) and 0xFF) > 190 && (px and 0xFF) < 70
                val expectedSwapped = orient == ExifInterface.ORIENTATION_ROTATE_90 || orient == ExifInterface.ORIENTATION_ROTATE_270
                val dimsOk = if (expectedSwapped) upright.width == 300 && upright.height == 400 else upright.width == 400 && upright.height == 300
                dec.recycle()
                if (!isRedTopLeft || !dimsOk) exifOk = false
            }

            // 2. Transparent PNG composited over black
            val transFile = File(context.cacheDir, "st_trans.png").also { files += it }
            val transBmp = Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888, true, ColorSpace.get(ColorSpace.Named.SRGB))
            transBmp.eraseColor(Color.TRANSPARENT)
            withContext(Dispatchers.IO) { FileOutputStream(transFile).use { transBmp.compress(Bitmap.CompressFormat.PNG, 100, it) } }
            transBmp.recycle()
            val transDec = ImageDecodePipeline.decodeBounded(transFile, 300)
            val transOk = !transDec.hasAlpha() && transDec.getPixel(150, 150) == Color.BLACK
            transDec.recycle()

            // 3. Tiny 150x150 rejected & corrupt rejected
            val tinyFile = File(context.cacheDir, "st_tiny150.png").also { files += it }
            val tiny = SyntheticPhotoGenerator.generateFlatGrey(150, 150, 128)
            withContext(Dispatchers.IO) { FileOutputStream(tinyFile).use { tiny.compress(Bitmap.CompressFormat.PNG, 100, it) } }
            tiny.recycle()
            val tinyRejected = runCatching { ImageDecodePipeline.validateAndNormalizeImportedSource(tinyFile) }
                .exceptionOrNull() is ImportDecodeException.TooSmall

            val badFile = File(context.cacheDir, "st_corrupt.jpg").also { files += it }
            badFile.writeText("corrupt_bytes_xyz")
            val corruptRejected = runCatching { ImageDecodePipeline.validateAndNormalizeImportedSource(badFile) }
                .exceptionOrNull() is ImportDecodeException

            callbacks?.onStepProgress("import_pipe", 0.5f, "12. Import pipeline (8000×6000 RGB_565)")
            // 4. 8000x6000 RGB_565 JPEG preview <= 4096 + heap delta
            val hugeFile = File(context.cacheDir, "st_8k.jpg").also { files += it }
            val rgb565 = Bitmap.createBitmap(8000, 6000, Bitmap.Config.RGB_565)
            rgb565.eraseColor(Color.rgb(80, 120, 160))
            withContext(Dispatchers.IO) { FileOutputStream(hugeFile).use { rgb565.compress(Bitmap.CompressFormat.JPEG, 75, it) } }
            rgb565.recycle()
            System.gc()
            val heapBefore = Debug.getNativeHeapAllocatedSize()
            val hugeSize = ImageDecodePipeline.validateAndNormalizeImportedSource(hugeFile)
            val hugePreview = ImageDecodePipeline.decodeForPreview(hugeFile, 2400)
            val hugeOk = hugeSize.width == 8000 && hugeSize.height == 6000 &&
                max(hugePreview.width, hugePreview.height) <= 4096 &&
                !hugePreview.hasAlpha() && hugePreview.config == Bitmap.Config.ARGB_8888
            hugePreview.recycle()
            System.gc()
            val heapDeltaMb = (Debug.getNativeHeapAllocatedSize() - heapBefore) / (1024.0 * 1024.0)

            val ok = exifOk && transOk && tinyRejected && corruptRejected && hugeOk
            SelfTestCheck(
                "12. Import pipeline",
                ok,
                String.format(
                    Locale.US,
                    "EXIF(1,3,6,8)=%s transOverBlack=%s tinyRej=%s corruptRej=%s 8kPreviewCap=%s heapDelta=%.1fMB",
                    exifOk, transOk, tinyRejected, corruptRejected, hugeOk, heapDeltaMb
                )
            )
        } catch (t: Throwable) {
            SelfTestCheck("12. Import pipeline", false, "Error: ${t.message}")
        } finally {
            files.forEach { it.delete() }
        }
    }

    private suspend fun runProjectPersistenceTest(context: Context): SelfTestCheck {
        var id1: String? = null
        var id2: String? = null
        val repo1 = ProjectRepository(context)
        return try {
            val bmp = SyntheticPhotoGenerator.generateTestPhoto(300, 400)
            val created = try {
                repo1.createProjectFromBitmap(bmp, BuiltInPresets.CLASSIC_OVAL.look, BuiltInPresets.CLASSIC_OVAL.id)
            } finally {
                bmp.recycle()
            }
            id1 = created.id
            val edited = EditParams(
                geometry = Geometry(zoom = 1.6f, rotation90 = 90, straighten = 8f, flipH = true),
                look = BuiltInPresets.DREAMY.look
            )
            repo1.saveParams(id1, edited)

            val repo2 = ProjectRepository(context)
            val reloaded = repo2.loadProject(id1)
            val paramsMatch = reloaded != null && reloaded.params == edited
            val src1 = ImageDecodePipeline.decodeBounded(reloaded!!.sourceFile, 400)
            val rA = OffscreenRenderQueue.render(RenderKind.SELF_TEST, "ST_PERS_A", 144, 320, src1, params = reloaded.params, ditherEnabled = true)
            val rB = OffscreenRenderQueue.render(RenderKind.SELF_TEST, "ST_PERS_B", 144, 320, src1, params = edited, ditherEnabled = true)
            src1.recycle()
            val pA = IntArray(144 * 320).also { rA.getPixels(it, 0, 144, 0, 0, 144, 320) }
            val pB = IntArray(144 * 320).also { rB.getPixels(it, 0, 144, 0, 0, 144, 320) }
            rA.recycle(); rB.recycle()
            val renderIdentical = pA.contentEquals(pB)

            id2 = repo2.duplicateProject(id1)
            var isolated = false
            if (id2 != null) {
                repo2.saveParams(id2, edited.withLook(BuiltInPresets.SPOTLIGHT.look))
                val origAfter = repo2.loadProject(id1)
                isolated = origAfter?.params == edited
            }
            repo2.deleteProject(id1)
            if (id2 != null) repo2.deleteProject(id2)
            val deletedClean = !repo2.projectFolder(id1).exists() && (id2 == null || !repo2.projectFolder(id2).exists())

            val ok = paramsMatch && renderIdentical && isolated && deletedClean
            SelfTestCheck(
                "13. Project persistence",
                ok,
                "FreshRepoMatch=$paramsMatch, byteIdentical=$renderIdentical, dupIsolated=$isolated, cleanDelete=$deletedClean"
            )
        } catch (t: Throwable) {
            SelfTestCheck("13. Project persistence", false, "Error: ${t.message}")
        } finally {
            id1?.let { repo1.deleteProject(it) }
            id2?.let { repo1.deleteProject(it) }
        }
    }

    private suspend fun runVisionPipelineStatusTest(context: Context): SelfTestCheck {
        val portrait = SyntheticPhotoGenerator.generateTestPhoto(480, 640)
        return try {
            val modAvail = MlVisionPipeline.checkSubjectModuleAvailable(context)

            val faces = MlVisionPipeline.detectFaces(portrait)
            val t0 = SystemClock.elapsedRealtime()
            val seg = MlVisionPipeline.segmentSubject(context, portrait) { }
            val elapsed = SystemClock.elapsedRealtime() - t0
            val maskConf = if (seg.status == SubjectStatus.FOUND) seg.guidedConfidence else null
            val keptFaces = com.example.vision.FaceFilter.filterFaces(faces, maskConf, seg.width, seg.height).kept
            val modStr = when (modAvail) {
                true -> "Installed"
                false -> "Needs download"
                null -> "Check unavailable"
            }
            val segUsed = when {
                seg.status == SubjectStatus.UNAVAILABLE -> "Unavailable"
                seg.usedFallback -> "Selfie fallback"
                else -> "SubjectSegmentation"
            }
            val ok = elapsed <= 3000L && seg.status != SubjectStatus.UNAVAILABLE
            SelfTestCheck(
                "14. Vision pipeline status",
                ok,
                "Module=$modStr, used=$segUsed, status=${seg.status.name}, faces=${keptFaces.size}, time=${elapsed}ms (limit ≤3000ms)"
            )
        } catch (t: Throwable) {
            SelfTestCheck("14. Vision pipeline status", false, "Error: ${t.message}")
        } finally {
            portrait.recycle()
        }
    }

    private suspend fun runPureBlackBackgroundTest(): SelfTestCheck {
        val (src, mask) = SyntheticPhotoGenerator.generateDiscAndMask(240, 240, discRadiusPx = 65f)
        return try {
            val isoParams = EditParams(geometry = Geometry(aspectMode = AspectMode.ORIGINAL), look = BuiltInPresets.ISOLATE.look)
            val negParams = isoParams.copy(
                look = isoParams.look.copy(adjust = isoParams.look.adjust.copy(background = ToneAdjust(brightness = -90)))
            )
            val bgColor = SourceBlurEngine.computeBackgroundColorBitmap(src, mask)
            val gpuIso = OffscreenRenderQueue.render(RenderKind.SELF_TEST, "ST_BG_BLK", 240, 240, src, maskBitmap = mask, bgColorBitmap = bgColor, params = isoParams, ditherEnabled = true)
            val gpuNeg = OffscreenRenderQueue.render(RenderKind.SELF_TEST, "ST_BG_NEG", 240, 240, src, maskBitmap = mask, bgColorBitmap = bgColor, params = negParams, ditherEnabled = true)
            try {
                var maxBgCh = 0
                var maxNegCh = 0
                for (y in 0 until 240) for (x in 0 until 240) {
                    val m = (mask.getPixel(x, y) ushr 16) and 0xFF
                    if (m == 0) {
                        val p = gpuIso.getPixel(x, y)
                        val np = gpuNeg.getPixel(x, y)
                        maxBgCh = max(maxBgCh, max((p ushr 16) and 0xFF, max((p ushr 8) and 0xFF, p and 0xFF)))
                        maxNegCh = max(maxNegCh, max((np ushr 16) and 0xFF, max((np ushr 8) and 0xFF, np and 0xFF)))
                    }
                }
                if (maxNegCh == 0) {
                    return SelfTestCheck("BG 1. Pure black background [S]", false, "FAIL: test not sensitive (-90% neg control still 0)")
                }
                val ok = maxBgCh == 0
                SelfTestCheck("BG 1. Pure black background [S]", ok, "Isolate mask==0 maxRGB=$maxBgCh (limit = 0), neg(-90%) maxRGB=$maxNegCh")
            } finally {
                bgColor.recycle()
                gpuIso.recycle()
                gpuNeg.recycle()
            }
        } catch (t: Throwable) {
            SelfTestCheck("BG 1. Pure black background [S]", false, "Error: ${t.message}")
        } finally {
            src.recycle()
            mask.recycle()
        }
    }

    private suspend fun runFringeRemovalTest(): SelfTestCheck {
        val (src, mask) = SyntheticPhotoGenerator.generateBlendedEdgeDiscAndMask(240, 240, discRadiusPx = 64f, rampPx = 6f)
        return try {
            val cleanParams = EditParams(
                geometry = Geometry(aspectMode = AspectMode.ORIGINAL),
                look = BuiltInPresets.ISOLATE.look.copy(subject = BuiltInPresets.ISOLATE.look.subject.copy(edgeCleanup = 90))
            )
            val noCleanParams = cleanParams.copy(
                look = cleanParams.look.copy(subject = cleanParams.look.subject.copy(edgeCleanup = 0))
            )
            val bgColor = SourceBlurEngine.computeBackgroundColorBitmap(src, mask, radiusMaskPx = 10f)
            val gpuClean = OffscreenRenderQueue.render(RenderKind.SELF_TEST, "ST_FRINGE_OK", 240, 240, src, maskBitmap = mask, bgColorBitmap = bgColor, params = cleanParams, ditherEnabled = false)
            val gpuNeg = OffscreenRenderQueue.render(RenderKind.SELF_TEST, "ST_FRINGE_NEG", 240, 240, src, maskBitmap = mask, bgColorBitmap = bgColor, params = noCleanParams, ditherEnabled = false)
            try {
                var maxCleanCast = 0
                var maxNegCast = 0
                for (y in 0 until 240) for (x in 0 until 240) {
                    val m = ((mask.getPixel(x, y) ushr 16) and 0xFF) / 255f
                    if (m in 0.25f..0.75f) {
                        val c1 = gpuClean.getPixel(x, y)
                        val cast1 = ((c1 ushr 8) and 0xFF) - max((c1 ushr 16) and 0xFF, c1 and 0xFF)
                        val c2 = gpuNeg.getPixel(x, y)
                        val cast2 = ((c2 ushr 8) and 0xFF) - max((c2 ushr 16) and 0xFF, c2 and 0xFF)
                        maxCleanCast = max(maxCleanCast, cast1)
                        maxNegCast = max(maxNegCast, cast2)
                    }
                }
                if (maxNegCast <= 30) {
                    return SelfTestCheck("BG 2. Fringe removal [S]", false, "FAIL: test not sensitive (cleanup=0 cast=$maxNegCast <= 30)")
                }
                val ok = maxCleanCast <= 8
                SelfTestCheck("BG 2. Fringe removal [S]", ok, "Ramp green cast=$maxCleanCast/255 (≤8), neg(cleanup=0)=$maxNegCast (>30)")
            } finally {
                bgColor.recycle()
                gpuClean.recycle()
                gpuNeg.recycle()
            }
        } catch (t: Throwable) {
            SelfTestCheck("BG 2. Fringe removal [S]", false, "Error: ${t.message}")
        } finally {
            src.recycle()
            mask.recycle()
        }
    }

    private suspend fun runEdgeShiftTest(): SelfTestCheck {
        return try {
            val size = 256
            val r0 = 64f
            val conf = FloatArray(size * size) { idx ->
                val x = (idx % size) + 0.5f - size * 0.5f
                val y = (idx / size) + 0.5f - size * 0.5f
                if (hypot(x, y) <= r0) 1f else 0f
            }
            val eroded = MaskRefiner.buildThresholdedMaskBitmap(conf, size, size, edgeSoftness = 0, edgeShift = -50)
            val neutral = MaskRefiner.buildThresholdedMaskBitmap(conf, size, size, edgeSoftness = 0, edgeShift = 0)
            val dilated = MaskRefiner.buildThresholdedMaskBitmap(conf, size, size, edgeSoftness = 0, edgeShift = 50)
            try {
                val cNeg = eroded.coverageFraction
                val cZero = neutral.coverageFraction
                val cPos = dilated.coverageFraction
                val mono = cNeg < cZero && cZero < cPos

                val scale = size / 1024f
                val shiftPx = 0.5f * 12f * scale
                val expPosRatio = ((r0 + shiftPx) * (r0 + shiftPx)) / (r0 * r0)
                val expNegRatio = ((r0 - shiftPx) * (r0 - shiftPx)) / (r0 * r0)
                val actPosRatio = cPos / cZero.coerceAtLeast(1e-5f)
                val actNegRatio = cNeg / cZero.coerceAtLeast(1e-5f)
                val areaMatch = abs(actPosRatio - expPosRatio) <= 0.15f && abs(actNegRatio - expNegRatio) <= 0.15f
                SelfTestCheck(
                    "BG 3. Edge shift",
                    mono && areaMatch,
                    String.format(
                        Locale.US,
                        "Coverage: -50=%.1f%%, 0=%.1f%%, +50=%.1f%%; ratios (%.3f/%.3f vs exp %.3f/%.3f)",
                        cNeg * 100f, cZero * 100f, cPos * 100f, actNegRatio, actPosRatio, expNegRatio, expPosRatio
                    )
                )
            } finally {
                eroded.maskBitmap.recycle()
                neutral.maskBitmap.recycle()
                dilated.maskBitmap.recycle()
            }
        } catch (t: Throwable) {
            SelfTestCheck("BG 3. Edge shift", false, "Error: ${t.message}")
        }
    }

    private suspend fun runBackgroundPreviewEqualsExportTest(host: PreviewCaptureHost?): SelfTestCheck {
        if (host == null) {
            return SelfTestCheck("BG 4. Preview equals export (Isolate +20°)", false, "FAIL: PreviewCaptureHost unavailable")
        }
        val (src, mask) = SyntheticPhotoGenerator.generateBlendedEdgeDiscAndMask(320, 420, discRadiusPx = 76f, rampPx = 6f)
        return try {
            val testSize = SizeInt(270, 600)
            val geom = GeometryMath.constrain(Geometry(straighten = 20f), src.width, src.height, testSize.width, testSize.height)
            val params = EditParams(geometry = geom, look = BuiltInPresets.ISOLATE.look)
            val bgColor = SourceBlurEngine.computeBackgroundColorBitmap(src, mask)
            val previewBmp = host.renderAndCapturePreview(
                textures = PreviewTextures(src, null, mask, bgColor),
                params = params,
                sourceW = src.width,
                sourceH = src.height,
                screenSize = testSize,
                ditherEnabled = false
            )
            val exportBmp = OffscreenRenderQueue.render(
                kind = RenderKind.EXPORT,
                requestKey = "ST_BG_PE",
                outW = testSize.width,
                outH = testSize.height,
                sourceBitmap = src,
                maskBitmap = mask,
                bgColorBitmap = bgColor,
                params = params,
                ditherEnabled = false
            )
            try {
                val (mean, maxD) = compareBitmaps(previewBmp, exportBmp)
                val ok = mean <= 2.0 && maxD <= 12
                SelfTestCheck(
                    "BG 4. Preview equals export (Isolate +20°)",
                    ok,
                    String.format(Locale.US, "Mean=%.2f (≤2.0), max=%d (≤12)", mean, maxD)
                )
            } finally {
                bgColor.recycle()
                previewBmp.recycle()
                exportBmp.recycle()
            }
        } catch (t: Throwable) {
            SelfTestCheck("BG 4. Preview equals export (Isolate +20°)", false, "Error: ${t.message}")
        } finally {
            src.recycle()
            mask.recycle()
        }
    }

    private suspend fun runTargetIsolationSelfTest(): SelfTestCheck {
        val (src, mask) = SyntheticPhotoGenerator.generateDiscAndMask(
            width = 240,
            height = 240,
            discRadiusPx = 64f,
            fgColor = Color.rgb(180, 120, 90),
            bgColor = Color.rgb(80, 130, 175)
        )
        return try {
            val srcBuf = SyntheticPhotoGenerator.toArgbBuffer(src)
            val maskBuf = SyntheticPhotoGenerator.toArgbBuffer(mask)
            val g = Geometry(aspectMode = AspectMode.ORIGINAL)
            val neutralParams = EditParams(geometry = g, look = Look.NEUTRAL)
            val subjOnlyParams = EditParams(
                geometry = g,
                look = Look.NEUTRAL.copy(
                    vignette = VignetteParams(enabled = false),
                    adjust = AdjustParams(
                        subject = ToneAdjust(brightness = 45, contrast = 35, shadows = 20, highlights = -20, saturation = 50, warmth = 60)
                    )
                )
            )
            val bgOnlyParams = EditParams(
                geometry = g,
                look = Look.NEUTRAL.copy(
                    vignette = VignetteParams(enabled = false),
                    adjust = AdjustParams(
                        background = ToneAdjust(brightness = -50, contrast = 40, shadows = -30, highlights = -20, saturation = -50, warmth = -40)
                    )
                )
            )
            val all3Params = EditParams(
                geometry = g,
                look = Look.NEUTRAL.copy(
                    vignette = VignetteParams(enabled = false),
                    adjust = AdjustParams(
                        image = ToneAdjust(brightness = 15, contrast = 20, saturation = 10),
                        subject = subjOnlyParams.look.adjust.subject,
                        background = bgOnlyParams.look.adjust.background
                    ),
                    subject = SubjectParams(edgeCleanup = 0)
                )
            )

            val gpuNeutral = OffscreenRenderQueue.render(RenderKind.SELF_TEST, "ST_ISO_N", 240, 240, src, maskBitmap = mask, params = neutralParams, ditherEnabled = false)
            val gpuSubj = OffscreenRenderQueue.render(RenderKind.SELF_TEST, "ST_ISO_S", 240, 240, src, maskBitmap = mask, params = subjOnlyParams, ditherEnabled = false)
            val gpuBg = OffscreenRenderQueue.render(RenderKind.SELF_TEST, "ST_ISO_B", 240, 240, src, maskBitmap = mask, params = bgOnlyParams, ditherEnabled = false)
            val gpuAll3 = OffscreenRenderQueue.render(RenderKind.SELF_TEST, "ST_ISO_3", 240, 240, src, maskBitmap = mask, params = all3Params, ditherEnabled = false)
            val gpuNoMask = OffscreenRenderQueue.render(RenderKind.SELF_TEST, "ST_ISO_NM", 240, 240, src, maskBitmap = null, params = all3Params, ditherEnabled = false)
            val gpuImgOnly = OffscreenRenderQueue.render(
                RenderKind.SELF_TEST, "ST_ISO_IO", 240, 240, src, maskBitmap = null,
                params = EditParams(geometry = g, look = Look.NEUTRAL.copy(vignette = VignetteParams(enabled = false), adjust = AdjustParams(image = all3Params.look.adjust.image))),
                ditherEnabled = false
            )
            val cpuAll3 = ReferenceRenderer.render(240, 240, srcBuf, srcBuf, maskBuf, all3Params, applyDither = false)
            try {
                var maxSubjBgUntouched = 0
                var maxSubjFgDelta = 0
                var maxBgFgUntouched = 0
                var maxBgBgDelta = 0
                var maxGpuCpuAll3 = 0
                var maxNoMaskDiff = 0
                for (y in 0 until 240) for (x in 0 until 240) {
                    val m = (mask.getPixel(x, y) ushr 16) and 0xFF
                    val pn = gpuNeutral.getPixel(x, y)
                    val ps = gpuSubj.getPixel(x, y)
                    val pb = gpuBg.getPixel(x, y)
                    val p3 = gpuAll3.getPixel(x, y)
                    val c3 = cpuAll3.pixels[y * 240 + x]
                    val pnm = gpuNoMask.getPixel(x, y)
                    val pio = gpuImgOnly.getPixel(x, y)
                    fun maxChD(a: Int, b: Int): Int = max(
                        abs(((a ushr 16) and 0xFF) - ((b ushr 16) and 0xFF)),
                        max(abs(((a ushr 8) and 0xFF) - ((b ushr 8) and 0xFF)), abs((a and 0xFF) - (b and 0xFF)))
                    )
                    if (m == 0) {
                        maxSubjBgUntouched = max(maxSubjBgUntouched, maxChD(pn, ps))
                        maxBgBgDelta = max(maxBgBgDelta, maxChD(pn, pb))
                    } else if (m == 255) {
                        maxSubjFgDelta = max(maxSubjFgDelta, maxChD(pn, ps))
                        maxBgFgUntouched = max(maxBgFgUntouched, maxChD(pn, pb))
                    }
                    maxGpuCpuAll3 = max(maxGpuCpuAll3, maxChD(p3, c3))
                    maxNoMaskDiff = max(maxNoMaskDiff, maxChD(pnm, pio))
                }
                if (maxSubjFgDelta <= 15 || maxBgBgDelta <= 15) {
                    return SelfTestCheck(
                        "15. Target isolation (Subj / BG) [S]",
                        false,
                        "FAIL: test not sensitive (subjFgDelta=$maxSubjFgDelta, bgBgDelta=$maxBgBgDelta)"
                    )
                }
                val ok = maxSubjBgUntouched <= 1 && maxBgFgUntouched <= 1 && maxGpuCpuAll3 <= 3 && maxNoMaskDiff <= 1
                SelfTestCheck(
                    "15. Target isolation (Subj / BG) [S]",
                    ok,
                    "Subj-only m=0 diff=$maxSubjBgUntouched (≤1), BG-only m=1 diff=$maxBgFgUntouched (≤1), 3-target GPUvsCPU=$maxGpuCpuAll3 (≤3), noMaskDiff=$maxNoMaskDiff (≤1)"
                )
            } finally {
                gpuNeutral.recycle(); gpuSubj.recycle(); gpuBg.recycle()
                gpuAll3.recycle(); gpuNoMask.recycle(); gpuImgOnly.recycle()
            }
        } catch (t: Throwable) {
            SelfTestCheck("15. Target isolation (Subj / BG) [S]", false, "Error: ${t.message}")
        } finally {
            src.recycle()
            mask.recycle()
        }
    }

    private suspend fun runTargetNeutralIdentitySelfTest(): SelfTestCheck {
        val (src, mask) = SyntheticPhotoGenerator.generateDiscAndMask(200, 200, discRadiusPx = 55f)
        return try {
            val params = EditParams(geometry = Geometry(aspectMode = AspectMode.ORIGINAL), look = Look.NEUTRAL)
            val gpuNoMask = OffscreenRenderQueue.render(RenderKind.SELF_TEST, "ST_NEUT_NM", 200, 200, src, params = params, ditherEnabled = false)
            val gpuMasked = OffscreenRenderQueue.render(RenderKind.SELF_TEST, "ST_NEUT_M", 200, 200, src, maskBitmap = mask, params = params, ditherEnabled = false)
            val srcBuf = SyntheticPhotoGenerator.toArgbBuffer(src)
            val maskBuf = SyntheticPhotoGenerator.toArgbBuffer(mask)
            val cpuMasked = ReferenceRenderer.render(200, 200, srcBuf, srcBuf, maskBuf, params, applyDither = false)
            try {
                val maxGpuNoMask = compareBitmaps(src, gpuNoMask).second
                val maxGpuMasked = compareBitmaps(src, gpuMasked).second
                var maxCpuDiff = 0
                for (y in 0 until 200) for (x in 0 until 200) {
                    val a = src.getPixel(x, y)
                    val b = cpuMasked.pixels[y * 200 + x]
                    maxCpuDiff = max(maxCpuDiff, max(abs(((a ushr 16) and 0xFF) - ((b ushr 16) and 0xFF)), max(abs(((a ushr 8) and 0xFF) - ((b ushr 8) and 0xFF)), abs((a and 0xFF) - (b and 0xFF)))))
                }
                val ok = maxGpuNoMask == 0 && maxGpuMasked == 0 && maxCpuDiff == 0
                SelfTestCheck(
                    "16. All targets neutral identity",
                    ok,
                    "GPU noMask=$maxGpuNoMask, GPU masked=$maxGpuMasked, CPU masked=$maxCpuDiff (limit =0)"
                )
            } finally {
                gpuNoMask.recycle(); gpuMasked.recycle()
            }
        } catch (t: Throwable) {
            SelfTestCheck("16. All targets neutral identity", false, "Error: ${t.message}")
        } finally {
            src.recycle(); mask.recycle()
        }
    }

    private suspend fun runBrightnessCurveSelfTest(): SelfTestCheck {
        val flat = SyntheticPhotoGenerator.generateFlatGrey(64, 64, lumaByte = 128)
        return try {
            val g = Geometry(aspectMode = AspectMode.ORIGINAL)
            val vigOff = VignetteParams(enabled = false)
            // CPU exact check: monotonic across -100..100 & matches old pow formula for |b|<=0.6
            var prevLuma = -1f
            var monoOk = true
            var midFormulaMaxErr = 0.0
            for (v in -100..100) {
                val out = ToneMath.applyTone(RgbFloat(0.5f, 0.3f, 0.7f), ToneAdjust(brightness = v))
                val curLuma = ToneMath.luma(out.r, out.g, out.b)
                if (curLuma < prevLuma - 1e-6f) monoOk = false
                prevLuma = curLuma
                if (abs(v) <= 60 && v != 0) {
                    val b = v / 100.0
                    val exp = Math.pow(2.0, -0.8 * b)
                    val oldR = Math.pow(0.5, exp)
                    midFormulaMaxErr = max(midFormulaMaxErr, abs(out.r - oldR))
                }
            }
            // GPU checks for -100 -> 0,0,0 and +100 -> 255,255,255 + |b|<=0.6 on Image, Subject, Background
            val (discSrc, discMask) = SyntheticPhotoGenerator.generateDiscAndMask(64, 64, discRadiusPx = 20f, fgColor = Color.rgb(128, 128, 128), bgColor = Color.rgb(128, 128, 128))
            val gpuImgMin = OffscreenRenderQueue.render(RenderKind.SELF_TEST, "ST_BR_IM", 64, 64, flat, params = EditParams(geometry = g, look = Look.NEUTRAL.copy(vignette = vigOff, adjust = AdjustParams(image = ToneAdjust(brightness = -100)))), ditherEnabled = false)
            val gpuImgMax = OffscreenRenderQueue.render(RenderKind.SELF_TEST, "ST_BR_IX", 64, 64, flat, params = EditParams(geometry = g, look = Look.NEUTRAL.copy(vignette = vigOff, adjust = AdjustParams(image = ToneAdjust(brightness = 100)))), ditherEnabled = false)
            val gpuSubjMin = OffscreenRenderQueue.render(RenderKind.SELF_TEST, "ST_BR_SM", 64, 64, discSrc, maskBitmap = discMask, params = EditParams(geometry = g, look = Look.NEUTRAL.copy(vignette = vigOff, adjust = AdjustParams(subject = ToneAdjust(brightness = -100)))), ditherEnabled = false)
            val gpuBgMax = OffscreenRenderQueue.render(RenderKind.SELF_TEST, "ST_BR_BX", 64, 64, discSrc, maskBitmap = discMask, params = EditParams(geometry = g, look = Look.NEUTRAL.copy(vignette = vigOff, adjust = AdjustParams(background = ToneAdjust(brightness = 100)))), ditherEnabled = false)
            val gpuMid50 = OffscreenRenderQueue.render(RenderKind.SELF_TEST, "ST_BR_50", 64, 64, flat, params = EditParams(geometry = g, look = Look.NEUTRAL.copy(vignette = vigOff, adjust = AdjustParams(image = ToneAdjust(brightness = 50)))), ditherEnabled = false)
            try {
                val pImgMin = gpuImgMin.getPixel(32, 32) and 0xFFFFFF
                val pImgMax = gpuImgMax.getPixel(32, 32) and 0xFFFFFF
                val pSubjMin = gpuSubjMin.getPixel(32, 32) and 0xFFFFFF
                val pBgMax = gpuBgMax.getPixel(4, 4) and 0xFFFFFF
                val expectedMid50 = (Math.pow(128.0 / 255.0, Math.pow(2.0, -0.4)) * 255.0).roundToInt()
                val actualMid50 = (gpuMid50.getPixel(32, 32) ushr 8) and 0xFF
                val midGpuErr = abs(actualMid50 - expectedMid50)
                val ok = monoOk && midFormulaMaxErr < 1e-5 &&
                    pImgMin == 0x000000 && pImgMax == 0xFFFFFF &&
                    pSubjMin == 0x000000 && pBgMax == 0xFFFFFF &&
                    midGpuErr <= 1
                SelfTestCheck(
                    "17. Brightness curve (-100..+100)",
                    ok,
                    "mono=$monoOk, -100=0(${pImgMin == 0}/${pSubjMin == 0}), +100=255(${pImgMax == 0xFFFFFF}/${pBgMax == 0xFFFFFF}), |b|<=0.6 gpuErr=$midGpuErr (≤1)"
                )
            } finally {
                discSrc.recycle(); discMask.recycle()
                gpuImgMin.recycle(); gpuImgMax.recycle(); gpuSubjMin.recycle(); gpuBgMax.recycle(); gpuMid50.recycle()
            }
        } catch (t: Throwable) {
            SelfTestCheck("17. Brightness curve (-100..+100)", false, "Error: ${t.message}")
        } finally {
            flat.recycle()
        }
    }

    private suspend fun runMigratedProjectRenderSelfTest(): SelfTestCheck {
        val (src, mask) = SyntheticPhotoGenerator.generateDiscAndMask(180, 180, discRadiusPx = 50f)
        return try {
            val legacyJson = """
                {
                  "schemaVersion": 1,
                  "geometry": { "aspectMode": "ORIGINAL" },
                  "look": {
                    "vignette": { "enabled": true, "strength": 80, "size": 50, "feather": 50 },
                    "adjust": { "brightness": 40, "shadows": -35, "saturation": 20 },
                    "subject": {
                      "protectVignette": true,
                      "protectBlur": true,
                      "protection": 75,
                      "subjectBrightness": 30,
                      "bgBrightness": -1.0,
                      "edgeSoftness": 25,
                      "edgeCleanup": 80
                    }
                  }
                }
            """.trimIndent()
            val migratedParams = AppJson.decodeFromString(EditParams.serializer(), legacyJson)
            val srcBuf = SyntheticPhotoGenerator.toArgbBuffer(src)
            val maskBuf = SyntheticPhotoGenerator.toArgbBuffer(mask)

            val gpuBmp = OffscreenRenderQueue.render(RenderKind.SELF_TEST, "ST_MIG_GPU", 180, 180, src, maskBitmap = mask, params = migratedParams, ditherEnabled = false)
            val cpuBmp = ReferenceRenderer.render(180, 180, srcBuf, srcBuf, maskBuf, migratedParams, applyDither = false)
            try {
                // Pre-migration baseline at m=1 (subject) and m=0 (background):
                // Image tone (brightness=40, shadows=-35, saturation=20), subjectBrightness=30 -> pow(2, -0.24), bg=-100 -> 0, vig protection=75%
                var maxErr = 0
                for (y in 0 until 180) for (x in 0 until 180) {
                    val gp = gpuBmp.getPixel(x, y)
                    val cp = cpuBmp.pixels[y * 180 + x]
                    maxErr = max(maxErr, max(abs(((gp ushr 16) and 0xFF) - ((cp ushr 16) and 0xFF)), max(abs(((gp ushr 8) and 0xFF) - ((cp ushr 8) and 0xFF)), abs((gp and 0xFF) - (cp and 0xFF)))))
                }
                val bgCorner = gpuBmp.getPixel(4, 4) and 0xFFFFFF
                val ok = maxErr <= 2 && bgCorner == 0x000000
                SelfTestCheck(
                    "18. Migrated project render parity",
                    ok,
                    "GPU vs migrated CPU max diff=$maxErr/255 (≤2), legacy bg=-1.0 corner=$bgCorner"
                )
            } finally {
                gpuBmp.recycle()
            }
        } catch (t: Throwable) {
            SelfTestCheck("18. Migrated project render parity", false, "Error: ${t.message}")
        } finally {
            src.recycle(); mask.recycle()
        }
    }

    private fun compareBitmaps(a: Bitmap, b: Bitmap): Pair<Double, Int> {
        val w = min(a.width, b.width)
        val h = min(a.height, b.height)
        val n = w * h
        val pa = IntArray(n)
        val pb = IntArray(n)
        a.getPixels(pa, 0, w, 0, 0, w, h)
        b.getPixels(pb, 0, w, 0, 0, w, h)
        var sum = 0L
        var maxD = 0
        for (i in 0 until n) {
            val dr = abs(((pa[i] ushr 16) and 0xFF) - ((pb[i] ushr 16) and 0xFF))
            val dg = abs(((pa[i] ushr 8) and 0xFF) - ((pb[i] ushr 8) and 0xFF))
            val db = abs((pa[i] and 0xFF) - (pb[i] and 0xFF))
            sum += dr + dg + db
            maxD = max(maxD, max(dr, max(dg, db)))
        }
        return (sum.toDouble() / (n * 3.0).coerceAtLeast(1.0)) to maxD
    }

    private fun edgeContrastMean(bmp: Bitmap): Double {
        val w = bmp.width
        val h = bmp.height
        val p = IntArray(w * h)
        bmp.getPixels(p, 0, w, 0, 0, w, h)
        var sum = 0L
        var count = 0L
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w - 1) {
                sum += abs((p[row + x] and 0xFF) - (p[row + x + 1] and 0xFF))
                count++
            }
        }
        return sum.toDouble() / count.coerceAtLeast(1L)
    }
}
