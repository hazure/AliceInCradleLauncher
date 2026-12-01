package com.aliceincradle.launcher.capability

import com.aliceincradle.launcher.runtime.AssetDownloadProgress
import com.aliceincradle.launcher.runtime.RuntimeAssetDownloader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale

class AicpNoExecException(
    message: String,
    cause: Throwable? = null
) : IOException(message, cause)

enum class AicpDeployStatus {
    READY_NATIVE,
    READY_FILES,
    UNINITIALIZED,
    NOEXEC_BLOCKED
}

data class AicpProbeResult(
    val status: AicpDeployStatus,
    val binaryFile: File?,
    val source: AicpBinarySource,
    val buildMode: AicpBuildMode,
    val message: String
) {
    val isReady: Boolean
        get() = status == AicpDeployStatus.READY_NATIVE || status == AicpDeployStatus.READY_FILES
}

/**
 * Dual-build AICP binary prober, streaming SHA-256 verifier, and atomic deployer.
 * - Debug (`DEBUG_BUNDLED`): uses `nativeLibraryDir/libaicp.so` directly in place (zero copy into `files/`).
 * - Release (`RELEASE_ON_DEMAND`): reports `UNINITIALIZED` until confirmed, then downloads `aicp` into private `files/`.
 */
object AicpAssetDeployer {
    private const val STREAM_BUFFER_BYTES = 8 * 1024

    fun probeAicpStatus(
        pathProvider: StoragePathProvider,
        buildMode: AicpBuildMode
    ): AicpProbeResult {
        val nativeCandidate = pathProvider.aicpNativeBinaryFile
        if (nativeCandidate != null && nativeCandidate.isFile && nativeCandidate.canExecute()) {
            return AicpProbeResult(
                status = AicpDeployStatus.READY_NATIVE,
                binaryFile = nativeCandidate,
                source = AicpBinarySource.NATIVE_LIB,
                buildMode = buildMode,
                message = "已就绪 (原生 nativeLibraryDir/libaicp.so)"
            )
        }

        val fallbackCandidate = pathProvider.aicpFallbackBinaryFile
        if (fallbackCandidate.isFile) {
            if (!fallbackCandidate.canExecute()) {
                fallbackCandidate.setExecutable(true, false)
            }
            return if (fallbackCandidate.canExecute()) {
                AicpProbeResult(
                    status = AicpDeployStatus.READY_FILES,
                    binaryFile = fallbackCandidate,
                    source = AicpBinarySource.FILES_FALLBACK,
                    buildMode = buildMode,
                    message = "已就绪 (私有目录 files/aicp/aicp)"
                )
            } else {
                AicpProbeResult(
                    status = AicpDeployStatus.NOEXEC_BLOCKED,
                    binaryFile = null,
                    source = AicpBinarySource.MISSING,
                    buildMode = buildMode,
                    message = "私有目录二进制无法授予可执行权限 (Android W^X / noexec 限制)"
                )
            }
        }

        val uninitHint = when (buildMode) {
            AicpBuildMode.DEBUG_BUNDLED -> "未初始化：未找到内置 libaicp.so，可自动下载补齐"
            AicpBuildMode.RELEASE_ON_DEMAND -> "未初始化：按需下载 AICP 引擎后可用"
        }
        return AicpProbeResult(
            status = AicpDeployStatus.UNINITIALIZED,
            binaryFile = null,
            source = AicpBinarySource.MISSING,
            buildMode = buildMode,
            message = uninitHint
        )
    }

    /**
     * Provisions the AICP executable according to [buildMode]:
     * - If `nativeLibraryDir/libaicp.so` is already executable, returns it directly WITHOUT copying to `files/`.
     * - Otherwise downloads from soft-coded [spec] into cache `.part`, verifies SHA-256, deploys atomically to
     *   `files/aicp/aicp`, sets executable permission, and validates executability cleanly.
     */
    suspend fun provisionAicpBinary(
        pathProvider: StoragePathProvider,
        spec: DependencyAssetSpec,
        buildMode: AicpBuildMode,
        downloader: RuntimeAssetDownloader,
        onProgress: (AssetDownloadProgress) -> Unit = {}
    ): AicpProbeResult {
        val current = probeAicpStatus(pathProvider, buildMode)
        if (current.status == AicpDeployStatus.READY_NATIVE) {
            onProgress(
                AssetDownloadProgress(
                    assetId = spec.id,
                    bytesRead = current.binaryFile?.length() ?: 0L,
                    totalBytes = current.binaryFile?.length() ?: 0L,
                    percent = 100,
                    activeUrl = "native://libaicp.so"
                )
            )
            return current
        }

        val targetFile = pathProvider.aicpFallbackBinaryFile
        if (current.status == AicpDeployStatus.READY_FILES &&
            targetFile.isFile &&
            (spec.expectedSha256.isBlank() || verifySha256(targetFile, spec.expectedSha256))
        ) {
            onProgress(
                AssetDownloadProgress(
                    assetId = spec.id,
                    bytesRead = targetFile.length(),
                    totalBytes = targetFile.length(),
                    percent = 100,
                    activeUrl = "files://aicp"
                )
            )
            return current
        }

        val cachedDownload = File(pathProvider.depsCacheDir, spec.archiveName.ifBlank { StoragePathProvider.AICP_BINARY_NAME })
        try {
            downloader.download(spec = spec, targetFile = cachedDownload, onProgress = onProgress)
            val deployed = deployFallbackBinary(
                source = cachedDownload,
                target = targetFile,
                expectedSha256 = spec.expectedSha256.takeIf { it.isNotBlank() }
            )
            if (!deployed.canExecute()) {
                throw AicpNoExecException(
                    "已下载 AICP 引擎但系统拒绝授予执行权限 (Android 10+ W^X / noexec)，请改用内置 libaicp.so 的构建包"
                )
            }
            return AicpProbeResult(
                status = AicpDeployStatus.READY_FILES,
                binaryFile = deployed,
                source = AicpBinarySource.FILES_FALLBACK,
                buildMode = buildMode,
                message = "已下载并校验就绪 (${deployed.name})"
            )
        } finally {
            if (cachedDownload.exists()) {
                cachedDownload.delete()
            }
        }
    }

    fun computeSha256(file: File): String {
        if (!file.isFile) {
            throw IOException("Cannot compute SHA-256 for missing file: ${file.absolutePath}")
        }
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(STREAM_BUFFER_BYTES)
        FileInputStream(file).use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { byte ->
            "%02x".format(Locale.ROOT, byte.toInt() and 0xFF)
        }
    }

    fun verifySha256(file: File, expectedSha256: String): Boolean {
        val normalizedExpected = expectedSha256.trim().lowercase(Locale.ROOT)
        if (normalizedExpected.isEmpty() || !file.isFile) return false
        return computeSha256(file) == normalizedExpected
    }

    fun deployFallbackBinary(
        source: File,
        target: File,
        expectedSha256: String? = null
    ): File {
        if (!source.isFile) {
            throw IOException("AICP source binary does not exist: ${source.absolutePath}")
        }
        val parent = target.parentFile
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw IOException("Failed to create AICP target directory: ${parent.absolutePath}")
        }
        val tempFile = File(parent ?: target.absoluteFile.parentFile, "${target.name}.tmp")
        if (tempFile.exists() && !tempFile.delete()) {
            throw IOException("Failed to clean stale temp file: ${tempFile.absolutePath}")
        }
        try {
            val buffer = ByteArray(STREAM_BUFFER_BYTES)
            FileInputStream(source).use { input ->
                FileOutputStream(tempFile).use { output ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                    }
                    output.fd.sync()
                }
            }
            if (!expectedSha256.isNullOrBlank() && !verifySha256(tempFile, expectedSha256)) {
                throw IOException("SHA-256 mismatch while deploying AICP binary to ${target.absolutePath}")
            }
            tempFile.setExecutable(true, false)
            if (target.exists() && !target.delete()) {
                throw IOException("Failed to replace existing AICP binary: ${target.absolutePath}")
            }
            if (!tempFile.renameTo(target)) {
                throw IOException("Failed to atomically move ${tempFile.absolutePath} -> ${target.absolutePath}")
            }
            target.setExecutable(true, false)
            return target
        } catch (t: Throwable) {
            if (tempFile.exists()) {
                tempFile.delete()
            }
            throw t
        }
    }
}
