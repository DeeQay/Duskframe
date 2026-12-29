package com.example.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.AppSettings
import com.example.data.ExportFormat
import com.example.data.ProjectRepository
import com.example.data.SettingsRepository
import com.example.diagnostics.CrashReporter
import com.example.diagnostics.CrashSummary
import com.example.diagnostics.DiagnosticsModels
import com.example.diagnostics.DiagnosticsProgress
import com.example.diagnostics.DiagnosticsRunner
import com.example.diagnostics.PhotoAnalysisResult
import com.example.diagnostics.PreviewCaptureHost
import com.example.diagnostics.SelfTestCheck
import com.example.diagnostics.SweepJobTracker
import com.example.diagnostics.VisionAnalyzer
import com.example.imaging.ScreenMetrics
import com.example.imaging.SyntheticPhotoGenerator
import com.example.math.SizeInt
import com.example.model.BuiltInPresets
import com.example.model.Look
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

class SettingsViewModel(application: Application) : AndroidViewModel(application) {
    private val settingsRepo = SettingsRepository(application)
    private val projectRepo = ProjectRepository(application)

    val settings: StateFlow<AppSettings> = settingsRepo.settingsFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())

    private val _storageBytes = MutableStateFlow(0L)
    val storageBytes: StateFlow<Long> = _storageBytes.asStateFlow()

    private val _projectCount = MutableStateFlow(0)
    val projectCount: StateFlow<Int> = _projectCount.asStateFlow()

    private val _selfTestResults = MutableStateFlow<List<SelfTestCheck>>(emptyList())
    val selfTestResults: StateFlow<List<SelfTestCheck>> = _selfTestResults.asStateFlow()

    private val _perfTestResults = MutableStateFlow<List<SelfTestCheck>>(emptyList())
    val perfTestResults: StateFlow<List<SelfTestCheck>> = _perfTestResults.asStateFlow()

    private val _isRunningDiagnostics = MutableStateFlow(false)
    val isRunningDiagnostics: StateFlow<Boolean> = _isRunningDiagnostics.asStateFlow()

    private val _diagnosticsProgress = MutableStateFlow<DiagnosticsProgress?>(null)
    val diagnosticsProgress: StateFlow<DiagnosticsProgress?> = _diagnosticsProgress.asStateFlow()

    private val _photoAnalysisResult = MutableStateFlow<PhotoAnalysisResult?>(null)
    val photoAnalysisResult: StateFlow<PhotoAnalysisResult?> = _photoAnalysisResult.asStateFlow()

    private val _isAnalyzingPhoto = MutableStateFlow(false)
    val isAnalyzingPhoto: StateFlow<Boolean> = _isAnalyzingPhoto.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    private val _lastCrash = MutableStateFlow<CrashSummary?>(null)
    val lastCrash: StateFlow<CrashSummary?> = _lastCrash.asStateFlow()

    private val _openProjectEvent = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val openProjectEvent: SharedFlow<String> = _openProjectEvent.asSharedFlow()

    internal var crashIoDispatcher: CoroutineDispatcher = Dispatchers.IO
    private val isCreatingSynthetic = AtomicBoolean(false)

    init {
        refreshStorageStats()
        refreshLastCrash()
    }

    fun refreshLastCrash() {
        viewModelScope.launch(crashIoDispatcher) {
            _lastCrash.value = CrashReporter.readLastCrashSummary(getApplication())
        }
    }

    fun clearLastCrash() {
        _lastCrash.value = null
        viewModelScope.launch(crashIoDispatcher) {
            CrashReporter.clearLastCrash(getApplication())
        }
    }

    fun refreshStorageStats() {
        viewModelScope.launch {
            _storageBytes.value = projectRepo.totalStorageBytes()
            _projectCount.value = projectRepo.listProjects().size
        }
    }

    fun resetDefaultLookToNone() {
        viewModelScope.launch {
            settingsRepo.resetDefaultLookToNone()
            _snackbarMessage.value = "Default Look reset to None"
        }
    }

    fun setAutoLookOnImport(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setAutoLookOnImport(enabled) }
    }

    fun setSmartCrop(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setSmartCrop(enabled) }
    }

    fun setExportFormat(format: ExportFormat) {
        viewModelScope.launch { settingsRepo.setExportFormat(format) }
    }

    fun setHaptics(enabled: Boolean) {
        viewModelScope.launch { settingsRepo.setHaptics(enabled) }
    }

    fun deleteAllProjects() {
        viewModelScope.launch {
            projectRepo.deleteAllProjects()
            refreshStorageStats()
            _snackbarMessage.value = "All projects deleted"
        }
    }

    fun runDiagnostics(previewCaptureHost: PreviewCaptureHost? = null) {
        if (_isRunningDiagnostics.value) return
        viewModelScope.launch {
            _isRunningDiagnostics.value = true
            _selfTestResults.value = emptyList()
            _perfTestResults.value = emptyList()
            _diagnosticsProgress.value = DiagnosticsProgress(
                fraction = 0f,
                percent = 0,
                currentStep = DiagnosticsRunner.ALL_WEIGHTED_STEPS.first().label,
                completedChecks = 0,
                totalChecks = DiagnosticsRunner.ALL_WEIGHTED_STEPS.size
            )
            try {
                val res = DiagnosticsRunner.runAll(
                    context = getApplication(),
                    previewCaptureHost = previewCaptureHost,
                    onProgress = { progress ->
                        SweepJobTracker.track("diagnostics.vmProgressState") {
                            _diagnosticsProgress.value = progress
                        }
                    },
                    onPartialResults = { selfPartial, perfPartial ->
                        SweepJobTracker.track("diagnostics.vmPartialResults") {
                            _selfTestResults.value = selfPartial
                            _perfTestResults.value = perfPartial
                        }
                    }
                )
                _selfTestResults.value = res.selfTests
                _perfTestResults.value = res.perfTests
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _snackbarMessage.value = "Diagnostics failed: ${t.message ?: t::class.java.simpleName}"
            } finally {
                _isRunningDiagnostics.value = false
                _diagnosticsProgress.value = null
            }
        }
    }

    fun analyzePickedPhoto(uri: Uri) {
        if (_isAnalyzingPhoto.value) return
        viewModelScope.launch {
            _isAnalyzingPhoto.value = true
            try {
                val app = getApplication<Application>()
                val screenSize = ScreenMetrics.getPortraitScreenSize(app)
                val res = VisionAnalyzer.analyzeUri(app, uri, screenSize)
                _photoAnalysisResult.value = res
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _snackbarMessage.value = "Photo analysis failed: ${t.message ?: t::class.java.simpleName}"
            } finally {
                _isAnalyzingPhoto.value = false
            }
        }
    }

    fun clearPhotoAnalysis() {
        _photoAnalysisResult.value = null
    }

    fun buildFullReportText(screenSize: SizeInt): String {
        return DiagnosticsModels.formatDiagnosticsReport(
            context = getApplication(),
            selfTests = _selfTestResults.value,
            perfTests = _perfTestResults.value,
            screenSize = screenSize
        )
    }

    fun showMessage(msg: String) {
        _snackbarMessage.value = msg
    }

    fun loadSyntheticTestPhoto() {
        if (!isCreatingSynthetic.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                val s = settingsRepo.currentSettings()
                val look = if (s.autoLookOnImport) s.defaultLook else Look.NEUTRAL
                val presetId = when {
                    !s.autoLookOnImport -> BuiltInPresets.NONE.id
                    s.defaultLook.approxEquals(Look.NEUTRAL) -> BuiltInPresets.NONE.id
                    else -> BuiltInPresets.ALL.firstOrNull { it.look.approxEquals(s.defaultLook) }?.id
                }
                val bmp = SyntheticPhotoGenerator.generateTestPhoto(1200, 1600)
                val loaded = try {
                    projectRepo.createProjectFromBitmap(bmp, look, presetId)
                } finally {
                    bmp.recycle()
                }
                refreshStorageStats()
                _openProjectEvent.tryEmit(loaded.id)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _snackbarMessage.value = t.message ?: "Failed to create synthetic test project."
            } finally {
                isCreatingSynthetic.set(false)
            }
        }
    }

    fun consumeSnackbar() {
        _snackbarMessage.value = null
    }

    override fun onCleared() {
        super.onCleared()
        _photoAnalysisResult.value = null
    }
}
