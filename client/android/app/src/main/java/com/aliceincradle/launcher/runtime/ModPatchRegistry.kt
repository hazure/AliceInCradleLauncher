package com.aliceincradle.launcher.runtime

import com.aliceincradle.launcher.capability.AicpAssetDeployer
import com.aliceincradle.launcher.capability.DependencyAssetSpec
import com.aliceincradle.launcher.capability.StoragePathProvider
import com.aliceincradle.launcher.logging.AppLogger
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.Locale
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

enum class PatchEntrySource(val label: String) {
    CLOUD_REGISTRY("云端模组"),
    LOCAL_MANIFEST("本地清单")
}

/**
 * Contract model representing one entry in `registry.json`'s `patches` array
 * or a locally scanned `aicp/manifests/` JSON file.
 */
data class CloudPatchEntry(
    val id: String,
    val name: String,
    val version: String,
    val manifestUrl: String = "",
    val packageUrl: String = "",
    val sha256: String = "",
    val description: String = "",
    val compatibleGameVersions: List<String> = emptyList(),
    val source: PatchEntrySource = PatchEntrySource.CLOUD_REGISTRY,
    val localManifestPath: String? = null,
    val localPackagePath: String? = null
)

data class ModRegistryConfig(
    val primaryRegistryUrl: String = DEFAULT_PRIMARY_REGISTRY_URL,
    val mirrorRegistryUrls: List<String> = DEFAULT_MIRROR_REGISTRY_URLS
) {
    companion object {
        const val DEFAULT_PRIMARY_REGISTRY_URL =
            "https://raw.githubusercontent.com/hazure/AICP/main/configs/registry.json"
        val DEFAULT_MIRROR_REGISTRY_URLS = listOf(
            "https://ghfast.top/https://raw.githubusercontent.com/hazure/AICP/main/configs/registry.json",
            "https://gh-proxy.com/https://raw.githubusercontent.com/hazure/AICP/main/configs/registry.json"
        )
    }
}

data class ModRegistrySyncResult(
    val entries: List<CloudPatchEntry>,
    val source: PatchEntrySource,
    val fallbackUsed: Boolean,
    val diagnosticMessage: String
)

data class ResolvedPatchAssets(
    val manifestFile: File,
    val packageFile: File? = null
)

class ModPatchRegistryException(
    val code: String,
    message: String,
    cause: Throwable? = null
) : IOException(message, cause)

object ModRegistryConfigRepository {
    private const val TAG = "AICL_MOD_REG_CFG"

    fun load(overrideFile: File?): ModRegistryConfig {
        val defaults = ModRegistryConfig()
        if (overrideFile == null || !overrideFile.isFile) return defaults
        return try {
            val obj = JSONObject(overrideFile.readText(StandardCharsets.UTF_8))
            val primary = obj.optString("registryUrl", "").trim().ifEmpty { defaults.primaryRegistryUrl }
            val mirrors = parseStringList(obj.optJSONArray("mirrors")).ifEmpty { defaults.mirrorRegistryUrls }
            ModRegistryConfig(primaryRegistryUrl = primary, mirrorRegistryUrls = mirrors)
        } catch (t: Throwable) {
            AppLogger.w(TAG, "Failed reading mod registry config override; using defaults", t)
            defaults
        }
    }

    private fun parseStringList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val out = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) {
            val s = arr.optString(i, "").trim()
            if (s.isNotEmpty()) out.add(s)
        }
        return out
    }
}

object ModRegistryParser {
    private const val TAG = "AICL_MOD_PARSER"

    /** Parses cloud `registry.json` containing a `patches` array. */
    fun parseRegistryJson(rawJson: String): List<CloudPatchEntry> {
        val root = JSONObject(rawJson)
        val patchesArr = root.optJSONArray("patches")
            ?: throw ModPatchRegistryException("INVALID_REGISTRY", "registry.json 缺少 patches 数组")
        val entries = ArrayList<CloudPatchEntry>(patchesArr.length())
        for (i in 0 until patchesArr.length()) {
            val item = patchesArr.optJSONObject(i) ?: continue
            val id = item.optString("id", "").trim()
            if (id.isEmpty()) continue
            val name = item.optString("name", "").trim().ifEmpty { id }
            val version = item.optString("version", "").trim().ifEmpty { "0.0.0" }
            val manifestUrl = item.optString("manifestUrl", "").trim()
            val packageUrl = item.optString("packageUrl", "").trim()
            val sha256 = item.optString("sha256", "").trim()
            val description = item.optString("description", "").trim()
            val compat = parseStringArray(item.optJSONArray("compatibleGameVersions"))
            entries += CloudPatchEntry(
                id = id,
                name = name,
                version = version,
                manifestUrl = manifestUrl,
                packageUrl = packageUrl,
                sha256 = sha256,
                description = description,
                compatibleGameVersions = compat,
                source = PatchEntrySource.CLOUD_REGISTRY
            )
        }
        return entries
    }

    /** Parses a locally stored AICP `manifest.json` file for offline/fallback listing. */
    fun parseLocalManifestFile(file: File): CloudPatchEntry? {
        if (!file.isFile || !file.canRead()) return null
        return try {
            val obj = JSONObject(file.readText(StandardCharsets.UTF_8))
            val id = obj.optString("id", "").trim().ifEmpty { file.nameWithoutExtension }
            val name = obj.optString("name", "").trim().ifEmpty { id }
            val version = obj.optString("version", "").trim().ifEmpty { "local" }
            val sha256 = obj.optString("sha256", "").trim()
            val compat = parseStringArray(obj.optJSONArray("compatibleGameVersions"))
            val metaDesc = obj.optJSONObject("metadata")?.optString("description", "")?.trim().orEmpty()
            val desc = obj.optString("description", "").trim().ifEmpty { metaDesc }
            CloudPatchEntry(
                id = id,
                name = name,
                version = version,
                sha256 = sha256,
                description = desc,
                compatibleGameVersions = compat,
                source = PatchEntrySource.LOCAL_MANIFEST,
                localManifestPath = file.canonicalFile.absolutePath
            )
        } catch (t: Throwable) {
            AppLogger.w(TAG, "Skipped invalid local manifest JSON: ${file.name}", t)
            null
        }
    }

    private fun parseStringArray(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val out = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) {
            val v = arr.optString(i, "").trim()
            if (v.isNotEmpty()) out.add(v)
        }
        return out
    }
}

/**
 * Manages cloud `registry.json` dynamic syncing via R8's streaming [RuntimeAssetDownloader],
 * automatic local `aicp/manifests/` JSON fallback scanning via [StoragePathProvider],
 * and on-demand `manifest.json` + patch package downloading with SHA-256 verification.
 */
class ModPatchRepository(
    private val pathProvider: StoragePathProvider,
    private val downloader: RuntimeAssetDownloader = RuntimeAssetDownloader(),
    private val configProvider: () -> ModRegistryConfig = {
        ModRegistryConfigRepository.load(pathProvider.modRegistryConfigFile)
    },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    /**
     * Fetches cloud `registry.json` and parses `patches`; automatically falls back to scanning
     * local `aicp/manifests/` JSON directories when the cloud registry cannot be reached.
     */
    suspend fun syncMods(): ModRegistrySyncResult = withContext(ioDispatcher) {
        val config = configProvider()
        val cacheFile = File(pathProvider.depsCacheDir, "registry.json")
        try {
            val spec = DependencyAssetSpec(
                id = "mod_registry",
                displayName = "云端模组注册表",
                version = "live",
                archiveName = "registry.json",
                primaryUrl = config.primaryRegistryUrl,
                mirrorUrls = config.mirrorRegistryUrls,
                expectedSha256 = ""
            )
            downloader.download(spec = spec, targetFile = cacheFile)
            val raw = cacheFile.readText(StandardCharsets.UTF_8)
            val cloudPatches = ModRegistryParser.parseRegistryJson(raw)
            val localById = scanLocalManifests().associateBy { it.id }
            val enriched = cloudPatches.map { entry ->
                val cachedLocal = localById[entry.id]
                if (cachedLocal != null && cachedLocal.version == entry.version) {
                    entry.copy(localManifestPath = cachedLocal.localManifestPath)
                } else {
                    entry
                }
            }
            val msg = if (enriched.isEmpty()) {
                EMPTY_STATE_MESSAGE
            } else {
                "已同步云端模组 (${enriched.size} 项)"
            }
            return@withContext ModRegistrySyncResult(
                entries = enriched,
                source = PatchEntrySource.CLOUD_REGISTRY,
                fallbackUsed = false,
                diagnosticMessage = msg
            )
        } catch (t: Throwable) {
            AppLogger.w(TAG, "Cloud mod registry sync failed; falling back to local manifest scan", t)
            val localEntries = scanLocalManifests()
            val msg = if (localEntries.isEmpty()) {
                EMPTY_STATE_MESSAGE
            } else {
                "云端同步不可用，已扫描本地补丁清单 (${localEntries.size} 项)"
            }
            return@withContext ModRegistrySyncResult(
                entries = localEntries,
                source = PatchEntrySource.LOCAL_MANIFEST,
                fallbackUsed = true,
                diagnosticMessage = msg
            )
        } finally {
            if (cacheFile.exists()) {
                cacheFile.delete()
            }
        }
    }

    /**
     * Scans all soft-coded `aicp/manifests/` JSON directories resolved via [StoragePathProvider]
     * (external app-private dir first, falling back to internal `filesDir`).
     */
    fun scanLocalManifests(): List<CloudPatchEntry> {
        val results = mutableListOf<CloudPatchEntry>()
        val seenPaths = HashSet<String>()
        for (dir in pathProvider.aicpManifestSearchDirs()) {
            if (!dir.isDirectory) continue
            val jsonFiles = dir.listFiles { file ->
                file.isFile && file.name.endsWith(".json", ignoreCase = true)
            }?.sortedByDescending { it.lastModified() } ?: continue
            for (file in jsonFiles) {
                val canonical = kotlin.runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
                if (!seenPaths.add(canonical)) continue
                ModRegistryParser.parseLocalManifestFile(file)?.let(results::add)
            }
        }
        return results
    }

    /**
     * Ensures [entry]'s `manifest.json` (and optional `packageUrl` archive) is downloaded locally,
     * verified against `sha256` when provided, and returns canonical local file paths for `AICPClient`.
     */
    suspend fun ensurePatchAssetsReady(
        entry: CloudPatchEntry,
        onProgress: (percent: Int, stageLabel: String) -> Unit = { _, _ -> }
    ): ResolvedPatchAssets = withContext(ioDispatcher) {
        val targetManifestsDir = pathProvider.aicpManifestsDir
        val safeId = sanitizeFilenameSegment(entry.id, "patch")
        val safeVer = sanitizeFilenameSegment(entry.version, "latest")

        val manifestFile = entry.localManifestPath
            ?.let(::File)
            ?.takeIf { it.isFile && it.canRead() }
            ?: run {
                if (entry.manifestUrl.isBlank()) {
                    throw ModPatchRegistryException(
                        code = "MANIFEST_URL_MISSING",
                        message = "模组 ${entry.name} 未配置 manifestUrl 且本地未找到清单文件"
                    )
                }
                val destManifest = File(targetManifestsDir, "${safeId}-${safeVer}.manifest.json")
                // Verify manifest SHA-256 directly when no separate packageUrl is declared.
                val manifestExpectedSha = if (entry.packageUrl.isBlank()) entry.sha256 else ""
                onProgress(10, "正在下载 ${entry.name} 清单...")
                val spec = DependencyAssetSpec(
                    id = "${entry.id}_manifest",
                    displayName = "${entry.name} 清单",
                    version = entry.version,
                    archiveName = destManifest.name,
                    primaryUrl = entry.manifestUrl,
                    expectedSha256 = manifestExpectedSha
                )
                downloader.download(
                    spec = spec,
                    targetFile = destManifest,
                    onProgress = { dl ->
                        val pct = if (entry.packageUrl.isBlank()) dl.percent else (dl.percent / 2)
                        onProgress(pct, "正在下载 ${entry.name} 清单 (${dl.percent}%)")
                    }
                )
                destManifest
            }

        var packageFile: File? = entry.localPackagePath?.let(::File)?.takeIf { it.isFile && it.canRead() }
        if (packageFile == null && entry.packageUrl.isNotBlank()) {
            val pkgName = entry.packageUrl.substringAfterLast('/').substringBefore('?')
                .takeIf { it.isNotBlank() && it.length <= 80 }
                ?: "${safeId}-${safeVer}.bin"
            val destPkg = File(targetManifestsDir, pkgName)
            val alreadyValid = destPkg.isFile && destPkg.length() > 0L &&
                (entry.sha256.isBlank() || AicpAssetDeployer.verifySha256(destPkg, entry.sha256))
            if (!alreadyValid) {
                val spec = DependencyAssetSpec(
                    id = "${entry.id}_package",
                    displayName = "${entry.name} 补丁包",
                    version = entry.version,
                    archiveName = destPkg.name,
                    primaryUrl = entry.packageUrl,
                    expectedSha256 = entry.sha256
                )
                downloader.download(
                    spec = spec,
                    targetFile = destPkg,
                    onProgress = { dl ->
                        onProgress(50 + (dl.percent / 2), "正在下载 ${entry.name} 补丁包 (${dl.percent}%)")
                    }
                )
            }
            packageFile = destPkg
        }

        onProgress(100, "${entry.name} 资源就绪")
        ResolvedPatchAssets(
            manifestFile = manifestFile.canonicalFile,
            packageFile = packageFile?.canonicalFile
        )
    }

    private fun sanitizeFilenameSegment(raw: String, fallback: String): String {
        val cleaned = raw.trim().replace(Regex("[^a-zA-Z0-9._-]"), "_")
        return cleaned.ifEmpty { fallback }.lowercase(Locale.ROOT)
    }

    companion object {
        const val EMPTY_STATE_MESSAGE = "暂无可用补丁，请同步或手动导入"
        private const val TAG = "AICL_MOD_REPO"
    }
}
