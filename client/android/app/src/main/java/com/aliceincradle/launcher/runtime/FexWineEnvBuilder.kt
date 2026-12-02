package com.aliceincradle.launcher.runtime

import com.aliceincradle.launcher.capability.ProotExecutables
import com.aliceincradle.launcher.capability.StoragePathProvider
import com.aliceincradle.launcher.data.SettingsManager
import com.aliceincradle.launcher.logging.AppLogger
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

class FexWineEnvException(
    val code: String,
    message: String,
    cause: Throwable? = null
) : IOException(message, cause)

enum class MissingFexRootFsPolicy {
    SKIP_AND_WARN,
    FAIL_FAST
}

enum class FexRootFsStatus {
    INJECTED,
    SKIPPED_MISSING_OR_EMPTY
}

/**
 * Soft-coded FEX + Wine + DXVK runtime configuration aligned with AICP R5 `internal/config`.
 * Zero hardcoded absolute paths: relative paths resolve against app sandbox directories.
 */
data class FexWineRuntimeConfig(
    val targetExecutableCandidates: List<String> = DEFAULT_TARGET_EXECUTABLES,
    val fexRootFsOverride: String? = null,
    val missingFexRootFsPolicy: MissingFexRootFsPolicy = MissingFexRootFsPolicy.SKIP_AND_WARN,
    val fexTsoEnabled: String = DEFAULT_FEX_TSO_ENABLED,
    val fexX87ReducedPrecision: String = DEFAULT_FEX_X87_REDUCED_PRECISION,
    val wineDebug: String = DEFAULT_WINE_DEBUG,
    val dxvkHud: String = DEFAULT_DXVK_HUD,
    val wineDllOverrides: String = DEFAULT_WINE_DLL_OVERRIDES,
    val dxvkDllNames: List<String> = DEFAULT_DXVK_DLLS,
    val requireDxvk: Boolean = false,
    val extraEnv: Map<String, String> = emptyMap()
) {
    companion object {
        val DEFAULT_TARGET_EXECUTABLES = listOf("stub.exe", "AliceInCradle.exe")
        const val DEFAULT_FEX_TSO_ENABLED = "1"
        const val DEFAULT_FEX_X87_REDUCED_PRECISION = "1"
        const val DEFAULT_WINE_DEBUG = "err+all,fixme-all"
        val LEGACY_DEFAULT_WINE_DEBUG_VALUES: Set<String> = setOf(
            "err+all,fixme-all,+server,+msg",
            "err+all,fixme-all,+x11drv",
            "err+all,fixme-all,+x11drv,+loaddll",
            "err+all,fixme-all,+explorer,+winstation",
            "err+all,fixme-all,+winstation,+win",
            "err+all,fixme-all,+winstation",
            "err+all,fixme-all,+seh,+loaddll",
            "err+all,fixme-all,+seh,+sysparams,+driver,+winstation",
            "err+all,fixme-all,+seh,+relay"
        )

        fun isLegacyDefaultWineDebug(raw: String?): Boolean {
            val trimmed = raw?.trim().orEmpty()
            return trimmed.isEmpty() || trimmed in LEGACY_DEFAULT_WINE_DEBUG_VALUES
        }
        const val DEFAULT_DXVK_HUD = "fps"
        const val DEFAULT_WINE_DLL_OVERRIDES = "d3d11,dxgi=n,b;winepulse.drv,winealsa.drv=d"
        val DEFAULT_DXVK_DLLS = listOf("d3d11.dll", "dxgi.dll")
        private const val TAG = "AICL_RUNTIME_CFG"

        fun loadFromFile(configFile: File): FexWineRuntimeConfig {
            if (!configFile.isFile) return FexWineRuntimeConfig()
            return try {
                val obj = JSONObject(configFile.readText(StandardCharsets.UTF_8))
                val targets = readStringList(obj.optJSONArray("targetExecutableCandidates"))
                    .ifEmpty { DEFAULT_TARGET_EXECUTABLES }
                val dxvkDlls = readStringList(obj.optJSONArray("dxvkDllNames"))
                    .ifEmpty { DEFAULT_DXVK_DLLS }
                val policy = when (obj.optString("missingFexRootFsPolicy").uppercase(Locale.ROOT)) {
                    "FAIL_FAST" -> MissingFexRootFsPolicy.FAIL_FAST
                    else -> MissingFexRootFsPolicy.SKIP_AND_WARN
                }
                val extra = LinkedHashMap<String, String>()
                val envObj = obj.optJSONObject("env")
                if (envObj != null) {
                    val keys = envObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val v = envObj.optString(k, "")
                        if (k.isNotBlank() && v.isNotBlank()) {
                            extra[k] = v
                        }
                    }
                }
                FexWineRuntimeConfig(
                    targetExecutableCandidates = targets,
                    fexRootFsOverride = obj.optString("fexRootfs", "").trim().takeIf { it.isNotEmpty() },
                    missingFexRootFsPolicy = policy,
                    fexTsoEnabled = obj.optString("fexTsoEnabled", DEFAULT_FEX_TSO_ENABLED)
                        .trim()
                        .ifEmpty { DEFAULT_FEX_TSO_ENABLED },
                    fexX87ReducedPrecision = obj.optString(
                        "fexX87ReducedPrecision",
                        DEFAULT_FEX_X87_REDUCED_PRECISION
                    ).trim().ifEmpty { DEFAULT_FEX_X87_REDUCED_PRECISION },
                    wineDebug = obj.optString("wineDebug", DEFAULT_WINE_DEBUG)
                        .trim()
                        .ifEmpty { DEFAULT_WINE_DEBUG },
                    dxvkHud = obj.optString("dxvkHud", DEFAULT_DXVK_HUD)
                        .trim()
                        .ifEmpty { DEFAULT_DXVK_HUD },
                    wineDllOverrides = obj.optString("wineDllOverrides", DEFAULT_WINE_DLL_OVERRIDES)
                        .trim()
                        .ifEmpty { DEFAULT_WINE_DLL_OVERRIDES },
                    dxvkDllNames = dxvkDlls,
                    requireDxvk = obj.optBoolean("requireDxvk", false),
                    extraEnv = extra
                )
            } catch (t: Throwable) {
                AppLogger.w(TAG, "Failed parsing ${configFile.name}; falling back to defaults", t)
                FexWineRuntimeConfig()
            }
        }

        private fun readStringList(array: JSONArray?): List<String> {
            if (array == null) return emptyList()
            val list = ArrayList<String>(array.length())
            for (i in 0 until array.length()) {
                val item = array.optString(i, "").trim()
                if (item.isNotEmpty()) list.add(item)
            }
            return list
        }
    }
}

data class ProotBindMapping(
    val relativeSource: String,
    val guestTarget: String,
    val category: String = "core"
)

data class MiniLibsManifest(
    val schemaVersion: Int = 3,
    val miniLibsVersion: String = "r8h28-turnip-lvp-vulkan-trixie",
    val archiveAssetPath: String = StoragePathProvider.MINI_LIBS_ASSET_ARCHIVE_PATH,
    val archiveSha256: String = "",
    val guestMiniLibsDir: String = ProotGuestLayoutConfig.DEFAULT_GUEST_MINI_LIBS_DIR,
    val guestVkIcdPath: String = ProotGuestLayoutConfig.DEFAULT_GUEST_VK_ICD_PATH,
    val guestXvfbBinPath: String = ProotGuestLayoutConfig.DEFAULT_GUEST_XVFB_BIN_PATH,
    val guestLibBindMappings: List<ProotBindMapping> = ProotGuestLayoutConfig.DEFAULT_LIB_BIND_MAPPINGS
) {
    companion object {
        private const val TAG = "AICL_MINI_LIBS_MANIFEST"

        fun load(
            overrideFile: File?,
            assetOpener: ((String) -> InputStream?)? = null
        ): MiniLibsManifest {
            if (overrideFile != null && overrideFile.isFile) {
                parseOrNull(overrideFile.readText(StandardCharsets.UTF_8))?.let { return it }
            }
            val bundledJson = kotlin.runCatching {
                assetOpener?.invoke(StoragePathProvider.MINI_LIBS_ASSET_MANIFEST_PATH)?.use { stream ->
                    stream.readBytes().toString(StandardCharsets.UTF_8)
                }
            }.getOrNull()
            if (!bundledJson.isNullOrBlank()) {
                parseOrNull(bundledJson)?.let { return it }
            }
            return MiniLibsManifest()
        }

        fun parseOrNull(rawJson: String): MiniLibsManifest? = try {
            val root = JSONObject(rawJson)
            val mappingsArray = root.optJSONArray("guestLibBindMappings")
            val mappings = mutableListOf<ProotBindMapping>()
            if (mappingsArray != null) {
                for (i in 0 until mappingsArray.length()) {
                    val item = mappingsArray.optJSONObject(i) ?: continue
                    val rel = item.optString("relativeSource", "").trim()
                    val guest = item.optString("guestTarget", "").trim()
                    val category = item.optString("category", "core").trim().ifEmpty { "core" }
                    if (rel.isNotEmpty() && guest.startsWith("/")) {
                        mappings += ProotBindMapping(
                            relativeSource = rel,
                            guestTarget = guest,
                            category = category
                        )
                    }
                }
            }
            MiniLibsManifest(
                schemaVersion = root.optInt("schemaVersion", 3),
                miniLibsVersion = root.optString("miniLibsVersion", "r8h28-turnip-lvp-vulkan-trixie")
                    .trim()
                    .ifEmpty { "r8h28-turnip-lvp-vulkan-trixie" },
                archiveAssetPath = root.optString("archiveAssetPath", StoragePathProvider.MINI_LIBS_ASSET_ARCHIVE_PATH)
                    .trim()
                    .ifEmpty { StoragePathProvider.MINI_LIBS_ASSET_ARCHIVE_PATH },
                archiveSha256 = root.optString("archiveSha256", "").trim(),
                guestMiniLibsDir = root.optString("guestMiniLibsDir", ProotGuestLayoutConfig.DEFAULT_GUEST_MINI_LIBS_DIR)
                    .trim()
                    .ifEmpty { ProotGuestLayoutConfig.DEFAULT_GUEST_MINI_LIBS_DIR },
                guestVkIcdPath = root.optString("guestVkIcdPath", ProotGuestLayoutConfig.DEFAULT_GUEST_VK_ICD_PATH)
                    .trim()
                    .ifEmpty { ProotGuestLayoutConfig.DEFAULT_GUEST_VK_ICD_PATH },
                guestXvfbBinPath = root.optString("guestXvfbBinPath", ProotGuestLayoutConfig.DEFAULT_GUEST_XVFB_BIN_PATH)
                    .trim()
                    .ifEmpty { ProotGuestLayoutConfig.DEFAULT_GUEST_XVFB_BIN_PATH },
                guestLibBindMappings = mappings.ifEmpty { ProotGuestLayoutConfig.DEFAULT_LIB_BIND_MAPPINGS }
            )
        } catch (t: Throwable) {
            AppLogger.w(TAG, "Failed parsing mini-libs manifest; falling back to defaults", t)
            null
        }
    }
}

data class ProotGuestLayoutConfig(
    val guestRoot: String = "/",
    val guestWineBinPath: String = "/usr/bin/wine",
    val guestWine64BinPath: String = "/usr/bin/wine64",
    val guestWineLoaderPath: String = "/wine/bin/wine",
    val guestWineserverBinPath: String = "/wine/bin/wineserver",
    val guestWineRootDir: String = "/wine",
    val guestWineShareDir: String = "/usr/share/wine",
    val guestWinePrefixDir: String = "/root/.wine",
    val guestGameDir: String = "/game",
    val guestTmpDir: String = "/tmp",
    val guestHomeDir: String = "/root",
    val guestMiniLibsDir: String = DEFAULT_GUEST_MINI_LIBS_DIR,
    val guestVkIcdPath: String = DEFAULT_GUEST_VK_ICD_PATH,
    val guestXvfbBinPath: String = DEFAULT_GUEST_XVFB_BIN_PATH,
    val guestXkbDir: String = DEFAULT_GUEST_XKB_DIR,
    val guestXkbVarDir: String = DEFAULT_GUEST_XKB_VAR_DIR,
    val guestShmDir: String = DEFAULT_GUEST_SHM_DIR,
    val guestXvfbScreenFileName: String = DEFAULT_XVFB_SCREEN_FILE_NAME,
    val guestDisplay: String = DEFAULT_GUEST_DISPLAY,
    val guestDynamicLinkerPath: String = DEFAULT_GUEST_DYNAMIC_LINKER_PATH,
    val guestLinkerLibraryPath: String = DEFAULT_GUEST_LINKER_LIBRARY_PATH,
    val guestLibBindMappings: List<ProotBindMapping> = DEFAULT_LIB_BIND_MAPPINGS,
    val guestDefaultPath: String = "/wine/bin:/usr/bin:/bin"
) {
    companion object {
        const val DEFAULT_GUEST_MINI_LIBS_DIR = "/usr/lib/mini-libs"
        const val DEFAULT_GUEST_VK_ICD_PATH = "/usr/share/vulkan/icd.d/freedreno_icd.aarch64.json"
        const val DEFAULT_GUEST_LVP_VK_ICD_PATH = "/usr/share/vulkan/icd.d/lvp_icd.aarch64.json"
        const val DEFAULT_GUEST_XVFB_BIN_PATH = "/usr/bin/Xvfb"
        const val DEFAULT_GUEST_XKB_DIR = "/usr/share/X11/xkb"
        const val DEFAULT_GUEST_XKB_VAR_DIR = "/var/lib/xkb"
        const val DEFAULT_GUEST_SHM_DIR = "/dev/shm"
        const val DEFAULT_XVFB_SCREEN_FILE_NAME = "Xvfb_screen0"
        const val DEFAULT_GUEST_DISPLAY = ":0"
        const val DEFAULT_GUEST_DYNAMIC_LINKER_PATH = "/lib/ld-linux-aarch64.so.1"
        const val DEFAULT_GUEST_LINKER_LIBRARY_PATH = "/usr/lib:/usr/lib/mini-libs:/wine/lib"

        val DEFAULT_LINKER_AND_GLIBC_BIND_MAPPINGS = listOf(
            ProotBindMapping("lib/ld-linux-aarch64.so.1", "/lib/ld-linux-aarch64.so.1", "linker"),
            ProotBindMapping("lib/ld-linux-aarch64.so.1", "/usr/lib/ld-linux-aarch64.so.1", "linker"),
            ProotBindMapping("lib/libc.so.6", "/lib/libc.so.6", "glibc"),
            ProotBindMapping("lib/libc.so.6", "/usr/lib/libc.so.6", "glibc"),
            ProotBindMapping("lib/libm.so.6", "/lib/libm.so.6", "glibc"),
            ProotBindMapping("lib/libm.so.6", "/usr/lib/libm.so.6", "glibc"),
            ProotBindMapping("lib/libdl.so.2", "/lib/libdl.so.2", "glibc"),
            ProotBindMapping("lib/libdl.so.2", "/usr/lib/libdl.so.2", "glibc"),
            ProotBindMapping("lib/libpthread.so.0", "/lib/libpthread.so.0", "glibc"),
            ProotBindMapping("lib/libpthread.so.0", "/usr/lib/libpthread.so.0", "glibc"),
            ProotBindMapping("lib/librt.so.1", "/lib/librt.so.1", "glibc"),
            ProotBindMapping("lib/librt.so.1", "/usr/lib/librt.so.1", "glibc"),
            ProotBindMapping("lib/libresolv.so.2", "/lib/libresolv.so.2", "glibc"),
            ProotBindMapping("lib/libresolv.so.2", "/usr/lib/libresolv.so.2", "glibc"),
            ProotBindMapping("lib/libgcc_s.so.1", "/lib/libgcc_s.so.1", "glibc"),
            ProotBindMapping("lib/libgcc_s.so.1", "/usr/lib/libgcc_s.so.1", "glibc"),
            ProotBindMapping("lib/libstdc++.so.6", "/lib/libstdc++.so.6", "glibc"),
            ProotBindMapping("lib/libstdc++.so.6", "/usr/lib/libstdc++.so.6", "glibc")
        )

        val DEFAULT_LIB_BIND_MAPPINGS = DEFAULT_LINKER_AND_GLIBC_BIND_MAPPINGS + listOf(
            ProotBindMapping(relativeSource = "lib", guestTarget = DEFAULT_GUEST_MINI_LIBS_DIR, category = "core"),
            ProotBindMapping(relativeSource = "bin/Xvfb", guestTarget = DEFAULT_GUEST_XVFB_BIN_PATH, category = "x11"),
            ProotBindMapping(relativeSource = "bin/xkbcomp", guestTarget = "/usr/bin/xkbcomp", category = "x11"),
            ProotBindMapping(relativeSource = "bin/sh", guestTarget = "/bin/sh", category = "x11"),
            ProotBindMapping(relativeSource = "share/X11", guestTarget = "/usr/share/X11", category = "x11"),
            ProotBindMapping(relativeSource = "etc/fonts/fonts.conf", guestTarget = "/etc/fonts/fonts.conf", category = "fonts"),
            ProotBindMapping(
                relativeSource = "share/vulkan/icd.d/freedreno_icd.aarch64.json",
                guestTarget = DEFAULT_GUEST_VK_ICD_PATH,
                category = "vulkan"
            ),
            ProotBindMapping(
                relativeSource = "share/vulkan/icd.d/lvp_icd.aarch64.json",
                guestTarget = DEFAULT_GUEST_LVP_VK_ICD_PATH,
                category = "vulkan"
            )
        )
    }
}

data class BuiltRuntimeEnv(
    val env: Map<String, String>,
    val warnings: List<String>,
    val fexRootFsStatus: FexRootFsStatus,
    val resolvedFexRootFs: File?,
    val prootEnabled: Boolean = false
)

/**
 * Builds explicit, soft-coded FEX + Wine + DXVK environment variables with strict
 * non-empty `FEX_ROOTFS` validation, isolated writable `WINEPREFIX` enforcement, and
 * optional `proot` guest-view path mapping (`PROOT_TMP_DIR`, `PROOT_LOADER`, `WINEPREFIX=/root/.wine`).
 */
object FexWineEnvBuilder {
    private val ROOTFS_IMAGE_EXTENSIONS = setOf("sqsh", "ero", "img", "squashfs")
    private val METADATA_ONLY_NAMES = setOf("rootfs_links.json", "build_metadata.json", "readme.md")
    private val PROOT_STRIPPED_HOST_ENV_KEYS = setOf(
        "BOOTCLASSPATH",
        "DEX2OATBOOTCLASSPATH",
        "SYSTEMSERVERCLASSPATH",
        "STANDALONE_SYSTEMSERVER_JARS"
    )
    private val PROOT_STRIPPED_HOST_ENV_PREFIXES = listOf("ANDROID_SOCKET_")

    private fun isStrippedProotHostEnvKey(key: String): Boolean =
        key in PROOT_STRIPPED_HOST_ENV_KEYS ||
            PROOT_STRIPPED_HOST_ENV_PREFIXES.any { prefix -> key.startsWith(prefix) }

    fun build(
        wineLayout: WineRuntimeLayout,
        depsDir: File,
        depsFexDir: File,
        winePrefixDir: File,
        gameRootDir: File,
        config: FexWineRuntimeConfig = FexWineRuntimeConfig(),
        baseEnv: Map<String, String> = System.getenv(),
        envOverrides: Map<String, String> = emptyMap(),
        prootExecutables: ProotExecutables? = null,
        prootTmpDir: File? = null,
        miniLibsDir: File? = null,
        guestLayout: ProotGuestLayoutConfig = ProotGuestLayoutConfig(),
        settingsManager: SettingsManager? = SettingsManager.globalInstance
    ): BuiltRuntimeEnv {
        validateWritableIsolatedWinePrefix(winePrefixDir, gameRootDir)

        val useProot = prootExecutables != null && prootExecutables.isAvailable
        val warnings = mutableListOf<String>()
        val result = LinkedHashMap<String, String>()
        // Preserve essential parent environment keys while dropping stale/empty FEX_ROOTFS and host LD_PRELOAD.
        // When proot is enabled, also drop LD_LIBRARY_PATH and irrelevant Android host variables
        // (BOOTCLASSPATH, DEX2OATBOOTCLASSPATH, SYSTEMSERVERCLASSPATH, STANDALONE_SYSTEMSERVER_JARS, ANDROID_SOCKET_*).
        for ((k, v) in baseEnv) {
            if (k == "FEX_ROOTFS" || k == "LD_PRELOAD") continue
            if (useProot && (k == "LD_LIBRARY_PATH" || isStrippedProotHostEnvKey(k))) continue
            result[k] = v
        }

        // 1. Explicit Wine prefix, loader/server mapping, precision & DXVK DLL overrides
        if (useProot) {
            val resolvedTmpDir = prootTmpDir
                ?: throw FexWineEnvException("PROOT_TMP_DIR_REQUIRED", "启用 proot 时必须提供可写 PROOT_TMP_DIR")
            if (!resolvedTmpDir.exists() && !resolvedTmpDir.mkdirs()) {
                throw FexWineEnvException("PROOT_TMP_DIR_CREATE_FAILED", "无法创建 PROOT_TMP_DIR: ${resolvedTmpDir.absolutePath}")
            }
            if (!resolvedTmpDir.isDirectory || !resolvedTmpDir.canWrite()) {
                throw FexWineEnvException("PROOT_TMP_DIR_NOT_WRITABLE", "PROOT_TMP_DIR 不可写: ${resolvedTmpDir.absolutePath}")
            }
            result["PROOT_TMP_DIR"] = resolvedTmpDir.canonicalFile.absolutePath
            result["TMPDIR"] = guestLayout.guestTmpDir
            result["HOME"] = guestLayout.guestHomeDir
            prootExecutables!!.loader?.takeIf { it.isFile && it.canExecute() }?.let { loader ->
                result["PROOT_LOADER"] = loader.canonicalFile.absolutePath
            }
            prootExecutables.loader32?.takeIf { it.isFile && it.canExecute() }?.let { loader32 ->
                result["PROOT_LOADER_32"] = loader32.canonicalFile.absolutePath
            }
            result["WINEPREFIX"] = guestLayout.guestWinePrefixDir
            result["WINELOADER"] = guestLayout.guestWineLoaderPath
            result["WINESERVER"] = guestLayout.guestWineserverBinPath
            result["DISPLAY"] = guestLayout.guestDisplay
            result["VK_ICD_FILENAMES"] = guestLayout.guestVkIcdPath
        } else {
            result["WINEPREFIX"] = winePrefixDir.canonicalFile.absolutePath
            result["WINELOADER"] = wineLayout.wineBinary.canonicalFile.absolutePath
            wineLayout.wineserverBinary?.takeIf { it.isFile }?.let { srv ->
                result["WINESERVER"] = srv.canonicalFile.absolutePath
            }
        }
        result["FEX_TSOENABLED"] = config.fexTsoEnabled
        result["FEX_X87REDUCEDPRECISION"] = config.fexX87ReducedPrecision
        result["WINEDEBUG"] = config.wineDebug
        result["DXVK_HUD"] = config.dxvkHud
        result["WINEDLLOVERRIDES"] = config.wineDllOverrides

        // 2. PATH / LD_LIBRARY_PATH / WINEDLLPATH mapped from proot guest view or host paths
        if (useProot) {
            // Tighten guest PATH strictly to guest bin directories (exclude Android /system/bin)
            result["PATH"] = guestLayout.guestDefaultPath
        } else {
            val pathDirs = buildList {
                wineLayout.wineBinary.parentFile?.takeIf { it.isDirectory }?.let { add(it.canonicalFile.absolutePath) }
                File(wineLayout.runtimeRoot, "bin").takeIf { it.isDirectory }?.let { add(it.canonicalFile.absolutePath) }
            }.distinct()
            if (pathDirs.isNotEmpty()) {
                result["PATH"] = prependPathList(pathDirs.joinToString(File.pathSeparator), result["PATH"])
            }
        }
        // Under proot, NEVER export glibc LD_LIBRARY_PATH on the host ProcessBuilder env (protects Bionic libproot.so);
        // instead, LD_LIBRARY_PATH is exported strictly inside the guest via `/bin/sh -c`.
        if (!useProot) {
            val libDirs = buildList {
                if (miniLibsDir != null && miniLibsDir.isDirectory) {
                    File(miniLibsDir, "lib").takeIf { it.isDirectory }?.let { add(it.canonicalFile.absolutePath) }
                    File(miniLibsDir, "lib/pulseaudio").takeIf { it.isDirectory }?.let { add(it.canonicalFile.absolutePath) }
                }
                wineLayout.libDir?.takeIf { it.isDirectory }?.let { add(it.canonicalFile.absolutePath) }
                File(wineLayout.runtimeRoot, "lib").takeIf { it.isDirectory }?.let { add(it.canonicalFile.absolutePath) }
                File(wineLayout.runtimeRoot, "lib64").takeIf { it.isDirectory }?.let { add(it.canonicalFile.absolutePath) }
                if (wineLayout.usedNativeLibraryCarrier) {
                    wineLayout.wineBinary.parentFile?.takeIf { it.isDirectory }?.let { add(it.canonicalFile.absolutePath) }
                }
            }.distinct()
            if (libDirs.isNotEmpty()) {
                result["LD_LIBRARY_PATH"] = prependPathList(libDirs.joinToString(File.pathSeparator), result["LD_LIBRARY_PATH"])
            }
        } else {
            result.remove("LD_LIBRARY_PATH")
        }
        if (useProot) {
            result["WINEDLLPATH"] = "${guestLayout.guestWineRootDir}/lib/wine/aarch64-windows:${guestLayout.guestWineRootDir}/lib/wine"
            result["WINEDATADIR"] = "${guestLayout.guestWineRootDir}/share/wine"
        } else {
            val dllDirs = buildList {
                wineLayout.arm64ecFexDll?.parentFile?.takeIf { it.isDirectory }?.let { add(it.canonicalFile.absolutePath) }
                wineLayout.wow64FexDll?.parentFile?.takeIf { it.isDirectory }?.let { add(it.canonicalFile.absolutePath) }
                File(wineLayout.runtimeRoot, "lib/wine").takeIf { it.isDirectory }?.let { add(it.canonicalFile.absolutePath) }
            }.distinct()
            if (dllDirs.isNotEmpty()) {
                result["WINEDLLPATH"] = prependPathList(dllDirs.joinToString(File.pathSeparator), result["WINEDLLPATH"])
            }
        }

        // 3. Apply soft-coded extraEnv, live SettingsManager overrides, & caller overrides
        for ((k, v) in config.extraEnv) {
            if (k.isNotBlank() && k != "FEX_ROOTFS" && k != "LD_PRELOAD") {
                if (k == "WINEDEBUG" && FexWineRuntimeConfig.isLegacyDefaultWineDebug(v)) continue
                result[k] = v
            }
        }
        val liveSettings = settingsManager?.current
        if (liveSettings != null) {
            val effectiveSettingsEnv = liveSettings.toEffectiveEnvMap()
            for ((k, v) in effectiveSettingsEnv) {
                if (k.isNotBlank() && k != "FEX_ROOTFS" && k != "LD_PRELOAD" && k !in SettingsManager.PROTECTED_ENV_KEYS) {
                    if (k == "WINEDEBUG" && FexWineRuntimeConfig.isLegacyDefaultWineDebug(v)) continue
                    result[k] = v
                }
            }
            if (!liveSettings.showDxvkHud && !effectiveSettingsEnv.containsKey("DXVK_HUD")) {
                result.remove("DXVK_HUD")
            }
        }
        for ((k, v) in envOverrides) {
            if (k.isNotBlank() && k != "FEX_ROOTFS" && k != "LD_PRELOAD") {
                if (useProot && k == "LD_LIBRARY_PATH") continue
                result[k] = v
            }
        }
        val explicitCallerWineDebug = envOverrides["WINEDEBUG"]?.trim()?.takeIf { it.isNotEmpty() }
        if (explicitCallerWineDebug == null && FexWineRuntimeConfig.isLegacyDefaultWineDebug(result["WINEDEBUG"])) {
            result["WINEDEBUG"] = FexWineRuntimeConfig.DEFAULT_WINE_DEBUG
        }
        result.remove("LD_PRELOAD")
        if (useProot) {
            result.remove("LD_LIBRARY_PATH")
            if (envOverrides["WINEDLLPATH"].isNullOrBlank()) {
                result["WINEDLLPATH"] = "${guestLayout.guestWineRootDir}/lib/wine/aarch64-windows:${guestLayout.guestWineRootDir}/lib/wine"
            }
            if (envOverrides["WINEDATADIR"].isNullOrBlank()) {
                result["WINEDATADIR"] = "${guestLayout.guestWineRootDir}/share/wine"
            }
        }

        // 4. Strict FEX_ROOTFS existence & non-empty validation
        val explicitFexOverride = envOverrides["FEX_ROOTFS"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: config.extraEnv["FEX_ROOTFS"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: config.fexRootFsOverride?.trim()?.takeIf { it.isNotEmpty() }

        val validRootFs = resolveValidFexRootFs(
            explicitOverride = explicitFexOverride,
            depsDir = depsDir,
            depsFexDir = depsFexDir
        )

        val fexStatus = if (validRootFs != null) {
            result["FEX_ROOTFS"] = validRootFs.canonicalFile.absolutePath
            FexRootFsStatus.INJECTED
        } else {
            val detail = if (explicitFexOverride != null) {
                "配置的 FEX_ROOTFS 路径无效或为空目录: $explicitFexOverride"
            } else {
                "deps/fex (${depsFexDir.absolutePath}) 未检测到有效非空 RootFS（已忽略仅含元数据索引或空目录）"
            }
            when (config.missingFexRootFsPolicy) {
                MissingFexRootFsPolicy.FAIL_FAST -> {
                    throw FexWineEnvException("FEX_ROOTFS_UNAVAILABLE", detail)
                }
                MissingFexRootFsPolicy.SKIP_AND_WARN -> {
                    result.remove("FEX_ROOTFS")
                    warnings += "[WARN] $detail；已安全跳过注入 FEX_ROOTFS（保留 ARM64EC/WoW64 模式）"
                    FexRootFsStatus.SKIPPED_MISSING_OR_EMPTY
                }
            }
        }

        return BuiltRuntimeEnv(
            env = result,
            warnings = warnings,
            fexRootFsStatus = fexStatus,
            resolvedFexRootFs = validRootFs,
            prootEnabled = useProot
        )
    }

    /**
     * Resolves and validates a real, non-empty FEX RootFS target (SquashFS/EROFS image or non-empty directory).
     * Returns null when absent, empty, or containing only metadata index files like `RootFS_links.json`.
     */
    fun resolveValidFexRootFs(
        explicitOverride: String?,
        depsDir: File,
        depsFexDir: File
    ): File? {
        if (!explicitOverride.isNullOrBlank()) {
            val raw = File(explicitOverride)
            val resolved = if (raw.isAbsolute) raw else File(depsDir, explicitOverride)
            return resolved.takeIf { isValidNonEmptyRootFs(it) }
        }
        if (!depsFexDir.isDirectory) return null
        val children = depsFexDir.listFiles() ?: return null

        // Priority 1: Non-empty SquashFS / EROFS / image file directly inside deps/fex
        val imageFile = children
            .filter { file ->
                file.isFile &&
                    file.length() > 0L &&
                    file.extension.lowercase(Locale.ROOT) in ROOTFS_IMAGE_EXTENSIONS
            }
            .sortedByDescending { it.lastModified() }
            .firstOrNull()
        if (imageFile != null) return imageFile

        // Priority 2: Extracted rootfs subdirectory (must be non-empty)
        val subDirs = children
            .filter { it.isDirectory && !it.name.startsWith(".") }
            .sortedBy { it.name }
        // If deps/fex itself looks like a rootfs (contains usr/ or etc/ or lib/), return deps/fex
        val rootFsMarkers = setOf("usr", "lib", "lib64", "etc", "bin")
        if (subDirs.any { it.name.lowercase(Locale.ROOT) in rootFsMarkers && hasRealContent(it) }) {
            return depsFexDir
        }
        // Otherwise check if any child directory is a non-empty rootfs folder
        val nonEmptySubDir = subDirs.firstOrNull { hasRealContent(it) }
        if (nonEmptySubDir != null) return nonEmptySubDir

        return null
    }

    internal fun isValidNonEmptyRootFs(candidate: File): Boolean {
        if (!candidate.exists()) return false
        if (candidate.isFile) {
            val lowerName = candidate.name.lowercase(Locale.ROOT)
            if (lowerName in METADATA_ONLY_NAMES || lowerName.endsWith(".json")) {
                return false
            }
            return candidate.length() > 0L
        }
        if (candidate.isDirectory) {
            return hasRealContent(candidate)
        }
        return false
    }

    private fun hasRealContent(dir: File): Boolean {
        val entries = dir.listFiles() ?: return false
        return entries.any { entry ->
            val lower = entry.name.lowercase(Locale.ROOT)
            if (lower.startsWith(".") || lower in METADATA_ONLY_NAMES) {
                false
            } else if (entry.isFile) {
                entry.length() > 0L && !lower.endsWith(".json")
            } else if (entry.isDirectory) {
                hasRealContent(entry)
            } else {
                false
            }
        }
    }

    private fun validateWritableIsolatedWinePrefix(winePrefixDir: File, gameRootDir: File) {
        if (!winePrefixDir.exists() && !winePrefixDir.mkdirs()) {
            throw FexWineEnvException(
                code = "WINEPREFIX_CREATE_FAILED",
                message = "无法创建独立可写 WINEPREFIX 目录: ${winePrefixDir.absolutePath}"
            )
        }
        if (!winePrefixDir.isDirectory || !winePrefixDir.canRead() || !winePrefixDir.canWrite()) {
            throw FexWineEnvException(
                code = "WINEPREFIX_NOT_WRITABLE",
                message = "WINEPREFIX 目录不可读写: ${winePrefixDir.absolutePath}"
            )
        }
        val prefixPath = winePrefixDir.canonicalFile.path.trimEnd(File.separatorChar)
        val gamePath = gameRootDir.canonicalFile.path.trimEnd(File.separatorChar)
        if (prefixPath == gamePath ||
            prefixPath.startsWith(gamePath + File.separatorChar) ||
            gamePath.startsWith(prefixPath + File.separatorChar)
        ) {
            throw FexWineEnvException(
                code = "WINEPREFIX_OVERLAPS_GAME_DIR",
                message = "WINEPREFIX ($prefixPath) 不得与游戏本体目录 ($gamePath) 重叠"
            )
        }
    }

    private fun prependPathList(prefix: String, existing: String?): String {
        val parts = ArrayList<String>()
        prefix.split(File.pathSeparator).filter { it.isNotBlank() }.forEach { parts.add(it) }
        existing?.split(File.pathSeparator)?.filter { it.isNotBlank() }?.forEach { item ->
            if (item !in parts) parts.add(item)
        }
        return parts.joinToString(File.pathSeparator)
    }
}
