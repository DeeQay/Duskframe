package com.example.diagnostics

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.Paint
import android.net.Uri
import android.os.SystemClock
import com.example.imaging.ImageDecodePipeline
import com.example.math.GeometryMath
import com.example.math.SizeInt
import com.example.math.SmartCropMath
import com.example.model.AspectMode
import com.example.vision.MaskRefiner
import com.example.vision.MlVisionPipeline
import com.example.vision.SubjectStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Manual "Analyze photo" diagnostic tool running decode + face detection + subject segmentation + smart crop
 * with stage timings and overlay visualization.
 */
object VisionAnalyzer {

    suspend fun analyzeUri(
        context: Context,
        uri: Uri,
        screenSize: SizeInt
    ): PhotoAnalysisResult = withContext(Dispatchers.Default) {
        val tempFile = File(context.cacheDir, "diag_analyze_temp.img")
        try {
            val tDecodeStart = SystemClock.elapsedRealtime()
            withContext(Dispatchers.IO) {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(tempFile).use { output ->
                        input.copyTo(output)
                    }
                } ?: error("Cannot open selected image")
            }
            val srcSize = ImageDecodePipeline.validateAndNormalizeImportedSource(tempFile)
            val analysisBmp = withContext(Dispatchers.IO) {
                ImageDecodePipeline.decodeBounded(tempFile, 1280)
            }
            val decodeMs = SystemClock.elapsedRealtime() - tDecodeStart
            analyzeLoadedBitmap(
                context = context,
                srcSize = srcSize,
                analysisBmp = analysisBmp,
                screenSize = screenSize,
                decodeMs = decodeMs
            )
        } finally {
            tempFile.delete()
        }
    }

    internal suspend fun analyzeLoadedBitmap(
        context: Context,
        srcSize: SizeInt,
        analysisBmp: Bitmap,
        screenSize: SizeInt,
        decodeMs: Long = 0L,
        detectFaces: suspend (Bitmap) -> List<com.example.model.NormalizedRect> = { MlVisionPipeline.detectFaces(it) },
        segmentSubject: suspend (Context, Bitmap) -> com.example.vision.RawMaskOutput = { ctx, bmp ->
            MlVisionPipeline.segmentSubject(ctx, bmp) { }
        }
    ): PhotoAnalysisResult {
        var segInput: Bitmap? = null
        var maskRes: com.example.vision.MaskRefinementResult? = null
        try {
            val tFaceStart = SystemClock.elapsedRealtime()
            val faces = detectFaces(analysisBmp)
            val faceMs = SystemClock.elapsedRealtime() - tFaceStart

            segInput = if (max(analysisBmp.width, analysisBmp.height) > 1024) {
                ImageDecodePipeline.ensureMaxLongSide(analysisBmp, 1024)
            } else {
                analysisBmp
            }
            val tSegStart = SystemClock.elapsedRealtime()
            val segOut = segmentSubject(context, segInput)
            val segMs = SystemClock.elapsedRealtime() - tSegStart

            maskRes = if (segOut.status == SubjectStatus.FOUND && segOut.guidedConfidence != null) {
                MaskRefiner.buildThresholdedMaskBitmap(
                    segOut.guidedConfidence,
                    segOut.width,
                    segOut.height,
                    edgeSoftness = 30
                )
            } else {
                null
            }

            val maskConf = if (segOut.status == SubjectStatus.FOUND) segOut.guidedConfidence else null
            val faceFilterResult = com.example.vision.FaceFilter.filterFaces(
                faces = faces,
                maskConfidence = maskConf,
                maskWidth = segOut.width,
                maskHeight = segOut.height
            )
            val keptFaces = faceFilterResult.kept

            val tCropStart = SystemClock.elapsedRealtime()
            val outSize = GeometryMath.outputSizeForAspect(
                AspectMode.RATIO_9_20,
                screenSize.width,
                screenSize.height,
                srcSize.width,
                srcSize.height,
                0
            )
            val smartGeom = SmartCropMath.computeSmartCrop(
                sourceW = srcSize.width,
                sourceH = srcSize.height,
                outW = outSize.width,
                outH = outSize.height,
                aspectMode = AspectMode.RATIO_9_20,
                rotation90 = 0,
                flipH = false,
                faceBoxes = keptFaces,
                subjectCentroid = segOut.centroid
            )
            val cropMs = SystemClock.elapsedRealtime() - tCropStart

            val annotated = drawOverlayBitmap(
                source = analysisBmp,
                maskBmp = maskRes?.maskBitmap,
                faces = keptFaces,
                outSize = outSize,
                geomMat = GeometryMath.frameToSourceMatrix(
                    sourceW = srcSize.width,
                    sourceH = srcSize.height,
                    outW = outSize.width,
                    outH = outSize.height,
                    geometry = smartGeom
                )
            )

            val segLabel = if (segOut.usedFallback) "Selfie fallback" else "SubjectSegmentation"
            val covPct = (maskRes?.coverageFraction ?: 0f) * 100f
            val facesText = if (faceFilterResult.ignoredCount > 0) {
                "Faces: ${keptFaces.size} (${faceFilterResult.ignoredCount} ignored)"
            } else {
                "Faces: ${keptFaces.size}"
            }
            val summary = String.format(
                Locale.US,
                "%s | Mask: %.1f%% (%s, %s)\nTiming — decode: %d ms, faces: %d ms, segment: %d ms, smart crop: %d ms",
                facesText,
                covPct,
                segOut.status.name,
                segLabel,
                decodeMs,
                faceMs,
                segMs,
                cropMs
            )

            return PhotoAnalysisResult(
                annotatedBitmap = annotated,
                faceCount = keptFaces.size,
                maskCoveragePercent = covPct,
                usedFallbackSegmenter = segOut.usedFallback,
                decodeMs = decodeMs,
                faceMs = faceMs,
                segMs = segMs,
                cropMs = cropMs,
                summary = summary
            )
        } finally {
            maskRes?.maskBitmap?.let { if (!it.isRecycled) it.recycle() }
            if (segInput != null && segInput !== analysisBmp && !segInput.isRecycled) segInput.recycle()
            if (!analysisBmp.isRecycled) analysisBmp.recycle()
        }
    }

    private fun drawOverlayBitmap(
        source: Bitmap,
        maskBmp: Bitmap?,
        faces: List<com.example.model.NormalizedRect>,
        outSize: SizeInt,
        geomMat: com.example.math.Mat3
    ): Bitmap {
        val w = source.width
        val h = source.height
        val annotated = source.copy(Bitmap.Config.ARGB_8888, true)
            ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888, false, ColorSpace.get(ColorSpace.Named.SRGB))
        val canvas = Canvas(annotated)

        // Draw semi-transparent red subject mask overlay
        if (maskBmp != null) {
            val scaledMask = if (maskBmp.width == w && maskBmp.height == h) maskBmp else Bitmap.createScaledBitmap(maskBmp, w, h, true)
            val mPixels = IntArray(w * h)
            val imgPixels = IntArray(w * h)
            scaledMask.getPixels(mPixels, 0, w, 0, 0, w, h)
            annotated.getPixels(imgPixels, 0, w, 0, 0, w, h)
            for (i in imgPixels.indices) {
                val mv = ((mPixels[i] ushr 16) and 0xFF) / 255f
                if (mv > 0.02f) {
                    val alpha = 0.40f * mv
                    val c = imgPixels[i]
                    val r = (((c ushr 16) and 0xFF) * (1f - alpha) + 255f * alpha).toInt().coerceIn(0, 255)
                    val g = (((c ushr 8) and 0xFF) * (1f - alpha) + 38f * alpha).toInt().coerceIn(0, 255)
                    val b = ((c and 0xFF) * (1f - alpha) + 38f * alpha).toInt().coerceIn(0, 255)
                    imgPixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
            annotated.setPixels(imgPixels, 0, w, 0, 0, w, h)
            if (scaledMask !== maskBmp) scaledMask.recycle()
        }

        val strokeUnit = max(2f, min(w, h) / 200f)

        // Draw face boxes in cyan
        val facePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.CYAN
            style = Paint.Style.STROKE
            strokeWidth = strokeUnit * 1.4f
        }
        faces.forEach { box ->
            canvas.drawRect(box.left * w, box.top * h, box.right * w, box.bottom * h, facePaint)
        }

        // Draw Smart Crop frame corners in amber
        val c00 = geomMat.map(0f, 0f)
        val c10 = geomMat.map(1f, 0f)
        val c11 = geomMat.map(1f, 1f)
        val c01 = geomMat.map(0f, 1f)
        val cropPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(255, 200, 64)
            style = Paint.Style.STROKE
            strokeWidth = strokeUnit * 1.8f
        }
        canvas.drawLine(c00.x * w, c00.y * h, c10.x * w, c10.y * h, cropPaint)
        canvas.drawLine(c10.x * w, c10.y * h, c11.x * w, c11.y * h, cropPaint)
        canvas.drawLine(c11.x * w, c11.y * h, c01.x * w, c01.y * h, cropPaint)
        canvas.drawLine(c01.x * w, c01.y * h, c00.x * w, c00.y * h, cropPaint)

        return annotated
    }
}
