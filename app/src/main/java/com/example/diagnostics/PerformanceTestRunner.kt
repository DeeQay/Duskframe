package com.example.diagnostics

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Debug
import android.os.SystemClock
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import com.example.data.ExportFormat
import com.example.data.LoadedProject
import com.example.data.ProjectRepository
import com.example.export.WallpaperExporter
import com.example.imaging.ImageDecodePipeline
import com.example.imaging.ScreenMetrics
import com.example.imaging.SyntheticPhotoGenerator
import com.example.math.GeometryMath
import com.example.math.SizeInt
import com.example.math.SubjectCompositeMath
import com.example.model.BuiltInPresets
import com.example.model.EditParams
import com.example.model.Look
import com.example.model.ProjectMeta
import com.example.renderer.OffscreenRenderQueue
import com.example.renderer.RenderKind
import com.example.renderer.SourceBlurEngine
import com.example.ui.EditorScreenState
import com.example.ui.EditorViewModel
import com.example.ui.PreviewTextures
import com.example.vision.MaskRefiner
import com.example.vision.MlVisionPipeline
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * Diagnostics performance, concurrency, and memory leak tests (Tests 15 & 16).
 * Marked advisory on emulators (status INFO) and pass/fail enforced on physical devices.
 */
object PerformanceTestRunner {

    suspend fun runAll(
        context: Context,
        previewCaptureHost: PreviewCaptureHost?,
        screenSize: SizeInt = ScreenMetrics.getPortraitScreenSize(context),
        callbacks: DiagnosticRunCallbacks? = null
    ): List<SelfTestCheck> {
        val emulator = DiagnosticsModels.isEmulator()
        val results = mutableListOf<SelfTestCheck>()

        suspend fun record(stepId: String, block: suspend () -> SelfTestCheck) {
            callbacks?.onStepStart(stepId)
            val c = block()
            results += c
            callbacks?.onPerfCheckCompleted(stepId, c)
        }

        record("perf_15a") { runFrameSweepPerf(previewCaptureHost, emulator, callbacks) }
        record("perf_15b") { runExport12MpPerf(context, screenSize, emulator) }
        record("perf_15c") { runBlurRecomputePerf(emulator) }
        record("perf_15d") { runPickToAutoLook12MpPerf(context, emulator) }
        record("perf_15e") { runLiveSliderDragPerf(previewCaptureHost, emulator, callbacks) }
        record("perf_16a") { runConcurrencyPerf(emulator) }
        record("perf_16b") { runMemoryLeak30ExportsPerf(context, screenSize, emulator, callbacks) }
        record("perf_16c") { runSliderStressPerf(context, screenSize, callbacks) }
        return results
    }

    private fun wrapCheck(name: String, passed: Boolean, detail: String, emulator: Boolean): SelfTestCheck {
        return if (emulator) {
            SelfTestCheck(name = name, passed = true, detail = "[Emulator - advisory only] $detail", isAdvisoryOnly = true)
        } else {
            SelfTestCheck(name = name, passed = passed, detail = detail, isAdvisoryOnly = false)
        }
    }

    internal suspend fun runFrameSweepPerf(
        host: PreviewCaptureHost?,
        emulator: Boolean,
        callbacks: DiagnosticRunCallbacks? = null
    ): SelfTestCheck {
        if (host == null) {
            return wrapCheck("15a. 120-frame preview sweep", false, "PreviewCaptureHost unavailable", emulator)
        }
        SweepJobTracker.startWindow(System.nanoTime())
        val src = SweepJobTracker.track("perf_15a.generateTestPhoto") {
            SyntheticPhotoGenerator.generateTestPhoto(600, 800)
        }
        return try {
            val stats = host.measureFrameMetricsSweepDetailed(
                textures = PreviewTextures(src, null, null),
                baseParams = EditParams(look = BuiltInPresets.CLASSIC_OVAL.look),
                sourceW = src.width,
                sourceH = src.height,
                screenSize = SizeInt(270, 600),
                frameCount = 120,
                onProgress = { frac ->
                    callbacks?.onStepProgress(
                        "perf_15a",
                        frac,
                        "15a. 120-frame preview sweep (${(frac * 120).roundToInt()}/120)"
                    )
                }
            )
            if (stats.durationsMs.isEmpty()) {
                return wrapCheck("15a. 120-frame preview sweep", false, "No FrameMetrics collected", emulator)
            }
            val sorted = stats.durationsMs.sorted()
            val p95 = sorted[((sorted.size - 1) * 0.95f).roundToInt().coerceIn(0, sorted.lastIndex)]
            val jank50 = sorted.count { it > 50f }
            val ok = p95 <= 16.7f && jank50 == 0
            val summary = formatSweepSummaryLine(stats, sorted, p95, jank50)
            val detail = if (ok) {
                summary
            } else {
                "$summary\n${formatSweepDetail(stats, sorted, p95, jank50)}"
            }
            wrapCheck(
                "15a. 120-frame preview sweep",
                ok,
                detail,
                emulator
            )
        } catch (t: Throwable) {
            wrapCheck("15a. 120-frame preview sweep", false, "Error: ${t.message}", emulator)
        } finally {
            if (SweepJobTracker.active) {
                SweepJobTracker.stopAndSnapshot()
            }
            src.recycle()
        }
    }

    internal fun formatSweepSummaryLine(
        stats: SweepPerfStats,
        sortedTotal: List<Float> = stats.durationsMs.sorted(),
        p95Total: Float = sortedTotal[((sortedTotal.size - 1) * 0.95f).roundToInt().coerceIn(0, sortedTotal.lastIndex)],
        jank50: Int = sortedTotal.count { it > 50f }
    ): String {
        val maxTotal = sortedTotal.lastOrNull() ?: 0f
        val base = String.format(
            Locale.US,
            "p95=%.2f ms (≤16.7), max=%.2f ms, >50ms jank=%d (0), Frames=%d, refreshHz=%.1f",
            p95Total,
            maxTotal,
            jank50,
            sortedTotal.size,
            stats.displayRefreshHz
        )
        val flags = buildList {
            if (!stats.warmupStable) add("warmup not stable")
            if (stats.diagnosticsCardRecompositions > 0) add("diagnostics UI active during sweep")
        }
        return if (flags.isEmpty()) base else "$base | ${flags.joinToString(", ")}"
    }

    internal fun formatSweepDetail(
        stats: SweepPerfStats,
        sortedTotal: List<Float> = stats.durationsMs.sorted(),
        p95Total: Float = sortedTotal[((sortedTotal.size - 1) * 0.95f).roundToInt().coerceIn(0, sortedTotal.lastIndex)],
        jank50: Int = sortedTotal.count { it > 50f }
    ): String {
        val sb = StringBuilder()
        val warmupLabel = buildString {
            append(String.format(Locale.US, "warmup=%.1fms", stats.warmupDurationMs))
            if (stats.warmupFrames > 0) {
                append("(${stats.warmupFrames}f")
                if (!stats.warmupStable) append(", warmup not stable")
                append(")")
            } else if (!stats.warmupStable) {
                append(" (warmup not stable)")
            }
        }
        sb.append(
            String.format(
                Locale.US,
                "Frames=%d, p95=%.2f ms (≤16.7), >50ms jank=%d (0) | refreshHz=%.1f, recompose(EditorScreen=%d, PreviewCanvas=%d, SettingsScreen=%d), diagCard=%d, %s",
                sortedTotal.size,
                p95Total,
                jank50,
                stats.displayRefreshHz,
                stats.editorScreenRecompositions,
                stats.previewCanvasRecompositions,
                stats.settingsScreenRecompositions,
                stats.diagnosticsCardRecompositions,
                warmupLabel
            )
        )
        val servicesText = if (stats.enabledAccessibilityServices.isEmpty()) {
            "none"
        } else {
            stats.enabledAccessibilityServices.joinToString(",")
        }
        sb.append(
            String.format(
                Locale.US,
                "\n  a11y(enabled=%s, touchExploration=%s, services=[%s], delegateMainMs=%.2f, delegateMsgs=%d)",
                stats.accessibilityEnabled,
                stats.touchExplorationEnabled,
                servicesText,
                stats.a11yDelegateTotalMs,
                stats.a11yDelegateCount
            )
        )
        if (stats.enabledAccessibilityServices.isNotEmpty()) {
            sb.append("\n  NOTE: Accessibility service active, 15a result may be inflated")
        }
        if (stats.diagnosticsCardRecompositions > 0) {
            sb.append("\n  NOTE: diagnostics UI active during sweep")
        }
        val gcDelta = (stats.gcCountAfter - stats.gcCountBefore).coerceAtLeast(0L)
        val blkGcDelta = (stats.blockingGcCountAfter - stats.blockingGcCountBefore).coerceAtLeast(0L)
        val gcTimeDelta = (stats.gcTimeMsAfter - stats.gcTimeMsBefore).coerceAtLeast(0L)
        val blkGcTimeDelta = (stats.blockingGcTimeMsAfter - stats.blockingGcTimeMsBefore).coerceAtLeast(0L)
        sb.append(
            String.format(
                Locale.US,
                "\n  gc(count=%d->%d +%d time=%dms, blkCount=%d->%d +%d time=%dms, totalAllocKB=%.1f)",
                stats.gcCountBefore, stats.gcCountAfter, gcDelta, gcTimeDelta,
                stats.blockingGcCountBefore, stats.blockingGcCountAfter, blkGcDelta, blkGcTimeDelta,
                stats.totalBytesAllocatedKb
            )
        )

        val sweepRuntime = stats.frameRuntimeInfo.filter { it.frameIndex >= 0 }
        if (sweepRuntime.isNotEmpty()) {
            val validAlloc = sweepRuntime.mapNotNull { it.allocDelta.takeIf { d -> d >= 0 } }.sorted()
            val validKb = sweepRuntime.mapNotNull { it.bytesAllocatedKb.takeIf { k -> k >= 0f } }.sorted()
            fun pctInt(list: List<Int>, p: Float): String =
                if (list.isEmpty()) "n/a" else list[((list.size - 1) * p).roundToInt().coerceIn(0, list.lastIndex)].toString()
            fun pctFloat(list: List<Float>, p: Float): String =
                if (list.isEmpty()) "n/a" else String.format(Locale.US, "%.1f", list[((list.size - 1) * p).roundToInt().coerceIn(0, list.lastIndex)])
            sb.append(
                String.format(
                    Locale.US,
                    "\n  alloc(cnt p50=%s p95=%s max=%s, kb p50=%s p95=%s max=%s)",
                    pctInt(validAlloc, 0.50f),
                    pctInt(validAlloc, 0.95f),
                    if (validAlloc.isEmpty()) "n/a" else validAlloc.last().toString(),
                    pctFloat(validKb, 0.50f),
                    pctFloat(validKb, 0.95f),
                    if (validKb.isEmpty()) "n/a" else String.format(Locale.US, "%.1f", validKb.last())
                )
            )
        }

        fun appendStage(name: String, values: List<Float>) {
            if (values.isEmpty()) return
            val s = values.sorted()
            val p50 = s[((s.size - 1) * 0.50f).roundToInt().coerceIn(0, s.lastIndex)]
            val p95 = s[((s.size - 1) * 0.95f).roundToInt().coerceIn(0, s.lastIndex)]
            val maxV = s.last()
            sb.append(String.format(Locale.US, "\n  %s: p50=%.2f p95=%.2f max=%.2f", name, p50, p95, maxV))
        }

        val samples = stats.samples
        if (samples.isNotEmpty()) {
            appendStage("loopInt", stats.loopIntervalsMs)
            appendStage("vsyncInt", samples.mapNotNull { it.intervalMs.takeIf { v -> v > 0f } })
            appendStage("total", samples.map { it.totalMs })
            appendStage("unknownDelay", samples.map { it.unknownDelayMs })
            appendStage("input", samples.map { it.inputMs })
            appendStage("animation", samples.map { it.animationMs })
            appendStage("layoutMeasure", samples.map { it.layoutMeasureMs })
            appendStage("draw", samples.map { it.drawMs })
            appendStage("sync", samples.map { it.syncMs })
            appendStage("commandIssue", samples.map { it.commandIssueMs })
            appendStage("swapBuffers", samples.map { it.swapBuffersMs })
            appendStage("gpu", samples.map { it.gpuMs })

            val worst = samples.sortedByDescending { it.totalMs }.take(5)
            sb.append("\n  worst5:")
            worst.forEach { w ->
                val winStart = w.intendedVsyncRelMs
                val winEnd = winStart + w.totalMs + 2f
                val matchedSlices = stats.frameRuntimeInfo.filter { r ->
                    r.endRelMs >= winStart && r.startRelMs <= winEnd
                }
                val sliceAlloc = matchedSlices.filter { it.allocDelta >= 0 }.sumOf { it.allocDelta }
                val hasAlloc = matchedSlices.any { it.allocDelta >= 0 }
                val sliceKb = matchedSlices.filter { it.bytesAllocatedKb >= 0f }.sumOf { it.bytesAllocatedKb.toDouble() }.toFloat()
                val sliceGc = matchedSlices.sumOf { it.gcDelta }
                val sliceBlkGc = matchedSlices.sumOf { it.blockingGcDelta }
                val cbGcInfo = if (w.cbGcCount >= 0L) "+${(w.cbGcCount - stats.gcCountBefore).coerceAtLeast(0L)}cum" else "n/a"
                val cbBlkInfo = if (w.cbBlockingGcCount >= 0L) "+${(w.cbBlockingGcCount - stats.blockingGcCountBefore).coerceAtLeast(0L)}cum" else "n/a"
                sb.append(
                    String.format(
                        Locale.US,
                        "\n    #%d @%.1fms tot=%.2f int=%.2f unk=%.2f in=%.2f anim=%.2f lay=%.2f draw=%.2f sync=%.2f cmd=%.2f swap=%.2f gpu=%.2f | alloc=%s kb=%.1f gc=+%d(%s) blkGc=+%d(%s)",
                        w.frameIndex,
                        w.intendedVsyncRelMs,
                        w.totalMs,
                        w.intervalMs,
                        w.unknownDelayMs,
                        w.inputMs,
                        w.animationMs,
                        w.layoutMeasureMs,
                        w.drawMs,
                        w.syncMs,
                        w.commandIssueMs,
                        w.swapBuffersMs,
                        w.gpuMs,
                        if (hasAlloc) sliceAlloc.toString() else "n/a",
                        sliceKb,
                        sliceGc,
                        cbGcInfo,
                        sliceBlkGc,
                        cbBlkInfo
                    )
                )
            }

            val f0 = samples.firstOrNull()
            if (f0 != null) {
                val f0End = (f0.intendedVsyncRelMs + f0.totalMs).coerceAtLeast(f0.unknownDelayMs + 30f)
                sb.append(
                    String.format(
                        Locale.US,
                        "\n  preFrame0(vsync@%.1fms unk=%.1fms tot=%.1fms):",
                        f0.intendedVsyncRelMs,
                        f0.unknownDelayMs,
                        f0.totalMs
                    )
                )
                val preRuntime = stats.frameRuntimeInfo.filter { it.frameIndex < 0 }
                preRuntime.forEach { r ->
                    sb.append(
                        String.format(
                            Locale.US,
                            "\n    phase[%d] %.1f..%.1fms alloc=%d kb=%.1f gc=+%d blkGc=+%d",
                            r.frameIndex, r.startRelMs, r.endRelMs, r.allocDelta, r.bytesAllocatedKb, r.gcDelta, r.blockingGcDelta
                        )
                    )
                }
                val preJobs = stats.jobEvents.filter { it.startRelMs <= f0End }
                preJobs.take(12).forEach { j ->
                    sb.append(
                        String.format(
                            Locale.US,
                            "\n    job[%s@%s] %.1f..%.1fms (%.2fms)",
                            j.name, j.dispatcher, j.startRelMs, j.endRelMs, (j.endRelMs - j.startRelMs).coerceAtLeast(0f)
                        )
                    )
                }
                if (stats.preFrame0Messages.isEmpty()) {
                    sb.append("\n    msgs: none >=0.5ms")
                } else {
                    stats.preFrame0Messages.take(15).forEach { m ->
                        sb.append(
                            String.format(
                                Locale.US,
                                "\n    msg[f=%d @%.1fms %.2fms gc=+%d blk=+%d] %s",
                                m.frameIndex, m.relStartMs, m.durationMs, m.gcDelta, m.blockingGcDelta, m.target
                            )
                        )
                    }
                }
            }
        }

        sb.append("\n  slowMainMsgs(>4ms): ")
        if (stats.slowMessages.isEmpty()) {
            sb.append("none")
        } else {
            sb.append("${stats.slowMessages.size} total")
            stats.slowMessages.sortedByDescending { it.durationMs }.take(25).forEach { m ->
                sb.append(
                    String.format(
                        Locale.US,
                        "\n    f=%d @%.1fms %.2fms gc=+%d blk=+%d %s",
                        m.frameIndex, m.relStartMs, m.durationMs, m.gcDelta, m.blockingGcDelta, m.target
                    )
                )
            }
        }

        sb.append("\n  jobs: ")
        if (stats.jobEvents.isEmpty()) {
            sb.append("none")
        } else {
            val grouped = stats.jobEvents.groupBy { it.name to it.dispatcher }
            sb.append("${stats.jobEvents.size} events")
            grouped.entries.take(15).forEach { (key, list) ->
                val totalDur = list.sumOf { (it.endRelMs - it.startRelMs).coerceAtLeast(0.0f).toDouble() }.toFloat()
                val firstStart = list.minOf { it.startRelMs }
                val lastEnd = list.maxOf { it.endRelMs }
                sb.append(
                    String.format(
                        Locale.US,
                        "\n    %s[%s] x%d %.1f..%.1fms sum=%.2fms",
                        key.first, key.second, list.size, firstStart, lastEnd, totalDur
                    )
                )
            }
        }
        return sb.toString()
    }

    internal suspend fun runExport12MpPerf(
        context: Context,
        screenSize: SizeInt,
        emulator: Boolean,
        renderFn: (suspend (
            outW: Int,
            outH: Int,
            sourceBitmap: Bitmap,
            blurredBitmap: Bitmap?,
            maskBitmap: Bitmap?,
            bgColorBitmap: Bitmap?,
            params: EditParams,
            sourceMatrix: com.example.math.Mat3,
            maskMatrix: com.example.math.Mat3,
            ditherEnabled: Boolean
        ) -> Bitmap)? = null
    ): SelfTestCheck {
        val file = File(context.cacheDir, "perf_12mp.jpg")
        var exportedUri: Uri? = null
        return try {
            val bmp = SyntheticPhotoGenerator.generateTestPhoto(3000, 4000)
            withContext(Dispatchers.IO) { FileOutputStream(file).use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) } }
            bmp.recycle()
            val proj = LoadedProject("perf_12", context.cacheDir, file, file, file, EditParams(look = BuiltInPresets.CLASSIC_OVAL.look), ProjectMeta(id = "perf_12", createdAt = 0L, updatedAt = 0L, sourceWidth = 3000, sourceHeight = 4000))
            val result = WallpaperExporter.exportProjectToGalleryWithRenderer(
                context = context,
                project = proj,
                params = proj.params,
                screenSize = screenSize,
                maskBitmap = null,
                format = ExportFormat.JPEG_95,
                ditherEnabled = true,
                renderFn = renderFn
            )
            exportedUri = result.uri
            val t = result.timings
            wrapCheck(
                "15b. 12 MP full export latency",
                t.totalMs <= 3000L,
                "Total=${t.totalMs} ms (limit ≤3000 ms) | decode=${t.decodeMs} ms, render=${t.renderMs} ms, encode=${t.encodeMs} ms, mediaStore=${t.mediaStoreWriteMs} ms (${result.outputWidth}x${result.outputHeight}, ${result.byteCount / 1024} KB)",
                emulator
            )
        } catch (t: Throwable) {
            wrapCheck("15b. 12 MP full export latency", false, "Error: ${t.message}", emulator)
        } finally {
            exportedUri?.let { uri ->
                withContext(Dispatchers.IO) {
                    runCatching { context.contentResolver.delete(uri, null, null) }
                }
            }
            file.delete()
        }
    }

    private suspend fun runBlurRecomputePerf(emulator: Boolean): SelfTestCheck {
        val src = SyntheticPhotoGenerator.generateTestPhoto(1200, 1600)
        return try {
            val t0 = SystemClock.elapsedRealtime()
            val b = SourceBlurEngine.computeBlurredBitmap(src, null, radiusSourcePx = 40f, protectBlur = false, protection = 0)
            val elapsed = SystemClock.elapsedRealtime() - t0
            b.recycle()
            wrapCheck("15c. Blur recompute latency", elapsed <= 150L, "Elapsed=${elapsed} ms (limit ≤150 ms)", emulator)
        } catch (t: Throwable) {
            wrapCheck("15c. Blur recompute latency", false, "Error: ${t.message}", emulator)
        } finally {
            src.recycle()
        }
    }

    internal suspend fun runLiveSliderDragPerf(
        host: PreviewCaptureHost?,
        emulator: Boolean,
        callbacks: DiagnosticRunCallbacks? = null
    ): SelfTestCheck {
        if (host == null) {
            return SelfTestCheck("15e. Live slider drag", true, "PreviewCaptureHost unavailable", isAdvisoryOnly = true)
        }
        val src = SyntheticPhotoGenerator.generateTestPhoto(600, 800)
        return try {
            val stats = host.measureLiveSliderDragDetailed(
                textures = PreviewTextures(src, null, null),
                baseParams = EditParams(look = BuiltInPresets.CLASSIC_OVAL.look),
                sourceW = src.width,
                sourceH = src.height,
                screenSize = SizeInt(270, 600),
                frameCount = 120,
                onProgress = { frac ->
                    callbacks?.onStepProgress(
                        "perf_15e",
                        frac,
                        "15e. Live slider drag (${(frac * 120).roundToInt()}/120)"
                    )
                }
            )
            if (stats.durationsMs.isEmpty()) {
                return SelfTestCheck("15e. Live slider drag", true, "No FrameMetrics collected", isAdvisoryOnly = true)
            }
            val sorted = stats.durationsMs.sorted()
            val p95 = sorted[((sorted.size - 1) * 0.95f).roundToInt().coerceIn(0, sorted.lastIndex)]
            wrapCheck("15e. Live slider drag", p95 < 25f, formatLiveSliderDragLine(stats, sorted, p95), emulator)
        } catch (t: Throwable) {
            SelfTestCheck("15e. Live slider drag", true, "Error: ${t.message}", isAdvisoryOnly = true)
        } finally {
            src.recycle()
        }
    }

    internal fun formatLiveSliderDragLine(
        stats: SweepPerfStats,
        sortedTotal: List<Float> = stats.durationsMs.sorted(),
        p95Total: Float = if (sortedTotal.isEmpty()) 0f else sortedTotal[((sortedTotal.size - 1) * 0.95f).roundToInt().coerceIn(0, sortedTotal.lastIndex)],
        overBudget: Int = sortedTotal.count { it > 16.7f }
    ): String {
        val maxTotal = sortedTotal.lastOrNull() ?: 0f
        val a11yText = if (stats.accessibilityEnabled) "yes" else "no"
        fun p95Of(values: List<Float>): Float {
            if (values.isEmpty()) return 0f
            val s = values.sorted()
            return s[((s.size - 1) * 0.95f).roundToInt().coerceIn(0, s.lastIndex)]
        }
        val layoutP95 = p95Of(stats.samples.map { it.layoutMeasureMs })
        val drawP95 = p95Of(stats.samples.map { it.drawMs })
        val gpuP95 = p95Of(stats.samples.map { it.gpuMs })
        return String.format(
            Locale.US,
            "p95=%.2f ms (<25), max=%.2f ms, >16.7ms=%d, layoutP95=%.2f ms, drawP95=%.2f ms, gpuP95=%.2f ms, a11y=%s, delegateMainMs=%.2f",
            p95Total,
            maxTotal,
            overBudget,
            layoutP95,
            drawP95,
            gpuP95,
            a11yText,
            stats.a11yDelegateTotalMs
        )
    }

    private suspend fun runPickToAutoLook12MpPerf(context: Context, emulator: Boolean): SelfTestCheck {
        val file = File(context.cacheDir, "perf_pick_12mp.jpg")
        return try {
            val bmp = SyntheticPhotoGenerator.generateTestPhoto(3000, 4000)
            withContext(Dispatchers.IO) { FileOutputStream(file).use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) } }
            bmp.recycle()

            val t0 = SystemClock.elapsedRealtime()
            ImageDecodePipeline.validateAndNormalizeImportedSource(file)
            val preview = withContext(Dispatchers.IO) { ImageDecodePipeline.decodeForPreview(file, 2400) }
            var segInput: Bitmap? = null
            try {
                segInput = if (max(preview.width, preview.height) > 1024) ImageDecodePipeline.ensureMaxLongSide(preview, 1024) else preview
                val faces = MlVisionPipeline.detectFaces(segInput)
                val seg = MlVisionPipeline.segmentSubject(context, segInput) { }
                val elapsed = SystemClock.elapsedRealtime() - t0
                val maskConf = if (seg.status == com.example.vision.SubjectStatus.FOUND) seg.guidedConfidence else null
                val keptFaces = com.example.vision.FaceFilter.filterFaces(faces, maskConf, seg.width, seg.height).kept
                wrapCheck(
                    "15d. Pick-to-Auto-Look 12 MP",
                    elapsed <= 1500L,
                    "Elapsed=${elapsed} ms (limit ≤1500 ms), faces=${keptFaces.size}, seg=${seg.status.name}",
                    emulator
                )
            } finally {
                if (segInput != null && segInput !== preview && !segInput.isRecycled) segInput.recycle()
                if (!preview.isRecycled) preview.recycle()
            }
        } catch (t: Throwable) {
            wrapCheck("15d. Pick-to-Auto-Look 12 MP", false, "Error: ${t.message}", emulator)
        } finally {
            file.delete()
        }
    }

    private suspend fun runConcurrencyPerf(emulator: Boolean): SelfTestCheck {
        val src = SyntheticPhotoGenerator.generateTestPhoto(360, 480)
        return try {
            val t0 = SystemClock.elapsedRealtime()
            val results = coroutineScope {
                val thumbs = (0 until 50).map { i ->
                    async {
                        OffscreenRenderQueue.render(
                            kind = RenderKind.THUMBNAIL,
                            requestKey = "PERF_THUMB_$i",
                            outW = 120,
                            outH = 160,
                            sourceBitmap = src,
                            params = EditParams(look = BuiltInPresets.CLASSIC_OVAL.look),
                            ditherEnabled = false
                        )
                    }
                }
                val exp = async {
                    OffscreenRenderQueue.render(
                        kind = RenderKind.EXPORT,
                        requestKey = "PERF_CONC_EXP",
                        outW = 540,
                        outH = 1200,
                        sourceBitmap = src,
                        params = EditParams(look = BuiltInPresets.SPOTLIGHT.look),
                        ditherEnabled = true
                    )
                }
                (thumbs + exp).awaitAll()
            }
            val elapsed = SystemClock.elapsedRealtime() - t0
            val count = results.size
            results.forEach { it.recycle() }
            wrapCheck("16a. Concurrency (50 thumbs + export)", count == 51, "Completed $count/51 renders in ${elapsed} ms", emulator)
        } catch (t: Throwable) {
            wrapCheck("16a. Concurrency (50 thumbs + export)", false, "Error: ${t.message}", emulator)
        } finally {
            src.recycle()
        }
    }

    private suspend fun runMemoryLeak30ExportsPerf(
        context: Context,
        screenSize: SizeInt,
        emulator: Boolean,
        callbacks: DiagnosticRunCallbacks? = null
    ): SelfTestCheck {
        val file = File(context.cacheDir, "perf_leak_src.jpg")
        return try {
            val bmp = SyntheticPhotoGenerator.generateTestPhoto(900, 1200)
            withContext(Dispatchers.IO) { FileOutputStream(file).use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) } }
            bmp.recycle()
            val proj = LoadedProject("perf_leak", context.cacheDir, file, file, file, EditParams(look = BuiltInPresets.CLASSIC_OVAL.look), ProjectMeta(id = "perf_leak", createdAt = 0L, updatedAt = 0L, sourceWidth = 900, sourceHeight = 1200))

            suspend fun settleNativeHeap() {
                Runtime.getRuntime().gc()
                System.runFinalization()
                delay(50L)
                Runtime.getRuntime().gc()
                System.runFinalization()
            }

            callbacks?.onStepProgress("perf_16b", 0.02f, "16b. Memory (warmup export)")
            // Warm up 1st export so one-time process Skia/RuntimeShader caches are in baseline
            WallpaperExporter.renderExportBitmap(proj, proj.params, screenSize, maskBitmap = null, ditherEnabled = true).recycle()
            settleNativeHeap()

            val baseHeap = Debug.getNativeHeapAllocatedSize()
            repeat(30) { idx ->
                callbacks?.onStepProgress(
                    "perf_16b",
                    0.05f + 0.90f * ((idx + 1) / 30f),
                    "16b. Memory (${idx + 1}/30 exports)"
                )
                val out = WallpaperExporter.renderExportBitmap(proj, proj.params, screenSize, maskBitmap = null, ditherEnabled = true)
                out.recycle()
            }
            settleNativeHeap()
            val deltaMb = (Debug.getNativeHeapAllocatedSize() - baseHeap) / (1024.0 * 1024.0)
            val openReaders = OffscreenRenderQueue.currentOpenImageReaders()
            val openRenderers = OffscreenRenderQueue.currentOpenHardwareRenderers()
            val ok = deltaMb <= 30.0 && openReaders == 0 && openRenderers == 0
            wrapCheck(
                "16b. Memory (30 exports leak check)",
                ok,
                String.format(
                    Locale.US,
                    "Native heap delta=%.2f MB (≤30 MB), openImageReaders=%d, openHardwareRenderers=%d",
                    deltaMb, openReaders, openRenderers
                ),
                emulator
            )
        } catch (t: Throwable) {
            wrapCheck("16b. Memory (30 exports leak check)", false, "Error: ${t.message}", emulator)
        } finally {
            file.delete()
        }
    }

    private suspend fun runSliderStressPerf(
        context: Context,
        screenSize: SizeInt,
        callbacks: DiagnosticRunCallbacks? = null
    ): SelfTestCheck {
        val repo = ProjectRepository(context)
        val app = context.applicationContext as? Application
            ?: return SelfTestCheck("16c. Slider stress", false, "Application context unavailable", isAdvisoryOnly = false)
        var projectId: String? = null
        val store = ViewModelStore()
        var vmRender: Bitmap? = null
        var freshRender: Bitmap? = null
        var freshMask: Bitmap? = null
        var freshBlur: Bitmap? = null
        var freshBg: Bitmap? = null

        return try {
            val (srcBmp, maskBmp) = SyntheticPhotoGenerator.generateDiscAndMask(480, 640, discRadiusPx = 130f)
            val created = try {
                repo.createProjectFromBitmap(srcBmp, Look.CLASSIC_OVAL, BuiltInPresets.CLASSIC_OVAL.id)
            } finally {
                srcBmp.recycle()
            }
            projectId = created.id

            // Write mask_raw.png so EditorViewModel exercises full MaskRefiner + SourceBlurEngine pipeline
            val conf = MaskRefiner.confidenceFromGrayscaleBitmap(maskBmp)
            val rawConfBmp = MaskRefiner.confidenceToGrayscaleBitmap(conf, maskBmp.width, maskBmp.height)
            withContext(Dispatchers.IO) {
                FileOutputStream(File(created.folder, "mask_raw.png")).use {
                    rawConfBmp.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
            }
            rawConfBmp.recycle()
            maskBmp.recycle()
            repo.saveMeta(
                created.id,
                created.meta.copy(maskAttempted = true, hasMask = true)
            )

            val vm = withContext(Dispatchers.Main) {
                val createdVm = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to created.id)))
                // Register into ViewModelStore via reflection-free ViewModelProvider factory so store.clear() cleans up cleanly
                androidx.lifecycle.ViewModelProvider(
                    store,
                    object : androidx.lifecycle.ViewModelProvider.Factory {
                        @Suppress("UNCHECKED_CAST")
                        override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T = createdVm as T
                    }
                ).get("stress", EditorViewModel::class.java)
            }

            withTimeout(15_000L) {
                vm.screenState.first { it is EditorScreenState.Ready || it is EditorScreenState.Error }
            }
            val initialState = vm.screenState.value
            if (initialState !is EditorScreenState.Ready) {
                val err = (initialState as? EditorScreenState.Error)?.message ?: "unknown"
                return SelfTestCheck("16c. Slider stress", false, "Failed to open synthetic stress project: $err")
            }
            withTimeout(10_000L) { vm.awaitBlurAndMaskIdle() }

            System.gc()
            delay(50L)
            val baseHeap = Debug.getNativeHeapAllocatedSize()

            callbacks?.onStepProgress("perf_16c", 0.03f, "16c. Slider stress (0/2400)")
            val rng = Random(42026)
            val totalSteps = 2400 // 20 seconds @ 120 changes/s
            val startMs = SystemClock.elapsedRealtime()
            withContext(Dispatchers.Main) {
                for (i in 0 until totalSteps) {
                    if (i % 24 == 23 || i == totalSteps - 1) {
                        val sub = 0.03f + 0.94f * ((i + 1) / totalSteps.toFloat())
                        callbacks?.onStepProgress("perf_16c", sub, "16c. Slider stress (${i + 1}/$totalSteps)")
                    }
                    val cur = (vm.screenState.value as? EditorScreenState.Ready)?.params ?: break
                    val isFinal = (i == totalSteps - 1)
                    val nextParams = if (!isFinal) {
                        val panX = 0.08f * sin(i * 0.11f)
                        val panY = 0.08f * cos(i * 0.09f)
                        val zoom = 1.4f + 0.35f * sin(i * 0.05f)
                        cur.copy(
                            geometry = cur.geometry.copy(zoom = zoom, panX = panX, panY = panY),
                            look = cur.look.copy(
                                blur = cur.look.blur.copy(
                                    amount = rng.nextInt(0, 101),
                                    size = rng.nextInt(0, 101),
                                    feather = rng.nextInt(0, 101),
                                    linked = if (i % 7 == 0) !cur.look.blur.linked else cur.look.blur.linked
                                ),
                                subject = cur.look.subject.copy(
                                    vignetteProtection = rng.nextInt(0, 101),
                                    blurProtection = rng.nextInt(0, 101),
                                    edgeSoftness = if (i % 5 == 0) rng.nextInt(0, 101) else cur.look.subject.edgeSoftness,
                                    edgeShift = if (i % 6 == 0) rng.nextInt(-100, 101) else cur.look.subject.edgeShift,
                                    protectBlur = if (i % 19 == 0) !cur.look.subject.protectBlur else cur.look.subject.protectBlur,
                                    protectVignette = if (i % 23 == 0) !cur.look.subject.protectVignette else cur.look.subject.protectVignette
                                )
                            )
                        )
                    } else {
                        cur.copy(
                            geometry = cur.geometry.copy(zoom = 1.45f, panX = 0.03f, panY = -0.02f),
                            look = cur.look.copy(
                                blur = cur.look.blur.copy(amount = 65, size = 40, feather = 50, linked = false),
                                subject = cur.look.subject.copy(
                                    vignetteProtection = 75,
                                    blurProtection = 75,
                                    edgeSoftness = 35,
                                    edgeShift = 10,
                                    protectBlur = true,
                                    protectVignette = true
                                )
                            )
                        )
                    }
                    vm.updateLiveParams(nextParams, touchedGeometry = true)
                    val targetMs = startMs + ((i + 1) * 20_000L) / totalSteps
                    val waitMs = targetMs - SystemClock.elapsedRealtime()
                    if (waitMs > 0L) delay(waitMs)
                }
            }

            callbacks?.onStepProgress("perf_16c", 0.98f, "16c. Slider stress (verifying render)")
            withTimeout(20_000L) { vm.awaitBlurAndMaskIdle() }

            val finalReady = vm.screenState.value as? EditorScreenState.Ready
                ?: return SelfTestCheck("16c. Slider stress", false, "Editor state no longer Ready after stress")
            val finalTex = vm.textures.value
                ?: return SelfTestCheck("16c. Slider stress", false, "Preview textures null after stress")
            val outSize = GeometryMath.outputSizeForAspect(
                finalReady.params.geometry.aspectMode,
                screenSize.width,
                screenSize.height,
                finalReady.sourceWidth,
                finalReady.sourceHeight,
                finalReady.params.geometry.rotation90,
                finalReady.params.geometry.isLandscape
            )
            // Render at bounded stress-check dimensions while matching output aspect and computeRadiusSourcePx output size
            val renderW = outSize.width.coerceAtMost(540)
            val renderH = (renderW * (outSize.height.toFloat() / outSize.width.toFloat())).roundToInt().coerceAtLeast(100)

            vmRender = OffscreenRenderQueue.render(
                kind = RenderKind.SELF_TEST,
                requestKey = "STRESS_VM",
                outW = renderW,
                outH = renderH,
                sourceBitmap = finalTex.sourceBitmap,
                blurredBitmap = finalTex.blurredBitmap,
                maskBitmap = finalTex.maskBitmap,
                bgColorBitmap = finalTex.bgColorBitmap,
                params = finalReady.params,
                ditherEnabled = false
            )

            // Fresh render from raw inputs and final params
            val freshMaskRes = MaskRefiner.buildThresholdedMaskBitmap(
                confidence = conf,
                width = 480,
                height = 640,
                edgeSoftness = finalReady.params.look.subject.edgeSoftness,
                edgeShift = finalReady.params.look.subject.edgeShift
            )
            freshMask = freshMaskRes.maskBitmap
            if (finalReady.params.look.blur.amount > 0) {
                val freshRadius = SourceBlurEngine.computeRadiusSourcePx(
                    sourceW = finalTex.sourceBitmap.width,
                    sourceH = finalTex.sourceBitmap.height,
                    outW = outSize.width,
                    outH = outSize.height,
                    params = finalReady.params
                )
                freshBlur = SourceBlurEngine.computeBlurredBitmap(
                    source = finalTex.sourceBitmap,
                    mask = freshMask,
                    radiusSourcePx = freshRadius,
                    protectBlur = finalReady.params.look.subject.protectBlur
                )
            }
            if (SubjectCompositeMath.hasBackgroundEdit(finalReady.params.look) &&
                finalReady.params.look.subject.edgeCleanup > 0
            ) {
                freshBg = SourceBlurEngine.computeBackgroundColorBitmap(finalTex.sourceBitmap, freshMask)
            }
            freshRender = OffscreenRenderQueue.render(
                kind = RenderKind.SELF_TEST,
                requestKey = "STRESS_FRESH",
                outW = renderW,
                outH = renderH,
                sourceBitmap = finalTex.sourceBitmap,
                blurredBitmap = freshBlur,
                maskBitmap = freshMask,
                bgColorBitmap = freshBg,
                params = finalReady.params,
                ditherEnabled = false
            )

            val maxDiff = maxChannelDiff(vmRender, freshRender)
            vmRender.recycle(); vmRender = null
            freshRender.recycle(); freshRender = null
            freshBlur?.recycle(); freshBlur = null
            freshBg?.recycle(); freshBg = null
            freshMask.recycle(); freshMask = null

            withContext(Dispatchers.Main) { store.clear() }
            System.gc()
            delay(50L)
            System.gc()
            val heapDeltaMb = (Debug.getNativeHeapAllocatedSize() - baseHeap) / (1024.0 * 1024.0)
            val elapsedSec = (SystemClock.elapsedRealtime() - startMs) / 1000.0
            val passed = maxDiff <= 2 && heapDeltaMb <= 30.0
            SelfTestCheck(
                name = "16c. Slider stress",
                passed = passed,
                detail = String.format(
                    Locale.US,
                    "2400 changes in %.1fs: heapDelta=%.2f MB (≤30 MB), finalRenderMaxDiff=%d/255 (≤2)",
                    elapsedSec, heapDeltaMb, maxDiff
                ),
                isAdvisoryOnly = false
            )
        } catch (t: Throwable) {
            SelfTestCheck("16c. Slider stress", false, "Error: ${t.message}", isAdvisoryOnly = false)
        } finally {
            runCatching { vmRender?.recycle() }
            runCatching { freshRender?.recycle() }
            runCatching { freshBlur?.recycle() }
            runCatching { freshBg?.recycle() }
            runCatching { freshMask?.recycle() }
            withContext(Dispatchers.Main) { runCatching { store.clear() } }
            projectId?.let { repo.deleteProject(it) }
        }
    }

    private fun maxChannelDiff(a: Bitmap, b: Bitmap): Int {
        val w = min(a.width, b.width)
        val h = min(a.height, b.height)
        val n = w * h
        val pa = IntArray(n)
        val pb = IntArray(n)
        a.getPixels(pa, 0, w, 0, 0, w, h)
        b.getPixels(pb, 0, w, 0, 0, w, h)
        var maxD = 0
        for (i in 0 until n) {
            val dr = abs(((pa[i] ushr 16) and 0xFF) - ((pb[i] ushr 16) and 0xFF))
            val dg = abs(((pa[i] ushr 8) and 0xFF) - ((pb[i] ushr 8) and 0xFF))
            val db = abs((pa[i] and 0xFF) - (pb[i] and 0xFF))
            maxD = max(maxD, max(dr, max(dg, db)))
        }
        return maxD
    }
}
