package com.aliceincradle.launcher.runtime

import android.content.Context
import android.os.Build
import android.os.Environment
import android.system.Os
import android.system.OsConstants
import com.aliceincradle.launcher.bridge.ArchiveContainer
import com.aliceincradle.launcher.bridge.ArchiveMagicDetector
import com.aliceincradle.launcher.capability.ComponentRoom
import com.aliceincradle.launcher.capability.ComponentRoomManager
import com.aliceincradle.launcher.capability.RoomLoadOutcome
import com.aliceincradle.launcher.capability.StoragePathProvider as CapabilityStoragePathProvider
import com.aliceincradle.launcher.data.CatalogCategory
import com.aliceincradle.launcher.data.CatalogSourceType
import com.aliceincradle.launcher.data.DownloadCatalogItem
import com.aliceincradle.launcher.logging.AppLogger
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.sf.sevenzipjbinding.ArchiveFormat
import net.sf.sevenzipjbinding.ExtractAskMode
import net.sf.sevenzipjbinding.ExtractOperationResult
import net.sf.sevenzipjbinding.IArchiveExtractCallback
import net.sf.sevenzipjbinding.IInArchive
import net.sf.sevenzipjbinding.ISequentialOutStream
import net.sf.sevenzipjbinding.PropID
import net.sf.sevenzipjbinding.SevenZip
import net.sf.sevenzipjbinding.SevenZipException
import net.sf.sevenzipjbinding.SevenZipNativeInitializationException
import net.sf.sevenzipjbinding.impl.RandomAccessFileInStream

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
    private val DIRECT_ARCHIVE_SUFFIXES = listOf(".7z", ".zip", ".tar.gz", ".tgz", ".tar.xz", ".tar", ".dll", ".exe", ".bin", ".apk")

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
    val expectedCrc32: Long? = null,
    val expectedSha256: String? = null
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
    val priority: Int get() = 0
    fun isAvailable(): Boolean
    fun extract(
        archiveFile: File,
        destDir: File,
        onProgress: (ExtractProgress) -> Unit = {}
    ) {
        extractWithManifest(archiveFile, destDir, onProgress)
    }

    fun extractWithManifest(
        archiveFile: File,
        destDir: File,
        onProgress: (ExtractProgress) -> Unit = {}
    ): ExtractManifest
}

typealias ArchiveExtractor = PluggableArchiveExtractor

object CatalogExtractorRegistry {
    private const val TAG = "AICL_INSTALL"
    private val extractors = ConcurrentHashMap<String, PluggableArchiveExtractor>()
    private val magicDetector = ArchiveMagicDetector()

    init {
        register(BuiltinSevenZipExtractor())
        register(BuiltinZipExtractor())
        register(BuiltinTarGzExtractor())
        register(ExternalSevenZipCliExtractor())
    }

    fun register(extractor: PluggableArchiveExtractor) {
        extractors[extractor.id] = extractor
    }

    fun unregister(id: String) {
        extractors.remove(id)
    }

    fun listRegistered(): List<PluggableArchiveExtractor> =
        extractors.values.sortedWith(compareByDescending<PluggableArchiveExtractor> { it.priority }.thenBy { it.id })

    fun resolveForFile(file: File): PluggableArchiveExtractor? {
        val lowerName = file.name.lowercase(Locale.ROOT)
        val ext = when {
            lowerName.endsWith(".tar.gz") -> "tar.gz"
            lowerName.endsWith(".tgz") -> "tgz"
            lowerName.endsWith(".tar") -> "tar"
            file.isFile -> when (magicDetector.detectContainer(file)) {
                ArchiveContainer.SEVEN_Z -> "7z"
                ArchiveContainer.ZIP -> "zip"
                else -> file.extension.lowercase(Locale.ROOT)
            }
            else -> file.extension.lowercase(Locale.ROOT)
        }
        return extractors.values
            .filter { ext in it.supportedExtensions }
            .sortedWith(
                compareByDescending<PluggableArchiveExtractor> { it.isAvailable() }
                    .thenByDescending { it.priority }
                    .thenBy { it.id }
            )
            .firstOrNull()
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

typealias ArchiveExtractorRegistry = CatalogExtractorRegistry

class BuiltinZipExtractor : PluggableArchiveExtractor {
    override val id: String = "extractor.zip_builtin"
    override val displayName: String = "内置 ZIP 解压器"
    override val supportedExtensions: Set<String> = setOf("zip")
    override val priority: Int = 100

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
        RuntimeFilePermissions.ensureWineExecutablesInTree(destDir)
        val remapped = CatalogExtractorRegistry.remapEntriesAfterStrip(recordedEntries, strippedRoot)
        onProgress(ExtractProgress(processedEntries, totalBytes, totalBytes))
        return ExtractManifest(strippedRootDir = strippedRoot, entries = remapped)
    }

    companion object {
        const val STREAM_BUFFER_SIZE = 64 * 1024
    }
}

class BuiltinSevenZipExtractor : PluggableArchiveExtractor {
    override val id: String = "extractor.seven_z"
    override val displayName: String = "内置 7z 流式解压器 (BCJ2/LZMA2)"
    override val supportedExtensions: Set<String> = setOf("7z")
    override val priority: Int = 100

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

        val archiveSize = archiveFile.length().coerceAtLeast(1L)
        AppLogger.i(TAG, "Start native 7z extraction", "archive" to archiveFile.name, "archiveBytes" to archiveSize)
        onProgress(ExtractProgress(0, 0L, archiveSize))

        val raw = try {
            NativeSevenZipRunner.extract(
                archiveFile = archiveFile,
                destDir = destDir,
                archiveSize = archiveSize,
                onProgress = onProgress
            )
        } catch (e: LinkageError) {
            throw IOException("内置 7z 引擎在当前测试环境不可用: ${e.message}", e)
        }

        val strippedRoot = CatalogExtractorRegistry.stripSingleRootDirIfNeeded(destDir)
        val remapped = CatalogExtractorRegistry.remapEntriesAfterStrip(raw.expectations, strippedRoot)
        onProgress(ExtractProgress(raw.extractedEntries, raw.finalTotal, raw.finalTotal))
        AppLogger.i(
            TAG,
            "Completed native 7z extraction",
            "archive" to archiveFile.name,
            "entries" to raw.extractedEntries,
            "bytes" to raw.finalTotal
        )
        return ExtractManifest(strippedRootDir = strippedRoot, entries = remapped)
    }

    internal data class NativeExtractRawResult(
        val extractedEntries: Int,
        val finalTotal: Long,
        val expectations: List<ExtractedEntryExpectation>
    )

    /**
     * Pure JVM extraction session & Zip-Slip/stream handler decoupled from native JNI classes
     * so unit tests on JDK 17 can exercise callback streaming, buffering, and path safety directly.
     */
    internal class SevenZExtractSessionHandler(
        private val archiveName: String,
        private val destDir: File,
        initialTotalBytes: Long,
        private val onProgress: (ExtractProgress) -> Unit
    ) {
        @Volatile
        var processedEntries: Int = 0
            private set

        @Volatile
        var totalBytes: Long = initialTotalBytes.coerceAtLeast(1L)
            private set

        private var currentOut: OutputStream? = null
        private var currentIsFolder: Boolean = false
        private var currentEntryPath: String = ""
        private var lastEmitMs: Long = 0L
        private var lastEmitPercent: Int = 0

        fun onSetTotal(total: Long) {
            if (total > 0L) {
                totalBytes = total
            }
        }

        fun onSetCompleted(complete: Long) {
            val safeTotal = totalBytes.coerceAtLeast(1L)
            val clamped = complete.coerceIn(0L, (safeTotal - 1L).coerceAtLeast(0L))
            val pct = ((clamped * 100L) / safeTotal).toInt().coerceIn(0, 99)
            val now = System.currentTimeMillis()
            if (pct != lastEmitPercent || now - lastEmitMs >= PROGRESS_EMIT_INTERVAL_MS) {
                lastEmitMs = now
                lastEmitPercent = pct
                AppLogger.progress(
                    key = "7z:$archiveName",
                    tag = TAG,
                    message = "Extracting 7z archive",
                    percent = pct,
                    "entries" to processedEntries
                )
                onProgress(ExtractProgress(processedEntries, clamped, safeTotal))
            }
        }

        fun openEntryStream(rawPath: String?, isFolder: Boolean): OutputStream? {
            closeCurrentStream()
            val cleanRaw = rawPath?.takeIf { it.isNotBlank() } ?: return null
            val entryPath = cleanRaw.replace('\\', '/')
            currentEntryPath = entryPath
            currentIsFolder = isFolder

            val target = CatalogExtractorRegistry.validateZipSlip(destDir, entryPath)
            if (isFolder) {
                target.mkdirs()
                return null
            }
            if (target.canonicalFile == destDir.canonicalFile) {
                throw IOException("非法文件路径: $entryPath")
            }
            target.parentFile?.let { parent ->
                if (!parent.exists() && !parent.mkdirs()) {
                    throw IOException("无法创建解压子目录: ${parent.absolutePath}")
                }
            }

            val out = BufferedOutputStream(FileOutputStream(target), STREAM_BUFFER_SIZE)
            currentOut = out
            return out
        }

        fun writeChunk(data: ByteArray?): Int {
            val out = currentOut ?: return 0
            if (data == null || data.isEmpty()) return 0
            out.write(data)
            return data.size
        }

        fun finishEntry(ok: Boolean, statusName: String) {
            closeCurrentStream()
            if (!currentIsFolder) {
                if (!ok) {
                    throw IOException("7z 解压失败 ($statusName): $currentEntryPath")
                }
                processedEntries += 1
            }
        }

        fun closeCurrentStreamQuietly() {
            try {
                closeCurrentStream()
            } catch (t: Throwable) {
                AppLogger.w(TAG, "Failed closing 7z entry stream", t, "entry" to currentEntryPath)
            }
        }

        private fun closeCurrentStream() {
            val out = currentOut ?: return
            currentOut = null
            out.use { it.flush() }
        }
    }

    companion object {
        const val STREAM_BUFFER_SIZE = 64 * 1024
        private const val PROGRESS_EMIT_INTERVAL_MS = 100L
        private const val TAG = "AICL_7Z"
    }
}

/**
 * Isolated native 7-Zip-JBinding bridge loaded lazily only when extracting a `.7z` archive,
 * keeping Java-21 native binding classes out of registry initialization on JDK 17 test runners.
 */
private object NativeSevenZipRunner {
    private const val TAG = "AICL_7Z"

    fun extract(
        archiveFile: File,
        destDir: File,
        archiveSize: Long,
        onProgress: (ExtractProgress) -> Unit
    ): BuiltinSevenZipExtractor.NativeExtractRawResult {
        var extractedEntries = 0
        var finalTotal = archiveSize
        val expectations = mutableListOf<ExtractedEntryExpectation>()

        try {
            RandomAccessFile(archiveFile, "r").use { raf ->
                val inStream = RandomAccessFileInStream(raf)
                try {
                    SevenZip.openInArchive(ArchiveFormat.SEVEN_ZIP, inStream).use { inArchive ->
                        val itemCount = inArchive.numberOfItems
                        val totalUnpacked = collectMetadataAndComputeTotal(
                            inArchive = inArchive,
                            itemCount = itemCount,
                            fallbackBytes = archiveSize,
                            outExpectations = expectations
                        )
                        finalTotal = totalUnpacked
                        if (itemCount > 0) {
                            val indices = IntArray(itemCount) { it }
                            val handler = BuiltinSevenZipExtractor.SevenZExtractSessionHandler(
                                archiveName = archiveFile.name,
                                destDir = destDir,
                                initialTotalBytes = totalUnpacked,
                                onProgress = onProgress
                            )
                            val callback = NativeExtractCallback(
                                handler = handler,
                                pathResolver = { index -> inArchive.getStringProperty(index, PropID.PATH) },
                                folderChecker = { index -> (inArchive.getProperty(index, PropID.IS_FOLDER) as? Boolean) ?: false },
                                antiChecker = { index -> (inArchive.getProperty(index, PropID.IS_ANTI) as? Boolean) ?: false }
                            )
                            try {
                                inArchive.extract(indices, false, callback)
                            } finally {
                                handler.closeCurrentStreamQuietly()
                            }
                            extractedEntries = handler.processedEntries
                            finalTotal = handler.totalBytes
                        }
                    }
                } finally {
                    try {
                        inStream.close()
                    } catch (t: Throwable) {
                        AppLogger.w(TAG, "Failed closing 7z input stream", t, "archive" to archiveFile.name)
                    }
                }
            }
        } catch (e: SevenZipNativeInitializationException) {
            throw IOException("内置 7z 引擎初始化失败: ${e.message}", e)
        } catch (e: SevenZipException) {
            throw IOException("7z 解压失败: ${e.message}", e)
        }

        return BuiltinSevenZipExtractor.NativeExtractRawResult(
            extractedEntries = extractedEntries,
            finalTotal = finalTotal,
            expectations = expectations
        )
    }

    private fun collectMetadataAndComputeTotal(
        inArchive: IInArchive,
        itemCount: Int,
        fallbackBytes: Long,
        outExpectations: MutableList<ExtractedEntryExpectation>
    ): Long {
        var total = 0L
        for (idx in 0 until itemCount) {
            val isFolder = (inArchive.getProperty(idx, PropID.IS_FOLDER) as? Boolean) ?: false
            val isAnti = (inArchive.getProperty(idx, PropID.IS_ANTI) as? Boolean) ?: false
            if (isFolder || isAnti) continue

            val rawPath = inArchive.getStringProperty(idx, PropID.PATH)?.takeIf { it.isNotBlank() } ?: continue
            val normalizedPath = rawPath.replace('\\', '/').trimStart('/')
            val size = (inArchive.getProperty(idx, PropID.SIZE) as? Number)?.toLong()?.coerceAtLeast(0L) ?: -1L
            if (size > 0L) total += size
            val crc32 = (inArchive.getProperty(idx, PropID.CRC) as? Number)?.toLong()?.and(0xFFFFFFFFL)
            val sha256Hex = (inArchive.getProperty(idx, PropID.SHA256) as? ByteArray)
                ?.takeIf { it.isNotEmpty() }
                ?.joinToString("") { "%02x".format(it) }

            outExpectations.add(
                ExtractedEntryExpectation(
                    relativePath = normalizedPath,
                    expectedSize = size,
                    expectedCrc32 = crc32,
                    expectedSha256 = sha256Hex
                )
            )
        }
        return total.coerceAtLeast(fallbackBytes)
    }

    private class NativeExtractCallback(
        private val handler: BuiltinSevenZipExtractor.SevenZExtractSessionHandler,
        private val pathResolver: (Int) -> String?,
        private val folderChecker: (Int) -> Boolean,
        private val antiChecker: (Int) -> Boolean
    ) : IArchiveExtractCallback {

        override fun setTotal(total: Long) = handler.onSetTotal(total)

        override fun setCompleted(complete: Long) = handler.onSetCompleted(complete)

        override fun getStream(index: Int, extractAskMode: ExtractAskMode): ISequentialOutStream? {
            if (extractAskMode != ExtractAskMode.EXTRACT || antiChecker(index)) {
                handler.closeCurrentStreamQuietly()
                return null
            }
            if (Thread.currentThread().isInterrupted) {
                handler.closeCurrentStreamQuietly()
                throw SevenZipException("解压已取消")
            }
            val out = try {
                handler.openEntryStream(pathResolver(index), folderChecker(index))
            } catch (io: IOException) {
                throw SevenZipException(io.message ?: "解压路径校验失败", io)
            }
            if (out == null) return null
            return ISequentialOutStream { data ->
                if (Thread.currentThread().isInterrupted) {
                    throw SevenZipException("解压已取消")
                }
                try {
                    handler.writeChunk(data)
                } catch (io: IOException) {
                    throw SevenZipException("写入解压文件失败", io)
                }
            }
        }

        override fun prepareOperation(extractAskMode: ExtractAskMode) = Unit

        override fun setOperationResult(extractOperationResult: ExtractOperationResult) {
            try {
                handler.finishEntry(
                    ok = extractOperationResult == ExtractOperationResult.OK,
                    statusName = extractOperationResult.name
                )
            } catch (io: IOException) {
                throw SevenZipException(io.message ?: "7z 解压失败", io)
            }
        }
    }
}

typealias SevenZArchiveExtractorProvider = BuiltinSevenZipExtractor

open class BuiltinTarExtractor(
    private val gzipped: Boolean = false
) : PluggableArchiveExtractor {
    override val id: String = if (gzipped) "extractor.targz_builtin" else "extractor.tar_builtin"
    override val displayName: String = if (gzipped) "内置 TAR.GZ 解压器" else "内置 TAR 解压器"
    override val supportedExtensions: Set<String> = if (gzipped) setOf("tar.gz", "tgz") else setOf("tar")
    override val priority: Int = 95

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
        val header = ByteArray(TAR_BLOCK_SIZE)
        val buffer = ByteArray(STREAM_BUFFER_SIZE)
        val recordedEntries = mutableListOf<ExtractedEntryExpectation>()
        val deferredLinks = mutableListOf<DeferredTarLink>()
        var nextLongPath: String? = null
        var nextLongLinkTarget: String? = null

        onProgress(ExtractProgress(0, 0L, totalBytes))
        val baseStream: InputStream = FileInputStream(archiveFile)
        val tarStream: InputStream = if (gzipped) GZIPInputStream(baseStream) else baseStream
        tarStream.use { input ->
            while (true) {
                if (Thread.currentThread().isInterrupted) {
                    throw InterruptedIOException("解压已取消")
                }
                val readHeader = readExact(input, header, TAR_BLOCK_SIZE)
                if (readHeader == 0) break
                if (readHeader < TAR_BLOCK_SIZE) {
                    throw IOException("TAR 归档头部不完整: ${archiveFile.name}")
                }
                if (header.all { it == 0.toByte() }) {
                    break
                }

                val nameField = readTarString(header, 0, 100)
                val prefixField = readTarString(header, 345, 155)
                val typeFlag = header[156].toInt().toChar()
                val sizeBytes = parseTarOctal(header, 124, 12)
                val linkNameField = readTarString(header, 157, 100)
                val combinedPath = when {
                    !nextLongPath.isNullOrBlank() -> nextLongPath!!
                    prefixField.isNotBlank() -> "$prefixField/$nameField"
                    else -> nameField
                }
                val combinedLinkTarget = nextLongLinkTarget ?: linkNameField
                nextLongPath = null
                nextLongLinkTarget = null

                if (typeFlag == 'L') {
                    // GNU tar longname metadata block
                    val nameBytes = readExactBytes(input, sizeBytes)
                    skipTarPadding(input, sizeBytes)
                    nextLongPath = String(nameBytes, Charsets.UTF_8).trimEnd('\u0000', '\n', '\r')
                    continue
                }
                if (typeFlag == 'K') {
                    // GNU tar long linkname metadata block
                    val linkBytes = readExactBytes(input, sizeBytes)
                    skipTarPadding(input, sizeBytes)
                    nextLongLinkTarget = String(linkBytes, Charsets.UTF_8).trimEnd('\u0000', '\n', '\r')
                    continue
                }
                if (typeFlag == 'x' || typeFlag == 'g') {
                    // PAX metadata header: skip payload cleanly
                    skipTarBytes(input, sizeBytes)
                    skipTarPadding(input, sizeBytes)
                    continue
                }

                val normalizedPath = combinedPath.replace('\\', '/').trimStart('/')
                if (normalizedPath.isEmpty() || normalizedPath == ".") {
                    skipTarBytes(input, sizeBytes)
                    skipTarPadding(input, sizeBytes)
                    continue
                }
                val target = CatalogExtractorRegistry.validateZipSlip(destDir, normalizedPath)

                when (typeFlag) {
                    '5' -> {
                        target.mkdirs()
                        skipTarBytes(input, sizeBytes)
                        skipTarPadding(input, sizeBytes)
                    }
                    '1', '2' -> {
                        // Defer relative hardlink/symlink restoration until all regular files are extracted.
                        skipTarBytes(input, sizeBytes)
                        skipTarPadding(input, sizeBytes)
                        if (combinedLinkTarget.isNotBlank()) {
                            deferredLinks.add(
                                DeferredTarLink(
                                    relativePath = normalizedPath,
                                    linkTarget = combinedLinkTarget,
                                    isHardLink = typeFlag == '1'
                                )
                            )
                        }
                    }
                    else -> {
                        if (target.canonicalFile == destDir.canonicalFile) {
                            throw IOException("非法文件路径: $combinedPath")
                        }
                        target.parentFile?.mkdirs()
                        FileOutputStream(target).use { out ->
                            var remaining = sizeBytes
                            while (remaining > 0L) {
                                if (Thread.currentThread().isInterrupted) {
                                    throw InterruptedIOException("解压已取消")
                                }
                                val chunk = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                                if (chunk <= 0) {
                                    throw IOException("TAR 条目意外截断: $normalizedPath")
                                }
                                out.write(buffer, 0, chunk)
                                remaining -= chunk
                                processedBytes += chunk
                                val now = System.currentTimeMillis()
                                val pct = ((processedBytes * 100L) / totalBytes).toInt().coerceIn(0, 99)
                                if (pct != lastEmitPercent || now - lastEmitMs >= 120L) {
                                    lastEmitMs = now
                                    lastEmitPercent = pct
                                    onProgress(ExtractProgress(processedEntries, processedBytes.coerceAtMost(totalBytes), totalBytes))
                                }
                            }
                        }
                        skipTarPadding(input, sizeBytes)
                        val modeOctal = parseTarOctal(header, 100, 8)
                        if ((modeOctal and 0x49L) != 0L) {
                            target.setExecutable(true, false)
                        }
                        recordedEntries.add(
                            ExtractedEntryExpectation(
                                relativePath = normalizedPath,
                                expectedSize = sizeBytes
                            )
                        )
                    }
                }
                processedEntries += 1
            }
        }
        restoreDeferredLinks(destDir, deferredLinks)
        val strippedRoot = CatalogExtractorRegistry.stripSingleRootDirIfNeeded(destDir)
        RuntimeFilePermissions.ensureWineExecutablesInTree(destDir)
        val remapped = CatalogExtractorRegistry.remapEntriesAfterStrip(recordedEntries, strippedRoot)
        onProgress(ExtractProgress(processedEntries, totalBytes, totalBytes))
        return ExtractManifest(strippedRootDir = strippedRoot, entries = remapped)
    }

    private data class DeferredTarLink(
        val relativePath: String,
        val linkTarget: String,
        val isHardLink: Boolean
    )

    private fun restoreDeferredLinks(destDir: File, links: List<DeferredTarLink>) {
        if (links.isEmpty()) return
        val canonicalRoot = destDir.canonicalFile
        val rootPrefix = canonicalRoot.path + File.separator
        for (entry in links) {
            val rawTarget = entry.linkTarget.replace('\\', '/').trim()
            if (rawTarget.isEmpty() ||
                rawTarget.contains('\u0000') ||
                rawTarget.startsWith("/") ||
                (rawTarget.length >= 2 && rawTarget[1] == ':')
            ) {
                AppLogger.w(TAG, "Skipped unsafe absolute tar link", null, "path" to entry.relativePath, "target" to rawTarget)
                continue
            }
            val linkFile = runCatching {
                CatalogExtractorRegistry.validateZipSlip(destDir, entry.relativePath)
            }.onFailure { err ->
                AppLogger.w(TAG, "Skipped invalid tar link path ${entry.relativePath}", err)
            }.getOrNull() ?: continue

            val resolvedTarget = runCatching {
                val base = if (entry.isHardLink) canonicalRoot else (linkFile.parentFile ?: canonicalRoot)
                File(base, rawTarget).canonicalFile
            }.onFailure { err ->
                AppLogger.w(TAG, "Failed resolving tar link target $rawTarget", err)
            }.getOrNull() ?: continue

            if (resolvedTarget.path != canonicalRoot.path && !resolvedTarget.path.startsWith(rootPrefix)) {
                AppLogger.w(TAG, "Blocked escaping tar link", null, "path" to entry.relativePath, "target" to rawTarget)
                continue
            }

            linkFile.parentFile?.mkdirs()
            if (linkFile.exists() || RuntimeFilePermissions.isSymlink(linkFile)) {
                linkFile.delete()
            }

            if (entry.isHardLink) {
                if (resolvedTarget.isFile) {
                    runCatching {
                        resolvedTarget.copyTo(linkFile, overwrite = true)
                        if (resolvedTarget.canExecute()) {
                            linkFile.setExecutable(true, false)
                        }
                    }.onFailure { err ->
                        AppLogger.w(TAG, "Failed materializing tar hardlink ${entry.relativePath}", err)
                    }
                }
                continue
            }

            val linked = RuntimeFilePermissions.createRelativeSymlink(linkFile, rawTarget)
            if (!linked && resolvedTarget.isFile) {
                runCatching {
                    resolvedTarget.copyTo(linkFile, overwrite = true)
                    if (resolvedTarget.canExecute()) {
                        linkFile.setExecutable(true, false)
                    }
                }.onFailure { err ->
                    AppLogger.w(TAG, "Failed copying fallback for tar symlink ${entry.relativePath}", err)
                }
            }
        }
    }

    private fun readExact(input: InputStream, buf: ByteArray, len: Int): Int {
        var offset = 0
        while (offset < len) {
            val r = input.read(buf, offset, len - offset)
            if (r < 0) return offset
            offset += r
        }
        return offset
    }

    private fun readExactBytes(input: InputStream, size: Long): ByteArray {
        val safeLen = size.coerceIn(0L, 64L * 1024L).toInt()
        val buf = ByteArray(safeLen)
        val read = readExact(input, buf, safeLen)
        if (size > safeLen) skipTarBytes(input, size - safeLen)
        return buf.copyOf(read)
    }

    private fun skipTarBytes(input: InputStream, count: Long) {
        var remaining = count
        val scratch = ByteArray(4096)
        while (remaining > 0L) {
            val r = input.read(scratch, 0, minOf(scratch.size.toLong(), remaining).toInt())
            if (r <= 0) break
            remaining -= r
        }
    }

    private fun skipTarPadding(input: InputStream, size: Long) {
        val rem = (size % TAR_BLOCK_SIZE).toInt()
        if (rem != 0) {
            skipTarBytes(input, (TAR_BLOCK_SIZE - rem).toLong())
        }
    }

    private fun readTarString(header: ByteArray, offset: Int, len: Int): String {
        var end = offset
        val limit = (offset + len).coerceAtMost(header.size)
        while (end < limit && header[end] != 0.toByte()) {
            end++
        }
        return String(header, offset, end - offset, Charsets.UTF_8).trim()
    }

    private fun parseTarOctal(header: ByteArray, offset: Int, len: Int): Long {
        val raw = readTarString(header, offset, len).trim()
        if (raw.isEmpty()) return 0L
        return raw.trimStart('0').ifEmpty { "0" }.toLongOrNull(8) ?: 0L
    }

    companion object {
        private const val TAG = "AICL_TAR"
        private const val TAR_BLOCK_SIZE = 512
        private const val STREAM_BUFFER_SIZE = 64 * 1024
    }
}

class BuiltinTarGzExtractor : BuiltinTarExtractor(gzipped = true)

class ExternalSevenZipCliExtractor(
    private val envProvider: () -> Map<String, String> = {
        runCatching { System.getenv() }.getOrDefault(emptyMap())
    }
) : PluggableArchiveExtractor {
    override val id: String = "extractor.seven_z_cli"
    override val displayName: String = "系统 7z CLI 解压器"
    override val supportedExtensions: Set<String> = setOf("7z")
    override val priority: Int = 10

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
                val expectedSha = entry.expectedSha256?.trim()?.takeIf { it.isNotEmpty() }
                if (expectedSha != null) {
                    val actualSha = computeSha256Hex(file)
                    if (!actualSha.equals(expectedSha, ignoreCase = true)) {
                        throw InstallVerificationException("校验失败：文件 SHA-256 不匹配 ($rel)")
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
                val cleanId = CapabilityStoragePathProvider.sanitizePathSegment(item.id, "item")
                val runtimeDepTarget = if (item.categoryEnum == CatalogCategory.AICP) {
                    resolveRuntimeDepTargetDir(cleanId, storageProvider)
                } else {
                    null
                }
                if (runtimeDepTarget != null) {
                    val staging = File(storageProvider.depsDir, ".installing_$cleanId")
                    InstallTargetPlan(InstallTargetKind.COMPONENTS_DIR, runtimeDepTarget, staging)
                } else {
                    val sub = if (item.categoryEnum == CatalogCategory.AICP) "aicp" else "mod"
                    val finalDir = storageProvider.modCategoryDir(sub, item.id)
                    // Stage AICP bundles inside internal files/deps/ so symlinks and POSIX +x permissions are preserved on ext4/f2fs.
                    val stagingParent = if (item.categoryEnum == CatalogCategory.AICP) {
                        storageProvider.depsDir
                    } else {
                        storageProvider.modsDir
                    }
                    val staging = File(stagingParent, ".installing_$cleanId")
                    InstallTargetPlan(InstallTargetKind.MODS_DIR, finalDir, staging)
                }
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
        onProgress: (ExtractProgress) -> Unit = {},
        engineLayoutGenerator: ((ComponentRoom) -> Result<String>)? = null
    ): File {
        if (!payloadFile.isFile || !payloadFile.canRead()) {
            throw IOException("未找到已下载的文件: ${payloadFile.name}")
        }
        PostInstallVerifier.verifyArchiveSha256IfConfigured(payloadFile, item.sha256)
        if (item.categoryEnum == CatalogCategory.AICP) {
            if (item.version.isBlank() || item.version.equals("latest", ignoreCase = true)) {
                throw InstallVerificationException("组件「${item.title}」必须声明具体版本号（严禁 latest）")
            }
            if (item.requiredDependencies.any { it.endsWith("@latest", ignoreCase = true) }) {
                throw InstallVerificationException("组件「${item.title}」依赖声明禁止使用 latest 版本")
            }
        }

        val lowerName = payloadFile.name.lowercase(Locale.ROOT)
        val magic = ArchiveMagicDetector().detectContainer(payloadFile)
        val isArchive = magic == ArchiveContainer.ZIP ||
            magic == ArchiveContainer.SEVEN_Z ||
            lowerName.endsWith(".zip") ||
            lowerName.endsWith(".7z") ||
            lowerName.endsWith(".tar.gz") ||
            lowerName.endsWith(".tgz") ||
            lowerName.endsWith(".tar")

        val initialPlan = resolvePlan(item, storageProvider, payloadFile, fallbackVersion)
        val staging = initialPlan.stagingDir.apply { deleteRecursively() }
        var finalDir: File? = null
        val hydratedDepDirs = mutableListOf<File>()
        var provisionedRoomDir: File? = null
        try {
            if (isArchive) {
                val extractor = CatalogExtractorRegistry.resolveForFile(payloadFile)
                    ?: if (lowerName.endsWith(".tar")) BuiltinTarExtractor(gzipped = false) else null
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
                val isRuntimeDepArchive = item.categoryEnum == CatalogCategory.AICP &&
                    isKnownRuntimeDepId(item.id)
                var relocatedUnifiedDeps = false
                if (item.categoryEnum == CatalogCategory.AICP && !isRuntimeDepArchive) {
                    val roomMgr = ComponentRoomManager(storageProvider)
                    var roomOutcome = roomMgr.provisionFromDirectory(
                        componentId = item.id,
                        displayName = item.title,
                        sourceDir = staging,
                        verifyHashes = false
                    )
                    if ((roomOutcome is RoomLoadOutcome.LoadedWithoutLayout || roomOutcome is RoomLoadOutcome.RejectedMissingLayout) &&
                        isSelfDescribingEnginePackage(item) &&
                        engineLayoutGenerator != null
                    ) {
                        val generated = roomMgr.materializeIntoRoom(
                            componentId = item.id,
                            displayName = item.title,
                            generator = engineLayoutGenerator,
                            verifyHashes = false
                        )
                        if (generated is RoomLoadOutcome.Loaded) {
                            roomOutcome = generated
                            generated.room.layoutFile.copyTo(
                                File(staging, CapabilityStoragePathProvider.ROOM_LAYOUT_FILE),
                                overwrite = true
                            )
                        } else if (generated is RoomLoadOutcome.RejectedInvalidLayout ||
                            generated is RoomLoadOutcome.RejectedHashMismatch
                        ) {
                            roomOutcome = generated
                        }
                    }
                    val loadedOutcome = when (roomOutcome) {
                        is RoomLoadOutcome.Loaded -> roomOutcome
                        is RoomLoadOutcome.LoadedWithoutLayout -> null
                        is RoomLoadOutcome.RejectedMissingLayout -> null
                        is RoomLoadOutcome.RejectedInvalidLayout ->
                            throw InstallVerificationException(roomOutcome.message)
                        is RoomLoadOutcome.RejectedHashMismatch ->
                            throw InstallVerificationException(roomOutcome.message)
                    }
                    if (loadedOutcome != null) {
                        provisionedRoomDir = loadedOutcome.room.roomDir
                    }

                    // Hydrate embedded runtime layers (deps/bionic_wine, deps/box64, deps/dxvk, deps/dac_layer)
                    // or a root Wine runtime tree into storageProvider.depsDir; verify declared hashes when present.
                    val hydrated = hydrateUnifiedAicpBundleDeps(staging, storageProvider)
                    if (hydrated.isNotEmpty()) {
                        hydratedDepDirs.addAll(hydrated)
                        relocatedUnifiedDeps = true
                    }
                    loadedOutcome?.let { loaded ->
                        roomMgr.verifyComponentSpecsOnDisk(loaded.layout)?.let { mismatch ->
                            throw InstallVerificationException(mismatch.message)
                        }
                    }
                }
                val targetDir = finalPlan.targetDir
                swapDirectory(staging, targetDir)
                if (isRuntimeDepArchive && RuntimeFilePermissions.hasWineRuntimeTree(targetDir)) {
                    RuntimeFilePermissions.ensureWineExecutablesAndPermissions(targetDir)
                } else if (isRuntimeDepArchive && item.id.trim().lowercase(Locale.ROOT) in setOf("aicp-box64", "box64")) {
                    RuntimeFilePermissions.ensureBox64ExecutablesAndPermissions(targetDir)
                }
                if (relocatedUnifiedDeps) {
                    PostInstallVerifier.verifyInstalledDir(targetDir)
                    hydratedDepDirs.forEach { depDir ->
                        PostInstallVerifier.verifyInstalledDir(depDir)
                    }
                } else {
                    PostInstallVerifier.verifyInstalledDir(targetDir, manifest)
                }
                return targetDir
            } else {
                // Non-archive payload (e.g. .dll mod / driver binary / verified non-visual engine binary)
                staging.mkdirs()
                val destFile = File(staging, payloadFile.name)
                payloadFile.copyTo(destFile, overwrite = true)
                if (lowerName.endsWith(".so") || lowerName == "aicr" || lowerName == "aicp") {
                    destFile.setExecutable(true, false)
                }
                if (item.categoryEnum == CatalogCategory.AICP) {
                    if (isSelfDescribingEnginePackage(item) && engineLayoutGenerator != null) {
                        val roomOutcome = ComponentRoomManager(storageProvider).materializeIntoRoom(
                            componentId = item.id,
                            displayName = item.title,
                            generator = engineLayoutGenerator,
                            verifyHashes = true
                        )
                        when (roomOutcome) {
                            is RoomLoadOutcome.Loaded -> {
                                roomOutcome.room.layoutFile.copyTo(
                                    File(staging, CapabilityStoragePathProvider.ROOM_LAYOUT_FILE),
                                    overwrite = true
                                )
                            }
                            is RoomLoadOutcome.LoadedWithoutLayout,
                            is RoomLoadOutcome.RejectedMissingLayout -> {
                                AppLogger.i("AICL_CATALOG_INSTALL", "Proceeding with AICP binary install without layout.json", "id" to item.id)
                            }
                            is RoomLoadOutcome.RejectedInvalidLayout ->
                                throw InstallVerificationException(roomOutcome.message)
                            is RoomLoadOutcome.RejectedHashMismatch ->
                                throw InstallVerificationException(roomOutcome.message)
                        }
                    }
                }
                finalDir = initialPlan.targetDir
                swapDirectory(staging, initialPlan.targetDir)
                PostInstallVerifier.verifyInstalledDir(initialPlan.targetDir)
                return initialPlan.targetDir
            }
        } catch (t: Throwable) {
            staging.deleteRecursively()
            finalDir?.deleteRecursively()
            hydratedDepDirs.forEach { depDir ->
                runCatching { depDir.deleteRecursively() }.onFailure { err ->
                    AppLogger.w("AICL_INSTALL", "Failed rolling back hydrated dep ${depDir.name}", err)
                }
            }
            provisionedRoomDir?.let { roomDir ->
                runCatching { roomDir.deleteRecursively() }.onFailure { err ->
                    AppLogger.w("AICL_INSTALL", "Failed rolling back component room ${roomDir.name}", err)
                }
            }
            throw t
        }
    }

    private fun hydrateUnifiedAicpBundleDeps(
        staging: File,
        storageProvider: CapabilityStoragePathProvider
    ): List<File> {
        val hydrated = mutableListOf<File>()
        val embeddedDepsDir = File(staging, CapabilityStoragePathProvider.DEPS_DIR)
        if (embeddedDepsDir.isDirectory) {
            val mappings = listOf(
                CapabilityStoragePathProvider.BIONIC_WINE_DIR to storageProvider.bionicWineDir,
                CapabilityStoragePathProvider.WINE_DIR to storageProvider.depsWineDir,
                CapabilityStoragePathProvider.BOX64_DIR to storageProvider.box64Dir,
                CapabilityStoragePathProvider.DXVK_DIR to storageProvider.dxvkDir,
                CapabilityStoragePathProvider.DAC_LAYER_DIR to storageProvider.dacLayerDir
            )
            val prevWineArch = RuntimeFilePermissions.detectWineRuntimeArch(storageProvider.bionicWineDir)
            var updatedBionicWine = false
            for ((subName, targetDir) in mappings) {
                val srcSub = File(embeddedDepsDir, subName)
                if (srcSub.isDirectory && !srcSub.listFiles().isNullOrEmpty()) {
                    swapDirectory(srcSub, targetDir)
                    if (subName == CapabilityStoragePathProvider.BIONIC_WINE_DIR ||
                        subName == CapabilityStoragePathProvider.WINE_DIR
                    ) {
                        RuntimeFilePermissions.ensureWineExecutablesAndPermissions(targetDir)
                        if (subName == CapabilityStoragePathProvider.BIONIC_WINE_DIR) {
                            updatedBionicWine = true
                        }
                    } else if (subName == CapabilityStoragePathProvider.BOX64_DIR) {
                        RuntimeFilePermissions.ensureBox64ExecutablesAndPermissions(targetDir)
                    }
                    hydrated.add(targetDir)
                }
            }
            if (updatedBionicWine) {
                resetPrefixIfWineArchChanged(prevWineArch, storageProvider)
            }
            if (embeddedDepsDir.listFiles().isNullOrEmpty()) {
                embeddedDepsDir.delete()
            }
            return hydrated
        }

        // Single-archive Bionic Wine root bundle (bin/wine, bin/wineserver, or lib/wine/aarch64-unix/wine at root)
        if (RuntimeFilePermissions.hasWineRuntimeTree(staging)) {
            val prevWineArch = RuntimeFilePermissions.detectWineRuntimeArch(storageProvider.bionicWineDir)
            val tempWineStage = File(storageProvider.depsDir, ".staging_unified_bionic_wine")
            if (tempWineStage.exists()) tempWineStage.deleteRecursively()
            tempWineStage.mkdirs()
            val excludedNames = setOf(
                CapabilityStoragePathProvider.ROOM_LAYOUT_FILE,
                CapabilityStoragePathProvider.AICR_NATIVE_LIB_NAME,
                "SHA256SUMS.txt"
            )
            val children = staging.listFiles().orEmpty()
            for (child in children) {
                if (child.name in excludedNames) {
                    continue
                }
                val dst = File(tempWineStage, child.name)
                if (!child.renameTo(dst)) {
                    RuntimeFilePermissions.copyTreePreservingPermissions(child, dst)
                    child.deleteRecursively()
                }
            }
            RuntimeFilePermissions.ensureWineExecutablesAndPermissions(tempWineStage)
            swapDirectory(tempWineStage, storageProvider.bionicWineDir)
            resetPrefixIfWineArchChanged(prevWineArch, storageProvider)
            hydrated.add(storageProvider.bionicWineDir)
        }
        return hydrated
    }

    private fun resetPrefixIfWineArchChanged(
        prevArch: WineRuntimeArch,
        storageProvider: CapabilityStoragePathProvider
    ) {
        val newArch = RuntimeFilePermissions.detectWineRuntimeArch(storageProvider.bionicWineDir)
        if (prevArch == WineRuntimeArch.UNKNOWN || newArch == WineRuntimeArch.UNKNOWN || prevArch == newArch) {
            return
        }
        val prefixDir = storageProvider.bionicWinePrefixDir
        if (prefixDir.exists()) {
            val deleted = prefixDir.deleteRecursively()
            AppLogger.i(
                "AICL_INSTALL",
                "Cleared stale Wine prefix after runtime architecture switch ($prevArch -> $newArch, deleted=$deleted)"
            )
        }
    }

    /**
     * Self-heals existing installations where `wine-bionic-arm64.tar.gz` was previously unpacked into
     * `Mods/aicp/aicp/` (without `bin/wine` symlink) instead of internal `files/deps/bionic_wine/`.
     */
    fun migrateLegacyWineFromModsIfNeeded(storageProvider: CapabilityStoragePathProvider): Boolean {
        if (File(storageProvider.bionicWineDir, "bin/wine").isFile) {
            RuntimeFilePermissions.ensureWineExecutablesAndPermissions(storageProvider.bionicWineDir)
            return false
        }
        if (File(storageProvider.depsWineDir, "bin/wine").isFile) {
            RuntimeFilePermissions.ensureWineExecutablesAndPermissions(storageProvider.depsWineDir)
            return false
        }
        if (RuntimeFilePermissions.hasWineRuntimeTree(storageProvider.bionicWineDir)) {
            RuntimeFilePermissions.ensureWineExecutablesAndPermissions(storageProvider.bionicWineDir)
            if (File(storageProvider.bionicWineDir, "bin/wine").isFile) {
                AppLogger.i("AICL_INSTALL", "Repaired missing bin/wine inside existing deps/bionic_wine")
                return true
            }
        }
        val legacyCandidates = buildList {
            add(File(File(storageProvider.modsDir, "aicp"), "aicp"))
            add(File(File(File(storageProvider.filesRoot, CapabilityStoragePathProvider.MODS_DIR), "aicp"), "aicp"))
        }.distinctBy { runCatching { it.canonicalPath }.getOrDefault(it.absolutePath) }

        val excludedTopLevel = setOf(
            CapabilityStoragePathProvider.ROOM_LAYOUT_FILE,
            CapabilityStoragePathProvider.AICR_NATIVE_LIB_NAME,
            "SHA256SUMS.txt"
        )
        for (legacyDir in legacyCandidates) {
            if (!RuntimeFilePermissions.hasWineRuntimeTree(legacyDir)) continue
            val tempStage = File(storageProvider.depsDir, ".migrating_bionic_wine")
            try {
                if (tempStage.exists()) tempStage.deleteRecursively()
                tempStage.mkdirs()
                legacyDir.listFiles().orEmpty().forEach { child ->
                    if (child.name !in excludedTopLevel) {
                        RuntimeFilePermissions.copyTreePreservingPermissions(child, File(tempStage, child.name))
                    }
                }
                RuntimeFilePermissions.ensureWineExecutablesAndPermissions(tempStage)
                if (File(tempStage, "bin/wine").isFile) {
                    swapDirectory(tempStage, storageProvider.bionicWineDir)
                    AppLogger.i("AICL_INSTALL", "Migrated legacy Wine runtime from ${legacyDir.name} to deps/bionic_wine")
                    return true
                }
                tempStage.deleteRecursively()
            } catch (t: Throwable) {
                AppLogger.w("AICL_INSTALL", "Failed migrating legacy Wine runtime from ${legacyDir.absolutePath}", t)
                tempStage.deleteRecursively()
            }
        }
        return false
    }

    fun isSelfDescribingEnginePackage(item: DownloadCatalogItem): Boolean {
        if (item.categoryEnum != CatalogCategory.AICP) return false
        return item.componentRole.equals("non_visual_engine", ignoreCase = true) ||
            item.providesLayoutGeneration
    }

    fun isKnownRuntimeDepId(itemId: String): Boolean {
        return when (itemId.trim().lowercase(Locale.ROOT)) {
            "aicp-bionic-wine", "bionic_wine",
            "aicp-box64", "box64",
            "aicp-dxvk", "dxvk",
            "aicp-dac-layer", "dac_layer" -> true
            else -> false
        }
    }

    fun resolveRuntimeDepTargetDir(
        itemId: String,
        storageProvider: CapabilityStoragePathProvider
    ): File? {
        return when (itemId.trim().lowercase(Locale.ROOT)) {
            "aicp-bionic-wine", "bionic_wine" -> storageProvider.bionicWineDir
            "aicp-box64", "box64" -> storageProvider.box64Dir
            "aicp-dxvk", "dxvk" -> storageProvider.dxvkDir
            "aicp-dac-layer", "dac_layer" -> storageProvider.dacLayerDir
            else -> null
        }
    }

    private fun swapDirectory(staging: File, targetDir: File) {
        targetDir.parentFile?.mkdirs()
        if (targetDir.exists() && !targetDir.deleteRecursively()) {
            throw IOException("无法清理旧目录: ${targetDir.absolutePath}")
        }
        if (!staging.renameTo(targetDir)) {
            RuntimeFilePermissions.copyTreePreservingPermissions(staging, targetDir)
            staging.deleteRecursively()
        }
    }
}

internal enum class WineRuntimeArch {
    X86_64,
    ARM64EC,
    UNKNOWN
}

internal object RuntimeFilePermissions {
    private const val TAG = "AICL_RT_PERM"
    private const val ARM64EC_FEX_DLL = "libarm64ecfex.dll"

    fun hasWineRuntimeTree(dir: File): Boolean {
        if (!dir.isDirectory) return false
        return File(dir, "bin/wine").isFile ||
            File(dir, "bin/wineserver").isFile ||
            File(dir, "lib/wine/x86_64-unix/wine").isFile ||
            File(dir, "lib/wine/aarch64-unix/wine").isFile
    }

    fun detectWineRuntimeArch(wineRoot: File): WineRuntimeArch {
        if (!wineRoot.isDirectory) return WineRuntimeArch.UNKNOWN
        if (File(wineRoot, "lib/wine/x86_64-unix/ntdll.so").isFile ||
            File(wineRoot, "lib/wine/x86_64-unix").isDirectory
        ) {
            return WineRuntimeArch.X86_64
        }
        if (File(wineRoot, "lib/wine/aarch64-windows/ntdll.dll").isFile ||
            (File(wineRoot, "lib/wine/aarch64-unix/ntdll.so").isFile &&
                File(wineRoot, "lib/wine/aarch64-windows").isDirectory)
        ) {
            return WineRuntimeArch.ARM64EC
        }
        return WineRuntimeArch.UNKNOWN
    }

    fun hasNativeBox64Binary(box64Dir: File): Boolean {
        if (!box64Dir.isDirectory) return false
        return File(box64Dir, "box64").isFile ||
            File(box64Dir, "bin/box64").isFile ||
            File(box64Dir, "usr/bin/box64").isFile
    }

    fun hasArm64ecFexModule(
        wineRoot: File,
        box64Dir: File?,
        prefixDir: File?,
        extraLibsDir: File? = null
    ): Boolean {
        val candidates = buildList {
            if (prefixDir != null) {
                add(File(prefixDir, "drive_c/windows/system32/$ARM64EC_FEX_DLL"))
            }
            add(File(wineRoot, "lib/wine/aarch64-windows/$ARM64EC_FEX_DLL"))
            add(File(wineRoot, "lib/$ARM64EC_FEX_DLL"))
            if (box64Dir != null) {
                add(File(box64Dir, ARM64EC_FEX_DLL))
                add(File(box64Dir, "lib/$ARM64EC_FEX_DLL"))
            }
            if (extraLibsDir != null) {
                add(File(extraLibsDir, ARM64EC_FEX_DLL))
            }
        }
        return candidates.any { it.isFile && it.length() > 0L }
    }

    fun isAmd64WindowsPe(file: File): Boolean {
        if (!file.isFile || file.length() < 64L) return false
        return try {
            java.io.RandomAccessFile(file, "r").use { raf ->
                val dosHdr = ByteArray(64)
                raf.readFully(dosHdr)
                if (dosHdr[0] != 'M'.code.toByte() || dosHdr[1] != 'Z'.code.toByte()) {
                    return false
                }
                val peOffset = ((dosHdr[0x3C].toInt() and 0xFF) or
                    ((dosHdr[0x3D].toInt() and 0xFF) shl 8) or
                    ((dosHdr[0x3E].toInt() and 0xFF) shl 16) or
                    ((dosHdr[0x3F].toInt() and 0xFF) shl 24)).toLong()
                if (peOffset < 64L || peOffset + 6L > raf.length()) {
                    return false
                }
                raf.seek(peOffset)
                val sigAndMachine = ByteArray(6)
                raf.readFully(sigAndMachine)
                if (sigAndMachine[0] != 'P'.code.toByte() ||
                    sigAndMachine[1] != 'E'.code.toByte() ||
                    sigAndMachine[2].toInt() != 0 ||
                    sigAndMachine[3].toInt() != 0
                ) {
                    return false
                }
                val machine = (sigAndMachine[4].toInt() and 0xFF) or
                    ((sigAndMachine[5].toInt() and 0xFF) shl 8)
                machine == 0x8664
            }
        } catch (e: IOException) {
            AppLogger.w(TAG, "Failed probing PE machine header for ${file.name}", e)
            false
        }
    }

    fun ensureBox64ExecutablesAndPermissions(box64Dir: File) {
        if (!box64Dir.isDirectory) return
        listOf(
            File(box64Dir, "box64"),
            File(box64Dir, "bin/box64"),
            File(box64Dir, "usr/bin/box64")
        ).forEach { f ->
            if (f.isFile) {
                f.setExecutable(true, false)
            }
        }
        File(box64Dir, "bin").takeIf { it.isDirectory }?.listFiles().orEmpty().forEach { f ->
            if (f.isFile) f.setExecutable(true, false)
        }
    }

    fun ensureWineExecutablesInTree(rootDir: File) {
        if (hasWineRuntimeTree(rootDir)) {
            ensureWineExecutablesAndPermissions(rootDir)
        }
        val depsDir = File(rootDir, CapabilityStoragePathProvider.DEPS_DIR)
        if (depsDir.isDirectory) {
            listOf(
                File(depsDir, CapabilityStoragePathProvider.BIONIC_WINE_DIR),
                File(depsDir, CapabilityStoragePathProvider.WINE_DIR)
            ).forEach { sub ->
                if (hasWineRuntimeTree(sub)) {
                    ensureWineExecutablesAndPermissions(sub)
                }
            }
            val box64Sub = File(depsDir, CapabilityStoragePathProvider.BOX64_DIR)
            if (box64Sub.isDirectory) {
                ensureBox64ExecutablesAndPermissions(box64Sub)
            }
        }
    }

    fun ensureWineExecutablesAndPermissions(wineRoot: File) {
        if (!wineRoot.isDirectory) return
        val binDir = File(wineRoot, "bin")
        val x86UnixLibDir = File(wineRoot, "lib/wine/x86_64-unix")
        val armUnixLibDir = File(wineRoot, "lib/wine/aarch64-unix")
        val unixLibDirs = listOf(x86UnixLibDir, armUnixLibDir)
        val primaryUnixLibDir = if (File(x86UnixLibDir, "wine").isFile) x86UnixLibDir else armUnixLibDir
        val unixWine = File(primaryUnixLibDir, "wine")
        val binWine = File(binDir, "wine")

        unixLibDirs.forEach { unixLibDir ->
            if (unixLibDir.isDirectory) {
                unixLibDir.listFiles().orEmpty().forEach { f ->
                    if (f.isFile) {
                        f.setExecutable(true, false)
                    }
                }
            }
        }

        if (!binWine.isFile && unixWine.isFile) {
            if (!binDir.exists()) {
                binDir.mkdirs()
            }
            if (isSymlink(binWine)) {
                binWine.delete()
            }
            val relTarget = "../lib/wine/${primaryUnixLibDir.name}/wine"
            val linked = createRelativeSymlink(binWine, relTarget)
            if (!linked || !binWine.isFile) {
                if (isSymlink(binWine)) binWine.delete()
                runCatching {
                    unixWine.copyTo(binWine, overwrite = true)
                }.onFailure { err ->
                    AppLogger.w(TAG, "Failed materializing bin/wine from lib/wine/${primaryUnixLibDir.name}/wine", err)
                }
            }
        }

        if (binDir.isDirectory) {
            binDir.listFiles().orEmpty().forEach { f ->
                if (f.isFile) {
                    f.setExecutable(true, false)
                }
            }
        }
    }

    fun isSymlink(file: File): Boolean {
        val osRes = runCatching {
            OsConstants.S_ISLNK(Os.lstat(file.absolutePath).st_mode)
        }
        if (osRes.isSuccess) return osRes.getOrDefault(false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nioRes = runCatching { java.nio.file.Files.isSymbolicLink(file.toPath()) }
            if (nioRes.isSuccess) return nioRes.getOrDefault(false)
        }
        return false
    }

    fun readSymlinkTarget(file: File): String? {
        val osRes = runCatching { Os.readlink(file.absolutePath) }
        if (osRes.isSuccess) return osRes.getOrNull()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nioRes = runCatching { java.nio.file.Files.readSymbolicLink(file.toPath()).toString() }
            if (nioRes.isSuccess) return nioRes.getOrNull()
        }
        return null
    }

    fun createRelativeSymlink(linkFile: File, relativeTarget: String): Boolean {
        val osOk = runCatching {
            Os.symlink(relativeTarget, linkFile.absolutePath)
            true
        }.getOrElse { false }
        if (osOk) return true

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return runCatching {
                java.nio.file.Files.createSymbolicLink(
                    linkFile.toPath(),
                    java.nio.file.Paths.get(relativeTarget)
                )
                true
            }.onFailure { err ->
                AppLogger.w(TAG, "Symlink creation unavailable for ${linkFile.name}", err)
            }.getOrDefault(false)
        }
        return false
    }

    fun copyTreePreservingPermissions(src: File, dst: File) {
        if (isSymlink(src)) {
            val linkTarget = readSymlinkTarget(src)
            if (!linkTarget.isNullOrBlank() && !linkTarget.startsWith("/")) {
                dst.parentFile?.mkdirs()
                if (dst.exists() || isSymlink(dst)) dst.delete()
                if (createRelativeSymlink(dst, linkTarget)) {
                    return
                }
            }
            if (src.isFile) {
                dst.parentFile?.mkdirs()
                src.copyTo(dst, overwrite = true)
                if (src.canExecute()) dst.setExecutable(true, false)
            }
            return
        }
        if (src.isDirectory) {
            dst.mkdirs()
            src.listFiles().orEmpty().forEach { child ->
                copyTreePreservingPermissions(child, File(dst, child.name))
            }
            return
        }
        if (src.isFile) {
            dst.parentFile?.mkdirs()
            src.copyTo(dst, overwrite = true)
            if (src.canExecute()) {
                dst.setExecutable(true, false)
            }
        }
    }
}

data class SafeUninstallResult(
    val removedInstallDir: File,
    val deletedArchiveFile: File?
)

object SafeUninstallManager {
    private const val TAG = "AICL_UNINSTALL"

    fun resolveSandboxRoots(
        context: Context?,
        storageProvider: CapabilityStoragePathProvider
    ): List<File> = storageProvider.sandboxRoots(context)

    fun resolveProtectedRoots(
        context: Context?,
        storageProvider: CapabilityStoragePathProvider,
        downloadDir: File? = null
    ): List<File> = buildList {
        addAll(resolveSandboxRoots(context, storageProvider))
        add(storageProvider.gameBaseDir)
        add(storageProvider.gamesDir)
        add(storageProvider.modsDir)
        add(storageProvider.componentsRoot)
        add(storageProvider.depsDir)
        add(storageProvider.roomsRoot)
        add(File(storageProvider.filesRoot, CapabilityStoragePathProvider.GAMES_DIR))
        add(File(storageProvider.filesRoot, CapabilityStoragePathProvider.MODS_DIR))
        add(File(storageProvider.filesRoot, "downloads"))
        if (downloadDir != null) add(downloadDir)
        if (context != null) {
            val appCtx = context.applicationContext
            kotlin.runCatching { appCtx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) }
                .getOrNull()
                ?.let(::add)
        }
    }.distinctBy { kotlin.runCatching { it.canonicalPath }.getOrDefault(it.absolutePath) }

    fun assertPathWithinSandbox(
        target: File,
        sandboxRoots: List<File>,
        protectedRoots: List<File>,
        label: String
    ): File {
        val canonicalTarget = target.canonicalFile
        val canonicalProtected = protectedRoots.map { it.canonicalFile }
        if (canonicalProtected.any { it.path == canonicalTarget.path }) {
            throw SecurityException("拒绝卸载根级目录 ($label): ${canonicalTarget.path}")
        }
        val canonicalSandbox = sandboxRoots.map { it.canonicalFile }
        val insideSandbox = canonicalSandbox.any { root ->
            canonicalTarget.path.startsWith(root.path + File.separator)
        }
        if (!insideSandbox) {
            throw SecurityException("拒绝越界删除 ($label 位于应用私有目录外): ${canonicalTarget.path}")
        }
        return canonicalTarget
    }

    suspend fun uninstall(
        context: Context?,
        installDir: File,
        archiveFile: File?,
        deleteArchive: Boolean,
        storageProvider: CapabilityStoragePathProvider,
        downloadDir: File? = null
    ): SafeUninstallResult = withContext(Dispatchers.IO) {
        val sandboxRoots = resolveSandboxRoots(context, storageProvider)
        val protectedRoots = resolveProtectedRoots(context, storageProvider, downloadDir)

        val safeInstallDir = assertPathWithinSandbox(
            target = installDir,
            sandboxRoots = sandboxRoots,
            protectedRoots = protectedRoots,
            label = "游戏目录"
        )
        if (safeInstallDir.exists() && !safeInstallDir.isDirectory) {
            throw IOException("卸载失败：目标不是有效目录 (${safeInstallDir.name})")
        }

        val safeArchive = if (deleteArchive && archiveFile != null) {
            assertPathWithinSandbox(
                target = archiveFile,
                sandboxRoots = sandboxRoots,
                protectedRoots = protectedRoots,
                label = "安装包"
            ).also { file ->
                if (file.exists() && file.isDirectory) {
                    throw IOException("卸载失败：安装包路径指向目录而非文件 (${file.name})")
                }
            }
        } else {
            null
        }

        if (safeInstallDir.exists() && (!safeInstallDir.deleteRecursively() || safeInstallDir.exists())) {
            throw IOException("卸载失败：无法清理目录 ${safeInstallDir.name}")
        }

        var deletedArchive: File? = null
        if (safeArchive != null && safeArchive.exists()) {
            if (!safeArchive.delete() || safeArchive.exists()) {
                throw IOException("已卸载游戏目录，但删除安装包失败: ${safeArchive.name}")
            }
            deletedArchive = safeArchive
        }

        if (context != null) {
            GameInstallScanner.clearActiveInstance(context, installDir.absolutePath)
            val active = GameInstallScanner.loadActiveInstance(context)
            val activeCanonical = active?.let {
                kotlin.runCatching { File(it.installDirPath).canonicalPath }.getOrNull()
            }
            if (active != null && activeCanonical == safeInstallDir.canonicalPath) {
                GameInstallScanner.clearActiveInstance(context, active.installDirPath)
            }
        }

        AppLogger.i(
            TAG,
            "SAFE_UNINSTALL_COMPLETED",
            "installDir" to safeInstallDir.name,
            "deletedArchive" to (deletedArchive?.name ?: "kept")
        )
        SafeUninstallResult(removedInstallDir = safeInstallDir, deletedArchiveFile = deletedArchive)
    }
}
