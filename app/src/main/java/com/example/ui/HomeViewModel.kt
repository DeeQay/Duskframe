package com.example.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.R
import com.example.data.ProjectRepository
import com.example.data.ProjectSummary
import com.example.data.SettingsRepository
import com.example.imaging.ImportDecodeException
import com.example.imaging.SyntheticPhotoGenerator
import com.example.model.BuiltInPresets
import com.example.model.Look
import com.example.model.Preset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

object PresetImportEvents {
    val imported = MutableSharedFlow<Preset>(extraBufferCapacity = 1)
}

class HomeViewModel(application: Application) : AndroidViewModel(application) {
    private val projectRepo = ProjectRepository(application)
    private val settingsRepo = SettingsRepository(application)

    private val _projects = MutableStateFlow<List<ProjectSummary>>(emptyList())
    val projects: StateFlow<List<ProjectSummary>> = _projects.asStateFlow()

    private val _selectedIds = MutableStateFlow<Set<String>>(emptySet())
    val selectedIds: StateFlow<Set<String>> = _selectedIds.asStateFlow()

    private val _isImporting = MutableStateFlow(false)
    val isImporting: StateFlow<Boolean> = _isImporting.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    private val _openProjectEvent = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val openProjectEvent: SharedFlow<String> = _openProjectEvent.asSharedFlow()

    init {
        refreshProjects()
    }

    fun refreshProjects() {
        viewModelScope.launch {
            _projects.value = projectRepo.listProjects()
        }
    }

    fun importSharedUri(uri: Uri) {
        viewModelScope.launch {
            if (projectRepo.isLikelyPresetUri(uri)) {
                importPresetFromUriInternal(uri)
            } else {
                importFromUri(uri)
            }
        }
    }

    fun importPresetFromUri(uri: Uri) {
        viewModelScope.launch {
            importPresetFromUriInternal(uri)
        }
    }

    private suspend fun importPresetFromUriInternal(uri: Uri) {
        try {
            val preset = projectRepo.importPresetFromUri(uri)
            PresetImportEvents.imported.tryEmit(preset)
            _snackbarMessage.value = getApplication<Application>().getString(R.string.preset_imported, preset.name)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            _snackbarMessage.value = getApplication<Application>().getString(R.string.preset_import_failed)
        }
    }

    fun importFromUri(uri: Uri) {
        if (_isImporting.value) return
        viewModelScope.launch {
            _isImporting.value = true
            try {
                val settings = settingsRepo.currentSettings()
                val initialLook = if (settings.autoLookOnImport) settings.defaultLook else Look.NEUTRAL
                val presetId = if (settings.autoLookOnImport) {
                    BuiltInPresets.ALL.firstOrNull { it.look.approxEquals(initialLook) }?.id
                } else {
                    BuiltInPresets.NONE.id
                }
                val loaded = projectRepo.createProjectFromUri(uri, initialLook, presetId)
                refreshProjects()
                _openProjectEvent.tryEmit(loaded.id)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: ImportDecodeException) {
                _snackbarMessage.value = e.message ?: "Could not open image."
            } catch (t: Throwable) {
                _snackbarMessage.value = t.message ?: "Failed to import photo."
            } finally {
                _isImporting.value = false
            }
        }
    }

    fun createFromSyntheticTestPhoto() {
        if (_isImporting.value) return
        viewModelScope.launch {
            _isImporting.value = true
            try {
                val settings = settingsRepo.currentSettings()
                val initialLook = if (settings.autoLookOnImport) settings.defaultLook else Look.NEUTRAL
                val presetId = if (settings.autoLookOnImport) {
                    BuiltInPresets.ALL.firstOrNull { it.look.approxEquals(initialLook) }?.id
                } else {
                    BuiltInPresets.NONE.id
                }
                val bmp = SyntheticPhotoGenerator.generateTestPhoto(1200, 1600)
                val loaded = try {
                    projectRepo.createProjectFromBitmap(bmp, initialLook, presetId)
                } finally {
                    bmp.recycle()
                }
                refreshProjects()
                _openProjectEvent.tryEmit(loaded.id)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _snackbarMessage.value = t.message ?: "Failed to create synthetic test project."
            } finally {
                _isImporting.value = false
            }
        }
    }

    fun enterMultiSelect(id: String) {
        _selectedIds.value = setOf(id)
    }

    fun toggleSelect(id: String) {
        val cur = _selectedIds.value
        _selectedIds.value = if (id in cur) cur - id else cur + id
    }

    fun clearSelection() {
        _selectedIds.value = emptySet()
    }

    fun duplicateSelected() {
        val ids = _selectedIds.value.toList()
        if (ids.isEmpty()) return
        viewModelScope.launch {
            ids.forEach { projectRepo.duplicateProject(it) }
            _selectedIds.value = emptySet()
            refreshProjects()
        }
    }

    fun deleteSelected() {
        val ids = _selectedIds.value.toList()
        if (ids.isEmpty()) return
        viewModelScope.launch {
            ids.forEach { projectRepo.deleteProject(it) }
            _selectedIds.value = emptySet()
            refreshProjects()
        }
    }

    fun deleteSingleProject(id: String) {
        viewModelScope.launch {
            projectRepo.deleteProject(id)
            _selectedIds.value = _selectedIds.value - id
            refreshProjects()
        }
    }

    fun consumeSnackbar() {
        _snackbarMessage.value = null
    }
}
