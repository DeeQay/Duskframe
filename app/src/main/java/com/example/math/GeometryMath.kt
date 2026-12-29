package com.example.math

import com.example.model.AspectMode
import com.example.model.Geometry
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

data class SizeInt(val width: Int, val height: Int)

data class Vec2(val x: Float, val y: Float)

/**
 * Row-major 3x3 affine/projective matrix.
 */
class Mat3(val m: FloatArray) {
    init {
        require(m.size == 9) { "Mat3 requires 9 floats" }
    }

    fun map(x: Float, y: Float): Vec2 {
        val nx = m[0] * x + m[1] * y + m[2]
        val ny = m[3] * x + m[4] * y + m[5]
        val nw = m[6] * x + m[7] * y + m[8]
        return if (abs(nw) > 1e-8f && abs(nw - 1f) > 1e-6f) {
            Vec2(nx / nw, ny / nw)
        } else {
            Vec2(nx, ny)
        }
    }

    fun invert(): Mat3 {
        val a00 = m[0]; val a01 = m[1]; val a02 = m[2]
        val a10 = m[3]; val a11 = m[4]; val a12 = m[5]
        val a20 = m[6]; val a21 = m[7]; val a22 = m[8]

        val b01 = a22 * a11 - a12 * a21
        val b11 = -a22 * a10 + a12 * a20
        val b21 = a21 * a10 - a11 * a20

        val det = a00 * b01 + a01 * b11 + a02 * b21
        require(abs(det) > 1e-12f) { "Singular matrix cannot be inverted" }
        val invDet = 1f / det

        return Mat3(
            floatArrayOf(
                b01 * invDet,
                (-a22 * a01 + a02 * a21) * invDet,
                (a12 * a01 - a02 * a11) * invDet,
                b11 * invDet,
                (a22 * a00 - a02 * a20) * invDet,
                (-a12 * a00 + a02 * a10) * invDet,
                b21 * invDet,
                (-a21 * a00 + a01 * a20) * invDet,
                (a11 * a00 - a01 * a10) * invDet
            )
        )
    }

    operator fun times(other: Mat3): Mat3 {
        val out = FloatArray(9)
        for (r in 0 until 3) {
            for (c in 0 until 3) {
                out[r * 3 + c] =
                    m[r * 3 + 0] * other.m[0 * 3 + c] +
                        m[r * 3 + 1] * other.m[1 * 3 + c] +
                        m[r * 3 + 2] * other.m[2 * 3 + c]
            }
        }
        return Mat3(out)
    }

    /**
     * Column-major order for AGSL `uniform float3x3`.
     */
    fun toColumnMajorArray(): FloatArray = floatArrayOf(
        m[0], m[3], m[6],
        m[1], m[4], m[7],
        m[2], m[5], m[8]
    )

    companion object {
        fun identity(): Mat3 = Mat3(
            floatArrayOf(
                1f, 0f, 0f,
                0f, 1f, 0f,
                0f, 0f, 1f
            )
        )
    }
}

object GeometryMath {

    fun rotatedSourceSize(sourceW: Int, sourceH: Int, rotation90: Int): SizeInt {
        val norm = ((rotation90 % 360) + 360) % 360
        return if (norm == 90 || norm == 270) {
            SizeInt(sourceH.coerceAtLeast(1), sourceW.coerceAtLeast(1))
        } else {
            SizeInt(sourceW.coerceAtLeast(1), sourceH.coerceAtLeast(1))
        }
    }

    fun outputSizeForAspect(
        aspectMode: AspectMode,
        screenW: Int,
        screenH: Int,
        sourceW: Int,
        sourceH: Int,
        rotation90: Int = 0,
        isLandscape: Boolean = false
    ): SizeInt {
        val shortScreen = min(screenW, screenH).coerceAtLeast(1)
        return when (aspectMode) {
            AspectMode.RATIO_9_20 -> {
                val longSide = (shortScreen * 20f / 9f).roundToInt().coerceAtLeast(1)
                if (isLandscape) SizeInt(longSide, shortScreen) else SizeInt(shortScreen, longSide)
            }
            AspectMode.RATIO_9_16 -> {
                val longSide = (shortScreen * 16f / 9f).roundToInt().coerceAtLeast(1)
                if (isLandscape) SizeInt(longSide, shortScreen) else SizeInt(shortScreen, longSide)
            }
            AspectMode.RATIO_4_5 -> {
                val longSide = (shortScreen * 5f / 4f).roundToInt().coerceAtLeast(1)
                if (isLandscape) SizeInt(longSide, shortScreen) else SizeInt(shortScreen, longSide)
            }
            AspectMode.RATIO_1_1 -> SizeInt(shortScreen, shortScreen)
            AspectMode.ORIGINAL -> {
                val rot = rotatedSourceSize(sourceW, sourceH, rotation90)
                if (rot.width >= rot.height) {
                    val w = (shortScreen * (rot.width.toFloat() / rot.height.toFloat())).roundToInt().coerceAtLeast(1)
                    SizeInt(w, shortScreen)
                } else {
                    val h = (shortScreen * (rot.height.toFloat() / rot.width.toFloat())).roundToInt().coerceAtLeast(1)
                    SizeInt(shortScreen, h)
                }
            }
        }
    }

    /**
     * Wallpaper setting is allowed only for portrait outputs whose aspect ratio is within 3%
     * of the portrait screen aspect ratio.
     */
    fun canSetAsWallpaper(
        geometry: Geometry,
        screenW: Int,
        screenH: Int,
        sourceW: Int,
        sourceH: Int
    ): Boolean {
        if (geometry.isLandscape && geometry.aspectMode != AspectMode.RATIO_1_1 && geometry.aspectMode != AspectMode.ORIGINAL) {
            return false
        }
        val outSize = outputSizeForAspect(
            aspectMode = geometry.aspectMode,
            screenW = screenW,
            screenH = screenH,
            sourceW = sourceW,
            sourceH = sourceH,
            rotation90 = geometry.rotation90,
            isLandscape = geometry.isLandscape
        )
        if (outSize.height <= outSize.width) return false
        val shortScreen = min(screenW, screenH).coerceAtLeast(1).toDouble()
        val longScreen = max(screenW, screenH).coerceAtLeast(1).toDouble()
        val screenRatio = shortScreen / longScreen
        val outRatio = outSize.width.toDouble() / outSize.height.toDouble()
        return abs(outRatio - screenRatio) / screenRatio <= 0.03 + 1e-6
    }

    /**
     * Source pixels per output pixel at zoom = 1, straighten = 0.
     */
    fun baseScale(rotW: Int, rotH: Int, outW: Int, outH: Int): Float {
        return min(rotW.toFloat() / outW.toFloat(), rotH.toFloat() / outH.toFloat())
    }

    fun sourcePixelsPerOutputPixel(
        sourceW: Int,
        sourceH: Int,
        outW: Int,
        outH: Int,
        geometry: Geometry
    ): Float {
        val rot = rotatedSourceSize(sourceW, sourceH, geometry.rotation90)
        val s0 = baseScale(rot.width, rot.height, outW, outH)
        return s0 / geometry.zoom.coerceAtLeast(1f)
    }

    /**
     * Maps frame UV (0..1) -> rotated source UV (0..1), before flipH and rotation90.
     */
    fun frameToRotatedSourceMatrix(
        rotW: Int,
        rotH: Int,
        outW: Int,
        outH: Int,
        zoom: Float,
        panX: Float,
        panY: Float,
        straightenDeg: Float
    ): Mat3 {
        val s0 = baseScale(rotW, rotH, outW, outH)
        val scale = s0 / zoom.coerceAtLeast(1e-4f)
        val rad = straightenDeg * (PI / 180.0)
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()

        val ow = outW.toFloat()
        val oh = outH.toFloat()
        val rw = rotW.toFloat()
        val rh = rotH.toFloat()

        // rx = (0.5 + panX) + ( (u-0.5)*ow*c - (v-0.5)*oh*s ) * scale / rw
        // ry = (0.5 + panY) + ( (u-0.5)*ow*s + (v-0.5)*oh*c ) * scale / rh
        val a = (ow * c * scale) / rw
        val b = (-oh * s * scale) / rw
        val tx = (0.5f + panX) - 0.5f * (a + b)

        val d = (ow * s * scale) / rh
        val e = (oh * c * scale) / rh
        val ty = (0.5f + panY) - 0.5f * (d + e)

        return Mat3(
            floatArrayOf(
                a, b, tx,
                d, e, ty,
                0f, 0f, 1f
            )
        )
    }

    /**
     * Maps rotated/flipped view UV (0..1) -> unrotated source UV (0..1).
     */
    fun rotatedToSourceMatrix(rotation90: Int, flipH: Boolean): Mat3 {
        val flipMat = if (flipH) {
            Mat3(floatArrayOf(-1f, 0f, 1f, 0f, 1f, 0f, 0f, 0f, 1f))
        } else {
            Mat3.identity()
        }
        val normRot = ((rotation90 % 360) + 360) % 360
        // Visual CW rotation of image by `normRot` degrees means:
        // 0:   sx = rx,     sy = ry
        // 90:  sx = ry,     sy = 1 - rx
        // 180: sx = 1 - rx, sy = 1 - ry
        // 270: sx = 1 - ry, sy = rx
        val rotMat = when (normRot) {
            90 -> Mat3(floatArrayOf(0f, 1f, 0f, -1f, 0f, 1f, 0f, 0f, 1f))
            180 -> Mat3(floatArrayOf(-1f, 0f, 1f, 0f, -1f, 1f, 0f, 0f, 1f))
            270 -> Mat3(floatArrayOf(0f, -1f, 1f, 1f, 0f, 0f, 0f, 0f, 1f))
            else -> Mat3.identity()
        }
        return rotMat * flipMat
    }

    /**
     * Full 3x3 matrix mapping normalized frame UV (0..1) -> normalized original source UV (0..1).
     */
    fun frameToSourceMatrix(
        sourceW: Int,
        sourceH: Int,
        outW: Int,
        outH: Int,
        geometry: Geometry
    ): Mat3 {
        val rot = rotatedSourceSize(sourceW, sourceH, geometry.rotation90)
        val f2r = frameToRotatedSourceMatrix(
            rotW = rot.width,
            rotH = rot.height,
            outW = outW,
            outH = outH,
            zoom = geometry.zoom,
            panX = geometry.panX,
            panY = geometry.panY,
            straightenDeg = geometry.straighten
        )
        val r2s = rotatedToSourceMatrix(geometry.rotation90, geometry.flipH)
        return r2s * f2r
    }

    /**
     * Checks whether all 4 frame corners map inside [0, 1]^2 of source UV.
     */
    fun isFrameCovered(
        sourceW: Int,
        sourceH: Int,
        outW: Int,
        outH: Int,
        geometry: Geometry,
        epsilon: Float = 1e-5f
    ): Boolean {
        val mat = frameToSourceMatrix(sourceW, sourceH, outW, outH, geometry)
        val corners = arrayOf(
            0f to 0f,
            1f to 0f,
            0f to 1f,
            1f to 1f
        )
        for ((u, v) in corners) {
            val pt = mat.map(u, v)
            if (pt.x < -epsilon || pt.x > 1f + epsilon || pt.y < -epsilon || pt.y > 1f + epsilon) {
                return false
            }
        }
        return true
    }

    /**
     * Minimum zoom needed for a given straighten angle so the rotated frame fits inside the source.
     * Uses binary search over [1, 8] + analytical lower bound check for exact coverage.
     */
    fun minZoomForStraighten(
        sourceW: Int,
        sourceH: Int,
        outW: Int,
        outH: Int,
        rotation90: Int,
        straightenDeg: Float
    ): Float {
        val rot = rotatedSourceSize(sourceW, sourceH, rotation90)
        val s0 = baseScale(rot.width, rot.height, outW, outH)
        val rad = straightenDeg * (PI / 180.0)
        val c = abs(cos(rad)).toFloat()
        val s = abs(sin(rad)).toFloat()
        val reqX = (outW * c + outH * s) * s0 / rot.width.toFloat()
        val reqY = (outW * s + outH * c) * s0 / rot.height.toFloat()
        val analytical = max(1f, max(reqX, reqY))

        // Verify via binary search on the centered frame corners to guard float rounding
        var lo = max(1f, analytical - 0.01f)
        var hi = min(8f, max(lo, analytical + 0.05f))
        if (!isFrameCovered(sourceW, sourceH, outW, outH, Geometry(zoom = hi, rotation90 = rotation90, straighten = straightenDeg), epsilon = 0f)) {
            hi = 8f
        }
        repeat(24) {
            val mid = (lo + hi) * 0.5f
            val g = Geometry(zoom = mid, rotation90 = rotation90, straighten = straightenDeg)
            if (isFrameCovered(sourceW, sourceH, outW, outH, g, epsilon = 0f)) {
                hi = mid
            } else {
                lo = mid
            }
        }
        return hi.coerceIn(1f, 8f)
    }

    fun maxPanBounds(
        sourceW: Int,
        sourceH: Int,
        outW: Int,
        outH: Int,
        zoom: Float,
        rotation90: Int,
        straightenDeg: Float
    ): Vec2 {
        val rot = rotatedSourceSize(sourceW, sourceH, rotation90)
        val s0 = baseScale(rot.width, rot.height, outW, outH)
        val scale = s0 / zoom.coerceAtLeast(1e-4f)
        val rad = straightenDeg * (PI / 180.0)
        val c = abs(cos(rad)).toFloat()
        val s = abs(sin(rad)).toFloat()

        val halfW = 0.5f * (outW * c + outH * s) * scale / rot.width.toFloat()
        val halfH = 0.5f * (outW * s + outH * c) * scale / rot.height.toFloat()

        return Vec2(
            x = max(0f, 0.5f - halfW),
            y = max(0f, 0.5f - halfH)
        )
    }

    /**
     * Enforces coverage constraint by increasing zoom if necessary and clamping pan.
     */
    fun constrain(
        geometry: Geometry,
        sourceW: Int,
        sourceH: Int,
        outW: Int,
        outH: Int
    ): Geometry {
        val norm = geometry.normalized()
        val minZ = minZoomForStraighten(
            sourceW = sourceW,
            sourceH = sourceH,
            outW = outW,
            outH = outH,
            rotation90 = norm.rotation90,
            straightenDeg = norm.straighten
        )
        val clampedZoom = norm.zoom.coerceIn(minZ, 8f)
        val bounds = maxPanBounds(
            sourceW = sourceW,
            sourceH = sourceH,
            outW = outW,
            outH = outH,
            zoom = clampedZoom,
            rotation90 = norm.rotation90,
            straightenDeg = norm.straighten
        )
        val epsShrink = 1e-5f
        val maxX = max(0f, bounds.x - epsShrink)
        val maxY = max(0f, bounds.y - epsShrink)
        var result = norm.copy(
            zoom = clampedZoom,
            panX = norm.panX.coerceIn(-maxX, maxX),
            panY = norm.panY.coerceIn(-maxY, maxY)
        )
        if (!isFrameCovered(sourceW, sourceH, outW, outH, result, epsilon = 1e-5f)) {
            result = result.copy(zoom = min(8f, result.zoom + 1e-3f))
            val b2 = maxPanBounds(sourceW, sourceH, outW, outH, result.zoom, result.rotation90, result.straighten)
            result = result.copy(
                panX = result.panX.coerceIn(-b2.x, b2.x),
                panY = result.panY.coerceIn(-b2.y, b2.y)
            )
        }
        return result
    }

    /**
     * Updates zoom and pan so the source point under `focalFrameUv` stays anchored during pinch/double-tap.
     */
    fun zoomAtFocalPoint(
        current: Geometry,
        targetZoom: Float,
        focalFrameUv: Vec2,
        sourceW: Int,
        sourceH: Int,
        outW: Int,
        outH: Int
    ): Geometry {
        val rot = rotatedSourceSize(sourceW, sourceH, current.rotation90)
        val f2rOld = frameToRotatedSourceMatrix(
            rot.width, rot.height, outW, outH,
            current.zoom, current.panX, current.panY, current.straighten
        )
        val anchorRot = f2rOld.map(focalFrameUv.x, focalFrameUv.y)

        val minZ = minZoomForStraighten(sourceW, sourceH, outW, outH, current.rotation90, current.straighten)
        val clampedZoom = targetZoom.coerceIn(minZ, 8f)
        val f2rZeroPan = frameToRotatedSourceMatrix(
            rot.width, rot.height, outW, outH,
            clampedZoom, 0f, 0f, current.straighten
        )
        val newAtFocalZeroPan = f2rZeroPan.map(focalFrameUv.x, focalFrameUv.y)
        val newPanX = anchorRot.x - newAtFocalZeroPan.x
        val newPanY = anchorRot.y - newAtFocalZeroPan.y

        return constrain(
            current.copy(zoom = clampedZoom, panX = newPanX, panY = newPanY),
            sourceW, sourceH, outW, outH
        )
    }

    /**
     * Applies a screen-space pan delta (dx, dy in normalized frame units 0..1).
     */
    fun panByFrameDelta(
        current: Geometry,
        deltaFrameX: Float,
        deltaFrameY: Float,
        sourceW: Int,
        sourceH: Int,
        outW: Int,
        outH: Int,
        allowRubberBand: Boolean = false
    ): Geometry {
        val rot = rotatedSourceSize(sourceW, sourceH, current.rotation90)
        val s0 = baseScale(rot.width, rot.height, outW, outH)
        val scale = s0 / current.zoom.coerceAtLeast(1e-4f)
        val rad = current.straighten * (PI / 180.0)
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()

        // Dragging content right (+deltaFrameX) moves crop window left (-pan).
        val dfx = -deltaFrameX * outW.toFloat()
        val dfy = -deltaFrameY * outH.toFloat()
        val dsx = (dfx * c - dfy * s) * scale / rot.width.toFloat()
        val dsy = (dfx * s + dfy * c) * scale / rot.height.toFloat()

        val next = current.copy(
            panX = current.panX + dsx,
            panY = current.panY + dsy
        )
        return if (allowRubberBand) next else constrain(next, sourceW, sourceH, outW, outH)
    }

    fun rotate90CW(
        current: Geometry,
        sourceW: Int,
        sourceH: Int,
        outW: Int,
        outH: Int
    ): Geometry {
        val step = if (current.flipH) 270 else 90
        val nextRot = (current.rotation90 + step) % 360
        // Rotate pan vector by 90 deg CW in screen space
        val nextPanX = -current.panY
        val nextPanY = current.panX
        return constrain(
            current.copy(rotation90 = nextRot, panX = nextPanX, panY = nextPanY),
            sourceW, sourceH, outW, outH
        )
    }

    fun flipHorizontal(
        current: Geometry,
        sourceW: Int,
        sourceH: Int,
        outW: Int,
        outH: Int
    ): Geometry {
        return constrain(
            current.copy(flipH = !current.flipH, panX = -current.panX),
            sourceW, sourceH, outW, outH
        )
    }
}
