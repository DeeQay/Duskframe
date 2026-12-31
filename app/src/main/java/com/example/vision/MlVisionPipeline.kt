package com.example.vision

import android.content.Context
import android.graphics.Bitmap
import com.example.model.NormalizedPoint
import com.example.model.NormalizedRect
import com.google.android.gms.common.Feature
import com.google.android.gms.common.api.OptionalModuleApi
import com.google.android.gms.common.moduleinstall.InstallStatusListener
import com.google.android.gms.common.moduleinstall.ModuleInstall
import com.google.android.gms.common.moduleinstall.ModuleInstallRequest
import com.google.android.gms.common.moduleinstall.ModuleInstallStatusUpdate.InstallState
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import com.google.mlkit.vision.segmentation.subject.SubjectSegmentation
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenter
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenterOptions
import android.os.Looper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

enum class SubjectStatus {
    FINDING,
    DOWNLOADING_MODEL,
    FOUND,
    NO_SUBJECT,
    UNAVAILABLE
}

data class RawMaskOutput(
    val status: SubjectStatus,
    val guidedConfidence: FloatArray? = null,
    val width: Int = 0,
    val height: Int = 0,
    val centroid: NormalizedPoint? = null,
    val usedFallback: Boolean = false
)

internal interface SubjectSegmentationBackend {
    suspend fun isSubjectModuleAvailable(context: Context): Boolean?
    suspend fun installSubjectModuleAndAwait(context: Context): Boolean
    suspend fun runSubjectSegmentation(context: Context, bitmap: Bitmap): Triple<FloatArray, Int, Int>?
    suspend fun runSelfieSegmentation(bitmap: Bitmap): Triple<FloatArray, Int, Int>?
}

internal class SubjectSegmenterPool<T : Any>(
    private val createClient: () -> T,
    private val closeClient: (T) -> Unit
) {
    internal class Entry<T : Any>(val client: T) {
        var inFlight: Int = 0
        var retired: Boolean = false
        var closed: Boolean = false
    }

    internal class Lease<T : Any> internal constructor(
        private val entry: Entry<T>,
        private val onRelease: (Entry<T>) -> Unit
    ) : AutoCloseable {
        val client: T get() = entry.client
        private val released = AtomicBoolean(false)

        override fun close() {
            if (released.compareAndSet(false, true)) {
                onRelease(entry)
            }
        }
    }

    private val lock = Any()
    private var current: Entry<T>? = null

    fun acquire(): Lease<T> = synchronized(lock) {
        val entry = current ?: Entry(createClient()).also { current = it }
        entry.inFlight++
        Lease(entry, ::release)
    }

    fun recreateAndAcquire(): Lease<T> {
        var entryToClose: Entry<T>? = null
        val freshLease = synchronized(lock) {
            val old = current
            if (old != null) {
                old.retired = true
                if (old.inFlight == 0 && !old.closed) {
                    old.closed = true
                    entryToClose = old
                }
            }
            val fresh = Entry(createClient())
            current = fresh
            fresh.inFlight++
            Lease(fresh, ::release)
        }
        entryToClose?.let { runCatching { closeClient(it.client) } }
        return freshLease
    }

    private fun release(entry: Entry<T>) {
        var shouldClose = false
        synchronized(lock) {
            if (entry.inFlight > 0) entry.inFlight--
            if (entry.retired && entry.inFlight == 0 && !entry.closed) {
                entry.closed = true
                shouldClose = true
            }
        }
        if (shouldClose) {
            runCatching { closeClient(entry.client) }
        }
    }
}

object MlVisionPipeline {

    const val SUBJECT_MODULE_WAIT_TIMEOUT_MS = 10_000L
    private const val SUBJECT_INFERENCE_TIMEOUT_MS = 10_000L

    private val closeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val subjectSegmenterPool = SubjectSegmenterPool(
        createClient = { newSubjectSegmenter() },
        closeClient = { client ->
            if (Looper.myLooper() == Looper.getMainLooper()) {
                closeScope.launch { runCatching { client.close() } }
            } else {
                runCatching { client.close() }
            }
        }
    )

    private fun newSubjectSegmenter(): SubjectSegmenter {
        val options = SubjectSegmenterOptions.Builder()
            .enableForegroundConfidenceMask()
            .build()
        return SubjectSegmentation.getClient(options)
    }

    // Matches SubjectSegmenter.getOptionalFeatures() without creating a MobileVisionBase client,
    // which otherwise eagerly triggers ModelResource.load() and logs MlKitException before download completes.
    internal val subjectModuleApi = OptionalModuleApi {
        arrayOf(Feature("mlkit.segmentation.subject", 1L))
    }

    private val defaultBackend = object : SubjectSegmentationBackend {
        override suspend fun isSubjectModuleAvailable(context: Context): Boolean? {
            return runCatching {
                val moduleInstall = ModuleInstall.getClient(context.applicationContext)
                moduleInstall.areModulesAvailable(subjectModuleApi).await().areModulesAvailable()
            }.getOrNull()
        }

        override suspend fun installSubjectModuleAndAwait(context: Context): Boolean {
            val appContext = context.applicationContext
            val moduleInstall = ModuleInstall.getClient(appContext)
            var listener: InstallStatusListener? = null
            return try {
                suspendCancellableCoroutine { cont ->
                    val statusListener = InstallStatusListener { update ->
                        when (update.installState) {
                            InstallState.STATE_COMPLETED -> if (cont.isActive) cont.resume(true)
                            InstallState.STATE_FAILED,
                            InstallState.STATE_CANCELED -> if (cont.isActive) cont.resume(false)
                            else -> Unit
                        }
                    }
                    listener = statusListener
                    val request = ModuleInstallRequest.newBuilder()
                        .addApi(subjectModuleApi)
                        .setListener(statusListener)
                        .build()
                    moduleInstall.installModules(request)
                        .addOnSuccessListener { response ->
                            if (response.areModulesAlreadyInstalled() && cont.isActive) {
                                cont.resume(true)
                            }
                        }
                        .addOnFailureListener {
                            if (cont.isActive) cont.resume(false)
                        }
                }
            } finally {
                // Only unregisters our observer; Play Services continues installing in background if in flight.
                listener?.let { runCatching { moduleInstall.unregisterListener(it) } }
            }
        }

        override suspend fun runSubjectSegmentation(context: Context, bitmap: Bitmap): Triple<FloatArray, Int, Int>? {
            return subjectSegmenterPool.recreateAndAcquire().use { lease ->
                val image = InputImage.fromBitmap(bitmap, 0)
                val result = lease.client.process(image).await()
                val buf = result.foregroundConfidenceMask ?: return null
                buf.rewind()
                val arr = FloatArray(buf.remaining())
                buf.get(arr)
                if (arr.size != bitmap.width * bitmap.height) return null
                Triple(arr, bitmap.width, bitmap.height)
            }
        }

        override suspend fun runSelfieSegmentation(bitmap: Bitmap): Triple<FloatArray, Int, Int>? {
            val options = SelfieSegmenterOptions.Builder()
                .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE)
                .build()
            val segmenter = Segmentation.getClient(options)
            return try {
                val image = InputImage.fromBitmap(bitmap, 0)
                val mask = segmenter.process(image).await()
                val byteBuf = mask.buffer
                byteBuf.rewind()
                val floatBuf = byteBuf.asFloatBuffer()
                val arr = FloatArray(floatBuf.remaining())
                floatBuf.get(arr)
                Triple(arr, mask.width, mask.height)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            } finally {
                segmenter.close()
            }
        }
    }

    suspend fun checkSubjectModuleAvailable(context: Context): Boolean? = runCatching {
        withTimeout(2_000L) {
            defaultBackend.isSubjectModuleAvailable(context)
        }
    }.getOrNull()

    suspend fun detectFaces(bitmap: Bitmap): List<NormalizedRect> = withContext(Dispatchers.Default) {
        val options = FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setMinFaceSize(0.05f)
            .build()
        val detector = FaceDetection.getClient(options)
        try {
            val image = InputImage.fromBitmap(bitmap, 0)
            val faces = detector.process(image).await()
            val w = bitmap.width.toFloat().coerceAtLeast(1f)
            val h = bitmap.height.toFloat().coerceAtLeast(1f)
            faces.map { face ->
                val b = face.boundingBox
                NormalizedRect(
                    left = (b.left / w).coerceIn(0f, 1f),
                    top = (b.top / h).coerceIn(0f, 1f),
                    right = (b.right / w).coerceIn(0f, 1f),
                    bottom = (b.bottom / h).coerceIn(0f, 1f)
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            emptyList()
        } finally {
            detector.close()
        }
    }

    /**
     * Runs Subject Segmentation with a strict 10s combined budget for availability + download wait.
     * If the module is not ready within 10s, immediately falls back to bundled Selfie Segmentation
     * while allowing Play Services to finish installing in the background for the next project.
     */
    suspend fun segmentSubject(
        context: Context,
        bitmap: Bitmap,
        onStatusChange: (SubjectStatus) -> Unit
    ): RawMaskOutput = segmentSubjectWithBackend(
        context = context,
        bitmap = bitmap,
        backend = defaultBackend,
        moduleWaitTimeoutMs = SUBJECT_MODULE_WAIT_TIMEOUT_MS,
        onStatusChange = onStatusChange
    )

    internal suspend fun segmentSubjectWithBackend(
        context: Context,
        bitmap: Bitmap,
        backend: SubjectSegmentationBackend,
        moduleWaitTimeoutMs: Long = SUBJECT_MODULE_WAIT_TIMEOUT_MS,
        onStatusChange: (SubjectStatus) -> Unit
    ): RawMaskOutput {
        onStatusChange(SubjectStatus.FINDING)

        val subjectConfidence = trySubjectSegmentation(
            context = context,
            bitmap = bitmap,
            backend = backend,
            moduleWaitTimeoutMs = moduleWaitTimeoutMs,
            onStatusChange = onStatusChange
        )
        val rawPair = if (subjectConfidence != null) {
            subjectConfidence to false
        } else {
            onStatusChange(SubjectStatus.FINDING)
            val selfie = backend.runSelfieSegmentation(bitmap)
            selfie?.let { it to true }
        }

        if (rawPair == null) {
            onStatusChange(SubjectStatus.UNAVAILABLE)
            return RawMaskOutput(status = SubjectStatus.UNAVAILABLE)
        }

        val (rawData, usedFallback) = rawPair
        val (rawFloats, rawW, rawH) = rawData
        val guided = MaskRefiner.guidedFilterConfidence(bitmap, rawFloats, rawW, rawH)
        val check = MaskRefiner.buildThresholdedMaskBitmap(guided, bitmap.width, bitmap.height, edgeSoftness = 30)
        val hasSubject = check.coverageFraction >= 0.005f
        check.maskBitmap.recycle()

        if (!hasSubject) {
            onStatusChange(SubjectStatus.NO_SUBJECT)
            return RawMaskOutput(status = SubjectStatus.NO_SUBJECT, usedFallback = usedFallback)
        }

        onStatusChange(SubjectStatus.FOUND)
        return RawMaskOutput(
            status = SubjectStatus.FOUND,
            guidedConfidence = guided,
            width = bitmap.width,
            height = bitmap.height,
            centroid = check.centroid,
            usedFallback = usedFallback
        )
    }

    private suspend fun trySubjectSegmentation(
        context: Context,
        bitmap: Bitmap,
        backend: SubjectSegmentationBackend,
        moduleWaitTimeoutMs: Long,
        onStatusChange: (SubjectStatus) -> Unit
    ): Triple<FloatArray, Int, Int>? {
        val readyForInference = try {
            withTimeout(moduleWaitTimeoutMs) {
                val available = backend.isSubjectModuleAvailable(context) ?: return@withTimeout false
                if (available) {
                    true
                } else {
                    onStatusChange(SubjectStatus.DOWNLOADING_MODEL)
                    val installed = backend.installSubjectModuleAndAwait(context)
                    installed && (backend.isSubjectModuleAvailable(context) == true)
                }
            }
        } catch (ce: CancellationException) {
            if (ce !is TimeoutCancellationException) throw ce
            false
        } catch (_: Throwable) {
            false
        }

        if (!readyForInference) return null

        onStatusChange(SubjectStatus.FINDING)
        return try {
            withTimeout(SUBJECT_INFERENCE_TIMEOUT_MS) {
                backend.runSubjectSegmentation(context, bitmap)
            }
        } catch (ce: CancellationException) {
            if (ce !is TimeoutCancellationException) throw ce
            null
        } catch (_: Throwable) {
            null
        }
    }
}
