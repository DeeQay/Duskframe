package com.example

import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import com.example.imaging.SyntheticPhotoGenerator
import com.example.vision.MlVisionPipeline
import com.example.vision.SubjectSegmenterPool
import com.example.vision.SubjectSegmentationBackend
import com.example.vision.SubjectStatus
import com.google.mlkit.common.MlKit
import com.google.mlkit.vision.segmentation.subject.SubjectSegmentation
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenterOptions
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SubjectModuleDescriptorTest {

    @Test
    fun `hardcoded subjectModuleApi matches real SubjectSegmentation client getOptionalFeatures`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        runCatching { MlKit.initialize(ctx) }
        val options = SubjectSegmenterOptions.Builder()
            .enableForegroundConfidenceMask()
            .build()
        val realClient = SubjectSegmentation.getClient(options)
        try {
            val expected = realClient.optionalFeatures
            val actual = MlVisionPipeline.subjectModuleApi.optionalFeatures
            assertEquals("Feature count mismatch", expected.size, actual.size)
            for (i in expected.indices) {
                assertEquals("Feature name mismatch at index $i", expected[i].name, actual[i].name)
                assertEquals("Feature version mismatch at index $i", expected[i].version, actual[i].version)
            }
        } finally {
            realClient.close()
        }
    }

    @Test
    fun `download completing while app is open immediately creates client and runs SubjectSegmentation`() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val (bmp, mask) = SyntheticPhotoGenerator.generateDiscAndMask(96, 128, discRadiusPx = 30f)
        val w = bmp.width
        val h = bmp.height
        val conf = FloatArray(w * h) { idx ->
            val x = idx % w - w / 2
            val y = idx / w - h / 2
            if (x * x + y * y <= 24 * 24) 0.95f else 0.05f
        }

        var moduleAvailable = false
        var installCalls = 0
        var subjectRuns = 0
        var selfieRuns = 0
        val statuses = mutableListOf<SubjectStatus>()

        val backend = object : SubjectSegmentationBackend {
            override suspend fun isSubjectModuleAvailable(context: Context): Boolean = moduleAvailable

            override suspend fun installSubjectModuleAndAwait(context: Context): Boolean {
                installCalls++
                delay(50L)
                // Simulate Play Services completing download while the app is open
                moduleAvailable = true
                return true
            }

            override suspend fun runSubjectSegmentation(context: Context, bitmap: Bitmap): Triple<FloatArray, Int, Int> {
                subjectRuns++
                return Triple(conf, w, h)
            }

            override suspend fun runSelfieSegmentation(bitmap: Bitmap): Triple<FloatArray, Int, Int> {
                selfieRuns++
                return Triple(conf, w, h)
            }
        }

        try {
            val result = MlVisionPipeline.segmentSubjectWithBackend(
                context = ctx,
                bitmap = bmp,
                backend = backend,
                moduleWaitTimeoutMs = 2_000L,
                onStatusChange = { statuses += it }
            )
            assertEquals(1, installCalls)
            assertEquals(1, subjectRuns)
            assertEquals(0, selfieRuns)
            assertEquals(SubjectStatus.FOUND, result.status)
            assertFalse("Must use SubjectSegmentation once download finishes", result.usedFallback)
            assertTrue(SubjectStatus.DOWNLOADING_MODEL in statuses)
        } finally {
            bmp.recycle()
            mask.recycle()
        }
    }

    @Test
    fun `SubjectSegmenterPool creates fresh client on recreateAndAcquire`() {
        var created = 0
        var closed = 0
        val pool = SubjectSegmenterPool(
            createClient = { "client_${++created}" },
            closeClient = { closed++ }
        )
        pool.recreateAndAcquire().use { lease1 ->
            assertEquals("client_1", lease1.client)
        }
        assertEquals(0, closed)
        pool.recreateAndAcquire().use { lease2 ->
            assertEquals("client_2", lease2.client)
        }
        assertEquals(1, closed)
    }
}
