package com.aliceincradle.launcher.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.InstallMobile
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aliceincradle.launcher.capability.ComponentLayerRole
import com.aliceincradle.launcher.data.CatalogCategory
import com.aliceincradle.launcher.data.CatalogChannel
import com.aliceincradle.launcher.data.CatalogOriginType
import com.aliceincradle.launcher.data.CatalogSourceType
import com.aliceincradle.launcher.data.DownloadCatalogItem
import com.aliceincradle.launcher.data.DownloadContentStatus
import com.aliceincradle.launcher.data.DownloadFilterState
import com.aliceincradle.launcher.data.DownloadPageState
import com.aliceincradle.launcher.data.UninstallDialogState
import com.aliceincradle.launcher.runtime.CatalogSourceRouter
import com.aliceincradle.launcher.runtime.SourceDownloadStrategy

@Composable
fun DownloadScreen(
    state: DownloadPageState,
    onQueryChange: (String) -> Unit,
    onCategoryEnumSelect: (CatalogCategory?) -> Unit,
    onChannelEnumSelect: (CatalogChannel?) -> Unit,
    onSourceTypeEnumSelect: (CatalogSourceType?) -> Unit,
    onOriginTypeEnumSelect: (CatalogOriginType?) -> Unit,
    onDownloadClick: (String) -> Unit,
    onCancelDownload: (String) -> Unit,
    onOpenDownloadedFile: (DownloadCatalogItem) -> Unit,
    onOpenExternalUrl: (String) -> Unit,
    onOpenCienFallback: () -> Unit,
    onRefreshCatalog: () -> Unit,
    onDetailClick: (DownloadCatalogItem) -> Unit,
    onDismissDetail: () -> Unit,
    onOpenManualShortCode: () -> Unit = {},
    onUninstallClick: (DownloadCatalogItem) -> Unit = {},
    onShowSnackbar: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        DownloadFilterSection(
            filter = state.filter,
            onQueryChange = onQueryChange,
            onCategoryEnumSelect = onCategoryEnumSelect,
            onChannelEnumSelect = onChannelEnumSelect,
            onSourceTypeEnumSelect = onSourceTypeEnumSelect,
            onOriginTypeEnumSelect = onOriginTypeEnumSelect
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = state.statsText,
                style = MaterialTheme.typography.bodySmall,
                color = if (state.catalogError != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .testTag("download_stats_text")
            )
            IconButton(
                onClick = onRefreshCatalog,
                enabled = !state.isLoadingCatalog,
                modifier = Modifier.size(32.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = "刷新列表",
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        state.catalogError?.let { errorMsg ->
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("download_mirror_error_card"),
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.errorContainer
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = errorMsg,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FilledTonalIconButton(
                            onClick = onRefreshCatalog,
                            modifier = Modifier.testTag("download_retry_catalog_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "重试"
                            )
                        }
                        OutlinedIconButton(
                            onClick = onOpenCienFallback,
                            modifier = Modifier.testTag("download_cien_fallback_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                                contentDescription = "前往官方 ci-en 发布页"
                            )
                        }
                        OutlinedIconButton(
                            onClick = onOpenManualShortCode,
                            modifier = Modifier.testTag("download_manual_shortcode_button")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Key,
                                contentDescription = "手动填入短码"
                            )
                        }
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            if (state.items.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(end = 14.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "暂无匹配内容",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(end = 14.dp)
                        .testTag("download_lazy_column"),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(bottom = 84.dp)
                ) {
                    items(items = state.items, key = { it.id }) { item ->
                        DownloadCatalogRowCard(
                            item = item,
                            onDownloadClick = onDownloadClick,
                            onCancelDownload = onCancelDownload,
                            onOpenDownloadedFile = onOpenDownloadedFile,
                            onDetailClick = onDetailClick,
                            onUninstallClick = onUninstallClick
                        )
                    }
                }
            }

            VerticalScrollbar(
                listState = listState,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .width(8.dp)
                    .testTag("download_vertical_scrollbar")
            )
        }
    }

    state.selectedDetailItem?.let { detailItem ->
        DownloadCatalogDetailDialog(
            item = detailItem,
            onOpenExternalUrl = onOpenExternalUrl,
            onShowSnackbar = onShowSnackbar,
            onDismiss = onDismissDetail
        )
    }
}

@Composable
private fun DownloadFilterSection(
    filter: DownloadFilterState,
    onQueryChange: (String) -> Unit,
    onCategoryEnumSelect: (CatalogCategory?) -> Unit,
    onChannelEnumSelect: (CatalogChannel?) -> Unit,
    onSourceTypeEnumSelect: (CatalogSourceType?) -> Unit,
    onOriginTypeEnumSelect: (CatalogOriginType?) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedTextField(
            value = filter.query,
            onValueChange = onQueryChange,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("download_search_field"),
            shape = RoundedCornerShape(24.dp),
            placeholder = {
                Text(
                    text = "按名称 / ID / 作者 / 版权 / 版本搜索...",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            },
            trailingIcon = {
                Icon(
                    imageVector = Icons.Default.Search,
                    contentDescription = "搜索"
                )
            },
            singleLine = true
        )

        // Category filter chips (horizontally scrollable)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val categoryChoices: List<Pair<CatalogCategory?, String>> = listOf(
                null to "全部",
                CatalogCategory.VANILLA_GAME to CatalogCategory.VANILLA_GAME.label,
                CatalogCategory.MOD to CatalogCategory.MOD.label,
                CatalogCategory.DRIVER_PACK to CatalogCategory.DRIVER_PACK.label,
                CatalogCategory.AICP to CatalogCategory.AICP.label,
                CatalogCategory.MODPACK to CatalogCategory.MODPACK.label,
                CatalogCategory.PYTHON to CatalogCategory.PYTHON.label
            )
            categoryChoices.forEach { (cat, label) ->
                FilterChip(
                    selected = filter.selectedCategoryEnum == cat,
                    onClick = { onCategoryEnumSelect(cat) },
                    label = { Text(text = label, maxLines = 1) },
                    modifier = Modifier.testTag("filter_cat_${cat?.name ?: "ALL"}")
                )
            }
        }

        // Channel, SourceType, OriginType filters
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            listOf(
                null to "全部通道",
                CatalogChannel.STABLE to CatalogChannel.STABLE.label,
                CatalogChannel.BETA to CatalogChannel.BETA.label
            ).forEach { (channel, label) ->
                FilterChip(
                    selected = filter.selectedChannelEnum == channel,
                    onClick = { onChannelEnumSelect(channel) },
                    label = { Text(text = label, maxLines = 1) },
                    modifier = Modifier.testTag("filter_channel_${channel?.name ?: "ALL"}")
                )
            }

            val sourceOptions = listOf("全部来源") + listOf(
                CatalogSourceType.OFFICIAL_WEB,
                CatalogSourceType.MIRROR_WEB,
                CatalogSourceType.GITHUB,
                CatalogSourceType.GITEE,
                CatalogSourceType.NETDISK
            ).map { it.label }
            AppDropdownButton(
                selectedValue = filter.selectedSourceTypeEnum?.label ?: "全部来源",
                options = sourceOptions,
                onOptionSelected = { selected ->
                    val mapped = if (selected == "全部来源") null else CatalogSourceType.fromRaw(selected)
                    onSourceTypeEnumSelect(mapped)
                },
                modifier = Modifier
                    .width(120.dp)
                    .testTag("dropdown_source_type"),
                minHeight = 34.dp
            )

            val originOptions = listOf("全部属性", CatalogOriginType.ORIGINAL.label, CatalogOriginType.REPOST.label)
            AppDropdownButton(
                selectedValue = filter.selectedOriginTypeEnum?.label ?: "全部属性",
                options = originOptions,
                onOptionSelected = { selected ->
                    val mapped = if (selected == "全部属性") null else CatalogOriginType.fromRaw(selected)
                    onOriginTypeEnumSelect(mapped)
                },
                modifier = Modifier
                    .width(116.dp)
                    .testTag("dropdown_origin_type"),
                minHeight = 34.dp
            )
        }
    }
}

@Composable
internal fun DownloadCatalogRowCard(
    item: DownloadCatalogItem,
    onDownloadClick: (String) -> Unit,
    onCancelDownload: (String) -> Unit,
    onOpenDownloadedFile: (DownloadCatalogItem) -> Unit,
    onDetailClick: (DownloadCatalogItem) -> Unit,
    onUninstallClick: (DownloadCatalogItem) -> Unit = {}
) {
    val (statusIcon, statusTint, statusDesc) = when {
        item.isInstalled -> Triple(Icons.Default.Check, Color(0xFF2E7D32), "已安装")
        item.status == DownloadContentStatus.DOWNLOADED -> Triple(Icons.Default.Check, Color(0xFF2E7D32), "已下载")
        item.status == DownloadContentStatus.AVAILABLE -> Triple(Icons.Default.Download, Color(0xFF1565C0), "可下载")
        item.status == DownloadContentStatus.QUEUED ||
            item.status == DownloadContentStatus.DOWNLOADING -> Triple(Icons.Default.Download, Color(0xFFEF6C00), "下载中")
        item.status == DownloadContentStatus.FAILED -> Triple(Icons.Default.ErrorOutline, Color(0xFFC62828), "下载失败")
        else -> Triple(Icons.Default.Block, Color(0xFF757575), "已禁用或不兼容")
    }

    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = statusIcon,
                contentDescription = statusDesc,
                tint = statusTint,
                modifier = Modifier
                    .size(22.dp)
                    .testTag("status_icon_${item.id}")
            )

            // Strict no-placeholder rule: renders ONLY when explicit iconUrl loads successfully
            CatalogItemIcon(
                iconUrl = item.iconUrl,
                contentDescription = item.title,
                size = 48.dp
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (item.version.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer
                        ) {
                            Text(
                                text = if (item.version.startsWith("v", ignoreCase = true)) item.version else "v${item.version}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                maxLines = 1
                            )
                        }
                    }
                }

                if (item.componentRole.isNotBlank() || item.requiredDependencies.isNotEmpty()) {
                    val roleLabel = ComponentLayerRole.fromRaw(item.componentRole).label
                    val depText = if (item.requiredDependencies.isNotEmpty()) {
                        " · 依赖 ${item.requiredDependencies.size} 项"
                    } else {
                        ""
                    }
                    Text(
                        text = "$roleLabel$depText",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                val compactMeta = buildList {
                    add(item.categoryEnum.displayLabel(item.rawCategory))
                    add(item.channelEnum.displayLabel(item.rawChannel))
                    if (item.sourceTypeEnum != CatalogSourceType.UNKNOWN || item.rawSourceType.isNotBlank()) {
                        add(item.sourceTypeEnum.displayLabel(item.rawSourceType))
                    }
                    if (item.originTypeEnum != CatalogOriginType.UNKNOWN || item.rawOriginType.isNotBlank()) {
                        add(item.originTypeEnum.displayLabel(item.rawOriginType))
                    }
                }.distinct().joinToString(" · ")

                Text(
                    text = "$compactMeta · ${item.author}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                if (item.status == DownloadContentStatus.DOWNLOADING || item.status == DownloadContentStatus.QUEUED) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        LinearProgressIndicator(
                            progress = { (item.progressPercent / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = { onCancelDownload(item.id) },
                            modifier = Modifier
                                .size(32.dp)
                                .testTag("download_cancel_${item.id}")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "取消下载",
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
                if (item.isInstalling) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        LinearProgressIndicator(
                            progress = { (item.installProgressPercent / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "安装中 ${item.installProgressPercent}%",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1
                        )
                    }
                }
                if (item.status == DownloadContentStatus.FAILED && !item.errorMessage.isNullOrBlank()) {
                    Text(
                        text = "失败：${item.errorMessage}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val canInstallDownloaded = item.status == DownloadContentStatus.DOWNLOADED && !item.localFilePath.isNullOrBlank()
                    val canUninstall = item.isInstalled && !item.installedPath.isNullOrBlank()
                    val routeStrategy = CatalogSourceRouter.decide(item).strategy
                    val actionEnabled = !item.isInstalling && !canUninstall && (
                        item.status == DownloadContentStatus.AVAILABLE ||
                            item.status == DownloadContentStatus.FAILED ||
                            canInstallDownloaded
                        )
                    val (actionIcon, actionLabel) = when {
                        item.isInstalling -> Icons.Outlined.InstallMobile to "安装中 ${item.installProgressPercent}%"
                        canUninstall -> Icons.Filled.CheckCircle to "已安装"
                        item.status == DownloadContentStatus.DOWNLOADED ->
                            (if (canInstallDownloaded) Icons.Outlined.InstallMobile else Icons.Filled.Check) to
                                (if (canInstallDownloaded) "安装" else "已下载")
                        item.status == DownloadContentStatus.QUEUED -> Icons.Default.Download to "排队中"
                        item.status == DownloadContentStatus.DOWNLOADING -> Icons.Default.Download to "下载中 ${item.progressPercent}%"
                        item.status == DownloadContentStatus.FAILED -> Icons.Default.Refresh to "重试"
                        item.status == DownloadContentStatus.DISABLED -> Icons.Default.Block to "不可用"
                        routeStrategy == SourceDownloadStrategy.EXTERNAL_NETDISK_PAGE ->
                            Icons.AutoMirrored.Outlined.OpenInNew to
                                if (item.sourceTypeEnum == CatalogSourceType.NETDISK) "前往网盘" else "前往发布页"
                        else -> Icons.Default.Download to "下载"
                    }
                    FilledTonalIconButton(
                        onClick = {
                            if (canInstallDownloaded) {
                                onOpenDownloadedFile(item)
                            } else {
                                onDownloadClick(item.id)
                            }
                        },
                        enabled = actionEnabled,
                        modifier = Modifier
                            .size(36.dp)
                            .testTag("download_action_${item.id}")
                    ) {
                        Icon(
                            imageVector = actionIcon,
                            contentDescription = actionLabel,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    if (canUninstall) {
                        OutlinedIconButton(
                            onClick = { onUninstallClick(item) },
                            enabled = !item.isInstalling,
                            colors = IconButtonDefaults.outlinedIconButtonColors(
                                contentColor = MaterialTheme.colorScheme.error
                            ),
                            modifier = Modifier
                                .size(36.dp)
                                .testTag("download_uninstall_${item.id}")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.DeleteOutline,
                                contentDescription = "卸载",
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    IconButton(
                        onClick = { onDetailClick(item) },
                        modifier = Modifier
                            .size(36.dp)
                            .testTag("download_detail_${item.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Info,
                            contentDescription = "查看详情",
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Text(
                        text = item.sizeLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
internal fun DownloadCatalogDetailDialog(
    item: DownloadCatalogItem,
    onOpenExternalUrl: (String) -> Unit,
    onShowSnackbar: (String) -> Unit = {},
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = item.title,
                style = MaterialTheme.typography.titleMedium
            )
        },
        text = {
            DownloadCatalogDetailBody(
                item = item,
                onOpenExternalUrl = onOpenExternalUrl,
                onShowSnackbar = onShowSnackbar
            )
        },
        confirmButton = {
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("download_detail_close_button")
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "关闭"
                )
            }
        }
    )
}

@Composable
internal fun UninstallConfirmDialog(
    state: UninstallDialogState,
    onDeleteArchiveChange: (Boolean) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val item = state.targetItem ?: return
    AlertDialog(
        onDismissRequest = { if (!state.isProcessing) onDismiss() },
        title = {
            Text(
                text = "确认卸载「${item.title}」",
                style = MaterialTheme.typography.titleMedium
            )
        },
        text = {
            UninstallConfirmBody(
                state = state,
                onDeleteArchiveChange = onDeleteArchiveChange
            )
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                enabled = !state.isProcessing,
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.error
                )
            ) {
                Text(text = if (state.isProcessing) "卸载中..." else "确认卸载")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !state.isProcessing
            ) {
                Text(text = "取消")
            }
        }
    )
}

@Composable
internal fun UninstallConfirmBody(
    state: UninstallDialogState,
    onDeleteArchiveChange: (Boolean) -> Unit,
    onConfirm: (() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null
) {
    val item = state.targetItem ?: return
    val hasLocalArchive = !item.localFilePath.isNullOrBlank()
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (!item.installedPath.isNullOrBlank()) {
            Text(
                text = "游戏目录：${item.installedPath}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (hasLocalArchive) {
            Text(
                text = "安装包：${item.localFilePath}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        UninstallOptionRow(
            selected = !state.deleteArchive,
            enabled = !state.isProcessing,
            title = "仅卸载游戏目录",
            subtitle = "清理已解压目录，保留安装包（卡片将恢复为「安装」）",
            tag = "uninstall_option_dir_only",
            onClick = { onDeleteArchiveChange(false) }
        )
        UninstallOptionRow(
            selected = state.deleteArchive,
            enabled = !state.isProcessing && hasLocalArchive,
            title = "删除已下载安装包",
            subtitle = if (hasLocalArchive) {
                "同时卸载游戏目录并删除本地安装包（卡片将恢复为「下载」）"
            } else {
                "当前未关联本地安装包"
            },
            tag = "uninstall_option_with_archive",
            onClick = { onDeleteArchiveChange(true) }
        )

        if (!state.error.isNullOrBlank()) {
            Text(
                text = state.error,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("uninstall_error_text")
            )
        }
        if (onConfirm != null && onDismiss != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = onDismiss, enabled = !state.isProcessing) {
                    Text(text = "取消")
                }
                TextButton(onClick = onConfirm, enabled = !state.isProcessing) {
                    Text(text = if (state.isProcessing) "卸载中..." else "确认卸载")
                }
            }
        }
    }
}

@Composable
private fun UninstallOptionRow(
    selected: Boolean,
    enabled: Boolean,
    title: String,
    subtitle: String,
    tag: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 4.dp, horizontal = 4.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        RadioButton(
            selected = selected,
            onClick = onClick,
            enabled = enabled
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
internal fun DownloadCatalogDetailBody(
    item: DownloadCatalogItem,
    onOpenExternalUrl: (String) -> Unit,
    onShowSnackbar: (String) -> Unit = {}
) {
    val clipboard = LocalClipboardManager.current
    val summaryText = item.summary.ifBlank { item.description }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        DetailMetadataRow("软件 ID", item.id)
        DetailMetadataRow("软件名称", item.title)
        DetailMetadataRow("软件版本", item.version.ifBlank { "未标注" })
        DetailMetadataRow("内容分类", item.categoryEnum.displayLabel(item.rawCategory))
        if (item.componentRole.isNotBlank()) {
            DetailMetadataRow("组件层级", ComponentLayerRole.fromRaw(item.componentRole).label)
        }
        if (item.requiredDependencies.isNotEmpty()) {
            DetailMetadataRow("声明依赖", item.requiredDependencies.joinToString("、"))
        }
        DetailMetadataRow("版本通道", item.channelEnum.displayLabel(item.rawChannel))
        DetailMetadataRow("软件来源", item.sourceTypeEnum.displayLabel(item.rawSourceType))
        DetailMetadataRow("创作属性", item.originTypeEnum.displayLabel(item.rawOriginType))
        if (!item.originalUrl.isNullOrBlank()) {
            DetailMetadataRow("原始出处", item.originalUrl)
        }
        if (!item.repostNote.isNullOrBlank()) {
            DetailMetadataRow("转载备注", item.repostNote)
        }
        DetailMetadataRow("软件版权", item.license.ifBlank { "未标注" })
        DetailMetadataRow("作者", item.author.ifBlank { "未标注" })
        DetailMetadataRow("发布日期", item.releaseDate.ifBlank { "未标注" })
        DetailMetadataRow("包体大小", item.sizeLabel)
        if (item.compatibleGameVersions.isNotEmpty()) {
            DetailMetadataRow("兼容版本", item.compatibleGameVersions.joinToString(", "))
        }
        if (!item.installedPath.isNullOrBlank()) {
            DetailMetadataRow("已安装路径", item.installedPath)
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "SHA-256：${item.sha256?.ifBlank { null } ?: "未配置"}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            if (!item.sha256.isNullOrBlank()) {
                IconButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(item.sha256))
                        onShowSnackbar("已复制 SHA-256")
                    },
                    modifier = Modifier.testTag("download_detail_copy_sha_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ContentCopy,
                        contentDescription = "复制哈希"
                    )
                }
            }
        }
        if (summaryText.isNotBlank()) {
            Text(
                text = summaryText,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
        val sourcePageUrl = item.sourceUrl?.trim()?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
        if (sourcePageUrl != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                FilledTonalIconButton(
                    onClick = { onOpenExternalUrl(sourcePageUrl) },
                    modifier = Modifier.testTag("download_detail_open_source_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                        contentDescription = "打开来源页"
                    )
                }
            }
        }
    }
}

@Composable
private fun DetailMetadataRow(label: String, value: String) {
    Text(
        text = "$label：$value",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

internal fun resolveCatalogItemIconUrl(iconUrl: String?): String? =
    iconUrl?.trim()?.takeIf { it.startsWith("http://") || it.startsWith("https://") }

@Composable
private fun CatalogItemIcon(
    iconUrl: String?,
    contentDescription: String,
    size: Dp
) {
    val context = LocalContext.current
    val resolvedUrl = remember(iconUrl) { resolveCatalogItemIconUrl(iconUrl) }
    if (resolvedUrl == null) return

    var bitmap by remember(resolvedUrl) { mutableStateOf<ImageBitmap?>(null) }

    androidx.compose.runtime.LaunchedEffect(resolvedUrl) {
        bitmap = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val cacheDir = java.io.File(context.cacheDir, "catalog_icons").apply { mkdirs() }
                val hash = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(resolvedUrl.toByteArray(Charsets.UTF_8))
                    .joinToString("") { "%02x".format(it) }
                val cacheFile = java.io.File(cacheDir, "$hash.img")
                val bytes = if (cacheFile.exists() && cacheFile.length() > 0L) {
                    cacheFile.readBytes()
                } else {
                    val conn = (java.net.URL(resolvedUrl).openConnection() as java.net.HttpURLConnection).apply {
                        connectTimeout = 4000
                        readTimeout = 4000
                        instanceFollowRedirects = true
                    }
                    try {
                        if (conn.responseCode in 200..299) {
                            conn.inputStream.use { it.readBytes() }.also { downloaded ->
                                if (downloaded.isNotEmpty()) {
                                    runCatching { cacheFile.writeBytes(downloaded) }
                                }
                            }
                        } else {
                            null
                        }
                    } finally {
                        conn.disconnect()
                    }
                }
                bytes?.let { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size) }
                    ?.asImageBitmap()
            }.getOrNull()
        }
    }

    val loaded = bitmap ?: return
    androidx.compose.foundation.Image(
        bitmap = loaded,
        contentDescription = contentDescription,
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(8.dp))
    )
}
