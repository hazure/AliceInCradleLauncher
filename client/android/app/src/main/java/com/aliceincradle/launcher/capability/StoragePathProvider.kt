package com.aliceincradle.launcher.capability

import android.content.Context
import java.io.File
import java.io.IOException
import java.io.InputStream

enum class AicpBinarySource {
    NATIVE_LIB,
    FILES_FALLBACK,
    MISSING
}

data class AicpBinaryResolution(
    val file: File?,
    val source: AicpBinarySource,
    val diagnostic: String
)

data class NativeWineExecutables(
    val wine: File?,
    val wine64: File?,
    val wineserver: File?
) {
    val preferredWine: File? get() = wine ?: wine64
}

data class ProotExecutables(
    val proot: File?,
    val loader: File?,
    val loader32: File?
) {
    val isAvailable: Boolean get() = proot != null && proot.isFile && proot.canExecute()
}

/** Resolves every component, mod, and game-storage path from sandbox roots; nothing is hardcoded. */
class StoragePathProvider(
    private val filesDirProvider: () -> File,
    private val cacheDirProvider: () -> File,
    private val externalFilesDirProvider: () -> File? = { null },
    private val nativeLibraryDirProvider: () -> File? = { null },
    private val assetOpener: ((String) -> InputStream?)? = null,
    private val assetLister: ((String) -> List<String>)? = null
) {
    constructor(context: Context) : this(
        filesDirProvider = { context.applicationContext.filesDir },
        cacheDirProvider = { context.applicationContext.cacheDir },
        externalFilesDirProvider = {
            kotlin.runCatching { context.applicationContext.getExternalFilesDir(null) }.getOrNull()
        },
        nativeLibraryDirProvider = {
            kotlin.runCatching {
                context.applicationContext.applicationInfo?.nativeLibraryDir
                    ?.takeIf { it.isNotBlank() }
                    ?.let(::File)
            }.getOrNull()
        },
        assetOpener = { assetPath ->
            kotlin.runCatching { context.applicationContext.assets.open(assetPath) }.getOrNull()
        },
        assetLister = { assetDir ->
            kotlin.runCatching {
                context.applicationContext.assets.list(assetDir)?.toList().orEmpty()
            }.getOrDefault(emptyList())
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
    val runtimeConfigFile: File get() = File(configDir, RUNTIME_CONFIG_NAME)
    val depsManifestFile: File get() = File(configDir, DEPS_MANIFEST_NAME)
    val miniLibsManifestFile: File get() = File(configDir, MINI_LIBS_MANIFEST_NAME)
    val modRegistryConfigFile: File get() = File(configDir, MOD_REGISTRY_CONFIG_NAME)
    val nativeLibraryDir: File? get() = nativeLibraryDirProvider()
    val depsDir: File get() = ensureReadableWritableDir(File(filesDirProvider(), DEPS_DIR), "Deps")
    val depsCacheDir: File get() = ensureReadableWritableDir(File(cacheDirProvider(), DEPS_CACHE_DIR), "DepsCache")
    val prootTmpDir: File get() = ensureReadableWritableDir(File(cacheDirProvider(), PROOT_TMP_DIR), "ProotTmp")
    val x11TmpDir: File get() = ensureReadableWritableDir(File(cacheDirProvider(), X11_TMP_DIR), "X11Tmp")
    val shmDir: File get() = ensureReadableWritableDir(File(cacheDirProvider(), SHM_DIR), "Shm")
    val dacSocketDir: File get() = ensureReadableWritableDir(File(cacheDirProvider(), DAC_SOCK_DIR), "DacSocket")
    val gameCrashLogFile: File get() = File(cacheDirProvider(), GAME_CRASH_LOG_NAME)
    val depsWineDir: File get() = File(depsDir, WINE_DIR)
    val bionicWineDir: File get() = File(depsDir, BIONIC_WINE_DIR)
    val dacLayerDir: File get() = File(depsDir, DAC_LAYER_DIR)
    val dacLayerLibraryFile: File get() = File(dacLayerDir, DAC_LAYER_LIB_NAME)
    val dacLayerManifestFile: File get() = File(dacLayerDir, DAC_LAYER_MANIFEST_NAME)
    val nativeDacLayerLibraryFile: File?
        get() = nativeLibraryDirProvider()
            ?.let { File(it, VK_LAYER_DAC_NATIVE_LIB_NAME) }
            ?.takeIf { it.isFile }
    val depsFexDir: File get() = File(depsDir, FEX_DIR)
    val depsDxvkDir: File get() = File(depsDir, DXVK_DIR)
    val runtimeRootDir: File get() = ensureReadableWritableDir(File(filesDirProvider(), RUNTIME_DIR), "Runtime")
    val wineRuntimeDir: File get() = ensureReadableWritableDir(File(runtimeRootDir, WINE_DIR), "Runtime/wine")
    val miniLibsDir: File get() = ensureReadableWritableDir(File(runtimeRootDir, MINI_LIBS_DIR), "Runtime/mini-libs")
    val winePrefixDir: File get() = ensureReadableWritableDir(File(runtimeRootDir, WINEPREFIX_DIR), "Runtime/wineprefix")
    val bionicWinePrefixDir: File get() = ensureReadableWritableDir(File(runtimeRootDir, BIONIC_WINEPREFIX_DIR), "Runtime/wineprefix_bionic")
    val bionicExtraLibsDir: File get() = ensureReadableWritableDir(File(runtimeRootDir, EXTRA_LIBS_DIR), "Runtime/extra_libs")

    val dacDisplaySocketFile: File get() = File(dacSocketDir, DAC_DISPLAY_SOCKET_NAME)
    val dacInputSocketFile: File get() = File(dacSocketDir, DAC_INPUT_SOCKET_NAME)

    fun hasValidDacLayer(): Boolean =
        (dacLayerDir.isDirectory && dacLayerLibraryFile.isFile && dacLayerManifestFile.isFile) ||
            (nativeDacLayerLibraryFile != null)

    fun dacDisplaySocketFile(sessionId: String): File {
        val shortId = sanitizePathSegment(sessionId, "def").takeLast(8)
        return File(dacSocketDir, "d_$shortId.sock")
    }

    fun dacInputSocketFile(sessionId: String): File {
        val shortId = sanitizePathSegment(sessionId, "def").takeLast(8)
        return File(dacSocketDir, "i_$shortId.sock")
    }

    fun dacSessionConfigFile(sessionId: String): File {
        val safeId = sanitizePathSegment(sessionId, "default")
        return File(dacSocketDir, "$safeId-config.json")
    }

    fun openBundledAsset(assetPath: String): InputStream? = assetOpener?.invoke(assetPath)

    fun listBundledAssets(assetDir: String): List<String> = assetLister?.invoke(assetDir).orEmpty()
    val aicpDir: File get() = ensureReadableWritableDir(File(filesDirProvider(), AICP_DIR), "AICP")
    val aicpManifestsDir: File get() = ensureReadableWritableDir(File(aicpDir, MANIFESTS_DIR), "AICP/manifests")
    val externalAicpManifestsDir: File? get() = externalFilesDirProvider()?.let { File(File(it, AICP_DIR), MANIFESTS_DIR) }
    val aicpNativeBinaryFile: File? get() = nativeLibraryDirProvider()?.let { File(it, AICP_NATIVE_LIB_NAME) }
    val aicrNativeBinaryFile: File?
        get() = nativeLibraryDirProvider()
            ?.let { File(it, AICR_NATIVE_LIB_NAME) }
            ?.takeIf { it.isFile && it.canExecute() }
    val aicpFallbackBinaryFile: File get() = File(aicpDir, AICP_BINARY_NAME)
    private val tempRoot: File get() = File(cacheDirProvider(), COMPONENTS_DIR)

    /**
     * Returns candidate directories for local `aicp/manifests/` JSON scanning in priority order:
     * external app-private directory first (user-accessible without root), then internal `filesDir`.
     */
    fun aicpManifestSearchDirs(): List<File> = buildList {
        externalAicpManifestsDir?.let(::add)
        add(aicpManifestsDir)
    }.distinctBy { kotlin.runCatching { it.canonicalPath }.getOrDefault(it.absolutePath) }

    /**
     * Read-only probe for W^X-compliant native Wine loaders packaged in `nativeLibraryDir`.
     * Never attempts writes into the system-managed read-only `nativeLibraryDir`.
     */
    fun resolveNativeWineExecutables(): NativeWineExecutables {
        val dir = nativeLibraryDir?.takeIf { it.isDirectory }
            ?: return NativeWineExecutables(wine = null, wine64 = null, wineserver = null)
        fun probe(name: String): File? =
            File(dir, name).takeIf { it.isFile && it.canExecute() }
        return NativeWineExecutables(
            wine = probe(WINE_NATIVE_LIB_NAME),
            wine64 = probe(WINE64_NATIVE_LIB_NAME),
            wineserver = probe(WINESERVER_NATIVE_LIB_NAME)
        )
    }

    /**
     * Read-only probe for W^X-compliant `libproot.so` and its companion loader ELFs in `nativeLibraryDir`.
     */
    fun resolveProotExecutables(): ProotExecutables {
        val dir = nativeLibraryDir?.takeIf { it.isDirectory }
            ?: return ProotExecutables(proot = null, loader = null, loader32 = null)
        fun probe(name: String): File? =
            File(dir, name).takeIf { it.isFile && it.canExecute() }
        return ProotExecutables(
            proot = probe(PROOT_NATIVE_LIB_NAME),
            loader = probe(PROOT_LOADER_NATIVE_LIB_NAME),
            loader32 = probe(PROOT_LOADER32_NATIVE_LIB_NAME)
        )
    }

    /**
     * Resolves the executable `aicp` binary, preferring `nativeLibraryDir/libaicp.so`
     * (Android 10+ W^X `noexec` compliant) before falling back to `files/aicp/aicp`.
     */
    fun resolveAicpBinary(): AicpBinaryResolution {
        val checked = mutableListOf<String>()
        val nativeCandidate = aicpNativeBinaryFile
        if (nativeCandidate != null) {
            if (nativeCandidate.isFile && nativeCandidate.canExecute()) {
                return AicpBinaryResolution(
                    file = nativeCandidate,
                    source = AicpBinarySource.NATIVE_LIB,
                    diagnostic = "Resolved native AICP binary: ${nativeCandidate.absolutePath}"
                )
            }
            checked += "${nativeCandidate.absolutePath} (isFile=${nativeCandidate.isFile}, canExecute=${nativeCandidate.canExecute()})"
        } else {
            checked += "<nativeLibraryDir unavailable>"
        }

        val fallbackCandidate = aicpFallbackBinaryFile
        if (fallbackCandidate.isFile) {
            if (!fallbackCandidate.canExecute()) {
                fallbackCandidate.setExecutable(true, false)
            }
            if (fallbackCandidate.canExecute()) {
                return AicpBinaryResolution(
                    file = fallbackCandidate,
                    source = AicpBinarySource.FILES_FALLBACK,
                    diagnostic = "Resolved fallback AICP binary: ${fallbackCandidate.absolutePath}"
                )
            }
        }
        checked += "${fallbackCandidate.absolutePath} (isFile=${fallbackCandidate.isFile}, canExecute=${fallbackCandidate.canExecute()})"

        return AicpBinaryResolution(
            file = null,
            source = AicpBinarySource.MISSING,
            diagnostic = "AICP binary unavailable; checked: ${checked.joinToString("; ")}"
        )
    }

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
        const val DEPS_DIR = "deps"
        const val DEPS_CACHE_DIR = "deps_cache"
        const val PROOT_TMP_DIR = "proot_tmp"
        const val X11_TMP_DIR = "x11_tmp"
        const val SHM_DIR = "shm"
        const val PROOT_NATIVE_LIB_NAME = "libproot.so"
        const val PROOT_LOADER_NATIVE_LIB_NAME = "libproot_loader.so"
        const val PROOT_LOADER32_NATIVE_LIB_NAME = "libproot_loader32.so"
        const val DEPS_MANIFEST_NAME = "deps_manifest.json"
        const val MINI_LIBS_DIR = "mini-libs"
        const val MINI_LIBS_MANIFEST_NAME = "mini_libs_manifest.json"
        const val MINI_LIBS_ASSET_ARCHIVE_PATH = "mini-libs/mini-libs.tar.gz"
        const val MINI_LIBS_ASSET_MANIFEST_PATH = "mini-libs/mini-libs-manifest.json"
        const val MOD_REGISTRY_CONFIG_NAME = "mod_registry.json"
        const val WINE_DIR = "wine"
        const val WINE_NATIVE_LIB_NAME = "libwine.so"
        const val WINE64_NATIVE_LIB_NAME = "libwine64.so"
        const val WINESERVER_NATIVE_LIB_NAME = "libwineserver.so"
        const val FEX_DIR = "fex"
        const val DXVK_DIR = "dxvk"
        const val RUNTIME_DIR = "runtime"
        const val WINEPREFIX_DIR = "wineprefix"
        const val BIONIC_WINEPREFIX_DIR = "wineprefix_bionic"
        const val EXTRA_LIBS_DIR = "extra_libs"
        const val BIONIC_EXTRA_LIBS_ASSET_DIR = "bionic_extra_libs"
        val BIONIC_EXTRA_LIB_FILES: List<String> = listOf("libbz2.so.1.0", "libxml2.so.16", "libz.so.1")
        const val RUNTIME_CONFIG_NAME = "runtime_env.json"
        const val AICP_DIR = "aicp"
        const val MANIFESTS_DIR = "manifests"
        const val AICP_NATIVE_LIB_NAME = "libaicp.so"
        const val AICR_NATIVE_LIB_NAME = "libaicr.so"
        const val BIONIC_WINE_DIR = "bionic_wine"
        const val DAC_LAYER_DIR = "dac_layer"
        const val DAC_LAYER_LIB_NAME = "libaicl_dac.so"
        const val VK_LAYER_DAC_NATIVE_LIB_NAME = "libVkLayer_aicl_dac.so"
        const val DAC_LAYER_MANIFEST_NAME = "VkLayer_aicl_dac.json"
        const val DAC_SOCK_DIR = "dac"
        const val DAC_DISPLAY_SOCKET_NAME = "display.sock"
        const val DAC_INPUT_SOCKET_NAME = "input.sock"
        const val GAME_CRASH_LOG_NAME = "game_crash.log"
        const val AICP_BINARY_NAME = "aicp"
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
