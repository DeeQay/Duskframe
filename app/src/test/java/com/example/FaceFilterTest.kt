package com.example

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ColorSpace
import androidx.test.core.app.ApplicationProvider
import com.example.diagnostics.VisionAnalyzer
import com.example.math.SizeInt
import com.example.math.SmartCropMath
import com.example.model.AspectMode
import com.example.model.NormalizedRect
import com.example.vision.FaceFilter
import com.example.vision.RawMaskOutput
import com.example.vision.SubjectStatus
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FaceFilterTest {

    private fun maskWithRects(width: Int, height: Int, vararg rects: NormalizedRect): FloatArray {
        val arr = FloatArray(width * height)
        for (r in rects) {
            val x0 = (r.left * width).toInt().coerceIn(0, width)
            val x1 = (r.right * width).toInt().coerceIn(0, width)
            val y0 = (r.top * height).toInt().coerceIn(0, height)
            val y1 = (r.bottom * height).toInt().coerceIn(0, height)
            for (y in y0 until y1) {
                for (x in x0 until x1) {
                    arr[y * width + x] = 1f
                }
            }
        }
        return arr
    }

    @Test
    fun tinyOffMaskFaceDropped_andSmartCropMatchesMainFaceOnly() {
        val mainFace = NormalizedRect(0.10f, 0.20f, 0.30f, 0.40f) // h=0.20, on mask
        val wallPhotoFace = NormalizedRect(0.80f, 0.15f, 0.88f, 0.23f) // h=0.08 (40% < 50% off-mask)
        val mask = maskWithRects(100, 100, NormalizedRect(0.05f, 0.15f, 0.35f, 0.90f))

        val res = FaceFilter.filterFaces(listOf(mainFace, wallPhotoFace), mask, 100, 100)
        assertEquals(listOf(mainFace), res.kept)
        assertEquals(1, res.ignoredCount)

        val cropFiltered = SmartCropMath.computeSmartCrop(
            sourceW = 4000,
            sourceH = 3000,
            outW = 1080,
            outH = 2400,
            aspectMode = AspectMode.RATIO_9_20,
            faceBoxes = res.kept,
            subjectCentroid = null
        )
        val cropMainOnly = SmartCropMath.computeSmartCrop(
            sourceW = 4000,
            sourceH = 3000,
            outW = 1080,
            outH = 2400,
            aspectMode = AspectMode.RATIO_9_20,
            faceBoxes = listOf(mainFace),
            subjectCentroid = null
        )
        assertEquals(cropMainOnly, cropFiltered)
    }

    @Test
    fun groupWithSimilarSizesAllKept() {
        val f1 = NormalizedRect(0.10f, 0.20f, 0.26f, 0.40f) // h=0.20
        val f2 = NormalizedRect(0.40f, 0.22f, 0.54f, 0.40f) // h=0.18
        val f3 = NormalizedRect(0.70f, 0.25f, 0.82f, 0.40f) // h=0.15 (75% of 0.20)
        val mask = maskWithRects(100, 100, f1, f2, f3)

        val res = FaceFilter.filterFaces(listOf(f1, f2, f3), mask, 100, 100)
        assertEquals(listOf(f1, f2, f3), res.kept)
        assertEquals(0, res.ignoredCount)
    }

    @Test
    fun smallerPersonOnMaskKeptDownTo20Percent_droppedBelow20Percent() {
        val main = NormalizedRect(0.10f, 0.10f, 0.40f, 0.50f) // h=0.40
        val childOnMask = NormalizedRect(0.50f, 0.30f, 0.60f, 0.40f) // h=0.10 (25% >= 20%)
        val tinyOnMask = NormalizedRect(0.70f, 0.30f, 0.77f, 0.37f) // h=0.07 (17.5% < 20%)
        val mask = maskWithRects(100, 100, main, childOnMask, tinyOnMask)

        val res = FaceFilter.filterFaces(listOf(main, childOnMask, tinyOnMask), mask, 100, 100)
        assertEquals(listOf(main, childOnMask), res.kept)
        assertEquals(1, res.ignoredCount)
    }

    @Test
    fun largerOffMaskFaceDoesNotReplaceMainFaceAsReference() {
        val onMaskMain = NormalizedRect(0.10f, 0.30f, 0.30f, 0.50f) // h=0.20, on mask -> reference
        val giantPosterOffMask = NormalizedRect(0.45f, 0.05f, 0.95f, 0.55f) // h=0.50, off mask
        val smallOnMask = NormalizedRect(0.15f, 0.60f, 0.22f, 0.68f) // h=0.08 (40% of 0.20 >= 20%; would be 16% of 0.50!)
        val mediumOffMask = NormalizedRect(0.60f, 0.65f, 0.72f, 0.79f) // h=0.14 (70% of 0.20 >= 50%; would be 28% of 0.50!)
        val mask = maskWithRects(100, 100, onMaskMain, smallOnMask)

        val res = FaceFilter.filterFaces(
            listOf(onMaskMain, giantPosterOffMask, smallOnMask, mediumOffMask),
            mask,
            100,
            100
        )
        assertEquals(listOf(onMaskMain, giantPosterOffMask, smallOnMask, mediumOffMask), res.kept)
        assertEquals(0, res.ignoredCount)
    }

    @Test
    fun noMaskUses25PercentThreshold() {
        val main = NormalizedRect(0.10f, 0.10f, 0.50f, 0.50f) // h=0.40
        val borderKept = NormalizedRect(0.60f, 0.20f, 0.70f, 0.30f) // h=0.10 (25% == 25%)
        val tinyDropped = NormalizedRect(0.80f, 0.20f, 0.89f, 0.29f) // h=0.09 (22.5% < 25%)

        val resNoMask = FaceFilter.filterFaces(listOf(main, borderKept, tinyDropped), null, 0, 0)
        assertEquals(listOf(main, borderKept), resNoMask.kept)
        assertEquals(1, resNoMask.ignoredCount)

        // All-zero mask is also treated as no usable mask
        val emptyMask = FloatArray(100 * 100)
        val resEmptyMask = FaceFilter.filterFaces(listOf(main, borderKept, tinyDropped), emptyMask, 100, 100)
        assertEquals(listOf(main, borderKept), resEmptyMask.kept)
        assertEquals(1, resEmptyMask.ignoredCount)
    }

    @Test
    fun maskCoverage30PercentThresholdSeparatesOnMaskAndOffMask() {
        val main = NormalizedRect(0.0f, 0.0f, 0.5f, 0.5f) // h=0.50, fully on mask
        val onMask30 = NormalizedRect(0.60f, 0.10f, 0.70f, 0.25f) // h=0.15 (30% of 0.50)
        val offMask29 = NormalizedRect(0.80f, 0.10f, 0.90f, 0.25f) // h=0.15 (30% of 0.50)
        val mask = maskWithRects(
            100, 100,
            main,
            NormalizedRect(0.60f, 0.10f, 0.63f, 0.25f), // 3/10 cols = 30%
            NormalizedRect(0.80f, 0.10f, 0.82f, 0.25f)  // 2/10 cols = 20%
        )

        val res = FaceFilter.filterFaces(listOf(main, onMask30, offMask29), mask, 100, 100)
        assertEquals(listOf(main, onMask30), res.kept)
        assertEquals(1, res.ignoredCount)
    }

    @Test
    fun singleTinyFaceKept() {
        val tiny = NormalizedRect(0.45f, 0.45f, 0.47f, 0.47f)
        val res = FaceFilter.filterFaces(listOf(tiny), null, 0, 0)
        assertEquals(listOf(tiny), res.kept)
        assertEquals(0, res.ignoredCount)
    }

    @Test
    fun noFacesReturnsEmptyAndZeroIgnored() {
        val res = FaceFilter.filterFaces(emptyList(), null, 0, 0)
        assertTrue(res.kept.isEmpty())
        assertEquals(0, res.ignoredCount)
    }

    @Test
    fun visionAnalyzer_showsIgnoredCountOnlyWhenIgnored_andDrawsOnlyKeptFaceBoxes() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val srgb = ColorSpace.get(ColorSpace.Named.SRGB)
        val mainFace = NormalizedRect(0.10f, 0.20f, 0.40f, 0.50f) // h=0.30, on mask
        val ignoredFace = NormalizedRect(0.75f, 0.10f, 0.85f, 0.20f) // h=0.10 (33% < 50% off mask)
        val mask = maskWithRects(100, 100, mainFace)

        fun blackBmp(): Bitmap = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888, false, srgb).apply {
            eraseColor(Color.BLACK)
        }

        // Case 1: 1 kept + 1 ignored
        val resIgnored = VisionAnalyzer.analyzeLoadedBitmap(
            context = app,
            srcSize = SizeInt(200, 200),
            analysisBmp = blackBmp(),
            screenSize = SizeInt(1080, 2400),
            detectFaces = { listOf(mainFace, ignoredFace) },
            segmentSubject = { _, _ ->
                RawMaskOutput(SubjectStatus.FOUND, mask, 100, 100, null, usedFallback = false)
            }
        )
        assertEquals(1, resIgnored.faceCount)
        assertTrue(
            "Expected ignored count in summary, got: ${resIgnored.summary}",
            resIgnored.summary.startsWith("Faces: 1 (1 ignored) |")
        )
        // Check cyan box drawn for mainFace top edge (y=40, x=50), not for ignoredFace top edge (y=20, x=160)
        val mainPixel = resIgnored.annotatedBitmap.getPixel(50, 40)
        val ignoredPixel = resIgnored.annotatedBitmap.getPixel(160, 20)
        assertTrue("Expected cyan box pixel on kept face", Color.blue(mainPixel) > 200 && Color.green(mainPixel) > 150)
        assertEquals("Ignored face must not have cyan box drawn", 0, Color.blue(ignoredPixel))
        resIgnored.annotatedBitmap.recycle()

        // Case 2: 1 kept + 0 ignored (no bracket)
        val resClean = VisionAnalyzer.analyzeLoadedBitmap(
            context = app,
            srcSize = SizeInt(200, 200),
            analysisBmp = blackBmp(),
            screenSize = SizeInt(1080, 2400),
            detectFaces = { listOf(mainFace) },
            segmentSubject = { _, _ ->
                RawMaskOutput(SubjectStatus.FOUND, mask, 100, 100, null, usedFallback = false)
            }
        )
        assertEquals(1, resClean.faceCount)
        assertTrue(
            "Expected no ignored bracket when 0 ignored, got: ${resClean.summary}",
            resClean.summary.startsWith("Faces: 1 |")
        )
        assertFalse(resClean.summary.contains("ignored"))
        resClean.annotatedBitmap.recycle()
    }
}
