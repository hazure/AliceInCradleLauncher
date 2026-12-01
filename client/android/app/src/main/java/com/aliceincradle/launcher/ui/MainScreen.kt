package com.aliceincradle.launcher.ui

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.aliceincradle.launcher.capability.AppCapabilities
import com.aliceincradle.launcher.capability.CapabilityType
import com.aliceincradle.launcher.capability.CaptureCallbacks
import com.aliceincradle.launcher.capability.CaptureEngineProvider
import com.aliceincradle.launcher.data.DownloadQueueManager
import com.aliceincradle.launcher.data.ManualShortCodeState
import com.aliceincradle.launcher.logging.AppLogger
import com.aliceincradle.launcher.runtime.CloudPatchEntry
import com.aliceincradle.launcher.runtime.OverallEnvironmentState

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

    LaunchedEffect(uiState.gameRuntime.snackbarToken) {
        val message = uiState.gameRuntime.snackbarMessage
        if (!message.isNullOrBlank()) {
            snackbarHostState.showSnackbar(message)
            viewModel.consumeRuntimeSnackbar()
        }
    }

    LaunchedEffect(uiState.environmentProvision.snackbarToken) {
        val message = uiState.environmentProvision.snackbarMessage
        if (!message.isNullOrBlank()) {
            snackbarHostState.showSnackbar(message)
            viewModel.consumeEnvironmentSnackbar()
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
                    runtimeState = uiState.gameRuntime,
                    envState = uiState.environmentProvision,
                    modRegistryState = uiState.modRegistry,
                    onApplyPatch = { viewModel.applyAicpPatch() },
                    onApplyPatchEntry = { entry -> viewModel.applyPatchEntry(entry) },
                    onSyncCloudMods = { viewModel.syncCloudMods() },
                    onLaunchGame = { viewModel.launchGame() },
                    onOpenRuntimeConsole = { viewModel.openRuntimeConsole() },
                    onInitEnvironment = { viewModel.requestEnvironmentInitialization() },
                    onCancelEnvironmentInit = { viewModel.cancelAutoProvision() }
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

    if (uiState.gameRuntime.isConsoleVisible) {
        RuntimeLogConsoleDialog(
            state = uiState.gameRuntime,
            onStopGame = { viewModel.stopGame() },
            onClearLogs = { viewModel.clearRuntimeLogs() },
            onDismiss = { viewModel.dismissRuntimeConsole() }
        )
    }

    if (uiState.environmentProvision.pendingConfirmAction != null) {
        EnvironmentAutoDownloadDialog(
            missingNames = uiState.environmentProvision.missingComponentNames,
            onConfirm = { viewModel.confirmAutoProvision() },
            onDismiss = { viewModel.dismissAutoProvisionDialog() }
        )
    }
}

@Composable
private fun AicpPatchPanel(
    state: AicpPatchUiState,
    runtimeState: GameRuntimeUiState,
    envState: EnvironmentProvisionUiState,
    modRegistryState: ModRegistryUiState,
    onApplyPatch: () -> Unit,
    onApplyPatchEntry: (CloudPatchEntry) -> Unit,
    onSyncCloudMods: () -> Unit,
    onLaunchGame: () -> Unit,
    onOpenRuntimeConsole: () -> Unit,
    onInitEnvironment: () -> Unit,
    onCancelEnvironmentInit: () -> Unit
) {
    val isGameActive = runtimeState.phase == GameLaunchPhase.PREPARING ||
        runtimeState.phase == GameLaunchPhase.RUNNING
    val isBusy = state.phase == AicpPatchPhase.RUNNING || envState.isProvisioning

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("env_readiness_panel")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "运行环境：${envState.overallState.label}",
                        style = MaterialTheme.typography.titleSmall,
                        color = when (envState.overallState) {
                            OverallEnvironmentState.READY -> MaterialTheme.colorScheme.primary
                            OverallEnvironmentState.FAILED -> MaterialTheme.colorScheme.error
                            else -> MaterialTheme.colorScheme.onSurface
                        },
                        modifier = Modifier.testTag("env_overall_status_text")
                    )
                    if (!envState.isProvisioning && envState.overallState != OverallEnvironmentState.READY) {
                        TextButton(
                            onClick = onInitEnvironment,
                            modifier = Modifier.testTag("env_init_button")
                        ) {
                            Text(
                                text = if (envState.overallState == OverallEnvironmentState.FAILED) {
                                    "重试初始化"
                                } else {
                                    "初始化运行环境"
                                }
                            )
                        }
                    } else if (envState.isProvisioning) {
                        TextButton(
                            onClick = onCancelEnvironmentInit,
                            modifier = Modifier.testTag("env_provision_cancel_button")
                        ) {
                            Text(text = "取消")
                        }
                    }
                }

                val componentLine = envState.components.joinToString(" · ") { comp ->
                    "${comp.id.displayName}: ${comp.state.label}"
                }
                Text(
                    text = componentLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (envState.isProvisioning) {
                    LinearProgressIndicator(
                        progress = { (envState.progressPercent.coerceIn(0, 100)) / 100f },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("env_provision_progress")
                    )
                    Text(
                        text = "${envState.progressPercent}% ${envState.currentStageLabel}".trim(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else if (envState.overallState == OverallEnvironmentState.FAILED && !envState.errorMessage.isNullOrBlank()) {
                    Text(
                        text = envState.errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(
                onClick = onLaunchGame,
                enabled = !isBusy,
                modifier = Modifier.testTag("runtime_launch_game_button")
            ) {
                Text(text = if (isGameActive) "运行中 (查看日志)" else "启动游戏")
            }

            OutlinedButton(
                onClick = onApplyPatch,
                enabled = !isBusy && !isGameActive,
                modifier = Modifier.testTag("aicp_apply_patch_button")
            ) {
                Text(text = if (state.phase == AicpPatchPhase.RUNNING) "正在应用补丁..." else "应用补丁")
            }
        }

        if (runtimeState.logs.isNotEmpty() && !runtimeState.isConsoleVisible) {
            TextButton(
                onClick = onOpenRuntimeConsole,
                modifier = Modifier.testTag("runtime_open_console_button")
            ) {
                val exitSuffix = runtimeState.exitCode?.let { " (exit=$it)" }.orEmpty()
                Text(text = "查看运行日志$exitSuffix")
            }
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

        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("mod_registry_panel")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "补丁模组",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    TextButton(
                        onClick = onSyncCloudMods,
                        enabled = !modRegistryState.isSyncing && !isBusy,
                        modifier = Modifier.testTag("sync_cloud_mods_button")
                    ) {
                        Text(text = if (modRegistryState.isSyncing) "同步中..." else "同步云端模组")
                    }
                }

                if (modRegistryState.patches.isEmpty()) {
                    Text(
                        text = modRegistryState.statusMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("mod_registry_empty_text")
                    )
                } else {
                    Text(
                        text = modRegistryState.statusMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    modRegistryState.patches.forEach { entry ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = "${entry.name} v${entry.version}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                val shaHint = if (entry.sha256.isNotBlank()) "SHA-256 已配置" else "未配置校验"
                                val cacheHint = if (!entry.localManifestPath.isNullOrBlank()) "已缓存" else "待下载"
                                Text(
                                    text = "${entry.source.label} · $cacheHint · $shaHint",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            OutlinedButton(
                                onClick = { onApplyPatchEntry(entry) },
                                enabled = !isBusy && !isGameActive,
                                modifier = Modifier.testTag("apply_patch_${entry.id}")
                            ) {
                                Text("应用")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EnvironmentAutoDownloadDialog(
    missingNames: List<String>,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("env_auto_download_dialog"),
        title = { Text(text = "环境未就绪，是否自动下载？") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "检测到以下运行依赖尚未初始化，确认后将自动流式下载、校验并解包至应用私有目录，完成后自动继续当前操作：",
                    style = MaterialTheme.typography.bodySmall
                )
                missingNames.forEach { name ->
                    Text(
                        text = "• $name",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                modifier = Modifier.testTag("env_auto_download_confirm")
            ) {
                Text("自动下载")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        }
    )
}

@Composable
private fun RuntimeLogConsoleDialog(
    state: GameRuntimeUiState,
    onStopGame: () -> Unit,
    onClearLogs: () -> Unit,
    onDismiss: () -> Unit
) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val listState = rememberLazyListState()
    val isActive = state.phase == GameLaunchPhase.PREPARING || state.phase == GameLaunchPhase.RUNNING

    LaunchedEffect(state.logs.size) {
        if (state.logs.isNotEmpty()) {
            listState.animateScrollToItem(state.logs.lastIndex)
        }
    }

    val titleSuffix = when {
        state.exitCode != null -> " (退出码: ${state.exitCode})"
        isActive -> " (运行中)"
        state.phase == GameLaunchPhase.FAILED -> " (失败)"
        else -> ""
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("runtime_log_console"),
        title = {
            Text(text = "运行时日志$titleSuffix")
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!state.statusMessage.isNullOrBlank()) {
                    Text(
                        text = state.statusMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state.phase == GameLaunchPhase.FAILED) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 160.dp, max = 320.dp)
                ) {
                    if (state.logs.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "暂无日志输出",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            items(state.logs) { line ->
                                Text(
                                    text = line,
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (isActive) {
                    TextButton(
                        onClick = onStopGame,
                        modifier = Modifier.testTag("runtime_stop_button")
                    ) {
                        Text("停止")
                    }
                }
                TextButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(state.logs.joinToString("\n")))
                        Toast.makeText(context, "已复制运行日志", Toast.LENGTH_SHORT).show()
                    },
                    enabled = state.logs.isNotEmpty()
                ) {
                    Text("复制")
                }
                TextButton(
                    onClick = onClearLogs,
                    enabled = state.logs.isNotEmpty()
                ) {
                    Text("清空")
                }
                TextButton(onClick = onDismiss) {
                    Text("关闭")
                }
            }
        }
    )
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
