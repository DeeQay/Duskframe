package com.example.diagnostics

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import com.example.math.SizeInt
import com.example.model.EditParams
import com.example.ui.PreviewTextures
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

data class SelfTestCheck(
    val name: String,
    val passed: Boolean,
    val detail: String,
    val isAdvisoryOnly: Boolean = false
)

data class PhotoAnalysisResult(
    val annotatedBitmap: Bitmap,
    val faceCount: Int,
    val maskCoveragePercent: Float,
    val usedFallbackSegmenter: Boolean,
    val decodeMs: Long,
    val faceMs: Long,
    val segMs: Long,
    val cropMs: Long,
    val summary: String
)

data class DiagnosticsProgress(
    val fraction: Float,
    val percent: Int,
    val currentStep: String,
    val completedChecks: Int,
    val totalChecks: Int
)

data class DiagnosticsSuiteResult(
    val selfTests: List<SelfTestCheck>,
    val perfTests: List<SelfTestCheck>
)

data class SweepFrameSample(
    val frameIndex: Int,
    val totalMs: Float,
    val intervalMs: Float,
    val unknownDelayMs: Float,
    val inputMs: Float,
    val animationMs: Float,
    val layoutMeasureMs: Float,
    val drawMs: Float,
    val syncMs: Float,
    val commandIssueMs: Float,
    val swapBuffersMs: Float,
    val gpuMs: Float,
    val intendedVsyncRelMs: Float = 0f,
    val cbRelMs: Float = 0f,
    val cbGcCount: Long = -1L,
    val cbBlockingGcCount: Long = -1L
)

data class SweepSlowMessage(
    val frameIndex: Int,
    val relStartMs: Float,
    val durationMs: Float,
    val gcDelta: Long,
    val blockingGcDelta: Long,
    val target: String
)

data class SweepJobEvent(
    val name: String,
    val dispatcher: String,
    val startRelMs: Float,
    val endRelMs: Float
)

data class SweepFrameRuntimeInfo(
    val frameIndex: Int,
    val startRelMs: Float,
    val endRelMs: Float,
    val allocDelta: Int,
    val bytesAllocatedKb: Float,
    val gcDelta: Long,
    val blockingGcDelta: Long
)

data class SweepPerfStats(
    val durationsMs: List<Float>,
    val samples: List<SweepFrameSample> = emptyList(),
    val loopIntervalsMs: List<Float> = emptyList(),
    val displayRefreshHz: Float = 60f,
    val editorScreenRecompositions: Int = 0,
    val previewCanvasRecompositions: Int = 0,
    val settingsScreenRecompositions: Int = 0,
    val diagnosticsCardRecompositions: Int = 0,
    val slowMessages: List<SweepSlowMessage> = emptyList(),
    val preFrame0Messages: List<SweepSlowMessage> = emptyList(),
    val jobEvents: List<SweepJobEvent> = emptyList(),
    val frameRuntimeInfo: List<SweepFrameRuntimeInfo> = emptyList(),
    val gcCountBefore: Long = 0L,
    val gcCountAfter: Long = 0L,
    val blockingGcCountBefore: Long = 0L,
    val blockingGcCountAfter: Long = 0L,
    val gcTimeMsBefore: Long = 0L,
    val gcTimeMsAfter: Long = 0L,
    val blockingGcTimeMsBefore: Long = 0L,
    val blockingGcTimeMsAfter: Long = 0L,
    val totalBytesAllocatedKb: Float = 0f,
    val warmupDurationMs: Float = 0f,
    val warmupFrames: Int = 0,
    val warmupStable: Boolean = true,
    val accessibilityEnabled: Boolean = false,
    val touchExplorationEnabled: Boolean = false,
    val enabledAccessibilityServices: List<String> = emptyList(),
    val a11yDelegateTotalMs: Float = 0f,
    val a11yDelegateCount: Int = 0
)

class SweepWarmupTracker(
    displayRefreshHz: Float,
    val requiredConsecutiveStable: Int = REQUIRED_CONSECUTIVE_STABLE,
    val maxWarmupFrames: Int = MAX_WARMUP_FRAMES
) {
    val refreshIntervalMs: Float = 1000f / displayRefreshHz.coerceAtLeast(1f)
    val maxStableIntervalMs: Float = refreshIntervalMs * STABILITY_FACTOR
    var framesRun: Int = 0
        private set
    var consecutiveStable: Int = 0
        private set
    var isStable: Boolean = false
        private set

    fun recordInterval(intervalMs: Float): Boolean {
        framesRun++
        if (intervalMs > 0f && intervalMs <= maxStableIntervalMs) {
            consecutiveStable++
            if (consecutiveStable >= requiredConsecutiveStable) {
                isStable = true
                return true
            }
        } else {
            consecutiveStable = 0
        }
        return false
    }

    fun shouldContinue(): Boolean = !isStable && framesRun < maxWarmupFrames

    companion object {
        const val REQUIRED_CONSECUTIVE_STABLE = 10
        const val MAX_WARMUP_FRAMES = 60
        const val STABILITY_FACTOR = 1.5f
    }
}

object SweepInstrumentationCounters {
    @Volatile
    var active: Boolean = false
    val editorScreenRecompositions = AtomicInteger(0)
    val previewCanvasRecompositions = AtomicInteger(0)
    val settingsScreenRecompositions = AtomicInteger(0)
    val diagnosticsCardRecompositions = AtomicInteger(0)
    val tabRowRecompositions = AtomicInteger(0)
    val adjustTargetRowRecompositions = AtomicInteger(0)
    val otherTargetIndicatorsRecompositions = AtomicInteger(0)
    val sliderRecompositions = java.util.concurrent.ConcurrentHashMap<String, AtomicInteger>()

    fun recordSlider(tag: String) {
        sliderRecompositions.computeIfAbsent(tag) { AtomicInteger(0) }.incrementAndGet()
    }

    fun sliderCount(tag: String): Int = sliderRecompositions[tag]?.get() ?: 0

    fun reset() {
        editorScreenRecompositions.set(0)
        previewCanvasRecompositions.set(0)
        settingsScreenRecompositions.set(0)
        diagnosticsCardRecompositions.set(0)
        tabRowRecompositions.set(0)
        adjustTargetRowRecompositions.set(0)
        otherTargetIndicatorsRecompositions.set(0)
        sliderRecompositions.clear()
    }
}

object SweepJobTracker {
    @Volatile
    var active: Boolean = false
    @Volatile
    var windowStartNs: Long = 0L
    private val nextId = AtomicInteger(0)
    private val lock = Any()
    private val events = mutableListOf<SweepJobEvent>()
    private val inFlight = HashMap<Int, Triple<String, String, Long>>()

    fun startWindow(startNs: Long = System.nanoTime()) {
        synchronized(lock) {
            events.clear()
            inFlight.clear()
            nextId.set(0)
            windowStartNs = startNs
            active = true
        }
    }

    fun stopAndSnapshot(): List<SweepJobEvent> {
        synchronized(lock) {
            active = false
            val endNs = System.nanoTime()
            if (inFlight.isNotEmpty()) {
                for ((_, info) in inFlight) {
                    events += SweepJobEvent(
                        name = info.first,
                        dispatcher = info.second,
                        startRelMs = (info.third - windowStartNs) / 1_000_000f,
                        endRelMs = (endNs - windowStartNs) / 1_000_000f
                    )
                }
                inFlight.clear()
            }
            return events.sortedBy { it.startRelMs }
        }
    }

    fun begin(name: String, dispatcher: String = currentDispatcherLabel()): Int {
        if (!active) return -1
        val now = System.nanoTime()
        synchronized(lock) {
            if (!active) return -1
            val id = nextId.incrementAndGet()
            inFlight[id] = Triple(name, dispatcher, now)
            return id
        }
    }

    fun end(id: Int) {
        if (id < 0) return
        val now = System.nanoTime()
        synchronized(lock) {
            val info = inFlight.remove(id) ?: return
            events += SweepJobEvent(
                name = info.first,
                dispatcher = info.second,
                startRelMs = (info.third - windowStartNs) / 1_000_000f,
                endRelMs = (now - windowStartNs) / 1_000_000f
            )
        }
    }

    inline fun <T> track(name: String, dispatcher: String = currentDispatcherLabel(), block: () -> T): T {
        if (!active) return block()
        val id = begin(name, dispatcher)
        return try {
            block()
        } finally {
            end(id)
        }
    }

    suspend inline fun <T> trackSuspend(
        name: String,
        dispatcher: String = currentDispatcherLabel(),
        crossinline block: suspend () -> T
    ): T {
        if (!active) return block()
        val id = begin(name, dispatcher)
        return try {
            block()
        } finally {
            end(id)
        }
    }

    fun currentDispatcherLabel(): String {
        return if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            "Main"
        } else {
            Thread.currentThread().name
        }
    }
}

interface PreviewCaptureHost {
    suspend fun renderAndCapturePreview(
        textures: PreviewTextures,
        params: EditParams,
        sourceW: Int,
        sourceH: Int,
        screenSize: SizeInt,
        ditherEnabled: Boolean
    ): Bitmap

    suspend fun measureFrameMetricsSweep(
        textures: PreviewTextures,
        baseParams: EditParams,
        sourceW: Int,
        sourceH: Int,
        screenSize: SizeInt,
        frameCount: Int,
        onProgress: (Float) -> Unit = {}
    ): List<Float>

    suspend fun measureFrameMetricsSweepDetailed(
        textures: PreviewTextures,
        baseParams: EditParams,
        sourceW: Int,
        sourceH: Int,
        screenSize: SizeInt,
        frameCount: Int,
        onProgress: (Float) -> Unit = {}
    ): SweepPerfStats = SweepPerfStats(
        durationsMs = measureFrameMetricsSweep(
            textures = textures,
            baseParams = baseParams,
            sourceW = sourceW,
            sourceH = sourceH,
            screenSize = screenSize,
            frameCount = frameCount,
            onProgress = onProgress
        )
    )

    suspend fun measureLiveSliderDragDetailed(
        textures: PreviewTextures,
        baseParams: EditParams,
        sourceW: Int,
        sourceH: Int,
        screenSize: SizeInt,
        frameCount: Int,
        onProgress: (Float) -> Unit = {}
    ): SweepPerfStats = SweepPerfStats(emptyList())
}

object DiagnosticsModels {

    fun isEmulator(): Boolean {
        return (Build.BRAND.startsWith("generic") && Build.DEVICE.startsWith("generic")) ||
            Build.FINGERPRINT.startsWith("generic") ||
            Build.FINGERPRINT.startsWith("unknown") ||
            Build.HARDWARE.contains("goldfish") ||
            Build.HARDWARE.contains("ranchu") ||
            Build.MODEL.contains("google_sdk") ||
            Build.MODEL.contains("Emulator") ||
            Build.MODEL.contains("Android SDK built for") ||
            Build.MANUFACTURER.contains("Genymotion") ||
            Build.PRODUCT.contains("sdk_gphone") ||
            Build.PRODUCT.contains("sdk") ||
            Build.PRODUCT.contains("emulator") ||
            Build.PRODUCT.contains("simulator")
    }

    fun formatDiagnosticsReport(
        context: Context,
        selfTests: List<SelfTestCheck>,
        perfTests: List<SelfTestCheck>,
        screenSize: SizeInt
    ): String {
        val pkgInfo = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0)
        }.getOrNull()
        val versionName = pkgInfo?.versionName ?: "1.0"
        val versionCode = pkgInfo?.longVersionCode ?: 1L
        val emulator = isEmulator()
        val envType = if (emulator) "Emulator" else "Physical device"

        val sb = StringBuilder()
        sb.appendLine("Vignette Wall Diagnostics Report")
        sb.appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} ($envType)")
        sb.appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        sb.appendLine("App version: $versionName ($versionCode)")
        sb.appendLine("Screen size: ${screenSize.width}x${screenSize.height} px")

        if (selfTests.isNotEmpty() || perfTests.isNotEmpty()) {
            val allNonAdvisory = (selfTests + perfTests).filter { !it.isAdvisoryOnly }
            val totalPass = allNonAdvisory.count { it.passed }
            val funcPass = selfTests.count { it.passed }
            val perfPart = when {
                perfTests.isEmpty() -> "not run"
                emulator -> {
                    val advisoryCount = perfTests.count { it.isAdvisoryOnly }
                    val enforcedNonAdv = perfTests.filter { !it.isAdvisoryOnly }
                    if (enforcedNonAdv.isNotEmpty()) {
                        "${enforcedNonAdv.count { it.passed }}/${enforcedNonAdv.size} enforced + $advisoryCount advisory"
                    } else {
                        "Emulator Advisory"
                    }
                }
                else -> {
                    val perfNonAdv = perfTests.filter { !it.isAdvisoryOnly }
                    "${perfNonAdv.count { it.passed }}/${perfNonAdv.size} PASS"
                }
            }
            sb.appendLine(
                "Overall: $totalPass/${allNonAdvisory.size} PASS (Functional: $funcPass/${selfTests.size}, Performance: $perfPart)"
            )
        }

        if (selfTests.isNotEmpty()) {
            sb.appendLine()
            val passCount = selfTests.count { it.passed }
            sb.appendLine("=== Functional Self-Tests ($passCount/${selfTests.size} PASS) ===")
            selfTests.forEach { check ->
                val status = when {
                    check.isAdvisoryOnly -> "INFO"
                    check.passed -> "PASS"
                    else -> "FAIL"
                }
                sb.appendLine(String.format(Locale.US, "[%s] %s: %s", status, check.name, check.detail))
            }
        }

        if (perfTests.isNotEmpty()) {
            sb.appendLine()
            val perfNonAdv = perfTests.filter { !it.isAdvisoryOnly }
            val passCount = perfNonAdv.count { it.passed }
            val header = if (emulator) {
                "=== Performance Tests (Emulator Advisory) ==="
            } else {
                "=== Performance Tests ($passCount/${perfNonAdv.size} PASS) ==="
            }
            sb.appendLine(header)
            perfTests.forEach { check ->
                val status = when {
                    check.isAdvisoryOnly -> "INFO"
                    check.passed -> "PASS"
                    else -> "FAIL"
                }
                sb.appendLine(String.format(Locale.US, "[%s] %s: %s", status, check.name, check.detail))
            }
        }
        return sb.toString().trimEnd()
    }
}
