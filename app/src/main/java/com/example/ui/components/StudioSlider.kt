package com.example.ui.components

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.math.SliderMath
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

val SliderAlphaKey = SemanticsPropertyKey<Float>("SliderAlpha")

@Composable
fun StudioIntSlider(
    label: String,
    value: Int,
    min: Int,
    max: Int,
    resetValue: Int,
    neutralResetValue: Int? = resetValue,
    enabled: Boolean = true,
    dimmed: Boolean = false,
    hapticsEnabled: Boolean = true,
    testTag: String,
    onValueChange: (Int) -> Unit,
    onValueCommitted: () -> Unit,
    onResetCommitted: () -> Unit = onValueCommitted,
    onNeutralReset: ((Int) -> Unit)? = null,
    labelTrailingContent: (@Composable RowScope.() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    androidx.compose.runtime.SideEffect {
        if (com.example.diagnostics.SweepInstrumentationCounters.active) {
            com.example.diagnostics.SweepInstrumentationCounters.recordSlider(testTag)
        }
    }
    val haptic = LocalHapticFeedback.current
    val view = LocalView.current
    val longPressTimeoutMs = LocalViewConfiguration.current.longPressTimeoutMillis
    var showDialog by remember { mutableStateOf(false) }
    var trackWidthPx by remember { mutableIntStateOf(1) }

    val latestValue by rememberUpdatedState(value)
    val latestMin by rememberUpdatedState(min)
    val latestMax by rememberUpdatedState(max)
    val latestResetValue by rememberUpdatedState(resetValue)
    val latestNeutralResetValue by rememberUpdatedState(neutralResetValue)
    val latestEnabled by rememberUpdatedState(enabled)
    val latestHapticsEnabled by rememberUpdatedState(hapticsEnabled)
    val latestOnValueChange by rememberUpdatedState(onValueChange)
    val latestOnValueCommitted by rememberUpdatedState(onValueCommitted)
    val latestOnResetCommitted by rememberUpdatedState(onResetCommitted)
    val latestOnNeutralReset by rememberUpdatedState(onNeutralReset)

    val resetActionLabel = stringResource(R.string.action_reset_to_default)
    val enterActionLabel = stringResource(R.string.action_enter_value)

    fun triggerNeutralReset() {
        val target = latestNeutralResetValue ?: return
        if (!latestEnabled) return
        if (latestHapticsEnabled) {
            view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        }
        (latestOnNeutralReset ?: latestOnValueChange)(target)
        latestOnResetCommitted()
    }

    val activeColor = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.25f)
    val trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 0.14f else 0.07f)
    val textColor = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    val visualAlpha = if (dimmed) 0.5f else 1f

    Column(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer { alpha = visualAlpha }
            .semantics { set(SliderAlphaKey, visualAlpha) }
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.Bottom
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = textColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 2.dp, end = 2.dp, bottom = 2.dp)
                )
                labelTrailingContent?.invoke(this)
            }
                    val hasNeutralReset = neutralResetValue != null
                    val cachedCustomActions = remember(hasNeutralReset, resetActionLabel, enterActionLabel) {
                        buildList {
                            if (hasNeutralReset) {
                                add(
                                    CustomAccessibilityAction(resetActionLabel) {
                                        if (!latestEnabled) return@CustomAccessibilityAction false
                                        triggerNeutralReset()
                                        true
                                    }
                                )
                            }
                            add(
                                CustomAccessibilityAction(enterActionLabel) {
                                    if (!latestEnabled) return@CustomAccessibilityAction false
                                    showDialog = true
                                    true
                                }
                            )
                        }
                    }
                    Box(
                        contentAlignment = Alignment.BottomEnd,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .pointerInput(enabled, longPressTimeoutMs) {
                                if (!enabled) return@pointerInput
                                detectTapGestures(
                                    onTap = {
                                        triggerNeutralReset()
                                    },
                                    onLongPress = {
                                        if (!latestEnabled) return@detectTapGestures
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        showDialog = true
                                    }
                                )
                            }
                            .semantics {
                                if (!enabled) disabled()
                                customActions = cachedCustomActions
                            }
                            .testTag("${testTag}_value")
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                Text(
                    text = if (min < 0 && value > 0) "+$value" else "$value",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (enabled) MaterialTheme.colorScheme.primary else textColor
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .systemGestureExclusion()
                .testTag(testTag)
                .semantics {
                    if (!enabled) disabled()
                    set(SliderAlphaKey, visualAlpha)
                }
                .onSizeChanged { trackWidthPx = it.width.coerceAtLeast(1) }
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    detectTapGestures { offset ->
                        if (!latestEnabled) return@detectTapGestures
                        val curMin = latestMin
                        val curMax = latestMax
                        val curReset = latestResetValue
                        val frac = (offset.x / trackWidthPx.toFloat()).coerceIn(0f, 1f)
                        val raw = (curMin + frac * (curMax - curMin)).roundToInt().coerceIn(curMin, curMax)
                        val snapped = SliderMath.snapInt(raw, curReset, threshold = 2)
                        if (snapped == curReset && latestHapticsEnabled) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                        latestOnValueChange(snapped)
                        latestOnValueCommitted()
                    }
                }
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    var dragFloat = latestValue.toFloat()
                    var lastSent = latestValue
                    var wasSnapped = latestValue == latestResetValue
                    detectHorizontalDragGestures(
                        onDragStart = { startOffset ->
                            if (!latestEnabled) return@detectHorizontalDragGestures
                            val curMin = latestMin
                            val curMax = latestMax
                            val curReset = latestResetValue
                            val frac = (startOffset.x / trackWidthPx.toFloat()).coerceIn(0f, 1f)
                            dragFloat = curMin + frac * (curMax - curMin)
                            val raw = dragFloat.roundToInt().coerceIn(curMin, curMax)
                            val snapped = SliderMath.snapInt(raw, curReset, threshold = 2)
                            wasSnapped = snapped == curReset
                            lastSent = snapped
                            latestOnValueChange(snapped)
                        },
                        onHorizontalDrag = { change, dragAmount ->
                            if (!latestEnabled) return@detectHorizontalDragGestures
                            change.consume()
                            val curMin = latestMin
                            val curMax = latestMax
                            val curReset = latestResetValue
                            val delta = (dragAmount / trackWidthPx.toFloat()) * (curMax - curMin)
                            dragFloat = (dragFloat + delta).coerceIn(curMin.toFloat(), curMax.toFloat())
                            val raw = dragFloat.roundToInt().coerceIn(curMin, curMax)
                            val snapped = SliderMath.snapInt(raw, curReset, threshold = 2)
                            if (snapped == curReset && !wasSnapped && latestHapticsEnabled) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            wasSnapped = snapped == curReset
                            if (snapped != lastSent) {
                                lastSent = snapped
                                latestOnValueChange(snapped)
                            }
                        },
                        onDragEnd = { if (latestEnabled) latestOnValueCommitted() },
                        onDragCancel = { if (latestEnabled) latestOnValueCommitted() }
                    )
                },
            contentAlignment = Alignment.TopCenter
        ) {
            Canvas(modifier = Modifier.fillMaxWidth().height(24.dp)) {
                val trackH = 4.dp.toPx()
                val cy = size.height * 0.5f
                val pad = 10.dp.toPx()
                val usableW = (size.width - 2f * pad).coerceAtLeast(1f)

                drawRoundRect(
                    color = trackColor,
                    topLeft = Offset(pad, cy - trackH * 0.5f),
                    size = Size(usableW, trackH),
                    cornerRadius = CornerRadius(trackH * 0.5f)
                )

                val span = (max - min).toFloat().coerceAtLeast(1f)
                val valFrac = ((value - min) / span).coerceIn(0f, 1f)
                val thumbX = pad + valFrac * usableW

                if (min < 0) {
                    val zeroFrac = ((0 - min) / span).coerceIn(0f, 1f)
                    val zeroX = pad + zeroFrac * usableW
                    val leftX = min(zeroX, thumbX)
                    val rightX = max(zeroX, thumbX)
                    drawRoundRect(
                        color = activeColor,
                        topLeft = Offset(leftX, cy - trackH * 0.5f),
                        size = Size((rightX - leftX).coerceAtLeast(1f), trackH),
                        cornerRadius = CornerRadius(trackH * 0.5f)
                    )
                } else {
                    drawRoundRect(
                        color = activeColor,
                        topLeft = Offset(pad, cy - trackH * 0.5f),
                        size = Size((thumbX - pad).coerceAtLeast(0f), trackH),
                        cornerRadius = CornerRadius(trackH * 0.5f)
                    )
                }

                // Reset tick indicator
                val resetFrac = ((resetValue - min) / span).coerceIn(0f, 1f)
                val resetX = pad + resetFrac * usableW
                drawCircle(
                    color = trackColor.copy(alpha = 0.65f),
                    radius = 3.dp.toPx(),
                    center = Offset(resetX, cy)
                )

                drawCircle(
                    color = activeColor,
                    radius = 9.dp.toPx(),
                    center = Offset(thumbX, cy)
                )
            }
        }
    }

    if (showDialog) {
        NumericInputDialog(
            title = label,
            initialText = value.toString(),
            minText = min.toString(),
            maxText = max.toString(),
            isDecimal = false,
            allowNegative = min < 0,
            onDismiss = { showDialog = false },
            onValidateAndApply = { text ->
                val curMin = latestMin
                val curMax = latestMax
                val parsed = text.trim().toIntOrNull()
                if (parsed == null || parsed < curMin || parsed > curMax) {
                    false
                } else {
                    latestOnValueChange(parsed)
                    latestOnResetCommitted()
                    showDialog = false
                    true
                }
            }
        )
    }
}

@Composable
fun StudioFloatSlider(
    label: String,
    value: Float,
    min: Float,
    max: Float,
    step: Float,
    resetValue: Float,
    neutralResetValue: Float? = resetValue,
    suffix: String = "",
    hapticsEnabled: Boolean = true,
    testTag: String,
    onValueChange: (Float) -> Unit,
    onValueCommitted: () -> Unit,
    onResetCommitted: () -> Unit = onValueCommitted,
    onDraggingStateChange: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val view = LocalView.current
    val longPressTimeoutMs = LocalViewConfiguration.current.longPressTimeoutMillis
    var showDialog by remember { mutableStateOf(false) }
    var trackWidthPx by remember { mutableIntStateOf(1) }

    val latestValue by rememberUpdatedState(value)
    val latestMin by rememberUpdatedState(min)
    val latestMax by rememberUpdatedState(max)
    val latestStep by rememberUpdatedState(step)
    val latestResetValue by rememberUpdatedState(resetValue)
    val latestNeutralResetValue by rememberUpdatedState(neutralResetValue)
    val latestHapticsEnabled by rememberUpdatedState(hapticsEnabled)
    val latestOnValueChange by rememberUpdatedState(onValueChange)
    val latestOnValueCommitted by rememberUpdatedState(onValueCommitted)
    val latestOnResetCommitted by rememberUpdatedState(onResetCommitted)
    val latestOnDraggingStateChange by rememberUpdatedState(onDraggingStateChange)

    val resetActionLabel = stringResource(R.string.action_reset_to_default)
    val enterActionLabel = stringResource(R.string.action_enter_value)

    val activeColor = MaterialTheme.colorScheme.primary
    val trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f)

    fun quantize(v: Float): Float {
        val s = latestStep
        val curMin = latestMin
        val curMax = latestMax
        val q = (v / s).roundToInt() * s
        val clamped = ((q * 100f).roundToInt() / 100f).coerceIn(curMin, curMax)
        return if (abs(clamped) < 1e-4f) 0f else clamped
    }

    fun triggerNeutralReset() {
        val target = latestNeutralResetValue ?: return
        if (latestHapticsEnabled) {
            view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        }
        latestOnValueChange(target)
        latestOnResetCommitted()
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(start = 2.dp, end = 2.dp, bottom = 2.dp)
            )
            val valueFormat = if (step < 0.09f) "%.2f%s" else "%.1f%s"
            Box(
                contentAlignment = Alignment.BottomEnd,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .pointerInput(longPressTimeoutMs) {
                        detectTapGestures(
                            onTap = {
                                triggerNeutralReset()
                            },
                            onLongPress = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                showDialog = true
                            }
                        )
                    }
                    .semantics {
                        customActions = buildList {
                            if (latestNeutralResetValue != null) {
                                add(
                                    CustomAccessibilityAction(resetActionLabel) {
                                        triggerNeutralReset()
                                        true
                                    }
                                )
                            }
                            add(
                                CustomAccessibilityAction(enterActionLabel) {
                                    showDialog = true
                                    true
                                }
                            )
                        }
                    }
                    .testTag("${testTag}_value")
                    .padding(horizontal = 8.dp, vertical = 2.dp)
            ) {
                Text(
                    text = String.format(Locale.US, valueFormat, value, suffix),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .systemGestureExclusion()
                .testTag(testTag)
                .onSizeChanged { trackWidthPx = it.width.coerceAtLeast(1) }
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        val curMin = latestMin
                        val curMax = latestMax
                        val curReset = latestResetValue
                        val curStep = latestStep
                        val frac = (offset.x / trackWidthPx.toFloat()).coerceIn(0f, 1f)
                        val raw = quantize(curMin + frac * (curMax - curMin))
                        val snapThresh = if (curStep >= 0.1f && curMax - curMin > 10f) 0.5f else 0.05f
                        val snapped = SliderMath.snapFloat(raw, curReset, snapThresh)
                        if (abs(snapped - curReset) < 1e-3f && latestHapticsEnabled) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                        latestOnValueChange(snapped)
                        latestOnValueCommitted()
                    }
                }
                .pointerInput(Unit) {
                    var dragFloat = latestValue
                    var lastSent = latestValue
                    var wasSnapped = abs(latestValue - latestResetValue) < 1e-3f
                    detectHorizontalDragGestures(
                        onDragStart = { startOffset ->
                            latestOnDraggingStateChange(true)
                            val curMin = latestMin
                            val curMax = latestMax
                            val curReset = latestResetValue
                            val snapThresh = if (curMax - curMin > 10f) 0.5f else 0.05f
                            val frac = (startOffset.x / trackWidthPx.toFloat()).coerceIn(0f, 1f)
                            dragFloat = curMin + frac * (curMax - curMin)
                            val snapped = SliderMath.snapFloat(quantize(dragFloat), curReset, snapThresh)
                            wasSnapped = abs(snapped - curReset) < 1e-3f
                            lastSent = snapped
                            latestOnValueChange(snapped)
                        },
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            val curMin = latestMin
                            val curMax = latestMax
                            val curReset = latestResetValue
                            val snapThresh = if (curMax - curMin > 10f) 0.5f else 0.05f
                            dragFloat = (dragFloat + (dragAmount / trackWidthPx.toFloat()) * (curMax - curMin)).coerceIn(curMin, curMax)
                            val snapped = SliderMath.snapFloat(quantize(dragFloat), curReset, snapThresh)
                            if (abs(snapped - curReset) < 1e-3f && !wasSnapped && latestHapticsEnabled) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            wasSnapped = abs(snapped - curReset) < 1e-3f
                            if (abs(snapped - lastSent) >= 1e-4f) {
                                lastSent = snapped
                                latestOnValueChange(snapped)
                            }
                        },
                        onDragEnd = {
                            latestOnDraggingStateChange(false)
                            latestOnValueCommitted()
                        },
                        onDragCancel = {
                            latestOnDraggingStateChange(false)
                            latestOnValueCommitted()
                        }
                    )
                },
            contentAlignment = Alignment.TopCenter
        ) {
            Canvas(modifier = Modifier.fillMaxWidth().height(24.dp)) {
                val trackH = 4.dp.toPx()
                val cy = size.height * 0.5f
                val pad = 10.dp.toPx()
                val usableW = (size.width - 2f * pad).coerceAtLeast(1f)

                drawRoundRect(
                    color = trackColor,
                    topLeft = Offset(pad, cy - trackH * 0.5f),
                    size = Size(usableW, trackH),
                    cornerRadius = CornerRadius(trackH * 0.5f)
                )

                val span = (max - min).coerceAtLeast(1e-4f)
                val valFrac = ((value - min) / span).coerceIn(0f, 1f)
                val thumbX = pad + valFrac * usableW

                if (min < 0f) {
                    val zeroFrac = ((0f - min) / span).coerceIn(0f, 1f)
                    val zeroX = pad + zeroFrac * usableW
                    drawRoundRect(
                        color = activeColor,
                        topLeft = Offset(min(zeroX, thumbX), cy - trackH * 0.5f),
                        size = Size((max(zeroX, thumbX) - min(zeroX, thumbX)).coerceAtLeast(1f), trackH),
                        cornerRadius = CornerRadius(trackH * 0.5f)
                    )
                } else {
                    drawRoundRect(
                        color = activeColor,
                        topLeft = Offset(pad, cy - trackH * 0.5f),
                        size = Size((thumbX - pad).coerceAtLeast(0f), trackH),
                        cornerRadius = CornerRadius(trackH * 0.5f)
                    )
                }
                drawCircle(
                    color = activeColor,
                    radius = 9.dp.toPx(),
                    center = Offset(thumbX, cy)
                )
            }
        }
    }

    if (showDialog) {
        val dialogFormat = if (step < 0.09f) "%.2f" else "%.1f"
        NumericInputDialog(
            title = label,
            initialText = String.format(Locale.US, dialogFormat, value),
            minText = String.format(Locale.US, dialogFormat, min),
            maxText = String.format(Locale.US, dialogFormat, max),
            isDecimal = true,
            allowNegative = min < 0f,
            onDismiss = { showDialog = false },
            onValidateAndApply = { text ->
                val curMin = latestMin
                val curMax = latestMax
                val parsed = text.trim().toFloatOrNull()
                if (parsed == null || !parsed.isFinite() || parsed < curMin || parsed > curMax) {
                    false
                } else {
                    latestOnValueChange(quantize(parsed))
                    latestOnResetCommitted()
                    showDialog = false
                    true
                }
            }
        )
    }
}

@Composable
private fun NumericInputDialog(
    title: String,
    initialText: String,
    minText: String,
    maxText: String,
    isDecimal: Boolean,
    allowNegative: Boolean,
    onDismiss: () -> Unit,
    onValidateAndApply: (String) -> Boolean
) {
    var input by remember { mutableStateOf(initialText) }
    var isError by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier.padding(horizontal = 24.dp),
        title = { Text(title) },
        text = {
            Column {
                Text(
                    text = stringResource(R.string.enter_value_range, minText, maxText),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = input,
                    onValueChange = {
                        input = it
                        isError = false
                    },
                    singleLine = true,
                    isError = isError,
                    supportingText = if (isError) {
                        { Text(stringResource(R.string.invalid_number)) }
                    } else null,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = when {
                            allowNegative -> KeyboardType.Text
                            isDecimal -> KeyboardType.Decimal
                            else -> KeyboardType.Number
                        }
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                        .testTag("numeric_dialog_input")
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (!onValidateAndApply(input)) {
                        isError = true
                    }
                },
                modifier = Modifier.testTag("numeric_dialog_confirm")
            ) {
                Text(stringResource(R.string.confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        }
    )
}
