package com.aliceincradle.launcher.bridge

import com.aliceincradle.launcher.data.SafeProbeIo
import java.io.File
import java.io.FileInputStream
import java.io.IOException

enum class ArchiveContainer {
    SEVEN_Z,
    ZIP,
    CF_CHALLENGE_HTML,
    UNKNOWN
}

/**
 * Pure read-only archive magic-number detector used to reject invalid/HTML download payloads.
 */
class ArchiveMagicDetector {

    fun detectContainer(file: File): ArchiveContainer {
        if (!file.isFile || !file.canRead()) return ArchiveContainer.UNKNOWN
        return try {
            val header = ByteArray(64)
            val read = FileInputStream(file).use { it.read(header) }
            if (read >= 6 &&
                header[0] == 0x37.toByte() &&
                header[1] == 0x7A.toByte() &&
                header[2] == 0xBC.toByte() &&
                header[3] == 0xAF.toByte() &&
                header[4] == 0x27.toByte() &&
                header[5] == 0x1C.toByte()
            ) {
                ArchiveContainer.SEVEN_Z
            } else if (read >= 4 &&
                header[0] == 0x50.toByte() &&
                header[1] == 0x4B.toByte() &&
                header[2] == 0x03.toByte() &&
                header[3] == 0x04.toByte()
            ) {
                ArchiveContainer.ZIP
            } else if (read > 0) {
                val headText = String(header, 0, read, Charsets.US_ASCII).lowercase()
                if (headText.contains("<!doctype") || headText.contains("<html")) {
                    ArchiveContainer.CF_CHALLENGE_HTML
                } else {
                    ArchiveContainer.UNKNOWN
                }
            } else {
                ArchiveContainer.UNKNOWN
            }
        } catch (e: IOException) {
            SafeProbeIo.warn(TAG, "Failed reading magic bytes for ${file.name}", e)
            ArchiveContainer.UNKNOWN
        } catch (e: SecurityException) {
            SafeProbeIo.warn(TAG, "Permission denied reading magic bytes for ${file.name}", e)
            ArchiveContainer.UNKNOWN
        }
    }

    companion object {
        private const val TAG = "AICL_PIPELINE"
    }
}
