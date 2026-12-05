package com.aliceincradle.launcher.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.outlined.Animation
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Gesture
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.Update
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aliceincradle.launcher.R
import com.aliceincradle.launcher.brand.CreditSection
import com.aliceincradle.launcher.brand.CreditsRepository
import com.aliceincradle.launcher.capability.AppCapabilities
import com.aliceincradle.launcher.capability.ComponentLayoutDescriptor
import com.aliceincradle.launcher.capability.LayoutSettingItem
import com.aliceincradle.launcher.capability.RoomScanSummary
import com.aliceincradle.launcher.data.AboutPageState
import com.aliceincradle.launcher.data.AiclSettingsSnapshot
import com.aliceincradle.launcher.data.AiclThemeMode
import com.aliceincradle.launcher.data.AppVersionComparator
import com.aliceincradle.launcher.data.RepositoryInfoConfig
import com.aliceincradle.launcher.data.UpdateChannelConfig
import com.aliceincradle.launcher.data.UpdateCheckPhase
import com.aliceincradle.launcher.data.UpdateCheckState
import com.aliceincradle.launcher.data.formatFileSize
import com.aliceincradle.launcher.logging.AppLogger
import com.aliceincradle.launcher.logging.LogExportHelper
import java.io.File

internal data class MoreMenuItem(
    val id: String,
    val label: String,
    val icon: ImageVector,
    val destination: MoreDestination
)

internal data class AppVersionMetadata(
    val appName: String,
    val versionName: String,
    val versionCode: Long
)

private const val MIT_LICENSE_TEXT = """MIT License

Copyright (c) 2026 AICLauncher Contributors

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE."""

internal fun defaultMoreMenuItems(): List<MoreMenuItem> = listOf(
    MoreMenuItem(
        id = "settings",
        label = "设置",
        icon = Icons.Outlined.Settings,
        destination = MoreDestination.SETTINGS
    ),
    MoreMenuItem(
        id = "about",
        label = "关于",
        icon = Icons.Outlined.Info,
        destination = MoreDestination.ABOUT
    )
)

internal fun resolveAppVersionMetadata(context: Context): AppVersionMetadata {
    val appName = runCatching { context.getString(R.string.app_name) }.getOrDefault("AICL")
    val pkgInfo = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0)
    }.getOrNull()
    val rawVersion = pkgInfo?.versionName?.trim()?.takeIf { it.isNotEmpty() } ?: "--"
    val code = if (pkgInfo == null) {
        0L
    } else if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
        pkgInfo.longVersionCode
    } else {
        @Suppress("DEPRECATION")
        pkgInfo.versionCode.toLong()
    }
    return AppVersionMetadata(
        appName = appName,
        versionName = rawVersion,
        versionCode = code
    )
}

internal fun openExternalUrl(
    context: Context,
    url: String,
    onFeedback: ((String) -> Unit)? = null
) {
    val clean = url.trim()
    if (!clean.startsWith("http://") && !clean.startsWith("https://")) return
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(clean)))
    }.onFailure { err ->
        AppLogger.w("AICL_ABOUT", "Failed opening external URL", err, "url" to clean)
        onFeedback?.invoke("未找到可用浏览器")
    }
}

@Composable
internal fun MoreScreen(
    destination: MoreDestination,
    aboutState: AboutPageState = AboutPageState(),
    settings: AiclSettingsSnapshot = AiclSettingsSnapshot(),
    roomScan: RoomScanSummary = RoomScanSummary(),
    onNavigate: (MoreDestination) -> Unit,
    onBack: () -> Unit,
    onSelectThemeMode: (AiclThemeMode) -> Unit = {},
    onToggleSmoothAnimations: (Boolean) -> Unit = {},
    onTogglePredictiveBack: (Boolean) -> Unit = {},
    onToggleVerifyHashes: (Boolean) -> Unit = {},
    onUpsertCustomEnvVar: (String, String) -> Result<Pair<String, String>> = { k, v -> Result.success(k to v) },
    onRemoveCustomEnvVar: (String) -> Unit = {},
    onListExportableLogFiles: () -> List<File> = { emptyList() },
    onDeleteLogFile: (File) -> Result<Boolean> = { Result.success(true) },
    onSetDeclaredToggle: (String, Boolean) -> Unit = { _, _ -> },
    onSetDeclaredValue: (String, String) -> Unit = { _, _ -> },
    onComponentAction: (String) -> Unit = {},
    onSelectUpdateChannel: (String) -> Unit = {},
    onCheckUpdate: (String, Long) -> Unit = { _, _ -> },
    onShowSnackbar: (String) -> Unit = {},
    modifier: Modifier = Modifier,
    menuItems: List<MoreMenuItem> = defaultMoreMenuItems()
) {
    AnimatedContent(
        targetState = destination,
        transitionSpec = {
            if (!settings.smoothAnimationsEnabled) {
                EnterTransition.None togetherWith ExitTransition.None
            } else if (targetState == MoreDestination.MENU) {
                (fadeIn(tween(220)) + slideInHorizontally(tween(240)) { -it / 6 }) togetherWith
                    (fadeOut(tween(180)) + slideOutHorizontally(tween(220)) { it / 6 })
            } else {
                (fadeIn(tween(220)) + slideInHorizontally(tween(240)) { it / 6 }) togetherWith
                    (fadeOut(tween(180)) + slideOutHorizontally(tween(220)) { -it / 6 })
            }
        },
        modifier = modifier,
        label = "more_subpage_transition"
    ) { dest ->
        when (dest) {
            MoreDestination.MENU -> MoreRootMenuScreen(
                menuItems = menuItems,
                onItemClick = onNavigate,
                modifier = Modifier.fillMaxSize()
            )
            MoreDestination.SETTINGS -> MoreSettingsSubScreen(
                settings = settings,
                roomScan = roomScan,
                onSelectThemeMode = onSelectThemeMode,
                onToggleSmoothAnimations = onToggleSmoothAnimations,
                onTogglePredictiveBack = onTogglePredictiveBack,
                onToggleVerifyHashes = onToggleVerifyHashes,
                onUpsertCustomEnvVar = onUpsertCustomEnvVar,
                onRemoveCustomEnvVar = onRemoveCustomEnvVar,
                onListExportableLogFiles = onListExportableLogFiles,
                onDeleteLogFile = onDeleteLogFile,
                onSetDeclaredToggle = onSetDeclaredToggle,
                onSetDeclaredValue = onSetDeclaredValue,
                onComponentAction = onComponentAction,
                onShowSnackbar = onShowSnackbar,
                onBack = onBack,
                modifier = Modifier.fillMaxSize()
            )
            MoreDestination.ABOUT -> MoreAboutSubScreen(
                aboutState = aboutState,
                onSelectUpdateChannel = onSelectUpdateChannel,
                onCheckUpdate = onCheckUpdate,
                onShowSnackbar = onShowSnackbar,
                onBack = onBack,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

@Composable
internal fun MoreRootMenuScreen(
    menuItems: List<MoreMenuItem>,
    onItemClick: (MoreDestination) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val versionMeta = remember(context) { resolveAppVersionMetadata(context) }
    val versionLabel = remember(versionMeta.versionName) {
        if (versionMeta.versionName.startsWith("v", ignoreCase = true) ||
            versionMeta.versionName == "--"
        ) {
            versionMeta.versionName
        } else {
            "v${versionMeta.versionName}"
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .testTag("more_menu_screen")
    ) {
        val availableHeight = maxHeight
        val compactMode = availableHeight < 460.dp
        if (compactMode) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Spacer(modifier = Modifier.height((availableHeight * 0.10f).coerceAtLeast(8.dp)))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("more_logo_showcase"),
                    contentAlignment = Alignment.Center
                ) {
                    BrandBannerImage(
                        modifier = Modifier.testTag("more_brand_banner"),
                        contentDescription = versionMeta.appName
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = versionLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("more_minimal_version")
                )
                Spacer(modifier = Modifier.height(14.dp))
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    menuItems.forEach { item ->
                        MoreActionPillButton(
                            item = item,
                            onClick = { onItemClick(item.destination) }
                        )
                    }
                }
            }
        } else {
            // Exact 1 / 2 / 3 equal-thirds vertical layout matching IMG_20261205_132031.jpg:
            // - Segment 1 (top 1/3): open whitespace
            // - Segment 2 (middle 1/3): dual-theme transparent Banner Logo anchored onto the 2/3 boundary line
            // - Segment 3 (bottom 1/3): version caption immediately below the 2/3 line + compact Settings/About entries
            Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Segment 1: top 1/3 whitespace
                Spacer(modifier = Modifier.weight(1f))

                // Segment 2: middle 1/3 with Logo resting directly on the 2/3 height line
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .testTag("more_logo_showcase"),
                    contentAlignment = Alignment.BottomCenter
                ) {
                    BrandBannerImage(
                        modifier = Modifier
                            .padding(bottom = 4.dp)
                            .testTag("more_brand_banner"),
                        contentDescription = versionMeta.appName
                    )
                }

                // Segment 3: bottom 1/3 starting immediately below the 2/3 height line
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(start = 24.dp, end = 24.dp, top = 10.dp, bottom = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Top
                ) {
                    Text(
                        text = versionLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("more_minimal_version")
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        menuItems.forEach { item ->
                            MoreActionPillButton(
                                item = item,
                                onClick = { onItemClick(item.destination) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MoreActionPillButton(
    item: MoreMenuItem,
    onClick: () -> Unit
) {
    val isLightTheme = MaterialTheme.colorScheme.surface.luminance() >= 0.5f
    val pillBackground = if (isLightTheme) Color(0xFFF1F2F6) else Color(0xFF1E1F24)
    val pillContent = MaterialTheme.colorScheme.onSurface

    Surface(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .testTag("more_menu_${item.id}"),
        shape = CircleShape,
        color = pillBackground,
        contentColor = pillContent,
        border = null
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = item.icon,
                contentDescription = item.label,
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = item.label,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MoreSubPageScaffold(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (PaddingValues) -> Unit
) {
    Column(modifier = modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                Text(
                    text = title,
                    style = MaterialTheme.typography.headlineSmall
                )
            },
            windowInsets = WindowInsets(0, 0, 0, 0),
            navigationIcon = {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.testTag("more_subpage_back")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "返回"
                    )
                }
            }
        )
        HorizontalDivider()
        content(PaddingValues(0.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MoreSettingsSubScreen(
    settings: AiclSettingsSnapshot = AiclSettingsSnapshot(),
    roomScan: RoomScanSummary = RoomScanSummary(),
    onSelectThemeMode: (AiclThemeMode) -> Unit = {},
    onToggleSmoothAnimations: (Boolean) -> Unit = {},
    onTogglePredictiveBack: (Boolean) -> Unit = {},
    onToggleVerifyHashes: (Boolean) -> Unit = {},
    onUpsertCustomEnvVar: (String, String) -> Result<Pair<String, String>> = { k, v -> Result.success(k to v) },
    onRemoveCustomEnvVar: (String) -> Unit = {},
    onListExportableLogFiles: () -> List<File> = { emptyList() },
    onDeleteLogFile: (File) -> Result<Boolean> = { Result.success(true) },
    onSetDeclaredToggle: (String, Boolean) -> Unit = { _, _ -> },
    onSetDeclaredValue: (String, String) -> Unit = { _, _ -> },
    onComponentAction: (String) -> Unit = {},
    onShowSnackbar: (String) -> Unit = {},
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    MoreSubPageScaffold(
        title = "设置",
        onBack = onBack,
        modifier = modifier
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .testTag("settings_subpage_container"),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. AICL Preferences (Theme, Smooth Animations, Predictive Back, Hash Verification)
            ElevatedCard(
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_aicl_card")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Palette,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "AICL 界面与交互配置",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        AiclThemeMode.entries.forEach { mode ->
                            val selected = settings.themeMode == mode
                            FilterChip(
                                selected = selected,
                                onClick = { onSelectThemeMode(mode) },
                                label = { Text(mode.label, maxLines = 1) },
                                modifier = Modifier.testTag("settings_theme_${mode.key}")
                            )
                        }
                    }
                    HorizontalDivider()
                    SettingSwitchRow(
                        icon = Icons.Outlined.Animation,
                        title = "平滑过渡动画",
                        subtitle = "控制页面切换、主页状态仪表与操作栏动画过渡",
                        checked = settings.smoothAnimationsEnabled,
                        tag = "settings_switch_smooth_animations",
                        onCheckedChange = onToggleSmoothAnimations
                    )
                    SettingSwitchRow(
                        icon = Icons.Outlined.Gesture,
                        title = "预测性返回手势",
                        subtitle = "滑动返回时启用交互式缩放预览手势反馈",
                        checked = settings.predictiveBackEnabled,
                        tag = "settings_switch_predictive_back",
                        onCheckedChange = onTogglePredictiveBack
                    )
                    SettingSwitchRow(
                        icon = Icons.Outlined.VerifiedUser,
                        title = "启动前主动校验组件哈希",
                        subtitle = "每次启动核验已分配组件房间摘要，不匹配时阻止启动",
                        checked = settings.verifyHashesOnLaunch,
                        tag = "settings_switch_verify_hashes",
                        onCheckedChange = onToggleVerifyHashes
                    )
                }
            }

            // 1.5 Runtime Wine Log Export/Delete & Custom Environment Variables
            LoggingAndCustomEnvSettingsCard(
                settings = settings,
                onUpsertCustomEnvVar = onUpsertCustomEnvVar,
                onRemoveCustomEnvVar = onRemoveCustomEnvVar,
                onListExportableLogFiles = onListExportableLogFiles,
                onDeleteLogFile = onDeleteLogFile,
                onShowSnackbar = onShowSnackbar
            )

            // 2. Dynamic Component Rooms & Self-Describing Settings
            if (roomScan.loadedLayouts.isEmpty()) {
                OutlinedCard(
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_no_component_layout_card")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Extension,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = if (roomScan.coreRuntimeReady) "核心运行组件已就绪" else "暂无扩展组件配置项",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = if (roomScan.coreRuntimeReady) {
                                    "当前运行组件无需声明文件即可直接使用；若组件包含扩展配置声明，相关选项将自动显示在此处。"
                                } else {
                                    "可通过底栏「下载」安装运行组件；若组件附带扩展配置声明，相关开关将自动显示在此处。"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                roomScan.loadedLayouts.forEach { layout ->
                    DeclaredComponentSettingsSection(
                        layout = layout,
                        settings = settings,
                        onSetDeclaredToggle = onSetDeclaredToggle,
                        onSetDeclaredValue = onSetDeclaredValue,
                        onComponentAction = onComponentAction
                    )
                }
            }
            Spacer(modifier = Modifier.height(72.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LoggingAndCustomEnvSettingsCard(
    settings: AiclSettingsSnapshot,
    onUpsertCustomEnvVar: (String, String) -> Result<Pair<String, String>>,
    onRemoveCustomEnvVar: (String) -> Unit,
    onListExportableLogFiles: () -> List<File>,
    onDeleteLogFile: (File) -> Result<Boolean>,
    onShowSnackbar: (String) -> Unit
) {
    val context = LocalContext.current
    var envKeyDraft by remember { mutableStateOf("") }
    var envValueDraft by remember { mutableStateOf("") }
    var envValidationError by remember { mutableStateOf<String?>(null) }

    var logRefreshTick by remember { mutableStateOf(0) }
    val availableLogs = remember(logRefreshTick) { onListExportableLogFiles() }
    var selectedLogIndex by remember(availableLogs) { mutableStateOf(0) }
    val safeSelectedIndex = selectedLogIndex.coerceIn(0, (availableLogs.size - 1).coerceAtLeast(0))
    val selectedLogFile = availableLogs.getOrNull(safeSelectedIndex)
    var pendingSaveLogFile by remember { mutableStateOf<File?>(null) }

    val createDocLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain")
    ) { targetUri ->
        val src = pendingSaveLogFile
        pendingSaveLogFile = null
        if (targetUri == null) {
            return@rememberLauncherForActivityResult
        }
        if (src == null) {
            onShowSnackbar("未找到待导出的日志文件")
            return@rememberLauncherForActivityResult
        }
        LogExportHelper.writeLogFileToUri(context, src, targetUri)
            .onSuccess { bytes ->
                onShowSnackbar("日志已导出 (${formatFileSize(bytes)})")
            }
            .onFailure { err ->
                onShowSnackbar(err.message ?: "日志导出失败")
            }
    }

    ElevatedCard(
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("settings_logging_env_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.BugReport,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "运行时日志管理",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
            }

            if (availableLogs.size > 1) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    availableLogs.forEachIndexed { idx, file ->
                        FilterChip(
                            selected = idx == safeSelectedIndex,
                            onClick = { selectedLogIndex = idx },
                            label = { Text(file.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            modifier = Modifier.testTag("settings_log_file_chip_$idx")
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (selectedLogFile != null) {
                        Text(
                            text = selectedLogFile.name,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("settings_log_selected_name")
                        )
                        Text(
                            text = "大小 · ${formatFileSize(selectedLogFile.length())}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("settings_log_selected_size")
                        )
                    } else {
                        Text(
                            text = "暂无日志文件",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("settings_log_empty_state")
                        )
                        Text(
                            text = "启动容器后将自动生成并轮转 wine.log",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                SoftCircleIconButton(
                    onClick = {
                        val target = selectedLogFile?.takeIf { it.isFile }
                        if (target == null) {
                            onShowSnackbar("暂无可导出的日志文件")
                            return@SoftCircleIconButton
                        }
                        pendingSaveLogFile = target
                        try {
                            createDocLauncher.launch(target.name)
                        } catch (e: ActivityNotFoundException) {
                            pendingSaveLogFile = null
                            AppLogger.w("AICL_LOG_EXPORT", "No document provider for ACTION_CREATE_DOCUMENT", e)
                            onShowSnackbar("未找到系统文件保存组件")
                        } catch (e: SecurityException) {
                            pendingSaveLogFile = null
                            AppLogger.w("AICL_LOG_EXPORT", "Permission error launching document saver", e)
                            onShowSnackbar("无权限调用系统文件保存组件")
                        }
                    },
                    enabled = selectedLogFile != null,
                    modifier = Modifier.testTag("settings_log_export_save")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.SaveAlt,
                        contentDescription = "另存为日志文件",
                        modifier = Modifier.size(20.dp)
                    )
                }
                SoftCircleIconButton(
                    onClick = {
                        val target = selectedLogFile?.takeIf { it.isFile }
                        if (target == null) {
                            onShowSnackbar("暂无可分享的日志文件")
                            return@SoftCircleIconButton
                        }
                        LogExportHelper.buildShareLogIntent(context, target)
                            .onSuccess { chooserIntent ->
                                try {
                                    context.startActivity(chooserIntent)
                                } catch (e: ActivityNotFoundException) {
                                    AppLogger.w("AICL_LOG_EXPORT", "No share target for ACTION_SEND", e)
                                    onShowSnackbar("未找到可接收日志的应用")
                                } catch (e: SecurityException) {
                                    AppLogger.w("AICL_LOG_EXPORT", "SecurityException starting ACTION_SEND", e)
                                    onShowSnackbar("无权限分享日志文件")
                                }
                            }
                            .onFailure { err ->
                                onShowSnackbar(err.message ?: "无法准备日志分享")
                            }
                    },
                    enabled = selectedLogFile != null,
                    modifier = Modifier.testTag("settings_log_export_share")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Share,
                        contentDescription = "分享日志文件",
                        modifier = Modifier.size(20.dp)
                    )
                }
                SoftCircleIconButton(
                    onClick = {
                        val target = selectedLogFile?.takeIf { it.isFile }
                        if (target == null) {
                            onShowSnackbar("暂无可删除的日志文件")
                            return@SoftCircleIconButton
                        }
                        onDeleteLogFile(target).onSuccess {
                            selectedLogIndex = 0
                            logRefreshTick++
                        }
                    },
                    enabled = selectedLogFile != null,
                    destructive = true,
                    modifier = Modifier.testTag("settings_log_delete")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Delete,
                        contentDescription = "删除日志文件",
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            HorizontalDivider()

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Code,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "自定义环境变量",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Text(
                text = "日志行为与运行参数完全由下方自定义环境变量控制（例如设置 WINEDEBUG、DXVK_HUD、BOX64_* 等，禁止危险或遗留变量）。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CompactOutlinedInput(
                    value = envKeyDraft,
                    onValueChange = {
                        envKeyDraft = it
                        envValidationError = null
                    },
                    placeholder = "变量名 (如 DXVK_HUD)",
                    inputTag = "settings_env_key_input",
                    modifier = Modifier.weight(0.46f)
                )
                CompactOutlinedInput(
                    value = envValueDraft,
                    onValueChange = {
                        envValueDraft = it
                        envValidationError = null
                    },
                    placeholder = "变量值 (如 fps)",
                    inputTag = "settings_env_value_input",
                    modifier = Modifier.weight(0.54f)
                )
                SoftCircleIconButton(
                    onClick = {
                        onUpsertCustomEnvVar(envKeyDraft, envValueDraft)
                            .onSuccess {
                                envKeyDraft = ""
                                envValueDraft = ""
                                envValidationError = null
                            }
                            .onFailure { err ->
                                envValidationError = err.message ?: "环境变量格式无效"
                            }
                    },
                    modifier = Modifier.testTag("settings_env_add_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Add,
                        contentDescription = "添加或更新环境变量",
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            envValidationError?.let { errText ->
                Text(
                    text = errText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("settings_env_error_text")
                )
            }

            if (settings.customEnvVars.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    settings.customEnvVars.forEach { (key, value) ->
                        OutlinedCard(
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_env_row_$key")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clickable {
                                            envKeyDraft = key
                                            envValueDraft = value
                                            envValidationError = null
                                        }
                                ) {
                                    Text(
                                        text = key,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = value,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                SoftCircleIconButton(
                                    onClick = { onRemoveCustomEnvVar(key) },
                                    destructive = true,
                                    size = 36.dp,
                                    modifier = Modifier.testTag("settings_env_delete_$key")
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Delete,
                                        contentDescription = "删除环境变量 $key",
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactOutlinedInput(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    inputTag: String,
    modifier: Modifier = Modifier
) {
    val textColor = MaterialTheme.colorScheme.onSurface
    val placeholderColor = MaterialTheme.colorScheme.onSurfaceVariant
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.heightIn(min = 44.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 10.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    style = MaterialTheme.typography.bodySmall,
                    color = placeholderColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    color = textColor,
                    fontFamily = FontFamily.Monospace
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(inputTag)
            )
        }
    }
}

@Composable
private fun SettingSwitchRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    tag: String,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(tag)
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DeclaredComponentSettingsSection(
    layout: ComponentLayoutDescriptor,
    settings: AiclSettingsSnapshot,
    onSetDeclaredToggle: (String, Boolean) -> Unit,
    onSetDeclaredValue: (String, String) -> Unit,
    onComponentAction: (String) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("settings_declared_layout_${layout.componentId}"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        layout.settings.groups.forEach { group ->
            ElevatedCard(
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_group_${group.id}")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = resolveNativeMaterialIcon(group.icon),
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "${group.title} (${layout.version})",
                            style = MaterialTheme.typography.titleMedium
                        )
                    }
                    HorizontalDivider()
                    group.items
                        .filterNot {
                            (it.type == "action" && it.actionId.equals("navigate_download", ignoreCase = true)) ||
                                it.key == "box64_log" ||
                                it.envKey.equals("WINEDEBUG", ignoreCase = true)
                        }
                        .forEach { item ->
                            DeclaredSettingItemRow(
                                item = item,
                                settings = settings,
                                onSetDeclaredToggle = onSetDeclaredToggle,
                                onSetDeclaredValue = onSetDeclaredValue,
                                onComponentAction = onComponentAction
                            )
                        }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DeclaredSettingItemRow(
    item: LayoutSettingItem,
    settings: AiclSettingsSnapshot,
    onSetDeclaredToggle: (String, Boolean) -> Unit,
    onSetDeclaredValue: (String, String) -> Unit,
    onComponentAction: (String) -> Unit
) {
    when (item.type) {
        "toggle" -> {
            SettingSwitchRow(
                icon = resolveNativeMaterialIcon(item.icon),
                title = item.title,
                subtitle = item.description,
                checked = settings.resolveBool(item),
                tag = "settings_declared_toggle_${item.key}",
                onCheckedChange = { onSetDeclaredToggle(item.key, it) }
            )
        }
        "choice" -> {
            val current = settings.resolveValue(item)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = resolveNativeMaterialIcon(item.icon),
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = item.title,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        if (item.description.isNotBlank()) {
                            Text(
                                text = item.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    item.options.forEach { opt ->
                        FilterChip(
                            selected = current.equals(opt, ignoreCase = true),
                            onClick = { onSetDeclaredValue(item.key, opt) },
                            label = { Text(opt, maxLines = 1) },
                            modifier = Modifier.testTag("settings_declared_choice_${item.key}_$opt")
                        )
                    }
                }
            }
        }
        "action" -> {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = resolveNativeMaterialIcon(item.icon),
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium
                    )
                    if (item.description.isNotBlank()) {
                        Text(
                            text = item.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                SoftCircleIconButton(
                    onClick = { onComponentAction(item.actionId.ifBlank { item.key }) },
                    modifier = Modifier.testTag("settings_declared_action_${item.key}")
                ) {
                    Icon(
                        imageVector = resolveNativeMaterialIcon(item.icon),
                        contentDescription = item.title,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
}

@Composable
internal fun MoreAboutSubScreen(
    aboutState: AboutPageState = AboutPageState(),
    onSelectUpdateChannel: (String) -> Unit = {},
    onCheckUpdate: (String, Long) -> Unit = { _, _ -> },
    onShowSnackbar: (String) -> Unit = {},
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val versionMeta = remember(context) { resolveAppVersionMetadata(context) }
    val editionName by AppCapabilities.editionName.collectAsState()
    val creditSections = remember(context) { CreditsRepository.load(context) }

    MoreSubPageScaffold(
        title = "关于",
        onBack = onBack,
        modifier = modifier
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .testTag("about_subpage_container"),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. Check Update Card (includes concise version/edition + persistent 3-channel switcher)
            AboutUpdateCard(
                versionMeta = versionMeta,
                editionName = editionName,
                aboutState = aboutState,
                onSelectChannel = onSelectUpdateChannel,
                onCheckUpdate = {
                    onCheckUpdate(versionMeta.versionName, versionMeta.versionCode)
                },
                onOpenUrl = { url -> openExternalUrl(context, url, onShowSnackbar) }
            )

            // 2. Official Repository Card
            AboutRepositoryCard(
                repository = aboutState.config.repository,
                onOpenUrl = { url -> openExternalUrl(context, url, onShowSnackbar) },
                onShowSnackbar = onShowSnackbar
            )

            // 3. MIT Open-Source License & Disclaimer Card
            AboutLicenseAndDisclaimerCard()

            // 4. Credits Card (strictly placed last, soft-coded with clickable links)
            AboutCreditsCard(
                creditSections = creditSections,
                onOpenUrl = { url -> openExternalUrl(context, url, onShowSnackbar) }
            )

            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AboutUpdateCard(
    versionMeta: AppVersionMetadata,
    editionName: String,
    aboutState: AboutPageState,
    onSelectChannel: (String) -> Unit,
    onCheckUpdate: () -> Unit,
    onOpenUrl: (String) -> Unit
) {
    val activeChannel = aboutState.activeChannel
    val updateState = aboutState.updateState
    val isChecking = updateState.phase == UpdateCheckPhase.CHECKING

    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("about_update_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(38.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Outlined.SystemUpdate,
                            contentDescription = "检查更新",
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "检查更新",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = buildString {
                            val verDisplay = if (versionMeta.versionName == "--") {
                                "--"
                            } else {
                                AppVersionComparator.normalizeVersionLabel(versionMeta.versionName)
                            }
                            append("当前版本 ").append(verDisplay)
                            if (versionMeta.versionCode > 0L) {
                                append(" (Build ").append(versionMeta.versionCode).append(")")
                            }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("about_current_version_text")
                    )
                    Text(
                        text = "构建形态：${editionName.ifBlank { "标准构建" }}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("about_edition_text")
                    )
                }
            }

            HorizontalDivider()

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "更新渠道",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    aboutState.config.channels.forEach { channel ->
                        val selected = channel.id.equals(activeChannel.id, ignoreCase = true)
                        FilterChip(
                            selected = selected,
                            onClick = { onSelectChannel(channel.id) },
                            leadingIcon = if (selected) {
                                {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            } else {
                                null
                            },
                            label = {
                                Text(
                                    text = channel.label,
                                    maxLines = 1
                                )
                            },
                            modifier = Modifier.testTag("update_channel_${channel.id}")
                        )
                    }
                }
                if (activeChannel.description.isNotBlank()) {
                    Text(
                        text = "当前渠道：${activeChannel.description}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("update_channel_desc")
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (isChecking) "正在检查..." else "检查更新",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                SoftCircleIconButton(
                    onClick = onCheckUpdate,
                    enabled = !isChecking,
                    modifier = Modifier.testTag("about_check_update_button")
                ) {
                    if (isChecking) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Outlined.Update,
                            contentDescription = "检查更新",
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            UpdateCheckStatusBanner(
                activeChannel = activeChannel,
                updateState = updateState,
                onOpenUrl = onOpenUrl
            )
        }
    }
}

@Composable
private fun UpdateCheckStatusBanner(
    activeChannel: UpdateChannelConfig,
    updateState: UpdateCheckState,
    onOpenUrl: (String) -> Unit
) {
    when (updateState.phase) {
        UpdateCheckPhase.IDLE -> Unit

        UpdateCheckPhase.CHECKING -> Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("about_update_status_box")
        ) {
            Text(
                text = "正在连接 ${activeChannel.label} 检查更新...",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(12.dp)
            )
        }

        UpdateCheckPhase.UPDATE_AVAILABLE -> Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("about_update_status_box")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "发现新版本：${updateState.latestVersionLabel ?: ""}",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
                if (!updateState.summary.isNullOrBlank()) {
                    Text(
                        text = updateState.summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (!updateState.publishedAt.isNullOrBlank()) {
                    Text(
                        text = "时间：${updateState.publishedAt}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
                val targetUrl = updateState.downloadUrl?.takeIf { it.isNotBlank() }
                    ?: activeChannel.fallbackPageUrl
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    SoftCircleIconButton(
                        onClick = { onOpenUrl(targetUrl) },
                        modifier = Modifier.testTag("about_update_download_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                            contentDescription = "前往下载",
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }

        UpdateCheckPhase.UP_TO_DATE -> Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.secondaryContainer,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("about_update_status_box")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "当前已是最新",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
                if (!updateState.summary.isNullOrBlank()) {
                    Text(
                        text = updateState.summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (!updateState.publishedAt.isNullOrBlank()) {
                    Text(
                        text = "时间：${updateState.publishedAt}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
                val infoUrl = updateState.downloadUrl?.takeIf { it.isNotBlank() }
                if (infoUrl != null) {
                    SoftCircleIconButton(
                        onClick = { onOpenUrl(infoUrl) },
                        size = 36.dp
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                            contentDescription = "浏览器查看",
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }

        UpdateCheckPhase.ERROR -> Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.errorContainer,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("about_update_status_box")
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.ErrorOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = updateState.errorMessage ?: "检查更新失败，请稍后重试",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun AboutRepositoryCard(
    repository: RepositoryInfoConfig,
    onOpenUrl: (String) -> Unit,
    onShowSnackbar: (String) -> Unit = {}
) {
    val clipboard = LocalClipboardManager.current

    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("about_repo_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(44.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Outlined.Code,
                            contentDescription = "开源仓库",
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = "AICL 官方仓库",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = repository.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    modifier = Modifier.testTag("about_repo_mit_badge")
                ) {
                    Text(
                        text = repository.licenseBadge,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            Text(
                text = repository.description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = repository.repoUrl,
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                SoftCircleIconButton(
                    onClick = { onOpenUrl(repository.repoUrl) },
                    modifier = Modifier.testTag("about_repo_open_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                        contentDescription = "打开仓库",
                        modifier = Modifier.size(20.dp)
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                SoftCircleIconButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(repository.repoUrl))
                        onShowSnackbar("已复制仓库链接")
                    },
                    modifier = Modifier.testTag("about_repo_copy_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ContentCopy,
                        contentDescription = "复制链接",
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun AboutLicenseAndDisclaimerCard() {
    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("about_mit_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "MIT 开源协议",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = MIT_LICENSE_TEXT,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            HorizontalDivider()

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("about_disclaimer_card"),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "免责声明",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                AiclDisclaimerContent()
            }
        }
    }
}

@Composable
private fun AboutCreditsCard(
    creditSections: List<CreditSection>,
    onOpenUrl: (String) -> Unit
) {
    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("about_credits_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "致谢清单",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            if (creditSections.isEmpty()) {
                Text(
                    text = "暂无扩展致谢条目（可通过 brand/credits.json 扩展）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                creditSections.forEach { section ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = section.title,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        section.entries.forEach { entry ->
                            val entryModifier = if (!entry.url.isNullOrBlank()) {
                                Modifier.clickable { onOpenUrl(entry.url) }
                            } else {
                                Modifier
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(entryModifier)
                                    .padding(vertical = 2.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "@${entry.name}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                if (!entry.url.isNullOrBlank()) {
                                    Text(
                                        text = entry.url,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
