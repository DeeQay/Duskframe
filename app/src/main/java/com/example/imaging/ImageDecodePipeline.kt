package com.example.imaging

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.media.ExifInterface
import com.example.math.GeometryMath
import com.example.math.Mat3
import com.example.math.SizeInt
import com.example.model.Geometry
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

sealed class ImportDecodeException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class CorruptOrUnsupported(cause: Throwable? = null) :
        ImportDecodeException("Could not open image. The file may be corrupt or unsupported.", cause)

    class TooSmall(val shortSide: Int) :
        ImportDecodeException("Image is too small ($shortSide px; minimum short side is 200 px).")

    class StorageFull(cause: Throwable? = null) :
        ImportDecodeException("Not enough storage space to import or save.", cause)
}

data class ExportTextureSlice(
    val bitmap: Bitmap,
    val fullToSubMatrix: Mat3
)

object ImageDecodePipeline {
    const val MAX_GPU_TEXTURE_DIM = 4096
    const val MAX_IMPORT_PIXELS = 100_000_000L
    const val MAX_EXPORT_FULL_DECODE_PIXELS = 40_000_000L
    const val MIN_SHORT_SIDE = 200

    fun validateDimensions(width: Int, height: Int) {
        if (width <= 0 || height <= 0) {
            throw ImportDecodeException.CorruptOrUnsupported()
        }
        val shortSide = min(width, height)
        if (shortSide < MIN_SHORT_SIDE) {
            throw ImportDecodeException.TooSmall(shortSide)
        }
    }

    /**
     * Reads upright image dimensions (accounting for EXIF via ImageDecoder) without keeping full pixels.
     * Validates >= 200 px short side and downsamples > 100 MP images on import.
     */
    fun validateAndNormalizeImportedSource(sourceFile: File): SizeInt {
        if (!sourceFile.exists() || sourceFile.length() == 0L) {
            throw ImportDecodeException.CorruptOrUnsupported()
        }
        var headerWidth = 0
        var headerHeight = 0
        val probeOk = runCatching {
            val source = ImageDecoder.createSource(sourceFile)
            val probeBitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                headerWidth = info.size.width
                headerHeight = info.size.height
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                decoder.isMutableRequired = false
                val longSide = max(headerWidth, headerHeight).coerceAtLeast(1)
                val sample = max(1, longSide / 256)
                decoder.setTargetSampleSize(sample)
            }
            probeBitmap.recycle()
        }.isSuccess
        if (!probeOk || headerWidth <= 0 || headerHeight <= 0) {
            val fallbackSize = probeBoundsWithExif(sourceFile)
            headerWidth = fallbackSize.width
            headerHeight = fallbackSize.height
        }

        validateDimensions(headerWidth, headerHeight)

        val totalPixels = headerWidth.toLong() * headerHeight.toLong()
        if (totalPixels > MAX_IMPORT_PIXELS) {
            // Downsample huge (> 100 MP) image on import so it fits <= 100 MP
            val scale = kotlin.math.sqrt(MAX_IMPORT_PIXELS.toDouble() / totalPixels.toDouble())
            val targetW = (headerWidth * scale).roundToInt().coerceAtLeast(MIN_SHORT_SIDE)
            val targetH = (headerHeight * scale).roundToInt().coerceAtLeast(MIN_SHORT_SIDE)
            val downsampled = decodeExactSize(sourceFile, targetW, targetH)
            val tmp = File(sourceFile.parentFile, "${sourceFile.name}.ds.tmp")
            try {
                FileOutputStream(tmp).use { out ->
                    if (!downsampled.compress(Bitmap.CompressFormat.JPEG, 96, out)) {
                        throw IOException("Compress failed")
                    }
                }
                if (!tmp.renameTo(sourceFile)) {
                    tmp.copyTo(sourceFile, overwrite = true)
                    tmp.delete()
                }
                return SizeInt(downsampled.width, downsampled.height)
            } catch (e: IOException) {
                tmp.delete()
                throw ImportDecodeException.StorageFull(e)
            } finally {
                downsampled.recycle()
            }
        }
        return SizeInt(headerWidth, headerHeight)
    }

    fun decodeForPreview(sourceFile: File, screenLongSide: Int): Bitmap {
        val targetMax = min(2 * screenLongSide, MAX_GPU_TEXTURE_DIM).coerceAtMost(MAX_GPU_TEXTURE_DIM)
        return decodeBounded(sourceFile, targetMax)
    }

    fun decodeBounded(sourceFile: File, maxLongSide: Int): Bitmap {
        val cap = maxLongSide.coerceIn(64, MAX_GPU_TEXTURE_DIM)
        val decoded = runCatching {
            val source = ImageDecoder.createSource(sourceFile)
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                decoder.isMutableRequired = false
                val w = info.size.width.coerceAtLeast(1)
                val h = info.size.height.coerceAtLeast(1)
                val longSide = max(w, h)
                if (longSide > cap) {
                    val sample = computePowerOfTwoSampleSize(longSide, cap)
                    if (sample > 1) {
                        decoder.setTargetSampleSize(sample)
                    } else {
                        val scale = cap.toFloat() / longSide.toFloat()
                        decoder.setTargetSize(
                            (w * scale).roundToInt().coerceAtLeast(1),
                            (h * scale).roundToInt().coerceAtLeast(1)
                        )
                    }
                }
            }
        }.getOrElse {
            decodeBoundedWithBitmapFactory(sourceFile, cap)
        }

        return normalizeDecodedBitmap(decoded, cap)
    }

    internal fun normalizeDecodedBitmap(
        decoded: Bitmap,
        cap: Int,
        ensureOpaque: (Bitmap) -> Bitmap = ::ensureOpaqueSrgb,
        ensureMax: (Bitmap, Int) -> Bitmap = ::ensureMaxLongSide
    ): Bitmap {
        val opaque = ensureOpaque(decoded)
        if (opaque !== decoded && !decoded.isRecycled) decoded.recycle()
        val capped = ensureMax(opaque, cap)
        if (capped !== opaque && !opaque.isRecycled) opaque.recycle()
        return capped
    }

    fun decodeSoftwareBitmap(file: File): Bitmap {
        return runCatching {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { d, _, _ ->
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                d.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            }
        }.getOrElse {
            decodeWithBitmapFactoryAndExif(file, sampleSize = 1)
        }
    }

    private fun decodeExactSize(sourceFile: File, targetW: Int, targetH: Int): Bitmap {
        val decoded = runCatching {
            val source = ImageDecoder.createSource(sourceFile)
            ImageDecoder.decodeBitmap(source) { decoder, _, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                decoder.setTargetSize(targetW, targetH)
            }
        }.getOrElse {
            val full = decodeBoundedWithBitmapFactory(sourceFile, max(targetW, targetH))
            val scaled = Bitmap.createScaledBitmap(full, targetW, targetH, true)
            if (scaled !== full) full.recycle()
            scaled
        }
        val opaque = ensureOpaqueSrgb(decoded)
        if (opaque !== decoded) decoded.recycle()
        return opaque
    }

    /**
     * Export decode per Section 5:
     * Smallest sample size so full decode <= 40 MP and crop region >= output resolution where allowed.
     * Cuts AABB of rotated frame + blur margin on CPU, then progressive-halves to <= 1.5x output density & <= 4096 px.
     */
    fun decodeForExport(
        sourceFile: File,
        sourceFullW: Int,
        sourceFullH: Int,
        outW: Int,
        outH: Int,
        geometry: Geometry,
        blurRadiusOutputPx: Float,
        forceHalfRes: Boolean = false
    ): ExportTextureSlice {
        val fullPixels = sourceFullW.toLong() * sourceFullH.toLong()
        var sample = 1
        while ((fullPixels / (sample.toLong() * sample.toLong())) > MAX_EXPORT_FULL_DECODE_PIXELS) {
            sample *= 2
        }
        // Also check if sample*2 still leaves crop >= out resolution
        val fullSpp = GeometryMath.sourcePixelsPerOutputPixel(sourceFullW, sourceFullH, outW, outH, geometry)
        val minRequiredSpp = if (forceHalfRes) 0.6f else 1.0f
        while (sample * 2 <= 8 && (fullSpp / (sample * 2).toFloat()) >= minRequiredSpp) {
            sample *= 2
        }
        if (forceHalfRes) {
            sample = (sample * 2).coerceAtMost(16)
        }

        val decodedRaw = runCatching {
            val source = ImageDecoder.createSource(sourceFile)
            ImageDecoder.decodeBitmap(source) { decoder, _, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                decoder.isMutableRequired = false
                if (sample > 1) {
                    decoder.setTargetSampleSize(sample)
                }
            }
        }.getOrElse {
            decodeWithBitmapFactoryAndExif(sourceFile, sampleSize = sample)
        }
        val fullBmp = ensureOpaqueSrgb(decodedRaw)
        if (fullBmp !== decodedRaw) decodedRaw.recycle()

        val decW = fullBmp.width
        val decH = fullBmp.height

        // Compute AABB of 4 frame corners in decoded bitmap pixel space + blur margin
        val mat = GeometryMath.frameToSourceMatrix(decW, decH, outW, outH, geometry)
        val corners = listOf(0f to 0f, 1f to 0f, 0f to 1f, 1f to 1f).map { (u, v) -> mat.map(u, v) }
        val spp = GeometryMath.sourcePixelsPerOutputPixel(decW, decH, outW, outH, geometry)
        val marginPx = ceil(blurRadiusOutputPx * spp * 1.5f).toInt().coerceAtLeast(4)

        val minX = floor(corners.minOf { it.x } * decW).toInt() - marginPx
        val maxX = ceil(corners.maxOf { it.x } * decW).toInt() + marginPx
        val minY = floor(corners.minOf { it.y } * decH).toInt() - marginPx
        val maxY = ceil(corners.maxOf { it.y } * decH).toInt() + marginPx

        val cropX = minX.coerceIn(0, decW - 1)
        val cropY = minY.coerceIn(0, decH - 1)
        val cropRight = maxX.coerceIn(cropX + 1, decW)
        val cropBottom = maxY.coerceIn(cropY + 1, decH)
        val cropW = (cropRight - cropX).coerceAtLeast(1)
        val cropH = (cropBottom - cropY).coerceAtLeast(1)

        var sub = Bitmap.createBitmap(fullBmp, cropX, cropY, cropW, cropH)
        if (sub !== fullBmp) {
            fullBmp.recycle()
        }

        // Progressive halving to <= 1.5x output density and <= 4096 px
        val targetMaxSpp = if (forceHalfRes) 1.0f else 1.5f
        var curW = sub.width
        var curH = sub.height
        // Current scale factor relative to decW/decH
        var effectiveSpp = spp
        while (max(curW, curH) > MAX_GPU_TEXTURE_DIM || (effectiveSpp > targetMaxSpp && min(curW, curH) >= 64)) {
            val nextW = (curW / 2).coerceAtLeast(1)
            val nextH = (curH / 2).coerceAtLeast(1)
            if (nextW == curW && nextH == curH) break
            val halved = Bitmap.createScaledBitmap(sub, nextW, nextH, true)
            if (halved !== sub) sub.recycle()
            sub = halved
            curW = sub.width
            curH = sub.height
            effectiveSpp *= 0.5f
        }
        // Final hard cap <= 4096 px
        if (max(sub.width, sub.height) > MAX_GPU_TEXTURE_DIM) {
            val finalCapped = ensureMaxLongSide(sub, MAX_GPU_TEXTURE_DIM)
            if (finalCapped !== sub) sub.recycle()
            sub = finalCapped
        }

        // Map full decoded UV (0..1) -> cropped sub-bitmap UV (0..1)
        // bx = sx * (decW / cropW) - cropX / cropW
        // by = sy * (decH / cropH) - cropY / cropH
        val sxScale = decW.toFloat() / cropW.toFloat()
        val syScale = decH.toFloat() / cropH.toFloat()
        val tx = -cropX.toFloat() / cropW.toFloat()
        val ty = -cropY.toFloat() / cropH.toFloat()
        val fullToSub = Mat3(
            floatArrayOf(
                sxScale, 0f, tx,
                0f, syScale, ty,
                0f, 0f, 1f
            )
        )

        return ExportTextureSlice(sub, fullToSub)
    }

    fun ensureOpaqueSrgb(src: Bitmap): Bitmap {
        val srgb = ColorSpace.get(ColorSpace.Named.SRGB)
        val isSrgb = src.colorSpace == srgb
        val isArgb8888 = src.config == Bitmap.Config.ARGB_8888
        if (!src.hasAlpha() && isSrgb && isArgb8888) {
            return src
        }

        val working = if (isSrgb && isArgb8888 && src.config != Bitmap.Config.HARDWARE) {
            src
        } else {
            val converted = Bitmap.createBitmap(
                src.width,
                src.height,
                Bitmap.Config.ARGB_8888,
                src.hasAlpha(),
                srgb
            )
            val canvas = Canvas(converted)
            canvas.drawBitmap(src, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
            converted
        }

        if (!src.hasAlpha()) {
            working.setHasAlpha(false)
            return working
        }

        val w = working.width
        val h = working.height
        val pixels = IntArray(w * h)
        working.getPixels(pixels, 0, w, 0, 0, w, h)
        for (i in pixels.indices) {
            val p = pixels[i]
            val a = (p ushr 24) and 0xFF
            if (a == 255) {
                continue
            } else if (a == 0) {
                pixels[i] = Color.BLACK
            } else {
                val r = (((p ushr 16) and 0xFF) * a + 127) / 255
                val g = (((p ushr 8) and 0xFF) * a + 127) / 255
                val b = ((p and 0xFF) * a + 127) / 255
                pixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        if (working !== src) {
            working.recycle()
        }

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888, true, srgb)
        out.setPixels(pixels, 0, w, 0, 0, w, h)
        out.setHasAlpha(false)
        return out
    }

    fun ensureMaxLongSide(src: Bitmap, maxDim: Int): Bitmap {
        val cap = maxDim.coerceAtLeast(1)
        val longSide = max(src.width, src.height)
        if (longSide <= cap) return src
        var current = src
        while (max(current.width, current.height) > cap * 2) {
            val next = Bitmap.createScaledBitmap(
                current,
                (current.width / 2).coerceAtLeast(1),
                (current.height / 2).coerceAtLeast(1),
                true
            )
            if (current !== src) current.recycle()
            current = next
        }
        val scale = cap.toFloat() / max(current.width, current.height).toFloat()
        val finalW = (current.width * scale).roundToInt().coerceAtLeast(1)
        val finalH = (current.height * scale).roundToInt().coerceAtLeast(1)
        val result = Bitmap.createScaledBitmap(current, finalW, finalH, true)
        if (current !== src && current !== result) current.recycle()
        return result
    }

    private fun computePowerOfTwoSampleSize(longSide: Int, targetMax: Int): Int {
        var sample = 1
        while ((longSide / (sample * 2)) >= targetMax) {
            sample *= 2
        }
        return sample
    }

    private fun probeBoundsWithExif(sourceFile: File): SizeInt {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(sourceFile.absolutePath, opts)
        if (opts.outWidth <= 0 || opts.outHeight <= 0) {
            throw ImportDecodeException.CorruptOrUnsupported()
        }
        val orientation = readExifOrientation(sourceFile)
        return when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90,
            ExifInterface.ORIENTATION_ROTATE_270,
            ExifInterface.ORIENTATION_TRANSPOSE,
            ExifInterface.ORIENTATION_TRANSVERSE -> SizeInt(opts.outHeight, opts.outWidth)
            else -> SizeInt(opts.outWidth, opts.outHeight)
        }
    }

    private fun decodeBoundedWithBitmapFactory(sourceFile: File, cap: Int): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(sourceFile.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw ImportDecodeException.CorruptOrUnsupported()
        }
        val longSide = max(bounds.outWidth, bounds.outHeight)
        val sample = if (longSide > cap) computePowerOfTwoSampleSize(longSide, cap) else 1
        return decodeWithBitmapFactoryAndExif(sourceFile, sample)
    }

    private fun decodeWithBitmapFactoryAndExif(sourceFile: File, sampleSize: Int): Bitmap {
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize.coerceAtLeast(1)
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
        }
        val raw = BitmapFactory.decodeFile(sourceFile.absolutePath, opts)
            ?: throw ImportDecodeException.CorruptOrUnsupported()
        val matrix = exifMatrix(readExifOrientation(sourceFile)) ?: return raw
        val transformed = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
        if (transformed !== raw) raw.recycle()
        return transformed
    }

    private fun readExifOrientation(sourceFile: File): Int {
        return runCatching {
            ExifInterface(sourceFile.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
    }

    private fun exifMatrix(orientation: Int): Matrix? {
        val m = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                m.postRotate(90f)
                m.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                m.postRotate(270f)
                m.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            else -> return null
        }
        return m
    }
}
