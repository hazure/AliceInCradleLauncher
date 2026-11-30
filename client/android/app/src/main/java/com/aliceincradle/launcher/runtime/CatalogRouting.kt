package com.aliceincradle.launcher.runtime

import com.aliceincradle.launcher.bridge.ArchiveContainer
import com.aliceincradle.launcher.bridge.ArchiveMagicDetector
import com.aliceincradle.launcher.capability.StoragePathProvider as CapabilityStoragePathProvider
import com.aliceincradle.launcher.data.CatalogCategory
import com.aliceincradle.launcher.data.CatalogSourceType
import com.aliceincradle.launcher.data.DownloadCatalogItem
import com.aliceincradle.launcher.logging.AppLogger
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import java.util.zip.ZipInputStream

enum class SourceDownloadStrategy {
    IN_APP_CAPTURE,
    DIRECT_HTTP,
    EXTERNAL_NETDISK_PAGE
}

data class SourceRouteDecision(
    val strategy: SourceDownloadStrategy,
    val targetUrl: String? = null,
    val reason: String
)

object CatalogSourceRouter {
    private val DIRECT_ARCHIVE_SUFFIXES = listOf(".7z", ".zip", ".tar.gz", ".tgz", ".tar.xz", ".dll", ".exe", ".bin", ".apk")

    @Suppress("DEPRECATION")
    fun decide(item: DownloadCatalogItem): SourceRouteDecision {
        val cleanDownload = item.downloadUrl.trim().takeIf { it.startsWith("http://") || it.startsWith("https://") }
        val cleanSource = item.sourceUrl?.trim()?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
        return when (item.sourceTypeEnum) {
            CatalogSourceType.OFFICIAL_WEB -> SourceRouteDecision(
                strategy = SourceDownloadStrategy.IN_APP_CAPTURE,
                targetUrl = cleanSource,
                reason = "OFFICIAL_WEB 通过应用内捕获引擎取链"
            )
            CatalogSourceType.GITHUB,
            CatalogSourceType.GITEE,
            CatalogSourceType.MIRROR_WEB -> if (cleanDownload != null) {
                SourceRouteDecision(
                    strategy = SourceDownloadStrategy.DIRECT_HTTP,
                    targetUrl = cleanDownload,
                    reason = "${item.sourceTypeEnum.label} 直链流式下载"
                )
            } else {
                SourceRouteDecision(
                    strategy = SourceDownloadStrategy.EXTERNAL_NETDISK_PAGE,
                    targetUrl = cleanSource,
                    reason = "未配置直链，跳转发布页"
                )
            }
            CatalogSourceType.NETDISK -> {
                val isDirectFileUrl = cleanDownload != null &&
                    DIRECT_ARCHIVE_SUFFIXES.any { cleanDownload.substringBefore('?').lowercase(Locale.ROOT).endsWith(it) }
                if (isDirectFileUrl) {
                    SourceRouteDecision(
                        strategy = SourceDownloadStrategy.DIRECT_HTTP,
                        targetUrl = cleanDownload,
                        reason = "NETDISK 直链流式下载"
                    )
                } else {
                    SourceRouteDecision(
                        strategy = SourceDownloadStrategy.EXTERNAL_NETDISK_PAGE,
                        targetUrl = cleanSource ?: cleanDownload,
                        reason = "网盘分享链接，引导外部页面提取"
                    )
                }
            }
            CatalogSourceType.UNKNOWN -> if (item.categoryEnum == CatalogCategory.VANILLA_GAME || cleanDownload == null) {
                SourceRouteDecision(
                    strategy = SourceDownloadStrategy.IN_APP_CAPTURE,
                    targetUrl = cleanSource,
                    reason = "未知来源回退捕获流程"
                )
            } else {
                SourceRouteDecision(
                    strategy = SourceDownloadStrategy.DIRECT_HTTP,
                    targetUrl = cleanDownload,
                    reason = "未知来源直链流式下载"
                )
            }
        }
    }
}

enum class InstallTargetKind {
    GAME_DIR,
    MODS_DIR,
    COMPONENTS_DIR
}

data class InstallTargetPlan(
    val kind: InstallTargetKind,
    val targetDir: File,
    val stagingDir: File
)

data class ExtractProgress(
    val processedEntries: Int,
    val processedBytes: Long,
    val totalBytes: Long
) {
    val percent: Int
        get() = if (totalBytes > 0L) ((processedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100) else 0
}

data class ExtractedEntryExpectation(
    val relativePath: String,
    val expectedSize: Long,
    val expectedCrc32: Long? = null
)

data class ExtractManifest(
    val strippedRootDir: String? = null,
    val entries: List<ExtractedEntryExpectation> = emptyList()
)

class InstallVerificationException(message: String, cause: Throwable? = null) : IOException(message, cause)

interface PluggableArchiveExtractor {
    val id: String
    val displayName: String
    val supportedExtensions: Set<String>
    fun isAvailable(): Boolean
    fun extractWithManifest(
        archiveFile: File,
        destDir: File,
        onProgress: (ExtractProgress) -> Unit = {}
    ): ExtractManifest
}

object CatalogExtractorRegistry {
    private const val TAG = "AICL_INSTALL"
    private val extractors = ConcurrentHashMap<String, PluggableArchiveExtractor>()
    private val magicDetector = ArchiveMagicDetector()

    init {
        register(BuiltinZipExtractor())
        register(ExternalSevenZipCliExtractor())
    }

    fun register(extractor: PluggableArchiveExtractor) {
        extractors[extractor.id] = extractor
    }

    fun unregister(id: String) {
        extractors.remove(id)
    }

    fun resolveForFile(file: File): PluggableArchiveExtractor? {
        val ext = if (file.isFile) {
            when (magicDetector.detectContainer(file)) {
                ArchiveContainer.SEVEN_Z -> "7z"
                ArchiveContainer.ZIP -> "zip"
                else -> file.extension.lowercase(Locale.ROOT)
            }
        } else {
            file.extension.lowercase(Locale.ROOT)
        }
        return extractors.values.firstOrNull { ext in it.supportedExtensions && it.isAvailable() }
            ?: extractors.values.firstOrNull { ext in it.supportedExtensions }
    }

    fun validateZipSlip(destDir: File, entryName: String): File {
        if (entryName.contains('\u0000')) {
            throw IOException("Zip-Slip blocked: invalid entry name")
        }
        val normalized = entryName.replace('\\', '/').trimStart('/')
        val canonicalRoot = destDir.canonicalFile
        val target = File(canonicalRoot, normalized).canonicalFile
        val rootPath = canonicalRoot.path
        val targetPath = target.path
        if (targetPath != rootPath && !targetPath.startsWith(rootPath + File.separator)) {
            throw IOException("Zip-Slip blocked: $entryName")
        }
        return target
    }

    fun stripSingleRootDirIfNeeded(destDir: File): String? {
        val children = destDir.listFiles()?.filter { it.name != "__MACOSX" } ?: return null
        if (children.size != 1 || !children[0].isDirectory) return null
        val singleDir = children[0]
        val innerChildren = singleDir.listFiles() ?: return null
        if (innerChildren.isEmpty()) return null

        val strippedName = singleDir.name
        val stagingDir = File(destDir, ".__strip_root_${System.nanoTime()}")
        val sourceDir = if (singleDir.renameTo(stagingDir)) stagingDir else singleDir
        try {
            sourceDir.listFiles()?.forEach { child ->
                val target = File(destDir, child.name)
                if (target.exists() && target.canonicalPath != child.canonicalPath) {
                    target.deleteRecursively()
                }
                if (!child.renameTo(target)) {
                    child.copyRecursively(target, overwrite = true)
                    child.deleteRecursively()
                }
            }
            if (!sourceDir.deleteRecursively()) {
                AppLogger.w(TAG, "Failed cleaning single root staging dir", null, "dir" to sourceDir.name)
            }
            return strippedName
        } catch (t: Throwable) {
            AppLogger.w(TAG, "Failed stripping single root dir", t, "destDir" to destDir.name)
            throw t
        }
    }

    internal fun remapEntriesAfterStrip(
        entries: List<ExtractedEntryExpectation>,
        strippedRoot: String?
    ): List<ExtractedEntryExpectation> {
        if (strippedRoot.isNullOrBlank()) return entries
        val prefix = "$strippedRoot/"
        return entries.map { entry ->
            val clean = entry.relativePath.replace('\\', '/').trimStart('/')
            val remapped = if (clean.startsWith(prefix)) clean.removePrefix(prefix) else clean
            entry.copy(relativePath = remapped)
        }
    }
}

class BuiltinZipExtractor : PluggableArchiveExtractor {
    override val id: String = "extractor.zip_builtin"
    override val displayName: String = "内置 ZIP 解压器"
    override val supportedExtensions: Set<String> = setOf("zip")

    override fun isAvailable(): Boolean = true

    override fun extractWithManifest(
        archiveFile: File,
        destDir: File,
        onProgress: (ExtractProgress) -> Unit
    ): ExtractManifest {
        if (!archiveFile.isFile || !archiveFile.canRead()) {
            throw IOException("归档文件不可读: ${archiveFile.name}")
        }
        if (!destDir.exists() && !destDir.mkdirs()) {
            throw IOException("无法创建解压目录: ${destDir.absolutePath}")
        }
        val totalBytes = archiveFile.length().coerceAtLeast(1L)
        var processedEntries = 0
        var processedBytes = 0L
        var lastEmitMs = 0L
        var lastEmitPercent = -1
        val buffer = ByteArray(STREAM_BUFFER_SIZE)
        val recordedEntries = mutableListOf<ExtractedEntryExpectation>()

        onProgress(ExtractProgress(0, 0L, totalBytes))
        ZipInputStream(FileInputStream(archiveFile)).use { zis ->
            while (true) {
                if (Thread.currentThread().isInterrupted) {
                    throw InterruptedIOException("解压已取消")
                }
                val entry = zis.nextEntry ?: break
                val normalizedPath = entry.name.replace('\\', '/').trimStart('/')
                val target = CatalogExtractorRegistry.validateZipSlip(destDir, normalizedPath)
                var entryWritten = 0L
                if (entry.isDirectory) {
                    target.mkdirs()
                } else {
                    if (target.canonicalFile == destDir.canonicalFile) {
                        throw IOException("非法文件路径: ${entry.name}")
                    }
                    target.parentFile?.mkdirs()
                    FileOutputStream(target).use { out ->
                        while (true) {
                            if (Thread.currentThread().isInterrupted) {
                                throw InterruptedIOException("解压已取消")
                            }
                            val read = zis.read(buffer)
                            if (read <= 0) break
                            out.write(buffer, 0, read)
                            entryWritten += read
                            processedBytes += read
                            val now = System.currentTimeMillis()
                            val pct = ((processedBytes * 100L) / totalBytes).toInt().coerceIn(0, 99)
                            if (pct != lastEmitPercent || now - lastEmitMs >= 100L) {
                                lastEmitMs = now
                                lastEmitPercent = pct
                                onProgress(ExtractProgress(processedEntries, processedBytes.coerceAtMost(totalBytes), totalBytes))
                            }
                        }
                    }
                    val expectedSize = entry.size.takeIf { it >= 0L } ?: entryWritten
                    val expectedCrc = entry.crc.takeIf { it >= 0L }
                    recordedEntries.add(
                        ExtractedEntryExpectation(
                            relativePath = normalizedPath,
                            expectedSize = expectedSize,
                            expectedCrc32 = expectedCrc
                        )
                    )
                }
                processedEntries += 1
                zis.closeEntry()
            }
        }
        val strippedRoot = CatalogExtractorRegistry.stripSingleRootDirIfNeeded(destDir)
        val remapped = CatalogExtractorRegistry.remapEntriesAfterStrip(recordedEntries, strippedRoot)
        onProgress(ExtractProgress(processedEntries, totalBytes, totalBytes))
        return ExtractManifest(strippedRootDir = strippedRoot, entries = remapped)
    }

    companion object {
        const val STREAM_BUFFER_SIZE = 64 * 1024
    }
}

class ExternalSevenZipCliExtractor(
    private val envProvider: () -> Map<String, String> = {
        runCatching { System.getenv() }.getOrDefault(emptyMap())
    }
) : PluggableArchiveExtractor {
    override val id: String = "extractor.seven_z_cli"
    override val displayName: String = "系统 7z CLI 解压器"
    override val supportedExtensions: Set<String> = setOf("7z")

    fun resolveExecutable(): File? {
        val pathDirs = envProvider()["PATH"]
            ?.split(File.pathSeparator)
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            .orEmpty()
        for (dirPath in pathDirs) {
            for (name in listOf("7zz", "7z", "7za")) {
                val candidate = File(dirPath, name)
                if (candidate.isFile && candidate.canExecute()) return candidate
            }
        }
        return null
    }

    override fun isAvailable(): Boolean = resolveExecutable() != null

    override fun extractWithManifest(
        archiveFile: File,
        destDir: File,
        onProgress: (ExtractProgress) -> Unit
    ): ExtractManifest {
        val exe = resolveExecutable()
            ?: throw IOException("未检测到系统 7z 解压组件，请安装 7z 或使用第三方解压工具解压")
        if (!destDir.exists() && !destDir.mkdirs()) {
            throw IOException("无法创建解压目录: ${destDir.absolutePath}")
        }
        val totalBytes = archiveFile.length().coerceAtLeast(1L)
        onProgress(ExtractProgress(0, 0L, totalBytes))
        val process = try {
            ProcessBuilder(exe.absolutePath, "x", "-y", "-o${destDir.absolutePath}", archiveFile.absolutePath)
                .redirectErrorStream(true)
                .start()
        } catch (e: IOException) {
            throw IOException("启动 7z 进程失败: ${e.message}", e)
        } catch (e: SecurityException) {
            throw IOException("无权限启动 7z 进程: ${e.message}", e)
        }
        val output: String
        val finished: Boolean
        val exitCode: Int
        try {
            process.outputStream.close()
            output = process.inputStream.bufferedReader().use { it.readText() }
            finished = process.waitFor(10, TimeUnit.MINUTES)
            if (!finished) {
                process.destroyForcibly()
                throw IOException("7z 解压超时")
            }
            exitCode = process.exitValue()
        } finally {
            runCatching { process.inputStream.close() }.onFailure {
                AppLogger.w("AICL_INSTALL", "Failed closing 7z stdout stream", it)
            }
            runCatching { process.errorStream.close() }.onFailure {
                AppLogger.w("AICL_INSTALL", "Failed closing 7z stderr stream", it)
            }
            runCatching { process.outputStream.close() }.onFailure {
                AppLogger.w("AICL_INSTALL", "Failed closing 7z stdin stream", it)
            }
        }
        if (exitCode != 0) {
            throw IOException("7z 解压失败 (exit=$exitCode): ${output.takeLast(200)}")
        }
        val strippedRoot = CatalogExtractorRegistry.stripSingleRootDirIfNeeded(destDir)
        onProgress(ExtractProgress(1, totalBytes, totalBytes))
        return ExtractManifest(strippedRootDir = strippedRoot)
    }
}

object PostInstallVerifier {
    private const val BUFFER_SIZE = 64 * 1024

    fun verifyArchiveSha256IfConfigured(archiveFile: File, expectedSha256: String?) {
        val cleanExpected = expectedSha256?.trim()?.takeIf { it.isNotEmpty() } ?: return
        if (!archiveFile.isFile || !archiveFile.canRead()) {
            throw InstallVerificationException("校验失败：无法读取文件 ${archiveFile.name}")
        }
        val actual = computeSha256Hex(archiveFile)
        if (!actual.equals(cleanExpected, ignoreCase = true)) {
            throw InstallVerificationException("校验失败：${archiveFile.name} SHA-256 不匹配 (期望 $cleanExpected, 实际 $actual)")
        }
    }

    fun verifyInstalledDir(installDir: File, manifest: ExtractManifest = ExtractManifest()) {
        if (!installDir.exists() || !installDir.isDirectory) {
            throw InstallVerificationException("校验失败：目标目录不存在 (${installDir.name})")
        }
        if (!installDir.canRead()) {
            throw InstallVerificationException("校验失败：目标目录不可读 (${installDir.name})")
        }
        val children = installDir.listFiles()
        if (children == null || children.isEmpty()) {
            throw InstallVerificationException("校验失败：目标目录为空 (${installDir.name})")
        }
        if (manifest.entries.isNotEmpty()) {
            for (entry in manifest.entries) {
                val rel = entry.relativePath.replace('\\', '/').trimStart('/')
                val file = CatalogExtractorRegistry.validateZipSlip(installDir, rel)
                if (!file.isFile || !file.canRead()) {
                    throw InstallVerificationException("校验失败：文件缺失或不可读 ($rel)")
                }
                if (entry.expectedSize >= 0L && file.length() != entry.expectedSize) {
                    throw InstallVerificationException("校验失败：文件大小不匹配 ($rel)")
                }
                val expectedCrc = entry.expectedCrc32
                if (expectedCrc != null) {
                    val actualCrc = computeCrc32(file)
                    if (actualCrc != expectedCrc) {
                        throw InstallVerificationException("校验失败：文件 CRC32 不匹配 ($rel)")
                    }
                }
            }
        } else {
            val readable = installDir.walkTopDown().filter { it.isFile && it.canRead() }.firstOrNull()
            if (readable == null) {
                throw InstallVerificationException("校验失败：目标目录 ${installDir.name} 内无可读文件")
            }
        }
    }

    fun computeCrc32(file: File): Long {
        val crc = CRC32()
        val buf = ByteArray(BUFFER_SIZE)
        FileInputStream(file).use { input ->
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                crc.update(buf, 0, read)
            }
        }
        return crc.value
    }

    fun computeSha256Hex(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(BUFFER_SIZE)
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

object CatalogInstallRouter {
    fun resolvePlan(
        item: DownloadCatalogItem,
        storageProvider: CapabilityStoragePathProvider,
        payloadFile: File,
        fallbackVersion: String? = null,
        strippedRootDir: String? = null
    ): InstallTargetPlan {
        return when (item.categoryEnum) {
            CatalogCategory.VANILLA_GAME,
            CatalogCategory.MODPACK -> {
                val finalDir = storageProvider.gameInstallDir(
                    version = item.version,
                    tags = item.tags,
                    fileName = payloadFile.name,
                    title = item.title,
                    fallbackVersion = fallbackVersion,
                    strippedRootDir = strippedRootDir
                )
                val staging = File(storageProvider.gamesDir, ".installing_${CapabilityStoragePathProvider.sanitizePathSegment(item.id, "game")}")
                InstallTargetPlan(InstallTargetKind.GAME_DIR, finalDir, staging)
            }
            CatalogCategory.MOD,
            CatalogCategory.AICP -> {
                val sub = if (item.categoryEnum == CatalogCategory.AICP) "aicp" else "mod"
                val finalDir = storageProvider.modCategoryDir(sub, item.id)
                val staging = File(storageProvider.modsDir, ".installing_${CapabilityStoragePathProvider.sanitizePathSegment(item.id, "mod")}")
                InstallTargetPlan(InstallTargetKind.MODS_DIR, finalDir, staging)
            }
            CatalogCategory.PYTHON,
            CatalogCategory.DRIVER_PACK,
            CatalogCategory.UNKNOWN -> {
                val sub = when (item.categoryEnum) {
                    CatalogCategory.PYTHON -> "python"
                    CatalogCategory.DRIVER_PACK -> "driver_pack"
                    else -> "unknown"
                }
                val finalDir = storageProvider.componentCategoryDir(sub, item.id, item.version)
                val staging = File(storageProvider.componentsRoot, ".installing_${CapabilityStoragePathProvider.sanitizePathSegment(item.id, "comp")}")
                InstallTargetPlan(InstallTargetKind.COMPONENTS_DIR, finalDir, staging)
            }
        }
    }

    fun installItemPayload(
        item: DownloadCatalogItem,
        payloadFile: File,
        storageProvider: CapabilityStoragePathProvider,
        fallbackVersion: String? = null,
        onProgress: (ExtractProgress) -> Unit = {}
    ): File {
        if (!payloadFile.isFile || !payloadFile.canRead()) {
            throw IOException("未找到已下载的文件: ${payloadFile.name}")
        }
        PostInstallVerifier.verifyArchiveSha256IfConfigured(payloadFile, item.sha256)

        val magic = ArchiveMagicDetector().detectContainer(payloadFile)
        val isArchive = magic == ArchiveContainer.ZIP ||
            magic == ArchiveContainer.SEVEN_Z ||
            payloadFile.extension.lowercase(Locale.ROOT) in setOf("zip", "7z")

        val initialPlan = resolvePlan(item, storageProvider, payloadFile, fallbackVersion)
        val staging = initialPlan.stagingDir.apply { deleteRecursively() }
        var finalDir: File? = null
        try {
            if (isArchive) {
                val extractor = CatalogExtractorRegistry.resolveForFile(payloadFile)
                    ?: throw IOException("不支持的压缩包格式: ${payloadFile.extension}")
                val manifest = extractor.extractWithManifest(payloadFile, staging, onProgress)
                val finalPlan = resolvePlan(
                    item = item,
                    storageProvider = storageProvider,
                    payloadFile = payloadFile,
                    fallbackVersion = fallbackVersion,
                    strippedRootDir = manifest.strippedRootDir
                )
                finalDir = finalPlan.targetDir
                swapDirectory(staging, finalPlan.targetDir)
                PostInstallVerifier.verifyInstalledDir(finalPlan.targetDir, manifest)
                return finalPlan.targetDir
            } else {
                // Non-archive payload (e.g. .dll mod / installer / driver binary) -> place inside routed directory
                staging.mkdirs()
                val destFile = File(staging, payloadFile.name)
                payloadFile.copyTo(destFile, overwrite = true)
                finalDir = initialPlan.targetDir
                swapDirectory(staging, initialPlan.targetDir)
                PostInstallVerifier.verifyInstalledDir(initialPlan.targetDir)
                return initialPlan.targetDir
            }
        } catch (t: Throwable) {
            staging.deleteRecursively()
            finalDir?.deleteRecursively()
            throw t
        }
    }

    private fun swapDirectory(staging: File, targetDir: File) {
        targetDir.parentFile?.mkdirs()
        if (targetDir.exists() && !targetDir.deleteRecursively()) {
            throw IOException("无法清理旧目录: ${targetDir.absolutePath}")
        }
        if (!staging.renameTo(targetDir)) {
            staging.copyRecursively(targetDir, overwrite = true)
            staging.deleteRecursively()
        }
    }
}
