package com.aliceincradle.launcher.runtime

import com.aliceincradle.launcher.capability.StoragePathProvider
import com.aliceincradle.launcher.logging.AppLogger
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class EnvironmentResetResult(
    val success: Boolean,
    val clearedDirectories: List<String>,
    val failedDirectories: List<String>,
    val message: String
)

/**
 * Safely resets extracted runtime directories (`wineRuntimeDir`, `winePrefixDir`, `miniLibsDir`)
 * inside the app sandbox without touching downloaded archives (`deps/`) or game installations (`Games/`).
 */
object EnvironmentManager {
    private const val TAG = "AICL_ENV_MANAGER"

    suspend fun resetEnvironment(
        pathProvider: StoragePathProvider,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    ): EnvironmentResetResult = withContext(ioDispatcher) {
        val cleared = mutableListOf<String>()
        val failed = mutableListOf<String>()

        val sandboxRoot = try {
            pathProvider.filesRoot.canonicalFile
        } catch (t: Throwable) {
            AppLogger.e(TAG, "Failed resolving app sandbox root during environment reset", t)
            return@withContext EnvironmentResetResult(
                success = false,
                clearedDirectories = emptyList(),
                failedDirectories = listOf("sandboxRoot"),
                message = "重置失败：无法解析应用私有目录 (${t.message ?: t.javaClass.simpleName})"
            )
        }
        val sandboxPrefix = sandboxRoot.path.trimEnd(File.separatorChar)

        val runtimeRoot = File(sandboxRoot, StoragePathProvider.RUNTIME_DIR)
        val targets = listOf(
            "wine" to File(runtimeRoot, StoragePathProvider.WINE_DIR),
            "wineprefix" to File(runtimeRoot, StoragePathProvider.WINEPREFIX_DIR),
            "mini-libs" to File(runtimeRoot, StoragePathProvider.MINI_LIBS_DIR)
        )

        for ((label, dir) in targets) {
            try {
                deleteSandboxDirSafely(dir, sandboxPrefix)
                // Also clean any leftover atomic staging/backup directories if present.
                deleteSandboxDirSafely(File(runtimeRoot, "${dir.name}.staging"), sandboxPrefix)
                deleteSandboxDirSafely(File(runtimeRoot, "${dir.name}.old"), sandboxPrefix)
                cleared += label
                AppLogger.i(TAG, "Cleared runtime directory: $label (${dir.absolutePath})")
            } catch (t: Throwable) {
                failed += label
                AppLogger.e(TAG, "Failed clearing runtime directory: $label (${dir.absolutePath})", t)
            }
        }

        val success = failed.isEmpty()
        val message = if (success) {
            "运行环境已重置（已清理：${cleared.joinToString("、")}），请重新初始化"
        } else {
            "运行环境部分清理失败（失败项：${failed.joinToString("、")}）"
        }

        return@withContext EnvironmentResetResult(
            success = success,
            clearedDirectories = cleared,
            failedDirectories = failed,
            message = message
        )
    }

    /**
     * Rebuilds only the WINEPREFIX container (`files/runtime/wineprefix` and `cache/proot_tmp/.wine`)
     * without removing extracted Wine binaries, mini-libs, or downloaded game archives.
     */
    suspend fun resetWinePrefixOnly(
        pathProvider: StoragePathProvider,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    ): EnvironmentResetResult = withContext(ioDispatcher) {
        val cleared = mutableListOf<String>()
        val failed = mutableListOf<String>()
        try {
            val sandboxRoot = pathProvider.filesRoot.canonicalFile
            val sandboxPrefix = sandboxRoot.path.trimEnd(File.separatorChar)
            val winePrefixDir = File(File(sandboxRoot, StoragePathProvider.RUNTIME_DIR), StoragePathProvider.WINEPREFIX_DIR)
            deleteSandboxDirSafely(winePrefixDir, sandboxPrefix)
            cleared += "wineprefix"

            val cacheRoot = pathProvider.cacheRoot.canonicalFile
            val cachePrefix = cacheRoot.path.trimEnd(File.separatorChar)
            val prootTmpWine = File(File(cacheRoot, StoragePathProvider.PROOT_TMP_DIR), ".wine")
            deleteSandboxDirSafely(prootTmpWine, cachePrefix)
            cleared += "proot_tmp/.wine"
        } catch (t: Throwable) {
            failed += "wineprefix"
            AppLogger.e(TAG, "Failed rebuilding WINEPREFIX container", t)
        }
        val ok = failed.isEmpty()
        EnvironmentResetResult(
            success = ok,
            clearedDirectories = cleared,
            failedDirectories = failed,
            message = if (ok) "WINEPREFIX 容器已清空，下次启动将自动重建" else "重建 WINEPREFIX 容器失败"
        )
    }

    /**
     * Safely deletes ONLY the isolated Bionic Wine prefix directory (`files/runtime/wineprefix_bionic`),
     * strictly preserving downloaded `deps/` components and game directories.
     */
    suspend fun resetBionicWinePrefixOnly(
        pathProvider: StoragePathProvider,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    ): EnvironmentResetResult = withContext(ioDispatcher) {
        val cleared = mutableListOf<String>()
        val failed = mutableListOf<String>()
        try {
            val sandboxRoot = pathProvider.filesRoot.canonicalFile
            val sandboxPrefix = sandboxRoot.path.trimEnd(File.separatorChar)
            val bionicPrefixDir = File(
                File(sandboxRoot, StoragePathProvider.RUNTIME_DIR),
                StoragePathProvider.BIONIC_WINEPREFIX_DIR
            )
            deleteSandboxDirSafely(bionicPrefixDir, sandboxPrefix)
            cleared += StoragePathProvider.BIONIC_WINEPREFIX_DIR
        } catch (t: Throwable) {
            failed += StoragePathProvider.BIONIC_WINEPREFIX_DIR
            AppLogger.e(TAG, "Failed resetting Bionic WINEPREFIX container", t)
        }
        val ok = failed.isEmpty()
        EnvironmentResetResult(
            success = ok,
            clearedDirectories = cleared,
            failedDirectories = failed,
            message = if (ok) {
                "已重置 Bionic 前缀（deps 与游戏文件未受影响），下次启动将自动重建"
            } else {
                "重置 Bionic 前缀失败"
            }
        )
    }

    /**
     * Computes total size of `cacheDir` in bytes on [ioDispatcher].
     */
    suspend fun calculateCacheSizeBytes(
        pathProvider: StoragePathProvider,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    ): Long = withContext(ioDispatcher) {
        try {
            dirSizeBytes(pathProvider.cacheRoot)
        } catch (t: Throwable) {
            AppLogger.w(TAG, "Failed calculating cache size", t)
            0L
        }
    }

    /**
     * Clears `cacheDir` contents safely on [ioDispatcher], returning freed bytes.
     */
    suspend fun clearCacheDir(
        pathProvider: StoragePathProvider,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    ): Long = withContext(ioDispatcher) {
        try {
            val cacheRoot = pathProvider.cacheRoot.canonicalFile
            val before = dirSizeBytes(cacheRoot)
            val cachePrefix = cacheRoot.path.trimEnd(File.separatorChar)
            val children = cacheRoot.listFiles() ?: emptyArray()
            for (child in children) {
                try {
                    deleteSandboxDirSafely(child, cachePrefix)
                } catch (t: Throwable) {
                    AppLogger.w(TAG, "Skipping locked cache entry: ${child.name}", t)
                }
            }
            val after = dirSizeBytes(cacheRoot)
            (before - after).coerceAtLeast(0L)
        } catch (t: Throwable) {
            AppLogger.e(TAG, "Failed clearing cache directory", t)
            0L
        }
    }

    private fun dirSizeBytes(file: File): Long {
        if (!file.exists()) return 0L
        if (file.isFile) return file.length()
        var total = 0L
        val children = file.listFiles() ?: return 0L
        for (child in children) {
            total += if (child.isDirectory && !isSymlink(child)) dirSizeBytes(child) else child.length()
        }
        return total
    }

    private fun deleteSandboxDirSafely(target: File, sandboxPrefix: String) {
        if (!target.exists() && !isSymlink(target)) return
        val canonicalTarget = target.canonicalFile
        if (canonicalTarget.path == sandboxPrefix ||
            !canonicalTarget.path.startsWith(sandboxPrefix + File.separatorChar)
        ) {
            throw SecurityException("拒绝删除沙盒外目录: ${canonicalTarget.absolutePath}")
        }
        if (!deleteRecursivelyWithSymlinks(target)) {
            throw java.io.IOException("无法完全删除目录: ${target.absolutePath}")
        }
    }

    private fun deleteRecursivelyWithSymlinks(file: File): Boolean {
        if (isSymlink(file)) {
            return file.delete()
        }
        if (file.isDirectory) {
            val children = file.listFiles()
            if (children != null) {
                for (child in children) {
                    if (!deleteRecursivelyWithSymlinks(child)) {
                        return false
                    }
                }
            }
        }
        // Always attempt unlink() even when file.exists() is false (handles dangling symlinks on API 24-25).
        return file.delete() || !file.exists()
    }

    private fun isSymlink(file: File): Boolean {
        return try {
            val parent = file.parentFile ?: return false
            val canonicalInParent = File(parent.canonicalFile, file.name)
            canonicalInParent.canonicalFile != canonicalInParent.absoluteFile
        } catch (_: Throwable) {
            false
        }
    }
}
