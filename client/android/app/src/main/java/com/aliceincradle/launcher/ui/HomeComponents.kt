package com.aliceincradle.launcher.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.DeviceThermostat
import androidx.compose.material.icons.outlined.DisplaySettings
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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

data class SystemTelemetrySnapshot(
    val memoryPercent: Float = 0f,
    val memoryDetail: String = "--",
    val cpuPercent: Float = 0f,
    val cpuDetail: String = "--",
    val gpuPercent: Float = 0f,
    val gpuDetail: String = "--",
    val temperatureCelsius: Float? = null,
    val temperatureDetail: String = "--"
)

enum class TelemetryMetricDialogKind {
    MEMORY, CPU, GPU, THERMAL
}

data class HomeStatusUiState(
    val roomScan: RoomScanSummary = RoomScanSummary(),
    val telemetry: SystemTelemetrySnapshot = SystemTelemetrySnapshot(),
    val activeGameTitle: String? = null,
    val activeGameDirName: String? = null,
    val hasPlayableGame: Boolean = false
)

@Composable
internal fun HomeScreen(
    homeState: HomeStatusUiState,
    gameRuntime: GameRuntimeUiState,
    settings: AiclSettingsSnapshot,
    editionName: String,
    onAction: (String) -> Unit,
    onOpenFullscreenDisplay: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val versionMeta = remember(context) { resolveAppVersionMetadata(context) }
    var activeTelemetryDialog by remember { mutableStateOf<TelemetryMetricDialogKind?>(null) }

    val aicpLayout = homeState.roomScan.aicpLayout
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
                .padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 36.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            HomeHeaderStrip(
                versionLabel = if (versionMeta.versionName == "--") "--" else "v${versionMeta.versionName.removePrefix("v")}",
                editionName = editionName,
                aicpLoaded = aicpLayout != null
            )

            HomeTelemetryCard(
                telemetry = homeState.telemetry,
                smoothAnimations = settings.smoothAnimationsEnabled,
                onGaugeClick = { activeTelemetryDialog = it }
            )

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

            // Local split lane: upper header & telemetry stay full-width; lower status cards sit beside the right action rail without overlap
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Bottom
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (aicpLayout != null) {
                        DeclaredAicpStatusCard(
                            layout = aicpLayout,
                            homeState = homeState,
                            onNavigateDownload = { onAction("navigate_download") },
                            onNavigateSettings = { onAction("navigate_settings") }
                        )
                    } else {
                        AiclSelfStatusAndConfigCard(
                            versionLabel = versionMeta.versionName,
                            editionName = editionName,
                            homeState = homeState,
                            settings = settings,
                            onNavigateDownload = { onAction("navigate_download") },
                            onNavigateSettings = { onAction("navigate_settings") }
                        )
                    }
                }

                HomeRightActionRail(
                    aicpLayout = aicpLayout,
                    isGameRunning = isGameRunning,
                    smoothAnimations = settings.smoothAnimationsEnabled,
                    onAction = onAction,
                    modifier = Modifier.padding(bottom = 2.dp)
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }

    activeTelemetryDialog?.let { kind ->
        val (title, body) = when (kind) {
            TelemetryMetricDialogKind.MEMORY -> "内存状态" to homeState.telemetry.memoryDetail
            TelemetryMetricDialogKind.CPU -> "处理器状态" to homeState.telemetry.cpuDetail
            TelemetryMetricDialogKind.GPU -> "图形适配器状态" to homeState.telemetry.gpuDetail
            TelemetryMetricDialogKind.THERMAL -> "设备温控状态" to homeState.telemetry.temperatureDetail
        }
        AlertDialog(
            onDismissRequest = { activeTelemetryDialog = null },
            title = { Text(title) },
            text = { Text(body, style = MaterialTheme.typography.bodyMedium) },
            confirmButton = {
                TextButton(onClick = { activeTelemetryDialog = null }) {
                    Text("关闭")
                }
            }
        )
    }
}

@Composable
private fun HomeHeaderStrip(
    versionLabel: String,
    editionName: String,
    aicpLoaded: Boolean
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "AliceInCradle Launcher",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "$versionLabel · ${editionName.ifBlank { "标准构建" }}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Surface(
            shape = CircleShape,
            color = if (aicpLoaded) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            }
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Extension,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                    tint = if (aicpLoaded) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
                Text(
                    text = if (aicpLoaded) "AICP 已就绪" else "仅 AICL",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun HomeTelemetryCard(
    telemetry: SystemTelemetrySnapshot,
    smoothAnimations: Boolean,
    onGaugeClick: (TelemetryMetricDialogKind) -> Unit
) {
    ElevatedCard(
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("home_telemetry_card")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TelemetryRingGauge(
                    label = "运存",
                    percent = telemetry.memoryPercent,
                    accent = MaterialTheme.colorScheme.primary,
                    smoothAnimations = smoothAnimations,
                    onClick = { onGaugeClick(TelemetryMetricDialogKind.MEMORY) },
                    modifier = Modifier.weight(1f)
                )
                TelemetryRingGauge(
                    label = "CPU",
                    percent = telemetry.cpuPercent,
                    accent = MaterialTheme.colorScheme.tertiary,
                    smoothAnimations = smoothAnimations,
                    onClick = { onGaugeClick(TelemetryMetricDialogKind.CPU) },
                    modifier = Modifier.weight(1f)
                )
                TelemetryRingGauge(
                    label = "GPU",
                    percent = telemetry.gpuPercent,
                    accent = MaterialTheme.colorScheme.secondary,
                    smoothAnimations = smoothAnimations,
                    onClick = { onGaugeClick(TelemetryMetricDialogKind.GPU) },
                    modifier = Modifier.weight(1f)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            ThermalCompactChip(
                tempC = telemetry.temperatureCelsius,
                onClick = { onGaugeClick(TelemetryMetricDialogKind.THERMAL) }
            )
        }
    }
}

@Composable
private fun TelemetryRingGauge(
    label: String,
    percent: Float,
    accent: Color,
    smoothAnimations: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val target = percent.coerceIn(0f, 1f)
    val animatedSweep by animateFloatAsState(
        targetValue = target,
        animationSpec = if (smoothAnimations) tween(durationMillis = 450) else tween(durationMillis = 0),
        label = "telemetry_$label"
    )
    val displaySweep = if (smoothAnimations) animatedSweep else target
    val pctInt = (target * 100f).toInt()
    val trackColor = MaterialTheme.colorScheme.surfaceVariant

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 4.dp)
            .semantics { contentDescription = "$label $pctInt%" },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(
            modifier = Modifier.size(54.dp),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val stroke = 5.5.dp.toPx()
                val arcSize = Size(size.width - stroke, size.height - stroke)
                val offset = Offset(stroke / 2f, stroke / 2f)
                drawArc(
                    color = trackColor,
                    startAngle = -90f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = offset,
                    size = arcSize,
                    style = Stroke(width = stroke, cap = StrokeCap.Round)
                )
                drawArc(
                    color = accent,
                    startAngle = -90f,
                    sweepAngle = 360f * displaySweep,
                    useCenter = false,
                    topLeft = offset,
                    size = arcSize,
                    style = Stroke(width = stroke, cap = StrokeCap.Round)
                )
            }
            Text(
                text = "$pctInt%",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ThermalCompactChip(
    tempC: Float?,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier
            .widthIn(min = 66.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .testTag("home_thermal_chip")
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.DeviceThermostat,
                contentDescription = "设备温度",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = tempC?.let { String.format(Locale.US, "%.0f°C", it) } ?: "--°C",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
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
 * Shown strictly when AICP is NOT installed: renders ONLY AICL's own status & configuration
 * summary and routes installation to the Download tab (zero embedded downloads on Home).
 */
@Composable
private fun AiclSelfStatusAndConfigCard(
    versionLabel: String,
    editionName: String,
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
                        text = "AICL 状态与自身配置",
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
                    icon = Icons.Outlined.Info,
                    label = "启动器版本",
                    value = if (versionLabel == "--") "--" else "v${versionLabel.removePrefix("v")} (${editionName.ifBlank { "标准" }})"
                )
                StatusKeyValueRow(
                    icon = Icons.Outlined.Tune,
                    label = "主题与动画",
                    value = "${settings.themeMode.label} / 平滑动画:${if (settings.smoothAnimationsEnabled) "开" else "关"}"
                )
                StatusKeyValueRow(
                    icon = Icons.Outlined.VerifiedUser,
                    label = "预测手势与校验",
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
                        text = "未安装 AICP 组件",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "主页仅展示 AICL 自身状态；请前往「下载」页获取并安装具名版本 AICP 组件（含自描述 layout.json）。",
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
                        contentDescription = "前往下载页安装 AICP"
                    )
                }
            }
        }
    }
}

/**
 * Dynamically renders the loaded AICP room's self-describing `home` contract
 * (pinned component versions, hash policy readiness, game status, and guidance).
 */
@Composable
private fun DeclaredAicpStatusCard(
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
                StatusKeyValueRow(
                    icon = resolveNativeMaterialIcon(field.icon),
                    label = field.label,
                    value = field.value
                )
            }
            StatusKeyValueRow(
                icon = Icons.Outlined.Folder,
                label = "目标游戏",
                value = homeState.activeGameDirName ?: "待前往下载页安装游戏"
            )
            if (!homeState.hasPlayableGame) {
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
    value: String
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
            textAlign = TextAlign.End,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(0.58f)
        )
    }
}

@Composable
private fun HomeRightActionRail(
    aicpLayout: ComponentLayoutDescriptor?,
    isGameRunning: Boolean,
    smoothAnimations: Boolean,
    onAction: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val actions: List<LayoutActionItem> = remember(aicpLayout, isGameRunning) {
        val raw = aicpLayout?.home?.actions ?: listOf(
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
