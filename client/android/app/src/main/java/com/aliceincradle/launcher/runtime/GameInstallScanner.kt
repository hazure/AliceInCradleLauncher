package com.aliceincradle.launcher.runtime

import android.content.Context
import java.io.File
import org.json.JSONObject

data class LaunchTargetConfig(
    val defaultExecutableName: String = "stub.exe",
    val maxScanDepth: Int = 3
)

object StoragePathProvider {
    fun resolveGamesRoot(context: Context): File =
        File(context.filesDir, "games").apply { mkdirs() }

    fun resolveGameInstallDir(context: Context, itemId: String): File =
        File(resolveGamesRoot(context), itemId)
}

data class InstalledGameInstance(
    val itemId: String,
    val title: String,
    val installDirPath: String,
    val executableRelativePath: String,
    val installedAtMs: Long
)

sealed interface GameScanResult {
    data class Found(val executableFile: File, val relativePath: String) : GameScanResult
    data class NotFound(val reason: String) : GameScanResult
}

object GameInstallScanner {
    fun scan(
        installDir: File,
        config: LaunchTargetConfig = LaunchTargetConfig()
    ): GameScanResult {
        if (!installDir.isDirectory) {
            return GameScanResult.NotFound("安装目录不存在: ${installDir.absolutePath}")
        }
        val targetName = config.defaultExecutableName.trim()
        if (targetName.isEmpty()) {
            return GameScanResult.NotFound("未配置目标启动文件名")
        }

        val matches = mutableListOf<File>()
        fun walk(dir: File, depth: Int) {
            if (depth > config.maxScanDepth) return
            val children = dir.listFiles() ?: return
            for (child in children) {
                if (child.isFile && child.name.equals(targetName, ignoreCase = true)) {
                    matches.add(child)
                } else if (child.isDirectory) {
                    walk(child, depth + 1)
                }
            }
        }
        walk(installDir, 0)

        if (matches.isEmpty()) {
            return GameScanResult.NotFound("安装完成但未在游戏目录检测到 $targetName")
        }
        val best = matches.minByOrNull { it.canonicalPath.length } ?: matches.first()
        val rel = best.canonicalFile.relativeTo(installDir.canonicalFile).path
        return GameScanResult.Found(best, rel)
    }

    fun saveActiveInstance(context: Context, instance: InstalledGameInstance) {
        val file = File(context.filesDir, "active_game_instance.json")
        val json = JSONObject().apply {
            put("itemId", instance.itemId)
            put("title", instance.title)
            put("installDirPath", instance.installDirPath)
            put("executableRelativePath", instance.executableRelativePath)
            put("installedAtMs", instance.installedAtMs)
        }
        file.writeText(json.toString(), Charsets.UTF_8)
    }

    fun loadActiveInstance(context: Context): InstalledGameInstance? {
        val file = File(context.filesDir, "active_game_instance.json")
        if (!file.isFile) return null
        return runCatching {
            val json = JSONObject(file.readText(Charsets.UTF_8))
            InstalledGameInstance(
                itemId = json.optString("itemId"),
                title = json.optString("title"),
                installDirPath = json.optString("installDirPath"),
                executableRelativePath = json.optString("executableRelativePath"),
                installedAtMs = json.optLong("installedAtMs", 0L)
            ).takeIf { it.itemId.isNotBlank() && it.executableRelativePath.isNotBlank() }
        }.getOrNull()
    }

    /**
     * Reconciles disk state for the default game install directory ("AliceInCradle")
     * so that app updates or cleared preferences never lose an existing installation.
     */
    fun reconcileInstalledGame(
        context: Context,
        defaultSubDir: String = "AliceInCradle",
        config: LaunchTargetConfig = LaunchTargetConfig()
    ): InstalledGameInstance? {
        return runCatching {
            val installDir = StoragePathProvider.resolveGameInstallDir(context, defaultSubDir)
            if (!installDir.isDirectory || installDir.listFiles().isNullOrEmpty()) {
                return@runCatching loadActiveInstance(context)?.takeIf {
                    File(it.installDirPath).isDirectory && !File(it.installDirPath).listFiles().isNullOrEmpty()
                }
            }
            val scanResult = scan(installDir, config)
            val execRel = when (scanResult) {
                is GameScanResult.Found -> scanResult.relativePath
                is GameScanResult.NotFound -> config.defaultExecutableName
            }
            val existing = loadActiveInstance(context)
            val instance = InstalledGameInstance(
                itemId = existing?.itemId?.takeIf { it.isNotBlank() } ?: defaultSubDir,
                title = existing?.title?.takeIf { it.isNotBlank() } ?: defaultSubDir,
                installDirPath = installDir.absolutePath,
                executableRelativePath = execRel,
                installedAtMs = existing?.installedAtMs?.takeIf { it > 0L } ?: System.currentTimeMillis()
            )
            saveActiveInstance(context, instance)
            instance
        }.getOrNull()
    }

    /**
     * Scans [downloadDir] and app data directories (filesDir, externalFilesDir) for completed
     * (non-.part) archive files when catalog itemIds, filenames, or hash records are missing.
     */
    fun findFallbackArchive(
        context: Context?,
        downloadDir: File?,
        expectedFileName: String
    ): File? {
        val searchRoots = buildList {
            if (downloadDir != null) add(downloadDir)
            if (context != null) {
                add(context.filesDir)
                add(File(context.filesDir, "downloads"))
                runCatching { context.getExternalFilesDir(null) }.getOrNull()?.let { add(it) }
                runCatching { context.getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS) }.getOrNull()?.let { add(it) }
            }
        }.distinctBy { runCatching { it.canonicalPath }.getOrDefault(it.absolutePath) }

        return runCatching {
            val allCandidates = mutableListOf<File>()
            for (root in searchRoots) {
                if (!root.isDirectory) continue
                val exact = File(root, expectedFileName)
                if (exact.isFile && exact.length() > 0L) return@runCatching exact
                root.listFiles()?.forEach { child ->
                    if (child.isFile &&
                        child.length() > 0L &&
                        !child.name.endsWith(".part", ignoreCase = true) &&
                        (child.name.endsWith(".7z", ignoreCase = true) || child.name.endsWith(".zip", ignoreCase = true))
                    ) {
                        allCandidates.add(child)
                    }
                }
            }
            allCandidates.firstOrNull { it.name.contains("AliceInCradle", ignoreCase = true) }
                ?: allCandidates.maxByOrNull { it.length() }
        }.getOrNull()
    }
}
