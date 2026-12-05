package com.aliceincradle.launcher.ui

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.DisplaySettings
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aliceincradle.launcher.capability.RoomScanSummary
import com.aliceincradle.launcher.data.formatFileSize
import com.aliceincradle.launcher.logging.AppLogger
import com.aliceincradle.launcher.logging.LogExportHelper
import java.io.File

data class HomeStatusUiState(
    val roomScan: RoomScanSummary = RoomScanSummary(),
    val componentDiskReadiness: Map<String, Boolean> = emptyMap(),
    val activeGameTitle: String? = null,
    val activeGameDirName: String? = null,
    val hasPlayableGame: Boolean = false,
    val discoveredGameCount: Int = 0,
    val isRefreshing: Boolean = false,
    val statusError: String? = null
) {
    /**
     * Single source of truth for runtime readiness shared by Home status card, header subtitle,
     * failure hint, and primary action CTA (works with or without optional `layout.json`).
     */
    val isRuntimeReady: Boolean
        get() = when {
            roomScan.hashMismatchNotices.isNotEmpty() -> false
            roomScan.coreRuntimeReady -> true
            roomScan.primaryLayout != null -> componentDiskReadiness.values.all { it }
            else -> false
        }
}

internal data class HomePrimaryActionSpec(
    val actionId: String,
    val label: String,
    val icon: ImageVector?,
    val enabled: Boolean,
    val showSpinner: Boolean = false
)

internal fun resolveHomePrimaryAction(
    homeState: HomeStatusUiState,
    gameRuntime: GameRuntimeUiState
): HomePrimaryActionSpec {
    val runtimeReady = homeState.isRuntimeReady

    return when (gameRuntime.phase) {
        GameLaunchPhase.LAUNCHING -> HomePrimaryActionSpec(
            actionId = "launch_game",
            label = "正在启动…",
            icon = null,
            enabled = false,
            showSpinner = true
        )
        GameLaunchPhase.STOPPING -> HomePrimaryActionSpec(
            actionId = "stop_game",
            label = "正在停止…",
            icon = null,
            enabled = false,
            showSpinner = true
        )
        GameLaunchPhase.RUNNING -> HomePrimaryActionSpec(
            actionId = "restart_game",
            label = "重新启动",
            icon = Icons.Outlined.RestartAlt,
            enabled = true
        )
        GameLaunchPhase.FAILED -> when {
            !homeState.hasPlayableGame -> HomePrimaryActionSpec(
                actionId = "navigate_download",
                label = "导入游戏",
                icon = Icons.Filled.Download,
                enabled = true
            )
            !runtimeReady -> HomePrimaryActionSpec(
                actionId = "navigate_download",
                label = "导入组件",
                icon = Icons.Filled.Download,
                enabled = true
            )
            else -> HomePrimaryActionSpec(
                actionId = "launch_game",
                label = "重新启动",
                icon = Icons.Outlined.RestartAlt,
                enabled = true
            )
        }
        GameLaunchPhase.IDLE -> when {
            !homeState.hasPlayableGame -> HomePrimaryActionSpec(
                actionId = "navigate_download",
                label = "导入游戏",
                icon = Icons.Filled.Download,
                enabled = true
            )
            !runtimeReady -> HomePrimaryActionSpec(
                actionId = "navigate_download",
                label = "导入组件",
                icon = Icons.Filled.Download,
                enabled = true
            )
            else -> HomePrimaryActionSpec(
                actionId = "launch_game",
                label = "启动游戏",
                icon = Icons.Filled.PlayArrow,
                enabled = true
            )
        }
    }
}

internal fun resolvePlainHomeFailureMessage(
    homeState: HomeStatusUiState,
    gameRuntime: GameRuntimeUiState
): String? {
    if (gameRuntime.phase == GameLaunchPhase.FAILED) {
        return when {
            !homeState.hasPlayableGame -> "还没找到游戏本体，请前往「下载」页导入游戏。"
            !homeState.isRuntimeReady -> "运行组件还没准备好，请前往「下载」页安装组件。"
            gameRuntime.errorMessage?.contains("超时") == true -> "启动超时，可重试或导出日志排查。"
            gameRuntime.errorMessage?.contains("校验") == true -> "组件校验未通过，可重试或前往「下载」页重装。"
            else -> "游戏未能正常启动，可重试或导出日志排查。"
        }
    }
    if (!homeState.statusError.isNullOrBlank()) {
        return if (homeState.statusError.contains("超时")) {
            "环境检测超时，可重试或导出日志排查。"
        } else {
            "环境检测未完成，可重试或导出日志排查。"
        }
    }
    if (homeState.roomScan.rejectedNotices.isNotEmpty()) {
        return "部分运行组件未能加载，可重试或导出日志排查。"
    }
    return null
}

@Composable
internal fun HomeScreen(
    homeState: HomeStatusUiState,
    gameRuntime: GameRuntimeUiState,
    onAction: (String) -> Unit,
    onOpenFullscreenDisplay: () -> Unit,
    onListExportableLogFiles: () -> List<File> = { emptyList() },
    onShowSnackbar: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var pendingLogFile by remember { mutableStateOf<File?>(null) }

    val exportLogLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain")
    ) { targetUri ->
        val src = pendingLogFile
        pendingLogFile = null
        if (targetUri == null) return@rememberLauncherForActivityResult
        if (src == null) {
            onShowSnackbar("未找到可导出的日志文件")
            return@rememberLauncherForActivityResult
        }
        LogExportHelper.writeLogFileToUri(context, src, targetUri)
            .onSuccess { bytes ->
                onShowSnackbar("日志已导出 (${formatFileSize(bytes)})")
            }
            .onFailure { err ->
                AppLogger.w("AICL_HOME_LOG", "Failed exporting log from Home", err)
                onShowSnackbar("日志导出失败，请稍后重试")
            }
    }

    val isGameRunning = gameRuntime.phase == GameLaunchPhase.LAUNCHING ||
        gameRuntime.phase == GameLaunchPhase.RUNNING ||
        gameRuntime.phase == GameLaunchPhase.STOPPING
    val failureMessage = resolvePlainHomeFailureMessage(homeState, gameRuntime)
    val primaryAction = remember(homeState, gameRuntime) {
        resolveHomePrimaryAction(homeState, gameRuntime)
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .testTag("home_screen_container")
    ) {
        val compactWindow = maxHeight < 380.dp
        val edgeGap = if (compactWindow) 20.dp else 22.dp

        Column(modifier = Modifier.fillMaxSize()) {
            // Scrollable upper content always yields space to the anchored bottom primary CTA
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = if (compactWindow) 12.dp else 18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                HomeHeaderSection(
                    homeState = homeState,
                    gameRuntime = gameRuntime
                )

                if (isGameRunning) {
                    ActiveGameRunningCard(
                        gameTitle = homeState.activeGameTitle ?: "AliceInCradle",
                        statusMessage = when (gameRuntime.phase) {
                            GameLaunchPhase.LAUNCHING -> "正在启动游戏，请稍候…"
                            GameLaunchPhase.STOPPING -> "正在停止游戏…"
                            else -> "游戏运行中"
                        },
                        hasDisplay = gameRuntime.isDisplayActive,
                        onOpenFullscreen = onOpenFullscreenDisplay,
                        onStopGame = { onAction("stop_game") }
                    )
                }

                if (failureMessage != null) {
                    HomeFailureRecoveryCard(
                        message = failureMessage,
                        onRetry = { onAction("retry_home") },
                        onExportLog = {
                            val target = onListExportableLogFiles().firstOrNull { it.isFile }
                            if (target == null) {
                                onShowSnackbar("暂无可导出的日志文件")
                            } else {
                                pendingLogFile = target
                                try {
                                    exportLogLauncher.launch(target.name)
                                } catch (e: ActivityNotFoundException) {
                                    pendingLogFile = null
                                    AppLogger.w("AICL_HOME_LOG", "No document saver for home log export", e)
                                    onShowSnackbar("未找到系统文件保存组件")
                                } catch (e: SecurityException) {
                                    pendingLogFile = null
                                    AppLogger.w("AICL_HOME_LOG", "Permission denied for home log export", e)
                                    onShowSnackbar("无权限调用系统文件保存组件")
                                }
                            }
                        }
                    )
                }

                HomeReadinessSummaryCard(homeState = homeState)

                Spacer(modifier = Modifier.height(4.dp))
            }

            // Anchored bottom-right CTA with 20dp-24dp breathing room above Scaffold safe area
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = edgeGap, top = 8.dp, bottom = edgeGap),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                HomePrimaryActionButton(
                    spec = primaryAction,
                    onClick = { onAction(primaryAction.actionId) }
                )
            }
        }
    }
}

@Composable
private fun HomeHeaderSection(
    homeState: HomeStatusUiState,
    gameRuntime: GameRuntimeUiState
) {
    val subtitle = when {
        gameRuntime.phase == GameLaunchPhase.LAUNCHING -> "正在准备运行环境并启动游戏"
        gameRuntime.phase == GameLaunchPhase.RUNNING -> "游戏已在后台运行，可随时切回画面"
        gameRuntime.phase == GameLaunchPhase.STOPPING -> "正在安全关闭游戏进程"
        homeState.isRefreshing -> "正在检查本地游戏与运行组件"
        homeState.hasPlayableGame && homeState.isRuntimeReady -> "已准备就绪，点击右下角即可启动"
        !homeState.hasPlayableGame -> "尚未导入游戏本体，请前往「下载」页获取"
        else -> "尚未安装运行组件，请前往「下载」页安装"
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = homeState.activeGameTitle ?: "Alice In Cradle",
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag("home_main_title")
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag("home_status_subtitle")
        )
    }
}

@Composable
private fun HomeReadinessSummaryCard(
    homeState: HomeStatusUiState
) {
    val activeLayout = homeState.roomScan.primaryLayout
    val hasHashError = homeState.roomScan.hashMismatchNotices.isNotEmpty()
    val runtimeReady = homeState.isRuntimeReady
    val runtimeValue = when {
        homeState.isRefreshing -> "检测中…"
        hasHashError -> "组件校验异常"
        runtimeReady -> activeLayout?.displayName?.ifBlank { "已就绪" } ?: "已就绪"
        else -> "未安装"
    }
    val gameValue = when {
        homeState.isRefreshing -> "检测中…"
        homeState.hasPlayableGame -> homeState.activeGameDirName ?: "已就绪"
        else -> "未导入"
    }

    OutlinedCard(
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("home_status_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "当前状态",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            HorizontalDivider()
            StatusKeyValueRow(
                icon = Icons.Outlined.Folder,
                label = "游戏本体",
                value = gameValue,
                valueColor = if (homeState.hasPlayableGame) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
            StatusKeyValueRow(
                icon = Icons.Outlined.Extension,
                label = "运行组件",
                value = runtimeValue,
                valueColor = when {
                    hasHashError -> MaterialTheme.colorScheme.error
                    runtimeReady -> MaterialTheme.colorScheme.onSurface
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }
    }
}

@Composable
private fun HomeFailureRecoveryCard(
    message: String,
    onRetry: () -> Unit,
    onExportLog: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("home_failure_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Outlined.WarningAmber,
                    contentDescription = "状态异常",
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.weight(1f)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    onClick = onExportLog,
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    border = null,
                    modifier = Modifier
                        .heightIn(min = 38.dp)
                        .testTag("home_failure_export_log_button")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.SaveAlt,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "导出日志",
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }
                Surface(
                    onClick = onRetry,
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    border = null,
                    modifier = Modifier
                        .heightIn(min = 38.dp)
                        .testTag("home_failure_retry_button")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "重试",
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ActiveGameRunningCard(
    gameTitle: String,
    statusMessage: String,
    hasDisplay: Boolean,
    onOpenFullscreen: () -> Unit,
    onStopGame: () -> Unit
) {
    ElevatedCard(
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("home_running_game_card")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "$gameTitle · 运行中",
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = statusMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (hasDisplay) {
                SoftCircleIconButton(
                    onClick = onOpenFullscreen,
                    size = 40.dp,
                    modifier = Modifier.testTag("home_open_display_icon")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.DisplaySettings,
                        contentDescription = "打开游戏视窗",
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            SoftCircleIconButton(
                onClick = onStopGame,
                destructive = true,
                size = 40.dp,
                modifier = Modifier.testTag("home_stop_inline_icon")
            ) {
                Icon(
                    imageVector = resolveNativeMaterialIcon("stop"),
                    contentDescription = "停止游戏",
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@Composable
private fun HomePrimaryActionButton(
    spec: HomePrimaryActionSpec,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val containerColor = MaterialTheme.colorScheme.secondaryContainer
    val contentColor = MaterialTheme.colorScheme.onSecondaryContainer

    Surface(
        onClick = onClick,
        enabled = spec.enabled,
        shape = CircleShape,
        color = if (spec.enabled) containerColor else containerColor.copy(alpha = 0.65f),
        contentColor = if (spec.enabled) contentColor else contentColor.copy(alpha = 0.65f),
        shadowElevation = 3.dp,
        border = null,
        modifier = modifier
            .heightIn(min = 52.dp)
            .testTag("home_primary_action")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 22.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (spec.showSpinner) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = contentColor
                )
            } else if (spec.icon != null) {
                Icon(
                    imageVector = spec.icon,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp)
                )
            }
            Text(
                text = spec.label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun StatusKeyValueRow(
    icon: ImageVector,
    label: String,
    value: String,
    valueColor: Color = MaterialTheme.colorScheme.onSurface
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(0.36f)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = valueColor,
            textAlign = TextAlign.End,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(0.64f)
        )
    }
}
