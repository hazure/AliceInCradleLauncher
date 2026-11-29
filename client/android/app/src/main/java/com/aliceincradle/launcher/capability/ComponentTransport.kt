package com.aliceincradle.launcher.capability

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

fun interface ComponentTextFetcher {
    @Throws(IOException::class)
    fun fetch(url: String): String
}

fun interface ComponentDownloader {
    @Throws(IOException::class)
    fun download(url: String, destination: File)
}

/** HTTPS-only transport with timeouts; every stream and connection is closed explicitly. */
object HttpComponentTransport : ComponentTextFetcher, ComponentDownloader {
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000
    private const val MAX_MANIFEST_BYTES = 1L * 1024 * 1024

    private fun open(url: String): HttpURLConnection {
        if (!url.startsWith("https://", ignoreCase = true)) {
            throw IOException("Only https URLs are allowed")
        }
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = CONNECT_TIMEOUT_MS
        conn.readTimeout = READ_TIMEOUT_MS
        conn.instanceFollowRedirects = true
        conn.requestMethod = "GET"
        return conn
    }

    override fun fetch(url: String): String {
        val conn = open(url)
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("HTTP $code")
            return conn.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > MAX_MANIFEST_BYTES) throw IOException("Manifest too large")
                    out.write(buf, 0, n)
                }
                out.toString(Charsets.UTF_8.name())
            }
        } finally {
            conn.disconnect()
        }
    }

    override fun download(url: String, destination: File) {
        val conn = open(url)
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("HTTP $code")
            destination.parentFile?.mkdirs()
            conn.inputStream.use { input ->
                destination.outputStream().use { output -> input.copyTo(output) }
            }
        } finally {
            conn.disconnect()
        }
    }
}
