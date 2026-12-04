package com.aliceincradle.launcher.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.DisplaySettings
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aliceincradle.launcher.capability.ComponentLayerRole
import com.aliceincradle.launcher.capability.ComponentLayoutDescriptor
import com.aliceincradle.launcher.capability.LayoutActionItem
import com.aliceincradle.launcher.capability.RoomScanSummary
import com.aliceincradle.launcher.data.AiclSettingsSnapshot
import java.util.Locale

data class HomeStatusUiState(
    val roomScan: RoomScanSummary = RoomScanSummary(),
    val componentDiskReadiness: Map<String, Boolean> = emptyMap(),
    val activeGameTitle: String? = null,
    val activeGameDirName: String? = null,
    val hasPlayableGame: Boolean = false,
    val discoveredGameCount: Int = 0
)

@Composable
internal fun HomeScreen(
    homeState: HomeStatusUiState,
    gameRuntime: GameRuntimeUiState,
    settings: AiclSettingsSnapshot,
    onAction: (String) -> Unit,
    onOpenFullscreenDisplay: () -> Unit,
    modifier: Modifier = Modifier
) {
    val activeComponentLayout = homeState.roomScan.primaryLayout
    val isGameRunning = gameRuntime.phase == GameLaunchPhase.LAUNCHING ||
        gameRuntime.phase == GameLaunchPhase.RUNNING ||
        gameRuntime.phase == GameLaunchPhase.STOPPING

    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("home_screen_container")
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, top = 14.dp, end = 16.dp, bottom = 36.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (isGameRunning) {
                ActiveGameRunningCard(
                    gameTitle = homeState.activeGameTitle ?: "AliceInCradle",
                    statusMessage = gameRuntime.statusMessage ?: "正在运行中",
                    hasDisplay = gameRuntime.isDisplayActive,
                    onOpenFullscreen = onOpenFullscreenDisplay,
                    onStopGame = { onAction("stop_game") }
                )
            }

            if (homeState.roomScan.rejectedNotices.isNotEmpty()) {
                RejectedComponentNoticeCard(notices = homeState.roomScan.rejectedNotices)
            }

            // Split lane: status/configuration cards sit beside the compact right icon rail without overlap
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Bottom
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (activeComponentLayout != null) {
                        DeclaredComponentStatusCard(
                            layout = activeComponentLayout,
                            homeState = homeState,
                            onNavigateDownload = { onAction("navigate_download") },
                            onNavigateSettings = { onAction("navigate_settings") }
                        )
                    } else {
                        AiclSelfStatusAndConfigCard(
                            homeState = homeState,
                            settings = settings,
                            onNavigateDownload = { onAction("navigate_download") },
                            onNavigateSettings = { onAction("navigate_settings") }
                        )
                    }
                }

                HomeRightActionRail(
                    activeLayout = activeComponentLayout,
                    isGameRunning = isGameRunning,
                    smoothAnimations = settings.smoothAnimationsEnabled,
                    onAction = onAction,
                    modifier = Modifier.padding(bottom = 2.dp)
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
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
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "$gameTitle · 运行中",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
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
                FilledTonalIconButton(
                    onClick = onOpenFullscreen,
                    modifier = Modifier.testTag("home_open_display_icon")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.DisplaySettings,
                        contentDescription = "打开游戏视窗"
                    )
                }
            }
            FilledTonalIconButton(
                onClick = onStopGame,
                modifier = Modifier.testTag("home_stop_inline_icon")
            ) {
                Icon(
                    imageVector = resolveNativeMaterialIcon("stop"),
                    contentDescription = "停止游戏"
                )
            }
        }
    }
}

@Composable
private fun RejectedComponentNoticeCard(notices: List<String>) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("home_rejected_layout_card")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Top
        ) {
            Icon(
                imageVector = Icons.Outlined.WarningAmber,
                contentDescription = "组件异常",
                tint = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.size(20.dp)
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "存在被阻止加载的组件",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
                notices.forEach { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }
        }
    }
}

/**
 * Shown strictly when no external runtime component room is mounted:
 * renders ONLY AICL's own basic status/settings summary and routes component acquisition
 * to the Download tab (zero version/about bloat, zero telemetry gauges, zero hardcoded AICP logic).
 */
@Composable
private fun AiclSelfStatusAndConfigCard(
    homeState: HomeStatusUiState,
    settings: AiclSettingsSnapshot,
    onNavigateDownload: () -> Unit,
    onNavigateSettings: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedCard(
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("home_aicl_self_card")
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
                        text = "AICL 基础信息与设置",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    FilledTonalIconButton(
                        onClick = onNavigateSettings,
                        modifier = Modifier
                            .size(36.dp)
                            .testTag("home_self_to_settings_icon")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Settings,
                            contentDescription = "前往设置",
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                HorizontalDivider()
                StatusKeyValueRow(
                    icon = Icons.Outlined.Tune,
                    label = "主题与动画",
                    value = "${settings.themeMode.label} / 平滑动画:${if (settings.smoothAnimationsEnabled) "开" else "关"}"
                )
                StatusKeyValueRow(
                    icon = Icons.Outlined.VerifiedUser,
                    label = "手势与校验",
                    value = "预测返回:${if (settings.predictiveBackEnabled) "开" else "关"} / 启动校验:${if (settings.verifyHashesOnLaunch) "开" else "关"}"
                )
                StatusKeyValueRow(
                    icon = Icons.Outlined.Folder,
                    label = "本地游戏目录",
                    value = homeState.activeGameDirName ?: "尚未检测到游戏本体"
                )
            }
        }

        ElevatedCard(
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("home_aicp_install_guidance")
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "尚未挂载运行组件",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "当前仅保留 AICL 基础状态与设置；请前往「下载」页安装具备自描述 layout.json 的运行组件包。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                FilledTonalIconButton(
                    onClick = onNavigateDownload,
                    modifier = Modifier.testTag("home_guidance_download_icon")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Download,
                        contentDescription = "前往下载页安装组件"
                    )
                }
            }
        }
    }
}

/**
 * Dynamically renders whichever external component room was loaded via its self-describing
 * `layout.json` contract (zero hardcoded component-specific UI in AICL).
 */
@Composable
private fun DeclaredComponentStatusCard(
    layout: ComponentLayoutDescriptor,
    homeState: HomeStatusUiState,
    onNavigateDownload: () -> Unit,
    onNavigateSettings: () -> Unit
) {
    ElevatedCard(
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("home_aicp_declared_card")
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
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = layout.home.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (layout.home.subtitle.isNotBlank()) {
                        Text(
                            text = layout.home.subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                FilledTonalIconButton(
                    onClick = onNavigateSettings,
                    modifier = Modifier
                        .size(36.dp)
                        .testTag("home_declared_to_settings_icon")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Settings,
                        contentDescription = "前往设置",
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            HorizontalDivider()
            StatusKeyValueRow(
                icon = Icons.Outlined.Extension,
                label = "分层架构",
                value = "${ComponentLayerRole.fromRaw(layout.componentRole).label} · 界面/触控由 AICL 承担"
            )
            layout.home.statusFields.forEach { field ->
                val ready = homeState.componentDiskReadiness[field.key]
                val displayValue = when (ready) {
                    true -> "${field.value} · 已就绪"
                    false -> "${field.value} · 未落盘"
                    null -> field.value
                }
                StatusKeyValueRow(
                    icon = resolveNativeMaterialIcon(field.icon),
                    label = field.label,
                    value = displayValue,
                    valueColor = if (ready == false) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    }
                )
            }
            StatusKeyValueRow(
                icon = Icons.Outlined.Folder,
                label = "目标游戏",
                value = homeState.activeGameDirName ?: "待前往下载页安装游戏"
            )
            val missingDiskComponents = homeState.componentDiskReadiness.values.any { !it }
            if (!homeState.hasPlayableGame || missingDiskComponents) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = layout.home.guidance.incompleteMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    FilledTonalIconButton(
                        onClick = onNavigateDownload,
                        modifier = Modifier.testTag("home_declared_guidance_download_icon")
                    ) {
                        Icon(
                            imageVector = resolveNativeMaterialIcon(layout.home.guidance.icon),
                            contentDescription = "前往下载页"
                        )
                    }
                }
            }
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
            modifier = Modifier.size(16.dp)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(0.42f)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            color = valueColor,
            textAlign = TextAlign.End,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(0.58f)
        )
    }
}

@Composable
private fun HomeRightActionRail(
    activeLayout: ComponentLayoutDescriptor?,
    isGameRunning: Boolean,
    smoothAnimations: Boolean,
    onAction: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val actions: List<LayoutActionItem> = remember(activeLayout, isGameRunning) {
        val raw = activeLayout?.home?.actions ?: listOf(
            LayoutActionItem(
                id = "navigate_download",
                icon = "download",
                contentDescription = "前往下载页",
                visibleWhen = "always",
                primary = true
            ),
            LayoutActionItem(
                id = "navigate_settings",
                icon = "settings",
                contentDescription = "前往设置",
                visibleWhen = "always"
            ),
            LayoutActionItem(
                id = "refresh_status",
                icon = "refresh",
                contentDescription = "刷新状态",
                visibleWhen = "always"
            )
        )
        raw.filter { item ->
            when (item.visibleWhen.lowercase(Locale.ROOT)) {
                "idle" -> !isGameRunning
                "running" -> isGameRunning
                else -> true
            }
        }
    }

    AnimatedVisibility(
        visible = actions.isNotEmpty(),
        enter = if (smoothAnimations) fadeIn(tween(220)) + scaleIn(tween(220)) else EnterTransition.None,
        exit = if (smoothAnimations) fadeOut(tween(150)) + scaleOut(tween(150)) else ExitTransition.None,
        modifier = modifier.testTag("home_action_rail")
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            actions.forEach { action ->
                val icon = resolveNativeMaterialIcon(action.icon)
                if (action.primary) {
                    FloatingActionButton(
                        onClick = { onAction(action.id) },
                        shape = CircleShape,
                        elevation = FloatingActionButtonDefaults.elevation(defaultElevation = 4.dp),
                        modifier = Modifier
                            .size(50.dp)
                            .testTag("home_action_${action.id}")
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = action.contentDescription
                        )
                    }
                } else {
                    Surface(
                        onClick = { onAction(action.id) },
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .size(44.dp)
                            .testTag("home_action_${action.id}")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = icon,
                                contentDescription = action.contentDescription,
                                modifier = Modifier.size(21.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
