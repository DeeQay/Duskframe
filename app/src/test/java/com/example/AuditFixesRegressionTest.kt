package com.example

import android.app.Application
import android.graphics.Bitmap
import android.graphics.ColorSpace
import androidx.test.core.app.ApplicationProvider
import android.os.Looper
import com.example.data.ProjectRepository
import com.example.diagnostics.CrashReporter
import com.example.diagnostics.VisionAnalyzer
import com.example.imaging.ImageDecodePipeline
import com.example.math.SizeInt
import com.example.renderer.OffscreenRenderQueue
import com.example.ui.SettingsViewModel
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.coroutines.CoroutineContext

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AuditFixesRegressionTest {

    @Test
    fun normalizeDecodedBitmap_recyclesBothDecodedAndIntermediateOpaqueBitmap() {
        val srgb = ColorSpace.get(ColorSpace.Named.SRGB)
        val decoded = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888, true, srgb)
        val intermediate = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888, false, srgb)
        val capped = Bitmap.createBitmap(50, 50, Bitmap.Config.ARGB_8888, false, srgb)

        val result = ImageDecodePipeline.normalizeDecodedBitmap(
            decoded = decoded,
            cap = 50,
            ensureOpaque = { intermediate },
            ensureMax = { _, _ -> capped }
        )

        assertSame(capped, result)
        assertTrue("Original decoded bitmap must be recycled", decoded.isRecycled)
        assertTrue("Intermediate opaque bitmap must be recycled when downscaling allocates a new bitmap", intermediate.isRecycled)
        assertFalse("Returned bitmap must not be recycled", capped.isRecycled)
        capped.recycle()
    }

    @Test
    fun visionAnalyzer_recyclesAnalysisAndSegInputOnException() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val srgb = ColorSpace.get(ColorSpace.Named.SRGB)
        val analysisBmp = Bitmap.createBitmap(1280, 960, Bitmap.Config.ARGB_8888, false, srgb)
        var capturedSegInput: Bitmap? = null

        val caught = runCatching {
            VisionAnalyzer.analyzeLoadedBitmap(
                context = app,
                srcSize = SizeInt(1280, 960),
                analysisBmp = analysisBmp,
                screenSize = SizeInt(1080, 2400),
                detectFaces = { emptyList() },
                segmentSubject = { _, bmp ->
                    capturedSegInput = bmp
                    throw IllegalStateException("Simulated segmenter crash")
                }
            )
        }.exceptionOrNull()

        assertTrue("Expected segmenter exception to propagate", caught is IllegalStateException)
        val segBmp = capturedSegInput
        assertTrue("Expected segInput to be allocated for 1280px input", segBmp != null && segBmp !== analysisBmp)
        assertTrue("analysisBmp must be recycled even when segmentation throws", analysisBmp.isRecycled)
        assertTrue("segInput must be recycled even when segmentation throws", segBmp!!.isRecycled)
    }

    @Test
    fun offscreenRenderQueue_removesCompletedJobFromActiveJobs() {
        val baseline = OffscreenRenderQueue.activeJobCountForTest()
        val key = "AUDIT_TEST_JOB_KEY"
        val job1: CompletableJob = Job()
        val job2: CompletableJob = Job()

        OffscreenRenderQueue.registerActiveJob(key, job1)
        assertEquals(baseline + 1, OffscreenRenderQueue.activeJobCountForTest())

        // Superseded job completion must not evict newer job sharing the same key
        OffscreenRenderQueue.registerActiveJob(key, job2)
        job1.complete()
        assertEquals(baseline + 1, OffscreenRenderQueue.activeJobCountForTest())

        // Completing the active job removes its entry
        job2.complete()
        assertEquals(baseline, OffscreenRenderQueue.activeJobCountForTest())
    }

    @Test
    fun settingsViewModel_crashLogIoUsesIoDispatcherNotMainThread() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = SettingsViewModel(app)
        var dispatchedCount = 0
        val recordingDispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                dispatchedCount++
                block.run()
            }
        }
        vm.crashIoDispatcher = recordingDispatcher
        CrashReporter.writeCrashReport(app, Thread.currentThread(), RuntimeException("IO dispatch test"))

        vm.refreshLastCrash()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Expected refreshLastCrash to dispatch file read to IO dispatcher", dispatchedCount >= 1)

        val beforeClear = dispatchedCount
        vm.clearLastCrash()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Expected clearLastCrash to dispatch file delete to IO dispatcher", dispatchedCount > beforeClear)
        assertFalse(CrashReporter.crashFile(app).exists())
    }

    @Test
    fun settingsViewModel_loadSyntheticTestPhoto_ignoresConcurrentDuplicateTap() {
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            val repo = ProjectRepository(app)
            repo.deleteAllProjects()
            val vm = SettingsViewModel(app)

            vm.loadSyntheticTestPhoto()
            vm.loadSyntheticTestPhoto()

            val deadline = System.currentTimeMillis() + 5_000L
            while (vm.projectCount.value == 0 && System.currentTimeMillis() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(20L)
            }
            // Let any duplicate creation finish if the guard were missing
            Thread.sleep(150L)
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals("Double-tap must create only one synthetic project", 1, repo.listProjects().size)
            repo.deleteAllProjects()
        }
    }
}
