package com.example.ui.components

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.CropLandscape
import androidx.compose.material.icons.filled.CropPortrait
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.Flip
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.math.FormatUtils
import com.example.math.GeometryMath
import com.example.model.AdjustParams
import com.example.model.AdjustTarget
import com.example.model.AspectMode
import com.example.model.Look
import com.example.model.Preset
import com.example.model.ToneAdjust
import com.example.model.VignetteShape
import com.example.ui.EditorScreenState
import com.example.ui.EditorTab
import com.example.ui.SubjectFocusTarget
import com.example.vision.SubjectStatus

data class EditorTabActions(
    val onCommitGesture: (String?, Boolean) -> Unit,
    // Crop
    val onSelectAspect: (AspectMode) -> Unit,
    val onToggleOrientation: () -> Unit,
    val onZoomLive: (Float) -> Unit,
    val onStraightenLive: (Float) -> Unit,
    val onRotate90: () -> Unit,
    val onFlipHorizontal: () -> Unit,
    val onSmartFit: () -> Unit,
    val onCenterCrop: () -> Unit,
    val onStraightenDraggingChange: (Boolean) -> Unit,
    // Vignette
    val onToggleVignetteEnabled: () -> Unit,
    val onSelectVignetteShape: (VignetteShape) -> Unit,
    val onVignetteStrengthLive: (Int) -> Unit,
    val onVignetteSizeLive: (Int) -> Unit,
    val onVignetteFeatherLive: (Int) -> Unit,
    val onVignetteRoundnessLive: (Int) -> Unit,
    val onVignetteStretchLive: (Int) -> Unit,
    val onCenterVignette: () -> Unit,
    val onVignetteOnFace: () -> Unit,
    val onVignetteColorDiscrete: (Long) -> Unit,
    val onVignetteColorLive: (Long) -> Unit,
    // Blur
    val onBlurAmountLive: (Int) -> Unit,
    val onBlurLinkedChange: (Boolean) -> Unit,
    val onBlurSizeLive: (Int) -> Unit,
    val onBlurFeatherLive: (Int) -> Unit,
    // Adjust
    val onSelectAdjustTarget: (AdjustTarget) -> Unit,
    val onBrightnessLive: (Int, AdjustTarget) -> Unit,
    val onContrastLive: (Int, AdjustTarget) -> Unit,
    val onShadowsLive: (Int, AdjustTarget) -> Unit,
    val onHighlightsLive: (Int, AdjustTarget) -> Unit,
    val onSaturationLive: (Int, AdjustTarget) -> Unit,
    val onWarmthLive: (Int, AdjustTarget) -> Unit,
    // Subject / Background / Edge
    val onProtectVignetteChange: (Boolean) -> Unit,
    val onProtectBlurChange: (Boolean) -> Unit,
    val onVignetteProtectionLive: (Int) -> Unit,
    val onBlurProtectionLive: (Int) -> Unit,
    val onBgFillColorDiscrete: (Long?) -> Unit,
    val onBgFillColorLive: (Long) -> Unit,
    val onEdgeShiftLive: (Int) -> Unit,
    val onEdgeSoftnessLive: (Int) -> Unit,
    val onEdgeCleanupLive: (Int) -> Unit,
    val onShowMaskPressChange: (Boolean) -> Unit,
    val onRetrySegmentation: () -> Unit,
    val onOpenMaskSettings: (SubjectFocusTarget) -> Unit,
    // Presets
    val onApplyPreset: (Preset) -> Unit,
    val onApplyMyEdit: () -> Unit,
    val onRequestSavePreset: () -> Unit,
    val onRenamePreset: (Preset, String) -> Unit,
    val onDeletePreset: (Preset) -> Unit,
    val onSetDefaultLook: (String, Look) -> Unit,
    val onRequestSharePreset: (initialName: String, look: Look, isMyEdit: Boolean) -> Unit = { _, _, _ -> },
    val onRequestImportPreset: () -> Unit = {},
    val onToggleVignetteQuick: () -> Unit = {},
    val onToggleBlurQuick: () -> Unit = {},
    val onVignetteStrengthNeutralReset: (Int) -> Unit = onVignetteStrengthLive,
    val onVignetteSizeNeutralReset: (Int) -> Unit = onVignetteSizeLive,
    val onVignetteFeatherNeutralReset: (Int) -> Unit = onVignetteFeatherLive,
    val onVignetteRoundnessNeutralReset: (Int) -> Unit = onVignetteRoundnessLive,
    val onVignetteStretchNeutralReset: (Int) -> Unit = onVignetteStretchLive,
    val onBlurAmountNeutralReset: (Int) -> Unit = onBlurAmountLive,
    val onBlurSizeNeutralReset: (Int) -> Unit = onBlurSizeLive,
    val onBlurFeatherNeutralReset: (Int) -> Unit = onBlurFeatherLive,
    val onResetAdjustTarget: (AdjustTarget) -> Unit = {},
    val onPresetIntensityLive: (Int) -> Unit = {}
)

@Composable
fun EditorTabBody(
    state: EditorScreenState.Ready,
    actions: EditorTabActions,
    modifier: Modifier = Modifier,
    subjectFocusRequest: Pair<SubjectFocusTarget, Int>? = null,
    onSubjectFocusHandled: () -> Unit = {}
) {
    val scrollState = rememberScrollState()
    LaunchedEffect(state.activeTab) {
        if (state.activeTab != EditorTab.SUBJECT || subjectFocusRequest == null) {
            scrollState.scrollTo(0)
        }
    }
    val useOuterScroll = state.activeTab != EditorTab.ADJUST
    Box(
        modifier = modifier
            .fillMaxSize()
            .then(if (useOuterScroll) Modifier.verticalScroll(scrollState) else Modifier)
            .padding(horizontal = 16.dp, vertical = 5.dp)
    ) {
        when (state.activeTab) {
            EditorTab.CROP -> CropTabContent(
                state = state,
                actions = actions
            )
            EditorTab.VIGNETTE -> VignetteTabContent(
                state = state,
                actions = actions
            )
            EditorTab.BLUR -> BlurTabContent(
                state = state,
                actions = actions
            )
            EditorTab.ADJUST -> AdjustTabContent(
                state = state,
                actions = actions,
                scrollState = scrollState
            )
            EditorTab.SUBJECT -> SubjectTabContent(
                state = state,
                actions = actions,
                scrollState = scrollState,
                subjectFocusRequest = subjectFocusRequest,
                onSubjectFocusHandled = onSubjectFocusHandled
            )
            EditorTab.PRESETS -> PresetsTabContent(
                state = state,
                onApplyPreset = actions.onApplyPreset,
                onApplyMyEdit = actions.onApplyMyEdit,
                onPresetIntensityLive = actions.onPresetIntensityLive,
                onCommitGesture = actions.onCommitGesture,
                onRequestSavePreset = actions.onRequestSavePreset,
                onRenamePreset = actions.onRenamePreset,
                onDeletePreset = actions.onDeletePreset,
                onSetDefaultLook = actions.onSetDefaultLook,
                onRequestSharePreset = actions.onRequestSharePreset,
                onRequestImportPreset = actions.onRequestImportPreset
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CropTabContent(
    state: EditorScreenState.Ready,
    actions: EditorTabActions
) {
    val geom = state.params.geometry
    val outSize = GeometryMath.outputSizeForAspect(
        geom.aspectMode,
        state.screenSize.width,
        state.screenSize.height,
        state.sourceWidth,
        state.sourceHeight,
        geom.rotation90,
        geom.isLandscape
    )
    val spp = GeometryMath.sourcePixelsPerOutputPixel(
        state.sourceWidth, state.sourceHeight, outSize.width, outSize.height, geom
    )
    val minZ = GeometryMath.minZoomForStraighten(
        state.sourceWidth, state.sourceHeight, outSize.width, outSize.height,
        geom.rotation90, geom.straighten
    )
    val orientationEnabled = geom.aspectMode != AspectMode.RATIO_1_1 && geom.aspectMode != AspectMode.ORIGINAL

    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            FlowRow(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                val aspectLabels = listOf(
                    AspectMode.RATIO_9_20 to stringResource(if (geom.isLandscape) R.string.aspect_20_9 else R.string.aspect_9_20),
                    AspectMode.RATIO_9_16 to stringResource(if (geom.isLandscape) R.string.aspect_16_9 else R.string.aspect_9_16),
                    AspectMode.RATIO_4_5 to stringResource(if (geom.isLandscape) R.string.aspect_5_4 else R.string.aspect_4_5),
                    AspectMode.RATIO_1_1 to stringResource(R.string.aspect_1_1),
                    AspectMode.ORIGINAL to stringResource(R.string.aspect_original)
                )
                aspectLabels.forEach { (mode, label) ->
                    FilterChip(
                        selected = geom.aspectMode == mode,
                        onClick = { actions.onSelectAspect(mode) },
                        label = { Text(label) },
                        modifier = Modifier.testTag("aspect_chip_${mode.name.lowercase()}")
                    )
                }
            }
            IconButton(
                onClick = actions.onToggleOrientation,
                enabled = orientationEnabled,
                modifier = Modifier.testTag("btn_toggle_orientation")
            ) {
                Icon(
                    imageVector = if (geom.isLandscape) Icons.Default.CropPortrait else Icons.Default.CropLandscape,
                    contentDescription = stringResource(
                        if (geom.isLandscape) R.string.switch_to_portrait else R.string.switch_to_landscape
                    )
                )
            }
        }

        if (spp < 0.8f && spp > 1e-4f) {
            val upscale = 1f / spp
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.testTag("low_res_chip")
            ) {
                Text(
                    text = stringResource(R.string.low_res_chip, FormatUtils.decimal(upscale, 2)),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
        }

        StudioFloatSlider(
            label = stringResource(R.string.label_zoom),
            value = geom.zoom,
            min = minZ.coerceAtMost(8f),
            max = 8f,
            step = 0.05f,
            resetValue = minZ,
            neutralResetValue = 1.0f,
            suffix = "×",
            hapticsEnabled = state.hapticsEnabled,
            testTag = "slider_zoom",
            onValueChange = actions.onZoomLive,
            onValueCommitted = { actions.onCommitGesture("slider_zoom", true) },
            onResetCommitted = { actions.onCommitGesture(null, true) }
        )

        StudioFloatSlider(
            label = stringResource(R.string.label_straighten),
            value = geom.straighten,
            min = -45f,
            max = 45f,
            step = 0.1f,
            resetValue = 0f,
            neutralResetValue = 0f,
            suffix = "°",
            hapticsEnabled = state.hapticsEnabled,
            testTag = "slider_straighten",
            onValueChange = actions.onStraightenLive,
            onValueCommitted = { actions.onCommitGesture("slider_straighten", true) },
            onResetCommitted = { actions.onCommitGesture(null, true) },
            onDraggingStateChange = actions.onStraightenDraggingChange
        )

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            FilledTonalButton(
                onClick = actions.onRotate90,
                modifier = Modifier.testTag("btn_rotate_90")
            ) {
                Icon(Icons.AutoMirrored.Filled.RotateRight, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.rotate_90))
            }

            FilledTonalButton(
                onClick = actions.onFlipHorizontal,
                modifier = Modifier.testTag("btn_flip_h")
            ) {
                Icon(Icons.Default.Flip, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.flip_horizontal))
            }

            FilledTonalButton(
                onClick = actions.onSmartFit,
                modifier = Modifier.testTag("btn_smart_fit")
            ) {
                Icon(Icons.Default.AutoFixHigh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.smart_fit))
            }

            OutlinedButton(
                onClick = actions.onCenterCrop,
                modifier = Modifier.testTag("btn_center_crop")
            ) {
                Icon(Icons.Default.CenterFocusStrong, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.center))
            }
        }
    }
}

@Composable
private fun VignetteTabContent(
    state: EditorScreenState.Ready,
    actions: EditorTabActions
) {
    val vig = state.params.look.vignette
    val resetVig = state.lastAppliedPresetLook.vignette

    val outSize = GeometryMath.outputSizeForAspect(
        state.params.geometry.aspectMode,
        state.screenSize.width,
        state.screenSize.height,
        state.sourceWidth,
        state.sourceHeight,
        state.params.geometry.rotation90,
        state.params.geometry.isLandscape
    )
    val frameMatrix = GeometryMath.frameToSourceMatrix(
        state.sourceWidth, state.sourceHeight, outSize.width, outSize.height, state.params.geometry
    )
    val faceFrameCenter = remember(state.faceBoxes, state.sourceWidth, state.sourceHeight, outSize, state.params.geometry) {
        if (state.faceBoxes.isEmpty()) null
        else {
            val minL = state.faceBoxes.minOf { it.left }
            val minT = state.faceBoxes.minOf { it.top }
            val maxR = state.faceBoxes.maxOf { it.right }
            val maxB = state.faceBoxes.maxOf { it.bottom }
            val srcCx = (minL + maxR) * 0.5f
            val srcCy = (minT + maxB) * 0.5f
            runCatching { frameMatrix.invert().map(srcCx, srcCy) }.getOrNull()
        }
    }
    val faceInFrame = faceFrameCenter != null &&
        faceFrameCenter.x in 0f..1f && faceFrameCenter.y in 0f..1f
    val isVigActive = vig.enabled && vig.strength > 0

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        EffectEnableSwitchRow(
            label = stringResource(R.string.vignette_enabled),
            checked = isVigActive,
            onToggle = actions.onToggleVignetteQuick,
            testTag = "btn_quick_toggle_vignette"
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(
                selected = vig.shape == VignetteShape.OVAL,
                onClick = { actions.onSelectVignetteShape(VignetteShape.OVAL) },
                label = { Text(stringResource(R.string.shape_oval)) },
                modifier = Modifier.testTag("chip_shape_oval")
            )

            FilterChip(
                selected = vig.shape == VignetteShape.CIRCLE,
                onClick = { actions.onSelectVignetteShape(VignetteShape.CIRCLE) },
                label = { Text(stringResource(R.string.shape_circle)) },
                modifier = Modifier.testTag("chip_shape_circle")
            )
        }

        val onVigStrengthCommit = remember(actions) { { actions.onCommitGesture("vig_strength", false) } }
        val onVigSizeCommit = remember(actions) { { actions.onCommitGesture("vig_size", false) } }
        val onVigFeatherCommit = remember(actions) { { actions.onCommitGesture("vig_feather", false) } }
        val onVigRoundnessCommit = remember(actions) { { actions.onCommitGesture("vig_roundness", false) } }
        val onVigStretchCommit = remember(actions) { { actions.onCommitGesture("vig_stretch", false) } }
        val onVigResetCommit = remember(actions) { { actions.onCommitGesture(null, false) } }
        val onVigMaskSettings = remember(actions) { { actions.onOpenMaskSettings(SubjectFocusTarget.VIGNETTE_PROTECTION) } }
        val onVigColorDiscrete = remember(actions) { { argb: Long? -> if (argb != null) actions.onVignetteColorDiscrete(argb) } }
        val onVigColorCommit = remember(actions) { { actions.onCommitGesture("vig_color", false) } }

        StudioIntSlider(
            label = stringResource(R.string.label_strength),
            value = vig.strength,
            min = 0,
            max = 100,
            resetValue = resetVig.strength,
            neutralResetValue = 0,
            dimmed = !isVigActive,
            hapticsEnabled = state.hapticsEnabled,
            testTag = "slider_vig_strength",
            onValueChange = actions.onVignetteStrengthLive,
            onValueCommitted = onVigStrengthCommit,
            onResetCommitted = onVigResetCommit,
            onNeutralReset = actions.onVignetteStrengthNeutralReset
        )

        SubjectProtectionInlineControl(
            label = stringResource(R.string.keep_subject_bright),
            checked = state.params.look.subject.protectVignette,
            hasSubjectMask = state.hasSubjectMask,
            subjectStatus = state.subjectStatus,
            switchTag = "switch_vignette_keep_subject_bright",
            maskSettingsTag = "btn_vignette_mask_settings",
            reasonTag = "vignette_subject_status_reason",
            onCheckedChange = actions.onProtectVignetteChange,
            onOpenMaskSettings = onVigMaskSettings
        )
        StudioIntSlider(
            label = stringResource(R.string.label_size),
            value = vig.size,
            min = 0,
            max = 100,
            resetValue = resetVig.size,
            neutralResetValue = 50,
            dimmed = !isVigActive,
            hapticsEnabled = state.hapticsEnabled,
            testTag = "slider_vig_size",
            onValueChange = actions.onVignetteSizeLive,
            onValueCommitted = onVigSizeCommit,
            onResetCommitted = onVigResetCommit,
            onNeutralReset = actions.onVignetteSizeNeutralReset
        )
        StudioIntSlider(
            label = stringResource(R.string.label_feather),
            value = vig.feather,
            min = 0,
            max = 100,
            resetValue = resetVig.feather,
            neutralResetValue = 50,
            dimmed = !isVigActive,
            hapticsEnabled = state.hapticsEnabled,
            testTag = "slider_vig_feather",
            onValueChange = actions.onVignetteFeatherLive,
            onValueCommitted = onVigFeatherCommit,
            onResetCommitted = onVigResetCommit,
            onNeutralReset = actions.onVignetteFeatherNeutralReset
        )
        StudioIntSlider(
            label = stringResource(R.string.label_roundness),
            value = vig.roundness,
            min = 0,
            max = 100,
            resetValue = resetVig.roundness,
            neutralResetValue = 0,
            dimmed = !isVigActive,
            hapticsEnabled = state.hapticsEnabled,
            testTag = "slider_vig_roundness",
            onValueChange = actions.onVignetteRoundnessLive,
            onValueCommitted = onVigRoundnessCommit,
            onResetCommitted = onVigResetCommit,
            onNeutralReset = actions.onVignetteRoundnessNeutralReset
        )
        StudioIntSlider(
            label = stringResource(R.string.label_stretch),
            value = vig.stretch,
            min = -100,
            max = 100,
            resetValue = resetVig.stretch,
            neutralResetValue = 0,
            dimmed = !isVigActive,
            hapticsEnabled = state.hapticsEnabled,
            testTag = "slider_vig_stretch",
            onValueChange = actions.onVignetteStretchLive,
            onValueCommitted = onVigStretchCommit,
            onResetCommitted = onVigResetCommit,
            onNeutralReset = actions.onVignetteStretchNeutralReset
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(
                onClick = actions.onCenterVignette,
                modifier = Modifier.testTag("btn_vig_center")
            ) {
                Icon(Icons.Default.CenterFocusStrong, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.center))
            }

            FilledTonalButton(
                onClick = actions.onVignetteOnFace,
                enabled = faceInFrame,
                modifier = Modifier.testTag("btn_vig_on_face")
            ) {
                Icon(Icons.Default.Face, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.on_face))
            }
        }
        if (!faceInFrame) {
            Text(
                text = if (state.faceBoxes.isEmpty()) stringResource(R.string.on_face_disabled_no_face)
                else stringResource(R.string.on_face_disabled_outside),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        ColorPalettePicker(
            title = stringResource(R.string.vignette_color),
            selectedColorArgb = vig.colorArgb,
            paletteSwatches = state.paletteSwatches,
            hapticsEnabled = state.hapticsEnabled,
            enabled = true,
            slidersDimmed = !isVigActive,
            includeNoneChip = false,
            swatchTagPrefix = "swatch_",
            customButtonTag = "btn_custom_color",
            onSelectSwatchOrNone = onVigColorDiscrete,
            onLiveCustomColor = actions.onVignetteColorLive,
            onCommitCustomColor = onVigColorCommit
        )
    }
}

@Composable
private fun BlurTabContent(
    state: EditorScreenState.Ready,
    actions: EditorTabActions
) {
    val blur = state.params.look.blur
    val resetBlur = state.lastAppliedPresetLook.blur
    val isBlurActive = blur.enabled && blur.amount > 0

    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        EffectEnableSwitchRow(
            label = stringResource(R.string.blur_enabled),
            checked = isBlurActive,
            onToggle = actions.onToggleBlurQuick,
            testTag = "btn_quick_toggle_blur"
        )

        val onBlurAmountCommit = remember(actions) { { actions.onCommitGesture("blur_amount", false) } }
        val onBlurSizeCommit = remember(actions) { { actions.onCommitGesture("blur_size", false) } }
        val onBlurFeatherCommit = remember(actions) { { actions.onCommitGesture("blur_feather", false) } }
        val onBlurResetCommit = remember(actions) { { actions.onCommitGesture(null, false) } }
        val onBlurMaskSettings = remember(actions) { { actions.onOpenMaskSettings(SubjectFocusTarget.BLUR_PROTECTION) } }

        StudioIntSlider(
            label = stringResource(R.string.label_blur_amount),
            value = blur.amount,
            min = 0,
            max = 100,
            resetValue = resetBlur.amount,
            neutralResetValue = 0,
            dimmed = !isBlurActive,
            hapticsEnabled = state.hapticsEnabled,
            testTag = "slider_blur_amount",
            onValueChange = actions.onBlurAmountLive,
            onValueCommitted = onBlurAmountCommit,
            onResetCommitted = onBlurResetCommit,
            onNeutralReset = actions.onBlurAmountNeutralReset
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(stringResource(R.string.linked_to_vignette), style = MaterialTheme.typography.bodyLarge)
            Switch(
                checked = blur.linked,
                onCheckedChange = actions.onBlurLinkedChange,
                modifier = Modifier.testTag("switch_blur_linked")
            )
        }

        SubjectProtectionInlineControl(
            label = stringResource(R.string.keep_subject_sharp),
            checked = state.params.look.subject.protectBlur,
            hasSubjectMask = state.hasSubjectMask,
            subjectStatus = state.subjectStatus,
            switchTag = "switch_blur_keep_subject_sharp",
            maskSettingsTag = "btn_blur_mask_settings",
            reasonTag = "blur_subject_status_reason",
            onCheckedChange = actions.onProtectBlurChange,
            onOpenMaskSettings = onBlurMaskSettings
        )

        if (!blur.linked) {
            StudioIntSlider(
                label = stringResource(R.string.label_blur_size),
                value = blur.size,
                min = 0,
                max = 100,
                resetValue = resetBlur.size,
                neutralResetValue = 50,
                dimmed = !isBlurActive,
                hapticsEnabled = state.hapticsEnabled,
                testTag = "slider_blur_size",
                onValueChange = actions.onBlurSizeLive,
                onValueCommitted = onBlurSizeCommit,
                onResetCommitted = onBlurResetCommit,
                onNeutralReset = actions.onBlurSizeNeutralReset
            )
            StudioIntSlider(
                label = stringResource(R.string.label_blur_feather),
                value = blur.feather,
                min = 0,
                max = 100,
                resetValue = resetBlur.feather,
                neutralResetValue = 50,
                dimmed = !isBlurActive,
                hapticsEnabled = state.hapticsEnabled,
                testTag = "slider_blur_feather",
                onValueChange = actions.onBlurFeatherLive,
                onValueCommitted = onBlurFeatherCommit,
                onResetCommitted = onBlurResetCommit,
                onNeutralReset = actions.onBlurFeatherNeutralReset
            )
        }
    }
}

@Composable
private fun EffectEnableSwitchRow(
    label: String,
    checked: Boolean,
    onToggle: () -> Unit,
    testTag: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = { onToggle() }
            )
            .padding(horizontal = 4.dp)
            .testTag(testTag),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge
        )
        Switch(
            checked = checked,
            onCheckedChange = null
        )
    }
}

@Composable
private fun SubjectProtectionInlineControl(
    label: String,
    checked: Boolean,
    hasSubjectMask: Boolean,
    subjectStatus: SubjectStatus,
    switchTag: String,
    maskSettingsTag: String,
    reasonTag: String,
    onCheckedChange: (Boolean) -> Unit,
    onOpenMaskSettings: () -> Unit
) {
    val reasonText = when (subjectStatus) {
        SubjectStatus.FINDING -> stringResource(R.string.subject_status_finding)
        SubjectStatus.DOWNLOADING_MODEL -> stringResource(R.string.subject_status_downloading)
        SubjectStatus.FOUND -> stringResource(R.string.subject_status_found)
        SubjectStatus.NO_SUBJECT -> stringResource(R.string.subject_status_none)
        SubjectStatus.UNAVAILABLE -> stringResource(R.string.subject_status_unavailable)
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
                color = if (hasSubjectMask) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                maxLines = 2
            )
            if (!hasSubjectMask) {
                Text(
                    text = reasonText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag(reasonTag)
                )
            }
        }
        TextButton(
            onClick = onOpenMaskSettings,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag(maskSettingsTag)
        ) {
            Text(stringResource(R.string.mask_settings))
            Spacer(Modifier.width(2.dp))
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
        }
        Switch(
            checked = checked,
            enabled = hasSubjectMask,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(switchTag)
        )
    }
}

private fun targetLabelRes(target: AdjustTarget): Int = when (target) {
    AdjustTarget.IMAGE -> R.string.target_image
    AdjustTarget.SUBJECT -> R.string.target_subject
    AdjustTarget.BACKGROUND -> R.string.target_background
}

private fun targetIconRes(target: AdjustTarget): Int = when (target) {
    AdjustTarget.IMAGE -> R.drawable.ic_target_image
    AdjustTarget.SUBJECT -> R.drawable.ic_target_subject
    AdjustTarget.BACKGROUND -> R.drawable.ic_target_background
}

private fun otherTargetsMask(
    adjust: AdjustParams,
    activeTarget: AdjustTarget,
    valueSelector: (ToneAdjust) -> Int
): Int {
    var mask = 0
    if (activeTarget != AdjustTarget.IMAGE && valueSelector(adjust.image) != 0) mask = mask or 1
    if (activeTarget != AdjustTarget.SUBJECT && valueSelector(adjust.subject) != 0) mask = mask or 2
    if (activeTarget != AdjustTarget.BACKGROUND && valueSelector(adjust.background) != 0) mask = mask or 4
    return mask
}

@Composable
private fun AdjustOtherTargetIndicators(
    paramKey: String,
    otherMask: Int,
    onSelectTarget: (AdjustTarget) -> Unit
) {
    androidx.compose.runtime.SideEffect {
        if (com.example.diagnostics.SweepInstrumentationCounters.active) {
            com.example.diagnostics.SweepInstrumentationCounters.otherTargetIndicatorsRecompositions.incrementAndGet()
        }
    }
    if (otherMask == 0) return
    AdjustTarget.entries.forEachIndexed { idx, other ->
        if ((otherMask and (1 shl idx)) != 0) {
            val targetLabel = stringResource(targetLabelRes(other))
            val desc = stringResource(R.string.target_edited_switch_to, targetLabel)
            val onClick = remember(onSelectTarget, other) { { onSelectTarget(other) } }
            Box(
                contentAlignment = Alignment.BottomCenter,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onClick)
                    .semantics(mergeDescendants = true) {
                        contentDescription = desc
                    }
                    .testTag("adj_indicator_${paramKey}_${other.name.lowercase()}")
                    .padding(bottom = 4.dp)
            ) {
                Icon(
                    painter = painterResource(targetIconRes(other)),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AdjustTargetSelectorRow(
    activeTarget: AdjustTarget,
    hasSubjectMask: Boolean,
    onSelectTarget: (AdjustTarget) -> Unit
) {
    val targets = AdjustTarget.entries
    SingleChoiceSegmentedButtonRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 2.dp)
            .testTag("adjust_target_selector")
    ) {
        androidx.compose.runtime.SideEffect {
            if (com.example.diagnostics.SweepInstrumentationCounters.active) {
                com.example.diagnostics.SweepInstrumentationCounters.adjustTargetRowRecompositions.incrementAndGet()
            }
        }
        targets.forEachIndexed { index, target ->
            val segEnabled = target == AdjustTarget.IMAGE || hasSubjectMask
            val label = stringResource(targetLabelRes(target))
            val onClick = remember(onSelectTarget, target) { { onSelectTarget(target) } }
            Box(modifier = Modifier.weight(1f)) {
                this@SingleChoiceSegmentedButtonRow.SegmentedButton(
                    selected = activeTarget == target,
                    onClick = onClick,
                    enabled = segEnabled,
                    shape = SegmentedButtonDefaults.itemShape(index = index, count = targets.size),
                    icon = {
                        Icon(
                            painter = painterResource(targetIconRes(target)),
                            contentDescription = null,
                            tint = LocalContentColor.current,
                            modifier = Modifier.size(20.dp)
                        )
                    },
                    label = {
                        Text(
                            text = label,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("adjust_target_${target.name.lowercase()}")
                )
                if (!segEnabled) {
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .pointerInput(target, onSelectTarget) {
                                detectTapGestures { onSelectTarget(target) }
                            }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AdjustFooterRow(
    activeTarget: AdjustTarget,
    isNeutral: Boolean,
    onOpenEdgeSettings: () -> Unit,
    onResetTarget: () -> Unit
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        TextButton(
            onClick = onOpenEdgeSettings,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag("btn_adjust_edge_settings")
        ) {
            Text(stringResource(R.string.edge_settings))
            Spacer(Modifier.width(2.dp))
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
        }

        if (!isNeutral) {
            TextButton(
                onClick = onResetTarget,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("btn_reset_adjust_target")
            ) {
                Text(stringResource(R.string.reset_target, stringResource(targetLabelRes(activeTarget))))
            }
        }
    }
}

@Composable
private fun AdjustTabContent(
    state: EditorScreenState.Ready,
    actions: EditorTabActions,
    scrollState: ScrollState
) {
    val activeTarget = state.activeAdjustTarget
    val allAdjust = state.params.look.adjust
    val adj = allAdjust.forTarget(activeTarget)
    val resetAdj = state.lastAppliedPresetLook.adjust.forTarget(activeTarget)

    val onResetCommit = remember(actions) { { actions.onCommitGesture(null, false) } }
    val onBrightnessChange = remember(actions, activeTarget) { { v: Int -> actions.onBrightnessLive(v, activeTarget) } }
    val onBrightnessCommit = remember(actions, activeTarget) { { actions.onCommitGesture("adj_brightness_${activeTarget.name}", false) } }
    val onContrastChange = remember(actions, activeTarget) { { v: Int -> actions.onContrastLive(v, activeTarget) } }
    val onContrastCommit = remember(actions, activeTarget) { { actions.onCommitGesture("adj_contrast_${activeTarget.name}", false) } }
    val onShadowsChange = remember(actions, activeTarget) { { v: Int -> actions.onShadowsLive(v, activeTarget) } }
    val onShadowsCommit = remember(actions, activeTarget) { { actions.onCommitGesture("adj_shadows_${activeTarget.name}", false) } }
    val onHighlightsChange = remember(actions, activeTarget) { { v: Int -> actions.onHighlightsLive(v, activeTarget) } }
    val onHighlightsCommit = remember(actions, activeTarget) { { actions.onCommitGesture("adj_highlights_${activeTarget.name}", false) } }
    val onSaturationChange = remember(actions, activeTarget) { { v: Int -> actions.onSaturationLive(v, activeTarget) } }
    val onSaturationCommit = remember(actions, activeTarget) { { actions.onCommitGesture("adj_saturation_${activeTarget.name}", false) } }
    val onWarmthChange = remember(actions, activeTarget) { { v: Int -> actions.onWarmthLive(v, activeTarget) } }
    val onWarmthCommit = remember(actions, activeTarget) { { actions.onCommitGesture("adj_warmth_${activeTarget.name}", false) } }
    val onEdgeSettingsClick = remember(actions) { { actions.onOpenMaskSettings(SubjectFocusTarget.EDGE) } }
    val onResetTargetClick = remember(actions, activeTarget) { { actions.onResetAdjustTarget(activeTarget) } }

    val brightnessOtherMask = otherTargetsMask(allAdjust, activeTarget) { it.brightness }
    val contrastOtherMask = otherTargetsMask(allAdjust, activeTarget) { it.contrast }
    val shadowsOtherMask = otherTargetsMask(allAdjust, activeTarget) { it.shadows }
    val highlightsOtherMask = otherTargetsMask(allAdjust, activeTarget) { it.highlights }
    val saturationOtherMask = otherTargetsMask(allAdjust, activeTarget) { it.saturation }
    val warmthOtherMask = otherTargetsMask(allAdjust, activeTarget) { it.warmth }

    val brightnessTrailing: (@Composable RowScope.() -> Unit) = remember(brightnessOtherMask, actions.onSelectAdjustTarget) {
        { AdjustOtherTargetIndicators("brightness", brightnessOtherMask, actions.onSelectAdjustTarget) }
    }
    val contrastTrailing: (@Composable RowScope.() -> Unit) = remember(contrastOtherMask, actions.onSelectAdjustTarget) {
        { AdjustOtherTargetIndicators("contrast", contrastOtherMask, actions.onSelectAdjustTarget) }
    }
    val shadowsTrailing: (@Composable RowScope.() -> Unit) = remember(shadowsOtherMask, actions.onSelectAdjustTarget) {
        { AdjustOtherTargetIndicators("shadows", shadowsOtherMask, actions.onSelectAdjustTarget) }
    }
    val highlightsTrailing: (@Composable RowScope.() -> Unit) = remember(highlightsOtherMask, actions.onSelectAdjustTarget) {
        { AdjustOtherTargetIndicators("highlights", highlightsOtherMask, actions.onSelectAdjustTarget) }
    }
    val saturationTrailing: (@Composable RowScope.() -> Unit) = remember(saturationOtherMask, actions.onSelectAdjustTarget) {
        { AdjustOtherTargetIndicators("saturation", saturationOtherMask, actions.onSelectAdjustTarget) }
    }
    val warmthTrailing: (@Composable RowScope.() -> Unit) = remember(warmthOtherMask, actions.onSelectAdjustTarget) {
        { AdjustOtherTargetIndicators("warmth", warmthOtherMask, actions.onSelectAdjustTarget) }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        AdjustTargetSelectorRow(
            activeTarget = activeTarget,
            hasSubjectMask = state.hasSubjectMask,
            onSelectTarget = actions.onSelectAdjustTarget
        )

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(scrollState),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            StudioIntSlider(
                label = stringResource(R.string.label_brightness),
                value = adj.brightness, min = -100, max = 100, resetValue = resetAdj.brightness, neutralResetValue = 0,
                hapticsEnabled = state.hapticsEnabled, testTag = "slider_adj_brightness",
                labelTrailingContent = brightnessTrailing,
                onValueChange = onBrightnessChange,
                onValueCommitted = onBrightnessCommit,
                onResetCommitted = onResetCommit
            )
            StudioIntSlider(
                label = stringResource(R.string.label_contrast),
                value = adj.contrast, min = -100, max = 100, resetValue = resetAdj.contrast, neutralResetValue = 0,
                hapticsEnabled = state.hapticsEnabled, testTag = "slider_adj_contrast",
                labelTrailingContent = contrastTrailing,
                onValueChange = onContrastChange,
                onValueCommitted = onContrastCommit,
                onResetCommitted = onResetCommit
            )
            StudioIntSlider(
                label = stringResource(R.string.label_shadows),
                value = adj.shadows, min = -100, max = 100, resetValue = resetAdj.shadows, neutralResetValue = 0,
                hapticsEnabled = state.hapticsEnabled, testTag = "slider_adj_shadows",
                labelTrailingContent = shadowsTrailing,
                onValueChange = onShadowsChange,
                onValueCommitted = onShadowsCommit,
                onResetCommitted = onResetCommit
            )
            StudioIntSlider(
                label = stringResource(R.string.label_highlights),
                value = adj.highlights, min = -100, max = 100, resetValue = resetAdj.highlights, neutralResetValue = 0,
                hapticsEnabled = state.hapticsEnabled, testTag = "slider_adj_highlights",
                labelTrailingContent = highlightsTrailing,
                onValueChange = onHighlightsChange,
                onValueCommitted = onHighlightsCommit,
                onResetCommitted = onResetCommit
            )
            StudioIntSlider(
                label = stringResource(R.string.label_saturation),
                value = adj.saturation, min = -100, max = 100, resetValue = resetAdj.saturation, neutralResetValue = 0,
                hapticsEnabled = state.hapticsEnabled, testTag = "slider_adj_saturation",
                labelTrailingContent = saturationTrailing,
                onValueChange = onSaturationChange,
                onValueCommitted = onSaturationCommit,
                onResetCommitted = onResetCommit
            )
            StudioIntSlider(
                label = stringResource(R.string.label_warmth),
                value = adj.warmth, min = -100, max = 100, resetValue = resetAdj.warmth, neutralResetValue = 0,
                hapticsEnabled = state.hapticsEnabled, testTag = "slider_adj_warmth",
                labelTrailingContent = warmthTrailing,
                onValueChange = onWarmthChange,
                onValueCommitted = onWarmthCommit,
                onResetCommitted = onResetCommit
            )

            AdjustFooterRow(
                activeTarget = activeTarget,
                isNeutral = adj.isNeutral(),
                onOpenEdgeSettings = onEdgeSettingsClick,
                onResetTarget = onResetTargetClick
            )
        }
    }
}

@Composable
private fun SubjectTabContent(
    state: EditorScreenState.Ready,
    actions: EditorTabActions,
    scrollState: ScrollState,
    subjectFocusRequest: Pair<SubjectFocusTarget, Int>?,
    onSubjectFocusHandled: () -> Unit
) {
    val subj = state.params.look.subject
    val resetSubj = state.lastAppliedPresetLook.subject
    val controlsEnabled = state.hasSubjectMask
    val latestControlsEnabled by rememberUpdatedState(controlsEnabled)
    val latestOnShowMaskPressChange by rememberUpdatedState(actions.onShowMaskPressChange)

    var protectVignetteOffsetY by remember { mutableIntStateOf(0) }
    var protectBlurOffsetY by remember { mutableIntStateOf(0) }
    var edgeSectionOffsetY by remember { mutableIntStateOf(0) }
    var vignetteProtectionExpanded by remember { mutableStateOf(false) }
    var blurProtectionExpanded by remember { mutableStateOf(false) }
    val vigChevronRotation by animateFloatAsState(
        targetValue = if (vignetteProtectionExpanded) 180f else 0f,
        label = "vigProtectionChevron"
    )
    val blurChevronRotation by animateFloatAsState(
        targetValue = if (blurProtectionExpanded) 180f else 0f,
        label = "blurProtectionChevron"
    )
    val vignetteHighlightAlpha = remember { Animatable(0f) }
    val blurHighlightAlpha = remember { Animatable(0f) }
    val edgeHighlightAlpha = remember { Animatable(0f) }

    LaunchedEffect(subjectFocusRequest, state.activeTab) {
        if (state.activeTab != EditorTab.SUBJECT) return@LaunchedEffect
        val req = subjectFocusRequest ?: return@LaunchedEffect
        kotlinx.coroutines.yield()
        val targetY = when (req.first) {
            SubjectFocusTarget.VIGNETTE_PROTECTION -> protectVignetteOffsetY
            SubjectFocusTarget.BLUR_PROTECTION -> protectBlurOffsetY
            SubjectFocusTarget.EDGE -> edgeSectionOffsetY
        }
        scrollState.animateScrollTo(targetY.coerceAtLeast(0))
        val anim = when (req.first) {
            SubjectFocusTarget.VIGNETTE_PROTECTION -> vignetteHighlightAlpha
            SubjectFocusTarget.BLUR_PROTECTION -> blurHighlightAlpha
            SubjectFocusTarget.EDGE -> edgeHighlightAlpha
        }
        anim.snapTo(1f)
        anim.animateTo(0f, tween(durationMillis = 300))
        onSubjectFocusHandled()
    }

    val statusText = when (state.subjectStatus) {
        SubjectStatus.FINDING -> stringResource(R.string.subject_status_finding)
        SubjectStatus.DOWNLOADING_MODEL -> stringResource(R.string.subject_status_downloading)
        SubjectStatus.FOUND -> stringResource(R.string.subject_status_found)
        SubjectStatus.NO_SUBJECT -> stringResource(R.string.subject_status_none)
        SubjectStatus.UNAVAILABLE -> stringResource(R.string.subject_status_unavailable)
    }

    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = statusText,
                style = MaterialTheme.typography.titleSmall,
                color = if (controlsEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("subject_status_text")
            )
            if (state.subjectStatus == SubjectStatus.UNAVAILABLE || state.subjectStatus == SubjectStatus.NO_SUBJECT) {
                TextButton(onClick = actions.onRetrySegmentation, modifier = Modifier.testTag("btn_retry_subject")) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.retry))
                }
            }
        }

        if (!controlsEnabled) {
            Text(
                text = stringResource(R.string.subject_controls_disabled_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.28f * vignetteHighlightAlpha.value))
                    .onGloballyPositioned { protectVignetteOffsetY = it.positionInParent().y.toInt() }
                    .padding(horizontal = 4.dp, vertical = 2.dp)
                    .testTag("subject_row_protect_vignette"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { vignetteProtectionExpanded = !vignetteProtectionExpanded }
                        .padding(end = 8.dp)
                        .testTag("toggle_protect_vignette_expand"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = if (controlsEnabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                        modifier = Modifier.rotate(vigChevronRotation)
                    )
                    Text(
                        text = stringResource(R.string.protect_from_vignette),
                        color = if (controlsEnabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                    )
                }
                Switch(
                    checked = subj.protectVignette,
                    enabled = controlsEnabled,
                    onCheckedChange = actions.onProtectVignetteChange,
                    modifier = Modifier.testTag("switch_protect_vignette")
                )
            }
            AnimatedVisibility(visible = vignetteProtectionExpanded) {
                StudioIntSlider(
                    label = stringResource(R.string.label_strength),
                    value = subj.vignetteProtection, min = 0, max = 100, resetValue = resetSubj.vignetteProtection, neutralResetValue = 100,
                    enabled = controlsEnabled, hapticsEnabled = state.hapticsEnabled, testTag = "slider_vignette_protection",
                    onValueChange = actions.onVignetteProtectionLive,
                    onValueCommitted = { actions.onCommitGesture("subj_vig_protection", false) },
                    onResetCommitted = { actions.onCommitGesture(null, false) },
                    modifier = Modifier.padding(start = 16.dp)
                )
            }
        }

        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.28f * blurHighlightAlpha.value))
                    .onGloballyPositioned { protectBlurOffsetY = it.positionInParent().y.toInt() }
                    .padding(horizontal = 4.dp, vertical = 2.dp)
                    .testTag("subject_row_protect_blur"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { blurProtectionExpanded = !blurProtectionExpanded }
                        .padding(end = 8.dp)
                        .testTag("toggle_protect_blur_expand"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = if (controlsEnabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                        modifier = Modifier.rotate(blurChevronRotation)
                    )
                    Text(
                        text = stringResource(R.string.protect_from_blur),
                        color = if (controlsEnabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                    )
                }
                Switch(
                    checked = subj.protectBlur,
                    enabled = controlsEnabled,
                    onCheckedChange = actions.onProtectBlurChange,
                    modifier = Modifier.testTag("switch_protect_blur")
                )
            }
            AnimatedVisibility(visible = blurProtectionExpanded) {
                StudioIntSlider(
                    label = stringResource(R.string.label_strength),
                    value = subj.blurProtection, min = 0, max = 100, resetValue = resetSubj.blurProtection, neutralResetValue = 100,
                    enabled = controlsEnabled, hapticsEnabled = state.hapticsEnabled, testTag = "slider_blur_protection",
                    onValueChange = actions.onBlurProtectionLive,
                    onValueCommitted = { actions.onCommitGesture("subj_blur_protection", false) },
                    onResetCommitted = { actions.onCommitGesture(null, false) },
                    modifier = Modifier.padding(start = 16.dp)
                )
            }
        }

        // Background section
        Text(
            text = stringResource(R.string.section_background),
            style = MaterialTheme.typography.titleSmall,
            color = if (controlsEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
            modifier = Modifier.padding(top = 4.dp).testTag("section_background_header")
        )

        ColorPalettePicker(
            title = stringResource(R.string.label_bg_fill_color),
            selectedColorArgb = subj.bgFillColorArgb,
            paletteSwatches = state.paletteSwatches,
            hapticsEnabled = state.hapticsEnabled,
            enabled = controlsEnabled,
            includeNoneChip = true,
            swatchTagPrefix = "bg_swatch_",
            customButtonTag = "btn_bg_custom_color",
            noneChipTag = "chip_bg_fill_none",
            onSelectSwatchOrNone = actions.onBgFillColorDiscrete,
            onLiveCustomColor = actions.onBgFillColorLive,
            onCommitCustomColor = { actions.onCommitGesture("subj_bg_fill", false) }
        )

        // Edge section
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.28f * edgeHighlightAlpha.value))
                .onGloballyPositioned { edgeSectionOffsetY = it.positionInParent().y.toInt() }
                .padding(horizontal = 4.dp, vertical = 2.dp)
                .testTag("subject_section_edge"),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Text(
                text = stringResource(R.string.section_edge),
                style = MaterialTheme.typography.titleSmall,
                color = if (controlsEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                modifier = Modifier.padding(top = 2.dp).testTag("section_edge_header")
            )

            StudioIntSlider(
                label = stringResource(R.string.label_edge_shift),
                value = subj.edgeShift, min = -100, max = 100, resetValue = resetSubj.edgeShift, neutralResetValue = 0,
                enabled = controlsEnabled, hapticsEnabled = state.hapticsEnabled, testTag = "slider_subject_edge_shift",
                onValueChange = actions.onEdgeShiftLive,
                onValueCommitted = { actions.onCommitGesture("subj_edge_shift", false) },
                onResetCommitted = { actions.onCommitGesture(null, false) }
            )

            StudioIntSlider(
                label = stringResource(R.string.label_edge_softness),
                value = subj.edgeSoftness, min = 0, max = 100, resetValue = resetSubj.edgeSoftness, neutralResetValue = 30,
                enabled = controlsEnabled, hapticsEnabled = state.hapticsEnabled, testTag = "slider_subject_edge",
                onValueChange = actions.onEdgeSoftnessLive,
                onValueCommitted = { actions.onCommitGesture("subj_edge", false) },
                onResetCommitted = { actions.onCommitGesture(null, false) }
            )

            StudioIntSlider(
                label = stringResource(R.string.label_edge_cleanup),
                value = subj.edgeCleanup, min = 0, max = 100, resetValue = resetSubj.edgeCleanup, neutralResetValue = 60,
                enabled = controlsEnabled, hapticsEnabled = state.hapticsEnabled, testTag = "slider_subject_edge_cleanup",
                onValueChange = actions.onEdgeCleanupLive,
                onValueCommitted = { actions.onCommitGesture("subj_edge_cleanup", false) },
                onResetCommitted = { actions.onCommitGesture(null, false) }
            )
        }

        Surface(
            color = if (controlsEnabled) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .clip(RoundedCornerShape(12.dp))
                .pointerInput(controlsEnabled) {
                    if (!controlsEnabled) return@pointerInput
                    detectTapGestures(
                        onPress = {
                            if (!latestControlsEnabled) return@detectTapGestures
                            latestOnShowMaskPressChange(true)
                            try {
                                awaitRelease()
                            } finally {
                                latestOnShowMaskPressChange(false)
                            }
                        }
                    )
                }
                .testTag("btn_hold_show_mask")
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = stringResource(R.string.show_mask),
                    style = MaterialTheme.typography.labelLarge,
                    color = if (controlsEnabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PresetsTabContent(
    state: EditorScreenState.Ready,
    onApplyPreset: (Preset) -> Unit,
    onApplyMyEdit: () -> Unit,
    onPresetIntensityLive: (Int) -> Unit,
    onCommitGesture: (String?, Boolean) -> Unit,
    onRequestSavePreset: () -> Unit,
    onRenamePreset: (Preset, String) -> Unit,
    onDeletePreset: (Preset) -> Unit,
    onSetDefaultLook: (String, Look) -> Unit,
    onRequestSharePreset: (initialName: String, look: Look, isMyEdit: Boolean) -> Unit,
    onRequestImportPreset: () -> Unit
) {
    var menuPreset by remember { mutableStateOf<Preset?>(null) }
    var showMyEditMenu by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<Preset?>(null) }
    var deleteTarget by remember { mutableStateOf<Preset?>(null) }

    val myEditLook = state.params.myEditLook
    val isMyEditAvailable = myEditLook != null
    val isMyEditSelected = myEditLook != null && state.params.look.approxEquals(myEditLook)
    val activePreset = state.presets.firstOrNull { it.id == state.activePresetId }
    val exactActivePreset = state.presets.firstOrNull {
        it.id == state.activePresetId && state.params.look.approxEquals(it.look)
    }
    val intensityDisabledReason: String? = when {
        state.activePresetId == null && isMyEditSelected ->
            stringResource(R.string.preset_intensity_disabled_my_edit)
        activePreset == null ->
            stringResource(R.string.preset_intensity_disabled_no_preset)
        activePreset.id == com.example.model.BuiltInPresets.NONE.id ->
            stringResource(R.string.preset_intensity_disabled_none)
        activePreset.look.subject.bgFillColorArgb != null ->
            stringResource(R.string.preset_intensity_disabled_bg_fill)
        !state.params.look.approxEquals(activePreset.look.scaledByIntensity(state.params.presetIntensity)) ->
            stringResource(R.string.preset_intensity_disabled_edited)
        else -> null
    }
    val intensityEnabled = intensityDisabledReason == null

    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        LazyRow(
            modifier = Modifier.testTag("presets_lazy_row"),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(vertical = 2.dp)
        ) {
            item(key = "__my_edit__") {
                val myThumb: Bitmap? = state.presetThumbnails[com.example.ui.EditorViewModel.MY_EDIT_THUMB_KEY]
                Box {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(
                            width = if (isMyEditSelected) 2.dp else 1.dp,
                            color = if (isMyEditSelected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurface.copy(alpha = if (isMyEditAvailable) 0.16f else 0.08f)
                        ),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier
                            .width(92.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .combinedClickable(
                                enabled = isMyEditAvailable,
                                onClick = onApplyMyEdit,
                                onLongClick = { if (isMyEditAvailable) showMyEditMenu = true }
                            )
                            .testTag("preset_card_my_edit")
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(84.dp)
                                    .background(Color(0xFF121216))
                                    .padding(2.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                if (myThumb != null && !myThumb.isRecycled) {
                                    Image(
                                        bitmap = myThumb.asImageBitmap(),
                                        contentDescription = stringResource(R.string.my_edit),
                                        contentScale = ContentScale.Fit,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                } else {
                                    Text(
                                        text = stringResource(R.string.my_edit),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                                    )
                                }
                            }
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.my_edit),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (isMyEditAvailable) MaterialTheme.colorScheme.onSurface
                                    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    DropdownMenu(
                        expanded = showMyEditMenu,
                        onDismissRequest = { showMyEditMenu = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.share)) },
                            onClick = {
                                showMyEditMenu = false
                                val lookToShare = myEditLook ?: state.params.look
                                onRequestSharePreset("", lookToShare, true)
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.save_as_preset)) },
                            onClick = {
                                showMyEditMenu = false
                                onApplyMyEdit()
                                onRequestSavePreset()
                            }
                        )
                    }
                }
            }

            items(state.presets, key = { it.id }) { preset ->
                val isActivePreset = state.activePresetId == preset.id
                val isEdited = isActivePreset && !state.params.look.approxEquals(
                    preset.look.scaledByIntensity(state.params.presetIntensity)
                )
                val isExactSelected = isActivePreset && !isEdited
                val thumb: Bitmap? = state.presetThumbnails[preset.id]

                Box {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(
                            width = if (isExactSelected) 2.dp else 1.dp,
                            color = if (isExactSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.16f)
                        ),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier
                            .width(92.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .combinedClickable(
                                onClick = { onApplyPreset(preset) },
                                onLongClick = { menuPreset = preset }
                            )
                            .testTag("preset_card_${preset.id}")
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(84.dp)
                                    .background(Color(0xFF121216))
                                    .padding(2.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                if (thumb != null && !thumb.isRecycled) {
                                    Image(
                                        bitmap = thumb.asImageBitmap(),
                                        contentDescription = preset.name,
                                        contentScale = ContentScale.Fit,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                }
                            }
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                            ) {
                                Text(
                                    text = preset.name,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (isEdited) {
                                    Text(
                                        text = stringResource(R.string.edited_badge),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                        softWrap = false,
                                        modifier = Modifier.testTag("preset_edited_badge_${preset.id}")
                                    )
                                }
                            }
                        }
                    }

                    DropdownMenu(
                        expanded = menuPreset?.id == preset.id,
                        onDismissRequest = { menuPreset = null }
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.share)) },
                            modifier = Modifier.testTag("menu_share_preset"),
                            onClick = {
                                menuPreset = null
                                onRequestSharePreset(preset.name, preset.look, false)
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.set_as_default_look)) },
                            onClick = {
                                menuPreset = null
                                onSetDefaultLook(preset.name, preset.look)
                            }
                        )
                        if (!preset.isBuiltIn) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.rename)) },
                                onClick = {
                                    menuPreset = null
                                    renameTarget = preset
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.delete)) },
                                onClick = {
                                    menuPreset = null
                                    deleteTarget = preset
                                }
                            )
                        }
                    }
                }
            }
        }

        Column(modifier = Modifier.fillMaxWidth()) {
            StudioIntSlider(
                label = stringResource(R.string.label_intensity),
                value = state.params.presetIntensity,
                min = 0,
                max = 100,
                resetValue = 100,
                neutralResetValue = 100,
                enabled = intensityEnabled,
                dimmed = !intensityEnabled,
                hapticsEnabled = state.hapticsEnabled,
                testTag = "slider_preset_intensity",
                onValueChange = { onPresetIntensityLive(it) },
                onValueCommitted = { onCommitGesture(null, false) },
                onResetCommitted = { onCommitGesture(null, false) }
            )
            Text(
                text = intensityDisabledReason ?: "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 18.dp)
                    .padding(horizontal = 2.dp)
                    .testTag("preset_intensity_reason")
            )
        }

        FilledTonalButton(
            onClick = onRequestSavePreset,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("btn_save_current_preset")
        ) {
            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.save_current_as_preset))
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = {
                    if (exactActivePreset != null) {
                        onRequestSharePreset(exactActivePreset.name, exactActivePreset.look, false)
                    } else {
                        onRequestSharePreset("", state.params.look, true)
                    }
                },
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("btn_share_preset")
            ) {
                Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.share), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }

            OutlinedButton(
                onClick = onRequestImportPreset,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("btn_import_preset")
            ) {
                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.import_preset), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }

    renameTarget?.let { target ->
        PresetNameDialog(
            title = stringResource(R.string.rename_preset),
            initialName = target.name,
            existingNames = state.presets.filter { it.id != target.id }.map { it.name },
            onDismiss = { renameTarget = null },
            onConfirm = { newName ->
                onRenamePreset(target, newName)
                renameTarget = null
            }
        )
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text(stringResource(R.string.delete_preset_title)) },
            text = { Text(stringResource(R.string.delete_preset_message, target.name)) },
            confirmButton = {
                TextButton(onClick = {
                    onDeletePreset(target)
                    deleteTarget = null
                }) {
                    Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }
}
