package com.aliceincradle.launcher.runtime

import com.aliceincradle.launcher.capability.ProotExecutables
import com.aliceincradle.launcher.logging.AppLogger
import java.io.File
import java.io.IOException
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
    val fexX87ReducedPrecision: String = DEFAULT_FEX_X87_REDUCED_PRECISION,
    val wineDllOverrides: String = DEFAULT_WINE_DLL_OVERRIDES,
    val dxvkDllNames: List<String> = DEFAULT_DXVK_DLLS,
    val requireDxvk: Boolean = false,
    val extraEnv: Map<String, String> = emptyMap()
) {
    companion object {
        val DEFAULT_TARGET_EXECUTABLES = listOf("stub.exe", "AliceInCradle.exe")
        const val DEFAULT_FEX_X87_REDUCED_PRECISION = "1"
        const val DEFAULT_WINE_DLL_OVERRIDES = "d3d11,dxgi=n,b"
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
                    fexX87ReducedPrecision = obj.optString(
                        "fexX87ReducedPrecision",
                        DEFAULT_FEX_X87_REDUCED_PRECISION
                    ).trim().ifEmpty { DEFAULT_FEX_X87_REDUCED_PRECISION },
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

data class ProotGuestLayoutConfig(
    val guestRoot: String = "/",
    val guestWineBinPath: String = "/usr/bin/wine",
    val guestWine64BinPath: String = "/usr/bin/wine64",
    val guestWineserverBinPath: String = "/usr/bin/wineserver",
    val guestWineRootDir: String = "/wine",
    val guestWinePrefixDir: String = "/root/.wine",
    val guestGameDir: String = "/game",
    val guestTmpDir: String = "/tmp",
    val guestHomeDir: String = "/root",
    val guestDefaultPath: String = "/usr/bin:/wine/bin:/bin:/system/bin"
)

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
        guestLayout: ProotGuestLayoutConfig = ProotGuestLayoutConfig()
    ): BuiltRuntimeEnv {
        validateWritableIsolatedWinePrefix(winePrefixDir, gameRootDir)

        val useProot = prootExecutables != null && prootExecutables.isAvailable
        val warnings = mutableListOf<String>()
        val result = LinkedHashMap<String, String>()
        // Preserve essential parent environment keys while dropping stale/empty FEX_ROOTFS.
        for ((k, v) in baseEnv) {
            if (k == "FEX_ROOTFS") continue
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
            result["WINELOADER"] = guestLayout.guestWineBinPath
            if (wineLayout.wineserverBinary != null) {
                result["WINESERVER"] = guestLayout.guestWineserverBinPath
            }
        } else {
            result["WINEPREFIX"] = winePrefixDir.canonicalFile.absolutePath
            result["WINELOADER"] = wineLayout.wineBinary.canonicalFile.absolutePath
            wineLayout.wineserverBinary?.takeIf { it.isFile }?.let { srv ->
                result["WINESERVER"] = srv.canonicalFile.absolutePath
            }
        }
        result["FEX_X87REDUCEDPRECISION"] = config.fexX87ReducedPrecision
        result["WINEDLLOVERRIDES"] = config.wineDllOverrides

        // 2. PATH / LD_LIBRARY_PATH / WINEDLLPATH mapped from proot guest view or host paths
        val pathDirs = buildList {
            if (useProot) {
                guestLayout.guestDefaultPath.split(File.pathSeparator)
                    .filter { it.isNotBlank() }
                    .forEach(::add)
            }
            wineLayout.wineBinary.parentFile?.takeIf { it.isDirectory }?.let { add(it.canonicalFile.absolutePath) }
            File(wineLayout.runtimeRoot, "bin").takeIf { it.isDirectory }?.let { add(it.canonicalFile.absolutePath) }
        }.distinct()
        if (pathDirs.isNotEmpty()) {
            result["PATH"] = prependPathList(pathDirs.joinToString(File.pathSeparator), result["PATH"])
        }
        val libDirs = buildList {
            if (useProot) {
                add("${guestLayout.guestWineRootDir}/lib")
                if (File(wineLayout.runtimeRoot, "lib64").isDirectory) {
                    add("${guestLayout.guestWineRootDir}/lib64")
                }
                if (File(wineLayout.runtimeRoot, "lib/aarch64-linux-gnu").isDirectory) {
                    add("${guestLayout.guestWineRootDir}/lib/aarch64-linux-gnu")
                }
                if (File(wineLayout.runtimeRoot, "usr/lib/aarch64-linux-gnu").isDirectory) {
                    add("${guestLayout.guestWineRootDir}/usr/lib/aarch64-linux-gnu")
                }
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
        val dllDirs = buildList {
            if (useProot) {
                add("${guestLayout.guestWineRootDir}/lib/wine")
                add("${guestLayout.guestWineRootDir}/lib/wine/aarch64-windows")
            }
            wineLayout.arm64ecFexDll?.parentFile?.takeIf { it.isDirectory }?.let { add(it.canonicalFile.absolutePath) }
            wineLayout.wow64FexDll?.parentFile?.takeIf { it.isDirectory }?.let { add(it.canonicalFile.absolutePath) }
            File(wineLayout.runtimeRoot, "lib/wine").takeIf { it.isDirectory }?.let { add(it.canonicalFile.absolutePath) }
        }.distinct()
        if (dllDirs.isNotEmpty()) {
            result["WINEDLLPATH"] = prependPathList(dllDirs.joinToString(File.pathSeparator), result["WINEDLLPATH"])
        }

        // 3. Apply soft-coded extraEnv & caller overrides (excluding FEX_ROOTFS which is validated next)
        for ((k, v) in config.extraEnv) {
            if (k.isNotBlank() && k != "FEX_ROOTFS") {
                result[k] = v
            }
        }
        for ((k, v) in envOverrides) {
            if (k.isNotBlank() && k != "FEX_ROOTFS") {
                result[k] = v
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
