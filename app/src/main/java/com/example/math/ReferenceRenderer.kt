package com.example.math

import com.example.model.EditParams
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Pure Kotlin pixel image buffer (ARGB_8888 IntArray) for CPU verification and JVM tests.
 */
class ArgbBuffer(val width: Int, val height: Int, val pixels: IntArray = IntArray(width * height)) {
    fun sampleBilinear(nx: Float, ny: Float): RgbFloat {
        val sx = (nx * width - 0.5f).coerceIn(0f, (width - 1).toFloat())
        val sy = (ny * height - 0.5f).coerceIn(0f, (height - 1).toFloat())

        val x0 = floor(sx).toInt().coerceIn(0, width - 1)
        val y0 = floor(sy).toInt().coerceIn(0, height - 1)
        val x1 = (x0 + 1).coerceAtMost(width - 1)
        val y1 = (y0 + 1).coerceAtMost(height - 1)

        val tx = sx - x0
        val ty = sy - y0

        val c00 = pixels[y0 * width + x0]
        val c10 = pixels[y0 * width + x1]
        val c01 = pixels[y1 * width + x0]
        val c11 = pixels[y1 * width + x1]

        fun ch(c: Int, shift: Int): Float = ((c ushr shift) and 0xFF) / 255f
        fun interp(shift: Int): Float {
            val top = ch(c00, shift) * (1f - tx) + ch(c10, shift) * tx
            val bot = ch(c01, shift) * (1f - tx) + ch(c11, shift) * tx
            return top * (1f - ty) + bot * ty
        }
        return RgbFloat(interp(16), interp(8), interp(0))
    }
}

/**
 * Pure Kotlin ReferenceRenderer implementing identical per-pixel math as the AGSL RuntimeShader.
 */
object ReferenceRenderer {

    fun renderPixel(
        px: Int,
        py: Int,
        outW: Int,
        outH: Int,
        source: ArgbBuffer,
        blurred: ArgbBuffer,
        mask: ArgbBuffer?,
        params: EditParams,
        applyDither: Boolean = false,
        bgEst: ArgbBuffer? = null
    ): Int {
        val u = (px + 0.5f) / outW.toFloat()
        val v = (py + 0.5f) / outH.toFloat()

        val mat = GeometryMath.frameToSourceMatrix(
            sourceW = source.width,
            sourceH = source.height,
            outW = outW,
            outH = outH,
            geometry = params.geometry
        )
        val srcUv = mat.map(u, v)

        val sharp = source.sampleBilinear(srcUv.x, srcUv.y)
        val blurSample = if (params.look.blur.enabled && params.look.blur.amount > 0) {
            blurred.sampleBilinear(srcUv.x, srcUv.y)
        } else {
            sharp
        }
        val maskVal = mask?.sampleBilinear(srcUv.x, srcUv.y)?.r ?: 0f

        val blurMix = VignetteMath.blurMixFactor(
            px = u,
            py = v,
            outW = outW,
            outH = outH,
            vignette = params.look.vignette,
            blur = params.look.blur,
            subject = params.look.subject,
            subjectMask = maskVal
        )

        var r = sharp.r + (blurSample.r - sharp.r) * blurMix
        var g = sharp.g + (blurSample.g - sharp.g) * blurMix
        var b = sharp.b + (blurSample.b - sharp.b) * blurMix

        val toned = ToneMath.applyTone(RgbFloat(r, g, b), params.look.adjust.image)
        if (mask != null && SubjectCompositeMath.isActive(params.look)) {
            val tonedBg = if (SubjectCompositeMath.hasBackgroundEdit(params.look) &&
                params.look.subject.edgeCleanup > 0
            ) {
                val rawBg = (bgEst ?: source).sampleBilinear(srcUv.x, srcUv.y)
                ToneMath.applyTone(rawBg, params.look.adjust.image)
            } else {
                toned
            }
            val comp = SubjectCompositeMath.composite(toned, tonedBg, maskVal, params.look)
            r = comp.r
            g = comp.g
            b = comp.b
        } else {
            r = toned.r
            g = toned.g
            b = toned.b
        }

        val vigMix = VignetteMath.vignetteMixFactor(
            px = u,
            py = v,
            outW = outW,
            outH = outH,
            vignette = params.look.vignette,
            subject = params.look.subject,
            subjectMask = maskVal
        )
        val vigColor = params.look.vignette.colorArgb
        val vr = ((vigColor ushr 16) and 0xFF) / 255f
        val vg = ((vigColor ushr 8) and 0xFF) / 255f
        val vb = (vigColor and 0xFF) / 255f

        r = r + (vr - r) * vigMix
        g = g + (vg - g) * vigMix
        b = b + (vb - b) * vigMix

        if (applyDither) {
            val d = triangularDither(px, py)
            r = SliderMath.clamp01(r + d * SubjectCompositeMath.ditherChannelMask(r))
            g = SliderMath.clamp01(g + d * SubjectCompositeMath.ditherChannelMask(g))
            b = SliderMath.clamp01(b + d * SubjectCompositeMath.ditherChannelMask(b))
        }

        val ir = (SliderMath.clamp01(r) * 255f).roundToInt().coerceIn(0, 255)
        val ig = (SliderMath.clamp01(g) * 255f).roundToInt().coerceIn(0, 255)
        val ib = (SliderMath.clamp01(b) * 255f).roundToInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ir shl 16) or (ig shl 8) or ib
    }

    fun render(
        outW: Int,
        outH: Int,
        source: ArgbBuffer,
        blurred: ArgbBuffer = source,
        mask: ArgbBuffer? = null,
        params: EditParams,
        applyDither: Boolean = false,
        bgEst: ArgbBuffer? = null
    ): ArgbBuffer {
        val out = IntArray(outW * outH)
        for (py in 0 until outH) {
            val rowOffset = py * outW
            for (px in 0 until outW) {
                out[rowOffset + px] = renderPixel(
                    px = px,
                    py = py,
                    outW = outW,
                    outH = outH,
                    source = source,
                    blurred = blurred,
                    mask = mask,
                    params = params,
                    applyDither = applyDither,
                    bgEst = bgEst
                )
            }
        }
        return ArgbBuffer(outW, outH, out)
    }

    private fun hash01(x: Int, y: Int, seed: Int): Float {
        var h = x * 374761393 + y * 668265263 + seed * 1442695041
        h = (h xor (h ushr 13)) * 1274126177
        h = h xor (h ushr 16)
        return (h and 0xFFFF) / 65535f
    }

    private fun triangularDither(px: Int, py: Int): Float {
        val r1 = hash01(px, py, 1)
        val r2 = hash01(px, py, 2)
        return (r1 + r2 - 1f) / 255f
    }
}
