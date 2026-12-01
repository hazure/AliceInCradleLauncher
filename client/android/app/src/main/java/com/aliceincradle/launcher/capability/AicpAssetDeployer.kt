package com.aliceincradle.launcher.capability

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale

/**
 * Streaming SHA-256 verification and atomic fallback deployment helpers for AICP binaries/packages.
 */
object AicpAssetDeployer {
    private const val STREAM_BUFFER_BYTES = 8 * 1024

    fun computeSha256(file: File): String {
        if (!file.isFile) {
            throw IOException("Cannot compute SHA-256 for missing file: ${file.absolutePath}")
        }
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(STREAM_BUFFER_BYTES)
        FileInputStream(file).use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { byte ->
            "%02x".format(Locale.ROOT, byte.toInt() and 0xFF)
        }
    }

    fun verifySha256(file: File, expectedSha256: String): Boolean {
        val normalizedExpected = expectedSha256.trim().lowercase(Locale.ROOT)
        if (normalizedExpected.isEmpty() || !file.isFile) return false
        return computeSha256(file) == normalizedExpected
    }

    fun deployFallbackBinary(
        source: File,
        target: File,
        expectedSha256: String? = null
    ): File {
        if (!source.isFile) {
            throw IOException("AICP source binary does not exist: ${source.absolutePath}")
        }
        val parent = target.parentFile
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw IOException("Failed to create AICP target directory: ${parent.absolutePath}")
        }
        val tempFile = File(parent ?: target.absoluteFile.parentFile, "${target.name}.tmp")
        if (tempFile.exists() && !tempFile.delete()) {
            throw IOException("Failed to clean stale temp file: ${tempFile.absolutePath}")
        }
        try {
            val buffer = ByteArray(STREAM_BUFFER_BYTES)
            FileInputStream(source).use { input ->
                FileOutputStream(tempFile).use { output ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                    }
                    output.fd.sync()
                }
            }
            if (!expectedSha256.isNullOrBlank() && !verifySha256(tempFile, expectedSha256)) {
                throw IOException("SHA-256 mismatch while deploying AICP binary to ${target.absolutePath}")
            }
            tempFile.setExecutable(true, false)
            if (target.exists() && !target.delete()) {
                throw IOException("Failed to replace existing AICP binary: ${target.absolutePath}")
            }
            if (!tempFile.renameTo(target)) {
                throw IOException("Failed to atomically move ${tempFile.absolutePath} -> ${target.absolutePath}")
            }
            target.setExecutable(true, false)
            return target
        } catch (t: Throwable) {
            if (tempFile.exists()) {
                tempFile.delete()
            }
            throw t
        }
    }
}
