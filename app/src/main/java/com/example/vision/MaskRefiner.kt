package com.example.vision

import android.graphics.Bitmap
import android.graphics.ColorSpace
import com.example.math.SliderMath
import com.example.model.NormalizedPoint
import com.example.renderer.SourceBlurEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.roundToInt

data class MaskRefinementResult(
    val maskBitmap: Bitmap,
    val coverageFraction: Float,
    val centroid: NormalizedPoint?
)

object MaskRefiner {

    /**
     * Upsamples raw mask confidence to guide bitmap dimensions, runs edge-aware guided filter
     * with source luma as guide (radius 8 px at 1024 scale, eps 1e-3), and returns the
     * guided-filtered confidence float array (0..1) so edgeSoftness changes only re-run threshold.
     */
    suspend fun guidedFilterConfidence(
        guideBitmap: Bitmap,
        rawMask: FloatArray,
        rawW: Int,
        rawH: Int
    ): FloatArray = withContext(Dispatchers.Default) {
        val w = guideBitmap.width
        val h = guideBitmap.height
        val n = w * h

        val guidePixels = IntArray(n)
        guideBitmap.getPixels(guidePixels, 0, w, 0, 0, w, h)
        val guideLuma = FloatArray(n)
        for (i in 0 until n) {
            val c = guidePixels[i]
            val r = ((c ushr 16) and 0xFF) / 255f
            val g = ((c ushr 8) and 0xFF) / 255f
            val b = (c and 0xFF) / 255f
            guideLuma[i] = 0.2126f * r + 0.7152f * g + 0.0722f * b
        }

        // Bilinearly upsample rawMask -> w x h
        val p = FloatArray(n)
        for (y in 0 until h) {
            val sy = (y + 0.5f) / h.toFloat() * rawH - 0.5f
            val y0 = sy.toInt().coerceIn(0, rawH - 1)
            val y1 = (y0 + 1).coerceAtMost(rawH - 1)
            val ty = (sy - y0).coerceIn(0f, 1f)
            for (x in 0 until w) {
                val sx = (x + 0.5f) / w.toFloat() * rawW - 0.5f
                val x0 = sx.toInt().coerceIn(0, rawW - 1)
                val x1 = (x0 + 1).coerceAtMost(rawW - 1)
                val tx = (sx - x0).coerceIn(0f, 1f)
                val v00 = rawMask[y0 * rawW + x0]
                val v10 = rawMask[y0 * rawW + x1]
                val v01 = rawMask[y1 * rawW + x0]
                val v11 = rawMask[y1 * rawW + x1]
                val top = v00 * (1f - tx) + v10 * tx
                val bot = v01 * (1f - tx) + v11 * tx
                p[y * w + x] = (top * (1f - ty) + bot * ty).coerceIn(0f, 1f)
            }
        }

        val radius = max(2, (8f * max(w, h) / 1024f).roundToInt())
        val eps = 1e-3f
        val scratch = FloatArray(n)

        val meanI = guideLuma.copyOf()
        val meanP = p.copyOf()
        val meanII = FloatArray(n) { guideLuma[it] * guideLuma[it] }
        val meanIP = FloatArray(n) { guideLuma[it] * p[it] }

        // Single-pass box filter matching standard guided filter
        boxOnce(meanI, w, h, radius, scratch)
        boxOnce(meanP, w, h, radius, scratch)
        boxOnce(meanII, w, h, radius, scratch)
        boxOnce(meanIP, w, h, radius, scratch)

        val a = FloatArray(n)
        val b = FloatArray(n)
        for (i in 0 until n) {
            val varI = max(0f, meanII[i] - meanI[i] * meanI[i])
            val covIP = meanIP[i] - meanI[i] * meanP[i]
            val ai = covIP / (varI + eps)
            a[i] = ai
            b[i] = meanP[i] - ai * meanI[i]
        }

        boxOnce(a, w, h, radius, scratch)
        boxOnce(b, w, h, radius, scratch)

        val q = FloatArray(n)
        for (i in 0 until n) {
            q[i] = (a[i] * guideLuma[i] + b[i]).coerceIn(0f, 1f)
        }
        q
    }

    /**
     * Applies base transition -> Edge shift (circular dilate/erode, radius = |shift|/100 * 12 px at 1024 scale)
     * -> Edge softness (Gaussian blur, radius = softness/100 * 12 px at 1024 scale),
     * and packs into ARGB_8888 grayscale bitmap (read via red channel in AGSL).
     */
    suspend fun buildThresholdedMaskBitmap(
        confidence: FloatArray,
        width: Int,
        height: Int,
        edgeSoftness: Int,
        edgeShift: Int = 0,
        dispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.Default
    ): MaskRefinementResult = withContext(dispatcher) {
        val ctx = coroutineContext
        ctx.ensureActive()
        val processed = applyEdgeShiftAndSoftness(
            confidence = confidence,
            width = width,
            height = height,
            edgeSoftness = edgeSoftness,
            edgeShift = edgeShift,
            checkCancel = { ctx.ensureActive() }
        )
        ctx.ensureActive()
        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        val n = w * h
        val pixels = IntArray(n)

        var sumWeight = 0.0
        var sumX = 0.0
        var sumY = 0.0
        var foregroundPixels = 0

        for (y in 0 until h) {
            if ((y and 31) == 0) ctx.ensureActive()
            val row = y * w
            for (x in 0 until w) {
                val idx = row + x
                val v = processed[idx].let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }
                if (v >= 0.5f) {
                    foregroundPixels++
                }
                if (v > 0.05f) {
                    sumWeight += v
                    sumX += v * ((x + 0.5) / w)
                    sumY += v * ((y + 0.5) / h)
                }
                val byteVal = (v * 255f).roundToInt().coerceIn(0, 255)
                pixels[idx] = (0xFF shl 24) or (byteVal shl 16) or (byteVal shl 8) or byteVal
            }
        }

        val coverage = foregroundPixels.toFloat() / n.coerceAtLeast(1).toFloat()
        val centroid = if (sumWeight > 1.0 && coverage >= 0.005f) {
            NormalizedPoint(
                (sumX / sumWeight).toFloat().coerceIn(0f, 1f),
                (sumY / sumWeight).toFloat().coerceIn(0f, 1f)
            )
        } else {
            null
        }

        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888, false, ColorSpace.get(ColorSpace.Named.SRGB))
        bmp.setPixels(pixels, 0, w, 0, 0, w, h)
        MaskRefinementResult(bmp, coverage, centroid)
    }

    /**
     * Pure CPU mask post-processing usable in JVM unit tests and runtime refinement.
     */
    fun applyEdgeShiftAndSoftness(
        confidence: FloatArray,
        width: Int,
        height: Int,
        edgeSoftness: Int,
        edgeShift: Int = 0,
        checkCancel: () -> Unit = {}
    ): FloatArray {
        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        val n = w * h
        require(confidence.size >= n) { "Confidence array size ${confidence.size} < $w*$h" }
        val scale = max(w, h).toFloat() / 1024f
        val baseEdge0 = 0.475f
        val baseEdge1 = 0.525f
        var work = FloatArray(n) { i ->
            val c = confidence[i].let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }
            SliderMath.smoothstep(baseEdge0, baseEdge1, c)
        }

        checkCancel()
        val clampedShift = edgeShift.coerceIn(-100, 100)
        if (clampedShift != 0) {
            val radiusPx = (kotlin.math.abs(clampedShift) / 100f) * 12f * scale
            work = morphologicalCircular(work, w, h, radiusPx, dilate = clampedShift > 0, checkCancel = checkCancel)
        }

        checkCancel()
        val clampedSoft = edgeSoftness.coerceIn(0, 100)
        if (clampedSoft > 0) {
            val blurRadiusPx = (clampedSoft / 100f) * 12f * scale
            if (blurRadiusPx.isFinite() && blurRadiusPx > 0.05f) {
                work = gaussianBlur(work, w, h, blurRadiusPx, checkCancel = checkCancel)
            }
        }
        return work
    }

    fun morphologicalCircular(
        src: FloatArray,
        width: Int,
        height: Int,
        radiusPx: Float,
        dilate: Boolean,
        checkCancel: () -> Unit = {}
    ): FloatArray {
        if (!radiusPx.isFinite() || radiusPx <= 1e-3f || width <= 0 || height <= 0) return src.copyOf()
        val rFloor = kotlin.math.floor(radiusPx).toInt()
        val rCeil = kotlin.math.ceil(radiusPx).toInt()
        val frac = (radiusPx - rFloor).coerceIn(0f, 1f)
        if (rCeil <= 0) return src.copyOf()
        if (frac < 1e-4f) {
            return morphologicalCircularInt(src, width, height, rFloor, dilate, checkCancel)
        }
        if (frac > 1f - 1e-4f) {
            return morphologicalCircularInt(src, width, height, rCeil, dilate, checkCancel)
        }
        val lo = morphologicalCircularInt(src, width, height, rFloor, dilate, checkCancel)
        val hi = morphologicalCircularInt(src, width, height, rCeil, dilate, checkCancel)
        return FloatArray(src.size) { i -> lo[i] + (hi[i] - lo[i]) * frac }
    }

    private fun morphologicalCircularInt(
        src: FloatArray,
        width: Int,
        height: Int,
        r: Int,
        dilate: Boolean,
        checkCancel: () -> Unit = {}
    ): FloatArray {
        if (r <= 0) return src.copyOf()
        val n = width * height
        // Fast O(N) separable box extrema to prune flat interior/exterior regions
        val boxExt = boxExtrema(src, width, height, r, dilate)
        val out = FloatArray(n)
        val r2 = r * r

        // Precompute horizontal chord half-widths for each dy in -r..r
        val dxMaxForDy = IntArray(2 * r + 1)
        for (dy in -r..r) {
            dxMaxForDy[dy + r] = kotlin.math.sqrt((r2 - dy * dy).toDouble()).toInt()
        }

        val targetLimit = if (dilate) 1f else 0f
        for (y in 0 until height) {
            if ((y and 31) == 0) checkCancel()
            val row = y * width
            for (x in 0 until width) {
                val idx = row + x
                val ext = boxExt[idx]
                val cur = src[idx]
                if ((dilate && ext <= cur) || (!dilate && ext >= cur)) {
                    out[idx] = cur
                    continue
                }
                var best = cur
                var dy = -r
                while (dy <= r) {
                    val sy = (y + dy).coerceIn(0, height - 1)
                    val sRow = sy * width
                    val dxLim = dxMaxForDy[dy + r]
                    val xStart = (x - dxLim).coerceAtLeast(0)
                    val xEnd = (x + dxLim).coerceAtMost(width - 1)
                    var sx = xStart
                    if (dilate) {
                        while (sx <= xEnd) {
                            val v = src[sRow + sx]
                            if (v > best) best = v
                            if (best >= targetLimit) break
                            sx++
                        }
                        if (best >= targetLimit) break
                    } else {
                        while (sx <= xEnd) {
                            val v = src[sRow + sx]
                            if (v < best) best = v
                            if (best <= targetLimit) break
                            sx++
                        }
                        if (best <= targetLimit) break
                    }
                    dy++
                }
                out[idx] = best
            }
        }
        return out
    }

    private fun boxExtrema(src: FloatArray, width: Int, height: Int, r: Int, isMax: Boolean): FloatArray {
        val hTmp = FloatArray(src.size)
        val out = FloatArray(src.size)
        val deque = IntArray(max(width, height) + 2)
        // Horizontal sliding window extrema
        for (y in 0 until height) {
            val row = y * width
            var head = 0
            var tail = 0
            for (x in 0 until width + r) {
                val addX = x.coerceAtMost(width - 1)
                if (x < width) {
                    val v = src[row + addX]
                    while (tail > head) {
                        val lastIdx = deque[tail - 1]
                        val lastV = src[row + lastIdx]
                        if (if (isMax) lastV <= v else lastV >= v) tail-- else break
                    }
                    deque[tail++] = x
                }
                val outX = x - r
                if (outX >= 0) {
                    val minValid = outX - r
                    while (head < tail && deque[head] < minValid) head++
                    hTmp[row + outX] = src[row + deque[head]]
                }
            }
        }
        // Vertical sliding window extrema
        for (x in 0 until width) {
            var head = 0
            var tail = 0
            for (y in 0 until height + r) {
                if (y < height) {
                    val v = hTmp[y * width + x]
                    while (tail > head) {
                        val lastIdx = deque[tail - 1]
                        val lastV = hTmp[lastIdx * width + x]
                        if (if (isMax) lastV <= v else lastV >= v) tail-- else break
                    }
                    deque[tail++] = y
                }
                val outY = y - r
                if (outY >= 0) {
                    val minValid = outY - r
                    while (head < tail && deque[head] < minValid) head++
                    out[outY * width + x] = hTmp[deque[head] * width + x]
                }
            }
        }
        return out
    }

    fun gaussianBlur(
        src: FloatArray,
        width: Int,
        height: Int,
        radiusPx: Float,
        checkCancel: () -> Unit = {}
    ): FloatArray {
        if (!radiusPx.isFinite() || radiusPx <= 0f || width <= 0 || height <= 0) return src.copyOf()
        val k = kotlin.math.ceil(radiusPx).toInt().coerceIn(1, 32)
        val sigma = max(0.45f, radiusPx * 0.5f)
        val kernel = FloatArray(2 * k + 1)
        val twoSigmaSq = 2f * sigma * sigma
        var sum = 0f
        for (i in -k..k) {
            val w = kotlin.math.exp(-(i * i) / twoSigmaSq)
            kernel[i + k] = w
            sum += w
        }
        if (sum > 0f) {
            for (i in kernel.indices) kernel[i] /= sum
        }

        val tmp = FloatArray(src.size)
        val dst = FloatArray(src.size)
        for (y in 0 until height) {
            if ((y and 31) == 0) checkCancel()
            val row = y * width
            for (x in 0 until width) {
                var acc = 0f
                for (dx in -k..k) {
                    val sx = (x + dx).coerceIn(0, width - 1)
                    acc += src[row + sx] * kernel[dx + k]
                }
                tmp[row + x] = acc
            }
        }
        for (y in 0 until height) {
            if ((y and 31) == 0) checkCancel()
            val row = y * width
            for (x in 0 until width) {
                var acc = 0f
                for (dy in -k..k) {
                    val sy = (y + dy).coerceIn(0, height - 1)
                    acc += tmp[sy * width + x] * kernel[dy + k]
                }
                dst[row + x] = if (acc.isFinite()) acc.coerceIn(0f, 1f) else 0f
            }
        }
        return dst
    }

    fun confidenceFromGrayscaleBitmap(bitmap: Bitmap): FloatArray {
        val n = bitmap.width * bitmap.height
        val pixels = IntArray(n)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return FloatArray(n) { i -> ((pixels[i] ushr 16) and 0xFF) / 255f }
    }

    fun confidenceToGrayscaleBitmap(confidence: FloatArray, width: Int, height: Int): Bitmap {
        val pixels = IntArray(width * height) { i ->
            val v = (confidence[i].coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888, false, ColorSpace.get(ColorSpace.Named.SRGB)).apply {
            setPixels(pixels, 0, width, 0, 0, width, height)
        }
    }

    private fun boxOnce(data: FloatArray, width: Int, height: Int, r: Int, scratch: FloatArray) {
        if (r <= 0) return
        val inv = 1f / (2 * r + 1).toFloat()
        for (y in 0 until height) {
            val row = y * width
            var acc = data[row] * (r + 1)
            for (x in 1..r) acc += data[row + x.coerceAtMost(width - 1)]
            for (x in 0 until width) {
                scratch[row + x] = acc * inv
                acc += data[row + (x + r + 1).coerceAtMost(width - 1)] - data[row + (x - r).coerceAtLeast(0)]
            }
        }
        for (x in 0 until width) {
            var acc = scratch[x] * (r + 1)
            for (y in 1..r) acc += scratch[y.coerceAtMost(height - 1) * width + x]
            for (y in 0 until height) {
                data[y * width + x] = acc * inv
                acc += scratch[(y + r + 1).coerceAtMost(height - 1) * width + x] - scratch[(y - r).coerceAtLeast(0) * width + x]
            }
        }
    }
}
