package com.example.math

import kotlin.math.abs
import kotlin.math.pow

object SliderMath {
    fun unipolar(value: Int): Float = value.coerceIn(0, 100) / 100f

    fun bipolar(value: Int): Float = value.coerceIn(-100, 100) / 100f

    fun vignetteMidpoint(size: Int): Float = 0.2f + 1.4f * unipolar(size)

    fun vignetteFeather(feather: Int): Float = 0.02f + 1.48f * unipolar(feather)

    fun vignetteRoundnessExponent(roundness: Int): Float {
        val u = unipolar(roundness)
        return 2f + 10f * u * u
    }

    fun vignetteStretchFactor(stretch: Int): Float = 2f.pow(bipolar(stretch))

    fun blurRadiusPx(amount: Int, outputShortSide: Int): Float {
        val u = unipolar(amount)
        return 0.08f * outputShortSide.toFloat() * u.pow(1.5f)
    }

    fun edgeSoftnessWidth(edgeSoftness: Int): Float = 0.05f + 0.5f * unipolar(edgeSoftness)

    fun snapInt(raw: Int, resetValue: Int, threshold: Int = 2): Int =
        if (abs(raw - resetValue) <= threshold) resetValue else raw

    fun snapFloat(raw: Float, resetValue: Float, threshold: Float): Float =
        if (abs(raw - resetValue) <= threshold) resetValue else raw

    fun clamp01(v: Float): Float = when {
        v.isNaN() -> 0f
        v < 0f -> 0f
        v > 1f -> 1f
        else -> v
    }

    fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val span = (edge1 - edge0)
        if (abs(span) < 1e-6f) return if (x >= edge1) 1f else 0f
        val t = ((x - edge0) / span).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
