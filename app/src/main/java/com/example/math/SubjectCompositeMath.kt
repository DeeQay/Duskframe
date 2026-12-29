package com.example.math

import com.example.model.Look

/**
 * Pure Kotlin math for subject isolation (independent 6-parameter subject/background tone
 * adjustments, fill color, and edge color decontamination) matching WallpaperRenderer AGSL shader.
 */
object SubjectCompositeMath {

    fun hasSubjectEdit(look: Look): Boolean = !look.adjust.subject.isNeutral()

    fun hasBackgroundEdit(look: Look): Boolean =
        !look.adjust.background.isNeutral() || look.subject.bgFillColorArgb != null

    fun isActive(look: Look): Boolean = hasSubjectEdit(look) || hasBackgroundEdit(look)

    fun decontaminateForeground(
        tonedI: RgbFloat,
        tonedBgEst: RgbFloat,
        maskM: Float,
        cleanup01: Float
    ): RgbFloat {
        if (maskM <= 0.02f || maskM >= 0.98f || cleanup01 <= 0f) {
            return tonedI
        }
        val oneMinusM = 1f - maskM
        val fr = ((tonedI.r - oneMinusM * tonedBgEst.r) / maskM).coerceIn(0f, 1f)
        val fg = ((tonedI.g - oneMinusM * tonedBgEst.g) / maskM).coerceIn(0f, 1f)
        val fb = ((tonedI.b - oneMinusM * tonedBgEst.b) / maskM).coerceIn(0f, 1f)
        val t = cleanup01.coerceIn(0f, 1f)
        return RgbFloat(
            r = tonedI.r + (fr - tonedI.r) * t,
            g = tonedI.g + (fg - tonedI.g) * t,
            b = tonedI.b + (fb - tonedI.b) * t
        )
    }

    fun composite(
        tonedI: RgbFloat,
        tonedBgEst: RgbFloat,
        maskM: Float,
        look: Look
    ): RgbFloat {
        if (!isActive(look)) return tonedI
        val subject = look.subject
        val m = SliderMath.clamp01(maskM)
        val hasSubj = hasSubjectEdit(look)
        val hasBg = hasBackgroundEdit(look)

        val fgIn = if (hasBg && subject.edgeCleanup > 0) {
            decontaminateForeground(tonedI, tonedBgEst, m, SliderMath.unipolar(subject.edgeCleanup))
        } else {
            tonedI
        }
        val subjPrime = if (hasSubj) ToneMath.applyTone(fgIn, look.adjust.subject) else fgIn

        val fill = subject.bgFillColorArgb
        val bgPrime = when {
            fill != null -> RgbFloat(
                r = ((fill ushr 16) and 0xFF) / 255f,
                g = ((fill ushr 8) and 0xFF) / 255f,
                b = (fill and 0xFF) / 255f
            )
            hasBg -> ToneMath.applyTone(tonedI, look.adjust.background)
            else -> tonedI
        }
        return RgbFloat(
            r = SliderMath.clamp01(bgPrime.r + (subjPrime.r - bgPrime.r) * m),
            g = SliderMath.clamp01(bgPrime.g + (subjPrime.g - bgPrime.g) * m),
            b = SliderMath.clamp01(bgPrime.b + (subjPrime.b - bgPrime.b) * m)
        )
    }

    fun ditherChannelMask(c: Float): Float =
        if (c >= 1f / 255f && c <= 254f / 255f) 1f else 0f
}
