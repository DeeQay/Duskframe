package com.example.ui

import android.graphics.Bitmap
import android.net.Uri
import com.example.data.ExportFormat
import com.example.math.SizeInt
import com.example.model.EditParams
import com.example.model.Geometry
import com.example.model.Look
import com.example.model.NormalizedPoint
import com.example.model.NormalizedRect
import com.example.model.Preset
import com.example.vision.SubjectStatus

enum class EditorTab {
    CROP,
    VIGNETTE,
    BLUR,
    ADJUST,
    SUBJECT,
    PRESETS
}

enum class SubjectFocusTarget {
    VIGNETTE_PROTECTION,
    BLUR_PROTECTION,
    EDGE
}

data class PreviewTextures(
    val sourceBitmap: Bitmap,
    val blurredBitmap: Bitmap? = null,
    val maskBitmap: Bitmap? = null,
    val bgColorBitmap: Bitmap? = null,
    val maskVersion: Int = 0
)

sealed class ExportUiState {
    data object Idle : ExportUiState()
    data class Exporting(val showProgress: Boolean = false) : ExportUiState()
    data class Success(val message: String, val savedUri: Uri? = null) : ExportUiState()
    data class Failure(val message: String) : ExportUiState()
}

sealed class EditorScreenState {
    data object Loading : EditorScreenState()
    data class Error(val message: String) : EditorScreenState()
    data class Ready(
        val projectId: String,
        val sourceWidth: Int,
        val sourceHeight: Int,
        val screenSize: SizeInt,
        val activeTab: EditorTab = EditorTab.CROP,
        val activeAdjustTarget: com.example.model.AdjustTarget = com.example.model.AdjustTarget.IMAGE,
        val params: EditParams,
        val lastAppliedPresetLook: Look,
        val activePresetId: String?,
        val canUndo: Boolean = false,
        val canRedo: Boolean = false,
        val hapticsEnabled: Boolean = true,
        val smartCropEnabled: Boolean = true,
        val exportFormat: ExportFormat = ExportFormat.JPEG_95,
        val faceBoxes: List<NormalizedRect> = emptyList(),
        val subjectCentroid: NormalizedPoint? = null,
        val subjectStatus: SubjectStatus = SubjectStatus.FINDING,
        val hasSubjectMask: Boolean = false,
        val paletteSwatches: List<Long> = emptyList(),
        val presets: List<Preset> = emptyList(),
        val presetThumbnails: Map<String, Bitmap> = emptyMap(),
        val fullscreenBitmap: Bitmap? = null,
        val fullscreenOriginalBitmap: Bitmap? = null,
        val isRenderingFullscreen: Boolean = false
    ) : EditorScreenState()
}
