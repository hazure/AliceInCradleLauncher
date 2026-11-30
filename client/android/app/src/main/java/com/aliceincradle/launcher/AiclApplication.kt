package com.aliceincradle.launcher

import com.aliceincradle.launcher.logging.AppLogger

import android.app.Application
import android.util.Log
import com.aliceincradle.launcher.brand.BrandAssets
import com.aliceincradle.launcher.capability.AppCapabilities
import com.aliceincradle.launcher.capability.EditionBootstrapFactory
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class AiclApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        com.aliceincradle.launcher.logging.AppLogger.init(this)
        com.aliceincradle.launcher.logging.CrashCaptureHandler.install(this)
        installCrashSummaryHandler()
        BrandAssets.initialize(filesDir)
        initCapabilities()
    }

    private fun initCapabilities() {
        try {
            AppCapabilities.initialize(this, EditionBootstrapFactory.create())
            AppCapabilities.componentManager?.requestRestore()
        } catch (t: Exception) {
            AppLogger.e("AICL_CAPABILITY", "Capability bootstrap failed; falling back to relay-only", t)
        }
    }

    private fun installCrashSummaryHandler() {
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val diagDir = File(applicationContext.filesDir, "diagnostics")
                if (!diagDir.exists()) {
                    diagDir.mkdirs()
                }
                val timestamp = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ", Locale.US).format(Date())
                val topFrames = throwable.stackTrace.take(15).joinToString("\n") { "  at $it" }
                val causeLine = throwable.cause?.let { c ->
                    "Cause: ${c.javaClass.name}: ${c.message.orEmpty()}"
                } ?: "Cause: none"
                val summary = buildString {
                    appendLine("Timestamp: $timestamp")
                    appendLine("Thread: ${thread.name}")
                    appendLine("Exception: ${throwable.javaClass.name}: ${throwable.message.orEmpty()}")
                    appendLine(causeLine)
                    appendLine("StackTrace (top 15):")
                    appendLine(topFrames)
                }
                File(diagDir, "last_crash_summary.txt").writeText(summary, Charsets.UTF_8)
            } catch (t: Throwable) {
                AppLogger.e("AICL_CRASH", "Failed to persist crash summary", t)
            }
            previousHandler?.uncaughtException(thread, throwable)
        }
    }
}
