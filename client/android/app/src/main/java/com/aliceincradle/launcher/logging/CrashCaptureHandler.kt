package com.aliceincradle.launcher.logging

import android.content.Context
import android.os.Build
import com.aliceincradle.launcher.capability.StoragePathProvider
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Global uncaught exception blackbox handler.
 * Writes crash_YYYYMMDD_HHmmss.log with environment summary, stacktrace,
 * and last 200 ring-buffer records before delegating to the previous handler.
 */
class CrashCaptureHandler(
    private val context: Context,
    private val previousHandler: Thread.UncaughtExceptionHandler?
) : Thread.UncaughtExceptionHandler {

    override fun uncaughtException(thread: Thread, throwable: Throwable) {
        runCatching {
            AppLogger.e("AICL_CRASH", "Uncaught exception on thread=${thread.name}", throwable)
            AppLogger.flush()

            val dir = StoragePathProvider(context).crashLogsDir.apply { mkdirs() }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val crashFile = File(dir, "crash_${stamp}.log")
            val sw = StringWriter()
            throwable.printStackTrace(PrintWriter(sw))
            val recent = AppLogger.ringBufferSink.snapshot(limit = 200)

            val content = buildString {
                appendLine("=== AICL CRASH BLACKBOX ===")
                appendLine("Time: $stamp")
                appendLine("Thread: ${thread.name}")
                appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
                appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
                appendLine()
                appendLine("--- Stacktrace ---")
                appendLine(LogSanitizer.sanitize(sw.toString()))
                appendLine("--- Recent Trail (${recent.size} records) ---")
                recent.forEach { appendLine(it.formattedLine) }
            }
            crashFile.writeText(content, Charsets.UTF_8)
        }
        previousHandler?.uncaughtException(thread, throwable)
    }

    companion object {
        fun install(context: Context) {
            val current = Thread.getDefaultUncaughtExceptionHandler()
            if (current is CrashCaptureHandler) return
            Thread.setDefaultUncaughtExceptionHandler(CrashCaptureHandler(context.applicationContext, current))
        }
    }
}
