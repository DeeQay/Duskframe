package com.example.math

import com.example.model.ToneAdjust
import kotlin.math.max
import kotlin.math.pow

data class RgbFloat(val r: Float, val g: Float, val b: Float)

object ToneMath {

    fun luma(r: Float, g: Float, b: Float): Float =
        0.2126f * r + 0.7152f * g + 0.0722f * b

    fun applyTone(rgb: RgbFloat, adjust: ToneAdjust): RgbFloat {
        if (adjust.isNeutral()) return rgb
        var r = rgb.r
        var g = rgb.g
        var b = rgb.b

        // 1. Brightness: f(I, b) = x^(2^(-0.8*b)), smoothly blended to 0 at -100 and 1 at +100
        if (adjust.brightness != 0) {
            val br = SliderMath.bipolar(adjust.brightness)
            val exp = 2f.pow(-0.8f * br)
            r = max(r, 1e-6f).pow(exp)
            g = max(g, 1e-6f).pow(exp)
            b = max(b, 1e-6f).pow(exp)
            if (br < 0f) {
                val k = 1f - SliderMath.smoothstep(0.6f, 1.0f, -br)
                r *= k
                g *= k
                b *= k
            } else {
                val k = SliderMath.smoothstep(0.6f, 1.0f, br)
                r = mix(r, 1f, k)
                g = mix(g, 1f, k)
                b = mix(b, 1f, k)
            }
        }

        // 2. Contrast
        if (adjust.contrast != 0) {
            val c = SliderMath.bipolar(adjust.contrast)
            if (c > 0f) {
                r = mix(r, SliderMath.smoothstep(0f, 1f, r), c)
                g = mix(g, SliderMath.smoothstep(0f, 1f, g), c)
                b = mix(b, SliderMath.smoothstep(0f, 1f, b), c)
            } else {
                val t = -0.5f * c
                r = mix(r, 0.5f, t)
                g = mix(g, 0.5f, t)
                b = mix(b, 0.5f, t)
            }
        }

        // 3. Shadows
        if (adjust.shadows != 0) {
            val s = SliderMath.bipolar(adjust.shadows)
            val y = luma(r, g, b)
            val factor = 1f + 0.6f * s * (1f - SliderMath.smoothstep(0f, 0.45f, y))
            r *= factor
            g *= factor
            b *= factor
        }

        // 4. Highlights
        if (adjust.highlights != 0) {
            val h = SliderMath.bipolar(adjust.highlights)
            val y = luma(r, g, b)
            if (y >= 0.001f) {
                val scaleTarget = if (h > 0f) (1f - y) else y
                val yPrime = y + 0.35f * h * SliderMath.smoothstep(0.55f, 1f, y) * scaleTarget
                val ratio = yPrime / y
                r *= ratio
                g *= ratio
                b *= ratio
            }
        }

        // 5. Saturation
        if (adjust.saturation != 0) {
            val t = SliderMath.bipolar(adjust.saturation)
            val y = luma(r, g, b)
            val mult = 1f + t
            r = y + (r - y) * mult
            g = y + (g - y) * mult
            b = y + (b - y) * mult
        }

        // 6. Warmth
        if (adjust.warmth != 0) {
            val w = SliderMath.bipolar(adjust.warmth)
            r *= 1f + 0.08f * w
            b *= 1f - 0.08f * w
        }

        // 7. Clamp 0..1
        return RgbFloat(
            SliderMath.clamp01(r),
            SliderMath.clamp01(g),
            SliderMath.clamp01(b)
        )
    }

    private fun mix(a: Float, b: Float, t: Float): Float = a + (b - a) * t
}
