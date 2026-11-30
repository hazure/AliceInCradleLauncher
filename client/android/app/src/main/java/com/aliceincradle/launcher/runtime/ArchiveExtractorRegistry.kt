package com.aliceincradle.launcher.runtime

import com.aliceincradle.launcher.bridge.ArchiveExtractor
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipInputStream

data class ExtractProgress(
    val processedEntries: Int,
    val processedBytes: Long,
    val totalBytes: Long
) {
    val percent: Int
        get() = if (totalBytes > 0L) ((processedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100) else 0
}

interface PluggableArchiveExtractor {
    val id: String
    val displayName: String
    val supportedExtensions: Set<String>
    fun isAvailable(): Boolean
    fun extract(
        archiveFile: File,
        destDir: File,
        onProgress: (ExtractProgress) -> Unit = {}
    )
}

object ArchiveExtractorRegistry {
    private val extractors = ConcurrentHashMap<String, PluggableArchiveExtractor>()

    init {
        register(SevenZArchiveExtractorProvider())
        register(ZipArchiveExtractorProvider())
    }

    fun register(extractor: PluggableArchiveExtractor) {
        extractors[extractor.id] = extractor
    }

    fun unregister(id: String) {
        extractors.remove(id)
    }

    fun listRegistered(): List<PluggableArchiveExtractor> = extractors.values.sortedBy { it.id }

    fun resolveForFile(file: File): PluggableArchiveExtractor? {
        val ext = file.extension.lowercase()
        return extractors.values.firstOrNull { ext in it.supportedExtensions && it.isAvailable() }
            ?: extractors.values.firstOrNull { ext in it.supportedExtensions }
    }

    fun validateZipSlip(destDir: File, entryName: String): File {
        val canonicalRoot = destDir.canonicalFile
        val target = File(canonicalRoot, entryName).canonicalFile
        val rootPath = canonicalRoot.path
        val targetPath = target.path
        if (targetPath != rootPath && !targetPath.startsWith(rootPath + File.separator)) {
            throw IOException("Zip-Slip blocked: $entryName")
        }
        return target
    }

    fun stripSingleRootDirIfNeeded(destDir: File) {
        val children = destDir.listFiles()?.filter { it.name != "__MACOSX" } ?: return
        if (children.size == 1 && children[0].isDirectory) {
            val singleDir = children[0]
            singleDir.listFiles()?.forEach { child ->
                val target = File(destDir, child.name)
                if (!child.renameTo(target)) {
                    child.copyRecursively(target, overwrite = true)
                    child.deleteRecursively()
                }
            }
            singleDir.deleteRecursively()
        }
    }
}

class ZipArchiveExtractorProvider : PluggableArchiveExtractor {
    override val id: String = "extractor.zip_builtin"
    override val displayName: String = "内置 ZIP 解压器"
    override val supportedExtensions: Set<String> = setOf("zip")

    override fun isAvailable(): Boolean = true

    override fun extract(
        archiveFile: File,
        destDir: File,
        onProgress: (ExtractProgress) -> Unit
    ) {
        if (!destDir.exists() && !destDir.mkdirs()) {
            throw IOException("无法创建解压目录: ${destDir.absolutePath}")
        }
        val totalBytes = archiveFile.length().coerceAtLeast(1L)
        var processedEntries = 0
        var processedBytes = 0L
        val buffer = ByteArray(16 * 1024)

        ZipInputStream(FileInputStream(archiveFile)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                val target = ArchiveExtractorRegistry.validateZipSlip(destDir, entry.name)
                if (entry.isDirectory) {
                    target.mkdirs()
                } else {
                    target.parentFile?.mkdirs()
                    FileOutputStream(target).use { out ->
                        while (true) {
                            val read = zis.read(buffer)
                            if (read <= 0) break
                            out.write(buffer, 0, read)
                            processedBytes += read
                        }
                    }
                }
                processedEntries += 1
                onProgress(ExtractProgress(processedEntries, processedBytes.coerceAtMost(totalBytes), totalBytes))
                zis.closeEntry()
            }
        }
        ArchiveExtractorRegistry.stripSingleRootDirIfNeeded(destDir)
    }
}

class SevenZArchiveExtractorProvider(
    private val legacyExtractor: ArchiveExtractor = ArchiveExtractor()
) : PluggableArchiveExtractor {
    override val id: String = "extractor.seven_z"
    override val displayName: String = "7z 归档解压器"
    override val supportedExtensions: Set<String> = setOf("7z")

    override fun isAvailable(): Boolean = true

    override fun extract(
        archiveFile: File,
        destDir: File,
        onProgress: (ExtractProgress) -> Unit
    ) {
        if (!destDir.exists() && !destDir.mkdirs()) {
            throw IOException("无法创建解压目录: ${destDir.absolutePath}")
        }
        val totalBytes = archiveFile.length().coerceAtLeast(1L)
        com.aliceincradle.launcher.logging.AppLogger.i("AICL_7Z", "Start extract", "archive" to archiveFile.name, "size" to totalBytes)
        onProgress(ExtractProgress(0, 0L, totalBytes))
        var processedBytes = 0L
        java.io.RandomAccessFile(archiveFile, "r").use { raf ->
            val inStream = net.sf.sevenzipjbinding.impl.RandomAccessFileInStream(raf)
            net.sf.sevenzipjbinding.SevenZip.openInArchive(null, inStream).use { inArchive ->
                val itemCount = inArchive.numberOfItems
                val totalUnpacked = (0 until itemCount).sumOf { idx ->
                    (inArchive.getProperty(idx, net.sf.sevenzipjbinding.PropID.SIZE) as? Long) ?: 0L
                }.coerceAtLeast(totalBytes)
                val indices = IntArray(itemCount) { it }
                var currentOut: java.io.OutputStream? = null
                var currentIsFolder = false
                inArchive.extract(indices, false, object : net.sf.sevenzipjbinding.IArchiveExtractCallback {
                    override fun setTotal(total: Long) {}
                    override fun setCompleted(complete: Long) {
                        val pct = ((complete * 100) / totalUnpacked).toInt().coerceIn(1, 99)
                        onProgress(ExtractProgress(pct, complete, totalUnpacked))
                    }
                    override fun getStream(
                        index: Int,
                        extractAskMode: net.sf.sevenzipjbinding.ExtractAskMode
                    ): net.sf.sevenzipjbinding.ISequentialOutStream? {
                        currentOut?.close()
                        currentOut = null
                        if (extractAskMode != net.sf.sevenzipjbinding.ExtractAskMode.EXTRACT) return null
                        val rawPath = inArchive.getStringProperty(index, net.sf.sevenzipjbinding.PropID.PATH)
                            ?: return null
                        val entryPath = rawPath.replace('\\', '/')
                        val isFolder = (inArchive.getProperty(index, net.sf.sevenzipjbinding.PropID.IS_FOLDER) as? Boolean) ?: false
                        currentIsFolder = isFolder
                        val target = ArchiveExtractorRegistry.validateZipSlip(destDir, entryPath)
                        if (isFolder) {
                            target.mkdirs()
                            return null
                        }
                        target.parentFile?.mkdirs()
                        val out = target.outputStream().buffered(64 * 1024)
                        currentOut = out
                        return net.sf.sevenzipjbinding.ISequentialOutStream { data ->
                            if (data != null && data.isNotEmpty()) {
                                out.write(data)
                                processedBytes += data.size
                            }
                            data?.size ?: 0
                        }
                    }
                    override fun prepareOperation(extractAskMode: net.sf.sevenzipjbinding.ExtractAskMode) {}
                    override fun setOperationResult(extractOperationResult: net.sf.sevenzipjbinding.ExtractOperationResult) {
                        currentOut?.close()
                        currentOut = null
                        if (!currentIsFolder && extractOperationResult != net.sf.sevenzipjbinding.ExtractOperationResult.OK) {
                            throw IOException("7z 解压失败: $extractOperationResult")
                        }
                    }
                })
                currentOut?.close()
            }
        }
        ArchiveExtractorRegistry.stripSingleRootDirIfNeeded(destDir)
        onProgress(ExtractProgress(100, totalBytes, totalBytes))
    }
}
