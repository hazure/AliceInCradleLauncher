package com.aliceincradle.launcher.data

import android.content.Context
import android.content.res.Resources
import androidx.annotation.RawRes
import com.aliceincradle.launcher.R
import com.aliceincradle.launcher.brand.BrandAssetProvider
import com.aliceincradle.launcher.logging.AppLogger
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

enum class UpdateCheckStrategy {
    RELEASE_STABLE,
    RELEASE_PRERELEASE,
    BRANCH_COMMIT;

    companion object {
        fun fromRaw(raw: String): UpdateCheckStrategy =
            entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) } ?: RELEASE_STABLE
    }
}

data class UpdateChannelConfig(
    val id: String,
    val label: String,
    val shortLabel: String = label,
    val description: String = "",
    val strategy: UpdateCheckStrategy = UpdateCheckStrategy.RELEASE_STABLE,
    val endpointUrl: String,
    val versionManifestUrl: String? = null,
    val fallbackPageUrl: String
)

data class RepositoryInfoConfig(
    val owner: String,
    val repo: String,
    val title: String,
    val description: String,
    val licenseBadge: String,
    val repoUrl: String
)

data class AboutConfig(
    val repository: RepositoryInfoConfig,
    val defaultChannelId: String,
    val channels: List<UpdateChannelConfig>
) {
    fun resolveChannel(channelId: String?): UpdateChannelConfig {
        val clean = channelId?.trim()?.lowercase(Locale.ROOT)
        return channels.firstOrNull { it.id.lowercase(Locale.ROOT) == clean }
            ?: channels.firstOrNull { it.id.equals(defaultChannelId, ignoreCase = true) }
            ?: channels.first()
    }
}

enum class UpdateCheckPhase {
    IDLE,
    CHECKING,
    UPDATE_AVAILABLE,
    UP_TO_DATE,
    ERROR
}

data class UpdateCheckState(
    val phase: UpdateCheckPhase = UpdateCheckPhase.IDLE,
    val checkedChannelId: String? = null,
    val latestVersionLabel: String? = null,
    val commitShortSha: String? = null,
    val summary: String? = null,
    val publishedAt: String? = null,
    val downloadUrl: String? = null,
    val errorMessage: String? = null
)

data class AboutPageState(
    val config: AboutConfig = AboutConfigRepository.defaultConfig(),
    val selectedChannelId: String = config.defaultChannelId,
    val updateState: UpdateCheckState = UpdateCheckState()
) {
    val activeChannel: UpdateChannelConfig
        get() = config.resolveChannel(selectedChannelId)
}

/**
 * Loads repository info and update channel endpoints from `filesDir/brand/about_config.json`
 * override or bundled `res/raw/about_config.json`, falling back safely to built-in defaults.
 */
object AboutConfigRepository {
    private const val TAG = "AboutConfigRepo"
    const val OVERRIDE_FILE_NAME = "about_config.json"

    fun defaultConfig(): AboutConfig = AboutConfig(
        repository = RepositoryInfoConfig(
            owner = "hazure",
            repo = "AICLauncher",
            title = "hazure/AICLauncher",
            description = "AliceInCradle 移动端启动器，支持版本目录隔离安装、资源捕获队列、内置校验与运行环境扩展。",
            licenseBadge = "MIT",
            repoUrl = "https://github.com/hazure/AICLauncher"
        ),
        defaultChannelId = "main",
        channels = listOf(
            UpdateChannelConfig(
                id = "main",
                label = "Main 稳定版",
                shortLabel = "Main",
                description = "检查 GitHub 正式 Release",
                strategy = UpdateCheckStrategy.RELEASE_STABLE,
                endpointUrl = "https://api.github.com/repos/hazure/AICLauncher/releases/latest",
                fallbackPageUrl = "https://github.com/hazure/AICLauncher/releases"
            ),
            UpdateChannelConfig(
                id = "dev",
                label = "Dev 测试版",
                shortLabel = "Dev",
                description = "检查 GitHub Pre-release 预发布",
                strategy = UpdateCheckStrategy.RELEASE_PRERELEASE,
                endpointUrl = "https://api.github.com/repos/hazure/AICLauncher/releases?per_page=10",
                fallbackPageUrl = "https://github.com/hazure/AICLauncher/releases"
            ),
            UpdateChannelConfig(
                id = "nocheck_dev",
                label = "Nocheck_dev 超前测试版",
                shortLabel = "Nocheck_dev",
                description = "检查 nocheck_dev 分支最新提交与版本状态",
                strategy = UpdateCheckStrategy.BRANCH_COMMIT,
                endpointUrl = "https://api.github.com/repos/hazure/AICLauncher/commits/nocheck_dev",
                versionManifestUrl = "https://raw.githubusercontent.com/hazure/AICLauncher/nocheck_dev/client/android/app/build.gradle.kts",
                fallbackPageUrl = "https://github.com/hazure/AICLauncher/tree/nocheck_dev"
            )
        )
    )

    fun parse(json: String): AboutConfig? {
        val fallback = defaultConfig()
        return try {
            val root = JSONObject(json)
            val repoObj = root.optJSONObject("repository")
            val repo = if (repoObj != null) {
                val repoUrl = repoObj.optString("repoUrl").trim()
                    .takeIf { it.startsWith("https://") || it.startsWith("http://") }
                    ?: fallback.repository.repoUrl
                RepositoryInfoConfig(
                    owner = repoObj.optString("owner").trim().ifEmpty { fallback.repository.owner },
                    repo = repoObj.optString("repo").trim().ifEmpty { fallback.repository.repo },
                    title = repoObj.optString("title").trim().ifEmpty { fallback.repository.title },
                    description = repoObj.optString("description").trim().ifEmpty { fallback.repository.description },
                    licenseBadge = repoObj.optString("licenseBadge").trim().ifEmpty { fallback.repository.licenseBadge },
                    repoUrl = repoUrl
                )
            } else {
                fallback.repository
            }

            val updateObj = root.optJSONObject("update")
            val channelsArr = updateObj?.optJSONArray("channels")
            val parsedChannels = buildList {
                if (channelsArr != null) {
                    for (i in 0 until channelsArr.length()) {
                        val obj = channelsArr.optJSONObject(i) ?: continue
                        val id = obj.optString("id").trim()
                        val label = obj.optString("label").trim()
                        val endpoint = obj.optString("endpointUrl").trim()
                            .takeIf { it.startsWith("https://") || it.startsWith("http://") }
                            ?: continue
                        if (id.isEmpty() || label.isEmpty()) continue
                        val fallbackUrl = obj.optString("fallbackPageUrl").trim()
                            .takeIf { it.startsWith("https://") || it.startsWith("http://") }
                            ?: repo.repoUrl
                        val versionManifest = obj.optString("versionManifestUrl").trim()
                            .takeIf { it.startsWith("https://") || it.startsWith("http://") }
                        add(
                            UpdateChannelConfig(
                                id = id,
                                label = label,
                                shortLabel = obj.optString("shortLabel").trim().ifEmpty { label },
                                description = obj.optString("description").trim(),
                                strategy = UpdateCheckStrategy.fromRaw(obj.optString("strategy")),
                                endpointUrl = endpoint,
                                versionManifestUrl = versionManifest,
                                fallbackPageUrl = fallbackUrl
                            )
                        )
                    }
                }
            }.ifEmpty { fallback.channels }

            val requestedDefault = updateObj?.optString("defaultChannelId")?.trim().orEmpty()
            val resolvedDefault = parsedChannels
                .firstOrNull { it.id.equals(requestedDefault, ignoreCase = true) }
                ?.id
                ?: parsedChannels.first().id

            AboutConfig(
                repository = repo,
                defaultChannelId = resolvedDefault,
                channels = parsedChannels
            )
        } catch (e: JSONException) {
            AppLogger.w(TAG, "Malformed about_config manifest", e)
            null
        }
    }

    fun load(context: Context, @RawRes rawRes: Int = R.raw.about_config): AboutConfig {
        val app = context.applicationContext
        try {
            val override = File(File(app.filesDir, BrandAssetProvider.BRAND_DIR), OVERRIDE_FILE_NAME)
            if (override.isFile) {
                parse(override.readText(Charsets.UTF_8))?.let { return it }
            }
        } catch (e: IOException) {
            AppLogger.w(TAG, "Failed reading about_config override", e)
        } catch (e: SecurityException) {
            AppLogger.w(TAG, "Permission denied reading about_config override", e)
        }
        return try {
            app.resources.openRawResource(rawRes).use { input ->
                parse(input.readBytes().toString(Charsets.UTF_8)) ?: defaultConfig()
            }
        } catch (e: IOException) {
            AppLogger.w(TAG, "Failed reading bundled about_config", e)
            defaultConfig()
        } catch (e: Resources.NotFoundException) {
            AppLogger.w(TAG, "Bundled about_config resource missing", e)
            defaultConfig()
        }
    }
}

interface UpdateChannelStore {
    fun loadSelectedChannelId(): String?
    fun saveSelectedChannelId(channelId: String)
}

class SharedPrefsUpdateChannelStore(context: Context) : UpdateChannelStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun loadSelectedChannelId(): String? {
        return try {
            prefs.getString(KEY_SELECTED_CHANNEL, null)?.trim()?.takeIf { it.isNotEmpty() }
        } catch (e: Exception) {
            AppLogger.w(TAG, "Failed reading persisted update channel", e)
            null
        }
    }

    override fun saveSelectedChannelId(channelId: String) {
        try {
            prefs.edit().putString(KEY_SELECTED_CHANNEL, channelId.trim()).apply()
        } catch (e: Exception) {
            AppLogger.w(TAG, "Failed persisting update channel", e)
        }
    }

    private companion object {
        const val TAG = "UpdateChannelStore"
        const val PREFS_NAME = "aicl_update_prefs"
        const val KEY_SELECTED_CHANNEL = "selected_update_channel_id"
    }
}

data class UpdateHttpResponse(
    val statusCode: Int,
    val body: String
)

fun interface UpdateHttpClient {
    fun get(url: String): UpdateHttpResponse
}

class DefaultUpdateHttpClient : UpdateHttpClient {
    override fun get(url: String): UpdateHttpResponse {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Accept", "application/vnd.github+json, text/plain, */*")
        }
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            UpdateHttpResponse(statusCode = code, body = body)
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 8_000
        private const val READ_TIMEOUT_MS = 8_000
        private const val USER_AGENT = "AICL-Android-Updater/1.0"
    }
}

object AppVersionComparator {
    private val VERSION_CORE_REGEX = Regex("""^(\d+)(?:\.(\d+))?(?:\.(\d+))?(.*)$""")
    private val GRADLE_VERSION_NAME_REGEX = Regex("""versionName\s*=\s*"([^"]+)"""")
    private val GRADLE_VERSION_CODE_REGEX = Regex("""versionCode\s*=\s*(\d+)""")
    private val MESSAGE_VERSION_REGEX = Regex("""(?<![\d.])v?(\d+\.\d+\.\d+[a-zA-Z0-9._-]*)""")

    private data class ParsedVersion(
        val major: Int,
        val minor: Int,
        val patch: Int,
        val letterSuffix: String,
        val preTag: String
    )

    fun normalizeVersionLabel(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""
        return if (trimmed.startsWith("v", ignoreCase = true)) trimmed else "v$trimmed"
    }

    fun compare(remoteRaw: String, currentRaw: String): Int {
        val remote = parse(remoteRaw)
        val current = parse(currentRaw)
        if (remote == null || current == null) {
            return remoteRaw.trim().removePrefix("v").removePrefix("V")
                .compareTo(currentRaw.trim().removePrefix("v").removePrefix("V"), ignoreCase = true)
        }
        if (remote.major != current.major) return remote.major.compareTo(current.major)
        if (remote.minor != current.minor) return remote.minor.compareTo(current.minor)
        if (remote.patch != current.patch) return remote.patch.compareTo(current.patch)
        if (remote.letterSuffix != current.letterSuffix) {
            return remote.letterSuffix.compareTo(current.letterSuffix)
        }
        // Same core & letter suffix: a pre-release qualifier (e.g. -beta) sorts before final release
        return when {
            remote.preTag.isEmpty() && current.preTag.isNotEmpty() -> 1
            remote.preTag.isNotEmpty() && current.preTag.isEmpty() -> -1
            else -> remote.preTag.compareTo(current.preTag, ignoreCase = true)
        }
    }

    fun extractVersionFromManifestText(rawText: String): Pair<String?, Long?> {
        val trimmed = rawText.trim()
        if (trimmed.startsWith("{")) {
            val obj = runCatching { JSONObject(trimmed) }.getOrNull()
            if (obj != null) {
                val verName = obj.optString("versionName").trim().takeIf { it.isNotEmpty() }
                val verCode = if (obj.has("versionCode")) obj.optLong("versionCode").takeIf { it > 0L } else null
                return verName to verCode
            }
        }
        val verName = GRADLE_VERSION_NAME_REGEX.find(rawText)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
        val verCode = GRADLE_VERSION_CODE_REGEX.find(rawText)?.groupValues?.getOrNull(1)?.toLongOrNull()
        return verName to verCode
    }

    fun extractVersionFromText(text: String?): String? {
        if (text.isNullOrBlank()) return null
        return MESSAGE_VERSION_REGEX.find(text)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun parse(raw: String): ParsedVersion? {
        val cleaned = raw.trim().removePrefix("v").removePrefix("V")
        if (cleaned.isEmpty()) return null
        val dashIdx = cleaned.indexOf('-')
        val corePart = if (dashIdx >= 0) cleaned.substring(0, dashIdx) else cleaned
        val preTag = if (dashIdx >= 0) cleaned.substring(dashIdx + 1).trim() else ""
        val match = VERSION_CORE_REGEX.matchEntire(corePart) ?: return null
        val major = match.groupValues[1].toIntOrNull() ?: return null
        val minor = match.groupValues[2].toIntOrNull() ?: 0
        val patch = match.groupValues[3].toIntOrNull() ?: 0
        val suffix = match.groupValues[4].trim().lowercase(Locale.ROOT)
        return ParsedVersion(major = major, minor = minor, patch = patch, letterSuffix = suffix, preTag = preTag)
    }
}

open class AppUpdateChecker(
    private val httpClient: UpdateHttpClient = DefaultUpdateHttpClient(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    open suspend fun checkUpdate(
        channel: UpdateChannelConfig,
        currentVersionName: String,
        currentVersionCode: Long,
        repository: RepositoryInfoConfig
    ): UpdateCheckState = withContext(ioDispatcher) {
        try {
            when (channel.strategy) {
                UpdateCheckStrategy.RELEASE_STABLE -> checkStableRelease(channel, currentVersionName, repository)
                UpdateCheckStrategy.RELEASE_PRERELEASE -> checkPreRelease(channel, currentVersionName, repository)
                UpdateCheckStrategy.BRANCH_COMMIT -> checkBranchCommit(channel, currentVersionName, currentVersionCode, repository)
            }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            AppLogger.w(TAG, "Update check failed unexpectedly", t, "channel" to channel.id)
            UpdateCheckState(
                phase = UpdateCheckPhase.ERROR,
                checkedChannelId = channel.id,
                errorMessage = "检查更新失败：${t.message ?: "网络请求异常"}"
            )
        }
    }

    private fun checkStableRelease(
        channel: UpdateChannelConfig,
        currentVersionName: String,
        repository: RepositoryInfoConfig
    ): UpdateCheckState {
        val resp = httpClient.get(channel.endpointUrl)
        if (resp.statusCode == 404) {
            return UpdateCheckState(
                phase = UpdateCheckPhase.UP_TO_DATE,
                checkedChannelId = channel.id,
                latestVersionLabel = AppVersionComparator.normalizeVersionLabel(currentVersionName),
                summary = "当前仓库尚未发布正式 Release（${channel.label}）",
                downloadUrl = channel.fallbackPageUrl.ifBlank { repository.repoUrl }
            )
        }
        val err = validateHttpResponse(resp, channel)
        if (err != null) return err

        val releaseObj = parseReleaseObject(resp.body, preferPreRelease = false)
            ?: return UpdateCheckState(
                phase = UpdateCheckPhase.UP_TO_DATE,
                checkedChannelId = channel.id,
                latestVersionLabel = AppVersionComparator.normalizeVersionLabel(currentVersionName),
                summary = "当前暂无可用的正式 Release 发布",
                downloadUrl = channel.fallbackPageUrl.ifBlank { repository.repoUrl }
            )
        return evaluateReleaseObject(releaseObj, channel, currentVersionName, repository)
    }

    private fun checkPreRelease(
        channel: UpdateChannelConfig,
        currentVersionName: String,
        repository: RepositoryInfoConfig
    ): UpdateCheckState {
        val resp = httpClient.get(channel.endpointUrl)
        if (resp.statusCode == 404) {
            return UpdateCheckState(
                phase = UpdateCheckPhase.UP_TO_DATE,
                checkedChannelId = channel.id,
                latestVersionLabel = AppVersionComparator.normalizeVersionLabel(currentVersionName),
                summary = "当前尚未发布 Pre-release 测试版",
                downloadUrl = channel.fallbackPageUrl.ifBlank { repository.repoUrl }
            )
        }
        val err = validateHttpResponse(resp, channel)
        if (err != null) return err

        val preRelease = parseReleaseObject(resp.body, preferPreRelease = true)
            ?: return UpdateCheckState(
                phase = UpdateCheckPhase.UP_TO_DATE,
                checkedChannelId = channel.id,
                latestVersionLabel = AppVersionComparator.normalizeVersionLabel(currentVersionName),
                summary = "当前暂无 Pre-release 测试版发布",
                downloadUrl = channel.fallbackPageUrl.ifBlank { repository.repoUrl }
            )
        return evaluateReleaseObject(preRelease, channel, currentVersionName, repository)
    }

    private fun checkBranchCommit(
        channel: UpdateChannelConfig,
        currentVersionName: String,
        currentVersionCode: Long,
        repository: RepositoryInfoConfig
    ): UpdateCheckState {
        val resp = httpClient.get(channel.endpointUrl)
        val err = validateHttpResponse(resp, channel)
        if (err != null) return err

        val root = JSONObject(resp.body)
        val fullSha = root.optString("sha").trim()
        val shortSha = fullSha.take(7).ifEmpty { "--" }
        val commitHtmlUrl = root.optString("html_url").trim()
            .takeIf { it.startsWith("http://") || it.startsWith("https://") }
            ?: channel.fallbackPageUrl.ifBlank { repository.repoUrl }

        val commitObj = root.optJSONObject("commit")
        val rawMsg = commitObj?.optString("message")?.trim().orEmpty()
        val firstLineMsg = rawMsg.lineSequence().firstOrNull()?.trim().orEmpty()
        val committedAt = commitObj?.optJSONObject("committer")?.optString("date")?.trim()
            ?.ifEmpty { null }
            ?: commitObj?.optJSONObject("author")?.optString("date")?.trim()?.ifEmpty { null }

        val manifestPair = channel.versionManifestUrl?.let { manifestUrl ->
            runCatching {
                val manifestResp = httpClient.get(manifestUrl)
                if (manifestResp.statusCode in 200..299) {
                    AppVersionComparator.extractVersionFromManifestText(manifestResp.body)
                } else {
                    null
                }
            }.onFailure { err ->
                AppLogger.w(TAG, "Optional version manifest lookup failed", err, "channel" to channel.id)
            }.getOrNull()
        }

        val remoteVerName = manifestPair?.first ?: AppVersionComparator.extractVersionFromText(firstLineMsg)
        val remoteVerCode = manifestPair?.second

        val isCodeNewer = remoteVerCode != null && currentVersionCode > 0L && remoteVerCode > currentVersionCode
        val isNameNewer = !remoteVerName.isNullOrBlank() &&
            AppVersionComparator.compare(remoteVerName, currentVersionName) > 0
        val hasNewerBranchBuild = isCodeNewer || isNameNewer

        val displayVersion = remoteVerName?.let { AppVersionComparator.normalizeVersionLabel(it) }
            ?: AppVersionComparator.normalizeVersionLabel(currentVersionName)
        val summaryText = buildString {
            append("最新提交 ").append(shortSha)
            if (remoteVerName != null) {
                append(" · 分支版本 ").append(displayVersion)
            }
            if (firstLineMsg.isNotEmpty()) {
                append("\n").append(firstLineMsg)
            }
        }

        return UpdateCheckState(
            phase = if (hasNewerBranchBuild) UpdateCheckPhase.UPDATE_AVAILABLE else UpdateCheckPhase.UP_TO_DATE,
            checkedChannelId = channel.id,
            latestVersionLabel = displayVersion,
            commitShortSha = shortSha,
            summary = summaryText,
            publishedAt = committedAt,
            downloadUrl = commitHtmlUrl
        )
    }

    private fun evaluateReleaseObject(
        obj: JSONObject,
        channel: UpdateChannelConfig,
        currentVersionName: String,
        repository: RepositoryInfoConfig
    ): UpdateCheckState {
        val tagName = obj.optString("tag_name").trim()
        val releaseName = obj.optString("name").trim()
        val remoteVerRaw = tagName.ifEmpty { releaseName }
        if (remoteVerRaw.isEmpty()) {
            return UpdateCheckState(
                phase = UpdateCheckPhase.ERROR,
                checkedChannelId = channel.id,
                errorMessage = "检查失败：未解析到有效版本号"
            )
        }
        val normalizedLatest = AppVersionComparator.normalizeVersionLabel(remoteVerRaw)
        val htmlUrl = obj.optString("html_url").trim()
            .takeIf { it.startsWith("http://") || it.startsWith("https://") }
            ?: channel.fallbackPageUrl.ifBlank { repository.repoUrl }
        val apkAssetUrl = pickApkAssetUrl(obj.optJSONArray("assets"))
        val publishedAt = obj.optString("published_at").trim().takeIf { it.isNotEmpty() }
        val notes = obj.optString("body").trim().lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .take(3)
            .joinToString("\n")
            .ifEmpty { releaseName }

        val isNewer = AppVersionComparator.compare(remoteVerRaw, currentVersionName) > 0
        return UpdateCheckState(
            phase = if (isNewer) UpdateCheckPhase.UPDATE_AVAILABLE else UpdateCheckPhase.UP_TO_DATE,
            checkedChannelId = channel.id,
            latestVersionLabel = normalizedLatest,
            summary = notes.ifEmpty { null },
            publishedAt = publishedAt,
            downloadUrl = apkAssetUrl ?: htmlUrl
        )
    }

    private fun parseReleaseObject(body: String, preferPreRelease: Boolean): JSONObject? {
        val trimmed = body.trim()
        if (trimmed.isEmpty()) return null
        return if (trimmed.startsWith("[")) {
            val arr = JSONArray(trimmed)
            val candidates = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
                .filter { !it.optBoolean("draft", false) }
            if (preferPreRelease) {
                candidates.firstOrNull { it.optBoolean("prerelease", false) }
            } else {
                candidates.firstOrNull { !it.optBoolean("prerelease", false) }
            }
        } else {
            val obj = JSONObject(trimmed)
            if (obj.optBoolean("draft", false)) return null
            if (preferPreRelease && !obj.optBoolean("prerelease", false)) return null
            if (!preferPreRelease && obj.optBoolean("prerelease", false)) return null
            obj
        }
    }

    private fun pickApkAssetUrl(assets: JSONArray?): String? {
        if (assets == null) return null
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val url = asset.optString("browser_download_url").trim()
            val name = asset.optString("name").trim()
            if ((url.startsWith("https://") || url.startsWith("http://")) &&
                (name.endsWith(".apk", ignoreCase = true) || url.endsWith(".apk", ignoreCase = true))
            ) {
                return url
            }
        }
        return null
    }

    private fun validateHttpResponse(
        resp: UpdateHttpResponse,
        channel: UpdateChannelConfig
    ): UpdateCheckState? {
        if (resp.statusCode in 200..299) return null
        val msg = when {
            resp.statusCode == 403 || resp.statusCode == 429 -> "GitHub API 请求频率受限 (HTTP ${resp.statusCode})，请稍后重试"
            resp.statusCode == 404 -> "远端更新地址未找到 (${channel.label})"
            else -> "检查更新失败 (HTTP ${resp.statusCode})，请稍后重试"
        }
        return UpdateCheckState(
            phase = UpdateCheckPhase.ERROR,
            checkedChannelId = channel.id,
            errorMessage = msg
        )
    }

    companion object {
        private const val TAG = "AppUpdateChecker"
    }
}
