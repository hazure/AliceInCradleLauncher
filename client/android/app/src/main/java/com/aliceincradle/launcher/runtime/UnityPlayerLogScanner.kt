package com.aliceincradle.launcher.runtime

import com.aliceincradle.launcher.logging.AppLogger
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets

data class UnityPlayerLogSummary(
    val file: File,
    val lines: List<String>
)

/**
 * Scans a Wine prefix for Unity's `Player.log` under `drive_c/users` and extracts
 * a bounded streaming head summary (default 20 lines) for launcher diagnostics.
 */
object UnityPlayerLogScanner {
    const val DEFAULT_MAX_LINES = 20
    private const val MAX_SCAN_DEPTH = 6
    private const val TAG = "AICL_UNITY_LOG"

    fun findLatestPlayerLog(winePrefixDir: File?): File? {
        if (winePrefixDir == null || !winePrefixDir.isDirectory) return null
        val usersDir = File(winePrefixDir, "drive_c/users")
        if (!usersDir.isDirectory) return null

        return try {
            usersDir.walkTopDown()
                .maxDepth(MAX_SCAN_DEPTH)
                .filter { it.isFile && it.name.equals("Player.log", ignoreCase = true) && it.length() > 0L }
                .maxByOrNull { it.lastModified() }
        } catch (t: Throwable) {
            AppLogger.w(TAG, "Failed scanning Unity Player.log under ${usersDir.absolutePath}", t)
            null
        }
    }

    fun scanSummary(
        winePrefixDir: File?,
        maxLines: Int = DEFAULT_MAX_LINES
    ): UnityPlayerLogSummary? {
        val logFile = findLatestPlayerLog(winePrefixDir) ?: return null
        val cappedLines = maxLines.coerceAtLeast(1)
        val lines = ArrayList<String>(cappedLines)
        return try {
            BufferedReader(
                InputStreamReader(FileInputStream(logFile), StandardCharsets.UTF_8)
            ).use { reader ->
                var line = reader.readLine()
                while (line != null && lines.size < cappedLines) {
                    lines.add(line)
                    line = reader.readLine()
                }
            }
            if (lines.isEmpty()) null else UnityPlayerLogSummary(file = logFile, lines = lines)
        } catch (t: Throwable) {
            AppLogger.w(TAG, "Failed reading Unity Player.log: ${logFile.absolutePath}", t)
            null
        }
    }
}
