package com.example

import android.app.Application
import android.graphics.Bitmap
import android.os.Looper
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppSettings
import com.example.data.ProjectRepository
import com.example.data.SettingsRepository
import com.example.diagnostics.PhotoAnalysisResult
import com.example.imaging.SyntheticPhotoGenerator
import com.example.model.AdjustParams
import com.example.model.BuiltInPresets
import com.example.model.Look
import com.example.model.ToneAdjust
import com.example.ui.EditorScreenState
import com.example.ui.EditorViewModel
import com.example.ui.SettingsViewModel
import com.example.vision.SubjectSegmenterPool
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FinalStabilityRoundTest {

    private class FakeSegmenter(val id: Int) {
        val closeCount = AtomicInteger(0)
        fun close() {
            closeCount.incrementAndGet()
        }
    }

    @Test
    fun subjectSegmenterPool_neverClosesInFlightClient_closesExactlyOnceAcrossFinishFailCancel() = runBlocking {
        val nextId = AtomicInteger(1)
        val created = mutableListOf<FakeSegmenter>()
        val pool = SubjectSegmenterPool(
            createClient = { FakeSegmenter(nextId.getAndIncrement()).also { created.add(it) } },
            closeClient = { it.close() }
        )

        // Two concurrent detections acquire segmenter #1
        val finishLease = pool.acquire()
        val failLease = pool.acquire()
        val old = finishLease.client
        assertSame(old, failLease.client)
        assertEquals(0, old.closeCount.get())

        // Recreate while both are running: new caller gets #2, #1 stays open
        val newLease = pool.recreateAndAcquire()
        val fresh = newLease.client
        assertNotSame(old, fresh)
        assertEquals(0, old.closeCount.get())
        assertEquals(0, fresh.closeCount.get())

        // First running detection finishes normally -> #1 still open because failLease is active
        finishLease.close()
        finishLease.close() // double-close must be idempotent
        assertEquals(0, old.closeCount.get())

        // Second running detection fails with an exception -> #1 closes exactly once
        try {
            failLease.use { throw IllegalStateException("inference failure") }
        } catch (_: IllegalStateException) {
            // expected
        }
        failLease.close()
        assertEquals(1, old.closeCount.get())
        assertEquals(0, fresh.closeCount.get())

        // Verify cancellation path on segmenter #2 -> replaced by #3, #2 closes only after cancel exits
        val gate = CompletableDeferred<Unit>()
        val cancelledJob = async(start = CoroutineStart.UNDISPATCHED) {
            newLease.use {
                gate.await()
            }
        }
        val thirdLease = pool.recreateAndAcquire()
        assertNotSame(fresh, thirdLease.client)
        assertEquals(0, fresh.closeCount.get())

        cancelledJob.cancel(CancellationException("cancelled detection"))
        try {
            cancelledJob.await()
        } catch (_: CancellationException) {
            // expected
        }
        assertEquals(1, fresh.closeCount.get())
        assertEquals(0, thirdLease.client.closeCount.get())

        // Idle recreate closes old immediately once
        val third = thirdLease.client
        thirdLease.close()
        assertEquals(0, third.closeCount.get())
        val fourthLease = pool.recreateAndAcquire()
        assertEquals(1, third.closeCount.get())
        assertEquals(0, fourthLease.client.closeCount.get())
        fourthLease.close()
        assertEquals(4, created.size)
    }

    @Test
    fun settingsViewModel_clearAndOnCleared_dropBitmapReferenceWithoutRecycling() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = SettingsViewModel(app)
        val field = SettingsViewModel::class.java.getDeclaredField("_photoAnalysisResult").apply {
            isAccessible = true
        }
        @Suppress("UNCHECKED_CAST")
        val state = field.get(vm) as MutableStateFlow<PhotoAnalysisResult?>

        val bmp1 = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        state.value = PhotoAnalysisResult(
            annotatedBitmap = bmp1,
            faceCount = 0,
            maskCoveragePercent = 0f,
            usedFallbackSegmenter = false,
            decodeMs = 1L,
            faceMs = 1L,
            segMs = 1L,
            cropMs = 1L,
            summary = "test1"
        )
        vm.clearPhotoAnalysis()
        assertNull(vm.photoAnalysisResult.value)
        assertFalse("clearPhotoAnalysis must not eagerly recycle bitmap", bmp1.isRecycled)

        val bmp2 = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        state.value = PhotoAnalysisResult(
            annotatedBitmap = bmp2,
            faceCount = 1,
            maskCoveragePercent = 25f,
            usedFallbackSegmenter = false,
            decodeMs = 1L,
            faceMs = 1L,
            segMs = 1L,
            cropMs = 1L,
            summary = "test2"
        )
        SettingsViewModel::class.java.getDeclaredMethod("onCleared").apply {
            isAccessible = true
            invoke(vm)
        }
        assertNull("onCleared must drop photoAnalysisResult reference", vm.photoAnalysisResult.value)
        assertFalse("onCleared must not eagerly recycle bitmap", bmp2.isRecycled)
    }

    @Test
    fun editorViewModel_resetAll_usesSavedDefaultLookBeforeLoadAndRightAfterSetAsDefaultLook() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val settingsRepo = SettingsRepository(app)
        val projectRepo = ProjectRepository(app)
        val savedDefault = Look(
            adjust = AdjustParams(image = ToneAdjust(brightness = 42))
        )
        val updatedDefault = Look(
            adjust = AdjustParams(image = ToneAdjust(brightness = -33))
        )

        val created = runBlocking {
            settingsRepo.setAutoLookOnImport(true)
            settingsRepo.setDefaultLook("SavedDefault", savedDefault)
            val bmp = SyntheticPhotoGenerator.generateTestPhoto(200, 260)
            val proj = try {
                projectRepo.createProjectFromBitmap(bmp, BuiltInPresets.SPOTLIGHT.look, BuiltInPresets.SPOTLIGHT.id)
            } finally {
                bmp.recycle()
            }
            repoSaveNoMask(projectRepo, proj.id, proj.meta)
            proj
        }

        val vm = EditorViewModel(app, SavedStateHandle(mapOf("projectId" to created.id)))
        waitUntil(timeoutMs = 5_000L) { vm.screenState.value is EditorScreenState.Ready }

        // Case 1: Simulate resetAll() firing before settings have loaded (cached factory AppSettings)
        val latestSettingsField = EditorViewModel::class.java.getDeclaredField("latestSettings").apply {
            isAccessible = true
        }
        val settingsLoadedField = EditorViewModel::class.java.getDeclaredField("settingsLoaded").apply {
            isAccessible = true
        }
        latestSettingsField.set(vm, AppSettings())
        settingsLoadedField.setBoolean(vm, false)

        vm.resetAll()
        waitUntil(timeoutMs = 5_000L) {
            (vm.screenState.value as? EditorScreenState.Ready)?.params?.look?.approxEquals(savedDefault) == true
        }
        val afterPreloadReset = (vm.screenState.value as EditorScreenState.Ready).params.look
        assertTrue(
            "resetAll before settings load must use saved Default Look, got brightness=${afterPreloadReset.adjust.image.brightness}",
            afterPreloadReset.approxEquals(savedDefault)
        )

        // Case 2: Call setAsDefaultLook and immediately resetAll before DataStore emission returns
        vm.setAsDefaultLook("UpdatedDefault", updatedDefault)
        vm.resetAll()
        val afterImmediateReset = (vm.screenState.value as EditorScreenState.Ready).params.look
        assertTrue(
            "resetAll right after setAsDefaultLook must immediately use new Default Look, got brightness=${afterImmediateReset.adjust.image.brightness}",
            afterImmediateReset.approxEquals(updatedDefault)
        )
    }

    @Test
    fun projectRepository_atomicWritePreservesPreviousFileOnAbort_andBacksUpCorruptPresetsJson() {
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Application>()
            val repo = ProjectRepository(app)

            // 1. Aborted AtomicFile write must leave original file untouched
            val tempDir = File(app.cacheDir, "atomic_test_${System.nanoTime()}").apply { mkdirs() }
            val target = File(tempDir, "params.json")
            val original = "{\"schemaVersion\":1,\"marker\":\"OLD\"}"
            target.writeText(original)

            try {
                repo.writeAtomic(target) { out ->
                    out.write("{\"PARTIAL".toByteArray())
                    throw IOException("Simulated crash mid-write")
                }
                fail("Expected IOException from simulated crash")
            } catch (_: IOException) {
                // expected
            }
            assertEquals("Original file must remain intact after failed atomic write", original, target.readText())
            assertFalse("No leftover .new temp file should remain", File(tempDir, "params.json.new").exists())
            tempDir.deleteRecursively()

            // 2. Unreadable presets.json must be backed up before overwriting on saveUserPreset
            val presetsFile = File(app.filesDir, "presets.json")
            val primaryBackup = File(app.filesDir, "presets.json.corrupt")
            app.filesDir.listFiles()?.forEach { f ->
                if (f.name.startsWith("presets.json.corrupt")) f.delete()
            }
            val brokenPayload = "{broken_presets_json"
            presetsFile.writeText(brokenPayload)

            val saved = repo.saveUserPreset("Fresh", Look.NEUTRAL)
            assertTrue("Broken presets.json backup must be created before overwrite", primaryBackup.exists())
            assertEquals(brokenPayload, primaryBackup.readText())

            val reloaded = repo.loadUserPresets()
            assertEquals(1, reloaded.size)
            assertEquals(saved.id, reloaded.first().id)

            // 3. AtomicFile .bak recovery when main file is missing
            val bmp = SyntheticPhotoGenerator.generateTestPhoto(120, 160)
            val proj = try {
                repo.createProjectFromBitmap(bmp, Look.NEUTRAL, BuiltInPresets.NONE.id)
            } finally {
                bmp.recycle()
            }
            val metaFile = File(proj.folder, "meta.json")
            val metaBak = File(proj.folder, "meta.json.bak")
            metaFile.copyTo(metaBak, overwrite = true)
            assertTrue(metaFile.delete())

            val recovered = repo.loadProject(proj.id)
            assertTrue("loadProject must recover meta.json from .bak", recovered != null)
            assertEquals(proj.id, recovered!!.id)

            repo.deleteProject(proj.id)
            primaryBackup.delete()
            presetsFile.delete()
        }
    }

    private suspend fun repoSaveNoMask(
        repo: ProjectRepository,
        id: String,
        meta: com.example.model.ProjectMeta
    ) {
        repo.saveMeta(id, meta.copy(maskAttempted = true, hasMask = false))
    }

    private fun waitUntil(timeoutMs: Long, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(15L)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Timed out waiting for condition after ${timeoutMs}ms", predicate())
    }
}
