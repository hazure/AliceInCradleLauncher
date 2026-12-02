package com.aliceincradle.launcher.runtime

import com.aliceincradle.launcher.capability.AicpAssetDeployer
import com.aliceincradle.launcher.capability.DependencyAssetSpec
import com.aliceincradle.launcher.logging.AppLogger
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

class AssetDownloadException(
    val code: String,
    message: String,
    cause: Throwable? = null
) : IOException(message, cause)

data class AssetDownloadProgress(
    val assetId: String,
    val bytesRead: Long,
    val totalBytes: Long,
    val percent: Int,
    val activeUrl: String
)

data class AssetDownloadResult(
    val file: File,
    val sourceUrl: String,
    val sha256: String,
    val bytesWritten: Long
)

data class HttpStreamResponse(
    val statusCode: Int,
    val contentLength: Long,
    val redirectLocation: String? = null,
    val bodyStream: InputStream? = null,
    private val closeAction: () -> Unit = {}
) : Closeable {
    override fun close() {
        try {
            bodyStream?.close()
        } catch (t: Throwable) {
            AppLogger.w("AICL_DL_HTTP", "Failed closing response body stream", t)
        } finally {
            try {
                closeAction()
            } catch (t: Throwable) {
                AppLogger.w("AICL_DL_HTTP", "Failed disconnecting HTTP transport", t)
            }
        }
    }
}

interface AssetHttpTransport {
    fun open(url: String, connectTimeoutMs: Int, readTimeoutMs: Int): HttpStreamResponse
}

object HttpUrlConnectionAssetTransport : AssetHttpTransport {
    override fun open(url: String, connectTimeoutMs: Int, readTimeoutMs: Int): HttpStreamResponse {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            requestMethod = "GET"
            setRequestProperty("User-Agent", "AICL-Runtime-Provisioner/1.0")
            setRequestProperty("Accept", "*/*")
        }
        conn.connect()
        val code = conn.responseCode
        val location = conn.getHeaderField("Location")?.trim()?.takeIf { it.isNotEmpty() }
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val contentLength = conn.contentLengthLong
        return HttpStreamResponse(
            statusCode = code,
            contentLength = contentLength,
            redirectLocation = location,
            bodyStream = stream,
            closeAction = { conn.disconnect() }
        )
    }
}

/**
 * Streaming HTTP asset downloader with manual 301/302/303/307/308 redirect following,
 * primary + mirror failover, `.part` atomic writes, cancellation cleanup, and SHA-256 verification.
 */
class RuntimeAssetDownloader(
    private val transport: AssetHttpTransport = HttpUrlConnectionAssetTransport,
    private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
    private val maxRedirects: Int = DEFAULT_MAX_REDIRECTS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    suspend fun download(
        spec: DependencyAssetSpec,
        targetFile: File,
        onProgress: (AssetDownloadProgress) -> Unit = {}
    ): AssetDownloadResult = withContext(ioDispatcher) {
        val urls = spec.candidateUrls()
        if (urls.isEmpty()) {
            throw AssetDownloadException(
                code = "NO_DOWNLOAD_URLS",
                message = "组件 ${spec.displayName} 未配置任何下载地址"
            )
        }

        // Fast-path: if targetFile already exists and matches expectedSha256, reuse it cleanly.
        if (targetFile.isFile && targetFile.length() > 0L && spec.expectedSha256.isNotBlank()) {
            val existingSha = AicpAssetDeployer.computeSha256(targetFile)
            if (existingSha.equals(spec.expectedSha256, ignoreCase = true)) {
                onProgress(
                    AssetDownloadProgress(
                        assetId = spec.id,
                        bytesRead = targetFile.length(),
                        totalBytes = targetFile.length(),
                        percent = 100,
                        activeUrl = urls.first()
                    )
                )
                return@withContext AssetDownloadResult(
                    file = targetFile,
                    sourceUrl = urls.first(),
                    sha256 = existingSha,
                    bytesWritten = targetFile.length()
                )
            }
        }

        val parent = targetFile.parentFile
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw AssetDownloadException(
                code = "TARGET_DIR_CREATE_FAILED",
                message = "无法创建下载目录: ${parent.absolutePath}"
            )
        }

        val errors = mutableListOf<String>()
        for (candidateUrl in urls) {
            coroutineContext.ensureActive()
            try {
                return@withContext downloadSingleSource(
                    spec = spec,
                    startUrl = candidateUrl,
                    targetFile = targetFile,
                    onProgress = onProgress
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val errMsg = "${candidateUrl}: ${t.message ?: t.javaClass.simpleName}"
                errors += errMsg
                AppLogger.w(TAG, "Download attempt failed; trying next mirror if available", t, "assetId" to spec.id, "url" to candidateUrl)
            }
        }

        throw AssetDownloadException(
            code = "ALL_SOURCES_FAILED",
            message = "下载 ${spec.displayName} 失败（已尝试 ${urls.size} 个源）: ${errors.joinToString(" | ")}"
        )
    }

    private suspend fun downloadSingleSource(
        spec: DependencyAssetSpec,
        startUrl: String,
        targetFile: File,
        onProgress: (AssetDownloadProgress) -> Unit
    ): AssetDownloadResult {
        val partFile = File(targetFile.parentFile ?: targetFile.absoluteFile.parentFile, "${targetFile.name}.part")
        if (partFile.exists() && !partFile.delete()) {
            throw AssetDownloadException("PART_CLEANUP_FAILED", "无法清理旧的临时文件: ${partFile.absolutePath}")
        }

        var currentUrl = startUrl
        var hops = 0
        var finalResponse: HttpStreamResponse? = null

        try {
            while (true) {
                coroutineContext.ensureActive()
                if (!currentUrl.startsWith("https://", ignoreCase = true)) {
                    throw AssetDownloadException(
                        code = "INSECURE_HTTP_URL",
                        message = "拒绝非 HTTPS 下载地址: $currentUrl"
                    )
                }
                val resp = transport.open(currentUrl, connectTimeoutMs, readTimeoutMs)
                if (resp.statusCode in REDIRECT_CODES) {
                    val loc = resp.redirectLocation
                    resp.close()
                    if (loc.isNullOrBlank()) {
                        throw AssetDownloadException("REDIRECT_WITHOUT_LOCATION", "HTTP ${resp.statusCode} 缺少 Location 跳转头")
                    }
                    hops++
                    if (hops > maxRedirects) {
                        throw AssetDownloadException("TOO_MANY_REDIRECTS", "重定向次数超过上限 ($maxRedirects)")
                    }
                    val nextUrl = resolveRedirectUrl(currentUrl, loc)
                    if (!nextUrl.startsWith("https://", ignoreCase = true)) {
                        throw AssetDownloadException(
                            code = "INSECURE_REDIRECT_DOWNGRADE",
                            message = "拒绝降级重定向到非 HTTPS 地址: $nextUrl"
                        )
                    }
                    currentUrl = nextUrl
                    continue
                }
                if (resp.statusCode !in 200..299) {
                    val code = resp.statusCode
                    resp.close()
                    throw AssetDownloadException("HTTP_ERROR_$code", "服务器返回错误状态码 HTTP $code")
                }
                finalResponse = resp
                break
            }

            val response = finalResponse
                ?: throw AssetDownloadException("EMPTY_RESPONSE", "下载响应为空")
            val body = response.bodyStream
                ?: throw AssetDownloadException("EMPTY_STREAM", "下载响应流为空")
            val expectedTotal = when {
                response.contentLength > 0L -> response.contentLength
                spec.sizeBytes > 0L -> spec.sizeBytes
                else -> -1L
            }

            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(STREAM_BUFFER_BYTES)
            var bytesRead = 0L
            var lastReportedPct = -1

            FileOutputStream(partFile).use { output ->
                while (true) {
                    coroutineContext.ensureActive()
                    val n = body.read(buffer)
                    if (n <= 0) break
                    output.write(buffer, 0, n)
                    digest.update(buffer, 0, n)
                    bytesRead += n

                    val pct = if (expectedTotal > 0L) {
                        ((bytesRead * 100L) / expectedTotal).toInt().coerceIn(0, 100)
                    } else {
                        0
                    }
                    if (pct != lastReportedPct || lastReportedPct < 0) {
                        lastReportedPct = pct
                        onProgress(
                            AssetDownloadProgress(
                                assetId = spec.id,
                                bytesRead = bytesRead,
                                totalBytes = expectedTotal,
                                percent = pct,
                                activeUrl = currentUrl
                            )
                        )
                    }
                }
                output.fd.sync()
            }

            if (bytesRead <= 0L) {
                throw AssetDownloadException("EMPTY_FILE", "下载产物为空文件 (0 bytes)")
            }

            val actualSha = digest.digest().joinToString("") { byte ->
                "%02x".format(Locale.ROOT, byte.toInt() and 0xFF)
            }
            if (spec.expectedSha256.isNotBlank() &&
                !actualSha.equals(spec.expectedSha256, ignoreCase = true)
            ) {
                throw AssetDownloadException(
                    code = "SHA256_MISMATCH",
                    message = "${spec.displayName} SHA-256 校验失败 (expected=${spec.expectedSha256.take(12)}..., actual=${actualSha.take(12)}...)"
                )
            }

            if (targetFile.exists() && !targetFile.delete()) {
                throw AssetDownloadException("TARGET_REPLACE_FAILED", "无法替换既有文件: ${targetFile.absolutePath}")
            }
            if (!partFile.renameTo(targetFile)) {
                throw AssetDownloadException("ATOMIC_RENAME_FAILED", "无法原子落盘下载文件至 ${targetFile.absolutePath}")
            }

            onProgress(
                AssetDownloadProgress(
                    assetId = spec.id,
                    bytesRead = bytesRead,
                    totalBytes = if (expectedTotal > 0L) expectedTotal else bytesRead,
                    percent = 100,
                    activeUrl = currentUrl
                )
            )

            return AssetDownloadResult(
                file = targetFile,
                sourceUrl = currentUrl,
                sha256 = actualSha,
                bytesWritten = bytesRead
            )
        } catch (t: Throwable) {
            if (partFile.exists()) {
                partFile.delete()
            }
            throw t
        } finally {
            finalResponse?.close()
        }
    }

    private fun resolveRedirectUrl(baseUrl: String, location: String): String {
        return try {
            URL(URL(baseUrl), location).toString()
        } catch (t: Throwable) {
            AppLogger.w(TAG, "Failed resolving redirect URL '$location' against '$baseUrl'", t)
            location
        }
    }

    companion object {
        private const val TAG = "AICL_ASSET_DL"
        private const val STREAM_BUFFER_BYTES = 16 * 1024
        const val DEFAULT_CONNECT_TIMEOUT_MS = 15_000
        const val DEFAULT_READ_TIMEOUT_MS = 30_000
        const val DEFAULT_MAX_REDIRECTS = 8
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
    }
}
