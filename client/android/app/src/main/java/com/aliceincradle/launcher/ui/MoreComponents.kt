package com.aliceincradle.launcher.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.Update
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
import com.aliceincradle.launcher.data.AboutPageState
import com.aliceincradle.launcher.data.AppVersionComparator
import com.aliceincradle.launcher.data.RepositoryInfoConfig
import com.aliceincradle.launcher.data.UpdateChannelConfig
import com.aliceincradle.launcher.data.UpdateCheckPhase
import com.aliceincradle.launcher.data.UpdateCheckState
import com.aliceincradle.launcher.logging.AppLogger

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
    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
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

internal fun openExternalUrl(context: Context, url: String) {
    val clean = url.trim()
    if (!clean.startsWith("http://") && !clean.startsWith("https://")) return
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(clean)))
    }.onFailure { err ->
        AppLogger.w("AICL_ABOUT", "Failed opening external URL", err, "url" to clean)
        Toast.makeText(context, "未找到可用浏览器", Toast.LENGTH_SHORT).show()
    }
}

@Composable
internal fun MoreScreen(
    destination: MoreDestination,
    aboutState: AboutPageState = AboutPageState(),
    onNavigate: (MoreDestination) -> Unit,
    onBack: () -> Unit,
    onSelectUpdateChannel: (String) -> Unit = {},
    onCheckUpdate: (String, Long) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
    menuItems: List<MoreMenuItem> = defaultMoreMenuItems()
) {
    when (destination) {
        MoreDestination.MENU -> MoreRootMenuScreen(
            menuItems = menuItems,
            onItemClick = onNavigate,
            modifier = modifier
        )
        MoreDestination.SETTINGS -> MoreSettingsSubScreen(
            onBack = onBack,
            modifier = modifier
        )
        MoreDestination.ABOUT -> MoreAboutSubScreen(
            aboutState = aboutState,
            onSelectUpdateChannel = onSelectUpdateChannel,
            onCheckUpdate = onCheckUpdate,
            onBack = onBack,
            modifier = modifier
        )
    }
}

@Composable
private fun MoreRootMenuScreen(
    menuItems: List<MoreMenuItem>,
    onItemClick: (MoreDestination) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val versionMeta = remember(context) { resolveAppVersionMetadata(context) }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .testTag("more_menu_screen")
    ) {
        val compactMode = maxHeight < 360.dp
        val rootModifier = if (compactMode) {
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(vertical = 16.dp)
        } else {
            Modifier
                .fillMaxSize()
                .padding(vertical = 16.dp)
        }

        Column(
            modifier = rootModifier,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (!compactMode) {
                Spacer(modifier = Modifier.weight(0.75f))
            }

            // Upper section: centered Banner (94% width = 3% side margins) + minimal version
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("more_logo_showcase"),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                BrandBannerImage(
                    modifier = Modifier.testTag("more_brand_banner"),
                    contentDescription = versionMeta.appName
                )
                Text(
                    text = if (versionMeta.versionName.startsWith("v", ignoreCase = true) ||
                        versionMeta.versionName == "--"
                    ) {
                        versionMeta.versionName
                    } else {
                        "v${versionMeta.versionName}"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.testTag("more_minimal_version")
                )
            }

            Spacer(modifier = Modifier.height(24.dp))

            // Lower section: extensible soft-coded vertical list of full-width dark pill buttons
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                menuItems.forEach { item ->
                    MoreActionPillButton(
                        item = item,
                        onClick = { onItemClick(item.destination) }
                    )
                }
            }

            if (!compactMode) {
                Spacer(modifier = Modifier.weight(0.55f))
            }
        }
    }
}

@Composable
private fun MoreActionPillButton(
    item: MoreMenuItem,
    onClick: () -> Unit
) {
    val pillBackground = Color(0xFF1C1C21)
    val pillContent = Color(0xFFF3F3F7)
    val pillBorder = BorderStroke(1.dp, Color(0xFF3E3E46))

    Surface(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .testTag("more_menu_${item.id}"),
        shape = CircleShape,
        color = pillBackground,
        contentColor = pillContent,
        border = pillBorder
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 22.dp, vertical = 15.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Icon(
                imageVector = item.icon,
                contentDescription = item.label,
                modifier = Modifier.size(22.dp)
            )
            Text(
                text = item.label,
                style = MaterialTheme.typography.titleMedium,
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
            title = { Text(text = title, fontWeight = FontWeight.SemiBold) },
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

@Composable
internal fun MoreSettingsSubScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    MoreSubPageScaffold(
        title = "设置",
        onBack = onBack,
        modifier = modifier
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .testTag("settings_empty_container")
        )
    }
}

@Composable
internal fun MoreAboutSubScreen(
    aboutState: AboutPageState = AboutPageState(),
    onSelectUpdateChannel: (String) -> Unit = {},
    onCheckUpdate: (String, Long) -> Unit = { _, _ -> },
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
                onOpenUrl = { url -> openExternalUrl(context, url) }
            )

            // 2. Official Repository Card
            AboutRepositoryCard(
                repository = aboutState.config.repository,
                onOpenUrl = { url -> openExternalUrl(context, url) }
            )

            // 3. MIT Open-Source License & Disclaimer Card
            AboutLicenseAndDisclaimerCard()

            // 4. Credits Card (strictly placed last, soft-coded with clickable links)
            AboutCreditsCard(
                creditSections = creditSections,
                onOpenUrl = { url -> openExternalUrl(context, url) }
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

            Button(
                onClick = onCheckUpdate,
                enabled = !isChecking,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("about_check_update_button")
            ) {
                if (isChecking) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("检查中...")
                } else {
                    Icon(
                        imageVector = Icons.Outlined.Update,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("检查更新")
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
                FilledTonalButton(
                    onClick = { onOpenUrl(targetUrl) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("about_update_download_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("前往下载")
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
                    TextButton(
                        onClick = { onOpenUrl(infoUrl) },
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                        modifier = Modifier.heightIn(min = 28.dp)
                    ) {
                        Text("浏览器查看")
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
    onOpenUrl: (String) -> Unit
) {
    val context = LocalContext.current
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
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                FilledTonalButton(
                    onClick = { onOpenUrl(repository.repoUrl) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("about_repo_open_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("打开仓库", maxLines = 1)
                }
                OutlinedButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(repository.repoUrl))
                        Toast.makeText(context, "已复制仓库链接", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("about_repo_copy_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("复制链接", maxLines = 1)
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
