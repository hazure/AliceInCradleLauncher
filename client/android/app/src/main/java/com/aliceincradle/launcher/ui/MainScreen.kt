package com.aliceincradle.launcher.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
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
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Terminal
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.aliceincradle.launcher.R
import com.aliceincradle.launcher.capability.AppCapabilities
import com.aliceincradle.launcher.capability.CapabilityType
import com.aliceincradle.launcher.capability.CaptureCallbacks
import com.aliceincradle.launcher.capability.CaptureEngineProvider
import com.aliceincradle.launcher.data.DownloadQueueManager
import com.aliceincradle.launcher.data.ManualShortCodeState
import com.aliceincradle.launcher.data.formatFileSize
import com.aliceincradle.launcher.display.DisplayFrameSourceFactory
import com.aliceincradle.launcher.display.GameDisplayActivity
import com.aliceincradle.launcher.display.GameDisplayRenderer
import com.aliceincradle.launcher.logging.AppLogger
import com.aliceincradle.launcher.runtime.CloudPatchEntry
import com.aliceincradle.launcher.runtime.OverallEnvironmentState
import com.aliceincradle.launcher.runtime.RuntimeDisplayDescriptor
import kotlinx.coroutines.launch

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MainScreen(viewModel: MainViewModel) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val acquisitionState by viewModel.acquisitionState.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()
    val pagerState = rememberPagerState(
        initialPage = uiState.selectedTab.ordinal,
        pageCount = { MainTab.entries.size }
    )

    val noBrowserText = stringResource(R.string.toast_no_browser)
    val restoreDefaultsMsg = stringResource(R.string.env_defaults_restored)
    val oldLogsClearedMsg = stringResource(R.string.settings_old_logs_cleared)
    val logClearedMsg = stringResource(R.string.log_cleared_ok)

    LaunchedEffect(uiState.selectedTab) {
        if (pagerState.currentPage != uiState.selectedTab.ordinal) {
            pagerState.scrollToPage(uiState.selectedTab.ordinal)
        }
    }

    LaunchedEffect(pagerState.settledPage) {
        val swipedTab = MainTab.entries.getOrNull(pagerState.settledPage)
        if (swipedTab != null && swipedTab != uiState.selectedTab) {
            viewModel.selectTab(swipedTab)
        }
    }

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

    BackHandler(
        enabled = uiState.secondaryRoute != null ||
            (uiState.selectedTab == MainTab.MORE && uiState.moreDestination != MoreDestination.MENU)
    ) {
        if (uiState.secondaryRoute != null) {
            viewModel.closeSecondaryRoute()
        } else {
            viewModel.navigateBackInMore()
        }
    }

    LaunchedEffect(acquisitionState.pendingExternalUrl, acquisitionState.noticeToken) {
        val externalUrl = acquisitionState.pendingExternalUrl
        if (!externalUrl.isNullOrBlank()) {
            runCatching {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(externalUrl))
                context.startActivity(intent)
            }.onFailure { err ->
                AppLogger.w("AICL_UI", "Failed opening netdisk/external URL", err, "url" to externalUrl)
                Toast.makeText(context, noBrowserText, Toast.LENGTH_SHORT).show()
            }
            viewModel.consumePendingExternalUrl()
        }
    }

    val openBrowser: (String) -> Unit = { url ->
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            context.startActivity(intent)
        }.onFailure { err ->
            AppLogger.w("AICL_UI", "Failed opening external URL", err, "url" to url)
            Toast.makeText(context, noBrowserText, Toast.LENGTH_SHORT).show()
        }
    }

    val triggerManualUpdateCheck: () -> Unit = {
        val pkgInfo = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0)
        }.getOrNull()
        val verName = pkgInfo?.versionName ?: uiState.versionOverview.localAicpVersion
        val verCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pkgInfo?.longVersionCode ?: 1L
        } else {
            @Suppress("DEPRECATION")
            pkgInfo?.versionCode?.toLong() ?: 1L
        }
        viewModel.checkForUpdates(verName, verCode)
    }

    val activeSecondary = uiState.secondaryRoute
    if (activeSecondary != null) {
        Scaffold(
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) }
        ) { innerPadding ->
            Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
                when (activeSecondary) {
                    SecondaryRoute.ENV_CONFIG -> EnvConfigScreen(
                        settings = settings,
                        onBack = { viewModel.closeSecondaryRoute() },
                        onPutEnvVar = { k, v -> viewModel.putEnvVar(k, v) },
                        onRemoveEnvVar = { k -> viewModel.removeEnvVar(k) },
                        onRestoreDefaults = { viewModel.restoreDefaultEnvVars(restoreDefaultsMsg) },
                        onToggleDxvkHud = { viewModel.setShowDxvkHud(it) },
                        onToggleAudioDriver = { viewModel.setEnableAudioDriver(it) },
                        onToggleNoExecHack = { viewModel.setEnableNoExecHack(it) },
                        onSelectRuntimeBackend = { viewModel.setRuntimeBackend(it) },
                        onRebuildWinePrefix = { viewModel.rebuildWinePrefix() },
                        onFullResetEnvironment = { viewModel.resetEnvironment() }
                    )

                    SecondaryRoute.SETTINGS -> SettingsScreen(
                        settings = settings,
                        cacheSizeBytes = uiState.cacheSizeBytes,
                        onBack = { viewModel.closeSecondaryRoute() },
                        onSelectTheme = { viewModel.setThemeMode(it) },
                        onSelectLanguage = { viewModel.setLanguage(it) },
                        onSelectRuntimeBackend = { viewModel.setRuntimeBackend(it) },
                        onClearCache = {
                            viewModel.clearAppCache { freed ->
                                context.getString(R.string.settings_cache_cleared, formatFileSize(freed))
                            }
                        },
                        onClearOldLogs = { viewModel.clearOldLogs(oldLogsClearedMsg) },
                        onResetBionicPrefix = { viewModel.resetBionicWinePrefix() },
                        onToggleDeveloperOptions = { viewModel.setDeveloperOptionsEnabled(it) },
                        onRunWineProbe = {
                            viewModel.closeSecondaryRoute()
                            viewModel.selectTab(MainTab.LOG)
                            viewModel.runWineProbe()
                        }
                    )

                    SecondaryRoute.ABOUT -> AboutScreen(
                        aboutState = uiState.aboutPage,
                        versionOverview = uiState.versionOverview,
                        onBack = { viewModel.closeSecondaryRoute() },
                        onCheckUpdate = triggerManualUpdateCheck,
                        onOpenUrl = openBrowser
                    )
                }
            }
        }
        return
    }

    Scaffold(
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        bottomBar = {
            NavigationBar {
                MainTab.entries.forEach { tab ->
                    val icon = when (tab) {
                        MainTab.HOME -> Icons.Filled.Home
                        MainTab.DOWNLOAD -> Icons.Filled.Download
                        MainTab.LOG -> Icons.Filled.Terminal
                        MainTab.MORE -> Icons.Rounded.MoreHoriz
                    }
                    val labelText = when (tab) {
                        MainTab.HOME -> stringResource(R.string.tab_home)
                        MainTab.DOWNLOAD -> stringResource(R.string.tab_download)
                        MainTab.LOG -> stringResource(R.string.tab_log)
                        MainTab.MORE -> stringResource(R.string.tab_more)
                    }
                    NavigationBarItem(
                        selected = uiState.selectedTab == tab,
                        onClick = { viewModel.selectTab(tab) },
                        icon = { Icon(imageVector = icon, contentDescription = labelText) },
                        label = { Text(text = labelText) }
                    )
                }
            }
        }
    ) { innerPadding ->
        val contentModifier = Modifier
            .fillMaxSize()
            .padding(innerPadding)

        HorizontalPager(
            state = pagerState,
            modifier = contentModifier
        ) { pageIndex ->
            when (MainTab.entries[pageIndex]) {
                MainTab.HOME -> HomeScreen(
                    versionOverview = uiState.versionOverview,
                    envState = uiState.environmentProvision,
                    runtimeState = uiState.gameRuntime,
                    onRefreshVersions = {
                        viewModel.refreshVersionOverview()
                        viewModel.refreshEnvironmentReadiness()
                    },
                    onOpenEnvConfig = { viewModel.openSecondaryRoute(SecondaryRoute.ENV_CONFIG) },
                    onRetryEnvironment = { viewModel.requestEnvironmentInitialization() },
                    onOpenFileManager = { viewModel.selectTab(MainTab.DOWNLOAD) },
                    onLaunchGame = { viewModel.launchGame() },
                    onApplyUpdate = { viewModel.applyAicpPatch() }
                )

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
                    onOpenExternalUrl = openBrowser,
                    onOpenCienFallback = { openBrowser(DownloadQueueManager.CIEN_FALLBACK_URL) },
                    onRefreshCatalog = { viewModel.refreshDownloadCatalog() },
                    onDetailClick = { viewModel.openCatalogItemDetail(it) },
                    onDismissDetail = { viewModel.dismissCatalogItemDetail() },
                    onOpenManualShortCode = { viewModel.openManualShortCodeDialog() },
                    onUninstallClick = { viewModel.requestUninstall(it) },
                    modifier = Modifier.fillMaxSize()
                )

                MainTab.LOG -> LogScreen(
                    rawLogs = uiState.gameRuntime.logs,
                    autoScrollEnabled = settings.autoScrollLogs,
                    onToggleAutoScroll = { viewModel.setAutoScrollLogs(it) },
                    onExportLogs = {
                        viewModel.exportLogsToFile { ok, detail ->
                            val msg = if (ok) {
                                context.getString(R.string.log_exported_ok, detail)
                            } else {
                                context.getString(R.string.log_exported_fail, detail)
                            }
                            coroutineScope.launch { snackbarHostState.showSnackbar(msg) }
                        }
                    },
                    onClearLogs = {
                        viewModel.clearRuntimeLogs()
                        coroutineScope.launch { snackbarHostState.showSnackbar(logClearedMsg) }
                    },
                    onOpenSettings = { viewModel.openSecondaryRoute(SecondaryRoute.SETTINGS) }
                )

                MainTab.MORE -> when (uiState.moreDestination) {
                    MoreDestination.SETTINGS -> SettingsScreen(
                        settings = settings,
                        cacheSizeBytes = uiState.cacheSizeBytes,
                        onBack = { viewModel.navigateBackInMore() },
                        onSelectTheme = { viewModel.setThemeMode(it) },
                        onSelectLanguage = { viewModel.setLanguage(it) },
                        onSelectRuntimeBackend = { viewModel.setRuntimeBackend(it) },
                        onClearCache = {
                            viewModel.clearAppCache { freed ->
                                context.getString(R.string.settings_cache_cleared, formatFileSize(freed))
                            }
                        },
                        onClearOldLogs = { viewModel.clearOldLogs(oldLogsClearedMsg) },
                        onResetBionicPrefix = { viewModel.resetBionicWinePrefix() },
                        onToggleDeveloperOptions = { viewModel.setDeveloperOptionsEnabled(it) },
                        onRunWineProbe = {
                            viewModel.navigateBackInMore()
                            viewModel.selectTab(MainTab.LOG)
                            viewModel.runWineProbe()
                        }
                    )

                    MoreDestination.ABOUT -> AboutScreen(
                        aboutState = uiState.aboutPage,
                        versionOverview = uiState.versionOverview,
                        onBack = { viewModel.navigateBackInMore() },
                        onCheckUpdate = triggerManualUpdateCheck,
                        onOpenUrl = openBrowser
                    )

                    MoreDestination.MENU -> MoreScreen(
                        destination = MoreDestination.MENU,
                        aboutState = uiState.aboutPage,
                        onNavigate = { dest ->
                            viewModel.openMoreDestination(dest)
                            if (dest == MoreDestination.SETTINGS) {
                                viewModel.refreshCacheSize()
                            }
                        },
                        onBack = { viewModel.navigateBackInMore() },
                        onSelectUpdateChannel = { viewModel.selectUpdateChannel(it) },
                        onCheckUpdate = { verName, verCode -> viewModel.checkForUpdates(verName, verCode) },
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }
    }

    if (uiState.downloadPage.pendingCaptureItemId != null) {
        var useExternalRelayFallback by remember(uiState.downloadPage.pendingCaptureItemId) {
            mutableStateOf(false)
        }
        val captureStatuses by AppCapabilities.registry.statuses.collectAsStateWithLifecycle()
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
        LaunchedEffect(uiState.gameRuntime.isConsoleVisible) {
            viewModel.consumePendingGameCrashLog()
        }
        RuntimeLogConsoleDialog(
            state = uiState.gameRuntime,
            onStopGame = { viewModel.stopGame() },
            onToggleLogPanel = { viewModel.toggleRuntimeLogPanel() },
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

    if (uiState.environmentProvision.showResetConfirmDialog) {
        EnvironmentResetConfirmDialog(
            onConfirm = { viewModel.resetEnvironment() },
            onDismiss = { viewModel.dismissResetEnvironmentDialog() }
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
    onCancelEnvironmentInit: () -> Unit,
    onResetEnvironment: () -> Unit,
    onRunWineProbe: () -> Unit
) {
    val isGameActive = runtimeState.phase == GameLaunchPhase.PREPARING ||
        runtimeState.phase == GameLaunchPhase.RUNNING
    val isBusy = state.phase == AicpPatchPhase.RUNNING || envState.isProvisioning || envState.isResetting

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
                        maxLines = 1,
                        softWrap = false,
                        color = when (envState.overallState) {
                            OverallEnvironmentState.READY -> MaterialTheme.colorScheme.primary
                            OverallEnvironmentState.FAILED -> MaterialTheme.colorScheme.error
                            else -> MaterialTheme.colorScheme.onSurface
                        },
                        modifier = Modifier.testTag("env_overall_status_text")
                    )
                    if (!envState.isProvisioning && !envState.isResetting && envState.overallState != OverallEnvironmentState.READY) {
                        TextButton(
                            onClick = onInitEnvironment,
                            modifier = Modifier.testTag("env_init_button")
                        ) {
                            Text(
                                text = if (envState.overallState == OverallEnvironmentState.FAILED) {
                                    "重试初始化"
                                } else {
                                    "初始化运行环境"
                                },
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    } else if (envState.isProvisioning) {
                        TextButton(
                            onClick = onCancelEnvironmentInit,
                            modifier = Modifier.testTag("env_provision_cancel_button")
                        ) {
                            Text(text = "取消", maxLines = 1, softWrap = false)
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

                if (!envState.isProvisioning) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(
                            onClick = onRunWineProbe,
                            enabled = !isBusy && !isGameActive,
                            modifier = Modifier.testTag("env_wine_probe_button")
                        ) {
                            Text(
                                text = "Wine 探针(cmd)",
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                        TextButton(
                            onClick = onResetEnvironment,
                            enabled = !isBusy,
                            modifier = Modifier.testTag("env_reset_button")
                        ) {
                            Text(
                                text = if (envState.isResetting) "重置中..." else "重置运行环境",
                                maxLines = 1,
                                softWrap = false,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }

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
private fun EnvironmentResetConfirmDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = "确认重置运行环境？") },
        text = {
            Text(
                text = "将安全清理 Wine 运行时、WinePrefix 容器与 mini-libs 共享库（不会删除已下载的游戏本体与压缩包），清理完成后环境状态将重置为「未初始化」，可随时重新初始化。",
                style = MaterialTheme.typography.bodyMedium
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                modifier = Modifier.testTag("env_reset_confirm_button")
            ) {
                Text(text = "确认重置")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("env_reset_cancel_button")
            ) {
                Text(text = "取消")
            }
        }
    )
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
    onToggleLogPanel: () -> Unit,
    onClearLogs: () -> Unit,
    onDismiss: () -> Unit
) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val listState = rememberLazyListState()
    val isActive = state.phase == GameLaunchPhase.PREPARING || state.phase == GameLaunchPhase.RUNNING
    var activeSurfaceHolder by remember { mutableStateOf<SurfaceHolder?>(null) }
    var isPreviewPaused by remember { mutableStateOf(false) }
    var hasRenderedFrame by remember(state.framebufferPath, state.displaySocketPath, state.isDisplayActive) { mutableStateOf(false) }

    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_PAUSE -> isPreviewPaused = true
                androidx.lifecycle.Lifecycle.Event.ON_RESUME -> isPreviewPaused = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(state.logs.size) {
        if (state.logs.isNotEmpty() && state.isLogPanelExpanded) {
            listState.animateScrollToItem(state.logs.lastIndex)
        }
    }

    DisposableEffect(
        activeSurfaceHolder,
        state.displayKind,
        state.framebufferPath,
        state.displaySocketPath,
        state.displaySessionId,
        state.isDisplayActive,
        isPreviewPaused
    ) {
        val holder = activeSurfaceHolder
        val source = if (holder != null && !isPreviewPaused) {
            DisplayFrameSourceFactory.createFromPath(
                displayKind = state.displayKind,
                framebufferPath = state.framebufferPath,
                isActive = state.isDisplayActive,
                displaySocketPath = state.displaySocketPath,
                sessionId = state.displaySessionId
            )
        } else {
            null
        }
        val renderer = if (holder != null && source != null) {
            GameDisplayRenderer(
                frameSource = source,
                onFirstFrameRendered = { hasRenderedFrame = true }
            ).also { it.start(holder) }
        } else {
            null
        }
        onDispose {
            renderer?.stop()
        }
    }

    val titleSuffix = when {
        state.exitCode != null -> " (退出码: ${state.exitCode})"
        isActive -> " (运行中)"
        state.phase == GameLaunchPhase.FAILED -> " (失败)"
        else -> ""
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .padding(8.dp)
                .testTag("runtime_log_console"),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "游戏视窗$titleSuffix",
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (!state.framebufferPath.isNullOrBlank() ||
                            !state.displaySocketPath.isNullOrBlank() ||
                            !state.inputSocketPath.isNullOrBlank()
                        ) {
                            TextButton(
                                onClick = {
                                    isPreviewPaused = true
                                    try {
                                        context.startActivity(
                                            GameDisplayActivity.createIntent(
                                                context = context,
                                                displayKind = state.displayKind,
                                                framebufferPath = state.framebufferPath,
                                                inputSocketPath = state.inputSocketPath,
                                                sessionId = state.displaySessionId,
                                                displaySocketPath = state.displaySocketPath,
                                                transport = state.displayTransport
                                            )
                                        )
                                    } catch (t: Throwable) {
                                        AppLogger.e("AICL_MAIN_SCREEN", "Failed launching GameDisplayActivity", t)
                                        Toast.makeText(
                                            context,
                                            "启动独立全屏视窗失败: ${t.message ?: t.javaClass.simpleName}",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                },
                                modifier = Modifier.testTag("runtime_open_fullscreen_game_button")
                            ) {
                                Text("独立全屏")
                            }
                        }
                        TextButton(
                            onClick = onToggleLogPanel,
                            modifier = Modifier.testTag("runtime_toggle_logs_button")
                        ) {
                            Text(if (state.isLogPanelExpanded) "折叠日志" else "展开日志")
                        }
                        if (isActive) {
                            TextButton(
                                onClick = onStopGame,
                                modifier = Modifier.testTag("runtime_stop_button")
                            ) {
                                Text("停止")
                            }
                        }
                        TextButton(onClick = onDismiss) {
                            Text("关闭")
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .background(Color.Black, MaterialTheme.shapes.small)
                ) {
                    AndroidView(
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("runtime_game_surface"),
                        factory = { viewContext ->
                            SurfaceView(viewContext).apply {
                                holder.addCallback(object : SurfaceHolder.Callback {
                                    override fun surfaceCreated(surfaceHolder: SurfaceHolder) {
                                        activeSurfaceHolder = surfaceHolder
                                    }

                                    override fun surfaceChanged(
                                        surfaceHolder: SurfaceHolder,
                                        format: Int,
                                        width: Int,
                                        height: Int
                                    ) {
                                        activeSurfaceHolder = surfaceHolder
                                    }

                                    override fun surfaceDestroyed(surfaceHolder: SurfaceHolder) {
                                        if (activeSurfaceHolder === surfaceHolder) {
                                            activeSurfaceHolder = null
                                        }
                                    }
                                })
                            }
                        }
                    )
                    if (!hasRenderedFrame) {
                        val isDacMode = !state.displaySocketPath.isNullOrBlank() ||
                            state.displayKind == RuntimeDisplayDescriptor.KIND_BIONIC_DAC
                        val hint = when {
                            !state.isDisplayActive && !isActive -> "游戏画面未运行（可查看下方日志或关闭窗口）"
                            isDacMode -> "正在等待 Bionic DAC 帧缓冲..."
                            state.framebufferPath.isNullOrBlank() -> "正在初始化 Xvfb 共享内存帧缓冲..."
                            else -> "等待 Xvfb 画面输出..."
                        }
                        Text(
                            text = hint,
                            color = Color.White.copy(alpha = 0.78f),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(12.dp)
                        )
                    }
                }

                if (state.isLogPanelExpanded) {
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
                            .heightIn(min = 120.dp, max = 240.dp)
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
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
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
                    }
                } else {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = state.logs.lastOrNull() ?: (state.statusMessage ?: "暂无日志输出"),
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                onClick = {
                                    clipboard.setText(AnnotatedString(state.logs.joinToString("\n")))
                                    Toast.makeText(context, "已复制运行日志", Toast.LENGTH_SHORT).show()
                                },
                                enabled = state.logs.isNotEmpty()
                            ) {
                                Text("复制")
                            }
                        }
                    }
                }
            }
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
