package com.aliceincradle.launcher.logging

import android.util.Log
import com.aliceincradle.launcher.capability.StoragePathProvider
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets

data class LogRecord(
    val timestampMs: Long,
    val level: LogLevel,
    val threadName: String,
    val tag: String,
    val traceId: String,
    val message: String,
    val formattedLine: String
)

interface LogSink {
    val id: String
    fun emit(record: LogRecord)
    fun flush() {}
}

class LogcatSink : LogSink {
    override val id: String = "sink.logcat"

    override fun emit(record: LogRecord) {
        runCatching {
            when (record.level) {
                LogLevel.VERBOSE -> Log.v(record.tag, record.formattedLine)
                LogLevel.DEBUG -> Log.d(record.tag, record.formattedLine)
                LogLevel.INFO -> Log.i(record.tag, record.formattedLine)
                LogLevel.WARN -> Log.w(record.tag, record.formattedLine)
                LogLevel.ERROR -> Log.e(record.tag, record.formattedLine)
            }
        }
    }
}

/**
 * Reverse-index runtime log rotator for `wine.log`:
 * `wine.2.log -> wine.3.log`, `wine.1.log -> wine.2.log`, `wine.log -> wine.1.log`,
 * then creates a fresh `wine.log` while enforcing [maxBackups] retention cap.
 */
object WineLogRotator {
    private const val LOG_TAG = "AICL_WINE_LOG_ROTATOR"
    private val rotationLock = Any()

    fun backupFile(logsDir: File, index: Int, baseName: String = StoragePathProvider.WINE_LOG_NAME): File {
        val dot = baseName.lastIndexOf('.')
        val rotatedName = if (dot > 0) {
            "${baseName.substring(0, dot)}.$index${baseName.substring(dot)}"
        } else {
            "$baseName.$index"
        }
        return File(logsDir, rotatedName)
    }

    fun rotateLogs(
        logsDir: File,
        baseName: String = StoragePathProvider.WINE_LOG_NAME,
        maxBackups: Int = StoragePathProvider.WINE_LOG_MAX_BACKUPS
    ): Result<File> = synchronized(rotationLock) {
        val cap = maxBackups.coerceAtLeast(1)
        try {
            if (!logsDir.exists() && !logsDir.mkdirs()) {
                return Result.failure(IOException("无法创建日志目录: ${logsDir.name}"))
            }
            val oldest = backupFile(logsDir, cap, baseName)
            if (oldest.exists() && !oldest.delete()) {
                Log.w(LOG_TAG, "Failed deleting oldest rotated log ${oldest.name}")
            }
            for (i in (cap - 1) downTo 1) {
                val src = backupFile(logsDir, i, baseName)
                val dst = backupFile(logsDir, i + 1, baseName)
                renameIfExists(src, dst)
            }
            val current = File(logsDir, baseName)
            val firstBackup = backupFile(logsDir, 1, baseName)
            renameIfExists(current, firstBackup)
            Result.success(current)
        } catch (e: IOException) {
            Log.w(LOG_TAG, "IOException rotating $baseName: ${e.message}")
            Result.failure(e)
        } catch (e: SecurityException) {
            Log.w(LOG_TAG, "SecurityException rotating $baseName: ${e.message}")
            Result.failure(e)
        }
    }

    fun rotateBeforeLaunch(
        logsDir: File,
        baseName: String = StoragePathProvider.WINE_LOG_NAME,
        maxBackups: Int = StoragePathProvider.WINE_LOG_MAX_BACKUPS
    ): Result<File> = synchronized(rotationLock) {
        val current = rotateLogs(logsDir, baseName, maxBackups).getOrElse { return Result.failure(it) }
        try {
            FileOutputStream(current, false).use { it.flush() }
            Result.success(current)
        } catch (e: IOException) {
            Log.w(LOG_TAG, "Failed creating fresh $baseName: ${e.message}")
            Result.failure(e)
        } catch (e: SecurityException) {
            Log.w(LOG_TAG, "Permission denied creating fresh $baseName: ${e.message}")
            Result.failure(e)
        }
    }

    private fun renameIfExists(src: File, dst: File) {
        if (!src.isFile) return
        if (dst.exists() && !dst.delete()) {
            Log.w(LOG_TAG, "Failed clearing rotation destination ${dst.name}")
        }
        if (!src.renameTo(dst)) {
            src.copyTo(dst, overwrite = true)
            if (!src.delete()) {
                Log.w(LOG_TAG, "Failed deleting source after fallback copy ${src.name}")
            }
        }
    }
}

/**
 * Thread-safe size-bounded rotating file sink writing sanitized log records into
 * a soft-coded sandbox log file (e.g. `Logs/wine.log`).
 */
class RotatingFileLogSink(
    private val logFile: File,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
    private val maxBackups: Int = StoragePathProvider.WINE_LOG_MAX_BACKUPS
) : LogSink {
    override val id: String = SINK_ID

    private val writeLock = Any()

    override fun emit(record: LogRecord) {
        synchronized(writeLock) {
            try {
                val parent = logFile.parentFile
                if (parent != null && !parent.exists() && !parent.mkdirs()) {
                    Log.w(LOG_TAG, "Failed creating log directory: ${parent.name}")
                    return
                }
                if (logFile.isFile && logFile.length() >= maxBytes) {
                    rotateLocked()
                }
                FileOutputStream(logFile, true).use { fos ->
                    fos.write((record.formattedLine + "\n").toByteArray(StandardCharsets.UTF_8))
                }
            } catch (e: IOException) {
                Log.w(LOG_TAG, "Failed writing log record to ${logFile.name}: ${e.message}")
            } catch (e: SecurityException) {
                Log.w(LOG_TAG, "Permission denied writing log record to ${logFile.name}: ${e.message}")
            }
        }
    }

    private fun rotateLocked() {
        val parent = logFile.parentFile ?: return
        WineLogRotator.rotateLogs(parent, logFile.name, maxBackups).onFailure { err ->
            Log.w(LOG_TAG, "Failed rotating oversized log ${logFile.name}: ${err.message}")
        }
    }

    companion object {
        const val SINK_ID = "sink.rotating_file"
        private const val LOG_TAG = "AICL_FILE_SINK"
        const val DEFAULT_MAX_BYTES = 2L * 1024L * 1024L
    }
}
