package com.aliceincradle.launcher.runtime

import android.content.Context
import android.util.Log
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Centralized, thread-safe file + Logcat logger for AICL.
 * Writes rotating logs under `context.filesDir/logs/aicl_latest.log` (max 2 MB).
 */
object AiclLogger {
    private const val MAX_LOG_BYTES = 2L * 1024L * 1024L
    private val lock = Any()
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "AiclLogger-IO").apply { isDaemon = true }
    }
    private val dateFormat = ThreadLocal.withInitial {
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    }

    @Volatile
    private var logFile: File? = null

    fun init(context: Context) {
        runCatching {
            val dir = File(context.applicationContext.filesDir, "logs").apply { mkdirs() }
            logFile = File(dir, "aicl_latest.log")
            i("AICL_INIT", "AiclLogger initialized at ${logFile?.absolutePath}")
        }
    }

    fun d(tag: String, message: String) = log("D", tag, message, null)
    fun i(tag: String, message: String) = log("I", tag, message, null)
    fun w(tag: String, message: String, throwable: Throwable? = null) = log("W", tag, message, throwable)
    fun e(tag: String, message: String, throwable: Throwable? = null) = log("E", tag, message, throwable)

    fun currentLogFile(): File? = logFile

    private fun log(level: String, tag: String, message: String, throwable: Throwable?) {
        runCatching {
            when (level) {
                "D" -> Log.d(tag, message)
                "I" -> Log.i(tag, message)
                "W" -> if (throwable != null) Log.w(tag, message, throwable) else Log.w(tag, message)
                "E" -> if (throwable != null) Log.e(tag, message, throwable) else Log.e(tag, message)
                else -> Log.i(tag, message)
            }
        }
        val target = logFile ?: return
        val timestamp = dateFormat.get()?.format(Date()) ?: ""
        val threadName = Thread.currentThread().name
        val stack = if (throwable != null) {
            val sw = StringWriter()
            throwable.printStackTrace(PrintWriter(sw))
            "\n$sw"
        } else {
            ""
        }
        val line = "$timestamp [$level/$threadName] $tag: $message$stack\n"
        executor.execute {
            synchronized(lock) {
                runCatching {
                    if (target.exists() && target.length() > MAX_LOG_BYTES) {
                        val prev = File(target.parentFile, "aicl_prev.log")
                        if (prev.exists()) prev.delete()
                        target.renameTo(prev)
                    }
                    target.appendText(line, Charsets.UTF_8)
                }
            }
        }
    }
}
