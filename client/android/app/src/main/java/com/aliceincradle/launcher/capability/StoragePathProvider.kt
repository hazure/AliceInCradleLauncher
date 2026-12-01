package com.aliceincradle.launcher.capability

import android.content.Context
import java.io.File
import java.io.IOException

/** Resolves every component, mod, and game-storage path from sandbox roots; nothing is hardcoded. */
class StoragePathProvider(
    private val filesDirProvider: () -> File,
    private val cacheDirProvider: () -> File,
    private val externalFilesDirProvider: () -> File? = { null }
) {
    constructor(context: Context) : this(
        filesDirProvider = { context.applicationContext.filesDir },
        cacheDirProvider = { context.applicationContext.cacheDir },
        externalFilesDirProvider = {
            kotlin.runCatching { context.applicationContext.getExternalFilesDir(null) }.getOrNull()
        }
    )

    internal val filesRoot: File get() = filesDirProvider()
    internal val cacheRoot: File get() = cacheDirProvider()
    internal val externalFilesRoot: File? get() = externalFilesDirProvider()

    val componentsRoot: File get() = File(filesDirProvider(), COMPONENTS_DIR)
    val configDir: File get() = File(filesDirProvider(), CONFIG_DIR)
    val gameBaseDir: File
        get() = externalFilesDirProvider()?.takeIf { it.exists() || it.mkdirs() } ?: filesDirProvider()
    val gamesDir: File get() = ensureReadableWritableDir(File(gameBaseDir, GAMES_DIR), "Games")
    val modsDir: File get() = ensureReadableWritableDir(File(gameBaseDir, MODS_DIR), "Mods")
    val sourceConfigFile: File get() = File(configDir, "component_source.properties")
    val disabledModulesFile: File get() = File(configDir, "disabled_modules.txt")
    private val tempRoot: File get() = File(cacheDirProvider(), COMPONENTS_DIR)

    internal fun sandboxRoots(context: Context? = null): List<File> = buildList {
        add(filesRoot)
        add(cacheRoot)
        externalFilesRoot?.let(::add)
        if (context != null) {
            val appCtx = context.applicationContext
            add(appCtx.filesDir)
            add(appCtx.cacheDir)
            kotlin.runCatching { appCtx.getExternalFilesDir(null) }.getOrNull()?.let(::add)
            kotlin.runCatching { appCtx.externalCacheDir }.getOrNull()?.let(::add)
            kotlin.runCatching { appCtx.getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS) }
                .getOrNull()
                ?.let(::add)
        }
    }.distinctBy { kotlin.runCatching { it.canonicalPath }.getOrDefault(it.absolutePath) }

    fun installedDir(componentId: String): File = File(File(componentsRoot, INSTALLED_DIR), componentId)
    fun payloadFile(componentId: String): File = File(installedDir(componentId), PAYLOAD_NAME)
    fun metaFile(componentId: String): File = File(installedDir(componentId), META_NAME)
    fun partFile(componentId: String): File = File(tempRoot, "$componentId.part")
    fun installedRoot(): File = File(componentsRoot, INSTALLED_DIR)

    fun gameInstallDir(
        version: String? = null,
        tags: List<String> = emptyList(),
        fileName: String? = null,
        title: String? = null,
        fallbackVersion: String? = null,
        strippedRootDir: String? = null,
        baseName: String = DEFAULT_GAME_BASE_NAME
    ): File {
        val resolvedVersion = resolveGameVersion(
            itemVersion = version,
            tags = tags,
            fileName = fileName,
            title = title,
            fallbackVersion = fallbackVersion,
            strippedRootDir = strippedRootDir
        )
        return File(gamesDir, "$resolvedVersion-$baseName")
    }

    fun componentCategoryDir(subCategory: String, itemId: String, version: String? = null): File {
        val cleanSub = sanitizePathSegment(subCategory, "misc")
        val cleanId = sanitizePathSegment(itemId, "item")
        val cleanVer = version?.trim()?.takeIf { it.isNotEmpty() }?.let { sanitizePathSegment(it, "") }
        val folderName = if (!cleanVer.isNullOrEmpty()) "$cleanId-$cleanVer" else cleanId
        val categoryRoot = ensureReadableWritableDir(File(componentsRoot, cleanSub), "Components/$cleanSub")
        return ensureReadableWritableDir(File(categoryRoot, folderName), "Components/$cleanSub/$folderName")
    }

    fun modCategoryDir(subCategory: String, itemId: String): File {
        val cleanSub = sanitizePathSegment(subCategory, "mod")
        val cleanId = sanitizePathSegment(itemId, "item")
        val categoryRoot = ensureReadableWritableDir(File(modsDir, cleanSub), "Mods/$cleanSub")
        return ensureReadableWritableDir(File(categoryRoot, cleanId), "Mods/$cleanSub/$cleanId")
    }

    companion object {
        const val COMPONENTS_DIR = "components"
        const val CONFIG_DIR = "config"
        const val GAMES_DIR = "Games"
        const val MODS_DIR = "Mods"
        const val INSTALLED_DIR = "installed"
        const val PAYLOAD_NAME = "payload.bin"
        const val META_NAME = "meta.properties"
        const val DEFAULT_GAME_BASE_NAME = "AliceInCradle"
        const val DEFAULT_FALLBACK_VERSION = "latest"

        private val VERSION_TAG_REGEX = Regex("""^(?:ver|v)?(\d+(?:\.\d+)*[a-zA-Z0-9._-]*)$""", RegexOption.IGNORE_CASE)
        private val EMBEDDED_VERSION_REGEX = Regex(
            """(?:^|[\s_-])(?:ver|v)?(\d+(?:\.\d+)*[a-zA-Z]*)(?=$|[\s_.-])""",
            RegexOption.IGNORE_CASE
        )
        private val ARCHIVE_EXT_REGEX = Regex("""\.(?:7z|zip|rar|tar\.gz|tgz|tar\.xz|tar)$""", RegexOption.IGNORE_CASE)

        fun resolveGameBaseDir(context: Context): File {
            val externalFiles = kotlin.runCatching { context.applicationContext.getExternalFilesDir(null) }.getOrNull()
            if (externalFiles != null && (externalFiles.exists() || externalFiles.mkdirs())) {
                return externalFiles
            }
            return context.applicationContext.filesDir
        }

        fun ensureGamesRoot(baseDir: File): File =
            ensureReadableWritableDir(File(baseDir, GAMES_DIR), GAMES_DIR)

        fun ensureReadableWritableDir(dir: File, label: String = dir.name): File {
            if (dir.exists()) {
                if (!dir.isDirectory) {
                    throw IOException("$label 路径不是目录: ${dir.absolutePath}")
                }
                if (dir.canRead() && dir.canWrite()) {
                    return dir
                }
            } else if (!dir.mkdirs()) {
                throw IOException("无法创建 $label 目录: ${dir.absolutePath}")
            }

            dir.setReadable(true, true)
            dir.setWritable(true, true)
            dir.setExecutable(true, true)
            if (!dir.isDirectory || !dir.canRead() || !dir.canWrite()) {
                throw IOException("$label 目录缺少读写权限: ${dir.absolutePath}")
            }
            return dir
        }

        fun resolveGameVersion(
            itemVersion: String? = null,
            tags: List<String> = emptyList(),
            fileName: String? = null,
            title: String? = null,
            fallbackVersion: String? = null,
            strippedRootDir: String? = null
        ): String {
            val candidates = buildList {
                if (!itemVersion.isNullOrBlank()) add(itemVersion)
                if (!fallbackVersion.isNullOrBlank()) add(fallbackVersion)
                tags.forEach { tag ->
                    VERSION_TAG_REGEX.matchEntire(tag.trim())?.groupValues?.getOrNull(1)?.let(::add)
                }
                listOfNotNull(fileName, title, strippedRootDir).forEach { source ->
                    extractVersionFromName(source)?.let(::add)
                }
            }
            for (candidate in candidates) {
                val normalized = normalizeVersionToken(candidate)
                if (normalized.isNotBlank()) return normalized
            }
            return DEFAULT_FALLBACK_VERSION
        }

        private fun extractVersionFromName(raw: String): String? {
            val base = raw.trim().replace(ARCHIVE_EXT_REGEX, "")
            val matches = EMBEDDED_VERSION_REGEX.findAll(base)
                .map { it.groupValues[1] }
                .filter { it.any(Char::isDigit) }
                .toList()
            return matches.firstOrNull { it.contains('.') || it.any(Char::isLetter) }
                ?: matches.firstOrNull()
        }

        internal fun normalizeVersionToken(raw: String): String {
            var token = raw.trim()
            if (token.isEmpty()) return ""
            token = token.replace(Regex("^(?:ver|v)(?=\\d)", RegexOption.IGNORE_CASE), "")
            val compactMatch = Regex("^0(\\d{2,}[a-zA-Z0-9]*)$").matchEntire(token)
            if (compactMatch != null) {
                token = "0.${compactMatch.groupValues[1]}"
            }
            return sanitizePathSegment(token, "")
        }

        fun sanitizePathSegment(raw: String, fallback: String): String {
            val cleaned = raw.trim()
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
                .replace(Regex("_+"), "_")
                .trim('.', '_', '-')
            if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") return fallback
            return cleaned
        }
    }
}
