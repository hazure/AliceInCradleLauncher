package com.aliceincradle.launcher.runtime

import android.os.Build
import android.system.Os
import com.aliceincradle.launcher.capability.AicpAssetDeployer
import com.aliceincradle.launcher.capability.StoragePathProvider
import com.aliceincradle.launcher.logging.AppLogger
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Paths
import java.util.Locale
import java.util.zip.GZIPInputStream
import org.json.JSONObject

class WineRuntimeException(
    val code: String,
    message: String,
    cause: Throwable? = null
) : IOException(message, cause)

data class WineRuntimeLayout(
    val runtimeRoot: File,
    val wineBinary: File,
    val wineserverBinary: File?,
    val libDir: File?,
    val arm64ecFexDll: File?,
    val wow64FexDll: File?,
    val versionLabel: String,
    val reusedExisting: Boolean,
    val usedNativeLibraryCarrier: Boolean = false,
    val noExecDetected: Boolean = false
)

/**
 * Safely extracts R5H1 `.tar.gz` / `.tar` ARM64 Wine + FEX runtime bundles into an app-private
 * directory with path-traversal defense, POSIX execute-bit restoration, `noexec` detection,
 * read-only `nativeLibraryDir` compliant loader mapping, and idempotent ready checks.
 */
object WineRuntimeExtractor {
    private const val TAG = "AICL_WINE"
    private const val TAR_BLOCK_SIZE = 512
    private const val STREAM_BUFFER_SIZE = 16 * 1024
    const val READY_MARKER_FILE = ".wine_runtime_ready.json"
    private val ARCHIVE_SUFFIXES = listOf(".tar.gz", ".tgz", ".tar")
    private val WINE_BINARY_NAMES = listOf("wine", "wine64")
    private const val WINESERVER_NAME = "wineserver"
    private const val ARM64EC_FEX_DLL = "libarm64ecfex.dll"
    private const val WOW64_FEX_DLL = "libwow64fex.dll"

    /** Cheap non-extracting probe used by backend availability checks. */
    fun hasWineAsset(
        depsWineDir: File,
        wineRuntimeDir: File,
        nativeLibraryDir: File? = null
    ): Boolean {
        if (findNativeWineBinary(nativeLibraryDir) != null) return true
        if (findWineBinary(wineRuntimeDir) != null) return true
        if (findWineArchive(depsWineDir) != null) return true
        if (findWineBinary(depsWineDir) != null) return true
        return false
    }

    /** Returns true when a valid executable Wine loader is already available in native or extracted dir. */
    fun isRuntimeExtractedReady(
        wineRuntimeDir: File,
        nativeLibraryDir: File? = null
    ): Boolean {
        if (findNativeWineBinary(nativeLibraryDir) != null) return true
        val bin = findWineBinary(wineRuntimeDir) ?: return false
        if (!bin.canExecute()) {
            bin.setExecutable(true, false)
        }
        return bin.isFile && bin.canExecute()
    }

    /**
     * Detects whether [targetDir] resides on a filesystem mounted with the `noexec` flag by
     * matching the longest mount-point prefix in [procMountsFile] (default `/proc/mounts`).
     */
    fun detectNoExecMount(
        targetDir: File,
        procMountsFile: File = File("/proc/mounts")
    ): Boolean {
        if (!procMountsFile.isFile || !procMountsFile.canRead()) return false
        return try {
            val canonicalPath = targetDir.canonicalFile.path
            var bestMountLen = -1
            var bestHasNoExec = false
            procMountsFile.bufferedReader(StandardCharsets.UTF_8).useLines { lines ->
                for (line in lines) {
                    val parts = line.trim().split(Regex("\\s+"))
                    if (parts.size < 4) continue
                    val mountPoint = parts[1].replace("\\040", " ")
                    val options = parts[3].split(',')
                    val matches = mountPoint == "/" ||
                        canonicalPath == mountPoint ||
                        canonicalPath.startsWith(mountPoint.trimEnd('/') + "/")
                    if (matches && mountPoint.length > bestMountLen) {
                        bestMountLen = mountPoint.length
                        bestHasNoExec = options.any { it.equals("noexec", ignoreCase = true) }
                    }
                }
            }
            bestHasNoExec
        } catch (t: Throwable) {
            AppLogger.w(TAG, "Failed probing mount flags for ${targetDir.absolutePath}", t)
            false
        }
    }

    /** Read-only probe for `libwine.so` / `libwine64.so` in `nativeLibraryDir`. Never writes. */
    fun findNativeWineBinary(nativeLibraryDir: File?): File? {
        val dir = nativeLibraryDir?.takeIf { it.isDirectory } ?: return null
        val candidates = listOf(
            StoragePathProvider.WINE_NATIVE_LIB_NAME,
            StoragePathProvider.WINE64_NATIVE_LIB_NAME
        )
        for (name in candidates) {
            val f = File(dir, name)
            if (f.isFile && f.canExecute()) return f
        }
        return null
    }

    /** Read-only probe for `libwineserver.so` in `nativeLibraryDir`. Never writes. */
    fun findNativeWineserverBinary(nativeLibraryDir: File?): File? {
        val dir = nativeLibraryDir?.takeIf { it.isDirectory } ?: return null
        val f = File(dir, StoragePathProvider.WINESERVER_NATIVE_LIB_NAME)
        return f.takeIf { it.isFile && it.canExecute() }
    }

    /**
     * Installs a specific downloaded `.tar.gz` / `.tar` Wine archive atomically into [wineRuntimeDir],
     * stripping single redundant top-level directories and writing the ready marker.
     */
    fun installArchive(
        archive: File,
        wineRuntimeDir: File,
        extraDllSearchDir: File? = null,
        nativeLibraryDir: File? = null,
        onLog: (String) -> Unit = {}
    ): WineRuntimeLayout {
        if (!archive.isFile) {
            throw WineRuntimeException("WINE_ARCHIVE_MISSING", "Wine 压缩包不存在: ${archive.absolutePath}")
        }
        val archiveSha = AicpAssetDeployer.computeSha256(archive)
        tryReuseReadyRuntime(
            runtimeRoot = wineRuntimeDir,
            expectedArchive = archive,
            expectedSha256 = archiveSha,
            nativeLibraryDir = nativeLibraryDir
        )?.let { existing ->
            onLog("[WINE] 运行环境已就绪，幂等跳过解包 (${existing.versionLabel})")
            return existing
        }
        onLog("[WINE] 开始安全解包 Wine 运行时: ${archive.name}")
        extractArchiveAtomically(archive, wineRuntimeDir, onLog)
        val layout = inspectAndValidateLayout(
            runtimeRoot = wineRuntimeDir,
            extraDllSearchDir = extraDllSearchDir,
            nativeLibraryDir = nativeLibraryDir,
            reusedExisting = false,
            onLog = onLog
        )
        writeReadyMarker(
            runtimeRoot = wineRuntimeDir,
            archive = archive,
            archiveSha256 = archiveSha,
            layout = layout
        )
        return layout
    }

    /**
     * Ensures the Wine runtime under [wineRuntimeDir] is extracted, verified, and executable.
     * Skips extraction idempotently when the ready marker matches the current archive fingerprint.
     */
    fun ensureWineRuntimeReady(
        depsWineDir: File,
        wineRuntimeDir: File,
        nativeLibraryDir: File? = null,
        onLog: (String) -> Unit = {}
    ): WineRuntimeLayout {
        val archive = findWineArchive(depsWineDir)
        if (archive != null) {
            val archiveSha = AicpAssetDeployer.computeSha256(archive)
            tryReuseReadyRuntime(
                runtimeRoot = wineRuntimeDir,
                expectedArchive = archive,
                expectedSha256 = archiveSha,
                nativeLibraryDir = nativeLibraryDir
            )?.let { existing ->
                onLog("[WINE] 运行环境已就绪，幂等跳过解包 (${existing.versionLabel}): ${existing.wineBinary.absolutePath}")
                return existing
            }

            onLog("[WINE] 开始安全解包 Wine 运行时: ${archive.name}")
            extractArchiveAtomically(archive, wineRuntimeDir, onLog)
            val layout = inspectAndValidateLayout(
                runtimeRoot = wineRuntimeDir,
                extraDllSearchDir = depsWineDir,
                nativeLibraryDir = nativeLibraryDir,
                reusedExisting = false,
                onLog = onLog
            )
            writeReadyMarker(
                runtimeRoot = wineRuntimeDir,
                archive = archive,
                archiveSha256 = archiveSha,
                layout = layout
            )
            onLog("[WINE] 解包校验完成: wine=${layout.wineBinary.absolutePath}, nativeCarrier=${layout.usedNativeLibraryCarrier}, arm64ec=${layout.arm64ecFexDll != null}, wow64=${layout.wow64FexDll != null}")
            return layout
        }

        // Fallback: pre-unpacked runtime directly inside wineRuntimeDir, depsWineDir, or nativeLibraryDir carrier.
        val existingRoot = when {
            findWineBinary(wineRuntimeDir) != null -> wineRuntimeDir
            findWineBinary(depsWineDir) != null -> depsWineDir
            findNativeWineBinary(nativeLibraryDir) != null -> wineRuntimeDir.apply { if (!exists()) mkdirs() }
            else -> throw WineRuntimeException(
                code = "WINE_ARCHIVE_MISSING",
                message = "未找到 Wine 运行时压缩包或已解包目录，请将 deps/wine/*.tar.gz 放置于 ${depsWineDir.absolutePath}"
            )
        }
        val layout = inspectAndValidateLayout(
            runtimeRoot = existingRoot,
            extraDllSearchDir = depsWineDir,
            nativeLibraryDir = nativeLibraryDir,
            reusedExisting = true,
            onLog = onLog
        )
        onLog("[WINE] 复用已就绪的 Wine 运行目录: ${layout.wineBinary.absolutePath} (nativeCarrier=${layout.usedNativeLibraryCarrier})")
        return layout
    }

    internal fun findWineArchive(depsWineDir: File): File? {
        if (!depsWineDir.isDirectory) return null
        val files = depsWineDir.listFiles() ?: return null
        val candidates = files.filter { file ->
            if (!file.isFile || file.length() <= 0L) return@filter false
            val lower = file.name.lowercase(Locale.ROOT)
            ARCHIVE_SUFFIXES.any { lower.endsWith(it) }
        }
        if (candidates.isEmpty()) return null
        return candidates
            .sortedWith(
                compareByDescending<File> { it.name.lowercase(Locale.ROOT).contains("wine") }
                    .thenByDescending { it.lastModified() }
                    .thenBy { it.name }
            )
            .firstOrNull()
    }

    private fun tryReuseReadyRuntime(
        runtimeRoot: File,
        expectedArchive: File,
        expectedSha256: String,
        nativeLibraryDir: File? = null
    ): WineRuntimeLayout? {
        val markerFile = File(runtimeRoot, READY_MARKER_FILE)
        if (!markerFile.isFile) return null
        return try {
            val json = JSONObject(markerFile.readText(StandardCharsets.UTF_8))
            val sameArchive = json.optString("archiveName") == expectedArchive.name &&
                json.optLong("archiveSize", -1L) == expectedArchive.length() &&
                json.optString("archiveSha256").equals(expectedSha256, ignoreCase = true)
            if (!sameArchive) return null
            inspectAndValidateLayout(
                runtimeRoot = runtimeRoot,
                extraDllSearchDir = expectedArchive.parentFile,
                nativeLibraryDir = nativeLibraryDir,
                reusedExisting = true
            )
        } catch (t: Throwable) {
            AppLogger.w(TAG, "Ready marker check failed; will re-extract Wine runtime", t)
            null
        }
    }

    private fun extractArchiveAtomically(
        archive: File,
        targetDir: File,
        onLog: (String) -> Unit
    ) {
        val parent = targetDir.parentFile
            ?: throw WineRuntimeException("INVALID_RUNTIME_DIR", "无法解析 Wine 运行目录父级: ${targetDir.absolutePath}")
        if (!parent.exists() && !parent.mkdirs()) {
            throw WineRuntimeException("RUNTIME_DIR_CREATE_FAILED", "无法创建运行目录: ${parent.absolutePath}")
        }
        val stagingDir = File(parent, "${targetDir.name}.staging")
        val backupDir = File(parent, "${targetDir.name}.old")
        if (stagingDir.exists()) stagingDir.deleteRecursively()
        if (backupDir.exists()) backupDir.deleteRecursively()
        if (!stagingDir.mkdirs()) {
            throw WineRuntimeException("STAGING_DIR_CREATE_FAILED", "无法创建临时解包目录: ${stagingDir.absolutePath}")
        }

        try {
            extractTarOrTarGz(archive, stagingDir)
            stripSingleTopLevelDirIfPresent(stagingDir)
            if (findWineBinary(stagingDir) == null) {
                throw WineRuntimeException(
                    code = "WINE_BINARY_MISSING",
                    message = "Wine 压缩包解包后未发现可执行文件 wine / wine64 (${archive.name})"
                )
            }
            if (targetDir.exists()) {
                if (!targetDir.renameTo(backupDir)) {
                    targetDir.deleteRecursively()
                }
            }
            if (!stagingDir.renameTo(targetDir)) {
                if (backupDir.exists() && !targetDir.exists()) {
                    backupDir.renameTo(targetDir)
                }
                throw WineRuntimeException(
                    code = "RUNTIME_SWAP_FAILED",
                    message = "无法原子切换 Wine 运行目录至 ${targetDir.absolutePath}"
                )
            }
            if (backupDir.exists()) {
                backupDir.deleteRecursively()
            }
            onLog("[WINE] 原子切换运行目录完成: ${targetDir.absolutePath}")
        } catch (t: Throwable) {
            if (stagingDir.exists()) {
                stagingDir.deleteRecursively()
            }
            if (t is WineRuntimeException) throw t
            throw WineRuntimeException("WINE_EXTRACT_FAILED", "解包 Wine 压缩包失败: ${t.message}", t)
        }
    }

    internal fun stripSingleTopLevelDirIfPresent(dir: File) {
        val children = dir.listFiles()?.filterNot { it.name.startsWith(".") } ?: return
        if (children.size != 1 || !children[0].isDirectory) return
        val wrapper = children[0]
        // Only strip wrapper if it actually holds standard runtime layout or subdirectories (never strip `bin`/`lib` itself).
        val wrapperNameLower = wrapper.name.lowercase(Locale.ROOT)
        if (wrapperNameLower in setOf("bin", "lib", "lib64", "share", "include", "usr", "etc")) return
        val innerEntries = wrapper.listFiles() ?: return
        if (innerEntries.isEmpty()) return
        for (entry in innerEntries) {
            val dest = File(dir, entry.name)
            if (dest.exists()) {
                dest.deleteRecursively()
            }
            if (!entry.renameTo(dest)) {
                entry.copyRecursively(dest, overwrite = true)
                entry.deleteRecursively()
            }
        }
        wrapper.deleteRecursively()
    }

    internal fun extractTarOrTarGz(archive: File, destDir: File) {
        val canonicalRoot = destDir.canonicalFile
        FileInputStream(archive).use { rawFile ->
            val buffered = BufferedInputStream(rawFile, STREAM_BUFFER_SIZE)
            buffered.mark(2)
            val b0 = buffered.read()
            val b1 = buffered.read()
            buffered.reset()
            val isGzip = (b0 == 0x1F && b1 == 0x8B)
            val tarStream: InputStream = if (isGzip) GZIPInputStream(buffered, STREAM_BUFFER_SIZE) else buffered
            tarStream.use { stream ->
                extractTarStream(stream, canonicalRoot)
            }
        }
    }

    /**
     * Streams a `.tar.gz` or `.tar` archive and selectively invokes [entryHandler] for each regular
     * file entry after validating paths against directory traversal.
     */
    internal fun streamTarOrTarGzFiles(
        archive: File,
        entryHandler: (relativePath: String, size: Long, input: InputStream) -> Boolean
    ) {
        FileInputStream(archive).use { rawFile ->
            val buffered = BufferedInputStream(rawFile, STREAM_BUFFER_SIZE)
            buffered.mark(2)
            val b0 = buffered.read()
            val b1 = buffered.read()
            buffered.reset()
            val isGzip = (b0 == 0x1F && b1 == 0x8B)
            val tarStream: InputStream = if (isGzip) GZIPInputStream(buffered, STREAM_BUFFER_SIZE) else buffered
            tarStream.use { stream ->
                streamTarFiles(stream, entryHandler)
            }
        }
    }

    private fun streamTarFiles(
        input: InputStream,
        entryHandler: (relativePath: String, size: Long, input: InputStream) -> Boolean
    ) {
        val header = ByteArray(TAR_BLOCK_SIZE)
        var pendingLongName: String? = null
        var paxPath: String? = null
        var paxSize: Long? = null

        while (true) {
            val readCount = readFullyOrEof(input, header, TAR_BLOCK_SIZE)
            if (readCount == 0 || isAllZero(header)) break
            if (readCount < TAR_BLOCK_SIZE) {
                throw WineRuntimeException("CORRUPT_TAR", "TAR 归档头部被截断 (read=$readCount)")
            }

            val rawName = readNullTerminatedString(header, 0, 100)
            val headerSize = parseOctal(header, 124, 12)
            val typeFlag = header[156].toInt().toChar()
            val prefix = readNullTerminatedString(header, 345, 155)
            val entrySize = paxSize ?: headerSize
            if (entrySize < 0L) {
                throw WineRuntimeException("CORRUPT_TAR", "TAR 条目大小非法: $entrySize")
            }

            when (typeFlag) {
                'L' -> {
                    pendingLongName = readEntryAsUtf8(input, entrySize).trimEnd('\u0000')
                    skipTarPadding(input, entrySize)
                    continue
                }
                'K', 'g' -> {
                    skipBytesExact(input, entrySize)
                    skipTarPadding(input, entrySize)
                    continue
                }
                'x' -> {
                    val pax = parsePaxHeaders(readEntryAsUtf8(input, entrySize))
                    pax["path"]?.let { paxPath = it }
                    pax["size"]?.toLongOrNull()?.let { paxSize = it }
                    skipTarPadding(input, entrySize)
                    continue
                }
            }

            val combinedName = paxPath
                ?: pendingLongName
                ?: if (prefix.isNotEmpty()) "$prefix/$rawName" else rawName
            pendingLongName = null
            paxPath = null
            paxSize = null

            val sanitizedRel = sanitizeArchiveRelativePath(combinedName)
            if ((typeFlag == '0' || typeFlag == '\u0000') && sanitizedRel.isNotEmpty()) {
                val limited = BoundedInputStream(input, entrySize)
                val consumed = entryHandler(sanitizedRel, entrySize, limited)
                val remaining = limited.remainingBytes()
                if (!consumed || remaining > 0L) {
                    skipBytesExact(input, remaining)
                }
            } else {
                skipBytesExact(input, entrySize)
            }
            skipTarPadding(input, entrySize)
        }
    }

    private class BoundedInputStream(
        private val delegate: InputStream,
        private var remaining: Long
    ) : InputStream() {
        fun remainingBytes(): Long = remaining

        override fun read(): Int {
            if (remaining <= 0L) return -1
            val b = delegate.read()
            if (b >= 0) remaining--
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining <= 0L) return -1
            val maxRead = minOf(len.toLong(), remaining).toInt()
            val n = delegate.read(b, off, maxRead)
            if (n > 0) remaining -= n
            return n
        }
    }

    private fun extractTarStream(input: InputStream, canonicalRoot: File) {
        val header = ByteArray(TAR_BLOCK_SIZE)
        var pendingLongName: String? = null
        var pendingLongLink: String? = null
        var paxPath: String? = null
        var paxLinkPath: String? = null
        var paxSize: Long? = null
        val ioBuffer = ByteArray(STREAM_BUFFER_SIZE)
        val pendingSymlinkFallbacks = mutableListOf<Pair<File, File>>()

        while (true) {
            val readCount = readFullyOrEof(input, header, TAR_BLOCK_SIZE)
            if (readCount == 0 || isAllZero(header)) {
                break
            }
            if (readCount < TAR_BLOCK_SIZE) {
                throw WineRuntimeException("CORRUPT_TAR", "TAR 归档头部被截断 (read=$readCount)")
            }

            val rawName = readNullTerminatedString(header, 0, 100)
            val mode = parseOctal(header, 100, 8)
            val headerSize = parseOctal(header, 124, 12)
            val typeFlag = header[156].toInt().toChar()
            val rawLinkName = readNullTerminatedString(header, 157, 100)
            val prefix = readNullTerminatedString(header, 345, 155)

            val entrySize = paxSize ?: headerSize
            if (entrySize < 0L) {
                throw WineRuntimeException("CORRUPT_TAR", "TAR 条目大小非法: $entrySize")
            }

            when (typeFlag) {
                'L' -> {
                    pendingLongName = readEntryAsUtf8(input, entrySize).trimEnd('\u0000')
                    skipTarPadding(input, entrySize)
                    continue
                }
                'K' -> {
                    pendingLongLink = readEntryAsUtf8(input, entrySize).trimEnd('\u0000')
                    skipTarPadding(input, entrySize)
                    continue
                }
                'x' -> {
                    val paxText = readEntryAsUtf8(input, entrySize)
                    val pax = parsePaxHeaders(paxText)
                    pax["path"]?.let { paxPath = it }
                    pax["linkpath"]?.let { paxLinkPath = it }
                    pax["size"]?.toLongOrNull()?.let { paxSize = it }
                    skipTarPadding(input, entrySize)
                    continue
                }
                'g' -> {
                    // Global PAX header: consume and continue.
                    skipBytesExact(input, entrySize)
                    skipTarPadding(input, entrySize)
                    continue
                }
            }

            val combinedName = paxPath
                ?: pendingLongName
                ?: if (prefix.isNotEmpty()) "$prefix/$rawName" else rawName
            val combinedLink = paxLinkPath ?: pendingLongLink ?: rawLinkName

            pendingLongName = null
            pendingLongLink = null
            paxPath = null
            paxLinkPath = null
            paxSize = null

            val sanitizedRel = sanitizeArchiveRelativePath(combinedName)
            if (sanitizedRel.isEmpty()) {
                skipBytesExact(input, entrySize)
                skipTarPadding(input, entrySize)
                continue
            }

            val outFile = resolveSafeChild(canonicalRoot, sanitizedRel)
            when (typeFlag) {
                '5' -> {
                    if (!outFile.exists() && !outFile.mkdirs()) {
                        throw WineRuntimeException("DIR_CREATE_FAILED", "无法创建目录: ${outFile.absolutePath}")
                    }
                    skipBytesExact(input, entrySize)
                }
                '0', '\u0000' -> {
                    val parentDir = outFile.parentFile
                    if (parentDir != null && !parentDir.exists() && !parentDir.mkdirs()) {
                        throw WineRuntimeException("DIR_CREATE_FAILED", "无法创建父目录: ${parentDir.absolutePath}")
                    }
                    if (outFile.exists() && !outFile.delete()) {
                        throw WineRuntimeException("FILE_REPLACE_FAILED", "无法替换文件: ${outFile.absolutePath}")
                    }
                    BufferedOutputStream(FileOutputStream(outFile), STREAM_BUFFER_SIZE).use { out ->
                        var remaining = entrySize
                        while (remaining > 0L) {
                            val chunk = minOf(ioBuffer.size.toLong(), remaining).toInt()
                            val n = input.read(ioBuffer, 0, chunk)
                            if (n <= 0) {
                                throw EOFException("Unexpected EOF while extracting $sanitizedRel")
                            }
                            out.write(ioBuffer, 0, n)
                            remaining -= n
                        }
                    }
                    val shouldBeExecutable = (mode and 0x49L) != 0L ||
                        isInsideBinDir(sanitizedRel) ||
                        sanitizedRel.endsWith(".so", ignoreCase = true) ||
                        sanitizedRel.contains(".so.")
                    outFile.setReadable(true, false)
                    if (shouldBeExecutable) {
                        outFile.setExecutable(true, false)
                    }
                }
                '2' -> {
                    skipBytesExact(input, entrySize)
                    val resolvedTarget = validateSafeLinkTarget(canonicalRoot, outFile.parentFile ?: canonicalRoot, combinedLink)
                    if (!createSymlinkSafe(outFile, combinedLink)) {
                        pendingSymlinkFallbacks += (outFile to resolvedTarget)
                    }
                }
                '1' -> {
                    skipBytesExact(input, entrySize)
                    val targetRel = sanitizeArchiveRelativePath(combinedLink)
                    val targetFile = resolveSafeChild(canonicalRoot, targetRel)
                    val parentDir = outFile.parentFile
                    if (parentDir != null && !parentDir.exists()) parentDir.mkdirs()
                    if (targetFile.isFile) {
                        targetFile.copyTo(outFile, overwrite = true)
                        if (targetFile.canExecute()) outFile.setExecutable(true, false)
                    }
                }
                else -> {
                    skipBytesExact(input, entrySize)
                }
            }
            skipTarPadding(input, entrySize)
        }

        // Safe fallback copy for symlinks if the host filesystem rejected symlink creation.
        for ((linkFile, resolvedTarget) in pendingSymlinkFallbacks) {
            if (!linkFile.exists() && resolvedTarget.isFile) {
                linkFile.parentFile?.mkdirs()
                resolvedTarget.copyTo(linkFile, overwrite = true)
                linkFile.setReadable(true, false)
                if (resolvedTarget.canExecute()) {
                    linkFile.setExecutable(true, false)
                }
            }
        }
    }

    private fun sanitizeArchiveRelativePath(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.startsWith("/") || trimmed.contains('\\') || trimmed.contains('\u0000')) {
            throw WineRuntimeException("PATH_TRAVERSAL", "拒绝非法的归档绝对/反斜杠路径: $raw")
        }
        val normalized = trimmed.removePrefix("./").trimEnd('/')
        if (normalized.isEmpty() || normalized == ".") return ""
        val segments = normalized.split('/')
        for (segment in segments) {
            if (segment == "..") {
                throw WineRuntimeException("PATH_TRAVERSAL", "检测到路径穿越条目，已中止解包: $raw")
            }
        }
        return segments.filter { it.isNotEmpty() && it != "." }.joinToString("/")
    }

    private fun resolveSafeChild(canonicalRoot: File, relativePath: String): File {
        val candidate = File(canonicalRoot, relativePath).canonicalFile
        val rootPath = canonicalRoot.path.trimEnd(File.separatorChar)
        val candPath = candidate.path
        if (candPath != rootPath && !candPath.startsWith(rootPath + File.separatorChar)) {
            throw WineRuntimeException("PATH_TRAVERSAL", "归档条目越界出目标目录: $relativePath")
        }
        return candidate
    }

    private fun validateSafeLinkTarget(canonicalRoot: File, linkParent: File, target: String): File {
        if (target.isBlank() || target.startsWith("/") || target.contains('\u0000')) {
            throw WineRuntimeException("PATH_TRAVERSAL", "拒绝非法绝对符号链接目标: $target")
        }
        val resolved = File(linkParent, target).canonicalFile
        val rootPath = canonicalRoot.path.trimEnd(File.separatorChar)
        if (resolved.path != rootPath && !resolved.path.startsWith(rootPath + File.separatorChar)) {
            throw WineRuntimeException("PATH_TRAVERSAL", "符号链接目标越界出运行目录: $target")
        }
        return resolved
    }

    private fun createSymlinkSafe(linkFile: File, target: String): Boolean {
        val parent = linkFile.parentFile
        if (parent != null && !parent.exists()) parent.mkdirs()
        if (symlinkEntryExists(linkFile)) linkFile.delete()
        try {
            Os.symlink(target, linkFile.absolutePath)
            if (symlinkEntryExists(linkFile)) {
                return true
            }
        } catch (t: Throwable) {
            AppLogger.w(TAG, "Os.symlink unavailable for ${linkFile.name}, attempting NIO symlink", t)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O || Build.VERSION.SDK_INT == 0) {
            try {
                Files.createSymbolicLink(Paths.get(linkFile.absolutePath), Paths.get(target))
                if (symlinkEntryExists(linkFile)) {
                    return true
                }
            } catch (t: Throwable) {
                AppLogger.w(TAG, "Failed creating symlink ${linkFile.name} -> $target; will fallback to copy", t)
            }
        }
        return false
    }

    private fun symlinkEntryExists(file: File): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O || Build.VERSION.SDK_INT == 0) {
            return try {
                Files.exists(Paths.get(file.absolutePath), LinkOption.NOFOLLOW_LINKS)
            } catch (t: Throwable) {
                AppLogger.w(TAG, "Failed checking symlink existence via NIO", t)
                file.exists()
            }
        }
        return file.exists()
    }

    private fun inspectAndValidateLayout(
        runtimeRoot: File,
        extraDllSearchDir: File?,
        nativeLibraryDir: File? = null,
        reusedExisting: Boolean,
        onLog: (String) -> Unit = {}
    ): WineRuntimeLayout {
        val noExecMount = detectNoExecMount(runtimeRoot)
        val extractedWineBin = findWineBinary(runtimeRoot)
        val nativeWineBin = findNativeWineBinary(nativeLibraryDir)

        // Prefer W^X-compliant nativeLibraryDir carrier (libwine.so / libwine64.so) when packaged;
        // never attempt writes into the read-only nativeLibraryDir.
        val useNativeCarrier = nativeWineBin != null
        val wineBin = when {
            useNativeCarrier -> {
                onLog("[WINE] 优先使用 W^X 合规原生载体: ${nativeWineBin!!.absolutePath}")
                nativeWineBin
            }
            extractedWineBin != null -> {
                if (!extractedWineBin.canExecute()) {
                    extractedWineBin.setExecutable(true, false)
                }
                if (!extractedWineBin.canExecute()) {
                    throw WineRuntimeException(
                        code = "WINE_NOEXEC_BLOCKED",
                        message = "当前设备系统限制过严，无法执行外部容器，请尝试通过 Termux 运行"
                    )
                }
                if (noExecMount) {
                    onLog("[WARN] 检测到目录 ${runtimeRoot.absolutePath} 处于 noexec 挂载环境，执行可能受限")
                }
                extractedWineBin
            }
            else -> throw WineRuntimeException(
                code = "WINE_BINARY_MISSING",
                message = "未在 ${runtimeRoot.absolutePath} 或 nativeLibraryDir 中找到可执行文件 wine / libwine.so"
            )
        }

        val extractedBinDir = extractedWineBin?.parentFile
        val wineserver = findNativeWineserverBinary(nativeLibraryDir)
            ?: extractedBinDir?.let { File(it, WINESERVER_NAME) }?.takeIf { it.isFile }?.also {
                if (!it.canExecute()) it.setExecutable(true, false)
            }
        // Effective prefix root always stays anchored on extracted deps/wine libraries (never nativeLibraryDir).
        val effectiveRoot = extractedBinDir?.parentFile?.takeIf { it.isDirectory } ?: runtimeRoot
        val libDir = listOf(File(effectiveRoot, "lib"), File(effectiveRoot, "lib64"))
            .firstOrNull { it.isDirectory }

        val arm64ecDll = findFileRecursive(effectiveRoot, ARM64EC_FEX_DLL)
            ?: extraDllSearchDir?.let { findFileRecursive(it, ARM64EC_FEX_DLL) }
        val wow64Dll = findFileRecursive(effectiveRoot, WOW64_FEX_DLL)
            ?: extraDllSearchDir?.let { findFileRecursive(it, WOW64_FEX_DLL) }

        val versionLabel = readBuildMetadataVersion(effectiveRoot)
            ?: readBuildMetadataVersion(runtimeRoot)
            ?: effectiveRoot.name

        return WineRuntimeLayout(
            runtimeRoot = effectiveRoot,
            wineBinary = wineBin,
            wineserverBinary = wineserver,
            libDir = libDir,
            arm64ecFexDll = arm64ecDll,
            wow64FexDll = wow64Dll,
            versionLabel = versionLabel,
            reusedExisting = reusedExisting,
            usedNativeLibraryCarrier = useNativeCarrier,
            noExecDetected = noExecMount
        )
    }

    private fun writeReadyMarker(
        runtimeRoot: File,
        archive: File,
        archiveSha256: String,
        layout: WineRuntimeLayout
    ) {
        val marker = File(runtimeRoot, READY_MARKER_FILE)
        val tmp = File(runtimeRoot, "$READY_MARKER_FILE.tmp")
        val json = JSONObject().apply {
            put("archiveName", archive.name)
            put("archiveSize", archive.length())
            put("archiveLastModified", archive.lastModified())
            put("archiveSha256", archiveSha256)
            put("wineBinary", layout.wineBinary.absolutePath)
            put("versionLabel", layout.versionLabel)
            put("arm64ecFexDll", layout.arm64ecFexDll?.absolutePath ?: "")
            put("wow64FexDll", layout.wow64FexDll?.absolutePath ?: "")
        }
        tmp.writeText(json.toString(2), StandardCharsets.UTF_8)
        if (marker.exists()) marker.delete()
        if (!tmp.renameTo(marker)) {
            marker.writeText(json.toString(2), StandardCharsets.UTF_8)
            tmp.delete()
        }
    }

    private fun findWineBinary(root: File): File? {
        if (!root.isDirectory) return null
        // 1. Direct bin/wine or bin/wine64
        for (name in WINE_BINARY_NAMES) {
            val direct = File(File(root, "bin"), name)
            if (direct.isFile) return direct
        }
        // 2. Single nested bundle directory <subDir>/bin/wine
        val children = root.listFiles() ?: return null
        for (child in children) {
            if (!child.isDirectory) continue
            for (name in WINE_BINARY_NAMES) {
                val nested = File(File(child, "bin"), name)
                if (nested.isFile) return nested
            }
        }
        return null
    }

    private fun findFileRecursive(root: File, targetFileName: String, maxDepth: Int = 5): File? {
        if (!root.isDirectory) return null
        fun walk(dir: File, depth: Int): File? {
            if (depth > maxDepth) return null
            val entries = dir.listFiles() ?: return null
            for (entry in entries) {
                if (entry.isFile && entry.name.equals(targetFileName, ignoreCase = true)) {
                    return entry
                }
            }
            for (entry in entries) {
                if (entry.isDirectory) {
                    walk(entry, depth + 1)?.let { return it }
                }
            }
            return null
        }
        return walk(root, 0)
    }

    private fun readBuildMetadataVersion(dir: File): String? {
        val metaFile = File(dir, "BUILD_METADATA.json")
        if (!metaFile.isFile) return null
        return try {
            val obj = JSONObject(metaFile.readText(StandardCharsets.UTF_8))
            obj.optString("version").takeIf { it.isNotBlank() }
                ?: obj.optString("releaseTag").takeIf { it.isNotBlank() }
        } catch (t: Throwable) {
            AppLogger.w(TAG, "Failed parsing BUILD_METADATA.json", t)
            null
        }
    }

    private fun isInsideBinDir(relPath: String): Boolean {
        val parts = relPath.split('/')
        return parts.size >= 2 && parts[parts.size - 2].equals("bin", ignoreCase = true)
    }

    private fun readFullyOrEof(input: InputStream, buf: ByteArray, length: Int): Int {
        var total = 0
        while (total < length) {
            val n = input.read(buf, total, length - total)
            if (n < 0) break
            total += n
        }
        return total
    }

    private fun isAllZero(block: ByteArray): Boolean {
        for (b in block) {
            if (b.toInt() != 0) return false
        }
        return true
    }

    private fun readNullTerminatedString(buf: ByteArray, offset: Int, length: Int): String {
        var end = offset
        val max = offset + length
        while (end < max && buf[end].toInt() != 0) {
            end++
        }
        return String(buf, offset, end - offset, StandardCharsets.UTF_8)
    }

    internal fun parseOctal(buf: ByteArray, offset: Int, length: Int): Long {
        if (length <= 0) return 0L
        val firstByte = buf[offset].toInt() and 0xFF
        if ((firstByte and 0x80) != 0) {
            val negative = firstByte == 0xFF
            var value = if (negative) -1L else (firstByte and 0x7F).toLong()
            for (i in 1 until length) {
                value = (value shl 8) or (buf[offset + i].toInt() and 0xFF).toLong()
            }
            return value
        }
        val text = readNullTerminatedString(buf, offset, length).trim()
        if (text.isEmpty()) return 0L
        return text.toLongOrNull(8)
            ?: throw WineRuntimeException("CORRUPT_TAR", "无法解析 TAR 八进制字段: '$text'")
    }

    private fun readEntryAsUtf8(input: InputStream, size: Long): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(1024)
        var remaining = size
        while (remaining > 0L) {
            val chunk = minOf(buf.size.toLong(), remaining).toInt()
            val n = input.read(buf, 0, chunk)
            if (n <= 0) throw EOFException("Unexpected EOF while reading TAR metadata entry")
            out.write(buf, 0, n)
            remaining -= n
        }
        return out.toString(StandardCharsets.UTF_8.name())
    }

    private fun parsePaxHeaders(raw: String): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        for (line in raw.lineSequence()) {
            val spaceIdx = line.indexOf(' ')
            if (spaceIdx <= 0) continue
            val kv = line.substring(spaceIdx + 1)
            val eqIdx = kv.indexOf('=')
            if (eqIdx <= 0) continue
            map[kv.substring(0, eqIdx)] = kv.substring(eqIdx + 1)
        }
        return map
    }

    private fun skipBytesExact(input: InputStream, count: Long) {
        var remaining = count
        val discard = ByteArray(4096)
        while (remaining > 0L) {
            val chunk = minOf(discard.size.toLong(), remaining).toInt()
            val n = input.read(discard, 0, chunk)
            if (n <= 0) break
            remaining -= n
        }
    }

    private fun skipTarPadding(input: InputStream, entrySize: Long) {
        val rem = (entrySize % TAR_BLOCK_SIZE).toInt()
        if (rem != 0) {
            skipBytesExact(input, (TAR_BLOCK_SIZE - rem).toLong())
        }
    }
}
