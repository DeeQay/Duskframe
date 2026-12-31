package com.example

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.data.ProjectRepository
import com.example.imaging.SyntheticPhotoGenerator
import com.example.model.AppJson
import com.example.model.BuiltInPresets
import com.example.model.EditParams
import com.example.model.Look
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SaveConcurrencyRegressionTest {

    @Test
    fun `concurrent loadProject on separate ProjectRepository must not delete in-flight AtomicFile new file`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val writerRepo = ProjectRepository(app)
        val readerRepo = ProjectRepository(app)

        val created = runBlocking {
            val bmp = SyntheticPhotoGenerator.generateTestPhoto(120, 160)
            try {
                writerRepo.createProjectFromBitmap(bmp, Look.NEUTRAL, BuiltInPresets.NONE.id)
            } finally {
                bmp.recycle()
            }
        }

        val paramsFile = File(created.folder, "params.json")
        val updatedParams = created.params.withLook(
            created.params.look.copy(
                adjust = created.params.look.adjust.copy(
                    image = created.params.look.adjust.image.copy(brightness = 59)
                )
            )
        )
        val updatedJson = AppJson.encodeToString(EditParams.serializer(), updatedParams).toByteArray()

        val writeStarted = CountDownLatch(1)
        val releaseWriter = CountDownLatch(1)
        val readerFinished = CountDownLatch(1)
        val writerError = AtomicReference<Throwable?>(null)
        val readerError = AtomicReference<Throwable?>(null)
        val readerBrightness = AtomicReference<Int?>(null)

        val writerThread = Thread({
            try {
                writerRepo.writeAtomic(paramsFile) { out ->
                    out.write(updatedJson)
                    writeStarted.countDown()
                    releaseWriter.await(5, TimeUnit.SECONDS)
                }
            } catch (t: Throwable) {
                writerError.set(t)
                writeStarted.countDown()
            }
        }, "test-atomic-writer")

        val readerThread = Thread({
            try {
                val loaded = runBlocking { readerRepo.loadProject(created.id) }
                readerBrightness.set(loaded?.params?.look?.adjust?.image?.brightness)
            } catch (t: Throwable) {
                readerError.set(t)
            } finally {
                readerFinished.countDown()
            }
        }, "test-atomic-reader")

        try {
            writerThread.start()
            assertTrue("Writer must reach mid-write state", writeStarted.await(5, TimeUnit.SECONDS))
            assertTrue("In-flight .new file must exist before reader starts", File("${paramsFile.path}.new").exists())

            // Start reader while writer holds params.json.new open before finishWrite().
            // Without a shared process-wide lock, AtomicFile.openRead() deletes params.json.new
            // and finishWrite()'s rename silently fails, leaving brightness = 0 on disk.
            readerThread.start()

            // Wait deterministically for the reader either to block on the shared lock
            // (fixed behavior) or to finish early after racing past (buggy behavior).
            val waitDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(500)
            while (readerFinished.count > 0 &&
                readerThread.state != Thread.State.BLOCKED &&
                System.nanoTime() < waitDeadline
            ) {
                Thread.yield()
            }

            releaseWriter.countDown()
            writerThread.join(5_000)
            readerThread.join(5_000)

            assertTrue("Writer thread must finish cleanly: ${writerError.get()}", writerError.get() == null)
            assertTrue("Reader thread must finish cleanly: ${readerError.get()}", readerError.get() == null)

            val afterSave = runBlocking { readerRepo.loadProject(created.id) }
            assertNotNull(afterSave)
            assertEquals(
                "Newest saved brightness must survive a concurrent loadProject on another ProjectRepository",
                59,
                afterSave!!.params.look.adjust.image.brightness
            )
            assertEquals(
                "Reader blocking on the shared lock must observe the committed brightness",
                59,
                readerBrightness.get()
            )
        } finally {
            releaseWriter.countDown()
            runBlocking { writerRepo.deleteProject(created.id) }
        }
    }
}
