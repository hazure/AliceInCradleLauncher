package com.aliceincradle.launcher.logging

import android.content.Context
import android.os.Build
import android.os.Process
import com.aliceincradle.launcher.capability.StoragePathProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object LogExportHelper {
    fun exportDiagnosticBundle(context: Context): File {
        AppLogger.flush()
        val pathProvider = StoragePathProvider(context)
        val exportDir = File(context.cacheDir, "diag_export").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val outFile = File(exportDir, "AICL_diag_${stamp}.log")

        val pkgInfo = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0)
        }.getOrNull()
        val versionName = pkgInfo?.versionName ?: "unknown"
        val freeMb = runCatching { context.filesDir.usableSpace / (1024L * 1024L) }.getOrDefault(-1L)

        val content = buildString {
            appendLine("=== AICL DIAGNOSTIC LOG BUNDLE ===")
            appendLine("ExportedAt: $stamp")
            appendLine("AppVersion: $versionName")
            appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.SUPPORTED_ABIS.joinToString()})")
            appendLine("FreeSpaceMB: $freeMb")
            appendLine("ActiveSinks: ${AppLogger.listSinks().joinToString { it.id }}")
            appendLine()

            val runtimeFiles = AppLogger.listRuntimeLogFiles()
            appendLine("=== Runtime Logs (${runtimeFiles.size} files) ===")
            runtimeFiles.take(3).forEach { file ->
                appendLine("--- ${file.name} ---")
                runCatching { appendLine(LogSanitizer.sanitize(file.readText(Charsets.UTF_8))) }
            }

            val crashFiles = pathProvider.crashLogsDir.listFiles()
                ?.filter { it.isFile }
                ?.sortedByDescending { it.lastModified() }
                .orEmpty()
            appendLine("=== Crash Blackbox (${crashFiles.size} files) ===")
            crashFiles.take(2).forEach { file ->
                appendLine("--- ${file.name} ---")
                runCatching { appendLine(LogSanitizer.sanitize(file.readText(Charsets.UTF_8))) }
            }

            if (AppLogger.config.includeLogcatOnExport) {
                appendLine("=== Process Logcat Snapshot ===")
                runCatching {
                    val proc = ProcessBuilder("logcat", "-d", "--pid=${Process.myPid()}", "-t", "300")
                        .redirectErrorStream(true)
                        .start()
                    val text = proc.inputStream.bufferedReader().use { it.readText() }
                    proc.waitFor()
                    appendLine(LogSanitizer.sanitize(text))
                }.onFailure {
                    appendLine("Logcat snapshot unavailable: ${it.message}")
                }
            }
        }
        outFile.writeText(content, Charsets.UTF_8)
        AppLogger.i("AICL_DIAG", "Exported diagnostic log bundle", "file" to outFile.name, "bytes" to outFile.length())
        return outFile
    }
}
