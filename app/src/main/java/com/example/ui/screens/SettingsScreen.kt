package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.R
import com.example.data.ExportFormat
import com.example.imaging.ScreenMetrics
import com.example.math.FormatUtils
import com.example.ui.SettingsViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onOpenProject: (String) -> Unit,
    viewModel: SettingsViewModel = viewModel()
) {
    androidx.compose.runtime.SideEffect {
        if (com.example.diagnostics.SweepInstrumentationCounters.active) {
            com.example.diagnostics.SweepInstrumentationCounters.settingsScreenRecompositions.incrementAndGet()
        }
    }
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val storageBytes by viewModel.storageBytes.collectAsStateWithLifecycle()
    val projectCount by viewModel.projectCount.collectAsStateWithLifecycle()
    val selfTestResults by viewModel.selfTestResults.collectAsStateWithLifecycle()
    val perfTestResults by viewModel.perfTestResults.collectAsStateWithLifecycle()
    val isRunningDiagnostics by viewModel.isRunningDiagnostics.collectAsStateWithLifecycle()
    val diagnosticsProgress by viewModel.diagnosticsProgress.collectAsStateWithLifecycle()
    val photoAnalysis by viewModel.photoAnalysisResult.collectAsStateWithLifecycle()
    val isAnalyzingPhoto by viewModel.isAnalyzingPhoto.collectAsStateWithLifecycle()
    val lastCrash by viewModel.lastCrash.collectAsStateWithLifecycle()
    val snackbarMessage by viewModel.snackbarMessage.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    var showDeleteAllConfirm by remember { mutableStateOf(false) }
    var activeProbe by remember { mutableStateOf<ActivePreviewProbe?>(null) }

    val previewHost = remember(context) {
        ComposePreviewCaptureHost(context) { probe -> activeProbe = probe }
    }

    val analyzePhotoLauncher = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (uri != null) viewModel.analyzePickedPhoto(uri)
    }

    LaunchedEffect(Unit) {
        viewModel.refreshStorageStats()
        viewModel.refreshLastCrash()
        viewModel.openProjectEvent.collect { projectId ->
            onOpenProject(projectId)
        }
    }

    LaunchedEffect(snackbarMessage) {
        val msg = snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.consumeSnackbar()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("btn_settings_back")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 24.dp)
            ) {
                ListItem(
                    headlineContent = { Text(stringResource(R.string.setting_default_look)) },
                    supportingContent = { Text(settings.defaultLookName) },
                    trailingContent = {
                        TextButton(
                            onClick = { viewModel.resetDefaultLookToNone() },
                            modifier = Modifier.testTag("btn_reset_default_look")
                        ) {
                            Text(stringResource(R.string.reset_to_none))
                        }
                    }
                )

                ListItem(
                    headlineContent = { Text(stringResource(R.string.setting_auto_look)) },
                    supportingContent = { Text(stringResource(R.string.setting_auto_look_desc)) },
                    trailingContent = {
                        Switch(
                            checked = settings.autoLookOnImport,
                            onCheckedChange = { viewModel.setAutoLookOnImport(it) },
                            modifier = Modifier.testTag("switch_auto_look")
                        )
                    }
                )

                ListItem(
                    headlineContent = { Text(stringResource(R.string.setting_smart_crop)) },
                    supportingContent = { Text(stringResource(R.string.setting_smart_crop_desc)) },
                    trailingContent = {
                        Switch(
                            checked = settings.smartCrop,
                            onCheckedChange = { viewModel.setSmartCrop(it) },
                            modifier = Modifier.testTag("switch_smart_crop")
                        )
                    }
                )

                ListItem(
                    headlineContent = { Text(stringResource(R.string.setting_export_format)) },
                    supportingContent = {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(top = 6.dp)
                        ) {
                            FilterChip(
                                selected = settings.exportFormat == ExportFormat.AUTO,
                                onClick = { viewModel.setExportFormat(ExportFormat.AUTO) },
                                label = { Text(stringResource(R.string.format_auto)) },
                                modifier = Modifier.testTag("chip_format_auto")
                            )
                            FilterChip(
                                selected = settings.exportFormat == ExportFormat.JPEG_95,
                                onClick = { viewModel.setExportFormat(ExportFormat.JPEG_95) },
                                label = { Text(stringResource(R.string.format_jpeg_95)) },
                                modifier = Modifier.testTag("chip_format_jpeg")
                            )
                            FilterChip(
                                selected = settings.exportFormat == ExportFormat.PNG,
                                onClick = { viewModel.setExportFormat(ExportFormat.PNG) },
                                label = { Text(stringResource(R.string.format_png)) },
                                modifier = Modifier.testTag("chip_format_png")
                            )
                        }
                    }
                )

                ListItem(
                    headlineContent = { Text(stringResource(R.string.setting_haptics)) },
                    supportingContent = { Text(stringResource(R.string.setting_haptics_desc)) },
                    trailingContent = {
                        Switch(
                            checked = settings.haptics,
                            onCheckedChange = { viewModel.setHaptics(it) },
                            modifier = Modifier.testTag("switch_haptics")
                        )
                    }
                )

                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                val formattedSize = FormatUtils.fileSize(storageBytes)
                ListItem(
                    headlineContent = { Text(stringResource(R.string.setting_storage_used)) },
                    supportingContent = { Text(formattedSize) },
                    trailingContent = {
                        TextButton(
                            onClick = { showDeleteAllConfirm = true },
                            enabled = projectCount > 0,
                            modifier = Modifier.testTag("btn_delete_all_projects")
                        ) {
                            Text(
                                stringResource(R.string.delete_all_projects),
                                color = if (projectCount > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                            )
                        }
                    }
                )

                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                val copiedMsg = stringResource(R.string.report_copied)
                val crashCopiedMsg = stringResource(R.string.crash_log_copied)
                DiagnosticsCard(
                    selfTestResults = selfTestResults,
                    perfTestResults = perfTestResults,
                    isRunningDiagnostics = isRunningDiagnostics,
                    diagnosticsProgress = diagnosticsProgress,
                    isAnalyzingPhoto = isAnalyzingPhoto,
                    photoAnalysis = photoAnalysis,
                    lastCrash = lastCrash,
                    onCopyCrashLog = {
                        val crashText = lastCrash?.fullText ?: return@DiagnosticsCard
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("Duskframe Crash Log", crashText))
                        viewModel.showMessage(crashCopiedMsg)
                    },
                    onClearCrashLog = { viewModel.clearLastCrash() },
                    onRunDiagnostics = { viewModel.runDiagnostics(previewHost) },
                    onCopyReport = {
                        val screenSize = ScreenMetrics.getPortraitScreenSize(context)
                        val text = viewModel.buildFullReportText(screenSize)
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("Duskframe Diagnostics", text))
                        viewModel.showMessage(copiedMsg)
                    },
                    onAnalyzePhoto = {
                        analyzePhotoLauncher.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
                    },
                    onCloseAnalysis = { viewModel.clearPhotoAnalysis() }
                )
            }

            activeProbe?.let { probe ->
                Box(modifier = Modifier.align(Alignment.TopEnd)) {
                    LivePreviewProbeOverlay(
                        probe = probe,
                        onBrightnessCallbackChanged = { previewHost.brightnessCallbackRef.set(it) }
                    ) { rect ->
                        previewHost.boundsInWindow = rect
                    }
                }
            }
        }
    }

    if (showDeleteAllConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteAllConfirm = false },
            title = { Text(stringResource(R.string.delete_all_projects_title)) },
            text = { Text(stringResource(R.string.delete_all_projects_message, FormatUtils.intString(projectCount))) },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.deleteAllProjects()
                        showDeleteAllConfirm = false
                    },
                    modifier = Modifier.testTag("confirm_delete_all")
                ) {
                    Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteAllConfirm = false }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }
}
