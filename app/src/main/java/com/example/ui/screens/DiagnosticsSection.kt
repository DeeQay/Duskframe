package com.example.ui.screens

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.Rect
import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Printer
import android.view.FrameMetrics
import android.view.PixelCopy
import android.view.Window
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ManageSearch
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.BuildConfig
import com.example.R
import com.example.diagnostics.CrashSummary
import com.example.diagnostics.DiagnosticsModels
import com.example.diagnostics.DiagnosticsProgress
import com.example.diagnostics.PhotoAnalysisResult
import com.example.diagnostics.PreviewCaptureHost
import com.example.diagnostics.SelfTestCheck
import com.example.diagnostics.SweepFrameRuntimeInfo
import com.example.diagnostics.SweepFrameSample
import com.example.diagnostics.SweepInstrumentationCounters
import com.example.diagnostics.SweepJobTracker
import com.example.diagnostics.SweepPerfStats
import com.example.diagnostics.SweepSlowMessage
import com.example.diagnostics.SweepWarmupTracker
import com.example.math.SizeInt
import com.example.model.EditParams
import com.example.ui.EditorScreenState
import com.example.ui.EditorTab
import com.example.ui.PreviewTextures
import com.example.ui.components.EditorTabActions
import com.example.ui.components.EditorTabBody
import com.example.ui.components.PreviewCanvas
import com.example.ui.theme.CoralError
import com.example.ui.theme.EmeraldPass
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.math.roundToInt

data class ActivePreviewProbe(
    val textures: PreviewTextures,
    val params: EditParams,
    val sourceW: Int,
    val sourceH: Int,
    val screenSize: SizeInt,
    val ditherEnabled: Boolean,
    val generation: Int = 0,
    val showAdjustPanel: Boolean = false
)

class ComposePreviewCaptureHost(
    private val context: Context,
    private val onProbeChanged: (ActivePreviewProbe?) -> Unit
) : PreviewCaptureHost {

    @Volatile
    var boundsInWindow: Rect? = null

    val brightnessCallbackRef = AtomicReference<((Int) -> Unit)?>(null)

    private fun findWindow(): Window? {
        var cur: Context? = context
        while (cur is ContextWrapper) {
            if (cur is Activity) return cur.window
            cur = cur.baseContext
        }
        return null
    }

    override suspend fun renderAndCapturePreview(
        textures: PreviewTextures,
        params: EditParams,
        sourceW: Int,
        sourceH: Int,
        screenSize: SizeInt,
        ditherEnabled: Boolean
    ): Bitmap = withContext(AndroidUiDispatcher.Main) {
        boundsInWindow = null
        onProbeChanged(
            ActivePreviewProbe(
                textures = textures,
                params = params,
                sourceW = sourceW,
                sourceH = sourceH,
                screenSize = screenSize,
                ditherEnabled = ditherEnabled,
                generation = System.nanoTime().toInt()
            )
        )
        try {
            var waitFrames = 0
            while ((boundsInWindow == null || (boundsInWindow?.width() ?: 0) <= 0) && waitFrames < 10) {
                withFrameNanos { }
                waitFrames++
            }
            repeat(4) { withFrameNanos { } }
            val window = findWindow()
            val rect = boundsInWindow
            if (window == null || rect == null || rect.width() <= 0 || rect.height() <= 0) {
                throw IllegalStateException("GPU Preview surface window/bounds unavailable")
            }
            val dst = Bitmap.createBitmap(
                rect.width(),
                rect.height(),
                Bitmap.Config.ARGB_8888,
                false,
                ColorSpace.get(ColorSpace.Named.SRGB)
            )
            val copyResult = withTimeoutOrNull(1500L) {
                suspendCancellableCoroutine<Int> { cont ->
                    PixelCopy.request(
                        window,
                        rect,
                        dst,
                        { res -> if (cont.isActive) cont.resume(res) },
                        Handler(Looper.getMainLooper())
                    )
                }
            } ?: run {
                dst.recycle()
                throw IllegalStateException("PixelCopy timed out")
            }
            if (copyResult != PixelCopy.SUCCESS) {
                dst.recycle()
                throw IllegalStateException("PixelCopy failed with code $copyResult")
            }
            if (dst.width != screenSize.width || dst.height != screenSize.height) {
                val scaled = Bitmap.createScaledBitmap(dst, screenSize.width, screenSize.height, true)
                dst.recycle()
                scaled
            } else {
                dst
            }
        } finally {
            onProbeChanged(null)
        }
    }

    override suspend fun measureFrameMetricsSweep(
        textures: PreviewTextures,
        baseParams: EditParams,
        sourceW: Int,
        sourceH: Int,
        screenSize: SizeInt,
        frameCount: Int,
        onProgress: (Float) -> Unit
    ): List<Float> = measureFrameMetricsSweepDetailed(
        textures = textures,
        baseParams = baseParams,
        sourceW = sourceW,
        sourceH = sourceH,
        screenSize = screenSize,
        frameCount = frameCount,
        onProgress = onProgress
    ).durationsMs

    override suspend fun measureFrameMetricsSweepDetailed(
        textures: PreviewTextures,
        baseParams: EditParams,
        sourceW: Int,
        sourceH: Int,
        screenSize: SizeInt,
        frameCount: Int,
        onProgress: (Float) -> Unit
    ): SweepPerfStats = measureProbeFramesDetailed(
        textures = textures,
        baseParams = baseParams,
        sourceW = sourceW,
        sourceH = sourceH,
        screenSize = screenSize,
        frameCount = frameCount,
        showAdjustPanel = false,
        onProgress = onProgress,
        driveWarmupFrame = { wIdx ->
            val wp = baseParams.copy(
                look = baseParams.look.copy(
                    vignette = baseParams.look.vignette.copy(size = 20 + (wIdx % 70)),
                    adjust = baseParams.look.adjust.copy(
                        image = baseParams.look.adjust.image.copy(brightness = ((wIdx * 3) % 100) - 50)
                    )
                )
            )
            onProbeChanged(
                ActivePreviewProbe(
                    textures = textures,
                    params = wp,
                    sourceW = sourceW,
                    sourceH = sourceH,
                    screenSize = screenSize,
                    ditherEnabled = true,
                    generation = -2 - wIdx
                )
            )
        },
        driveMeasuredFrame = { i ->
            val p = baseParams.copy(
                look = baseParams.look.copy(
                    vignette = baseParams.look.vignette.copy(size = 20 + (i % 70)),
                    adjust = baseParams.look.adjust.copy(
                        image = baseParams.look.adjust.image.copy(brightness = ((i * 3) % 100) - 50)
                    )
                )
            )
            onProbeChanged(
                ActivePreviewProbe(
                    textures = textures,
                    params = p,
                    sourceW = sourceW,
                    sourceH = sourceH,
                    screenSize = screenSize,
                    ditherEnabled = true,
                    generation = i
                )
            )
        }
    )

    override suspend fun measureLiveSliderDragDetailed(
        textures: PreviewTextures,
        baseParams: EditParams,
        sourceW: Int,
        sourceH: Int,
        screenSize: SizeInt,
        frameCount: Int,
        onProgress: (Float) -> Unit
    ): SweepPerfStats = measureProbeFramesDetailed(
        textures = textures,
        baseParams = baseParams,
        sourceW = sourceW,
        sourceH = sourceH,
        screenSize = screenSize,
        frameCount = frameCount,
        showAdjustPanel = true,
        onProgress = onProgress,
        awaitProbeReady = {
            var waits = 0
            while (brightnessCallbackRef.get() == null && waits < 10) {
                withFrameNanos { }
                waits++
            }
        },
        driveWarmupFrame = { wIdx ->
            brightnessCallbackRef.get()?.invoke(((wIdx * 3) % 201) - 100)
        },
        driveMeasuredFrame = { i ->
            brightnessCallbackRef.get()?.invoke(((i * 3) % 201) - 100)
        },
        onProbeTeardown = {
            brightnessCallbackRef.set(null)
        }
    )

    private suspend fun measureProbeFramesDetailed(
        textures: PreviewTextures,
        baseParams: EditParams,
        sourceW: Int,
        sourceH: Int,
        screenSize: SizeInt,
        frameCount: Int,
        showAdjustPanel: Boolean,
        onProgress: (Float) -> Unit,
        awaitProbeReady: suspend () -> Unit = {},
        driveWarmupFrame: (Int) -> Unit,
        driveMeasuredFrame: (Int) -> Unit,
        onProbeTeardown: () -> Unit = {}
    ): SweepPerfStats = withContext(AndroidUiDispatcher.Main) {
        val window = findWindow() ?: return@withContext SweepPerfStats(emptyList())
        val refreshHz = runCatching {
            window.decorView.display?.refreshRate ?: context.display.refreshRate
        }.getOrDefault(60f)
        val windowStartNs = if (SweepJobTracker.active) {
            SweepJobTracker.windowStartNs
        } else {
            val now = System.nanoTime()
            SweepJobTracker.startWindow(now)
            now
        }
        val a11yManager = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        val accessibilityEnabled = runCatching { a11yManager?.isEnabled ?: false }.getOrDefault(false)
        val touchExplorationEnabled = runCatching { a11yManager?.isTouchExplorationEnabled ?: false }.getOrDefault(false)
        val enabledAccessibilityServices = runCatching {
            a11yManager?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                ?.mapNotNull { info ->
                    info.resolveInfo?.serviceInfo?.packageName
                        ?: info.id?.substringBefore('/')
                }
                ?.filter { it.isNotBlank() }
                ?.distinct()
                ?: emptyList()
        }.getOrDefault(emptyList())

        val samples = mutableListOf<SweepFrameSample>()
        val loopIntervalsMs = mutableListOf<Float>()
        val slowMessages = mutableListOf<SweepSlowMessage>()
        val preFrame0Messages = mutableListOf<SweepSlowMessage>()
        val frameRuntimeInfo = mutableListOf<SweepFrameRuntimeInfo>()
        var prevVsyncNs = 0L
        var sampleCounter = 0
        var currentPhaseIdx = -2 // -2=pre-probe, -1=warmup, 0..frameCount-1=measured sweep, frameCount=trailing
        val collectingMeasured = AtomicBoolean(false)
        val measuredStartVsyncNs = AtomicLong(0L)
        var a11yDelegateTotalMs = 0f
        var a11yDelegateCount = 0

        startAllocCountingSafe()
        var gcCountBefore = readRuntimeStatLong("art.gc.gc-count")
        var blkGcBefore = readRuntimeStatLong("art.gc.blocking-gc-count")
        var gcTimeBefore = readRuntimeStatLong("art.gc.gc-time")
        var blkGcTimeBefore = readRuntimeStatLong("art.gc.blocking-gc-time")
        var bytesBefore = readRuntimeStatLong("art.gc.bytes-allocated")

        val looperPrinter = object : Printer {
            private var inMessage = false
            private var msgStartNs = 0L
            private var msgStartGc = 0L
            private var msgStartBlkGc = 0L
            private var msgPhaseIdx = -2
            private var msgHeader = ""

            override fun println(x: String?) {
                if (x == null) return
                if (x.startsWith(">>>>> Dispatching to ")) {
                    inMessage = true
                    msgStartNs = System.nanoTime()
                    msgStartGc = readRuntimeStatLong("art.gc.gc-count")
                    msgStartBlkGc = readRuntimeStatLong("art.gc.blocking-gc-count")
                    msgPhaseIdx = currentPhaseIdx
                    msgHeader = x
                } else if (inMessage && x.startsWith("<<<<< Finished")) {
                    inMessage = false
                    val nowNs = System.nanoTime()
                    val durMs = (nowNs - msgStartNs) / 1_000_000f
                    if (msgPhaseIdx in 0 until frameCount &&
                        msgHeader.contains("AndroidComposeViewAccessibilityDelegateCompat")
                    ) {
                        a11yDelegateTotalMs += durMs
                        a11yDelegateCount++
                    }
                    val needSlow = durMs > 4f && msgPhaseIdx in 0 until frameCount
                    val needPre0 = (msgPhaseIdx < 0 || (msgPhaseIdx == 0 && (msgStartNs - windowStartNs) < 260_000_000L)) &&
                        durMs >= 0.5f && preFrame0Messages.size < 40
                    if (needSlow || needPre0) {
                        val gcEnd = readRuntimeStatLong("art.gc.gc-count")
                        val blkGcEnd = readRuntimeStatLong("art.gc.blocking-gc-count")
                        val item = SweepSlowMessage(
                            frameIndex = msgPhaseIdx,
                            relStartMs = (msgStartNs - windowStartNs) / 1_000_000f,
                            durationMs = durMs,
                            gcDelta = (gcEnd - msgStartGc).coerceAtLeast(0L),
                            blockingGcDelta = (blkGcEnd - msgStartBlkGc).coerceAtLeast(0L),
                            target = parseLooperTarget(msgHeader)
                        )
                        if (needSlow && slowMessages.size < 80) {
                            slowMessages += item
                        }
                        if (needPre0) {
                            preFrame0Messages += item
                        }
                    }
                }
            }
        }

        val metricsThread = HandlerThread("VW-FrameMetrics").apply { start() }
        val metricsHandler = Handler(metricsThread.looper)
        val listener = Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
            if (!collectingMeasured.get()) return@OnFrameMetricsAvailableListener
            val totalNs = metrics.getMetric(FrameMetrics.TOTAL_DURATION)
            if (totalNs > 0L) {
                val vsyncNs = metrics.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP).let {
                    if (it > 0L) it else metrics.getMetric(FrameMetrics.VSYNC_TIMESTAMP)
                }
                val startVsync = measuredStartVsyncNs.get()
                if (vsyncNs > 0L && startVsync > 0L && vsyncNs <= startVsync) {
                    return@OnFrameMetricsAvailableListener
                }
                val nowNs = System.nanoTime()
                val unknownDelayNs = metrics.getMetric(FrameMetrics.UNKNOWN_DELAY_DURATION).coerceAtLeast(0L)
                val inputNs = metrics.getMetric(FrameMetrics.INPUT_HANDLING_DURATION).coerceAtLeast(0L)
                val animNs = metrics.getMetric(FrameMetrics.ANIMATION_DURATION).coerceAtLeast(0L)
                val layoutNs = metrics.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION).coerceAtLeast(0L)
                val drawNs = metrics.getMetric(FrameMetrics.DRAW_DURATION).coerceAtLeast(0L)
                val syncNs = metrics.getMetric(FrameMetrics.SYNC_DURATION).coerceAtLeast(0L)
                val cmdNs = metrics.getMetric(FrameMetrics.COMMAND_ISSUE_DURATION).coerceAtLeast(0L)
                val swapNs = metrics.getMetric(FrameMetrics.SWAP_BUFFERS_DURATION).coerceAtLeast(0L)
                val gpuNs = metrics.getMetric(FrameMetrics.GPU_DURATION).coerceAtLeast(0L)
                val cbGc = readRuntimeStatLong("art.gc.gc-count")
                val cbBlkGc = readRuntimeStatLong("art.gc.blocking-gc-count")
                val intendedRelMs = if (vsyncNs > 0L) (vsyncNs - windowStartNs) / 1_000_000f else 0f
                val cbRelMs = (nowNs - windowStartNs) / 1_000_000f
                synchronized(samples) {
                    if (sampleCounter >= frameCount) return@synchronized
                    val idx = sampleCounter++
                    val intervalMs = if (prevVsyncNs > 0L && vsyncNs > prevVsyncNs) {
                        (vsyncNs - prevVsyncNs) / 1_000_000f
                    } else {
                        0f
                    }
                    if (vsyncNs > 0L) {
                        prevVsyncNs = vsyncNs
                    }
                    samples += SweepFrameSample(
                        frameIndex = idx,
                        totalMs = totalNs / 1_000_000f,
                        intervalMs = intervalMs,
                        unknownDelayMs = unknownDelayNs / 1_000_000f,
                        inputMs = inputNs / 1_000_000f,
                        animationMs = animNs / 1_000_000f,
                        layoutMeasureMs = layoutNs / 1_000_000f,
                        drawMs = drawNs / 1_000_000f,
                        syncMs = syncNs / 1_000_000f,
                        commandIssueMs = cmdNs / 1_000_000f,
                        swapBuffersMs = swapNs / 1_000_000f,
                        gpuMs = gpuNs / 1_000_000f,
                        intendedVsyncRelMs = intendedRelMs,
                        cbRelMs = cbRelMs,
                        cbGcCount = cbGc,
                        cbBlockingGcCount = cbBlkGc
                    )
                }
            }
        }

        fun captureRuntimeSlice(
            idx: Int,
            t0Ns: Long,
            alloc0: Int,
            bytes0: Long,
            gc0: Long,
            blkGc0: Long
        ) {
            val t1Ns = System.nanoTime()
            val alloc1 = threadAllocCountSafe()
            val bytes1 = readRuntimeStatLong("art.gc.bytes-allocated")
            val gc1 = readRuntimeStatLong("art.gc.gc-count")
            val blkGc1 = readRuntimeStatLong("art.gc.blocking-gc-count")
            val allocDelta = if (alloc0 >= 0 && alloc1 >= alloc0) alloc1 - alloc0 else -1
            val kbDelta = if (bytes1 >= bytes0) (bytes1 - bytes0) / 1024f else -1f
            frameRuntimeInfo += SweepFrameRuntimeInfo(
                frameIndex = idx,
                startRelMs = (t0Ns - windowStartNs) / 1_000_000f,
                endRelMs = (t1Ns - windowStartNs) / 1_000_000f,
                allocDelta = allocDelta,
                bytesAllocatedKb = kbDelta,
                gcDelta = (gc1 - gc0).coerceAtLeast(0L),
                blockingGcDelta = (blkGc1 - blkGc0).coerceAtLeast(0L)
            )
        }

        Looper.getMainLooper().setMessageLogging(looperPrinter)
        window.addOnFrameMetricsAvailableListener(listener, metricsHandler)
        SweepInstrumentationCounters.reset()
        val warmupTracker = SweepWarmupTracker(refreshHz)
        var warmupDurationMs = 0f
        var gcCountAfter = gcCountBefore
        var blkGcAfter = blkGcBefore
        var gcTimeAfter = gcTimeBefore
        var blkGcTimeAfter = blkGcTimeBefore
        var totalBytesKb = 0f
        try {
            SweepJobTracker.track("diagnostics.onProgress") {
                onProgress(0f)
            }
            val probeInitT0 = System.nanoTime()
            val probeInitAlloc0 = threadAllocCountSafe()
            val probeInitBytes0 = readRuntimeStatLong("art.gc.bytes-allocated")
            val probeInitGc0 = readRuntimeStatLong("art.gc.gc-count")
            val probeInitBlk0 = readRuntimeStatLong("art.gc.blocking-gc-count")
            SweepJobTracker.track("sweep.probeInit") {
                onProbeChanged(
                    ActivePreviewProbe(
                        textures = textures,
                        params = baseParams,
                        sourceW = sourceW,
                        sourceH = sourceH,
                        screenSize = screenSize,
                        ditherEnabled = true,
                        generation = -1,
                        showAdjustPanel = showAdjustPanel
                    )
                )
            }
            awaitProbeReady()
            captureRuntimeSlice(-2, probeInitT0, probeInitAlloc0, probeInitBytes0, probeInitGc0, probeInitBlk0)

            // Warmup: drive the same sweep until 10 consecutive frames <= 1.5x refresh interval (cap 60).
            currentPhaseIdx = -1
            val warmupStartNs = System.nanoTime()
            var prevFrameNanos = 0L
            while (warmupTracker.shouldContinue()) {
                val wIdx = warmupTracker.framesRun
                driveWarmupFrame(wIdx)
                val frameNanos = withFrameNanos { it }
                val intervalMs = if (prevFrameNanos > 0L && frameNanos > prevFrameNanos) {
                    (frameNanos - prevFrameNanos) / 1_000_000f
                } else {
                    0f
                }
                prevFrameNanos = frameNanos
                warmupTracker.recordInterval(intervalMs)
            }
            warmupDurationMs = (System.nanoTime() - warmupStartNs) / 1_000_000f
            captureRuntimeSlice(-1, warmupStartNs, -1, bytesBefore, gcCountBefore, blkGcBefore)

            // Reset measured-window baselines cleanly before the exact frameCount measured frames.
            measuredStartVsyncNs.set(prevFrameNanos)
            gcCountBefore = readRuntimeStatLong("art.gc.gc-count")
            blkGcBefore = readRuntimeStatLong("art.gc.blocking-gc-count")
            gcTimeBefore = readRuntimeStatLong("art.gc.gc-time")
            blkGcTimeBefore = readRuntimeStatLong("art.gc.blocking-gc-time")
            bytesBefore = readRuntimeStatLong("art.gc.bytes-allocated")
            a11yDelegateTotalMs = 0f
            a11yDelegateCount = 0
            SweepInstrumentationCounters.reset()
            SweepInstrumentationCounters.active = true
            collectingMeasured.set(true)

            for (i in 0 until frameCount) {
                currentPhaseIdx = i
                val iterT0 = System.nanoTime()
                val iterAlloc0 = threadAllocCountSafe()
                val iterBytes0 = readRuntimeStatLong("art.gc.bytes-allocated")
                val iterGc0 = readRuntimeStatLong("art.gc.gc-count")
                val iterBlk0 = readRuntimeStatLong("art.gc.blocking-gc-count")
                driveMeasuredFrame(i)
                val frameNanos = withFrameNanos { it }
                if (prevFrameNanos > 0L && frameNanos > prevFrameNanos) {
                    loopIntervalsMs += (frameNanos - prevFrameNanos) / 1_000_000f
                }
                prevFrameNanos = frameNanos
                captureRuntimeSlice(i, iterT0, iterAlloc0, iterBytes0, iterGc0, iterBlk0)
            }
            currentPhaseIdx = frameCount
            repeat(4) { withFrameNanos { } }
        } finally {
            collectingMeasured.set(false)
            gcCountAfter = readRuntimeStatLong("art.gc.gc-count")
            blkGcAfter = readRuntimeStatLong("art.gc.blocking-gc-count")
            gcTimeAfter = readRuntimeStatLong("art.gc.gc-time")
            blkGcTimeAfter = readRuntimeStatLong("art.gc.blocking-gc-time")
            val bytesAfter = readRuntimeStatLong("art.gc.bytes-allocated")
            totalBytesKb = ((bytesAfter - bytesBefore).coerceAtLeast(0L)) / 1024f
            Looper.getMainLooper().setMessageLogging(null)
            stopAllocCountingSafe()
            SweepInstrumentationCounters.active = false
            runCatching { window.removeOnFrameMetricsAvailableListener(listener) }
            metricsThread.quitSafely()
            runCatching { metricsThread.join(200L) }
            onProbeTeardown()
            onProbeChanged(null)
        }
        SweepJobTracker.track("diagnostics.onProgress") {
            onProgress(1f)
        }
        val jobEvents = SweepJobTracker.stopAndSnapshot()
        val snapshot = synchronized(samples) { samples.toList() }
        SweepPerfStats(
            durationsMs = snapshot.map { it.totalMs },
            samples = snapshot,
            loopIntervalsMs = loopIntervalsMs.toList(),
            displayRefreshHz = refreshHz,
            editorScreenRecompositions = SweepInstrumentationCounters.editorScreenRecompositions.get(),
            previewCanvasRecompositions = SweepInstrumentationCounters.previewCanvasRecompositions.get(),
            settingsScreenRecompositions = SweepInstrumentationCounters.settingsScreenRecompositions.get(),
            diagnosticsCardRecompositions = SweepInstrumentationCounters.diagnosticsCardRecompositions.get(),
            slowMessages = slowMessages.toList(),
            preFrame0Messages = preFrame0Messages.toList(),
            jobEvents = jobEvents,
            frameRuntimeInfo = frameRuntimeInfo.toList(),
            gcCountBefore = gcCountBefore,
            gcCountAfter = gcCountAfter,
            blockingGcCountBefore = blkGcBefore,
            blockingGcCountAfter = blkGcAfter,
            gcTimeMsBefore = gcTimeBefore,
            gcTimeMsAfter = gcTimeAfter,
            blockingGcTimeMsBefore = blkGcTimeBefore,
            blockingGcTimeMsAfter = blkGcTimeAfter,
            totalBytesAllocatedKb = totalBytesKb,
            warmupDurationMs = warmupDurationMs,
            warmupFrames = warmupTracker.framesRun,
            warmupStable = warmupTracker.isStable,
            accessibilityEnabled = accessibilityEnabled,
            touchExplorationEnabled = touchExplorationEnabled,
            enabledAccessibilityServices = enabledAccessibilityServices,
            a11yDelegateTotalMs = a11yDelegateTotalMs,
            a11yDelegateCount = a11yDelegateCount
        )
    }
}

private fun readRuntimeStatLong(key: String): Long {
    return runCatching { Debug.getRuntimeStat(key)?.toLongOrNull() ?: 0L }.getOrDefault(0L)
}

@Suppress("DEPRECATION")
private fun startAllocCountingSafe() {
    runCatching { Debug.startAllocCounting() }
}

@Suppress("DEPRECATION")
private fun stopAllocCountingSafe() {
    runCatching { Debug.stopAllocCounting() }
}

@Suppress("DEPRECATION")
private fun threadAllocCountSafe(): Int {
    return runCatching { Debug.getThreadAllocCount() }.getOrDefault(-1)
}

internal fun parseLooperTarget(msg: String): String {
    if (msg.isEmpty()) return "unknown"
    val openParen = msg.indexOf('(')
    val closeParen = if (openParen >= 0) msg.indexOf(')', openParen + 1) else -1
    val handlerName = if (openParen >= 0 && closeParen > openParen) {
        val raw = msg.substring(openParen + 1, closeParen)
        raw.substringAfterLast('.')
    } else {
        msg.removePrefix(">>>>> Dispatching to ").take(40)
    }
    val closeBrace = if (closeParen >= 0) msg.indexOf("} ", closeParen) else -1
    val lastColon = msg.lastIndexOf(": ")
    val cbRaw = if (closeBrace >= 0 && lastColon > closeBrace + 2) {
        msg.substring(closeBrace + 2, lastColon).trim()
    } else {
        ""
    }
    val cbName = if (cbRaw.isNotEmpty() && cbRaw != "null") {
        cbRaw.substringBefore('@').substringAfterLast('.')
    } else {
        ""
    }
    val what = if (lastColon >= 0 && lastColon + 2 < msg.length) {
        msg.substring(lastColon + 2).trim()
    } else {
        ""
    }
    return buildString {
        append(handlerName)
        if (cbName.isNotEmpty()) {
            append("->")
            append(cbName)
        }
        if (what.isNotEmpty()) {
            append('#')
            append(what)
        }
    }
}

@Composable
fun DiagnosticsCard(
    selfTestResults: List<SelfTestCheck>,
    perfTestResults: List<SelfTestCheck>,
    isRunningDiagnostics: Boolean,
    diagnosticsProgress: DiagnosticsProgress?,
    isAnalyzingPhoto: Boolean,
    photoAnalysis: PhotoAnalysisResult?,
    lastCrash: CrashSummary? = null,
    onCopyCrashLog: () -> Unit = {},
    onClearCrashLog: () -> Unit = {},
    onTestCrash: () -> Unit = {},
    onRunDiagnostics: () -> Unit,
    onCopyReport: () -> Unit,
    onAnalyzePhoto: () -> Unit,
    onCloseAnalysis: () -> Unit,
    onLoadSynthetic: () -> Unit
) {
    androidx.compose.runtime.SideEffect {
        if (SweepInstrumentationCounters.active) {
            SweepInstrumentationCounters.diagnosticsCardRecompositions.incrementAndGet()
        }
    }
    Card(
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.diagnostics_title),
                style = MaterialTheme.typography.titleMedium
            )

            lastCrash?.let { crash ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().testTag("last_crash_card")
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.last_crash_title),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.error
                        )
                        Text(
                            text = "${crash.time} • ${crash.exceptionType}",
                            style = MaterialTheme.typography.labelMedium
                        )
                        Text(
                            text = crash.firstLines,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 4,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = onCopyCrashLog,
                                modifier = Modifier.weight(1f).testTag("btn_copy_crash_log")
                            ) {
                                Text(stringResource(R.string.copy_crash_log))
                            }
                            OutlinedButton(
                                onClick = onClearCrashLog,
                                modifier = Modifier.weight(1f).testTag("btn_clear_crash_log")
                            ) {
                                Text(stringResource(R.string.clear))
                            }
                        }
                    }
                }
            }

            Button(
                onClick = onRunDiagnostics,
                enabled = !isRunningDiagnostics,
                modifier = Modifier.fillMaxWidth().testTag("btn_run_diagnostics")
            ) {
                if (isRunningDiagnostics) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Default.Build, contentDescription = null, modifier = Modifier.size(16.dp))
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    if (isRunningDiagnostics) {
                        stringResource(R.string.running_diagnostics_pct, diagnosticsProgress?.percent ?: 0)
                    } else {
                        stringResource(R.string.run_diagnostics)
                    }
                )
            }

            if (isRunningDiagnostics && diagnosticsProgress != null) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    LinearProgressIndicator(
                        progress = { diagnosticsProgress.fraction.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().testTag("diagnostics_progress_bar")
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = diagnosticsProgress.currentStep,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f).padding(end = 8.dp)
                        )
                        Text(
                            text = "${diagnosticsProgress.percent}% (${diagnosticsProgress.completedChecks}/${diagnosticsProgress.totalChecks})",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.testTag("diagnostics_progress_text")
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onCopyReport,
                    enabled = !isRunningDiagnostics,
                    modifier = Modifier.weight(1f).testTag("btn_copy_report")
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.copy_report))
                }

                OutlinedButton(
                    onClick = onAnalyzePhoto,
                    enabled = !isAnalyzingPhoto,
                    modifier = Modifier.weight(1f).testTag("btn_analyze_photo")
                ) {
                    if (isAnalyzingPhoto) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.AutoMirrored.Filled.ManageSearch, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (isAnalyzingPhoto) stringResource(R.string.analyzing_photo)
                        else stringResource(R.string.analyze_photo)
                    )
                }
            }

            OutlinedButton(
                onClick = onLoadSynthetic,
                modifier = Modifier.fillMaxWidth().testTag("btn_load_synthetic")
            ) {
                Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.load_synthetic_photo))
            }

            if (BuildConfig.DEBUG) {
                OutlinedButton(
                    onClick = onTestCrash,
                    modifier = Modifier.fillMaxWidth().testTag("btn_test_crash")
                ) {
                    Icon(Icons.Default.Error, contentDescription = null, tint = CoralError, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.test_crash), color = CoralError)
                }
            }

            photoAnalysis?.let { result ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().testTag("photo_analysis_card")
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(stringResource(R.string.analyze_photo), style = MaterialTheme.typography.titleSmall)
                            IconButton(onClick = onCloseAnalysis, modifier = Modifier.size(32.dp)) {
                                Icon(Icons.Default.Close, contentDescription = stringResource(R.string.close))
                            }
                        }
                        if (!result.annotatedBitmap.isRecycled) {
                            Image(
                                bitmap = result.annotatedBitmap.asImageBitmap(),
                                contentDescription = stringResource(R.string.analyze_photo),
                                contentScale = ContentScale.Fit,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(
                                        result.annotatedBitmap.width.toFloat() /
                                            result.annotatedBitmap.height.toFloat().coerceAtLeast(1f)
                                    )
                                    .clip(RoundedCornerShape(8.dp))
                            )
                        }
                        Text(result.summary, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            if (selfTestResults.isNotEmpty() || perfTestResults.isNotEmpty()) {
                val allNonAdvisory = (selfTestResults + perfTestResults).filter { !it.isAdvisoryOnly }
                val totalPass = allNonAdvisory.count { it.passed }
                val funcPass = selfTestResults.count { it.passed }
                val summaryHeader = when {
                    isRunningDiagnostics ->
                        "Diagnostics Report (${selfTestResults.size + perfTestResults.size} completed…)"
                    perfTestResults.isEmpty() ->
                        "Diagnostics Report — $funcPass/${selfTestResults.size} PASS"
                    DiagnosticsModels.isEmulator() ->
                        "Diagnostics Report — Functional $funcPass/${selfTestResults.size} PASS • Perf Advisory"
                    else ->
                        "Diagnostics Report — $totalPass/${allNonAdvisory.size} PASS"
                }

                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth().testTag("diagnostics_results")
                ) {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
                    Text(
                        text = summaryHeader,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary
                    )

                    if (selfTestResults.isNotEmpty()) {
                        Text(
                            text = "Functional Self-Tests ($funcPass/${selfTestResults.size} PASS)",
                            style = MaterialTheme.typography.labelLarge
                        )
                        Column(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.testTag("self_test_results")
                        ) {
                            selfTestResults.forEach { check -> CheckRow(check) }
                        }
                    }

                    if (perfTestResults.isNotEmpty()) {
                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                        val perfNonAdv = perfTestResults.filter { !it.isAdvisoryOnly }
                        val perfPass = perfNonAdv.count { it.passed }
                        val perfHeader = if (DiagnosticsModels.isEmulator()) {
                            "Performance & Stress Tests (Emulator Advisory)"
                        } else {
                            "Performance & Stress Tests ($perfPass/${perfNonAdv.size} PASS)"
                        }
                        Text(
                            text = perfHeader,
                            style = MaterialTheme.typography.labelLarge
                        )
                        Column(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.testTag("perf_test_results")
                        ) {
                            perfTestResults.forEach { check -> CheckRow(check) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CheckRow(check: SelfTestCheck) {
    val icon = when {
        check.isAdvisoryOnly -> Icons.Default.Info
        check.passed -> Icons.Default.CheckCircle
        else -> Icons.Default.Error
    }
    val tint = when {
        check.isAdvisoryOnly -> MaterialTheme.colorScheme.primary
        check.passed -> EmeraldPass
        else -> CoralError
    }
    val label = when {
        check.isAdvisoryOnly -> stringResource(R.string.info_status)
        check.passed -> stringResource(R.string.pass)
        else -> stringResource(R.string.fail)
    }
    val newlineIdx = check.detail.indexOf('\n')
    val summaryText = if (newlineIdx >= 0) check.detail.substring(0, newlineIdx) else check.detail
    val detailsText = if (newlineIdx >= 0) check.detail.substring(newlineIdx + 1) else null
    var detailsExpanded by remember(check.name, check.detail) { mutableStateOf(false) }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(20.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(check.name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                Text(label, style = MaterialTheme.typography.labelSmall, color = tint)
            }
            Text(
                text = summaryText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (detailsText != null) {
                val tagSuffix = check.name.substringBefore('.').trim()
                TextButton(
                    onClick = { detailsExpanded = !detailsExpanded },
                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("btn_details_$tagSuffix")
                ) {
                    Text(
                        text = stringResource(R.string.details),
                        style = MaterialTheme.typography.labelMedium
                    )
                    Icon(
                        imageVector = Icons.Default.ExpandMore,
                        contentDescription = stringResource(
                            if (detailsExpanded) R.string.sheet_action_collapse else R.string.sheet_action_expand
                        ),
                        modifier = Modifier
                            .size(18.dp)
                            .rotate(if (detailsExpanded) 180f else 0f)
                    )
                }
                if (detailsExpanded) {
                    Text(
                        text = detailsText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("details_body_$tagSuffix")
                    )
                }
            }
        }
    }
}

@Composable
fun LivePreviewProbeOverlay(
    probe: ActivePreviewProbe,
    onBrightnessCallbackChanged: (((Int) -> Unit)?) -> Unit = {},
    onBoundsChanged: (Rect) -> Unit
) {
    val density = LocalDensity.current
    val wDp = with(density) { probe.screenSize.width.toDp() }
    val hDp = with(density) { probe.screenSize.height.toDp() }
    Surface(
        tonalElevation = 8.dp,
        shape = RectangleShape,
        modifier = Modifier.padding(16.dp)
    ) {
        if (probe.showAdjustPanel) {
            var sliderState by remember(probe.textures, probe.sourceW, probe.sourceH, probe.screenSize) {
                mutableStateOf(
                    EditorScreenState.Ready(
                        projectId = "diag_15e_probe",
                        sourceWidth = probe.sourceW,
                        sourceHeight = probe.sourceH,
                        screenSize = probe.screenSize,
                        activeTab = EditorTab.ADJUST,
                        params = probe.params,
                        lastAppliedPresetLook = probe.params.look,
                        activePresetId = null,
                        hapticsEnabled = false
                    )
                )
            }
            val actions = remember(probe.textures, probe.sourceW, probe.sourceH, probe.screenSize) {
                probeEditorTabActions(
                    onBrightnessLive = { value, target ->
                        val clamped = value.coerceIn(-100, 100)
                        sliderState = sliderState.copy(
                            params = sliderState.params.withLook(
                                sliderState.params.look.copy(
                                    adjust = sliderState.params.look.adjust.updateTarget(target) {
                                        it.copy(brightness = clamped)
                                    }
                                )
                            )
                        )
                    }
                )
            }
            androidx.compose.runtime.DisposableEffect(actions) {
                onBrightnessCallbackChanged { value ->
                    actions.onBrightnessLive(value, sliderState.activeAdjustTarget)
                }
                onDispose {
                    onBrightnessCallbackChanged(null)
                }
            }
            val probeParamsState = remember(probe.textures, probe.sourceW, probe.sourceH, probe.screenSize) {
                androidx.compose.runtime.derivedStateOf { sliderState.params }
            }
            val latestOnBoundsChanged by rememberUpdatedState(onBoundsChanged)
            val stableOnBoundsChanged = remember {
                { b: androidx.compose.ui.geometry.Rect ->
                    latestOnBoundsChanged(
                        Rect(
                            b.left.roundToInt(),
                            b.top.roundToInt(),
                            b.right.roundToInt(),
                            b.bottom.roundToInt()
                        )
                    )
                }
            }
            Column(modifier = Modifier.width(maxOf(wDp, 320.dp))) {
                Box(modifier = Modifier.size(wDp, hDp)) {
                    PreviewCanvas(
                        textures = probe.textures,
                        params = probe.params,
                        paramsState = probeParamsState,
                        sourceWidth = probe.sourceW,
                        sourceHeight = probe.sourceH,
                        screenSize = probe.screenSize,
                        activeTab = EditorTab.ADJUST,
                        compareOriginal = false,
                        showMaskOverlay = false,
                        isAdjustingStraighten = false,
                        ditherEnabled = probe.ditherEnabled,
                        canvasPadding = PaddingValues(0.dp),
                        frameCornerRadius = 0.dp,
                        onFrameBoundsChanged = stableOnBoundsChanged
                    )
                }
                Box(modifier = Modifier.fillMaxWidth().height(260.dp)) {
                    EditorTabBody(
                        state = sliderState,
                        actions = actions
                    )
                }
            }
        } else {
            Box(modifier = Modifier.size(wDp, hDp)) {
                PreviewCanvas(
                    textures = probe.textures,
                    params = probe.params,
                    sourceWidth = probe.sourceW,
                    sourceHeight = probe.sourceH,
                    screenSize = probe.screenSize,
                    activeTab = EditorTab.ADJUST,
                    compareOriginal = false,
                    showMaskOverlay = false,
                    isAdjustingStraighten = false,
                    ditherEnabled = probe.ditherEnabled,
                    canvasPadding = PaddingValues(0.dp),
                    frameCornerRadius = 0.dp,
                    onFrameBoundsChanged = { b ->
                        onBoundsChanged(
                            Rect(
                                b.left.roundToInt(),
                                b.top.roundToInt(),
                                b.right.roundToInt(),
                                b.bottom.roundToInt()
                            )
                        )
                    }
                )
            }
        }
    }
}

private fun probeEditorTabActions(
    onBrightnessLive: (Int, com.example.model.AdjustTarget) -> Unit
): EditorTabActions = EditorTabActions(
    onCommitGesture = { _, _ -> },
    onSelectAspect = {},
    onToggleOrientation = {},
    onZoomLive = {},
    onStraightenLive = {},
    onRotate90 = {},
    onFlipHorizontal = {},
    onSmartFit = {},
    onCenterCrop = {},
    onStraightenDraggingChange = {},
    onToggleVignetteEnabled = {},
    onSelectVignetteShape = {},
    onVignetteStrengthLive = {},
    onVignetteSizeLive = {},
    onVignetteFeatherLive = {},
    onVignetteRoundnessLive = {},
    onVignetteStretchLive = {},
    onCenterVignette = {},
    onVignetteOnFace = {},
    onVignetteColorDiscrete = {},
    onVignetteColorLive = {},
    onBlurAmountLive = {},
    onBlurLinkedChange = {},
    onBlurSizeLive = {},
    onBlurFeatherLive = {},
    onSelectAdjustTarget = {},
    onBrightnessLive = onBrightnessLive,
    onContrastLive = { _, _ -> },
    onShadowsLive = { _, _ -> },
    onHighlightsLive = { _, _ -> },
    onSaturationLive = { _, _ -> },
    onWarmthLive = { _, _ -> },
    onProtectVignetteChange = {},
    onProtectBlurChange = {},
    onVignetteProtectionLive = {},
    onBlurProtectionLive = {},
    onBgFillColorDiscrete = {},
    onBgFillColorLive = {},
    onEdgeShiftLive = {},
    onEdgeSoftnessLive = {},
    onEdgeCleanupLive = {},
    onShowMaskPressChange = {},
    onRetrySegmentation = {},
    onOpenMaskSettings = {},
    onApplyPreset = {},
    onApplyMyEdit = {},
    onRequestSavePreset = {},
    onRenamePreset = { _, _ -> },
    onDeletePreset = {},
    onSetDefaultLook = { _, _ -> }
)
