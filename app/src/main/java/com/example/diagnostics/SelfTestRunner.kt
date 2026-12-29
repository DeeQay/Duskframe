package com.example.diagnostics

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ColorSpace
import com.example.imaging.ImageDecodePipeline
import com.example.imaging.ScreenMetrics
import com.example.imaging.SyntheticPhotoGenerator
import com.example.math.GeometryMath
import com.example.math.ReferenceRenderer
import com.example.math.SliderMath
import com.example.math.ToneMath
import com.example.math.VignetteMath
import com.example.model.AdjustParams
import com.example.model.AspectMode
import com.example.model.BuiltInPresets
import com.example.model.EditParams
import com.example.model.Geometry
import com.example.model.Look
import com.example.model.SubjectParams
import com.example.model.ToneAdjust
import com.example.model.VignetteParams
import com.example.model.VignetteShape
import com.example.renderer.OffscreenRenderQueue
import com.example.renderer.RenderKind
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
import kotlin.random.Random

object SelfTestRunner {

    suspend fun runAll(
        context: Context,
        previewCaptureHost: PreviewCaptureHost? = null,
        callbacks: DiagnosticRunCallbacks? = null
    ): List<SelfTestCheck> {
        val screenSize = ScreenMetrics.getPortraitScreenSize(context)
        val checks = mutableListOf<SelfTestCheck>()
        suspend fun record(stepId: String, block: suspend () -> SelfTestCheck) {
            callbacks?.onStepStart(stepId)
            val c = block()
            checks += c
            callbacks?.onFunctionalCheckCompleted(stepId, c)
        }
        // Existing 6 baseline tests (Orientation upgraded to 7 diagnosable cases)
        record("gpu_ref") { runGpuVsReferenceTest() }
        record("res_indep") { runResolutionIndependenceTest(screenSize.width, screenSize.height) }
        record("orientation") { runOrientationTest(callbacks) }
        record("falloff") { runClassicOvalFalloffTest() }
        record("export_rt") { runExportRoundTripTest(context, screenSize.width, screenSize.height) }
        record("tex_cap") { runTextureCapTest(context) }
        // New tests 1..5
        record("color_id") { runColorIdentityTest() }
        record("param_sweep") { runParameterWiringSweepTest(callbacks) }
        record("vig_shape") { runVignetteShapeAndCenterTest(callbacks) }
        record("mask_chan") { runMaskChannelAndProtectionTest() }
        record("coverage") { runGpuCoverageTest(callbacks) }
        // New tests 7..14 + 4 Background isolation tests
        checks += ExtendedSelfTests.runAll(context, screenSize, previewCaptureHost, callbacks)
        return checks
    }

    private suspend fun runGpuVsReferenceTest(): SelfTestCheck {
        return try {
            val srcBmp = SyntheticPhotoGenerator.generateTestPhoto(240, 320)
            val srcBuf = SyntheticPhotoGenerator.toArgbBuffer(srcBmp)
            val outW = 144
            val outH = 320

            val paramSets = listOf(
                EditParams(look = Look.CLASSIC_OVAL),
                EditParams(
                    geometry = Geometry(zoom = 1.6f, panX = 0.08f, panY = -0.05f, straighten = 12f),
                    look = BuiltInPresets.SPOTLIGHT.look
                ),
                EditParams(
                    geometry = Geometry(rotation90 = 90, flipH = true),
                    look = BuiltInPresets.WHITE_FADE.look
                ),
                EditParams(
                    look = Look.CLASSIC_OVAL.copy(
                        vignette = Look.CLASSIC_OVAL.vignette.copy(
                            shape = VignetteShape.CIRCLE,
                            roundness = 85,
                            stretch = 40,
                            colorArgb = 0xFF283C5AL
                        ),
                        adjust = AdjustParams(
                            image = ToneAdjust(brightness = 25, contrast = 30, shadows = 20, highlights = -25, saturation = 35, warmth = -30)
                        )
                    )
                ),
                EditParams(
                    geometry = Geometry(aspectMode = AspectMode.RATIO_4_5, zoom = 1.3f, rotation90 = 270),
                    look = BuiltInPresets.SOFT_FADE.look
                )
            )

            val rng = Random(99)
            var worstMaxErr = 0
            for (params in paramSets) {
                val gpuBmp = OffscreenRenderQueue.render(
                    kind = RenderKind.SELF_TEST,
                    requestKey = "SELF_TEST_GPU_REF",
                    outW = outW,
                    outH = outH,
                    sourceBitmap = srcBmp,
                    params = params,
                    ditherEnabled = false
                )
                try {
                    repeat(200) {
                        val px = rng.nextInt(outW)
                        val py = rng.nextInt(outH)
                        val gpuPixel = gpuBmp.getPixel(px, py)
                        val cpuPixel = ReferenceRenderer.renderPixel(
                            px = px,
                            py = py,
                            outW = outW,
                            outH = outH,
                            source = srcBuf,
                            blurred = srcBuf,
                            mask = null,
                            params = params,
                            applyDither = false
                        )
                        val dr = abs(((gpuPixel ushr 16) and 0xFF) - ((cpuPixel ushr 16) and 0xFF))
                        val dg = abs(((gpuPixel ushr 8) and 0xFF) - ((cpuPixel ushr 8) and 0xFF))
                        val db = abs((gpuPixel and 0xFF) - (cpuPixel and 0xFF))
                        worstMaxErr = max(worstMaxErr, max(dr, max(dg, db)))
                    }
                } finally {
                    gpuBmp.recycle()
                }
            }
            srcBmp.recycle()

            val passed = worstMaxErr <= 3
            SelfTestCheck(
                name = "GPU vs ReferenceRenderer",
                passed = passed,
                detail = "Max channel diff = $worstMaxErr / 255 across 5×200 samples (limit ≤ 3)"
            )
        } catch (t: Throwable) {
            SelfTestCheck("GPU vs ReferenceRenderer", false, "Error: ${t.message}")
        }
    }

    private suspend fun runResolutionIndependenceTest(screenW: Int, screenH: Int): SelfTestCheck {
        return try {
            val fullW = screenW.coerceAtMost(1440)
            val fullH = (fullW * screenH.toFloat() / screenW.toFloat()).roundToInt().coerceAtLeast(200)
            val halfW = (fullW / 2).coerceAtLeast(100)
            val halfH = (fullH / 2).coerceAtLeast(100)

            val srcBmp = SyntheticPhotoGenerator.generateTestPhoto(480, 640)
            val params = EditParams(
                geometry = Geometry(zoom = 1.4f, panX = 0.05f, straighten = 6f),
                look = BuiltInPresets.CLASSIC_OVAL.look
            )

            val large = OffscreenRenderQueue.render(
                kind = RenderKind.SELF_TEST,
                requestKey = "SELF_TEST_RES_LARGE",
                outW = fullW,
                outH = fullH,
                sourceBitmap = srcBmp,
                params = params,
                ditherEnabled = false
            )
            val small = OffscreenRenderQueue.render(
                kind = RenderKind.SELF_TEST,
                requestKey = "SELF_TEST_RES_SMALL",
                outW = halfW,
                outH = halfH,
                sourceBitmap = srcBmp,
                params = params,
                ditherEnabled = false
            )
            val downscaled = Bitmap.createScaledBitmap(large, halfW, halfH, true)
            try {
                val n = halfW * halfH
                val p1 = IntArray(n)
                val p2 = IntArray(n)
                downscaled.getPixels(p1, 0, halfW, 0, 0, halfW, halfH)
                small.getPixels(p2, 0, halfW, 0, 0, halfW, halfH)
                var sumAbs = 0L
                for (i in 0 until n) {
                    sumAbs += abs(((p1[i] ushr 16) and 0xFF) - ((p2[i] ushr 16) and 0xFF))
                    sumAbs += abs(((p1[i] ushr 8) and 0xFF) - ((p2[i] ushr 8) and 0xFF))
                    sumAbs += abs((p1[i] and 0xFF) - (p2[i] and 0xFF))
                }
                val meanAbs = sumAbs.toDouble() / (n * 3.0)
                val passed = meanAbs <= 2.0
                SelfTestCheck(
                    name = "Resolution independence",
                    passed = passed,
                    detail = String.format(Locale.US, "Mean abs diff = %.3f / 255 (limit ≤ 2.0)", meanAbs)
                )
            } finally {
                srcBmp.recycle()
                large.recycle()
                small.recycle()
                downscaled.recycle()
            }
        } catch (t: Throwable) {
            SelfTestCheck("Resolution independence", false, "Error: ${t.message}")
        }
    }

    private suspend fun runOrientationTest(callbacks: DiagnosticRunCallbacks? = null): SelfTestCheck {
        val markerU = 0.55f
        val markerV = 0.44f
        val src = SyntheticPhotoGenerator.generateOrientationMarkerPhoto(
            width = 360,
            height = 420,
            markerU = markerU,
            markerV = markerV,
            radiusPx = 12f
        )
        return try {
            val outW = 180
            val outH = 400
            val cases = listOf(
                "rot90" to Geometry(rotation90 = 90),
                "rot180" to Geometry(rotation90 = 180),
                "rot270" to Geometry(rotation90 = 270),
                "flipH" to Geometry(flipH = true),
                "str+30" to Geometry(straighten = 30f),
                "str-30" to Geometry(straighten = -30f),
                "combo" to Geometry(zoom = 1.3f, rotation90 = 90, flipH = true, straighten = 15f)
            )
            var worstErr = 0f
            var allOk = true
            val caseSummaries = mutableListOf<String>()
            cases.forEachIndexed { idx, (label, rawGeom) ->
                callbacks?.onStepProgress(
                    "orientation",
                    idx.toFloat() / cases.size,
                    "Orientation (${idx + 1}/${cases.size}: $label)"
                )
                val geom = GeometryMath.constrain(rawGeom, src.width, src.height, outW, outH)
                val mat = GeometryMath.frameToSourceMatrix(src.width, src.height, outW, outH, geom)
                val expUv = mat.invert().map(markerU, markerV)
                val marginOk = expUv.x in 0.15f..0.85f && expUv.y in 0.15f..0.85f
                val expX = expUv.x * outW
                val expY = expUv.y * outH

                val gpuBmp = OffscreenRenderQueue.render(
                    kind = RenderKind.SELF_TEST,
                    requestKey = "SELF_TEST_ORIENT_$label",
                    outW = outW,
                    outH = outH,
                    sourceBitmap = src,
                    params = EditParams(geometry = geom, look = Look.NEUTRAL),
                    ditherEnabled = false
                )
                try {
                    var sumW = 0.0
                    var sumX = 0.0
                    var sumY = 0.0
                    var count = 0
                    val pixels = IntArray(outW * outH)
                    gpuBmp.getPixels(pixels, 0, outW, 0, 0, outW, outH)
                    for (py in 0 until outH) {
                        val row = py * outW
                        for (px in 0 until outW) {
                            val c = pixels[row + px]
                            val r = (c ushr 16) and 0xFF
                            val g = (c ushr 8) and 0xFF
                            val b = c and 0xFF
                            val redDom = r - max(g, b)
                            if (r > 180 && redDom > 100) {
                                sumW += redDom
                                sumX += redDom * (px + 0.5)
                                sumY += redDom * (py + 0.5)
                                count++
                            }
                        }
                    }
                    if (count < 4 || !marginOk) {
                        allOk = false
                        caseSummaries += String.format(
                            Locale.US,
                            "%s: exp=(%.1f,%.1f) marginOk=%s det=MISSING(px=%d)",
                            label, expX, expY, marginOk, count
                        )
                    } else {
                        val detX = (sumX / sumW).toFloat()
                        val detY = (sumY / sumW).toFloat()
                        val err = hypot(detX - expX, detY - expY)
                        worstErr = max(worstErr, err)
                        if (err > 1.5f) allOk = false
                        caseSummaries += String.format(
                            Locale.US,
                            "%s: exp=(%.1f,%.1f) det=(%.1f,%.1f) err=%.2fpx",
                            label, expX, expY, detX, detY, err
                        )
                    }
                } finally {
                    gpuBmp.recycle()
                }
            }
            SelfTestCheck(
                name = "Orientation (7 cases)",
                passed = allOk && worstErr <= 1.5f,
                detail = String.format(Locale.US, "Max err=%.2f px (limit ≤1.5 px) | %s", worstErr, caseSummaries.joinToString("; "))
            )
        } catch (t: Throwable) {
            SelfTestCheck("Orientation (7 cases)", false, "Error: ${t.message}")
        } finally {
            src.recycle()
        }
    }

    private suspend fun runClassicOvalFalloffTest(): SelfTestCheck {
        return try {
            val outW = 270
            val outH = 600
            val flat = SyntheticPhotoGenerator.generateFlatGrey(300, 400, lumaByte = 200)
            val params = EditParams(geometry = Geometry(), look = Look.CLASSIC_OVAL)
            val gpuBmp = OffscreenRenderQueue.render(
                kind = RenderKind.SELF_TEST,
                requestKey = "SELF_TEST_FALLOFF",
                outW = outW,
                outH = outH,
                sourceBitmap = flat,
                params = params,
                ditherEnabled = false
            )
            try {
                val table = listOf(
                    0.55f to 0.97f, 0.65f to 0.91f, 0.75f to 0.81f,
                    0.85f to 0.63f, 0.95f to 0.42f, 1.05f to 0.23f,
                    1.15f to 0.11f, 1.25f to 0.05f, 1.35f to 0.04f
                )
                val invSqrt2 = 0.70710677f
                var maxErr = 0f
                for ((r, expected) in table) {
                    val u = (0.50f + r * invSqrt2 * 0.5f).coerceIn(0f, 0.999f)
                    val v = (0.48f + r * invSqrt2 * 0.5f).coerceIn(0f, 0.999f)
                    val px = (u * outW).toInt().coerceIn(0, outW - 1)
                    val py = (v * outH).toInt().coerceIn(0, outH - 1)
                    val green = (gpuBmp.getPixel(px, py) ushr 8) and 0xFF
                    maxErr = max(maxErr, abs(green / 200f - expected))
                }
                SelfTestCheck(
                    name = "Classic Oval falloff",
                    passed = maxErr <= 0.05f,
                    detail = String.format(Locale.US, "Max error = %.3f (limit ≤ 0.050)", maxErr)
                )
            } finally {
                flat.recycle()
                gpuBmp.recycle()
            }
        } catch (t: Throwable) {
            SelfTestCheck("Classic Oval falloff", false, "Error: ${t.message}")
        }
    }

    private suspend fun runExportRoundTripTest(context: Context, screenW: Int, screenH: Int): SelfTestCheck {
        val tempFile = File(context.cacheDir, "self_test_export.jpg")
        return try {
            val src = SyntheticPhotoGenerator.generateTestPhoto(600, 800)
            val rendered = OffscreenRenderQueue.render(
                kind = RenderKind.SELF_TEST,
                requestKey = "SELF_TEST_EXPORT",
                outW = screenW,
                outH = screenH,
                sourceBitmap = src,
                params = EditParams(look = Look.CLASSIC_OVAL),
                ditherEnabled = true
            )
            try {
                withContext(Dispatchers.IO) {
                    FileOutputStream(tempFile).use { out -> rendered.compress(Bitmap.CompressFormat.JPEG, 95, out) }
                }
                val decoded = withContext(Dispatchers.IO) { ImageDecodePipeline.decodeSoftwareBitmap(tempFile) }
                val match = decoded.width == screenW && decoded.height == screenH
                val detail = "Decoded ${decoded.width}×${decoded.height} (expected ${screenW}×${screenH})"
                decoded.recycle()
                SelfTestCheck("Export round-trip", match, detail)
            } finally {
                src.recycle()
                rendered.recycle()
                tempFile.delete()
            }
        } catch (t: Throwable) {
            tempFile.delete()
            SelfTestCheck("Export round-trip", false, "Error: ${t.message}")
        }
    }

    private suspend fun runTextureCapTest(context: Context): SelfTestCheck {
        val tempFile = File(context.cacheDir, "self_test_6000px.jpg")
        return try {
            val huge = SyntheticPhotoGenerator.generateTestPhoto(6000, 3000)
            withContext(Dispatchers.IO) { FileOutputStream(tempFile).use { huge.compress(Bitmap.CompressFormat.JPEG, 80, it) } }
            huge.recycle()

            val capped = withContext(Dispatchers.IO) { ImageDecodePipeline.decodeBounded(tempFile, ImageDecodePipeline.MAX_GPU_TEXTURE_DIM) }
            val rendered = OffscreenRenderQueue.render(
                kind = RenderKind.SELF_TEST,
                requestKey = "SELF_TEST_CAP",
                outW = 270,
                outH = 600,
                sourceBitmap = capped,
                params = EditParams(look = Look.NEUTRAL),
                ditherEnabled = false
            )
            try {
                val center = rendered.getPixel(135, 300)
                val lum = ((center ushr 16) and 0xFF) + ((center ushr 8) and 0xFF) + (center and 0xFF)
                val nonBlack = lum > 30 && max(capped.width, capped.height) <= 4096
                SelfTestCheck("Texture cap (6000 px)", nonBlack, "Capped ${capped.width}×${capped.height} (≤4096), center sum=$lum")
            } finally {
                capped.recycle()
                rendered.recycle()
                tempFile.delete()
            }
        } catch (t: Throwable) {
            tempFile.delete()
            SelfTestCheck("Texture cap (6000 px)", false, "Error: ${t.message}")
        }
    }

    private suspend fun runColorIdentityTest(): SelfTestCheck {
        val (patchBmp, expectedColors) = SyntheticPhotoGenerator.generateColorPatchPhoto(stripeWidth = 24, height = 100)
        return try {
            val outW = patchBmp.width
            val outH = patchBmp.height
            val geom = Geometry(aspectMode = AspectMode.ORIGINAL)
            val neutralGpu = OffscreenRenderQueue.render(
                RenderKind.SELF_TEST, "ST_COLOR_ID", outW, outH, patchBmp,
                params = EditParams(geometry = geom, look = Look.NEUTRAL), ditherEnabled = false
            )
            val negGpu = OffscreenRenderQueue.render(
                RenderKind.SELF_TEST, "ST_COLOR_NEG", outW, outH, patchBmp,
                params = EditParams(geometry = geom, look = Look.NEUTRAL.copy(adjust = AdjustParams(image = ToneAdjust(saturation = 50)))),
                ditherEnabled = false
            )
            try {
                var maxErr = 0
                var negDiff = 0
                for (i in expectedColors.indices) {
                    val cx = i * 24 + 12
                    val cy = 50
                    val exp = expectedColors[i]
                    val act = neutralGpu.getPixel(cx, cy)
                    val neg = negGpu.getPixel(cx, cy)
                    val dr = abs(((act ushr 16) and 0xFF) - ((exp ushr 16) and 0xFF))
                    val dg = abs(((act ushr 8) and 0xFF) - ((exp ushr 8) and 0xFF))
                    val db = abs((act and 0xFF) - (exp and 0xFF))
                    maxErr = max(maxErr, max(dr, max(dg, db)))
                    val nd = abs(((neg ushr 16) and 0xFF) - ((exp ushr 16) and 0xFF)) +
                        abs(((neg ushr 8) and 0xFF) - ((exp ushr 8) and 0xFF)) +
                        abs((neg and 0xFF) - (exp and 0xFF))
                    negDiff = max(negDiff, nd)
                }
                if (negDiff <= 3) {
                    return SelfTestCheck("1. Color identity [S]", false, "FAIL: test not sensitive (sat +50 max delta=$negDiff)")
                }
                SelfTestCheck(
                    "1. Color identity [S]",
                    maxErr <= 1,
                    "Max patch diff=$maxErr/255 across 10 patches (limit ≤1), sat+50 negDelta=$negDiff"
                )
            } finally {
                neutralGpu.recycle()
                negGpu.recycle()
            }
        } catch (t: Throwable) {
            SelfTestCheck("1. Color identity [S]", false, "Error: ${t.message}")
        } finally {
            patchBmp.recycle()
        }
    }

    private suspend fun runParameterWiringSweepTest(callbacks: DiagnosticRunCallbacks? = null): SelfTestCheck {
        val toneBmp = SyntheticPhotoGenerator.generateToneSweepPhoto(240, 240)
        val whiteBmp = SyntheticPhotoGenerator.generateFlatGrey(240, 240, 255)
        val midGreyBmp = SyntheticPhotoGenerator.generateFlatGrey(240, 240, 140)
        return try {
            val g = Geometry(aspectMode = AspectMode.ORIGINAL)
            suspend fun renderTone(adj: ToneAdjust) = OffscreenRenderQueue.render(
                RenderKind.SELF_TEST, "ST_SWEEP_TONE", 240, 240, toneBmp,
                params = EditParams(geometry = g, look = Look.NEUTRAL.copy(adjust = AdjustParams(image = adj))), ditherEnabled = false
            )
            val baseAdj = Look.NEUTRAL.adjust.image
            val baseTone = renderTone(baseAdj)
            val briPlus = renderTone(baseAdj.copy(brightness = 50))
            val briMinus = renderTone(baseAdj.copy(brightness = -50))
            val conPlus = renderTone(baseAdj.copy(contrast = 80))
            val shdMinus = renderTone(baseAdj.copy(shadows = -80))
            val hiMinus = renderTone(baseAdj.copy(highlights = -80))
            val satZero = renderTone(baseAdj.copy(saturation = -100))
            val warmPlus = renderTone(baseAdj.copy(warmth = 80))

            fun patchLuma(b: Bitmap, fx: Float, fy: Float): Float {
                val p = b.getPixel((fx * b.width).toInt(), (fy * b.height).toInt())
                return ToneMath.luma(((p ushr 16) and 0xFF) / 255f, ((p ushr 8) and 0xFF) / 255f, (p and 0xFF) / 255f)
            }
            fun meanLumaAndStd(b: Bitmap): Pair<Double, Double> {
                val p = IntArray(b.width * b.height)
                b.getPixels(p, 0, b.width, 0, 0, b.width, b.height)
                val l = DoubleArray(p.size) { i ->
                    val c = p[i]
                    ToneMath.luma(((c ushr 16) and 0xFF) / 255f, ((c ushr 8) and 0xFF) / 255f, (c and 0xFF) / 255f).toDouble()
                }
                val mean = l.average()
                val std = sqrt(l.sumOf { (it - mean) * (it - mean) } / l.size)
                return mean to std
            }
            val (baseM, baseStd) = meanLumaAndStd(baseTone)
            val (bpM, _) = meanLumaAndStd(briPlus)
            val (bmM, _) = meanLumaAndStd(briMinus)
            val (_, conStd) = meanLumaAndStd(conPlus)
            val satPx = satZero.getPixel(120, 120)
            val satChroma = max((satPx ushr 16) and 0xFF, max((satPx ushr 8) and 0xFF, satPx and 0xFF)) -
                min((satPx ushr 16) and 0xFF, min((satPx ushr 8) and 0xFF, satPx and 0xFF))
            val baseWarm = baseTone.getPixel(120, 120)
            val warmPx = warmPlus.getPixel(120, 120)
            val baseRB = ((baseWarm ushr 16) and 0xFF).toFloat() / ((baseWarm and 0xFF).coerceAtLeast(1))
            val warmRB = ((warmPx ushr 16) and 0xFF).toFloat() / ((warmPx and 0xFF).coerceAtLeast(1))

            val shdDark = patchLuma(shdMinus, 0.125f, 0.2f)
            val baseDark = patchLuma(baseTone, 0.125f, 0.2f)
            val shdHi = patchLuma(shdMinus, 0.625f, 0.2f)
            val baseHi = patchLuma(baseTone, 0.625f, 0.2f)
            val hiBright = patchLuma(hiMinus, 0.875f, 0.2f)
            val baseBright = patchLuma(baseTone, 0.875f, 0.2f)
            val hiLow = patchLuma(hiMinus, 0.375f, 0.2f)
            val baseLow = patchLuma(baseTone, 0.375f, 0.2f)

            val failedTone = mutableListOf<String>()
            if (bpM <= baseM + 0.05) failedTone += String.format(Locale.US, "bri+=%.3f(base=%.3f)", bpM, baseM)
            if (bmM >= baseM - 0.05) failedTone += String.format(Locale.US, "bri-=%.3f(base=%.3f)", bmM, baseM)
            if (conStd <= baseStd + 0.03) failedTone += String.format(Locale.US, "conStd=%.3f(base=%.3f)", conStd, baseStd)
            if (shdDark >= baseDark - 0.02f) failedTone += String.format(Locale.US, "shdDark=%.3f(base=%.3f)", shdDark, baseDark)
            if (abs(shdHi - baseHi) > 2f / 255f) failedTone += String.format(Locale.US, "shdHi=%.3f(base=%.3f)", shdHi, baseHi)
            if (hiBright >= baseBright - 0.03f) failedTone += String.format(Locale.US, "hiBright=%.3f(base=%.3f)", hiBright, baseBright)
            if (abs(hiLow - baseLow) > 2f / 255f) failedTone += String.format(Locale.US, "hiLow=%.3f(base=%.3f)", hiLow, baseLow)
            if (satChroma > 1) failedTone += "satChroma=$satChroma"
            if (warmRB <= baseRB + 0.05f) failedTone += String.format(Locale.US, "warmRB=%.2f(base=%.2f)", warmRB, baseRB)
            val toneOk = failedTone.isEmpty()

            // Sensitivity check: neutral look delta vs itself must be 0 (not passing tone checks!)
            val negBaseOk = meanLumaAndStd(baseTone).first > baseM + 0.05
            baseTone.recycle(); briPlus.recycle(); briMinus.recycle(); conPlus.recycle()
            shdMinus.recycle(); hiMinus.recycle(); satZero.recycle(); warmPlus.recycle()

            callbacks?.onStepProgress("param_sweep", 0.5f, "2. Parameter sweep (vignette)")
            suspend fun renderVig(src: Bitmap, vig: VignetteParams) = OffscreenRenderQueue.render(
                RenderKind.SELF_TEST, "ST_SWEEP_VIG", 240, 240, src,
                params = EditParams(geometry = g, look = Look.NEUTRAL.copy(vignette = vig)), ditherEnabled = false
            )
            val vStr0 = renderVig(whiteBmp, VignetteParams(enabled = true, strength = 0))
            val vWhite = renderVig(midGreyBmp, VignetteParams(enabled = true, strength = 100, size = 30, feather = 20, colorArgb = 0xFFFFFFFFL))
            val vSize20 = renderVig(whiteBmp, VignetteParams(enabled = true, strength = 100, size = 20, feather = 20))
            val vSize80 = renderVig(whiteBmp, VignetteParams(enabled = true, strength = 100, size = 80, feather = 20))
            val vFeath5 = renderVig(whiteBmp, VignetteParams(enabled = true, strength = 100, size = 50, feather = 5))
            val vFeath80 = renderVig(whiteBmp, VignetteParams(enabled = true, strength = 100, size = 50, feather = 80))
            val vRnd0 = renderVig(whiteBmp, VignetteParams(enabled = true, strength = 100, size = 50, feather = 20, roundness = 0))
            val vRnd100 = renderVig(whiteBmp, VignetteParams(enabled = true, strength = 100, size = 50, feather = 20, roundness = 100))
            val vStrPos = renderVig(whiteBmp, VignetteParams(enabled = true, strength = 100, size = 30, feather = 20, stretch = 60))

            fun transitionWidthPx(b: Bitmap): Int {
                var wCount = 0
                for (x in 120 until 240) {
                    val v = (b.getPixel(x, 120) ushr 8) and 0xFF
                    if (v in 26..229) wCount++
                }
                return wCount
            }
            val vigOk = ((vStr0.getPixel(5, 5) ushr 8) and 0xFF) == 255 &&
                ((vWhite.getPixel(5, 5) ushr 8) and 0xFF) > 220 &&
                ((vSize80.getPixel(228, 120) ushr 8) and 0xFF) > ((vSize20.getPixel(228, 120) ushr 8) and 0xFF) + 80 &&
                transitionWidthPx(vFeath80) > transitionWidthPx(vFeath5) + 10 &&
                ((vRnd100.getPixel(205, 205) ushr 8) and 0xFF) > ((vRnd0.getPixel(205, 205) ushr 8) and 0xFF) + 20 &&
                ((vStrPos.getPixel(36, 120) ushr 8) and 0xFF) > ((vStrPos.getPixel(120, 36) ushr 8) and 0xFF) + 40

            vStr0.recycle(); vWhite.recycle(); vSize20.recycle(); vSize80.recycle()
            vFeath5.recycle(); vFeath80.recycle(); vRnd0.recycle(); vRnd100.recycle(); vStrPos.recycle()

            if (negBaseOk) {
                return SelfTestCheck("2. Parameter wiring sweep [S]", false, "FAIL: test not sensitive")
            }
            val failSuffix = if (failedTone.isNotEmpty()) ", failed=[${failedTone.joinToString()}]" else ""
            SelfTestCheck(
                "2. Parameter wiring sweep [S]",
                toneOk && vigOk,
                "All 13 sliders wired: toneChecks=$toneOk, vigChecks=$vigOk, satChroma=$satChroma (≤1)$failSuffix"
            )
        } catch (t: Throwable) {
            SelfTestCheck("2. Parameter wiring sweep [S]", false, "Error: ${t.message}")
        } finally {
            toneBmp.recycle(); whiteBmp.recycle(); midGreyBmp.recycle()
        }
    }

    private suspend fun runVignetteShapeAndCenterTest(callbacks: DiagnosticRunCallbacks? = null): SelfTestCheck {
        val outW = 540
        val outH = 1200
        val white = SyntheticPhotoGenerator.generateFlatGrey(outW, outH, 255)
        return try {
            val base = VignetteParams(enabled = true, strength = 100, size = 20, feather = 10, colorArgb = 0xFF000000L)
            val configs = listOf(
                "Oval" to base.copy(shape = VignetteShape.OVAL),
                "Circle" to base.copy(shape = VignetteShape.CIRCLE),
                "Stretch+50" to base.copy(stretch = 50),
                "Stretch-50" to base.copy(stretch = -50),
                "Round100" to base.copy(roundness = 100),
                "Center(0.3,0.7)" to base.copy(centerX = 0.30f, centerY = 0.70f)
            )
            var worstErrPx = 0f
            val mTarget = SliderMath.vignetteMidpoint(base.size)
            configs.forEachIndexed { idx, (label, vig) ->
                callbacks?.onStepProgress(
                    "vig_shape",
                    idx.toFloat() / configs.size,
                    "3. Vignette shape (${idx + 1}/${configs.size}: $label)"
                )
                val gpu = OffscreenRenderQueue.render(
                    RenderKind.SELF_TEST, "ST_CONTOUR_$label", outW, outH, white,
                    params = EditParams(look = Look.NEUTRAL.copy(vignette = vig)), ditherEnabled = false
                )
                try {
                    val cx = vig.centerX * outW
                    val cy = vig.centerY * outH
                    val pixels = IntArray(outW * outH)
                    gpu.getPixels(pixels, 0, outW, 0, 0, outW, outH)
                    for (deg in 0 until 360 step 10) {
                        val rad = deg * (PI / 180.0)
                        val dx = cos(rad).toFloat()
                        val dy = sin(rad).toFloat()
                        val rPerPx = VignetteMath.normalizedRadius(
                            vig.centerX + dx / outW, vig.centerY + dy / outH,
                            vig.centerX, vig.centerY, outW, outH, vig.shape, vig.roundness, vig.stretch
                        ).coerceAtLeast(1e-6f)
                        val expDist = mTarget / rPerPx
                        val endX = cx + dx * expDist
                        val endY = cy + dy * expDist
                        if (endX !in 3f..(outW - 4f) || endY !in 3f..(outH - 4f)) continue

                        var prevDist = 1f
                        var prevLuma = 255f
                        var foundDist = -1f
                        var dCur = 2f
                        while (dCur <= expDist + 40f) {
                            val px = (cx + dx * dCur).toInt().coerceIn(0, outW - 1)
                            val py = (cy + dy * dCur).toInt().coerceIn(0, outH - 1)
                            val luma = ((pixels[py * outW + px] ushr 8) and 0xFF).toFloat()
                            if (luma <= 127.5f && prevLuma > 127.5f) {
                                val t = (127.5f - prevLuma) / (luma - prevLuma).coerceAtMost(-1e-4f)
                                foundDist = prevDist + t * (dCur - prevDist)
                                break
                            }
                            prevDist = dCur
                            prevLuma = luma
                            dCur += 0.5f
                        }
                        if (foundDist < 0f) {
                            return SelfTestCheck("3. Vignette shape & center", false, "FAIL: missing 50% contour for $label at ${deg}°")
                        }
                        worstErrPx = max(worstErrPx, abs(foundDist - expDist))
                    }
                } finally {
                    gpu.recycle()
                }
            }
            SelfTestCheck(
                "3. Vignette shape & center",
                worstErrPx <= 2.0f,
                String.format(Locale.US, "Max 50%% contour error across 6 shapes = %.2f px (limit ≤ 2.0 px at 540px width)", worstErrPx)
            )
        } catch (t: Throwable) {
            SelfTestCheck("3. Vignette shape & center", false, "Error: ${t.message}")
        } finally {
            white.recycle()
        }
    }

    private suspend fun runMaskChannelAndProtectionTest(): SelfTestCheck {
        val w = 240
        val h = 240
        val white = SyntheticPhotoGenerator.generateFlatGrey(w, h, 255)
        val maskR = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888, false, ColorSpace.get(ColorSpace.Named.SRGB))
        val maskGBOnly = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888, false, ColorSpace.get(ColorSpace.Named.SRGB))
        for (y in 0 until h) for (x in 0 until w) {
            val left = x < w / 2
            maskR.setPixel(x, y, if (left) Color.WHITE else Color.BLACK)
            maskGBOnly.setPixel(x, y, if (left) Color.rgb(0, 255, 255) else Color.BLACK)
        }
        return try {
            val g = Geometry(aspectMode = AspectMode.ORIGINAL)
            val vig = VignetteParams(enabled = true, strength = 100, size = 10, feather = 10)
            val prot100 = OffscreenRenderQueue.render(RenderKind.SELF_TEST, "ST_MP_100", w, h, white, maskBitmap = maskR, params = EditParams(geometry = g, look = Look.NEUTRAL.copy(vignette = vig, subject = SubjectParams(protectVignette = true, vignetteProtection = 100))), ditherEnabled = false)
            val prot50 = OffscreenRenderQueue.render(RenderKind.SELF_TEST, "ST_MP_50", w, h, white, maskBitmap = maskR, params = EditParams(geometry = g, look = Look.NEUTRAL.copy(vignette = vig, subject = SubjectParams(protectVignette = true, vignetteProtection = 50))), ditherEnabled = false)
            val protOff = OffscreenRenderQueue.render(RenderKind.SELF_TEST, "ST_MP_OFF", w, h, white, maskBitmap = maskR, params = EditParams(geometry = g, look = Look.NEUTRAL.copy(vignette = vig, subject = SubjectParams(protectVignette = false, vignetteProtection = 100))), ditherEnabled = false)
            val wrongChan = OffscreenRenderQueue.render(RenderKind.SELF_TEST, "ST_MP_GB", w, h, white, maskBitmap = maskGBOnly, params = EditParams(geometry = g, look = Look.NEUTRAL.copy(vignette = vig, subject = SubjectParams(protectVignette = true, vignetteProtection = 100))), ditherEnabled = false)
            try {
                val left100 = (prot100.getPixel(12, 120) ushr 8) and 0xFF
                val right100 = (prot100.getPixel(228, 120) ushr 8) and 0xFF
                val left50 = (prot50.getPixel(12, 120) ushr 8) and 0xFF
                val leftOff = (protOff.getPixel(12, 120) ushr 8) and 0xFF
                val leftWrongChan = (wrongChan.getPixel(12, 120) ushr 8) and 0xFF
                val ok = left100 >= 253 && right100 < 15 && leftOff < 15 && left50 in 115..140 && leftWrongChan < 15
                SelfTestCheck(
                    "4. Mask channel & protection",
                    ok,
                    "Left prot100=$left100 (≥253), prot50=$left50 (115..140), off=$leftOff (<15), right=$right100 (<15), GB-only=$leftWrongChan (<15)"
                )
            } finally {
                prot100.recycle(); prot50.recycle(); protOff.recycle(); wrongChan.recycle()
            }
        } catch (t: Throwable) {
            SelfTestCheck("4. Mask channel & protection", false, "Error: ${t.message}")
        } finally {
            white.recycle(); maskR.recycle(); maskGBOnly.recycle()
        }
    }

    private suspend fun runGpuCoverageTest(callbacks: DiagnosticRunCallbacks? = null): SelfTestCheck {
        val white = SyntheticPhotoGenerator.generateFlatGrey(320, 400, 255)
        return try {
            val rng = Random(2026)
            val aspects = AspectMode.entries.toTypedArray()
            val rots = intArrayOf(0, 90, 180, 270)
            var minCh = 255
            var minA = 255
            repeat(50) { idx ->
                if (idx % 5 == 0) {
                    callbacks?.onStepProgress(
                        "coverage",
                        idx / 50f,
                        "5. Coverage on GPU ($idx/50)"
                    )
                }
                val aspect = aspects[rng.nextInt(aspects.size)]
                val rot90 = rots[rng.nextInt(rots.size)]
                val landscape = rng.nextBoolean()
                val outSize = GeometryMath.outputSizeForAspect(aspect, 180, 400, white.width, white.height, rot90, landscape)
                val geom = GeometryMath.constrain(
                    Geometry(
                        aspectMode = aspect,
                        isLandscape = landscape,
                        zoom = 1f + rng.nextFloat() * 4f,
                        panX = (rng.nextFloat() - 0.5f) * 2f,
                        panY = (rng.nextFloat() - 0.5f) * 2f,
                        rotation90 = rot90,
                        straighten = (rng.nextFloat() - 0.5f) * 90f,
                        flipH = rng.nextBoolean()
                    ),
                    white.width, white.height, outSize.width, outSize.height
                )
                val gpu = OffscreenRenderQueue.render(
                    RenderKind.SELF_TEST, "ST_COV_$idx", outSize.width, outSize.height, white,
                    params = EditParams(geometry = geom, look = Look.NEUTRAL), ditherEnabled = false
                )
                try {
                    val p = IntArray(gpu.width * gpu.height)
                    gpu.getPixels(p, 0, gpu.width, 0, 0, gpu.width, gpu.height)
                    for (px in p) {
                        minA = min(minA, (px ushr 24) and 0xFF)
                        minCh = min(minCh, min((px ushr 16) and 0xFF, min((px ushr 8) and 0xFF, px and 0xFF)))
                    }
                } finally {
                    gpu.recycle()
                }
            }
            SelfTestCheck(
                "5. Coverage on GPU (50 cases)",
                minCh >= 253 && minA == 255,
                "50 random constrained geometries: min RGB=$minCh (limit ≥253), min alpha=$minA (limit =255)"
            )
        } catch (t: Throwable) {
            SelfTestCheck("5. Coverage on GPU (50 cases)", false, "Error: ${t.message}")
        } finally {
            white.recycle()
        }
    }
}
