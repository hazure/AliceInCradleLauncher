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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aliceincradle.launcher.R
import com.aliceincradle.launcher.brand.CreditsRepository
import com.aliceincradle.launcher.capability.AppCapabilities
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

@Composable
internal fun MoreScreen(
    destination: MoreDestination,
    onNavigate: (MoreDestination) -> Unit,
    onBack: () -> Unit,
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
            ElevatedCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("about_version_card")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        BrandLogoImage(
                            size = 52.dp,
                            contentDescription = versionMeta.appName,
                            cornerRadius = 12.dp
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "AliceInCradle Launcher (${versionMeta.appName})",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = buildString {
                                    append("版本 ").append(versionMeta.versionName)
                                    if (versionMeta.versionCode > 0L) {
                                        append(" (Build ").append(versionMeta.versionCode).append(")")
                                    }
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "构建形态：${editionName.ifBlank { "标准构建" }}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.testTag("about_edition_text")
                            )
                        }
                    }
                }
            }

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
                                        Modifier.clickable {
                                            runCatching {
                                                context.startActivity(
                                                    Intent(Intent.ACTION_VIEW, Uri.parse(entry.url))
                                                )
                                            }.onFailure { err ->
                                                AppLogger.w("AICL_ABOUT", "Failed opening credit link", err)
                                                Toast.makeText(context, "未找到可用浏览器", Toast.LENGTH_SHORT).show()
                                            }
                                        }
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

            ElevatedCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("about_mit_card")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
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
            }

            ElevatedCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("about_disclaimer_card")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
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

            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}
