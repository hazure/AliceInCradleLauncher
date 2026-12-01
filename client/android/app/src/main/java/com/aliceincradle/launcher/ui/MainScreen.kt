package com.aliceincradle.launcher.ui

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.aliceincradle.launcher.capability.AppCapabilities
import com.aliceincradle.launcher.capability.CapabilityType
import com.aliceincradle.launcher.capability.CaptureCallbacks
import com.aliceincradle.launcher.capability.CaptureEngineProvider
import com.aliceincradle.launcher.data.DownloadQueueManager
import com.aliceincradle.launcher.data.ManualShortCodeState
import com.aliceincradle.launcher.logging.AppLogger

@Composable
fun MainScreen(viewModel: MainViewModel) {
    val uiState by viewModel.uiState.collectAsState()
    val acquisitionState by viewModel.acquisitionState.collectAsState()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(uiState.aicpPatch.snackbarToken) {
        val message = uiState.aicpPatch.snackbarMessage
        if (!message.isNullOrBlank()) {
            snackbarHostState.showSnackbar(message)
            viewModel.consumeAicpSnackbar()
        }
    }

    BackHandler(enabled = uiState.selectedTab == MainTab.MORE && uiState.moreDestination != MoreDestination.MENU) {
        viewModel.navigateBackInMore()
    }

    LaunchedEffect(acquisitionState.pendingExternalUrl, acquisitionState.noticeToken) {
        val externalUrl = acquisitionState.pendingExternalUrl
        if (!externalUrl.isNullOrBlank()) {
            runCatching {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(externalUrl))
                context.startActivity(intent)
            }.onFailure { err ->
                AppLogger.w("AICL_UI", "Failed opening netdisk/external URL", err, "url" to externalUrl)
                Toast.makeText(context, "未找到可用浏览器", Toast.LENGTH_SHORT).show()
            }
            viewModel.consumePendingExternalUrl()
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        bottomBar = {
            NavigationBar {
                MainTab.entries.forEach { tab ->
                    val icon = when (tab) {
                        MainTab.HOME -> Icons.Filled.Home
                        MainTab.DOWNLOAD -> Icons.Filled.Download
                        MainTab.MORE -> Icons.Rounded.MoreHoriz
                    }
                    NavigationBarItem(
                        selected = uiState.selectedTab == tab,
                        onClick = { viewModel.selectTab(tab) },
                        icon = { Icon(imageVector = icon, contentDescription = tab.label) },
                        label = { Text(text = tab.label) }
                    )
                }
            }
        }
    ) { innerPadding ->
        val contentModifier = Modifier
            .fillMaxSize()
            .padding(innerPadding)

        when (uiState.selectedTab) {
            MainTab.HOME -> Box(
                modifier = contentModifier.testTag("home_empty_container"),
                contentAlignment = Alignment.Center
            ) {
                AicpPatchPanel(
                    state = uiState.aicpPatch,
                    onApplyPatch = { viewModel.applyAicpPatch() }
                )
            }

            MainTab.DOWNLOAD -> DownloadScreen(
                state = uiState.downloadPage,
                onQueryChange = { viewModel.updateDownloadQuery(it) },
                onCategoryEnumSelect = { viewModel.selectCategoryFilter(it) },
                onChannelEnumSelect = { viewModel.selectChannelFilter(it) },
                onSourceTypeEnumSelect = { viewModel.selectSourceTypeFilter(it) },
                onOriginTypeEnumSelect = { viewModel.selectOriginTypeFilter(it) },
                onDownloadClick = { viewModel.triggerCatalogDownload(it) },
                onCancelDownload = { viewModel.cancelCatalogDownload(it) },
                onOpenDownloadedFile = { item -> viewModel.installOrRouteCatalogItem(item.id) },
                onOpenExternalUrl = { externalUrl ->
                    runCatching {
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(externalUrl))
                        context.startActivity(intent)
                    }.onFailure { err ->
                        AppLogger.w("AICL_UI", "Failed opening external URL", err, "url" to externalUrl)
                        Toast.makeText(context, "未找到可用浏览器", Toast.LENGTH_SHORT).show()
                    }
                },
                onOpenCienFallback = {
                    runCatching {
                        val intent = Intent(
                            Intent.ACTION_VIEW,
                            Uri.parse(DownloadQueueManager.CIEN_FALLBACK_URL)
                        )
                        context.startActivity(intent)
                    }.onFailure { err ->
                        AppLogger.w("AICL_UI", "Failed opening Cien fallback", err)
                        Toast.makeText(context, "未找到可用浏览器", Toast.LENGTH_SHORT).show()
                    }
                },
                onRefreshCatalog = { viewModel.refreshDownloadCatalog() },
                onDetailClick = { viewModel.openCatalogItemDetail(it) },
                onDismissDetail = { viewModel.dismissCatalogItemDetail() },
                onOpenManualShortCode = { viewModel.openManualShortCodeDialog() },
                onUninstallClick = { viewModel.requestUninstall(it) },
                modifier = contentModifier
            )

            MainTab.MORE -> MoreScreen(
                destination = uiState.moreDestination,
                aboutState = uiState.aboutPage,
                onNavigate = { viewModel.openMoreDestination(it) },
                onBack = { viewModel.navigateBackInMore() },
                onSelectUpdateChannel = { viewModel.selectUpdateChannel(it) },
                onCheckUpdate = { verName, verCode -> viewModel.checkForUpdates(verName, verCode) },
                modifier = contentModifier
            )
        }
    }

    if (uiState.downloadPage.pendingCaptureItemId != null) {
        var useExternalRelayFallback by remember(uiState.downloadPage.pendingCaptureItemId) {
            mutableStateOf(false)
        }
        val captureStatuses by AppCapabilities.registry.statuses.collectAsState()
        val captureProvider = remember(captureStatuses) {
            AppCapabilities.registry.resolve(CapabilityType.CAPTURE_ENGINE) as? CaptureEngineProvider
        }
        if (!useExternalRelayFallback && captureProvider != null) {
            captureProvider.CaptureContent(
                CaptureCallbacks(
                    onCaptured = { code, fileName -> viewModel.onShortCodeCaptured(code, fileName) },
                    onDirectDownloadUrl = { url, fileName, stream, len ->
                        viewModel.onDirectDownloadUrlCaptured(url, fileName, stream, len)
                    },
                    onFallbackExternalRelay = { useExternalRelayFallback = true },
                    onFallbackManual = { viewModel.onShortCodeCaptureCancelled(openManualDialog = true) },
                    onDismiss = { viewModel.onShortCodeCaptureCancelled(openManualDialog = false) }
                )
            )
        } else {
            ExternalShortCodeRelayDialog(
                onCaptured = { code, fileName -> viewModel.onShortCodeCaptured(code, fileName) },
                onFallbackManual = { viewModel.onShortCodeCaptureCancelled(openManualDialog = true) },
                onDismiss = { viewModel.onShortCodeCaptureCancelled(openManualDialog = false) }
            )
        }
    }

    if (uiState.downloadPage.manualShortCode.isDialogOpen) {
        ManualShortCodeDialog(
            state = uiState.downloadPage.manualShortCode,
            onShortCodeChange = { viewModel.updateManualShortCodeDraft(it) },
            onFileNameChange = { viewModel.updateManualFileNameDraft(it) },
            onVersionChange = { viewModel.updateManualVersionDraft(it) },
            onConfirm = { viewModel.confirmManualShortCode() },
            onDismiss = { viewModel.dismissManualShortCodeDialog() }
        )
    }

    if (acquisitionState.phase == MainViewModel.AcquisitionPhase.EXTRACT_FAILED) {
        AlertDialog(
            onDismissRequest = { viewModel.dismissAcquisitionDialog() },
            title = { Text("安装/解压校验失败") },
            text = { Text(acquisitionState.statusMessage ?: "安装校验失败") },
            confirmButton = {
                TextButton(onClick = { viewModel.dismissAcquisitionDialog() }) {
                    Text("确定")
                }
            }
        )
    } else if (acquisitionState.phase == MainViewModel.AcquisitionPhase.READY && acquisitionState.showCompletionDialog) {
        AlertDialog(
            onDismissRequest = { viewModel.dismissAcquisitionDialog() },
            title = { Text("安装完成") },
            text = { Text(acquisitionState.statusMessage ?: "资源已完成验证并落盘") },
            confirmButton = {
                TextButton(onClick = { viewModel.dismissAcquisitionDialog() }) {
                    Text("确定")
                }
            }
        )
    }

    if (uiState.downloadPage.uninstallDialog.isDialogOpen) {
        UninstallConfirmDialog(
            state = uiState.downloadPage.uninstallDialog,
            onDeleteArchiveChange = { viewModel.updateUninstallDeleteArchive(it) },
            onConfirm = { viewModel.confirmUninstall() },
            onDismiss = { viewModel.dismissUninstallDialog() }
        )
    }
}

@Composable
private fun AicpPatchPanel(
    state: AicpPatchUiState,
    onApplyPatch: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Button(
            onClick = onApplyPatch,
            enabled = state.phase != AicpPatchPhase.RUNNING,
            modifier = Modifier.testTag("aicp_apply_patch_button")
        ) {
            Text(text = if (state.phase == AicpPatchPhase.RUNNING) "正在应用补丁..." else "应用补丁")
        }

        if (state.phase == AicpPatchPhase.RUNNING) {
            LinearProgressIndicator(
                progress = { (state.progressPercent.coerceIn(0, 100)) / 100f },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("aicp_patch_progress")
            )
            Text(
                text = "${state.progressPercent}% ${state.progressDetail}".trim(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else if (state.phase == AicpPatchPhase.SUCCESS && !state.summaryMessage.isNullOrBlank()) {
            Text(
                text = state.summaryMessage,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.testTag("aicp_patch_summary")
            )
        } else if (state.phase == AicpPatchPhase.ERROR && !state.errorMessage.isNullOrBlank()) {
            Text(
                text = state.errorMessage,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("aicp_patch_error")
            )
        }
    }
}

@Composable
private fun ManualShortCodeDialog(
    state: ManualShortCodeState,
    onShortCodeChange: (String) -> Unit,
    onFileNameChange: (String) -> Unit,
    onVersionChange: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = "手动填入官方短码") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "用于验证 302 刷签名链路或外部浏览器捕获兜底",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = state.shortCodeDraft,
                    onValueChange = onShortCodeChange,
                    label = { Text("短码 (shortCode)") },
                    placeholder = { Text("例如：Oz4hM") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("download_shortcode_input")
                )
                OutlinedTextField(
                    value = state.fileNameDraft,
                    onValueChange = onFileNameChange,
                    label = { Text("文件名 (fileName)") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("download_filename_input")
                )
                OutlinedTextField(
                    value = state.versionDraft,
                    onValueChange = onVersionChange,
                    label = { Text("版本 (可选)") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("download_version_input")
                )
                if (!state.error.isNullOrBlank()) {
                    Text(
                        text = state.error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                modifier = Modifier.testTag("download_shortcode_confirm")
            ) {
                Text(text = "保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = "取消")
            }
        }
    )
}
