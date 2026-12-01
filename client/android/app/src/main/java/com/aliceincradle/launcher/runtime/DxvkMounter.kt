package com.aliceincradle.launcher.runtime

import com.aliceincradle.launcher.capability.AicpAssetDeployer
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.Locale
import org.json.JSONObject

class DxvkMountException(
    val code: String,
    message: String,
    cause: Throwable? = null
) : IOException(message, cause)

enum class DxvkMountItemStatus {
    COPIED,
    SKIPPED_UP_TO_DATE,
    MISSING_SOURCE
}

data class DxvkMountItemResult(
    val dllName: String,
    val sourceFile: File?,
    val targetFile: File,
    val status: DxvkMountItemStatus,
    val sha256: String? = null
)

data class DxvkMountReport(
    val system32Dir: File,
    val items: List<DxvkMountItemResult>,
    val warnings: List<String>
) {
    val copiedCount: Int get() = items.count { it.status == DxvkMountItemStatus.COPIED }
    val skippedCount: Int get() = items.count { it.status == DxvkMountItemStatus.SKIPPED_UP_TO_DATE }
}

/**
 * Idempotently mounts DXVK core DLLs (`d3d11.dll`, `dxgi.dll`, etc.) from `deps/dxvk/`
 * into `WINEPREFIX/drive_c/windows/system32/` using streaming SHA-256 comparison and atomic writes.
 */
object DxvkMounter {
    private const val STREAM_BUFFER_BYTES = 16 * 1024
    private const val MAX_SEARCH_DEPTH = 3

    fun mount(
        depsDxvkDir: File,
        winePrefixDir: File,
        dllNames: List<String> = FexWineRuntimeConfig.DEFAULT_DXVK_DLLS,
        requireAll: Boolean = false,
        onLog: (String) -> Unit = {}
    ): DxvkMountReport {
        val system32Dir = File(File(File(winePrefixDir, "drive_c"), "windows"), "system32")
        if (!system32Dir.exists() && !system32Dir.mkdirs()) {
            throw DxvkMountException(
                code = "SYSTEM32_CREATE_FAILED",
                message = "无法创建 Wine system32 目录: ${system32Dir.absolutePath}"
            )
        }
        if (!system32Dir.isDirectory || !system32Dir.canWrite()) {
            throw DxvkMountException(
                code = "SYSTEM32_NOT_WRITABLE",
                message = "Wine system32 目录不可写: ${system32Dir.absolutePath}"
            )
        }

        val results = ArrayList<DxvkMountItemResult>(dllNames.size)
        val warnings = mutableListOf<String>()

        for (rawDllName in dllNames) {
            val dllName = rawDllName.trim()
            if (dllName.isEmpty()) continue
            val targetFile = File(system32Dir, dllName)
            val sourceFile = findDllInDxvkDir(depsDxvkDir, dllName)
            if (sourceFile == null) {
                if (requireAll) {
                    throw DxvkMountException(
                        code = "DXVK_DLL_MISSING",
                        message = "未在 ${depsDxvkDir.absolutePath} 中找到必需的 DXVK DLL: $dllName"
                    )
                }
                val warn = "[WARN] DXVK 源目录未找到 $dllName (${depsDxvkDir.absolutePath})，已跳过挂载"
                warnings += warn
                onLog(warn)
                results += DxvkMountItemResult(
                    dllName = dllName,
                    sourceFile = null,
                    targetFile = targetFile,
                    status = DxvkMountItemStatus.MISSING_SOURCE
                )
                continue
            }

            try {
                val sourceSha = AicpAssetDeployer.computeSha256(sourceFile)
                if (targetFile.isFile &&
                    targetFile.length() == sourceFile.length() &&
                    AicpAssetDeployer.computeSha256(targetFile).equals(sourceSha, ignoreCase = true)
                ) {
                    results += DxvkMountItemResult(
                        dllName = dllName,
                        sourceFile = sourceFile,
                        targetFile = targetFile,
                        status = DxvkMountItemStatus.SKIPPED_UP_TO_DATE,
                        sha256 = sourceSha
                    )
                    onLog("[DXVK] $dllName 已是最新，幂等跳过 (${targetFile.absolutePath})")
                    continue
                }

                copyAtomicallyWithVerify(sourceFile, targetFile, sourceSha)
                results += DxvkMountItemResult(
                    dllName = dllName,
                    sourceFile = sourceFile,
                    targetFile = targetFile,
                    status = DxvkMountItemStatus.COPIED,
                    sha256 = sourceSha
                )
                onLog("[DXVK] 已挂载 $dllName -> ${targetFile.absolutePath}")
            } catch (t: Throwable) {
                if (t is DxvkMountException) throw t
                throw DxvkMountException(
                    code = "DXVK_COPY_FAILED",
                    message = "挂载 DXVK DLL ($dllName) 失败: ${t.message}",
                    cause = t
                )
            }
        }

        return DxvkMountReport(
            system32Dir = system32Dir,
            items = results,
            warnings = warnings
        )
    }

    fun hasRequiredDlls(
        depsDxvkDir: File,
        dllNames: List<String> = FexWineRuntimeConfig.DEFAULT_DXVK_DLLS
    ): Boolean {
        if (!depsDxvkDir.isDirectory || dllNames.isEmpty()) return false
        return dllNames.all { dll -> findDllInDxvkDir(depsDxvkDir, dll) != null }
    }

    /**
     * Streams a DXVK `.tar.gz` / `.tar` release archive and extracts ONLY whitelisted 64-bit DLLs
     * (e.g. `dxvk-x.y/x64/d3d11.dll`, `dxvk-x.y/x64/dxgi.dll`, stripping archive prefixes) atomically into [destDxvkDir].
     */
    fun extractDllsFromArchive(
        archive: File,
        destDxvkDir: File,
        allowList: List<String> = FexWineRuntimeConfig.DEFAULT_DXVK_DLLS,
        versionLabel: String = "",
        onLog: (String) -> Unit = {}
    ): Map<String, File> {
        if (!archive.isFile) {
            throw DxvkMountException("DXVK_ARCHIVE_MISSING", "DXVK 压缩包不存在: ${archive.absolutePath}")
        }
        if (!destDxvkDir.exists() && !destDxvkDir.mkdirs()) {
            throw DxvkMountException("DXVK_DIR_CREATE_FAILED", "无法创建 DXVK 目录: ${destDxvkDir.absolutePath}")
        }
        val normalizedAllow = allowList
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
            .associateBy { it }
        val extracted = LinkedHashMap<String, File>()
        val extractedFromX64 = HashSet<String>()
        val shaByName = LinkedHashMap<String, String>()
        val buffer = ByteArray(STREAM_BUFFER_BYTES)

        try {
            WineRuntimeExtractor.streamTarOrTarGzFiles(archive) { relativePath, _, stream ->
                val parts = relativePath.split('/').filter { it.isNotEmpty() }
                val fileName = parts.lastOrNull() ?: return@streamTarOrTarGzFiles false
                val lowerName = fileName.lowercase(Locale.ROOT)
                if (lowerName !in normalizedAllow) return@streamTarOrTarGzFiles false

                val parentFolder = parts.getOrNull(parts.size - 2)?.lowercase(Locale.ROOT).orEmpty()
                val isX64 = parentFolder == "x64"
                val isX32 = parentFolder == "x32" || parentFolder == "x86"
                // Prefer x64 DLLs; never overwrite an extracted x64 DLL with x32/other.
                if (isX32) return@streamTarOrTarGzFiles false
                if (lowerName in extractedFromX64 && !isX64) return@streamTarOrTarGzFiles false

                val canonicalFileName = allowList.firstOrNull { it.equals(lowerName, ignoreCase = true) } ?: fileName
                val targetFile = File(destDxvkDir, canonicalFileName)
                val tmpFile = File(destDxvkDir, "$canonicalFileName.tmp")
                if (tmpFile.exists()) tmpFile.delete()
                try {
                    FileOutputStream(tmpFile).use { out ->
                        while (true) {
                            val n = stream.read(buffer)
                            if (n <= 0) break
                            out.write(buffer, 0, n)
                        }
                        out.fd.sync()
                    }
                    if (tmpFile.length() <= 0L) {
                        throw DxvkMountException("DXVK_EMPTY_DLL", "提取到空的 DXVK DLL: $canonicalFileName")
                    }
                    val sha = AicpAssetDeployer.computeSha256(tmpFile)
                    if (targetFile.exists() && !targetFile.delete()) {
                        throw DxvkMountException("DXVK_REPLACE_FAILED", "无法替换既有 DLL: ${targetFile.absolutePath}")
                    }
                    if (!tmpFile.renameTo(targetFile)) {
                        throw DxvkMountException("DXVK_RENAME_FAILED", "无法原子落盘 DLL: ${targetFile.absolutePath}")
                    }
                    extracted[canonicalFileName] = targetFile
                    shaByName[canonicalFileName] = sha
                    if (isX64) extractedFromX64 += lowerName
                    onLog("[DXVK] 已提取 $relativePath -> ${targetFile.absolutePath}")
                } catch (t: Throwable) {
                    if (tmpFile.exists()) tmpFile.delete()
                    throw t
                }
                true
            }
        } catch (t: Throwable) {
            if (t is DxvkMountException) throw t
            throw DxvkMountException("DXVK_EXTRACT_FAILED", "解压 DXVK 压缩包失败: ${t.message}", t)
        }

        val missing = allowList.filter { req -> extracted.keys.none { it.equals(req, ignoreCase = true) } }
        if (missing.isNotEmpty()) {
            throw DxvkMountException(
                code = "DXVK_REQUIRED_DLL_NOT_IN_ARCHIVE",
                message = "DXVK 压缩包缺少必需文件: ${missing.joinToString(", ")}"
            )
        }

        val metaFile = File(destDxvkDir, ".dxvk_ready.json")
        val metaTmp = File(destDxvkDir, ".dxvk_ready.json.tmp")
        val metaJson = JSONObject().apply {
            put("version", versionLabel)
            put("archiveName", archive.name)
            val dllsObj = JSONObject()
            shaByName.forEach { (k, v) -> dllsObj.put(k, v) }
            put("dllSha256", dllsObj)
        }
        metaTmp.writeText(metaJson.toString(2), StandardCharsets.UTF_8)
        if (metaFile.exists()) metaFile.delete()
        if (!metaTmp.renameTo(metaFile)) {
            metaFile.writeText(metaJson.toString(2), StandardCharsets.UTF_8)
            metaTmp.delete()
        }

        return extracted
    }

    private fun findDllInDxvkDir(depsDxvkDir: File, dllName: String): File? {
        if (!depsDxvkDir.isDirectory) return null
        // 1. Direct deps/dxvk/<dll>
        depsDxvkDir.listFiles()
            ?.firstOrNull { it.isFile && it.name.equals(dllName, ignoreCase = true) && it.length() > 0L }
            ?.let { return it }
        // 2. deps/dxvk/x64/<dll>
        val x64Dir = File(depsDxvkDir, "x64")
        if (x64Dir.isDirectory) {
            x64Dir.listFiles()
                ?.firstOrNull { it.isFile && it.name.equals(dllName, ignoreCase = true) && it.length() > 0L }
                ?.let { return it }
        }
        // 3. Recursive fallback (e.g. deps/dxvk/dxvk-3.2/x64/<dll>)
        fun walk(dir: File, depth: Int): File? {
            if (depth > MAX_SEARCH_DEPTH) return null
            val children = dir.listFiles() ?: return null
            // Prefer x64 subdirectories before x32
            val orderedDirs = children.filter { it.isDirectory }
                .sortedWith(compareByDescending<File> { it.name.equals("x64", ignoreCase = true) }.thenBy { it.name })
            for (child in children) {
                if (child.isFile && child.name.equals(dllName, ignoreCase = true) && child.length() > 0L) {
                    return child
                }
            }
            for (sub in orderedDirs) {
                walk(sub, depth + 1)?.let { return it }
            }
            return null
        }
        return walk(depsDxvkDir, 0)
    }

    private fun copyAtomicallyWithVerify(source: File, target: File, expectedSha256: String) {
        val parent = target.parentFile
            ?: throw DxvkMountException("INVALID_TARGET", "目标路径无父目录: ${target.absolutePath}")
        val tmpFile = File(parent, "${target.name}.tmp")
        if (tmpFile.exists() && !tmpFile.delete()) {
            throw DxvkMountException("TEMP_CLEANUP_FAILED", "无法清理临时文件: ${tmpFile.absolutePath}")
        }
        try {
            val buffer = ByteArray(STREAM_BUFFER_BYTES)
            FileInputStream(source).use { input ->
                FileOutputStream(tmpFile).use { output ->
                    while (true) {
                        val n = input.read(buffer)
                        if (n <= 0) break
                        output.write(buffer, 0, n)
                    }
                    output.fd.sync()
                }
            }
            val copiedSha = AicpAssetDeployer.computeSha256(tmpFile)
            if (!copiedSha.equals(expectedSha256, ignoreCase = true)) {
                throw DxvkMountException(
                    code = "DXVK_SHA_MISMATCH",
                    message = "拷贝后 SHA-256 校验失败: ${target.name}"
                )
            }
            if (target.exists() && !target.delete()) {
                throw DxvkMountException(
                    code = "DXVK_REPLACE_FAILED",
                    message = "无法覆盖既有目标 DLL: ${target.absolutePath}"
                )
            }
            if (!tmpFile.renameTo(target)) {
                throw DxvkMountException(
                    code = "DXVK_RENAME_FAILED",
                    message = "无法原子落盘 DXVK DLL: ${target.absolutePath}"
                )
            }
        } catch (t: Throwable) {
            if (tmpFile.exists()) {
                tmpFile.delete()
            }
            throw t
        }
    }
}
