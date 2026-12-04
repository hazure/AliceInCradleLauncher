package com.aliceincradle.launcher.runtime

import android.content.Context
import com.aliceincradle.launcher.capability.StoragePathProvider as CapabilityStoragePathProvider
import com.aliceincradle.launcher.logging.AppLogger
import java.io.File
import java.util.Locale
import org.json.JSONObject

data class LaunchTargetConfig(
    val defaultExecutableName: String = "stub.exe",
    val maxScanDepth: Int = 3,
    val defaultInstallSubDir: String = CapabilityStoragePathProvider.DEFAULT_GAME_BASE_NAME
)

data class DiscoveredGameCandidate(
    val dirName: String,
    val installDir: File,
    val executableFile: File,
    val executableRelativePath: String
)

object StoragePathProvider {
    fun resolveGameBaseRoot(context: Context): File =
        CapabilityStoragePathProvider.resolveGameBaseDir(context)

    fun resolveGamesRoot(context: Context): File =
        CapabilityStoragePathProvider(context).gamesDir

    fun resolveGamesRoot(baseDir: File): File =
        CapabilityStoragePathProvider.ensureGamesRoot(baseDir)

    fun resolveGameInstallDir(context: Context, subDirName: String): File =
        File(resolveGamesRoot(context), subDirName)

    fun resolveVersionedGameInstallDir(
        baseDir: File,
        version: String? = null,
        tags: List<String> = emptyList(),
        fileName: String? = null,
        title: String? = null,
        fallbackVersion: String? = null,
        strippedRootDir: String? = null,
        baseName: String = CapabilityStoragePathProvider.DEFAULT_GAME_BASE_NAME
    ): File {
        val gamesRoot = resolveGamesRoot(baseDir)
        val resolvedVersion = CapabilityStoragePathProvider.resolveGameVersion(
            itemVersion = version,
            tags = tags,
            fileName = fileName,
            title = title,
            fallbackVersion = fallbackVersion,
            strippedRootDir = strippedRootDir
        )
        return File(gamesRoot, "$resolvedVersion-$baseName")
    }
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
    private const val TAG = "AICL_GAME_SCAN"

    val PREFERRED_EXECUTABLE_NAMES: List<String> = listOf("AliceInCradle.exe", "stub.exe")
    val GAME_DIR_KEYWORDS: List<String> = listOf("AliceInCradle", "Alice")

    fun matchesGameDirKeyword(dirName: String): Boolean {
        val clean = dirName.trim()
        if (clean.isEmpty() || clean.startsWith(".")) return false
        return GAME_DIR_KEYWORDS.any { keyword -> clean.contains(keyword, ignoreCase = true) }
    }

    fun scan(
        installDir: File,
        config: LaunchTargetConfig = LaunchTargetConfig()
    ): GameScanResult {
        val targetName = config.defaultExecutableName.trim()
        if (targetName.isEmpty()) {
            return GameScanResult.NotFound("未配置目标启动文件名")
        }
        return findPreferredExecutable(
            installDir = installDir,
            candidateNames = listOf(targetName),
            maxScanDepth = config.maxScanDepth
        )
    }

    /**
     * Recursively searches [installDir] (case-insensitive) for any executable in [candidateNames],
     * prioritizing earlier names (default: `AliceInCradle.exe` before `stub.exe`) and shallowest paths.
     */
    fun findPreferredExecutable(
        installDir: File,
        candidateNames: List<String> = PREFERRED_EXECUTABLE_NAMES,
        maxScanDepth: Int = 4
    ): GameScanResult {
        if (!installDir.isDirectory) {
            return GameScanResult.NotFound("安装目录不存在: ${installDir.absolutePath}")
        }
        val normalizedNames = candidateNames.map { it.trim() }.filter { it.isNotEmpty() }
        if (normalizedNames.isEmpty()) {
            return GameScanResult.NotFound("未配置目标启动文件名")
        }

        val matches = mutableListOf<Pair<Int, File>>()
        fun walk(dir: File, depth: Int) {
            if (depth > maxScanDepth) return
            val children = dir.listFiles() ?: return
            for (child in children) {
                if (child.isFile) {
                    val priorityIdx = normalizedNames.indexOfFirst { child.name.equals(it, ignoreCase = true) }
                    if (priorityIdx >= 0) {
                        matches.add(priorityIdx to child)
                    }
                } else if (child.isDirectory && !child.name.startsWith(".")) {
                    walk(child, depth + 1)
                }
            }
        }
        walk(installDir, 0)

        if (matches.isEmpty()) {
            return GameScanResult.NotFound("安装完成但未在游戏目录检测到 ${normalizedNames.joinToString(" / ")}")
        }
        val best = matches.minWithOrNull(
            compareBy<Pair<Int, File>> { it.first }
                .thenBy { runCatching { it.second.canonicalPath.length }.getOrDefault(it.second.absolutePath.length) }
                .thenBy { it.second.name.lowercase(Locale.ROOT) }
        )?.second ?: matches.first().second

        val rel = runCatching {
            best.canonicalFile.relativeTo(installDir.canonicalFile).path
        }.getOrElse { err ->
            AppLogger.w(TAG, "Failed computing canonical relative path for ${best.name}", err)
            best.name
        }
        return GameScanResult.Found(best, rel)
    }

    /**
     * Automatically scans `Games/` root(s) for directories matching keywords `AliceInCradle` or `Alice`
     * (case-insensitive) and locates `AliceInCradle.exe` or `stub.exe` inside each candidate.
     */
    fun discoverGameCandidates(
        gamesRoots: List<File>,
        maxScanDepth: Int = 4
    ): List<DiscoveredGameCandidate> {
        val uniqueRoots = gamesRoots
            .filter { it.isDirectory }
            .distinctBy { runCatching { it.canonicalPath }.getOrDefault(it.absolutePath) }

        val candidateDirs = mutableListOf<File>()
        for (root in uniqueRoots) {
            val directChildren = root.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") }.orEmpty()
            for (child in directChildren) {
                if (matchesGameDirKeyword(child.name)) {
                    candidateDirs.add(child)
                } else {
                    // Also check one nested level in case an archive extracted a version wrapper folder
                    val nestedMatches = child.listFiles()
                        ?.filter { it.isDirectory && matchesGameDirKeyword(it.name) }
                        .orEmpty()
                    candidateDirs.addAll(nestedMatches)
                }
            }
        }

        val seenExecPaths = LinkedHashSet<String>()
        val discovered = mutableListOf<DiscoveredGameCandidate>()
        for (dir in candidateDirs) {
            val scanRes = findPreferredExecutable(
                installDir = dir,
                candidateNames = PREFERRED_EXECUTABLE_NAMES,
                maxScanDepth = maxScanDepth
            )
            if (scanRes is GameScanResult.Found) {
                val canonicalExec = runCatching { scanRes.executableFile.canonicalPath }
                    .getOrDefault(scanRes.executableFile.absolutePath)
                if (seenExecPaths.add(canonicalExec)) {
                    discovered.add(
                        DiscoveredGameCandidate(
                            dirName = dir.name,
                            installDir = dir,
                            executableFile = scanRes.executableFile,
                            executableRelativePath = scanRes.relativePath
                        )
                    )
                }
            }
        }
        return discovered.sortedWith(
            compareByDescending<DiscoveredGameCandidate> { it.installDir.lastModified() }
                .thenBy { it.dirName.lowercase(Locale.ROOT) }
        )
    }

    fun discoverGameCandidates(
        context: Context,
        maxScanDepth: Int = 4
    ): List<DiscoveredGameCandidate> {
        val primaryGamesRoot = StoragePathProvider.resolveGamesRoot(context)
        val fallbackInternalGamesRoot = File(context.filesDir, CapabilityStoragePathProvider.GAMES_DIR)
        return discoverGameCandidates(
            gamesRoots = listOf(primaryGamesRoot, fallbackInternalGamesRoot),
            maxScanDepth = maxScanDepth
        )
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

    fun clearActiveInstance(context: Context, installDirPath: String? = null) {
        val file = File(context.filesDir, "active_game_instance.json")
        if (!file.isFile) return
        if (installDirPath == null) {
            file.delete()
            return
        }
        val current = loadActiveInstance(context)
        if (current == null || current.installDirPath == installDirPath) {
            file.delete()
        }
    }

    /**
     * Reconciles disk state under `Games/` for directories matching `AliceInCradle` / `Alice`
     * (containing `AliceInCradle.exe` or `stub.exe`) so that app updates or cleared preferences
     * never lose an existing installation.
     */
    fun reconcileInstalledGame(
        context: Context,
        defaultSubDir: String = CapabilityStoragePathProvider.DEFAULT_GAME_BASE_NAME,
        config: LaunchTargetConfig = LaunchTargetConfig()
    ): InstalledGameInstance? {
        return runCatching {
            val existing = loadActiveInstance(context)
            val discovered = discoverGameCandidates(context)
            val preferredCandidate = discovered.firstOrNull { cand ->
                existing != null && runCatching {
                    cand.installDir.canonicalPath == File(existing.installDirPath).canonicalPath
                }.getOrDefault(cand.installDir.absolutePath == existing.installDirPath)
            } ?: discovered.firstOrNull()

            if (preferredCandidate != null) {
                val instance = InstalledGameInstance(
                    itemId = existing?.itemId?.takeIf { it.isNotBlank() } ?: preferredCandidate.dirName,
                    title = existing?.title?.takeIf { it.isNotBlank() } ?: preferredCandidate.dirName,
                    installDirPath = preferredCandidate.installDir.absolutePath,
                    executableRelativePath = preferredCandidate.executableRelativePath,
                    installedAtMs = existing?.installedAtMs?.takeIf { it > 0L } ?: System.currentTimeMillis()
                )
                saveActiveInstance(context, instance)
                return@runCatching instance
            }

            val gamesRoot = StoragePathProvider.resolveGamesRoot(context)
            val fallbackInternalGamesRoot = File(context.filesDir, CapabilityStoragePathProvider.GAMES_DIR)
            val candidateRoots = listOf(gamesRoot, fallbackInternalGamesRoot)
                .distinctBy { runCatching { it.canonicalPath }.getOrDefault(it.absolutePath) }

            val existingDir = existing?.installDirPath?.let(::File)?.takeIf {
                it.isDirectory && !it.listFiles().isNullOrEmpty()
            }
            val candidateDirs = candidateRoots.flatMap { root ->
                if (!root.isDirectory) emptyList()
                else root.listFiles()
                    ?.filter { child ->
                        child.isDirectory &&
                            !child.name.startsWith(".") &&
                            (matchesGameDirKeyword(child.name) ||
                                child.name.endsWith("-$defaultSubDir") ||
                                child.name == defaultSubDir) &&
                            !child.listFiles().isNullOrEmpty()
                    }
                    ?.sortedByDescending { it.lastModified() }
                    .orEmpty()
            }

            val installDir = candidateDirs.firstOrNull() ?: existingDir
                ?: return@runCatching null

            val scanResult = findPreferredExecutable(installDir, PREFERRED_EXECUTABLE_NAMES)
            val execRel = when (scanResult) {
                is GameScanResult.Found -> scanResult.relativePath
                is GameScanResult.NotFound -> config.defaultExecutableName
            }
            val instance = InstalledGameInstance(
                itemId = existing?.itemId?.takeIf { it.isNotBlank() } ?: installDir.name,
                title = existing?.title?.takeIf { it.isNotBlank() } ?: installDir.name,
                installDirPath = installDir.absolutePath,
                executableRelativePath = execRel,
                installedAtMs = existing?.installedAtMs?.takeIf { it > 0L } ?: System.currentTimeMillis()
            )
            saveActiveInstance(context, instance)
            instance
        }.onFailure { err ->
            AppLogger.w(TAG, "Failed reconciling installed game directories", err)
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
