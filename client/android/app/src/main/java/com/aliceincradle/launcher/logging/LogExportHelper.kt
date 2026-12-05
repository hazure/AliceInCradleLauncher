package com.aliceincradle.launcher.logging

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.aliceincradle.launcher.capability.StoragePathProvider
import java.io.File
import java.io.FileInputStream
import java.io.IOException

/**
 * Discovers, exports, and safely deletes sandboxed runtime log files (`wine.log`, `wine.1.log`..`wine.3.log`)
 * resolved exclusively via [StoragePathProvider].
 */
object LogExportHelper {
    private const val TAG = "AICL_LOG_EXPORT"
    private const val STREAM_BUFFER_SIZE = 16 * 1024

    fun listExportableLogFiles(paths: StoragePathProvider): List<File> {
        val candidates = mutableListOf<File>()
        val logDirs = allowedLogDirs(paths)

        for (dir in logDirs) {
            if (!dir.isDirectory) continue
            dir.listFiles().orEmpty().forEach { f ->
                if (f.isFile && f.canRead() && isSupportedLogFileName(f.name)) {
                    candidates.add(f)
                }
            }
        }
        val crashLog = paths.gameCrashLogFile
        if (crashLog.isFile && crashLog.canRead() && crashLog.length() > 0L) {
            candidates.add(crashLog)
        }
        return candidates
            .distinctBy { runCatching { it.canonicalPath }.getOrDefault(it.absolutePath) }
            .sortedWith(
                compareBy<File> { wineLogSortPriority(it.name) }
                    .thenByDescending { it.lastModified() }
                    .thenBy { it.name }
            )
    }

    fun deleteLogFile(paths: StoragePathProvider, targetFile: File): Result<Boolean> {
        return try {
            val targetCanonical = targetFile.canonicalFile
            val allowedRoots = allowedLogDirs(paths).map { it.canonicalFile }
            val crashCanonical = paths.gameCrashLogFile.canonicalFile
            val isInsideLogDir = allowedRoots.any { root ->
                targetCanonical.path.startsWith(root.path + File.separator)
            }
            val isCrashLog = targetCanonical.path == crashCanonical.path
            if (!isInsideLogDir && !isCrashLog) {
                return Result.failure(SecurityException("拒绝删除日志目录之外的文件: ${targetFile.name}"))
            }
            if (!targetCanonical.isFile) {
                return Result.failure(IOException("日志文件不存在: ${targetFile.name}"))
            }
            if (!targetCanonical.delete() || targetCanonical.exists()) {
                return Result.failure(IOException("无法删除日志文件: ${targetFile.name}"))
            }
            Result.success(true)
        } catch (e: IOException) {
            AppLogger.w(TAG, "IOException deleting log file", e, "file" to targetFile.name)
            Result.failure(e)
        } catch (e: SecurityException) {
            AppLogger.w(TAG, "SecurityException deleting log file", e, "file" to targetFile.name)
            Result.failure(e)
        }
    }

    fun buildCreateDocumentIntent(suggestedFileName: String): Intent {
        val safeName = suggestedFileName.trim().ifEmpty { StoragePathProvider.WINE_LOG_NAME }
        return Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/plain"
            putExtra(Intent.EXTRA_TITLE, safeName)
        }
    }

    fun buildShareLogIntent(context: Context, sourceFile: File): Result<Intent> {
        if (!sourceFile.isFile || !sourceFile.canRead()) {
            return Result.failure(IOException("日志文件不存在或不可读: ${sourceFile.name}"))
        }
        return try {
            val authority = "${context.packageName}.fileprovider"
            val contentUri = FileProvider.getUriForFile(context, authority, sourceFile)
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, contentUri)
                putExtra(Intent.EXTRA_SUBJECT, sourceFile.name)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            Result.success(Intent.createChooser(sendIntent, "导出日志文件"))
        } catch (e: IllegalArgumentException) {
            AppLogger.w(TAG, "FileProvider rejected log path for sharing", e, "file" to sourceFile.name)
            Result.failure(IOException("无法为日志文件生成共享 URI: ${e.message}", e))
        } catch (e: SecurityException) {
            AppLogger.w(TAG, "SecurityException preparing log share intent", e, "file" to sourceFile.name)
            Result.failure(IOException("缺少日志共享权限: ${e.message}", e))
        }
    }

    fun writeLogFileToUri(context: Context, sourceFile: File, targetUri: Uri): Result<Long> {
        if (!sourceFile.isFile || !sourceFile.canRead()) {
            return Result.failure(IOException("日志文件不存在或不可读: ${sourceFile.name}"))
        }
        return try {
            val output = context.contentResolver.openOutputStream(targetUri, "wt")
                ?: return Result.failure(IOException("无法打开目标导出流"))
            var totalBytes = 0L
            output.use { out ->
                FileInputStream(sourceFile).use { input ->
                    val buf = ByteArray(STREAM_BUFFER_SIZE)
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        out.write(buf, 0, read)
                        totalBytes += read
                    }
                    out.flush()
                }
            }
            Result.success(totalBytes)
        } catch (e: IOException) {
            AppLogger.w(TAG, "IOException exporting log file to document URI", e, "file" to sourceFile.name)
            Result.failure(IOException("导出日志写入失败: ${e.message ?: "I/O 错误"}", e))
        } catch (e: SecurityException) {
            AppLogger.w(TAG, "SecurityException exporting log file to document URI", e, "file" to sourceFile.name)
            Result.failure(IOException("无权限写入目标导出文件: ${e.message ?: "权限被拒绝"}", e))
        }
    }

    private fun allowedLogDirs(paths: StoragePathProvider): List<File> = listOf(
        paths.logsDir,
        File(paths.filesRoot, StoragePathProvider.LOGS_DIR)
    ).distinctBy { runCatching { it.canonicalPath }.getOrDefault(it.absolutePath) }

    private fun wineLogSortPriority(name: String): Int {
        val lower = name.lowercase()
        if (lower == StoragePathProvider.WINE_LOG_NAME) return 0
        val rotated = Regex("""^wine\.(\d+)\.log$""").matchEntire(lower)
        if (rotated != null) {
            return rotated.groupValues[1].toIntOrNull()?.coerceAtLeast(1) ?: 50
        }
        return 100
    }

    private fun isSupportedLogFileName(name: String): Boolean {
        val lower = name.lowercase()
        return lower.endsWith(".log") || lower.endsWith(".txt")
    }
}
