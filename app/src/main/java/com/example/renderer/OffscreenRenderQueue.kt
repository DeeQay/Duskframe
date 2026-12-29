package com.example.renderer

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.ColorSpace
import android.graphics.HardwareRenderer
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.hardware.HardwareBuffer
import android.media.ImageReader
import android.util.Log
import com.example.imaging.ImageDecodePipeline
import com.example.math.GeometryMath
import com.example.math.Mat3
import com.example.model.EditParams
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class RenderKind {
    EXPORT,
    FULLSCREEN,
    THUMBNAIL,
    PRESET_CARD,
    SELF_TEST
}

/**
 * Single serial offscreen render queue running on one dedicated background thread.
 * Newer requests of the same RenderKind cancel stale ones (except SELF_TEST/PRESET_CARD when keyed).
 */
object OffscreenRenderQueue {

    private val renderDispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "VignetteWall-OffscreenRenderer").apply { isDaemon = true }
    }.asCoroutineDispatcher()

    private val queueScope = CoroutineScope(SupervisorJob() + renderDispatcher)
    private val serialMutex = Mutex()
    private val activeJobs = mutableMapOf<String, Job>()

    private val openImageReaders = AtomicInteger(0)
    private val openHardwareRenderers = AtomicInteger(0)

    fun currentOpenImageReaders(): Int = openImageReaders.get()
    fun currentOpenHardwareRenderers(): Int = openHardwareRenderers.get()

    suspend fun render(
        kind: RenderKind,
        requestKey: String = kind.name,
        outW: Int,
        outH: Int,
        sourceBitmap: Bitmap,
        blurredBitmap: Bitmap? = null,
        maskBitmap: Bitmap? = null,
        bgColorBitmap: Bitmap? = null,
        params: EditParams,
        sourceMatrix: Mat3? = null,
        maskMatrix: Mat3? = null,
        ditherEnabled: Boolean = true
    ): Bitmap {
        require(sourceBitmap.width <= ImageDecodePipeline.MAX_GPU_TEXTURE_DIM && sourceBitmap.height <= ImageDecodePipeline.MAX_GPU_TEXTURE_DIM) {
            "Source texture exceeds 4096 px cap (${sourceBitmap.width}x${sourceBitmap.height})"
        }
        val finalMaskMat = maskMatrix ?: GeometryMath.frameToSourceMatrix(
            sourceW = sourceBitmap.width,
            sourceH = sourceBitmap.height,
            outW = outW,
            outH = outH,
            geometry = params.geometry
        )
        val finalSourceMat = sourceMatrix ?: finalMaskMat

        return suspendCancellableCoroutine { cont ->
            synchronized(activeJobs) {
                activeJobs[requestKey]?.cancel(CancellationException("Superseded by newer $requestKey request"))
            }
            val job = queueScope.launch {
                try {
                    val bmp = serialMutex.withLock {
                        renderSyncOnRenderThread(
                            outW = outW,
                            outH = outH,
                            sourceBitmap = sourceBitmap,
                            blurredBitmap = blurredBitmap,
                            maskBitmap = maskBitmap,
                            bgColorBitmap = bgColorBitmap,
                            params = params,
                            sourceMatrix = finalSourceMat,
                            maskMatrix = finalMaskMat,
                            ditherEnabled = ditherEnabled
                        )
                    }
                    if (cont.isActive) cont.resume(bmp) else bmp.recycle()
                } catch (ce: CancellationException) {
                    if (cont.isActive) cont.cancel(ce)
                } catch (t: Throwable) {
                    if (cont.isActive) cont.resumeWithException(t)
                }
            }
            registerActiveJob(requestKey, job)
            cont.invokeOnCancellation {
                job.cancel()
            }
        }
    }

    internal fun registerActiveJob(requestKey: String, job: Job) {
        synchronized(activeJobs) {
            activeJobs[requestKey] = job
        }
        job.invokeOnCompletion {
            synchronized(activeJobs) {
                if (activeJobs[requestKey] === job) {
                    activeJobs.remove(requestKey)
                }
            }
        }
    }

    internal fun activeJobCountForTest(): Int = synchronized(activeJobs) { activeJobs.size }

    fun cancelKind(requestKey: String) {
        synchronized(activeJobs) {
            activeJobs.remove(requestKey)?.cancel()
        }
    }

    private var cachedShader: RuntimeShader? = null
    private var cachedRenderNode: RenderNode? = null
    private var cachedPaint: Paint? = null
    private var cachedPlaceholder: Bitmap? = null
    private var cachedPlaceholderShader: android.graphics.BitmapShader? = null

    private fun obtainShader(): RuntimeShader {
        cachedShader?.let { return it }
        val created = try {
            WallpaperRenderer.createRuntimeShader()
        } catch (t: Throwable) {
            Log.e("OffscreenRenderQueue", "RuntimeShader compilation failed: ${t.message}", t)
            throw IllegalStateException("Shader compile failed: ${t.message ?: t::class.java.simpleName}", t)
        }
        cachedShader = created
        return created
    }

    private fun obtainPlaceholder(): Pair<Bitmap, android.graphics.BitmapShader> {
        val bmp = cachedPlaceholder ?: WallpaperRenderer.createPlaceholderBitmap().also { cachedPlaceholder = it }
        val sh = cachedPlaceholderShader ?: WallpaperRenderer.createBitmapShader(bmp).also { cachedPlaceholderShader = it }
        return bmp to sh
    }

    private fun obtainRenderNode(): RenderNode =
        cachedRenderNode ?: RenderNode("VignetteWallOffscreen").also { cachedRenderNode = it }

    private fun obtainPaint(): Paint =
        cachedPaint ?: Paint().also { cachedPaint = it }

    private fun renderSyncOnRenderThread(
        outW: Int,
        outH: Int,
        sourceBitmap: Bitmap,
        blurredBitmap: Bitmap?,
        maskBitmap: Bitmap?,
        bgColorBitmap: Bitmap?,
        params: EditParams,
        sourceMatrix: Mat3,
        maskMatrix: Mat3,
        ditherEnabled: Boolean
    ): Bitmap {
        val safeW = outW.coerceAtLeast(1)
        val safeH = outH.coerceAtLeast(1)
        val imageReader = ImageReader.newInstance(
            safeW,
            safeH,
            PixelFormat.RGBA_8888,
            1,
            HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT
        )
        openImageReaders.incrementAndGet()
        val hardwareRenderer = HardwareRenderer()
        openHardwareRenderers.incrementAndGet()
        val renderNode = obtainRenderNode()
        val paint = obtainPaint()
        val (placeholder, placeholderShader) = obtainPlaceholder()

        var shader: RuntimeShader? = null
        var image: android.media.Image? = null
        var hwBuffer: HardwareBuffer? = null
        var hwBitmap: Bitmap? = null
        try {
            val activeShader = obtainShader()
            shader = activeShader
            val srcShader = WallpaperRenderer.createBitmapShader(sourceBitmap)
            val blurShader = blurredBitmap?.let { WallpaperRenderer.createBitmapShader(it) }
            val maskShader = maskBitmap?.let { WallpaperRenderer.createBitmapShader(it) }
            val bgShader = bgColorBitmap?.let { WallpaperRenderer.createBitmapShader(it) }

            WallpaperRenderer.bindTextures(
                shader = activeShader,
                sourceBitmap = sourceBitmap,
                sourceShader = srcShader,
                blurredBitmap = blurredBitmap,
                blurredShader = blurShader,
                maskBitmap = maskBitmap,
                maskShader = maskShader,
                placeholderShader = placeholderShader,
                bgColorBitmap = bgColorBitmap,
                bgColorShader = bgShader
            )
            WallpaperRenderer.updateUniforms(
                shader = activeShader,
                resolutionW = safeW.toFloat(),
                resolutionH = safeH.toFloat(),
                sourceMatrix = sourceMatrix,
                maskMatrix = maskMatrix,
                params = params,
                compareOriginal = false,
                showMaskOverlay = false,
                ditherEnabled = ditherEnabled
            )

            renderNode.setPosition(0, 0, safeW, safeH)
            val canvas = renderNode.beginRecording()
            try {
                paint.shader = activeShader
                canvas.drawRect(0f, 0f, safeW.toFloat(), safeH.toFloat(), paint)
            } finally {
                renderNode.endRecording()
            }

            hardwareRenderer.setSurface(imageReader.surface)
            hardwareRenderer.setContentRoot(renderNode)
            hardwareRenderer.createRenderRequest()
                .setWaitForPresent(true)
                .syncAndDraw()

            image = imageReader.acquireNextImage()
                ?: throw IllegalStateException("ImageReader returned null image")
            hwBuffer = image.hardwareBuffer
                ?: throw IllegalStateException("Image had null HardwareBuffer")
            hwBitmap = Bitmap.wrapHardwareBuffer(hwBuffer, ColorSpace.get(ColorSpace.Named.SRGB))
                ?: throw IllegalStateException("Bitmap.wrapHardwareBuffer failed")

            return hwBitmap.copy(Bitmap.Config.ARGB_8888, false)
                ?: throw IllegalStateException("Failed to copy hardware bitmap to ARGB_8888")
        } finally {
            runCatching { hwBitmap?.recycle() }
            runCatching { hwBuffer?.close() }
            runCatching { image?.close() }
            runCatching { paint.shader = null }
            runCatching {
                shader?.let {
                    WallpaperRenderer.bindTextures(
                        shader = it,
                        sourceBitmap = placeholder,
                        sourceShader = placeholderShader,
                        blurredBitmap = null,
                        blurredShader = null,
                        maskBitmap = null,
                        maskShader = null,
                        placeholderShader = placeholderShader,
                        bgColorBitmap = null,
                        bgColorShader = null
                    )
                }
            }
            runCatching { renderNode.discardDisplayList() }
            runCatching { hardwareRenderer.setContentRoot(null) }
            runCatching { hardwareRenderer.setSurface(null) }
            runCatching { hardwareRenderer.stop() }
            runCatching { hardwareRenderer.destroy() }
            openHardwareRenderers.decrementAndGet()
            runCatching { imageReader.discardFreeBuffers() }
            runCatching { imageReader.close() }
            openImageReaders.decrementAndGet()
        }
    }
}
