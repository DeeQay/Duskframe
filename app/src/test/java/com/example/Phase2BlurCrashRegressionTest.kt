package com.example

import android.app.Application
import android.graphics.Bitmap
import android.os.Looper
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.example.data.ProjectRepository
import com.example.imaging.SyntheticPhotoGenerator
import com.example.model.BuiltInPresets
import com.example.model.Look
import com.example.renderer.SourceBlurEngine
import com.example.ui.EditorScreenState
import com.example.ui.EditorViewModel
import com.example.vision.MaskRefiner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase2BlurCrashRegressionTest {

    @Test
    fun `SourceBlurEngine handles 2000 concurrent calls with random and extreme parameters safely`() = runBlocking {
        val srcMedium = SyntheticPhotoGenerator.generateTestPhoto(120, 160)
        val maskMedium = SyntheticPhotoGenerator.generateDiscAndMask(120, 160, discRadiusPx = 40f).second
        val fullWhiteMask = SyntheticPhotoGenerator.generateFlatGrey(120, 160, 255)
        val largeSrc = SyntheticPhotoGenerator.generateFlatGrey(1200, 1600, 180)
        val tinySrc = SyntheticPhotoGenerator.generateFlatGrey(16, 16, 128)

        val rng = Random(90210)
        val extremeRadii = floatArrayOf(0f, 1f, 100f, 5000f, Float.NaN, Float.POSITIVE_INFINITY, -10f)

        try {
            // Run 2000 concurrent blur calls in batches across worker threads
            val totalCalls = 2000
            val batchSize = 100
            for (batchStart in 0 until totalCalls step batchSize) {
                coroutineScope {
                    val jobs = (batchStart until (batchStart + batchSize)).map { idx ->
                        val src = when (idx % 12) {
                            0 -> tinySrc
                            1 -> largeSrc
                            else -> srcMedium
                        }
                        val useMask = when (idx % 4) {
                            0 -> null
                            1 -> maskMedium
                            2 -> fullWhiteMask
                            else -> maskMedium
                        }
                        val radius = if (idx < extremeRadii.size) {
                            extremeRadii[idx]
                        } else if (idx % 17 == 0) {
                            extremeRadii[idx % extremeRadii.size]
                        } else {
                            rng.nextFloat() * 180f
                        }
                        val protectBlur = idx % 2 == 0
                        val protection = when (idx % 5) {
                            0 -> 0
                            1 -> 1
                            2 -> 100
                            else -> rng.nextInt(0, 101)
                        }
                        async(Dispatchers.Default) {
                            val bmp = SourceBlurEngine.computeBlurredBitmap(
                                source = src,
                                mask = useMask,
                                radiusSourcePx = radius,
                                protectBlur = protectBlur,
                                protection = protection
                            )
                            try {
                                assertFalse("Blurred bitmap must never be pre-recycled", bmp.isRecycled)
                                assertTrue("Invalid width=${bmp.width}", bmp.width in 8..SourceBlurEngine.MAX_WORK_DIM)
                                assertTrue("Invalid height=${bmp.height}", bmp.height in 8..SourceBlurEngine.MAX_WORK_DIM)
                                assertEquals(Bitmap.Config.ARGB_8888, bmp.config)
                                assertTrue(max(bmp.width, bmp.height) <= SourceBlurEngine.MAX_WORK_DIM)
                                val centerPx = bmp.getPixel(bmp.width / 2, bmp.height / 2)
                                assertEquals(0xFF, (centerPx ushr 24) and 0xFF)
                            } finally {
                                bmp.recycle()
                            }
                        }
                    }
                    jobs.awaitAll()
                }
            }

            // Verify protection=0 and protection=100 yield byte-identical CPU blurred output
            val blur0 = SourceBlurEngine.computeBlurredBitmap(srcMedium, maskMedium, 25f, protectBlur = true, protection = 0)
            val blur100 = SourceBlurEngine.computeBlurredBitmap(srcMedium, maskMedium, 25f, protectBlur = true, protection = 100)
            try {
                assertEquals(blur0.width, blur100.width)
                assertEquals(blur0.height, blur100.height)
                val p0 = IntArray(blur0.width * blur0.height).also { blur0.getPixels(it, 0, blur0.width, 0, 0, blur0.width, blur0.height) }
                val p100 = IntArray(blur100.width * blur100.height).also { blur100.getPixels(it, 0, blur100.width, 0, 0, blur100.width, blur100.height) }
                assertTrue("Protection change must not alter CPU blurred texture", p0.contentEquals(p100))
            } finally {
                blur0.recycle()
                blur100.recycle()
            }
        } finally {
            srcMedium.recycle()
            maskMedium.recycle()
            fullWhiteMask.recycle()
            largeSrc.recycle()
            tinySrc.recycle()
        }
    }

    @Test
    fun `EditorViewModel survives 2000 rapid blur and subject slider changes and lands on exact final state`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = ProjectRepository(app)
        val (srcBmp, maskBmp) = SyntheticPhotoGenerator.generateDiscAndMask(240, 320, discRadiusPx = 64f)
        val created = repo.createProjectFromBitmap(srcBmp, Look.CLASSIC_OVAL, BuiltInPresets.CLASSIC_OVAL.id)
        srcBmp.recycle()

        val conf = MaskRefiner.confidenceFromGrayscaleBitmap(maskBmp)
        val rawConfBmp = MaskRefiner.confidenceToGrayscaleBitmap(conf, maskBmp.width, maskBmp.height)
        FileOutputStream(File(created.folder, "mask_raw.png")).use {
            rawConfBmp.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        rawConfBmp.recycle()
        maskBmp.recycle()
        repo.saveMeta(created.id, created.meta.copy(maskAttempted = true, hasMask = true))

        val store = ViewModelStore()
        try {
            val vm = ViewModelProvider(
                store,
                object : ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
                        return EditorViewModel(app, SavedStateHandle(mapOf("projectId" to created.id))) as T
                    }
                }
            ).get("phase2_stress", EditorViewModel::class.java)

            withTimeout(10_000L) {
                while (vm.screenState.value !is EditorScreenState.Ready) {
                    shadowOf(Looper.getMainLooper()).idle()
                    kotlinx.coroutines.delay(10L)
                }
            }

            val rng = Random(2026)
            var lastRequested = (vm.screenState.value as EditorScreenState.Ready).params
            for (i in 0 until 2000) {
                val cur = (vm.screenState.value as EditorScreenState.Ready).params
                val next = cur.copy(
                    look = cur.look.copy(
                        blur = cur.look.blur.copy(
                            amount = when (i) {
                                0 -> 0
                                1 -> 1
                                2 -> 100
                                1999 -> 77
                                else -> rng.nextInt(0, 101)
                            },
                            size = if (i == 1999) 34 else rng.nextInt(0, 101),
                            feather = if (i == 1999) 62 else rng.nextInt(0, 101),
                            linked = if (i == 1999) false else rng.nextBoolean()
                        ),
                        subject = cur.look.subject.copy(
                            vignetteProtection = if (i == 1999) 83 else rng.nextInt(0, 101),
                            blurProtection = if (i == 1999) 67 else rng.nextInt(0, 101),
                            edgeSoftness = if (i == 1999) 45 else if (i % 4 == 0) rng.nextInt(0, 101) else cur.look.subject.edgeSoftness,
                            edgeShift = if (i == 1999) -18 else if (i % 5 == 0) rng.nextInt(-100, 101) else cur.look.subject.edgeShift,
                            protectBlur = if (i == 1999) true else rng.nextBoolean(),
                            protectVignette = if (i == 1999) false else rng.nextBoolean()
                        )
                    )
                )
                lastRequested = next
                vm.updateLiveParams(next, touchedGeometry = false)
                if (i % 25 == 0) {
                    shadowOf(Looper.getMainLooper()).idle()
                }
            }

            // Drain main looper collectors and await confined background queue
            shadowOf(Looper.getMainLooper()).idle()
            withTimeout(15_000L) {
                vm.awaitBlurAndMaskIdle()
            }
            shadowOf(Looper.getMainLooper()).idle()

            val finalReady = vm.screenState.value as EditorScreenState.Ready
            assertEquals(lastRequested.look.blur, finalReady.params.look.blur)
            assertEquals(lastRequested.look.subject, finalReady.params.look.subject)

            val finalTex = vm.textures.value
            assertNotNull(finalTex)
            assertNotNull("Expected non-null blurredBitmap for amount=77", finalTex!!.blurredBitmap)
            assertFalse(finalTex.blurredBitmap!!.isRecycled)
            assertNotNull("Expected non-null maskBitmap", finalTex.maskBitmap)
            assertFalse(finalTex.maskBitmap!!.isRecycled)
        } finally {
            store.clear()
            shadowOf(Looper.getMainLooper()).idle()
            repo.deleteProject(created.id)
        }
    }
}
