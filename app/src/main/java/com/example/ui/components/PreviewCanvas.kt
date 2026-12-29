package com.example.ui.components

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.util.Log
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.math.GeometryMath
import com.example.math.SizeInt
import com.example.math.SliderMath
import com.example.math.Vec2
import com.example.model.EditParams
import com.example.model.VignetteShape
import com.example.renderer.WallpaperRenderer
import com.example.ui.EditorTab
import com.example.ui.PreviewTextures
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

val MaskOverlayAlphaKey = SemanticsPropertyKey<Float>("MaskOverlayAlpha")
val MaskOverlayBackgroundKey = SemanticsPropertyKey<Boolean>("MaskOverlayBackground")

@Composable
fun PreviewCanvas(
    textures: PreviewTextures,
    params: EditParams,
    sourceWidth: Int,
    sourceHeight: Int,
    screenSize: SizeInt,
    activeTab: EditorTab,
    compareOriginal: Boolean,
    showMaskOverlay: Boolean,
    isAdjustingStraighten: Boolean,
    onCropGestureDelta: (zoomChange: Float, focalX: Float, focalY: Float, deltaFrameX: Float, deltaFrameY: Float) -> Unit = { _, _, _, _, _ -> },
    onCropDoubleTap: (focalX: Float, focalY: Float) -> Unit = { _, _ -> },
    onVignetteBlurGestureDelta: (panFrameX: Float, panFrameY: Float, sizeDelta: Int, useBlurSize: Boolean) -> Unit = { _, _, _, _ -> },
    onCommitGesture: (String?, Boolean) -> Unit = { _, _ -> },
    onCompareChange: (Boolean) -> Unit = {},
    hapticsEnabled: Boolean = true,
    modifier: Modifier = Modifier,
    createShader: () -> RuntimeShader = { WallpaperRenderer.createRuntimeShader() },
    ditherEnabled: Boolean = true,
    canvasPadding: PaddingValues = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
    frameCornerRadius: Dp = 4.dp,
    onFrameBoundsChanged: ((androidx.compose.ui.geometry.Rect) -> Unit)? = null,
    maskOverlayAlpha: Float = if (showMaskOverlay) 1f else 0f,
    maskOverlayBackground: Boolean = false,
    hasSubjectMask: Boolean = false,
    onMaskHoldChange: (Boolean) -> Unit = {},
    framePlacement: ((availWidthPx: Float, availHeightPx: Float, aspectRatio: Float) -> androidx.compose.ui.geometry.Rect)? = null,
    paramsState: State<EditParams>? = null
) {
    androidx.compose.runtime.SideEffect {
        if (com.example.diagnostics.SweepInstrumentationCounters.active) {
            com.example.diagnostics.SweepInstrumentationCounters.previewCanvasRecompositions.incrementAndGet()
        }
    }
    val latestParamsState by rememberUpdatedState(paramsState)
    val latestStaticParams by rememberUpdatedState(params)
    val latestTab by rememberUpdatedState(activeTab)
    val latestTextures by rememberUpdatedState(textures)
    val latestCompare by rememberUpdatedState(compareOriginal)
    val latestShowMask by rememberUpdatedState(showMaskOverlay)
    val latestMaskOverlayAlpha by rememberUpdatedState(maskOverlayAlpha)
    val latestMaskOverlayBackground by rememberUpdatedState(maskOverlayBackground)
    val latestHasSubjectMask by rememberUpdatedState(hasSubjectMask)
    val latestOnMaskHoldChange by rememberUpdatedState(onMaskHoldChange)
    val latestOnCropGestureDelta by rememberUpdatedState(onCropGestureDelta)
    val latestOnCropDoubleTap by rememberUpdatedState(onCropDoubleTap)
    val latestOnVignetteBlurGestureDelta by rememberUpdatedState(onVignetteBlurGestureDelta)
    val latestOnCommitGesture by rememberUpdatedState(onCommitGesture)
    val latestOnCompareChange by rememberUpdatedState(onCompareChange)
    val latestHaptics by rememberUpdatedState(hapticsEnabled)

    val haptic = LocalHapticFeedback.current
    val viewConfig = LocalViewConfiguration.current
    val scope = rememberCoroutineScope()

    DisposableEffect(Unit) {
        onDispose {
            latestOnCompareChange(false)
            latestOnMaskHoldChange(false)
        }
    }

    val outSize = remember(screenSize, sourceWidth, sourceHeight, params.geometry.aspectMode, params.geometry.rotation90, params.geometry.isLandscape) {
        val g = params.geometry
        GeometryMath.outputSizeForAspect(
            g.aspectMode,
            screenSize.width,
            screenSize.height,
            sourceWidth,
            sourceHeight,
            g.rotation90,
            g.isLandscape
        )
    }
    val aspectRatio = outSize.width.toFloat() / outSize.height.toFloat().coerceAtLeast(1f)

    // Create preview RuntimeShader and Paint ONCE, catching any AGSL compile failure gracefully
    val shaderResult = remember(createShader) {
        try {
            createShader() to null
        } catch (t: Throwable) {
            val msg = t.message?.takeIf { it.isNotBlank() } ?: t::class.java.simpleName
            Log.e("PreviewCanvas", "AGSL RuntimeShader compilation failed: $msg", t)
            null to msg
        }
    }
    val previewShader = shaderResult.first
    val shaderError = shaderResult.second
    val previewPaint = remember(previewShader) { previewShader?.let { Paint().apply { shader = it } } }
    val placeholderBmp = remember { WallpaperRenderer.createPlaceholderBitmap() }
    val placeholderShader = remember(placeholderBmp) { WallpaperRenderer.createBitmapShader(placeholderBmp) }

    // Swap BitmapShader references only when Bitmap instances change
    val srcShader = remember(textures.sourceBitmap) { WallpaperRenderer.createBitmapShader(textures.sourceBitmap) }
    val blurShader = remember(textures.blurredBitmap) { textures.blurredBitmap?.let { WallpaperRenderer.createBitmapShader(it) } }
    val maskShader = remember(textures.maskBitmap) { textures.maskBitmap?.let { WallpaperRenderer.createBitmapShader(it) } }
    val bgColorShader = remember(textures.bgColorBitmap) { textures.bgColorBitmap?.let { WallpaperRenderer.createBitmapShader(it) } }
    val textureBindCache = remember { PreviewTextureBindCache() }
    val matrixCache = remember { PreviewMatrixCache() }

    LaunchedEffect(previewShader, textures, srcShader, blurShader, maskShader, bgColorShader) {
        val shader = previewShader ?: return@LaunchedEffect
        textureBindCache.bindIfChanged(
            shader = shader,
            sourceBitmap = textures.sourceBitmap,
            sourceShader = srcShader,
            blurredBitmap = textures.blurredBitmap,
            blurredShader = blurShader,
            maskBitmap = textures.maskBitmap,
            maskShader = maskShader,
            placeholderShader = placeholderShader,
            bgColorBitmap = textures.bgColorBitmap,
            bgColorShader = bgColorShader
        )
    }

    var canvasSize by remember { mutableStateOf(IntSize(1, 1)) }
    var isTouchingCrop by remember { mutableStateOf(false) }
    val outlineAlpha = remember { Animatable(0f) }
    var outlineFadeJob by remember { mutableStateOf<Job?>(null) }

    fun showOutlines() {
        outlineFadeJob?.cancel()
        scope.launch { outlineAlpha.snapTo(1f) }
    }

    fun fadeOutlinesDelayed() {
        outlineFadeJob?.cancel()
        outlineFadeJob = scope.launch {
            delay(600L)
            outlineAlpha.animateTo(0f, tween(250))
        }
    }

    var containerCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var frameCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF121212))
            .onGloballyPositioned { containerCoords = it }
            .testTag("preview_background_compare")
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val cCoords = containerCoords
                    val fCoords = frameCoords
                    val insideFrame = if (cCoords != null && fCoords != null && cCoords.isAttached && fCoords.isAttached) {
                        cCoords.localBoundingBoxOf(fCoords, clipBounds = false).contains(down.position)
                    } else {
                        false
                    }
                    if (insideFrame) {
                        return@awaitEachGesture
                    }

                    val touchSlop = viewConfig.touchSlop
                    var cancelled = false
                    val waitResult = withTimeoutOrNull(250L) {
                        while (true) {
                            val event = awaitPointerEvent()
                            val tracked = event.changes.firstOrNull { it.id == down.id }
                                ?: event.changes.firstOrNull()
                            if (tracked == null || !tracked.pressed) {
                                cancelled = true
                                break
                            }
                            if ((tracked.position - down.position).getDistance() > touchSlop) {
                                cancelled = true
                                break
                            }
                        }
                    }
                    if (cancelled || waitResult != null) {
                        return@awaitEachGesture
                    }

                    if (latestHaptics) {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    }
                    latestOnCompareChange(true)
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            event.changes.forEach { it.consume() }
                            if (event.changes.none { it.pressed }) break
                        }
                    } finally {
                        latestOnCompareChange(false)
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        val localDensity = androidx.compose.ui.platform.LocalDensity.current
        val effectivePadding = if (framePlacement == null) canvasPadding else PaddingValues(0.dp)
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(effectivePadding),
            contentAlignment = if (framePlacement == null) Alignment.Center else Alignment.TopStart
        ) {
            val placementRect = framePlacement?.invoke(
                constraints.maxWidth.toFloat(),
                constraints.maxHeight.toFloat(),
                aspectRatio
            )
            val availAspect = if (maxHeight.value > 0f) maxWidth.value / maxHeight.value else 0.5f
            val frameModifier = if (placementRect != null) {
                val widthDp = with(localDensity) { placementRect.width.coerceAtLeast(1f).toDp() }
                val heightDp = with(localDensity) { placementRect.height.coerceAtLeast(1f).toDp() }
                Modifier
                    .offset {
                        IntOffset(placementRect.left.roundToInt(), placementRect.top.roundToInt())
                    }
                    .width(widthDp)
                    .height(heightDp)
            } else if (aspectRatio > availAspect) {
                Modifier.fillMaxWidth().aspectRatio(aspectRatio)
            } else {
                Modifier.fillMaxHeight().aspectRatio(aspectRatio)
            }

            Box(
                modifier = frameModifier
                    .then(
                        if (frameCornerRadius > 0.dp) Modifier.clip(RoundedCornerShape(frameCornerRadius))
                        else Modifier
                    )
                    .onGloballyPositioned {
                        frameCoords = it
                        onFrameBoundsChanged?.invoke(it.boundsInWindow())
                    }
                    .semantics {
                        set(MaskOverlayAlphaKey, maskOverlayAlpha)
                        set(MaskOverlayBackgroundKey, maskOverlayBackground)
                    }
                    .testTag("editor_preview_frame")
                    .onSizeChanged { canvasSize = it }
                    .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        val tab = latestTab
                        if (tab == EditorTab.CROP) {
                            isTouchingCrop = true
                            var moved = false
                            while (true) {
                                val event = awaitPointerEvent()
                                val zoomChange = event.calculateZoom()
                                val panChange = event.calculatePan()
                                val centroid = event.calculateCentroid(useCurrent = true)
                                val anyDown = event.changes.any { it.pressed }

                                if (abs(zoomChange - 1f) > 1e-4f || panChange != Offset.Zero) {
                                    moved = true
                                    val w = canvasSize.width.toFloat().coerceAtLeast(1f)
                                    val h = canvasSize.height.toFloat().coerceAtLeast(1f)
                                    val focalX = (centroid.x / w).coerceIn(0f, 1f)
                                    val focalY = (centroid.y / h).coerceIn(0f, 1f)
                                    latestOnCropGestureDelta(
                                        zoomChange,
                                        focalX,
                                        focalY,
                                        panChange.x / w,
                                        panChange.y / h
                                    )
                                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                                }
                                if (!anyDown) break
                            }
                            isTouchingCrop = false
                            if (moved) {
                                latestOnCommitGesture("crop_gesture", true)
                            }
                        } else if (tab == EditorTab.VIGNETTE || tab == EditorTab.BLUR) {
                            showOutlines()
                            var changed = false
                            var pinchAccum = 0f
                            while (true) {
                                val event = awaitPointerEvent()
                                val zoomChange = event.calculateZoom()
                                val panChange = event.calculatePan()
                                val anyDown = event.changes.any { it.pressed }
                                val w = canvasSize.width.toFloat().coerceAtLeast(1f)
                                val h = canvasSize.height.toFloat().coerceAtLeast(1f)

                                var panX = 0f
                                var panY = 0f
                                var sizeStep = 0
                                if (panChange != Offset.Zero) {
                                    changed = true
                                    panX = panChange.x / w
                                    panY = panChange.y / h
                                }
                                if (abs(zoomChange - 1f) > 1e-4f) {
                                    changed = true
                                    pinchAccum += (zoomChange - 1f) * 45f
                                    sizeStep = pinchAccum.toInt()
                                    pinchAccum -= sizeStep
                                }
                                if (panX != 0f || panY != 0f || sizeStep != 0) {
                                    latestOnVignetteBlurGestureDelta(
                                        panX,
                                        panY,
                                        sizeStep,
                                        tab == EditorTab.BLUR
                                    )
                                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                                }
                                if (!anyDown) break
                            }
                            fadeOutlinesDelayed()
                            if (changed) {
                                latestOnCommitGesture("vignette_preview_drag", false)
                            }
                        } else if (tab == EditorTab.ADJUST) {
                            if (latestHasSubjectMask) {
                                latestOnMaskHoldChange(true)
                            }
                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    if (event.changes.none { it.pressed }) break
                                }
                            } finally {
                                latestOnMaskHoldChange(false)
                            }
                        }
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onDoubleTap = { tapOffset ->
                            if (latestTab == EditorTab.CROP) {
                                val w = canvasSize.width.toFloat().coerceAtLeast(1f)
                                val h = canvasSize.height.toFloat().coerceAtLeast(1f)
                                latestOnCropDoubleTap(
                                    (tapOffset.x / w).coerceIn(0f, 1f),
                                    (tapOffset.y / h).coerceIn(0f, 1f)
                                )
                            }
                        }
                    )
                }
        ) {
            if (shaderError != null || previewShader == null || previewPaint == null) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0xFF1F1517))
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp)
                        .testTag("shader_compile_error"),
                    verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        imageVector = Icons.Default.ErrorOutline,
                        contentDescription = stringResource(R.string.shader_compile_error),
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(32.dp)
                    )
                    Text(
                        text = stringResource(R.string.shader_compile_error),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                    Text(
                        text = shaderError ?: "Unknown RuntimeShader error",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            } else {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val p = latestParamsState?.value ?: latestStaticParams
                    val tex = latestTextures
                    val (sourceMatArr, maskMatArr) = matrixCache.resolve(
                        sourceW = tex.sourceBitmap.width,
                        sourceH = tex.sourceBitmap.height,
                        outW = outSize.width,
                        outH = outSize.height,
                        params = p
                    )
                    textureBindCache.bindIfChanged(
                        shader = previewShader,
                        sourceBitmap = tex.sourceBitmap,
                        sourceShader = srcShader,
                        blurredBitmap = tex.blurredBitmap,
                        blurredShader = blurShader,
                        maskBitmap = tex.maskBitmap,
                        maskShader = maskShader,
                        placeholderShader = placeholderShader,
                        bgColorBitmap = tex.bgColorBitmap,
                        bgColorShader = bgColorShader
                    )
                    WallpaperRenderer.updateUniforms(
                        shader = previewShader,
                        resolutionW = size.width,
                        resolutionH = size.height,
                        sourceMatrixArray = sourceMatArr,
                        maskMatrixArray = maskMatArr,
                        params = p,
                        compareOriginal = latestCompare,
                        showMaskOverlay = latestShowMask,
                        ditherEnabled = ditherEnabled,
                        maskOverlayAlpha = latestMaskOverlayAlpha,
                        maskOverlayBackground = latestMaskOverlayBackground
                    )
                    drawIntoCanvas { canvas ->
                        canvas.nativeCanvas.drawRect(0f, 0f, size.width, size.height, previewPaint)
                    }

                    // Rule-of-thirds / fine straighten grid while touching
                    if (latestTab == EditorTab.CROP && (isTouchingCrop || isAdjustingStraighten)) {
                        drawCropGrid(fine = isAdjustingStraighten)
                    }

                    // Dashed vignette/blur outlines + center handle while touching
                    val a = outlineAlpha.value
                    if ((latestTab == EditorTab.VIGNETTE || latestTab == EditorTab.BLUR) && a > 0.01f) {
                        val useBlurBounds = latestTab == EditorTab.BLUR && !p.look.blur.linked
                        val sizeVal = if (useBlurBounds) p.look.blur.size else p.look.vignette.size
                        val featherVal = if (useBlurBounds) p.look.blur.feather else p.look.vignette.feather
                        drawVignetteOutlines(
                            centerX = p.look.vignette.centerX,
                            centerY = p.look.vignette.centerY,
                            shape = p.look.vignette.shape,
                            sizeVal = sizeVal,
                            featherVal = featherVal,
                            roundness = p.look.vignette.roundness,
                            stretch = p.look.vignette.stretch,
                            alpha = a
                        )
                    }
                }
            }
        }
        }

        if (compareOriginal) {
            Surface(
                color = Color.Black.copy(alpha = 0.72f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 8.dp)
                    .testTag("preview_original_badge")
            ) {
                Text(
                    text = stringResource(R.string.original_badge),
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                )
            }
        }
    }
}

private fun DrawScope.drawCropGrid(fine: Boolean) {
    val lines = if (fine) 8 else 3
    val gridColor = Color.White.copy(alpha = if (fine) 0.35f else 0.45f)
    val stroke = if (fine) 1.dp.toPx() else 1.2.dp.toPx()
    for (i in 1 until lines) {
        val x = size.width * (i.toFloat() / lines)
        val y = size.height * (i.toFloat() / lines)
        drawLine(gridColor, Offset(x, 0f), Offset(x, size.height), strokeWidth = stroke)
        drawLine(gridColor, Offset(0f, y), Offset(size.width, y), strokeWidth = stroke)
    }
}

private fun DrawScope.drawVignetteOutlines(
    centerX: Float,
    centerY: Float,
    shape: VignetteShape,
    sizeVal: Int,
    featherVal: Int,
    roundness: Int,
    stretch: Int,
    alpha: Float
) {
    val w = size.width
    val h = size.height
    var rx: Float
    var ry: Float
    if (shape == VignetteShape.OVAL) {
        rx = w * 0.5f
        ry = h * 0.5f
    } else {
        val rc = sqrt(w * h) * 0.5f
        rx = rc
        ry = rc
    }
    val stretchFactor = SliderMath.vignetteStretchFactor(stretch)
    rx *= stretchFactor
    ry /= stretchFactor

    val cx = centerX * w
    val cy = centerY * h
    val m = SliderMath.vignetteMidpoint(sizeVal)
    val f = SliderMath.vignetteFeather(featherVal)
    val rInner = max(0.02f, m - f * 0.5f)
    val rOuter = max(rInner + 0.02f, m + f * 0.5f)
    val n = SliderMath.vignetteRoundnessExponent(roundness)
    val exp = 2f / n

    fun buildSuperellipsePath(scaleR: Float): Path {
        val path = Path()
        val steps = 96
        for (i in 0..steps) {
            val theta = (i.toFloat() / steps) * (2f * PI.toFloat())
            val ct = cos(theta)
            val st = sin(theta)
            val x = cx + scaleR * rx * kotlin.math.sign(ct) * abs(ct).pow(exp)
            val y = cy + scaleR * ry * kotlin.math.sign(st) * abs(st).pow(exp)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        return path
    }

    val dash = PathEffect.dashPathEffect(floatArrayOf(12f, 10f), 0f)
    drawPath(
        path = buildSuperellipsePath(rInner),
        color = Color.White.copy(alpha = 0.85f * alpha),
        style = Stroke(width = 1.6.dp.toPx(), pathEffect = dash)
    )
    drawPath(
        path = buildSuperellipsePath(rOuter),
        color = Color(0xFFF2C879).copy(alpha = 0.85f * alpha),
        style = Stroke(width = 1.6.dp.toPx(), pathEffect = dash)
    )
    drawCircle(
        color = Color.White.copy(alpha = alpha),
        radius = 7.dp.toPx(),
        center = Offset(cx, cy),
        style = Stroke(width = 2.dp.toPx())
    )
    drawCircle(
        color = Color(0xFFF2C879).copy(alpha = alpha),
        radius = 3.dp.toPx(),
        center = Offset(cx, cy)
    )
}

internal class PreviewTextureBindCache {
    private var lastShader: RuntimeShader? = null
    private var lastSourceBitmap: Bitmap? = null
    private var lastSourceShader: BitmapShader? = null
    private var lastBlurredBitmap: Bitmap? = null
    private var lastBlurredShader: BitmapShader? = null
    private var lastMaskBitmap: Bitmap? = null
    private var lastMaskShader: BitmapShader? = null
    private var lastBgColorBitmap: Bitmap? = null
    private var lastBgColorShader: BitmapShader? = null

    fun bindIfChanged(
        shader: RuntimeShader,
        sourceBitmap: Bitmap,
        sourceShader: BitmapShader,
        blurredBitmap: Bitmap?,
        blurredShader: BitmapShader?,
        maskBitmap: Bitmap?,
        maskShader: BitmapShader?,
        placeholderShader: BitmapShader,
        bgColorBitmap: Bitmap?,
        bgColorShader: BitmapShader?
    ): Boolean {
        if (lastShader === shader &&
            lastSourceBitmap === sourceBitmap &&
            lastSourceShader === sourceShader &&
            lastBlurredBitmap === blurredBitmap &&
            lastBlurredShader === blurredShader &&
            lastMaskBitmap === maskBitmap &&
            lastMaskShader === maskShader &&
            lastBgColorBitmap === bgColorBitmap &&
            lastBgColorShader === bgColorShader
        ) {
            return false
        }
        WallpaperRenderer.bindTextures(
            shader = shader,
            sourceBitmap = sourceBitmap,
            sourceShader = sourceShader,
            blurredBitmap = blurredBitmap,
            blurredShader = blurredShader,
            maskBitmap = maskBitmap,
            maskShader = maskShader,
            placeholderShader = placeholderShader,
            bgColorBitmap = bgColorBitmap,
            bgColorShader = bgColorShader
        )
        lastShader = shader
        lastSourceBitmap = sourceBitmap
        lastSourceShader = sourceShader
        lastBlurredBitmap = blurredBitmap
        lastBlurredShader = blurredShader
        lastMaskBitmap = maskBitmap
        lastMaskShader = maskShader
        lastBgColorBitmap = bgColorBitmap
        lastBgColorShader = bgColorShader
        return true
    }
}

internal class PreviewMatrixCache {
    private var cachedSourceW: Int = -1
    private var cachedSourceH: Int = -1
    private var cachedOutW: Int = -1
    private var cachedOutH: Int = -1
    private var cachedGeometry: com.example.model.Geometry? = null
    private var cachedPair: Pair<FloatArray, FloatArray>? = null

    fun resolve(
        sourceW: Int,
        sourceH: Int,
        outW: Int,
        outH: Int,
        params: EditParams
    ): Pair<FloatArray, FloatArray> {
        val existing = cachedPair
        val geom = params.geometry
        if (existing != null &&
            cachedSourceW == sourceW &&
            cachedSourceH == sourceH &&
            cachedOutW == outW &&
            cachedOutH == outH &&
            cachedGeometry == geom
        ) {
            return existing
        }
        val (srcMat, maskMat) = WallpaperRenderer.previewMatrices(sourceW, sourceH, outW, outH, params)
        val pair = srcMat.toColumnMajorArray() to maskMat.toColumnMajorArray()
        cachedSourceW = sourceW
        cachedSourceH = sourceH
        cachedOutW = outW
        cachedOutH = outH
        cachedGeometry = geom
        cachedPair = pair
        return pair
    }
}
