package com.aliceincradle.launcher.ui

import android.content.Intent
import android.net.Uri
import android.view.MotionEvent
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.aliceincradle.launcher.capability.AppCapabilities
import com.aliceincradle.launcher.capability.CapabilityType
import com.aliceincradle.launcher.capability.CaptureCallbacks
import com.aliceincradle.launcher.capability.CaptureEngineProvider
import com.aliceincradle.launcher.data.DownloadQueueManager
import com.aliceincradle.launcher.data.ManualShortCodeState
import com.aliceincradle.launcher.display.DacInputEvent
import com.aliceincradle.launcher.display.DacTouchInputClient
import com.aliceincradle.launcher.display.DisplayFrameSourceFactory
import com.aliceincradle.launcher.display.DisplayViewportRect
import com.aliceincradle.launcher.display.GameDisplayActivity
import com.aliceincradle.launcher.display.GameDisplayRenderer
import com.aliceincradle.launcher.logging.AppLogger
import java.util.concurrent.atomic.AtomicReference

@Composable
fun MainScreen(viewModel: MainViewModel) {
    val uiState by viewModel.uiState.collectAsState()
    val acquisitionState by viewModel.acquisitionState.collectAsState()
    val context = LocalContext.current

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
                modifier = contentModifier.testTag("home_empty_container")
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

    if (uiState.gameRuntime.isConsoleOpen) {
        RuntimeLogConsoleDialog(
            state = uiState.gameRuntime,
            onStopGame = { viewModel.stopGame() },
            onClearLogs = { viewModel.clearRuntimeLogs() },
            onToggleLogPanel = { viewModel.toggleRuntimeLogPanel() },
            onLaunchFullscreen = {
                val disp = uiState.gameRuntime.display
                if (disp != null && disp.isActive) {
                    val intent = GameDisplayActivity.createIntent(
                        context = context,
                        displayKind = disp.kind,
                        framebufferPath = disp.framebufferFile?.absolutePath,
                        inputSocketPath = disp.inputSocketPath,
                        sessionId = disp.sessionId,
                        displaySocketPath = disp.displaySocketPath,
                        transport = disp.transport
                    )
                    context.startActivity(intent)
                }
            },
            onDismiss = { viewModel.dismissRuntimeConsole() }
        )
    }
}

@Composable
private fun RuntimeLogConsoleDialog(
    state: GameRuntimeUiState,
    onStopGame: () -> Unit,
    onClearLogs: () -> Unit,
    onToggleLogPanel: () -> Unit,
    onLaunchFullscreen: () -> Unit,
    onDismiss: () -> Unit
) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val listState = rememberLazyListState()
    var activeSurfaceHolder by remember { mutableStateOf<SurfaceHolder?>(null) }
    var hasRenderedFrame by remember(state.framebufferPath, state.display?.displaySocketPath) { mutableStateOf(false) }
    val currentViewportRef = remember { AtomicReference(DisplayViewportRect(0f, 0f, 1280f, 720f)) }

    val displayDesc = state.display
    val inputSockPath = displayDesc?.inputSocketPath.orEmpty()
    val sessionId = displayDesc?.sessionId.orEmpty()
    val touchClient = remember(inputSockPath) {
        if (inputSockPath.isNotBlank()) {
            DacTouchInputClient(inputSockPath) { msg ->
                AppLogger.w("AICL_PREVIEW_TOUCH", msg)
            }
        } else {
            null
        }
    }
    DisposableEffect(touchClient) {
        onDispose {
            runCatching { touchClient?.close() }.onFailure { t ->
                AppLogger.w("AICL_PREVIEW_TOUCH", "Error closing preview touch client", t)
            }
        }
    }
    val latestTouchClient by rememberUpdatedState(touchClient)
    val latestSessionId by rememberUpdatedState(sessionId)

    LaunchedEffect(state.logs.size, state.isLogPanelExpanded) {
        if (state.isLogPanelExpanded && state.logs.isNotEmpty()) {
            listState.scrollToItem(state.logs.lastIndex)
        }
    }

    DisposableEffect(
        activeSurfaceHolder,
        state.framebufferPath,
        displayDesc?.displaySocketPath,
        state.isDisplayActive
    ) {
        val holder = activeSurfaceHolder
        val source = if (holder != null && displayDesc != null && displayDesc.isActive) {
            DisplayFrameSourceFactory.createFromPath(
                displayKind = displayDesc.kind,
                framebufferPath = state.framebufferPath,
                isActive = true,
                displaySocketPath = displayDesc.displaySocketPath,
                sessionId = displayDesc.sessionId
            )
        } else {
            null
        }
        val renderer = if (holder != null && source != null) {
            GameDisplayRenderer(
                frameSource = source,
                onFirstFrameRendered = { hasRenderedFrame = true },
                onViewportUpdated = { vp -> currentViewportRef.set(vp) }
            ).also { it.start(holder) }
        } else {
            null
        }
        onDispose {
            renderer?.stop()
        }
    }

    val isActive = state.phase == GameLaunchPhase.LAUNCHING ||
        state.phase == GameLaunchPhase.RUNNING ||
        state.phase == GameLaunchPhase.STOPPING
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
                        if (state.isDisplayActive) {
                            TextButton(
                                onClick = onLaunchFullscreen,
                                modifier = Modifier.testTag("runtime_fullscreen_button")
                            ) {
                                Text("全屏")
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
                                setOnTouchListener { view, motionEvent ->
                                    val events = DacInputEvent.fromMotionEvent(
                                        event = motionEvent,
                                        viewport = currentViewportRef.get(),
                                        sessionId = latestSessionId
                                    )
                                    events.forEach { ev -> latestTouchClient?.enqueue(ev) }
                                    if (motionEvent.actionMasked == MotionEvent.ACTION_UP) {
                                        view.performClick()
                                    }
                                    true
                                }
                            }
                        }
                    )
                    if (!hasRenderedFrame) {
                        val hint = when {
                            !state.isDisplayActive && !isActive -> "游戏画面未运行（可查看下方日志或关闭窗口）"
                            displayDesc?.displaySocketPath?.isNotBlank() == true -> "正在等待 DAC/Wayland 画面输出..."
                            state.framebufferPath.isNullOrBlank() -> "正在初始化显示帧缓冲..."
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
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 96.dp, max = 180.dp)
                    ) {
                        if (state.logs.isEmpty()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp)
                            ) {
                                Text(
                                    text = state.statusMessage ?: "暂无日志输出",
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
