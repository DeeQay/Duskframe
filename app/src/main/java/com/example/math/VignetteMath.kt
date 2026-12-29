package com.example.math

import com.example.model.BlurParams
import com.example.model.SubjectParams
import com.example.model.VignetteParams
import com.example.model.VignetteShape
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

object VignetteMath {

    /**
     * Overflow-safe superellipse normalized radius r for (px, py) in 0..1.
     */
    fun normalizedRadius(
        px: Float,
        py: Float,
        centerX: Float,
        centerY: Float,
        outW: Int,
        outH: Int,
        shape: VignetteShape,
        roundness: Int,
        stretch: Int
    ): Float {
        val w = outW.toFloat().coerceAtLeast(1f)
        val h = outH.toFloat().coerceAtLeast(1f)
        var rx: Float
        var ry: Float
        if (shape == VignetteShape.OVAL) {
            rx = w * 0.5f
            ry = h * 0.5f
        } else {
            val rCircle = sqrt(w * h) * 0.5f
            rx = rCircle
            ry = rCircle
        }
        val stretchFactor = SliderMath.vignetteStretchFactor(stretch)
        rx *= stretchFactor
        ry /= stretchFactor

        val dx = abs((px - centerX) * w / max(rx, 1e-6f))
        val dy = abs((py - centerY) * h / max(ry, 1e-6f))

        val k = max(dx, dy)
        if (k <= 1e-7f) return 0f

        val n = SliderMath.vignetteRoundnessExponent(roundness)
        val ax = max(dx / k, 1e-6f)
        val ay = max(dy / k, 1e-6f)
        val sum = ax.pow(n) + ay.pow(n)
        return k * sum.pow(1f / n)
    }

    /**
     * Computes vignette falloff d in [0, 1] regardless of strength or eye toggle.
     */
    fun vignetteMaskD(
        px: Float,
        py: Float,
        outW: Int,
        outH: Int,
        vignette: VignetteParams,
        sizeOverride: Int = vignette.size,
        featherOverride: Int = vignette.feather
    ): Float {
        val r = normalizedRadius(
            px = px,
            py = py,
            centerX = vignette.centerX,
            centerY = vignette.centerY,
            outW = outW,
            outH = outH,
            shape = vignette.shape,
            roundness = vignette.roundness,
            stretch = vignette.stretch
        )
        val m = SliderMath.vignetteMidpoint(sizeOverride)
        val f = SliderMath.vignetteFeather(featherOverride)
        return SliderMath.smoothstep(m - f * 0.5f, m + f * 0.5f, r)
    }

    fun vignetteMixFactor(
        px: Float,
        py: Float,
        outW: Int,
        outH: Int,
        vignette: VignetteParams,
        subject: SubjectParams,
        subjectMask: Float
    ): Float {
        if (!vignette.enabled || vignette.strength <= 0) return 0f
        val d = vignetteMaskD(px, py, outW, outH, vignette)
        val strength = SliderMath.unipolar(vignette.strength)
        val protectToggle = if (subject.protectVignette) 1f else 0f
        val protection = SliderMath.unipolar(subject.vignetteProtection)
        return (strength * d * (1f - protectToggle * protection * subjectMask)).coerceIn(0f, 1f)
    }

    fun blurMixFactor(
        px: Float,
        py: Float,
        outW: Int,
        outH: Int,
        vignette: VignetteParams,
        blur: BlurParams,
        subject: SubjectParams,
        subjectMask: Float
    ): Float {
        if (!blur.enabled || blur.amount <= 0) return 0f
        val dBlur = if (blur.linked) {
            vignetteMaskD(px, py, outW, outH, vignette)
        } else {
            vignetteMaskD(
                px = px,
                py = py,
                outW = outW,
                outH = outH,
                vignette = vignette,
                sizeOverride = blur.size,
                featherOverride = blur.feather
            )
        }
        val protectToggle = if (subject.protectBlur) 1f else 0f
        val protection = SliderMath.unipolar(subject.blurProtection)
        return (dBlur * (1f - protectToggle * protection * subjectMask)).coerceIn(0f, 1f)
    }
}
