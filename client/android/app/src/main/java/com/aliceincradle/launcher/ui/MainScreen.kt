package com.aliceincradle.launcher.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.BackEventCompat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aliceincradle.launcher.capability.AppCapabilities
import com.aliceincradle.launcher.capability.CapabilityType
import com.aliceincradle.launcher.capability.CaptureCallbacks
import com.aliceincradle.launcher.capability.CaptureEngineProvider
import com.aliceincradle.launcher.data.DownloadQueueManager
import com.aliceincradle.launcher.data.ManualShortCodeState
import com.aliceincradle.launcher.logging.AppLogger
import com.aliceincradle.launcher.runtime.DiscoveredGameCandidate
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.launch

internal data class PredictiveBackVisualState(
    val scale: Float = 1f,
    val translationX: Float = 0f,
    val translationY: Float = 0f,
    val cornerRadiusDp: Float = 0f,
    val alpha: Float = 1f,
    val elevationPx: Float = 0f,
    val scrimAlpha: Float = 0f
)

internal fun computePredictiveBackVisualState(
    progress: Float,
    swipeEdge: Int,
    verticalDragPx: Float,
    density: Float,
    isSecondaryPage: Boolean
): PredictiveBackVisualState {
    val p = progress.coerceIn(0f, 1f)
    if (p <= 0.0005f) return PredictiveBackVisualState()
    val horizontalDir = if (swipeEdge == BackEventCompat.EDGE_RIGHT) -1f else 1f
    val maxDragY = (if (isSecondaryPage) 40f else 24f) * density
    val clampedDragY = verticalDragPx.coerceIn(-maxDragY, maxDragY)
    return if (isSecondaryPage) {
        PredictiveBackVisualState(
            scale = 1f - (p * 0.14f),
            translationX = horizontalDir * (48f * density) * p,
            translationY = (14f * density) * p + clampedDragY,
            cornerRadiusDp = 28f * p,
            alpha = 1f - (p * 0.10f),
            elevationPx = 14f * density * p,
            scrimAlpha = 0.22f * (1f - p * 0.6f)
        )
    } else {
        PredictiveBackVisualState(
            scale = 1f - (p * 0.10f),
            translationX = horizontalDir * (32f * density) * p,
            translationY = (8f * density) * p + clampedDragY,
            cornerRadiusDp = 20f * p,
            alpha = 1f - (p * 0.10f),
            elevationPx = 8f * density * p,
            scrimAlpha = 0.14f * (1f - p * 0.6f)
        )
    }
}

@Composable
fun MainScreen(viewModel: MainViewModel) {
    val uiState by viewModel.uiState.collectAsState()
    val acquisitionState by viewModel.acquisitionState.collectAsState()
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val snackbarHostState = remember { SnackbarHostState() }
    val reboundScope = rememberCoroutineScope()

    val hasSecondaryPage = uiState.activeSecondaryPage != null
    val canNavigateBackToHome = !hasSecondaryPage && uiState.selectedTab != MainTab.HOME
    val predictiveProgressAnim = remember { Animatable(0f) }
    val predictiveDeltaYAnim = remember { Animatable(0f) }
    var predictiveSwipeEdge by remember { mutableIntStateOf(BackEventCompat.EDGE_LEFT) }
    var predictiveStartY by remember { mutableFloatStateOf(Float.NaN) }

    if (uiState.settings.predictiveBackEnabled) {
        PredictiveBackHandler(enabled = hasSecondaryPage || canNavigateBackToHome) { progress ->
            predictiveStartY = Float.NaN
            try {
                progress.collect { backEvent ->
                    predictiveSwipeEdge = backEvent.swipeEdge
                    if (predictiveStartY.isNaN()) {
                        predictiveStartY = backEvent.touchY
                    }
                    val rawDeltaY = (backEvent.touchY - predictiveStartY) * 0.22f
                    predictiveProgressAnim.snapTo(backEvent.progress.coerceIn(0f, 1f))
                    predictiveDeltaYAnim.snapTo(rawDeltaY)
                }
                predictiveStartY = Float.NaN
                predictiveProgressAnim.snapTo(0f)
                predictiveDeltaYAnim.snapTo(0f)
                if (hasSecondaryPage) {
                    viewModel.popSecondaryPage()
                } else if (canNavigateBackToHome) {
                    viewModel.selectTab(MainTab.HOME)
                }
            } catch (ce: CancellationException) {
                predictiveStartY = Float.NaN
                val reboundSpec = spring<Float>(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessMediumLow
                )
                reboundScope.launch {
                    launch { predictiveProgressAnim.animateTo(0f, animationSpec = reboundSpec) }
                    launch { predictiveDeltaYAnim.animateTo(0f, animationSpec = reboundSpec) }
                }
                throw ce
            }
        }
    } else {
        BackHandler(enabled = hasSecondaryPage || canNavigateBackToHome) {
            if (hasSecondaryPage) {
                viewModel.popSecondaryPage()
            } else if (canNavigateBackToHome) {
                viewModel.selectTab(MainTab.HOME)
            }
        }
    }

    LaunchedEffect(uiState.snackbar.token) {
        val msg = uiState.snackbar.message
        if (uiState.snackbar.token > 0L && msg.isNotBlank()) {
            snackbarHostState.showSnackbar(
                message = msg,
                duration = SnackbarDuration.Short
            )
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
                viewModel.showSnackbar("未找到可用浏览器")
            }
            viewModel.consumePendingExternalUrl()
        }
    }

    Scaffold(
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
            )
        },
        bottomBar = {
            MainBottomNavigationBar(
                selectedTab = uiState.selectedTab,
                smoothAnimations = uiState.settings.smoothAnimationsEnabled,
                onSelectTab = { viewModel.selectTab(it) }
            )
        }
    ) { innerPadding ->
        val predictiveVisual = computePredictiveBackVisualState(
            progress = predictiveProgressAnim.value,
            swipeEdge = predictiveSwipeEdge,
            verticalDragPx = predictiveDeltaYAnim.value,
            density = density,
            isSecondaryPage = hasSecondaryPage
        )
        val surfaceColor = MaterialTheme.colorScheme.surface

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (predictiveVisual.scrimAlpha > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.scrim.copy(alpha = predictiveVisual.scrimAlpha))
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = predictiveVisual.scale
                        scaleY = predictiveVisual.scale
                        translationX = predictiveVisual.translationX
                        translationY = predictiveVisual.translationY
                        alpha = predictiveVisual.alpha
                        shadowElevation = predictiveVisual.elevationPx
                        shape = RoundedCornerShape(predictiveVisual.cornerRadiusDp.dp)
                        clip = predictiveVisual.cornerRadiusDp > 0.5f
                    }
                    .background(surfaceColor)
            ) {
                // Layered navigation: Level-2 secondary page overlays Level-1 tabs without clobbering origin tab
                AnimatedContent(
                    targetState = uiState.activeSecondaryPage,
                    transitionSpec = {
                        if (!uiState.settings.smoothAnimationsEnabled) {
                            EnterTransition.None togetherWith ExitTransition.None
                        } else if (targetState == null) {
                            (fadeIn(tween(190)) + slideInHorizontally(tween(200)) { -it / 10 }) togetherWith
                                (fadeOut(tween(170)) + slideOutHorizontally(tween(190)) { it / 8 })
                        } else {
                            (fadeIn(tween(190)) + slideInHorizontally(tween(200)) { it / 8 }) togetherWith
                                (fadeOut(tween(170)) + slideOutHorizontally(tween(190)) { -it / 10 })
                        }
                    },
                    label = "secondary_page_layer_transition"
                ) { secondaryPage ->
                    when (secondaryPage) {
                        SecondaryDestination.SETTINGS -> MoreSettingsSubScreen(
                            settings = uiState.settings,
                            roomScan = uiState.homePage.roomScan,
                            onSelectThemeMode = { viewModel.selectThemeMode(it) },
                            onToggleSmoothAnimations = { viewModel.setSmoothAnimationsEnabled(it) },
                            onTogglePredictiveBack = { viewModel.setPredictiveBackEnabled(it) },
                            onToggleVerifyHashes = { viewModel.setVerifyHashesOnLaunch(it) },
                            onUpsertCustomEnvVar = { k, v -> viewModel.upsertCustomEnvVar(k, v) },
                            onRemoveCustomEnvVar = { k -> viewModel.removeCustomEnvVar(k) },
                            onListExportableLogFiles = { viewModel.listExportableLogFiles() },
                            onDeleteLogFile = { file -> viewModel.deleteLogFile(file) },
                            onSetDeclaredToggle = { key, enabled -> viewModel.setDeclaredSettingToggle(key, enabled) },
                            onSetDeclaredValue = { key, value -> viewModel.setDeclaredSettingValue(key, value) },
                            onComponentAction = { actionId -> viewModel.dispatchHomeAction(actionId) },
                            onShowSnackbar = { viewModel.showSnackbar(it) },
                            onBack = { viewModel.popSecondaryPage() },
                            modifier = Modifier.fillMaxSize()
                        )

                    SecondaryDestination.ABOUT -> MoreAboutSubScreen(
                        aboutState = uiState.aboutPage,
                        onSelectUpdateChannel = { viewModel.selectUpdateChannel(it) },
                        onCheckUpdate = { verName, verCode -> viewModel.checkForUpdates(verName, verCode) },
                        onShowSnackbar = { viewModel.showSnackbar(it) },
                        onBack = { viewModel.popSecondaryPage() },
                        modifier = Modifier.fillMaxSize()
                    )

                    null -> AnimatedContent(
                        targetState = uiState.selectedTab,
                        transitionSpec = {
                            if (!uiState.settings.smoothAnimationsEnabled) {
                                EnterTransition.None togetherWith ExitTransition.None
                            } else {
                                val direction = if (targetState.ordinal >= initialState.ordinal) 1 else -1
                                (fadeIn(tween(200)) + slideInHorizontally(tween(200)) { direction * (it / 12) }) togetherWith
                                    (fadeOut(tween(180)) + slideOutHorizontally(tween(180)) { -direction * (it / 12) })
                            }
                        },
                        label = "main_tab_transition"
                    ) { tab ->
                        when (tab) {
                            MainTab.HOME -> HomeScreen(
                                homeState = uiState.homePage,
                                gameRuntime = uiState.gameRuntime,
                                onAction = { actionId -> viewModel.dispatchHomeAction(actionId) },
                                onOpenFullscreenDisplay = {
                                    viewModel.openFullscreenGameDisplay()?.let { intent ->
                                        runCatching { context.startActivity(intent) }.onFailure { err ->
                                            AppLogger.w("AICL_UI", "Failed opening GameDisplayActivity", err)
                                            viewModel.showSnackbar("无法打开游戏画面窗口")
                                        }
                                    }
                                },
                                onListExportableLogFiles = { viewModel.listExportableLogFiles() },
                                onShowSnackbar = { viewModel.showSnackbar(it) },
                                modifier = Modifier.fillMaxSize()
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
                                        viewModel.showSnackbar("未找到可用浏览器")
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
                                        viewModel.showSnackbar("未找到可用浏览器")
                                    }
                                },
                                onRefreshCatalog = { viewModel.refreshDownloadCatalog() },
                                onDetailClick = { viewModel.openCatalogItemDetail(it) },
                                onDismissDetail = { viewModel.dismissCatalogItemDetail() },
                                onOpenManualShortCode = { viewModel.openManualShortCodeDialog() },
                                onUninstallClick = { viewModel.requestUninstall(it) },
                                onShowSnackbar = { viewModel.showSnackbar(it) },
                                modifier = Modifier.fillMaxSize()
                            )

                            MainTab.MORE -> MoreRootMenuScreen(
                                menuItems = defaultMoreMenuItems(),
                                onItemClick = { dest -> viewModel.openMoreDestination(dest) },
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                }
            }
        }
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

    if (uiState.pendingGameChoices.isNotEmpty()) {
        GameLaunchChooserDialog(
            candidates = uiState.pendingGameChoices,
            onSelect = { candidate -> viewModel.selectGameCandidateToLaunch(candidate) },
            onDismiss = { viewModel.dismissGameLaunchChooser() }
        )
    }

    uiState.popupDialog?.let { popup ->
        AlertDialog(
            onDismissRequest = { viewModel.dismissPopupDialog() },
            title = { Text(popup.title) },
            text = { Text(popup.message) },
            confirmButton = {
                TextButton(
                    onClick = {
                        val actionId = popup.confirmActionId
                        viewModel.dismissPopupDialog()
                        if (!actionId.isNullOrBlank()) {
                            viewModel.dispatchHomeAction(actionId)
                        }
                    }
                ) {
                    Text(popup.confirmLabel)
                }
            },
            dismissButton = popup.dismissLabel?.let { label ->
                {
                    TextButton(onClick = { viewModel.dismissPopupDialog() }) {
                        Text(label)
                    }
                }
            }
        )
    }
}

@Composable
private fun MainBottomNavigationBar(
    selectedTab: MainTab,
    smoothAnimations: Boolean,
    onSelectTab: (MainTab) -> Unit
) {
    Surface(
        color = NavigationBarDefaults.containerColor,
        tonalElevation = NavigationBarDefaults.Elevation,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("main_bottom_navigation")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(NavigationBarDefaults.windowInsets)
                .height(64.dp)
                .padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            MainTab.entries.forEach { tab ->
                val isSelected = selectedTab == tab
                val icon = when (tab) {
                    MainTab.HOME -> Icons.Filled.Home
                    MainTab.DOWNLOAD -> Icons.Filled.Download
                    MainTab.MORE -> Icons.Rounded.MoreHoriz
                }
                val indicatorColor by animateColorAsState(
                    targetValue = if (isSelected) {
                        MaterialTheme.colorScheme.secondaryContainer
                    } else {
                        Color.Transparent
                    },
                    animationSpec = tween(durationMillis = if (smoothAnimations) 180 else 0),
                    label = "nav_indicator_${tab.name}"
                )
                val iconTint by animateColorAsState(
                    targetValue = if (isSelected) {
                        MaterialTheme.colorScheme.onSecondaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    animationSpec = tween(durationMillis = if (smoothAnimations) 180 else 0),
                    label = "nav_tint_${tab.name}"
                )
                val interactionSource = remember(tab) { MutableInteractionSource() }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .semantics(mergeDescendants = true) {
                            selected = isSelected
                        }
                        .clickable(
                            interactionSource = interactionSource,
                            indication = null,
                            role = Role.Tab,
                            onClick = { onSelectTab(tab) }
                        )
                        .testTag("nav_tab_${tab.name.lowercase()}"),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .width(56.dp)
                                .height(30.dp)
                                .clip(CircleShape)
                                .background(indicatorColor),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = icon,
                                contentDescription = tab.label,
                                tint = iconTint,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        AnimatedVisibility(
                            visible = isSelected,
                            enter = if (smoothAnimations) {
                                fadeIn(tween(180)) + expandVertically(
                                    animationSpec = tween(180),
                                    expandFrom = Alignment.Top
                                )
                            } else {
                                EnterTransition.None
                            },
                            exit = if (smoothAnimations) {
                                fadeOut(tween(150)) + shrinkVertically(
                                    animationSpec = tween(150),
                                    shrinkTowards = Alignment.Top
                                )
                            } else {
                                ExitTransition.None
                            }
                        ) {
                            Text(
                                text = tab.label,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                modifier = Modifier
                                    .padding(top = 3.dp)
                                    .testTag("nav_tab_label_${tab.name.lowercase()}")
                            )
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

@Composable
private fun GameLaunchChooserDialog(
    candidates: List<DiscoveredGameCandidate>,
    onSelect: (DiscoveredGameCandidate) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("game_launch_picker_dialog"),
        title = { Text(text = "选择要启动的游戏目录") },
        text = {
            GameLaunchChooserList(
                candidates = candidates,
                onSelect = onSelect
            )
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("game_launch_picker_cancel")
            ) {
                Text(text = "取消")
            }
        }
    )
}

@Composable
internal fun GameLaunchChooserList(
    candidates: List<DiscoveredGameCandidate>,
    onSelect: (DiscoveredGameCandidate) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 320.dp)
            .verticalScroll(rememberScrollState())
            .testTag("game_launch_picker_list"),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "在 Games 目录下检测到 ${candidates.size} 个可用游戏本体，请选择本次要启动的目录：",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        candidates.forEachIndexed { index, candidate ->
            OutlinedCard(
                onClick = { onSelect(candidate) },
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("game_launch_choice_$index")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Folder,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = candidate.dirName,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = candidate.executableRelativePath,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Icon(
                        imageVector = Icons.Filled.PlayArrow,
                        contentDescription = "启动 ${candidate.dirName}",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
}
