package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.example.R
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Reusable swatch row + HSB/Hex custom picker used by both Vignette Color and Background Fill Color.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ColorPalettePicker(
    title: String,
    selectedColorArgb: Long?,
    paletteSwatches: List<Long>,
    hapticsEnabled: Boolean,
    enabled: Boolean = true,
    slidersDimmed: Boolean = false,
    includeNoneChip: Boolean = false,
    swatchTagPrefix: String = "swatch_",
    customButtonTag: String = "btn_custom_color",
    noneChipTag: String = "chip_color_none",
    onSelectSwatchOrNone: (Long?) -> Unit,
    onLiveCustomColor: (Long) -> Unit,
    onCommitCustomColor: () -> Unit
) {
    val latestEnabled by rememberUpdatedState(enabled)
    val latestOnSelectSwatchOrNone by rememberUpdatedState(onSelectSwatchOrNone)

    var showCustomColor by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
        )
        FilterChip(
            selected = showCustomColor,
            enabled = enabled,
            onClick = { showCustomColor = !showCustomColor },
            leadingIcon = { Icon(Icons.Default.Palette, contentDescription = null, modifier = Modifier.size(16.dp)) },
            label = { Text(stringResource(R.string.color_custom)) },
            modifier = Modifier.testTag(customButtonTag)
        )
    }

    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (includeNoneChip) {
            FilterChip(
                selected = selectedColorArgb == null && !showCustomColor,
                enabled = enabled,
                onClick = {
                    showCustomColor = false
                    latestOnSelectSwatchOrNone(null)
                },
                label = { Text(stringResource(R.string.color_none)) },
                modifier = Modifier.align(Alignment.CenterVertically).testTag(noneChipTag)
            )
        }
        val baseSwatches = listOf(0xFF000000L, 0xFFFFFFFFL) + paletteSwatches
        baseSwatches.forEachIndexed { idx, argb ->
            val selected = selectedColorArgb == argb && !showCustomColor
            val swatchAlpha = if (enabled) 1f else 0.38f
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(Color(argb).copy(alpha = swatchAlpha))
                    .border(
                        width = if (selected) 3.dp else 1.dp,
                        color = if (selected && enabled) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.4f * swatchAlpha),
                        shape = CircleShape
                    )
                    .pointerInput(argb, enabled) {
                        if (!enabled) return@pointerInput
                        detectTapGestures(onTap = {
                            if (!latestEnabled) return@detectTapGestures
                            showCustomColor = false
                            latestOnSelectSwatchOrNone(argb)
                        })
                    }
                    .testTag("${swatchTagPrefix}$idx")
            )
        }
    }

    if (showCustomColor && enabled) {
        CustomHsbColorSection(
            colorArgb = selectedColorArgb ?: 0xFF000000L,
            hapticsEnabled = hapticsEnabled,
            slidersDimmed = slidersDimmed,
            onColorChange = onLiveCustomColor,
            onColorCommit = onCommitCustomColor
        )
    }
}

@Composable
fun CustomHsbColorSection(
    colorArgb: Long,
    hapticsEnabled: Boolean,
    slidersDimmed: Boolean = false,
    onColorChange: (Long) -> Unit,
    onColorCommit: () -> Unit
) {
    // Derive HSB synchronously from colorArgb; keep only indeterminate hue/sat for achromatic (black/grey) states.
    val initialHsv = remember {
        FloatArray(3).also { android.graphics.Color.colorToHSV(colorArgb.toInt(), it) }
    }
    var fallbackHue by remember { mutableFloatStateOf(initialHsv[0]) }
    var fallbackSat by remember { mutableFloatStateOf(initialHsv[1]) }

    val derivedHsv = remember(colorArgb) {
        FloatArray(3).also { android.graphics.Color.colorToHSV(colorArgb.toInt(), it) }
    }
    val effectiveHue = if (derivedHsv[1] > 1e-4f && derivedHsv[2] > 1e-4f) {
        derivedHsv[0].also { fallbackHue = it }
    } else {
        fallbackHue
    }
    val effectiveSat = if (derivedHsv[2] > 1e-4f) {
        derivedHsv[1].also { fallbackSat = it }
    } else {
        fallbackSat
    }
    val effectiveVal = derivedHsv[2]

    val latestHue by rememberUpdatedState(effectiveHue)
    val latestSat by rememberUpdatedState(effectiveSat)
    val latestVal by rememberUpdatedState(effectiveVal)
    val latestOnColorChange by rememberUpdatedState(onColorChange)
    val latestOnColorCommit by rememberUpdatedState(onColorCommit)

    var lastTrackedColor by remember { mutableLongStateOf(colorArgb) }
    var hexText by remember {
        mutableStateOf(String.format(Locale.US, "#%06X", colorArgb.toInt() and 0xFFFFFF))
    }
    var hexError by remember { mutableStateOf(false) }
    if (lastTrackedColor != colorArgb) {
        lastTrackedColor = colorArgb
        val currentClean = hexText.trim().removePrefix("#")
        val currentRgb = if (currentClean.length == 6 && currentClean.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
            currentClean.toLong(16)
        } else {
            null
        }
        val targetRgb = colorArgb and 0xFFFFFFL
        if (currentRgb != targetRgb) {
            hexText = String.format(Locale.US, "#%06X", targetRgb.toInt())
            hexError = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
            .padding(8.dp)
    ) {
        StudioIntSlider(
            label = stringResource(R.string.label_hue),
            value = effectiveHue.roundToInt().coerceIn(0, 360),
            min = 0,
            max = 360,
            resetValue = 0,
            neutralResetValue = null,
            dimmed = slidersDimmed,
            hapticsEnabled = hapticsEnabled,
            testTag = "slider_color_hue",
            onValueChange = { h ->
                val hf = h.toFloat().coerceIn(0f, 360f)
                fallbackHue = hf
                val c = android.graphics.Color.HSVToColor(floatArrayOf(hf, latestSat, latestVal))
                latestOnColorChange((c.toLong() and 0x00FFFFFFL) or 0xFF000000L)
            },
            onValueCommitted = { latestOnColorCommit() }
        )
        StudioIntSlider(
            label = stringResource(R.string.label_saturation),
            value = (effectiveSat * 100f).roundToInt().coerceIn(0, 100),
            min = 0,
            max = 100,
            resetValue = 0,
            neutralResetValue = null,
            dimmed = slidersDimmed,
            hapticsEnabled = hapticsEnabled,
            testTag = "slider_color_sat",
            onValueChange = { s ->
                val sf = (s / 100f).coerceIn(0f, 1f)
                fallbackSat = sf
                val c = android.graphics.Color.HSVToColor(floatArrayOf(latestHue, sf, latestVal))
                latestOnColorChange((c.toLong() and 0x00FFFFFFL) or 0xFF000000L)
            },
            onValueCommitted = { latestOnColorCommit() }
        )
        StudioIntSlider(
            label = stringResource(R.string.label_brightness),
            value = (effectiveVal * 100f).roundToInt().coerceIn(0, 100),
            min = 0,
            max = 100,
            resetValue = 0,
            neutralResetValue = null,
            dimmed = slidersDimmed,
            hapticsEnabled = hapticsEnabled,
            testTag = "slider_color_val",
            onValueChange = { v ->
                val vf = (v / 100f).coerceIn(0f, 1f)
                val c = android.graphics.Color.HSVToColor(floatArrayOf(latestHue, latestSat, vf))
                latestOnColorChange((c.toLong() and 0x00FFFFFFL) or 0xFF000000L)
            },
            onValueCommitted = { latestOnColorCommit() }
        )

        OutlinedTextField(
            value = hexText,
            onValueChange = { raw ->
                hexText = raw
                val clean = raw.trim().removePrefix("#")
                if (clean.length == 6 && clean.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
                    hexError = false
                    val rgb = clean.toLong(16)
                    val newArgb = 0xFF000000L or rgb
                    lastTrackedColor = newArgb
                    latestOnColorChange(newArgb)
                    latestOnColorCommit()
                } else {
                    hexError = true
                }
            },
            label = { Text(stringResource(R.string.hex_color)) },
            singleLine = true,
            isError = hexError,
            supportingText = if (hexError) {
                { Text(stringResource(R.string.invalid_hex)) }
            } else null,
            modifier = Modifier.fillMaxWidth().testTag("hex_color_input")
        )
    }
}

@Composable
fun PresetNameDialog(
    title: String,
    initialName: String = "",
    existingNames: List<String>,
    allowExistingNames: Boolean = false,
    confirmLabel: String? = null,
    hint: String? = null,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var name by remember { mutableStateOf(initialName) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    val emptyErr = stringResource(R.string.preset_name_empty_error)
    val dupErr = stringResource(R.string.preset_name_duplicate_error)

    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier.padding(horizontal = 24.dp),
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = {
                        name = it
                        errorMsg = null
                    },
                    label = { Text(stringResource(R.string.preset_name)) },
                    singleLine = true,
                    isError = errorMsg != null,
                    supportingText = errorMsg?.let { err -> { Text(err) } },
                    modifier = Modifier.fillMaxWidth().testTag("preset_name_input")
                )
                if (!hint.isNullOrBlank()) {
                    Text(
                        text = hint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("share_preset_hint")
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val trimmed = name.trim()
                    when {
                        trimmed.isEmpty() -> errorMsg = emptyErr
                        !allowExistingNames && existingNames.any { it.equals(trimmed, ignoreCase = true) } ->
                            errorMsg = dupErr
                        else -> onConfirm(trimmed)
                    }
                },
                modifier = Modifier.testTag("preset_name_confirm")
            ) {
                Text(confirmLabel ?: stringResource(R.string.save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        }
    )
}
