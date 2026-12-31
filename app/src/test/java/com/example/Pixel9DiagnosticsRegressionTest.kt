package com.example

import android.graphics.Bitmap
import android.graphics.Rect
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.diagnostics.DiagnosticsModels
import com.example.diagnostics.PerformanceTestRunner
import com.example.diagnostics.PreviewCaptureHost
import com.example.diagnostics.SweepFrameRuntimeInfo
import com.example.diagnostics.SweepFrameSample
import com.example.diagnostics.SweepInstrumentationCounters
import com.example.diagnostics.SweepJobEvent
import com.example.diagnostics.SweepJobTracker
import com.example.diagnostics.SweepPerfStats
import com.example.diagnostics.SweepSlowMessage
import com.example.diagnostics.SweepWarmupTracker
import com.example.imaging.SyntheticPhotoGenerator
import com.example.math.ArgbBuffer
import com.example.math.ReferenceRenderer
import com.example.math.SizeInt
import com.example.math.ToneMath
import com.example.model.AdjustParams
import com.example.model.AspectMode
import com.example.model.BlurParams
import com.example.model.BuiltInPresets
import com.example.model.EditParams
import com.example.model.Geometry
import com.example.model.Look
import com.example.model.ToneAdjust
import com.example.model.VignetteParams
import com.example.renderer.SourceBlurEngine
import com.example.ui.PreviewTextures
import com.example.ui.screens.ActivePreviewProbe
import com.example.ui.screens.DiagnosticsCard
import com.example.ui.screens.LivePreviewProbeOverlay
import com.example.ui.screens.parseLooperTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Pixel9DiagnosticsRegressionTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `AndroidUiDispatcher_Main provides MonotonicFrameClock whereas Dispatchers_Main does not`() {
        assertNull(Dispatchers.Main[MonotonicFrameClock])
        assertNotNull(AndroidUiDispatcher.Main[MonotonicFrameClock])
    }

    @Test
    fun `LivePreviewProbeOverlay fills exact requested probe bounds without letterbox border padding`() {
        val src = SyntheticPhotoGenerator.generateFlatGrey(270, 600, 180)
        var reportedRect: Rect? = null
        try {
            val probe = ActivePreviewProbe(
                textures = PreviewTextures(src, null, null),
                params = EditParams(look = Look.NEUTRAL),
                sourceW = src.width,
                sourceH = src.height,
                screenSize = SizeInt(270, 600),
                ditherEnabled = false
            )
            composeRule.setContent {
                LivePreviewProbeOverlay(probe = probe) { rect ->
                    reportedRect = rect
                }
            }
            composeRule.waitForIdle()
            assertNotNull("Expected editor_preview_frame bounds to be reported", reportedRect)
            val rect = checkNotNull(reportedRect)
            assertTrue("Expected width ~270px (no 12dp padding shrink), got ${rect.width()}", abs(rect.width() - 270) <= 2)
            assertTrue("Expected height ~600px (no 4dp padding shrink), got ${rect.height()}", abs(rect.height() - 600) <= 2)
        } finally {
            src.recycle()
        }
    }

    @Test
    fun `Parameter wiring tone sweep requires Look_NEUTRAL_adjust (shadows=0) and passes all 9 tone checks`() {
        val toneBmp = SyntheticPhotoGenerator.generateToneSweepPhoto(240, 240)
        val toneBuf = SyntheticPhotoGenerator.toArgbBuffer(toneBmp)
        try {
            val g = Geometry(aspectMode = AspectMode.ORIGINAL)
            fun renderTone(adj: ToneAdjust): ArgbBuffer = ReferenceRenderer.render(
                outW = 240,
                outH = 240,
                source = toneBuf,
                blurred = toneBuf,
                mask = null,
                params = EditParams(geometry = g, look = Look.NEUTRAL.copy(adjust = AdjustParams(image = adj))),
                applyDither = false
            )
            fun patchLuma(b: ArgbBuffer, fx: Float, fy: Float): Float {
                val p = b.pixels[(fy * b.height).toInt() * b.width + (fx * b.width).toInt()]
                return ToneMath.luma(((p ushr 16) and 0xFF) / 255f, ((p ushr 8) and 0xFF) / 255f, (p and 0xFF) / 255f)
            }
            fun meanLumaAndStd(b: ArgbBuffer): Pair<Double, Double> {
                val l = DoubleArray(b.pixels.size) { i ->
                    val c = b.pixels[i]
                    ToneMath.luma(((c ushr 16) and 0xFF) / 255f, ((c ushr 8) and 0xFF) / 255f, (c and 0xFF) / 255f).toDouble()
                }
                val mean = l.average()
                val std = sqrt(l.sumOf { (it - mean) * (it - mean) } / l.size)
                return mean to std
            }

            // AdjustParams() is now neutral (shadows = 0), whereas Look.CLASSIC_OVAL.adjust has shadows = -58
            assertEquals(0, AdjustParams().image.shadows)
            assertEquals(Look.NEUTRAL.adjust, AdjustParams())
            val classicBase = renderTone(Look.CLASSIC_OVAL.adjust.image)
            val shdMinus = renderTone(Look.NEUTRAL.adjust.image.copy(shadows = -80))
            assertTrue(
                "Classic Oval baseline (shadows=-58) is already nearly as dark as shadows=-80",
                patchLuma(shdMinus, 0.125f, 0.2f) >= patchLuma(classicBase, 0.125f, 0.2f) - 0.02f
            )

            // Fixed behavior: Look.NEUTRAL.adjust has shadows=0, and all 9 checks pass
            val baseAdj = Look.NEUTRAL.adjust.image
            val baseTone = renderTone(baseAdj)
            val briPlus = renderTone(baseAdj.copy(brightness = 50))
            val briMinus = renderTone(baseAdj.copy(brightness = -50))
            val conPlus = renderTone(baseAdj.copy(contrast = 80))
            val hiMinus = renderTone(baseAdj.copy(highlights = -80))
            val satZero = renderTone(baseAdj.copy(saturation = -100))
            val warmPlus = renderTone(baseAdj.copy(warmth = 80))

            val (baseM, baseStd) = meanLumaAndStd(baseTone)
            val (bpM, _) = meanLumaAndStd(briPlus)
            val (bmM, _) = meanLumaAndStd(briMinus)
            val (_, conStd) = meanLumaAndStd(conPlus)
            val satPx = satZero.pixels[120 * 240 + 120]
            val satChroma = max((satPx ushr 16) and 0xFF, max((satPx ushr 8) and 0xFF, satPx and 0xFF)) -
                min((satPx ushr 16) and 0xFF, min((satPx ushr 8) and 0xFF, satPx and 0xFF))
            val baseWarm = baseTone.pixels[120 * 240 + 120]
            val warmPx = warmPlus.pixels[120 * 240 + 120]
            val baseRB = ((baseWarm ushr 16) and 0xFF).toFloat() / ((baseWarm and 0xFF).coerceAtLeast(1))
            val warmRB = ((warmPx ushr 16) and 0xFF).toFloat() / ((warmPx and 0xFF).coerceAtLeast(1))

            assertTrue(bpM > baseM + 0.05)
            assertTrue(bmM < baseM - 0.05)
            assertTrue(conStd > baseStd + 0.03)
            assertTrue(patchLuma(shdMinus, 0.125f, 0.2f) < patchLuma(baseTone, 0.125f, 0.2f) - 0.02f)
            assertTrue(abs(patchLuma(shdMinus, 0.625f, 0.2f) - patchLuma(baseTone, 0.625f, 0.2f)) <= 2f / 255f)
            assertTrue(patchLuma(hiMinus, 0.875f, 0.2f) < patchLuma(baseTone, 0.875f, 0.2f) - 0.03f)
            assertTrue(abs(patchLuma(hiMinus, 0.375f, 0.2f) - patchLuma(baseTone, 0.375f, 0.2f)) <= 2f / 255f)
            assertTrue(satChroma <= 1)
            assertTrue(warmRB > baseRB + 0.05f)
        } finally {
            toneBmp.recycle()
        }
    }

    @Test
    fun `Blur correctness negative control (size=0) blurs mid-ring (dx=28_44) while size=90 stays sharp`() = runBlocking {
        val checker = SyntheticPhotoGenerator.generateCheckerboard(320, 400, cellPx = 8)
        val outW = 160
        val outH = 200
        val rad = SourceBlurEngine.computeRadiusSourcePx(
            checker.width, checker.height, outW, outH,
            EditParams(look = Look.NEUTRAL.copy(blur = BlurParams(amount = 100)))
        )
        val blurredBmp = SourceBlurEngine.computeBlurredBitmap(checker, null, rad, false, 0)
        try {
            val checkerBuf = SyntheticPhotoGenerator.toArgbBuffer(checker)
            val blurredBuf = SyntheticPhotoGenerator.toArgbBuffer(blurredBmp)

            val sharpBuf = ReferenceRenderer.render(
                outW, outH, checkerBuf, checkerBuf, null,
                EditParams(geometry = Geometry(aspectMode = AspectMode.ORIGINAL), look = Look.NEUTRAL)
            )
            val unlinkedBuf = ReferenceRenderer.render(
                outW, outH, checkerBuf, blurredBuf, null,
                EditParams(
                    geometry = Geometry(aspectMode = AspectMode.ORIGINAL),
                    look = Look.NEUTRAL.copy(
                        vignette = VignetteParams(enabled = true, strength = 0, size = 10, feather = 5),
                        blur = BlurParams(amount = 100, linked = false, size = 90, feather = 5)
                    )
                )
            )
            val negBuf = ReferenceRenderer.render(
                outW, outH, checkerBuf, blurredBuf, null,
                EditParams(
                    geometry = Geometry(aspectMode = AspectMode.ORIGINAL),
                    look = Look.NEUTRAL.copy(
                        vignette = VignetteParams(enabled = true, strength = 0, size = 90, feather = 5),
                        blur = BlurParams(amount = 100, linked = false, size = 0, feather = 5)
                    )
                )
            )

            val cx = outW / 2
            val cy = outH / 2
            var ringUnlinkedDiffMax = 0
            var negRingDiffMax = 0
            for (dy in -6..6) for (dx in 28..44) {
                val idx = (cy + dy) * outW + (cx + dx)
                val s = sharpBuf.pixels[idx] and 0xFF
                val u = unlinkedBuf.pixels[idx] and 0xFF
                val neg = negBuf.pixels[idx] and 0xFF
                ringUnlinkedDiffMax = max(ringUnlinkedDiffMax, abs(s - u))
                negRingDiffMax = max(negRingDiffMax, abs(s - neg))
            }
            assertTrue("Unlinked size=90 mid-ring must stay sharp (got $ringUnlinkedDiffMax)", ringUnlinkedDiffMax <= 2)
            assertTrue("Negative control size=0 mid-ring must blur strongly (got $negRingDiffMax)", negRingDiffMax > 40)
        } finally {
            checker.recycle()
            blurredBmp.recycle()
        }
    }

    @Test
    fun `Fringe removal background estimation excludes ramp pixels so green cast is at most 8_255`() {
        val (src, mask) = SyntheticPhotoGenerator.generateBlendedEdgeDiscAndMask(240, 240, discRadiusPx = 64f, rampPx = 6f)
        val bgColor = SourceBlurEngine.computeBackgroundColorBitmapSync(src, mask, radiusMaskPx = 10f)
        try {
            val srcBuf = SyntheticPhotoGenerator.toArgbBuffer(src)
            val maskBuf = SyntheticPhotoGenerator.toArgbBuffer(mask)
            val bgBuf = SyntheticPhotoGenerator.toArgbBuffer(bgColor)

            val cleanParams = EditParams(
                geometry = Geometry(aspectMode = AspectMode.ORIGINAL),
                look = BuiltInPresets.ISOLATE.look.copy(subject = BuiltInPresets.ISOLATE.look.subject.copy(edgeCleanup = 90))
            )
            val noCleanParams = cleanParams.copy(
                look = cleanParams.look.copy(subject = cleanParams.look.subject.copy(edgeCleanup = 0))
            )
            val outClean = ReferenceRenderer.render(240, 240, srcBuf, srcBuf, maskBuf, cleanParams, bgEst = bgBuf)
            val outNeg = ReferenceRenderer.render(240, 240, srcBuf, srcBuf, maskBuf, noCleanParams, bgEst = bgBuf)

            var maxCleanCast = 0
            var maxNegCast = 0
            var maxBgEstError = 0
            for (i in maskBuf.pixels.indices) {
                val m = ((maskBuf.pixels[i] ushr 16) and 0xFF) / 255f
                if (m in 0.25f..0.75f) {
                    val b = bgBuf.pixels[i]
                    maxBgEstError = max(
                        maxBgEstError,
                        max(abs(((b ushr 16) and 0xFF) - 10), max(abs(((b ushr 8) and 0xFF) - 220), abs((b and 0xFF) - 20)))
                    )
                    val c1 = outClean.pixels[i]
                    val cast1 = ((c1 ushr 8) and 0xFF) - max((c1 ushr 16) and 0xFF, c1 and 0xFF)
                    val c2 = outNeg.pixels[i]
                    val cast2 = ((c2 ushr 8) and 0xFF) - max((c2 ushr 16) and 0xFF, c2 and 0xFF)
                    maxCleanCast = max(maxCleanCast, cast1)
                    maxNegCast = max(maxNegCast, cast2)
                }
            }
            assertTrue("Estimated bgColor inside ramp must be uncontaminated pure green (err=$maxBgEstError)", maxBgEstError <= 2)
            assertTrue("Negative control (cleanup=0) must retain strong green fringe (got $maxNegCast)", maxNegCast > 30)
            assertTrue("Cleaned ramp green cast must be <= 8/255 (got $maxCleanCast)", maxCleanCast <= 8)
        } finally {
            src.recycle()
            mask.recycle()
            bgColor.recycle()
        }
    }

    @Test
    fun `15a sweep instrumentation formats per-stage percentiles, top 5 worst frames, and recomposition counters without altering thresholds`() = runBlocking {
        val samples = (0 until 120).map { i ->
            val extra = if (i == 99) 3.5f else 0f
            SweepFrameSample(
                frameIndex = i,
                totalMs = 8.0f + (i % 10) * 0.5f + extra,
                intervalMs = if (i == 0) 0f else 8.33f,
                unknownDelayMs = 1.0f,
                inputMs = 0.2f,
                animationMs = 0.3f,
                layoutMeasureMs = 1.5f,
                drawMs = 2.0f + extra,
                syncMs = 0.8f,
                commandIssueMs = 1.1f,
                swapBuffersMs = 0.9f,
                gpuMs = 3.2f
            )
        }
        var capturedFrameCount = -1
        val host = object : PreviewCaptureHost {
            override suspend fun renderAndCapturePreview(
                textures: PreviewTextures,
                params: EditParams,
                sourceW: Int,
                sourceH: Int,
                screenSize: SizeInt,
                ditherEnabled: Boolean
            ): Bitmap = error("unused")

            override suspend fun measureFrameMetricsSweep(
                textures: PreviewTextures,
                baseParams: EditParams,
                sourceW: Int,
                sourceH: Int,
                screenSize: SizeInt,
                frameCount: Int,
                onProgress: (Float) -> Unit
            ): List<Float> = samples.map { it.totalMs }

            override suspend fun measureFrameMetricsSweepDetailed(
                textures: PreviewTextures,
                baseParams: EditParams,
                sourceW: Int,
                sourceH: Int,
                screenSize: SizeInt,
                frameCount: Int,
                onProgress: (Float) -> Unit
            ): SweepPerfStats {
                capturedFrameCount = frameCount
                return SweepPerfStats(
                    durationsMs = samples.map { it.totalMs },
                    samples = samples,
                    loopIntervalsMs = List(frameCount) { 8.33f },
                    displayRefreshHz = 120f,
                    editorScreenRecompositions = 0,
                    previewCanvasRecompositions = 120,
                    settingsScreenRecompositions = 120
                )
            }
        }

        val check = PerformanceTestRunner.runFrameSweepPerf(host, emulator = false)
        assertEquals(120, capturedFrameCount)
        assertTrue("15a should pass when p95 <= 16.7 and no >50ms frame (actual detail: ${check.detail})", check.passed)
        assertFalse("PASS detail must be a single line: ${check.detail}", '\n' in check.detail)
        assertTrue("Expected summary fields in PASS detail: ${check.detail}", "Frames=120" in check.detail && "refreshHz=120.0" in check.detail && ">50ms jank=0 (0)" in check.detail)

        val failSamples = samples.map { s ->
            if (s.frameIndex == 99) s.copy(totalMs = 55.0f, drawMs = 45.0f) else s
        }
        val failHost = object : PreviewCaptureHost {
            override suspend fun renderAndCapturePreview(
                textures: PreviewTextures, params: EditParams, sourceW: Int, sourceH: Int, screenSize: SizeInt, ditherEnabled: Boolean
            ): Bitmap = error("unused")
            override suspend fun measureFrameMetricsSweep(
                textures: PreviewTextures, baseParams: EditParams, sourceW: Int, sourceH: Int, screenSize: SizeInt, frameCount: Int, onProgress: (Float) -> Unit
            ): List<Float> = failSamples.map { it.totalMs }
            override suspend fun measureFrameMetricsSweepDetailed(
                textures: PreviewTextures, baseParams: EditParams, sourceW: Int, sourceH: Int, screenSize: SizeInt, frameCount: Int, onProgress: (Float) -> Unit
            ): SweepPerfStats = SweepPerfStats(
                durationsMs = failSamples.map { it.totalMs },
                samples = failSamples,
                loopIntervalsMs = List(frameCount) { 8.33f },
                displayRefreshHz = 120f,
                editorScreenRecompositions = 0,
                previewCanvasRecompositions = 120,
                settingsScreenRecompositions = 120
            )
        }
        val failCheck = PerformanceTestRunner.runFrameSweepPerf(failHost, emulator = false)
        assertFalse("15a should fail when >50ms jank > 0", failCheck.passed)
        for (stage in listOf(
            "loopInt:", "vsyncInt:", "total:", "unknownDelay:", "input:",
            "animation:", "layoutMeasure:", "draw:", "sync:", "commandIssue:", "swapBuffers:", "gpu:"
        )) {
            assertTrue("Missing stage '$stage' in 15a FAIL detail", stage in failCheck.detail)
        }
        assertTrue("Missing worst5 section in 15a FAIL detail", "worst5:" in failCheck.detail)
        assertTrue("Missing worst frame #99 in 15a FAIL detail", "#99 " in failCheck.detail)
        assertTrue("Missing refreshHz in 15a FAIL detail", "refreshHz=120.0" in failCheck.detail)
        assertTrue(
            "Missing recomposition counts in 15a FAIL detail",
            "recompose(EditorScreen=0, PreviewCanvas=120, SettingsScreen=120)" in failCheck.detail
        )

        // Verify SweepInstrumentationCounters counts PreviewCanvas recompositions when active
        val src = SyntheticPhotoGenerator.generateFlatGrey(120, 240, 128)
        try {
            SweepInstrumentationCounters.reset()
            SweepInstrumentationCounters.active = true
            val probe = androidx.compose.runtime.mutableStateOf(
                ActivePreviewProbe(
                    textures = PreviewTextures(src, null, null),
                    params = EditParams(look = Look.NEUTRAL),
                    sourceW = src.width,
                    sourceH = src.height,
                    screenSize = SizeInt(120, 240),
                    ditherEnabled = false,
                    generation = 0
                )
            )
            composeRule.setContent {
                LivePreviewProbeOverlay(probe = probe.value) {}
            }
            composeRule.waitForIdle()
            probe.value = probe.value.copy(
                params = probe.value.params.withLook(BuiltInPresets.CLASSIC_OVAL.look),
                generation = 1
            )
            composeRule.waitForIdle()
            assertTrue(
                "Expected PreviewCanvas recompositions >= 2, got ${SweepInstrumentationCounters.previewCanvasRecompositions.get()}",
                SweepInstrumentationCounters.previewCanvasRecompositions.get() >= 2
            )
            assertEquals(0, SweepInstrumentationCounters.editorScreenRecompositions.get())
        } finally {
            SweepInstrumentationCounters.active = false
            SweepInstrumentationCounters.reset()
            src.recycle()
        }
    }

    @Test
    fun `15a Round-2 instrumentation formats GC, alloc, preFrame0, slowMainMsgs, jobs and parses Looper targets`() {
        val sample = SweepFrameSample(
            frameIndex = 0,
            totalMs = 19.5f,
            intervalMs = 0f,
            unknownDelayMs = 15.0f,
            inputMs = 0.1f,
            animationMs = 1.2f,
            layoutMeasureMs = 0.8f,
            drawMs = 0.6f,
            syncMs = 0.3f,
            commandIssueMs = 0.9f,
            swapBuffersMs = 0.4f,
            gpuMs = 1.5f,
            intendedVsyncRelMs = 10.0f,
            cbRelMs = 31.0f,
            cbGcCount = 12L,
            cbBlockingGcCount = 3L
        )
        val stats = SweepPerfStats(
            durationsMs = listOf(19.5f) + List(119) { 10.0f },
            samples = listOf(sample) + (1 until 120).map { i ->
                sample.copy(
                    frameIndex = i,
                    totalMs = 10.0f,
                    intervalMs = 8.33f,
                    unknownDelayMs = 0.5f,
                    intendedVsyncRelMs = 30.0f + i * 8.33f
                )
            },
            loopIntervalsMs = List(120) { 8.33f },
            displayRefreshHz = 120f,
            editorScreenRecompositions = 0,
            previewCanvasRecompositions = 120,
            settingsScreenRecompositions = 0,
            diagnosticsCardRecompositions = 20,
            slowMessages = listOf(
                SweepSlowMessage(
                    frameIndex = 0,
                    relStartMs = 12.0f,
                    durationMs = 14.8f,
                    gcDelta = 1L,
                    blockingGcDelta = 1L,
                    target = "Choreographer\$FrameHandler->FrameDisplayEventReceiver#0"
                )
            ),
            preFrame0Messages = listOf(
                SweepSlowMessage(
                    frameIndex = -2,
                    relStartMs = 2.0f,
                    durationMs = 7.4f,
                    gcDelta = 0L,
                    blockingGcDelta = 0L,
                    target = "AndroidUiHandler#0"
                )
            ),
            jobEvents = listOf(
                SweepJobEvent(
                    name = "perf_15a.generateTestPhoto",
                    dispatcher = "Main",
                    startRelMs = 0.0f,
                    endRelMs = 18.0f
                ),
                SweepJobEvent(
                    name = "diagnostics.onProgress",
                    dispatcher = "Main",
                    startRelMs = 80.0f,
                    endRelMs = 80.5f
                )
            ),
            frameRuntimeInfo = listOf(
                SweepFrameRuntimeInfo(-2, 0.0f, 5.0f, 120, 42.5f, 0L, 0L),
                SweepFrameRuntimeInfo(0, 10.5f, 29.5f, 340, 128.0f, 1L, 1L)
            ) + (1 until 120).map { i ->
                SweepFrameRuntimeInfo(i, 30.0f + i * 8.33f, 38.0f + i * 8.33f, 45, 16.0f, 0L, 0L)
            },
            gcCountBefore = 11L,
            gcCountAfter = 13L,
            blockingGcCountBefore = 2L,
            blockingGcCountAfter = 3L,
            gcTimeMsBefore = 100L,
            gcTimeMsAfter = 118L,
            blockingGcTimeMsBefore = 20L,
            blockingGcTimeMsAfter = 31L,
            totalBytesAllocatedKb = 2048.5f,
            warmupDurationMs = 24.0f
        )

        val formatted = PerformanceTestRunner.formatSweepDetail(stats)
        assertTrue("Expected gc line in: $formatted", "gc(count=11->13 +2 time=18ms, blkCount=2->3 +1 time=11ms, totalAllocKB=2048.5)" in formatted)
        assertTrue("Expected alloc line in: $formatted", "alloc(cnt p50=45 p95=45 max=340, kb p50=16.0 p95=16.0 max=128.0)" in formatted)
        assertTrue("Expected diagCard counter in: $formatted", "diagCard=20, warmup=24.0ms" in formatted)
        assertTrue("Expected preFrame0 section in: $formatted", "preFrame0(vsync@10.0ms unk=15.0ms tot=19.5ms):" in formatted)
        assertTrue("Expected slowMainMsgs section in: $formatted", "slowMainMsgs(>4ms): 1 total" in formatted)
        assertTrue("Expected jobs section in: $formatted", "jobs: 2 events" in formatted)
        assertTrue("Expected job entry in: $formatted", "perf_15a.generateTestPhoto[Main]" in formatted)

        val parsed = parseLooperTarget(
            ">>>>> Dispatching to Handler (android.view.Choreographer\$FrameHandler) {12ab34} android.view.Choreographer\$FrameDisplayEventReceiver@98cd: 0"
        )
        assertEquals("Choreographer\$FrameHandler->Choreographer\$FrameDisplayEventReceiver#0", parsed)

        SweepJobTracker.startWindow(System.nanoTime())
        try {
            SweepJobTracker.track("test.job", "TestDisp") { }
            val snap = SweepJobTracker.stopAndSnapshot()
            assertEquals(1, snap.size)
            assertEquals("test.job", snap[0].name)
            assertEquals("TestDisp", snap[0].dispatcher)
        } finally {
            if (SweepJobTracker.active) SweepJobTracker.stopAndSnapshot()
        }
    }

    @Test
    fun `15a warmup stabilization stops after 10 consecutive frames within 1_5x refresh interval or caps at 60`() {
        val tracker120 = SweepWarmupTracker(displayRefreshHz = 120f)
        assertEquals(10, tracker120.requiredConsecutiveStable)
        assertEquals(60, tracker120.maxWarmupFrames)
        assertEquals(12.5f, tracker120.maxStableIntervalMs, 0.01f)

        // Baseline 0ms frame, 2 stable, 1 spike (resets streak), then 10 stable -> stabilizes at 14 frames
        tracker120.recordInterval(0f)
        tracker120.recordInterval(8.3f)
        tracker120.recordInterval(8.4f)
        assertEquals(2, tracker120.consecutiveStable)
        tracker120.recordInterval(16.6f) // > 12.5ms resets streak
        assertEquals(0, tracker120.consecutiveStable)
        repeat(9) {
            assertFalse(tracker120.recordInterval(12.4f))
            assertTrue(tracker120.shouldContinue())
        }
        assertTrue(tracker120.recordInterval(12.5f)) // exact 1.5x boundary counts as stable
        assertTrue(tracker120.isStable)
        assertFalse(tracker120.shouldContinue())
        assertEquals(14, tracker120.framesRun)

        // 60 Hz display uses ~25.0ms threshold and caps unstable runs at 60 frames
        val tracker60 = SweepWarmupTracker(displayRefreshHz = 60f)
        assertEquals(25.0f, tracker60.maxStableIntervalMs, 0.01f)
        while (tracker60.shouldContinue()) {
            tracker60.recordInterval(if (tracker60.framesRun % 5 == 0) 30.0f else 16.6f)
        }
        assertFalse(tracker60.isStable)
        assertEquals(60, tracker60.framesRun)
    }

    @Test
    fun `15a report includes warmup stability status, accessibility services, delegate main time, and non-failing note`() = runBlocking {
        val baseStats = SweepPerfStats(
            durationsMs = List(120) { 10.0f },
            displayRefreshHz = 120f,
            warmupDurationMs = 510.4f,
            warmupFrames = 60,
            warmupStable = false,
            accessibilityEnabled = true,
            touchExplorationEnabled = true,
            enabledAccessibilityServices = listOf("com.google.android.marvin.talkback", "com.example.helper"),
            a11yDelegateTotalMs = 42.75f,
            a11yDelegateCount = 9
        )
        val hostWithA11yPass = object : PreviewCaptureHost {
            override suspend fun renderAndCapturePreview(
                textures: PreviewTextures, params: EditParams, sourceW: Int, sourceH: Int, screenSize: SizeInt, ditherEnabled: Boolean
            ): Bitmap = error("unused")
            override suspend fun measureFrameMetricsSweep(
                textures: PreviewTextures, baseParams: EditParams, sourceW: Int, sourceH: Int, screenSize: SizeInt, frameCount: Int, onProgress: (Float) -> Unit
            ): List<Float> = baseStats.durationsMs
            override suspend fun measureFrameMetricsSweepDetailed(
                textures: PreviewTextures, baseParams: EditParams, sourceW: Int, sourceH: Int, screenSize: SizeInt, frameCount: Int, onProgress: (Float) -> Unit
            ): SweepPerfStats = baseStats
        }
        val passCheck = PerformanceTestRunner.runFrameSweepPerf(hostWithA11yPass, emulator = false)
        assertTrue("Pass/fail must stay PASS when p95 <= 16.7 and jank == 0 despite active a11y", passCheck.passed)
        assertFalse("PASS detail must stay single line: ${passCheck.detail}", '\n' in passCheck.detail)
        assertTrue("Expected warmup not stable marker on PASS line: ${passCheck.detail}", "warmup not stable" in passCheck.detail)
        assertFalse("PASS line must not include a11y summary: ${passCheck.detail}", "a11y(" in passCheck.detail)
        assertFalse("PASS line must not include a11y note: ${passCheck.detail}", "Accessibility service active" in passCheck.detail)

        val failDetailWithA11y = PerformanceTestRunner.formatSweepDetail(
            baseStats.copy(durationsMs = List(120) { 18.0f })
        )
        assertTrue("Expected warmup not stable marker in: $failDetailWithA11y", "warmup=510.4ms(60f, warmup not stable)" in failDetailWithA11y)
        assertTrue(
            "Expected a11y summary line in: $failDetailWithA11y",
            "a11y(enabled=true, touchExploration=true, services=[com.google.android.marvin.talkback,com.example.helper], delegateMainMs=42.75, delegateMsgs=9)" in failDetailWithA11y
        )
        assertTrue(
            "Expected non-failing a11y note in: $failDetailWithA11y",
            "Accessibility service active, 15a result may be inflated" in failDetailWithA11y
        )

        // When no accessibility service is enabled, note line must not appear; pass/fail stays enforced on p95 > 16.7
        val cleanFailStats = baseStats.copy(
            durationsMs = List(120) { 18.0f },
            warmupFrames = 14,
            warmupStable = true,
            accessibilityEnabled = false,
            touchExplorationEnabled = false,
            enabledAccessibilityServices = emptyList(),
            a11yDelegateTotalMs = 0f,
            a11yDelegateCount = 0
        )
        val cleanDetail = PerformanceTestRunner.formatSweepDetail(cleanFailStats)
        assertTrue("Expected stable warmup label in: $cleanDetail", "warmup=510.4ms(14f)" in cleanDetail)
        assertFalse("Unexpected warmup not stable marker in: $cleanDetail", "warmup not stable" in cleanDetail)
        assertTrue(
            "Expected empty a11y summary in: $cleanDetail",
            "a11y(enabled=false, touchExploration=false, services=[none], delegateMainMs=0.00, delegateMsgs=0)" in cleanDetail
        )
        assertFalse("Unexpected a11y note when no service is enabled", "Accessibility service active, 15a result may be inflated" in cleanDetail)
    }

    @Test
    fun `15a emits no progress between warmup start and sweep end, updates preview every frame, and flags diagCard nonzero`() {
        val src = SyntheticPhotoGenerator.generateFlatGrey(120, 240, 128)
        val events = mutableListOf<String>()
        var measuredProbeCount = 0
        var lastMeasuredParams: EditParams? = null
        var distinctMeasuredParams = 0
        var completed = false
        var error: Throwable? = null
        var sweepStats: SweepPerfStats? = null

        try {
            composeRule.setContent {
                val ctx = androidx.compose.ui.platform.LocalContext.current
                androidx.compose.runtime.LaunchedEffect(Unit) {
                    try {
                        val host = com.example.ui.screens.ComposePreviewCaptureHost(ctx) { probe ->
                            when {
                                probe == null -> events += "probe:null"
                                probe.generation == -1 -> events += "probe:init"
                                probe.generation <= -2 -> events += "probe:warmup:${probe.generation}"
                                else -> {
                                    events += "probe:measured:${probe.generation}"
                                    measuredProbeCount++
                                    if (probe.params != lastMeasuredParams) {
                                        distinctMeasuredParams++
                                        lastMeasuredParams = probe.params
                                    }
                                }
                            }
                        }
                        sweepStats = host.measureFrameMetricsSweepDetailed(
                            textures = PreviewTextures(src, null, null),
                            baseParams = EditParams(look = Look.NEUTRAL),
                            sourceW = src.width,
                            sourceH = src.height,
                            screenSize = SizeInt(120, 240),
                            frameCount = 120,
                            onProgress = { frac ->
                                events += "progress:$frac:active=${SweepInstrumentationCounters.active}"
                            }
                        )
                    } catch (t: Throwable) {
                        error = t
                    } finally {
                        completed = true
                    }
                }
            }
            composeRule.waitUntil(timeoutMillis = 15_000) { completed }
            error?.let { throw it }

            val progressIndices = events.mapIndexedNotNull { idx, e -> if (e.startsWith("progress:")) idx else null }
            assertEquals("Expected exactly 2 progress emissions (before warmup and after sweep), got: ${progressIndices.map { events[it] }}", 2, progressIndices.size)
            assertEquals("progress:0.0:active=false", events[progressIndices[0]])
            assertEquals("progress:1.0:active=false", events[progressIndices[1]])

            val firstWarmupIdx = events.indexOfFirst { it.startsWith("probe:warmup:") }
            val lastMeasuredIdx = events.indexOfLast { it.startsWith("probe:measured:") }
            assertTrue("Expected warmup probes to run", firstWarmupIdx >= 0)
            assertTrue("Expected measured probes to run", lastMeasuredIdx > firstWarmupIdx)
            assertTrue("Expected progress(0f) strictly before warmup start", progressIndices[0] < firstWarmupIdx)
            assertTrue("Expected progress(1f) strictly after last measured frame", progressIndices[1] > lastMeasuredIdx)

            assertEquals("Expected all 120 measured frames driven", 120, measuredProbeCount)
            assertEquals("Expected changed params on every measured frame", 120, distinctMeasuredParams)
            assertEquals("Expected diagCard=0 during quiet sweep", 0, checkNotNull(sweepStats).diagnosticsCardRecompositions)

            val quietDetail = PerformanceTestRunner.formatSweepDetail(
                SweepPerfStats(durationsMs = List(120) { 10.0f }, diagnosticsCardRecompositions = 0)
            )
            assertFalse("Unexpected diagnostics UI note when diagCard=0", "diagnostics UI active during sweep" in quietDetail)

            val noisyDetail = PerformanceTestRunner.formatSweepDetail(
                SweepPerfStats(durationsMs = List(120) { 10.0f }, diagnosticsCardRecompositions = 3)
            )
            assertTrue("Expected diagnostics UI note when diagCard>0 in: $noisyDetail", "diagnostics UI active during sweep" in noisyDetail)
        } finally {
            SweepInstrumentationCounters.active = false
            SweepInstrumentationCounters.reset()
            src.recycle()
        }
    }

    @Test
    fun `15a PASS report is a single line in UI and copied report with exception flags only`() { runBlocking {
        val cleanPassStats = SweepPerfStats(
            durationsMs = List(119) { 10.0f } + 14.25f,
            displayRefreshHz = 120f,
            warmupStable = true,
            diagnosticsCardRecompositions = 0,
            enabledAccessibilityServices = listOf("com.example.talkback")
        )
        fun hostFor(stats: SweepPerfStats) = object : PreviewCaptureHost {
            override suspend fun renderAndCapturePreview(
                textures: PreviewTextures, params: EditParams, sourceW: Int, sourceH: Int, screenSize: SizeInt, ditherEnabled: Boolean
            ): Bitmap = error("unused")
            override suspend fun measureFrameMetricsSweep(
                textures: PreviewTextures, baseParams: EditParams, sourceW: Int, sourceH: Int, screenSize: SizeInt, frameCount: Int, onProgress: (Float) -> Unit
            ): List<Float> = stats.durationsMs
            override suspend fun measureFrameMetricsSweepDetailed(
                textures: PreviewTextures, baseParams: EditParams, sourceW: Int, sourceH: Int, screenSize: SizeInt, frameCount: Int, onProgress: (Float) -> Unit
            ): SweepPerfStats = stats
        }

        val cleanCheck = PerformanceTestRunner.runFrameSweepPerf(hostFor(cleanPassStats), emulator = false)
        assertTrue(cleanCheck.passed)
        assertEquals(
            "p95=10.00 ms (≤16.7), max=14.25 ms, >50ms jank=0 (0), Frames=120, refreshHz=120.0",
            cleanCheck.detail
        )

        val flaggedCheck = PerformanceTestRunner.runFrameSweepPerf(
            hostFor(cleanPassStats.copy(warmupStable = false, diagnosticsCardRecompositions = 2)),
            emulator = false
        )
        assertTrue(flaggedCheck.passed)
        assertFalse('\n' in flaggedCheck.detail)
        assertEquals(
            "p95=10.00 ms (≤16.7), max=14.25 ms, >50ms jank=0 (0), Frames=120, refreshHz=120.0 | warmup not stable, diagnostics UI active during sweep",
            flaggedCheck.detail
        )

        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val copiedReport = DiagnosticsModels.formatDiagnosticsReport(
            context = ctx,
            selfTests = emptyList(),
            perfTests = listOf(cleanCheck),
            screenSize = SizeInt(1080, 2400)
        )
        val line15a = copiedReport.lines().filter { "15a. 120-frame preview sweep" in it }
        assertEquals(1, line15a.size)
        assertEquals("[PASS] 15a. 120-frame preview sweep: ${cleanCheck.detail}", line15a[0])
        assertFalse("a11y(" in copiedReport)
        assertFalse("Accessibility service active" in copiedReport)
        assertFalse("worst5:" in copiedReport)

        composeRule.setContent {
            DiagnosticsCard(
                selfTestResults = emptyList(),
                perfTestResults = listOf(cleanCheck),
                isRunningDiagnostics = false,
                diagnosticsProgress = null,
                isAnalyzingPhoto = false,
                photoAnalysis = null,
                onRunDiagnostics = {},
                onCopyReport = {},
                onAnalyzePhoto = {},
                onCloseAnalysis = {}
            )
        }
        composeRule.onNodeWithText(cleanCheck.detail).assertIsDisplayed()
        composeRule.onNodeWithTag("btn_details_15a").assertDoesNotExist()
    } }

    @Test
    fun `15a FAIL report collapses details behind expander and includes full details in copied report`() { runBlocking {
        val sample = SweepFrameSample(
            frameIndex = 0,
            totalMs = 54.0f,
            intervalMs = 0f,
            unknownDelayMs = 40.0f,
            inputMs = 0.2f,
            animationMs = 1.0f,
            layoutMeasureMs = 0.8f,
            drawMs = 1.5f,
            syncMs = 0.5f,
            commandIssueMs = 1.2f,
            swapBuffersMs = 0.6f,
            gpuMs = 2.0f
        )
        val failStats = SweepPerfStats(
            durationsMs = listOf(54.0f) + List(119) { 18.5f },
            samples = listOf(sample) + (1 until 120).map { i -> sample.copy(frameIndex = i, totalMs = 18.5f, intervalMs = 8.33f) },
            loopIntervalsMs = List(120) { 8.33f },
            displayRefreshHz = 120f,
            editorScreenRecompositions = 0,
            previewCanvasRecompositions = 120,
            settingsScreenRecompositions = 0,
            diagnosticsCardRecompositions = 0,
            warmupDurationMs = 120.0f,
            warmupFrames = 14,
            warmupStable = true,
            accessibilityEnabled = true,
            enabledAccessibilityServices = listOf("com.example.talkback"),
            a11yDelegateTotalMs = 12.5f,
            a11yDelegateCount = 3
        )
        val host = object : PreviewCaptureHost {
            override suspend fun renderAndCapturePreview(
                textures: PreviewTextures, params: EditParams, sourceW: Int, sourceH: Int, screenSize: SizeInt, ditherEnabled: Boolean
            ): Bitmap = error("unused")
            override suspend fun measureFrameMetricsSweep(
                textures: PreviewTextures, baseParams: EditParams, sourceW: Int, sourceH: Int, screenSize: SizeInt, frameCount: Int, onProgress: (Float) -> Unit
            ): List<Float> = failStats.durationsMs
            override suspend fun measureFrameMetricsSweepDetailed(
                textures: PreviewTextures, baseParams: EditParams, sourceW: Int, sourceH: Int, screenSize: SizeInt, frameCount: Int, onProgress: (Float) -> Unit
            ): SweepPerfStats = failStats
        }

        val failCheck = PerformanceTestRunner.runFrameSweepPerf(host, emulator = false)
        assertFalse(failCheck.passed)
        val summaryLine = failCheck.detail.substringBefore('\n')
        assertEquals(
            "p95=18.50 ms (≤16.7), max=54.00 ms, >50ms jank=1 (0), Frames=120, refreshHz=120.0",
            summaryLine
        )

        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val copiedReport = DiagnosticsModels.formatDiagnosticsReport(
            context = ctx,
            selfTests = emptyList(),
            perfTests = listOf(failCheck),
            screenSize = SizeInt(1080, 2400)
        )
        assertTrue(copiedReport.contains("[FAIL] 15a. 120-frame preview sweep: $summaryLine\n"))
        assertTrue("Copied FAIL report must include full details (a11y)", "a11y(" in copiedReport)
        assertTrue("Copied FAIL report must include a11y note", "Accessibility service active, 15a result may be inflated" in copiedReport)
        assertTrue("Copied FAIL report must include worst5", "worst5:" in copiedReport)
        assertTrue("Copied FAIL report must include gc line", "gc(" in copiedReport)
        assertTrue("Copied FAIL report must include slowMainMsgs", "slowMainMsgs(>4ms):" in copiedReport)
        assertTrue("Copied FAIL report must include jobs", "jobs:" in copiedReport)

        composeRule.setContent {
            DiagnosticsCard(
                selfTestResults = emptyList(),
                perfTestResults = listOf(failCheck),
                isRunningDiagnostics = false,
                diagnosticsProgress = null,
                isAnalyzingPhoto = false,
                photoAnalysis = null,
                onRunDiagnostics = {},
                onCopyReport = {},
                onAnalyzePhoto = {},
                onCloseAnalysis = {}
            )
        }
        composeRule.onNodeWithText(summaryLine).assertIsDisplayed()
        composeRule.onNodeWithTag("btn_details_15a").assertIsDisplayed()
        composeRule.onNodeWithTag("details_body_15a").assertDoesNotExist()
        composeRule.onNodeWithTag("btn_details_15a").performClick()
        composeRule.onNodeWithTag("details_body_15a").assertIsDisplayed()
    } }

    @Test
    fun `15e live slider drag passes below 25 ms p95 and counts in pass totals`() { runBlocking {
        val statsA11y = SweepPerfStats(
            durationsMs = List(117) { 10.0f } + listOf(17.5f, 18.0f, 24.25f),
            accessibilityEnabled = true,
            a11yDelegateTotalMs = 15.75f
        )
        val statsNoA11y = statsA11y.copy(
            accessibilityEnabled = false,
            a11yDelegateTotalMs = 0.0f
        )
        fun hostFor(stats: SweepPerfStats) = object : PreviewCaptureHost {
            override suspend fun renderAndCapturePreview(
                textures: PreviewTextures, params: EditParams, sourceW: Int, sourceH: Int, screenSize: SizeInt, ditherEnabled: Boolean
            ): Bitmap = error("unused")
            override suspend fun measureFrameMetricsSweep(
                textures: PreviewTextures, baseParams: EditParams, sourceW: Int, sourceH: Int, screenSize: SizeInt, frameCount: Int, onProgress: (Float) -> Unit
            ): List<Float> = error("unused")
            override suspend fun measureLiveSliderDragDetailed(
                textures: PreviewTextures, baseParams: EditParams, sourceW: Int, sourceH: Int, screenSize: SizeInt, frameCount: Int, onProgress: (Float) -> Unit
            ): SweepPerfStats = stats
        }

        val check15e = PerformanceTestRunner.runLiveSliderDragPerf(hostFor(statsA11y), emulator = false)
        assertEquals("15e. Live slider drag", check15e.name)
        assertFalse(check15e.isAdvisoryOnly)
        assertTrue(check15e.passed)
        val justBelow = statsA11y.copy(durationsMs = List(120) { 24.9f })
        val atLimit = statsA11y.copy(durationsMs = List(120) { 25.0f })
        assertTrue(PerformanceTestRunner.runLiveSliderDragPerf(hostFor(justBelow), emulator = false).passed)
        val slow = PerformanceTestRunner.runLiveSliderDragPerf(hostFor(atLimit), emulator = false)
        assertFalse(slow.passed)
        assertFalse(slow.isAdvisoryOnly)
        assertTrue(PerformanceTestRunner.runLiveSliderDragPerf(hostFor(atLimit), emulator = true).isAdvisoryOnly)
        assertFalse('\n' in check15e.detail)
        assertEquals(
            "p95=10.00 ms (<25), max=24.25 ms, >16.7ms=3, layoutP95=0.00 ms, drawP95=0.00 ms, gpuP95=0.00 ms, a11y=yes, delegateMainMs=15.75",
            check15e.detail
        )
        assertEquals(
            "p95=10.00 ms (<25), max=24.25 ms, >16.7ms=3, layoutP95=0.00 ms, drawP95=0.00 ms, gpuP95=0.00 ms, a11y=no, delegateMainMs=0.00",
            PerformanceTestRunner.formatLiveSliderDragLine(statsNoA11y)
        )
        val statsWithStages = statsNoA11y.copy(
            samples = List(18) { idx ->
                com.example.diagnostics.SweepFrameSample(
                    frameIndex = idx, totalMs = 10f, intervalMs = 8.3f,
                    unknownDelayMs = 0f, inputMs = 0f, animationMs = 0f,
                    layoutMeasureMs = 1.25f, drawMs = 2.50f, syncMs = 0f,
                    commandIssueMs = 0f, swapBuffersMs = 0f, gpuMs = 3.75f,
                    intendedVsyncRelMs = 0f, cbRelMs = 0f
                )
            } + List(2) { offset ->
                com.example.diagnostics.SweepFrameSample(
                    frameIndex = 18 + offset, totalMs = 24.25f, intervalMs = 8.3f,
                    unknownDelayMs = 0f, inputMs = 0f, animationMs = 0f,
                    layoutMeasureMs = 4.20f, drawMs = 6.10f, syncMs = 0f,
                    commandIssueMs = 0f, swapBuffersMs = 0f, gpuMs = 9.30f,
                    intendedVsyncRelMs = 0f, cbRelMs = 0f
                )
            }
        )
        assertEquals(
            "p95=10.00 ms (<25), max=24.25 ms, >16.7ms=3, layoutP95=4.20 ms, drawP95=6.10 ms, gpuP95=9.30 ms, a11y=no, delegateMainMs=0.00",
            PerformanceTestRunner.formatLiveSliderDragLine(statsWithStages)
        )

        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val perf15b = com.example.diagnostics.SelfTestCheck("15b. Export", true, "ok", isAdvisoryOnly = false)
        val report = DiagnosticsModels.formatDiagnosticsReport(
            context = ctx,
            selfTests = listOf(com.example.diagnostics.SelfTestCheck("Func 1", true, "ok")),
            perfTests = listOf(perf15b, check15e),
            screenSize = SizeInt(1080, 2400)
        )
        assertTrue(
            "Expected 15e included in Overall and Performance totals in:\n$report",
            "Overall: 3/3 PASS (Functional: 1/1, Performance: 2/2 PASS)" in report
        )
        assertTrue(
            "Expected Performance section header to include 15e in:\n$report",
            "=== Performance Tests (2/2 PASS) ===" in report
        )
        assertTrue(
            "Expected PASS status line for 15e in:\n$report",
            "[PASS] 15e. Live slider drag: ${check15e.detail}" in report
        )

        composeRule.setContent {
            DiagnosticsCard(
                selfTestResults = emptyList(),
                perfTestResults = listOf(perf15b, check15e),
                isRunningDiagnostics = false,
                diagnosticsProgress = null,
                isAnalyzingPhoto = false,
                photoAnalysis = null,
                onRunDiagnostics = {},
                onCopyReport = {},
                onAnalyzePhoto = {},
                onCloseAnalysis = {}
            )
        }
        composeRule.onNodeWithText("Performance & Stress Tests (2/2 PASS)").assertIsDisplayed()
        composeRule.onNodeWithText(check15e.detail).assertIsDisplayed()
        composeRule.onNodeWithText("INFO").assertDoesNotExist()
    } }
}
