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
}
