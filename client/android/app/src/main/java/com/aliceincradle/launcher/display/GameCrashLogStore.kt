package com.aliceincradle.launcher.display

import com.aliceincradle.launcher.capability.StoragePathProvider
import com.aliceincradle.launcher.logging.AppLogger
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Persists uncaught exceptions from the isolated `:game` process into `cacheDir/game_crash.log`
 * so the main launcher process can surface the full stack trace on next log view.
 */
object GameCrashLogStore {
    private const val TAG = "AICL_GAME_CRASH"

    @Volatile
    private var installed = false

    fun installUncaughtHandler(cacheDir: File, processName: String) {
        if (installed) return
        synchronized(this) {
            if (installed) return
            val crashFile = File(cacheDir, StoragePathProvider.GAME_CRASH_LOG_NAME)
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                writeCrash(
                    crashLogFile = crashFile,
                    processName = processName,
                    threadName = thread.name,
                    throwable = throwable
                )
                previous?.uncaughtException(thread, throwable)
            }
            installed = true
        }
    }

    fun writeCrash(
        crashLogFile: File,
        processName: String,
        threadName: String,
        throwable: Throwable
    ) {
        try {
            crashLogFile.parentFile?.let { parent ->
                if (!parent.exists()) {
                    parent.mkdirs()
                }
            }
            val sw = StringWriter()
            val pw = PrintWriter(sw)
            val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
            pw.println("=== :game process uncaught exception ===")
            pw.println("timestamp=$ts process=$processName thread=$threadName")
            throwable.printStackTrace(pw)
            pw.flush()
            crashLogFile.writeText(sw.toString(), StandardCharsets.UTF_8)
        } catch (t: Throwable) {
            AppLogger.e(TAG, "Failed writing :game crash log to ${crashLogFile.absolutePath}", t)
        }
    }

    fun consumeCrashLog(crashLogFile: File): String? {
        if (!crashLogFile.isFile || crashLogFile.length() <= 0L) {
            return null
        }
        return try {
            val content = crashLogFile.readText(StandardCharsets.UTF_8).trim()
            if (!crashLogFile.delete()) {
                AppLogger.w(TAG, "Failed deleting consumed crash log: ${crashLogFile.absolutePath}")
            }
            content.takeIf { it.isNotEmpty() }
        } catch (t: Throwable) {
            AppLogger.w(TAG, "Failed reading :game crash log: ${crashLogFile.absolutePath}", t)
            null
        }
    }
}
