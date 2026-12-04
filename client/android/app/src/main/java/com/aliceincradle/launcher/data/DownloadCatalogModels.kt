package com.aliceincradle.launcher.data

import java.util.Locale

data class CatalogParserConfig(
    val ignoreUnknownKeys: Boolean = true,
    val coerceInputValues: Boolean = true
)

enum class CatalogCategory(val label: String, val aliases: Set<String>) {
    VANILLA_GAME("原版游戏", setOf("vanilla_game", "vanilla", "game", "原版游戏", "游戏本体")),
    MOD("模组", setOf("mod", "mods", "模组", "武器强化", "ui 优化", "ui优化")),
    DRIVER_PACK("驱动包", setOf("driver_pack", "driver", "drivers", "驱动包", "驱动")),
    AICP("AICP", setOf("aicp", "patch", "aicp补丁")),
    MODPACK("整合包", setOf("modpack", "mod_pack", "pack", "整合包")),
    PYTHON("Python", setOf("python", "py", "python_runtime", "python运行时")),
    UNKNOWN("未知分类", emptySet());

    fun displayLabel(rawValue: String? = null): String =
        if (this == UNKNOWN && !rawValue.isNullOrBlank()) rawValue.trim() else label

    companion object {
        fun fromRaw(raw: String?): CatalogCategory {
            val normalized = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
            if (normalized.isEmpty()) return UNKNOWN
            return entries.firstOrNull { entry ->
                entry != UNKNOWN && (entry.name.lowercase(Locale.ROOT) == normalized || normalized in entry.aliases)
            } ?: UNKNOWN
        }
    }
}

enum class CatalogChannel(val label: String, val aliases: Set<String>) {
    STABLE("稳定版", setOf("stable", "release", "稳定版")),
    BETA("测试版", setOf("beta", "alpha", "preview", "testing", "测试版")),
    UNKNOWN("未知通道", emptySet());

    fun displayLabel(rawValue: String? = null): String =
        if (this == UNKNOWN && !rawValue.isNullOrBlank()) rawValue.trim() else label

    companion object {
        fun fromRaw(raw: String?): CatalogChannel {
            val normalized = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
            if (normalized.isEmpty()) return UNKNOWN
            return entries.firstOrNull { entry ->
                entry != UNKNOWN && (entry.name.lowercase(Locale.ROOT) == normalized || normalized in entry.aliases)
            } ?: UNKNOWN
        }
    }
}

enum class CatalogSourceType(val label: String, val aliases: Set<String>) {
    OFFICIAL_WEB("官方网页", setOf("official_web", "official", "官方网页", "官方")),
    MIRROR_WEB("镜像网页", setOf("mirror_web", "mirror", "镜像网页", "镜像")),
    GITHUB("GitHub", setOf("github", "gh")),
    GITEE("Gitee", setOf("gitee")),
    NETDISK("网盘", setOf("netdisk", "pan", "cloud_disk", "网盘")),
    UNKNOWN("未知来源", emptySet());

    fun displayLabel(rawValue: String? = null): String =
        if (this == UNKNOWN && !rawValue.isNullOrBlank()) rawValue.trim() else label

    companion object {
        fun fromRaw(raw: String?): CatalogSourceType {
            val normalized = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
            if (normalized.isEmpty()) return UNKNOWN
            return entries.firstOrNull { entry ->
                entry != UNKNOWN && (entry.name.lowercase(Locale.ROOT) == normalized || normalized in entry.aliases)
            } ?: UNKNOWN
        }
    }
}

enum class CatalogOriginType(val label: String, val aliases: Set<String>) {
    ORIGINAL("自创", setOf("original", "self", "自创", "原创")),
    REPOST("转载", setOf("repost", "reprint", "forward", "转载")),
    UNKNOWN("未知属性", emptySet());

    fun displayLabel(rawValue: String? = null): String =
        if (this == UNKNOWN && !rawValue.isNullOrBlank()) rawValue.trim() else label

    companion object {
        fun fromRaw(raw: String?): CatalogOriginType {
            val normalized = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
            if (normalized.isEmpty()) return UNKNOWN
            return entries.firstOrNull { entry ->
                entry != UNKNOWN && (entry.name.lowercase(Locale.ROOT) == normalized || normalized in entry.aliases)
            } ?: UNKNOWN
        }
    }
}

enum class DownloadContentStatus {
    AVAILABLE,
    QUEUED,
    DOWNLOADING,
    DOWNLOADED,
    FAILED,
    DISABLED
}

data class DownloadCatalogItem(
    val id: String,
    val title: String,
    val tags: List<String>,
    val sizeLabel: String,
    val status: DownloadContentStatus,
    val logoText: String = "Logo",
    val iconUrl: String? = null,
    val appName: String = "AIC",
    val versionChannel: String = "稳定版",
    val category: String = "武器强化",
    val isCompatibleVersion: Boolean = true,
    val isFeatured: Boolean = false,
    val author: String = "官方",
    val description: String = "",
    @Deprecated("Legacy metadata only for OFFICIAL_WEB; used as direct stream URL for GITHUB/GITEE/MIRROR_WEB")
    val downloadUrl: String = "",
    val fileName: String = "",
    val sizeBytes: Long = 0L,
    val progressPercent: Int = 0,
    val downloadedBytes: Long = 0L,
    val localFilePath: String? = null,
    val errorMessage: String? = null,
    // Catalog v2 metadata fields
    val version: String = "",
    val summary: String = description,
    val categoryEnum: CatalogCategory = CatalogCategory.fromRaw(category),
    val channelEnum: CatalogChannel = CatalogChannel.fromRaw(versionChannel),
    val sourceTypeEnum: CatalogSourceType = CatalogSourceType.OFFICIAL_WEB,
    val originTypeEnum: CatalogOriginType = CatalogOriginType.UNKNOWN,
    val rawCategory: String = category,
    val rawChannel: String = versionChannel,
    val rawSourceType: String = "",
    val rawOriginType: String = "",
    val sourceUrl: String? = null,
    val originalUrl: String? = null,
    val repostNote: String? = null,
    val license: String = "",
    val releaseDate: String = "",
    val sha256: String? = null,
    val compatibleGameVersions: List<String> = emptyList(),
    val isInstalling: Boolean = false,
    val installProgressPercent: Int = 0,
    val isInstalled: Boolean = false,
    val installedPath: String? = null,
    val componentRole: String = "",
    val requiredDependencies: List<String> = emptyList(),
    val providesLayoutGeneration: Boolean = false
)

data class DownloadFilterState(
    val query: String = "",
    val selectedApp: String = "AIC",
    val selectedVersion: String = "稳定版",
    val selectedCategory: String = "武器强化",
    val isVersionFilterApplied: Boolean = false,
    val isCategoryFilterApplied: Boolean = false,
    val includeCompatibleMods: Boolean = true,
    val includeFeaturedMods: Boolean = true,
    val appOptions: List<String> = listOf("AIC", "全部应用", "AIC 扩展"),
    val versionOptions: List<String> = listOf("全部版本", "稳定版", "测试版"),
    val categoryOptions: List<String> = listOf("全部类别", "原版游戏", "模组", "驱动包", "AICP", "整合包", "Python"),
    val selectedCategoryEnum: CatalogCategory? = null,
    val selectedChannelEnum: CatalogChannel? = null,
    val selectedSourceTypeEnum: CatalogSourceType? = null,
    val selectedOriginTypeEnum: CatalogOriginType? = null
)

data class ManualShortCodeState(
    val isDialogOpen: Boolean = false,
    val shortCodeDraft: String = "",
    val fileNameDraft: String = "AliceInCradle Win ver030i.7z",
    val versionDraft: String = "0.30i",
    val error: String? = null
)

data class UninstallDialogState(
    val targetItem: DownloadCatalogItem? = null,
    val deleteArchive: Boolean = false,
    val isProcessing: Boolean = false,
    val error: String? = null
) {
    val isDialogOpen: Boolean get() = targetItem != null
}

data class DownloadPageState(
    val filter: DownloadFilterState = DownloadFilterState(),
    val statsText: String = "正在拉取远端资源列表...",
    val allItems: List<DownloadCatalogItem> = emptyList(),
    val items: List<DownloadCatalogItem> = emptyList(),
    val selectedDetailItem: DownloadCatalogItem? = null,
    val isLoadingCatalog: Boolean = false,
    val catalogError: String? = null,
    val pendingCaptureItemId: String? = null,
    val manualShortCode: ManualShortCodeState = ManualShortCodeState(),
    val uninstallDialog: UninstallDialogState = UninstallDialogState()
) {
    val activeDownloadCount: Int
        get() = allItems.count {
            it.status == DownloadContentStatus.QUEUED ||
                it.status == DownloadContentStatus.DOWNLOADING
        }
}

fun formatFileSize(bytes: Long): String {
    if (bytes <= 0L) return "0 MB"
    val kb = 1024.0
    val mb = kb * 1024.0
    val gb = mb * 1024.0
    return when {
        bytes >= gb -> String.format(Locale.US, "%.1f GB", bytes / gb)
        bytes >= mb -> String.format(Locale.US, "%.1f MB", bytes / mb)
        else -> String.format(Locale.US, "%.1f KB", bytes / kb)
    }
}

object DownloadCatalogFilter {
    fun filterItems(
        allItems: List<DownloadCatalogItem>,
        filter: DownloadFilterState
    ): List<DownloadCatalogItem> {
        val trimmedQuery = filter.query.trim().lowercase(Locale.ROOT)
        return allItems.filter { item ->
            val matchesQuery = trimmedQuery.isEmpty() ||
                item.title.lowercase(Locale.ROOT).contains(trimmedQuery) ||
                item.id.lowercase(Locale.ROOT).contains(trimmedQuery) ||
                item.author.lowercase(Locale.ROOT).contains(trimmedQuery) ||
                item.license.lowercase(Locale.ROOT).contains(trimmedQuery) ||
                item.version.lowercase(Locale.ROOT).contains(trimmedQuery) ||
                item.summary.lowercase(Locale.ROOT).contains(trimmedQuery) ||
                item.description.lowercase(Locale.ROOT).contains(trimmedQuery) ||
                item.tags.any { it.lowercase(Locale.ROOT).contains(trimmedQuery) }

            val matchesApp = filter.selectedApp == "全部应用" ||
                filter.selectedApp == "AIC" ||
                item.appName == filter.selectedApp

            val matchesChannel = when {
                filter.selectedChannelEnum != null -> item.channelEnum == filter.selectedChannelEnum
                filter.isVersionFilterApplied && filter.selectedVersion != "全部版本" -> {
                    val targetChannel = CatalogChannel.fromRaw(filter.selectedVersion)
                    if (targetChannel != CatalogChannel.UNKNOWN) {
                        item.channelEnum == targetChannel
                    } else {
                        item.versionChannel == filter.selectedVersion
                    }
                }
                else -> true
            }

            val matchesCategory = when {
                filter.selectedCategoryEnum != null -> item.categoryEnum == filter.selectedCategoryEnum
                filter.isCategoryFilterApplied && filter.selectedCategory != "全部类别" -> {
                    val targetCat = CatalogCategory.fromRaw(filter.selectedCategory)
                    if (targetCat != CatalogCategory.UNKNOWN) {
                        item.categoryEnum == targetCat
                    } else {
                        item.category == filter.selectedCategory
                    }
                }
                else -> true
            }

            val matchesSourceType = filter.selectedSourceTypeEnum == null ||
                item.sourceTypeEnum == filter.selectedSourceTypeEnum

            val matchesOriginType = filter.selectedOriginTypeEnum == null ||
                item.originTypeEnum == filter.selectedOriginTypeEnum

            val matchesModFlags = when {
                item.status == DownloadContentStatus.DISABLED && !item.isCompatibleVersion && !item.isFeatured -> true
                item.isFeatured && !filter.includeFeaturedMods && !item.isCompatibleVersion -> false
                item.isFeatured && !filter.includeFeaturedMods && item.isCompatibleVersion -> filter.includeCompatibleMods
                item.isCompatibleVersion && !filter.includeCompatibleMods -> item.isFeatured && filter.includeFeaturedMods
                else -> true
            }

            matchesQuery &&
                matchesApp &&
                matchesChannel &&
                matchesCategory &&
                matchesSourceType &&
                matchesOriginType &&
                matchesModFlags
        }
    }
}
