package com.aliceincradle.launcher.logging

import android.util.Log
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
 * Thread-safe size-bounded rotating file sink writing sanitized log records into
 * a soft-coded sandbox log file (e.g. `Logs/aicl.log`).
 */
class RotatingFileLogSink(
    private val logFile: File,
    private val maxBytes: Long = DEFAULT_MAX_BYTES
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
        val backup = File(logFile.parentFile, "${logFile.name}.1")
        if (backup.exists() && !backup.delete()) {
            Log.w(LOG_TAG, "Failed deleting old rotated log ${backup.name}")
        }
        if (!logFile.renameTo(backup)) {
            if (!logFile.delete()) {
                Log.w(LOG_TAG, "Failed rotating oversized log ${logFile.name}")
            }
        }
    }

    companion object {
        const val SINK_ID = "sink.rotating_file"
        private const val LOG_TAG = "AICL_FILE_SINK"
        const val DEFAULT_MAX_BYTES = 2L * 1024L * 1024L
    }
}
