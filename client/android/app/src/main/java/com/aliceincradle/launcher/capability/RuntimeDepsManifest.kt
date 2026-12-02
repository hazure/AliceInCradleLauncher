package com.aliceincradle.launcher.capability

import com.aliceincradle.launcher.logging.AppLogger
import java.io.File
import java.nio.charset.StandardCharsets
import org.json.JSONArray
import org.json.JSONObject

/** Distinguishes Debug (bundled native libaicp.so) vs Release (on-demand GitHub Release download). */
enum class AicpBuildMode {
    DEBUG_BUNDLED,
    RELEASE_ON_DEMAND
}

data class DependencyAssetSpec(
    val id: String,
    val displayName: String,
    val version: String,
    val archiveName: String,
    val primaryUrl: String,
    val mirrorUrls: List<String> = emptyList(),
    val expectedSha256: String = "",
    val sizeBytes: Long = 0L,
    val extractAllowList: List<String> = emptyList()
) {
    fun candidateUrls(): List<String> = buildList {
        primaryUrl.trim().takeIf { it.isNotEmpty() }?.let(::add)
        mirrorUrls.forEach { m ->
            val trimmed = m.trim()
            if (trimmed.isNotEmpty() && trimmed !in this) add(trimmed)
        }
    }
}

data class RuntimeDepsManifest(
    val schemaVersion: Int,
    val aicp: DependencyAssetSpec,
    val wine: DependencyAssetSpec,
    val dxvk: DependencyAssetSpec,
    val miniLibs: DependencyAssetSpec = RuntimeDepsManifestRepository.defaultMiniLibsSpec()
)

/**
 * Loads soft-coded dependency URLs, mirror lists, versions, and SHA-256 checksums from
 * `files/config/deps_manifest.json` override, falling back cleanly to the built-in manifest
 * aligned with `AICP/configs/deps_manifest.json`.
 */
object RuntimeDepsManifestRepository {
    private const val TAG = "AICL_DEPS_MANIFEST"

    fun defaultManifest(): RuntimeDepsManifest = RuntimeDepsManifest(
        schemaVersion = 1,
        aicp = DependencyAssetSpec(
            id = "aicp",
            displayName = "AICP 补丁引擎",
            version = "latest",
            archiveName = "aicp-linux-arm64",
            primaryUrl = "https://github.com/hazure/AICP/releases/latest/download/aicp-linux-arm64",
            mirrorUrls = listOf(
                "https://ghfast.top/https://github.com/hazure/AICP/releases/latest/download/aicp-linux-arm64",
                "https://gh-proxy.com/https://github.com/hazure/AICP/releases/latest/download/aicp-linux-arm64"
            ),
            expectedSha256 = "",
            sizeBytes = 0L
        ),
        wine = DependencyAssetSpec(
            id = "wine",
            displayName = "Wine 运行时 (Hangover ARM64)",
            version = "hangover-11.16",
            archiveName = "aicp-wine-fex-arm64-proot-bookworm-11.16.tar.gz",
            primaryUrl = "https://github.com/hazure/AICP/releases/download/wine-arm64-hangover-11.16/aicp-wine-fex-arm64-proot-bookworm-11.16.tar.gz",
            mirrorUrls = listOf(
                "https://ghfast.top/https://github.com/hazure/AICP/releases/download/wine-arm64-hangover-11.16/aicp-wine-fex-arm64-proot-bookworm-11.16.tar.gz",
                "https://gh-proxy.com/https://github.com/hazure/AICP/releases/download/wine-arm64-hangover-11.16/aicp-wine-fex-arm64-proot-bookworm-11.16.tar.gz"
            ),
            expectedSha256 = "6ab587b0261f678b6fe6f71697e69a911a71ee00c1dde5b8072cb9ecbf992092",
            sizeBytes = 219480553L
        ),
        dxvk = DependencyAssetSpec(
            id = "dxvk",
            displayName = "DXVK 图形库",
            version = "v3.2",
            archiveName = "dxvk-3.2.tar.gz",
            primaryUrl = "https://github.com/doitsujin/dxvk/releases/download/v3.2/dxvk-3.2.tar.gz",
            mirrorUrls = listOf(
                "https://ghfast.top/https://github.com/doitsujin/dxvk/releases/download/v3.2/dxvk-3.2.tar.gz",
                "https://gh-proxy.com/https://github.com/doitsujin/dxvk/releases/download/v3.2/dxvk-3.2.tar.gz"
            ),
            expectedSha256 = "17449ed21602377971289eb2984750699825ac1bac3bbfa2426b2bba0f355692",
            sizeBytes = 18662088L,
            extractAllowList = listOf("d3d11.dll", "dxgi.dll")
        ),
        miniLibs = defaultMiniLibsSpec()
    )

    fun defaultMiniLibsSpec(): DependencyAssetSpec = DependencyAssetSpec(
        id = "mini-libs",
        displayName = "PRoot 运行时共享库 (mini-libs)",
        version = "r8h28-turnip-lvp-vulkan-trixie",
        archiveName = "mini-libs.tar.gz",
        primaryUrl = "https://github.com/hazure/AICP/releases/download/wine-arm64-hangover-11.16/mini-libs.tar.gz",
        mirrorUrls = listOf(
            "https://ghfast.top/https://github.com/hazure/AICP/releases/download/wine-arm64-hangover-11.16/mini-libs.tar.gz",
            "https://gh-proxy.com/https://github.com/hazure/AICP/releases/download/wine-arm64-hangover-11.16/mini-libs.tar.gz"
        ),
        expectedSha256 = "de81afbdff502ee89568370aa7e35a849455b154a9151e4f4e82a38d78eff41f",
        sizeBytes = 67379128L
    )

    fun load(overrideFile: File?): RuntimeDepsManifest {
        val fallback = defaultManifest()
        if (overrideFile == null || !overrideFile.isFile) return fallback
        return try {
            parse(overrideFile.readText(StandardCharsets.UTF_8), fallback)
        } catch (t: Throwable) {
            AppLogger.w(TAG, "Failed reading deps manifest override ${overrideFile.name}; using defaults", t)
            fallback
        }
    }

    fun parse(rawJson: String, fallback: RuntimeDepsManifest = defaultManifest()): RuntimeDepsManifest {
        return try {
            val root = JSONObject(rawJson)
            val schemaVersion = root.optInt("schemaVersion", fallback.schemaVersion)
            val depsArray = root.optJSONArray("dependencies")
            val byId = LinkedHashMap<String, JSONObject>()
            if (depsArray != null) {
                for (i in 0 until depsArray.length()) {
                    val item = depsArray.optJSONObject(i) ?: continue
                    val id = item.optString("id", "").trim()
                    if (id.isNotEmpty()) byId[id] = item
                }
            }
            RuntimeDepsManifest(
                schemaVersion = schemaVersion,
                aicp = mergeSpec(byId["aicp"], fallback.aicp),
                wine = mergeSpec(byId["wine"], fallback.wine),
                dxvk = mergeSpec(byId["dxvk"], fallback.dxvk),
                miniLibs = mergeSpec(byId["mini-libs"], fallback.miniLibs)
            )
        } catch (t: Throwable) {
            AppLogger.w(TAG, "Failed parsing deps manifest JSON; using defaults", t)
            fallback
        }
    }

    private fun mergeSpec(obj: JSONObject?, fallback: DependencyAssetSpec): DependencyAssetSpec {
        if (obj == null) return fallback
        val url = obj.optString("url", "").trim().ifEmpty { fallback.primaryUrl }
        val mirrors = readStringList(obj.optJSONArray("mirrors")).ifEmpty { fallback.mirrorUrls }
        val allowList = readStringList(obj.optJSONArray("expectedOutputs"))
            .filter { it.endsWith(".dll", ignoreCase = true) }
            .ifEmpty { fallback.extractAllowList }
        return DependencyAssetSpec(
            id = obj.optString("id", fallback.id).trim().ifEmpty { fallback.id },
            displayName = obj.optString("name", fallback.displayName).trim().ifEmpty { fallback.displayName },
            version = obj.optString("version", fallback.version).trim().ifEmpty { fallback.version },
            archiveName = obj.optString("archiveName", fallback.archiveName).trim().ifEmpty { fallback.archiveName },
            primaryUrl = url,
            mirrorUrls = mirrors,
            expectedSha256 = obj.optString("sha256", fallback.expectedSha256).trim(),
            sizeBytes = obj.optLong("sizeBytes", fallback.sizeBytes),
            extractAllowList = allowList
        )
    }

    private fun readStringList(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        val list = ArrayList<String>(array.length())
        for (i in 0 until array.length()) {
            val value = array.optString(i, "").trim()
            if (value.isNotEmpty()) list.add(value)
        }
        return list
    }
}
