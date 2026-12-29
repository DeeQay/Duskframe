package com.example.diagnostics

import android.content.Context
import com.example.imaging.ScreenMetrics
import kotlin.math.max
import kotlin.math.roundToInt

data class WeightedStep(
    val id: String,
    val label: String,
    val weight: Float
)

interface DiagnosticRunCallbacks {
    fun onStepStart(stepId: String, label: String? = null) {}
    fun onStepProgress(stepId: String, subFraction: Float, label: String? = null) {}
    fun onFunctionalCheckCompleted(stepId: String, check: SelfTestCheck) {}
    fun onPerfCheckCompleted(stepId: String, check: SelfTestCheck) {}
}

class WeightedProgressTracker(
    val steps: List<WeightedStep>
) {
    private val stepById = steps.associateBy { it.id }
    private val totalWeight = steps.sumOf { it.weight.toDouble() }.toFloat().coerceAtLeast(1f)
    private val completedIds = linkedSetOf<String>()
    private var highestFraction = 0f

    val totalChecks: Int get() = steps.size

    @Synchronized
    fun start(stepId: String, labelOverride: String? = null): DiagnosticsProgress {
        val step = stepById[stepId]
        val completedW = currentCompletedWeight()
        val raw = if (completedIds.size >= steps.size) 1f else (completedW / totalWeight).coerceIn(0f, 0.994f)
        highestFraction = max(highestFraction, raw)
        val pct = if (completedIds.size >= steps.size) 100 else (highestFraction * 100f).roundToInt().coerceIn(0, 99)
        return DiagnosticsProgress(
            fraction = highestFraction,
            percent = pct,
            currentStep = labelOverride ?: step?.label ?: stepId,
            completedChecks = completedIds.size,
            totalChecks = steps.size
        )
    }

    @Synchronized
    fun update(stepId: String, subFraction: Float, labelOverride: String? = null): DiagnosticsProgress {
        val step = stepById[stepId]
        val clampedSub = subFraction.coerceIn(0f, 1f)
        val completedW = currentCompletedWeight()
        val activeW = if (step != null && stepId !in completedIds) step.weight * clampedSub else 0f
        val raw = if (completedIds.size >= steps.size) 1f else ((completedW + activeW) / totalWeight).coerceIn(0f, 0.994f)
        highestFraction = max(highestFraction, raw)
        val pct = if (completedIds.size >= steps.size) 100 else (highestFraction * 100f).roundToInt().coerceIn(0, 99)
        return DiagnosticsProgress(
            fraction = highestFraction,
            percent = pct,
            currentStep = labelOverride ?: step?.label ?: stepId,
            completedChecks = completedIds.size,
            totalChecks = steps.size
        )
    }

    @Synchronized
    fun complete(stepId: String, labelOverride: String? = null): DiagnosticsProgress {
        if (stepById.containsKey(stepId)) {
            completedIds += stepId
        }
        val allDone = completedIds.size >= steps.size
        val raw = if (allDone) 1f else (currentCompletedWeight() / totalWeight).coerceIn(0f, 0.994f)
        highestFraction = if (allDone) 1f else max(highestFraction, raw)
        val pct = if (allDone) 100 else (highestFraction * 100f).roundToInt().coerceIn(0, 99)
        return DiagnosticsProgress(
            fraction = highestFraction,
            percent = pct,
            currentStep = labelOverride ?: stepById[stepId]?.label ?: stepId,
            completedChecks = completedIds.size,
            totalChecks = steps.size
        )
    }

    private fun currentCompletedWeight(): Float {
        var sum = 0.0
        for (id in completedIds) {
            sum += stepById[id]?.weight?.toDouble() ?: 0.0
        }
        return sum.toFloat()
    }
}

object DiagnosticsRunner {

    val ALL_WEIGHTED_STEPS: List<WeightedStep> = listOf(
        // Functional baseline (SelfTestRunner)
        WeightedStep("gpu_ref", "GPU vs ReferenceRenderer", 3f),
        WeightedStep("res_indep", "Resolution independence", 4f),
        WeightedStep("orientation", "Orientation (7 cases)", 7f),
        WeightedStep("falloff", "Classic Oval falloff", 2f),
        WeightedStep("export_rt", "Export round-trip", 5f),
        WeightedStep("tex_cap", "Texture cap (6000 px)", 10f),
        WeightedStep("color_id", "1. Color identity [S]", 2f),
        WeightedStep("param_sweep", "2. Parameter wiring sweep [S]", 6f),
        WeightedStep("vig_shape", "3. Vignette shape & center", 8f),
        WeightedStep("mask_chan", "4. Mask channel & protection", 3f),
        WeightedStep("coverage", "5. Coverage on GPU (50 cases)", 15f),
        // Extended functional & background isolation (ExtendedSelfTests)
        WeightedStep("prev_eq_exp", "7. Preview equals export", 12f),
        WeightedStep("blur_corr", "8. Blur correctness [S]", 4f),
        WeightedStep("halo_blur", "9. Halo-free subject blur [S]", 3f),
        WeightedStep("dither_det", "10. Dither & determinism", 3f),
        WeightedStep("export_pipe", "11. Export pipeline", 16f),
        WeightedStep("import_pipe", "12. Import pipeline", 18f),
        WeightedStep("proj_persist", "13. Project persistence", 4f),
        WeightedStep("vision_status", "14. Vision pipeline status", 10f),
        WeightedStep("bg_black", "BG 1. Pure black background [S]", 2f),
        WeightedStep("bg_fringe", "BG 2. Fringe removal [S]", 2f),
        WeightedStep("bg_shift", "BG 3. Edge shift", 2f),
        WeightedStep("bg_prev_exp", "BG 4. Preview equals export (Isolate +20°)", 5f),
        WeightedStep("adj_isolation", "15. Target isolation (Subj / BG) [S]", 2f),
        WeightedStep("adj_neutral", "16. All targets neutral identity", 1f),
        WeightedStep("bri_curve", "17. Brightness curve (-100..+100)", 2f),
        WeightedStep("mig_render", "18. Migrated project render parity", 2f),
        // Performance & stress tests (PerformanceTestRunner)
        WeightedStep("perf_15a", "15a. 120-frame preview sweep", 20f),
        WeightedStep("perf_15b", "15b. 12 MP full export latency", 20f),
        WeightedStep("perf_15c", "15c. Blur recompute latency", 2f),
        WeightedStep("perf_15d", "15d. Pick-to-Auto-Look 12 MP", 15f),
        WeightedStep("perf_15e", "15e. Live slider drag", 15f),
        WeightedStep("perf_16a", "16a. Concurrency (50 thumbs + export)", 10f),
        WeightedStep("perf_16b", "16b. Memory (30 exports leak check)", 35f),
        WeightedStep("perf_16c", "16c. Slider stress", 213f)
    )

    suspend fun runAll(
        context: Context,
        previewCaptureHost: PreviewCaptureHost? = null,
        onProgress: (DiagnosticsProgress) -> Unit = {},
        onPartialResults: (selfTests: List<SelfTestCheck>, perfTests: List<SelfTestCheck>) -> Unit = { _, _ -> }
    ): DiagnosticsSuiteResult {
        val tracker = WeightedProgressTracker(ALL_WEIGHTED_STEPS)
        val selfList = mutableListOf<SelfTestCheck>()
        val perfList = mutableListOf<SelfTestCheck>()

        val first = ALL_WEIGHTED_STEPS.first()
        onProgress(tracker.start(first.id, first.label))

        val callbacks = object : DiagnosticRunCallbacks {
            override fun onStepStart(stepId: String, label: String?) {
                onProgress(tracker.start(stepId, label))
            }

            override fun onStepProgress(stepId: String, subFraction: Float, label: String?) {
                SweepJobTracker.track("diagnostics.stepProgress") {
                    onProgress(tracker.update(stepId, subFraction, label))
                }
            }

            override fun onFunctionalCheckCompleted(stepId: String, check: SelfTestCheck) {
                selfList += check
                onProgress(tracker.complete(stepId, check.name))
                onPartialResults(selfList.toList(), perfList.toList())
            }

            override fun onPerfCheckCompleted(stepId: String, check: SelfTestCheck) {
                perfList += check
                onProgress(tracker.complete(stepId, check.name))
                onPartialResults(selfList.toList(), perfList.toList())
            }
        }

        val functional = SelfTestRunner.runAll(context, previewCaptureHost, callbacks)
        val screenSize = ScreenMetrics.getPortraitScreenSize(context)
        val performance = PerformanceTestRunner.runAll(context, previewCaptureHost, screenSize, callbacks)

        onProgress(
            DiagnosticsProgress(
                fraction = 1f,
                percent = 100,
                currentStep = "Completed ${ALL_WEIGHTED_STEPS.size}/${ALL_WEIGHTED_STEPS.size}",
                completedChecks = ALL_WEIGHTED_STEPS.size,
                totalChecks = ALL_WEIGHTED_STEPS.size
            )
        )
        return DiagnosticsSuiteResult(selfTests = functional, perfTests = performance)
    }
}
