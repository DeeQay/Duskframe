package com.example.imaging

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import com.example.math.ArgbBuffer
import kotlin.math.roundToInt

/**
 * Generates deterministic procedural test photos for Diagnostics self-tests
 * and "Load synthetic test photo" (allowing full emulator QA with an empty gallery).
 */
object SyntheticPhotoGenerator {

    fun generateTestPhoto(width: Int = 1200, height: Int = 1600): Bitmap {
        val bmp = Bitmap.createBitmap(
            width,
            height,
            Bitmap.Config.ARGB_8888,
            true,
            ColorSpace.get(ColorSpace.Named.SRGB)
        )
        bmp.eraseColor(Color.rgb(42, 68, 108))
        val canvas = Canvas(bmp)
        val w = width.toFloat()
        val h = height.toFloat()

        // Rich atmospheric twilight sky-to-terracotta gradient
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(42, 68, 108)
            shader = LinearGradient(
                0f, 0f, w * 0.2f, h,
                intArrayOf(
                    Color.rgb(28, 46, 84),
                    Color.rgb(74, 114, 152),
                    Color.rgb(209, 152, 108),
                    Color.rgb(48, 34, 42)
                ),
                floatArrayOf(0f, 0.38f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, w, h, bgPaint)

        // Glowing sun disc
        val sunPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(160, 224, 178, 126)
            shader = RadialGradient(
                w * 0.54f, h * 0.36f, w * 0.36f,
                intArrayOf(Color.rgb(255, 240, 200), Color.argb(0, 255, 190, 120)),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawCircle(w * 0.54f, h * 0.36f, w * 0.36f, sunPaint)

        // Foreground architectural silhouette & subject focal shape
        val fgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        fgPaint.color = Color.rgb(36, 40, 52)
        canvas.drawRoundRect(w * 0.30f, h * 0.42f, w * 0.70f, h * 0.92f, w * 0.08f, w * 0.08f, fgPaint)

        // Warm lit portrait circle inside upper silhouette
        fgPaint.color = Color.rgb(225, 182, 148)
        canvas.drawCircle(w * 0.50f, h * 0.35f, w * 0.11f, fgPaint)

        // Color calibration patches in lower center (inside screen crop)
        val patchColors = intArrayOf(
            Color.rgb(220, 68, 68),
            Color.rgb(72, 196, 122),
            Color.rgb(66, 138, 232),
            Color.rgb(240, 198, 68),
            Color.rgb(235, 235, 238),
            Color.rgb(40, 40, 44)
        )
        val patchW = (w * 0.36f) / patchColors.size
        val startX = w * 0.32f
        val patchTop = h * 0.66f
        val patchBot = h * 0.72f
        for (i in patchColors.indices) {
            fgPaint.color = patchColors[i]
            canvas.drawRect(startX + i * patchW, patchTop, startX + (i + 1) * patchW, patchBot, fgPaint)
        }

        // Fine vertical & horizontal accent lines for blur / sharpness verification
        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(140, 255, 245, 230)
            strokeWidth = (w / 300f).coerceAtLeast(2f)
        }
        for (i in 1..4) {
            val y = h * (0.14f + i * 0.05f)
            canvas.drawLine(w * 0.12f, y, w * 0.88f, y, linePaint)
        }
        bmp.setHasAlpha(false)
        return bmp
    }

    /**
     * Generates a bitmap with an asymmetric bright red/orange marker placed near center
     * (default 0.55, 0.44) so it stays >= 15% inside every frame edge after auto-zoom for
     * 90/180/270 rotations, flipH, and +/-30 deg straighten.
     */
    fun generateOrientationMarkerPhoto(
        width: Int = 360,
        height: Int = 420,
        markerU: Float = 0.55f,
        markerV: Float = 0.44f,
        radiusPx: Float = 12f
    ): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888, true, ColorSpace.get(ColorSpace.Named.SRGB))
        bmp.eraseColor(Color.rgb(24, 28, 36))
        val canvas = Canvas(bmp)
        val p = Paint().apply {
            color = Color.rgb(252, 56, 40)
            isAntiAlias = false
        }
        val cx = width * markerU
        val cy = height * markerV
        canvas.drawCircle(cx, cy, radiusPx, p)
        bmp.setHasAlpha(false)
        return bmp
    }

    /**
     * Generates a 10-stripe color calibration bitmap (R, G, B, C, M, Y, White, Black, 18% grey, skin tone).
     */
    fun generateColorPatchPhoto(stripeWidth: Int = 24, height: Int = 100): Pair<Bitmap, IntArray> {
        val colors = intArrayOf(
            Color.rgb(255, 0, 0),
            Color.rgb(0, 255, 0),
            Color.rgb(0, 0, 255),
            Color.rgb(0, 255, 255),
            Color.rgb(255, 0, 255),
            Color.rgb(255, 255, 0),
            Color.rgb(255, 255, 255),
            Color.rgb(0, 0, 0),
            Color.rgb(119, 119, 119),
            Color.rgb(214, 163, 132)
        )
        val width = stripeWidth * colors.size
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888, true, ColorSpace.get(ColorSpace.Named.SRGB))
        val canvas = Canvas(bmp)
        val paint = Paint().apply { isAntiAlias = false }
        for (i in colors.indices) {
            paint.color = colors[i]
            canvas.drawRect(
                (i * stripeWidth).toFloat(),
                0f,
                ((i + 1) * stripeWidth).toFloat(),
                height.toFloat(),
                paint
            )
        }
        bmp.setHasAlpha(false)
        return bmp to colors
    }

    /**
     * Generates a 4-band tone/color sweep bitmap (10%, 30%, 70%, 90% grey stripes plus a center chromatic patch).
     */
    fun generateToneSweepPhoto(width: Int = 240, height: Int = 240): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888, true, ColorSpace.get(ColorSpace.Named.SRGB))
        val canvas = Canvas(bmp)
        val paint = Paint().apply { isAntiAlias = false }
        val bands = intArrayOf(
            Color.rgb(26, 26, 26),    // ~10%
            Color.rgb(77, 77, 77),    // ~30%
            Color.rgb(179, 179, 179), // ~70%
            Color.rgb(230, 230, 230)  // ~90%
        )
        val bw = width / 4f
        for (i in bands.indices) {
            paint.color = bands[i]
            canvas.drawRect(i * bw, 0f, (i + 1) * bw, height.toFloat(), paint)
        }
        // Center warm saturated patch for saturation / warmth tests
        paint.color = Color.rgb(196, 128, 72)
        canvas.drawRect(width * 0.42f, height * 0.42f, width * 0.58f, height * 0.58f, paint)
        bmp.setHasAlpha(false)
        return bmp
    }

    /**
     * Generates high-contrast checkerboard for blur frequency reduction tests.
     */
    fun generateCheckerboard(width: Int = 320, height: Int = 400, cellPx: Int = 8): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888, false, ColorSpace.get(ColorSpace.Named.SRGB))
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            val cy = (y / cellPx) and 1
            for (x in 0 until width) {
                val cx = (x / cellPx) and 1
                pixels[y * width + x] = if ((cx xor cy) == 0) Color.WHITE else Color.BLACK
            }
        }
        bmp.setPixels(pixels, 0, width, 0, 0, width, height)
        return bmp
    }

    /**
     * Generates a red disc on blue background plus crisp grayscale mask bitmap for halo-free blur verification.
     */
    fun generateDiscAndMask(
        width: Int = 320,
        height: Int = 320,
        discRadiusPx: Float = 68f,
        fgColor: Int = Color.rgb(245, 20, 20),
        bgColor: Int = Color.rgb(20, 40, 240)
    ): Pair<Bitmap, Bitmap> {
        val src = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888, false, ColorSpace.get(ColorSpace.Named.SRGB))
        val mask = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888, false, ColorSpace.get(ColorSpace.Named.SRGB))
        val sp = IntArray(width * height)
        val mp = IntArray(width * height)
        val cx = width * 0.5f
        val cy = height * 0.5f
        val r2 = discRadiusPx * discRadiusPx
        for (y in 0 until height) {
            val dy = (y + 0.5f) - cy
            for (x in 0 until width) {
                val dx = (x + 0.5f) - cx
                val inside = dx * dx + dy * dy <= r2
                val idx = y * width + x
                sp[idx] = if (inside) fgColor else bgColor
                mp[idx] = if (inside) Color.WHITE else Color.BLACK
            }
        }
        src.setPixels(sp, 0, width, 0, 0, width, height)
        mask.setPixels(mp, 0, width, 0, 0, width, height)
        return src to mask
    }

    /**
     * Generates a white disc composited over bright green with a soft linear ramp of width `rampPx`,
     * for fringe/color-decontamination verification.
     */
    fun generateBlendedEdgeDiscAndMask(
        width: Int = 320,
        height: Int = 320,
        discRadiusPx: Float = 72f,
        rampPx: Float = 6f,
        fgRgb: Triple<Int, Int, Int> = Triple(245, 245, 245),
        bgRgb: Triple<Int, Int, Int> = Triple(10, 220, 20)
    ): Pair<Bitmap, Bitmap> {
        val src = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888, false, ColorSpace.get(ColorSpace.Named.SRGB))
        val mask = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888, false, ColorSpace.get(ColorSpace.Named.SRGB))
        val sp = IntArray(width * height)
        val mp = IntArray(width * height)
        val cx = width * 0.5f
        val cy = height * 0.5f
        val innerR = discRadiusPx - rampPx * 0.5f
        val outerR = discRadiusPx + rampPx * 0.5f

        for (y in 0 until height) {
            val dy = (y + 0.5f) - cy
            for (x in 0 until width) {
                val dx = (x + 0.5f) - cx
                val dist = kotlin.math.hypot(dx, dy)
                val m = ((outerR - dist) / rampPx).coerceIn(0f, 1f)
                val r = (bgRgb.first + (fgRgb.first - bgRgb.first) * m).roundToInt().coerceIn(0, 255)
                val g = (bgRgb.second + (fgRgb.second - bgRgb.second) * m).roundToInt().coerceIn(0, 255)
                val b = (bgRgb.third + (fgRgb.third - bgRgb.third) * m).roundToInt().coerceIn(0, 255)
                val mv = (m * 255f).roundToInt().coerceIn(0, 255)
                val idx = y * width + x
                sp[idx] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                mp[idx] = (0xFF shl 24) or (mv shl 16) or (mv shl 8) or mv
            }
        }
        src.setPixels(sp, 0, width, 0, 0, width, height)
        mask.setPixels(mp, 0, width, 0, 0, width, height)
        return src to mask
    }

    fun generateFlatGrey(width: Int, height: Int, lumaByte: Int = 200): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888, true, ColorSpace.get(ColorSpace.Named.SRGB))
        bmp.eraseColor(Color.rgb(lumaByte, lumaByte, lumaByte))
        bmp.setHasAlpha(false)
        return bmp
    }

    fun toArgbBuffer(bitmap: Bitmap): ArgbBuffer {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return ArgbBuffer(bitmap.width, bitmap.height, pixels)
    }
}
