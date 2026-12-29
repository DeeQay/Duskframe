package com.example.ui.screens

import android.animation.ValueAnimator
import android.app.WallpaperManager
import android.content.ClipData
import android.content.Intent
import android.graphics.Bitmap
import android.provider.Settings
import androidx.activity.BackEventCompat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.rememberSplineBasedDecay
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.anchoredDraggable
import androidx.compose.foundation.gestures.animateTo
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BlurOn
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Vignette
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.R
import com.example.math.FormatUtils
import com.example.math.GeometryMath
import com.example.model.AdjustTarget
import com.example.model.Look
import com.example.ui.EditorScreenState
import com.example.ui.EditorTab
import com.example.ui.EditorViewModel
import com.example.ui.ExportUiState
import com.example.ui.SubjectFocusTarget
import com.example.ui.components.EditorTabActions
import com.example.ui.components.EditorTabBody
import com.example.ui.components.PresetNameDialog
import com.example.ui.components.PreviewCanvas
import com.example.ui.theme.VignetteWallTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

enum class ControlPanelAnchor {
    EXPANDED,
    DEFAULT,
    COLLAPSED
}

val ApplyAlphaKey = SemanticsPropertyKey<Float>("ApplyAlpha")
val HasContrastBackdropKey = SemanticsPropertyKey<Boolean>("HasContrastBackdrop")
val FullscreenScaleKey = SemanticsPropertyKey<Float>("FullscreenScale")
val FullscreenOffsetKey = SemanticsPropertyKey<Offset>("FullscreenOffset")

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun EditorScreen(
    onBack: () -> Unit,
    viewModel: EditorViewModel = viewModel()
) {
    androidx.compose.runtime.SideEffect {
        if (com.example.diagnostics.SweepInstrumentationCounters.active) {
            com.example.diagnostics.SweepInstrumentationCounters.editorScreenRecompositions.incrementAndGet()
        }
    }
    val stateState = viewModel.screenState.collectAsStateWithLifecycle()
    val state = stateState.value
    val textures by viewModel.textures.collectAsStateWithLifecycle()
    val exportState by viewModel.exportState.collectAsStateWithLifecycle()
    val snackbarMessage by viewModel.snackbarMessage.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    var showApplySheet by remember { mutableStateOf(false) }
    var showOverflow by remember { mutableStateOf(false) }
    var showSavePresetDialog by remember { mutableStateOf(false) }
    var sharePresetTarget by remember { mutableStateOf<Triple<String, Look, Boolean>?>(null) }
    var defaultLookConfirmTarget by remember { mutableStateOf<Pair<String, Look>?>(null) }
    var showInfoDialog by remember { mutableStateOf(false) }
    var compareHeld by remember { mutableStateOf(false) }
    var showMaskHeld by remember { mutableStateOf(false) }
    val maskFlashAlpha = remember { Animatable(0f) }
    var maskFlashBackground by remember { mutableStateOf(false) }
    var prevAdjustTargetForFlash by remember { mutableStateOf<AdjustTarget?>(null) }
    var isAdjustingStraighten by remember { mutableStateOf(false) }
    var subjectFocusRequest by remember { mutableStateOf<Pair<SubjectFocusTarget, Int>?>(null) }

    val importPresetLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importPresetFromUri(uri)
        }
    }

    val readyForFlash = state as? EditorScreenState.Ready
    val flashTarget = readyForFlash?.activeAdjustTarget
    val flashTab = readyForFlash?.activeTab
    val flashHasMask = readyForFlash?.hasSubjectMask == true
    LaunchedEffect(flashTarget, flashTab, flashHasMask) {
        val target = flashTarget ?: return@LaunchedEffect
        val prevTarget = prevAdjustTargetForFlash
        prevAdjustTargetForFlash = target
        if (flashTab != EditorTab.ADJUST || !flashHasMask) {
            maskFlashAlpha.snapTo(0f)
            return@LaunchedEffect
        }
        if (prevTarget == null || prevTarget == target || target == AdjustTarget.IMAGE) {
            maskFlashAlpha.snapTo(0f)
            return@LaunchedEffect
        }
        val animScale = runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }.getOrDefault(1f)
        if (animScale <= 0f || !ValueAnimator.areAnimatorsEnabled()) {
            maskFlashAlpha.snapTo(0f)
            return@LaunchedEffect
        }
        maskFlashBackground = (target == AdjustTarget.BACKGROUND)
        maskFlashAlpha.snapTo(0f)
        maskFlashAlpha.animateTo(1f, tween(durationMillis = 150, easing = LinearEasing))
        delay(300L)
        maskFlashAlpha.animateTo(0f, tween(durationMillis = 150, easing = LinearEasing))
    }

    // Smart crop smooth animation <= 250ms
    val animOverrideGeometryState = remember { mutableStateOf<com.example.model.Geometry?>(null) }
    var animOverrideGeometry by animOverrideGeometryState
    LaunchedEffect(Unit) {
        viewModel.smartCropAnimateEvent.collect { (fromGeom, toGeom) ->
            val animX = Animatable(fromGeom.panX)
            val animY = Animatable(fromGeom.panY)
            animOverrideGeometry = fromGeom
            val jobX = launch { animX.animateTo(toGeom.panX, tween(220)) }
            val jobY = launch { animY.animateTo(toGeom.panY, tween(220)) }
            while (jobX.isActive || jobY.isActive) {
                animOverrideGeometry = toGeom.copy(panX = animX.value, panY = animY.value)
                kotlinx.coroutines.delay(16L)
            }
            animOverrideGeometry = null
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.refreshPresets()
    }

    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        viewModel.saveNow()
    }

    BackHandler(enabled = (state as? EditorScreenState.Ready)?.fullscreenBitmap != null) {
        viewModel.closeFullscreenPreview()
    }

    LaunchedEffect(snackbarMessage) {
        val msg = snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.consumeSnackbar()
    }

    val openActionLabel = stringResource(R.string.open)
    LaunchedEffect(exportState) {
        when (val es = exportState) {
            is ExportUiState.Success -> {
                showApplySheet = false
                val res = snackbarHostState.showSnackbar(
                    message = es.message,
                    actionLabel = if (es.savedUri != null) openActionLabel else null,
                    duration = SnackbarDuration.Short
                )
                if (res == SnackbarResult.ActionPerformed && es.savedUri != null) {
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(es.savedUri, "image/*")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    runCatching { context.startActivity(intent) }
                }
                viewModel.consumeExportState()
            }
            is ExportUiState.Failure -> {
                showApplySheet = false
                snackbarHostState.showSnackbar(es.message)
                viewModel.consumeExportState()
            }
            else -> Unit
        }
    }

    val isControlsVisible = state is EditorScreenState.Ready &&
        (state as? EditorScreenState.Ready)?.fullscreenBitmap == null
    var snackbarBottomOffsetDp by remember { mutableStateOf(320.dp) }

    VignetteWallTheme(forceDark = true) {
        Scaffold(
            containerColor = Color(0xFF121212),
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            snackbarHost = {
                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier.padding(
                        bottom = if (isControlsVisible) snackbarBottomOffsetDp else 16.dp
                    )
                )
            }
        ) { innerPadding ->
            when (val ready = state) {
                is EditorScreenState.Loading -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                            .background(Color(0xFF121212)),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator()
                    }
                }

                is EditorScreenState.Error -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                            .background(Color(0xFF121212))
                            .padding(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            Text(
                                text = ready.message,
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                            Button(onClick = onBack) {
                                Text(stringResource(R.string.back))
                            }
                        }
                    }
                }

                is EditorScreenState.Ready -> {
                    val fsBitmap = ready.fullscreenBitmap
                    if (fsBitmap != null) {
                        FullscreenPreviewOverlay(
                            bitmap = fsBitmap,
                            originalBitmap = ready.fullscreenOriginalBitmap,
                            hapticsEnabled = ready.hapticsEnabled,
                            onClose = { viewModel.closeFullscreenPreview() }
                        )
                        return@Scaffold
                    }

                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0xFF121212))
                    ) {
                        val density = LocalDensity.current
                        val haptic = LocalHapticFeedback.current
                        val coroutineScope = rememberCoroutineScope()

                        val screenWidthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
                        val screenHeightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)
                        val safeTopPx = WindowInsets.safeDrawing.getTop(density).toFloat()
                        val safeBottomPx = WindowInsets.safeDrawing.getBottom(density).toFloat()
                        val safeBottomDp = with(density) { safeBottomPx.toDp() }
                        val topBarHeightPx = with(density) { 56.dp.toPx() }
                        val dragHandleHeightDp = 48.dp
                        val tabRowHeightDp = 52.dp
                        val dividerHeightDp = 1.dp
                        val collapsedHeaderHeightPx = with(density) {
                            (dragHandleHeightDp + tabRowHeightDp + dividerHeightDp).toPx()
                        }

                        val expandedTopY = screenHeightPx * 0.45f
                        val minAnchorGapPx = with(density) { 32.dp.toPx() }
                        val collapsedTopY = (screenHeightPx - collapsedHeaderHeightPx - safeBottomPx)
                            .roundToInt()
                            .toFloat()
                            .coerceAtLeast(expandedTopY + minAnchorGapPx)
                        val desiredDefaultBodyPx = with(density) { 256.dp.toPx() }
                        val defaultTopY = (collapsedTopY - desiredDefaultBodyPx)
                            .roundToInt()
                            .toFloat()
                            .coerceAtLeast(expandedTopY + minAnchorGapPx)
                            .coerceAtMost(
                                (collapsedTopY - minAnchorGapPx)
                                    .coerceAtLeast(expandedTopY + minAnchorGapPx * 0.5f)
                            )

                        val decaySpec = rememberSplineBasedDecay<Float>()
                        val snapSpec = remember {
                            spring<Float>(
                                dampingRatio = androidx.compose.animation.core.Spring.DampingRatioNoBouncy,
                                stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow
                            )
                        }
                        val sheetState = remember(ready.projectId) {
                            AnchoredDraggableState(
                                initialValue = ControlPanelAnchor.DEFAULT,
                                positionalThreshold = { distance: Float -> distance * 0.5f },
                                velocityThreshold = { with(density) { 125.dp.toPx() } },
                                snapAnimationSpec = snapSpec,
                                decayAnimationSpec = decaySpec
                            )
                        }
                        val anchors = remember(expandedTopY, defaultTopY, collapsedTopY) {
                            DraggableAnchors {
                                ControlPanelAnchor.EXPANDED at expandedTopY
                                ControlPanelAnchor.DEFAULT at defaultTopY
                                ControlPanelAnchor.COLLAPSED at collapsedTopY
                            }
                        }
                        LaunchedEffect(sheetState, anchors) {
                            sheetState.updateAnchors(anchors, sheetState.targetValue)
                        }

                        var lastSettledAnchor by remember(ready.projectId) {
                            mutableStateOf(ControlPanelAnchor.DEFAULT)
                        }
                        LaunchedEffect(sheetState) {
                            snapshotFlow { sheetState.settledValue }.collect { settled ->
                                if (settled != lastSettledAnchor) {
                                    lastSettledAnchor = settled
                                    if (ready.hapticsEnabled) {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    }
                                }
                            }
                        }

                        var predictiveBackProgress by remember(ready.projectId) {
                            mutableStateOf<Float?>(null)
                        }
                        val hasModalOpen = showApplySheet || showOverflow || showSavePresetDialog ||
                            sharePresetTarget != null || defaultLookConfirmTarget != null || showInfoDialog
                        val canPredictiveCollapse = !hasModalOpen &&
                            (sheetState.currentValue == ControlPanelAnchor.EXPANDED ||
                                sheetState.targetValue == ControlPanelAnchor.EXPANDED)

                        PredictiveBackHandler(enabled = canPredictiveCollapse) { progress: Flow<BackEventCompat> ->
                            var lastProgress = 0f
                            try {
                                progress.collect { backEvent ->
                                    lastProgress = backEvent.progress.coerceIn(0f, 1f)
                                    predictiveBackProgress = lastProgress
                                }
                                val handoffOffset = expandedTopY + (defaultTopY - expandedTopY) * lastProgress
                                if (sheetState.anchors.size > 0) {
                                    val delta = handoffOffset - sheetState.requireOffset()
                                    if (abs(delta) > 0.5f) {
                                        sheetState.dispatchRawDelta(delta)
                                    }
                                }
                                predictiveBackProgress = null
                                sheetState.animateTo(ControlPanelAnchor.DEFAULT)
                            } catch (e: CancellationException) {
                                val fromProgress = lastProgress
                                predictiveBackProgress = null
                                coroutineScope.launch {
                                    if (fromProgress > 0f && sheetState.anchors.size > 0) {
                                        val handoffOffset = expandedTopY + (defaultTopY - expandedTopY) * fromProgress
                                        val delta = handoffOffset - sheetState.requireOffset()
                                        if (abs(delta) > 0.5f) {
                                            sheetState.dispatchRawDelta(delta)
                                        }
                                    }
                                    sheetState.animateTo(ControlPanelAnchor.EXPANDED)
                                }
                                throw e
                            }
                        }

                        val rawSheetTopY = if (sheetState.anchors.size > 0) {
                            sheetState.requireOffset()
                        } else {
                            defaultTopY
                        }
                        val currentTopY = (predictiveBackProgress?.let { p ->
                            expandedTopY + (defaultTopY - expandedTopY) * p
                        } ?: rawSheetTopY).coerceIn(expandedTopY, collapsedTopY)

                        val dragRange = (defaultTopY - expandedTopY).coerceAtLeast(1f)
                        val expandFraction = ((defaultTopY - currentTopY) / dragRange).coerceIn(0f, 1f)
                        val applyAlpha = (1f - expandFraction).coerceIn(0f, 1f)
                        val applyInteractive = applyAlpha >= 0.5f

                        LaunchedEffect(screenHeightPx, currentTopY) {
                            val panelVisiblePx = (screenHeightPx - currentTopY).coerceAtLeast(0f)
                            val targetDp = with(density) {
                                (panelVisiblePx + 8.dp.toPx()).coerceAtMost(screenHeightPx * 0.55f).toDp()
                            }
                            if (snackbarBottomOffsetDp != targetDp) {
                                snackbarBottomOffsetDp = targetDp
                            }
                        }

                        var frameBoundsInWindow by remember { mutableStateOf<Rect?>(null) }

                        // Preview area spans [safeTopPx .. currentTopY]
                        val previewAvailHeightPx = (currentTopY - safeTopPx).coerceAtLeast(1f)
                        val previewAvailHeightDp = with(density) { previewAvailHeightPx.toDp() }
                        val hPadPx = with(density) { 12.dp.toPx() }
                        val vPadPx = with(density) { 4.dp.toPx() }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .offset { IntOffset(0, safeTopPx.roundToInt()) }
                                .height(previewAvailHeightDp)
                        ) {
                            val tex = textures
                            if (tex != null) {
                                val displayParamsState = remember(stateState, animOverrideGeometryState) {
                                    androidx.compose.runtime.derivedStateOf {
                                        val r = stateState.value as? EditorScreenState.Ready
                                        val p = r?.params ?: com.example.model.EditParams()
                                        animOverrideGeometryState.value?.let { p.withGeometry(it) } ?: p
                                    }
                                }
                                val latestExpandFraction by androidx.compose.runtime.rememberUpdatedState(expandFraction)
                                val onCropGestureDelta = remember(viewModel) {
                                    { zc: Float, fx: Float, fy: Float, dx: Float, dy: Float ->
                                        viewModel.applyCropGestureDeltaLive(zc, fx, fy, dx, dy)
                                    }
                                }
                                val onCropDoubleTap = remember(viewModel) {
                                    { fx: Float, fy: Float -> viewModel.toggleCropDoubleTapZoom(fx, fy) }
                                }
                                val onVignetteBlurGestureDelta = remember(viewModel) {
                                    { px: Float, py: Float, sizeDelta: Int, useBlur: Boolean ->
                                        viewModel.applyVignetteBlurGestureDeltaLive(px, py, sizeDelta, useBlur)
                                    }
                                }
                                val onCommitPreviewGesture = remember(viewModel) {
                                    { key: String?, touchedGeom: Boolean -> viewModel.commitGesture(key, touchedGeom) }
                                }
                                val onCompareChangeCb = remember { { v: Boolean -> compareHeld = v } }
                                val onMaskHoldChangeCb = remember { { v: Boolean -> showMaskHeld = v } }
                                val onFrameBoundsChangedCb = remember {
                                    { rect: Rect ->
                                        if (frameBoundsInWindow != rect) {
                                            frameBoundsInWindow = rect
                                        }
                                    }
                                }
                                val framePlacementCb = remember(hPadPx, vPadPx, topBarHeightPx) {
                                    { availW: Float, availH: Float, aspect: Float ->
                                        val curExpand = latestExpandFraction
                                        val cWMax = (availW - hPadPx * 2f).coerceAtLeast(1f)
                                        val cHMax = (availH - topBarHeightPx - vPadPx * 2f).coerceAtLeast(1f)
                                        val centeredW: Float
                                        val centeredH: Float
                                        if (aspect > cWMax / cHMax) {
                                            centeredW = cWMax
                                            centeredH = cWMax / aspect
                                        } else {
                                            centeredH = cHMax
                                            centeredW = cHMax * aspect
                                        }
                                        val centeredLeft = hPadPx + (cWMax - centeredW) * 0.5f
                                        val centeredTop = topBarHeightPx + vPadPx + (cHMax - centeredH) * 0.5f

                                        val trW: Float
                                        val trH: Float
                                        if (aspect > availW / availH.coerceAtLeast(1f)) {
                                            trW = availW
                                            trH = availW / aspect
                                        } else {
                                            trH = availH
                                            trW = availH * aspect
                                        }
                                        val trLeft = availW - trW
                                        val trTop = 0f

                                        val left = centeredLeft + (trLeft - centeredLeft) * curExpand
                                        val top = centeredTop + (trTop - centeredTop) * curExpand
                                        val width = centeredW + (trW - centeredW) * curExpand
                                        val height = centeredH + (trH - centeredH) * curExpand
                                        Rect(left, top, left + width, top + height)
                                    }
                                }
                                val staticInitialParams = remember(
                                    ready.projectId,
                                    ready.params.geometry.aspectMode,
                                    ready.params.geometry.rotation90,
                                    ready.params.geometry.isLandscape
                                ) { ready.params }
                                PreviewCanvas(
                                    textures = tex,
                                    params = staticInitialParams,
                                    paramsState = displayParamsState,
                                    sourceWidth = ready.sourceWidth,
                                    sourceHeight = ready.sourceHeight,
                                    screenSize = ready.screenSize,
                                    activeTab = ready.activeTab,
                                    compareOriginal = compareHeld,
                                    showMaskOverlay = showMaskHeld,
                                    maskOverlayAlpha = if (showMaskHeld) 1f else maskFlashAlpha.value,
                                    maskOverlayBackground = if (showMaskHeld) false else maskFlashBackground,
                                    hasSubjectMask = ready.hasSubjectMask,
                                    onMaskHoldChange = onMaskHoldChangeCb,
                                    isAdjustingStraighten = isAdjustingStraighten,
                                    onCropGestureDelta = onCropGestureDelta,
                                    onCropDoubleTap = onCropDoubleTap,
                                    onVignetteBlurGestureDelta = onVignetteBlurGestureDelta,
                                    onCommitGesture = onCommitPreviewGesture,
                                    onCompareChange = onCompareChangeCb,
                                    hapticsEnabled = ready.hapticsEnabled,
                                    onFrameBoundsChanged = onFrameBoundsChangedCb,
                                    framePlacement = framePlacementCb,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                        }

                        // Fixed top bar (at top of app content area, above preview so buttons stay accessible)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .offset { IntOffset(0, safeTopPx.roundToInt()) }
                                .height(56.dp)
                                .padding(horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TopBarContrastIconButton(
                                onClick = {
                                    viewModel.saveNow()
                                    onBack()
                                },
                                frameBounds = frameBoundsInWindow,
                                testTag = "btn_editor_back"
                            ) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                            }

                            TopBarContrastIconButton(
                                onClick = { viewModel.undo() },
                                enabled = ready.canUndo,
                                frameBounds = frameBoundsInWindow,
                                testTag = "btn_undo"
                            ) {
                                Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = stringResource(R.string.undo))
                            }

                            TopBarContrastIconButton(
                                onClick = { viewModel.redo() },
                                enabled = ready.canRedo,
                                frameBounds = frameBoundsInWindow,
                                testTag = "btn_redo"
                            ) {
                                Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = stringResource(R.string.redo))
                            }

                            TopBarContrastIconButton(
                                onClick = { viewModel.openFullscreenPreview() },
                                frameBounds = frameBoundsInWindow,
                                testTag = "btn_fullscreen"
                            ) {
                                Icon(Icons.Default.Fullscreen, contentDescription = stringResource(R.string.fullscreen_preview))
                            }

                            Box {
                                TopBarContrastIconButton(
                                    onClick = { showOverflow = true },
                                    frameBounds = frameBoundsInWindow,
                                    testTag = "btn_editor_overflow"
                                ) {
                                    Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.more_options))
                                }
                                DropdownMenu(
                                    expanded = showOverflow,
                                    onDismissRequest = { showOverflow = false }
                                ) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.save_as_preset)) },
                                        onClick = {
                                            showOverflow = false
                                            showSavePresetDialog = true
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.set_as_default_look)) },
                                        onClick = {
                                            showOverflow = false
                                            defaultLookConfirmTarget = "Custom Look" to ready.params.look
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.reset_all)) },
                                        onClick = {
                                            showOverflow = false
                                            viewModel.resetAll()
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.project_info)) },
                                        onClick = {
                                            showOverflow = false
                                            showInfoDialog = true
                                        }
                                    )
                                }
                            }

                            Spacer(Modifier.weight(1f))

                            Button(
                                onClick = { showApplySheet = true },
                                enabled = applyInteractive,
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .padding(end = 8.dp)
                                    .graphicsLayer { alpha = applyAlpha }
                                    .focusProperties { canFocus = applyInteractive }
                                    .semantics { set(ApplyAlphaKey, applyAlpha) }
                                    .testTag("btn_apply")
                            ) {
                                Text(stringResource(R.string.apply))
                            }
                        }

                        // Draggable bottom control panel sheet with 3 fixed anchors
                        val sheetHeightDp = with(density) {
                            (screenHeightPx - currentTopY)
                                .coerceAtLeast(collapsedHeaderHeightPx + safeBottomPx)
                                .toDp()
                        }
                        val sheetHandleDesc = stringResource(R.string.sheet_handle_desc)
                        val collapsedDesc = stringResource(R.string.sheet_state_collapsed)
                        val defaultDesc = stringResource(R.string.sheet_state_default)
                        val expandedDesc = stringResource(R.string.sheet_state_expanded)
                        val expandLabel = stringResource(R.string.sheet_action_expand)
                        val collapseLabel = stringResource(R.string.sheet_action_collapse)

                        Surface(
                            color = Color(0xFF1A1A1E),
                            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(sheetHeightDp)
                                .offset { IntOffset(0, currentTopY.roundToInt()) }
                                .testTag("editor_control_panel")
                        ) {
                            val tabActions = remember(viewModel) {
                                EditorTabActions(
                                    onCommitGesture = { k, g -> viewModel.commitGesture(k, g) },
                                    onSelectAspect = { m -> viewModel.setAspectMode(m) },
                                    onToggleOrientation = { viewModel.toggleOrientation() },
                                    onZoomLive = { z -> viewModel.setZoomLive(z) },
                                    onStraightenLive = { a -> viewModel.setStraightenLive(a) },
                                    onRotate90 = { viewModel.rotate90CW() },
                                    onFlipHorizontal = { viewModel.flipHorizontal() },
                                    onSmartFit = { viewModel.applySmartFit() },
                                    onCenterCrop = { viewModel.centerCrop() },
                                    onStraightenDraggingChange = { isAdjustingStraighten = it },
                                    onToggleVignetteEnabled = { viewModel.toggleVignetteEnabled() },
                                    onToggleVignetteQuick = { viewModel.toggleVignetteQuick() },
                                    onToggleBlurQuick = { viewModel.toggleBlurQuick() },
                                    onSelectVignetteShape = { s -> viewModel.setVignetteShape(s) },
                                    onVignetteStrengthLive = { v -> viewModel.setVignetteStrengthLive(v, autoEnable = true) },
                                    onVignetteSizeLive = { v -> viewModel.setVignetteSizeLive(v, autoEnable = true) },
                                    onVignetteFeatherLive = { v -> viewModel.setVignetteFeatherLive(v, autoEnable = true) },
                                    onVignetteRoundnessLive = { v -> viewModel.setVignetteRoundnessLive(v, autoEnable = true) },
                                    onVignetteStretchLive = { v -> viewModel.setVignetteStretchLive(v, autoEnable = true) },
                                    onVignetteStrengthNeutralReset = { v -> viewModel.setVignetteStrengthLive(v, autoEnable = false) },
                                    onVignetteSizeNeutralReset = { v -> viewModel.setVignetteSizeLive(v, autoEnable = false) },
                                    onVignetteFeatherNeutralReset = { v -> viewModel.setVignetteFeatherLive(v, autoEnable = false) },
                                    onVignetteRoundnessNeutralReset = { v -> viewModel.setVignetteRoundnessLive(v, autoEnable = false) },
                                    onVignetteStretchNeutralReset = { v -> viewModel.setVignetteStretchLive(v, autoEnable = false) },
                                    onCenterVignette = { viewModel.centerVignette() },
                                    onVignetteOnFace = { viewModel.placeVignetteOnFace() },
                                    onVignetteColorDiscrete = { c -> viewModel.setVignetteColorDiscrete(c) },
                                    onVignetteColorLive = { c -> viewModel.setVignetteColorLive(c, autoEnable = true) },
                                    onBlurAmountLive = { v -> viewModel.setBlurAmountLive(v, autoEnable = true) },
                                    onBlurLinkedChange = { c -> viewModel.setBlurLinked(c) },
                                    onBlurSizeLive = { v -> viewModel.setBlurSizeLive(v, autoEnable = true) },
                                    onBlurFeatherLive = { v -> viewModel.setBlurFeatherLive(v, autoEnable = true) },
                                    onBlurAmountNeutralReset = { v -> viewModel.setBlurAmountLive(v, autoEnable = false) },
                                    onBlurSizeNeutralReset = { v -> viewModel.setBlurSizeLive(v, autoEnable = false) },
                                    onBlurFeatherNeutralReset = { v -> viewModel.setBlurFeatherLive(v, autoEnable = false) },
                                    onSelectAdjustTarget = { t -> viewModel.selectAdjustTarget(t) },
                                    onBrightnessLive = { v, t -> viewModel.setBrightnessLive(v, t) },
                                    onContrastLive = { v, t -> viewModel.setContrastLive(v, t) },
                                    onShadowsLive = { v, t -> viewModel.setShadowsLive(v, t) },
                                    onHighlightsLive = { v, t -> viewModel.setHighlightsLive(v, t) },
                                    onSaturationLive = { v, t -> viewModel.setSaturationLive(v, t) },
                                    onWarmthLive = { v, t -> viewModel.setWarmthLive(v, t) },
                                    onResetAdjustTarget = { t -> viewModel.resetAdjustTarget(t) },
                                    onProtectVignetteChange = { c -> viewModel.setProtectVignette(c) },
                                    onProtectBlurChange = { c -> viewModel.setProtectBlur(c) },
                                    onVignetteProtectionLive = { v -> viewModel.setVignetteProtectionLive(v) },
                                    onBlurProtectionLive = { v -> viewModel.setBlurProtectionLive(v) },
                                    onBgFillColorDiscrete = { c -> viewModel.setBgFillColorDiscrete(c) },
                                    onBgFillColorLive = { c -> viewModel.setBgFillColorLive(c) },
                                    onEdgeShiftLive = { v -> viewModel.setEdgeShiftLive(v) },
                                    onEdgeSoftnessLive = { v -> viewModel.setEdgeSoftnessLive(v) },
                                    onEdgeCleanupLive = { v -> viewModel.setEdgeCleanupLive(v) },
                                    onShowMaskPressChange = { showMaskHeld = it },
                                    onRetrySegmentation = { viewModel.retrySubjectSegmentation() },
                                    onOpenMaskSettings = { target ->
                                        viewModel.selectTab(EditorTab.SUBJECT)
                                        subjectFocusRequest = target to ((subjectFocusRequest?.second ?: 0) + 1)
                                    },
                                    onApplyPreset = { preset -> viewModel.applyPreset(preset) },
                                    onApplyMyEdit = { viewModel.applyMyEdit() },
                                    onPresetIntensityLive = { v -> viewModel.setPresetIntensityLive(v) },
                                    onRequestSavePreset = { showSavePresetDialog = true },
                                    onRenamePreset = { preset, newName -> viewModel.renamePreset(preset.id, newName) },
                                    onDeletePreset = { preset -> viewModel.deletePreset(preset.id) },
                                    onSetDefaultLook = { name, look -> defaultLookConfirmTarget = name to look },
                                    onRequestSharePreset = { initName, look, isMyEdit ->
                                        sharePresetTarget = Triple(initName, look, isMyEdit)
                                    },
                                    onRequestImportPreset = {
                                        importPresetLauncher.launch(
                                            arrayOf(
                                                "application/vnd.vignettewall.preset",
                                                "application/json",
                                                "application/octet-stream",
                                                "*/*"
                                            )
                                        )
                                    }
                                )
                            }

                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clipToBounds()
                            ) {
                                // Draggable handle + tab row
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .anchoredDraggable(
                                            state = sheetState,
                                            orientation = Orientation.Vertical
                                        )
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(dragHandleHeightDp)
                                            .semantics(mergeDescendants = true) {
                                                contentDescription = sheetHandleDesc
                                                stateDescription = when (sheetState.currentValue) {
                                                    ControlPanelAnchor.COLLAPSED -> collapsedDesc
                                                    ControlPanelAnchor.DEFAULT -> defaultDesc
                                                    ControlPanelAnchor.EXPANDED -> expandedDesc
                                                }
                                                customActions = buildList {
                                                    if (sheetState.currentValue != ControlPanelAnchor.EXPANDED) {
                                                        add(
                                                            CustomAccessibilityAction(expandLabel) {
                                                                val next = when (sheetState.currentValue) {
                                                                    ControlPanelAnchor.COLLAPSED -> ControlPanelAnchor.DEFAULT
                                                                    ControlPanelAnchor.DEFAULT -> ControlPanelAnchor.EXPANDED
                                                                    ControlPanelAnchor.EXPANDED -> ControlPanelAnchor.EXPANDED
                                                                }
                                                                coroutineScope.launch { sheetState.animateTo(next) }
                                                                true
                                                            }
                                                        )
                                                    }
                                                    if (sheetState.currentValue != ControlPanelAnchor.COLLAPSED) {
                                                        add(
                                                            CustomAccessibilityAction(collapseLabel) {
                                                                val next = when (sheetState.currentValue) {
                                                                    ControlPanelAnchor.EXPANDED -> ControlPanelAnchor.DEFAULT
                                                                    ControlPanelAnchor.DEFAULT -> ControlPanelAnchor.COLLAPSED
                                                                    ControlPanelAnchor.COLLAPSED -> ControlPanelAnchor.COLLAPSED
                                                                }
                                                                coroutineScope.launch { sheetState.animateTo(next) }
                                                                true
                                                            }
                                                        )
                                                    }
                                                }
                                            }
                                            .testTag("sheet_drag_handle"),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(width = 32.dp, height = 4.dp)
                                                .background(
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                                                    shape = CircleShape
                                                )
                                        )
                                    }

                                    // Fixed 6-tab bar (shows all 6 labels cleanly at 360dp / fontScale 1.0, falls back to icons at large font scales)
                                    val onTabClick = remember(viewModel, sheetState, coroutineScope) {
                                        { tab: EditorTab ->
                                            viewModel.selectTab(tab)
                                            if (sheetState.currentValue == ControlPanelAnchor.COLLAPSED ||
                                                sheetState.targetValue == ControlPanelAnchor.COLLAPSED
                                            ) {
                                                coroutineScope.launch {
                                                    sheetState.animateTo(ControlPanelAnchor.DEFAULT)
                                                }
                                            }
                                        }
                                    }
                                    EditorTabRow(
                                        activeTab = ready.activeTab,
                                        tabRowHeightDp = tabRowHeightDp,
                                        onSelectTab = onTabClick
                                    )
                                }

                                HorizontalDivider(color = Color.White.copy(alpha = 0.08f))

                                EditorTabBody(
                                    state = ready,
                                    actions = tabActions,
                                    subjectFocusRequest = subjectFocusRequest,
                                    onSubjectFocusHandled = { subjectFocusRequest = null },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1f)
                                )

                                Spacer(modifier = Modifier.height(safeBottomDp))
                            }
                        }
                    }

                    if (showApplySheet) {
                        val canSetWallpaper = GeometryMath.canSetAsWallpaper(
                            geometry = ready.params.geometry,
                            screenW = ready.screenSize.width,
                            screenH = ready.screenSize.height,
                            sourceW = ready.sourceWidth,
                            sourceH = ready.sourceHeight
                        )
                        val isExporting = exportState is ExportUiState.Exporting
                        val showProgress = (exportState as? ExportUiState.Exporting)?.showProgress == true

                        val homeLabel = stringResource(R.string.wallpaper_set_home)
                        val lockLabel = stringResource(R.string.wallpaper_set_lock)
                        val bothLabel = stringResource(R.string.wallpaper_set_both)

                        val applySheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                        ModalBottomSheet(
                            sheetState = applySheetState,
                            onDismissRequest = { if (!isExporting) showApplySheet = false }
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .verticalScroll(rememberScrollState())
                                    .padding(bottom = 24.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.apply_title),
                                    style = MaterialTheme.typography.titleLarge,
                                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                                )
                                if (showProgress) {
                                    LinearProgressIndicator(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 20.dp, vertical = 8.dp)
                                    )
                                }
                                if (!canSetWallpaper) {
                                    Text(
                                        text = stringResource(R.string.non_screen_aspect_hint),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
                                    )
                                }

                                ListItem(
                                    headlineContent = { Text(stringResource(R.string.set_home_screen)) },
                                    leadingContent = { Icon(Icons.Default.Home, contentDescription = null) },
                                    modifier = Modifier
                                        .clickable(enabled = canSetWallpaper && !isExporting) {
                                            viewModel.setWallpaper(WallpaperManager.FLAG_SYSTEM, homeLabel)
                                        }
                                        .testTag("apply_set_home")
                                )
                                ListItem(
                                    headlineContent = { Text(stringResource(R.string.set_lock_screen)) },
                                    leadingContent = { Icon(Icons.Default.Lock, contentDescription = null) },
                                    modifier = Modifier
                                        .clickable(enabled = canSetWallpaper && !isExporting) {
                                            viewModel.setWallpaper(WallpaperManager.FLAG_LOCK, lockLabel)
                                        }
                                        .testTag("apply_set_lock")
                                )
                                ListItem(
                                    headlineContent = { Text(stringResource(R.string.set_both_screens)) },
                                    leadingContent = { Icon(Icons.Default.PhoneAndroid, contentDescription = null) },
                                    modifier = Modifier
                                        .clickable(enabled = canSetWallpaper && !isExporting) {
                                            viewModel.setWallpaper(
                                                WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK,
                                                bothLabel
                                            )
                                        }
                                        .testTag("apply_set_both")
                                )
                                val shareImageLabel = stringResource(R.string.share_image)
                                ListItem(
                                    headlineContent = { Text(stringResource(R.string.save_to_gallery)) },
                                    leadingContent = { Icon(Icons.Default.SaveAlt, contentDescription = null) },
                                    modifier = Modifier
                                        .clickable(enabled = !isExporting) {
                                            viewModel.saveToGallery()
                                        }
                                        .testTag("apply_save_gallery")
                                )
                                ListItem(
                                    headlineContent = { Text(shareImageLabel) },
                                    leadingContent = { Icon(Icons.Default.Share, contentDescription = null) },
                                    modifier = Modifier
                                        .clickable(enabled = !isExporting) {
                                            viewModel.shareExportedImage { shareFile, mime ->
                                                showApplySheet = false
                                                val authority = "${context.packageName}.fileprovider"
                                                val contentUri = FileProvider.getUriForFile(context, authority, shareFile)
                                                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                                    type = mime
                                                    putExtra(Intent.EXTRA_STREAM, contentUri)
                                                    clipData = ClipData.newRawUri(shareFile.name, contentUri)
                                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                                }
                                                runCatching {
                                                    context.startActivity(Intent.createChooser(sendIntent, shareImageLabel))
                                                }
                                            }
                                        }
                                        .testTag("apply_share_image")
                                )
                            }
                        }
                    }

                    if (showSavePresetDialog) {
                        PresetNameDialog(
                            title = stringResource(R.string.save_as_preset),
                            existingNames = ready.presets.map { it.name },
                            onDismiss = { showSavePresetDialog = false },
                            onConfirm = { name ->
                                showSavePresetDialog = false
                                viewModel.saveCurrentAsPreset(name)
                            }
                        )
                    }

                    sharePresetTarget?.let { (initialName, targetLook, isMyEdit) ->
                        val shareDialogTitle = stringResource(R.string.share_preset_title)
                        PresetNameDialog(
                            title = shareDialogTitle,
                            initialName = initialName,
                            existingNames = ready.presets.map { it.name },
                            allowExistingNames = !isMyEdit,
                            confirmLabel = stringResource(R.string.share),
                            hint = if (isMyEdit) stringResource(R.string.share_my_edit_hint) else null,
                            onDismiss = { sharePresetTarget = null },
                            onConfirm = { chosenName ->
                                sharePresetTarget = null
                                viewModel.preparePresetShare(
                                    name = chosenName,
                                    look = targetLook,
                                    saveAsUserPreset = isMyEdit
                                ) { displayName, shareFile ->
                                    val authority = "${context.packageName}.fileprovider"
                                    val contentUri = FileProvider.getUriForFile(context, authority, shareFile)
                                    val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                        type = "application/vnd.vignettewall.preset"
                                        putExtra(Intent.EXTRA_STREAM, contentUri)
                                        putExtra(Intent.EXTRA_SUBJECT, displayName)
                                        putExtra(Intent.EXTRA_TITLE, displayName)
                                        clipData = ClipData.newRawUri(displayName, contentUri)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    runCatching {
                                        context.startActivity(Intent.createChooser(sendIntent, shareDialogTitle))
                                    }
                                }
                            }
                        )
                    }

                    defaultLookConfirmTarget?.let { (name, look) ->
                        AlertDialog(
                            onDismissRequest = { defaultLookConfirmTarget = null },
                            title = { Text(stringResource(R.string.set_default_look_title)) },
                            text = { Text(stringResource(R.string.set_default_look_message)) },
                            confirmButton = {
                                TextButton(
                                    onClick = {
                                        viewModel.setAsDefaultLook(name, look)
                                        defaultLookConfirmTarget = null
                                    },
                                    modifier = Modifier.testTag("confirm_default_look")
                                ) {
                                    Text(stringResource(R.string.confirm))
                                }
                            },
                            dismissButton = {
                                TextButton(onClick = { defaultLookConfirmTarget = null }) {
                                    Text(stringResource(R.string.cancel))
                                }
                            }
                        )
                    }

                    if (showInfoDialog) {
                        val outSize = GeometryMath.outputSizeForAspect(
                            ready.params.geometry.aspectMode,
                            ready.screenSize.width,
                            ready.screenSize.height,
                            ready.sourceWidth,
                            ready.sourceHeight,
                            ready.params.geometry.rotation90,
                            ready.params.geometry.isLandscape
                        )
                        AlertDialog(
                            onDismissRequest = { showInfoDialog = false },
                            title = { Text(stringResource(R.string.project_info)) },
                            text = {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        stringResource(
                                            R.string.info_screen_size,
                                            FormatUtils.intString(ready.screenSize.width),
                                            FormatUtils.intString(ready.screenSize.height)
                                        )
                                    )
                                    Text(
                                        stringResource(
                                            R.string.info_output_size,
                                            FormatUtils.intString(outSize.width),
                                            FormatUtils.intString(outSize.height)
                                        )
                                    )
                                    Text(
                                        stringResource(
                                            R.string.info_source_size,
                                            FormatUtils.intString(ready.sourceWidth),
                                            FormatUtils.intString(ready.sourceHeight)
                                        )
                                    )
                                }
                            },
                            confirmButton = {
                                TextButton(onClick = { showInfoDialog = false }) {
                                    Text(stringResource(R.string.close))
                                }
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TopBarContrastIconButton(
    onClick: () -> Unit,
    frameBounds: Rect?,
    testTag: String,
    enabled: Boolean = true,
    content: @Composable () -> Unit
) {
    var btnBounds by remember { mutableStateOf<Rect?>(null) }
    val overlapsImage = frameBounds != null && btnBounds != null &&
        !frameBounds.isEmpty && !btnBounds!!.isEmpty &&
        frameBounds.overlaps(btnBounds!!)
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .onGloballyPositioned { btnBounds = it.boundsInWindow() }
            .semantics { set(HasContrastBackdropKey, overlapsImage) }
            .testTag(testTag)
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .then(
                    if (overlapsImage) {
                        Modifier.background(Color.Black.copy(alpha = 0.55f), CircleShape)
                    } else {
                        Modifier
                    }
                ),
            contentAlignment = Alignment.Center
        ) {
            content()
        }
    }
}

@Composable
internal fun FullscreenPreviewOverlay(
    bitmap: Bitmap,
    originalBitmap: Bitmap?,
    hapticsEnabled: Boolean,
    onClose: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val coroutineScope = rememberCoroutineScope()
    val closeDesc = stringResource(R.string.close_fullscreen)

    var scale by remember(bitmap) { mutableFloatStateOf(1f) }
    var offset by remember(bitmap) { mutableStateOf(Offset.Zero) }
    var showOriginal by remember(bitmap) { mutableStateOf(false) }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .semantics {
                set(FullscreenScaleKey, scale)
                set(FullscreenOffsetKey, offset)
                onClick(label = closeDesc) {
                    onClose()
                    true
                }
            }
            .testTag("fullscreen_preview_overlay")
    ) {
        val viewportW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val viewportH = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val srcAspect = bitmap.width.toFloat().coerceAtLeast(1f) / bitmap.height.toFloat().coerceAtLeast(1f)
        val vpAspect = viewportW / viewportH
        val (fitW, fitH) = if (srcAspect > vpAspect) {
            viewportW to (viewportW / srcAspect)
        } else {
            (viewportH * srcAspect) to viewportH
        }

        fun clampOffset(candidate: Offset, targetScale: Float): Offset {
            val maxDx = ((fitW * targetScale - viewportW) * 0.5f).coerceAtLeast(0f)
            val maxDy = ((fitH * targetScale - viewportH) * 0.5f).coerceAtLeast(0f)
            return Offset(
                x = candidate.x.coerceIn(-maxDx, maxDx),
                y = candidate.y.coerceIn(-maxDy, maxDy)
            )
        }

        val activeBitmap = if (showOriginal && originalBitmap != null) originalBitmap else bitmap

        Box(
            modifier = Modifier
                .fillMaxSize()
                .clipToBounds()
                .pointerInput(bitmap, fitW, fitH, viewportW, viewportH, hapticsEnabled) {
                    val touchSlop = viewConfiguration.touchSlop
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val downPos = down.position
                        var moved = false
                        var heldOriginal = false
                        val holdJob = coroutineScope.launch {
                            delay(220L)
                            heldOriginal = true
                            showOriginal = true
                            if (hapticsEnabled) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            }
                        }
                        try {
                            var pastSlop = false
                            while (true) {
                                val event = awaitPointerEvent()
                                val pressedChanges = event.changes.filter { it.pressed }
                                if (pressedChanges.isEmpty()) break

                                val zoomChange = event.calculateZoom()
                                val panChange = event.calculatePan()
                                val centroid = event.calculateCentroid(useCurrent = true)
                                val isMultiTouch = pressedChanges.size > 1

                                if (!pastSlop) {
                                    val distFromDown = (pressedChanges.first().position - downPos).getDistance()
                                    if (isMultiTouch || distFromDown > touchSlop || abs(zoomChange - 1f) > 0.01f) {
                                        pastSlop = true
                                        moved = true
                                        holdJob.cancel()
                                        showOriginal = false
                                    }
                                }

                                if (pastSlop) {
                                    val oldScale = scale
                                    val nextScale = (oldScale * zoomChange).coerceIn(1f, 8f)
                                    val effectiveZoom = if (oldScale > 1e-4f) nextScale / oldScale else 1f
                                    val boxCenter = Offset(viewportW * 0.5f, viewportH * 0.5f)
                                    val focalFromCenter = centroid - boxCenter
                                    val rawOffset = if (nextScale <= 1.001f) {
                                        Offset.Zero
                                    } else {
                                        (offset + panChange - focalFromCenter) * effectiveZoom + focalFromCenter
                                    }
                                    scale = if (nextScale <= 1.001f) 1f else nextScale
                                    offset = clampOffset(rawOffset, scale)
                                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                                }
                            }
                        } finally {
                            holdJob.cancel()
                            showOriginal = false
                        }
                        if (!moved && !heldOriginal) {
                            onClose()
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Image(
                bitmap = activeBitmap.asImageBitmap(),
                contentDescription = stringResource(R.string.fullscreen_preview),
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    }
                    .testTag("fullscreen_preview_image")
            )
        }

        if (showOriginal) {
            Surface(
                color = Color.Black.copy(alpha = 0.72f),
                shape = CircleShape,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .safeDrawingPadding()
                    .padding(top = 14.dp)
                    .testTag("fullscreen_original_badge")
            ) {
                Text(
                    text = stringResource(R.string.original_badge),
                    color = Color.White,
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                )
            }
        }

        IconButton(
            onClick = onClose,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .safeDrawingPadding()
                .padding(12.dp)
                .size(48.dp)
                .background(Color.Black.copy(alpha = 0.55f), CircleShape)
                .testTag("btn_close_fullscreen")
        ) {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = closeDesc,
                tint = Color.White
            )
        }
    }
}

@Composable
private fun EditorTabRow(
    activeTab: EditorTab,
    tabRowHeightDp: androidx.compose.ui.unit.Dp,
    onSelectTab: (EditorTab) -> Unit
) {
    val cropTitle = stringResource(R.string.tab_crop)
    val vignetteTitle = stringResource(R.string.tab_vignette)
    val blurTitle = stringResource(R.string.tab_blur)
    val adjustTitle = stringResource(R.string.tab_adjust)
    val subjectTitle = stringResource(R.string.tab_subject)
    val presetsTitle = stringResource(R.string.tab_presets)
    val tabs = remember(cropTitle, vignetteTitle, blurTitle, adjustTitle, subjectTitle, presetsTitle) {
        listOf(
            Triple(EditorTab.CROP, cropTitle, Icons.Default.Crop),
            Triple(EditorTab.VIGNETTE, vignetteTitle, Icons.Default.Vignette),
            Triple(EditorTab.BLUR, blurTitle, Icons.Default.BlurOn),
            Triple(EditorTab.ADJUST, adjustTitle, Icons.Default.Tune),
            Triple(EditorTab.SUBJECT, subjectTitle, Icons.Default.Face),
            Triple(EditorTab.PRESETS, presetsTitle, Icons.Default.AutoAwesome)
        )
    }
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelMedium
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .height(tabRowHeightDp)
            .padding(horizontal = 6.dp, vertical = 2.dp)
            .testTag("editor_tab_row")
    ) {
        val gapPx = with(density) { 2.dp.toPx() }
        val minTabPx = with(density) { 48.dp.toPx() }
        val innerPadPx = with(density) { 8.dp.toPx() }
        val availPx = with(density) { maxWidth.toPx() } - gapPx * (tabs.size - 1)
        val measuredWidths = remember(tabs, labelStyle, density.fontScale, density.density) {
            tabs.map { (_, title, _) ->
                textMeasurer.measure(
                    text = title,
                    style = labelStyle,
                    maxLines = 1,
                    softWrap = false
                ).size.width.toFloat()
            }
        }
        val slotWeights = remember(measuredWidths, minTabPx, innerPadPx) {
            measuredWidths.map { w -> maxOf(minTabPx, w + innerPadPx) }
        }
        val showLabels = slotWeights.sum() <= availPx + 1f
        androidx.compose.runtime.SideEffect {
            if (com.example.diagnostics.SweepInstrumentationCounters.active) {
                com.example.diagnostics.SweepInstrumentationCounters.tabRowRecompositions.incrementAndGet()
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            tabs.forEachIndexed { idx, (tab, title, icon) ->
                val selected = activeTab == tab
                val itemWeight = if (showLabels) slotWeights[idx] else 1f
                val onClick = remember(onSelectTab, tab) { { onSelectTab(tab) } }
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                    modifier = Modifier
                        .weight(itemWeight)
                        .height(48.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(onClick = onClick)
                        .semantics { contentDescription = title }
                        .testTag("tab_${tab.name.lowercase()}")
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 2.dp)
                    ) {
                        if (showLabels) {
                            Text(
                                text = title,
                                style = labelStyle,
                                maxLines = 1,
                                softWrap = false,
                                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                                else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            Icon(
                                imageVector = icon,
                                contentDescription = title,
                                tint = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
