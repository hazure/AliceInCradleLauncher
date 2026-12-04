package com.aliceincradle.launcher.data

import com.aliceincradle.launcher.logging.AppLogger

import android.content.Context
import android.os.Environment
import android.util.Log
import com.aliceincradle.launcher.bridge.ArchiveContainer
import com.aliceincradle.launcher.bridge.ArchiveMagicDetector
import com.aliceincradle.launcher.bridge.GameSourceResolver
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.security.MessageDigest
import kotlinx.coroutines.delay
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

fun interface CatalogHttpClient {
    fun fetchText(url: String): String
}

class DefaultCatalogHttpClient : CatalogHttpClient {
    override fun fetchText(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Accept", "application/vnd.github+json, application/json")
        }
        return try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IOException("HTTP $code from $url")
            }
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val READ_TIMEOUT_MS = 10_000
        private const val USER_AGENT = "AICL-Android/0.1.0a"
    }
}

/**
 * Fetches real remote catalog items from public GitHub raw JSON or GitHub Releases API.
 * Never falls back to hardcoded mock items on network failure.
 */
open class RemoteCatalogFetcher(
    private val httpClient: CatalogHttpClient = DefaultCatalogHttpClient(),
    private val cacheFileProvider: () -> File? = { null }
) {
    open fun fetchCatalog(downloadDir: File?): Result<List<DownloadCatalogItem>> {
        var lastError: Throwable? = null
        val effectiveCacheFile = runCatching { cacheFileProvider() }.getOrNull()
        for (url in CATALOG_CANDIDATE_URLS) {
            try {
                val rawJson = httpClient.fetchText(url)
                val items = parseCatalogJson(rawJson, downloadDir)
                if (items.isNotEmpty()) {
                    persistCatalogCache(rawJson, effectiveCacheFile)
                    return Result.success(items)
                }
            } catch (t: Throwable) {
                lastError = t
                SafeProbeIo.warn(TAG, "Remote catalog fetch failed for $url: ${t.message}", t)
            }
        }

        if (effectiveCacheFile != null && effectiveCacheFile.isFile && effectiveCacheFile.length() > 0L) {
            try {
                val cachedJson = effectiveCacheFile.readText(Charsets.UTF_8)
                val cachedItems = parseCatalogJson(cachedJson, downloadDir)
                if (cachedItems.isNotEmpty()) {
                    return Result.success(cachedItems)
                }
            } catch (t: Throwable) {
                lastError = t
                SafeProbeIo.warn(TAG, "Failed reading cached catalog file: ${t.message}", t)
            }
        }

        return Result.failure(
            IOException("索引获取失败，请检查网络或稍后重试", lastError)
        )
    }

    private fun persistCatalogCache(rawJson: String, cacheFile: File?) {
        try {
            if (cacheFile == null) return
            cacheFile.parentFile?.mkdirs()
            val tmp = File(cacheFile.parentFile, "${cacheFile.name}.tmp")
            tmp.writeText(rawJson, Charsets.UTF_8)
            if (cacheFile.exists()) cacheFile.delete()
            if (!tmp.renameTo(cacheFile)) {
                tmp.copyTo(cacheFile, overwrite = true)
                tmp.delete()
            }
        } catch (t: Throwable) {
            SafeProbeIo.warn(TAG, "Failed persisting catalog cache: ${t.message}", t)
        }
    }

    internal open fun parseCatalogJson(
        rawJson: String,
        downloadDir: File?
    ): List<DownloadCatalogItem> = parseCatalogJson(rawJson, downloadDir, CatalogParserConfig())

    internal fun parseCatalogJson(
        rawJson: String,
        downloadDir: File?,
        parserConfig: CatalogParserConfig
    ): List<DownloadCatalogItem> {
        val trimmed = rawJson.trim()
        val rootObj: JSONObject?
        val array: JSONArray
        if (trimmed.startsWith("[")) {
            rootObj = null
            array = JSONArray(trimmed)
        } else {
            rootObj = JSONObject(trimmed)
            array = rootObj.optJSONArray("items") ?: rootObj.optJSONArray("resources") ?: JSONArray()
        }
        val schemaVersion = rootObj?.optInt("schemaVersion", 1) ?: 1
        val result = mutableListOf<DownloadCatalogItem>()
        val seenIds = HashSet<String>()

        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val item = parseSingleCatalogObject(
                obj = obj,
                index = i,
                schemaVersion = schemaVersion,
                downloadDir = downloadDir,
                parserConfig = parserConfig,
                defaultCategoryIfMissing = null,
                defaultSourceIfMissing = null,
                enforceComponentContract = false
            ) ?: continue
            if (seenIds.add(item.id)) {
                result += item
            }
        }

        val componentsArray = rootObj?.optJSONArray("components")
        if (componentsArray != null && componentsArray.length() > 0) {
            for (i in 0 until componentsArray.length()) {
                val obj = componentsArray.optJSONObject(i) ?: continue
                if (!obj.optBoolean("enabled", true)) continue
                val item = parseSingleCatalogObject(
                    obj = obj,
                    index = i,
                    schemaVersion = schemaVersion.coerceAtLeast(2),
                    downloadDir = downloadDir,
                    parserConfig = parserConfig,
                    defaultCategoryIfMissing = "AICP",
                    defaultSourceIfMissing = "GITHUB",
                    enforceComponentContract = true
                ) ?: continue
                if (seenIds.add(item.id)) {
                    result += item
                }
            }
        }
        return result
    }

    internal fun parseComponentsManifestAsCatalogItems(
        rawJson: String,
        downloadDir: File?
    ): List<DownloadCatalogItem> {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) return emptyList()
        val array = if (trimmed.startsWith("[")) {
            JSONArray(trimmed)
        } else {
            JSONObject(trimmed).optJSONArray("components") ?: return emptyList()
        }
        val parserConfig = CatalogParserConfig()
        val result = mutableListOf<DownloadCatalogItem>()
        val seenIds = HashSet<String>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            if (!obj.optBoolean("enabled", true)) continue
            val item = parseSingleCatalogObject(
                obj = obj,
                index = i,
                schemaVersion = 2,
                downloadDir = downloadDir,
                parserConfig = parserConfig,
                defaultCategoryIfMissing = "AICP",
                defaultSourceIfMissing = "GITHUB",
                enforceComponentContract = true
            ) ?: continue
            if (seenIds.add(item.id)) {
                result += item
            }
        }
        return result
    }

    private fun parseSingleCatalogObject(
        obj: JSONObject,
        index: Int,
        schemaVersion: Int,
        downloadDir: File?,
        parserConfig: CatalogParserConfig,
        defaultCategoryIfMissing: String?,
        defaultSourceIfMissing: String?,
        enforceComponentContract: Boolean
    ): DownloadCatalogItem? {
        val id = optCleanString(obj, "id")?.takeIf { it.isNotBlank() } ?: "remote-item-$index"
        val title = optCleanString(obj, "name", "title")?.takeIf { it.isNotBlank() } ?: id
        val version = optCleanString(obj, "version").orEmpty()
        val summary = optCleanString(obj, "summary", "description").orEmpty()
        val iconUrl = optCleanString(obj, "iconUrl", "icon_url")?.takeIf { it.isNotBlank() }
        val downloadUrl = optCleanString(obj, "downloadUrl", "download_url", "url").orEmpty()
        val sourceUrl = optCleanString(obj, "sourceUrl", "source_url")?.takeIf { it.isNotBlank() }
        val originalUrl = optCleanString(obj, "originalUrl", "original_url")?.takeIf { it.isNotBlank() }
        val repostNote = optCleanString(obj, "repostNote", "repost_note")?.takeIf { it.isNotBlank() }
        val rawFileName = optCleanString(obj, "fileName", "file_name")?.takeIf { it.isNotBlank() }
            ?: downloadUrl.substringAfterLast('/').substringBefore('?').ifBlank { "$id.zip" }
        val fileName = runCatching { URLDecoder.decode(rawFileName, "UTF-8") }.getOrDefault(rawFileName)

        val rawCategory = optCleanString(obj, "category")
            ?.takeIf { it.isNotBlank() }
            ?: defaultCategoryIfMissing
            ?: if (schemaVersion < 2) "VANILLA_GAME" else ""
        val categoryEnum = if (parserConfig.coerceInputValues) {
            CatalogCategory.fromRaw(rawCategory)
        } else {
            runCatching { CatalogCategory.valueOf(rawCategory.uppercase(Locale.ROOT)) }.getOrDefault(CatalogCategory.UNKNOWN)
        }

        val rawChannel = optCleanString(obj, "channel", "versionChannel", "stability")
            ?.takeIf { it.isNotBlank() }
            ?: if (schemaVersion < 2 || defaultCategoryIfMissing != null) "STABLE" else ""
        val channelEnum = if (parserConfig.coerceInputValues) {
            CatalogChannel.fromRaw(rawChannel)
        } else {
            runCatching { CatalogChannel.valueOf(rawChannel.uppercase(Locale.ROOT)) }.getOrDefault(CatalogChannel.UNKNOWN)
        }

        val rawSourceType = optCleanString(obj, "sourceType", "source_type")
            ?: defaultSourceIfMissing
            ?: ""
        val parsedSourceType = if (parserConfig.coerceInputValues) {
            CatalogSourceType.fromRaw(rawSourceType)
        } else {
            runCatching { CatalogSourceType.valueOf(rawSourceType.uppercase(Locale.ROOT)) }.getOrDefault(CatalogSourceType.UNKNOWN)
        }
        val effectiveSourceType = if (rawSourceType.isBlank() && schemaVersion < 2) {
            if (categoryEnum == CatalogCategory.VANILLA_GAME || downloadUrl.isBlank()) {
                CatalogSourceType.OFFICIAL_WEB
            } else {
                CatalogSourceType.MIRROR_WEB
            }
        } else {
            parsedSourceType
        }

        val rawOriginType = optCleanString(obj, "originType", "origin_type").orEmpty()
        val originTypeEnum = if (parserConfig.coerceInputValues) {
            CatalogOriginType.fromRaw(rawOriginType)
        } else {
            runCatching { CatalogOriginType.valueOf(rawOriginType.uppercase(Locale.ROOT)) }.getOrDefault(CatalogOriginType.UNKNOWN)
        }

        val license = optCleanString(obj, "license").orEmpty()
        val author = optCleanString(obj, "author")?.takeIf { it.isNotBlank() }
            ?: if (schemaVersion < 2) "NanameHacha@Cicini" else "未知作者"
        val releaseDate = optCleanString(obj, "releaseDate", "release_date").orEmpty()
        val sha256 = optCleanString(obj, "sha256", "expectedSha256", "manifestSha256")
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?.lowercase(Locale.ROOT)
        val sizeBytes = obj.optLong("sizeBytes", 0L).coerceAtLeast(0L)
        val sizeText = optCleanString(obj, "sizeLabel", "size").orEmpty()

        val hasConcreteVersion = version.isNotBlank() && !version.equals("latest", ignoreCase = true)
        val hasValidSha = sha256 != null && SHA256_REGEX.matches(sha256)
        if (enforceComponentContract && (!hasConcreteVersion || !hasValidSha || downloadUrl.isBlank())) {
            return null
        }

        val aicpContractError: String? = if (categoryEnum == CatalogCategory.AICP) {
            when {
                !hasConcreteVersion -> "AICP 组件必须声明具体版本号（严禁 latest 或空值）"
                sha256 != null && !SHA256_REGEX.matches(sha256) -> "AICP 组件 SHA-256 格式无效（需 64 位十六进制）"
                else -> null
            }
        } else {
            null
        }

        val compatibleVersions = buildList {
            val arr = obj.optJSONArray("compatibleGameVersions")
            if (arr != null) {
                for (idx in 0 until arr.length()) {
                    if (!arr.isNull(idx)) {
                        arr.optString(idx)?.trim()?.takeIf { it.isNotEmpty() }?.let(::add)
                    }
                }
            }
        }

        val tagsArray = obj.optJSONArray("tags")
        val tags = buildList {
            if (tagsArray != null) {
                for (t in 0 until tagsArray.length()) {
                    if (!tagsArray.isNull(t)) {
                        tagsArray.optString(t)?.trim()?.takeIf { it.isNotBlank() }?.let(::add)
                    }
                }
            }
            if (isEmpty()) {
                add(categoryEnum.displayLabel(rawCategory))
                if (version.isNotBlank()) add(if (version.startsWith("v", ignoreCase = true)) version else "v$version")
                add(channelEnum.displayLabel(rawChannel))
            }
        }

        val componentRole = optCleanString(obj, "componentRole", "role")
            ?: when {
                categoryEnum == CatalogCategory.AICP && id == "aicp" -> "non_visual_engine"
                categoryEnum == CatalogCategory.AICP && id.contains("wine") -> "non_visual_runtime"
                categoryEnum == CatalogCategory.AICP && id.contains("box64") -> "non_visual_translator"
                categoryEnum == CatalogCategory.AICP && id.contains("dxvk") -> "non_visual_graphics_layer"
                categoryEnum == CatalogCategory.AICP && id.contains("dac") -> "display_bridge_layer"
                categoryEnum == CatalogCategory.VANILLA_GAME -> "visual_game_payload"
                else -> ""
            }
        val requiredDependencies = buildList {
            val depArr = obj.optJSONArray("requiredDependencies") ?: obj.optJSONArray("dependencies")
            if (depArr != null) {
                for (idx in 0 until depArr.length()) {
                    val strVal = depArr.optString(idx, "").trim()
                    if (strVal.isNotEmpty() && !strVal.startsWith("{")) {
                        add(strVal)
                    } else {
                        val depObj = depArr.optJSONObject(idx)
                        val depId = depObj?.optString("id", "")?.trim().orEmpty()
                        val depVer = depObj?.optString("version", "")?.trim().orEmpty()
                        if (depId.isNotEmpty()) {
                            if (depVer.equals("latest", ignoreCase = true)) {
                                add("$depId@latest")
                            } else if (depVer.isNotEmpty()) {
                                add("$depId@$depVer")
                            } else {
                                add(depId)
                            }
                        }
                    }
                }
            }
        }
        val providesLayoutGeneration = obj.optBoolean(
            "providesLayoutGeneration",
            categoryEnum == CatalogCategory.AICP && componentRole == "non_visual_engine"
        )

        val localFile = downloadDir?.let { File(it, fileName) }
        val isDownloaded = localFile != null && localFile.exists() && localFile.length() > 0L
        val status = when {
            aicpContractError != null -> DownloadContentStatus.DISABLED
            isDownloaded -> DownloadContentStatus.DOWNLOADED
            else -> DownloadContentStatus.AVAILABLE
        }

        return DownloadCatalogItem(
            id = id,
            title = title,
            tags = tags,
            sizeLabel = when {
                sizeBytes > 0L -> formatFileSize(sizeBytes)
                sizeText.isNotBlank() -> sizeText
                else -> "未知大小"
            },
            sizeBytes = sizeBytes,
            status = status,
            iconUrl = iconUrl,
            appName = optCleanString(obj, "appName") ?: "AIC",
            versionChannel = channelEnum.displayLabel(rawChannel),
            category = categoryEnum.displayLabel(rawCategory),
            isCompatibleVersion = obj.optBoolean("isCompatibleVersion", true) && aicpContractError == null,
            isFeatured = obj.optBoolean("isFeatured", defaultCategoryIfMissing == null),
            author = author,
            description = summary,
            downloadUrl = downloadUrl,
            fileName = fileName,
            localFilePath = if (isDownloaded) localFile?.absolutePath else null,
            progressPercent = if (isDownloaded) 100 else 0,
            errorMessage = aicpContractError,
            version = version,
            summary = summary,
            categoryEnum = categoryEnum,
            channelEnum = channelEnum,
            sourceTypeEnum = effectiveSourceType,
            originTypeEnum = originTypeEnum,
            rawCategory = rawCategory,
            rawChannel = rawChannel,
            rawSourceType = rawSourceType,
            rawOriginType = rawOriginType,
            sourceUrl = sourceUrl,
            originalUrl = originalUrl,
            repostNote = repostNote,
            license = license,
            releaseDate = releaseDate,
            sha256 = sha256,
            compatibleGameVersions = compatibleVersions,
            componentRole = componentRole,
            requiredDependencies = requiredDependencies,
            providesLayoutGeneration = providesLayoutGeneration
        )
    }

    private fun optCleanString(obj: JSONObject, vararg keys: String): String? {
        for (key in keys) {
            if (obj.has(key) && !obj.isNull(key)) {
                val raw = obj.optString(key, "").trim()
                if (raw.isNotEmpty() && !raw.equals("null", ignoreCase = true)) {
                    return raw
                }
            }
        }
        return null
    }

    companion object {
        private const val TAG = "RemoteCatalogFetcher"
        private val SHA256_REGEX = Regex("^[0-9a-f]{64}$")
        const val RAW_CATALOG_URL = "https://raw.githubusercontent.com/hazure/AICLauncher/nocheck_dev/catalog.json"
        val CATALOG_CANDIDATE_URLS = listOf(
            RAW_CATALOG_URL,
            "https://cdn.jsdelivr.net/gh/hazure/AICLauncher@nocheck_dev/catalog.json"
        )

        fun resolveCatalogCacheFile(context: Context?): File? {
            return context?.filesDir?.let { File(File(it, "catalog"), "catalog_cache.json") }
        }
    }
}

enum class DownloadSourceChannel {
    WEBVIEW_MAIN,
    HTTP_FALLBACK,
    CATALOG_FALLBACK
}

data class DownloadRequest(
    val itemId: String,
    val url: String,
    val destFile: File,
    val expectedBytes: Long = 0L,
    val expectedSha256: String? = null,
    val sourceChannel: DownloadSourceChannel = DownloadSourceChannel.HTTP_FALLBACK,
    val reResolveUrl: (suspend () -> String?)? = null,
    val preOpenedStream: InputStream? = null,
    val preOpenedContentLength: Long = -1L,
    val requireArchiveMagic: Boolean = true
)

interface DownloadProgressListener {
    fun onStarted(itemId: String)
    fun onProgress(itemId: String, downloadedBytes: Long, totalBytes: Long, percent: Int)
    fun onCompleted(itemId: String, file: File)
    fun onFailed(itemId: String, errorMessage: String)
    fun onCancelled(itemId: String) {}
}

/**
 * Concurrent download queue backed by Kotlin Coroutine [Channel] and [HttpURLConnection].
 */
class DownloadQueueManager(
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    workerCount: Int = 2,
    private val streamDownloader: suspend (DownloadRequest, DownloadProgressListener) -> Unit = { req, listener ->
        downloadViaHttpUrlConnection(req, listener)
    }
) {
    private val queue = Channel<DownloadRequest>(Channel.UNLIMITED)
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val activePartFiles = ConcurrentHashMap<String, File>()
    @Volatile
    private var listener: DownloadProgressListener? = null

    init {
        repeat(workerCount.coerceAtLeast(1)) {
            scope.launch(ioDispatcher) {
                for (request in queue) {
                    val job = coroutineContext[Job]
                    if (job != null) {
                        activeJobs[request.itemId] = job
                    }
                    val partFile = File(request.destFile.parentFile, "${request.destFile.name}.part")
                    activePartFiles[request.itemId] = partFile
                    try {
                        runCatching {
                            AppLogger.i(
                                "AICL_PIPELINE",
                                "phase=DOWNLOAD_START itemId=${request.itemId} sourceKind=${request.sourceChannel.name} fp=${GameSourceResolver.urlFingerprint(request.url)}"
                            )
                        }
                        listener?.onStarted(request.itemId)
                        streamDownloader(request, requireNotNull(listener))
                    } catch (e: CancellationException) {
                        if (partFile.exists()) {
                            partFile.delete()
                        }
                        listener?.onCancelled(request.itemId)
                    } catch (e: Exception) {
                        if (partFile.exists()) {
                            partFile.delete()
                        }
                        SafeProbeIo.warn(TAG, "Download failed for ${request.itemId}", e)
                        listener?.onFailed(request.itemId, e.message ?: "下载失败")
                    } finally {
                        runCatching { request.preOpenedStream?.close() }
                        activeJobs.remove(request.itemId)
                        activePartFiles.remove(request.itemId)
                    }
                }
            }
        }
    }

    fun setListener(progressListener: DownloadProgressListener) {
        this.listener = progressListener
    }

    fun enqueue(request: DownloadRequest) {
        if (queue.trySend(request).isFailure) {
            runCatching { request.preOpenedStream?.close() }
        }
    }

    fun cancel(itemId: String) {
        activeJobs[itemId]?.cancel()
        activePartFiles.remove(itemId)?.let { partFile ->
            if (partFile.exists()) {
                partFile.delete()
            }
        }
    }

    fun close() {
        queue.close()
    }

    companion object {
        private const val TAG = "DownloadQueueManager"
        private const val BUFFER_SIZE = 16 * 1024
        private const val PROGRESS_EMIT_INTERVAL_MS = 120L
        const val CIEN_FALLBACK_URL = "https://ci-en.dlsite.com/creator/12611"
        const val CHROME_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"

        fun resolveDownloadDirectory(context: Context?): File {
            if (context != null) {
                val extDl = runCatching { context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) }.getOrNull()
                if (extDl != null && (extDl.exists() || extDl.mkdirs())) {
                    return extDl
                }
                return File(context.filesDir, "downloads").apply { mkdirs() }
            }
            return File("downloads").apply { mkdirs() }
        }

        private suspend fun downloadFromPreOpenedStream(
            request: DownloadRequest,
            stream: InputStream,
            listener: DownloadProgressListener
        ) {
            val parent = request.destFile.parentFile
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                throw IOException("无法创建下载目录：${parent.absolutePath}")
            }
            val partFile = File(parent, "${request.destFile.name}.part")
            val totalBytes = request.preOpenedContentLength.takeIf { it > 0L } ?: request.expectedBytes
            val buffer = ByteArray(BUFFER_SIZE)
            var downloaded = 0L
            var lastEmitTime = 0L

            stream.use { input ->
                FileOutputStream(partFile, false).use { output ->
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        val now = System.currentTimeMillis()
                        if (now - lastEmitTime >= PROGRESS_EMIT_INTERVAL_MS) {
                            lastEmitTime = now
                            val percent = if (totalBytes > 0L) {
                                ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 99)
                            } else {
                                0
                            }
                            listener.onProgress(request.itemId, downloaded, totalBytes, percent)
                        }
                    }
                }
            }

            verifyMagicAndFinalize(
                partFile = partFile,
                destFile = request.destFile,
                expectedSha256 = request.expectedSha256,
                fp = "",
                requireArchiveMagic = request.requireArchiveMagic
            ).getOrThrow()
            listener.onProgress(request.itemId, downloaded, totalBytes.coerceAtLeast(downloaded), 100)
            listener.onCompleted(request.itemId, request.destFile)
        }

        private suspend fun downloadViaHttpUrlConnection(
            request: DownloadRequest,
            listener: DownloadProgressListener
        ) {
            if (request.preOpenedStream != null) {
                downloadFromPreOpenedStream(request, request.preOpenedStream, listener)
                return
            }
            val parent = request.destFile.parentFile
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                throw IOException("无法创建下载目录：${parent.absolutePath}")
            }
            val partFile = File(parent, "${request.destFile.name}.part")
            var currentUrl = request.url
            var currentFp = GameSourceResolver.urlFingerprint(currentUrl)
            var reResolvedOnce = false
            var transientAttempt = 0

            while (true) {
                coroutineContext.ensureActive()
                if (partFile.isFile && request.expectedBytes > 0L && partFile.length() >= request.expectedBytes) {
                    partFile.delete()
                }
                val existingBytes = if (partFile.isFile) partFile.length() else 0L
                val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 15_000
                    readTimeout = 20_000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", CHROME_USER_AGENT)
                    if (existingBytes > 0L) {
                        setRequestProperty("Range", "bytes=$existingBytes-")
                    }
                }
                try {
                    val code = conn.responseCode
                    if (code in 200..299) {
                        val isResume = code == HttpURLConnection.HTTP_PARTIAL && existingBytes > 0L
                        val contentLen = conn.contentLengthLong.takeIf { it > 0L } ?: 0L
                        val totalBytes = if (isResume && contentLen > 0L) {
                            existingBytes + contentLen
                        } else if (contentLen > 0L) {
                            contentLen
                        } else {
                            request.expectedBytes
                        }
                        val buffer = ByteArray(BUFFER_SIZE)
                        var downloaded = if (isResume) existingBytes else 0L
                        var lastEmitTime = 0L

                        conn.inputStream.use { input ->
                            FileOutputStream(partFile, isResume).use { output ->
                                while (true) {
                                    coroutineContext.ensureActive()
                                    val read = input.read(buffer)
                                    if (read <= 0) break
                                    output.write(buffer, 0, read)
                                    downloaded += read
                                    val now = System.currentTimeMillis()
                                    if (now - lastEmitTime >= PROGRESS_EMIT_INTERVAL_MS) {
                                        lastEmitTime = now
                                        val percent = if (totalBytes > 0L) {
                                            ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 99)
                                        } else {
                                            0
                                        }
                                        listener.onProgress(request.itemId, downloaded, totalBytes, percent)
                                    }
                                }
                            }
                        }

                        verifyMagicAndFinalize(
                            partFile = partFile,
                            destFile = request.destFile,
                            expectedSha256 = request.expectedSha256,
                            fp = currentFp,
                            requireArchiveMagic = request.requireArchiveMagic
                        ).getOrThrow()
                        listener.onProgress(request.itemId, downloaded, totalBytes.coerceAtLeast(downloaded), 100)
                        listener.onCompleted(request.itemId, request.destFile)
                        return
                    }

                    when (HttpErrorPolicy.classifyHttpCode(code)) {
                        HttpErrorAction.RE_RESOLVE_LINK -> {
                            if (!reResolvedOnce && request.reResolveUrl != null) {
                                reResolvedOnce = true
                                val refreshed = request.reResolveUrl.invoke()
                                if (refreshed.isNullOrBlank()) {
                                    throw IOException("LINK_UNRESOLVABLE: 重取直链为空")
                                }
                                val newFp = GameSourceResolver.urlFingerprint(refreshed)
                                runCatching {
                                    AppLogger.i("AICL_PIPELINE", "DOWNLOADING http=$code action=RE_RESOLVE_LINK oldFp=$currentFp newFp=$newFp")
                                }
                                if (newFp == currentFp) {
                                    throw IOException("LINK_UNRESOLVABLE: 取链未能刷新，可能短码失效或网络受限")
                                }
                                currentUrl = refreshed
                                currentFp = newFp
                                continue
                            }
                            throw IOException("LINK_EXPIRED: HTTP $code")
                        }
                        HttpErrorAction.RETRY_WITH_BACKOFF -> {
                            if (transientAttempt < HttpErrorPolicy.MAX_TRANSIENT_RETRIES) {
                                val delayMs = HttpErrorPolicy.BACKOFF_DELAYS_MS.getOrElse(transientAttempt) { 4_000L }
                                transientAttempt++
                                delay(delayMs)
                                continue
                            }
                            throw IOException("DOWNLOAD_FAILED: HTTP $code")
                        }
                        HttpErrorAction.FAIL_FAST -> {
                            throw IOException("DOWNLOAD_FAILED: HTTP $code")
                        }
                    }
                } catch (e: CancellationException) {
                    if (partFile.exists()) partFile.delete()
                    throw e
                } catch (e: IOException) {
                    if (e.message?.startsWith("LINK_EXPIRED") == true ||
                        e.message?.startsWith("CHECKSUM_MISMATCH") == true ||
                        e.message?.startsWith("DOWNLOAD_FAILED") == true
                    ) {
                        if (partFile.exists() && e.message?.startsWith("CHECKSUM_MISMATCH") == true) {
                            partFile.delete()
                        }
                        throw e
                    }
                    if (HttpErrorPolicy.classifyException(e) == HttpErrorAction.RETRY_WITH_BACKOFF &&
                        transientAttempt < HttpErrorPolicy.MAX_TRANSIENT_RETRIES
                    ) {
                        val delayMs = HttpErrorPolicy.BACKOFF_DELAYS_MS.getOrElse(transientAttempt) { 4_000L }
                        transientAttempt++
                        delay(delayMs)
                        continue
                    }
                    throw e
                } finally {
                    conn.disconnect()
                }
            }
        }

        fun verifyMagicAndFinalize(
            partFile: File,
            destFile: File,
            expectedSha256: String?,
            fp: String,
            magicDetector: ArchiveMagicDetector = ArchiveMagicDetector(),
            requireArchiveMagic: Boolean = true
        ): Result<File> {
            return runCatching {
                val container = magicDetector.detectContainer(partFile)
                runCatching {
                    AppLogger.i(
                        "AICL_PIPELINE",
                        "VERIFYING_MAGIC container=$container bytes=${partFile.length()} fp=$fp"
                    )
                }
                if (container == ArchiveContainer.CF_CHALLENGE_HTML) {
                    partFile.delete()
                    throw IOException("CF_CHALLENGE_HTML: 命中 Cloudflare 挑战页，非压缩包文件")
                }
                if (container == ArchiveContainer.UNKNOWN && requireArchiveMagic) {
                    partFile.delete()
                    throw IOException("NOT_ARCHIVE: 下载产物非有效 7z/zip 压缩包")
                }
                if (!expectedSha256.isNullOrBlank()) {
                    val actualSha = computeSha256(partFile)
                    if (!actualSha.equals(expectedSha256, ignoreCase = true)) {
                        runCatching {
                            AppLogger.w(
                                "AICL_PIPELINE",
                                "CHECKSUM_MISMATCH expected=$expectedSha256 actual=$actualSha bytes=${partFile.length()} fp=$fp"
                            )
                        }
                        partFile.delete()
                        throw IOException("CHECKSUM_MISMATCH: 文件哈希校验失败")
                    }
                }
                destFile.parentFile?.mkdirs()
                if (destFile.exists()) {
                    destFile.delete()
                }
                if (!partFile.renameTo(destFile)) {
                    partFile.copyTo(destFile, overwrite = true)
                    partFile.delete()
                }
                destFile
            }
        }

        private fun computeSha256(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(16 * 1024)
            FileInputStream(file).use { input ->
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    md.update(buf, 0, read)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
