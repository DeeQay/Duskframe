package com.example.export

import android.app.WallpaperManager
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import com.example.data.ExportFormat
import com.example.data.LoadedProject
import com.example.imaging.ImageDecodePipeline
import com.example.math.GeometryMath
import com.example.math.SizeInt
import com.example.math.SliderMath
import com.example.math.SubjectCompositeMath
import com.example.model.EditParams
import com.example.renderer.OffscreenRenderQueue
import com.example.renderer.RenderKind
import com.example.renderer.SourceBlurEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

data class ExportStageTimings(
    val decodeMs: Long,
    val renderMs: Long,
    val encodeMs: Long,
    val mediaStoreWriteMs: Long
) {
    val totalMs: Long
        get() = decodeMs + renderMs + encodeMs + mediaStoreWriteMs
}

data class FullExportResult(
    val uri: Uri,
    val outputWidth: Int,
    val outputHeight: Int,
    val byteCount: Long,
    val timings: ExportStageTimings
)

object WallpaperExporter {

    internal data class RenderedExportBitmap(
        val bitmap: Bitmap,
        val decodeMs: Long,
        val renderMs: Long
    )

    internal data class SavedGalleryResult(
        val uri: Uri,
        val byteCount: Long,
        val encodeMs: Long,
        val mediaStoreWriteMs: Long
    )

    suspend fun renderExportBitmap(
        project: LoadedProject,
        params: EditParams,
        screenSize: SizeInt,
        maskBitmap: Bitmap?,
        ditherEnabled: Boolean = true
    ): Bitmap = renderExportBitmapWithTimings(
        project = project,
        params = params,
        screenSize = screenSize,
        maskBitmap = maskBitmap,
        ditherEnabled = ditherEnabled
    ).bitmap

    internal suspend fun renderExportBitmapWithTimings(
        project: LoadedProject,
        params: EditParams,
        screenSize: SizeInt,
        maskBitmap: Bitmap?,
        ditherEnabled: Boolean = true,
        renderFn: (suspend (
            outW: Int,
            outH: Int,
            sourceBitmap: Bitmap,
            blurredBitmap: Bitmap?,
            maskBitmap: Bitmap?,
            bgColorBitmap: Bitmap?,
            params: EditParams,
            sourceMatrix: com.example.math.Mat3,
            maskMatrix: com.example.math.Mat3,
            ditherEnabled: Boolean
        ) -> Bitmap)? = null
    ): RenderedExportBitmap {
        val outSize = GeometryMath.outputSizeForAspect(
            aspectMode = params.geometry.aspectMode,
            screenW = screenSize.width,
            screenH = screenSize.height,
            sourceW = project.meta.sourceWidth.coerceAtLeast(1),
            sourceH = project.meta.sourceHeight.coerceAtLeast(1),
            rotation90 = params.geometry.rotation90,
            isLandscape = params.geometry.isLandscape
        )

        suspend fun attempt(forceHalfRes: Boolean): RenderedExportBitmap {
            var decodeNs = 0L
            var renderNs = 0L

            val renderW = if (forceHalfRes) (outSize.width / 2).coerceAtLeast(1) else outSize.width
            val renderH = if (forceHalfRes) (outSize.height / 2).coerceAtLeast(1) else outSize.height
            val blurRadiusOut = SliderMath.blurRadiusPx(params.look.blur.amount, min(renderW, renderH))

            val tDec0 = System.nanoTime()
            val slice = withContext(Dispatchers.IO) {
                ImageDecodePipeline.decodeForExport(
                    sourceFile = project.sourceFile,
                    sourceFullW = project.meta.sourceWidth.coerceAtLeast(1),
                    sourceFullH = project.meta.sourceHeight.coerceAtLeast(1),
                    outW = renderW,
                    outH = renderH,
                    geometry = params.geometry,
                    blurRadiusOutputPx = blurRadiusOut,
                    forceHalfRes = forceHalfRes
                )
            }
            decodeNs += System.nanoTime() - tDec0

            var previewFullForAux: Bitmap? = null
            var blurredBmp: Bitmap? = null
            var bgColorBmp: Bitmap? = null
            try {
                val baseMaskMat = GeometryMath.frameToSourceMatrix(
                    sourceW = project.meta.sourceWidth.coerceAtLeast(1),
                    sourceH = project.meta.sourceHeight.coerceAtLeast(1),
                    outW = renderW,
                    outH = renderH,
                    geometry = params.geometry
                )
                val sourceMat = slice.fullToSubMatrix * baseMaskMat

                val blurActive = params.look.blur.enabled && params.look.blur.amount > 0
                val needsAuxFull = blurActive ||
                    (maskBitmap != null && SubjectCompositeMath.hasBackgroundEdit(params.look) && params.look.subject.edgeCleanup > 0)

                if (needsAuxFull) {
                    val maxAuxDim = when {
                        blurActive -> if (forceHalfRes) 1024 else 2048
                        maskBitmap != null -> max(maskBitmap.width, maskBitmap.height).coerceIn(128, 1024)
                        else -> 1024
                    }
                    val tAux0 = System.nanoTime()
                    previewFullForAux = withContext(Dispatchers.IO) {
                        ImageDecodePipeline.decodeBounded(project.sourceFile, maxAuxDim)
                    }
                    decodeNs += System.nanoTime() - tAux0
                }

                val tRen0 = System.nanoTime()
                if (blurActive && previewFullForAux != null) {
                    val radiusSourcePx = SourceBlurEngine.computeRadiusSourcePx(
                        sourceW = previewFullForAux.width,
                        sourceH = previewFullForAux.height,
                        outW = renderW,
                        outH = renderH,
                        params = params
                    )
                    blurredBmp = SourceBlurEngine.computeBlurredBitmap(
                        source = previewFullForAux,
                        mask = maskBitmap,
                        radiusSourcePx = radiusSourcePx,
                        protectBlur = params.look.subject.protectBlur,
                        protection = params.look.subject.blurProtection
                    )
                }

                if (maskBitmap != null && SubjectCompositeMath.hasBackgroundEdit(params.look) &&
                    params.look.subject.edgeCleanup > 0 && previewFullForAux != null
                ) {
                    bgColorBmp = SourceBlurEngine.computeBackgroundColorBitmap(
                        source = previewFullForAux,
                        mask = maskBitmap
                    )
                }

                val rendered = if (renderFn != null) {
                    renderFn(
                        renderW,
                        renderH,
                        slice.bitmap,
                        blurredBmp,
                        maskBitmap,
                        bgColorBmp,
                        params,
                        sourceMat,
                        baseMaskMat,
                        ditherEnabled
                    )
                } else {
                    OffscreenRenderQueue.render(
                        kind = RenderKind.EXPORT,
                        outW = renderW,
                        outH = renderH,
                        sourceBitmap = slice.bitmap,
                        blurredBitmap = blurredBmp,
                        maskBitmap = maskBitmap,
                        bgColorBitmap = bgColorBmp,
                        params = params,
                        sourceMatrix = sourceMat,
                        maskMatrix = baseMaskMat,
                        ditherEnabled = ditherEnabled
                    )
                }
                val finalBmp = if (forceHalfRes && (rendered.width != outSize.width || rendered.height != outSize.height)) {
                    val upscaled = Bitmap.createScaledBitmap(rendered, outSize.width, outSize.height, true)
                    if (upscaled !== rendered) rendered.recycle()
                    upscaled
                } else {
                    rendered
                }
                renderNs += System.nanoTime() - tRen0
                return RenderedExportBitmap(
                    bitmap = finalBmp,
                    decodeMs = decodeNs / 1_000_000L,
                    renderMs = renderNs / 1_000_000L
                )
            } finally {
                slice.bitmap.recycle()
                previewFullForAux?.recycle()
                blurredBmp?.recycle()
                bgColorBmp?.recycle()
            }
        }

        return try {
            attempt(forceHalfRes = false)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: OutOfMemoryError) {
            attempt(forceHalfRes = true)
        } catch (_: Throwable) {
            attempt(forceHalfRes = true)
        }
    }

    /**
     * Scales `src` uniformly (aspect-preserving, never stretched) to cover `screenW x screenH`,
     * centered so any excess is trimmed evenly from the overflowing edges.
     */
    fun scaleToCoverScreen(src: Bitmap, screenW: Int, screenH: Int): Bitmap {
        val targetW = screenW.coerceAtLeast(1)
        val targetH = screenH.coerceAtLeast(1)
        if (src.width == targetW && src.height == targetH) {
            return src.copy(Bitmap.Config.ARGB_8888, false)
        }
        val out = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
        val scale = max(
            targetW.toFloat() / src.width.toFloat().coerceAtLeast(1f),
            targetH.toFloat() / src.height.toFloat().coerceAtLeast(1f)
        )
        val dx = (targetW - src.width * scale) * 0.5f
        val dy = (targetH - src.height * scale) * 0.5f
        val matrix = Matrix().apply {
            postScale(scale, scale)
            postTranslate(dx, dy)
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        Canvas(out).drawBitmap(src, matrix, paint)
        return out
    }

    suspend fun renderWallpaperBitmap(
        project: LoadedProject,
        params: EditParams,
        screenSize: SizeInt,
        maskBitmap: Bitmap?,
        ditherEnabled: Boolean = true
    ): Bitmap {
        val aspectBitmap = renderExportBitmap(
            project = project,
            params = params,
            screenSize = screenSize,
            maskBitmap = maskBitmap,
            ditherEnabled = ditherEnabled
        )
        if (aspectBitmap.width == screenSize.width && aspectBitmap.height == screenSize.height) {
            return aspectBitmap
        }
        return try {
            withContext(Dispatchers.Default) {
                scaleToCoverScreen(aspectBitmap, screenSize.width, screenSize.height)
            }
        } finally {
            aspectBitmap.recycle()
        }
    }

    suspend fun setWallpaper(context: Context, bitmap: Bitmap, whichFlags: Int) =
        withContext(Dispatchers.IO) {
            val wm = WallpaperManager.getInstance(context)
            wm.setBitmap(bitmap, null, true, whichFlags)
        }

    private val PNG_SIGNATURE = byteArrayOf(
        0x89.toByte(), 0x50.toByte(), 0x4E.toByte(), 0x47.toByte(),
        0x0D.toByte(), 0x0A.toByte(), 0x1A.toByte(), 0x0A.toByte()
    )

    fun detectSourceFormat(sourceFile: File): ExportFormat {
        if (!sourceFile.exists() || !sourceFile.isFile) return ExportFormat.JPEG_95
        val header = ByteArray(8)
        val read = runCatching {
            sourceFile.inputStream().use { input ->
                var total = 0
                while (total < header.size) {
                    val n = input.read(header, total, header.size - total)
                    if (n <= 0) break
                    total += n
                }
                total
            }
        }.getOrDefault(0)

        if (read == 8 && PNG_SIGNATURE.indices.all { header[it] == PNG_SIGNATURE[it] }) {
            return ExportFormat.PNG
        }
        return ExportFormat.JPEG_95
    }

    fun resolveFormat(selectedFormat: ExportFormat, sourceFile: File?): ExportFormat {
        return when (selectedFormat) {
            ExportFormat.PNG -> ExportFormat.PNG
            ExportFormat.JPEG_95 -> ExportFormat.JPEG_95
            ExportFormat.AUTO -> if (sourceFile != null) detectSourceFormat(sourceFile) else ExportFormat.JPEG_95
        }
    }

    fun compressToStream(bitmap: Bitmap, format: ExportFormat, out: OutputStream) {
        val compressFormat = if (format == ExportFormat.PNG) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
        val quality = if (format == ExportFormat.PNG) 100 else 95
        if (!bitmap.compress(compressFormat, quality, out)) {
            throw IOException("Image encoding failed")
        }
    }

    suspend fun writeBitmapToFile(bitmap: Bitmap, outFile: File, format: ExportFormat) =
        withContext(Dispatchers.IO) {
            FileOutputStream(outFile).use { out ->
                compressToStream(bitmap, format, out)
            }
        }

    suspend fun saveToGallery(context: Context, bitmap: Bitmap, format: ExportFormat): Uri =
        saveToGalleryWithTimings(context, bitmap, format).uri

    internal suspend fun saveToGalleryWithTimings(
        context: Context,
        bitmap: Bitmap,
        format: ExportFormat
    ): SavedGalleryResult = withContext(Dispatchers.IO) {
        val tEnc0 = System.nanoTime()
        val encodedBytes = ByteArrayOutputStream(256 * 1024).use { baos ->
            compressToStream(bitmap, format, baos)
            baos.toByteArray()
        }
        val encodeMs = (System.nanoTime() - tEnc0) / 1_000_000L

        val tWrite0 = System.nanoTime()
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val ext = if (format == ExportFormat.PNG) "png" else "jpg"
        val mime = if (format == ExportFormat.PNG) "image/png" else "image/jpeg"
        val displayName = "DF_$timestamp.$ext"

        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, mime)
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Duskframe")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }

        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Could not create MediaStore entry")

        try {
            resolver.openOutputStream(uri)?.use { out ->
                out.write(encodedBytes)
            } ?: throw IOException("Could not open MediaStore output stream")

            val doneValues = ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }
            resolver.update(uri, doneValues, null, null)
            val writeMs = (System.nanoTime() - tWrite0) / 1_000_000L
            SavedGalleryResult(
                uri = uri,
                byteCount = encodedBytes.size.toLong(),
                encodeMs = encodeMs,
                mediaStoreWriteMs = writeMs
            )
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }
    }

    suspend fun exportProjectToGallery(
        context: Context,
        project: LoadedProject,
        params: EditParams,
        screenSize: SizeInt,
        maskBitmap: Bitmap?,
        format: ExportFormat,
        ditherEnabled: Boolean = true
    ): FullExportResult = exportProjectToGalleryWithRenderer(
        context = context,
        project = project,
        params = params,
        screenSize = screenSize,
        maskBitmap = maskBitmap,
        format = format,
        ditherEnabled = ditherEnabled,
        renderFn = null
    )

    internal suspend fun exportProjectToGalleryWithRenderer(
        context: Context,
        project: LoadedProject,
        params: EditParams,
        screenSize: SizeInt,
        maskBitmap: Bitmap?,
        format: ExportFormat,
        ditherEnabled: Boolean = true,
        renderFn: (suspend (
            outW: Int,
            outH: Int,
            sourceBitmap: Bitmap,
            blurredBitmap: Bitmap?,
            maskBitmap: Bitmap?,
            bgColorBitmap: Bitmap?,
            params: EditParams,
            sourceMatrix: com.example.math.Mat3,
            maskMatrix: com.example.math.Mat3,
            ditherEnabled: Boolean
        ) -> Bitmap)? = null
    ): FullExportResult {
        val rendered = renderExportBitmapWithTimings(
            project = project,
            params = params,
            screenSize = screenSize,
            maskBitmap = maskBitmap,
            ditherEnabled = ditherEnabled,
            renderFn = renderFn
        )
        return try {
            val outW = rendered.bitmap.width
            val outH = rendered.bitmap.height
            val resolvedFormat = resolveFormat(format, project.sourceFile)
            val saved = saveToGalleryWithTimings(context, rendered.bitmap, resolvedFormat)
            FullExportResult(
                uri = saved.uri,
                outputWidth = outW,
                outputHeight = outH,
                byteCount = saved.byteCount,
                timings = ExportStageTimings(
                    decodeMs = rendered.decodeMs,
                    renderMs = rendered.renderMs,
                    encodeMs = saved.encodeMs,
                    mediaStoreWriteMs = saved.mediaStoreWriteMs
                )
            )
        } finally {
            rendered.bitmap.recycle()
        }
    }
}
