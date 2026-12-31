package com.example.ui

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.example.R
import com.example.data.ExportFormat
import com.example.data.LoadedProject
import com.example.data.ProjectRepository
import com.example.data.SettingsRepository
import com.example.diagnostics.CrashReporter
import com.example.diagnostics.SweepJobTracker
import com.example.export.WallpaperExporter
import com.example.imaging.ImageDecodePipeline
import com.example.imaging.ScreenMetrics
import com.example.math.GeometryMath
import com.example.math.SizeInt
import com.example.math.SmartCropMath
import com.example.math.SubjectCompositeMath
import com.example.math.UndoHistory
import com.example.math.Vec2
import com.example.model.AdjustTarget
import com.example.model.AspectMode
import com.example.model.BlurParams
import com.example.model.BuiltInPresets
import com.example.model.EditParams
import com.example.model.Geometry
import com.example.model.Look
import com.example.model.NormalizedPoint
import com.example.model.NormalizedRect
import com.example.model.Preset
import com.example.model.ProjectMeta
import com.example.model.ToneAdjust
import com.example.model.VignetteParams
import com.example.renderer.OffscreenRenderQueue
import com.example.renderer.RenderKind
import com.example.renderer.SourceBlurEngine
import com.example.vision.MaskRefiner
import com.example.vision.MlVisionPipeline
import com.example.vision.PaletteExtractor
import com.example.vision.SubjectStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class EditorViewModel(
    application: Application,
    savedStateHandle: SavedStateHandle
) : AndroidViewModel(application) {

    private data class BlurRequest(
        val generation: Long,
        val sourceBitmap: Bitmap,
        val maskBitmap: Bitmap?,
        val key: SourceBlurEngine.BlurKey,
        val amount: Int
    )

    private data class MaskRefineRequest(
        val generation: Long,
        val confidence: FloatArray,
        val width: Int,
        val height: Int,
        val edgeSoftness: Int,
        val edgeShift: Int
    )

    private val projectId: String = checkNotNull(savedStateHandle["projectId"]) { "Missing projectId" }
    private val projectRepo = ProjectRepository(application)
    private val settingsRepo = SettingsRepository(application)
    private val screenSize: SizeInt = ScreenMetrics.getPortraitScreenSize(application)

    private val _screenState = MutableStateFlow<EditorScreenState>(EditorScreenState.Loading)
    val screenState: StateFlow<EditorScreenState> = _screenState.asStateFlow()

    private val _textures = MutableStateFlow<PreviewTextures?>(null)
    val textures: StateFlow<PreviewTextures?> = _textures.asStateFlow()

    private val _exportState = MutableStateFlow<ExportUiState>(ExportUiState.Idle)
    val exportState: StateFlow<ExportUiState> = _exportState.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    private val _smartCropAnimateEvent = MutableSharedFlow<Pair<Geometry, Geometry>>(extraBufferCapacity = 1)
    val smartCropAnimateEvent: SharedFlow<Pair<Geometry, Geometry>> = _smartCropAnimateEvent.asSharedFlow()

    private var loadedProject: LoadedProject? = null
    @Volatile
    private var currentMeta: ProjectMeta? = null
    @Volatile
    private var lastQueuedParams: EditParams? = null
    private val historyLock = Any()
    private lateinit var history: UndoHistory

    @Volatile
    private var userTouchedGeometry = false
    @Volatile
    private var guidedConfidence: FloatArray? = null
    @Volatile
    private var maskConfWidth = 0
    @Volatile
    private var maskConfHeight = 0
    @Volatile
    private var maskDirty = false

    @OptIn(ExperimentalCoroutinesApi::class)
    private val blurMaskDispatcher = Dispatchers.Default.limitedParallelism(1)
    private val lastBlurKeyRef = AtomicReference<SourceBlurEngine.BlurKey?>(null)
    private val blurRequestGeneration = AtomicLong(0L)
    private val completedBlurGeneration = AtomicLong(0L)
    private val maskRefineGeneration = AtomicLong(0L)
    private val completedMaskGeneration = AtomicLong(0L)
    private val bgColorGeneration = AtomicLong(0L)
    private val completedBgGeneration = AtomicLong(0L)

    private val blurRequests = MutableStateFlow<BlurRequest?>(null)
    private val maskRefineRequests = MutableStateFlow<MaskRefineRequest?>(null)
    private val pendingWorkCounter = MutableStateFlow(0L)

    private var autosaveJob: Job? = null
    private var metaSaveJob: Job? = null
    private var thumbJob: Job? = null
    private var presetThumbJob: Job? = null
    private var exportJob: Job? = null
    private var bgColorJob: Job? = null

    private val settingsLock = Any()
    @Volatile
    private var latestSettings: com.example.data.AppSettings = com.example.data.AppSettings()
    @Volatile
    private var settingsLoaded: Boolean = false
    private var pendingDefaultLook: Pair<String, Look>? = null
    private var pendingDefaultLookSeq: Long = 0L

    private var activeLastPresetLook: Look = Look.NEUTRAL
    private var shownNoSubjectTargetHint = false

    private fun mergeLoadedSettings(loaded: com.example.data.AppSettings): com.example.data.AppSettings {
        return synchronized(settingsLock) {
            val pending = pendingDefaultLook
            val merged = if (pending != null) {
                if (loaded.defaultLookName == pending.first && loaded.defaultLook.approxEquals(pending.second)) {
                    pendingDefaultLook = null
                    loaded
                } else {
                    loaded.copy(defaultLook = pending.second, defaultLookName = pending.first)
                }
            } else {
                loaded
            }
            latestSettings = merged
            settingsLoaded = true
            merged
        }
    }

    init {
        viewModelScope.launch {
            settingsRepo.settingsFlow.collect { s ->
                val effective = mergeLoadedSettings(s)
                updateReadyState {
                    it.copy(
                        hapticsEnabled = effective.haptics,
                        exportFormat = effective.exportFormat
                    )
                }
            }
        }
        viewModelScope.launch(blurMaskDispatcher) {
            blurRequests.filterNotNull().collectLatest { req ->
                processBlurRequest(req)
            }
        }
        viewModelScope.launch(blurMaskDispatcher) {
            maskRefineRequests.filterNotNull().collectLatest { req ->
                processMaskRefineRequest(req)
            }
        }
        viewModelScope.launch {
            PresetImportEvents.imported.collect { imported ->
                onExternalPresetImported(imported)
            }
        }
        loadInitialProject()
    }

    private fun loadInitialProject() {
        viewModelScope.launch {
            try {
                val loaded = projectRepo.loadProject(projectId)
                if (loaded == null) {
                    _screenState.value = EditorScreenState.Error("This project could not be loaded because its files are missing or damaged.")
                    return@launch
                }
                loadedProject = loaded
                currentMeta = loaded.meta
                val settings = mergeLoadedSettings(settingsRepo.currentSettings())
                val presets = projectRepo.getAllPresets()

                val srcW = loaded.meta.sourceWidth.coerceAtLeast(1)
                val srcH = loaded.meta.sourceHeight.coerceAtLeast(1)
                val savedOutSize = GeometryMath.outputSizeForAspect(
                    loaded.params.geometry.aspectMode,
                    screenSize.width,
                    screenSize.height,
                    srcW,
                    srcH,
                    loaded.params.geometry.rotation90,
                    loaded.params.geometry.isLandscape
                )
                val constrainedGeom = GeometryMath.constrain(
                    loaded.params.geometry,
                    srcW,
                    srcH,
                    savedOutSize.width,
                    savedOutSize.height
                )
                val initialParams = loaded.params.copy(geometry = constrainedGeom)
                history = UndoHistory(initialParams, maxStates = 100)

                val matchedPreset = presets.firstOrNull { it.id == loaded.meta.appliedPresetId }
                    ?: presets.firstOrNull { it.look.scaledByIntensity(initialParams.presetIntensity).approxEquals(initialParams.look) }
                    ?: presets.firstOrNull { it.look.approxEquals(initialParams.look) }
                activeLastPresetLook = matchedPreset?.look?.scaledByIntensity(initialParams.presetIntensity)
                    ?: if (initialParams.look.approxEquals(Look.NEUTRAL)) Look.NEUTRAL else settings.defaultLook

                val previewBmp = withContext(Dispatchers.IO) {
                    ImageDecodePipeline.decodeForPreview(loaded.sourceFile, screenSize.height)
                }

                // Load cached mask if already computed
                val rawMaskFile = File(loaded.folder, "mask_raw.png")
                var cachedMaskBmp: Bitmap? = null
                var initialSubjectStatus = SubjectStatus.FINDING
                if (loaded.meta.maskAttempted) {
                    if (loaded.meta.hasMask && rawMaskFile.exists()) {
                        val confBmp = withContext(Dispatchers.IO) {
                            ImageDecodePipeline.decodeSoftwareBitmap(rawMaskFile)
                        }
                        val conf = MaskRefiner.confidenceFromGrayscaleBitmap(confBmp)
                        guidedConfidence = conf
                        maskConfWidth = confBmp.width
                        maskConfHeight = confBmp.height
                        confBmp.recycle()

                        val refined = MaskRefiner.buildThresholdedMaskBitmap(
                            conf, maskConfWidth, maskConfHeight,
                            initialParams.look.subject.edgeSoftness,
                            initialParams.look.subject.edgeShift
                        )
                        cachedMaskBmp = refined.maskBitmap
                        initialSubjectStatus = SubjectStatus.FOUND
                    } else {
                        initialSubjectStatus = SubjectStatus.NO_SUBJECT
                    }
                }

                val initialBgBmp = if (cachedMaskBmp != null &&
                    SubjectCompositeMath.hasBackgroundEdit(initialParams.look) &&
                    initialParams.look.subject.edgeCleanup > 0
                ) {
                    SourceBlurEngine.computeBackgroundColorBitmap(previewBmp, cachedMaskBmp)
                } else {
                    null
                }

                _textures.value = PreviewTextures(
                    sourceBitmap = previewBmp,
                    maskBitmap = cachedMaskBmp,
                    bgColorBitmap = initialBgBmp,
                    maskVersion = if (cachedMaskBmp != null) 1 else 0
                )

                _screenState.value = EditorScreenState.Ready(
                    projectId = loaded.id,
                    sourceWidth = loaded.meta.sourceWidth.coerceAtLeast(previewBmp.width),
                    sourceHeight = loaded.meta.sourceHeight.coerceAtLeast(previewBmp.height),
                    screenSize = screenSize,
                    params = initialParams,
                    lastAppliedPresetLook = activeLastPresetLook,
                    activePresetId = matchedPreset?.id,
                    canUndo = false,
                    canRedo = false,
                    hapticsEnabled = settings.haptics,
                    smartCropEnabled = settings.smartCrop,
                    exportFormat = settings.exportFormat,
                    faceBoxes = loaded.meta.faceBoxes,
                    subjectCentroid = loaded.meta.subjectCentroid,
                    subjectStatus = initialSubjectStatus,
                    hasSubjectMask = cachedMaskBmp != null,
                    presets = presets
                )
                lastQueuedParams = initialParams
                CrashReporter.setCurrentEditParams(loaded.id, initialParams)

                // Palette extraction
                launch {
                    val paletteSrc = withContext(Dispatchers.Default) {
                        ImageDecodePipeline.ensureMaxLongSide(previewBmp, 300)
                    }
                    val swatches = PaletteExtractor.extractVignetteSwatches(paletteSrc)
                    if (paletteSrc !== previewBmp) paletteSrc.recycle()
                    updateReadyState { it.copy(paletteSwatches = swatches) }
                }

                // Trigger initial blur if needed
                scheduleBlurIfNeeded(initialParams)

                // Run ML Face + Subject Segmentation if not yet attempted
                if (!loaded.meta.maskAttempted) {
                    runVisionPipeline(loaded, settings.smartCrop)
                }

                // Initial preset cards render
                schedulePresetThumbnails(debounceMs = 50L)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _screenState.value = EditorScreenState.Error(t.message ?: "Failed to open project.")
            }
        }
    }

    private fun runVisionPipeline(loaded: LoadedProject, smartCropEnabled: Boolean) {
        viewModelScope.launch {
            SweepJobTracker.trackSuspend("editor.segmentation") {
            try {
                val mlBmp = withContext(Dispatchers.IO) {
                    ImageDecodePipeline.decodeBounded(loaded.sourceFile, 1280)
                }
                val segBmp = if (maxOf(mlBmp.width, mlBmp.height) > 1024) {
                    ImageDecodePipeline.ensureMaxLongSide(mlBmp, 1024)
                } else {
                    mlBmp
                }

                val (faces, segOut) = coroutineScope {
                    val faceJob = async { MlVisionPipeline.detectFaces(mlBmp) }
                    val segJob = async {
                        MlVisionPipeline.segmentSubject(getApplication(), segBmp) { status ->
                            updateReadyState { it.copy(subjectStatus = status) }
                        }
                    }
                    faceJob.await() to segJob.await()
                }
                if (segBmp !== mlBmp) segBmp.recycle()
                mlBmp.recycle()

                var newMaskBmp: Bitmap? = null
                if (segOut.status == SubjectStatus.FOUND && segOut.guidedConfidence != null) {
                    guidedConfidence = segOut.guidedConfidence
                    maskConfWidth = segOut.width
                    maskConfHeight = segOut.height

                    // Persist raw guided confidence PNG
                    val rawBmp = MaskRefiner.confidenceToGrayscaleBitmap(segOut.guidedConfidence, segOut.width, segOut.height)
                    withContext(Dispatchers.IO) {
                        val rawFile = File(loaded.folder, "mask_raw.png")
                        FileOutputStream(rawFile).use { rawBmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    }
                    rawBmp.recycle()

                    val curSubj = (_screenState.value as? EditorScreenState.Ready)?.params?.look?.subject
                    val edgeSoft = curSubj?.edgeSoftness ?: 30
                    val edgeShift = curSubj?.edgeShift ?: 0
                    val refined = MaskRefiner.buildThresholdedMaskBitmap(
                        segOut.guidedConfidence, segOut.width, segOut.height, edgeSoft, edgeShift
                    )
                    newMaskBmp = refined.maskBitmap
                    projectRepo.saveMaskBitmap(loaded.id, newMaskBmp)
                }

                val maskConf = if (segOut.status == SubjectStatus.FOUND) segOut.guidedConfidence else null
                val keptFaces = com.example.vision.FaceFilter.filterFaces(
                    faces = faces,
                    maskConfidence = maskConf,
                    maskWidth = segOut.width,
                    maskHeight = segOut.height
                ).kept

                val updatedMeta = (currentMeta ?: loaded.meta).copy(
                    faceBoxes = keptFaces,
                    subjectCentroid = segOut.centroid,
                    hasMask = newMaskBmp != null,
                    maskAttempted = true,
                    updatedAt = System.currentTimeMillis()
                )
                currentMeta = updatedMeta
                projectRepo.saveMeta(loaded.id, updatedMeta)

                if (newMaskBmp != null) {
                    val prevTex = _textures.value
                    if (prevTex != null) {
                        val bgBmp = curBgBitmapIfNeeded(
                            prevTex.sourceBitmap,
                            newMaskBmp,
                            (_screenState.value as? EditorScreenState.Ready)?.params
                        )
                        _textures.update { latest ->
                            (latest ?: prevTex).copy(
                                maskBitmap = newMaskBmp,
                                bgColorBitmap = bgBmp,
                                maskVersion = (latest ?: prevTex).maskVersion + 1
                            )
                        }
                    }
                }

                if (newMaskBmp != null) {
                    shownNoSubjectTargetHint = false
                }
                updateReadyState {
                    it.copy(
                        faceBoxes = keptFaces,
                        subjectCentroid = segOut.centroid,
                        subjectStatus = segOut.status,
                        hasSubjectMask = newMaskBmp != null
                    )
                }

                val ready = _screenState.value as? EditorScreenState.Ready
                if (ready != null) {
                    scheduleBlurIfNeeded(ready.params)
                    if (newMaskBmp != null) {
                        schedulePresetThumbnails(200L)
                    }

                    // Apply Smart Crop automatically only if enabled and user hasn't touched geometry
                    if (smartCropEnabled && !userTouchedGeometry) {
                        val outSize = GeometryMath.outputSizeForAspect(
                            ready.params.geometry.aspectMode,
                            screenSize.width,
                            screenSize.height,
                            ready.sourceWidth,
                            ready.sourceHeight,
                            ready.params.geometry.rotation90,
                            ready.params.geometry.isLandscape
                        )
                        val smartGeom = SmartCropMath.computeSmartCrop(
                            sourceW = ready.sourceWidth,
                            sourceH = ready.sourceHeight,
                            outW = outSize.width,
                            outH = outSize.height,
                            aspectMode = ready.params.geometry.aspectMode,
                            isLandscape = ready.params.geometry.isLandscape,
                            rotation90 = ready.params.geometry.rotation90,
                            flipH = ready.params.geometry.flipH,
                            faceBoxes = keptFaces,
                            subjectCentroid = segOut.centroid
                        )
                        if (smartGeom != ready.params.geometry) {
                            val oldGeom = ready.params.geometry
                            _smartCropAnimateEvent.tryEmit(oldGeom to smartGeom)
                            val newParams = ready.params.copy(geometry = smartGeom)
                            history.reset(newParams)
                            updateReadyState {
                                it.copy(params = newParams, canUndo = false, canRedo = false)
                            }
                            scheduleAutosave(newParams)
                            scheduleThumbnailRender()
                            schedulePresetThumbnails(300L)
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                updateReadyState { it.copy(subjectStatus = SubjectStatus.UNAVAILABLE) }
            }
            }
        }
    }

    fun retrySubjectSegmentation() {
        val loaded = loadedProject ?: return
        val ready = _screenState.value as? EditorScreenState.Ready ?: return
        if (ready.subjectStatus == SubjectStatus.FINDING || ready.subjectStatus == SubjectStatus.DOWNLOADING_MODEL) return
        viewModelScope.launch {
            SweepJobTracker.trackSuspend("editor.retrySegmentation") {
            try {
                val segBmp = withContext(Dispatchers.IO) {
                    ImageDecodePipeline.decodeBounded(loaded.sourceFile, 1024)
                }
                val segOut = MlVisionPipeline.segmentSubject(getApplication(), segBmp) { status ->
                    updateReadyState { it.copy(subjectStatus = status) }
                }
                segBmp.recycle()

                if (segOut.status == SubjectStatus.FOUND && segOut.guidedConfidence != null) {
                    guidedConfidence = segOut.guidedConfidence
                    maskConfWidth = segOut.width
                    maskConfHeight = segOut.height
                    val rawBmp = MaskRefiner.confidenceToGrayscaleBitmap(segOut.guidedConfidence, segOut.width, segOut.height)
                    withContext(Dispatchers.IO) {
                        val rawFile = File(loaded.folder, "mask_raw.png")
                        FileOutputStream(rawFile).use { rawBmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    }
                    rawBmp.recycle()

                    val refined = MaskRefiner.buildThresholdedMaskBitmap(
                        segOut.guidedConfidence,
                        segOut.width,
                        segOut.height,
                        ready.params.look.subject.edgeSoftness,
                        ready.params.look.subject.edgeShift
                    )
                    projectRepo.saveMaskBitmap(loaded.id, refined.maskBitmap)
                    val updatedMeta = (currentMeta ?: loaded.meta).copy(
                        subjectCentroid = segOut.centroid,
                        hasMask = true,
                        maskAttempted = true,
                        updatedAt = System.currentTimeMillis()
                    )
                    currentMeta = updatedMeta
                    projectRepo.saveMeta(loaded.id, updatedMeta)
                    val prevTex = _textures.value
                    if (prevTex != null) {
                        val bgBmp = curBgBitmapIfNeeded(prevTex.sourceBitmap, refined.maskBitmap, ready.params)
                        _textures.update { latest ->
                            (latest ?: prevTex).copy(
                                maskBitmap = refined.maskBitmap,
                                bgColorBitmap = bgBmp,
                                maskVersion = (latest ?: prevTex).maskVersion + 1
                            )
                        }
                    }
                    shownNoSubjectTargetHint = false
                    updateReadyState {
                        it.copy(subjectCentroid = segOut.centroid, subjectStatus = SubjectStatus.FOUND, hasSubjectMask = true)
                    }
                    scheduleBlurIfNeeded(ready.params)
                    schedulePresetThumbnails(200L)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                updateReadyState { it.copy(subjectStatus = SubjectStatus.UNAVAILABLE) }
            }
            }
        }
    }

    fun selectTab(tab: EditorTab) {
        updateReadyState { it.copy(activeTab = tab) }
        if (tab == EditorTab.PRESETS) {
            schedulePresetThumbnails(debounceMs = 0L)
        }
    }

    fun selectAdjustTarget(target: AdjustTarget) {
        val ready = _screenState.value as? EditorScreenState.Ready ?: return
        if (target != AdjustTarget.IMAGE && !ready.hasSubjectMask) {
            if (!shownNoSubjectTargetHint) {
                shownNoSubjectTargetHint = true
                _snackbarMessage.value = getApplication<Application>().getString(R.string.no_subject_detected)
            }
            return
        }
        if (ready.activeAdjustTarget != target) {
            updateReadyState { it.copy(activeAdjustTarget = target) }
        }
    }

    fun updateLiveParams(newParams: EditParams, touchedGeometry: Boolean = false) {
        updateLiveTransform(touchedGeometry) { _, _ -> newParams }
    }

    fun commitGesture(coalesceKey: String? = null, touchedGeometry: Boolean = false) {
        if (touchedGeometry) userTouchedGeometry = true
        var committedParams: EditParams? = null
        synchronized(historyLock) {
            _screenState.update { cur ->
                if (cur is EditorScreenState.Ready) {
                    committedParams = cur.params
                    history.push(cur.params, coalesceKey)
                    cur.copy(
                        canUndo = history.canUndo,
                        canRedo = history.canRedo
                    ).also {
                        CrashReporter.setCurrentEditParams(it.projectId, cur.params)
                    }
                } else {
                    cur
                }
            }
        }
        val params = committedParams ?: return
        scheduleAutosave(params)
        scheduleThumbnailRender()
        if (touchedGeometry) {
            schedulePresetThumbnails(300L)
        }
    }

    fun applyDiscreteEdit(
        newParams: EditParams,
        touchedGeometry: Boolean = false,
        coalesceKey: String? = null
    ) {
        applyDiscreteTransform(touchedGeometry, coalesceKey) { _, _ -> newParams }
    }

    // --- Atomic single-field intents (Phase 3) ---

    // Crop tab & Preview crop gestures
    private fun applyFrameGeometryChange(
        p: EditParams,
        cur: EditorScreenState.Ready,
        nextAspect: AspectMode,
        nextLandscape: Boolean
    ): EditParams {
        val outSize = GeometryMath.outputSizeForAspect(
            aspectMode = nextAspect,
            screenW = screenSize.width,
            screenH = screenSize.height,
            sourceW = cur.sourceWidth,
            sourceH = cur.sourceHeight,
            rotation90 = p.geometry.rotation90,
            isLandscape = nextLandscape
        )
        val nextGeom = if (!userTouchedGeometry && cur.smartCropEnabled) {
            SmartCropMath.computeSmartCrop(
                sourceW = cur.sourceWidth,
                sourceH = cur.sourceHeight,
                outW = outSize.width,
                outH = outSize.height,
                aspectMode = nextAspect,
                isLandscape = nextLandscape,
                rotation90 = p.geometry.rotation90,
                flipH = p.geometry.flipH,
                faceBoxes = cur.faceBoxes,
                subjectCentroid = cur.subjectCentroid
            )
        } else {
            GeometryMath.constrain(
                p.geometry.copy(aspectMode = nextAspect, isLandscape = nextLandscape),
                cur.sourceWidth,
                cur.sourceHeight,
                outSize.width,
                outSize.height
            )
        }
        return p.withGeometry(nextGeom)
    }

    fun setAspectMode(mode: AspectMode) {
        applyDiscreteTransform(touchedGeometry = false) { p, cur ->
            applyFrameGeometryChange(p, cur, mode, p.geometry.isLandscape)
        }
    }

    fun toggleOrientation() {
        val curReady = _screenState.value as? EditorScreenState.Ready ?: return
        val curMode = curReady.params.geometry.aspectMode
        if (curMode == AspectMode.RATIO_1_1 || curMode == AspectMode.ORIGINAL) return
        applyDiscreteTransform(touchedGeometry = false) { p, cur ->
            val mode = p.geometry.aspectMode
            if (mode == AspectMode.RATIO_1_1 || mode == AspectMode.ORIGINAL) {
                p
            } else {
                applyFrameGeometryChange(p, cur, mode, !p.geometry.isLandscape)
            }
        }
    }

    fun setZoomLive(zoom: Float) {
        updateLiveTransform(touchedGeometry = true) { p, _ ->
            p.withGeometry(p.geometry.copy(zoom = zoom))
        }
    }

    fun setStraightenLive(angle: Float) {
        updateLiveTransform(touchedGeometry = true) { p, _ ->
            p.withGeometry(p.geometry.copy(straighten = angle))
        }
    }

    fun rotate90CW() {
        applyDiscreteTransform(touchedGeometry = true) { p, cur ->
            val outSize = GeometryMath.outputSizeForAspect(
                p.geometry.aspectMode,
                screenSize.width,
                screenSize.height,
                cur.sourceWidth,
                cur.sourceHeight,
                p.geometry.rotation90,
                p.geometry.isLandscape
            )
            val rot = GeometryMath.rotate90CW(
                p.geometry, cur.sourceWidth, cur.sourceHeight, outSize.width, outSize.height
            )
            p.withGeometry(rot)
        }
    }

    fun flipHorizontal() {
        applyDiscreteTransform(touchedGeometry = true) { p, cur ->
            val outSize = GeometryMath.outputSizeForAspect(
                p.geometry.aspectMode,
                screenSize.width,
                screenSize.height,
                cur.sourceWidth,
                cur.sourceHeight,
                p.geometry.rotation90,
                p.geometry.isLandscape
            )
            val flipped = GeometryMath.flipHorizontal(
                p.geometry, cur.sourceWidth, cur.sourceHeight, outSize.width, outSize.height
            )
            p.withGeometry(flipped)
        }
    }

    fun applyCropGestureDeltaLive(
        zoomChange: Float,
        focalX: Float,
        focalY: Float,
        deltaFrameX: Float,
        deltaFrameY: Float
    ) {
        updateLiveTransform(touchedGeometry = true) { p, cur ->
            val outSize = GeometryMath.outputSizeForAspect(
                p.geometry.aspectMode,
                screenSize.width,
                screenSize.height,
                cur.sourceWidth,
                cur.sourceHeight,
                p.geometry.rotation90,
                p.geometry.isLandscape
            )
            var geom = p.geometry
            if (abs(zoomChange - 1f) > 1e-4f) {
                val nextZoom = (geom.zoom * zoomChange).coerceIn(1f, 8f)
                geom = GeometryMath.zoomAtFocalPoint(
                    geom, nextZoom, Vec2(focalX.coerceIn(0f, 1f), focalY.coerceIn(0f, 1f)),
                    cur.sourceWidth, cur.sourceHeight, outSize.width, outSize.height
                )
            }
            if (abs(deltaFrameX) > 1e-6f || abs(deltaFrameY) > 1e-6f) {
                geom = GeometryMath.panByFrameDelta(
                    current = geom,
                    deltaFrameX = deltaFrameX,
                    deltaFrameY = deltaFrameY,
                    sourceW = cur.sourceWidth,
                    sourceH = cur.sourceHeight,
                    outW = outSize.width,
                    outH = outSize.height,
                    allowRubberBand = true
                )
            }
            p.withGeometry(geom)
        }
    }

    fun toggleCropDoubleTapZoom(focalX: Float, focalY: Float) {
        applyDiscreteTransform(touchedGeometry = true) { p, cur ->
            val outSize = GeometryMath.outputSizeForAspect(
                p.geometry.aspectMode,
                screenSize.width,
                screenSize.height,
                cur.sourceWidth,
                cur.sourceHeight,
                p.geometry.rotation90,
                p.geometry.isLandscape
            )
            val minZ = GeometryMath.minZoomForStraighten(
                cur.sourceWidth, cur.sourceHeight, outSize.width, outSize.height,
                p.geometry.rotation90, p.geometry.straighten
            )
            val targetZ = if (p.geometry.zoom > minZ + 0.15f) minZ else max(2f, minZ)
            val nextGeom = GeometryMath.zoomAtFocalPoint(
                p.geometry, targetZ, Vec2(focalX.coerceIn(0f, 1f), focalY.coerceIn(0f, 1f)),
                cur.sourceWidth, cur.sourceHeight, outSize.width, outSize.height
            )
            p.withGeometry(nextGeom)
        }
    }

    // Vignette tab & Preview vignette/blur gestures
    fun toggleVignetteEnabled() {
        applyDiscreteTransform { p, _ ->
            p.withLook(p.look.copy(vignette = p.look.vignette.copy(enabled = !p.look.vignette.enabled)))
        }
    }

    fun toggleVignetteQuick() {
        applyDiscreteTransform { p, _ ->
            val vig = p.look.vignette
            val isActive = vig.enabled && vig.strength > 0
            val nextVig = if (isActive) {
                vig.copy(enabled = false)
            } else {
                val restoreStrength = if (vig.strength > 0) vig.strength else 60
                vig.copy(enabled = true, strength = restoreStrength)
            }
            p.withLook(p.look.copy(vignette = nextVig))
        }
    }

    fun toggleBlurQuick() {
        applyDiscreteTransform { p, _ ->
            val blur = p.look.blur
            val isActive = blur.enabled && blur.amount > 0
            val nextBlur = if (isActive) {
                blur.copy(enabled = false)
            } else {
                val restoreAmount = if (blur.amount > 0) blur.amount else 45
                blur.copy(enabled = true, amount = restoreAmount)
            }
            p.withLook(p.look.copy(blur = nextBlur))
        }
    }

    fun setVignetteShape(shape: com.example.model.VignetteShape) {
        applyDiscreteTransform { p, _ ->
            p.withLook(p.look.copy(vignette = p.look.vignette.copy(shape = shape)))
        }
    }

    private inline fun updateVignetteSlider(
        autoEnable: Boolean,
        crossinline mutate: (VignetteParams) -> VignetteParams
    ) {
        updateLiveTransform { p, _ ->
            val curVig = p.look.vignette
            val updated = mutate(curVig)
            val finalVig = if (autoEnable) {
                updated.copy(
                    enabled = true,
                    strength = if (updated.strength > 0) updated.strength else 60
                )
            } else {
                updated
            }
            p.withLook(p.look.copy(vignette = finalVig))
        }
    }

    fun setVignetteStrengthLive(strength: Int, autoEnable: Boolean = false) {
        updateLiveTransform { p, _ ->
            val clamped = strength.coerceIn(0, 100)
            val curVig = p.look.vignette
            val nextEnabled = if (autoEnable && clamped > 0) true else curVig.enabled
            p.withLook(p.look.copy(vignette = curVig.copy(enabled = nextEnabled, strength = clamped)))
        }
    }

    fun setVignetteSizeLive(size: Int, autoEnable: Boolean = false) {
        updateVignetteSlider(autoEnable) { it.copy(size = size.coerceIn(0, 100)) }
    }

    fun setVignetteFeatherLive(feather: Int, autoEnable: Boolean = false) {
        updateVignetteSlider(autoEnable) { it.copy(feather = feather.coerceIn(0, 100)) }
    }

    fun setVignetteRoundnessLive(roundness: Int, autoEnable: Boolean = false) {
        updateVignetteSlider(autoEnable) { it.copy(roundness = roundness.coerceIn(0, 100)) }
    }

    fun setVignetteStretchLive(stretch: Int, autoEnable: Boolean = false) {
        updateVignetteSlider(autoEnable) { it.copy(stretch = stretch.coerceIn(-100, 100)) }
    }

    fun centerVignette() {
        applyDiscreteTransform { p, _ ->
            p.withLook(p.look.copy(vignette = p.look.vignette.copy(centerX = 0.50f, centerY = 0.50f)))
        }
    }

    fun placeVignetteOnFace() {
        applyDiscreteTransform { p, cur ->
            if (cur.faceBoxes.isEmpty()) return@applyDiscreteTransform p
            val outSize = GeometryMath.outputSizeForAspect(
                p.geometry.aspectMode,
                screenSize.width,
                screenSize.height,
                cur.sourceWidth,
                cur.sourceHeight,
                p.geometry.rotation90,
                p.geometry.isLandscape
            )
            val frameMatrix = GeometryMath.frameToSourceMatrix(
                cur.sourceWidth, cur.sourceHeight, outSize.width, outSize.height, p.geometry
            )
            val minL = cur.faceBoxes.minOf { it.left }
            val minT = cur.faceBoxes.minOf { it.top }
            val maxR = cur.faceBoxes.maxOf { it.right }
            val maxB = cur.faceBoxes.maxOf { it.bottom }
            val faceCenter = runCatching {
                frameMatrix.invert().map((minL + maxR) * 0.5f, (minT + maxB) * 0.5f)
            }.getOrNull() ?: return@applyDiscreteTransform p
            p.withLook(
                p.look.copy(
                    vignette = p.look.vignette.copy(
                        centerX = faceCenter.x.coerceIn(0f, 1f),
                        centerY = faceCenter.y.coerceIn(0f, 1f)
                    )
                )
            )
        }
    }

    fun setVignetteColorDiscrete(argb: Long) {
        applyDiscreteTransform { p, _ ->
            p.withLook(p.look.copy(vignette = p.look.vignette.copy(colorArgb = argb)))
        }
    }

    fun setVignetteColorLive(argb: Long, autoEnable: Boolean = false) {
        updateLiveTransform { p, _ ->
            val curVig = p.look.vignette
            val finalVig = if (autoEnable && !curVig.enabled) {
                curVig.copy(
                    colorArgb = argb,
                    enabled = true,
                    strength = if (curVig.strength > 0) curVig.strength else 60
                )
            } else {
                curVig.copy(colorArgb = argb)
            }
            p.withLook(p.look.copy(vignette = finalVig))
        }
    }

    fun applyVignetteBlurGestureDeltaLive(
        panFrameX: Float,
        panFrameY: Float,
        sizeDelta: Int,
        useBlurSize: Boolean
    ) {
        updateLiveTransform { p, _ ->
            var look = p.look
            if (abs(panFrameX) > 1e-6f || abs(panFrameY) > 1e-6f) {
                val newCx = (look.vignette.centerX + panFrameX).coerceIn(0f, 1f)
                val newCy = (look.vignette.centerY + panFrameY).coerceIn(0f, 1f)
                look = look.copy(vignette = look.vignette.copy(centerX = newCx, centerY = newCy))
            }
            if (sizeDelta != 0) {
                look = if (useBlurSize && !look.blur.linked) {
                    look.copy(blur = look.blur.copy(size = (look.blur.size + sizeDelta).coerceIn(0, 100)))
                } else {
                    look.copy(vignette = look.vignette.copy(size = (look.vignette.size + sizeDelta).coerceIn(0, 100)))
                }
            }
            p.withLook(look)
        }
    }

    // Blur tab
    private inline fun updateBlurSlider(
        autoEnable: Boolean,
        crossinline mutate: (BlurParams) -> BlurParams
    ) {
        updateLiveTransform { p, _ ->
            val curBlur = p.look.blur
            val updated = mutate(curBlur)
            val finalBlur = if (autoEnable) {
                updated.copy(
                    enabled = true,
                    amount = if (updated.amount > 0) updated.amount else 45
                )
            } else {
                updated
            }
            p.withLook(p.look.copy(blur = finalBlur))
        }
    }

    fun setBlurAmountLive(amount: Int, autoEnable: Boolean = false) {
        updateLiveTransform { p, _ ->
            val clamped = amount.coerceIn(0, 100)
            val curBlur = p.look.blur
            val nextEnabled = if (autoEnable && clamped > 0) true else curBlur.enabled
            p.withLook(p.look.copy(blur = curBlur.copy(enabled = nextEnabled, amount = clamped)))
        }
    }

    fun setBlurLinked(linked: Boolean) {
        applyDiscreteTransform { p, _ ->
            p.withLook(p.look.copy(blur = p.look.blur.copy(linked = linked)))
        }
    }

    fun setBlurSizeLive(size: Int, autoEnable: Boolean = false) {
        updateBlurSlider(autoEnable) { it.copy(size = size.coerceIn(0, 100)) }
    }

    fun setBlurFeatherLive(feather: Int, autoEnable: Boolean = false) {
        updateBlurSlider(autoEnable) { it.copy(feather = feather.coerceIn(0, 100)) }
    }

    // Adjust tab
    fun setBrightnessLive(brightness: Int, target: AdjustTarget = AdjustTarget.IMAGE) {
        updateLiveTransform { p, _ ->
            val clamped = brightness.coerceIn(-100, 100)
            p.withLook(p.look.copy(adjust = p.look.adjust.updateTarget(target) { it.copy(brightness = clamped) }))
        }
    }

    fun setContrastLive(contrast: Int, target: AdjustTarget = AdjustTarget.IMAGE) {
        updateLiveTransform { p, _ ->
            val clamped = contrast.coerceIn(-100, 100)
            p.withLook(p.look.copy(adjust = p.look.adjust.updateTarget(target) { it.copy(contrast = clamped) }))
        }
    }

    fun setShadowsLive(shadows: Int, target: AdjustTarget = AdjustTarget.IMAGE) {
        updateLiveTransform { p, _ ->
            val clamped = shadows.coerceIn(-100, 100)
            p.withLook(p.look.copy(adjust = p.look.adjust.updateTarget(target) { it.copy(shadows = clamped) }))
        }
    }

    fun setHighlightsLive(highlights: Int, target: AdjustTarget = AdjustTarget.IMAGE) {
        updateLiveTransform { p, _ ->
            val clamped = highlights.coerceIn(-100, 100)
            p.withLook(p.look.copy(adjust = p.look.adjust.updateTarget(target) { it.copy(highlights = clamped) }))
        }
    }

    fun setSaturationLive(saturation: Int, target: AdjustTarget = AdjustTarget.IMAGE) {
        updateLiveTransform { p, _ ->
            val clamped = saturation.coerceIn(-100, 100)
            p.withLook(p.look.copy(adjust = p.look.adjust.updateTarget(target) { it.copy(saturation = clamped) }))
        }
    }

    fun setWarmthLive(warmth: Int, target: AdjustTarget = AdjustTarget.IMAGE) {
        updateLiveTransform { p, _ ->
            val clamped = warmth.coerceIn(-100, 100)
            p.withLook(p.look.copy(adjust = p.look.adjust.updateTarget(target) { it.copy(warmth = clamped) }))
        }
    }

    fun resetAdjustTarget(target: AdjustTarget) {
        applyDiscreteTransform { p, _ ->
            if (p.look.adjust.forTarget(target).isNeutral()) {
                p
            } else {
                p.withLook(p.look.copy(adjust = p.look.adjust.withTarget(target, ToneAdjust.NEUTRAL)))
            }
        }
    }

    // Subject / Background / Edge
    fun setProtectVignette(protect: Boolean) {
        applyDiscreteTransform { p, _ ->
            p.withLook(p.look.copy(subject = p.look.subject.copy(protectVignette = protect)))
        }
    }

    fun setProtectBlur(protect: Boolean) {
        applyDiscreteTransform { p, _ ->
            p.withLook(p.look.copy(subject = p.look.subject.copy(protectBlur = protect)))
        }
    }

    fun setVignetteProtectionLive(protection: Int) {
        updateLiveTransform { p, _ ->
            p.withLook(p.look.copy(subject = p.look.subject.copy(vignetteProtection = protection.coerceIn(0, 100))))
        }
    }

    fun setBlurProtectionLive(protection: Int) {
        updateLiveTransform { p, _ ->
            p.withLook(p.look.copy(subject = p.look.subject.copy(blurProtection = protection.coerceIn(0, 100))))
        }
    }

    fun setBgFillColorDiscrete(argb: Long?) {
        applyDiscreteTransform { p, _ ->
            p.withLook(p.look.copy(subject = p.look.subject.copy(bgFillColorArgb = argb)))
        }
    }

    fun setBgFillColorLive(argb: Long) {
        updateLiveTransform { p, _ ->
            p.withLook(p.look.copy(subject = p.look.subject.copy(bgFillColorArgb = argb)))
        }
    }

    fun setEdgeShiftLive(edgeShift: Int) {
        updateLiveTransform { p, _ ->
            p.withLook(p.look.copy(subject = p.look.subject.copy(edgeShift = edgeShift.coerceIn(-100, 100))))
        }
    }

    fun setEdgeSoftnessLive(edgeSoftness: Int) {
        updateLiveTransform { p, _ ->
            p.withLook(p.look.copy(subject = p.look.subject.copy(edgeSoftness = edgeSoftness.coerceIn(0, 100))))
        }
    }

    fun setEdgeCleanupLive(edgeCleanup: Int) {
        updateLiveTransform { p, _ ->
            p.withLook(p.look.copy(subject = p.look.subject.copy(edgeCleanup = edgeCleanup.coerceIn(0, 100))))
        }
    }

    fun undo() {
        var before: EditParams? = null
        var prev: EditParams? = null
        synchronized(historyLock) {
            val cur = _screenState.value as? EditorScreenState.Ready ?: return
            before = cur.params
            val p = history.undo() ?: return
            val restored = p.copy(myEditLook = cur.params.myEditLook)
            prev = restored
            _screenState.update { state ->
                if (state is EditorScreenState.Ready) {
                    val preset = state.presets.firstOrNull { it.id == state.activePresetId }
                    val updatedLastLook = if (preset != null && restored.look.approxEquals(preset.look.scaledByIntensity(restored.presetIntensity))) {
                        activeLastPresetLook = restored.look
                        restored.look
                    } else {
                        state.lastAppliedPresetLook
                    }
                    state.copy(
                        params = restored,
                        lastAppliedPresetLook = updatedLastLook,
                        canUndo = history.canUndo,
                        canRedo = history.canRedo
                    ).also {
                        CrashReporter.setCurrentEditParams(it.projectId, restored)
                    }
                } else state
            }
        }
        val b = before ?: return
        val p = prev ?: return
        val geomChanged = p.geometry != b.geometry
        val edgeChanged = p.look.subject.edgeSoftness != b.look.subject.edgeSoftness ||
            p.look.subject.edgeShift != b.look.subject.edgeShift
        scheduleBlurIfNeeded(p)
        scheduleBgColorIfNeeded(p)
        if (edgeChanged) scheduleMaskRefine(p.look.subject.edgeSoftness, p.look.subject.edgeShift)
        scheduleAutosave(p)
        scheduleThumbnailRender()
        if (geomChanged) schedulePresetThumbnails(300L)
    }

    fun redo() {
        var before: EditParams? = null
        var next: EditParams? = null
        synchronized(historyLock) {
            val cur = _screenState.value as? EditorScreenState.Ready ?: return
            before = cur.params
            val n = history.redo() ?: return
            val restored = n.copy(myEditLook = cur.params.myEditLook)
            next = restored
            _screenState.update { state ->
                if (state is EditorScreenState.Ready) {
                    val preset = state.presets.firstOrNull { it.id == state.activePresetId }
                    val updatedLastLook = if (preset != null && restored.look.approxEquals(preset.look.scaledByIntensity(restored.presetIntensity))) {
                        activeLastPresetLook = restored.look
                        restored.look
                    } else {
                        state.lastAppliedPresetLook
                    }
                    state.copy(
                        params = restored,
                        lastAppliedPresetLook = updatedLastLook,
                        canUndo = history.canUndo,
                        canRedo = history.canRedo
                    ).also {
                        CrashReporter.setCurrentEditParams(it.projectId, restored)
                    }
                } else state
            }
        }
        val b = before ?: return
        val n = next ?: return
        val geomChanged = n.geometry != b.geometry
        val edgeChanged = n.look.subject.edgeSoftness != b.look.subject.edgeSoftness ||
            n.look.subject.edgeShift != b.look.subject.edgeShift
        scheduleBlurIfNeeded(n)
        scheduleBgColorIfNeeded(n)
        if (edgeChanged) scheduleMaskRefine(n.look.subject.edgeSoftness, n.look.subject.edgeShift)
        scheduleAutosave(n)
        scheduleThumbnailRender()
        if (geomChanged) schedulePresetThumbnails(300L)
    }

    fun applySmartFit() {
        userTouchedGeometry = false
        applyDiscreteTransform(touchedGeometry = false) { p, cur ->
            val outSize = GeometryMath.outputSizeForAspect(
                p.geometry.aspectMode,
                screenSize.width,
                screenSize.height,
                cur.sourceWidth,
                cur.sourceHeight,
                p.geometry.rotation90,
                p.geometry.isLandscape
            )
            val smart = SmartCropMath.computeSmartCrop(
                sourceW = cur.sourceWidth,
                sourceH = cur.sourceHeight,
                outW = outSize.width,
                outH = outSize.height,
                aspectMode = p.geometry.aspectMode,
                isLandscape = p.geometry.isLandscape,
                rotation90 = p.geometry.rotation90,
                flipH = p.geometry.flipH,
                faceBoxes = cur.faceBoxes,
                subjectCentroid = cur.subjectCentroid
            )
            p.withGeometry(smart)
        }
    }

    fun centerCrop() {
        applyDiscreteTransform(touchedGeometry = true) { p, _ ->
            p.withGeometry(p.geometry.copy(panX = 0f, panY = 0f))
        }
    }

    fun resetAll() {
        if (!settingsLoaded) {
            viewModelScope.launch {
                val resolved = mergeLoadedSettings(settingsRepo.currentSettings())
                applyResetAll(resolved)
            }
            return
        }
        val snapshot = synchronized(settingsLock) { latestSettings }
        applyResetAll(snapshot)
    }

    private fun applyResetAll(s: com.example.data.AppSettings) {
        val resetLook = if (s.autoLookOnImport) s.defaultLook else Look.NEUTRAL
        var appliedParams: EditParams? = null
        synchronized(historyLock) {
            _screenState.update { cur ->
                if (cur is EditorScreenState.Ready) {
                    activeLastPresetLook = resetLook
                    val resetOut = GeometryMath.outputSizeForAspect(
                        AspectMode.RATIO_9_20,
                        screenSize.width,
                        screenSize.height,
                        cur.sourceWidth,
                        cur.sourceHeight,
                        0,
                        false
                    )
                    val newGeom = GeometryMath.constrain(
                        Geometry(),
                        cur.sourceWidth,
                        cur.sourceHeight,
                        resetOut.width,
                        resetOut.height
                    )
                    val newParams = EditParams(
                        geometry = newGeom,
                        look = resetLook,
                        myEditLook = cur.params.myEditLook
                    )
                    appliedParams = newParams
                    history.push(newParams)
                    val matched = cur.presets.firstOrNull { it.look.approxEquals(resetLook) }
                    cur.copy(
                        params = newParams,
                        lastAppliedPresetLook = resetLook,
                        activePresetId = matched?.id,
                        canUndo = history.canUndo,
                        canRedo = history.canRedo
                    ).also {
                        CrashReporter.setCurrentEditParams(it.projectId, newParams)
                    }
                } else cur
            }
        }
        val newParams = appliedParams ?: return
        scheduleBlurIfNeeded(newParams)
        scheduleBgColorIfNeeded(newParams)
        scheduleMaskRefine(newParams.look.subject.edgeSoftness, newParams.look.subject.edgeShift)
        scheduleAutosave(newParams)
        scheduleThumbnailRender()
        schedulePresetThumbnails(300L)
    }

    fun applyPreset(preset: Preset) {
        var appliedParams: EditParams? = null
        synchronized(historyLock) {
            _screenState.update { cur ->
                if (cur is EditorScreenState.Ready) {
                    activeLastPresetLook = preset.look
                    val newParams = cur.params.copy(look = preset.look, presetIntensity = 100)
                    appliedParams = newParams
                    history.push(newParams)
                    cur.copy(
                        params = newParams,
                        lastAppliedPresetLook = preset.look,
                        activePresetId = preset.id,
                        canUndo = history.canUndo,
                        canRedo = history.canRedo
                    ).also {
                        CrashReporter.setCurrentEditParams(it.projectId, newParams)
                    }
                } else cur
            }
        }
        val newParams = appliedParams ?: return
        val meta = currentMeta?.copy(appliedPresetId = preset.id)
        if (meta != null) {
            currentMeta = meta
            metaSaveJob?.cancel()
            metaSaveJob = viewModelScope.launch { projectRepo.saveMeta(projectId, meta) }
        }
        scheduleBlurIfNeeded(newParams)
        scheduleBgColorIfNeeded(newParams)
        scheduleMaskRefine(newParams.look.subject.edgeSoftness, newParams.look.subject.edgeShift)
        scheduleAutosave(newParams)
        scheduleThumbnailRender()
    }

    fun setPresetIntensityLive(intensity: Int) {
        val clamped = intensity.coerceIn(0, 100)
        var appliedParams: EditParams? = null
        synchronized(historyLock) {
            _screenState.update { cur ->
                if (cur is EditorScreenState.Ready) {
                    val preset = cur.presets.firstOrNull { it.id == cur.activePresetId } ?: return@update cur
                    if (preset.id == BuiltInPresets.NONE.id) return@update cur
                    if (preset.look.subject.bgFillColorArgb != null) return@update cur
                    val expectedCurrent = preset.look.scaledByIntensity(cur.params.presetIntensity)
                    if (!cur.params.look.approxEquals(expectedCurrent)) return@update cur
                    val scaledLook = preset.look.scaledByIntensity(clamped)
                    activeLastPresetLook = scaledLook
                    val newParams = cur.params.copy(look = scaledLook, presetIntensity = clamped)
                    appliedParams = newParams
                    cur.copy(
                        params = newParams,
                        lastAppliedPresetLook = scaledLook
                    ).also {
                        CrashReporter.setCurrentEditParams(it.projectId, newParams)
                    }
                } else cur
            }
        }
        val newParams = appliedParams ?: return
        scheduleBlurIfNeeded(newParams)
        scheduleBgColorIfNeeded(newParams)
        scheduleAutosave(newParams)
        scheduleThumbnailRender()
    }

    fun applyMyEdit() {
        var appliedParams: EditParams? = null
        synchronized(historyLock) {
            _screenState.update { cur ->
                if (cur is EditorScreenState.Ready) {
                    val savedLook = cur.params.myEditLook ?: return@update cur
                    activeLastPresetLook = savedLook
                    val newParams = cur.params.copy(look = savedLook, presetIntensity = 100)
                    appliedParams = newParams
                    history.push(newParams)
                    cur.copy(
                        params = newParams,
                        lastAppliedPresetLook = savedLook,
                        activePresetId = null,
                        canUndo = history.canUndo,
                        canRedo = history.canRedo
                    ).also {
                        CrashReporter.setCurrentEditParams(it.projectId, newParams)
                    }
                } else cur
            }
        }
        val newParams = appliedParams ?: return
        val meta = currentMeta?.copy(appliedPresetId = null)
        if (meta != null) {
            currentMeta = meta
            metaSaveJob?.cancel()
            metaSaveJob = viewModelScope.launch { projectRepo.saveMeta(projectId, meta) }
        }
        scheduleBlurIfNeeded(newParams)
        scheduleBgColorIfNeeded(newParams)
        scheduleMaskRefine(newParams.look.subject.edgeSoftness, newParams.look.subject.edgeShift)
        scheduleAutosave(newParams)
        scheduleThumbnailRender()
    }

    fun saveCurrentAsPreset(name: String) {
        val ready = _screenState.value as? EditorScreenState.Ready ?: return
        viewModelScope.launch {
            val saved = projectRepo.saveUserPreset(name, ready.params.look)
            val all = projectRepo.getAllPresets()
            activeLastPresetLook = saved.look
            updateReadyState {
                it.copy(
                    params = it.params.copy(presetIntensity = 100),
                    presets = all,
                    activePresetId = saved.id,
                    lastAppliedPresetLook = saved.look
                )
            }
            _snackbarMessage.value = "Saved preset \"$name\""
            schedulePresetThumbnails(0L)
        }
    }

    fun renamePreset(presetId: String, newName: String) {
        viewModelScope.launch {
            projectRepo.renameUserPreset(presetId, newName)
            val all = projectRepo.getAllPresets()
            updateReadyState { it.copy(presets = all) }
        }
    }

    fun deletePreset(presetId: String) {
        viewModelScope.launch {
            projectRepo.deleteUserPreset(presetId)
            val all = projectRepo.getAllPresets()
            updateReadyState {
                it.copy(
                    presets = all,
                    activePresetId = if (it.activePresetId == presetId) null else it.activePresetId
                )
            }
        }
    }

    fun setAsDefaultLook(name: String, look: Look) {
        val seq = synchronized(settingsLock) {
            pendingDefaultLook = name to look
            latestSettings = latestSettings.copy(defaultLook = look, defaultLookName = name)
            ++pendingDefaultLookSeq
        }
        viewModelScope.launch {
            try {
                settingsRepo.setDefaultLook(name, look)
                _snackbarMessage.value = "Default Look updated"
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                synchronized(settingsLock) {
                    if (pendingDefaultLookSeq == seq) {
                        pendingDefaultLook = null
                    }
                }
                val fresh = runCatching { settingsRepo.currentSettings() }.getOrNull()
                if (fresh != null) {
                    mergeLoadedSettings(fresh)
                }
                throw t
            }
        }
    }

    fun refreshPresets() {
        val ready = _screenState.value as? EditorScreenState.Ready ?: return
        viewModelScope.launch {
            val all = projectRepo.getAllPresets()
            if (all != ready.presets) {
                updateReadyState { it.copy(presets = all) }
                schedulePresetThumbnails(50L)
            }
        }
    }

    fun preparePresetShare(
        name: String,
        look: Look,
        saveAsUserPreset: Boolean,
        onReady: (String, File) -> Unit
    ) {
        val trimmed = name.trim().ifEmpty { getApplication<Application>().getString(R.string.shared_preset_default_name) }
        viewModelScope.launch {
            try {
                val shareFile = projectRepo.exportSharedPresetFile(trimmed, look)
                if (saveAsUserPreset) {
                    val saved = projectRepo.saveUserPreset(trimmed, look)
                    val all = projectRepo.getAllPresets()
                    activeLastPresetLook = saved.look
                    updateReadyState { cur ->
                        cur.copy(
                            presets = all,
                            activePresetId = saved.id,
                            lastAppliedPresetLook = saved.look
                        )
                    }
                    val meta = currentMeta?.copy(appliedPresetId = saved.id)
                    if (meta != null) {
                        currentMeta = meta
                        projectRepo.saveMeta(projectId, meta)
                    }
                    schedulePresetThumbnails(0L)
                }
                onReady(trimmed, shareFile)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                _snackbarMessage.value = getApplication<Application>().getString(R.string.preset_share_failed)
            }
        }
    }

    fun importPresetFromUri(uri: Uri) {
        viewModelScope.launch {
            try {
                val imported = projectRepo.importPresetFromUri(uri)
                onExternalPresetImported(imported)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                _snackbarMessage.value = getApplication<Application>().getString(R.string.preset_import_failed)
            }
        }
    }

    private suspend fun onExternalPresetImported(imported: Preset) {
        if (_screenState.value !is EditorScreenState.Ready) return
        val all = projectRepo.getAllPresets()
        updateReadyState { it.copy(presets = all) }
        applyPreset(imported)
        schedulePresetThumbnails(0L)
        _snackbarMessage.value = getApplication<Application>().getString(R.string.preset_imported, imported.name)
    }

    fun openFullscreenPreview() {
        val ready = _screenState.value as? EditorScreenState.Ready ?: return
        if (ready.isRenderingFullscreen || ready.fullscreenBitmap != null) return
        val tex = _textures.value ?: return
        updateReadyState { it.copy(isRenderingFullscreen = true) }
        viewModelScope.launch {
            try {
                val outSize = GeometryMath.outputSizeForAspect(
                    ready.params.geometry.aspectMode,
                    screenSize.width,
                    screenSize.height,
                    ready.sourceWidth,
                    ready.sourceHeight,
                    ready.params.geometry.rotation90,
                    ready.params.geometry.isLandscape
                )
                val maskMat = GeometryMath.frameToSourceMatrix(
                    tex.sourceBitmap.width,
                    tex.sourceBitmap.height,
                    outSize.width,
                    outSize.height,
                    ready.params.geometry
                )
                val rendered = OffscreenRenderQueue.render(
                    kind = RenderKind.FULLSCREEN,
                    outW = outSize.width,
                    outH = outSize.height,
                    sourceBitmap = tex.sourceBitmap,
                    blurredBitmap = tex.blurredBitmap,
                    maskBitmap = tex.maskBitmap,
                    bgColorBitmap = tex.bgColorBitmap,
                    params = ready.params,
                    sourceMatrix = maskMat,
                    maskMatrix = maskMat,
                    ditherEnabled = true
                )
                val renderedOrig = if (ready.params.look.approxEquals(Look.NEUTRAL)) {
                    rendered
                } else {
                    OffscreenRenderQueue.render(
                        kind = RenderKind.FULLSCREEN,
                        requestKey = "FULLSCREEN_ORIGINAL",
                        outW = outSize.width,
                        outH = outSize.height,
                        sourceBitmap = tex.sourceBitmap,
                        blurredBitmap = null,
                        maskBitmap = tex.maskBitmap,
                        bgColorBitmap = null,
                        params = ready.params.withLook(Look.NEUTRAL),
                        sourceMatrix = maskMat,
                        maskMatrix = maskMat,
                        ditherEnabled = true
                    )
                }
                updateReadyState {
                    it.copy(
                        fullscreenBitmap = rendered,
                        fullscreenOriginalBitmap = renderedOrig,
                        isRenderingFullscreen = false
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                updateReadyState { it.copy(isRenderingFullscreen = false) }
                _snackbarMessage.value = t.message ?: "Could not render fullscreen preview."
            }
        }
    }

    fun closeFullscreenPreview() {
        updateReadyState {
            it.copy(
                fullscreenBitmap = null,
                fullscreenOriginalBitmap = null,
                isRenderingFullscreen = false
            )
        }
    }

    fun setWallpaper(whichFlags: Int, label: String) {
        val project = loadedProject ?: return
        val ready = _screenState.value as? EditorScreenState.Ready ?: return
        if (!GeometryMath.canSetAsWallpaper(
                ready.params.geometry,
                screenSize.width,
                screenSize.height,
                ready.sourceWidth,
                ready.sourceHeight
            )
        ) return
        if (_exportState.value is ExportUiState.Exporting) return

        exportJob = viewModelScope.launch {
            _exportState.value = ExportUiState.Exporting(showProgress = false)
            val progressTimer = launch {
                delay(300L)
                if (_exportState.value is ExportUiState.Exporting) {
                    _exportState.value = ExportUiState.Exporting(showProgress = true)
                }
            }
            var exported: Bitmap? = null
            try {
                exported = WallpaperExporter.renderWallpaperBitmap(
                    project = project,
                    params = ready.params,
                    screenSize = screenSize,
                    maskBitmap = _textures.value?.maskBitmap
                )
                WallpaperExporter.setWallpaper(getApplication(), exported, whichFlags)
                progressTimer.cancel()
                _exportState.value = ExportUiState.Success(label)
            } catch (ce: CancellationException) {
                progressTimer.cancel()
                throw ce
            } catch (t: Throwable) {
                progressTimer.cancel()
                _exportState.value = ExportUiState.Failure("Could not set wallpaper: ${t.message ?: "Unknown error"}")
            } finally {
                progressTimer.cancel()
                exported?.recycle()
            }
        }
    }

    fun saveToGallery() {
        val project = loadedProject ?: return
        val ready = _screenState.value as? EditorScreenState.Ready ?: return
        if (_exportState.value is ExportUiState.Exporting) return

        exportJob = viewModelScope.launch {
            _exportState.value = ExportUiState.Exporting(showProgress = false)
            val progressTimer = launch {
                delay(300L)
                if (_exportState.value is ExportUiState.Exporting) {
                    _exportState.value = ExportUiState.Exporting(showProgress = true)
                }
            }
            try {
                val res = WallpaperExporter.exportProjectToGallery(
                    context = getApplication(),
                    project = project,
                    params = ready.params,
                    screenSize = screenSize,
                    maskBitmap = _textures.value?.maskBitmap,
                    format = ready.exportFormat
                )
                progressTimer.cancel()
                _exportState.value = ExportUiState.Success("Saved to Pictures/Duskframe", res.uri)
            } catch (ce: CancellationException) {
                progressTimer.cancel()
                throw ce
            } catch (t: Throwable) {
                progressTimer.cancel()
                _exportState.value = ExportUiState.Failure("Could not save image: ${t.message ?: "Storage error"}")
            } finally {
                progressTimer.cancel()
            }
        }
    }

    fun shareExportedImage(onReady: (File, String) -> Unit) {
        val project = loadedProject ?: return
        val ready = _screenState.value as? EditorScreenState.Ready ?: return
        if (_exportState.value is ExportUiState.Exporting) return

        exportJob = viewModelScope.launch {
            _exportState.value = ExportUiState.Exporting(showProgress = false)
            val progressTimer = launch {
                delay(300L)
                if (_exportState.value is ExportUiState.Exporting) {
                    _exportState.value = ExportUiState.Exporting(showProgress = true)
                }
            }
            var exported: Bitmap? = null
            try {
                exported = WallpaperExporter.renderExportBitmap(
                    project = project,
                    params = ready.params,
                    screenSize = screenSize,
                    maskBitmap = _textures.value?.maskBitmap
                )
                val resolvedFormat = WallpaperExporter.resolveFormat(ready.exportFormat, project.sourceFile)
                val (outFile, mime) = prepareSharedImageTarget(
                    cacheDir = getApplication<Application>().cacheDir,
                    format = resolvedFormat
                )
                WallpaperExporter.writeBitmapToFile(exported, outFile, resolvedFormat)
                progressTimer.cancel()
                _exportState.value = ExportUiState.Idle
                onReady(outFile, mime)
            } catch (ce: CancellationException) {
                progressTimer.cancel()
                throw ce
            } catch (t: Throwable) {
                progressTimer.cancel()
                _exportState.value = ExportUiState.Failure(
                    getApplication<Application>().getString(
                        R.string.share_image_failed,
                        t.message ?: "Unknown error"
                    )
                )
            } finally {
                progressTimer.cancel()
                exported?.recycle()
            }
        }
    }

    fun consumeExportState() {
        _exportState.value = ExportUiState.Idle
    }

    fun consumeSnackbar() {
        _snackbarMessage.value = null
    }

    private suspend fun renderAndSaveProjectThumbnail(ready: EditorScreenState.Ready, tex: PreviewTextures) {
        val outSize = GeometryMath.outputSizeForAspect(
            ready.params.geometry.aspectMode,
            screenSize.width,
            screenSize.height,
            ready.sourceWidth,
            ready.sourceHeight,
            ready.params.geometry.rotation90,
            ready.params.geometry.isLandscape
        )
        val thumbScale = 360f / max(outSize.width, outSize.height).toFloat().coerceAtLeast(1f)
        val thumbW = (outSize.width * thumbScale).roundToInt().coerceAtLeast(32)
        val thumbH = (outSize.height * thumbScale).roundToInt().coerceAtLeast(32)
        val mat = GeometryMath.frameToSourceMatrix(
            tex.sourceBitmap.width,
            tex.sourceBitmap.height,
            thumbW,
            thumbH,
            ready.params.geometry
        )
        runCatching {
            val thumbBmp = OffscreenRenderQueue.render(
                kind = RenderKind.THUMBNAIL,
                outW = thumbW,
                outH = thumbH,
                sourceBitmap = tex.sourceBitmap,
                blurredBitmap = tex.blurredBitmap,
                maskBitmap = tex.maskBitmap,
                bgColorBitmap = tex.bgColorBitmap,
                params = ready.params,
                sourceMatrix = mat,
                maskMatrix = mat,
                ditherEnabled = false
            )
            projectRepo.saveThumbBitmap(projectId, thumbBmp)
            thumbBmp.recycle()
        }
    }

    @Volatile
    internal var lastSaveJob: Job? = null

    private suspend fun persistProjectState(
        seq: Long,
        params: EditParams,
        maskBmp: Bitmap?,
        meta: ProjectMeta?
    ): Boolean {
        val latestSeq = saveSeqFor(projectId)
        return saveMutexFor(projectId).withLock {
            if (seq < latestSeq.get()) return@withLock false
            projectRepo.saveParams(projectId, params)
            if (maskDirty && maskBmp != null && !maskBmp.isRecycled) {
                projectRepo.saveMaskBitmap(projectId, maskBmp)
                maskDirty = false
            }
            val effectiveMeta = meta ?: currentMeta?.copy(updatedAt = System.currentTimeMillis())?.also {
                currentMeta = it
            }
            if (effectiveMeta != null) {
                projectRepo.saveMeta(projectId, effectiveMeta)
            }
            true
        }
    }

    fun saveNow() {
        val ready = _screenState.value as? EditorScreenState.Ready ?: return
        val tex = _textures.value ?: return
        autosaveJob?.cancel()
        metaSaveJob?.cancel()
        thumbJob?.cancel()
        val seq = saveSeqFor(projectId).incrementAndGet()
        val paramsSnapshot = ready.params
        val metaSnapshot = currentMeta?.copy(updatedAt = System.currentTimeMillis())
        if (metaSnapshot != null) currentMeta = metaSnapshot
        lastQueuedParams = paramsSnapshot
        lastSaveJob = saveScope.launch {
            persistProjectState(
                seq = seq,
                params = paramsSnapshot,
                maskBmp = tex.maskBitmap,
                meta = metaSnapshot
            )
            if (seq == saveSeqFor(projectId).get()) {
                renderAndSaveProjectThumbnail(ready, tex)
            }
        }
    }

    override fun onCleared() {
        val ready = _screenState.value as? EditorScreenState.Ready
        if (ready != null && (ready.params != lastQueuedParams || maskDirty || autosaveJob?.isActive == true)) {
            saveNow()
        }
        super.onCleared()
        exportJob?.cancel()
        OffscreenRenderQueue.cancelKind(RenderKind.EXPORT.name)
        CrashReporter.setCurrentEditParams(null, null)
    }

    private fun constrainParams(params: EditParams, ready: EditorScreenState.Ready): EditParams {
        val outSize = GeometryMath.outputSizeForAspect(
            params.geometry.aspectMode,
            screenSize.width,
            screenSize.height,
            ready.sourceWidth,
            ready.sourceHeight,
            params.geometry.rotation90,
            params.geometry.isLandscape
        )
        val geom = GeometryMath.constrain(
            params.geometry,
            ready.sourceWidth,
            ready.sourceHeight,
            outSize.width,
            outSize.height
        )
        return params.copy(geometry = geom)
    }

    private fun scheduleBlurIfNeeded(params: EditParams) {
        val tex = _textures.value ?: return
        val ready = _screenState.value as? EditorScreenState.Ready ?: return
        if (!params.look.blur.enabled || params.look.blur.amount <= 0) {
            val gen = blurRequestGeneration.incrementAndGet()
            blurRequests.value = null
            completedBlurGeneration.set(gen)
            pendingWorkCounter.update { it + 1 }
            return
        }
        val outSize = GeometryMath.outputSizeForAspect(
            params.geometry.aspectMode,
            screenSize.width,
            screenSize.height,
            ready.sourceWidth,
            ready.sourceHeight,
            params.geometry.rotation90,
            params.geometry.isLandscape
        )
        val radiusSrcPx = SourceBlurEngine.computeRadiusSourcePx(
            sourceW = tex.sourceBitmap.width,
            sourceH = tex.sourceBitmap.height,
            outW = outSize.width,
            outH = outSize.height,
            params = params
        )
        val key = SourceBlurEngine.BlurKey(
            radiusSourcePx = radiusSrcPx,
            protectBlur = params.look.subject.protectBlur,
            maskVersion = tex.maskVersion
        )
        if (!key.needsRecompute(lastBlurKeyRef.get(), params.look.blur.amount)) {
            // Cancel any pending stale in-flight request that hasn't committed yet
            val gen = blurRequestGeneration.incrementAndGet()
            blurRequests.value = null
            completedBlurGeneration.set(gen)
            pendingWorkCounter.update { it + 1 }
            return
        }
        val gen = blurRequestGeneration.incrementAndGet()
        blurRequests.value = BlurRequest(
            generation = gen,
            sourceBitmap = tex.sourceBitmap,
            maskBitmap = tex.maskBitmap,
            key = key,
            amount = params.look.blur.amount
        )
    }

    private suspend fun processBlurRequest(req: BlurRequest) {
        SweepJobTracker.trackSuspend("editor.blurRecompute", "blurMaskDispatcher") {
            try {
                kotlin.coroutines.coroutineContext.ensureActive()
                if (req.generation != blurRequestGeneration.get()) return@trackSuspend
                if (!req.key.needsRecompute(lastBlurKeyRef.get(), req.amount)) return@trackSuspend
                val blurred = SourceBlurEngine.computeBlurredBitmap(
                    source = req.sourceBitmap,
                    mask = req.maskBitmap,
                    radiusSourcePx = req.key.radiusSourcePx,
                    protectBlur = req.key.protectBlur,
                    dispatcher = blurMaskDispatcher
                )
                kotlin.coroutines.coroutineContext.ensureActive()
                if (req.generation == blurRequestGeneration.get()) {
                    lastBlurKeyRef.set(req.key)
                    _textures.update { latest ->
                        latest?.copy(blurredBitmap = blurred)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                completedBlurGeneration.updateAndGet { cur -> maxOf(cur, req.generation) }
                pendingWorkCounter.update { it + 1 }
            }
        }
    }

    private suspend fun curBgBitmapIfNeeded(
        sourceBitmap: Bitmap,
        maskBitmap: Bitmap,
        params: EditParams?,
        dispatcher: kotlinx.coroutines.CoroutineDispatcher = blurMaskDispatcher
    ): Bitmap? {
        if (params == null || !SubjectCompositeMath.hasBackgroundEdit(params.look) || params.look.subject.edgeCleanup <= 0) {
            return null
        }
        return SourceBlurEngine.computeBackgroundColorBitmap(sourceBitmap, maskBitmap, dispatcher = dispatcher)
    }

    private fun scheduleBgColorIfNeeded(params: EditParams) {
        val tex = _textures.value ?: return
        val mask = tex.maskBitmap ?: return
        if (tex.bgColorBitmap != null) return
        if (!SubjectCompositeMath.hasBackgroundEdit(params.look) || params.look.subject.edgeCleanup <= 0) return
        val gen = bgColorGeneration.incrementAndGet()
        bgColorJob?.cancel()
        bgColorJob = viewModelScope.launch(blurMaskDispatcher) {
            SweepJobTracker.trackSuspend("editor.bgColor", "blurMaskDispatcher") {
                try {
                    val bgBmp = SourceBlurEngine.computeBackgroundColorBitmap(
                        tex.sourceBitmap,
                        mask,
                        dispatcher = blurMaskDispatcher
                    )
                    if (gen == bgColorGeneration.get()) {
                        _textures.update { latest ->
                            if (latest != null && latest.maskBitmap === mask) {
                                latest.copy(bgColorBitmap = bgBmp)
                            } else {
                                latest
                            }
                        }
                    }
                } finally {
                    completedBgGeneration.updateAndGet { cur -> maxOf(cur, gen) }
                    pendingWorkCounter.update { it + 1 }
                }
            }
        }
    }

    private fun scheduleMaskRefine(edgeSoftness: Int, edgeShift: Int) {
        val conf = guidedConfidence ?: return
        val w = maskConfWidth
        val h = maskConfHeight
        if (w <= 0 || h <= 0 || conf.size < w * h) return
        val gen = maskRefineGeneration.incrementAndGet()
        maskRefineRequests.value = MaskRefineRequest(
            generation = gen,
            confidence = conf,
            width = w,
            height = h,
            edgeSoftness = edgeSoftness,
            edgeShift = edgeShift
        )
    }

    private suspend fun processMaskRefineRequest(req: MaskRefineRequest) {
        SweepJobTracker.trackSuspend("editor.maskRefine", "blurMaskDispatcher") {
            try {
                kotlin.coroutines.coroutineContext.ensureActive()
                if (req.generation != maskRefineGeneration.get()) return@trackSuspend
                val refined = MaskRefiner.buildThresholdedMaskBitmap(
                    confidence = req.confidence,
                    width = req.width,
                    height = req.height,
                    edgeSoftness = req.edgeSoftness,
                    edgeShift = req.edgeShift,
                    dispatcher = blurMaskDispatcher
                )
                kotlin.coroutines.coroutineContext.ensureActive()
                if (req.generation != maskRefineGeneration.get()) return@trackSuspend
                val currentTex = _textures.value ?: return@trackSuspend
                val ready = _screenState.value as? EditorScreenState.Ready
                val bgBmp = curBgBitmapIfNeeded(
                    currentTex.sourceBitmap,
                    refined.maskBitmap,
                    ready?.params,
                    dispatcher = blurMaskDispatcher
                )
                kotlin.coroutines.coroutineContext.ensureActive()
                if (req.generation == maskRefineGeneration.get()) {
                    _textures.update { latest ->
                        latest?.copy(
                            maskBitmap = refined.maskBitmap,
                            bgColorBitmap = bgBmp,
                            maskVersion = latest.maskVersion + 1
                        )
                    }
                    maskDirty = true
                    val latestReady = _screenState.value as? EditorScreenState.Ready
                    if (latestReady != null && latestReady.params.look.blur.enabled && latestReady.params.look.blur.amount > 0) {
                        scheduleBlurIfNeeded(latestReady.params)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                completedMaskGeneration.updateAndGet { cur -> maxOf(cur, req.generation) }
                pendingWorkCounter.update { it + 1 }
            }
        }
    }

    suspend fun awaitBlurAndMaskIdle() {
        if (completedBlurGeneration.get() >= blurRequestGeneration.get() &&
            completedMaskGeneration.get() >= maskRefineGeneration.get() &&
            completedBgGeneration.get() >= bgColorGeneration.get()
        ) {
            return
        }
        pendingWorkCounter.first {
            completedBlurGeneration.get() >= blurRequestGeneration.get() &&
                completedMaskGeneration.get() >= maskRefineGeneration.get() &&
                completedBgGeneration.get() >= bgColorGeneration.get()
        }
    }

    private fun scheduleAutosave(params: EditParams) {
        val seq = saveSeqFor(projectId).incrementAndGet()
        autosaveJob?.cancel()
        autosaveJob = viewModelScope.launch {
            delay(500L)
            SweepJobTracker.trackSuspend("editor.autosave") {
                if (seq < saveSeqFor(projectId).get()) return@trackSuspend
                val maskBmp = _textures.value?.maskBitmap
                val wrote = persistProjectState(
                    seq = seq,
                    params = params,
                    maskBmp = maskBmp,
                    meta = null
                )
                if (wrote && seq == saveSeqFor(projectId).get()) {
                    lastQueuedParams = params
                }
            }
        }
    }

    private fun scheduleThumbnailRender() {
        thumbJob?.cancel()
        thumbJob = viewModelScope.launch {
            delay(700L)
            val ready = _screenState.value as? EditorScreenState.Ready ?: return@launch
            val tex = _textures.value ?: return@launch
            SweepJobTracker.trackSuspend("editor.thumbnail") {
                renderAndSaveProjectThumbnail(ready, tex)
            }
        }
    }

    private fun schedulePresetThumbnails(debounceMs: Long) {
        presetThumbJob?.cancel()
        presetThumbJob = viewModelScope.launch {
            if (debounceMs > 0L) delay(debounceMs)
            val ready = _screenState.value as? EditorScreenState.Ready ?: return@launch
            val tex = _textures.value ?: return@launch
            SweepJobTracker.trackSuspend("editor.presetThumbnails") {
            val outSize = GeometryMath.outputSizeForAspect(
                ready.params.geometry.aspectMode,
                screenSize.width,
                screenSize.height,
                ready.sourceWidth,
                ready.sourceHeight,
                ready.params.geometry.rotation90,
                ready.params.geometry.isLandscape
            )
            val cardScale = 192f / max(outSize.width, outSize.height).toFloat().coerceAtLeast(1f)
            val cardW = (outSize.width * cardScale).roundToInt().coerceAtLeast(32)
            val cardH = (outSize.height * cardScale).roundToInt().coerceAtLeast(32)
            val looks = buildList {
                ready.params.myEditLook?.let { add(it) }
                ready.presets.forEach { add(it.look) }
            }
            val inputs = withContext(Dispatchers.Default) {
                preparePresetThumbnailInputs(
                    sourceBitmap = tex.sourceBitmap,
                    maskBitmap = tex.maskBitmap,
                    bgColorBitmap = tex.bgColorBitmap,
                    looks = looks
                )
            }
            val mat = GeometryMath.frameToSourceMatrix(
                inputs.sourceBitmap.width,
                inputs.sourceBitmap.height,
                cardW,
                cardH,
                ready.params.geometry
            )
            val result = mutableMapOf<String, Bitmap>()

            suspend fun renderCard(key: String, look: Look) {
                val pParams = ready.params.withLook(look)
                val blurTex = if (look.blur.enabled && look.blur.amount > 0) {
                    val rSrc = SourceBlurEngine.computeRadiusSourcePx(
                        inputs.sourceBitmap.width, inputs.sourceBitmap.height, cardW, cardH, pParams
                    )
                    SourceBlurEngine.computeBlurredBitmap(
                        source = inputs.sourceBitmap,
                        mask = inputs.maskBitmap,
                        radiusSourcePx = rSrc,
                        protectBlur = look.subject.protectBlur,
                        protection = look.subject.blurProtection
                    )
                } else null
                val cardBgBmp = if (inputs.maskBitmap != null &&
                    SubjectCompositeMath.hasBackgroundEdit(pParams.look) &&
                    pParams.look.subject.edgeCleanup > 0
                ) {
                    inputs.bgColorBitmap
                } else null
                try {
                    val bmp = OffscreenRenderQueue.render(
                        kind = RenderKind.PRESET_CARD,
                        requestKey = "PRESET_$key",
                        outW = cardW,
                        outH = cardH,
                        sourceBitmap = inputs.sourceBitmap,
                        blurredBitmap = blurTex,
                        maskBitmap = inputs.maskBitmap,
                        bgColorBitmap = cardBgBmp,
                        params = pParams,
                        sourceMatrix = mat,
                        maskMatrix = mat,
                        ditherEnabled = false
                    )
                    result[key] = bmp
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    // Best-effort preset card preview; never crash Editor on GPU/headless failure
                } finally {
                    blurTex?.recycle()
                }
            }

            try {
                ready.params.myEditLook?.let { myLook ->
                    renderCard(MY_EDIT_THUMB_KEY, myLook)
                }
                for (preset in ready.presets) {
                    renderCard(preset.id, preset.look)
                }
                updateReadyState { it.copy(presetThumbnails = result) }
            } finally {
                if (inputs.bgColorBitmap != null && inputs.bgColorBitmap !== tex.bgColorBitmap) {
                    inputs.bgColorBitmap.recycle()
                }
                if (inputs.maskBitmap != null && inputs.maskBitmap !== tex.maskBitmap) {
                    inputs.maskBitmap.recycle()
                }
                if (inputs.sourceBitmap !== tex.sourceBitmap) {
                    inputs.sourceBitmap.recycle()
                }
            }
            }
        }
    }

    private inline fun updateReadyState(transform: (EditorScreenState.Ready) -> EditorScreenState.Ready) {
        _screenState.update { cur ->
            if (cur is EditorScreenState.Ready) {
                transform(cur).also { next ->
                    CrashReporter.setCurrentEditParams(next.projectId, next.params)
                }
            } else {
                cur
            }
        }
    }

    private inline fun updateReadyParams(
        crossinline transform: (EditorScreenState.Ready) -> EditParams
    ): Pair<EditParams, EditParams>? {
        var before: EditParams? = null
        var after: EditParams? = null
        synchronized(historyLock) {
            _screenState.update { cur ->
                if (cur is EditorScreenState.Ready) {
                    before = cur.params
                    val constrained = constrainParams(transform(cur), cur)
                    after = constrained
                    cur.copy(params = constrained).also {
                        CrashReporter.setCurrentEditParams(it.projectId, constrained)
                    }
                } else {
                    cur
                }
            }
        }
        val b = before ?: return null
        val a = after ?: return null
        return b to a
    }

    private inline fun updateLiveTransform(
        touchedGeometry: Boolean = false,
        markAsMyEdit: Boolean = !touchedGeometry,
        crossinline transform: (EditParams, EditorScreenState.Ready) -> EditParams
    ) {
        if (touchedGeometry) userTouchedGeometry = true
        val pair = updateReadyParams { cur ->
            val next = transform(cur.params, cur)
            if (markAsMyEdit && next.look != cur.params.look) {
                next.copy(myEditLook = next.look)
            } else {
                next
            }
        } ?: return
        val prev = pair.first
        val constrained = pair.second
        scheduleBlurIfNeeded(constrained)
        scheduleBgColorIfNeeded(constrained)
        if (constrained.look.subject.edgeSoftness != prev.look.subject.edgeSoftness ||
            constrained.look.subject.edgeShift != prev.look.subject.edgeShift
        ) {
            scheduleMaskRefine(constrained.look.subject.edgeSoftness, constrained.look.subject.edgeShift)
        }
    }

    private inline fun applyDiscreteTransform(
        touchedGeometry: Boolean = false,
        coalesceKey: String? = null,
        markAsMyEdit: Boolean = !touchedGeometry,
        crossinline transform: (EditParams, EditorScreenState.Ready) -> EditParams
    ) {
        if (touchedGeometry) userTouchedGeometry = true
        var prev: EditParams? = null
        var constrained: EditParams? = null
        synchronized(historyLock) {
            _screenState.update { cur ->
                if (cur is EditorScreenState.Ready) {
                    prev = cur.params
                    val raw = transform(cur.params, cur)
                    val withMyEdit = if (markAsMyEdit && raw.look != cur.params.look) {
                        raw.copy(myEditLook = raw.look)
                    } else {
                        raw
                    }
                    val c = constrainParams(withMyEdit, cur)
                    constrained = c
                    history.push(c, coalesceKey)
                    cur.copy(
                        params = c,
                        canUndo = history.canUndo,
                        canRedo = history.canRedo
                    ).also {
                        CrashReporter.setCurrentEditParams(it.projectId, c)
                    }
                } else {
                    cur
                }
            }
        }
        val b = prev ?: return
        val a = constrained ?: return
        scheduleBlurIfNeeded(a)
        scheduleBgColorIfNeeded(a)
        if (a.look.subject.edgeSoftness != b.look.subject.edgeSoftness ||
            a.look.subject.edgeShift != b.look.subject.edgeShift
        ) {
            scheduleMaskRefine(a.look.subject.edgeSoftness, a.look.subject.edgeShift)
        }
        scheduleAutosave(a)
        scheduleThumbnailRender()
        if (touchedGeometry || a.geometry != b.geometry) {
            schedulePresetThumbnails(300L)
        }
    }

    internal data class PresetThumbnailInputs(
        val sourceBitmap: Bitmap,
        val maskBitmap: Bitmap?,
        val bgColorBitmap: Bitmap?,
        val bgColorComputedCount: Int
    )

    companion object {
        const val MY_EDIT_THUMB_KEY = "__my_edit__"
        internal const val PRESET_THUMB_SOURCE_MAX_DIM = 384

        private val saveScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val projectSaveMutexes = ConcurrentHashMap<String, Mutex>()
        private val projectSaveSeqs = ConcurrentHashMap<String, AtomicLong>()

        private fun saveMutexFor(projectId: String): Mutex =
            projectSaveMutexes.computeIfAbsent(projectId) { Mutex() }

        private fun saveSeqFor(projectId: String): AtomicLong =
            projectSaveSeqs.computeIfAbsent(projectId) { AtomicLong(0L) }

        internal suspend fun prepareSharedImageTarget(cacheDir: File, format: ExportFormat): Pair<File, String> {
            val shareDir = File(cacheDir, "shared_images")
            withContext(Dispatchers.IO) {
                if (shareDir.exists()) {
                    shareDir.listFiles()?.forEach { it.deleteRecursively() }
                } else {
                    shareDir.mkdirs()
                }
            }
            val ext = if (format == ExportFormat.PNG) "png" else "jpg"
            val mime = if (format == ExportFormat.PNG) "image/png" else "image/jpeg"
            val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            return File(shareDir, "DF_$timestamp.$ext") to mime
        }

        internal suspend fun preparePresetThumbnailInputs(
            sourceBitmap: Bitmap,
            maskBitmap: Bitmap?,
            bgColorBitmap: Bitmap?,
            looks: List<Look>
        ): PresetThumbnailInputs {
            val scaledSource = ImageDecodePipeline.ensureMaxLongSide(sourceBitmap, PRESET_THUMB_SOURCE_MAX_DIM)
            val scaledMask = maskBitmap?.let { ImageDecodePipeline.ensureMaxLongSide(it, PRESET_THUMB_SOURCE_MAX_DIM) }
            val needsBg = scaledMask != null && looks.any {
                SubjectCompositeMath.hasBackgroundEdit(it) && it.subject.edgeCleanup > 0
            }
            var computedCount = 0
            val sharedBg = when {
                !needsBg -> null
                bgColorBitmap != null -> ImageDecodePipeline.ensureMaxLongSide(bgColorBitmap, PRESET_THUMB_SOURCE_MAX_DIM)
                else -> {
                    computedCount = 1
                    SourceBlurEngine.computeBackgroundColorBitmap(scaledSource, scaledMask)
                }
            }
            return PresetThumbnailInputs(
                sourceBitmap = scaledSource,
                maskBitmap = scaledMask,
                bgColorBitmap = sharedBg,
                bgColorComputedCount = computedCount
            )
        }
    }
}
