package com.example.vision

import com.example.model.NormalizedRect
import kotlin.math.ceil

data class FaceFilterResult(
    val kept: List<NormalizedRect>,
    val ignoredCount: Int
)

/**
 * Pure filter that drops tiny background faces (e.g., framed photos) relative to the main face.
 * All heights are compared in normalized unrotated source coordinates [0, 1].
 */
object FaceFilter {

    const val MIN_MASK_COVERAGE = 0.30f
    const val ON_MASK_MIN_HEIGHT_RATIO = 0.20f
    const val OFF_MASK_MIN_HEIGHT_RATIO = 0.50f
    const val NO_MASK_MIN_HEIGHT_RATIO = 0.25f
    private const val MASK_FOREGROUND_THRESHOLD = 0.5f

    fun filterFaces(
        faces: List<NormalizedRect>,
        maskConfidence: FloatArray? = null,
        maskWidth: Int = 0,
        maskHeight: Int = 0
    ): FaceFilterResult {
        if (faces.isEmpty()) return FaceFilterResult(emptyList(), 0)

        val expectedSize = if (maskWidth > 0 && maskHeight > 0) maskWidth.toLong() * maskHeight.toLong() else 0L
        val hasUsableMask = maskConfidence != null &&
            maskWidth > 0 &&
            maskHeight > 0 &&
            expectedSize in 1L..maskConfidence.size.toLong() &&
            maskConfidence.any { it.isFinite() && it >= MASK_FOREGROUND_THRESHOLD }

        val onMask = if (hasUsableMask) {
            BooleanArray(faces.size) { i ->
                maskCoverageFraction(faces[i], maskConfidence!!, maskWidth, maskHeight) >= MIN_MASK_COVERAGE
            }
        } else {
            BooleanArray(faces.size)
        }

        val hasFaceOnMask = hasUsableMask && onMask.any { it }
        var refIndex = -1
        var refHeight = -1f
        var refArea = -1f
        for (i in faces.indices) {
            if (hasFaceOnMask && !onMask[i]) continue
            val f = faces[i]
            val h = f.height
            val area = f.width * h
            if (h > refHeight || (h == refHeight && area > refArea)) {
                refIndex = i
                refHeight = h
                refArea = area
            }
        }

        if (refIndex < 0) {
            return FaceFilterResult(faces, 0)
        }

        val kept = ArrayList<NormalizedRect>(faces.size)
        for (i in faces.indices) {
            if (i == refIndex) {
                kept.add(faces[i])
                continue
            }
            val minRatio = when {
                !hasUsableMask -> NO_MASK_MIN_HEIGHT_RATIO
                onMask[i] -> ON_MASK_MIN_HEIGHT_RATIO
                else -> OFF_MASK_MIN_HEIGHT_RATIO
            }
            if (faces[i].height >= minRatio * refHeight) {
                kept.add(faces[i])
            }
        }
        return FaceFilterResult(kept = kept, ignoredCount = faces.size - kept.size)
    }

    internal fun maskCoverageFraction(
        box: NormalizedRect,
        maskConfidence: FloatArray,
        maskWidth: Int,
        maskHeight: Int
    ): Float {
        if (maskWidth <= 0 || maskHeight <= 0 || box.width <= 0f || box.height <= 0f) return 0f
        val startX = (box.left.coerceIn(0f, 1f) * maskWidth).toInt().coerceIn(0, maskWidth - 1)
        val endX = ceil(box.right.coerceIn(0f, 1f) * maskWidth).toInt().coerceIn(startX + 1, maskWidth)
        val startY = (box.top.coerceIn(0f, 1f) * maskHeight).toInt().coerceIn(0, maskHeight - 1)
        val endY = ceil(box.bottom.coerceIn(0f, 1f) * maskHeight).toInt().coerceIn(startY + 1, maskHeight)

        var covered = 0
        var total = 0
        for (y in startY until endY) {
            val rowOffset = y * maskWidth
            for (x in startX until endX) {
                val v = maskConfidence[rowOffset + x]
                if (v.isFinite() && v >= MASK_FOREGROUND_THRESHOLD) {
                    covered++
                }
                total++
            }
        }
        return if (total > 0) covered.toFloat() / total.toFloat() else 0f
    }
}
