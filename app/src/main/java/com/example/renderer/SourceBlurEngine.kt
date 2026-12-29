package com.example.renderer

import android.graphics.Bitmap
import android.graphics.ColorSpace
import com.example.math.GeometryMath
import com.example.math.SliderMath
import com.example.model.EditParams
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Computes source-space blurred texture on CPU (3-pass separable box blur, Dispatchers.Default).
 * Supports halo-free subject protection: blurred = blur(rgb * w) / blur(w), w = 1 - mask.
 * Protection intensity (0..100) is applied strictly in AGSL shader (uProtection) so dragging
 * the Protection slider triggers zero CPU blur recomputes.
 */
object SourceBlurEngine {

    const val MAX_WORK_DIM: Int = 768

    data class BlurKey(
        val radiusSourcePx: Float,
        val protectBlur: Boolean,
        val maskVersion: Int
    ) {
        fun needsRecompute(previous: BlurKey?, amount: Int): Boolean {
            if (amount <= 0) return false
            if (previous == null) return true
            if (protectBlur != previous.protectBlur) return true
            if (maskVersion != previous.maskVersion) return true
            if (!radiusSourcePx.isFinite() || !previous.radiusSourcePx.isFinite()) return true
            val diff = abs(radiusSourcePx - previous.radiusSourcePx)
            val denom = max(previous.radiusSourcePx, 1f)
            return (diff / denom) > 0.10f
        }
    }

    fun computeRadiusSourcePx(
        sourceW: Int,
        sourceH: Int,
        outW: Int,
        outH: Int,
        params: EditParams
    ): Float {
        if (sourceW <= 0 || sourceH <= 0 || outW <= 0 || outH <= 0) return 0f
        if (!params.look.blur.enabled || params.look.blur.amount <= 0) return 0f
        val shortSide = min(outW, outH).coerceAtLeast(1)
        val radiusOutPx = SliderMath.blurRadiusPx(params.look.blur.amount, shortSide)
        val spp = GeometryMath.sourcePixelsPerOutputPixel(sourceW, sourceH, outW, outH, params.geometry)
        val res = radiusOutPx * spp
        return if (res.isFinite() && res > 0f) res else 0f
    }

    private fun clamp01Finite(v: Float): Float =
        if (v.isFinite()) v.coerceIn(0f, 1f) else 0f

    suspend fun computeBlurredBitmap(
        source: Bitmap,
        mask: Bitmap?,
        radiusSourcePx: Float,
        protectBlur: Boolean,
        @Suppress("UNUSED_PARAMETER") protection: Int = 100,
        dispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.Default
    ): Bitmap = withContext(dispatcher) {
        coroutineContext.ensureActive()
        val srcW = source.width.coerceAtLeast(1)
        val srcH = source.height.coerceAtLeast(1)
        val maxDim = max(srcW, srcH)
        val safeRadius = if (radiusSourcePx.isFinite()) radiusSourcePx.coerceAtLeast(0f) else 0f

        // Choose working resolution so working radius is ~6..8 px, max downscale 8x,
        // and working max dimension never exceeds MAX_WORK_DIM (prevents full-res churn on small radii).
        val minScaleForCap = if (maxDim > MAX_WORK_DIM) maxDim.toFloat() / MAX_WORK_DIM.toFloat() else 1f
        val radiusDownscale = (safeRadius / 7f).coerceIn(1f, 8f)
        val downscale = max(minScaleForCap, radiusDownscale).coerceAtLeast(1f)

        val workW = (srcW / downscale).roundToInt().coerceIn(8, MAX_WORK_DIM)
        val workH = (srcH / downscale).roundToInt().coerceIn(8, MAX_WORK_DIM)
        val actualScale = workW.toFloat() / srcW.toFloat()
        val scaledRadius = safeRadius * actualScale
        val rWork = if (safeRadius <= 0f || !scaledRadius.isFinite()) {
            0
        } else {
            scaledRadius.roundToInt().coerceIn(1, 64)
        }

        val workSrc = if (workW == srcW && workH == srcH) source else Bitmap.createScaledBitmap(source, workW, workH, true)
        val workMask = if (mask != null && protectBlur && rWork > 0) {
            if (mask.width == workW && mask.height == workH) mask else Bitmap.createScaledBitmap(mask, workW, workH, true)
        } else {
            null
        }

        try {
            coroutineContext.ensureActive()
            if (rWork <= 0) {
                val out = Bitmap.createBitmap(workW, workH, Bitmap.Config.ARGB_8888, false, ColorSpace.get(ColorSpace.Named.SRGB))
                val passthrough = IntArray(workW * workH)
                workSrc.getPixels(passthrough, 0, workW, 0, 0, workW, workH)
                for (i in passthrough.indices) {
                    passthrough[i] = passthrough[i] or (0xFF shl 24)
                }
                out.setPixels(passthrough, 0, workW, 0, 0, workW, workH)
                return@withContext out
            }

            val n = workW * workH
            val pixels = IntArray(n)
            workSrc.getPixels(pixels, 0, workW, 0, 0, workW, workH)

            val rArr = FloatArray(n)
            val gArr = FloatArray(n)
            val bArr = FloatArray(n)
            val tmp = FloatArray(n)

            for (i in 0 until n) {
                val c = pixels[i]
                rArr[i] = ((c ushr 16) and 0xFF) / 255f
                gArr[i] = ((c ushr 8) and 0xFF) / 255f
                bArr[i] = (c and 0xFF) / 255f
            }

            if (workMask != null) {
                val mPixels = IntArray(n)
                workMask.getPixels(mPixels, 0, workW, 0, 0, workW, workH)

                val wArr = FloatArray(n)
                val rwArr = FloatArray(n)
                val gwArr = FloatArray(n)
                val bwArr = FloatArray(n)
                for (i in 0 until n) {
                    val m = ((mPixels[i] ushr 16) and 0xFF) / 255f
                    val w = (1f - m).coerceIn(0f, 1f)
                    wArr[i] = w
                    rwArr[i] = rArr[i] * w
                    gwArr[i] = gArr[i] * w
                    bwArr[i] = bArr[i] * w
                }

                // Plain blur fallback for pixels where blur(w) < 0.02
                coroutineContext.ensureActive()
                boxBlur3Pass(rArr, workW, workH, rWork, tmp)
                coroutineContext.ensureActive()
                boxBlur3Pass(gArr, workW, workH, rWork, tmp)
                coroutineContext.ensureActive()
                boxBlur3Pass(bArr, workW, workH, rWork, tmp)

                // Weighted halo-free blur
                coroutineContext.ensureActive()
                boxBlur3Pass(rwArr, workW, workH, rWork, tmp)
                coroutineContext.ensureActive()
                boxBlur3Pass(gwArr, workW, workH, rWork, tmp)
                coroutineContext.ensureActive()
                boxBlur3Pass(bwArr, workW, workH, rWork, tmp)
                coroutineContext.ensureActive()
                boxBlur3Pass(wArr, workW, workH, rWork, tmp)

                coroutineContext.ensureActive()
                for (i in 0 until n) {
                    val bw = wArr[i]
                    val rf: Float
                    val gf: Float
                    val bf: Float
                    if (bw.isFinite() && bw >= 0.02f) {
                        rf = clamp01Finite(rwArr[i] / bw)
                        gf = clamp01Finite(gwArr[i] / bw)
                        bf = clamp01Finite(bwArr[i] / bw)
                    } else {
                        rf = clamp01Finite(rArr[i])
                        gf = clamp01Finite(gArr[i])
                        bf = clamp01Finite(bArr[i])
                    }
                    val ri = (rf * 255f).roundToInt().coerceIn(0, 255)
                    val gi = (gf * 255f).roundToInt().coerceIn(0, 255)
                    val bi = (bf * 255f).roundToInt().coerceIn(0, 255)
                    pixels[i] = (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
                }
            } else {
                coroutineContext.ensureActive()
                boxBlur3Pass(rArr, workW, workH, rWork, tmp)
                coroutineContext.ensureActive()
                boxBlur3Pass(gArr, workW, workH, rWork, tmp)
                coroutineContext.ensureActive()
                boxBlur3Pass(bArr, workW, workH, rWork, tmp)

                coroutineContext.ensureActive()
                for (i in 0 until n) {
                    val ri = (clamp01Finite(rArr[i]) * 255f).roundToInt().coerceIn(0, 255)
                    val gi = (clamp01Finite(gArr[i]) * 255f).roundToInt().coerceIn(0, 255)
                    val bi = (clamp01Finite(bArr[i]) * 255f).roundToInt().coerceIn(0, 255)
                    pixels[i] = (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
                }
            }

            val out = Bitmap.createBitmap(workW, workH, Bitmap.Config.ARGB_8888, false, ColorSpace.get(ColorSpace.Named.SRGB))
            out.setPixels(pixels, 0, workW, 0, 0, workW, workH)
            out
        } finally {
            if (workSrc !== source) workSrc.recycle()
            if (workMask != null && workMask !== mask) workMask.recycle()
        }
    }

    suspend fun computeBackgroundColorBitmap(
        source: Bitmap,
        mask: Bitmap,
        radiusMaskPx: Float = 12f,
        dispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.Default
    ): Bitmap = withContext(dispatcher) {
        coroutineContext.ensureActive()
        computeBackgroundColorBitmapSync(source, mask, radiusMaskPx)
    }

    fun computeBackgroundColorBitmapSync(
        source: Bitmap,
        mask: Bitmap,
        radiusMaskPx: Float = 12f
    ): Bitmap {
        val w = mask.width.coerceAtLeast(1)
        val h = mask.height.coerceAtLeast(1)
        val workSrc = if (source.width == w && source.height == h) source else Bitmap.createScaledBitmap(source, w, h, true)
        val rWork = radiusMaskPx.roundToInt().coerceIn(1, 48)
        try {
            val n = w * h
            val pixels = IntArray(n)
            val mPixels = IntArray(n)
            workSrc.getPixels(pixels, 0, w, 0, 0, w, h)
            mask.getPixels(mPixels, 0, w, 0, 0, w, h)

            val rPlain = FloatArray(n)
            val gPlain = FloatArray(n)
            val bPlain = FloatArray(n)
            val rwSoft = FloatArray(n)
            val gwSoft = FloatArray(n)
            val bwSoft = FloatArray(n)
            val wSoft = FloatArray(n)
            val rwPure = FloatArray(n)
            val gwPure = FloatArray(n)
            val bwPure = FloatArray(n)
            val wPure = FloatArray(n)
            val tmp = FloatArray(n)

            for (i in 0 until n) {
                val c = pixels[i]
                val rf = ((c ushr 16) and 0xFF) / 255f
                val gf = ((c ushr 8) and 0xFF) / 255f
                val bf = (c and 0xFF) / 255f
                val m = ((mPixels[i] ushr 16) and 0xFF) / 255f
                val wtSoft = (1f - m).coerceIn(0f, 1f)
                val wtPure = if (m <= 0.05f) 1f else 0f
                rPlain[i] = rf
                gPlain[i] = gf
                bPlain[i] = bf
                wSoft[i] = wtSoft
                rwSoft[i] = rf * wtSoft
                gwSoft[i] = gf * wtSoft
                bwSoft[i] = bf * wtSoft
                wPure[i] = wtPure
                rwPure[i] = rf * wtPure
                gwPure[i] = gf * wtPure
                bwPure[i] = bf * wtPure
            }

            boxBlur3Pass(rPlain, w, h, rWork, tmp)
            boxBlur3Pass(gPlain, w, h, rWork, tmp)
            boxBlur3Pass(bPlain, w, h, rWork, tmp)

            boxBlur3Pass(rwSoft, w, h, rWork, tmp)
            boxBlur3Pass(gwSoft, w, h, rWork, tmp)
            boxBlur3Pass(bwSoft, w, h, rWork, tmp)
            boxBlur3Pass(wSoft, w, h, rWork, tmp)

            boxBlur3Pass(rwPure, w, h, rWork, tmp)
            boxBlur3Pass(gwPure, w, h, rWork, tmp)
            boxBlur3Pass(bwPure, w, h, rWork, tmp)
            boxBlur3Pass(wPure, w, h, rWork, tmp)

            for (i in 0 until n) {
                val bp = wPure[i]
                val bs = wSoft[i]
                val rf: Float
                val gf: Float
                val bf: Float
                if (bp.isFinite() && bp >= 0.01f) {
                    rf = clamp01Finite(rwPure[i] / bp)
                    gf = clamp01Finite(gwPure[i] / bp)
                    bf = clamp01Finite(bwPure[i] / bp)
                } else if (bs.isFinite() && bs >= 0.02f) {
                    rf = clamp01Finite(rwSoft[i] / bs)
                    gf = clamp01Finite(gwSoft[i] / bs)
                    bf = clamp01Finite(bwSoft[i] / bs)
                } else {
                    rf = clamp01Finite(rPlain[i])
                    gf = clamp01Finite(gPlain[i])
                    bf = clamp01Finite(bPlain[i])
                }
                val ri = (rf * 255f).roundToInt().coerceIn(0, 255)
                val gi = (gf * 255f).roundToInt().coerceIn(0, 255)
                val bi = (bf * 255f).roundToInt().coerceIn(0, 255)
                pixels[i] = (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
            }

            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888, false, ColorSpace.get(ColorSpace.Named.SRGB))
            out.setPixels(pixels, 0, w, 0, 0, w, h)
            return out
        } finally {
            if (workSrc !== source) workSrc.recycle()
        }
    }

    /**
     * O(N) 3-pass separable box blur with clamp-to-edge boundaries.
     */
    fun boxBlur3Pass(data: FloatArray, width: Int, height: Int, radius: Int, scratch: FloatArray) {
        if (radius <= 0 || width <= 0 || height <= 0) return
        val n = width * height
        if (data.size < n || scratch.size < n) return
        val r = radius.coerceIn(1, min(max(width, height), 256))
        repeat(3) {
            boxBlurH(data, scratch, width, height, r)
            boxBlurV(scratch, data, width, height, r)
        }
    }

    private fun boxBlurH(src: FloatArray, dst: FloatArray, width: Int, height: Int, r: Int) {
        val invWin = 1f / (2 * r + 1).toFloat()
        for (y in 0 until height) {
            val row = y * width
            var acc = src[row] * (r + 1)
            for (x in 1..r) {
                acc += src[row + x.coerceAtMost(width - 1)]
            }
            for (x in 0 until width) {
                dst[row + x] = acc * invWin
                val addIdx = (x + r + 1).coerceAtMost(width - 1)
                val subIdx = (x - r).coerceAtLeast(0)
                acc += src[row + addIdx] - src[row + subIdx]
            }
        }
    }

    private fun boxBlurV(src: FloatArray, dst: FloatArray, width: Int, height: Int, r: Int) {
        val invWin = 1f / (2 * r + 1).toFloat()
        for (x in 0 until width) {
            var acc = src[x] * (r + 1)
            for (y in 1..r) {
                acc += src[y.coerceAtMost(height - 1) * width + x]
            }
            for (y in 0 until height) {
                dst[y * width + x] = acc * invWin
                val addY = (y + r + 1).coerceAtMost(height - 1)
                val subY = (y - r).coerceAtLeast(0)
                acc += src[addY * width + x] - src[subY * width + x]
            }
        }
    }
}
