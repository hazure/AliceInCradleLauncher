package com.aliceincradle.launcher.data

import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.io.path.createTempDirectory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadQueuePreOpenedStreamTest {
    @Test
    fun preOpenedStreamWritesFileWithoutReconnectingHttp() {
        val tempDir = createTempDirectory("aicl_preopened_test").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val payload = byteArrayOf(0x37, 0x7A, 0xBC.toByte(), 0xAF.toByte(), 0x27, 0x1C, 0x00, 0x04)
            val destFile = File(tempDir, "test_archive.7z")
            val completedLatch = CountDownLatch(1)
            var completedFile: File? = null
            var failedMessage: String? = null

            val manager = DownloadQueueManager(scope = scope)
            manager.setListener(object : DownloadProgressListener {
                override fun onStarted(itemId: String) = Unit
                override fun onProgress(itemId: String, downloadedBytes: Long, totalBytes: Long, percent: Int) = Unit
                override fun onCompleted(itemId: String, file: File) {
                    completedFile = file
                    completedLatch.countDown()
                }
                override fun onFailed(itemId: String, errorMessage: String) {
                    failedMessage = errorMessage
                    completedLatch.countDown()
                }
            })

            manager.enqueue(
                DownloadRequest(
                    itemId = "item_preopened",
                    url = "https://127.0.0.1:1/unreachable-if-reconnected",
                    destFile = destFile,
                    expectedBytes = payload.size.toLong(),
                    preOpenedStream = ByteArrayInputStream(payload),
                    preOpenedContentLength = payload.size.toLong()
                )
            )

            assertTrue("Timed out waiting for preOpenedStream download", completedLatch.await(5, TimeUnit.SECONDS))
            assertTrue("Expected success but failed: $failedMessage", failedMessage == null)
            assertTrue("Expected completed file to exist", completedFile?.exists() == true)
            assertArrayEquals(payload, destFile.readBytes())
        } finally {
            scope.cancel()
            tempDir.deleteRecursively()
        }
    }
}
